package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.api.ViewNamesXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.completion.CompletionXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement

/**
 * Règle `xml.tagInconnu` (XE4, LSP_XML.md §3 X4 — la couture
 * CONSERVATRICE par construction) : une balise de classe inconnue
 * n'est signalée que si le CATALOGUE plateforme, la VUE DE NOMS du
 * classpath (projet compris — l'index fusion porte les classes du
 * projet) et le DOM sont TOUS d'accord pour dire qu'elle n'existe pas.
 *
 * Garde X4 : vue de noms absente (index froid) ou catalogue absent →
 * SILENCE — jamais de « classe inconnue » à chaud ; les balises
 * SPÉCIALES du layout et les balises pleinement QUALIFIÉES inconnues
 * du classpath restent couvertes par la vue de noms.
 */
internal object ReglesTagUnknown {
    /**
     * Diagnostique les balises inconnues d'un document — ordre du
     * parcours ; la SESSION trie par position.
     *
     * @param document DOM du layout.
     * @param catalogue catalogue plateforme (balises connues du SDK).
     * @param vueNoms vue de noms du classpath (`null` = garde active).
     */
    internal fun diagnose(
        document: DocumentXml,
        catalog: CatalogPlateforme?,
        viewNames: ViewNamesXml?,
    ): List<DiagnosticXml> {
        if (catalog == null || viewNames == null) return emptyList()
        val diagnostics = mutableListOf<DiagnosticXml>()
        for (root in document.roots) {
            sonder(root, catalog, viewNames, diagnostics)
        }
        return diagnostics
    }

    /** Sonne un élément (récursivement) : balise de classe inconnue ? */
    private fun sonder(
        element: XmlElement,
        catalog: CatalogPlateforme,
        viewNames: ViewNamesXml,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val candidate = isBaliseOfClass(element)
        if (candidate && !known(element, catalog, viewNames)) {
            diagnostics.add(
                DiagnosticXml(
                    code = CodesDiagnosticsXml.TAG_UNKNOWN,
                    severity = SeverityXml.ERROR,
                    message = "balise « ${element.name} » : classe introuvable (SDK et classpath)",
                    start = element.rangeName.start,
                    end = element.rangeName.end,
                ),
            )
        }
        for (child in element.children) {
            sonder(child, catalog, viewNames, diagnostics)
        }
    }

    /** Balise CANDIDATE à la vérification de classe (pas une spéciale). */
    private fun isBaliseOfClass(element: XmlElement): Boolean =
        element.name !in CompletionXml.BALISES_SPECIALES_NAMES && !element.name.contains('.')

    /**
     * La balise est-elle CONNUE (catalogue par nom simple, ou vue de
     * noms — une classe du classpath portant ce nom simple existe) ?
     */
    private fun known(
        element: XmlElement,
        catalog: CatalogPlateforme,
        viewNames: ViewNamesXml,
    ): Boolean =
        catalog.chainOf(element.name) != null ||
            viewNames.namesCommencantPer(element.name, LIMIT_PROBE).isNotEmpty()

    /** Une seule réponse suffit (garde minimale de la couture). */
    private const val LIMIT_PROBE: Int = 1
}
