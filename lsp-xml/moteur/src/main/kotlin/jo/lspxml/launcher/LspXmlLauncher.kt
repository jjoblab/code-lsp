// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : LE point
// d'entrée du serveur lspxml, miroir de ceux de lspjava et lspkotlin.
// Objectif : « java -jar lspxml.jar » suffit — le montage lsp4j (mode
// autonome, branchement du client, boucle d'écoute) vit ICI, une fois
// pour toutes.
package jo.lspxml.launcher

import jo.lspxml.api.ClasspathXml
import jo.lspxml.server.XmlLanguageServer
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.ServiceLoader
import java.util.logging.FileHandler
import java.util.logging.Level
import java.util.logging.LogManager
import java.util.logging.SimpleFormatter
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.services.LanguageClient

/** Le nom affiché du serveur sur la ligne de commande. */
private const val NAME: String = "lspxml"

/** Code de sortie d'une ligne de commande incorrecte (usage). */
private const val EXIT_USAGE: Int = 2

/** Code de sortie d'un échec d'exécution (transport, journal…). */
private const val EXIT_RUNTIME: Int = 1

/** Chemin du descripteur de pack embarqué (version honnête, jamais codée). */
private const val PACK_RESOURCE: String = "/jo/lspxml/pack/version.properties"

/** Repli de version si le descripteur manque. */
private const val UNKNOWN_VERSION: String = "inconnue"

/** Le texte d'aide affiché par --aide (et sur erreur d'usage). */
private val HELP: String = """
$NAME — serveur de langage XML de CodeIDE (protocole LSP 3.17)

USAGE
  $NAME [options]              serveur sur stdio (transport par défaut)
  $NAME --port 4444            serveur sur TCP localhost:4444 (un client)
  $NAME --port 0               port libre choisi par le système, affiché
                              sur stderr au démarrage

NOURRISSAGE (ce que le moteur attend pour travailler à pleine capacité)
  --racine <rép>       racine des sources du projet (défaut : rootUri de
                       initialize) — les res/ y sont découverts
  --source <rép>       racine source ADDITIONNELLE (répétable : modules
                       frères)
  --platform <rép>     dossier de la PLATEFORME du projet (ex. <sdk>/
                       platforms/android-37.2) — catalogue des widgets et
                       attributs (XE2/XE3)
  --aar <fichier>      AAR d'une DÉPENDANCE (répétable) — les ressources
                       Material/AndroidX y vivent (P3)

AUTRES OPTIONS
  --stdio              transport stdio (défaut ; explicite pour scripts)
  --port <N>           transport TCP sur localhost (0 = port libre)
  --journal <fichier>  journalisation dans un fichier (défaut : stderr)
  --version, -V        afficher la version puis sortir
  --aide, --help, -h   cette aide

EXEMPLES
  java -jar lspxml.jar --version
  $NAME --racine ~/projets/monapp/app/src/main
  $NAME --racine ~/projets/monapp/app/src/main \\
        --platform ~/Android/Sdk/platforms/android-37.2 \\
        --aar ~/.gradle/caches/transforms-*/transformed/material-*/jars/classes.aar
  $NAME --port 2089 --journal /tmp/$NAME.log

Le protocole (capabilities servies, absences assumées) est décrit dans
USAGE.md du module lsp-xml.
""".trim()

