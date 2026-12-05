// Lot 3-ter — l'implémentation du crochet SPI du lanceur lspxml : relie
// `--forge <projet>` au pont XML (racines res, AAR explosés, plateforme).
package jo.codeide.lsp.forgebridge

import jo.codeide.lsp.forgebridge.feed.FileWorkspaceSource
import jo.codeide.lsp.forgebridge.feed.XmlFeeder
import jo.lspxml.api.XmlLanguageSession
import jo.lspxml.launcher.ForgeBridgeHook
import java.nio.file.Path

/**
 * Le crochet du lanceur `lspxml --forge <projet>` : branche le pont sur
 * la session du moteur XML, avec la source FICHIER du contrat.
 *
 * Vrai ssi le contrat a été lu et l'alimentation effectuée ; faux = repli
 * tolérant (journalisé — la session vit sur son régime figé).
 */
public class XmlLauncherHook : ForgeBridgeHook {

    /** @see ForgeBridgeHook.connect */
    override fun connect(session: XmlLanguageSession, forgeRoot: Path): Boolean {
        val source = FileWorkspaceSource(forgeRoot)
        val reading = source.read() ?: return false
        reading.contract.importGaps.forEach { gap ->
            System.err.println(
                "pont : écart d'import de ${gap.file} — ${gap.message} (${gap.severity})"
            )
        }
        val feeder = XmlFeeder(
            jo.lspxml.api.ServiceEngineLanguageXml.unique(),
            session,
        )
        feeder.feedAll(reading.contract)
        return true
    }
}
