package jo.codeide.lsp.java

import jo.codeide.lsp.java.concurrency.EpochRemoved
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import jo.codeide.lsp.java.memory.ReportPressureMemory

/**
 * Environnement de compilation (étage N1, fiches 034/047) — nom neutre :
 * orchestration pure, aucune classe ecj/JDT dérivée.
 *
 * Rôle : détenir les **contextes par module** (racines sources, classpath,
 * niveau Java) et dériver paresseusement un [MoteurJava] par module — SON
 * verrou, SES caches (isolation lot E). Trois surfaces verrouillées par le
 * cahier :
 *
 *  - **routage fichier → module** (fiche 047) : le routeur est une fonction
 *    chemin → module (null = contexte défaut), posée UNE fois et RELUE à
 *    chaque requête — aucun cache de décision ne fige un modèle devenu
 *    obsolète ; un routeur qui jette ne casse JAMAIS une requête ;
 *  - **sémantiques replaceAll par module** (fiche 034) : remplacement
 *    redondant = no-op système (même moteur, zéro notification) ;
 *    remplacement effectif (listes OU niveau) = moteur reconstruit et
 *    auditeurs notifiés EXACTEMENT une fois ; l'invalidation est de
 *    périmètre MODULE (une sync de `:a` ne vide que le moteur de `:a`) ;
 *  - **champ partagé index** (fiche 034) : [setIndexNoms] invalide le
 *    moteur défaut ET tous les moteurs de module (idempotent pour la même
 *    instance).
 *
 * Les clés de module vides ou nulles visent le contexte DÉFAUT (comportement
 * documenté, fiche 034) ; les racines posées doivent EXISTER sur disque
 * (garde `isDirectory`).
 *
 * ## Double-tampon et époques (vague V-F1 — ADR 0029 phase 1)
 *
 * Le déficit corrigé ici (G-030 / H2) : avant V-F1, un remplacement effectif
 * disposait l'ancien moteur SUR LE CHAMP, et la requête suivante payait la
 * reconstruction froide de l'environnement de noms (jrt + jars — mesuré
 * 11–12 s côté appareil) DANS son propre fil : l'appareil « se figeait » aux
 * premières frappes post-sync. Depuis V-F1 :
 *
 *  - **double-tampon** : à un remplacement effectif AVEC moteur vivant,
 *    l'ancien moteur CONTINUE DE SERVIR pendant qu'un fil démon construit le
 *    neuf (moteur + réchauffement de l'environnement — voir [rechauffer]) ;
 *    le SWAP est atomique (sous le verrou d'orchestration) ; l'ancien est
 *    alors RETIRÉ : son jeton d'époque est annulé (les points de contrôle
 *    d'annulation fine coupent les collectes et balayages en cours), puis
 *    disposé (le moniteur du moteur attend naturellement la fin des calculs
 *    en vol) ;
 *  - **époques** : chaque remplacement effectif incrémente la GÉNÉRATION du
 *    module (l'époque copy-on-write des documents N8, étendue à
 *    l'environnement). Le protocole [calculerFraiche] capture le couple
 *    (moteur, génération) ATOMIQUEMENT, calcule, puis ne LIVRE que si
 *    l'époque n'a pas tourné — sinon il REJOUE le calcul sur l'époque
 *    courante (« 0 réponse périmée », rejeu des requêtes coupées). Servi par
 *    l'ancien moteur PENDANT la construction : légitime par construction
 *    (c'est l'époque vivante jusqu'au swap) ;
 *  - **repli documenté** : la propriété système
 *    `jo.codeide.lsp.java.doubletampon.disabled=true` rétablit le
 *    comportement d'avant V-F1 (dispose immédiat et synchrone à la sync) ;
 *    le protocole d'époque reste actif dans les DEUX régimes (la génération
 *    avance dans tous les cas).
 *
 * **Contrat Android (V-B — ADR 0020, décision D2)** : chaque contexte peut
 * porter un [jo.codeide.lsp.java.androidproject.ContratAndroidMoteur] (posé
 * par la sync hôte — il PRIME) ; sinon le moteur dérive le sien DU DISQUE
 * ([jo.codeide.lsp.java.androidproject.ModeleAndroidDerive] — parseur Gradle
 * tolérant) au premier usage, derrière le drapeau de repli
 * `jo.codeide.lsp.java.androidproject.derivation.disabled`.
 *
 * @param jdkHome home JDK explicite (null = runtime courant ; sans
 * `lib/modules` ni fournisseur jrt instanciable = pas de jrt — le régime
 * reste PLEIN dès qu'un jar de contexte porte la plateforme, v1.1.4).
 * @param complianceDefaut niveau Java par défaut (défaut constructeur « 17 »,
 * transmis par héritage aux modules sans niveau posé).
 */
