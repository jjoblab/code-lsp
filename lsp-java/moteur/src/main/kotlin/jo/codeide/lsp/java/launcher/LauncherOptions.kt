// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : la face
// ligne de commande du serveur lspjava. Règle propriétaire du 04/12/2026 :
// les IDENTIFIANTS du code neuf sont en ANGLAIS (seuls les commentaires et
// la KDoc restent en français — le renommage du reste du dépôt est un plan
// séparé). L'analyse est PURGÉE de tout effet de bord (aucune E/S, aucun
// System.exit) pour rester testable unitairement ; l'INTERPRÉTATION
// (affichages, exit) vit dans [LspJavaLauncher].
package jo.codeide.lsp.java.launcher

import java.nio.file.Path

/**
 * Les options du lanceur du serveur de langage Java (`lspjava`) — le
 * NOURRISSAGE du moteur vit ici : racines sources, classpath du projet,
 * plateforme Android et JDK sont des arguments, pas des hypothèses.
 *
 * Chaque option correspond à UN argument de la ligne de commande ; les
 * valeurs invalides sont refusées par [parseArguments] (jamais corrigées
 * silencieusement — convention d'honnêteté du cahier, appliquée à la
 * frontière du processus).
 *
 * @param help vrai ssi l'aide a été demandée (`--aide`, `--help`, `-h`).
 * @param version vrai ssi la version a été demandée (`--version`, `-V`).
 * @param stdio vrai ssi le transport stdio a été CHOISI explicitement
 *   (`--stdio`) — c'est aussi le transport PAR DÉFAUT quand aucun port
 *   n'est donné ; l'option existe pour rendre la ligne de commande
 *   auto-documentée dans les scripts d'éditeur.
 * @param port le port TCP d'écoute, ou null pour stdio. `0` demande un
 *   port libre choisi par le système (affiché sur stderr au démarrage).
 * @param projectRoot la racine du projet analysé, ou null pour laisser le
 *   serveur utiliser le `rootUri` annoncé à `initialize`.
 * @param sourceRoots les racines sources ADDITIONNELLES (argument
 *   `--source`, répétable) — modules frères, sources générées : elles
 *   rejoignent la racine dans le nourrissage du moteur.
 * @param classpathJars les jars du classpath DU PROJET analysé (argument
 *   `--jar`, répétable) — routeur de classpath du moteur, ordre conservé ;
 *   les `-sources.jar` du cache Gradle (`~/.gradle/caches/modules-2/…`)
 *   s'y nourrissent aussi pour la source décompilée.
 * @param androidJar le `android.jar` de la plateforme du projet
 *   (`--android-jar`) — régime pré-classpath : `android.*` et le modèle
 *   Android résolvent SANS sync ; rejoint le classpath du moteur.
 * @param jdkHome le home du JDK de compilation, ou null pour le JDK
 *   courant (`java.home`).
 * @param compliance le niveau de compliance du projet (`--compliance`,
 *   ex. `17`), ou null pour le défaut du moteur.
 * @param logFile le fichier de journalisation, ou null pour stderr.
 */
public data class LauncherOptions(
    public val help: Boolean = false,
    public val version: Boolean = false,
    public val stdio: Boolean = false,
    public val port: Int? = null,
    public val projectRoot: Path? = null,
    public val sourceRoots: List<Path> = emptyList(),
    public val classpathJars: List<Path> = emptyList(),
    public val androidJar: Path? = null,
    public val jdkHome: Path? = null,
    public val compliance: String? = null,
    public val logFile: Path? = null,
    /** La racine du projet servi par le FOURNISSEUR d'espace de travail
     *  (`--forge <rép>`, lot 3 de la refonte fournisseur) : le pont
     *  `:forge-bridge` y lit le contrat et alimente le régime VIVANT du
     *  moteur — EXCLUSIVE avec le nourrissage figé (`--jar`, `--source`,
     *  `--android-jar`, `--racine` reste toléré comme racine de repli). */
    public val forgeRoot: Path? = null,
)

/**
 * Le résultat de l'analyse de la ligne de commande du lanceur.
 *
 * Trois issues volontaires (aide, version, démarrage) et une issue
 * d'échec (argument inconnu ou valeur invalide) — jamais d'exception :
 * la ligne de commande est une DONNÉE, pas une panne.
 */
public sealed interface CliOutcome {

    /** L'aide a été demandée (`--aide`, `--help`, `-h`) : afficher puis sortir. */
    public object HelpRequested : CliOutcome

    /** La version a été demandée (`--version`, `-V`) : afficher puis sortir. */
    public object VersionRequested : CliOutcome

    /**
     * Le serveur doit démarrer avec ces options.
     *
     * @property options les options validées.
     */
    public data class Launch(public val options: LauncherOptions) : CliOutcome

    /**
     * La ligne de commande est incorrecte : un argument est inconnu, absent
     * ou sa valeur est invalide. Le message est destiné à stderr, suivi de
     * l'usage.
     *
     * @property message la cause précise, en français.
     */
    public data class UsageError(public val message: String) : CliOutcome
}

