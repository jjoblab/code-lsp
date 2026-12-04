package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.context.Context
import jo.lspxml.resources.IndexResources

/**
 * CONTRIBUTEURS de complétion de VALEURS (XE3, LSP_XML.md §4.3) —
 * séparés de [CompletionXml] (balises/attributs) : références
 * `@type/…` de l'INDEX PROJET, framework `@android:…` (public-final),
 * attributs de style `?attr/…` et énumérations/fanions du catalogue.
 * Conservateur (X4) : ce que l'index et le catalogue ne prouvent pas
 * n'apparaît pas.
 */
internal object CompletionValuesXml {
    /** Limite de propositions par contributeur (palette bornée). */
    private const val CAP_PROPOSALS: Int = 60

    /**
     * Complétion de la VALEUR d'un attribut (XE3, §4.3) — selon le
     * préfixe tapé : références `@type/…` de l'INDEX PROJET (types
     * présents, puis noms du type), framework `@android:…` si le
     * catalogue le prouve, et énumérations/fanions du catalogue quand
     * l'attribut est connu (X4 : ce que l'index et le catalogue ne
     * prouvent pas n'apparaît pas).
     *
     * La fonction est INTERNE : l'index projet est une machinerie du
     * moteur, la SESSION l'arbore derrière le contrat neutre.
     *
     * @param contexte zone (préfixe tapé, élément, attribut en cours).
     * @param catalogue catalogue plateforme (énumérations, framework).
     * @param index index des ressources du projet.
     */
    internal fun values(
        context: Context.Value,
        catalog: CatalogPlateforme?,
        index: IndexResources,
    ): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        if (prefix.startsWith("@")) {
            proposals.addAll(referencesProject(prefix, index))
            proposals.addAll(referencesFramework(prefix, catalog))
        }
        if (prefix.startsWith("?")) {
            proposals.addAll(attributesOfStyle(prefix, index))
        }
        // Énumérations/fanions de l'ATTRIBUT (catalogue).
        proposals.addAll(valuesDEnumeration(context, catalog))
        return proposals.sortedBy { it.textTri }.take(CAP_PROPOSALS)
    }

    /** Références `@type/…` de l'INDEX PROJET puis des BIBLIOTHÈQUES
     *  (types présents — P3 : les styles/couleurs Material apparaissent
     *  même sans aucun style projet). */
    private fun referencesProject(
        prefix: String,
        index: IndexResources,
    ): List<ProposalCompletionXml> {
        if (!index.isHot) return emptyList()
        val afterArobase = prefix.substring(1)
        val separant = afterArobase.indexOf('/')
        return if (separant < 0) {
            proposalsOfTypes(afterArobase, index)
        } else {
            proposalsOfNames(afterArobase, separant, index)
        }
    }

    /** `@str` : les TYPES (projet puis bibliothèques) qui matchent. */
    private fun proposalsOfTypes(
        afterArobase: String,
        index: IndexResources,
    ): List<ProposalCompletionXml> {
        val proposals = mutableListOf<ProposalCompletionXml>()
        val types = (index.types() + index.typesLib()).sorted()
        for (type in types) {
            if (afterArobase.isEmpty() || type.startsWith(afterArobase)) {
                val enProject = type in index.types()
                val enLib = type in index.typesLib()
                val detail =
                    when {
                        enProject && enLib -> "ressources $type — projet et bibliothèques"
                        enLib -> "ressources $type — bibliothèques"
                        else -> "ressources $type — projet"
                    }
                proposals.add(
                    ProposalCompletionXml(
                        label = "@$type/",
                        kind = KindCompletionXml.REFERENCE,
                        detail = detail,
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, "@$type/"),
                    ),
                )
            }
        }
        return proposals
    }

    /** `@string/he` : noms du TYPE filtrés — PROJET d'abord, les noms
     *  de BIBLIOTHÈQUE complètent (détail distingué, P3). */
    private fun proposalsOfNames(
        afterArobase: String,
        separant: Int,
        index: IndexResources,
    ): List<ProposalCompletionXml> {
        val type = afterArobase.substring(0, separant)
        val startName = afterArobase.substring(separant + 1)
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in index.namesPerType(type).take(CAP_PROPOSALS)) {
            if (startName.isEmpty() || name.startsWith(startName)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "@$type/$name",
                        kind = KindCompletionXml.REFERENCE,
                        detail = "projet",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, "@$type/$name"),
                    ),
                )
            }
        }
        for (name in index.namesLibPerType(type)) {
            if (name in index.namesPerType(type).toSet()) continue
            if (startName.isEmpty() || name.startsWith(startName)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "@$type/$name",
                        kind = KindCompletionXml.REFERENCE,
                        detail = "bibliothèque",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, "@$type/$name"),
                    ),
                )
            }
        }
        return proposals
    }

    /** Références framework `@android:type/…` (public-final.xml). */
    private fun referencesFramework(
        prefix: String,
        catalog: CatalogPlateforme?,
    ): List<ProposalCompletionXml> {
        val afterPrefix = formeFramework(prefix, catalog) ?: return emptyList()
        val separant = afterPrefix.indexOf('/')
        return if (separant < 0) {
            typesFramework(afterPrefix, catalog)
        } else {
            namesFramework(afterPrefix, separant, catalog)
        }
    }

    /** Reste du préfixe s'il est une forme framework VALIDE. */
    private fun formeFramework(
        prefix: String,
        catalog: CatalogPlateforme?,
    ): String? {
        val valid =
            !catalog?.resourcesFramework.isNullOrEmpty() &&
                (prefix.startsWith("@android:") || prefix.startsWith("@*android:"))
        return if (valid) prefix.substringAfter("android:") else null
    }

    /** `@android:str` : les TYPES du framework qui matchent. */
    private fun typesFramework(
        afterPrefix: String,
        catalog: CatalogPlateforme?,
    ): List<ProposalCompletionXml> {
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (type in catalog!!.resourcesFramework.keys.sorted()) {
            if (afterPrefix.isEmpty() || type.startsWith(afterPrefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "@android:$type/",
                        kind = KindCompletionXml.REFERENCE,
                        detail = "ressources $type — framework",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE_FW, "@android:$type/"),
                    ),
                )
            }
        }
        return proposals
    }

    /** `@android:string/he` : noms du type filtrés. */
    private fun namesFramework(
        afterPrefix: String,
        separant: Int,
        catalog: CatalogPlateforme?,
    ): List<ProposalCompletionXml> {
        val type = afterPrefix.substring(0, separant)
        val startName = afterPrefix.substring(separant + 1)
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in (catalog!!.resourcesFramework[type] ?: emptySet()).sorted()) {
            if (startName.isEmpty() || name.startsWith(startName)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "@android:$type/$name",
                        kind = KindCompletionXml.REFERENCE,
                        detail = "framework",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE_FW, "@android:$type/$name"),
                    ),
                )
            }
        }
        return proposals
    }

    /** Attributs de style `?attr/…` — PROJET puis BIBLIOTHÈQUES (P3 :
     *  les attrs Material/AppCompat apparaissent). */
    private fun attributesOfStyle(
        prefix: String,
        index: IndexResources,
    ): List<ProposalCompletionXml> {
        val afterInterrogation = prefix.substring(1).removePrefix("attr/")
        val proposals = mutableListOf<ProposalCompletionXml>()
        val project = index.namesPerType("attr")
        for (name in project) {
            if (afterInterrogation.isEmpty() || name.startsWith(afterInterrogation)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "?attr/$name",
                        kind = KindCompletionXml.REFERENCE,
                        detail = "attribut — projet",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, "?attr/$name"),
                    ),
                )
            }
        }
        for (name in index.namesLibPerType("attr")) {
            if (name in project.toSet()) continue
            if (afterInterrogation.isEmpty() || name.startsWith(afterInterrogation)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = "?attr/$name",
                        kind = KindCompletionXml.REFERENCE,
                        detail = "attribut — bibliothèque",
                        textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE, "?attr/$name"),
                    ),
                )
            }
        }
        return proposals
    }

    /** Énumérations/fanions de l'attribut en cours (catalogue). */
    private fun valuesDEnumeration(
        context: Context.Value,
        catalog: CatalogPlateforme?,
    ): List<ProposalCompletionXml> {
        val attr = catalog?.attributes?.get(context.attribute.substringAfter(':'))
            ?: return emptyList()
        val prefix = context.prefixTape
        val enum =
            attr.enumerations.map { name ->
                ProposalCompletionXml(
                    label = name,
                    kind = KindCompletionXml.VALUE_ENUM,
                    detail = "enum",
                    textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, name),
                )
            }
        val fanions =
            attr.fanions.map { name ->
                ProposalCompletionXml(
                    label = name,
                    kind = KindCompletionXml.VALUE_FANION,
                    detail = "flag (combinables par |)",
                    textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, name),
                )
            }
        return (enum + fanions).filter { prefix.isEmpty() || it.label.startsWith(prefix) }
    }

}
