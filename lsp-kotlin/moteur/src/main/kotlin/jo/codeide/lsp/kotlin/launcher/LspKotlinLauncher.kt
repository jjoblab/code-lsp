// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : LE point
// d'entrée du serveur lspkotlin, miroir de celui de lspjava. Objectif :
// « java -jar lspkotlin.jar » suffit — le montage lsp4j (mode autonome,
// branchement du client, boucle d'écoute) vit ICI, une fois pour toutes,
// au lieu d'être réécrit par chaque intégrateur.
package jo.codeide.lsp.kotlin.launcher

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import jo.codeide.lsp.kotlin.protocol.ServerCapabilityCatalog
import jo.codeide.lsp.kotlin.protocol.ServerLanguageKotlin
import java.util.ServiceLoader
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.services.LanguageClient
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.logging.FileHandler
import java.util.logging.Level
import java.util.logging.LogManager
import java.util.logging.SimpleFormatter
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess

/** Le nom affiché du serveur sur la ligne de commande. */
private const val NAME: String = "lspkotlin"

/** Code de sortie d'une ligne de commande incorrecte (usage). */
private const val EXIT_USAGE: Int = 2

/** Code de sortie d'un échec d'exécution (transport, journal…). */
private const val EXIT_RUNTIME: Int = 1

/** Le texte d'aide affiché par --aide (et sur erreur d'usage). */
private val HELP: String = """
$NAME — serveur de langage Kotlin de CodeIDE (protocole LSP 3.17)

USAGE
  $NAME [options]              serveur sur stdio (transport par défaut)
  $NAME --port 4444            serveur sur TCP localhost:4444 (un client)
  $NAME --port 0               port libre choisi par le système, affiché
                              sur stderr au démarrage

NOURRISSAGE (ce que la session attend pour travailler à pleine capacité)
  --racine <rép>       racine des sources du projet (défaut : rootUri de
                       initialize)
  --source <rép>       racine source ADDITIONNELLE (répétable : modules
                       frères, sources générées)
  --jar <fichier>      jar ou AAR du classpath du projet (répétable,
                       ordre conservé — les AAR des dépendances nourrissent
                       les classes synthétiques et l'index des appelables)

AUTRES OPTIONS
  --stdio              transport stdio (défaut ; explicite pour scripts)
  --port <N>           transport TCP sur localhost (0 = port libre)
  --journal <fichier>  journalisation dans un fichier (défaut : stderr)
  --version, -V        afficher la version puis sortir
  --aide, --help, -h   cette aide

EXEMPLES
  java -jar lspkotlin.jar --version
  $NAME --racine ~/projets/monapp
  $NAME --racine ~/projets/monapp --jar ~/projets/monapp/libs/app.aar \\
        --jar ~/.gradle/caches/modules-2/…/kotlin-stdlib.jar
  $NAME --port 2088 --journal /tmp/$NAME.log

La plateforme de compilation est celle de la JVM qui exécute le serveur
(pas d'option --jdk-home : la session Kotlin n'expose pas de home JDK).
Le protocole est décrit dans USAGE.md du module lsp-kotlin.
""".trim()

