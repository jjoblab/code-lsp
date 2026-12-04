package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.templates.AncreImport
import jo.codeide.lsp.java.tools.EditText

/**
 * Les correcteurs TEXTuels (étage N6 — cahier fiche 063) : chaque correcteur
 * est une FONCTION PURE du texte et du diagnostic STRUCTURÉ — aucune
 * résolution, aucune dépendance au classpath — exécutable tel quel sur
 * Android/ART (le montage « service TEXTE pur » de la fiche : fixes sans
 * index, sans environnement).
 *
 * Les règles de prudence verrouillées par la fiche 063 (notes de
 * réécriture) :
 *  - JAMAIS de suppression hors ligne d'import (garde « import » en tête
 *    de ligne), sur multi-fragments (garde virgule profondeur 0), ou sur
 *    un paramètre (garde parenthèse ouvrante en remontant) ;
 *  - le try-catch cible le type EXACT de l'argument structuré ;
 *  - le throws traverse les blocs de contrôle (scan d'accolades) ;
 *  - le cast cible le type ATTENDU (deuxième argument) ;
 *  - l'insertion d'import est une insertion PURE (début = fin) en
 *    « import …;\n », juste après le dernier import (ancre N7, fiche 029 —
 *    réutilisé ici par les correcteurs comme prévu).
 *
 * Chaque fonction rend une action COMPLÈTE ou NULL — jamais d'action
 * coquille vide (fiche 063 : « toutes les actions rendues portent des édits
 * non-null et non vides »).
 */
internal object FixersText {

    /** L'ID ecj d'UndefinedType — seul ID de la famille non-résolus qui reçoit des candidats d'import. */
    internal const val ID_UNDEFINED_TYPE: Long = 16777218L

    /** L'ID ecj de LocalVariableIsNeverUsed — seul ID « inutilisé » dont la suppression est offerte. */
    internal const val ID_LOCAL_NEVER_USED: Long = 536870973L

    /** L'ID ecj de MissingSemiColon (montage synthétique du cahier). */
    internal const val ID_MISSING_SEMICOLON: Long = 1610612960L

    /** L'ID ecj réellement émis pour un point-virgule manquant (découverte N6). */
    internal const val ID_INSERT_TO_COMPLETE: Long = 1610612976L

    // ------------------------------------------------------------------ //
    // Suppression d'import inutilisé — « quickfix.remove.import »
    // ------------------------------------------------------------------ //

