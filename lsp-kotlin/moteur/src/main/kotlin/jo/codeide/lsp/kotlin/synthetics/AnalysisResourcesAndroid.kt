// CodeIDE — lecture conservatrice des ressources Android (module :kotlin,
// zone synthetics — REPRISE VOIE C, manifeste
// lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3 R1). Origine : codeide-lsp
// lsp/kotlin/src/main/kotlin/jo/lspkotlin/synthetics/AnalyseRessourcesAndroid.kt
// @ bc11253 (auteur jjoblab, dépôt propriétaire) — contrôle R9.4 PASSÉ
// (en-têtes sans mention tierce ; re-contrôle au moment de la copie,
// vague 1e). La copie est effectuée sur ordre de poursuite de l'étage 1
// reçu du propriétaire (canal, 30/10) — la RÉSERVE P-K1/D5 du manifeste
// DEMEURE OUVERTE (audit de similarité recommandé, désormais a
// posteriori). Adaptations de câblage SEULEMENT : paquet
// jo.codeide.lsp.kotlin.synthetics, en-tête d'origine conservé,
// références KDoc d'entités de l'ancien dépôt retéléphonées
// (ScanProjet/CompletionKotlin, ScanProjet.parcourir → ScanProjetParesseux
// du présent module) — le corps est repris tel quel (les exemptions
// detekt de l'origine sont inertes : ce module ne lance pas detekt).
package jo.codeide.lsp.kotlin.synthetics

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lecture CONSERVATRICE des ressources Android (K5, LSP_KOTLIN.md §5
 * décision D5) — le versant « entrées » des classes synthétiques : le
 * paquet du manifest, les identifiants et racines des layouts, les
 * entrées nommées de `values`, les noms de fichiers de ressources.
 *
 * Toute entrée ILLISIBLE est ABSENTE (partiel honnête D3) : un XML
 * cassé, un dossier introuvable ou un manifeste sans attribut
 * `package` ne produit RIEN — jamais d'exception vers l'appelant (la
 * complétion vit sur le chemin des frappes).
 *
 * Analyses XML minimales par DOM : les documents de ressources sont
 * petits (quelques Ko) et les attributs cherchés sont peu nombreux ;
 * les DOCTYPE sont refusés (ressources locales attendues, entrée
 * externe = rejet du fichier).
 *
 * Exemption detekt ciblée (règle 16) : TooManyFunctions — le catalogue
 * des LECTURES (manifest, layouts, valeurs, fichiers, widgets) : une
 * fonction = UNE question posée aux ressources, même patron que
 * ScanProjetParesseux ; SwallowedException — l'exception EST
 * le signal du partiel honnête, le `null`/liste vide est le contrat.
 */
@Suppress("TooManyFunctions", "SwallowedException")
internal object AnalysisResourcesAndroid {
    /** Paquet déclaré du manifeste (`<manifest package="…">`). */
    internal fun pkgOfManifest(manifest: File): String? {
        val document = lire(manifest) ?: return null
        val pkg = document.documentElement.getAttribute("package")
        return pkg.takeIf { it.isNotBlank() }
    }

    /**
     * Analyse d'UN layout : racine, identifiants portés (nom + type du
     * porteur), nature DataBinding, variables `<data>`.
     *
     * @property fichier chemin du layout (cible de go-to-definition).
     * @property racine tag de l'élément racine (`TextView`, `layout`,
     *           `merge`…).
     * @property ids identifiants déclarés `@+id/…` : nom → type de vue.
     * @property dataBinding racine `<layout>` (AGP ne compile ces
     *           fichiers qu'avec dataBinding activé — la PREUVE vit
     *           dans le fichier, décision D3).
     * @property variables variables `<variable name type>` de la
     *           section `<data>` (DataBinding seul).
     */
    internal class LayoutAnalysis(
        internal val file: File,
        internal val root: String,
        internal val ids: LinkedHashMap<String, String>,
        internal val dataBinding: Boolean,
        internal val variables: List<Pair<String, String>>,
    )

