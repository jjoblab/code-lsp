package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.tools.EditText

/**
 * Le correcteur « Créer la variable locale » (vague V-A — écart G-014,
 * complément du banc P5) : un nom non résolu en POSITION DE VARIABLE
 * (`UnresolvedVariable` ecj) reçoit une déclaration locale typée par le
 * CONTEXTE — le banc P5 a mesuré l'absence totale d'action sur
 * `return inconnue` (fixture sans action) : le catalogue 7 familles ne
 * couvrait pas la création de variable.
 *
 * **Ce que le correcteur fait** (borné, honnête) :
 *  - déclare `Type nom = <défaut>;` en TÊTE du corps de la méthode
 *    englobante (couvre tous les usages du corps, jamais seulement
 *    l'occurrence corrigée) ;
 *  - type par le contexte : `return nom` → type de retour de la méthode
 *    englobante ; `Type x = … nom …` → type déclaré à gauche ; sinon
 *    `Object` (repli générique) ;
 *  - valeur par défaut du type : `false` (boolean), `0` (primitifs), `null`
 *    (références) — jamais une locale non initialisée (erreur de flux) ;
 *  - TERMINE l'instruction hôte par `;` si elle est non terminée (frappe
 *    interrompue : `return inconnue` sans point-virgule) — uniquement sur
 *    instruction SIMPLE (jamais dans une construction de contrôle).
 *
 * **Ce qu'il ne fait pas** (limites documentées) : pas de création de champ
 * ni de paramètre (familles futures, vagues V-C/V-D) ; pas de résolution du
 * type attendu en position d'argument (repli `Object`) ; un nom en position
 * de TYPE (`UndefinedType`) relève des candidats d'import (fiche 063), pas
 * d'ici ; la déclaration en tête de corps est volontairement APRÈS
 * l'accolade ouvrante — un usage dans une classe anonyme imbriquée reste
 * hors de portée de la locale (sémantique Java).
 */
internal object FixerCreationVariable {

    /** L'ID ecj d'UnresolvedVariable (« x cannot be resolved to a variable »). */
    private const val ID_UNRESOLVED_VARIABLE: Long = 33554515L

    /** Mots-clés amorce d'une construction de CONTRÔLE (jamais une instruction simple). */
    private val WORDS_KEYS_CONTROL = setOf(
        "if", "for", "while", "switch", "catch", "do", "else", "try", "synchronized", "new", "throw", "assert",
    )

    /**
     * Construit la déclaration locale pour un nom non résolu en position de
     * variable.
     *
     * @param source le texte Java complet.
     * @param diagnostic le diagnostic UnresolvedVariable RÉEL du moteur (la
     *   plage couvre le JETON du nom).
     * @return l'action « quickfix.create.variable », ou null (nom qualifié,
     *   hors méthode, instruction non analysable).
     */
    internal fun creationVariable(source: String, diagnostic: Diagnostic): ActionCode? {
        if (diagnostic.code?.removePrefix("ecj:")?.toLongOrNull() != ID_UNRESOLVED_VARIABLE) return null
        val endName = diagnostic.range.endOffset.coerceIn(0, source.length)
        val startName = diagnostic.range.startOffset.coerceIn(0, endName)
        val name = source.substring(startName, endName)
        if (name.isEmpty() || !name[0].isJavaIdentifierStart()) return null

        // Garde « nom qualifié » : un point avant le nom (récepteur, paquet)
        // écarte la création — ce n'est pas une locale manquante.
        var k = startName - 1
        while (k >= 0 && source[k].isWhitespace()) k--
        if (k >= 0 && source[k] == '.') return null

        // La méthode englobante du site (la locale vit dans son corps).
        val body = FinderMethod.bodyEnglobant(source, startName) ?: return null

        // Le contexte typé : instruction hôte depuis son début.
        val start = AnalysisText.startInstruction(source, startName)
        val beforeName = source.substring(start, startName)
        val type = typeContextual(beforeName, body)

        val edits = ArrayList<EditText>()
        // (1) Déclaration en tête du corps : couvre tous les usages du corps.
        val indentation = AnalysisText.indentation(source, body.opening)
        edits.add(
            EditText(
                offset = body.opening + 1,
                length = 0,
                text = "\n$indentation    $type $name = ${valuePerDefaut(type)};",
            ),
        )
        // (2) Point-virgule manquant de l'instruction hôte (frappe
        // interrompue) — sur instruction SIMPLE seulement.
        terminaisonMissing(source, start, endName, beforeName)?.let { edits.add(it) }

        return FixersText.action(
            kind = "quickfix.create.variable",
            title = "Créer la variable locale $name",
            edits = edits,
            diagnostic = diagnostic,
        )
    }

