package jo.codeide.lsp.java.templates

/**
 * Un gabarit vivant (live template — étage N7, cahier fiche 029) : une
 * expansion d'instruction déclenchée par une clé tapée en position
 * d'INSTRUCTION.
 *
 * @property cle la clé de déclenchement (`sout`, `fori`…).
 * @property extrait le snippet inséré — tab stops `${1:nom}` liés et `$0`
 *   final (contrat snippet LSP).
 */
public data class TemplateLive(
    public val key: String,
    public val extracted: String,
)

/**
 * Un gabarit vivant PROPOSÉ : le gabarit et sa pertinence contractuelle.
 *
 * @property gabarit le gabarit proposé.
 * @property pertinence 2500 pour une clé EXACTE (en tête de liste),
 *   100 pour une clé partielle (discrète) — hiérarchie du cahier : les
 *   gabarits ne doivent pas écraser les items ordinaires sauf
 *   correspondance exacte.
 */
public data class ItemLive(
    public val template: TemplateLive,
    public val relevance: Int,
)

/**
 * Gabarits vivants v1.3.0 (étage N7 — cahier fiche 029) : `sout`, `soutv`,
 * `souf`, `fori`, `try`… servis UNIQUEMENT en position d'instruction et
 * JAMAIS en position d'expression.
 */
public object TemplatesLive {

    /** Pertinence d'une clé exacte — domine la liste de complétion. */
    public const val RELEVANCE_EXACT: Int = 2500

    /** Pertinence d'une clé partielle — reste discrète. */
    public const val RELEVANCE_PARTIAL: Int = 100

    /** Le catalogue (clé → snippet). CHANTIER G (14/11/2026) : étendu aux
     *  gabarits vivants Java standard d'IntelliJ (psvm/main, serr, ifn,
     *  inn, St, inst, lazy…) — servis UNIQUEMENT en position
     *  d'instruction (garde inchangée). */
    private val CATALOG: List<TemplateLive> = listOf(
        TemplateLive("sout", "System.out.println(\$0);"),
        TemplateLive("soutv", "System.out.println(\"${'$'}{1:var} = \" + ${'$'}{1:var});"),
        TemplateLive("souf", "System.out.printf(\$0);"),
        TemplateLive("fori", "for (int ${'$'}{1:i} = 0; ${'$'}{1:i} < ${'$'}{2:max}; ${'$'}{1:i}++) {\n    \$0\n}"),
        TemplateLive("try", "try {\n    \$0\n} catch (${'$'}{1:Exception} ${'$'}{2:e}) {\n}"),
        // Chantier G — l'extension miroir IntelliJ (live templates Java).
        TemplateLive("psvm", "public static void main(String[] args) {\n    \$0\n}"),
        TemplateLive("main", "public static void main(String[] args) {\n    \$0\n}"),
        TemplateLive("serr", "System.err.println(\$0);"),
        TemplateLive("ifn", "if (${'$'}{1:var} == null) {\n    \$0\n}"),
        TemplateLive("inn", "if (${'$'}{1:var} != null) {\n    \$0\n}"),
        TemplateLive("St", "String ${'$'}{1:var} = \"\$0\";"),
        TemplateLive("inst", "if (${'$'}{1:obj} instanceof ${'$'}{2:Type}) {\n    \$0\n}"),
        TemplateLive("iter", "for (${'$'}{1:Type} ${'$'}{2:elem} : ${'$'}{3:collection}) {\n    \$0\n}"),
        TemplateLive("itar", "for (int ${'$'}{1:i} = 0; ${'$'}{1:i} < ${'$'}{2:array}.length; ${'$'}{1:i}++) {\n    \$0\n}"),
        TemplateLive("thr", "throw new \$0;"),
    )

    /**
     * Gabarits correspondant à un préfixe tapé.
     *
     * @param prefixe le préfixe (null ou vide → AUCUN gabarit : pas
     *   d'inondation du popup à préfixe nu — comportement contractuel).
     * @return les gabarits proposés, la clé exacte EN TÊTE.
     */
    public fun itemsFor(prefix: String?): List<ItemLive> {
        if (prefix.isNullOrEmpty()) return emptyList()
        val exactes = ArrayList<ItemLive>()
        val partielles = ArrayList<ItemLive>()
        for (template in CATALOG) {
            when {
                template.key == prefix -> exactes.add(ItemLive(template, RELEVANCE_EXACT))
                template.key.startsWith(prefix) -> partielles.add(ItemLive(template, RELEVANCE_PARTIAL))
            }
        }
        return exactes + partielles.sortedBy { it.template.key }
    }

    /**
     * Garde textuelle de position d'instruction (fiche 029) : vraie ssi le
     * mot qui précède la clé (blancs remontés, sauts de ligne compris)
     * termine un énoncé — début de fichier, `;`, `{` ou `}`. Après `=`,
     * dans des arguments (`(`), après un point (`.`) : position
     * d'EXPRESSION — les gabarits d'instruction n'y sortent jamais.
     *
     * @param source le texte source complet.
     * @param debutCle l'offset du premier caractère de la clé.
     * @return vrai ssi la clé vit en position d'instruction.
     */
    public fun isPositionInstruction(source: String, startKey: Int): Boolean {
        var i = startKey - 1
        while (i >= 0 && source[i].isWhitespace()) i--
        if (i < 0) return true
        return when (source[i]) {
            ';', '{', '}' -> true
            else -> false
        }
    }
}
