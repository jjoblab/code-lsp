// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : LE point
// d'entrée du serveur lspjava. Objectif : « java -jar lspjava.jar » suffit —
// le montage lsp4j (mode autonome, sérialiseur des capabilities maison,
// branchement du client, boucle d'écoute) vit ICI, une fois pour toutes,
// au lieu d'être réécrit par chaque intégrateur (USAGE.md §4 avant la
// refonte : le serveur « n'impose pas de binaire autonome » — c'était le
// fardeau d'intégration que cette étape supprime).
package jo.codeide.lsp.java.launcher

import jo.codeide.lsp.java.CompilationEnvironment
import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.protocol.ServerCapabilityCatalog
import java.util.ServiceLoader
import jo.codeide.lsp.java.protocol.JavaLanguageServer
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.services.LanguageClient
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.FileHandler
import java.util.logging.Level
import java.util.logging.LogManager
import java.util.logging.SimpleFormatter
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess

/** Le nom affiché du serveur sur la ligne de commande. */
private const val NAME: String = "lspjava"

/** Code de sortie d'une ligne de commande incorrecte (usage). */
private const val EXIT_USAGE: Int = 2

/** Code de sortie d'un échec d'exécution (transport, journal…). */
private const val EXIT_RUNTIME: Int = 1

/** Le texte d'aide affiché par --aide (et sur erreur d'usage). */
private val HELP: String = """
$NAME — serveur de langage Java de CodeIDE (protocole LSP 3.17)

USAGE
  $NAME [options]              serveur sur stdio (transport par défaut)
  $NAME --port 4444            serveur sur TCP localhost:4444 (un client)
  $NAME --port 0               port libre choisi par le système, affiché
                              sur stderr au démarrage

NOURRISSAGE (ce que le moteur attend pour travailler à pleine capacité)
  --racine <rép>       racine du projet analysé (défaut : rootUri de
                       initialize)
  --source <rép>       racine source ADDITIONNELLE (répétable : modules
                       frères, sources générées)
  --jar <fichier>      jar du classpath du projet (répétable, ordre
                       conservé — les -sources.jar du cache Gradle
                       nourrissent la source décompilée)
  --android-jar <f>    android.jar de la plateforme (ex. <sdk>/
                       platforms/android-37.2/android.jar) — allume le
                       régime pré-classpath (android.*, modèle Android)
  --jdk-home <rép>     JDK de compilation du projet (défaut : JDK courant)
  --compliance <N>     niveau de compliance du projet (défaut : 17)

AUTRES OPTIONS
  --stdio              transport stdio (défaut ; explicite pour scripts)
  --port <N>           transport TCP sur localhost (0 = port libre)
  --journal <fichier>  journalisation dans un fichier (défaut : stderr)
  --version, -V        afficher la version puis sortir
  --aide, --help, -h   cette aide

EXEMPLES
  java -jar lspjava.jar --version
  $NAME --racine ~/projets/monapp --android-jar ~/Android/Sdk/platforms/android-37.2/android.jar
  $NAME --racine ~/projets/monapp --jar ~/.gradle/caches/modules-2/files-2.1/com.google.guava/guava/…/guava.jar
  $NAME --port 2087 --journal /tmp/$NAME.log

Le protocole (initialize, complétion, diagnostics, navigation, renommage,
formatage…) est décrit dans USAGE.md du module lsp-java.
""".trim()

/**
 * Le point d'entrée du serveur de langage Java : analyse la ligne de
 * commande, monte le serveur lsp4j et boucle sur le transport choisi.
 *
 * Régime : le serveur naît en MODE AUTONOME ([ServeurLangageJava.setStandaloneMode]
 * vrai — `exit` arrête le processus, fiche 055), sur le régime FIGÉ du
 * moteur nourri par la ligne de commande (racine + sources additionnelles
 * + classpath + android.jar + JDK + compliance). Le sérialiseur des
 * capabilities maison ([CapacitesServeur.serialisateurCapacites]) est
 * enregistré sur le câble — sans lui, le champ `x-codeide.completionRanking`
 * n'apparaît pas sur le fil (USAGE.md §4.4, mesuré).
 *
 * Codes de sortie : 0 (fin normale, --aide, --version), 1 (échec
 * d'exécution), 2 (ligne de commande incorrecte).
 *
 * @param args les arguments du processus (voir [parseArguments]).
 */
