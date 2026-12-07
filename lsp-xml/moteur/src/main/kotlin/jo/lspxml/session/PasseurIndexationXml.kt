package jo.lspxml.session

import jo.lspxml.api.BilanLastPassageXml
import jo.lspxml.api.BreakdownIndexeurXml
import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.DurationsPhasesXml
import jo.lspxml.api.EntryWorkXml
import jo.lspxml.api.StateEntryWorkXml
import jo.lspxml.api.EventIndexationXml
import jo.lspxml.api.ObserverIndexationXml
import jo.lspxml.api.PhaseDetailleeIndexationXml
import jo.lspxml.api.PhaseIndexationXml
import jo.lspxml.catalog.CataloguesPartages
import jo.lspxml.resources.IndexResources
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Pilote des passages d'indexation du moteur XML (ADR 0211/0213/0214 —
 * demandes D1-annexe/D3/D4/D5 de CodeIDE) : UNE fois par sync, sur un
 * fil démon DÉDIÉ, il PRÉCHAUFFE le catalogue XE2 de la plateforme (le
 * coût quitte la première frappe de diagnostic), scanne les AAR des
 * dépendances puis les racines `res/` du projet, publie les ÉVÉNEMENTS
 * de progression, honore l'ANNULATION coopérative (entre les unités)
 * et la REPRISE ciblée des échecs (un échec n'est JAMAIS mis en cache
 * mtime — la reprise le retente toujours).
 *
 * SÉQUENCE (ADR 0213) : CONSTRUCTION/BIBLIOTHEQUES (catalogue XE2 +
 * AAR P3), CONSTRUCTION/SOURCES (racines `res/`), PRET/PARTIEL final.
 *
 * Miroir volontaire de `jo.lspkotlin.index.PasseurIndexationKotlin`
 * (mêmes champs d'événement, mêmes sémantiques d'états) — la façade
 * hôte traduit vers le MÊME `EtatIndexation` public.
 *
 * Exemption detekt ciblée (règle 16) : TooManyFunctions — UN verbe par
 * demande (nourrir, observer, annuler, reprendre) plus le catalogue
 * d'événements — miroir du passeur Kotlin.
 */
