// Lot 3-bis — l'implémentation du crochet SPI du lanceur lspkotlin :
// relie `--forge <projet>` au pont Kotlin (agrégation multi-modules).
package jo.codeide.lsp.forgebridge

import jo.codeide.lsp.forgebridge.feed.ContractReading
import jo.codeide.lsp.forgebridge.feed.KotlinFeeder
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import jo.codeide.lsp.kotlin.launcher.ForgeBridgeHook
import java.nio.file.Path

/**
 * Le crochet du lanceur `lspkotlin --forge <projet>` : branche le pont sur
 * la session du moteur Kotlin, avec la source FICHIER du contrat.
 *
 * Vrai ssi le contrat a été lu et l'alimentation effectuée ; faux = repli
 * tolérant (journalisé — la session vit sur son régime figé).
 */
public class KotlinLauncherHook : ForgeBridgeHook {

    /** @see ForgeBridgeHook.connect */
    override fun connect(session: KotlinLanguageSession, forgeRoot: Path): Boolean {
        val source = jo.codeide.lsp.forgebridge.feed.FileWorkspaceSource(forgeRoot)
        val reading: ContractReading = source.read() ?: return false
        reading.contract.importGaps.forEach { gap ->
            System.err.println(
                "pont : écart d'import de ${gap.file} — ${gap.message} (${gap.severity})"
            )
        }
        val feeder = KotlinFeeder(
            jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique,
            session,
        )
        return feeder.feedAll(reading.contract).let { true }
    }
}