    /**
     * Le type contextuel de la variable : `return` → type de retour déclaré
     * de la méthode englobante ; `Type x =` → type déclaré ; sinon `Object`.
     *
     * @param avantNom le texte de l'instruction avant le nom.
     * @param corps la méthode englobante du site.
     * @return le type de la déclaration créée.
     */
    private fun typeContextual(beforeName: String, body: BodyMethod): String {
        val primer = beforeName.trim()
        if (primer == "return") {
            val type = body.typeResult
            if (!type.isNullOrEmpty() && type != "void") return type
        }
        val assignment = Regex("^([A-Za-z_$][A-Za-z0-9_$.]*(?:<[^=]*>)?(?:\\s*\\[\\s*\\])*)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s*=\\s*$")
            .find(primer)
        if (assignment != null && assignment.groupValues[1] != "var") return assignment.groupValues[1]
        return "Object"
    }

    /**
     * La valeur par défaut compilable d'un type : `false` pour boolean, `0`
     * pour les autres primitifs, `null` pour les références (jamais une
     * locale nue — l'analyse de flux exigerait une initialisation).
     *
     * @param type le type de la déclaration.
     * @return le littéral par défaut.
     */
    private fun valuePerDefaut(type: String): String = when (type) {
        "boolean" -> "false"
        "byte", "short", "int", "long", "char", "float", "double" -> "0"
        else -> "null"
    }

    /**
     * L'édition de terminaison `;` de l'instruction hôte si elle est NON
     * TERMINÉE — null si elle l'est déjà ou si le contexte ne permet pas une
     * insertion sûre.
     *
     * La borne de l'instruction : premier `;`, `{` ou `}` à profondeur 0
     * après le nom (chaînes et commentaires sautés). `;` → terminée. `{`/`}`
     * → non terminée : le `;` s'insère APRÈS le dernier caractère non blanc
     * avant la borne — SAUF si l'instruction amorce une construction de
     * contrôle (if, for…) ou vit dans une parenthèse encore ouverte :
     * l'insertion y serait une corruption, le correcteur s'abstient.
     *
     * @param source le texte Java complet.
     * @param debut le début de l'instruction hôte.
     * @param finNom la fin du nom non résolu.
     * @param avantNom le texte de l'instruction avant le nom.
     * @return l'édition d'insertion du `;`, ou null.
     */
    private fun terminaisonMissing(source: String, start: Int, endName: Int, beforeName: String): EditText? {
        // Instruction de contrôle ou parenthèse ouverte : jamais de `;` forcé.
        if (beforeName.trim().split(Regex("\\s+")).firstOrNull() in WORDS_KEYS_CONTROL) return null
        var depth = 0
        var i = endName
        var bound = -1
        bound@ while (i < source.length) {
            when (val c = source[i]) {
                '/' -> if (i + 1 < source.length && source[i + 1] == '/') {
                    val end = source.indexOf('\n', i)
                    i = if (end < 0) source.length else end
                    continue@bound
                } else if (i + 1 < source.length && source[i + 1] == '*') {
                    val end = source.indexOf("*/", i + 2)
                    i = if (end < 0) source.length else end + 2
                    continue@bound
                }
                '"' -> {
                    val end = endOfChain(source, i)
                    i = end
                    continue@bound
                }
                '\'' -> {
                    val end = endOfCaractere(source, i)
                    i = end
                    continue@bound
                }
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth == 0) {
                    bound = i
                    break
                } else {
                    depth--
                }
                ';' -> if (depth == 0) {
                    bound = i
                    break
                }
            }
            i++
        }
        if (bound < 0 || source[bound] == ';') return null // déjà terminée (ou EOF sans borne : abstention)
        // Dernier caractère non blanc de l'instruction : le `;` va juste après.
        var last = bound - 1
        while (last >= start && source[last].isWhitespace()) last--
        if (last < start) return null
        return EditText(offset = last + 1, length = 0, text = ";")
    }

    /** La fin d'un littéral de chaîne (guillemet ouvrant en [debut], rendue APRÈS le fermant). */
    private fun endOfChain(source: String, start: Int): Int {
        var i = start + 1
        while (i < source.length) {
            when (source[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                '\n' -> return i
                else -> i++
            }
        }
        return i
    }

    /** La fin d'un littéral de caractère (apostrophe ouvrante en [debut]). */
    private fun endOfCaractere(source: String, start: Int): Int {
        var i = start + 1
        while (i < source.length) {
            when (source[i]) {
                '\\' -> i += 2
                '\'' -> return i + 1
                '\n' -> return i
                else -> i++
            }
        }
        return i
    }
}