@Suppress("TooManyFunctions")
internal class PasseurIndexationXml(
    private val index: IndexResources,
    private val catalogues: CataloguesPartages,
) {
    /** Fil UNIQUE des passages (démon — la JVM ne l'attend pas). */
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "indexation-xml").apply { isDaemon = true }
        }

    /** Observateurs enregistrés (façade hôte — ADR 0213). */
    private val observers = CopyOnWriteArrayList<ObserverIndexationXml>()

    /** Dernier classpath poussé par la sync (l'identité du passage). */
    @Volatile
    private var classpathCurrent: ClasspathXml? = null

    /** Génération courante — un passage PÉRIMÉ s'arrête à la prochaine unité. */
    @Volatile
    private var generated: Long = 0

    /** Un passage est-il en vol (annulation possible, ADR 0214) ? */
    @Volatile
    private var enVol: Boolean = false

    /** Annulation demandée pour le passage en vol (ADR 0214 — D5). */
    @Volatile
    private var cancellationDemandee: Boolean = false

    /** Unités ÉCARTÉES du dernier passage (reprise ciblée, ADR 0214 — D4). */
    @Volatile
    private var deviationsLastPassage: List<String> = emptyList()

    /** Unités NON TRAITÉES du dernier passage (annulation — reprise). */
    @Volatile
    private var pendancesLastPassage: Int = 0

    /** Enregistre un observateur (poignée de désinscription). */
    internal fun record(observer: ObserverIndexationXml): Closeable {
        observers.add(observer)
        return Closeable { observers.remove(observer) }
    }

    /**
     * Demande un passage pour [classpath] (une fois par sync, ADR
     * 0211) — retour IMMÉDIAT, le travail part sur le fil dédié.
     */
    internal fun definirClasspath(classpath: ClasspathXml): Boolean {
        classpathCurrent = classpath
        generated++
        executor.execute { passer() }
        return true
    }

    /** Annule le passage en vol (ADR 0214 — D5) ; `false` hors vol. */
    internal fun cancelPassage(): Boolean {
        if (!enVol) return false
        cancellationDemandee = true
        return true
    }

    /**
     * Retente les échecs du dernier passage (ADR 0214 — D4) : le cache
     * mtime rend les unités saines REPRIS, seuls les dossiers/AAR
     * douteux (jamais mis en cache) et les pendances d'une annulation
     * sont re-payés. `false` quand il n'y a rien à retenter.
     */
    internal fun reesayerFailures(): Boolean {
        if (deviationsLastPassage.isEmpty() && pendancesLastPassage == 0) return false
        generated++
        executor.execute { passer() }
        return true
    }

    // ── Le passage ────────────────────────────────────────────────────

    /** Compteurs courants du passage (assemblage des événements). */
    private class Counters {
        var faits = 0
        var reprises = 0
        var cancelled = false
        val deviations = mutableListOf<String>()
    }

    /**
     * Observation d'une PHASE du passage — tient les états à jour au
     * fil des notifications de l'index, publie un événement PAR unité
     * et honore l'annulation/le remplacement de génération.
     */
    private inner class ObservationPhase(
        private val maGenerated: Long,
        private val phase: PhaseDetailleeIndexationXml,
        private val states: MutableMap<String, StateEntryWorkXml>,
        private val warnings: MutableList<String>,
        private val counters: Counters,
    ) : IndexResources.ObservationPassage {
        /** Total connu de la phase (0 = indéterminé tant que non découvert). */
        private var units = 0

        override fun onUnit(
            name: String,
            issue: IndexResources.IssueUnit,
        ): Boolean {
            when (issue) {
                IndexResources.IssueUnit.REPRIS -> {
                    states[name] = StateEntryWorkXml.REPRIS
                    counters.reprises++
                }

                IndexResources.IssueUnit.TERMINE -> states[name] = StateEntryWorkXml.TERMINE

                IndexResources.IssueUnit.ECARTE -> {
                    states[name] = StateEntryWorkXml.ECARTE
                    counters.deviations.add(name)
                    warnings.add("$name : unité illisible (écartée)")
                }
            }
            counters.faits++
            units++
            publish(
                event(
                    phase = PhaseIndexationXml.CONSTRUCTION,
                    faits = units,
                    total = units,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = phase,
                    states = states,
                    reprises = counters.reprises,
                    durations = null,
                    breakdown = emptyList(),
                    bilan = null,
                    settled = false,
                ),
            )
            // Continuation : annulation demandée ou passage PÉRIMÉ.
            if (cancellationDemandee || maGenerated != generated) {
                counters.cancelled = true
                return false
            }
            return true
        }
    }

    /**
     * UN passage complet : catalogue + AAR (bibliothèques) puis racines
     * `res/` (sources) puis final. Tourne sur le fil dédié.
     *
     * Exemption detekt ciblée (règle 16) : LongMethod — le passage EST
     * la séquence des phases en UN récit linéaire (l'ordonnancement est
     * le contrat ADR 0213) ; CyclomaticComplexMethod/NestedBlockDepth/
     * ReturnCount — le récit porte les ISSUES des demandes (préchauffe
     * XE2 absente, annulation, péremption de génération, final
     * PRET/PARTIEL) : chaque branche est une décision DU CONTRAT
     * (même patron que le passeur Kotlin et construireInterne
     * d':lsp:index).
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount")
    private fun passer() {
        val classpath = classpathCurrent ?: return
        val maGenerated = generated
        val startPassage = System.currentTimeMillis()
        index.sonnerFeedingEngine()
        enVol = true
        cancellationDemandee = false
        val states = LinkedHashMap<String, StateEntryWorkXml>()
        val warnings = mutableListOf<String>()
        val counters = Counters()
        var pendances = 0
        var durationCatalog = 0L
        var durationAar = 0L
        var durationRoots = 0L
        var rootsUnits = 0
        var catalogAbsent = false
        try {
            // ── Phase BIBLIOTHEQUES : catalogue XE2 + AAR P3 ───────────
            val aars = classpath.rootsAar
            val nameCatalog = classpath.directoryPlateforme?.let { NAME_UNIT_CATALOG }
            (listOfNotNull(nameCatalog) + aars.map { it.path }).forEach { name ->
                states[name] = StateEntryWorkXml.EN_WAIT
            }
            val totalLibraries = states.size
            publish(
                event(
                    phase = PhaseIndexationXml.CONSTRUCTION,
                    faits = 0,
                    total = totalLibraries,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = PhaseDetailleeIndexationXml.LIBRARIES,
                    states = states,
                    reprises = 0,
                    durations = null,
                    breakdown = emptyList(),
                    bilan = null,
                    settled = false,
                ),
            )
            if (nameCatalog != null) {
                states[nameCatalog] = StateEntryWorkXml.ACTIVE
                publish(
                    event(
                        phase = PhaseIndexationXml.CONSTRUCTION,
                        faits = counters.faits,
                        total = totalLibraries,
                        entryCurrent = nameCatalog,
                        warnings = warnings,
                        phaseDetaillee = PhaseDetailleeIndexationXml.LIBRARIES,
                        states = states,
                        reprises = counters.reprises,
                        durations = null,
                        breakdown = emptyList(),
                        bilan = null,
                        settled = false,
                    ),
                )
                val resume = catalogues.dejaCharge(classpath.directoryPlateforme)
                val startCatalog = System.currentTimeMillis()
                val catalog = catalogues.catalog(classpath.directoryPlateforme)
                durationCatalog = System.currentTimeMillis() - startCatalog
                // X4 : plateforme absente = catalogue `null` caché —
                // l'entrée est ÉCARTÉE honnêtement (PARTIEL).
                if (catalog == null) {
                    catalogAbsent = true
                    states[nameCatalog] = StateEntryWorkXml.ECARTE
                    counters.deviations.add(nameCatalog)
                    warnings.add("${classpath.directoryPlateforme!!.path} : catalogue XE2 illisible (écarté)")
                } else {
                    states[nameCatalog] =
                        if (resume) StateEntryWorkXml.REPRIS else StateEntryWorkXml.TERMINE
                    if (resume) counters.reprises++
                }
                counters.faits++
                publish(
                    event(
                        phase = PhaseIndexationXml.CONSTRUCTION,
                        faits = counters.faits,
                        total = totalLibraries,
                        entryCurrent = null,
                        warnings = warnings,
                        phaseDetaillee = PhaseDetailleeIndexationXml.LIBRARIES,
                        states = states,
                        reprises = counters.reprises,
                        durations = null,
                        breakdown = emptyList(),
                        bilan = null,
                        settled = false,
                    ),
                )
            }
            if (cancellationDemandee || maGenerated != generated) {
                counters.cancelled = true
            }
            if (!counters.cancelled) {
                val startAar = System.currentTimeMillis()
                val observationAar =
                    ObservationPhase(
                        maGenerated,
                        PhaseDetailleeIndexationXml.LIBRARIES,
                        states,
                        warnings,
                        counters,
                    )
                index.definirAar(aars, observationAar)
                // Lot 4 : les R.txt des AAR EXPLOSÉS du fournisseur
                // (R transitifs des bibliothèques — l'explosion a déjà eu
                // lieu, on ne re-dézippe RIEN) ; sans observation (lecture
                // unitaire rapide, l'événement de phase couvre la période).
                index.definirRTxt(classpath.filesRTxt)
                durationAar = System.currentTimeMillis() - startAar
            }
            if (counters.cancelled) {
                pendances = states.count { it.value == StateEntryWorkXml.EN_WAIT }
                warnings.add("passage annulé par l'utilisateur")
            }
            if (maGenerated != generated) return
            // ── Phase SOURCES : racines res/ du projet ────────────────
            publish(
                event(
                    phase = PhaseIndexationXml.CONSTRUCTION,
                    faits = 0,
                    total = 0,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = PhaseDetailleeIndexationXml.SOURCES,
                    states = states,
                    reprises = counters.reprises,
                    durations = null,
                    breakdown = emptyList(),
                    bilan = null,
                    settled = false,
                ),
            )
            if (!counters.cancelled) {
                val startRoots = System.currentTimeMillis()
                val observationRoots =
                    ObservationPhase(
                        maGenerated,
                        PhaseDetailleeIndexationXml.SOURCES,
                        states,
                        warnings,
                        counters,
                    )
                index.definir(classpath.rootsSources, observationRoots)
                durationRoots = System.currentTimeMillis() - startRoots
                rootsUnits = states.count {
                    it.key !in (listOfNotNull(nameCatalog) + aars.map { aar -> aar.path })
                }
            }
            if (maGenerated != generated) return
            // ── Final : PRET ou PARTIEL, bilan paritaire ──────────────
            val phase =
                if (counters.deviations.isEmpty() && !counters.cancelled) {
                    PhaseIndexationXml.PRET
                } else {
                    PhaseIndexationXml.PARTIAL
                }
            val durations = DurationsPhasesXml(librariesMs = durationCatalog + durationAar, sourcesMs = durationRoots)
            publish(
                event(
                    phase = phase,
                    faits = counters.faits,
                    total = states.size,
                    entryCurrent = null,
                    warnings = warnings,
                    phaseDetaillee = PhaseDetailleeIndexationXml.NONE,
                    states = states,
                    reprises = counters.reprises,
                    durations = durations,
                    breakdown =
                        listOf(
                            BreakdownIndexeurXml(
                                identifiant = IDENTIFIANT_CATALOG,
                                label = "Catalogue plateforme (XE2)",
                                millisecondesCumulees = durationCatalog,
                                nombreEntries = if (nameCatalog != null) 1 else 0,
                            ),
                            BreakdownIndexeurXml(
                                identifiant = IDENTIFIANT_AAR,
                                label = "Ressources des AAR (P3)",
                                millisecondesCumulees = durationAar,
                                nombreEntries = aars.size,
                            ),
                            BreakdownIndexeurXml(
                                identifiant = IDENTIFIANT_RESOURCES,
                                label = "Ressources du projet (XE3)",
                                millisecondesCumulees = durationRoots,
                                nombreEntries = rootsUnits,
                            ),
                        ),
                    bilan =
                        BilanLastPassageXml(
                            durationMs = System.currentTimeMillis() - startPassage,
                            artefactsTotal = states.size,
                            artefactsRepris = counters.reprises,
                            artefactsReconstruits = (counters.faits - counters.reprises).coerceAtLeast(0),
                            filesParcourus = 0,
                            filesReanalyses = 0,
                            indexeurPlusCouteux =
                                listOf(
                                    durationCatalog to IDENTIFIANT_CATALOG,
                                    durationAar to IDENTIFIANT_AAR,
                                    durationRoots to IDENTIFIANT_RESOURCES,
                                ).maxByOrNull { it.first }?.second,
                            horodatageMs = System.currentTimeMillis(),
                        ),
                    settled = !counters.cancelled,
                ),
            )
        } finally {
            if (maGenerated == generated) {
                deviationsLastPassage = counters.deviations
                pendancesLastPassage = pendances
            }
            enVol = false
        }
    }

    /** Publie un événement à CHAQUE observateur (un fautif n'arrête rien). */
    private fun publish(event: EventIndexationXml) {
        for (observer in observers) {
            try {
                observer.onEvent(event)
            } catch (t: Throwable) {
                LOGGER.log(Level.WARNING, "observateur d'indexation fautif (ignoré)", t)
            }
        }
    }

    /**
     * Assemble un événement (la liste de travail suit l'ordre du
     * passage ; le breakdown n'est rempli qu'au final).
     *
     * Exemption detekt ciblée (règle 16) : LongParameterList — UN
     * paramètre par champ de [EvenementIndexationXml], l'assemblage
     * un-à-un est la lisibilité même (même exonération que le passeur
     * Kotlin).
     */
    @Suppress("LongParameterList")
    private fun event(
        phase: PhaseIndexationXml,
        faits: Int,
        total: Int,
        entryCurrent: String?,
        warnings: List<String>,
        phaseDetaillee: PhaseDetailleeIndexationXml,
        states: Map<String, StateEntryWorkXml>,
        reprises: Int,
        durations: DurationsPhasesXml?,
        breakdown: List<BreakdownIndexeurXml>,
        bilan: BilanLastPassageXml?,
        settled: Boolean,
    ): EventIndexationXml =
        EventIndexationXml(
            phase = phase,
            faits = faits,
            total = total,
            entryCurrent = entryCurrent,
            warnings = warnings.toList(),
            errors = emptyList(),
            phaseDetaillee = phaseDetaillee,
            listWork = states.map { EntryWorkXml(it.key, it.value) },
            breakdownIndexeurs = breakdown,
            durationsPhases = durations,
            bilanLastPassage = bilan,
            settled = settled,
            reprises = reprises,
        )

    private companion object {
        private val LOGGER: Logger = Logger.getLogger(PasseurIndexationXml::class.java.name)

        /** Nom de l'unité catalogue XE2 dans la liste de travail. */
        internal const val NAME_UNIT_CATALOG: String = "catalogue XE2 (plateforme)"

        /** Identifiants des indexeurs (breakdown — libellés affichables). */
        internal const val IDENTIFIANT_CATALOG: String = "catalogue-xe2"
        internal const val IDENTIFIANT_AAR: String = "aar-p3"
        internal const val IDENTIFIANT_RESOURCES: String = "ressources-xe3"
    }
}
