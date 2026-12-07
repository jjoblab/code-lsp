// Lot 2 — le NOYAU du pont : traduire un contrat d'espace de travail en
// ALIMENTATION VIVANTE du moteur Java. Le pont dépend du :java par ses
// surfaces publiques vivantes (CompilationEnvironment,
// ContractAndroidEngine) — AUCUNE modification du moteur : le lot 0.4 a
// constaté « AUCUN manque » côté Java.
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import jo.codeide.lsp.java.CompilationEnvironment
import jo.codeide.lsp.java.androidproject.ContractAndroidEngine
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Le traducteur contrat → moteur Java : pour chaque module du contrat,
 * UNE seule opération moteur — [CompilationEnvironment.replaceContextModule]
 * avec racines (y compris générées), classpath ordonné, niveau Java et le
 * contrat Android traduit CHAMP POUR CHAMP.
 *
 * Garanties (vérifiées par les tests du lot 2) :
 *  - **sémantiques replaceAll** : la fiche 034 verrouille « remplacement
 *    redondant = no-op » côté moteur — le pont peut pousser deux fois le
 *    même contexte sans effet ni notification parasite ;
 *  - **racines validées** : les racines inexistantes sont FILTRÉES (la
 *    garde `isDirectory` du moteur les refuserait — le pont les retire
 *    AVANT et le journalise) ;
 *  - **ordre du classpath conservé** (l'ordre fait partie du contrat) ;
 *  - **routeur posé** : le routeur fichier → module du moteur résout par
 *    préfixe de racine source (la plus LONGUE racine gagne — miroir du
 *    longest-match du routeur de classpath du moteur) ;
 *  - **l'android.jar rejoint le classpath** (régime pré-classpath du
 *    moteur — l'option `--android-jar` de la ligne de commande figée,
 *    mais VIVANTE).
 *
 * Le traducteur est PUR par rapport au moteur : il ne touche ni le
 * routeur d'autres sources, ni l'index partagé (le pont n'en possède
 * pas — l'ancien hôte le possédait ; le pont est UNE alimentation).
 *
 * @param environment l'environnement de compilation VIVANT, possédé par
 *   l'appelant (le pont ne le libère JAMAIS — miroir du contrat hôte).
 */
public class JavaFeeder(
    private val environment: CompilationEnvironment,
) {

    /**
     * Traduit un module du contrat en un contexte moteur : racines +
     * classpath + niveau + contrat Android, UNE opération replaceAll.
     *
     * @param module le module du contrat.
     * @return le rapport de la traduction (racines retenues, jars retenus,
     *   entrées ignorées avec raison — l'honnêteté du pont : chaque
     *   entrée ignorée est journalisée, jamais silencieuse).
     */
    public fun feedModule(module: WorkspaceModule): FeedReport {
        val roots = module.sourceRoots
            .map(Paths::get)
            .filter { Files.isDirectory(it) }
        val jars = module.classpathEntries
            .filter { it.jar.isNotBlank() }
            .map { Paths.get(it.jar) }
            .filter { Files.isRegularFile(it) }
            .toMutableList()
        module.android?.androidJar
            ?.let { Paths.get(it) }
            ?.takeIf { Files.isRegularFile(it) }
            ?.let { jars.add(it) }
        val level = module.javaRelease.toString()
        environment.replaceContextModule(
            module = module.name,
            roots = roots,
            jars = jars,
            level = level,
            projectAndroid = module.android?.let(::translateAndroid),
        )
        val ignoredRoots = module.sourceRoots.count { !Files.isDirectory(Paths.get(it)) }
        val ignoredJars = module.classpathEntries.count { entry ->
            entry.jar.isBlank() || !Files.isRegularFile(Paths.get(entry.jar))
        }
        return FeedReport(
            module = module.name,
            roots = roots.size,
            jars = jars.size,
            ignoredRoots = ignoredRoots,
            ignoredJars = ignoredJars,
        )
    }

    /**
     * Alimente TOUS les modules d'un contrat (dans l'ordre du contrat) et
     * pose le ROUTEUR fichier → module sur l'environnement.
     *
     * Le routeur : préfixe de racine source, la PLUS LONGUE racine gagne
     * (un document `…/app/src/main/java/…` appartient à `app`, pas à une
     * racine générée plus courte). Les chemins du CONTRAT sont absolus ;
     * le routeur normalise en chemin ABSOLU canonique — le miroir du
     * « routerFileModule relu à chaque requête » (fiche 047) reste : le
     * pont pose la fonction UNE fois, elle lit l'instantané courant des
     * racines du pont (mis à jour à chaque alimentation).
     *
     * @param contract le contrat d'espace de travail.
     * @return le rapport agrégé de l'alimentation.
     */
    public fun feedAll(contract: WorkspaceContract): List<FeedReport> {
        val reports = contract.modules.map(::feedModule)
        installRouter(contract)
        return reports
    }

    /**
     * Pose le routeur fichier → module d'après les racines du contrat
     * (le contrat peut évoluer entre deux alimentations : le routeur lit
     * l'instantané COURANT).
     */
    private fun installRouter(contract: WorkspaceContract) {
        val rootsByModule = contract.modules
            .flatMap { module -> module.sourceRoots.map { module.name to Paths.get(it).toAbsolutePath().normalize() } }
        environment.routerFileModule = { path ->
            val target = Paths.get(path).toAbsolutePath().normalize()
            rootsByModule
                .filter { (_, root) -> target.startsWith(root) }
                .maxByOrNull { (_, root) -> root.toString().length }
                ?.first
        }
    }

    /**
     * Traduit la facette Android du CONTRAT en contrat Android du MOTEUR —
     * champ pour champ, SANS traduction ni perte (le miroir exact des 16
     * champs, vérifié par le test de parité du lot 2 : chaque champ du
     * contrat moteur doit venir du champ du contrat de données).
     *
     * @param facet la facette Android du contrat.
     * @return le contrat Android du moteur Java.
     */
    private fun translateAndroid(facet: jo.codeide.lsp.forgebridge.contract.AndroidFacet): ContractAndroidEngine =
        ContractAndroidEngine(
            namespace = facet.namespace,
            applicationId = facet.applicationId,
            minSdk = facet.minSdk,
            targetSdk = facet.targetSdk,
            compileSdk = facet.compileSdk,
            directoriesRes = facet.resourceDirs.map(Paths::get),
            manifest = facet.manifest?.let(Paths::get),
            viewBinding = facet.viewBinding,
            dataBinding = facet.dataBinding,
            buildConfig = facet.buildConfig,
            nonTransitiveRClass = facet.nonTransitiveRClass,
            nonFinalResIds = facet.nonFinalResIds,
            resValues = facet.resValues,
            buildConfigFields = facet.buildConfigFields,
            // Lot 4 : les R.txt des AAR EXPLOSÉS du fournisseur (R
            // transitifs des bibliothèques) — existants seuls.
            filesRTxt = facet.explodedAars
                .map { it.rTxt }
                .filter { it.isNotBlank() }
                .map(Paths::get)
                .filter { Files.isRegularFile(it) },
        )
}

/**
 * Le rapport d'alimentation d'un module — l'honnêteté du pont : chaque
 * entrée ignorée (racine inexistante, jar absent) est comptée et
 * journalisée, jamais silencieuse.
 *
 * @property module le nom du module alimenté.
 * @property roots le nombre de racines sources RETENUES.
 * @property jars le nombre d'entrées de classpath RETENUES.
 * @property ignoredRoots le nombre de racines IGNORÉES (inexistantes).
 * @property ignoredJars le nombre de jars IGNORÉS (absents ou vides).
 */
public data class FeedReport(
    public val module: String,
    public val roots: Int,
    public val jars: Int,
    public val ignoredRoots: Int = 0,
    public val ignoredJars: Int = 0,
) {
    /** Vrai ssi l'alimentation du module est SANS perte. */
    public val lossless: Boolean get() = ignoredRoots == 0 && ignoredJars == 0
}
