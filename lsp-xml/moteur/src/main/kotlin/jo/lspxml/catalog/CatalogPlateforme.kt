package jo.lspxml.catalog

import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement
import java.io.File

/**
 * Catalogue de la PLATEFORME Android (XE2, décision X3 : « connaissance
 * Android = données, pas code ») — dérivé des données de la plateforme
 * INSTALLÉE du projet (`platforms/android-XX/data`), versionné par
 * plateforme (risque §7 : JAMAIS par constante) :
 *
 * - `data/widgets.txt` : classes de vues (FQCN + chaîne de
 *   super-classes) — la complétion de BALISES ;
 * - `data/res/values/attrs.xml` : `declare-styleable` (attributs par
 *   famille) + `attr` de premier niveau (formats, énumérations,
 *   fanions) — la complétion d'ATTRIBUTS (XE2) et de VALEURS (XE3).
 *
 * Le parsing se fait par NOTRE parseur tolérant (X1 : le DOM neutre
 * sert aussi aux données de plateforme — un attrs.xml un peu exotique
 * sous-rapporte, il ne casse JAMAIS le chargement).
 *
 * Chargement LAZY, UNE fois par plateforme (empreinte = le chemin du
 * dossier — le contenu d'une plateforme installée ne change pas sous
 * nos pieds) ; budget cadrage §6 : < 300 ms.
 */
