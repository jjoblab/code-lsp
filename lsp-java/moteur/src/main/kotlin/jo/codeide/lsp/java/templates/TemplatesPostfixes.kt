package jo.codeide.lsp.java.templates

import jo.codeide.lsp.java.tools.EditText

/**
 * Un gabarit postfixe PROPOSÉ (étage N7 — cahier fiche 029) : l'item et
 * ses éditions additionnelles, exprimées en offsets de la source
 * ORIGINALE — elles ne chevauchent JAMAIS la plage principale de l'item
 * (la clé remplacée par le snippet).
 *
 * @property cle la clé postfixe (`sout`, `var`, `opt`…).
 * @property extrait le snippet inséré.
 * @property editions les éditions additionnelles : suppression du
 *   récepteur (et de son point), insertion d'import le cas échéant.
 * @property pertinence la pertinence contractuelle (clé exacte).
 */
public data class ItemPostfixe(
    public val key: String,
    public val extracted: String,
    public val edits: List<EditText>,
    public val relevance: Int,
)

/**
 * Gabarits postfixes v1.3.0 (étage N7 — cahier fiche 029) : `expr.var`,
 * `.sout`, `.opt`, `.if`, `.cast`… La conscience de type se joue SANS
 * binding d'abord (prédicats : toute valeur, référence, booléen) puis
 * AVEC binding à l'intégration moteur : une template ne sort jamais là où
 * elle ne compilerait pas.
 */
public object TemplatesPostfixes {

    /** Pertinence d'une postfixe (clé exacte). */
    public const val RELEVANCE: Int = 2500

    /** Les types primitifs — une postfixe de référence ne s'y propose pas. */
    private val PRIMITIFS: Set<String> = setOf(
        "boolean", "byte", "short", "int", "long", "char", "float", "double", "void",
    )

    /**
     * Scanne le RÉCEPTEUR d'une postfixe : l'expression entière AVANT le
     * point porteur de la clé (fiche 029 — « list », « foo() », « arr[i] »,
     * « a.b().c » avant le DERNIER point, « "texte" » guillemets compris).
     *
     * Le balayage arrière traverse les groupements appariés (parenthèses,
     * crochets, accolades) et les points de chaînage qualifiés ; il
     * s'arrête au début de la source, sur un blanc, ou sur un délimiteur
     * d'énoncé (`;`, `,`, `=`, `:`) — les accolades ouvrantes et
     * parenthèses ouvrantes NON appariées bornent l'expression.
     *
     * @param source le texte source complet (ou l'extrait de test).
     * @param debutCle l'offset du premier caractère de la clé.
     * @return la plage du récepteur, ou null (pas de point, expression vide).
     */
    public fun scannerReceiver(source: String, startKey: Int): IntRange? {
        if (startKey <= 1) return null
        // Le point porteur de la clé précède immédiatement la clé.
        if (source[startKey - 1] != '.') return null
        var i = startKey - 2
        // Littéral de chaîne en récepteur : remonter jusqu'au guillemet ouvrant.
        if (i >= 0 && source[i] == '"') {
            var j = i - 1
            while (j >= 0) {
                if (source[j] == '"' && (j == 0 || source[j - 1] != '\\')) return j..i
                j--
            }
            return null
        }
        var depth = 0
        val start = i
        while (i >= 0) {
            val c = source[i]
            when {
                c == ')' || c == ']' || c == '}' -> depth++

                c == '(' || c == '[' || c == '{' -> {
                    depth--
                    // Une ouvrante non appariée BORNE l'expression (argument,
                    // corps, indice).
                    if (depth < 0) return if (i == start) null else (i + 1)..start
                }

                c.isWhitespace() && depth == 0 -> return if (i == start) null else (i + 1)..start

                c == ';' || c == ',' || c == '=' || c == ':' -> {
                    if (depth == 0) return if (i == start) null else (i + 1)..start
                }
            }
            i--
        }
        return 0..start
    }