    /**
     * Analyse TOUS les layouts de `res/layout*` (bornée) — ordre
     * déterministe (tri par chemin) ; racines `<merge>` nourrissent
     * `R.id` mais pas de BINDING (AGP n'y génère pas de classe).
     *
     * Exemption detekt ciblée (règle 16) : LoopWithTooManyJumpStatements
     * — le continue du fichier illisible et celui de la variable muette
     * sont les gardes du partiel honnête (D3).
     */
    @Suppress("LoopWithTooManyJumpStatements")
    internal fun layouts(res: File): List<LayoutAnalysis> =
        filesSub(res, prefix = "layout", suffix = ".xml").mapNotNull { file ->
            val document = lire(file) ?: return@mapNotNull null
            val rootElement = document.documentElement ?: return@mapNotNull null
            val isDataBinding = rootElement.tagName == "layout"
            val ids = LinkedHashMap<String, String>()
            for (element in descendants(rootElement)) {
                val raw = element.getAttribute("android:id")
                val name = nameId(raw) ?: continue
                ids.putIfAbsent(name, typeView(element.tagName))
            }
            val variables =
                if (isDataBinding) {
                    descendants(rootElement).mapNotNull { element ->
                        if (element.tagName != "variable") return@mapNotNull null
                        val name = element.getAttribute("name")
                        val type = element.getAttribute("type")
                        if (name.isBlank() || type.isBlank()) null else Pair(name, type)
                    }
                } else {
                    emptyList()
                }
            LayoutAnalysis(file, rootElement.tagName, ids, isDataBinding, variables)
        }

    /**
     * Entrées nommées de `res/values*` par FAMILLE R — `string`,
     * `color`, `dimen`, `integer`, `bool`, `array` (`string-array` et
     * `integer-array` compris). Styles et pluriels exclus (formats
     * à part, sous-rapport honnête).
     *
     * Exemption detekt ciblée (règle 16) : LoopWithTooManyJumpStatements
     * — les continue du fichier illisible et de l'entrée non nommée
     * sont les gardes du partiel honnête (D3).
     */
    @Suppress("LoopWithTooManyJumpStatements")
    internal fun entriesValues(res: File): Map<String, List<String>> {
        val perFamille = HashMap<String, MutableSet<String>>()
        for (file in filesSub(res, prefix = "values", suffix = ".xml")) {
            val document = lire(file) ?: continue
            val rootElement = document.documentElement ?: continue
            for (element in descendants(rootElement)) {
                val famille = familleR(element.tagName) ?: continue
                val name = element.getAttribute("name")
                if (name.isBlank()) continue
                perFamille.getOrPut(famille) { linkedSetOf() }.add(name)
            }
        }
        return perFamille.mapValues { (_, names) -> names.toList() }
    }

    /** Noms de fichiers (sans extension) sous les dossiers `[prefixe]*`. */
    internal fun namesFiles(
        res: File,
        prefix: String,
    ): List<String> = filesSub(res, prefix, suffix = null).map { file ->
        file.name.substringBeforeLast('.')
    }

    /**
     * Type de vue d'un tag de layout — composants connus mappés sur
     * leur classe `android.*`, tags PLEINEMENT QUALIFIÉS pris tels
     * quels (vues personnalisées, `androidx.*`), inconnu nu rabattu
     * sur `android.view.View` (jamais faux : le champ existe, son type
     * précis appartient au build).
     */
    internal fun typeView(tag: String): String {
        if (tag.contains('.')) return tag
        return VIEWS_CONNUES[tag] ?: "android.view.View"
    }

    /** Nom d'un identifiant `@+id/…` (les autres formes sont ignorées). */
    private fun nameId(raw: String): String? =
        if (raw.startsWith("@+id/")) raw.removePrefix("@+id/").takeIf { it.isNotBlank() } else null

    /** Descendants ÉLÉMENTS d'un nœud (profondeur comprise, ordre du document). */
    private fun descendants(root: Element): List<Element> {
        val result = mutableListOf<Element>()
        fun visit(element: Element) {
            result.add(element)
            val children = element.childNodes
            for (index in 0 until children.length) {
                (children.item(index) as? Element)?.let { visit(it) }
            }
        }
        visit(root)
        return result
    }

    /** Famille R d'un tag de `values` (`string-array` → `array`). */
    private fun familleR(tag: String): String? =
        when (tag) {
            "string", "color", "dimen", "integer", "bool" -> tag
            "string-array", "integer-array" -> "array"
            else -> null
        }

