// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : LE point
// d'entrée du serveur lspkotlin, miroir de celui de lspjava. Objectif :
// « java -jar lspkotlin.jar » suffit — le montage lsp4j (mode autonome,
// branchement du client, boucle d'écoute) vit ICI, une fois pour toutes,
// au lieu d'être réécrit par chaque intégrateur.
package jo.codeide.lsp.kotlin.lanceur

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntreeClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntreeKotlin
import jo.codeide.lsp.kotlin.api.ServiceMoteurLangageKotlin
import jo.codeide.lsp.kotlin.api.SessionLangageKotlin
import jo.codeide.lsp.kotlin.protocole.CapacitesServeur
import jo.codeide.lsp.kotlin.protocole.ServeurLangageKotlin
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.jsonrpc.Launcher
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
private const val NOM: String = "lspkotlin"

/** Code de sortie d'une ligne de commande incorrecte (usage). */
private const val CODE_USAGE: Int = 2

/** Code de sortie d'un échec d'exécution (transport, journal…). */
private const val CODE_ERREUR: Int = 1

/** Le texte d'aide affiché par --aide (et sur erreur d'usage). */
private val AIDE: String = """
$NOM — serveur de langage Kotlin de CodeIDE (protocole LSP 3.17)

USAGE
  $NOM [options]              serveur sur stdio (transport par défaut)
  $NOM --port 4444            serveur sur TCP localhost:4444 (un client)
  $NOM --port 0               port libre choisi par le système, affiché
                              sur stderr au démarrage

OPTIONS
  --stdio              transport stdio (défaut ; explicite pour scripts)
  --port <N>           transport TCP sur localhost (0 = port libre)
  --racine <rép>       racine des sources du projet (défaut : rootUri de
                       initialize)
  --jar <fichier>      jar du classpath du projet (répétable, ordre
                       conservé — .jar ou .aar)
  --journal <fichier>  journalisation dans un fichier (défaut : stderr)
  --version, -V        afficher la version puis sortir
  --aide, --help, -h   cette aide

EXEMPLES
  java -jar lspkotlin.jar --version
  $NOM --racine ~/projets/monapp --jar ~/projets/monapp/libs/app.aar
  $NOM --port 2088 --journal /tmp/$NOM.log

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
 * que le moteur attend pour l'identité des entrées).
 *
 * Codes de sortie : 0 (fin normale, --aide, --version), 1 (échec
 * d'exécution), 2 (ligne de commande incorrecte).
 *
 * @param args les arguments du processus (voir [analyserArguments]).
 */
public fun main(args: Array<String>) {
    when (val resultat = analyserArguments(args.toList())) {
        ResultatAnalyse.Aide -> {
            println(AIDE)
            exitProcess(0)
        }
        ResultatAnalyse.Version -> {
            println("$NOM ${CapacitesServeur.versionDuPack()}")
            exitProcess(0)
        }
        is ResultatAnalyse.Erreur -> {
            System.err.println("$NOM : ${resultat.message}")
            System.err.println()
            System.err.println(AIDE)
            exitProcess(CODE_USAGE)
        }
        is ResultatAnalyse.Demarrage -> demarrer(resultat.options)
    }
}

/**
 * Démarre le serveur sur le transport choisi.
 *
 * @param options les options validées de la ligne de commande.
 */
private fun demarrer(options: OptionsLanceur) {
    val erreurValidation = valider(options)
    if (erreurValidation != null) {
        System.err.println("$NOM : $erreurValidation")
        exitProcess(CODE_USAGE)
    }
    brancherJournal(options.journal)

    val fabriqueSession: (Path?) -> SessionLangageKotlin? = { racineAnnoncee ->
        // --racine PRIME sur le rootUri de initialize (l'argument est la
        // volonté explicite de l'appelant) ; le moteur naît de la fabrique
        // par défaut du serveur, la session reçoit le classpath demandé.
        val racine = options.racine ?: racineAnnoncee
        val session = ServiceMoteurLangageKotlin.unique.creerSession()
        val entrees = options.jars.map(::entreeDe)
        val racinesSources = listOfNotNull(racine?.toString())
        if (entrees.isNotEmpty() || racinesSources.isNotEmpty()) {
            session.definirClasspath(
                ClasspathKotlin(entrees = entrees, racinesSources = racinesSources),
            )
        }
        session
    }
    val serveur = ServeurLangageKotlin(fabriqueSession = fabriqueSession)
    serveur.setStandaloneMode(true)

    if (options.port == null) {
        servirFlux(serveur, System.`in`, System.out, "stdio")
    } else {
        val (entree, sortie) = ouvrirSocket(options.port)
        servirFlux(serveur, entree, sortie, "tcp")
    }
}

/**
 * L'entrée de classpath dérivée d'un `--jar` : nature jar/aar déduite de
 * l'extension, empreinte = sha-256 du CONTENU (le rôle d'hôte : le moteur
 * fait foi de l'empreinte déclarée, il ne la recalcule jamais — une
 * empreinte stable entre sessions conserve les segments d'index).
 *
 * @param chemin le fichier annoncé.
 * @return l'entrée de classpath correspondante.
 */
private fun entreeDe(chemin: Path): EntreeClasspathKotlin = EntreeClasspathKotlin(
    kind = if (chemin.toString().endsWith(".aar", ignoreCase = true)) {
        KindEntreeKotlin.AAR
    } else {
        KindEntreeKotlin.JAR
    },
    chemin = chemin.toString(),
    empreinte = empreinteSha256(chemin),
)

/**
 * Valide l'existence des chemins annoncés — échec RAPIDE et clair plutôt
 * qu'une panne obscure au premier calcul.
 *
 * @param options les options à valider.
 * @return le message d'erreur, ou null si tout est en ordre.
 */
private fun valider(options: OptionsLanceur): String? {
    options.racine?.let {
        if (!Files.isDirectory(it)) return "la racine n'est pas un répertoire : $it"
    }
    options.jars.forEach { jar ->
        if (!Files.isRegularFile(jar)) return "--jar n'est pas un fichier : $jar"
    }
    return null
}

/**
 * Branche la journalisation JUL vers le fichier demandé (sinon stderr,
 * comportement par défaut de la JVM — jamais stdout, réservé au protocole).
 *
 * @param fichier le fichier de journal, ou null pour stderr.
 */
private fun brancherJournal(fichier: Path?) {
    if (fichier == null) return
    try {
        fichier.toAbsolutePath().parent?.createDirectories()
        val gestionnaire = FileHandler(fichier.toAbsolutePath().toString(), true)
        gestionnaire.formatter = SimpleFormatter()
        val racineLog = LogManager.getLogManager().getLogger("")
        racineLog.handlers.forEach { racineLog.removeHandler(it) }
        racineLog.addHandler(gestionnaire)
        racineLog.level = Level.INFO
    } catch (e: Exception) {
        System.err.println(
            "$NOM : journal impossible à ouvrir ($fichier) — poursuite sur stderr : ${e.message}",
        )
    }
}

/**
 * L'empreinte de contenu d'un fichier `--jar` (sha-256 hexadécimal, préfixe
 * de convention « sha256: ») — identité STABLE d'une session à l'autre.
 *
 * @param chemin le fichier à empreinter.
 * @return l'empreinte (jamais vide : un fichier absent est déjà refusé par
 *   [valider] ; en échec de lecture, l'empreinte du NOM — dégradation
 *   honnête plutôt qu'un arrêt).
 */
private fun empreinteSha256(chemin: Path): String = try {
    val condense = MessageDigest.getInstance("SHA-256")
        .digest(Files.readAllBytes(chemin))
    "sha256:" + condense.joinToString("") { "%02x".format(it) }
} catch (e: Exception) {
    "nom:${chemin.fileName}"
}

/**
 * Monte le lanceur lsp4j sur les flux fournis puis bloque jusqu'à la fin
 * de la session (fermeture du flux par le client, ou `exit` du protocole
 * qui arrête le processus — mode autonome).
 *
 * @param serveur le serveur LSP monté (mode autonome).
 * @param entree le flux d'entrée du protocole (jamais stdout).
 * @param sortie le flux de sortie du protocole (stdout en mode stdio).
 * @param transport le nom du transport, pour la bannière stderr.
 */
private fun servirFlux(
    serveur: ServeurLangageKotlin,
    entree: InputStream,
    sortie: OutputStream,
    transport: String,
) {
    System.err.println("$NOM ${CapacitesServeur.versionDuPack()} — transport $transport, attente du client")
    val lanceur = Launcher.Builder<LanguageClient>()
        .setLocalService(serveur)
        .setRemoteInterface(LanguageClient::class.java)
        .setInput(entree)
        .setOutput(sortie)
        .create()

    serveur.connect(lanceur.remoteProxy)
    try {
        lanceur.startListening().get()
    } catch (e: Exception) {
        System.err.println("$NOM : session interrompue (${e.message})")
        exitProcess(CODE_ERREUR)
    }
    // Le flux est fermé par le client sans `exit` : arrêt propre.
    exitProcess(0)
}

/**
 * Ouvre le socket TCP (localhost, un SEUL client), affiche le port effectif
 * sur stderr (le seul canal sûr : stdout porte le protocole) puis rend les
 * flux de la connexion acceptée.
 *
 * @param portDemande le port annoncé (0 = port libre choisi par le système).
 * @return l'entrée et la sortie de la connexion acceptée.
 */
private fun ouvrirSocket(portDemande: Int): Pair<InputStream, OutputStream> {
    val serveurSocket = try {
        ServerSocket(portDemande, 1, InetAddress.getLoopbackAddress())
    } catch (e: Exception) {
        System.err.println("$NOM : port $portDemande impossible à ouvrir : ${e.message}")
        exitProcess(CODE_ERREUR)
    }
    System.err.println(
        "$NOM : en écoute sur le port ${serveurSocket.localPort} (un client, " +
            "arrêt à la fermeture de la connexion)",
    )
    try {
        val socket = serveurSocket.accept()
        serveurSocket.close()
        return socket.getInputStream() to socket.getOutputStream()
    } catch (e: Exception) {
        System.err.println("$NOM : connexion impossible à servir : ${e.message}")
        exitProcess(CODE_ERREUR)
    }
}
