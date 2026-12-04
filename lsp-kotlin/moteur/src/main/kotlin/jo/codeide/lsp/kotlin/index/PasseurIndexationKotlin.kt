// CodeIDE — pilote des passages d'indexation Kotlin (module :kotlin, étage
// 1 vague 1d). Code NEUF jjoblab écrit pour code-lsp (contrat : fiche 009
// du cahier lsp-kotlin/docs/cahier-specifications-kotlin/ ; ADR 0211/0213/0214
// anciens dont le CONTRAT observable est repris : une passe par sync sur
// fil démon dédié, séquence d'événements BIBLIOTHEQUES puis SOURCES puis
// PRET/PARTIEL, annulation coopérative, reprise ciblée, no-op chaud).
// INTERNE au module (D6).
package jo.codeide.lsp.kotlin.index

import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.logging.Level
import java.util.logging.Logger
import jo.codeide.lsp.kotlin.api.BilanLastPassageKotlin
import jo.codeide.lsp.kotlin.api.BreakdownIndexeurKotlin
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.DurationsPhasesKotlin
import jo.codeide.lsp.kotlin.api.EntryWorkKotlin
import jo.codeide.lsp.kotlin.api.StateEntryWorkKotlin
import jo.codeide.lsp.kotlin.api.EventIndexationKotlin
import jo.codeide.lsp.kotlin.api.ObserverIndexationKotlin
import jo.codeide.lsp.kotlin.api.PhaseDetailleeIndexationKotlin
import jo.codeide.lsp.kotlin.api.PhaseIndexationKotlin
import jo.codeide.lsp.kotlin.session.ScanProjectParesseux

/**
 * Le PILOTE des passages d'indexation : UNE fois par sync, sur un fil
 * démon DÉDIÉ, il nourrit l'index des appelables (segments par
 * empreinte), publie les ÉVÉNEMENTS de progression aux observateurs
 * enregistrés, honore l'ANNULATION coopérative (drapeau testé entre les
 * unités — l'acquis est publié) et la REPRISE ciblée des échecs (le cache
 * rend les entrées saines QUASI GRATUITES — seuls les écarts et les
 * pendances sont re-payés).
 *
 * ## Séquence d'événements (ADR 0213 ancien, reprise)
 *
 * CONSTRUCTION/BIBLIOTHEQUES au fil des segments
 * (EN_ATTENTE → ACTIF → REPRIS/TERMINE/ECARTE), puis CONSTRUCTION/SOURCES
 * au fil des fichiers du scan (faits/total — la marche précède le parse,
 * le total est connu), puis le final PRET/PARTIEL (PARTIEL si écarts ou
 * annulation ; `settled=false` après annulation ; breakdown des DEUX
 * indexeurs, durées, bilan paritaire).
 *
 * ## Cohérence concurrente
 *
 * Le passage tourne sur UN fil ; les événements du scan arrivent du fil
 * du scan PENDANT que le pilote l'attend, donc JAMAIS deux émetteurs en
 * même temps sur un même passage. Un observateur FAUTIF est journalisé
 * et ignoré — le passage continue (jamais d'exception vers le moteur).
 *
 * ## Publication
 *
 * Le [publication] callback est invoqué à l'issue de la phase SEGMENTS
 * d'un passage NON PÉRIMÉ : le propriétaire de l'index (le moteur) y
 * publie son snapshot — les sessions branchées voient l'index dès que
 * les segments sont posés, sans attendre le scan des sources.
 *
 * @param index l'index des appelables à nourrir ;
 * @param scan le scanneur paresseux des racines sources ;
 * @param publication le callback de publication du snapshot (défaut :
 *        silence — usages de test).
 */
