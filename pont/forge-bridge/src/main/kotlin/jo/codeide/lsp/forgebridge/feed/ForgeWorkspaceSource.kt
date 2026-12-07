// Lot 2 (vague vivante) — la source FORGE du contrat : le moteur Forge est
// un processus qui parle le protocole « espace de travail » (version 15,
// chantier 8 de la feuille de route Forge) ; cette source lance (ou rejoint)
// le moteur par la bibliothèque cliente officielle `jo.forge:client` et
// traduit ses quatre réponses (open, classpath, android, prepare) en contrat
// NEUTRE [WorkspaceContract] — le pont et les moteurs ne changent PAS.
// Identifiants anglais, KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.AndroidFacet
import jo.codeide.lsp.forgebridge.contract.ClasspathEntry
import jo.codeide.lsp.forgebridge.contract.ExplodedAar
import jo.codeide.lsp.forgebridge.contract.ImportGap
import jo.codeide.lsp.forgebridge.contract.KotlinProbe
import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import jo.forge.api.WorkspaceAar
import jo.forge.api.WorkspaceAndroidData
import jo.forge.api.WorkspaceClasspathEntry
import jo.forge.api.WorkspaceClasspaths
import jo.forge.api.WorkspaceModel
import jo.forge.api.WorkspaceModule as ForgeModuleApi
import jo.forge.api.WorkspacePrepared
import jo.forge.client.EngineClient
import jo.forge.client.JavaVmLauncher
import jo.forge.client.VmSpec
import java.nio.file.Path
import java.util.function.Consumer

/**
 * La source FORGE VIVANTE : le fournisseur d'espace de travail est le moteur
 * Forge lui-même, lancé en processus enfant (sur appareil : `app_process` ;
 * en développement : `java`) et interrogé par ses demandes `workspace/…` du
 * protocole 15. Elle implémente [WorkspaceSource] : le pont `ForgeBridge`
 * n'y voit AUCUNE différence avec le fichier — seule l'ORIGINE du contrat
 * change (l'ADR racine : le contrat est NEUTRE, plusieurs fournisseurs le
 * servent).
 *
 * Cycle de vie (miroir des conventions Forge, reprise honnête) :
 *  - à la construction : rien ne se lance (la source est FROIDE) ;
 *  - à [read] : le moteur est lancé UNE fois (paresseux) puis la séquence
 *    open → classpath (par module) → android (par module Android) → prepare
 *    est exécutée et pliée en contrat ; un échec de lancement ou une
 *    version trop ancienne (protocole < 15) rend un [ReadingIssue] NON
 *    fatal : le pont replie sur la dérivation disque et le DIT ;
 *  - à la fermeture du client LSP : [close] coupe le moteur (l'arrêt suit
 *    le canal, miroir du contrat de cycle de vie du client Forge).
 *
 * @param projectRoot la racine du projet à servir.
 * @param classpathEntries le classpath du MOTEUR Forge (les jars api,
 *   client, json, engine… assemblés par la distribution ou l'hôte) ; vide =
 *   la source tente `java -cp` avec le classpath du processus courant
 *   (développement).
 * @param heapMb le tas maximal du processus moteur (défaut : 512).
 * @param journal le consommateur des messages (null : stderr) — les étapes
 *   du lancement et les chutes y passent (le pont n'a JAMAIS de silence).
 */