/**
 * Le point d'entrée du serveur de langage XML : analyse la ligne de
 * commande, monte le serveur lsp4j et boucle sur le transport choisi.
 *
 * Régime : le serveur naît en MODE AUTONOME ([XmlLanguageServer.setStandaloneMode]
 * vrai — `exit` arrête le processus), session nourrie par la ligne de
 * commande : racine + sources additionnelles (index des ressources du
 * projet), plateforme SDK (catalogue widgets/attrs) et AAR des
 * dépendances (ressources de bibliothèques). La VUE DE NOMS (couture X4
 * du classpath Java) reste le rôle de l'HÔTE : sans elle, le moteur ne
 * signale jamais de balise inconnue — dégradation honnête documentée.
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
            println("$NAME ${packVersion()}")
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
    // d'espace de travail (lot 3-ter) — EXCLUSIF du nourrissage figé (l'analyse
    // d'options a déjà refusé le mélange, code 2).
    if (options.forgeRoot != null) {
        startForge(options)
        return
    }

    val classpathFactory: (Path?) -> ClasspathXml? = { announcedRoot ->
        // --racine PRIME sur le rootUri de initialize (l'argument est la
        // volonté explicite de l'appelant) ; le NOURRISSAGE complet de la
        // ligne de commande rejoint le moteur : racine + sources
        // additionnelles (index des ressources), plateforme SDK (catalogue)
        // et AAR des dépendances (ressources de bibliothèques).
        val root = options.projectRoot ?: announcedRoot
        val roots = listOfNotNull(root) + options.sourceRoots
        val fed = roots.isNotEmpty() || options.platformDir != null || options.dependencyAars.isNotEmpty()
        if (!fed) {
            // Régime dégradé honnête (X4) : syntaxe + règles structurelles.
            null
        } else {
            ClasspathXml(
                directoryPlateforme = options.platformDir?.toFile(),
                rootsSources = roots.map { it.toFile() },
                viewNames = null,
                rootsAar = options.dependencyAars.map { it.toFile() },
            )
        }
    }
    val server = XmlLanguageServer(classpathFactory = classpathFactory)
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
 * d'espace de travail (`--forge <projet>`, lot 3-ter) — MIROIR de lspjava :
 * le pont est découvert par ServiceLoader (crochet SPI), la SESSION est
 * alimentée (racines res, AAR explosés, plateforme du contrat), le serveur
 * la sert pour le rootUri annoncé.
 *
 * Sans jar du pont sur le classpath : refus honnête (code 2) ; pont en
 * repli tolérant (contrat absent) : la session démarre quand même sur le
 * régime figé (racine annoncée à initialize).
 *
 * @param options les options validées (forgeRoot non nul).
 */
private fun startForge(options: LauncherOptions) {
    val root = options.forgeRoot!!
    if (!Files.isDirectory(root)) {
        System.err.println("$NAME : --forge n'est pas un répertoire : $root")
        exitProcess(EXIT_USAGE)
    }
    val engine = jo.lspxml.api.ServiceEngineLanguageXml.unique()
    val session = engine.createSession()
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
        hook.connect(session, root)
    } catch (e: Exception) {
        System.err.println("$NAME : le pont a échoué (${e.message}) — repli tolérant")
        false
    }
    if (!connected) {
        System.err.println(
            "$NAME : pont en repli tolérant (contrat d'espace de travail absent de $root) — " +
                "la session vit sur le régime figé et le rootUri annoncé",
        )
    }
    // Le serveur sert la session ALIMENTÉE par le constructeur VIVANT
    // (initialize ne crée ni ne nourrit — le pont a déjà tout posé).
    val server = XmlLanguageServer(session = session, engine = engine)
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
    options.platformDir?.let {
        if (!Files.isDirectory(it)) return "--platform n'est pas un répertoire : $it"
    }
    options.dependencyAars.forEach { aar ->
        if (!Files.isRegularFile(aar)) return "--aar n'est pas un fichier : $aar"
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
    server: XmlLanguageServer,
    input: InputStream,
    output: OutputStream,
    transport: String,
) {
    System.err.println("$NAME ${packVersion()} — transport $transport, attente du client")
    val launcher = Launcher.Builder<LanguageClient>()
        .setLocalService(server)
        .setRemoteInterface(LanguageClient::class.java)
        .setInput(input)
        .setOutput(output)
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

/** La version du PACK lue du descripteur embarqué (jamais codée en dur). */
private fun packVersion(): String = runCatching {
    val properties = Properties()
    XmlLanguageServer::class.java.getResourceAsStream(PACK_RESOURCE)?.use { stream ->
        properties.load(stream)
    }
    properties.getProperty("version")?.takeIf { it.isNotBlank() } ?: UNKNOWN_VERSION
}.getOrDefault(UNKNOWN_VERSION)
