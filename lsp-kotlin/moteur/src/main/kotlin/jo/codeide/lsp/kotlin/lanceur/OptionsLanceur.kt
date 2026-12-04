// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : la face
// ligne de commande du serveur lspkotlin, miroir de celle de lspjava
// (lsp-java/…/lanceur/OptionsLanceur.kt) — chaque serveur reste AUTONOME,
// le paquet recopié plutôt que mutualisé dans le socle (un serveur = une
// distribution qui tient sans les autres). L'analyse est PURGÉE de tout
// effet de bord (aucune E/S, aucun System.exit) pour rester testable
// unitairement ; l'INTERPRÉTATION vit dans [LanceurLspKotlin].
package jo.codeide.lsp.kotlin.lanceur

import java.nio.file.Path

/**
 * Les options du lanceur du serveur de langage Kotlin (`lspkotlin`).
 *
 * Chaque option correspond à UN argument de la ligne de commande ; les
 * valeurs invalides sont refusées par [analyserArguments] (jamais corrigées
 * silencieusement — convention d'honnêteté du cahier, appliquée à la
 * frontière du processus).
 *
 * Différence assumée avec lspjava : pas d'option `--jdk-home` — la session
 * Kotlin n'expose pas de home JDK (la plateforme de compilation est celle
 * de la JVM qui exécute le serveur) ; une option fantôme serait un mensonge
 * d'interface.
 *
 * @param aide vrai ssi l'aide a été demandée (`--aide`, `--help`, `-h`).
 * @param version vrai ssi la version a été demandée (`--version`, `-V`).
 * @param stdio vrai ssi le transport stdio a été CHOISI explicitement
 *   (`--stdio`) — c'est aussi le transport PAR DÉFAUT quand aucun port
 *   n'est donné ; l'option existe pour rendre la ligne de commande
 *   auto-documentée dans les scripts d'éditeur.
 * @param port le port TCP d'écoute, ou null pour stdio. `0` demande un
 *   port libre choisi par le système (affiché sur stderr au démarrage).
 * @param racine la racine des sources du projet analysé, ou null pour
 *   laisser le serveur utiliser le `rootUri` annoncé à `initialize`.
 * @param jars les jars du classpath DU PROJET analysé (argument `--jar`,
 *   répétable) — entrées ordonnées du classpath de session.
 * @param journal le fichier de journalisation, ou null pour stderr.
 */
public data class OptionsLanceur(
    public val aide: Boolean = false,
    public val version: Boolean = false,
    public val stdio: Boolean = false,
    public val port: Int? = null,
    public val racine: Path? = null,
    public val jars: List<Path> = emptyList(),
    public val journal: Path? = null,
)

/**
 * Le résultat de l'analyse de la ligne de commande du lanceur.
 *
 * Trois issues volontaires (aide, version, démarrage) et une issue
 * d'échec (argument inconnu ou valeur invalide) — jamais d'exception :
 * la ligne de commande est une DONNÉE, pas une panne.
 */
public sealed interface ResultatAnalyse {

    /** L'aide a été demandée (`--aide`, `--help`, `-h`) : afficher puis sortir. */
    public object Aide : ResultatAnalyse

    /** La version a été demandée (`--version`, `-V`) : afficher puis sortir. */
    public object Version : ResultatAnalyse

    /**
     * Le serveur doit démarrer avec ces options.
     *
     * @property options les options validées.
     */
    public data class Demarrage(public val options: OptionsLanceur) : ResultatAnalyse

    /**
     * La ligne de commande est incorrecte : un argument est inconnu, absent
     * ou sa valeur est invalide. Le message est destiné à stderr, suivi de
     * l'usage.
     *
     * @property message la cause précise, en français.
     */
    public data class Erreur(public val message: String) : ResultatAnalyse
}

/**
 * Analyse les arguments de la ligne de commande du lanceur `lspkotlin`.
 *
 * Formes acceptées pour chaque option à valeur : `--option valeur` et
 * `--option=valeur`. Les options booléennes ne prennent pas de valeur.
 * L'ordre des arguments est libre ; les options `--jar` sont cumulatives ;
 * toute combinaison incohérente (`--port` avec `--stdio`) est refusée.
 *
 * @param args les arguments bruts du processus (jamais modifiés).
 * @return l'issue de l'analyse — [ResultatAnalyse.Erreur] plutôt qu'une
 *   exception pour toute entrée incorrecte.
 */
public fun analyserArguments(args: List<String>): ResultatAnalyse {
    var aide = false
    var version = false
    var stdio = false
    var port: Int? = null
    var racine: Path? = null
    var journal: Path? = null
    val jars = mutableListOf<Path>()

    var index = 0
    while (index < args.size) {
        val brut = args[index]
        val (nom, valeurInline) = when (val egal = brut.indexOf('=')) {
            -1 -> brut to null
            else -> brut.substring(0, egal) to brut.substring(egal + 1)
        }
        // Valeur de l'option : inline (--option=valeur) puis argument
        // suivant (--option valeur) ; `dejaConsomme` marque le suivant
        // comme AVALÉ pour ne pas le relire comme option.
        var dejaConsomme = false
        fun valeur(): String? {
            if (valeurInline != null) return valeurInline
            val suivant = args.getOrNull(index + 1) ?: return null
            dejaConsomme = true
            return suivant
        }

        when (nom) {
            "--aide", "--help", "-h" -> aide = true
            "--version", "-V" -> version = true
            "--stdio" -> stdio = true
            "--port" -> {
                val texte = valeur()
                    ?: return ResultatAnalyse.Erreur("--port exige un numéro de port (ex. --port 4444).")
                val numero = texte.toIntOrNull()
                    ?: return ResultatAnalyse.Erreur(
                        "valeur de --port non numérique : « $texte ».",
                    )
                if (numero !in 0..65535) {
                    return ResultatAnalyse.Erreur(
                        "port hors plage 0–65535 : $numero (0 = port libre choisi par le système).",
                    )
                }
                port = numero
            }
            "--racine" -> {
                val texte = valeur()
                    ?: return ResultatAnalyse.Erreur("--racine exige un chemin de répertoire.")
                racine = Path.of(texte)
            }
            "--jar" -> {
                val texte = valeur()
                    ?: return ResultatAnalyse.Erreur("--jar exige un chemin de fichier jar.")
                jars.add(Path.of(texte))
            }
            "--journal" -> {
                val texte = valeur()
                    ?: return ResultatAnalyse.Erreur("--journal exige un chemin de fichier.")
                journal = Path.of(texte)
            }
            else -> return ResultatAnalyse.Erreur(
                "argument inconnu : « $brut » (lancez avec --aide pour l'usage).",
            )
        }
        index += if (dejaConsomme) 2 else 1
    }

    if (aide || version) {
        // L'aide et la version court-circuitent tout le reste : un script
        // qui interroge le serveur n'a pas à se soucier du solde d'options.
        return when {
            aide -> ResultatAnalyse.Aide
            else -> ResultatAnalyse.Version
        }
    }
    if (stdio && port != null) {
        return ResultatAnalyse.Erreur(
            "transports contradictoires : --stdio et --port ${port} — un seul transport par processus.",
        )
    }

    return ResultatAnalyse.Demarrage(
        OptionsLanceur(
            aide = aide,
            version = version,
            stdio = stdio,
            port = port,
            racine = racine,
            jars = jars,
            journal = journal,
        ),
    )
}
