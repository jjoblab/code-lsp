package jo.lspxml.symbols

import jo.lspxml.api.KindSymbolXml
import jo.lspxml.api.SymbolDocumentXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement

/**
 * Génération de la liste `textDocument/documentSymbol` (S1) —
 * traduction du DOM en symboles HIÉRARCHIQUES LSP (miroir de l'arbre
 * XML → outline éditeur).
 *
 * Le genre de chaque nœud est DÉDUIT du nom de balise et (rarement)
 * de la position dans le document (la racine canonique = RACINE). Le
 * détail reprend le FQCN quand la balise est un widget connu (utilisé
 * par l'outline pour afficher `android.widget.TextView` à côté du nom).
 *
 * Tolérance (X1) : un document vide / malformé rend une liste VIDE
 * (jamais d'exception — la racine absente est un cas légitime pendant
 * la frappe).
 */
internal object SymbolsDocumentXml {
    /**
     * Conteneurs (ViewGroup) — une balise nommée ainsi est marquée
     * CONTENEUR dans l'outline (au lieu de VUE) pour distinguer les
     * nœuds structurants des feuilles dans la vue éditeur.
     *
     * Cohérent avec [jo.lspxml.catalog.CataloguePlateforme] (XP4) —
     * un seul endroit à mettre à jour si un nouveau ViewGroup entre.
     */
    private val CONTAINERS: Set<String> =
        setOf(
            "LinearLayout", "FrameLayout", "RelativeLayout",
            "GridLayout", "TableLayout", "TableRow",
            "ListView", "GridView", "ScrollView", "HorizontalScrollView",
            "NestedScrollView", "RecyclerView", "ConstraintLayout",
            "CoordinatorLayout", "AppBarLayout", "Toolbar",
            "TabLayout", "CardView", "ViewSwitcher", "ViewFlipper",
            "AdapterView", "AdapterViewAnimator", "Gallery",
            "AbsListView", "AbsSpinner", "ExpandableListView",
            "DatePicker", "TimePicker", "CalendarView",
            "NumberPicker", "GestureOverlayView",
        )

    /** Balises d'entrée `res/values` —> genre ENTREE_VALEURS (ou STYLE). */
    private val ENTRIES_VALUES: Set<String> =
        setOf("string", "color", "dimen", "bool", "integer", "array", "integer-array", "string-array", "attr", "item")

    /**
     * Génère la liste des symboles RACINES (canoniquement une ; les
     * sœurs de reprise d'un document invalide vivent dans la liste).
     */
    internal fun since(document: DocumentXml): List<SymbolDocumentXml> =
        document.roots.map { root ->
            convert(root, isRoot = true)
        }

    /**
     * Convertit un élément DOM en symbole LSP — la récursion suit
     * [XmlElement.enfants] strictement (l'arbre LSP == l'arbre XML).
     */
    private fun convert(element: XmlElement, isRoot: Boolean): SymbolDocumentXml {
        val name = element.name
        val kind = kindOf(name, isRoot)
        val nameAffiche = nameAfficheOf(name, element)
        val detail = detailOf(name)
        // Plage du nom = sélection fine (curseur « aller à »).
        val startRange = element.rangeName.start
        val endRange = element.rangeName.end
        // Plage complète = balise ouvrante → fermante (ou auto-fermante).
        val startSelection = element.rangeOpening.start
        val endSelection = element.rangeClosing?.end ?: element.rangeOpening.end
        val childrenSymbols = element.children.map { child -> convert(child, isRoot = false) }
        return SymbolDocumentXml(
            name = nameAffiche,
            detail = detail,
            kind = kind,
            startRange = startRange,
            endRange = endRange,
            startSelection = startSelection,
            endSelection = endSelection,
            children = childrenSymbols,
        )
    }

    /**
     * Genre LSP déduit du nom de balise et de la position.
     *
     * - RACINE si l'élément n'a pas de parent (canonique : un layout a
     *   une seule racine — `<LinearLayout>` au sommet).
     * - INCLUSION pour `<include>` / `<merge>` / `<view>` (balises de
     *   rebond — l'outline les marque pour les distinguer des vues).
     * - STYLE pour `<style>` (res/values/styles.xml).
     * - ENTREE_VALEURS pour les balises de `res/values`.
     * - CONTENEUR pour les ViewGroups connus (la liste ci-dessus).
     * - VUE pour les widgets feuilles (`TextView`, `Button`…) : balise
     *   commençant par une MAJUSCULE (convention Android).
     * - ITEM pour `<item>` (menus, arrays).
     * - AUTRE sinon (balise inconnue / non classée).
     */
    private fun kindOf(name: String, isRoot: Boolean): KindSymbolXml =
        when {
            isRoot -> KindSymbolXml.ROOT
            name == "include" || name == "merge" || name == "view" -> KindSymbolXml.INCLUSION
            name == "style" -> KindSymbolXml.STYLE
            name in ENTRIES_VALUES && name != "item" -> KindSymbolXml.ENTRY_VALUES
            name == "item" -> KindSymbolXml.ITEM
            name in CONTAINERS -> KindSymbolXml.CONTAINER
            name.firstOrNull()?.isUpperCase() == true -> KindSymbolXml.VIEW
            else -> KindSymbolXml.OTHER
        }

    /**
     * Nom affiché dans l'outline : pour une entrée values (`<string
     * name="hello">`), on ajoute l'attribut `name` entre crochets
     * (`string[hello]`) — l'outline distingue deux entrées sœurs.
     */
    private fun nameAfficheOf(name: String, element: XmlElement): String {
        val key = element.valueOf("name")
        return when {
            key == null -> name
            name in ENTRIES_VALUES && name != "item" -> "$name[$key]"
            name == "style" -> "style[$key]"
            else -> name
        }
    }

    /** Détail : le FQCN `android.widget.X` pour les vues connues. */
    private fun detailOf(name: String): String? =
        when {
            name in CONTAINERS -> "android.widget.$name"
            name.firstOrNull()?.isUpperCase() == true -> "android.widget.$name"
            else -> null
        }
}
