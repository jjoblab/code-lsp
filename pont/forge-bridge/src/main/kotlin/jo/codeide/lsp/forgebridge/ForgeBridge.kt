// Lot 2 — l'ORCHESTRATEUR du pont : lire la source, détecter les
// changements par empreinte, alimenter le moteur Java, signaler les
// écarts et replier proprement. C'est l'API publique du :forge-bridge.
package jo.codeide.lsp.forgebridge

import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.feed.ContractReading
import jo.codeide.lsp.forgebridge.feed.FeedReport
import jo.codeide.lsp.forgebridge.feed.FileWorkspaceSource
import jo.codeide.lsp.forgebridge.feed.JavaFeeder
import jo.codeide.lsp.forgebridge.feed.ReadingIssue
import jo.codeide.lsp.forgebridge.feed.WorkspaceSource
import jo.codeide.lsp.forgebridge.feed.sameFingerprint
import jo.codeide.lsp.java.CompilationEnvironment
import java.util.function.Consumer

/**
 * Le pont « espace de travail » : relie une source de contrats au régime
 * VIVANT du moteur Java. C'est LE point d'entrée public du module
 * `:forge-bridge` — le lanceur `--forge` (lot 3) et l'application
 * CodeIDE l'utilisent tels quels.
 *
 * Cycle de vie du pont (le miroir du cycle d'un hôte honnête, réduit à
 * l'alimentation) :
 *  1. [connect] : première lecture de la source et alimentation
 *     COMPLÈTE (tous les modules du contrat + routeur) — rend l'état du
 *     branchement (branché / repli avec raison) ;
 *  2. [refresh] : appelée sur notification de changement (le watcher du
 *     descripteur de build, ou le signal du fournisseur) — relit PAR
 *     EMPREINTE : rien ne bouge si le contrat est identique (digest,
 *     miroir du pattern « ne réimporter que ce qui a changé » des
 *     serveurs de référence) ;
 *  3. [refreshModule] : reconfiguration CIBLÉE d'un seul module (le
 *     fournisseur signale « le module X a changé ») — les autres
 *     contextes ne sont PAS touchés (l'invalidation est de périmètre
 *     MODULE, sémantique moteur fiche 034) ;
 *  4. le repli tolérant est TOUJOURS actif : une source absente ou
 *     illisible n'a JAMAIS raison de casser la session — [connect] rend
 *     l'état, [refresh] le met à jour, les erreurs vont au journal.
 *
 * Le pont ne possède NI l'environnement (l'appelant le possède et le
 * libère — miroir du contrat hôte), NI le serveur LSP (le constructeur
 * VIVANT `JavaLanguageServer(environment)` existe déjà pour ça).
 *
 * @param environment l'environnement de compilation VIVANT du moteur
 *   Java (possédé par l'appelant).
 * @param source la source de contrats (défaut : le fichier
 *   `<racine>/.forge/workspace-contract.json`).
 * @param journal le consommateur de messages (null : stderr) — chaque
 *   événement du pont y passe (branchement, repli, écarts d'import,
 *   entrées ignorées) : le pont n'a JAMAIS de silence.
 */