public class CatalogPlateforme internal constructor(
    /** Balises de vues (widgets.txt) — simple nom → entrée. */
    internal val balises: Map<String, BaliseCatalog>,
    /** Styleables (attrs.xml) — nom → noms d'attributs admissibles. */
    internal val styleables: Map<String, StyleableCatalog>,
    /** Registre GLOBAL des attributs — nom → formats/énumérations. */
    internal val attributes: Map<String, AttrCatalog>,
    /** Ressources PUBLIQUES du framework (public-final.xml) — type → noms. */
    internal val resourcesFramework: Map<String, Set<String>>,
) {
    /**
     * Une balise de vue du catalogue (widgets.txt, préfixe `W`).
     *
     * @property nom nom SIMPLE (`TextView` — le tag habituel).
     * @property fqcn nom pleinement qualifié (`android.widget.TextView`).
     * @property superieurs chaîne des super-classes (SIMPLES, ordre du
     *           fichier : parent d'abord — `TextView` → `View` → `Object`).
     */
    public class BaliseCatalog(
        public val name: String,
        public val fqcn: String,
        public val superieurs: List<String>,
    )

    /**
     * Un `declare-styleable` (famille d'attributs).
     *
     * @property nom nom du styleable (`TextView`, `ViewGroup_Layout`).
     * @property attributs noms d'attributs admissibles (`text`, `id`).
     */
    public class StyleableCatalog(
        public val name: String,
        public val attributes: List<String>,
    )

    /**
     * Un attribut du registre global (déclaration la plus riche vue —
     * premier niveau OU première déclaration porteuse de format).
     *
     * @property nom nom SANS préfixe (`text`, `layout_width`).
     * @property formats formats déclarés (`string`, `dimension`,
     *           `reference|color` → ensemble éclaté).
     * @property enumerations valeurs d'enum (`match_parent`…).
     * @property fanions valeurs de fanion combinables.
     */
    public class AttrCatalog(
        public val name: String,
        public val formats: Set<String>,
        public val enumerations: List<String>,
        public val fanions: List<String>,
    )

    /**
     * Chaîne de super-classes (SIMPLES) d'une balise — la balise
     * elle-même en TÊTE ; `null` si inconnue du catalogue (le tag
     * pleinement qualifié retombe sur son nom SIMPLE).
     */
    internal fun chainOf(nameOfBalise: String): List<String>? {
        val balise =
            balises[nameOfBalise]
                ?: balises[nameOfBalise.substringAfterLast('.')]
                ?: return null
        return listOf(balise.name) + balise.superieurs
    }

    /** Attributs d'un styleable (vide si inconnu — sous-rapport honnête). */
    internal fun attributesOfStyleable(name: String): List<String> =
        styleables[name]?.attributes ?: emptyList()

    public companion object {
        /**
         * Charge le catalogue d'une plateforme — les fichiers manquants
         * sont TOLÉRÉS un par un (catalogue partiel honnête, X4) ;
         * `null` si le dossier n'existe pas ou ne porte RIEN.
         *
         * @param dossier dossier `platforms/android-*` (le PARENT de
         *        `android.jar`).
         */
        public fun load(directory: File): CatalogPlateforme? {
            if (!directory.isDirectory) return null
            val balises = loadWidgets(File(directory, "data/widgets.txt")).toMutableMap()
            val documentAttrs = analyzeAttrs(File(directory, "data/res/values/attrs.xml"))
            val styleables = mutableMapOf<String, StyleableCatalog>()
            val attributes = mutableMapOf<String, AttrCatalog>()
            if (documentAttrs != null) {
                for (resources in documentAttrs.roots) {
                    lireResources(resources, styleables, attributes)
                }
            }
            // XP4 : enrichir le catalogue de balises depuis les
            // declare-styleable de attrs.xml — les vues qui n'apparaissent
            // PAS dans widgets.txt (LinearLayout, FrameLayout,
            // RelativeLayout, ListView, ScrollView, Toolbar, etc.) ont
            // pourtant un declare-styleable et sont des vues Android
            // valides. On les ajoute comme balises connues.
            enrichBalisesSinceStyleables(balises, styleables)
            // XE3 : ressources PUBLIQUES du framework (public-final.xml)
            // — la garde « référence framework non résolue » et la
            // complétion @android: y puisent (X4 : absent = silence).
            val resourcesFramework = loadPublicFinal(File(directory, "data/res/values/public-final.xml"))
            // Rien de lisible : SANS catalogue (sous-rapport honnête, X4).
            return if (balises.isEmpty() && styleables.isEmpty()) {
                null
            } else {
                CatalogPlateforme(balises, styleables, attributes, resourcesFramework)
            }
        }

        /**
         * XP4 : enrichir les balises de vues depuis les declare-styleable.
         *
         * `widgets.txt` ne contient que ~37 vues — un reliquat d'Android
         * 1.x/2.x. `attrs.xml` contient 598 `declare-styleable` dont
         * LinearLayout, FrameLayout, RelativeLayout, ListView, ScrollView,
         * Toolbar, CoordinatorLayout, etc. — des vues fondamentales absentes
         * du catalogue. On les ajoute avec une chaîne de supertypes
         * déduite du nom (View pour les feuilles, ViewGroup pour les
         * conteneurs connus).
         */
        private fun enrichBalisesSinceStyleables(
            balises: MutableMap<String, BaliseCatalog>,
            styleables: Map<String, StyleableCatalog>,
        ) {
            // Vues conteneur connues (ViewGroup) — supertypes déduits.
            val containers = setOf(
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
            for (nameStyleable in styleables.keys) {
                val nameSimple = nameStyleable.substringAfterLast('.')
                // Ne pas écraser les balises déjà chargées depuis widgets.txt.
                if (nameSimple in balises) continue
                val supertypes = if (nameSimple in containers) {
                    listOf("ViewGroup", "View", "Object")
                } else {
                    listOf("View", "Object")
                }
                balises[nameSimple] = BaliseCatalog(nameSimple, "android.widget.$nameSimple", supertypes)
            }
        }

        /**
         * public-final.xml : `<public type="…" name="…"…/>` par type.
         */
        private fun loadPublicFinal(file: File): Map<String, Set<String>> {
            val document = lireDocumentSurement(file) ?: return emptyMap()
            val perType = mutableMapOf<String, MutableSet<String>>()
            for (root in document.roots) {
                for (child in root.descendants().filter { it.name == "public" }) {
                    val type = child.attribute("type")?.value
                    val name = child.attribute("name")?.value
                    if (type != null && name != null) {
                        perType.getOrPut(type) { mutableSetOf() }.add(name)
                    }
                }
            }
            return perType
        }

        /**
         * Lecture défensive d'un fichier de données de plateforme.
         *
         * Exemption detekt ciblée (règle 16) : SwallowedException — un
         * fichier illisible = données ABSENTES (X4 : sous-rapport),
         * l'exception est le signal, pas une perte.
         */
        @Suppress("SwallowedException")
        private fun lireDocumentSurement(file: File): DocumentXml? {
            if (!file.isFile) return null
            return try {
                jo.lspxml.parse.ParseurXml().analyze(file.readText())
            } catch (t: Throwable) {
                null
            }
        }

        /** widgets.txt : lignes `Wfqcn super1 super2 …` (P = ignoré). */
        private fun loadWidgets(file: File): Map<String, BaliseCatalog> {
            if (!file.isFile) return emptyMap()
            val balises = LinkedHashMap<String, BaliseCatalog>()
            for (line in file.readLines().filter { it.startsWith("W") }) {
                val fqcn = line.removePrefix("W").substringBefore(' ')
                if (fqcn.isNotEmpty()) {
                    val superieurs =
                        line
                            .removePrefix("W")
                            .split(' ')
                            .filter { it.isNotEmpty() }
                            .drop(1)
                            .map { it.substringAfterLast('.') }
                    balises[fqcn.substringAfterLast('.')] =
                        BaliseCatalog(fqcn.substringAfterLast('.'), fqcn, superieurs)
                }
            }
            return balises
        }

        /** attrs.xml par le parseur tolérant (un fichier cassé = null). */
        private fun analyzeAttrs(file: File): DocumentXml? =
            if (file.isFile) {
                jo.lspxml.parse.ParseurXml().analyze(file.readText())
            } else {
                null
            }

        /**
         * Lit `<resources>` : styleables + attrs de premier niveau.
         */
        private fun lireResources(
            resources: XmlElement,
            styleables: MutableMap<String, StyleableCatalog>,
            attributes: MutableMap<String, AttrCatalog>,
        ) {
            for (child in resources.children) {
                when (child.name) {
                    "declare-styleable" -> {
                        val nameStyleable = child.attribute("name")?.value ?: continue
                        val namesAttrs =
                            child.children
                                .filter { it.name == "attr" }
                                .mapNotNull { it.attribute("name")?.value }
                        styleables.putIfAbsent(nameStyleable, StyleableCatalog(nameStyleable, namesAttrs))
                        // Les attributs PORTÉS (avec enfants enum/flag ou
                        // format) enrichissent le registre global.
                        child.children.filter { it.name == "attr" }.forEach { lireAttr(it, attributes) }
                    }

                    "attr" -> lireAttr(child, attributes)
                }
            }
        }

        /** Lit UN `<attr>` (format + énumérations/fanions enfants). */
        private fun lireAttr(
            attr: XmlElement,
            attributes: MutableMap<String, AttrCatalog>,
        ) {
            val name = attr.attribute("name")?.value ?: return
            val formats =
                attr.attribute("format")?.value
                    ?.split('|')
                    ?.filter { it.isNotBlank() }
                    ?.toSet()
                    ?: emptySet()
            val enumerations =
                attr.children
                    .filter { it.name == "enum" }
                    .mapNotNull { it.attribute("name")?.value }
            val fanions =
                attr.children
                    .filter { it.name == "flag" }
                    .mapNotNull { it.attribute("name")?.value }
            val existing = attributes[name]
            attributes[name] =
                if (existing == null) {
                    AttrCatalog(name, formats, enumerations, fanions)
                } else {
                    // Fusion : le premier porteur garde ses données, le
                    // plus RICHE gagne champ par champ.
                    AttrCatalog(
                        name,
                        if (formats.isEmpty()) existing.formats else formats,
                        if (enumerations.isEmpty()) existing.enumerations else enumerations,
                        if (fanions.isEmpty()) existing.fanions else fanions,
                    )
                }
        }
    }
}
