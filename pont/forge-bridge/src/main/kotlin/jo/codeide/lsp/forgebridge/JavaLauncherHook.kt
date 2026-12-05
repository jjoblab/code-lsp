// Lot 3 — l'implémentation du crochet SPI du lanceur lspjava : c'est CE
// fichier (et le service META-INF/services qui va avec) qui relie le
// lanceur `--forge` au pont, sans dépendance de compilation :java → pont.
package jo.codeide.lsp.forgebridge

import jo.codeide.lsp.forgebridge.feed.FileWorkspaceSource
import jo.codeide.lsp.java.CompilationEnvironment
import jo.codeide.lsp.java.launcher.ForgeBridgeHook
import java.nio.file.Path

/**
 * Le crochet du lanceur `lspjava --forge <projet>` : branche le pont
 * [ForgeBridge] sur l'environnement vivant, avec la source FICHIER du
 * contrat (`<racine>/.forge/workspace-contract.json`).
 *
 * Vrai ssi le contrat a été lu et l'alimentation effectuée ; faux = repli
 * tolérant (le pont a déjà journalisé la raison — le moteur continue).
 */
public class JavaLauncherHook : ForgeBridgeHook {

    /** @see ForgeBridgeHook.connect */
    override fun connect(environment: CompilationEnvironment, forgeRoot: Path): Boolean {
        val bridge = ForgeBridge(environment, FileWorkspaceSource(forgeRoot))
        return bridge.connect() is ForgeBridge.BridgeState.Connected
    }
}
