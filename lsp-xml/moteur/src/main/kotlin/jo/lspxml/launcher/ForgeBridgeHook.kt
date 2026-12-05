// Lot 3-ter de la refonte fournisseur d'espace de travail : le crochet SPI
// du lanceur `lspxml --forge <projet>` — MIROIR de ceux de lspjava/lspkotlin.
package jo.lspxml.launcher

import jo.lspxml.api.XmlLanguageSession
import java.nio.file.Path

/**
 * Le crochet d'alimentation « espace de travail » du serveur lspxml :
 * branche le fournisseur d'espace de travail sur la SESSION du moteur.
 *
 * L'implémentation de référence vit dans `:forge-bridge` (fichier
 * META-INF/services — ServiceLoader) ; elle rend VRAI si le pont a lu
 * le contrat et alimenté la session, FAUX en repli tolérant.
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
    public fun connect(session: XmlLanguageSession, forgeRoot: Path): Boolean
}