/**
 * Analyse les arguments de la ligne de commande du lanceur `lspjava`.
 *
 * Formes acceptées pour chaque option à valeur : `--option valeur` et
 * `--option=valeur`. Les options booléennes ne prennent pas de valeur.
 * L'ordre des arguments est libre ; `--jar`, `--source` sont cumulatives ;
 * toute combinaison incohérente (`--port` avec `--stdio`) est refusée.
 *
 * @param args les arguments bruts du processus (jamais modifiés).
 * @return l'issue de l'analyse — [CliOutcome.UsageError] plutôt qu'une
 *   exception pour toute entrée incorrecte.
 */
public fun parseArguments(args: List<String>): CliOutcome {
    var help = false
    var version = false
    var stdio = false
    var port: Int? = null
    var projectRoot: Path? = null
    var jdkHome: Path? = null
    var androidJar: Path? = null
    var compliance: String? = null
    var logFile: Path? = null
    var forgeRoot: Path? = null
    val classpathJars = mutableListOf<Path>()
    val sourceRoots = mutableListOf<Path>()

    var index = 0
    while (index < args.size) {
        val raw = args[index]
        val (name, inlineValue) = when (val equals = raw.indexOf('=')) {
            -1 -> raw to null
            else -> raw.substring(0, equals) to raw.substring(equals + 1)
        }
        // Valeur de l'option : inline (--option=valeur) puis argument
        // suivant (--option valeur) ; `consumed` marque le suivant comme
        // AVALÉ pour ne pas le relire comme option.
        var consumed = false
        fun value(): String? {
            if (inlineValue != null) return inlineValue
            val next = args.getOrNull(index + 1) ?: return null
            consumed = true
            return next
        }

        when (name) {
            "--aide", "--help", "-h" -> help = true
            "--version", "-V" -> version = true
            "--stdio" -> stdio = true
            "--port" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--port exige un numéro de port (ex. --port 4444).")
                val number = text.toIntOrNull()
                    ?: return CliOutcome.UsageError("valeur de --port non numérique : « $text ».")
                if (number !in 0..65535) {
                    return CliOutcome.UsageError(
                        "port hors plage 0–65535 : $number (0 = port libre choisi par le système).",
                    )
                }
                port = number
            }
            "--racine" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--racine exige un chemin de répertoire.")
                projectRoot = Path.of(text)
            }
            "--source" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--source exige un chemin de répertoire source.")
                sourceRoots.add(Path.of(text))
            }
            "--jar" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--jar exige un chemin de fichier jar.")
                classpathJars.add(Path.of(text))
            }
            "--android-jar" -> {
                val text = value()
                    ?: return CliOutcome.UsageError(
                        "--android-jar exige un chemin (ex. $SDK_HOME/platforms/android-37.2/android.jar).",
                    )
                if (androidJar != null) {
                    return CliOutcome.UsageError("--android-jar est unique (déjà : $androidJar).")
                }
                androidJar = Path.of(text)
            }
            "--jdk-home" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--jdk-home exige un chemin de répertoire JDK.")
                jdkHome = Path.of(text)
            }
            "--compliance" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--compliance exige un niveau (ex. 17).")
                val level = text.toIntOrNull()
                    ?: return CliOutcome.UsageError("valeur de --compliance non numérique : « $text ».")
                if (level !in 8..25) {
                    return CliOutcome.UsageError("compliance hors plage 8–25 : $level.")
                }
                compliance = level.toString()
            }
            "--forge" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--forge exige la racine du projet servi par le fournisseur.")
                if (forgeRoot != null) {
                    return CliOutcome.UsageError("--forge est unique (déjà : $forgeRoot).")
                }
                forgeRoot = Path.of(text)
            }
            "--journal" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--journal exige un chemin de fichier.")
                logFile = Path.of(text)
            }
            else -> return CliOutcome.UsageError(
                "argument inconnu : « $raw » (lancez avec --aide pour l'usage).",
            )
        }
        index += if (consumed) 2 else 1
    }

    if (help || version) {
        // L'aide et la version court-circuitent tout le reste : un script
        // qui interroge le serveur n'a pas à se soucier du solde d'options.
        return when {
            help -> CliOutcome.HelpRequested
            else -> CliOutcome.VersionRequested
        }
    }
    if (forgeRoot != null && (classpathJars.isNotEmpty() || sourceRoots.isNotEmpty() || androidJar != null)) {
        return CliOutcome.UsageError(
            "--forge est EXCLUSIF avec le nourrissage figé : les options --jar, --source et " +
                "--android-jar décrivent un classpath que le fournisseur d'espace de travail " +
                "apporte lui-même (contrat). Retirez-les, ou retirez --forge.",
        )
    }
    if (stdio && port != null) {
        return CliOutcome.UsageError(
            "transports contradictoires : --stdio et --port ${port} — un seul transport par processus.",
        )
    }

    return CliOutcome.Launch(
        LauncherOptions(
            help = help,
            version = version,
            stdio = stdio,
            port = port,
            projectRoot = projectRoot,
            sourceRoots = sourceRoots,
            classpathJars = classpathJars,
            androidJar = androidJar,
            jdkHome = jdkHome,
            compliance = compliance,
            logFile = logFile,
            forgeRoot = forgeRoot,
        ),
    )
}

/** Fragment d'exemple dans les messages d'usage (le home SDK de l'appelant). */
private const val SDK_HOME: String = "<sdk-android>"