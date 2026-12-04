package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.context.Context
import jo.lspxml.parse.XmlElement

/**
 * Complétion par CONTRIBUTEURS (XE2, LSP_XML.md §4.1 « completion », §4.3
 * — motif projet tiers de référence : la connaissance Android vit dans le catalogue
 * plateforme, pas dans le scanner) — le scanner de contexte a déjà
 * tranché LA zone ; ici on fusionne les candidats et on CLASSE
 * (contexte + fréquence SDK + préfixe, risque §7 « complétion bruyante »
 * — le scoreur vit dans [ClassementXml]).
 *
 * Conservateur (X4) : ce que le catalogue ne prouve pas n'apparaît pas —
 * jamais de candidat inventé.
 */
public object CompletionXml {
    /**
     * Styleables TOUJOURS admissibles sur un élément de layout : les
     * paramètres de mise en page du gonfleur (ViewGroup_Layout =
     * width/height, ViewGroup_MarginLayout = marges).
     */
    private val STYLEABLES_LAYOUT_UNIVERSAUX: List<String> =
        listOf("ViewGroup_Layout", "ViewGroup_MarginLayout")

    /**
     * Balises SPÉCIALES d'un layout (hors classes de vues — le gonfleur
     * les connaît, le catalogue ne les porte pas) — EXPOSÉES aux règles
     * (garde « balise inconnue » X4 : jamais signalées).
     */
    internal val BALISES_SPECIALES_NAMES: Set<String> =
        setOf(
            "merge", "include", "fragment", "requestFocus",
        )

    /**
     * Attributs `tools:` usuels (espaces de noms outils — fixés par la
     * documentation, pas par le catalogue).
     */
    private val ATTRIBUTES_TOOLS: List<String> =
        listOf(
            "tools:ignore", "tools:targetApi", "tools:visibility",
            "tools:context", "tools:showIn", "tools:layout",
            "tools:replace", "tools:keep", "tools:remove",
        )

    /** Longueur du mot-clé `xmlns` (garde de frappe symétrique). */
    internal const val LENGTH_XMLNS: Int = 5

    /**
     * Le préfixe tapé est-il une frappe de DÉCLARATION xmlns (x…, xmln,
     * xmlns, xmlns:…) ? — garde SYMÉTRIQUE (le préfixe peut être PLUS
     * COURT que « xmlns »), partagée avec drawables/menus (XE5).
     */
    internal fun frappeOfDeclarationXmlns(prefix: String): Boolean =
        prefix.isNotEmpty() &&
            (prefix.length <= LENGTH_XMLNS && "xmlns".startsWith(prefix) ||
                prefix.startsWith("xmlns"))

    /** Détails des balises spéciales (BALISES_SPECIALES_NOMS). */
    private val DETAILS_SPECIALES: Map<String, String> =
        mapOf(
            "merge" to "racine de fusion (le gonfleur insère les enfants directement)",
            "include" to "inclusion d'un autre layout (@layout/…)",
            "fragment" to "fragment android.app (class/name)",
            "requestFocus" to "prise de focus initiale de l'élément parent",
        )

