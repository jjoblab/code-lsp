package jo.codeide.lsp.java.concurrency

import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Ordonnanceur du moteur (étage N1, cahier fiche 048 — **amendé V-F2**).
 *
 * **Pool plafonné (V-F2 — ADR 0029 phase 2, ADR 0010 schéma B « workers
 * plafonnés 2–3 »)** : l'ordonnanceur n'est plus un worker unique mais un
 * PETIT pool (2 par défaut, propriété
 * `jo.codeide.lsp.java.ordonnanceur.workers`, borné 1..3 — un appareil
 * monocœur peut revenir au comportement d'avant V-F2 avec `=1`). Deux
 * files traversent les mêmes workers :
 *
 *  - **tâches interactives** (complétion, hover, diagnostics de frappe) :
 *    soumises avec une clé de FICHIER ; la plus récente **supersède** les
 *    interactives encore en attente du même fichier — leur `Future` se
 *    solde par une `CancellationException` (l'appelant ne doit PAS la
 *    propager comme une erreur serveur) ;
 *  - **tâches d'analyse** (indexation, diagnostics de fond) : durables,
 *    jamais supersedées par une plus récente.
 *
 * **Contrat (fiche 048 amendée)** : les tâches interactives d'un MÊME
 * fichier ne se chevauchent JAMAIS (une clé en cours d'exécution bloque
 * la prise de la suivante — le worker la laisse en file et sert une autre
 * tâche) ; les tâches de fichiers DISTINCTS (et les analyses) PEUVENT
 * courir en parallèle, dans la limite du plafond de workers — le maximum
 * d'exécutions en vol est au plus [workers]. L'ancienne garantie
 * « exactement 1 en vol » reste obtenue en posant le plafond à 1.
 *
 * **Voies priorisées (V-H — branchement du protocole, ADR 0010 : « le
 * scheduler 3 lanes est conservé »)** : [soumettrePrioritaire] est la
 * soumission GÉNÉRIQUE typée consommée par la couche protocole — trois
 * voies (0 = FRAPPE : complétion et aide de signature, 1 = NAVIGATION,
 * 2 = CONFORT : inlay, actions…), la prise d'un worker privilégie la voie
 * la plus BASSE puis l'ordre de soumission ; la supersession d'une tâche
 * priorisée ne l'annule pas mais la SOLDE par la VALEUR DE REMPLACEMENT
 * fournie (une réponse VIDE honnête — le client attend une réponse pour
 * l'identifiant de sa requête) ; une soumission de voie FRAPPE rend
 * caduques les tâches EN ATTENTE des voies inférieures du MÊME fichier
 * (la frappe a déplacé le texte). L'exclusion par fichier s'applique à
 * TOUTES les voies (jamais deux tâches du même fichier en vol).
 *
 * @param nom nom de l'ordonnanceur (préfixe des threads workers).
 * @param workers le plafond de workers (borné 1..3 ; défaut : propriété
 *   `jo.codeide.lsp.java.ordonnanceur.workers`, sinon 2).
 */
public class SchedulerEngine(
    name: String,
    workers: Int = WORKERS_PER_PROPERTY,
) : AutoCloseable {

    /** Verrou de la file interne + condition de réveil des workers. */
    private val lock = ReentrantLock()

    /** Condition de réveil (nouvelle tâche, clé libérée, arrêt). */
    private val aWork = lock.newCondition()

    /** Interactives en attente par fichier : seule la plus récente survit. */
    private val interactivesEnWait = HashMap<String, Task>()

    /** File FIFO des tâches prêtes à courir (ordres de soumission respectés). */
    private val pretes = ArrayList<Task>()

    /**
     * Les tâches PRIORISÉES en attente (V-H — branchement protocole) :
     * servies par voie croissante puis ordre de soumission ; l'exclusion
     * par fichier est PARTAGÉE avec les tâches historiques ([clesEnCours]).
     */
    private val prioriseesEnWait = ArrayList<TaskPriority<*>>()

    /** Le séquenceur des soumissions priorisées (ordre stable par voie). */
    private var sequencePriorisees: Long = 0

    /** Clés de fichiers dont une tâche EST en cours d'exécution (jamais deux). */
    private val keysEnCours = HashSet<String>()

    /** Compteur des supersessions effectives (surface observable, fiche 048). */
    private val supersessions = AtomicInteger(0)

    /** Compteur des complétions (tâches réellement exécutées jusqu'au bout). */
    private val completions = AtomicInteger(0)

    /** Première défaillance rapportée (pattern de diagnostic du cahier). */
    private val firstFailure = AtomicReference<Throwable?>(null)

    /** Exécutions en vol (garde du contrat : max constaté == plafond). */
    private val enVol = AtomicInteger(0)

    /** Le plafond de workers effectif (borné 1..3). */
    private val cap: Int = workers.coerceIn(1, 3)

    @Volatile
    private var stopped: Boolean = false

    /** Les workers (threads démons, démarrent à la naissance). */
    private val workersThreads: List<Thread> = (1..cap).map { index ->
        Thread({ loopWorker() }, "ordonnanceur-$name-$index").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Soumet une tâche INTERACTIVE liée à un fichier.
     *
     * La soumission supersede immédiatement toute interactive du même
     * fichier **encore en attente** (sa future se solde par
     * `CancellationException`) ; la tâche en cours d'exécution sur un
     * worker n'est jamais interrompue — et la suivante du même fichier
     * attend qu'elle soit terminée (contrat « jamais deux du même fichier
     * en vol », fiche 048 amendée V-F2).
     *
     * @param fichier clé de supersession (chemin du document).
     * @param fournisseur le calcul à exécuter sur un worker.
     * @return la future de la tâche (complétée, supersedée ou en échec).
     */
    public fun submitInteractif(file: String, provider: Callable<Unit>): Future<Unit> {
        val task = Task(file, provider)
        lock.withLock {
            if (stopped) {
                task.future.cancel(false)
            } else {
                interactivesEnWait.remove(file)?.let { old ->
                    if (old.superseder()) {
                        supersessions.incrementAndGet()
                    }
                }
                interactivesEnWait[file] = task
                pretes.add(task)
                aWork.signalAll()
            }
        }
        return task.future
    }

    /**
     * Soumet une tâche d'ANALYSE (durable, jamais supersedée).
     *
     * @param fournisseur le calcul à exécuter sur un worker.
     * @return la future de la tâche.
     */
    public fun submitAnalysis(provider: Callable<Unit>): Future<Unit> {
        val task = Task(null, provider)
        lock.withLock {
            if (stopped) {
                task.future.cancel(false)
            } else {
                pretes.add(task)
                aWork.signalAll()
            }
        }
        return task.future
    }

    /**
     * Le PLAFOND de workers de cet ordonnanceur (sonde — V-F2).
     *
     * @return le nombre de workers démarrés (1..3).
     */
    public fun workers(): Int = cap

    /**
     * Nombre de supersessions effectives depuis la naissance.
     *
     * Surface observable exigée par le cahier (fiche 048) : à conserver
     * pour le banc de parité.
     */
    public fun supersededCount(): Int = supersessions.get()

    /**
     * Arrête l'ordonnanceur : idempotent (le second appel ne lève pas),
     * les workers se terminent, les tâches en attente sont annulées — les
     * PRIORISÉES se soldent par leur valeur de REMPLACEMENT (V-H : le
     * client attend une réponse, la réponse vide honnête lui parvient).
     */
    public fun shutdown() {
        lock.withLock {
            if (stopped) return
            stopped = true
            for ((_, task) in interactivesEnWait) {
                task.superseder()
            }
            interactivesEnWait.clear()
            for (task in pretes) {
                task.superseder()
            }
            pretes.clear()
            val enWait = ArrayList(prioriseesEnWait)
            prioriseesEnWait.clear()
            enWait.forEach { it.balancePerReplacement() }
            aWork.signalAll()
        }
    }

    /** Alias de [shutdown] pour l'usage auto-fermable. */
    override fun close() {
        shutdown()
    }

    /**
     * Soumet une tâche PRIORISÉE typée (V-H — branchement du protocole).
     *
     * Sémantique (miroir des lanes du scheduler vendord, transposée à la
     * couche protocole) :
     *
     *  - **Priorité** : 0 = FRAPPE (complétion, aide de signature),
     *    1 = NAVIGATION, 2 = CONFORT. La prise d'un worker privilégie la
     *    voie la plus BASSE, puis l'ordre de soumission — une complétion
     *    ne patiente JAMAIS derrière une file d'inlay/actions.
     *  - **Supersession à VALEUR** : une tâche EN ATTENTE remplacée (même
     *    fichier, même voie — ou voie inférieure lors d'une soumission
     *    FRAPPE) se solde par [remplacement] — typiquement la réponse
     *    VIDE du type de la requête : le client attend une réponse pour
     *    son identifiant, une liste vide est honnête, une exception
     *    serait du bruit.
     *  - **Exclusion par fichier** : jamais deux tâches du MÊME fichier en
     *    vol, toutes voies confondues (contrat V-F2 inchangé).
     *  - **Durabilité** : `fichier` null = tâche DURABLE (jamais
     *    supersedée, pas d'exclusion de clé — requêtes d'espace de travail).
     *  - **Arrêt** : après [shutdown], la soumission se solde
     *    immédiatement par [remplacement] (aucun calcul).
     *
     * @param fichier la clé de supersession/exclusion (chemin ou URI du
     *   document ; null = durable).
     * @param priorite la voie (0 frappe, 1 navigation, 2 confort).
     * @param calcul le calcul à exécuter sur un worker.
     * @param remplacement la valeur qui solde la tâche supersedée ou
     *   refusée (la réponse vide honnête du type).
     * @return la future de la requête (complétée, remplacée ou en échec).
     */
    public fun <T> submitPriority(
        file: String?,
        priority: Int,
        computation: () -> T,
        replacement: () -> T,
    ): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        lock.withLock {
            if (stopped) {
                future.complete(replacement())
                return future
            }
            val sequence = sequencePriorisees++
            if (file != null) {
                // (a) Même fichier, MÊME voie : la plus récente remplace.
                // (b) Une soumission de FRAPPE rend caduques les tâches EN
                // ATTENTE des voies inférieures du même fichier : le texte
                // a bougé, leurs coordonnées sont périmées.
                val stale = prioriseesEnWait.filter { task ->
                    task.key == file &&
                        (task.priority == priority || (priority <= PRIORITY_FRAPPE && task.priority > priority))
                }
                if (stale.isNotEmpty()) {
                    prioriseesEnWait.removeAll(stale.toSet())
                    stale.forEach { it.balancePerReplacement() }
                }
            }
            prioriseesEnWait.add(
                TaskPriority(file, priority, sequence, computation, replacement, future),
            )
            aWork.signalAll()
        }
        return future
    }

    /**
     * Boucle d'un worker : prend la tâche PRIORISÉE prenable de voie la
     * plus basse (puis ordre de soumission), sinon la plus ancienne tâche
     * historique PRENABLE (dont la clé de fichier n'est pas déjà en cours
     * sur un autre worker — jamais deux tâches du même fichier en vol),
     * l'exécute, recommence.
     */
    private fun loopWorker() {
        while (true) {
            var history: Task? = null
            var priority: TaskPriority<*>? = null
            lock.withLock {
                while (history == null && priority == null && !stopped) {
                    val prenablePriorisee = prioriseesEnWait
                        .filter { it.key == null || it.key !in keysEnCours }
                        .minByOrNull { it.priority * ORDER_MAGNITUDE + it.sequence }
                    if (prenablePriorisee != null) {
                        prioriseesEnWait.remove(prenablePriorisee)
                        if (prenablePriorisee.key != null) {
                            keysEnCours.add(prenablePriorisee.key)
                        }
                        priority = prenablePriorisee
                    } else {
                        val prenable = pretes.withIndex().firstOrNull { (_, t) ->
                            t.key == null || t.key !in keysEnCours
                        }
                        if (prenable != null) {
                            val (index, t) = prenable
                            pretes.removeAt(index)
                            if (t.key != null && interactivesEnWait[t.key] === t) {
                                interactivesEnWait.remove(t.key)
                            }
                            if (t.key != null) {
                                keysEnCours.add(t.key)
                            }
                            history = t
                        } else {
                            aWork.await()
                        }
                    }
                }
            }
            val priseHistory = history
            val prisePriority = priority
            when {
                priseHistory != null -> {
                    if (priseHistory.isCancelled()) {
                        // Supersedée entre la prise et l'exécution : rien à courir,
                        // mais la clé doit être libérée pour les suivantes.
                        releaseKey(priseHistory)
                    } else {
                        enVol.incrementAndGet()
                        try {
                            priseHistory.future.run()
                            if (!priseHistory.future.isCancelled) {
                                completions.incrementAndGet()
                            }
                        } finally {
                            enVol.decrementAndGet()
                            releaseKey(priseHistory)
                        }
                    }
                }
                prisePriority != null -> {
                    enVol.incrementAndGet()
                    try {
                        prisePriority.courir()
                        completions.incrementAndGet()
                    } finally {
                        enVol.decrementAndGet()
                        releaseKey(prisePriority)
                    }
                }
                else -> return // arrêté
            }
        }
    }

    /** Libère la clé de fichier d'une tâche terminée et réveille les workers. */
    private fun releaseKey(task: Task) {
        if (task.key == null) return
        lock.withLock {
            keysEnCours.remove(task.key)
            aWork.signalAll()
        }
    }

    /** Libère la clé de fichier d'une tâche priorisée terminée (V-H). */
    private fun releaseKey(task: TaskPriority<*>) {
        if (task.key == null) return
        lock.withLock {
            keysEnCours.remove(task.key)
            aWork.signalAll()
        }
    }

    /**
     * Représentation interne d'une tâche : future + clé de supersession
     * (null pour une analyse — jamais supersedée).
     */
    private inner class Task(
        val key: String?,
        provider: Callable<Unit>,
    ) {
        val future: FutureTask<Unit> = FutureTask(
            Callable {
                try {
                    provider.call()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    firstFailure.compareAndSet(null, t)
                    throw t
                }
            },
        )

        fun isCancelled(): Boolean = future.isCancelled

        /** Marque la tâche annulée ; vrai ssi l'annulation a pris (pas encore courue). */
        fun superseder(): Boolean = future.cancel(false)
    }

    /**
     * Une tâche PRIORISÉE (V-H — branchement protocole) : future typée à
     * VALEUR DE REMPLACEMENT (jamais d'annulation — le client attend une
     * réponse pour l'identifiant de sa requête), voie et séquence pour la
     * prise des workers.
     */
    private inner class TaskPriority<T>(
        val key: String?,
        val priority: Int,
        val sequence: Long,
        val computation: () -> T,
        val replacement: () -> T,
        val future: CompletableFuture<T>,
    ) {
        /**
         * Exécute le calcul et solde la future ; une tâche déjà soldée
         * (supersession entre la prise et l'exécution) ne court PAS — voie
         * économique : aucun travail moteur pour une requête obsolète.
         */
        fun courir() {
            if (future.isDone) return
            try {
                val result = computation()
                future.complete(result)
            } catch (t: Throwable) {
                firstFailure.compareAndSet(null, t)
                future.completeExceptionally(t)
            }
        }

        /** Solde la tâche par la valeur de remplacement (supersession/arrêt). */
        fun balancePerReplacement() {
            try {
                future.complete(replacement())
            } catch (t: Throwable) {
                future.completeExceptionally(t)
            }
        }
    }

    public companion object {
        /** La voie FRAPPE : complétion, aide de signature (V-H — protocole). */
        public const val PRIORITY_FRAPPE: Int = 0

        /** L'écart d'ordre de grandeur entre voies (la voie domine le séquençage). */
        private const val ORDER_MAGNITUDE: Long = 1_000_000_000L

        /**
         * Plafond lu à l'initialisation : propriété système
         * `jo.codeide.lsp.java.ordonnanceur.workers` (bornée 1..3), défaut 2
         * — le « workers plafonnés 2–3 » de l'ADR 0010 schéma B, exécuté par
         * V-F2. `1` rétablit le worker unique d'avant V-F2.
         */
        private val WORKERS_PER_PROPERTY: Int =
            System.getProperty("jo.codeide.lsp.java.ordonnanceur.workers")?.toIntOrNull()?.coerceIn(1, 3) ?: 2
    }
}