@Suppress("TooManyFunctions")
internal class PasseurIndexationKotlin(
    private val index: IndexCallablesKotlin,
    private val scan: ScanProjectParesseux,
    private val publication: (ClasspathKotlin) -> Unit = {},
) {

    /** Le fil UNIQUE des passages (démon — la JVM ne l'attend pas). */
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "indexation-kotlin").apply { isDaemon = true }
        }

    /** Les observateurs enregistrés (façades hôte — ADR 0213 ancien). */
    private val observers = CopyOnWriteArrayList<ObserverIndexationKotlin>()

    /** Le dernier classpath poussé par la sync (l'identité du passage). */
    @Volatile
    private var classpathCurrent: ClasspathKotlin? = null

    /** La génération courante — un passage PÉRIMÉ s'arrête à la prochaine unité. */
    @Volatile
    private var generated: Long = 0

    /** Un passage est-il en vol (annulation possible) ? */
    @Volatile
    private var enVol: Boolean = false

    /** Annulation demandée pour le passage en vol. */
    @Volatile
    private var cancellationDemandee: Boolean = false

    /** Les chemins ÉCARTÉS du dernier passage (reprise ciblée). */
    @Volatile
    private var deviationsLastPassage: List<String> = emptyList()

    /** Les entrées NON TRAITÉES du dernier passage (pendances d'annulation). */
    @Volatile
    private var pendancesLastPassage: Int = 0

    /** Le scan du dernier passage a-t-il été ANNULÉ en route ? */
    @Volatile
    private var scanCancelledLastPassage: Boolean = false

    /**
     * Enregistre un observateur des événements du passage.
     *
     * @param observateur l'observateur (façade hôte) ;
     * @return la poignée de désinscription (fermeture silencieuse).
     */
    internal fun record(observer: ObserverIndexationKotlin): Closeable {
        observers.add(observer)
        return Closeable { observers.remove(observer) }
    }

    /**
     * Demande un passage pour [classpath] (une fois par sync) — retour
     * IMMÉDIAT : le travail part sur le fil dédié ; un passage PÉRIMÉ
     * (nouvelle sync en vol) s'arrête à la prochaine unité et laisse la
     * place.
     *
     * @param classpath le classpath de la synchronisation ;
     * @return toujours `true` — la demande est prise en charge.
     */
    internal fun definirClasspath(classpath: ClasspathKotlin): Boolean {
        classpathCurrent = classpath
        generated++
        executor.execute { passer() }
        return true
    }

    /**
     * Annule le passage en vol (l'acquis est publié, les suivantes
     * pendent — la reprise les complète).
     *
     * @return `true` si un passage était en vol ; `false` honnête sinon.
     */
    internal fun cancelPassage(): Boolean {
        if (!enVol) return false
        cancellationDemandee = true
        return true
    }

    /**
     * Retente les échecs du dernier passage : le cache mémoire rend les
     * entrées saines REPRIS sans re-lecture, seuls les écarts (et les
     * pendances d'une annulation, segments OU scan) sont re-payés.
     *
     * @return `true` si un nouveau passage est parti ; `false` quand il
     * n'y a rien à retenter.
     */
    internal fun reesayerFailures(): Boolean {
        if (deviationsLastPassage.isEmpty() && pendancesLastPassage == 0 && !scanCancelledLastPassage) {
            return false
        }
        generated++
        executor.execute { passer() }
        return true
    }

    // ------------------------------------------------------------------
    // Le passage (le seul fil qui décode).
    // ------------------------------------------------------------------

    /**
     * UN passage complet : segments puis publication puis scan puis
     * final — le récit linéaire de la séquence ADR 0213 (le découper
     * cacherait l'ORDONNANCEMENT qui fait le contrat : BIBLIOTHEQUES
     * avant SOURCES avant final, publication avant scan).
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount", "LoopWithTooManyJumpStatements")
    private fun passer() {
        val classpath = classpathCurrent ?: return
        val maGenerated = generated
        val startPassage = System.currentTimeMillis()
        enVol = true
        cancellationDemandee = false
        val states = LinkedHashMap<String, StateEntryWorkKotlin>()
        val warnings = mutableListOf<String>()
        var faits = 0
        var reprises = 0
        val deviations = mutableListOf<String>()
        var pendances = 0
        var cancelled = false
        try {
            val entries = classpath.entries
            entries.forEach { states[it.path] = StateEntryWorkKotlin.EN_WAIT }
            publish(
                event(
                    phase = PhaseIndexationKotlin.CONSTRUCTION,
                    faits = 0,
                    total = entries.size,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = PhaseDetailleeIndexationKotlin.LIBRARIES,
                    states = states,
                    reprises = 0,
                    durations = null,
                    breakdown = emptyList(),
                    bilan = null,
                    settled = false,
                ),
            )
            // ── Phase SEGMENTS : les bibliothèques, entrée par entrée ──
            val startSegments = System.currentTimeMillis()
            val observation =
                IndexCallablesKotlin.ObservationPassage { entry, issue ->
                    if (issue == null) {
                        // Entrée ACTIVE : l'écran montre l'entrée en cours
                        // (un décodage à froid peut durer des secondes).
                        states[entry.path] = StateEntryWorkKotlin.ACTIVE
                        publish(
                            event(
                                phase = PhaseIndexationKotlin.CONSTRUCTION,
                                faits = faits,
                                total = entries.size,
                                entryCurrent = entry.path,
                                warnings = warnings,
                                phaseDetaillee = PhaseDetailleeIndexationKotlin.LIBRARIES,
                                states = states,
                                reprises = reprises,
                                durations = null,
                                breakdown = emptyList(),
                                bilan = null,
                                settled = false,
                            ),
                        )
                        return@ObservationPassage true
                    }
                    when (issue) {
                        IndexCallablesKotlin.IssueSegment.REPRIS -> {
                            states[entry.path] = StateEntryWorkKotlin.REPRIS
                            reprises++
                        }

                        IndexCallablesKotlin.IssueSegment.TERMINE ->
                            states[entry.path] = StateEntryWorkKotlin.TERMINE

                        IndexCallablesKotlin.IssueSegment.ECARTE -> {
                            states[entry.path] = StateEntryWorkKotlin.ECARTE
                            deviations.add(entry.path)
                            warnings.add("${entry.path} : entrée illisible (écartée)")
                        }
                    }
                    faits++
                    publish(
                        event(
                            phase = PhaseIndexationKotlin.CONSTRUCTION,
                            faits = faits,
                            total = entries.size,
                            entryCurrent = null,
                            warnings = warnings,
                            phaseDetaillee = PhaseDetailleeIndexationKotlin.LIBRARIES,
                            states = states,
                            reprises = reprises,
                            durations = null,
                            breakdown = emptyList(),
                            bilan = null,
                            settled = false,
                        ),
                    )
                    // Continuation : annulation demandée ou passage
                    // PÉRIMÉ (une sync plus fraîche a remplacé).
                    !cancellationDemandee && maGenerated == generated
                }
            val result = index.definir(entries, classpath.directoryIndex?.let(::File), observation)
            if (result == IndexCallablesKotlin.ResultDefin.DEJA_COUVERT) {
                // No-op chaud (sync redondante) : tout est REPRIS sans
                // re-lecture — l'écran voit une reprise immédiate.
                for (entry in entries) {
                    states[entry.path] = StateEntryWorkKotlin.REPRIS
                }
                faits = entries.size
                reprises = entries.size
            }
            if (result == IndexCallablesKotlin.ResultDefin.PARTIAL_CANCELLED) {
                cancelled = true
                pendances = entries.count { states[it.path] == StateEntryWorkKotlin.EN_WAIT }
                warnings.add("passage annulé par l'utilisateur")
            }
            if (maGenerated != generated) {
                // PÉRIMÉ : le passage neuf prend la main — AUCUN final ici
                // (les événements du neuf réparent l'écran).
                return
            }
            val endSegments = System.currentTimeMillis()
            val durationSegments = endSegments - startSegments
            // ── PUBLICATION : le snapshot de l'index est posé — les
            //    sessions branchées voient les appelables dès maintenant,
            //    sans attendre le scan des sources. ──────────────────────
            publication(classpath)
            // ── Phase SOURCES : le scan des racines, fichier par fichier ──
            publish(
                event(
                    phase = PhaseIndexationKotlin.CONSTRUCTION,
                    faits = 0,
                    total = 0,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = PhaseDetailleeIndexationKotlin.SOURCES,
                    states = states,
                    reprises = reprises,
                    durations = null,
                    breakdown = emptyList(),
                    bilan = null,
                    settled = false,
                ),
            )
            var scanCancelled = false
            scan.definirObserver { faitsFile, totalFile, name ->
                publish(
                    event(
                        phase = PhaseIndexationKotlin.CONSTRUCTION,
                        faits = faitsFile,
                        total = totalFile,
                        entryCurrent = name,
                        warnings = warnings,
                        phaseDetaillee = PhaseDetailleeIndexationKotlin.SOURCES,
                        states = states,
                        reprises = reprises,
                        durations = null,
                        breakdown = emptyList(),
                        bilan = null,
                        settled = false,
                    ),
                )
                if (cancellationDemandee || maGenerated != generated) {
                    scanCancelled = true
                    return@definirObserver false
                }
                true
            }
            val startScan = System.currentTimeMillis()
            if (scanCancelledLastPassage) {
                // Le scan du passage précédent a été ANNULÉ : la reprise
                // repart d'un RAFRAÎCHISSEMENT (l'acquis est en cache
                // mtime, seul le reste est re-parsé).
                scan.definirRoots(classpath.rootsSources)
                scan.refresh()
            } else {
                scan.definirRoots(classpath.rootsSources)
            }
            scan.attendrePassageCurrent()
            val endScan = System.currentTimeMillis()
            scan.definirObserver(null)
            if (scanCancelled) {
                cancelled = true
                warnings.add("passage annulé par l'utilisateur")
            }
            val statsScan = scan.statsLastPassage()
            scanCancelledLastPassage = scanCancelled
            if (maGenerated != generated) return
            // ── Final : PRET ou PARTIEL, breakdown et bilan paritaires ──
            val phase =
                if (deviations.isEmpty() && !cancelled) PhaseIndexationKotlin.PRET else PhaseIndexationKotlin.PARTIAL
            val durationScan = endScan - startScan
            val durations = DurationsPhasesKotlin(librariesMs = durationSegments, sourcesMs = durationScan)
            val plusCouteux = if (durationScan >= durationSegments) IDENTIFIANT_SCAN else IDENTIFIANT_SEGMENTS
            publish(
                event(
                    phase = phase,
                    // Au final, la progression globale redevient celle des
                    // SEGMENTS (les fichiers du scan vivent dans le bilan).
                    faits = faits,
                    total = entries.size,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = PhaseDetailleeIndexationKotlin.NONE,
                    states = states,
                    reprises = reprises,
                    durations = durations,
                    breakdown =
                        listOf(
                            BreakdownIndexeurKotlin(
                                identifiant = IDENTIFIANT_SEGMENTS,
                                label = "Segments Kotlin (kidx)",
                                millisecondesCumulees = durationSegments,
                                nombreEntries = entries.size,
                            ),
                            BreakdownIndexeurKotlin(
                                identifiant = IDENTIFIANT_SCAN,
                                label = "Scan des sources Kotlin",
                                millisecondesCumulees = durationScan,
                                nombreEntries = statsScan.total,
                            ),
                        ),
                    bilan =
                        BilanLastPassageKotlin(
                            durationMs = System.currentTimeMillis() - startPassage,
                            artefactsTotal = entries.size,
                            artefactsRepris = reprises,
                            artefactsReconstruits = faits - reprises,
                            filesParcourus = statsScan.total,
                            filesReanalyses = statsScan.reanalyses,
                            indexeurPlusCouteux = plusCouteux,
                            horodatageMs = System.currentTimeMillis(),
                        ),
                    settled = !cancelled,
                ),
            )
        } finally {
            if (maGenerated == generated) {
                deviationsLastPassage = deviations
                pendancesLastPassage = pendances
            }
            enVol = false
        }
    }

    /** Publie un événement à CHAQUE observateur (un fautif n'arrête rien). */
    private fun publish(event: EventIndexationKotlin) {
        for (observer in observers) {
            try {
                observer.onEvent(event)
            } catch (t: Throwable) {
                LOGGER.log(Level.WARNING, "observateur d'indexation fautif (ignoré)", t)
            }
        }
    }

    /**
     * Assemble un événement — la liste de travail suit l'ordre du
     * classpath ; le breakdown n'est rempli qu'au final (miroir de la
     * progression hôte).
     */
    @Suppress("LongParameterList")
    private fun event(
        phase: PhaseIndexationKotlin,
        faits: Int,
        total: Int,
        entryCurrent: String?,
        warnings: List<String>,
        phaseDetaillee: PhaseDetailleeIndexationKotlin,
        states: Map<String, StateEntryWorkKotlin>,
        reprises: Int,
        durations: DurationsPhasesKotlin?,
        breakdown: List<BreakdownIndexeurKotlin>,
        bilan: BilanLastPassageKotlin?,
        settled: Boolean,
    ): EventIndexationKotlin =
        EventIndexationKotlin(
            phase = phase,
            faits = faits,
            total = total,
            entryCurrent = entryCurrent,
            warnings = warnings.toList(),
            errors = emptyList(),
            phaseDetaillee = phaseDetaillee,
            listWork = states.map { EntryWorkKotlin(it.key, it.value) },
            breakdownIndexeurs = breakdown,
            durationsPhases = durations,
            bilanLastPassage = bilan,
            settled = settled,
            reprises = reprises,
        )

    private companion object {
        private val LOGGER: Logger = Logger.getLogger(PasseurIndexationKotlin::class.java.name)

        /** Identifiants des indexeurs (breakdown — libellés affichables). */
        internal const val IDENTIFIANT_SEGMENTS: String = "kidx-segments"

        internal const val IDENTIFIANT_SCAN: String = "scan-warm"
    }
}