public fun main(args: Array<String>) {
    when (val outcome = parseArguments(args.toList())) {
        CliOutcome.HelpRequested -> {
            println(HELP)
            exitProcess(0)
        }
        CliOutcome.VersionRequested -> {
            println("$NAME ${ServerCapabilityCatalog.versionOfDepot()}")
            exitProcess(0)
        }
        is CliOutcome.UsageError -> {
            System.err.println("$NAME : ${outcome.message}")
            System.err.println()
            System.err.println(HELP)
            exitProcess(EXIT_USAGE)
        }
        is CliOutcome.Launch -> start(outcome.options)
    }
}

/**
 * Démarre le serveur sur le transport choisi.
 *
 * @param options les options validées de la ligne de commande.
 */
private fun start(options: LauncherOptions) {
    val validationError = validate(options)
    if (validationError != null) {
        System.err.println("$NAME : $validationError")
        exitProcess(EXIT_USAGE)
    }
    wireLogging(options.logFile)

    // --forge <projet> : le régime VIVANT alimenté par le pont du fournisseur
    // d'espace de travail (lot 3 de la refonte) — EXCLUSIF du nourrissage figé
    // (l'analyse d'options a déjà refusé le mélange, code 2).
    if (options.forgeRoot != null) {
        startForge(options)
        return
    }

    val engineFactory: (Path?) -> JavaEngine? = { announcedRoot ->
        // --racine PRIME sur le rootUri de initialize (l'argument est la
        // volonté explicite de l'appelant) ; le NOURRISSAGE complet de la
        // ligne de commande rejoint le moteur : racine + sources
        // additionnelles, classpath + android.jar (le régime pré-classpath
        // du moteur), JDK et compliance.
        val root = options.projectRoot ?: announcedRoot
        val roots = listOfNotNull(root) + options.sourceRoots
        val jars = options.classpathJars + listOfNotNull(options.androidJar)
        if (roots.isEmpty() && jars.isEmpty()) {
            // Protocole pur (fiche 055) : rien à nourrir, rien à analyser.
            null
        } else {
            JavaEngine(
                roots = roots,
                jars = jars,
                jdkHome = options.jdkHome,
                compliance = options.compliance ?: "17",
            )
        }
    }
    val server = JavaLanguageServer(fabriqueEngine = engineFactory)
    server.setStandaloneMode(true)

    if (options.port == null) {
        serveStreams(server, System.`in`, System.out, "stdio")
    } else {
        val (input, output) = openSocket(options.port)
        serveStreams(server, input, output, "tcp")
    }
}

/**
 * Démarre le serveur en régime VIVANT alimenté par le pont du fournisseur
 * d'espace de travail (`--forge <projet>`, lot 3).
 *
 * Le pont est découvert par ServiceLoader (crochet [ForgeBridgeHook]) :
 * une distribution sans le jar du pont refuse honnêtement (code 2) — jamais
 * de session fantôme ; un pont en repli tolérant (contrat absent) démarre
 * quand même le serveur : le moteur vit sur sa dérivation disque et le
 * rootUri annoncé (miroir du repli permanent du pont).
 *
 * @param options les options validées (forgeRoot non nul).
 */
private fun startForge(options: LauncherOptions) {
    val root = options.forgeRoot!!
    if (!Files.isDirectory(root)) {
        System.err.println("$NAME : --forge n'est pas un répertoire : $root")
        exitProcess(EXIT_USAGE)
    }
    val environment = CompilationEnvironment()
    val hook = ServiceLoader.load(
        ForgeBridgeHook::class.java,
        Thread.currentThread().contextClassLoader,
    ).firstOrNull()
    if (hook == null) {
        System.err.println(
            "$NAME : --forge exige le pont d'espace de travail sur le classpath " +
                "(jar forge-bridge à côté du jar moteur) — cette distribution ne l'embarque pas.",
        )
        exitProcess(EXIT_USAGE)
    }
    val connected = try {
        hook.connect(environment, root)
    } catch (e: Exception) {
        System.err.println("$NAME : le pont a échoué (${e.message}) — repli tolérant")
        false
    }
    if (!connected) {
        System.err.println(
            "$NAME : pont en repli tolérant (contrat d'espace de travail absent de $root) — " +
                "le moteur vit sur sa dérivation disque et le rootUri annoncé",
        )
    }
    val server = JavaLanguageServer(environment)
    server.setStandaloneMode(true)
    if (options.port == null) {
        serveStreams(server, System.`in`, System.out, "stdio")
    } else {
        val (input, output) = openSocket(options.port)
        serveStreams(server, input, output, "tcp")
    }
}

/**
 * Valide l'existence des chemins annoncés — échec RAPIDE et clair plutôt
 * qu'une panne obscure au premier calcul.
 *
 * @param options les options à valider.
 * @return le message d'erreur, ou null si tout est en ordre.
 */
