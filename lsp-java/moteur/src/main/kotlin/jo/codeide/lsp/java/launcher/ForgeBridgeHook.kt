// Lot 3 de la refonte fournisseur d'espace de travail (docs/REFONTE-
// FOURNISSEUR-ESPACE-TRAVAIL.md) : le crochet SPI par lequel le lanceur
// `lspjava --forge <projet>` invoque le pont SANS dépendre de lui au moment
// de la compilation (pattern des extensions de serveur de référence : le
// pont vit sur le CLASSPATH, découvert par ServiceLoader — la distribution
// l'embarque à côté du jar moteur, AUCUNE dépendance de compilation
// :java → :forge-bridge qui serait circulaire).
package jo.codeide.lsp.java.launcher

import jo.codeide.lsp.java.CompilationEnvironment
import java.nio.file.Path

/**
 * Le crochet d'alimentation « espace de travail » : branche un fournisseur
 * de contrat sur l'ENVIRONNEMENT VIVANT du moteur.
 *
 * L'implémentation de référence vit dans le module `:forge-bridge`
 * (fichier `META-INF/services` — ServiceLoader) ; elle rend VRAI si le
 * pont a pu lire le contrat et alimenter l'environnement, FAUX en repli
 * tolérant (contrat absent : le moteur continue sur sa dérivation disque
 * et son régime figé — jamais un échec de session).
 */
public fun interface ForgeBridgeHook {

    /**
     * Branche le fournisseur d'espace de travail du projet donné sur
     * l'environnement.
     *
     * @param environment l'environnement vivant (possédé par le lanceur).
     * @param forgeRoot la racine du projet servie par le fournisseur
     *   (le contrat vit sous `<racine>/.forge/workspace-contract.json`).
     * @return vrai ssi le contrat a été lu et l'alimentation effectuée ;
     *   faux = repli tolérant (journalisé par l'implémentation).
     */
    public fun connect(environment: CompilationEnvironment, forgeRoot: Path): Boolean
}
