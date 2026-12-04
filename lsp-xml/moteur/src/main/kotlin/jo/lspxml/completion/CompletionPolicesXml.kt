package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.context.Context

/**
 * Complétion du genre POLICE (XP12, plan de stabilisation LSP §3.3
 * S2 — « genres étendus ») : familles de polices
 * (`res/font/nom.xml`) — racine `font-family`, enfant `font`
 * (polices locales : `android:font`, `fontStyle`, `fontWeight`) ;
 * famille TÉLÉCHARGEABLE (Google Fonts) via les attributs
 * `app:fontProvider*` sur la racine.
 *
 * Catalogue FIXE par la documentation (motif XE5). Conservateur
 * (X4) : parent inconnu = silence.
 */
internal object CompletionPolicesXml {
    /** Balises d'une famille de polices (nom → détail). */
    private val BALISES: Map<String, String> =
        mapOf(
            "font-family" to "racine de famille (locale ou téléchargeable)",
            "font" to "police de la famille (font, fontStyle, fontWeight)",
        )

    /** Enfants ADMISSIBLES selon le parent (null = racine du fichier). */
    private val CHILDREN: Map<String, List<String>> =
        mapOf(
            "font-family" to listOf("font"),
        )

    /** Attributs PAR BALISE (nom complet → détail court). */
    private val ATTRIBUTES: Map<String, List<Pair<String, String>>> =
        mapOf(
            "font-family" to listOf(
                "app:fontProviderAuthority" to "autorité du fournisseur (téléchargeable)",
                "app:fontProviderPackage" to "paquet du fournisseur",
                "app:fontProviderQuery" to "requête (nom de famille)",
                "app:fontProviderCerts" to "certificats (@array/…)",
                "app:fontProviderSystemFontFamily" to "famille système (API 34)",
            ),
            "font" to listOf(
                "android:font" to "fichier de police (@font/…, @raw/…)",
                "android:fontStyle" to "style : normal, italic",
                "android:fontWeight" to "graisse (100–900, centaines)",
                "android:tint" to "teinte (@color/…)",
                "android:fontVariationSettings" to "axes variables (API 26)",
            ),
        )

    /** Énumérations des attributs CONNUS (nom local → valeurs). */
    private val ENUMERATIONS: Map<String, List<String>> =
        mapOf(
            "fontStyle" to listOf("normal", "italic"),
            "fontWeight" to listOf("100", "200", "300", "400", "500", "600", "700", "800", "900"),
        )

    /**
     * Complétion du NOM DE BALISE — `font-family` en racine, `font`
     * sous la famille (X4 : autre parent = silence).
     */
    internal fun balises(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val parent = context.parent
        val admissibles =
            when {
                parent == null -> listOf("font-family")

                CHILDREN.containsKey(parent.name) -> CHILDREN.getValue(parent.name)

                else -> return emptyList()
            }
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in admissibles) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.BALISE,
                        detail = BALISES[name],
                        textTri = RankingXml.keyTri(RankingXml.rankBalise(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /**
     * Complétion du NOM D'ATTRIBUT — PAR BALISE, déclarations xmlns:
     * en frappe de préfixe.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les RÉGIMES distincts (xmlns en frappe, balise inconnue) —
     * chacun porte sa décision de silence X4.
     */
    @Suppress("ReturnCount")
    internal fun attributes(context: Context.NameAttribute): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        if (CompletionXml.frappeOfDeclarationXmlns(prefix)) {
            return CompletionXml.attributesXmlns(prefix)
        }
        val element = context.element ?: return emptyList()
        val candidates = ATTRIBUTES[element.name] ?: return emptyList()
        val proposals = mutableListOf<ProposalCompletionXml>()
        for ((name, detail) in candidates) {
            if (CompletionXml.mappingPrefix(prefix, name)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.ATTRIBUTE,
                        detail = detail,
                        textTri = RankingXml.keyTri(RankingXml.rankAttribute(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /** Complétion de VALEUR — énumérations de police connues. */
    internal fun values(context: Context.Value): List<ProposalCompletionXml> {
        val values = ENUMERATIONS[context.attribute.substringAfter(':')] ?: return emptyList()
        val prefix = context.prefixTape
        return values
            .filter { prefix.isEmpty() || it.startsWith(prefix) }
            .map { name ->
                ProposalCompletionXml(
                    label = name,
                    kind = KindCompletionXml.VALUE_ENUM,
                    detail = "enum",
                    textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, name),
                )
            }
    }
}