public class ForgeWorkspaceSource(
    private val projectRoot: Path,
    private val classpathEntries: List<String> = emptyList(),
    private val heapMb: Int = 512,
    private val journal: Consumer<String>? = null,
) : WorkspaceSource, AutoCloseable {

    /** Le client du moteur (null = pas encore lancé). */
    private var client: EngineClient? = null

    /** L'échec d'une tentative de lancement (null = aucune tentative). */
    private var launchIssue: String? = null

    /** Le diagnostic du dernier repli (null = aucun échec) — SONDE de
     *  banc : le lot 8 l'affiche honnêtement au lieu d'un échec muet. */
    public fun launchDiagnostic(): String? = launchIssue

    /** L'empreinte servie par la dernière lecture (null = jamais). */
    private var lastFingerprint: String? = null

    /**
     * Lit le contrat : lance le moteur au premier appel, exécute la
     * séquence open → PREPARE (les générations : résolution, BuildConfig,
     * ViewBinding, KSP — le classpath `resolved` n'existe qu'après la
     * résolution, le service Forge le DIT : « le pont demande prepare
     * d'abord ») → classpath par module → android par module, puis plie le
     * tout en contrat NEUTRE.
     *
     * Ne lève JAMAIS : les échecs (moteur introuvable, protocole trop
     * ancien, projet illisible) rendent null — la source est dite
     * « en repli » et le pont le signale.
     */
    override public fun read(): ContractReading? {
        val engine = ensureClient() ?: return null
        return try {
            val contract = readContract(engine)
            lastFingerprint = contract.fingerprint
            ContractReading(contract, projectRoot)
        } catch (issue: ForgeReadException) {
            log("source forge : ${issue.message} — repli tolérant")
            null
        }
    }

    /** L'empreinte de la dernière lecture servie (null = jamais lue). */
    override public fun fingerprint(): String? = lastFingerprint

    /** Couvre le moteur (arrêt propre — suit la fermeture du canal). */
    override public fun close() {
        try {
            client?.shutdown()?.get(5, java.util.concurrent.TimeUnit.SECONDS)
        } catch (error: Exception) {
            log("source forge : arrêt du moteur échoué (${error.message}) — ignoré")
        }
        client = null
    }

    // ---- Internes ---------------------------------------------------------

    /**
     * Lance le moteur UNE fois (paresseux) ; rend le client ou null avec
     * [launchIssue] rempli (une seule tentative : le lancement ne se
     * bataille pas — l'échec est une information, pas une boucle).
     */
    private fun ensureClient(): EngineClient? {
        if (client != null) return client
        if (launchIssue != null) return null
        val entries = classpathEntries.ifEmpty {
            System.getProperty("java.class.path").split(java.io.File.pathSeparator)
        }
        return try {
            // L'environnement relayé au moteur : ANDROID_HOME/
            // ANDROID_SDK_ROOT (le localisateur d'outils Android du moteur
            // les lit pour trouver android.jar — miroir de la coquelle
            // Forge qui relaie son environnement au processus enfant).
            val relayedEnv = buildMap {
                listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").forEach { key ->
                    System.getenv(key)?.let { value -> put(key, value) }
                }
            }
            val spec = VmSpec(
                entries,
                "jo.forge.engine.bootstrap.EngineMain",
                heapMb,
                emptyList(),
                relayedEnv,
            )
            val engine = EngineClient.launch(
                JavaVmLauncher(),
                spec,
                "code-lsp-pont",
                { },
                { log("source forge : le moteur est MORT — repli tolérant") },
                null,
            )
            if (!engine.workspaceAvailable()) {
                engine.shutdown().get(5, java.util.concurrent.TimeUnit.SECONDS)
                launchIssue = "le moteur Forge ne parle pas le protocole " +
                    "espace de travail (version ${engine.hello().protocolMax()} < 15)"
                log("source forge : $launchIssue")
                null
            } else {
                client = engine
                engine
            }
        } catch (error: Exception) {
            launchIssue = "lancement du moteur Forge impossible : ${error.message}"
            log("source forge : $launchIssue")
            null
        }
    }

    /**
     * La séquence complète : PRÉPARATION d'abord (résolution, BuildConfig,
     * ViewBinding, KSP — le service `workspace/classpath` ne sert les entrées
     * qu'UNE FOIS la résolution tournée, et le modèle `open` ne rend les
     * racines générées qu'UNE FOIS créées sur le disque : prepare AVANT
     * open), puis le modèle, puis classpath et Android par module.
     */
    private fun readContract(engine: EngineClient): WorkspaceContract {
        // PRÉPARATION : résolution, BuildConfig, ViewBinding, KSP — les
        // racines générées existent après, le classpath aussi. Un échec
        // (SDK absent, réseau coupé) n'est PAS fatal : le contrat servi
        // sans classpath résolu reste HONNÊTE (resolveDependencies
        // re-tournera au prochain build) — la source le journalise.
        try {
            await(engine.workspacePrepare(projectRoot.toString(), ""))
        } catch (issue: Exception) {
            val cause = issue.cause?.let { " (cause : ${it.javaClass.simpleName} : ${it.message})" } ?: ""
            log(
                "source forge : la préparation a échoué (${issue.javaClass.simpleName}" +
                    ": ${issue.message})$cause — contrat servi SANS classpath résolu ni générations",
            )
        }
        // Le modèle APRÈS la préparation : les racines générées existent
        // désormais (le service open les filtre par présence sur le disque).
        val model = await(engine.workspaceOpen(projectRoot.toString()))
        val modules = model.modules().map { module ->
            val classpaths = await(
                engine.workspaceClasspath(projectRoot.toString(), module.name(), "compile"),
            )
            val androidData = if (module.android()) {
                await(engine.workspaceAndroid(projectRoot.toString(), module.name()))
            } else {
                null
            }
            moduleOf(model, module, classpaths, androidData)
        }
        return WorkspaceContract(
            formatVersion = jo.codeide.lsp.forgebridge.contract.CONTRACT_FORMAT_VERSION,
            projectRoot = projectRoot.toString(),
            modules = modules,
            importGaps = model.importGaps().map { ImportGap(file = modelRootOf(model), message = it) },
            // L'empreinte du contrat : la racine + les empreintes de classpath
            // de chaque module (les sha256 servis par le résolveur Forge) —
            // DEUX contrats de même empreinte décrivent le même espace de
            // travail, le pont court-circuite la reconfiguration.
            fingerprint = "forge:" + projectRoot + "|" +
                modules.joinToString(separator = "|") { module ->
                    module.name + ":" +
                        module.classpathEntries.joinToString(",") { it.sha256 ?: it.jar }
                },
        )
    }

    /** Plie un module du protocole en module du contrat NEUTRE. */
    private fun moduleOf(
        model: WorkspaceModel,
        module: ForgeModuleApi,
        classpaths: WorkspaceClasspaths,
        androidData: WorkspaceAndroidData?,
    ): WorkspaceModule {
        val generatedRoots = module.generatedRoots()
        return WorkspaceModule(
            name = module.name(),
            language = module.language(),
            sourceRoots = module.sourceRoots() + generatedRoots,
            javaRelease = module.javaRelease(),
            android = androidData?.let { androidFacetOf(it) },
            classpathEntries = classpaths.entries().map { entry ->
                ClasspathEntry(
                    coordinate = entry.coordinate(),
                    jar = entry.path(),
                    sha256 = entry.sha256(),
                    packaging = entry.packaging(),
                    exploded = entry.explodedDirectory(),
                )
            },
            kotlin = KotlinProbe(
                compose = module.composeActive(),
                compilerPlugins = module.compilerPlugins(),
            ),
        )
    }

    /** Plie les données Android du protocole en facette du contrat. */
    private fun androidFacetOf(data: WorkspaceAndroidData): AndroidFacet = AndroidFacet(
        namespace = data.namespace(),
        applicationId = data.applicationId(),
        minSdk = if (data.minSdk() > 0) data.minSdk() else null,
        targetSdk = if (data.targetSdk() > 0) data.targetSdk() else null,
        compileSdk = if (data.compileSdk() > 0) data.compileSdk() else null,
        resourceDirs = data.resourceDirs(),
        manifest = data.manifest(),
        viewBinding = data.viewBinding(),
        dataBinding = data.dataBinding(),
        buildConfig = data.buildConfig(),
        nonTransitiveRClass = data.nonTransitiveRClass(),
        nonFinalResIds = data.nonFinalResIds(),
        resValues = data.resValues().associate { "${it.type()}:${it.name()}" to it.value() },
        buildConfigFields = data.buildConfigFields().associate { it.name() to "${it.type()} ${it.value()}" },
        androidJar = data.androidJar(),
        explodedAars = data.aars().map { aar ->
            ExplodedAar(
                coordinate = aar.coordinate(),
                directory = aar.directory(),
                manifest = aar.manifest(),
                resDirectory = aar.resDirectory(),
                rTxt = aar.rTxt(),
            )
        },
    )

    /** Le fichier d'origine des écarts d'import (le descripteur du projet). */
    private fun modelRootOf(model: WorkspaceModel): String =
        Path.of(model.projectRoot(), "build.gradle.kts").let { candidate ->
            if (java.nio.file.Files.isRegularFile(candidate)) candidate.toString()
            else Path.of(model.projectRoot(), "build.gradle").toString()
        }

    /** Débloque un futur Forge (60 s — miroir du délai du client). */
    private fun <T> await(future: java.util.concurrent.CompletableFuture<T>): T =
        future.get(90, java.util.concurrent.TimeUnit.SECONDS)

    /** Journalise (stderr par défaut : jamais stdout — le fil LSP). */
    private fun log(message: String) {
        when (val sink = journal) {
            null -> System.err.println(message)
            else -> sink.accept(message)
        }
    }

    /** L'échec de lecture Forge (aucune exception ne traverse le pont). */
    private class ForgeReadException(message: String) : Exception(message)
}