    /**
     * Complétion du NOM DE BALISE — toutes les vues du catalogue
     * (XE2 : « tous les View/ViewGroup du SDK + balises spéciales si
     * le parent l'admet » — le filtrage par parent suit les retours).
     *
     * @param contexte zone (préfixe tapé, parent).
     * @param catalogue catalogue plateforme (`null` : liste VIDE — la
     *        complétion balise SANS catalogue serait du bruit inventé).
     */
    public fun balises(
        context: Context.NameOfBalise,
        catalog: CatalogPlateforme?,
    ): List<ProposalCompletionXml> {
        if (catalog == null) return emptyList()
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for ((name, balise) in catalog.balises) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.BALISE,
                        detail = balise.fqcn,
                        textTri = RankingXml.keyTri(RankingXml.rankBalise(name), name),
                    ),
                )
            }
        }
        for (name in BALISES_SPECIALES_NAMES) {
            val detail = DETAILS_SPECIALES[name] ?: ""
            val visible =
                (prefix.isEmpty() || name.startsWith(prefix)) &&
                    !catalog.balises.containsKey(name)
            if (visible) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.BALISE,
                        detail = detail,
                        textTri = RankingXml.keyTri(RankingXml.rankBalise(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /**
     * Complétion du NOM D'ATTRIBUT — styleable de l'élément (chaîne de
     * super-classes), paramètres de mise en page du PARENT (sémantique
     * Android : `layout_*` appartient au parent), `tools:` fixes et
     * déclarations `xmlns:` en frappe de préfixe.
     *
     * @param contexte zone (préfixe tapé, élément porteur).
     * @param catalogue catalogue plateforme (`null` : tools/xmlns seuls).
     */
    public fun attributes(
        context: Context.NameAttribute,
        catalog: CatalogPlateforme?,
    ): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        // Préfixe xmlns en frappe (x…, xmln, xmlns, xmlns:…) : proposer
        // les déclarations utiles — la garde est SYMÉTRIQUE (le préfixe
        // peut être PLUS COURT que « xmlns »), VIDE = attributs normaux.
        if (frappeOfDeclarationXmlns(prefix)) {
            return attributesXmlns(prefix)
        }
        val candidates = LinkedHashSet<String>()

        // Attributs de l'ÉLÉMENT (styleables de la chaîne de classes).
        val element = context.element
        if (element != null) {
            for (classe in chainClasses(element, catalog)) {
                catalog?.attributesOfStyleable(classe)?.forEach { candidates.add("android:$it") }
            }
            // Paramètres de mise en page : styleables _Layout du PARENT
            // (le parent consomme layout_*), universels en racine.
            val parent = element.parent
            val chainParent =
                if (parent != null) chainClasses(parent, catalog) else listOf("ViewGroup")
            for (styleable in styleablesLayout(chainParent)) {
                catalog?.attributesOfStyleable(styleable)?.forEach { candidates.add("android:$it") }
            }
        }
        // tools: toujours proposables (indépendants du catalogue).
        candidates.addAll(ATTRIBUTES_TOOLS)

        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in candidates) {
            if (mappingPrefix(prefix, name)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.ATTRIBUTE,
                        detail = detailAttribute(name, catalog),
                        textTri = RankingXml.keyTri(RankingXml.rankAttribute(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    // ── Filtrage par préfixe ───────────────────────────────────────

    /**
     * Le préfixe TAPÉ (sans deux-points, ou avec) correspond-il au nom
     * COMPLET d'attribut ? `te` → `android:text` (nom local) ;
     * `android:` → tout android: ; `andr` → `android:…` (début du
     * préfixe d'espace de noms).
     */
    internal fun mappingPrefix(prefix: String, name: String): Boolean {
        if (prefix.isEmpty()) return true
        return if (prefix.contains(':')) {
            name.startsWith(prefix)
        } else {
            name.startsWith(prefix) || name.substringAfter(':').startsWith(prefix)
        }
    }

    /** Chaîne de classes (SIMPLES) d'un élément — [View] en repli. */
    private fun chainClasses(
        element: XmlElement,
        catalog: CatalogPlateforme?,
    ): List<String> =
        if (catalog != null) {
            catalog.chainOf(element.name) ?: listOf("View")
        } else {
            listOf("View")
        }

    /** Styleables de mise en page de la chaîne du PARENT. */
    private fun styleablesLayout(chainParent: List<String>): List<String> {
        val styleables = mutableListOf<String>()
        styleables.addAll(STYLEABLES_LAYOUT_UNIVERSAUX)
        for (classe in chainParent) {
            styleables.add("${classe}_Layout")
        }
        return styleables
    }

    /** Détail d'un attribut (formats + énumérations du registre). */
    private fun detailAttribute(
        name: String,
        catalog: CatalogPlateforme?,
    ): String? {
        val attr = catalog?.attributes?.get(name.substringAfter(':')) ?: return null
        val parts = mutableListOf<String>()
        if (attr.formats.isNotEmpty()) parts.add("format: ${attr.formats.joinToString("|")}")
        if (attr.enumerations.isNotEmpty()) {
            parts.add("enum: ${attr.enumerations.take(RankingXml.PREVIEW_VALUES).joinToString("|")}")
        }
        if (attr.fanions.isNotEmpty()) {
            parts.add("flag: ${attr.fanions.take(RankingXml.PREVIEW_VALUES).joinToString("|")}")
        }
        return if (parts.isEmpty()) null else parts.joinToString(" — ")
    }

    /**
     * Déclarations xmlns: utiles (frappe du préfixe xmlns) — PARTAGÉ
     * avec les contributeurs drawables/menus (XE5 : mêmes racines
     * xmlns:android/tools/app).
     */
    internal fun attributesXmlns(prefix: String): List<ProposalCompletionXml> {
        val proposals = mutableListOf<ProposalCompletionXml>()
        val candidates =
            listOf(
                "xmlns:android" to "http://schemas.android.com/apk/res/android",
                "xmlns:tools" to "http://schemas.android.com/tools",
                "xmlns:app" to "http://schemas.android.com/apk/res-auto",
            )
        for ((name, uri) in candidates) {
            if (prefix.length <= "xmlns".length || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.ATTRIBUTE,
                        detail = uri,
                        textTri = RankingXml.keyTri(0, name),
                    ),
                )
            }
        }
        return proposals
    }
}
