package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.context.Context
import jo.lspxml.resources.IndexResources

/**
 * Complétion du genre VALUES (XE4, LSP_XML.md §4.3 — « manifest, res/
 * values, drawables : mêmes moteurs, catalogues distincts ») —
 * balises d'ENTRÉES nommées, attributs d'entrée (`name`, `parent`,
 * `translatable`, `format`) et noms de STYLES du projet pour
 * `parent=` (thèmes framework via public-final).
 *
 * Conservateur (X4) : sans index les styles du projet se taisent.
 */
internal object CompletionEntriesXml {
    /** Balises d'entrées nommées proposables dans un fichier values. */
    private val ENTRIES: Map<String, String> =
        mapOf(
            "string" to "chaîne localisable",
            "plurals" to "chaîne au pluriel (item quantity)",
            "color" to "couleur (#RGB ou @référence)",
            "dimen" to "dimension (8dp, 16sp…)",
            "integer" to "entier",
            "bool" to "booléen",
            "array" to "tableau générique",
            "string-array" to "tableau de chaînes",
            "integer-array" to "tableau d'entiers",
            "style" to "style/thème (parent, item)",
            "drawable" to "drawable valeurs (couleur d'état)",
            "mipmap" to "mipmap valeurs",
            "font" to "famille de polices",
            "attr" to "attribut personnalisé (format)",
            "declare-styleable" to "famille d'attributs (attr enfants)",
        )

    /** Attributs d'entrée proposables (name est TOUJOURS en tête). */
    private val ATTRIBUTES: Map<String, String> =
        mapOf(
            "name" to "nom de la ressource (exigé)",
            "parent" to "style parent (style seul)",
            "translatable" to "string : traduisible",
            "format" to "attr : formats (reference|color…)",
        )

    /**
     * Complétion du NOM DE BALISE dans un values (entrées nommées).
     */
    internal fun balises(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for ((name, detail) in ENTRIES) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.ENTRY_VALUES,
                        detail = detail,
                        textTri = RankingXml.keyTri(RankingXml.rankBalise(name), name),
                    ),
                )
            }
        }
        // Les items de style vivent SOUS un style : proposer `item`
        // quand le parent est un style.
        val parent = context.parent
        if (parent?.name == "style" && (prefix.isEmpty() || "item".startsWith(prefix))) {
            proposals.add(
                ProposalCompletionXml(
                    label = "item",
                    kind = KindCompletionXml.ENTRY_VALUES,
                    detail = "entrée de style (name = attribut)",
                    textTri = RankingXml.keyTri(RankingXml.rankBalise("item"), "item"),
                ),
            )
        }
        return proposals.sortedBy { it.textTri }
    }

    /**
     * Complétion du NOM D'ATTRIBUT dans un values (name, parent…).
     */
    internal fun attributes(context: Context.NameAttribute): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for ((name, detail) in ATTRIBUTES) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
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

    /**
     * Complétion de VALEUR dans un values — `parent="…"` d'un style :
     * styles du PROJET (index), styles des BIBLIOTHÈQUES (P3 — les
     * thèmes `Theme.Material3.*` apparaissent) et thèmes du FRAMEWORK
     * (`@android:style/…`, public-final).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les régimes distincts (hors parent, sans framework).
     */
    @Suppress("ReturnCount")
    internal fun values(
        context: Context.Value,
        catalog: CatalogPlateforme?,
        index: IndexResources,
    ): List<ProposalCompletionXml> {
        if (context.attribute != "parent") return emptyList()
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        // Styles du projet.
        val project = index.namesPerType("style")
        for (name in project) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.STYLE,
                        detail = "style — projet",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, name),
                    ),
                )
            }
        }
        // Styles des bibliothèques (AAR indexées — P3, racine de XP1).
        for (name in index.namesLibPerType("style")) {
            if (name in project.toSet()) continue
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.STYLE,
                        detail = "style — bibliothèque",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, name),
                    ),
                )
            }
        }
        // Thèmes du framework (préfixe @android:style/).
        val framework = catalog?.resourcesFramework?.get("style") ?: return proposals
        val after = prefix.removePrefix("@android:style/")
        for (name in framework.sorted()) {
            if (after.isEmpty() || name.startsWith(after)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "@android:style/$name",
                        kind = KindCompletionXml.STYLE,
                        detail = "thème — framework",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE_FW, name),
                    ),
                )
            }
        }
        return proposals
    }
}