    /**
     * Fichiers des dossiers `res/<prefixe>*` portant le suffixe donné
     * (`null` = tout), triés par chemin, bornés [BORN_FICHIERS_DOSSIER]
     * — au-delà : troncature honnête (D3).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — dossier de base
     * absent, borne atteinte, fin du catalogue : TROIS issues distinctes
     * du parcours borné ; LoopWithTooManyJumpStatements — les continue du
     * dossier illisible, du non-fichier et du suffixe non porté sont le
     * patron même de la marche bornée (précédent ScanProjetParesseux).
     */
    @Suppress("ReturnCount", "LoopWithTooManyJumpStatements")
    private fun filesSub(
        res: File,
        prefix: String,
        suffix: String?,
    ): List<File> {
        val directory = File(res, prefix)
        val result = mutableListOf<File>()
        if (!directory.isDirectory) return result
        val directories = listOf(directory)
        // Dossiers qualifiés (`layout-land`, `values-night`) : frères
        // du dossier de base portant le MÊME préfixe.
        val freres =
            res.listFiles()?.filter { it.name.length > prefix.length && it.name.startsWith("$prefix-") }
                ?: emptyList()
        for (directory in (directories + freres).sortedBy { it.path }) {
            val children = directory.listFiles() ?: continue
            for (child in children.sortedBy { it.name }) {
                if (result.size >= BORN_FILES_DIRECTORY) return result
                if (!child.isFile) continue
                if (suffix != null && !child.name.endsWith(suffix)) continue
                result.add(child)
            }
        }
        return result
    }

    /**
     * Lecture DOM d'un XML — `null` si illisible (le rejet du fichier
     * EST le contrat D3 ; DOCTYPE refusé : une ressource locale n'en
     * déclare jamais, une entrée externe est un rejet sain).
     */
    private fun lire(file: File): Document? =
        try {
            fabrique.newDocumentBuilder().parse(file)
        } catch (t: Throwable) {
            // Illisible : absent (partiel honnête D3) — l'exception est
            // le signal, pas une perte.
            null
        }

    /** Fabrique DOM durcie (DOCTYPE refusé, espaces de noms neutres). */
    private val fabrique: DocumentBuilderFactory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            essayerFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            essayerFeature("http://xml.org/sax/features/external-general-entities", false)
            essayerFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }

    /** Applique une fonctionnalité de durcissement si le parseur la connaît. */
    private fun DocumentBuilderFactory.essayerFeature(
        name: String,
        value: Boolean,
    ) {
        try {
            setFeature(name, value)
        } catch (t: Throwable) {
            // Parseur sans cette fonctionnalité : durcissement best
            // effort, pas un échec (les fichiers locaux dominent).
        }
    }

    /** Composants `android.*` usuels des layouts. */
    private val VIEWS_CONNUES: Map<String, String> =
        mapOf(
            "View" to "android.view.View",
            "ViewGroup" to "android.view.ViewGroup",
            "SurfaceView" to "android.view.SurfaceView",
            "TextureView" to "android.view.TextureView",
            "ViewStub" to "android.view.ViewStub",
            "TextView" to "android.widget.TextView",
            "Button" to "android.widget.Button",
            "ImageButton" to "android.widget.ImageButton",
            "EditText" to "android.widget.EditText",
            "AutoCompleteTextView" to "android.widget.AutoCompleteTextView",
            "CheckBox" to "android.widget.CheckBox",
            "CheckedTextView" to "android.widget.CheckedTextView",
            "RadioButton" to "android.widget.RadioButton",
            "RadioGroup" to "android.widget.RadioGroup",
            "Switch" to "android.widget.Switch",
            "ToggleButton" to "android.widget.ToggleButton",
            "ImageView" to "android.widget.ImageView",
            "Spinner" to "android.widget.Spinner",
            "ProgressBar" to "android.widget.ProgressBar",
            "SeekBar" to "android.widget.SeekBar",
            "RatingBar" to "android.widget.RatingBar",
            "Toolbar" to "android.widget.Toolbar",
            "ListView" to "android.widget.ListView",
            "GridView" to "android.widget.GridView",
            "ScrollView" to "android.widget.ScrollView",
            "HorizontalScrollView" to "android.widget.HorizontalScrollView",
            "WebView" to "android.webkit.WebView",
            "VideoView" to "android.widget.VideoView",
            "Chronometer" to "android.widget.Chronometer",
            "ViewFlipper" to "android.widget.ViewFlipper",
            "TextClock" to "android.widget.TextClock",
            "CalendarView" to "android.widget.CalendarView",
            "DatePicker" to "android.widget.DatePicker",
            "TimePicker" to "android.widget.TimePicker",
            "NumberPicker" to "android.widget.NumberPicker",
            "SearchView" to "android.widget.SearchView",
        )

    private const val BORN_FILES_DIRECTORY: Int = 400
}
