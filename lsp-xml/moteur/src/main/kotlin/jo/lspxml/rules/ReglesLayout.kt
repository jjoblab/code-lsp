package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement

/**
 * Règles de LAYOUT (XE1 §4.4, genre `res/layout*`) — la hiérarchie de
 * vues : espace de noms, tailles du gonfleur, identifiants, inclusions,
 * fusion.
 */
internal object ReglesLayout {
    /**
     * Balises SPÉCIALES d'un layout (hors classes de vues — pas de
     * tailles exigées) : `<merge>` (fusion), `<include>` (inclusion),
     * `<fragment>` (support), `<requestFocus>`, et la racine de
     * data-binding `<layout>` avec `<variable>`/`<import>`/`<data>`.
     */
    private val BALISES_SPECIALES: Set<String> =
        setOf(
            "merge", "include", "fragment", "requestFocus",
            "layout", "variable", "import", "data",
        )

    /**
     * `xml.manqueXmlnsAndroid` : un attribut `android:` est utilisé et
     * AUCUN élément du document ne déclare `xmlns:android` — le marqueur
     * va sur le NOM de la racine (c'est là qu'Android Studio l'insère).
     * Conservatoire X4 : sans usage du préfixe, SILENCE (un layout
     * `tools:` seul n'exige rien).
     */
    internal fun regleXmlnsAndroid(
        document: DocumentXml,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val root = document.root ?: return
        var prefixUsed = false
        var declare = false
        fun sonder(element: XmlElement) {
            for (attribute in element.attributes) {
                if (attribute.isXmlns) {
                    if (attribute.prefixDeclare == "android") declare = true
                } else if (attribute.prefix == "android") {
                    prefixUsed = true
                }
            }
            element.children.forEach { sonder(it) }
        }
        document.roots.forEach { sonder(it) }
        if (prefixUsed && !declare) {
            diagnostics.add(
                DiagnosticXml(
                    code = CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID,
                    severity = SeverityXml.ERROR,
                    message = "xmlns:android manquant sur la racine « ${root.name} » (attribut android: utilisé)",
                    start = root.rangeName.start,
                    end = root.rangeName.end,
                ),
            )
        }
    }

    /**
     * `xml.taillesManquantes` : élément de layout SANS `layout_width`
     * ou `layout_height` — AVERTISSEMENT (le cadrage dit « hint, pas
     * error » : un include stylé ou un style parent peut l'expliquer).
     * Un seul marqueur par élément, sur le nom.
     */
    internal fun regleTaillesManquantes(
        element: XmlElement,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        if (element.name in BALISES_SPECIALES) return
        if (element.enEdit) return
        val width = element.valueAndroid("layout_width")
        val height = element.valueAndroid("layout_height")
        if (width == null || height == null) {
            diagnostics.add(
                DiagnosticXml(
                    code = CodesDiagnosticsXml.TAILLES_MANQUANTES,
                    severity = SeverityXml.WARNING,
                    message =
                        "layout_width/layout_height manquants sur « ${element.name} » " +
                            "(exigés par le gonfleur sauf style porteur)",
                    start = element.rangeName.start,
                    end = element.rangeName.end,
                ),
            )
        }
    }

    /**
     * `xml.idDuplique` : `@+id/…` déclaré DEUX FOIS dans le MÊME
     * fichier — marqueur sur la valeur du SECOND porteur (le premier
     * est la référence).
     */
    internal fun regleIdDuplicated(
        context: Context,
        vus: MutableMap<String, TextRange>,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val range = context.rangeId ?: return
        val identifiant = context.element.attribute("android:id")?.value?.substringAfter("@+id/") ?: return
        val first = vus[identifiant]
        if (first != null) {
            diagnostics.add(
                DiagnosticXml(
                    code = CodesDiagnosticsXml.ID_DUPLICATED,
                    severity = SeverityXml.ERROR,
                    message = "identifiant « $identifiant » déjà déclaré dans ce fichier",
                    start = range.start,
                    end = range.end,
                ),
            )
        } else {
            vus[identifiant] = range
        }
    }

    /** Passe de fichier : [regleIdDuplique] sur chaque contexte. */
    internal fun regleIdsDupliques(
        contexts: List<Context>,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val vus = mutableMapOf<String, TextRange>()
        for (context in contexts) {
            regleIdDuplicated(context, vus, diagnostics)
        }
    }

    /**
     * `xml.includeSansLayout` : `<include>` sans attribut `layout`
     * (sans préfixe — c'est la convention du gonfleur).
     */
    internal fun regleIncludeWithoutLayout(
        element: XmlElement,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        if (element.name != "include") return
        if (element.attribute("layout") != null) return
        diagnostics.add(
            DiagnosticXml(
                code = CodesDiagnosticsXml.INCLUDE_WITHOUT_LAYOUT,
                severity = SeverityXml.ERROR,
                message = "<include> sans attribut layout (la vue incluse est inconnue)",
                start = element.rangeName.start,
                end = element.rangeName.end,
            ),
        )
    }

    /**
     * `xml.mergeNonRacine` : `<merge>` imbriqué (parent non null) ou
     * seconde racine — le gonfleur n'admet merge QU'en racine.
     */
    internal fun regleMergeNonRoot(
        element: XmlElement,
        isFirstRoot: Boolean,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        if (element.name != "merge") return
        if (element.parent == null && isFirstRoot) return
        diagnostics.add(
            DiagnosticXml(
                code = CodesDiagnosticsXml.MERGE_NON_ROOT,
                severity = SeverityXml.ERROR,
                message = "<merge> admis uniquement comme racine d'un layout",
                start = element.rangeName.start,
                end = element.rangeName.end,
            ),
        )
    }
}
