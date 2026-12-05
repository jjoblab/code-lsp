// Lot 3-bis de la refonte fournisseur d'espace de travail : le crochet SPI
// du lanceur `lspkotlin --forge <projet>` — MIROIR de celui de lspjava. Le
// lanceur Kotlin ne dépend PAS du pont à la compilation (ServiceLoader le
// découvre sur le classpath : la distribution embarque le jar du pont).
package jo.codeide.lsp.kotlin.launcher

import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import java.nio.file.Path

/**
 * Le crochet d'alimentation « espace de travail » du serveur lspkotlin :
 * branche le fournisseur d'espace de travail sur la SESSION du moteur.
 *
 * L'implémentation de référence vit dans `:forge-bridge` (fichier
 * META-INF/services — ServiceLoader) ; elle rend VRAI si le pont a lu le
 * contrat et alimenté la session, FAUX en repli tolérant (contrat
 * absent : la session vit sur son régime figé et le rootUri annoncé).
 */
public fun interface ForgeBridgeHook {

    /**
     * Branche le fournisseur d'espace de travail du projet donné sur la
     * session.
     *
     * @param session la session de langage (possédée par le lanceur).
     * @param forgeRoot la racine du projet servie par le fournisseur.
     * @return vrai ssi le contrat a été lu et l'alimentation effectuée ;
     *   faux = repli tolérant (journalisé par l'implémentation).
     */
    public fun connect(session: KotlinLanguageSession, forgeRoot: Path): Boolean
}