public class CompilationEnvironment(
    private val jdkHome: Path? = null,
    private val complianceDefaut: String = "17",
) {

    /** Contexte d'un module (listes + niveau demandé + contrat Android). */
    private data class ContextModule(
        val roots: List<Path>,
        val jars: List<Path>,
        val levelRequest: String?,
        val projectAndroid: jo.codeide.lsp.java.androidproject.ContractAndroidEngine?,
        /** Lot 4 : vrai ssi le module est ALIMENTÉ par un fournisseur
         *  d'espace de travail (le pont) — la dérivation disque
         *  (`build.gradle` relu par `ModelAndroidDerived`) est ÉTEINTE
         *  pour lui : le fournisseur est la source de vérité, la lecture
         *  Gradle ne reste qu'en REPLI (module non alimenté). */
        val fedByWorkspace: Boolean = false,
    )

    /**
     * Prise d'époque (V-F1) : le couple (moteur vivant, génération) capturé
     * ATOMIQUEMENT sous le verrou — l'unité du protocole [calculerFraiche].
     *
     * @property cle la clé de module normalisée ("" = défaut).
     * @property moteur le moteur VIVANT de l'époque capturée (jamais null —
     *   construit paresseusement à la prise si le module n'en avait pas).
     * @property generation la génération du module au moment de la capture.
     */
    private class Prise(val key: String, val engine: JavaEngine, val generated: Long)

    /** Contextes par module (clé normalisée ; "" = défaut). */
    private val contexts = HashMap<String, ContextModule>()

    /** Moteurs vivants par module (clé normalisée ; "" = défaut). */
    private val engines = LinkedHashMap<String, JavaEngine>()

    /**
     * Génération (époque) par module (V-F1) : incrémentée à CHAQUE
     * remplacement effectif, attachement d'index et libération — une
     * réponse calculée contre une génération révolue n'est jamais livrée
     * ([calculerFraiche] la rejoue sur l'époque courante).
     */
    private val generations = HashMap<String, Long>()

    /** Ordre d'insertion des modules (pour [moteursVivants] après le défaut). */
    private val orderModules = mutableListOf<String>()

    /**
     * Inventaire ordonné des racines sources des CONTEXTES posés (défaut
     * en tête, puis modules dans l'ordre de leur première pose) — la
     * surface de balayage des symboles d'espace de l'étage N8 quand le
     * serveur vit sur un environnement (INTEGRATION-CODEIDE §3.3,
     * option B) : les moteurs étant paresseux, cet inventaire ne dépend
     * PAS de leur construction — un module nourri par la sync mais
     * jamais sollicité expose déjà SES racines.
     *
     * @return les racines vivantes (photographie ordonnée, dédoublonnée).
     */
    public fun rootsSources(): List<Path> = lock.withLock {
        val result = LinkedHashSet<Path>()
        contexts[""]?.let { result.addAll(it.roots) }
        for (key in orderModules) {
            if (key != "") {
                contexts[key]?.let { result.addAll(it.roots) }
            }
        }
        return result.toList()
    }

    /**
     * Photographie des RACINES du contexte DÉFAUT (sonde d'état —
     * l'orchestrateur hôte et ses tests y vérifient le nourrissage du
     * contexte défaut avant/après les sync).
     *
     * @return les racines du contexte défaut (photographie).
     */
    public fun rootsDefaut(): List<Path> = lock.withLock {
        contexts[""]?.roots ?: emptyList()
    }

    /**
     * Photographie des JARS du contexte DÉFAUT (sonde d'état — les tests
     * d'orchestration de l'hôte y vérifient la plateforme du toolchain
     * avant toute sync, motif h4 écart 1).
     *
     * @return les jars du contexte défaut (photographie).
     */
    public fun jarsDefaut(): List<Path> = lock.withLock {
        contexts[""]?.jars ?: emptyList()
    }

    /** Index de noms partagé (champ de l'environnement). */
    private var indexNames: IndexNames? = null

    /** Auditeurs de contexte notifiés aux remplacements effectifs. */
    private val listeners = mutableListOf<(String) -> Unit>()

    /**
     * Auditeurs d'ÉPOQUE (V-F1) : notifiés APRÈS chaque swap de
     * double-tampon effectif — le moteur neuf est déjà vivant et sert ;
     * l'auditeur type (le serveur) y redemande la publication des
     * documents ouverts pour que les diagnostics des tampons suivent
     * l'époque. NON notifié quand la reconstruction a été dépassée par
     * une sync plus récente (aucun swap n'a eu lieu).
     */
    private val listenersEpoch = mutableListOf<(String) -> Unit>()

    /**
     * Verrou de l'orchestration (contextes + moteurs + observateurs) —
     * PÉRIMÈTRE orchestration (V-F2, ADR 0010 schéma B) : il est TOUJOURS
     * le verrou le plus EXTERNE (jamais pris alors qu'un verrou de module
     * ou de service est détenu) ; les dispositions de moteurs qu'il
     * ordonne prennent le verrou de compilation DU module en dessous.
     */
    private val lock = ReentrantLock()

    /** Routeur fichier → module, relu à CHAQUE requête (fiche 047). */
    public var routerFileModule: ((String) -> String?)? = null

    /**
     * Le fil unique des reconstructions de double-tampon (V-F1) : DÉMON,
     * paresseux — il n'existe que si une sync a déjà remplacé un moteur
     * vivant. Un seul fil (miroir du plafond de charge raisonnable de
     * l'ADR 0010 sur ART) : les syncs rapides successives s'y SÉRIALISENT,
     * chacune vérifiant sa génération avant de swapper.
     */
    private val filReconstruction by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "lspjava-double-tampon").apply { isDaemon = true }
        }
    }

    /**
     * Réchauffeur du moteur neuf (V-F1 — injectable pour les bancs) :
     * joué sur le fil de reconstruction AVANT le swap, il paie le coût
     * froid de l'environnement de noms PENDANT QUE L'ANCIEN SERT.
     *
     * V-A3 (retours appareil du 01/11/2026) : le défaut pré-chauffe
     * désormais TOUT le chemin de complétion ([MoteurJava.prechaufferClasspath]
     * — plateforme + ANNUAIRE phases 1-3 + sonde ecj chaude) : avant, « le
     * reste de l'annuaire rest[ait] paresseux, premier usage complétion » —
     * sur l'appareil ce premier usage explosait la borne client de 5 s et
     * tenait le verrou de compilation du moteur derrière le scan des
     * tables centrales du android.jar (~40 000 entrées) : la fenêtre de
     * figage des logs codeide-logs-2026-11-01 (complétions et diagnostics
     * en timeout en cascade après la 2e invocation à la même ancre).
     */
    internal var preheater: (JavaEngine) -> Unit = { engine ->
        runCatching { engine.prewarmClasspath() }
    }

    /**
     * Surcharge de REPLI par instance (V-F1 — réservée aux bancs : la
     * production règle le repli par la propriété système
     * `jo.codeide.lsp.java.doubletampon.disabled`, lue une fois) : vrai
     * rétablit le comportement d'avant V-F1 pour CET environnement
     * (dispose immédiat et synchrone à chaque remplacement effectif),
     * null laisse la propriété décider. Le protocole d'époque reste actif
     * dans les deux régimes.
     */
    internal var doubleBufferForceDisabled: Boolean? = null

    /**
     * Reconstructions de double-tampon en cours (V-F1 — sonde d'état) :
     * incrémenté à la soumission, décrémenté en fin de tâche ; les bancs
     * et l'hôte y observent la fenêtre de construction.
     */
    private val reconstructionsEnCours = AtomicInteger(0)

    init {
        contexts[""] = ContextModule(emptyList(), emptyList(), null, null)
    }

    /**
     * Rend le moteur d'un module (construction paresseuse, instance
     * canonique par module tant qu'aucun remplacement effectif n'a eu lieu).
     *
     * **Sous double-tampon (V-F1)** : pendant la fenêtre de reconstruction,
     * cette méthode rend l'ANCIEN moteur — il sert légitimement jusqu'au
     * swap (l'époque vivante). Le moteur neuf ne devient observable ICI
     * qu'après le swap ; [attendreReconstructions] borne l'attente.
     *
     * @param module la clé du module (`:app`) ; null ou vide = contexte défaut.
     * @return le moteur du module.
     */
    public fun engine(module: String? = null): JavaEngine {
        val key = normalize(module)
        lock.withLock { engines[key]?.let { return it } }
        // V-A3 (retours appareil 01/11/2026) : la construction se joue
        // HORS DU VERROU — sur l'appareil, un premier moteur (classpath
        // réel : android.jar + jars du modèle) mettait SECONDES à naître
        // et TENAIT le verrou GLOBAL : les requêtes des AUTRES modules
        // (et la diagnose) s'empilaient derrière — la fenêtre de figage
        // des logs. Double contrôle : on relit sous verrou et on ne pose
        // que si absent (une course perdante se dispose honnêtement).
        val context = lock.withLock { contexts[key] } ?: ContextModule(emptyList(), emptyList(), null, null)
        val new = createEngine(context)
        val pose = lock.withLock {
            val existing = engines[key]
            if (existing == null) {
                engines[key] = new
                if (key != "" && key !in orderModules) {
                    orderModules.add(key)
                }
                new
            } else {
                existing
            }
        }
        if (pose !== new) {
            runCatching { new.dispose() } // course perdante : honnêteté
        } else {
            prewarmAsynchronously(new) // V-A3 : la chauffe part aussitôt
        }
        return pose
    }

    /**
     * Soumet la pré-chauffe asynchrone d'un moteur fraîchement posé
     * (V-A3) : le PREMIER moteur d'un module ne passe pas par le fil de
     * reconstruction du double-tampon (pas de sortant) — sans ceci, la
     * première complétion paierait seule les coûts froids (annuaire +
     * LookupEnvironment) sur le fil de requête.
     *
     * Repli documenté (V-F1) : quand le double-tampon est désactivé, la
     * pré-chauffe ne part PAS — le repli garantit « aucun travail de
     * fond » (dispose immédiat, aucune reconstruction en vol : le
     * contrat éprouvé par DoubleTamponTest.repliDocumente…).
     */
    private fun prewarmAsynchronously(engine: JavaEngine) {
        if (doubleBufferForceDisabled ?: DOUBLE_BUFFER_DISABLED) return
        reconstructionsEnCours.incrementAndGet()
        try {
            filReconstruction.execute {
                try {
                    runCatching { preheater(engine) }
                } finally {
                    reconstructionsEnCours.decrementAndGet()
                }
            }
        } catch (_: Exception) {
            reconstructionsEnCours.decrementAndGet() // file morte : honnête
        }
    }

    /**
     * Le MODULE d'un document par le ROUTAGE (P3 — 15/11/2026) : la clé
     * normalisée du module qui portera le document (null pour le défaut).
     * Le routeur est relu à chaque appel (instantané courant du modèle),
     * un routeur fautif replie sur le défaut sans propager l'exception.
     *
     * @param chemin le chemin du document.
     * @return la clé du module (null = défaut, jamais d'exception).
     */
    public fun moduleOf(path: String): String? =
        try {
            normalize(routerFileModule?.invoke(path))
        } catch (_: Exception) {
            null
        }

    /**
     * Rend le moteur du fichier par le ROUTAGE (fiche 047) : le routeur est
     * relu à CHAQUE requête (instantané courant du modèle), un routeur
     * fautif replie sur le contexte défaut sans propager l'exception.
     *
     * @param chemin le chemin du document.
     * @return le moteur routé (ou le moteur du contexte défaut).
     */
    public fun engineForFile(path: String): JavaEngine {
        val module = try {
            routerFileModule?.invoke(path)
        } catch (_: Exception) {
            null
        }
        return engine(module)
    }

    /**
     * Le protocole de calcul FRAIS d'époque (V-F1 — « 0 réponse périmée ») :
     * l'extension aux ENVIRONNEMENTS du design copy-on-write des documents
     * (N8). Capture le couple (moteur, génération) ATOMIQUEMENT, exécute le
     * calcul sur ce moteur, puis ne livre le résultat que si l'époque du
     * module n'a pas tourné pendant le calcul — sinon REJEU sur l'époque
     * courante.
     *
     * Trois honnêtetés bornent le rejeu :
     *  - un calcul COUPÉ par l'annulation fine ([EpoqueRetiree] — le moteur
     *    a été retiré par un swap) est RELANCÉ jusqu'à
     *    [BORNE_COUPURES] fois : la coupure ne produit aucun résultat
     *    livrable ; au-delà (syncs en rafale soutenue), l'exception
     *    traverse — le client voit une erreur franche plutôt qu'un
     *    résultat périmé, et la frappe suivante rejoue ;
     *  - un calcul TERMINÉ mais périmé est relancé jusqu'à
     *    [BORNE_RELANCES] fois, puis le DERNIER résultat est livré (même
     *    clause que les documents : une réponse cohérente avec un état très
     *    récent vaut mieux qu'aucune réponse — le client relance de toute
     *    façon) ;
     *  - pendant la FENÊTRE de reconstruction, l'ancien moteur sert :
     *    c'est l'époque VIVANTE (par conception, « 0 figage ») — les
     *    réponses de cette fenêtre ne sont pas périmées.
     *
     * @param chemin le chemin du document interrogé (routé par
     * [routeurFichierModule], relu à chaque tentative).
     * @param calcul le calcul pur (moteur → résultat) : rejouable sans
     * effet de bord observable côté client.
     * @return le résultat FRAIS de l'époque courante.
     */
    public fun <T> computeFresh(path: String, computation: (JavaEngine) -> T): T {
        var relaunches = 0
        var cuts = 0
        while (true) {
            val prise = priseFor(path)
            val result = try {
                computation(prise.engine)
            } catch (e: EpochRemoved) {
                cuts += 1
                if (cuts >= BOUND_CUTS) throw e
                continue
            }
            val current = lock.withLock { generations[prise.key] ?: 0L }
            if (current == prise.generated) return result
            relaunches += 1
            if (relaunches >= BOUND_RELAUNCHES) return result
        }
    }

    /**
     * La prise d'époque (V-F1) : route le document, puis capture le couple
     * (moteur vivant, génération) SOUS LE VERROU — l'atomicité de la
     * capture est la garantie que le moteur servi et la génération lue
     * appartiennent à la MÊME époque.
     */
    private fun priseFor(path: String): Prise {
        val module = try {
            routerFileModule?.invoke(path)
        } catch (_: Exception) {
            null
        }
        val key = normalize(module)
        // V-A3 : même correction que [moteur] — la construction paresseuse
        // se joue HORS du verrou global (la fenêtre de figage appareil).
        lock.withLock {
            engines[key]?.let { return Prise(key, it, generations[key] ?: 0L) }
        }
        val context = lock.withLock { contexts[key] } ?: ContextModule(emptyList(), emptyList(), null, null)
        val new = createEngine(context)
        val engine = lock.withLock {
            val existing = engines[key]
            if (existing == null) {
                engines[key] = new
                if (key != "" && key !in orderModules) orderModules.add(key)
                new
            } else {
                existing
            }
        }
        if (engine !== new) {
            runCatching { new.dispose() } // course perdante : honnêteté
        } else {
            prewarmAsynchronously(new) // V-A3 : la chauffe part aussitôt
        }
        return Prise(key, engine, generations[key] ?: 0L)
    }

    /**
     * Remplace le contexte d'un module — surcharge IGNORANT le niveau : le
     * niveau demandé du module est CONSERVÉ (fiche 034 : « la surcharge 3
     * arguments conserve le niveau »).
     *
     * @param module la clé du module ; null ou vide = contexte défaut.
     * @param racines les racines sources (doivent exister : garde isDirectory).
     * @param jars les jars du classpath du module.
     */
    public fun replaceContextModule(module: String?, roots: List<Path>, jars: List<Path> = emptyList()) {
        lock.withLock {
            val key = normalize(module)
            val old = contexts[key]
            val level = old?.levelRequest
            applyReplacement(key, roots, jars, level, old?.projectAndroid, old)
        }
    }

    /**
     * Remplace le contexte d'un module AVEC niveau explicite (fiche 034) :
     * `null` ramène le module au niveau PAR DÉFAUT de l'environnement
     * (héritage) ; un changement de niveau SEUL est un remplacement effectif.
     *
     * @param module la clé du module ; null ou vide = contexte défaut.
     * @param racines les racines sources (doivent exister).
     * @param jars les jars du classpath du module.
     * @param niveau le niveau Java demandé (null = retour au défaut).
     */
    public fun replaceContextModule(module: String?, roots: List<Path>, jars: List<Path> = emptyList(), level: String?) {
        lock.withLock {
            val key = normalize(module)
            val old = contexts[key]
            applyReplacement(key, roots, jars, level, old?.projectAndroid, old)
        }
    }

    /**
     * Remplace le contexte d'un module AVEC son contrat Android (V-B —
     * ADR 0020, décision D2) : la VARIANTE SYNC — l'hôte vient de lire
     * `ModuleLsp.android` du modèle et le pose ICI ; ce contrat PRIME sur
     * toute dérivation disque future pour ce module (R3 de l'ADR).
     *
     * Un changement de contrat SEUL est un remplacement effectif (le moteur
     * doit re-fabriquer ses classes light).
     *
     * @param module la clé du module ; null ou vide = contexte défaut.
     * @param racines les racines sources (doivent exister).
     * @param jars les jars du classpath du module.
     * @param niveau le niveau Java demandé (null = conserver l'ancien).
     * @param projetAndroid le contrat Android sync (null = dérivation disque —
     *   sauf si le module est déjà ALIMENTÉ par le fournisseur d'espace
     *   de travail : un pont qui confirme « pas de facette Android » a
     *   raison, la dérivation ne la cherche pas).
     */
    public fun replaceContextModule(
        module: String?,
        roots: List<Path>,
        jars: List<Path> = emptyList(),
        level: String?,
        projectAndroid: jo.codeide.lsp.java.androidproject.ContractAndroidEngine?,
    ) {
        lock.withLock {
            val key = normalize(module)
            val old = contexts[key]
            applyReplacement(
                key, roots, jars, level ?: old?.levelRequest, projectAndroid, old,
                // Lot 4 : la pose du contrat Android par le PONT (n'importe
                // quelle valeur, facette ou null-avéré) marque le module
                // ALIMENTÉ — la lecture `build.gradle` de la dérivation est
                // éteinte pour lui (le fournisseur est la source de vérité).
                fedByWorkspace = true,
            )
        }
    }

    /**
     * Pose l'index de noms partagé (champ de l'environnement, fiche 034) :
     * l'attachement invalide le moteur défaut ET tous les moteurs de module ;
     * ré-attacher la MÊME instance ne re-invalide pas (idempotence).
     *
     * @param index l'index (null détache).
     */
    public fun setIndexNames(index: IndexNames?) {
        lock.withLock {
            if (index === indexNames) return
            indexNames = index
            invalidateAllEpoques()
            for ((_, engine) in engines) {
                engine.dispose()
            }
            engines.clear()
        }
    }

    /**
     * Enregistre un auditeur de contexte — notifié EXACTEMENT une fois par
     * remplacement EFFECTIF de contexte de module (clé du module en argument).
     *
     * @param auditeur le callback (clé de module normalisée).
     */
    public fun addListenerContext(listener: (String) -> Unit) {
        lock.withLock {
            listeners.add(listener)
        }
    }

    /**
     * Enregistre un auditeur d'ÉPOQUE (V-F1) : notifié après chaque swap de
     * double-tampon EFFECTIF — le moteur neuf est déjà vivant et sert.
     * L'auditeur type (le serveur) y redemande la publication des documents
     * ouverts : les diagnostics suivent l'époque au lieu d'attendre la
     * frappe suivante.
     *
     * @param auditeur le callback (clé de module normalisée).
     */
    public fun addListenerEpoch(listener: (String) -> Unit) {
        lock.withLock {
            listenersEpoch.add(listener)
        }
    }

    /**
     * Attend la DRAINAGE des reconstructions de double-tampon en cours
     * (V-F1 — sonde d'attente pour l'hôte et les bancs : après une sync,
     * borne le moment où le moteur neuf est vivant).
     *
     * @param dureeMaxMs la borne d'attente en millisecondes.
     * @return vrai ssi toutes les reconstructions sont drainées.
     */
    public fun attendreReconstructions(durationMaxMs: Long = 60_000): Boolean {
        val deadline = System.nanoTime() + durationMaxMs * 1_000_000
        while (reconstructionsEnCours.get() > 0) {
            if (System.nanoTime() >= deadline) return false
            Thread.sleep(5)
        }
        return true
    }

    /**
     * La GÉNÉRATION courante d'un module (V-F1 — sonde d'époque pour les
     * bancs et l'hôte) : croît à chaque remplacement effectif ; deux prises
     * de même génération servent la même époque.
     *
     * @param module la clé du module ; null ou vide = défaut.
     */
    public fun generatedOf(module: String?): Long = lock.withLock {
        generations[normalize(module)] ?: 0L
    }

    /**
     * Nombre de reconstructions de double-tampon EN COURS (V-F1 — sonde).
     */
    public fun reconstructionsEnCours(): Int = reconstructionsEnCours.get()

    /**
     * Garde de construction paresseuse par module (fiche 047) : faux avant
     * toute requête, vrai dès que le moteur du module existe.
     *
     * @param module la clé du module ; null ou vide = défaut.
     */
    public fun engineInitialise(module: String?): Boolean = lock.withLock {
        normalize(module) in engines
    }

    /**
     * Garde paresseuse par CHEMIN : route le fichier et rend la garde du
     * module routé (le défaut n'est construit que s'il est sollicité).
     *
     * @param chemin le chemin du document.
     */
    public fun engineInitialiseFor(path: String): Boolean {
        val module = try {
            routerFileModule?.invoke(path)
        } catch (_: Exception) {
            null
        }
        return engineInitialise(module)
    }

    /**
     * Inventaire ordonné des moteurs vivants (fiche 047) : le DÉFAUT en
     * première position, puis les modules dans l'ordre de leur première
     * construction.
     *
     * @return les moteurs vivants (photographie ordonnée).
     */
    public fun enginesLive(): List<JavaEngine> = lock.withLock {
        val result = mutableListOf<JavaEngine>()
        engines[""]?.let { result.add(it) }
        for (key in orderModules) {
            if (key != "") {
                engines[key]?.let { result.add(it) }
            }
        }
        return result
    }

    /** Niveau Java par défaut de l'environnement (défaut constructeur « 17 »). */
    public fun complianceDefaut(): String = complianceDefaut

    /**
     * Le relais MULTI-MODULES du shim `onTrimMemory` (vague V-F3 — ADR 0029
     * phase 3) : l'entrée NATURELLE de l'hôte — UN appel par signal, le
     * relais touche TOUS les moteurs VIVANTS (photographie — un moteur
     * construit pendant la fenêtre reçoit le signal suivant).
     *
     * La sémantique par moteur est celle de
     * [MoteurJava.pressionMemoire] (politique cumulative par niveau) ; le
     * rapport agrégé ADDITIONNE les compteurs et porte le drapeau
     * `environnementLibere` si AU MOINS UN moteur a été intégralement
     * libéré. Les moteurs en reconstruction de double-tampon sont
     * touchés AUSSI (leur `retirer`/dispose suit son propre drainage).
     *
     * @param niveau le niveau reçu (miroir ComponentCallbacks2).
     * @return le rapport agrégé de tout ce qui a été libéré.
     */
    public fun pressureMemory(level: Int): ReportPressureMemory {
        var parse = 0
        var memos = 0
        var negative = 0
        var environmentReleased = false
        for (engine in enginesLive()) {
            val report = engine.pressureMemory(level)
            parse += report.entriesParseReleased
            memos += report.memosDiagnoseReleased
            negative += report.negativeLocationReleased
            environmentReleased = environmentReleased || report.environmentReleased
        }
        return ReportPressureMemory(level, parse, memos, negative, environmentReleased)
    }

    /**
     * Libère l'environnement : tous les moteurs vivants sont disposés et
     * oubliés (les prochains accès construisent des moteurs distincts),
     * le routeur et les contextes sont conservés. Les reconstructions de
     * double-tampon en cours sont invalidées (leurs générations tournent —
     * aucune ne swappera après la libération).
     */
    public fun dispose() {
        lock.withLock {
            invalidateAllEpoques()
            for ((_, engine) in engines) {
                engine.dispose()
            }
            engines.clear()
        }
    }

    /** Applique les sémantiques replaceAll (no-op ou invalidation + notification unique). */
    private fun applyReplacement(
        key: String,
        roots: List<Path>,
        jars: List<Path>,
        level: String?,
        projectAndroid: jo.codeide.lsp.java.androidproject.ContractAndroidEngine?,
        old: ContextModule?,
    ) {
        // Lot 4 : le drapeau d'alimentation est TRANSMIS par le poseur du
        // contexte (replaceContextModule avec projet Android = le pont) —
        // un remplacement interne (niveau seul) le CONSERVE (un module
        // alimenté ne redevient JAMAIS non alimenté par un remplacement
        // interne ; seul un contextModule SANS drapeau l'éteint).
        applyReplacement(key, roots, jars, level, projectAndroid, old, old?.fedByWorkspace ?: false)
    }

    /** Les sémantiques replaceAll avec drapeau d'alimentation (lot 4). */
    private fun applyReplacement(
        key: String,
        roots: List<Path>,
        jars: List<Path>,
        level: String?,
        projectAndroid: jo.codeide.lsp.java.androidproject.ContractAndroidEngine?,
        old: ContextModule?,
        fedByWorkspace: Boolean,
    ) {
        // Garde : les racines doivent exister (fiche 047 — fixtures réelles).
        val rootsValidees = roots.filter { Files.isDirectory(it) }
        val new = ContextModule(rootsValidees, jars, level, projectAndroid, fedByWorkspace)
        if (old != null && old == new) {
            return // no-op système : même moteur, zéro notification
        }
        contexts[key] = new
        // L'ordre d'insertion vit à la PREMIÈRE POSE DE CONTEXTE (pas à la
        // première construction du moteur) : [racinesSources] expose les
        // racines d'un module nourri mais jamais encore sollicité, tandis
        // que [moteursVivants] n'itère que les moteurs EXISTANTS — même
        // sortie qu'avant pour elle.
        if (key != "" && key !in orderModules) {
            orderModules.add(key)
        }
        // V-F1 : l'époque du module TOURNE (toute réponse en vol sur
        // l'ancienne génération sera rejouée).
        generations.merge(key, 1L, Long::plus)
        val outgoing = engines[key]
        if (doubleBufferForceDisabled ?: DOUBLE_BUFFER_DISABLED || outgoing == null) {
            // Repli documenté (propriété système) ou premier moteur du
            // module : comportement d'avant V-F1 — dispose immédiat et
            // synchrone (la requête suivante paie la reconstruction).
            engines.remove(key)?.dispose()
        } else {
            // V-F1 — double-tampon : l'ancien continue de SERVIR pendant
            // que le fil de reconstruction construit et réchauffe le neuf ;
            // le swap est atomique, l'ancien est retiré APRÈS.
            submitReconstruction(key, outgoing, generations[key] ?: 0L)
        }
        for (listener in listeners.toList()) {
            listener(key)
        }
    }

    /**
     * Soumet la reconstruction en tâche de fond (V-F1 — appelé SOUS verrou,
     * la génération capturée est celle du remplacement en cours).
     *
     * La tâche vérifie sa génération AVANT de construire et AVANT de
     * swapper : une sync plus récente (ou une libération) la dépasse sans
     * effet — le moteur construit pour rien est disposé, JAMAIS swappé.
     */
    private fun submitReconstruction(key: String, outgoing: JavaEngine, generated: Long) {
        reconstructionsEnCours.incrementAndGet()
        filReconstruction.execute {
            try {
                val context = lock.withLock { contexts[key] } ?: return@execute
                if (lock.withLock { generations[key] ?: 0L } != generated) return@execute
                val engine = try {
                    createEngine(context)
                } catch (_: Exception) {
                    return@execute // construction fautive : l'ancien continue de servir
                }
                try {
                    preheater(engine)
                } catch (_: Exception) {
                    // réchauffement fautif : le moteur reste utilisable
                    // (l'environnement se reconstruit paresseusement au
                    // premier usage) — on swap quand même : l'époque neuve
                    // est plus fraîche que l'ancien moteur.
                }
                var aRemove: JavaEngine? = null
                lock.withLock {
                    if (generations[key] == generated && engines[key] === outgoing) {
                        // SWAP ATOMIQUE : le neuf devient l'époque vivante.
                        engines[key] = engine
                        aRemove = outgoing
                    }
                }
                val removed = aRemove
                if (removed != null) {
                    // HORS verrou : le retrait pose le jeton d'époque annulé
                    // (coupure fine des calculs en vol) puis dispose — le
                    // moniteur du moteur attend les calculs non ponctués.
                    removed.remove()
                    for (listener in lock.withLock { listenersEpoch.toList() }) {
                        runCatching { listener(key) }
                    }
                } else {
                    // Reconstruction dépassée (sync plus récente ou
                    // libération) : le neuf construit pour rien est jeté.
                    engine.dispose()
                }
            } finally {
                reconstructionsEnCours.decrementAndGet()
            }
        }
    }

    /** Fait tourner TOUTES les époques (invalidation globale — V-F1). */
    private fun invalidateAllEpoques() {
        for (key in contexts.keys) {
            generations.merge(key, 1L, Long::plus)
        }
    }

    /** Construit un moteur depuis un contexte (niveau hérité du défaut si null). */
    private fun createEngine(context: ContextModule): JavaEngine = JavaEngine(
        roots = context.roots,
        jars = context.jars,
        jdkHome = jdkHome,
        compliance = context.levelRequest ?: complianceDefaut,
        levelRequest = context.levelRequest,
        indexNames = indexNames,
        // Lot 4 : la dérivation disque (lecture `build.gradle` de
        // `ModelAndroidDerived`) ne court qu'en REPLI — un module ALIMENTÉ
        // par le fournisseur d'espace de travail ne relit PAS Gradle : le
        // fournisseur a déjà répondu (facette complète ou « pas Android »).
        projectAndroid = context.projectAndroid
            ?: if (context.fedByWorkspace) null else deriveAndroid(context.roots),
    )

    /**
     * Dérivation disque du contrat Android (V-B — ADR 0020 option 1) :
     * jouée une fois PAR MOTEUR construit sans contrat sync, derrière le
     * drapeau de repli `jo.codeide.lsp.java.androidproject.derivation.disabled`
     * ; rend null pour un module non-Android (coût : quelques stats de
     * fichiers). Le référentiel de ressources, lui, ne scanne qu'au premier
     * usage des classes light (paresseux dans le moteur).
     */
    private fun deriveAndroid(roots: List<Path>): jo.codeide.lsp.java.androidproject.ContractAndroidEngine? {
        if (DERIVATION_ANDROID_DISABLED) return null
        if (roots.isEmpty()) return null
        return try {
            jo.codeide.lsp.java.androidproject.ModelAndroidDerived.derive(roots)
        } catch (_: Exception) {
            null // dérivation fautive : moteur sans contrat (jamais un crash)
        }
    }

    private companion object {
        /** Kill-switch de la dérivation disque (repli documenté ADR 0020). */
        private val DERIVATION_ANDROID_DISABLED: Boolean =
            System.getProperty("jo.codeide.lsp.java.androidproject.derivation.disabled") == "true"

        /**
         * Kill-switch du double-tampon (V-F1 — ADR 0029 phase 1, repli
         * documenté) : `jo.codeide.lsp.java.doubletampon.disabled` = vrai
         * rétablit le comportement d'avant V-F1 — dispose immédiat et
         * synchrone à chaque remplacement effectif (la requête suivante
         * paie la reconstruction froide). Le protocole d'époque
         * ([calculerFraiche]) reste actif dans les DEUX régimes.
         */
        private val DOUBLE_BUFFER_DISABLED: Boolean =
            System.getProperty("jo.codeide.lsp.java.doubletampon.disabled") == "true"

        /** Bornes de rejeu du calcul frais d'époque (V-F1 — « 0 réponse périmée »). */
        private const val BOUND_RELAUNCHES: Int = 3

        /** Bornes de rejeu après coupure fine (V-F1 — annulation fine). */
        private const val BOUND_CUTS: Int = 8
    }

    /** Normalise une clé de module (null/vide → défaut). */
    private fun normalize(module: String?): String = module ?: ""
}
