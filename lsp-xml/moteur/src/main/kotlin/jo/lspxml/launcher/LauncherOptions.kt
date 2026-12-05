// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : la face
// ligne de commande du serveur lspxml, miroir de celles de lspjava et
// lspkotlin. Règle propriétaire du 04/12/2026 : IDENTIFIANTS en anglais,
// commentaires/KDoc en français. L'analyse est PURGÉE de tout effet de
// bord ; l'INTERPRÉTATION vit dans [LspXmlLauncher].
package jo.lspxml.launcher

import java.nio.file.Path

/**
 * Les options du lanceur du serveur de langage XML (`lspxml`) — le
 * NOURRISSAGE du moteur vit ici : plateforme SDK (catalogue), racines
 * sources (ressources du projet) et AAR des dépendances sont des
 * arguments.
 *
 * Chaque option correspond à UN argument de la ligne de commande ; les
 * valeurs invalides sont refusées par [parseArguments] (jamais corrigées
 * silencieusement).
 *
 * @param help vrai ssi l'aide a été demandée (`--aide`, `--help`, `-h`).
 * @param version vrai ssi la version a été demandée (`--version`, `-V`).
 * @param stdio vrai ssi le transport stdio a été CHOISI explicitement
 *   (`--stdio`) — c'est aussi le transport PAR DÉFAUT quand aucun port
 *   n'est donné.
 * @param port le port TCP d'écoute, ou null pour stdio. `0` demande un
 *   port libre choisi par le système (affiché sur stderr au démarrage).
 * @param projectRoot la racine des sources du projet analysé, ou null
 *   pour laisser le serveur utiliser le `rootUri` annoncé à `initialize`.
 * @param sourceRoots les racines sources ADDITIONNELLES (argument
 *   `--source`, répétable) — les `res/` y sont découverts (une racine
 *   SANS `res/` est ignorée par le moteur).
 * @param platformDir le dossier de la PLATEFORME du projet (argument
 *   `--platform`, ex. `<sdk>/platforms/android-37.2`) — le catalogue X3
 *   (widgets + attrs) vit dans ses `data/` ; null = sans catalogue.
 * @param dependencyAars les AAR des DÉPENDANCES (argument `--aar`,
 *   répétable) — leurs `res/` portent les ressources Material/AndroidX ;
 *   sans eux, les références `@style/…` de bibliothèque restent muettes.
 * @param logFile le fichier de journalisation, ou null pour stderr.
 */
public data class LauncherOptions(
    public val help: Boolean = false,
    public val version: Boolean = false,
    public val stdio: Boolean = false,
    public val port: Int? = null,
    public val projectRoot: Path? = null,
    public val sourceRoots: List<Path> = emptyList(),
    public val platformDir: Path? = null,
    public val dependencyAars: List<Path> = emptyList(),
    public val logFile: Path? = null,
    /** La racine du projet servi par le FOURNISSEUR d'espace de travail
     *  (`--forge <rép>`, lot 3-ter de la refonte fournisseur) : le pont
     *  `:forge-bridge` y lit le contrat et alimente le moteur XML
     *  (racines res, AAR explosés, plateforme) — EXCLUSIF avec le
     *  nourrissage figé (`--source`, `--platform`, `--aar`). */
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
 * Analyse les arguments de la ligne de commande du lanceur `lspxml`.
 *
 * Formes acceptées pour chaque option à valeur : `--option valeur` et
 * `--option=valeur`. Les options booléennes ne prennent pas de valeur.
 * L'ordre des arguments est libre ; `--source` et `--aar` sont cumulatives ;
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
    var platformDir: Path? = null
    var logFile: Path? = null
    var forgeRoot: Path? = null
    val sourceRoots = mutableListOf<Path>()
    val dependencyAars = mutableListOf<Path>()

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
            "--platform" -> {
                val text = value()
                    ?: return CliOutcome.UsageError(
                        "--platform exige un dossier de plateforme (ex. <sdk>/platforms/android-37.2).",
                    )
                if (platformDir != null) {
                    return CliOutcome.UsageError("--platform est unique (déjà : $platformDir).")
                }
                platformDir = Path.of(text)
            }
            "--aar" -> {
                val text = value()
                    ?: return CliOutcome.UsageError("--aar exige un chemin de fichier AAR.")
                dependencyAars.add(Path.of(text))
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
    if (forgeRoot != null && (sourceRoots.isNotEmpty() || platformDir != null || dependencyAars.isNotEmpty())) {
        return CliOutcome.UsageError(
            "--forge est EXCLUSIF avec le nourrissage figé : les options --source, --platform et --aar " +
                "décrivent des ressources que le fournisseur d'espace de travail " +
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
            platformDir = platformDir,
            dependencyAars = dependencyAars,
            logFile = logFile,
            forgeRoot = forgeRoot,
        ),
    )
}
