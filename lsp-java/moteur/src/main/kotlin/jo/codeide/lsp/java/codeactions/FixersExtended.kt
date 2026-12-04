package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.tools.EditText

/**
 * Les correcteurs des FAMILLES ECJ ÉTENDUES (vague V-D — ADR 0027 (a) :
 * « étendre la table ID→famille aux IDs ecj à fix réel ») : corps de
 * méthode manquant, retour de valeur en void, import en conflit, cast
 * inutile (le signal de l'INSPECTION V-C1 « RedundantCast » — code nommé).
 *
 * Les stubs de méthodes abstraites manquantes (famille
 * [FamilleProbleme.METHODES_ABSTRAITES]) exigent l'ARBRE RÉSOLU : ils sont
 * servis par la passe d'appoint de [jo.codeide.lsp.java.MoteurActionsCode]
 * via [ServiceIntentions.stubAbstraites] — jamais par ces correcteurs
 * texte.
 */
public object FixersExtended {

    // ------------------------------------------------------------------ //
    // Corps de méthode manquant — MethodRequiresBody
    // ------------------------------------------------------------------ //

    /**
     * Insère un corps à la méthode qui se termine par « ; » (diagnostic
     * plage = « nom() ») : le « ; » est remplacé par un corps qui JETTE —
     * compilable pour TOUT type de retour (void compris), l'intention
     * « à implémenter » est explicite.
     *
     * @param source la source Java complète.
     * @param diagnostic le diagnostic (plage du nom et des paramètres).
     * @return l'action, ou null (le « ; » n'est pas trouvé après la plage —
     *   source déjà remaniée : silence honnête).
     */
    internal fun bodyMissing(source: String, diagnostic: Diagnostic): ActionCode? {
        val position = positionPointVirgule(source, diagnostic.range.endOffset) ?: return null
        val body = " { throw new UnsupportedOperationException(\"TODO : corps manquant\"); }"
        return action(
            "quickfix.insert.body",
            "Insérer un corps de méthode",
            listOf(EditText(position, 1, body)),
            diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Retour de valeur en méthode void — VoidMethodReturnsValue
    // ------------------------------------------------------------------ //

    /**
     * Supprime l'INSTRUCTION de retour entière (plage = « return expr; ») :
     * une méthode void n'a rien à rendre — le retrait du seul mot-clé
     * laisserait une expression nue qui ne compile pas toujours.
     *
     * @param source la source Java complète.
     * @param diagnostic le diagnostic (plage de l'instruction).
     * @return l'action (toujours — la plage est celle du diagnostic).
     */
    internal fun resultVoid(source: String, diagnostic: Diagnostic): ActionCode {
        return action(
            "quickfix.remove.return",
            "Supprimer le retour de valeur",
            listOf(
                EditText(
                    diagnostic.range.startOffset,
                    diagnostic.range.endOffset - diagnostic.range.startOffset,
                    "",
                ),
            ),
            diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Import en conflit — ConflictingImport / DuplicateImport
    // ------------------------------------------------------------------ //

    /**
     * Supprime la LIGNE d'import en conflit (plage = le FQN de l'import
     * fautif) — la ligne entière part, comme l'import inutilisé (fiche
     * 063 : coupe franche, aucun reste vide).
     *
     * @param source la source Java complète.
     * @param diagnostic le diagnostic (plage dans l'import fautif).
     * @return l'action, ou null (la ligne porteuse n'est pas un import).
     */
    internal fun importEnConflict(source: String, diagnostic: Diagnostic): ActionCode? {
        val (startLine, endLine) = AnalysisText.boundsLine(source, diagnostic.range.startOffset)
        val line = source.substring(startLine, endLine).trimStart()
        if (!line.startsWith("import ") && !line.startsWith("import\t")) return null
        val end = if (endLine < source.length) endLine + 1 else endLine
        val name = diagnostic.arguments.firstOrNull()?.substringAfterLast('.')
        return action(
            "quickfix.remove.import",
            if (name != null) "Supprimer l'import en conflit $name" else "Supprimer l'import en conflit",
            listOf(EditText(startLine, end - startLine, "")),
            diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Cast inutile — le signal de l'inspection RedundantCast (V-C1)
    // ------------------------------------------------------------------ //

    /**
     * Retire le PREMIER groupe de parenthèses du cast redondant (plage =
     * l'expression de cast entière) : « (String) x » → « x ». Les casts
     * chaînés perdent leur couche la plus externe — l'intention du
     * diagnostic ne porte QUE sur le cast signalé.
     *
     * @param source la source Java complète.
     * @param diagnostic le diagnostic (plage du cast).
     * @return l'action, ou null (la plage ne commence pas par « ( » —
     *   source remaniée : silence honnête).
     */
    internal fun castUseless(source: String, diagnostic: Diagnostic): ActionCode? {
        val start = diagnostic.range.startOffset
        if (start >= source.length || source[start] != '(') return null
        var depth = 0
        for (index in start until source.length) {
            when (source[index]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        return action(
                            "quickfix.remove.cast",
                            "Supprimer le cast redondant",
                            listOf(EditText(start, index - start + 1, "")),
                            diagnostic,
                        )
                    }
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ //
    // Auxiliaires
    // ------------------------------------------------------------------ //

    /** La position du « ; » suivant (espaces et commentaires sautés). */
    private fun positionPointVirgule(source: String, since: Int): Int? {
        var index = since
        while (index < source.length) {
            when {
                source[index] == ' ' || source[index] == '\t' || source[index] == '\n' || source[index] == '\r' -> index++
                source[index] == '/' && index + 1 < source.length && source[index + 1] == '/' -> {
                    val end = source.indexOf('\n', index)
                    if (end < 0) return null
                    index = end + 1
                }
                source[index] == '/' && index + 1 < source.length && source[index + 1] == '*' -> {
                    val end = source.indexOf("*/", index)
                    if (end < 0) return null
                    index = end + 2
                }
                else -> return if (source[index] == ';') index else null
            }
        }
        return null
    }

    /** Une action correctrice avec ses éditions et son diagnostic source. */
    private fun action(kind: String, title: String, edits: List<EditText>, diagnostic: Diagnostic): ActionCode =
        ActionCode(kind, title, ModCommande.EditsText(edits), diagnostic)
}