private fun validate(options: LauncherOptions): String? {
    options.projectRoot?.let {
        if (!Files.isDirectory(it)) return "la racine n'est pas un répertoire : $it"
    }
    options.sourceRoots.forEach { root ->
        if (!Files.isDirectory(root)) return "--source n'est pas un répertoire : $root"
    }
    options.jdkHome?.let {
        if (!Files.isDirectory(it)) return "--jdk-home n'est pas un répertoire : $it"
    }
    options.androidJar?.let {
        if (!Files.isRegularFile(it)) return "--android-jar n'est pas un fichier : $it"
    }
    options.classpathJars.forEach { jar ->
        if (!Files.isRegularFile(jar)) return "--jar n'est pas un fichier : $jar"
    }
    return null
}

/**
 * Branche la journalisation JUL vers le fichier demandé (sinon stderr,
 * comportement par défaut de la JVM — jamais stdout, réservé au protocole).
 *
 * @param file le fichier de journal, ou null pour stderr.
 */
private fun wireLogging(file: Path?) {
    if (file == null) return
    try {
        file.toAbsolutePath().parent?.createDirectories()
        val handler = FileHandler(file.toAbsolutePath().toString(), true)
        handler.formatter = SimpleFormatter()
        val rootLogger = LogManager.getLogManager().getLogger("")
        rootLogger.handlers.forEach { rootLogger.removeHandler(it) }
        rootLogger.addHandler(handler)
        rootLogger.level = Level.INFO
    } catch (e: Exception) {
        System.err.println(
            "$NAME : journal impossible à ouvrir ($file) — poursuite sur stderr : ${e.message}",
        )
    }
}

/**
 * Monte le lanceur lsp4j sur les flux fournis puis bloque jusqu'à la fin
 * de la session (fermeture du flux par le client, ou `exit` du protocole
 * qui arrête le processus — mode autonome).
 *
 * @param server le serveur LSP monté (mode autonome).
 * @param input le flux d'entrée du protocole (jamais stdout).
 * @param output le flux de sortie du protocole (stdout en mode stdio).
 * @param transport le nom du transport, pour la bannière stderr.
 */
private fun serveStreams(
    server: JavaLanguageServer,
    input: InputStream,
    output: OutputStream,
    transport: String,
) {
    System.err.println("$NAME ${ServerCapabilityCatalog.versionOfDepot()} — transport $transport, attente du client")
    val launcher = Launcher.Builder<LanguageClient>()
        .setLocalService(server)
        .setRemoteInterface(LanguageClient::class.java)
        .setInput(input)
        .setOutput(output)
        .configureGson { gson ->
            // OBLIGATOIRE pour la capability maison (USAGE.md §4.4) :
            // sans ce sérialiseur, x-codeide.completionRanking n'apparaît
            // pas sur le fil.
            gson.registerTypeAdapter(
                ServerCapabilities::class.java,
                ServerCapabilityCatalog.serializerCapabilities(),
            )
        }
        .create()

    server.connect(launcher.remoteProxy)
    try {
        launcher.startListening().get()
    } catch (e: Exception) {
        System.err.println("$NAME : session interrompue (${e.message})")
        exitProcess(EXIT_RUNTIME)
    }
    // Le flux est fermé par le client sans `exit` : arrêt propre.
    exitProcess(0)
}

/**
 * Ouvre le socket TCP (localhost, un SEUL client), affiche le port effectif
 * sur stderr (le seul canal sûr : stdout porte le protocole) puis rend les
 * flux de la connexion acceptée.
 *
 * @param requestedPort le port annoncé (0 = port libre choisi par le système).
 * @return l'entrée et la sortie de la connexion acceptée.
 */
private fun openSocket(requestedPort: Int): Pair<InputStream, OutputStream> {
    val serverSocket = try {
        ServerSocket(requestedPort, 1, InetAddress.getLoopbackAddress())
    } catch (e: Exception) {
        System.err.println("$NAME : port $requestedPort impossible à ouvrir : ${e.message}")
        exitProcess(EXIT_RUNTIME)
    }
    System.err.println(
        "$NAME : en écoute sur le port ${serverSocket.localPort} (un client, " +
            "arrêt à la fermeture de la connexion)",
    )
    try {
        val socket = serverSocket.accept()
        serverSocket.close()
        return socket.getInputStream() to socket.getOutputStream()
    } catch (e: Exception) {
        System.err.println("$NAME : connexion impossible à servir : ${e.message}")
        exitProcess(EXIT_RUNTIME)
    }
}