    /**
     * Supprime la LIGNE d'import entière portant le diagnostic (fiche 063 :
     * « la LIGNE d'import entière a disparu et l'autre import survit »).
     *
     * Garde : la ligne doit ÊTRE une ligne d'import (l'import en tête après
     * coupe des blancs) — un diagnostic UnusedImport dont la plage vit sur
     * une déclaration ne produit AUCUNE action (fiche 063 : « pas de
     * suppression hors ligne d'import »).
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic UnusedImport (plage sur l'import).
     * @return l'action, ou null (hors ligne d'import).
     */
    internal fun removalImportInutilise(source: String, diagnostic: Diagnostic): ActionCode? {
        val (startLine, endLine) = AnalysisText.boundsLine(source, diagnostic.range.startOffset)
        val line = source.substring(startLine, endLine).trimStart()
        if (!line.startsWith("import ") && !line.startsWith("import\t")) return null
        // Le saut de ligne final est CONSOMMÉ avec la ligne (aucune ligne
        // vide résiduelle) ; en fin de fichier, la coupe s'arrête au texte.
        val end = if (endLine < source.length) endLine + 1 else endLine
        val arguments = diagnostic.arguments
        val name = arguments.firstOrNull()?.substringAfterLast('.') ?: ""
        val title = if (name.isNotEmpty()) {
            "Supprimer l'import inutilisé $name"
        } else {
            "Supprimer l'import inutilisé"
        }
        return action(
            kind = "quickfix.remove.import",
            title = title,
            edits = listOf(EditText(offset = startLine, length = end - startLine, text = "")),
            diagnostic = diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Point-virgule manquant — « quickfix.semicolon »
    // ------------------------------------------------------------------ //

    /**
     * Insère le point-virgule en fin d'instruction (fiche 063 : « le « ; »
     * se retrouve en fin d'instruction ») — insertion pure juste APRÈS le
     * jeton porté par la plage du diagnostic.
     *
     * Découverte figée N6 : un point-virgule manquant émet
     * `ParsingErrorInsertToComplete` avec le JETON à insérer en argument 0
     * — l'action ne sort que si ce jeton EST un « ; » (les autres
     * insertions syntaxiques ne sont pas des points-virgules). La constante
     * `MissingSemiColon` (montages synthétiques) insère sans condition.
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic de point-virgule manquant.
     * @return l'action, ou null (jeton à insérer différent de « ; »).
     */
    internal fun pointVirguleMissing(source: String, diagnostic: Diagnostic): ActionCode? {
        val id = diagnostic.code?.toLongOrNull() ?: return null
        if (id == ID_INSERT_TO_COMPLETE && diagnostic.arguments.firstOrNull() != ";") return null
        val position = diagnostic.range.endOffset.coerceIn(0, source.length)
        return action(
            kind = "quickfix.semicolon",
            title = "Insérer le point-virgule manquant",
            edits = listOf(EditText(offset = position, length = 0, text = ";")),
            diagnostic = diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Déclaration locale inutilisée — « quickfix.remove.unused »
    // ------------------------------------------------------------------ //

    /**
     * Supprime la déclaration locale inutilisée (fiche 063 : « la
     * déclaration disparaît ; l'instruction suivante survit »).
     *
     * Trois gardes de prudence (fiche 063) :
     *  1. l'ID doit ÊTRE LocalVariableIsNeverUsed — les PARAMÈTRES
     *     (ArgumentIsNeverUsed) ne se suppriment pas, les membres privés ne
     *     relèvent pas du correcteur texte ;
     *  2. une parenthèse ouvrante rencontrée en remontant vers la borne
     *     précédente écarte la position (liste de paramètres, en-tête de
     *     for, lambda) ;
     *  3. une virgule de profondeur 0 dans l'instruction écarte la
     *     déclaration multi-fragments (« int a = 1, b = 2; » — risque de
     *     supprimer la variable sœur).
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic LocalVariableIsNeverUsed.
     * @return l'action, ou null (une garde s'est fermée).
     */
    internal fun removalDeclarationInutilise(source: String, diagnostic: Diagnostic): ActionCode? {
        if (diagnostic.code?.toLongOrNull() != ID_LOCAL_NEVER_USED) return null
        val start = AnalysisText.startInstruction(source, diagnostic.range.startOffset)
        if (start >= source.length) return null
        // Garde paramètre : parenthèse ouvrante entre la borne précédente
        // et la déclaration.
        val boundPrevious = positionBoundPrevious(source, start)
        if (AnalysisText.inParenthesesBefore(source, diagnostic.range.startOffset, boundPrevious)) return null
        val pointVirgule = AnalysisText.pointVirguleFollowing(source, start) ?: return null
        // Garde multi-fragments : virgule de profondeur 0 dans l'instruction.
        if (AnalysisText.virgulesDepthZero(source, start, pointVirgule) > 0) return null
        // La coupe : l'instruction ET son point-virgule ; le saut de ligne
        // qui suit immédiatement (blancs TAB/ESPACE seuls) est consommé si
        // la déclaration occupait seule sa fin de ligne.
        var end = pointVirgule + 1
        var i = end
        while (i < source.length && (source[i] == ' ' || source[i] == '\t')) i++
        if (i < source.length && source[i] == '\n') end = i + 1
        val name = diagnostic.arguments.firstOrNull() ?: source.substring(
            diagnostic.range.startOffset,
            diagnostic.range.endOffset.coerceAtMost(source.length),
        )
        return action(
            kind = "quickfix.remove.unused",
            title = "Supprimer la déclaration inutilisée $name",
            edits = listOf(EditText(offset = start, length = end - start, text = "")),
            diagnostic = diagnostic,
        )
    }

    /** La position de la borne précédente (« ; », « { » ou « } ») avant [debut]. */
    private fun positionBoundPrevious(source: String, start: Int): Int {
        var i = start - 1
        while (i >= 0) {
            val c = source[i]
            if (c == ';' || c == '{' || c == '}') return i
            i--
        }
        return 0
    }

    // ------------------------------------------------------------------ //
    // Entourage try-catch — « quickfix.surround.trycatch »
    // ------------------------------------------------------------------ //

    /**
     * Entoure l'instruction fautive d'un try-catch ciblant le type EXACT de
     * l'exception (fiche 063 : « un bloc try { … } catch
     * (FileNotFoundException e) { »).
     *
     * Le type exact vient de l'ARGUMENT STRUCTURÉ (arguments[0] — FQN de
     * l'exception, stable entre locales) ; l'import du type est AJOUTÉ si
     * le type est hors java.lang et pas déjà importé (insertion pure à
     * l'ancre d'import N7).
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic UnhandledException.
     * @return l'action, ou null (argument absent, instruction introuvable).
     */
    internal fun entourageTryCatch(source: String, diagnostic: Diagnostic): ActionCode? {
        val fqn = diagnostic.arguments.firstOrNull() ?: return null
        val start = AnalysisText.startInstruction(source, diagnostic.range.startOffset)
        if (start >= source.length) return null
        val pointVirgule = AnalysisText.pointVirguleFollowing(source, start) ?: return null
        val instruction = source.substring(start, pointVirgule + 1)
        val indentation = AnalysisText.indentation(source, start)
        val simple = simpleOf(fqn)
        val replacement = buildString {
            append("try {\n")
            append(indentation)
            append("    ")
            append(instruction)
            append('\n')
            append(indentation)
            append("} catch (")
            append(simple)
            append(" e) {\n")
            append(indentation)
            append('}')
        }
        val edits = ArrayList<EditText>()
        editsImport(source, fqn)?.let { edits.add(it) }
        edits.add(EditText(offset = start, length = pointVirgule + 1 - start, text = replacement))
        return action(
            kind = "quickfix.surround.trycatch",
            title = "Entourer avec try-catch ($simple)",
            edits = edits,
            diagnostic = diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Déclaration throws — « quickfix.declare.throws »
    // ------------------------------------------------------------------ //

    /**
     * Déclare `throws` sur la méthode englobante (fiche 063 : « void m(int
     * a) throws InterruptedException » — la clause suit DIRECTEMENT la
     * liste de paramètres ; une clause existante est COMPLÉTÉE : « throws
     * java.io.IOException, InterruptedException »).
     *
     * Le scan d'accolades traverse les blocs de contrôle (fiche 063 : « le
     * throws atterrit sur void m() throws …, jamais sur le if ») —
     * [ChercheurMethode.corpsEnglobant]. L'exception déclarée porte son nom
     * SIMPLE ; son import est ajouté si hors java.lang et pas déjà importé.
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic UnhandledException.
     * @return l'action, ou null (méthode introuvable, exception absente ou
     *   déjà déclarée).
     */
    internal fun declarationThrows(source: String, diagnostic: Diagnostic): ActionCode? {
        val fqn = diagnostic.arguments.firstOrNull() ?: return null
        val body = FinderMethod.bodyEnglobant(source, diagnostic.range.startOffset) ?: return null
        val between = source.substring(body.endParams, body.opening)
        if (containsThrows(between)) {
            // Clause existante : COMPLÉTER, jamais remplacer (fiche 063).
            if (exceptionsOfClause(between).any { it == simpleOf(fqn) || it == fqn }) return null
            var endList = body.opening
            while (endList > body.endParams && source[endList - 1].isWhitespace()) endList--
            val edits = ArrayList<EditText>()
            editsImport(source, fqn)?.let { edits.add(it) }
            edits.add(
                EditText(
                    offset = endList,
                    length = 0,
                    text = ", " + simpleOf(fqn),
                ),
            )
            return action(
                kind = "quickfix.declare.throws",
                title = "Déclarer throws ${simpleOf(fqn)}",
                edits = edits,
                diagnostic = diagnostic,
            )
        }
        // Pas de clause : la NOUVELLE clause suit directement la liste de
        // paramètres (fiche 063).
        val edits = ArrayList<EditText>()
        editsImport(source, fqn)?.let { edits.add(it) }
        edits.add(
            EditText(
                offset = body.endParams,
                length = 0,
                text = " throws " + simpleOf(fqn),
            ),
        )
        return action(
            kind = "quickfix.declare.throws",
            title = "Déclarer throws ${simpleOf(fqn)}",
            edits = edits,
            diagnostic = diagnostic,
        )
    }

    /** Vrai ssi le texte entre parenthèses et accolade porte une clause « throws ». */
    private fun containsThrows(between: String): Boolean =
        between.trim().startsWith("throws")

    /** Les noms d'exceptions (simples ou FQN) d'une clause throws existante. */
    private fun exceptionsOfClause(between: String): List<String> =
        between.trim().removePrefix("throws").trim()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    // ------------------------------------------------------------------ //
    // Insertion de cast — « quickfix.cast »
    // ------------------------------------------------------------------ //

    /**
     * Insère le cast vers le type ATTENDU (fiche 063 : « (String) o — le
     * cast cible le type ATTENDU (deuxième argument du diagnostic), pas le
     * type source » — message ecj « cannot convert from {0} to {1} »).
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic TypeMismatch.
     * @return l'action, ou null (arguments absents).
     */
    internal fun insertionCast(source: String, diagnostic: Diagnostic): ActionCode? {
        if (diagnostic.arguments.size < 2) return null
        val attendu = diagnostic.arguments[1]
        val position = diagnostic.range.startOffset.coerceIn(0, source.length)
        val edits = ArrayList<EditText>()
        editsImport(source, attendu)?.let { edits.add(it) }
        edits.add(
            EditText(
                offset = position,
                length = 0,
                text = "(" + simpleOf(attendu) + ") ",
            ),
        )
        return action(
            kind = "quickfix.cast",
            title = "Insérer un cast vers ${simpleOf(attendu)}",
            edits = edits,
            diagnostic = diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Candidats d'import — « quickfix.import.fqn »
    // ------------------------------------------------------------------ //

    /**
     * Les candidats d'import depuis l'index des noms (fiche 063 : « au
     * moins 1 action quickfix.import.fqn ; au moins un titre contenant le
     * FQN ; CHAQUE action porte EXACTEMENT 1 édition — insertion PURE
     * (début = fin) d'un texte commençant par « import » et finissant par
     * « ;\n » »).
     *
     * Gardes verrouillées (fiche 063) : seuls les noms ressemblant à des
     * TYPES (initiale MAJUSCULE) reçoivent des candidats ; java.lang n'est
     * JAMAIS proposé ; un FQCN déjà importé (ligne d'import exacte) n'est
     * pas reproposé — un HOMONYME du classpath reste légitimement proposable.
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic UndefinedType.
     * @param fqns les FQCN candidats de l'index (déjà filtrés `$`).
     * @return les actions (0 à N), triées par FQCN.
     */
    internal fun candidatesImport(source: String, diagnostic: Diagnostic, fqns: List<String>): List<ActionCode> {
        if (diagnostic.code?.toLongOrNull() != ID_UNDEFINED_TYPE) return emptyList()
        val name = diagnostic.arguments.firstOrNull() ?: return emptyList()
        if (name.isEmpty() || !name[0].isUpperCase()) return emptyList()
        val ancre = AncreImport.ancre(source)
        return fqns
            .filter { fqcn -> pkgOf(fqcn) != "java.lang" }
            .filter { fqcn -> !dejaImported(source, fqcn) }
            .sorted()
            .map { fqcn ->
                action(
                    kind = "quickfix.import.fqn",
                    title = "Importer $name ($fqcn)",
                    edits = listOf(
                        EditText(offset = ancre, length = 0, text = "import $fqcn;\n"),
                    ),
                    diagnostic = diagnostic,
                )
            }
            .filterNotNull()
    }

    // ------------------------------------------------------------------ //
    // Outils partagés
    // ------------------------------------------------------------------ //

    /**
     * La fabrique d'action du paquet : le GARDIEN du contrat « aucune
     * action sans édits » (fiche 063) — une liste d'éditions vide ou nulle
     * rend NULL, l'action coquille vide ne sort jamais.
     */
    internal fun action(
        kind: String,
        title: String,
        edits: List<EditText>?,
        diagnostic: Diagnostic?,
    ): ActionCode? {
        if (edits.isNullOrEmpty()) return null
        return ActionCode(
            kind = kind,
            title = title,
            commande = ModCommande.EditsText(edits.sortedBy { it.offset }),
            diagnostic = diagnostic,
        )
    }

    /**
     * L'édition d'import d'un FQN (insertion PURE à l'ancre N7) — null si
     * le type est java.lang (implicitement importé) ou déjà importé.
     */
    internal fun editsImport(source: String, fqn: String): EditText? {
        if (pkgOf(fqn) == "java.lang") return null
        if (dejaImported(source, fqn)) return null
        return EditText(
            offset = AncreImport.ancre(source),
            length = 0,
            text = "import $fqn;\n",
        )
    }

    /** Vrai ssi la source porte DÉJÀ la ligne d'import exacte du FQN. */
    internal fun dejaImported(source: String, fqn: String): Boolean {
        for (line in source.lineSequence()) {
            val pliee = line.trim()
            if (pliee == "import $fqn;") return true
        }
        return false
    }

    /** Le nom simple d'un FQN (le segment après le dernier point). */
    internal fun simpleOf(fqn: String): String = fqn.substringAfterLast('.')

    /** Le paquet d'un FQN (vide si pas de point). */
    internal fun pkgOf(fqn: String): String =
        if (fqn.contains('.')) fqn.substringBeforeLast('.') else ""
}
