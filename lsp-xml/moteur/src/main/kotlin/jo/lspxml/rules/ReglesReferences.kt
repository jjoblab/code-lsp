package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement
import jo.lspxml.resolution.ReferencesXml
import jo.lspxml.resources.IndexResources

/**
 * Règle `xml.referenceNonResolue` (XE3, LSP_XML.md §4.4 — « référence
 * `@color/…`/`@string/…` non résolue (projet + framework), jamais
 * pendant que l'index est froid — garde dumb mode ») : une COUTURE
 * (elle interroge l'index projet et le catalogue plateforme), pas une
 * règle pure du DOM.
 *
 * Garde X4 : `@+id/…` DÉCLARE (jamais signalé) ; `@android:…` n'est
 * signalé que si le catalogue PROUVE l'absence (public-final.xml) ;
 * index froid (aucune racine scannée) → SILENCE TOTAL.
 *
 * P3 (retour à l'ERREUR légitime — ADR 0120) : les ressources des
 * DÉPENDANCES (AAR) sont indexées — projet, bibliothèques et framework
 * sont couverts, une référence résolue nulle est un VRAI positif ; la
 * gravité remonte à ERREUR SAUF si un AAR est illisible (doute X4 :
 * l'index pourrait manquer — AVERTISSEMENT honnête).
 */
internal object ReglesReferences {
    /**
     * Diagnostique les références non résolues d'un document —
     * l'ordre est celui du parcours ; la SESSION trie par position.
     */
    internal fun diagnose(
        document: DocumentXml,
        index: IndexResources,
        catalog: CatalogPlateforme?,
    ): List<DiagnosticXml> {
        if (!index.isHot) return emptyList()
        val severity = if (index.douteux) SeverityXml.WARNING else SeverityXml.ERROR
        val diagnostics = mutableListOf<DiagnosticXml>()
        for (root in document.roots) {
            sonder(root, index, catalog, severity, diagnostics)
        }
        return diagnostics
    }

    /** Sonne un élément : chaque valeur de référence est éprouvée.
     *  XP2 : les attributs `tools:*` et `xmlns:*` sont IGNORÉS — aapt
     *  ne les traite pas comme des références réelles (ils servent au
     *  design-time uniquement). */
    private fun sonder(
        element: XmlElement,
        index: IndexResources,
        catalog: CatalogPlateforme?,
        severity: SeverityXml,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        for (attribute in element.attributes) {
            // XP2 : ignorer les attributs tools:* et xmlns:* — ils ne
            // sont pas des références réelles pour aapt.
            if (attribute.prefix == "tools" || attribute.prefix == "xmlns") continue
            val reference = referenceDEntry(attribute)
            if (reference != null && !ReferencesXml.isResolved(reference, index, catalog)) {
                diagnostics.add(
                    DiagnosticXml(
                        code = CodesDiagnosticsXml.REFERENCE_NON_RESOLVED,
                        severity = severity,
                        message =
                            "référence « ${reference.type}/${reference.name} » " +
                                "introuvable (projet, bibliothèques et framework)",
                        start = reference.rangeName.start,
                        end = reference.rangeName.end,
                    ),
                )
            }
        }
        for (child in element.children) {
            sonder(child, index, catalog, severity, diagnostics)
        }
    }

    /** Référence PORTÉE par un attribut (forme @ ou ?), sinon `null`. */
    private fun referenceDEntry(attribute: jo.lspxml.parse.XmlAttribute): ReferencesXml.Reference? {
        val value = attribute.value
        val range = attribute.rangeValue
        val candidate = value != null && range != null && isFormeReference(value)
        return if (candidate) {
            ReferencesXml.referenceSub(value!!, 0, range!!)
        } else {
            null
        }
    }

    /** L'attribut porte-t-il une FORME de référence (`@…` / `?…`) ? */
    private fun isFormeReference(value: String): Boolean =
        value.startsWith("@") || value.startsWith("?")
}