public class ForgeBridge(
    private val environment: CompilationEnvironment,
    private val source: WorkspaceSource,
    private val journal: Consumer<String>? = null,
) {

    /** L'empreinte de la dernière alimentation réussie (null = jamais). */
    private var lastFingerprint: String? = null

    /** Le contrat de la dernière alimentation réussie (null = jamais). */
    private var lastContract: WorkspaceContract? = null

    /** Vrai ssi la source est branchée (au moins une alimentation réussie). */
    private var connected: Boolean = false

    /**
     * Branche le pont : première lecture de la source et alimentation
     * complète. Ne lève JAMAIS — l'état de sortie dit tout.
     *
     * @return l'état du branchement : [BridgeState.Connected] (avec le
     *   contrat servi) ou [BridgeState.Fallback] (avec la raison — le
     *   moteur continue sur sa dérivation disque et son régime figé).
     */
    public fun connect(): BridgeState {
        lastFingerprint = null
        lastContract = null
        return when (val outcome = readSource()) {
            null -> {
                log("pont : aucune source d'espace de travail — repli tolérant " +
                    "(dérivation disque et ligne de commande figée)")
                BridgeState.Fallback("aucun contrat d'espace de travail disponible")
            }
            else -> {
                val reading = outcome
                val reports = feedAll(reading.contract)
                // Mémoriser l'époque de l'alimentation : l'empreinte de la
                // SOURCE et le CONTRAT servi — refresh() compare contre eux.
                lastFingerprint = source.fingerprint()
                lastContract = reading.contract
                log(
                    "pont : espace de travail branché (${reading.contract.modules.size} modules, " +
                        reports.joinToString { "${it.module}(${it.roots} racines, ${it.jars} jars)" },
                )
                connected = true
                BridgeState.Connected(reading.contract, reports)
            }
        }
    }

    /**
     * Rafraîchit l'alimentation — appelée quand le descripteur de build a
     * changé (notification du client LSP, watcher du lanceur) ou sur
     * signal du fournisseur.
     *
     * Comportement par EMPREINTE : si la source n'a pas bougé depuis la
     * dernière alimentation, la méthode rend [RefreshOutcome.Unchanged]
     * SANS relire le contrat ni toucher le moteur (le digest — une
     * reconfiguration redondante serait de toute façon un no-op côté
     * moteur, fiche 034, mais le pont ne paie même pas la relecture).
     *
     * @return l'issue du rafraîchissement (jamais une exception).
     */
    public fun refresh(): RefreshOutcome {
        val fingerprint = source.fingerprint()
        if (connected && sameFingerprint(fingerprint, lastFingerprint)) {
            return RefreshOutcome.Unchanged
        }
        return when (val reading = readSource()) {
            null -> {
                connected = false
                log("pont : contrat d'espace de travail perdu — repli tolérant")
                RefreshOutcome.Fallback("contrat d'espace de travail illisible ou absent")
            }
            else -> {
                val contract = reading.contract
                val fingerprintOfContract = contract.fingerprint
                if (connected &&
                    fingerprintOfContract != null &&
                    fingerprintOfContract == lastContract?.fingerprint
                ) {
                    // Le FICHIER a bougé (réécriture identique) mais le
                    // CONTRAT décrit le même espace de travail : rien à faire.
                    lastFingerprint = fingerprint
                    return RefreshOutcome.Unchanged
                }
                val reports = feedAll(contract)
                lastFingerprint = fingerprint
                lastContract = contract
                connected = true
                log(
                    "pont : espace de travail rafraîchi (${contract.modules.size} modules" +
                        (if (reports.any { !it.lossless }) ", avec pertes journalisées" else "") +
                        ")"
                )
                RefreshOutcome.Refreshed(contract, reports)
            }
        }
    }

    /**
     * Reconfiguration CIBLÉE d'un seul module : le fournisseur a signalé
     * « le module <name> a changé (classpath, sources générées, modèle) ».
     * Les autres contextes moteur ne sont PAS touchés.
     *
     * Prérequis : le contrat courant connaît le module (sinon l'appel est
     * rendu comme [ModuleRefresh.Unknown] — honnête, sans effet).
     *
     * @param name le nom du module à reconfigurer.
     * @return l'issue de la reconfiguration ciblée.
     */
    public fun refreshModule(name: String): ModuleRefresh {
        val contract = lastContract ?: return ModuleRefresh.NoContract
        val module = contract.modules.firstOrNull { it.name == name }
            ?: return ModuleRefresh.Unknown(name)
        val report = JavaFeeder(environment).feedModule(module)
        log("pont : module « $name » reconfiguré (${report.roots} racines, ${report.jars} jars)")
        return ModuleRefresh.Refreshed(report)
    }

    /** Le contrat servi (null = repli tolérant). */
    public fun contract(): WorkspaceContract? = lastContract

    /** Vrai ssi la source est branchée. */
    public val isConnected: Boolean get() = connected

    // ---- Internes ---------------------------------------------------------

    /** Lit la source et journalise les écarts d'import éventuels. */
    private fun readSource(): ContractReading? {
        return when (source) {
            is FileWorkspaceSource -> when (val outcome = source.readDetailed()) {
                is FileWorkspaceSource.ContractOutcome.Read -> {
                    outcome.reading.contract.importGaps.forEach { gap ->
                        log("pont : écart d'import de ${gap.file} — ${gap.message} (${gap.severity})")
                    }
                    outcome.reading
                }
                is FileWorkspaceSource.ContractOutcome.Issue -> {
                    log("pont : ${outcome.issue.message}")
                    if (outcome.issue.fatal) connected = false
                    null
                }
                else -> null
            }
            else -> source.read()?.also { reading ->
                reading.contract.importGaps.forEach { gap ->
                    log("pont : écart d'import de ${gap.file} — ${gap.message} (${gap.severity})")
                }
            }
        }
    }

    /** Alimente tous les modules + le routeur, journalise les pertes. */
    private fun feedAll(contract: WorkspaceContract): List<FeedReport> {
        val feeder = JavaFeeder(environment)
        val reports = feeder.feedAll(contract)
        reports.filter { !it.lossless }.forEach { report ->
            log(
                "pont : module « ${report.module} » alimenté avec pertes — " +
                    "${report.ignoredRoots} racines inexistantes, ${report.ignoredJars} jars absents"
            )
        }
        return reports
    }

    /** Journalise un message (stderr par défaut, jamais stdout : le fil). */
    private fun log(message: String) {
        val line = "$message"
        when (val sink = journal) {
            null -> System.err.println(line)
            else -> sink.accept(line)
        }
    }

    /** L'état de sortie du branchement initial. */
    public sealed interface BridgeState {
        /** Branché : le contrat servi et les rapports d'alimentation. */
        public data class Connected(
            val contract: WorkspaceContract,
            val reports: List<FeedReport>,
        ) : BridgeState

        /** Repli tolérant : la raison (journalisée aussi). */
        public data class Fallback(val reason: String) : BridgeState
    }

    /** L'issue d'un rafraîchissement complet. */
    public sealed interface RefreshOutcome {
        /** Le contrat a été relu et repoussé. */
        public data class Refreshed(
            val contract: WorkspaceContract,
            val reports: List<FeedReport>,
        ) : RefreshOutcome

        /** Rien n'a bougé (empreinte identique) : aucun travail moteur. */
        public object Unchanged : RefreshOutcome

        /** Le contrat est devenu illisible : repli tolérant signalé. */
        public data class Fallback(val reason: String) : RefreshOutcome
    }

    /** L'issue d'une reconfiguration ciblée de module. */
    public sealed interface ModuleRefresh {
        /** Le module a été reconfiguré (rapport). */
        public data class Refreshed(val report: FeedReport) : ModuleRefresh

        /** Module inconnu du contrat courant (aucun effet). */
        public data class Unknown(val name: String) : ModuleRefresh

        /** Aucun contrat courant (pont en repli). */
        public object NoContract : ModuleRefresh
    }
}