/**
 * Le point d'entrée du serveur de langage Kotlin : analyse la ligne de
 * commande, monte le serveur lsp4j et boucle sur le transport choisi.
 *
 * Régime : le serveur naît en MODE AUTONOME ([ServeurLangageKotlin.setStandaloneMode]
 * vrai — `exit` arrête le processus), session racine du `rootUri` de
 * `initialize` ou de `--racine`, classpath nourri par les `--jar` (entrée
 * ordonnée du classpath, empreinte de contenu sha-256 — le rôle d'hôte
 * que le moteur attend pour l'identité des entrées) et racines sources
 * élargies par les `--source`.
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
            println("$NAME ${ServerCapabilityCatalog.versionOfPack()}")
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
    // d'espace de travail (lot 3-bis) — EXCLUSIF du nourrissage figé (l'analyse
    // d'options a déjà refusé le mélange, code 2).
    if (options.forgeRoot != null) {
        startForge(options)
        return
    }

    val sessionFactory: (Path?) -> KotlinLanguageSession? = { announcedRoot ->
        // --racine PRIME sur le rootUri de initialize (l'argument est la
        // volonté explicite de l'appelant) ; le NOURRISSAGE complet de la
        // ligne de commande rejoint la session : racine + sources
        // additionnelles, entrées du classpath (jars/AAR, empreinte
        // sha-256 du rôle d'hôte).
        val root = options.projectRoot ?: announcedRoot
        val moteur = KotlinLanguageEngineService.unique
        val session = moteur.createSession()
        val entries = options.classpathJars.map(::classpathEntryOf)
        val sourceRoots = listOfNotNull(root?.toString()) + options.sourceRoots.map { it.toString() }
        if (entries.isNotEmpty() || sourceRoots.isNotEmpty()) {
            val classpath = ClasspathKotlin(entries = entries, rootsSources = sourceRoots)
            // LE RÔLE D'HÔTE du contrat ADR 0211 : nourrir le MOTEUR
            // d'abord — sa passe alimente l'INDEX PARTAGÉ sur son fil
            // dédié — puis poser le classpath sur la session (la garde
            // du guichet). Sans le premier appel, le moteur nourricier
            // ne démarrait JAMAIS sa passe : le `--jar` documenté était
            // silencieusement IGNORÉ (guichet muet — mesuré sur le banc
            // projet réel : complétion stdlib vide, kt.unresolved muet).
            moteur.definirClasspath(classpath)
            session.definirClasspath(classpath)
        }
        session
    }
    val server = ServerLanguageKotlin(fabriqueSession = sessionFactory)
    server.setStandaloneMode(true)

    if (options.port == null) {
        serveStreams(server, System.`in`, System.out, "stdio")
    } else {
        val (input, output) = openSocket(options.port)
        serveStreams(server, input, output, "tcp")
    }
}

/**
 * L'entrée de classpath dérivée d'un `--jar` : nature jar/aar déduite de
 * l'extension, empreinte = sha-256 du CONTENU (le rôle d'hôte : le moteur
 * fait foi de l'empreinte déclarée, il ne la recalcule jamais — une
 * empreinte stable entre sessions conserve les segments d'index).
 *
 * @param path le fichier annoncé.
 * @return l'entrée de classpath correspondante.
 */
private fun classpathEntryOf(path: Path): EntryClasspathKotlin = EntryClasspathKotlin(
    kind = if (path.toString().endsWith(".aar", ignoreCase = true)) {
        KindEntryKotlin.AAR
    } else {
        KindEntryKotlin.JAR
    },
    path = path.toString(),
    fingerprint = sha256Fingerprint(path),
)

/**
 * Démarre le serveur en régime VIVANT alimenté par le pont du fournisseur
 * d'espace de travail (`--forge <projet>`, lot 3-bis) — MIROIR de lspjava :
 * le pont est découvert par ServiceLoader (crochet SPI), la session est
 * alimentée (agrégation multi-modules du contrat), le serveur sert TOUT.
 *
 * Sans jar du pont sur le classpath : refus honnête (code 2) ; pont en
 * repli tolérant (contrat absent) : la session démarre quand même sur le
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
    val engine = KotlinLanguageEngineService.unique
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
    val server = ServerLanguageKotlin(fabriqueSession = { _ -> session })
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
 * L'empreinte de contenu d'un fichier `--jar` (sha-256 hexadécimal, préfixe
 * de convention « sha256: ») — identité STABLE d'une session à l'autre.
 *
 * @param path le fichier à empreinter.
 * @return l'empreinte (jamais vide : un fichier absent est déjà refusé par
 *   [validate] ; en échec de lecture, l'empreinte du NOM — dégradation
 *   honnête plutôt qu'un arrêt).
 */
private fun sha256Fingerprint(path: Path): String = try {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(Files.readAllBytes(path))
    "sha256:" + digest.joinToString("") { "%02x".format(it) }
} catch (e: Exception) {
    "nom:${path.fileName}"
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
    server: ServerLanguageKotlin,
    input: InputStream,
    output: OutputStream,
    transport: String,
) {
    System.err.println("$NAME ${ServerCapabilityCatalog.versionOfPack()} — transport $transport, attente du client")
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