    /**
     * Gabarits postfixes applicables à `recepteur.cle`.
     *
     * Prédicats de conscience de type (fiche 029) : sans type résolu, seules
     * les postfixes TOUTE VALEUR sortent (`sout`, `var`, `cast`) — `opt`
     * exige une référence résolue, `if` un booléen ; une template ne sort
     * jamais là où elle ne compilerait pas.
     *
     * @param source la source (pour l'ancre d'import des postfixes importeuses).
     * @param debutCle l'offset de la clé dans la source.
     * @param cle la clé postfixe tapée après le point.
     * @param typeResolu le nom du type résolu du récepteur (null = non résolu).
     * @return les items applicables (souvent 0 ou 1).
     */
    public fun itemsFor(source: String, startKey: Int, key: String, typeResolved: String?): List<ItemPostfixe> {
        val receiver = scannerReceiver(source, startKey) ?: return emptyList()
        val textReceiver = source.substring(receiver.first, receiver.last + 1)
        if (textReceiver.isEmpty()) return emptyList()
        val removal = EditText(receiver.first, startKey - receiver.first, "")
        val isBooleen = typeResolved == "boolean"
        val isReference = typeResolved != null && typeResolved !in PRIMITIFS
        val typeDisplayable = typeResolved?.let { nameDisplayable(it) }
        val nameDerived = nameDerived(typeDisplayable ?: textReceiver)

        val items = ArrayList<ItemPostfixe>()
        when (key) {
            "sout" -> items.add(
                ItemPostfixe(key, "System.out.println($textReceiver);\$0", listOf(removal), RELEVANCE),
            )

            "var" -> {
                val extracted = if (typeDisplayable != null) {
                    "$typeDisplayable \${1:$nameDerived} = $textReceiver;\$0"
                } else {
                    "var \${1:$nameDerived} = $textReceiver;\$0"
                }
                items.add(ItemPostfixe(key, extracted, listOf(removal), RELEVANCE))
            }

            "cast" -> items.add(
                ItemPostfixe(key, "(\${1:$nameDerived}) $textReceiver\$0", listOf(removal), RELEVANCE),
            )

            "opt" -> if (isReference) {
                val ancre = AncreImport.ancre(source)
                val import = EditText(ancre, 0, "import java.util.Optional;\n")
                items.add(
                    ItemPostfixe(key, "Optional.ofNullable($textReceiver)\$0", listOf(removal, import), RELEVANCE),
                )
            }

            "if" -> if (isBooleen) {
                items.add(
                    ItemPostfixe(key, "if ($textReceiver) {\n    \$0\n}", listOf(removal), RELEVANCE),
                )
            }

            // CHANTIER F (14/11/2026) — catalogue étendu, miroir des
            // postfixes Java d'IntelliJ. Chaque garde reste TYPAÉE : une
            // template ne sort jamais là où elle ne compilerait pas.
            "while" -> if (isBooleen) {
                items.add(
                    ItemPostfixe(key, "while ($textReceiver) {\n    \$0\n}", listOf(removal), RELEVANCE),
                )
            }

            "notnull" -> if (isReference) {
                items.add(
                    ItemPostfixe(key, "if ($textReceiver != null) {\n    \$0\n}", listOf(removal), RELEVANCE),
                )
            }

            "null" -> if (isReference) {
                items.add(
                    ItemPostfixe(key, "if ($textReceiver == null) {\n    \$0\n}", listOf(removal), RELEVANCE),
                )
            }

            "syserr" -> items.add(
                ItemPostfixe(key, "System.err.println($textReceiver);\$0", listOf(removal), RELEVANCE),
            )

            "return" -> items.add(
                ItemPostfixe(key, "return $textReceiver;\$0", listOf(removal), RELEVANCE),
            )

            "assert" -> items.add(
                ItemPostfixe(key, "assert $textReceiver;\$0", listOf(removal), RELEVANCE),
            )

            "throw" -> if (typeResolved != null && (typeResolved.endsWith("Throwable") || typeResolved.endsWith("Exception") || typeResolved.endsWith("Error"))) {
                items.add(
                    ItemPostfixe(key, "throw new ${'$'}{1:$typeResolved}(\$0);", listOf(removal), RELEVANCE),
                )
            }

            "for" -> if (isReference || typeResolved == null) {
                // Tableau T[] ou Iterable : la forme renforcée compile dans
                // les deux cas ; type inconnu = garde souple (la complétion
                // ne disparaît pas sur code en cours de frappe).
                val nameElement = nameDerived(typeDisplayable ?: textReceiver).let {
                    if (it.endsWith("s")) it.dropLast(1) else it
                }
                items.add(
                    ItemPostfixe(key, "for (${'$'}{1:$nameElement} : $textReceiver) {\n    \$0\n}", listOf(removal), RELEVANCE),
                )
            }
        }
        return items
    }

    /** Nom dérivé : première lettre minuscule du type (ou du récepteur). */
    private fun nameDerived(text: String): String {
        val name = text.substringAfterLast('.').trim('\"')
        if (name.isEmpty()) return "valeur"
        return name[0].lowercaseChar() + name.substring(1)
    }

    /** Nom affichable d'un type : segments de paquet retirés (`java.lang.String` → `String`). */
    private fun nameDisplayable(type: String): String =
        type.replace(Regex("([a-zA-Z_$][\\w$]*\\.)+([a-zA-Z_$][\\w$]*)"), "$2")
}
