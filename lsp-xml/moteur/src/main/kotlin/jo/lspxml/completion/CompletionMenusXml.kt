package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.context.Context

/**
 * Complétion du genre MENU (XE5, LSP_XML.md §4.3 — « menus : mêmes
 * moteurs, catalogues distincts ») — hiérarchie `menu` → `item`/
 * `group` → sous-menu `menu` dans un `item` ; attributs PAR BALISE
 * (`id`, `title`, `icon`, `showAsAction`…, préfixe `app:` pour
 * AppCompat) et énumérations (`showAsAction`, `menuCategory`,
 * `checkableBehavior`, booléens).
 *
 * Catalogue FIXE par la documentation (motif XE2/XE4 : `tools:`,
 * entrées nommées) — les attributs de menus ne vivent dans aucun
 * styleable de vues. Conservateur (X4) : balise inconnue du
 * contributeur = silence.
 */
internal object CompletionMenusXml {
    /** Balises d'un menu (nom → détail) — `menu` est LA racine. */
    private val BALISES: Map<String, String> =
        mapOf(
            "menu" to "racine du menu d'options",
            "item" to "élément de menu (id, title, icon)",
            "group" to "groupe d'items (checkableBehavior)",
        )

    /** Enfants ADMISSIBLES selon le parent (null = racine du fichier). */
    private val CHILDREN: Map<String, List<String>> =
        mapOf(
            "menu" to listOf("item", "group"),
            "group" to listOf("item"),
            "item" to listOf("menu"),
        )

    /** Attributs PAR BALISE (nom complet → détail court). */
    private val ATTRIBUTES: Map<String, List<Pair<String, String>>> =
        mapOf(
            "item" to listOf(
                "android:id" to "identifiant (@+id/…)",
                "android:icon" to "icône (@drawable/…)",
                "android:title" to "libellé affiché",
                "android:titleCondensed" to "libellé condensé",
                "android:showAsAction" to "affichage en barre d'action",
                "android:orderInCategory" to "ordre dans la catégorie",
                "android:menuCategory" to "catégorie (container, system…)",
                "android:visible" to "visibilité",
                "android:enabled" to "activé",
                "android:checkable" to "cochable",
                "android:checked" to "coché",
                "android:alphabeticShortcut" to "raccourci clavier (lettre)",
                "android:numericShortcut" to "raccourci pavé (chiffre)",
                "android:actionViewClass" to "vue d'action (FQN)",
                "android:actionProviderClass" to "fournisseur d'action (FQN)",
                "android:actionLayout" to "layout de vue d'action",
                "app:showAsAction" to "affichage AppCompat en barre d'action",
                "app:actionViewClass" to "vue d'action AppCompat (FQN)",
                "app:actionProviderClass" to "fournisseur AppCompat (FQN)",
                "app:actionLayout" to "layout de vue d'action AppCompat",
            ),
            "group" to listOf(
                "android:id" to "identifiant du groupe",
                "android:menuCategory" to "catégorie (container, system…)",
                "android:orderInCategory" to "ordre du groupe",
                "android:visible" to "visibilité du groupe",
                "android:enabled" to "activation du groupe",
                "android:checkableBehavior" to "cohésion : none, all, single",
            ),
        )

    /** Attributs d'abord (le candidat probable en tête de palette). */
    private val ATTRIBUTES_FREQUENTS: List<String> =
        listOf(
            "android:id", "android:title", "android:icon",
            "android:showAsAction", "app:showAsAction",
            "android:orderInCategory",
        )

    /** FANIONS combinables (`|`) — showAsAction est un FLAG, pas un enum. */
    private val FANIONS: Map<String, List<String>> =
        mapOf(
            "showAsAction" to listOf("never", "ifRoom", "always", "withText", "collapseActionView"),
        )

    /** Énumérations des attributs CONNUS (nom local → valeurs). */
    private val ENUMERATIONS: Map<String, List<String>> =
        mapOf(
            "menuCategory" to listOf("container", "system", "secondary", "alternative"),
            "checkableBehavior" to listOf("none", "all", "single"),
            "visible" to listOf("true", "false"),
            "enabled" to listOf("true", "false"),
            "checkable" to listOf("true", "false"),
            "checked" to listOf("true", "false"),
        )

    /**
     * Complétion du NOM DE BALISE — `menu` en racine, ENFANTS du
     * parent connu (X4 : parent inconnu = silence).
     */
    internal fun balises(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val parent = context.parent
        val admissibles =
            when {
                parent == null -> listOf("menu")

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
     * Complétion du NOM D'ATTRIBUT — PAR BALISE (la racine `menu` ne
     * porte que ses déclarations xmlns:, d'où la liste vide), déclarations
     * xmlns: en frappe de préfixe.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les RÉGIMES distincts (xmlns en frappe, balise inconnue,
     * racine sans attributs) — chacun porte sa décision de silence X4.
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
                        textTri =
                            RankingXml.keyTri(
                                ATTRIBUTES_FREQUENTS.indexOf(name).takeIf { it >= 0 }
                                    ?: RankingXml.rankAttribute(name),
                                name,
                            ),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /**
     * Complétion de VALEUR — fanions `showAsAction` (combinables par
     * `|`) et énumérations des attributs connus ; le contributeur
     * VALUES général apporte les références `@…` (icônes, titres) et
     * les énumérations du catalogue : la SESSION fusionne.
     */
    internal fun values(context: Context.Value): List<ProposalCompletionXml> {
        val local = context.attribute.substringAfter(':')
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in FANIONS[local] ?: emptyList()) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.VALUE_FANION,
                        detail = "flag (combinables par |)",
                        textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, name),
                    ),
                )
            }
        }
        for (name in ENUMERATIONS[local] ?: emptyList()) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.VALUE_ENUM,
                        detail = "enum",
                        textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, name),
                    ),
                )
            }
        }
        return proposals
    }
}
