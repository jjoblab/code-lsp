package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement

/**
 * Règles de MANIFEST (XE4, LSP_XML.md §5 — `xml.composantSansNom`)
 * — le genre MANIFEST est déduit de l'URI (finissant par
 * `AndroidManifest.xml`) ; conservatoire X4 : un manifest non reconnu
 * comme tel ne passe jamais ici.
 *
 * v0.134.4 — `xml.manifestSansPackage` RETIRÉ : faux positif AGP 8+.
 * Depuis AGP 8, l'attribut `package` du manifest est INTERDIT (le
 * namespace vit dans `build.gradle` — `namespace "…"`) : le signaler
 * comme ERREUR sur tout projet moderne était l'inverse de la vérité
 * (le diagnostic s'appliquerait à 100 % des manifests corrects).
 */
internal object ReglesManifest {
    /** Composants d'`<application>` exigeant `android:name`. */
    private val COMPOSANTS: Set<String> =
        setOf("activity", "activity-alias", "service", "receiver", "provider")

    /**
     * Diagnostique un manifest — ordre du parcours ; la SESSION trie
     * par position.
     */
    internal fun diagnose(document: DocumentXml): List<DiagnosticXml> {
        val diagnostics = mutableListOf<DiagnosticXml>()
        val manifest =
            document.roots.firstOrNull { it.name == "manifest" } ?: return diagnostics
        regleComposantWithoutName(manifest, diagnostics)
        return diagnostics
    }

    /**
     * `xml.composantSansNom` : composant d'`<application>` (activity,
     * service, receiver, provider, activity-alias) sans `android:name`
     * — conservatoire : les BALISES inconnues ne sont pas concernées
     * (ce n'est pas un composant déclaré).
     */
    private fun regleComposantWithoutName(
        manifest: XmlElement,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        for (application in manifest.children.filter { it.name == "application" }) {
            for (composant in application.children) {
                val isComposant = composant.name in COMPOSANTS
                if (isComposant && composant.attribute("android:name") == null) {
                    diagnostics.add(
                        DiagnosticXml(
                            code = CodesDiagnosticsXml.COMPOSANT_WITHOUT_NAME,
                            severity = SeverityXml.ERROR,
                            message = "<${composant.name}> sans attribut android:name",
                            start = composant.rangeName.start,
                            end = composant.rangeName.end,
                        ),
                    )
                }
            }
        }
    }
}
