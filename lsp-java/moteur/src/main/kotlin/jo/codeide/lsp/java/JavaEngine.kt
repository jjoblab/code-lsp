package jo.codeide.lsp.java

import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.completion.ResponseCompletion
import jo.codeide.lsp.java.completion.ServiceCompletion
import jo.codeide.lsp.java.concurrency.TokenCancellation
import jo.codeide.lsp.java.concurrency.TokensCancellation
import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.formatting.FormatterSource
import jo.codeide.lsp.java.formatting.StyleFormatting
import jo.codeide.lsp.java.hierarchy.CallerIncoming
import jo.codeide.lsp.java.hierarchy.TargetMethodHierarchy
import jo.codeide.lsp.java.hierarchy.TargetOutgoing
import jo.codeide.lsp.java.hierarchy.TargetTypeHierarchy
import jo.codeide.lsp.java.hierarchy.ServiceHierarchies
import jo.codeide.lsp.java.inspections.EngineInspections
import jo.codeide.lsp.java.inlay.IndexInlay
import jo.codeide.lsp.java.inlay.ServiceInlay
import jo.codeide.lsp.java.imports.OrganizerImports
import jo.codeide.lsp.java.imports.ProposalImports
import jo.codeide.lsp.java.navigation.TargetNavigation
import jo.codeide.lsp.java.navigation.TargetSuper
import jo.codeide.lsp.java.navigation.ChainSelection
import jo.codeide.lsp.java.navigation.KeyUsages
import jo.codeide.lsp.java.navigation.KindHighlight
import jo.codeide.lsp.java.navigation.IndexWordsSources
import jo.codeide.lsp.java.navigation.ServiceDecompilation
import jo.codeide.lsp.java.navigation.ServiceNavigation
import jo.codeide.lsp.java.navigation.ServiceSelection
import jo.codeide.lsp.java.navigation.ServiceUsages
import jo.codeide.lsp.java.navigation.Highlight
import jo.codeide.lsp.java.navigation.Usage
import jo.codeide.lsp.java.rename.TargetRename
import jo.codeide.lsp.java.rename.ConflictRename
import jo.codeide.lsp.java.rename.EngineRename
import jo.codeide.lsp.java.rename.OccurrenceRename
import jo.codeide.lsp.java.internal.AideSignature
import jo.codeide.lsp.java.internal.CacheParse
import jo.codeide.lsp.java.internal.DiagnoseFast
import jo.codeide.lsp.java.internal.ItemCompletion
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.internal.PontEcj
import jo.codeide.lsp.java.internal.ModeSnapshot
import jo.codeide.lsp.java.internal.UnitResolved
import jo.codeide.lsp.java.internal.UnitsSource
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.RangeBody
import jo.codeide.lsp.java.tools.ScannerBody
import jo.codeide.lsp.java.tools.SourceFocus
import jo.codeide.lsp.java.folding.Pli
import jo.codeide.lsp.java.folding.ServiceFolding
import jo.codeide.lsp.java.signature.AideSignatures
import jo.codeide.lsp.java.hover.ServiceHoverRiche
import jo.codeide.lsp.java.hover.HoverRiche
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import jo.codeide.lsp.java.memory.LevelsPressureMemory
import jo.codeide.lsp.java.memory.ReportPressureMemory

/**
 * Moteur Java par module (étage N1) — nom NEUTRE : cette classe ne dérive
 * d'aucune classe ecj/JDT, elle ORCHESTRE le pont ecj, les caches et le
 * routage de classpath (convention de nommage du dépôt, AGENTS.md).
 *
 * Un moteur = SES verrous de périmètre, SES caches, SON environnement de
 * noms — l'isolation lot E du cahier (fiche 034) : un module bloqué
 * n'arrête jamais l'autre. **Vagues de concurrence (V-F2 — ADR 0029
 * phase 2, exécution de l'ADR 0010 schéma B)** : le moniteur d'instance
 * historique est remplacé par des verrous nommés par PÉRIMÈTRE, avec un
 * ordre global documenté (jamais d'inversion) :
 *
 *  1. **orchestration** (l'instance d'[EnvironnementCompilation]) ;
 *  2. **compilation** ([verrouCompilation] — le périmètre MODULE : tout ce
 *     qui touche le pont ecj, l'environnement de noms ou un arbre résolu) ;
 *  3. **services** ([verrouServices] — les inits paresseuses, courtes) ;
 *  4. **feuilles** (index de mots, annuaire de classpath, caches de parse
 *     et de présence — verrous internes, jamais imbriqués vers le haut).
 *
 * La cohérence sous concurrence (fiche 012 — MAIN_OK rend toujours 0
 * erreur, MAIN_ERR toujours au moins une, quel que soit l'entrelacement)
 * reste garantie par construction : tout ce qui RESOUT passe par
 * [verrouCompilation] ; les chemins qui n'y touchent pas (mémo de
 * diagnose, compteurs, sondes paresseuses, balayage lexical d'usages)
 * s'exécutent SANS lui — c'est le gain « lectures parallèles de fichiers
 * distincts » : un hit de mémo ne se met jamais derrière une résolution
 * en vol d'un autre fichier, et un balayage d'usages ne tient pas le
 * périmètre compilation pendant ses lectures disque.
 *
 * Sur le plan des régimes : `isLikelyUsable()` distingue le régime plein
 * (plateforme résoluble — jrt OU jar du classpath porteur, v1.1.4) du
 * régime instantané (fiche 028 : NI jrt NI jar porteur) — dans le repli,
 * `diagnose` sert la SYNTAXE seule (jamais de « cannot be resolved »
 * fabriqué) et `complete` sert le fichier courant.
 *
 * @param racines racines sources du module (FQCN par plus long préfixe).
 * @param jars jars du classpath du module — un jar portant `java.lang.Object`
 *   (ex. `android.jar` sur ART) vaut plateforme (régime plein, v1.1.4).
 * @param jdkHome home JDK explicite (null = runtime ; sans `lib/modules`
 *   ni fournisseur jrt instanciable = pas de jrt — le régime reste plein
 *   si un jar du classpath porte la plateforme).
 * @param compliance niveau Java EFFECTIF du moteur (défaut de l'environnement
 *   ou niveau posé par module).
 * @param niveauDemande niveau posé explicitement pour le module (null =
 *   hérité du défaut — observable par [complianceModule]).
 * @param indexNoms index de noms partagé (peut être null — moteur sans index).
 */
public class JavaEngine(
    private val roots: List<Path>,
    private val jars: List<Path>,
    private val jdkHome: Path?,
    private val compliance: String,
    private val levelRequest: String?,
    private val indexNames: IndexNames?,
    private val projectAndroid: jo.codeide.lsp.java.androidproject.ContractAndroidEngine? = null,
    private val counterUsage: jo.codeide.lsp.java.completion.CounterUsage? = null,
) {

    /**
     * Constructeur de commodité (moteur autonome, niveau hérité du défaut).
     *
     * @param chaineCompletion chaîne de classement de complétion de
     *   remplacement (BANC de qualité ADR 0016 — la baseline « naïve » ;
     *   null = chaîne standard D8).
     */
    public constructor(
        roots: List<Path> = emptyList(),
        jars: List<Path> = emptyList(),
        jdkHome: Path? = null,
        compliance: String = "17",
        chainCompletion: jo.codeide.lsp.java.completion.ChainRanking? = null,
    ) : this(roots, jars, jdkHome, compliance, null, null, null) {
        this.chainCompletion = chainCompletion
    }

    /** Chaîne de classement de complétion de remplacement (banc ADR 0016). */
    private var chainCompletion: jo.codeide.lsp.java.completion.ChainRanking? = null

    /**
     * Référentiel de RESSOURCES du module (V-B — partagé depuis V-C3 par la
     * complétion des littéraux `R.*`, ADR 0026 (f)) : UNE instance pour la
     * fabrique light ET la complétion (un seul scan des XML).
     */
    private val repositoryResources: jo.codeide.lsp.java.androidproject.RepositoryResources? by lazy {
        val contract = projectAndroid ?: return@lazy null
        if (!contract.active) return@lazy null
        // Lot 4 : les R.txt des AAR explosés du fournisseur rejoignent le
        // scan (R transitifs des bibliothèques) ; vide au régime historique.
        jo.codeide.lsp.java.androidproject.RepositoryResources(
            contract.directoriesRes,
            contract.filesRTxt,
        )
    }

    /**
     * Environnement de noms (paresseux — le premier usage paie jrt/jars).
     * VOLATILE (V-F2) : la sonde de régime [regimePlein] la lit SANS verrou
     * à chaud ; l'écriture (init sous [verrouCompilation], remise à null
     * par [dispose]) publie une référence pleinement construite.
     */
    @Volatile
    private var environment: EnvironmentNames? = null

    /**
     * Classes light Android du module (V-B — ADR 0021), paresseuses :
     * la fabrique ne vit que si le contrat est ACTIF (namespace + res/)
     * et si le drapeau de repli n'est pas posé
     * (`jo.codeide.lsp.java.androidproject.classelegere.disabled=true`).
     */
    private val fabriqueLegere: jo.codeide.lsp.java.androidproject.ClassesLegereAndroid? by lazy {
        if (CLASSES_LEGERES_DESACTIVEES) return@lazy null
        val contract = projectAndroid ?: return@lazy null
        if (!contract.active) return@lazy null
        // Sonde de résolvabilité pour les supers des Binding (ViewBinding /
        // ViewDataBinding : présents quand les artefacts runtime le sont).
        val probe: (String) -> Boolean = { fqcn ->
            runCatching { environmentNames().findFqcn(fqcn) != null }.getOrDefault(false)
        }
        jo.codeide.lsp.java.androidproject.ClassesLegereAndroid(
            contract,
            repositoryResources ?: jo.codeide.lsp.java.androidproject.RepositoryResources(
                contract.directoriesRes,
                contract.filesRTxt,
            ),
            probe,
        )
    }

    /** Pont ecj (paresseux, lié à l'environnement). */
    private var pont: PontEcj? = null

    /**
     * Jeton d'ÉPOQUE du moteur (vague V-F1 — ADR 0029 phase 1) : reste
     * [JetonAnnulation.NEVER] pendant toute la vie utile du moteur ; il
     * est posé PUIS ANNULÉ au moment du retrait (swap de double-tampon —
     * voir [retirer]). Les points de contrôle d'annulation fine (collecte
     * de complétion, balayage d'usages) le consultent : `isCancelled()`
     * vrai ⇒ le calcul en cours ne sera pas livré, il est coupé et REJOUÉ
     * sur l'époque courante par le protocole d'époque de l'environnement
     * de compilation. Aucun thread n'est jamais ATTACHÉ à ce jeton : la
     * coupure est purement coopérative (fiche 046, généralisée).
     */
    @Volatile
    private var tokenEpoch: TokenCancellation = TokenCancellation.NEVER

    /**
     * Sonde de retrait (V-F1) : vrai dès que ce moteur a été retiré du
     * service par un swap de double-tampon — les appelants du protocole
     * d'époque y détectent la péremption ; les moteurs utilisés directement
     * (tests, hôte in-process) ne sont JAMAIS retirés.
     */
    internal fun isRemoved(): Boolean = tokenEpoch.isCancelled()

    /**
     * RETIRE ce moteur du service (vague V-F1 — appelé par l'environnement
     * de compilation APRÈS le swap, quand le moteur neuf est déjà vivant) :
     * pose un jeton d'époque ANNULÉ (les points de contrôle coupent les
     * calculs en cours — le résultat ne serait de toute façon pas livré),
     * puis libère les ressources ([dispose] attend naturellement la fin
     * des calculs en vol : il prend le MÊME moniteur qu'eux). Le moteur
     * reste TECHNIQUEMENT utilisable (reconstruction paresseuse — contrat
     * de [dispose]), mais tout résultat calculé après le retrait est
     * périmé par construction : seul le rejeu sur l'époque courante livre.
     */
    internal fun remove() {
        val token = TokensCancellation.manual()
        tokenEpoch = token
        token.cancel()
        dispose()
    }

    /** Cache de parse LRU (fiche 025). */
    private val cacheParse = CacheParse()

    /**
     * Verrou du périmètre COMPILATION (V-F2 — ADR 0029 phase 2, ADR 0010
     * schéma B) : protège le pont ecj, l'environnement de noms, leurs
     * inits paresseuses ([environnementNoms]/[pontEcj] — à n'appeler QUE
     * en le détenant) et TOUTE résolution ou lecture d'arbre résolu du
     * module. Il remplace le moniteur d'instance historique : il n'est
     * plus publiquement saisissable, il porte un nom, et les chemins qui
     * n'en ont pas besoin (mémo, compteurs, balayages) ne le prennent
     * pas. Réentrant : les lambdas des services ([resolveUnit],
     * [diagnose]) y retournent librement.
     *
     * ORDRE GLOBAL (documenté, jamais inversé) : orchestration →
     * compilation (ce verrou) → services → feuilles. [dispose] et
     * [retirer] le prennent : la drainage des calculs en vol est
     * préservée (un retrait attend la fin des résolutions non ponctuées).
     */
    private val lockCompilation = ReentrantLock()

    /**
     * Verrou du périmètre SERVICES (V-F2) : les initialisations
     * paresseuses des services (complétion, navigation, usages,
     * renommage…), courtes et sans travail ecj — il permet aux entrées
     * NON verrouillées (p. ex. [references], qui balaye hors verrou)
     * d'initialiser leur service sans course. Feuille relative au
     * périmètre compilation : jamais l'inverse.
     */
    private val lockServices = ReentrantLock()

    /** Service de complétion & classement (étage N2), paresseux. */
    private var serviceCompletion: ServiceCompletion? = null

    /** Service de hiérarchies (étage N7), paresseux — projet multi-fichiers. */
    private var serviceHierarchies: ServiceHierarchies? = null

    /** Index de mots des sources (étage N4 — QueryExecutor), paresseux. */
    private var indexWordsSources: IndexWordsSources? = null

    /** Routeur de navigation (étage N4), paresseux. */
    private var serviceNavigation: ServiceNavigation? = null

    /** Service de décompilation (étage N4), paresseux. */
    private var serviceDecompilation: ServiceDecompilation? = null

    /** Service de sélection & formatage à la frappe (étage N4), paresseux. */
    private var serviceSelection: ServiceSelection? = null

    /** Exécuteur de requêtes d'usages (étage N4 — QueryExecutor), paresseux. */
    private var serviceUsages: ServiceUsages? = null

    /** Moteur de renommage par phases (étage N5 — ADR 0014), paresseux. */
    private var engineRename: EngineRename? = null

    /** Service de code actions v2 (étage N6 — ADR 0013), paresseux. */
    private var serviceActionsCode: jo.codeide.lsp.java.codeactions.ServiceActionsCode? = null

    /**
     * États rapides par chemin (fiche 014/015) — périmètre DOCUMENT :
     * carte concurrente (V-F2), les instantanés [DiagnoseRapide.Etat] sont
     * IMMUABLES, un hit de mémo se lit donc sans le verrou de compilation.
     */
    private val statesFast = ConcurrentHashMap<String, DiagnoseFast.State>()

    /** Compteur des diagnostiques COMPLETS (surface observable, fiche 014). */
    private val counterFullDiagnose = AtomicInteger(0)

    /** Compteur des diagnostiques RAPIDES et mémos (fiche 014). */
    private val counterFastDiagnose = AtomicInteger(0)

    /** Compteur des services de résolution par arbre FOCALISÉ (fiche 015). */
    private val counterFastResolve = AtomicInteger(0)

    /** Compteur des services par l'arbre RÉEL du cache de parse (fiche 015). */
    private val counterCachedResolve = AtomicInteger(0)

    /** Compteur des passes PRIORITAIRES (V-F4 — sonde observable). */
    private val counterPriority = AtomicInteger(0)

    public companion object {
        /**
         * Kill-switch du diagnose rapide (contrat de présence verrouillé par
         * la fiche 014) : champ statique final, valeur lisible. La
         * désactivation FONCTIONNELLE passe par la propriété système
         * `jo.codeide.lsp.java.fastdiagnose.disabled` (lue à l'initialisation
         * de la classe — non testable dans la même JVM).
         */
        public const val FAST_DIAGNOSE_DISABLED: Boolean = false

        /** État de la propriété système au chargement de la classe. */
        private val DISABLED_PER_PROPERTY: Boolean =
            System.getProperty("jo.codeide.lsp.java.fastdiagnose.disabled") == "true"

        /**
         * Kill-switch des classes light Android (V-B — ADR 0021, repli
         * documenté) : `jo.codeide.lsp.java.androidproject.classelegere.disabled`
         * = vrai coupe R/BuildConfig/Binding synthétiques — retour au
         * comportement d'avant V-B (erreurs « cannot be resolved » avant
         * build, déclassement fiche 051) sans toucher au code.
         */
        private val CLASSES_LEGERES_DESACTIVEES: Boolean =
            System.getProperty("jo.codeide.lsp.java.androidproject.classelegere.disabled") == "true"

        /**
         * Kill-switch de l'interop Kotlin (V-B3 — ADR 0022, repli
         * documenté) : `jo.codeide.lsp.java.interoperabilite.kotlin.disabled`
         * = vrai coupe l'exposition des déclarations `.kt` publiques.
         */
        private val INTEROPERABILITY_KOTLIN_DISABLED: Boolean =
            System.getProperty("jo.codeide.lsp.java.interoperabilite.kotlin.disabled") == "true"

        /**
         * Kill-switch du shim onTrimMemory (V-F3 — ADR 0029 phase 3 /
         * ADR 0011 point 5, repli documenté) :
         * `jo.codeide.lsp.java.memory.ontrim.disabled=true` rend
         * [pressionMemoire] INOPÉRANTE (rapport « rien libéré » — les
         * caches ne réagissent plus au signal, comportement d'avant V-F3).
         * Les budgets d'octets ont leur PROPRE kill-switch
         * (`jo.codeide.lsp.java.memory.budgets.disabled` — voir
         * [jo.codeide.lsp.java.internal.CacheParse] et
         * [jo.codeide.lsp.java.classpath.CacheLocalisation]).
         */
        private val ONTRIM_DISABLED: Boolean =
            System.getProperty("jo.codeide.lsp.java.memory.ontrim.disabled") == "true"

        /**
         * Le seuil de la PLAGE PRIORITAIRE (V-F4 — ADR 0029 phase 4) : la
         * double publication (visible d'abord, complète ensuite) ne paie
         * que sur les fichiers où la passe complète est PERCEVABLE — en
         * dessous, une seule publication (le comportement d'avant V-F4).
         * Constante documentée, ajustable : ~500 lignes.
         */
        public const val THRESHOLD_PRIORITY: Int = 16_000
    }

    // ------------------------------------------------------------------ //
    // Régimes et sondes
    // ------------------------------------------------------------------ //

    /**
     * Sonde de disponibilité de la plateforme (régime plein, v1.1.4) :
     * vrai dès que `java.lang.Object` est résoluble — par l'image jrt
     * (runtime ou externe) OU par un jar du classpath porteur (sur ART,
     * le `android.jar` du modèle : le fournisseur jrt du JDK externe y est
     * ininstanciable, cf. AccesJrt v1.1.2). Faux seulement en régime
     * instantané (NI jrt NI jar porteur, fiche 028).
     *
     * @return vrai ssi la plateforme est résoluble (régime plein).
     */
    public fun isLikelyUsable(): Boolean = modePlein()

    /**
     * PRÉ-CHAUFFE DU CLASSPATH (V-A3 — retours appareil du 01/11/2026) :
     * paie les coûts FROIDS du chemin de complétion AVANT la première
     * frappe — la plateforme (sonde jrt/jars), l'ANNUAIRE (phases 1-2 :
     * sources + synthétiques + TABLES CENTRALES des jars — sur l'appareil
     * le android.jar seul porte ~40 000 entrées — et phase 3 : l'index par
     * nom) et UNE résolution ecj de sonde (le LookupEnvironment chaud).
     *
     * Pourquoi : sur l'appareil, ces coûts étaient payés PAR LA PREMIÈRE
     * COMPLÉTION (l'annuaire restait paresseux « premier usage complétion »)
     * sous [verrouCompilation] — la diagnose et les requêtes voisines
     * s'empilaient derrière, la borne client de 5 s explosait : la fenêtre
     * de figage des logs codeide-logs-2026-11-01. Joué par le
     * réchauffeur du double-tampon (fil de reconstruction — l'ancien
     * moteur sert pendant la chauffe) et à la première pose d'un moteur.
     *
     * Tolérante : toute défaillance est avalée (la chauffe est une
     * OPTIMISATION, jamais une condition — les chemins paresseux restent
     * la source de vérité).
     */
    public fun prewarmClasspath() {
        runCatching {
            lockCompilation.withLock {
                // 1. La plateforme (ouvre l'environnement de noms).
                isLikelyUsableInternal()
                // 2. L'annuaire : phases 1-2 (scan des tables centrales)
                //    puis phase 3 (index par nom) — les DEUX surfaces que
                //    la complétion touche à froid.
                val registry = environmentNames().registry
                registry.typesDirects("java.lang")
                registry.typesPerPrefix("j", 1)
                // 3. Une sonde ecj chaude (LookupEnvironment vivant) — le
                //    même format que la sonde de binding de la complétion.
                pontEcj().resolve(
                    unit("/__prechauffe__.java", "class __Prechauffe__ { void m() { java.lang.String x = null; } }"),
                    generateCode = false,
                )
            }
        }
    }

    /** Niveau Java EFFECTIF du moteur (hérité ou posé par module). */
    public fun complianceDemandee(): String = compliance

    /** Niveau posé explicitement pour le module (null = hérité du défaut). */
    public fun complianceModule(): String? = levelRequest

    /**
     * Le contrat Android du module (V-B — ADR 0020) : celui posé à la
     * construction (sync hôte OU dérivation disque) — null pour un moteur
     * sans projet Android.
     *
     * @return le contrat, ou null.
     */
    public fun contractAndroid(): jo.codeide.lsp.java.androidproject.ContractAndroidEngine? = projectAndroid

    /**
     * Vrai ssi les classes light Android sont VIVANTES sur ce moteur (le
     * contrat est actif et le drapeau de repli n'est pas posé) — R/BuildConfig
     * (et Binding à partir de V-B3) résolvent SANS build.
     */
    public fun aClassesLegereAndroid(): Boolean = fabriqueLegere != null

    /**
     * Déclarations Kotlin publiques du module (V-B3 — ADR 0022),
     * paresseuses : coquilles des types de premier niveau + facades `*Kt`
     * (fonctions/propriétés top-level à signature CERTAINE) ; le scan
     * lexical ne démarre qu'au premier usage (un projet sans `.kt` ne
     * paie que le balayage des noms de fichiers).
     */
    private val declarationsKotlin: jo.codeide.lsp.java.androidproject.DeclarationsKotlin? by lazy {
        if (INTEROPERABILITY_KOTLIN_DISABLED) return@lazy null
        if (roots.isEmpty()) return@lazy null
        jo.codeide.lsp.java.androidproject.DeclarationsKotlin(roots)
    }

    /**
     * La fabrique des classes light du module (V-B — ADR 0021) : référentiel
     * de ressources + octets synthétiques ; la sonde permet à l'hôte et aux
     * tests d'observer la fabrique VIVANTE du moteur (navigation ressource,
     * cibles XML). `null` si le contrat est inactif ou le repli posé.
     */
    public fun classesLegereAndroid(): jo.codeide.lsp.java.androidproject.ClassesLegereAndroid? = fabriqueLegere

    /**
     * Les déclarations Kotlin exposées (V-B3 — ADR 0022), ou null si le
     * repli est posé — sonde d'observation pour l'hôte et les tests.
     */
    public fun declarationsKotlin(): jo.codeide.lsp.java.androidproject.DeclarationsKotlin? = declarationsKotlin

    /**
     * La GÉNÉRATION du référentiel de ressources (V-B — sonde de fraîcheur) :
     * croît à chaque MAJ ciblée d'un XML (didChange) — les tests et l'hôte
     * y vérifient qu'un rafraîchissement a bien eu lieu.
     */
    public fun generatedResources(): Long = fabriqueLegere?.generated() ?: 0L

    /**
     * MAJ CIBLÉE d'une ressource XML (V-B — ADR 0020 : « MAJ incrémentale sur
     * didChange XML ») : le référentiel re-scanne LE fichier, les octets light
     * sont invalidés, et le MÉMO de diagnose est vidé (un layout édité change
     * les champs de R : les diagnostics d'un document Java ouvert ne doivent
     * plus être servis depuis le cache — P8 étendu aux ressources).
     *
     * Coût : re-scan d'UN fichier (cible ADR : < 5 ms), jamais un rescan
     * complet des `res/`.
     *
     * @param cheminXml le chemin du fichier XML de ressource modifié.
     */
    public fun refreshFileXml(pathXml: Path) {
        lockCompilation.withLock {
            fabriqueLegere?.refreshFileXml(pathXml)
            statesFast.clear()
        }
    }

    /**
     * Index des types du moteur (sonde fiche 039 : `find(fqcn)`,
     * `hasBinarySource()`).
     */
    public fun typeIndex(): IndexTypesEngine = IndexTypesEngine()

    /**
     * Calcule le FQCN d'un fichier source par PLUS LONG préfixe de paquet
     * (fiche 010 : l'ordre des racines ne doit jamais être signifiant — le
     * bug historique matchait la racine projet d'abord et segmentait le
     * FQCN par les slashes).
     *
     * @param fichier le fichier `.java` dans une racine du module.
     * @return le FQCN en points, ou null si aucune racine ne contient le fichier.
     */
    public fun fqcnFor(file: Path): String? {
        val root = roots
            .filter { file.startsWith(it.normalize()) }
            .maxByOrNull { it.toString().length } ?: return null
        val relative = root.normalize().relativize(file.normalize())
        if (relative.nameCount == 0) return null
        val segments = (0 until relative.nameCount).map { relative.getName(it).toString() }
        val nameFile = segments.last()
        if (!nameFile.endsWith(".java")) return null
        return (segments.dropLast(1) + nameFile.removeSuffix(".java")).joinToString(".")
    }

    // ------------------------------------------------------------------ //
    // Diagnostics
    // ------------------------------------------------------------------ //

    /**
     * Diagnostique une source du module.
     *
     * Pipeline : mémo (source identique ET dépendances disque inchangées —
     * fraîcheur inter-fichiers P8, ADR 0025) → preuve de confinement
     * (diagnose RAPIDE, fiche 014) → diagnose complet. En régime instantané,
     * rend les diagnostics de SYNTAXE seuls (garanties ①/② de la fiche 028).
     *
     * **Fraîcheur du mémo (écart G-003/H4, corrigé vague V-A)** : le mémo
     * enregistre les fichiers SOURCES du module lus sur disque pendant la
     * passe (empreinte STAT mtime+taille chacun) ; si l'API d'un fichier voisin
     * change sur disque, le mémo n'est PLUS servi et un diagnose complet
     * re-résout contre l'état frais — les diagnostics d'un document ouvert ne
     * restent jamais périmés au-delà de la demande suivante (la REPUBLICATION
     * sans demande reste du ressort de l'hôte, qui re-sollicite le moteur).
     *
     * @param chemin chemin logique du document (`/demo/Main.java`).
     * @param source le texte Java complet.
     * @return la liste de diagnostics (triée par offset croissant) ; JAMAIS nulle.
     */
    public fun diagnose(path: String, source: String): List<Diagnostic> {
        // Périmètre DOCUMENT (V-F2) : le MÉMO se lit SANS le verrou de
        // compilation — un hit (frappe identique, dépendances disque
        // inchangées) ne se met JAMAIS derrière une résolution en vol
        // d'un autre fichier du module. Les instantanés d'état sont
        // immuables : la lecture est une photographie cohérente.
        val memo = statesFast[path]
        if (memo?.source == source && memo.dependenciesInchangees()) {
            counterFastDiagnose.incrementAndGet()
            return memo.diagnostics
        }
        return lockCompilation.withLock {
            // Double contrôle : une diagnose concurrente a pu remplir le
            // mémo entre la lecture sans verrou et la prise du verrou.
            val state = statesFast[path]
            if (state?.source == source && state.dependenciesInchangees()) {
                counterFastDiagnose.incrementAndGet()
                return@withLock state.diagnostics
            }
            if (!isLikelyUsableInternal()) {
                counterFullDiagnose.incrementAndGet()
                val diagnostics = ModeSnapshot.diagnosticsSyntax(pontEcj(), unit(path, source))
                statesFast[path] = DiagnoseFast.State(source, diagnostics, emptyList(), null, null)
                return@withLock diagnostics
            }
            // Diagnose rapide : frappe confinée dans un seul corps (fiche 014).
            // Kill-switch : la propriété système coupe aussi le fast-path.
            val host = if (FAST_DIAGNOSE_DISABLED || DISABLED_PER_PROPERTY) {
                null
            } else {
                DiagnoseFast.preuveOfConfinement(state, source)
            }
            if (host != null) {
                counterFastDiagnose.incrementAndGet()
                return@withLock diagnoseFast(path, source, state!!, host)
            }
            // Diagnose complet.
            counterFullDiagnose.incrementAndGet()
            diagnoseComplet(path, source)
        }
    }

    /**
     * Diagnostics de SYNTAXE seuls, dans tout régime (fiche 028 : le repli
     * est natif, pas une exception) : parse sans résolution, tri par offset.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @return les diagnostics de syntaxe (jamais nuls).
     */
    public fun diagnoseSyntax(path: String, source: String): List<Diagnostic> = lockCompilation.withLock {
        ModeSnapshot.diagnosticsSyntax(pontEcj(), unit(path, source))
    }

    /**
     * Sonde de la PLAGE PRIORITAIRE (V-F4 — ADR 0029 phase 4) : le
     * publicateur y détecte — SANS COMPILER — qu'un [diagnose] de cette
     * source paierait la passe COMPLÈTE (mémo manquant ET confinement
     * non prouvable) : c'est le seul cas où la double publication
     * « visible d'abord » apporte quelque chose (ouverture de grand
     * fichier, édition structurelle).
     *
     * Le calcul est PUREMENT LEXICAL (lecture du mémo + preuve de
     * confinement — jamais d'arbre, jamais de verrou : la sonde ne se
     * met pas derrière une résolution en vol).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @return vrai ssi la passe complète serait la réponse (priorité utile).
     */
    public fun serviraitPasseComplete(path: String, source: String): Boolean {
        val memo = statesFast[path]
        if (memo?.source == source && memo.dependenciesInchangees()) return false // mémo : rien à prioriser
        val host = if (FAST_DIAGNOSE_DISABLED || DISABLED_PER_PROPERTY) {
            null
        } else {
            DiagnoseFast.preuveOfConfinement(memo, source)
        }
        // Confinement prouvable (et régime plein) → la passe RAPIDE sert :
        // la priorité ne s'applique pas.
        return host == null || !modePlein()
    }

    /**
     * La passe PRIORITAIRE (V-F4 — ADR 0029 phase 4 : « plage prioritaire,
     * zone visible d'abord », transposition honnête du §A1 de la
     * référence) : la source est MASQUÉE hors du corps VISIBLE (même
     * mécanique isomorphe que le diagnose rapide, fiche 014) et la passe
     * ne publie que ce qui est calculable au fragile : le corps visible +
     * TOUT le hors-corps (signatures, imports, types — INTACTS dans la
     * source masquée).
     *
     * **Partialité ASSUMÉE et annoncée** : les diagnostics des corps
     * HORS zone visible sont absents de cette passe (ils le resteront
     * jusqu'à la passe complète qui SUIT — la publication complète fait
     * foi ; le client rend la dernière reçue). C'est le comportement
     * « analyzing… » de la référence : l'utilisateur voit d'abord les
     * erreurs de SA zone.
     *
     * **Pureté d'état** : cette passe N'ÉCRIT RIEN — ni mémo
     * ([etatsRapides]), ni cache de parse : un diagnostic partiel ne doit
     * JAMAIS devenir la source de portage d'une passe rapide suivante
     * (sinon l'omission deviendrait permanente). Elle ne fait que LIRE
     * l'état courant.
     *
     * Refus honnêtes (null → le publicateur sert la passe complète
     * directement, aucune double publication) : fichier sous le seuil
     * [SEUIL_PRIORITAIRE] ; accolades déséquilibrées ; offset visible hors
     * de tout corps (la zone montre la structure — la passe complète EST
     * la bonne réponse) ; moins de deux corps (le masquage ne change
     * rien) ; régime non plein (la passe de syntaxe est déjà rapide).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offsetVisible un offset de la ZONE VISIBLE (le corps le
     *   contenant devient l'hôte intact).
     * @return les diagnostics de la passe prioritaire (PARTIELLE), ou
     *   null si la priorité ne s'applique pas.
     */
    public fun diagnosePriority(path: String, source: String, offsetVisible: Int): List<Diagnostic>? =
        lockCompilation.withLock {
            if (source.length < THRESHOLD_PRIORITY) return@withLock null
            if (!isLikelyUsableInternal()) return@withLock null
            val body = ScannerBody.bodyOfMethods(source) ?: return@withLock null
            if (body.size < 2) return@withLock null
            val host = body.firstOrNull { range ->
                range.startInside <= offsetVisible && offsetVisible < range.endInside
            } ?: return@withLock null
            val masquee = DiagnoseFast.sourceMasquee(source, body, host)
            val environment = environmentNames()
            val track = environment.openTrack()
            val response = try {
                pontEcj().resolve(unit(path, masquee), generateCode = true, fast = true)
            } finally {
                environment.closeTrack()
            }
            counterPriority.incrementAndGet()
            var fresh = response.problemes().map { ModeSnapshot.convert(it) }
                .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
            fresh = enrichHierarchy(fresh, response.tree)
            // Inspections sur l'arbre masqué : squelette et corps hôte
            // intacts — mêmes garanties que la passe rapide (P1).
            val inspections = EngineInspections.inspecter(response.tree, masquee, path, fresh, minSdk = projectAndroid?.minSdk, racines = roots.map { it.toString() })
            if (inspections.isNotEmpty()) {
                fresh = (fresh + inspections).sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
            }
            fresh
        }

    /** Diagnose complet : résolution, enrichissement de hiérarchie, caches. */
    private fun diagnoseComplet(path: String, source: String): List<Diagnostic> {
        // Table ANALYTIQUE (étage N8, fiche 056) : les corps ENTIERS sont
        // analysés — l'import inutilisé est un vrai signal publié au
        // client (tag Unnecessary côté protocole) ; le diagnose RAPIDE
        // (corps masqués) garde la table stricte (fiche 014).
        val environment = environmentNames()
        val track = environment.openTrack()
        val response = try {
            pontEcj().resolve(unit(path, source), generateCode = true, analytics = true)
        } finally {
            environment.closeTrack()
        }
        var diagnostics = response.problemes().map { ModeSnapshot.convert(it) }
            .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
        diagnostics = enrichHierarchy(diagnostics, response.tree)
        // V-C1 (ADR 0023) : la passe d'INSPECTIONS suit la diagnose ecj du
        // fichier (même passe de fond, ADR 0025) — Warning/Info seulement,
        // provenance « inspection », jamais une erreur (règle ADR 0013).
        val inspections = EngineInspections.inspecter(response.tree, source, path, diagnostics, minSdk = projectAndroid?.minSdk, racines = roots.map { it.toString() })
        val all = if (inspections.isEmpty()) diagnostics else {
            (diagnostics + inspections).sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
        }
        val unitResolved = UnitResolved(response.tree, path, source, generateCode = true)
        cacheParse.ranger(path, source, unitResolved, generateCode = true, focused = null)
        val body = ScannerBody.bodyOfMethods(source) ?: emptyList()
        statesFast[path] = DiagnoseFast.State(
            source,
            all,
            body,
            treeFocalise = null,
            bodyHost = null,
            dependencies = fingerprints(track),
            analyticsOutsideBody = analyticsOutsideBody(all, body),
        )
        return all
    }

    /**
     * Diagnose rapide : source masquée + portage des corps masqués (fiche 014)
     * + portage des signaux ANALYTIQUES hors corps (retours appareil du
     * 30/10/2026 : l'import inutilisé et le membre privé inutilisé restent
     * affichés PENDANT la frappe — la passe rapide ne peut pas les recalculer
     * honnêtement, le signal du dernier diagnose complet est PORTÉ).
     *
     * **Re-validation du portage hors-corps (vague V-A, ADR 0025 — P1)** :
     * les signaux portés sont GABARITÉS par les règles du témoin neuf
     * (mesurées ecj 3.40 : import inutilisé exige une unité sans AUCUNE
     * erreur ; membre privé inutilisé exige une unité sans erreur de
     * SYNTAXE) — l'état d'erreur pris en compte couvre le frais (corps hôte
     * + hors-corps) ET les corps masqués portés, soit l'unité entière.
     */
    private fun diagnoseFast(path: String, source: String, state: DiagnoseFast.State, host: RangeBody): List<Diagnostic> {
        val body = ScannerBody.bodyOfMethods(source) ?: emptyList()
        val masquee = DiagnoseFast.sourceMasquee(source, body, host)
        val environment = environmentNames()
        val track = environment.openTrack()
        // Table RAPIDE (locale inutilisée allumée — corps hôte intact) :
        // les usages d'une locale vivent dans SA méthode, aucun fallacieux.
        val response = try {
            pontEcj().resolve(unit(path, masquee), generateCode = true, fast = true)
        } finally {
            environment.closeTrack()
        }
        var fresh = response.problemes().map { ModeSnapshot.convert(it) }
            .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
        fresh = enrichHierarchy(fresh, response.tree)
        // V-C1 (ADR 0023) : inspections sur l'arbre MASQUÉ — le squelette
        // (déclarations, hors-corps) et le corps HÔTE sont intacts, les
        // signaux des corps MASQUÉS sont PORTÉS par [DiagnoseRapide.portables]
        // (isomorphie des offsets) : aucune divergence rapide/complet (P1).
        val inspections = EngineInspections.inspecter(response.tree, masquee, path, fresh, minSdk = projectAndroid?.minSdk, racines = roots.map { it.toString() })
        if (inspections.isNotEmpty()) {
            fresh = (fresh + inspections).sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
        }
        val indexHost = body.indexOf(host)
        val portables = DiagnoseFast.portables(state.diagnostics, state.body, body, indexHost)
        // État d'erreur de l'unité ENTIÈRE (frais = hôte + hors-corps,
        // portables = corps masqués) — l'entrée du gabarit du témoin.
        val errorsUnit = (fresh + portables).filter { it.severity == Severity.ERROR }
        val porting = DiagnoseFast.portablesOutsideBody(
            state.analyticsOutsideBody,
            state.body,
            body,
            indexHost,
            aAError = errorsUnit.isNotEmpty(),
            aAErrorSyntax = errorsUnit.any(DiagnoseFast::isErrorSyntax),
        )
        val result = (fresh + portables + porting.published)
            .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
        // L'arbre focalisé sert les features DANS le corps hôte (fiche 015) ;
        // le cache de parse n'est PAS rempli par un diagnose rapide.
        statesFast[path] = DiagnoseFast.State(
            source,
            result,
            body,
            treeFocalise = UnitResolved(response.tree, path, masquee, generateCode = true),
            bodyHost = host,
            dependencies = fingerprints(track),
            analyticsOutsideBody = porting.gates,
        )
        return result
    }

    /**
     * Enrichissement du diagnostic « La hiérarchie du type X est
     * incohérente » (fiche 019) : quand l'ancêtre manquant est le super
     * d'un supertype BINAIRE (classe d'un jar dont la propre superclasse a
     * été retirée), le message est replié en
     * `… — absent du classpath : <FQN> (requis par <exigeant>)`.
     *
     * Garde anti-fuite (fiche 019) : une hiérarchie saine ne produit AUCUN
     * message contenant « classpath » ; le chemin « supertype source
     * inconnu » reste best-effort (erreur ecj publiée, enrichissement absent).
     */
    private fun enrichHierarchy(diagnostics: List<Diagnostic>, tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration?): List<Diagnostic> {
        if (tree == null) return diagnostics
        val primer = "The hierarchy of the type "
        if (diagnostics.none { it.message.startsWith(primer) && it.message.endsWith(" is inconsistent") }) {
            return diagnostics
        }
        val env = environmentNames()
        return diagnostics.map { diagnostic ->
            if (!diagnostic.message.startsWith(primer) || !diagnostic.message.endsWith(" is inconsistent")) {
                return@map diagnostic
            }
            val nameType = diagnostic.message
                .removePrefix(primer)
                .removeSuffix(" is inconsistent")
            val supertypes = supertypesBinariesOf(tree, nameType)
            for ((demanding, superFqcn, rangeDemanding) in supertypes) {
                if (env.findFqcn(superFqcn) == null) {
                    // V-G (ADR 0031 (e)) : le LIEN « requis par X » devient
                    // une relatedInformation — la localisation de la clause
                    // EXIGEANTE dans CE document (fiche 019 : le message
                    // porte déjà l'exigeant ; le lien porte SA plage).
                    val links = if (rangeDemanding != null) {
                        listOf(jo.codeide.lsp.java.diagnostics.LinkDiagnostic("requis par $demanding", rangeDemanding))
                    } else {
                        emptyList()
                    }
                    return@map diagnostic.copy(
                        message = diagnostic.message + " — absent du classpath : $superFqcn (requis par $demanding)",
                        links = links,
                    )
                }
            }
            diagnostic
        }
    }

    /**
     * Fournit (exigeant, super-FQN-déclaré, plage de la clause exigeante)
     * pour les supertypes BINAIRES d'un type source : lit le `.class` du
     * supertype dans le jar et rend le nom de SA superclasse déclarée.
     * La PLAGE (V-G — relatedInformation) est celle de la RÉFÉRENCE
     * `extends` DANS CE document (positions sources de la référence) —
     * null si les positions sont indisponibles (référence synthétique).
     */
    private fun supertypesBinariesOf(
        tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration,
        nameType: String,
    ): List<Triple<String, String, jo.codeide.lsp.java.diagnostics.TextRange?>> {
        val results = mutableListOf<Triple<String, String, jo.codeide.lsp.java.diagnostics.TextRange?>>()
        val declarations = mutableListOf<org.eclipse.jdt.internal.compiler.ast.TypeDeclaration>()
        fun collect(types: Array<org.eclipse.jdt.internal.compiler.ast.TypeDeclaration>?) {
            types?.forEach { type ->
                declarations.add(type)
                collect(type.memberTypes)
            }
        }
        collect(tree.types)
        for (declaration in declarations) {
            if (String(declaration.name) != nameType) continue
            val superReference = declaration.superclass ?: continue
            val rangeDemanding = if (superReference.sourceStart >= 0 && superReference.sourceEnd >= superReference.sourceStart) {
                jo.codeide.lsp.java.diagnostics.TextRange(
                    superReference.sourceStart,
                    superReference.sourceEnd + 1,
                )
            } else {
                null
            }
            val binding = try {
                superReference.resolvedType as? ReferenceBinding
            } catch (_: Exception) {
                null
            } ?: continue
            val fqcnSuper = String(binding.readableName())
            val bytes = environmentNames().cacheLocation.bytesFor(fqcnSuper) ?: continue
            val reader = try {
                ClassFileReader.read(bytes, fqcnSuper.replace('.', '/') + ".class")
            } catch (_: Exception) {
                null
            } ?: continue
            val superDeclare = reader.superclassName?.let { String(it).replace('/', '.') } ?: continue
            if (superDeclare != "java.lang.Object") {
                results.add(Triple(fqcnSuper, superDeclare, rangeDemanding))
            }
        }
        return results
    }

    // ------------------------------------------------------------------ //
    // Résolution et features par-frappe
    // ------------------------------------------------------------------ //

    /**
     * Résout une unité de compilation (bindings vivants), avec le cache de
     * parse (fiche 025) : la clé est le couple (chemin, source) ; un hit
     * rend la MÊME instance d'arbre.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param genererCode attribut d'entrée (une entrée codegen n'est jamais
     *   dégradée par un put sans codegen).
     * @return l'unité résolue, ou null en régime instantané (pas de plateforme).
     */
    public fun resolveUnit(path: String, source: String, generateCode: Boolean): UnitResolved? = lockCompilation.withLock {
        if (!isLikelyUsableInternal()) return null
        val existing = cacheParse.obtain(path, source)
        if (existing != null) {
            return existing.unit
        }
        val response = pontEcj().resolve(unit(path, source), generateCode)
        val unitResolved = UnitResolved(response.tree, path, source, generateCode)
        cacheParse.ranger(path, source, unitResolved, generateCode, focused = null)
        return unitResolved
    }

    /**
     * Hover minimal par-frappe (fiche 015) : servi par la chaîne à trois
     * niveaux — arbre focalisé (garde de contenu + garde d'offset dans le
     * corps hôte), arbre réel du cache de parse, résolution fraîche
     * (réduite par [SourceFocuser] au-delà de 2 000 caractères).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet (garde de contenu).
     * @param offset la position interrogée.
     * @return le texte de hover, ou null (aucun nœud résolu à l'offset —
     *   réponse honnête, jamais un contenu périmé).
     */
    public fun hoverAt(path: String, source: String, offset: Int): String? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud,
        // puis chaîne à trois niveaux SANS tenir le verrou — les arbres du
        // mémo et du cache de parse se lisent sans lui (bindings
        // matérialisés), la résolution fraîche le reprend individuellement.
        if (!modePlein()) return null
        val target = resolveForOffset(path, source, offset) ?: return null
        // Clôtures markdown (fiche 021 — contrat historique du hover
        // texte : «```java\n…\n```») ; JAMAIS la documentation.
        return ReadAst.hover(target.tree, target.position)?.let { "```java\n$it\n```" }
    }

    /**
     * Survol RICHE au caret (étage N3 — cahier fiche 021) : la signature du
     * symbole PLUS la javadoc de sa déclaration quand elle vit dans la même
     * unité (documentation null sinon — périmètre honnête). Même chaîne de
     * service à trois niveaux que [hoverAt].
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @return le survol structuré, ou null (aucun nœud résolu à l'offset).
     */
    public fun hoverRiche(path: String, source: String, offset: Int): HoverRiche? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre.
        if (!modePlein()) return null
        val target = resolveForOffset(path, source, offset) ?: return null
        // Chantier A (14/11/2026) : les sources ATTACHÉES du classpath
        // (sources/android-<api> du SDK, src.zip du JDK) complètent la
        // javadoc des symboles BINAIRES — découvertes UNE fois, cachées.
        return ServiceHoverRiche.hover(target.tree, target.sourceTree, target.position, sourcesAttachees())
    }

    /**
     * Sources attachées du classpath (chantier A — javadoc du classpath au
     * survol) : paresseuses, découvertes au premier survol d'un symbole
     * binaire ; null tant qu'aucun canal n'est posé (contrat honnête R5 —
     * le périmètre de documentation retombe sur l'unité seule).
     *
     * @return le service, ou null si aucun canal de sources n'existe.
     */
    private val sourcesAttacheesCache: jo.codeide.lsp.java.classpath.SourcesAttachees? by lazy {
        val service = jo.codeide.lsp.java.classpath.SourcesAttachees(jars, jdkHome)
        if (service.active) service else null
    }

    /** Le service de sources attachées (null si aucun canal découvert). */
    @Suppress("UNUSED_PARAMETER")
    private fun sourcesAttachees(): jo.codeide.lsp.java.classpath.SourcesAttachees? = sourcesAttacheesCache

    /**
     * Définition de la référence au caret (étage N4 — cahier fiche 049) :
     * le ROUTEUR complet du GO TO definition — intra-fichier (locale,
     * champ, méthode ou type de l'unité courante), puis PROJET (le type
     * déclarant se localise par l'annuaire, la cible est la plage du JETON
     * nom dans SA source), puis BINAIRE (`jdt://decompiled/…`, plage
     * vide — le client appelle ensuite [decompiledSource]).
     *
     * Le remappage vers la source ORIGINALE est garanti (fiche 062) :
     * quand la résolution passe par une source RÉDUITE (SourceFocuser),
     * les plages rendues sont traduites en coordonnées du document
     * original — jamais en coordonnées réduites.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return les cibles (liste NON NULL, vide honnête — fiche 049 :
     *   document inconnu ou curseur hors symbole).
     */
    public fun definition(path: String, source: String, offset: Int): List<TargetNavigation> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre —
        // les résolutions éventuelles (autres fichiers, hiérarchies) se
        // verrouillent seules par leurs lambdas.
        if (!modePlein()) return emptyList()
        val target = resolveForOffset(path, source, offset) ?: return emptyList()
        val targets = serviceNavigation().definition(path, target.tree, target.sourceTree, target.position)
        return targets.map { c -> remapperCurrent(c, target.remap) }
    }

    /**
     * Définition du TYPE du symbole au caret (étage N4 — cahier fiche
     * 062) : la variable vise la déclaration de son TYPE ; le type
     * BINAIRE rend l'URI synthétique `jdt://decompiled/<chemin>.java` à
     * plage VIDE ; le type de base rend une liste VIDE.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return les cibles (0 ou 1 — remappées en coordonnées originales).
     */
    public fun typeDefinition(path: String, source: String, offset: Int): List<TargetNavigation> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre.
        if (!modePlein()) return emptyList()
        val target = resolveForOffset(path, source, offset) ?: return emptyList()
        val targets = serviceNavigation().typeDefinition(path, target.tree, target.sourceTree, target.position)
        return targets.map { c -> remapperCurrent(c, target.remap) }
    }

    /**
     * Implémentations du type au caret (étage N4 — cahier fiche 060) :
     * les héritiers et implémenteurs DIRECTS du type en contexte —
     * balayage inter-fichiers des racines (l'énumération de l'index de
     * mots), une cible par héritier sur le NOM de classe.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return les cibles (vide si aucune descendance directe).
     */
    public fun implementation(path: String, source: String, offset: Int): List<TargetNavigation> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre.
        if (!modePlein()) return emptyList()
        val target = resolveForOffset(path, source, offset) ?: return emptyList()
        return serviceNavigation().implementation(path, target.tree, target.sourceTree, target.position)
    }

    /**
     * Super au caret (étage N4 — cahier fiches 049/060) : le membre
     * OUTREPASSÉ dans le supertype (libellé « nom  ·  Classe »), sinon
     * les supertypes DIRECTS du type en contexte (libellé « Nom  ·  paquet »)
     * — un supertype BINAIRE ne rend AUCUNE cible (règle D3).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return les cibles internes (chemin + plage + libellé picker).
     */
    public fun superDefinition(path: String, source: String, offset: Int): List<TargetSuper> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre.
        if (!modePlein()) return emptyList()
        val target = resolveForOffset(path, source, offset) ?: return emptyList()
        return serviceNavigation().superDefinition(path, target.tree, target.sourceTree, target.position)
    }

    /**
     * FQN au caret (étage N4 — cahier fiche 005 : `fqcnAt`) : la sonde du
     * câble « GO TO sur cible binaire » côté serveur LSP.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @param cibleType `targetType` du cahier : faux → la classe
     *   DÉCLARANTE du symbole ; vrai → le TYPE du symbole.
     * @return le FQN, ou null (caret sans binding, type de base, source
     *   vide, offset hors bornes).
     */
    public fun fqcnAt(path: String, source: String, offset: Int, targetType: Boolean = false): String? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre.
        if (!modePlein()) return null
        if (source.isEmpty()) return null
        if (offset < 0 || offset > source.length) return null
        val target = resolveForOffset(path, source, offset) ?: return null
        return serviceNavigation().fqcnAt(path, target.tree, target.sourceTree, target.position, targetType)
    }

    /**
     * Sonde de type binaire (étage N4 — cahier fiche 005 : `isBinaryType`) :
     * vrai ssi le FQCN existe et vit hors des sources du projet.
     *
     * @param fqcn le FQCN testé (null/vide → faux).
     * @return vrai pour un jar, l'image jrt ou un stub intrinsèque.
     */
    public fun isBinaryType(fqcn: String?): Boolean = lockCompilation.withLock {
        if (fqcn.isNullOrEmpty()) return false
        if (!isLikelyUsableInternal()) return false
        return serviceDecompilation().isTypeBinary(fqcn)
    }

    /**
     * La source d'un type binaire (étage N4 — cahier fiche 009 :
     * `decompiledSource`) : la source ATTACHÉE du JDK (`lib/src.zip`)
     * sinon le STUB décompilé minimal (en-tête « Decompiled from … »,
     * méthodes publiques comprises).
     *
     * @param fqcn le FQCN (null/vide → null, sans exiger de JDK).
     * @return le texte Java, ou null (FQCN inconnu).
     */
    public fun decompiledSource(fqcn: String?): String? = lockCompilation.withLock {
        if (fqcn.isNullOrEmpty()) return null
        return serviceDecompilation().sourceDecompilee(fqcn)
    }

    /**
     * Les chaînes de sélection aux positions demandées (étage N4 — cahier
     * fiche 027) : le miroir moteur de `textDocument/selectionRange` —
     * STRICTEMENT croissantes (chaque niveau contient strictement le
     * précédent — contrat LSP 3.17), escalade complète jeton → expression
     * → instruction → bloc → déclaration → type → unité, sommet = toute
     * la source.
     *
     * Tolérances verrouillées : offsets hors bornes ou source vide →
     * chaîne ABSENTE ; source imparsable → chaîne partielle mais BORNÉE.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offsets les positions interrogées.
     * @return une chaîne par offset (null = position invalide).
     */
    public fun chainsSelection(path: String, source: String, offsets: List<Int>): List<ChainSelection?> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud — les résolutions
        // internes du service se verrouillent seules.
        if (!modePlein()) return offsets.map { null }
        return serviceSelection().chainsSelection(path, source, offsets)
    }

    /**
     * La cible de formatage à la frappe (étage N4 — cahier fiche 027) :
     * le miroir moteur de `textDocument/onTypeFormatting` — la
     * construction qui SE TERMINE au caractère tapé (`}` → la méthode
     * entière, `;` → l'instruction).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caractère tapé.
     * @param declencheur le déclencheur demandé (`}` ou `;`).
     * @return la plage cible, ou null (déclencheur hors liste, caractère
     *   différent à l'offset).
     */
    public fun rangeFormattable(path: String, source: String, offset: Int, trigger: Char): TextRange? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud.
        if (!modePlein()) return null
        return serviceSelection().rangeFormattable(path, source, offset, trigger)
    }

    /**
     * Les usages du symbole au caret (étage N4 — ADR 0014 : le
     * QueryExecutor sur l'index de mots, `Files.walk` retiré du chemin
     * chaud) : le miroir moteur de `textDocument/references` — EXHAUSTIF
     * sur les racines, par clé de binding (homonymes départagés par le
     * propriétaire et l'arité).
     *
     * @param chemin chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert — prime sur le disque).
     * @param offset la position du caret.
     * @param inclureDeclaration inclure la déclaration (paramètre LSP).
     * @return les usages triés (chemin, offset) — vide honnête.
     */
    public fun references(
        path: String,
        source: String,
        offset: Int,
        includeDeclaration: Boolean = true,
    ): List<Usage> {
        // Périmètre MODULE (V-F2) : seule la SONDE de régime (init de
        // l'environnement) prend le verrou de compilation ; le BALAYAGE
        // (index de mots + lectures disque) s'exécute SANS lui, chaque
        // résolution de candidat le reprenant individuellement (lambda
        // [resolveUnit], réentrante) — un hover d'un autre fichier ne se
        // met jamais derrière un balayage d'usages.
        if (!modePlein()) return emptyList()
        return serviceUsages().references(path, source, offset, includeDeclaration)
    }

    /**
     * Les usages par BALAYAGE COMPLET (étage N4) : l'ORACLE du banc et des
     * tests — toutes les sources des racines résolues, même correspondance
     * par clé que [references]. Ce chemin traverse volontiers
     * l'arborescence : il n'est JAMAIS sur le chemin chaud (c'est le
     * vérificateur du critère « rappel usages = oracle »).
     *
     * @param chemin chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert).
     * @param offset la position du caret.
     * @return les usages exhaustifs (même forme que [references]).
     */
    public fun referencesPerScanComplet(path: String, source: String, offset: Int): List<Usage> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre —
        // voir [references].
        if (!modePlein()) return emptyList()
        return serviceUsages().referencesPerScanComplet(path, source, offset)
    }

    /**
     * Les surbrillances du document courant (étage N4) : le miroir moteur
     * de `textDocument/documentHighlight` — toutes les occurrences du
     * symbole au caret dans le document SEUL, avec leur genre (méthode et
     * type → TEXTE ; variable → ECRITURE sur la déclaration et les cibles
     * d'affectation, LECTURE sinon).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return les surbrillances (vide honnête).
     */
    public fun highlights(path: String, source: String, offset: Int): List<Highlight> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre.
        if (!modePlein()) return emptyList()
        return serviceUsages().highlights(path, source, offset)
    }

    /**
     * Le nombre de constructions FROIDES de l'index de mots (étage N4) :
     * l'observable du critère « `Files.walk` retiré du chemin chaud » —
     * 1 après N requêtes si aucune invalidation.
     *
     * @return le nombre de constructions de l'index.
     */
    public fun constructionsIndexWords(): Int = indexWordsSources().constructions()

    /**
     * Préchauffe l'INDEX DE MOTS des sources (vague V-G — ADR 0031 (c),
     * `workDoneProgress` « Indexation des sources… n/m ») : force la
     * construction froide MAINTENANT, en fil de démon, avec le
     * signalement de progression après CHAQUE fichier lexé — le serveur
     * y branche son jeton `window/workDoneProgress` (G-032 : le silence
     * d'indexation devient une progression visible, miroir du
     * « scanning/analyzing » de la référence §A1).
     *
     * Le préchauffage a une valeur PROPRE au-delà de la progression :
     * la première requête d'usages/renommage ne paiera plus la
     * construction froide (le critère « Files.walk hors du chemin chaud »
     * est déjà tenu — ici le froid lui-même est payé D'AVANCE, à un
     * moment où l'utilisateur n'attend rien).
     *
     * @param signalement l'auditeur (construits, total) — appelé dans le
     *   FIL APPELANT, après chaque fichier lexé ; null = aucun
     *   signalement (préchauffage silencieux).
     * @return le nombre de fichiers sources indexés.
     */
    public fun prewarmIndexWords(report: ((built: Int, total: Int) -> Unit)? = null): Int =
        indexWordsSources().prewarm(report)

    /**
     * Les JETONS SÉMANTIQUES d'un document (vague V-G — ADR 0031 (a),
     * `textDocument/semanticTokens` : « calcul sur bindings ») : la
     * coloration SÉMANTIQUE (membre vs type vs variable vs paramètre —
     * types/paramètres/méthodes/champs/annotations + modificateurs
     * static/final/abstract, ADR 0031 (a)) calculée sur l'arbre RÉSOLU
     * du fichier (résolution complète, jamais masquée — la coloration
     * porte sur TOUT le fichier).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @return les jetons triés par offset croissant (VIDE honnête si la
     *   résolution échoue — jamais nul).
     */
    public fun tokensSemantic(path: String, source: String): List<jo.codeide.lsp.java.coloring.TokenSemantic> =
        lockCompilation.withLock {
            val unit = resolveUnit(path, source, generateCode = false)
            jo.codeide.lsp.java.coloring.ColoringSemantic.tokens(unit?.tree, source)
        }

    /**
     * Les éditions d'un RENOMMAGE DE FICHIER (vague V-G — ADR 0031 (d),
     * `workspace/willRenameFiles`) : le geste « renommer / déplacer un
     * `.java` » dans l'arbre éditeur — la déclaration de PAQUET du fichier
     * déplacé et les IMPORTS de ses porteurs sont réécrits vers le
     * NOUVEAU FQCN (calcul purement LEXICAL, sans résolution — le nouveau
     * fichier n'existe pas encore, `willRename` précède le geste).
     *
     * @param ancien le chemin du fichier AVANT le geste (existant).
     * @param nouveau le chemin APRÈS le geste (pas encore créé).
     * @param texteDe la source FRAÎCHE d'un fichier porteur (le serveur
     *   choisit : tampon ouvert si le document l'est, disque sinon).
     * @return les éditions par fichier porteur, ou null si le fichier
     *   n'appartient à aucune racine du module (rien à ajuster).
     */
    public fun editsRenameFile(
        old: java.nio.file.Path,
        new: java.nio.file.Path,
        textOf: (java.nio.file.Path) -> String?,
    ): jo.codeide.lsp.java.rename.EditsRenameFile? =
        jo.codeide.lsp.java.rename.ServiceRenameFile.edits(
            roots,
            old,
            new,
            indexWordsSources().files(),
            textOf,
        )

    // ------------------------------------------------------------------ //
    // Renommage par phases (étage N5 — cahier fiches 026 et 061)
    // ------------------------------------------------------------------ //

    /**
     * La CIBLE de renommage au caret (étage N5 — cahier fiche 026) :
     * le symbole identifié par bindings — nom actuel, genre, clé
     * structurelle (« method:paquet.Classe.nom( » / « field:… » /
     * « type:… ») et périmètre. Le nom d'un CONSTRUCTEUR vise le TYPE ;
     * un segment d'IMPORT est une cible comme une autre ; une LOCALE
     * est file-local.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset la position du caret.
     * @return la cible, ou null (caret hors identifiant renommable).
     */
    public fun targetRenameA(path: String, source: String, offset: Int): TargetRename? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud — les résolutions
        // du moteur de renommage se verrouillent seules.
        if (!modePlein()) return null
        return engineRename().targetA(path, source, offset)
    }

    /**
     * Les occurrences du renommage par fichier (étage N5 — cahier
     * fiche 026 : `renameProject`) : EXHAUSTIF sur les racines par clé
     * de binding (homonymes exclus), imports et constructeurs compris
     * pour un type ; les fichiers sans occurrence sont ABSENTS de la
     * sortie. Une LOCALE court-circuite le balayage projet (une seule
     * entrée : le fichier courant).
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert — prime sur le disque).
     * @param offset la position du caret.
     * @param suivreOverrides suivre les déclarations outrépassées dans
     *   les sous-types (opt-in explicite, faux par défaut — ADR 0014).
     * @return la map triée fichier → occurrences (triées par offset).
     */
    public fun renameProject(
        path: String,
        source: String,
        offset: Int,
        followOverrides: Boolean = false,
    ): Map<String, List<OccurrenceRename>> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre —
        // voir [references] (le renommage balaye les racines de la même
        // manière, ses résolutions par fichier se verrouillent seules).
        if (!modePlein()) return emptyMap()
        return engineRename().renameProject(path, source, offset, followOverrides)
    }

    /**
     * L'ORACLE du banc de renommage (étage N5) : les occurrences par
     * BALAYAGE COMPLET des racines, même correspondance par clé — le
     * rappel de [renommageProjet] est mesuré CONTRE cette map (« 0
     * occurrence manquée », la moitié occurrences du critère « 0 conflit
     * manqué (oracle) »). Ce chemin traverse exprès l'arborescence :
     * JAMAIS sur le chemin chaud.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert).
     * @param offset la position du caret.
     * @return la map exhaustive (même forme que [renommageProjet]).
     */
    public fun renameProjectPerScanComplet(
        path: String,
        source: String,
        offset: Int,
    ): Map<String, List<OccurrenceRename>> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre —
        // voir [references].
        if (!modePlein()) return emptyMap()
        return engineRename().renameProjectPerScanComplet(path, source, offset)
    }

    /**
     * Les COLLISIONS typées du renommage proposé (étage N5 — ADR 0014 :
     * liste typée de collisions, détectées AVANT écriture) :
     * identifiant invalide, nom pris, masquage, override non suivi,
     * référence brisée par re-résolution de l'aperçu.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert).
     * @param offset la position du caret.
     * @param nouveauNom le nom proposé.
     * @param suivreOverrides suivre les overrides (opt-in — supprime la
     *   collision OVERRIDE_NON_SUIVI).
     * @return les collisions typées (vide = renommage sûr).
     */
    public fun conflictsRename(
        path: String,
        source: String,
        offset: Int,
        newName: String,
        followOverrides: Boolean = false,
    ): List<ConflictRename> = lockCompilation.withLock {
        if (!isLikelyUsableInternal()) return emptyList()
        return engineRename().conflicts(path, source, offset, newName, followOverrides)
    }

    /**
     * Les éditions d'un renommage (étage N5 — phase EXÉCUTION) : le
     * JETON remplacé EXACTEMENT par le nouveau nom, une édition par
     * occurrence, offsets croissants.
     *
     * @param nouveauNom le nouveau nom.
     * @param occurrences les occurrences retouchées (un seul fichier).
     * @return les éditions triées par offset croissant.
     */
    public fun editsRename(newName: String, occurrences: List<OccurrenceRename>): List<EditText> =
        engineRename().edits(newName, occurrences)

    /**
     * L'APERÇU du renommage (étage N5 — preview = résultat) : la source
     * après application des éditions — le moteur n'écrit JAMAIS sur le
     * disque, l'aperçu est la preuve que la prévisualisation et le
     * résultat coïncident.
     *
     * @param source la source originale du fichier.
     * @param editions les éditions du renommage pour CE fichier.
     * @return la source previewée.
     */
    public fun previewRename(source: String, edits: List<EditText>): String =
        engineRename().preview(source, edits)

    // ------------------------------------------------------------------ //
    // Étage N6 — code actions v2 (ModCommand) & correcteurs
    // ------------------------------------------------------------------ //

    /**
     * Les actions correctrices d'une liste de diagnostics (étage N6 —
     * cahier fiche 063 ; ADR 0013 : quick-fixes à édits réels, plans
     * déclaratifs sérialisables) : le miroir moteur du
     * `textDocument/codeAction` LSP. Le dispatch est ID-FIRST et
     * Locale-indépendant ; l'exécution est déléguée au client (le moteur
     * n'écrit JAMAIS sur le disque).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param diagnostics les diagnostics du contexte de la requête.
     * @return les actions (chacune porte des édits non vides ; vide si
     *   aucune famille corrigible).
     */
    public fun actionsCode(
        path: String,
        source: String,
        diagnostics: List<Diagnostic>,
    ): List<jo.codeide.lsp.java.codeactions.ActionCode> {
        // Périmètre TEXTE (V-F2) : service SANS moteur — aucune prise du
        // verrou de compilation (l'index des noms est sûr par conception).
        val base = serviceActionsCode().actions(path, source, diagnostics)
        return base + stubsAbstract(path, source, diagnostics) + creationsField(path, source, diagnostics)
    }

    /**
     * Les actions correctrices d'UN diagnostic (étage N6 — montage
     * synthétique du cahier : le banc appelle correcteur par correcteur).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param diagnostic le diagnostic à corriger.
     * @return les actions (0 à N — try-catch ET throws se servent ensemble).
     */
    public fun actionsCodeFor(
        path: String,
        source: String,
        diagnostic: Diagnostic,
    ): List<jo.codeide.lsp.java.codeactions.ActionCode> {
        // Périmètre TEXTE (V-F2) : voir [actionsCode].
        val base = serviceActionsCode().actions(path, source, diagnostic)
        return base + stubsAbstract(path, source, listOf(diagnostic)) + creationsField(path, source, listOf(diagnostic))
    }

    /**
     * La passe d'APPOINT ARBRE de la création de champ (vague V-D3 —
     * ADR 0027 : « création de champ sur UndefinedField ») : le
     * récepteur (`this`, `x`) exige les BINDINGS pour connaître le type
     * DÉCLARANT — le service TEXTE ne le touche pas. Uniquement quand le
     * diagnostic UndefinedField est PRÉSENT — la passe ne résout JAMAIS
     * pour rien ; l'action voyage DIFFÉRÉE (les éditions, possiblement
     * dans un AUTRE fichier, se calculent au resolve).
     */
    private fun creationsField(
        path: String,
        source: String,
        diagnostics: List<Diagnostic>,
    ): List<jo.codeide.lsp.java.codeactions.ActionCode> {
        val fields = diagnostics.filter {
            it.code?.removePrefix("ecj:")?.toLongOrNull() == 33554502L // UndefinedField
        }
        if (fields.isEmpty()) return emptyList()
        if (!modePlein()) return emptyList()
        return fields.mapNotNull { diagnostic ->
            jo.codeide.lsp.java.codeactions.FixerCreationField.action(diagnostic)
        }
    }

    /**
     * La passe d'APPOINT ARBRE des familles étendues V-D : les stubs des
     * méthodes abstraites manquantes (famille METHODES_ABSTRAITES — ADR
     * 0027 (a)) exigent les BINDINGS de la hiérarchie, le service TEXTE
     * ne les touche pas. Uniquement quand le diagnostic est PRÉSENT — la
     * passe ne résout JAMAIS pour rien.
     */
    private fun stubsAbstract(
        path: String,
        source: String,
        diagnostics: List<Diagnostic>,
    ): List<jo.codeide.lsp.java.codeactions.ActionCode> {
        val abstract = diagnostics.filter {
            jo.codeide.lsp.java.codeactions.FamilleProbleme.fromCode(it.code) ==
                jo.codeide.lsp.java.codeactions.FamilleProbleme.METHODS_ABSTRACT
        }
        if (abstract.isEmpty()) return emptyList()
        // Périmètre MODULE (V-F2) : la résolution se verrouille seule.
        if (!modePlein()) return emptyList()
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return emptyList()
        val service = jo.codeide.lsp.java.codeactions.ServiceIntents(tree, source)
        return abstract.mapNotNull { diagnostic ->
            val selector = diagnostic.arguments.firstOrNull() ?: return@mapNotNull null
            val nameType = diagnostic.arguments.getOrNull(3) ?: return@mapNotNull null
            service.stubAbstract(nameType, selector, diagnostic)
        }
    }

    /**
     * Les INTENTIONS et GÉNÉRATEURS de la vague V-D (ADR 0027, écarts
     * G-014/G-015) : les ampoules SANS diagnostic au caret/sélection —
     * conversions légères (EAGER, éditions portées) et générateurs
     * (DIFFÉRÉS, clé + positions, éditions au resolve).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param debut le début du caret/sélection (offsets absolus).
     * @param fin la fin du caret/sélection.
     * @return les actions applicables (vide en régime instantané — repli
     *   honnête, jamais d'intention sur arbre non résolu).
     */
    public fun intents(
        path: String,
        source: String,
        start: Int,
        end: Int,
    ): List<jo.codeide.lsp.java.codeactions.ActionCode> {
        // Périmètre MODULE (V-F2) : sonde de régime à chaud, la résolution
        // se verrouille seule, les intentions sont des lectures d'arbre.
        if (!modePlein()) return emptyList()
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return emptyList()
        // V-D2 (ADR 0027 (e)) : les REFACTORINGS LOURDS se servent dans la
        // MÊME réponse — extractions sur SÉLECTION, inline et safe delete
        // au caret, tous DIFFÉRÉS (clé + positions, éditions au resolve).
        return jo.codeide.lsp.java.codeactions.ServiceIntents(tree, source).intents(start, end) +
            jo.codeide.lsp.java.codeactions.ServiceRefactorings(tree, source).refactorings(start, end)
    }

    /**
     * La RÉSOLUTION d'une commande différée V-D (ADR 0027 (f) : calcul
     * différé des éditions au `codeAction/resolve`) — recalcul
     * DÉTERMINISTE depuis la source courante.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param cle la clé du générateur (p. ex. « generer.getter »).
     * @param arguments les arguments sérialisés du générateur.
     * @return les éditions, ou null (clé inconnue / cible disparue — le
     *   document a bougé : le client re-demande la liste).
     */
    public fun resolveAction(
        path: String,
        source: String,
        key: String,
        arguments: List<String>,
    ): List<jo.codeide.lsp.java.tools.EditText>? {
        if (!modePlein()) return null
        // V-D2 : le SAFE DELETE exige la garde des usages MULTI-FICHIERS
        // (socle ADR 0028) AVANT toute édition — le gros calcul vit au
        // resolve, la liste n'a jamais payé (ADR 0027 (f)).
        if (key == "refactor.supprimerSure") {
            val offset = arguments.firstOrNull()?.toIntOrNull() ?: return null
            return removalSure(path, source, offset)?.edits
        }
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        // V-D2 : l'inline d'une CONSTANTE est MONO-FICHIER en tranche 2 — un
        // usage hors du fichier courant ferme la porte honnêtement (le
        // multi-fichiers suit avec change signature, tranche 3).
        if (key == "refactor.mettreEnLigneConstante") {
            val offset = arguments.firstOrNull()?.toIntOrNull() ?: return null
            if (usagesOutsideFileCurrent(path, source, offset)) return null
        }
        return jo.codeide.lsp.java.codeactions.ServiceIntents(tree, source).resolve(key, arguments)
            ?: jo.codeide.lsp.java.codeactions.ServiceRefactorings(tree, source).resolve(key, arguments)
    }

    /**
     * La SUPPRESSION SÛRE au caret (vague V-D2 — ADR 0027 (e) : safe
     * delete = USAGES + conflits, socle ADR 0028) : l'ORACLE du banc —
     * la détection des usages est MULTI-FICHIERS (exhaustive par clé de
     * binding), la SUPPRESSION est mono-fichier (la déclaration vit
     * toujours dans le fichier courant).
     *
     * Un usage hors déclaration FERME la porte : [SuppressionSure.editions]
     * est null et [SuppressionSure.usagesBloquants] porte la liste
     * exhaustive (le client a `references` pour les montrer — ADR 0014 :
     * la projection du dialogue de décision appartient au client, le
     * moteur ne décide JAMAIS à sa place). Les refus honnêtes (méthode
     * qui OUTREPASSE, paramètre) portent leur motif.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset la position du caret (sur le NOM de la déclaration).
     * @return le verdict, ou null (caret sans déclaration supprimable /
     *   régime instantané).
     */
    public fun removalSure(path: String, source: String, offset: Int): RemovalSure? {
        // Périmètre MODULE (V-F2) : la résolution se verrouille seule.
        if (!modePlein()) return null
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        val service = jo.codeide.lsp.java.codeactions.ServiceRefactorings(tree, source)
        val target = service.targetRemoval(offset) ?: return null
        if (target.refusal != null) {
            return RemovalSure(target.name, target.kind, target.refusal, emptyList(), null)
        }
        // V-D3 — la méthode EST-ELLE OUTREPASSÉE par un sous-type SOURCE ?
        // La clé d'usages ne suit PAS la hiérarchie descendante (mesuré :
        // un appel `sub.m()` sur une référence Sub résout vers Sub.m, pas
        // vers Base.m) — un maillon orphelin ne compile pas. La chaîne se
        // calcule ICI (resolve) ; sa suppression relève de la variante
        // HIÉRARCHIQUE ([suppressionHierarchiqueSure]).
        if (target.kind == "method") {
            val chain = serviceRemovalHierarchical(tree, source, path).hierarchyOf(offset)
            if (chain.size > 1) {
                return RemovalSure(target.name, target.kind, "hierarchie", emptyList(), null)
            }
        }
        val usages = references(path, source, offset, includeDeclaration = true)
        val blocking = usages.filter { !it.isDeclaration }
        if (blocking.isNotEmpty()) {
            return RemovalSure(target.name, target.kind, null, blocking, null)
        }
        return RemovalSure(target.name, target.kind, null, emptyList(), service.removalEdits(offset))
    }

    /**
     * Vrai sss le symbole au caret possède des usages HORS du fichier
     * courant (garde mono-fichier de l'inline de constante, V-D2).
     */
    private fun usagesOutsideFileCurrent(path: String, source: String, offset: Int): Boolean {
        val pathCurrent = pathDiskOf(path)
        return references(path, source, offset, includeDeclaration = true)
            .any { it.path != pathCurrent }
    }

    // ------------------------------------------------------------------ //
    // Vague V-D tranche 3 — change signature, suppression hiérarchique,
    // inline multi-fichiers, création de champ, rename de ressource
    // ------------------------------------------------------------------ //

    /**
     * La RÉSOLUTION MULTI-FICHIERS d'une commande différée V-D3 (ADR 0027
     * (f)) : les éditions recalculées DÉTERMINISTEMENT depuis la source,
     * par FICHIER — change signature (les appelants), suppression
     * hiérarchique (chaque maillon), inline de constante PROJET, création
     * de champ (le type déclarant peut vivre ailleurs). Les clés
     * mono-fichiers restent à [resoudreAction] (null ici = repli).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param cle la clé du générateur.
     * @param arguments les arguments (positions dans la source).
     * @return les éditions par fichier DISQUE, ou null (clé inconnue /
     *   refus honnête — la garde s'est refermée au resolve).
     */
    public fun resolveActionProject(
        path: String,
        source: String,
        key: String,
        arguments: List<String>,
    ): Map<String, List<jo.codeide.lsp.java.tools.EditText>>? {
        if (!modePlein()) return null
        val offset = arguments.firstOrNull()?.toIntOrNull()
        when (key) {
            "refactor.supprimerParametre" -> {
                if (offset == null) return null
                val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
                val pathDisk = pathDiskOf(path)
                val service = jo.codeide.lsp.java.codeactions.ServiceChangeSignature(tree, source, pathDisk)
                val target = service.parameterAuCaret(offset) ?: return null
                val sites = collectSitesCall(target.key, path, source, tree, pathDisk)
                val verdict = service.removeParameter(offset, sites)
                return if (verdict.refusal != null) null else verdict.edits
            }
            "refactor.deplacerParametre" -> {
                if (offset == null) return null
                val direction = arguments.getOrNull(1)?.toIntOrNull() ?: return null
                val verdict = moveParameterSure(path, source, offset, direction) ?: return null
                return if (verdict.patternRefusal != null) null else verdict.edits
            }
            jo.codeide.lsp.java.codeactions.FixerAdditionParameters.KEY_ADD_PARAMETERS -> {
                if (offset == null) return null
                val verdict = additionParametersSure(path, source, offset) ?: return null
                return if (verdict.patternRefusal != null) null else verdict.edits
            }
            "refactor.supprimerHierarchique" -> {
                if (offset == null) return null
                val verdict = removalHierarchicalSure(path, source, offset) ?: return null
                val edits = verdict.edits ?: return null
                return if (verdict.blocking.isNotEmpty() || edits.isEmpty()) null else edits
            }
            "refactor.mettreEnLigneConstanteProjet" -> {
                if (offset == null) return null
                val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
                val service = jo.codeide.lsp.java.codeactions.ServiceInlineConstanteProject(
                    tree = tree,
                    source = source,
                    pathCurrent = pathDiskOf(path),
                    resolve = { c, t -> resolveUnit(c, t, generateCode = false)?.tree },
                    filesForWord = { word -> indexWordsSources().filesFor(word) },
                )
                return service.edits(offset)
            }
            jo.codeide.lsp.java.codeactions.FixerCreationField.KEY_CREATE_FIELD -> {
                if (offset == null) return null
                val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
                return jo.codeide.lsp.java.codeactions.FixerCreationField.edits(
                    tree = tree,
                    source = source,
                    pathCurrent = pathDiskOf(path),
                    resolve = { c, t -> resolveUnit(c, t, generateCode = false)?.tree },
                    locate = { fqcn -> locateSource(fqcn) },
                    startName = offset,
                )
            }
            else -> return null
        }
    }

    /**
     * Le CHANGEMENT DE SIGNATURE au caret (vague V-D3 — ADR 0027 (e) :
     * « change signature (graphe d'appelants) ») : la suppression d'un
     * PARAMÈTRE et la re-écriture de TOUS les appelants (multi-fichiers,
     * socle ADR 0028 — envois, sites `new X(…)`, appels explicites
     * `this(…)`/`super(…)`). L'ORACLE du banc : les refus honnêtes
     * (« utilise », « varargs », « hierarchie », « referenceMethode »)
     * portent leur motif.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset le caret (sur le nom du paramètre).
     * @return le verdict, ou null (caret sans paramètre / régime instantané).
     */
    public fun changeSignatureSure(path: String, source: String, offset: Int): ChangeSignatureSure? {
        if (!modePlein()) return null
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        val pathDisk = pathDiskOf(path)
        val service = jo.codeide.lsp.java.codeactions.ServiceChangeSignature(tree, source, pathDisk)
        val target = service.parameterAuCaret(offset) ?: return null
        val sites = collectSitesCall(target.key, path, source, tree, pathDisk)
        val verdict = service.removeParameter(offset, sites)
        return ChangeSignatureSure(
            nameParameter = verdict.name,
            patternRefusal = verdict.refusal,
            callers = sites.count { !it.isReferenceMethod },
            edits = if (verdict.refusal == null) verdict.edits else null,
        )
    }

    /**
     * Le DÉPLACEMENT d'un paramètre (complément de catalogue — ADR 0032,
     * reste consigné du PV V-D3 : « réordonnancement de paramètres ») :
     * le paramètre au caret s'échange avec son VOISIN dans la signature
     * ET chaque appelant échange ses arguments aux mêmes rangs (la liaison
     * expression↔paramètre est préservée). L'ORACLE du banc : les refus
     * honnêtes (« borne », « hierarchie », « varargs », « surcharge »,
     * « referenceMethode », « appelIncomplet ») portent leur motif.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset le caret (sur le nom du paramètre).
     * @param pas le sens du déplacement (-1 = gauche, +1 = droite).
     * @return le verdict, ou null (caret sans paramètre / régime instantané).
     */
    public fun moveParameterSure(path: String, source: String, offset: Int, pas: Int): ChangeSignatureSure? {
        if (!modePlein()) return null
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        val pathDisk = pathDiskOf(path)
        val service = jo.codeide.lsp.java.codeactions.ServiceChangeSignature(tree, source, pathDisk)
        val target = service.parameterAuCaret(offset) ?: return null
        val sites = collectSitesCall(target.key, path, source, tree, pathDisk)
        val verdict = service.moveParameter(offset, pas, sites)
        return ChangeSignatureSure(
            nameParameter = verdict.name,
            patternRefusal = verdict.refusal,
            callers = sites.count { !it.isReferenceMethod },
            edits = if (verdict.refusal == null) verdict.edits else null,
        )
    }

    /**
     * L'AJOUT de paramètres au site d'appel FAUTIF (complément de
     * catalogue — ADR 0032, reste consigné du PV V-D3 : « ajout de
     * paramètres ») : la signature de la méthode visée s'étend des types
     * RÉSOLUS des arguments excédentaires, chaque autre appelant de
     * l'ancienne signature recevant la valeur PAR DÉFAUT du type. L'ORACLE
     * du banc : les refus honnêtes (« siteIntrouvable », « mismatch »,
     * « typeIllisible », « binaire », « surcharge », « sansConstructeur »,
     * « varargs », « hierarchie », « referenceMethode ») portent leur
     * motif.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset le début du site fautif (sélecteur de l'envoi ou
     *   allocation entière).
     * @return le verdict, ou null (site disparu / régime instantané).
     */
    public fun additionParametersSure(path: String, source: String, offset: Int): AdditionParametersSure? {
        if (!modePlein()) return null
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        val service = serviceAdditionParameters(tree, source, path)
        val verdict = service.add(offset)
        return AdditionParametersSure(
            selector = verdict.selector,
            patternRefusal = verdict.refusal,
            added = verdict.added,
            callers = verdict.callers,
            edits = if (verdict.refusal == null) verdict.edits else null,
        )
    }

    /** Le service d'ajout de paramètres (dépendances du moteur). */
    private fun serviceAdditionParameters(
        tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration,
        source: String,
        path: String,
    ): jo.codeide.lsp.java.codeactions.ServiceAdditionParameters =
        jo.codeide.lsp.java.codeactions.ServiceAdditionParameters(
            tree = tree,
            source = source,
            pathCurrent = pathDiskOf(path),
            resolve = { c, t -> resolveUnit(c, t, generateCode = false)?.tree },
            locate = { fqcn -> locateSource(fqcn) },
            sitesFor = { key -> collectSitesCall(key, path, source, tree, pathDiskOf(path)) },
        )

    /**
     * La SUPPRESSION HIÉRARCHIQUE au caret (vague V-D3 — ADR 0027 (e)) :
     * la chaîne d'overrides ENTIÈRE (la cible, sa outrépassée par
     * bindings, ses outrépassantes par balayage des sources) et la garde
     * des usages par maillon — un site d'appel hors chaîne FERME la porte
     * (les appels internes à la chaîne disparaissent avec elle).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset le caret (sur le nom de la méthode).
     * @return le verdict, ou null (caret sans méthode / régime instantané).
     */
    public fun removalHierarchicalSure(path: String, source: String, offset: Int): RemovalHierarchicalSure? {
        if (!modePlein()) return null
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        val service = serviceRemovalHierarchical(tree, source, path)
        val verdict = service.removal(offset) ?: return null
        return RemovalHierarchicalSure(
            target = verdict.name,
            members = verdict.members.map { MemberHierarchical(it.path, it.start, it.end, it.selector, it.isTarget) },
            blocking = verdict.blocking.map { Usage(it.path, it.range, isDeclaration = false) },
            edits = if (verdict.blocking.isEmpty()) verdict.edits else null,
        )
    }

    /** Le chemin DISQUE d'un chemin logique (lui-même si introuvable). */
    private fun pathDiskOf(path: String): String {
        try {
            val direct = java.nio.file.Path.of(path)
            if (java.nio.file.Files.isRegularFile(direct)) return direct.toString()
        } catch (_: Exception) {
            // Chemin non-chemin : résolution par les racines.
        }
        for (root in roots) {
            val candidate = root.resolve(path)
            if (java.nio.file.Files.isRegularFile(candidate)) return candidate.toString()
        }
        return path
    }

    /** Le fichier source d'un FQN (annuaire de noms — sous verrou compilation). */
    private fun locateSource(fqcn: String): java.nio.file.Path? = lockCompilation.withLock {
        (runCatching { environmentNames().findFqcn(fqcn) }.getOrNull()
            as? jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Source)?.file
    }

    /**
     * Le fichier SOURCE du projet d'un FQCN (CHANTIER I — documentLink) :
     * le pont public vers la localisation de l'annuaire — la cible d'un
     * `{@link Foo}` quand `Foo` vit dans les sources du projet. Null pour
     * un binaire (jar/jrt : le lien prend alors la forme
     * `jdt://decompiled/`) ou un type introuvable (pas de lien fabriqué).
     *
     * @param fqcn le nom entièrement qualifié en points.
     * @return le fichier `.java` déclarant, ou null.
     */
    public fun fileSourceOf(fqcn: String): java.nio.file.Path? = locateSource(fqcn)

    /** Le service de suppression hiérarchique (dépendances du moteur). */
    private fun serviceRemovalHierarchical(
        tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration,
        source: String,
        path: String,
    ): jo.codeide.lsp.java.codeactions.ServiceRemovalHierarchical =
        jo.codeide.lsp.java.codeactions.ServiceRemovalHierarchical(
            tree = tree,
            source = source,
            pathCurrent = pathDiskOf(path),
            resolve = { c, t -> resolveUnit(c, t, generateCode = false)?.tree },
            filesForWord = { word -> indexWordsSources().filesFor(word) },
            allSources = { scanAllSources() },
            locate = { fqcn -> locateSource(fqcn) },
        )

    /** L'énumération de TOUTES les sources des racines (balayage — chemin resolve, jamais la liste). */
    private fun scanAllSources(): List<java.nio.file.Path> {
        val files = ArrayList<java.nio.file.Path>()
        for (root in roots) {
            if (!java.nio.file.Files.isDirectory(root)) continue
            try {
                java.nio.file.Files.walk(root).use { stream ->
                    stream.filter { it.fileName?.toString()?.endsWith(".java") == true }.forEach { files.add(it) }
                }
            } catch (_: Exception) {
                // Racine illisible : écartée.
            }
        }
        return files.sorted()
    }

    /**
     * Le GRAPHE DES APPELANTS d'une clé de méthode (change signature,
     * V-D3) : le document courant (source DONNÉE — overlay) puis les
     * candidats de l'index de mots (texte disque) ; chaque site porte ses
     * ARGUMENTS (le rang supprimé s'y retouche) et sa plage.
     */
    private fun collectSitesCall(
        key: KeyUsages.Method,
        path: String,
        source: String,
        tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration,
        pathDisk: String,
    ): List<jo.codeide.lsp.java.codeactions.ServiceChangeSignature.SiteCall> {
        val sites = ArrayList<jo.codeide.lsp.java.codeactions.ServiceChangeSignature.SiteCall>()
        val current = jo.codeide.lsp.java.codeactions.ServiceChangeSignature.CollectorSitesCall(key, pathDisk, source)
        jo.codeide.lsp.java.internal.ReadAst.traverseResilient(tree, current)
        sites.addAll(current.sites)
        val disk = runCatching { java.nio.file.Path.of(pathDisk) }.getOrNull()
        for (file in indexWordsSources().filesFor(key.selector)) {
            if (disk != null && file == disk) continue // déjà servi (overlay)
            val text = try {
                file.toFile().readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = runCatching { resolveUnit(file.toString(), text, generateCode = false)?.tree }.getOrNull() ?: continue
            val collector = jo.codeide.lsp.java.codeactions.ServiceChangeSignature.CollectorSitesCall(key, file.toString(), text)
            jo.codeide.lsp.java.internal.ReadAst.traverseResilient(treeFile, collector)
            sites.addAll(collector.sites)
        }
        return sites
    }

    // ------------------------------------------------------------------ //
    // Vague V-D tranche 3 — renommage de RESSOURCE (G-028)
    // ------------------------------------------------------------------ //

    /** Le service de renommage de ressources (paresseux — contrat actif seul). */
    private var serviceRenameResources: jo.codeide.lsp.java.rename.RenameResources? = null

    /** Le service de renommage de ressources (null hors contrat Android actif). */
    private fun renameResources(): jo.codeide.lsp.java.rename.RenameResources? = lockServices.withLock {
        serviceRenameResources ?: runCatching {
            val contract = projectAndroid ?: return@runCatching null
            if (!contract.active) return@runCatching null
            jo.codeide.lsp.java.rename.RenameResources(
                roots = roots,
                indexWords = indexWordsSources(),
                resolve = { c, t -> resolveUnit(c, t, generateCode = false)?.tree },
                repository = repositoryResources ?: return@runCatching null,
                namespace = contract.namespace,
                directoriesRes = contract.directoriesRes,
            )
        }.getOrNull()?.also { serviceRenameResources = it }
    }

    /**
     * La RESSOURCE au caret (vague V-D3 — écart G-028) : un champ de
     * classe light `R$&lt;type&gt;` — le type R, le nom, le jeton et le
     * motif de refus honnête (« fichier » — ressource-fichier, le nom vit
     * dans le nom du fichier ; « styleable » — attribut d'un
     * declare-styleable).
     *
     * @param chemin le chemin logique du document Java.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset le caret (sur le segment `<nom>` de `R.<type>.<nom>`).
     * @return la cible, ou null (caret hors référence de ressource du
     *   module / contrat inactif).
     */
    public fun targetResourceA(path: String, source: String, offset: Int): jo.codeide.lsp.java.rename.RenameResources.TargetResource? {
        if (!modePlein()) return null
        return renameResources()?.target(path, source, offset)
    }

    /**
     * Les éditions du RENOMMAGE DE RESSOURCE (G-028 — propagation code +
     * XML) : chaque référence `R.&lt;type&gt;.&lt;nom&gt;` du code Java et
     * chaque occurrence XML (déclaration `name=`, références `@&lt;type&gt;/`,
     * `@+&lt;type&gt;/`, `?&lt;type&gt;/`, expressions de data binding).
     *
     * @param chemin le chemin logique du document Java.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset le caret (sur le nom de la ressource).
     * @param nouveauNom le nouveau nom.
     * @return les éditions par fichier DISQUE (vide = refus honnête /
     *   contrat inactif).
     */
    public fun renameResource(
        path: String,
        source: String,
        offset: Int,
        newName: String,
    ): Map<String, List<jo.codeide.lsp.java.tools.EditText>> {
        if (!modePlein()) return emptyMap()
        return renameResources()?.edits(path, source, offset, newName) ?: emptyMap()
    }

    /**
     * Les COLLISIONS typées du renommage de ressource (identifiant
     * invalide, nom déjà pris du même type — le référentiel est la source
     * de vérité).
     *
     * @param chemin le chemin logique du document Java.
     * @param source le texte Java complet.
     * @param offset le caret.
     * @param nouveauNom le nouveau nom proposé.
     * @return les collisions (vide = renommage sûr).
     */
    public fun conflictsResource(
        path: String,
        source: String,
        offset: Int,
        newName: String,
    ): List<ConflictRename> {
        if (!modePlein()) return emptyList()
        return renameResources()?.conflicts(path, source, offset, newName) ?: emptyList()
    }

    /**
     * La RESSOURCE au caret D'UN DOCUMENT XML (complément de catalogue —
     * ADR 0032, « rename depuis un XML ») : la DÉCLARATION `name="…"` des
     * values ou le SEGMENT `&lt;nom&gt;` d'une RÉFÉRENCE `@&lt;type&gt;/…`,
     * `@+&lt;type&gt;/…`, `?&lt;type&gt;/…`, `R.&lt;type&gt;.&lt;nom&gt;`
     * (data binding) — les mêmes refus honnêtes que depuis le code Java.
     *
     * @param chemin le chemin DISQUE du document XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset le caret.
     * @return la cible, ou null (caret hors ressource / contrat inactif /
     *   fichier hors dossiers res).
     */
    public fun targetResourceXmlA(
        path: String,
        text: String,
        offset: Int,
    ): jo.codeide.lsp.java.rename.RenameResources.TargetResource? {
        if (!modePlein()) return null
        return renameResources()?.targetXml(java.nio.file.Path.of(path), text, offset)
    }

    /**
     * Les éditions du renommage de ressource DEPUIS UN DOCUMENT XML (ADR
     * 0032) : la MÊME propagation que depuis le code Java (code Java par
     * bindings + XML du module), le document XML courant servi depuis son
     * tampon OUVERT.
     *
     * @param chemin le chemin DISQUE du document XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset le caret (sur le nom de la ressource).
     * @param nouveauNom le nouveau nom.
     * @return les éditions par fichier DISQUE (vide = refus honnête /
     *   contrat inactif).
     */
    public fun renameResourceXml(
        path: String,
        text: String,
        offset: Int,
        newName: String,
    ): Map<String, List<jo.codeide.lsp.java.tools.EditText>> {
        if (!modePlein()) return emptyMap()
        return renameResources()?.editsXml(java.nio.file.Path.of(path), text, offset, newName) ?: emptyMap()
    }

    /**
     * Les COLLISIONS typées du renommage DEPUIS UN DOCUMENT XML (le
     * référentiel reste la source de vérité).
     *
     * @param chemin le chemin DISQUE du document XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset le caret.
     * @param nouveauNom le nouveau nom proposé.
     * @return les collisions (vide = renommage sûr).
     */
    public fun conflictsResourceXml(
        path: String,
        text: String,
        offset: Int,
        newName: String,
    ): List<ConflictRename> {
        if (!modePlein()) return emptyList()
        return renameResources()?.conflictsXml(java.nio.file.Path.of(path), text, offset, newName) ?: emptyList()
    }

    /**
     * L'annuaire du classpath du moteur (CHANTIER B — 14/11/2026) : le
     * pont public vers l'annuaire de l'environnement de noms (jars, jrt,
     * synthétiques), pour la recherche de symboles bibliothèques
     * (`workspace/symbol`). L'appel peut construire l'annuaire au
     * PREMIER usage (coût froid assumé une fois — le même que la
     * complétion de type) ; un moteur disposé rend null (honnête).
     *
     * @return l'annuaire vivant, ou null (environnement libéré).
     */
    public fun registryPublic(): jo.codeide.lsp.java.classpath.RegistryClasspath? {
        return lockCompilation.withLock {
            runCatching { environmentNames().registry }.getOrNull()
        }
    }

    /**
     * Les éditions d'ORGANISATION des imports (vague V-D — ADR 0027 :
     * exposer organizeImports, l'API moteur existante M3) : le bloc trié
     * remplace la plage du bloc existant (ou s'insère à l'ancre).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet (tampon ouvert).
     * @return l'édition unique, ou null (régime instantané / imparsable /
     *   aucune proposition).
     */
    public fun organizeImportsEdits(path: String, source: String): List<jo.codeide.lsp.java.tools.EditText>? {
        val proposal = organizeImports(path, source) ?: return null
        val edit = jo.codeide.lsp.java.tools.EditText(
            proposal.startReplacement,
            proposal.endReplacement - proposal.startReplacement,
            proposal.bloc,
        )
        return listOf(edit)
    }

    /**
     * Indices inlay de l'unité (étage N3 — cahier fiches 002/003/030) :
     * paramètres « nom: » aux sites d'appel de méthodes SOURCE, types « : T »
     * des `var` et des paramètres lambda implicites, frontières de
     * chaînage multi-lignes. Liste DÉLIBÉRÉMENT non triée (paramètres avant
     * types — contrat fiche 003) ; AUCUN filtrage par plage (responsabilité
     * de l'éditeur).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @return les indices de l'unité (vide en régime instantané).
     */
    public fun inlayHints(path: String, source: String): List<IndexInlay> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud — la résolution se
        // verrouille seule, la lecture des indices est libre.
        if (!modePlein()) return emptyList()
        val unit = resolveUnit(path, source, generateCode = false) ?: return emptyList()
        return ServiceInlay.indices(unit.tree, source)
    }

    /**
     * Aide de signature au caret (fiche 015, étendue N3 — cahier fiche
     * 023) : même chaîne de service que [hoverAt], puis — si le texte
     * vivant est cassé — le « niveau 4 » : variantes réparées résolues une
     * à une jusqu'à ce qu'un appel couvre le caret (garde absolue : hors
     * appel, null — jamais rien d'inventé hors d'une liste d'arguments). Le
     * résolu arrive en tête des signatures, puis les surcharges du
     * sélecteur (binaires comprises) ; le paramètre actif compte les
     * virgules de séparation hors littéraux.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return l'aide de signature, ou null si aucun appel ne couvre l'offset.
     */
    public fun signatureHelp(path: String, source: String, offset: Int): AideSignature? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, lecture libre —
        // les variantes réparées du niveau 4 reprennent le verrou par passe.
        if (!modePlein()) return null
        val target = resolveForOffset(path, source, offset)
        if (target != null) {
            val aide = AideSignatures.aide(target.tree, target.sourceTree, target.position)
            if (aide != null && aide.signatures.isNotEmpty()) return aide
        }
        // Niveau 4 (fiche 023) : texte vivant cassé — variantes réparées,
        // la première qui résout un appel couvrant le caret gagne.
        for (variant in AideSignatures.variantsReparees(source, offset)) {
            val response = lockCompilation.withLock { pontEcj().resolve(unit(path, variant), false) }
            val aide = response.tree?.let { AideSignatures.aide(it, variant, offset) }
            if (aide != null && aide.signatures.isNotEmpty()) return aide
        }
        return null
    }

    /**
     * Complétion au caret : MEMBRES du récepteur résolu dans le régime
     * plein (`recepteur.prefixe`), sinon inventaire du fichier courant +
     * mots-clés (complétion instantanée, fiche 028). Ne rend JAMAIS null —
     * une liste, éventuellement vide, est toujours rendue (honnêteté
     * protocolaire).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java (null ou vide toléré).
     * @param offset la position du caret.
     * @return les items de complétion.
     */
    public fun complete(path: String, source: String?, offset: Int): List<ItemCompletion> {
        return completer(path, source, offset).items
    }

    /**
     * Complétion RICHE au caret (étage N2 — fiches 007/008/035/043/044) :
     * le pipeline complet — analyse de contexte (sonde à chaud puis source
     * marquée), collecte par genre, filtrage gradué (le préfixe domine,
     * bonus −200), chaîne de peseurs D8, gel des têtes et plafond honnête
     * de 120 items (total réel communiqué).
     *
     * En régime instantané (fiche 028), le service rend la complétion du
     * fichier courant (champs/méthodes/locales/mots-clés filtrés par
     * préfixe) — le repli est natif, jamais une levée.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java (null ou vide toléré).
     * @param offset la position du caret.
     * @return la réponse (items + total disponible + genre) — jamais nulle.
     */
    public fun completer(path: String, source: String?, offset: Int): ResponseCompletion {
        // Périmètre MODULE (V-F2) : la complétion CHAUDE (sonde à chaud sur
        // l'arbre du cache) ne prend PAS le verrou de compilation — c'est
        // le chemin de frappe : il ne se met jamais derrière la diagnose
        // d'un autre fichier. Seuls la sonde de régime (init de
        // l'environnement) et les chemins FROIDS (résolution marquée,
        // complétion instantanée) le reprennent, par leurs lambdas.
        if (source.isNullOrEmpty()) return ResponseCompletion(emptyList(), 0, jo.codeide.lsp.java.completion.KindContext.UNKNOWN)
        if (!modePlein()) {
            val items = lockCompilation.withLock {
                ModeSnapshot.completionSnapshot(pontEcj(), unit(path, source), source, offset)
            }
            return ResponseCompletion(items, items.size, jo.codeide.lsp.java.completion.KindContext.NAME)
        }
        return serviceCompletion().completer(path, source, offset)
    }

    /**
     * COMPLÉTION D'INSTRUCTION (vague V-C3 — ADR 0026 (c), le geste
     * Ctrl+Shift+Enter de la référence) : équilibre l'instruction en cours
     * au caret — referme le littéral ouvert, referme les listes ouvertes,
     * termine par `;` (ou ouvre le bloc d'un mot-clé de contrôle) — et rend
     * l'édition à appliquer AVEC la position du caret après édition.
     *
     * PUREMENT LEXICALE (réutilise la référence d'équilibrage d'
     * [jo.codeide.lsp.java.signature.AideSignatures], v1.1.6 C2) : aucun
     * ecj, aucun verrou, servie dans TOUS les régimes (plein comme
     * instantané). Rien à compléter → null honnête (I9 adjacente : une
     * édition VIDE ne voyage jamais).
     *
     * @param chemin chemin logique du document (journalier — le calcul est lexical).
     * @param source le texte Java (null/vide : null).
     * @param offset la position du caret.
     * @return l'édition + le caret d'arrivée, ou null si rien à compléter.
     */
    public fun completerInstruction(
        path: String,
        source: String?,
        offset: Int,
    ): jo.codeide.lsp.java.signature.EditInstruction? {
        if (source.isNullOrEmpty()) return null
        return jo.codeide.lsp.java.signature.AideSignatures.completerInstruction(source, offset)
    }

    /**
     * Réinitialise le GEL des têtes de complétion (banc de qualité ADR 0016 :
     * le corpus mesure la QUALITÉ DE LA CHAÎNE par position — chaque
     * position est un scénario INDÉPENDANT, pas une frappe successive d'une
     * même ancre ; le contrat « zéro saut de liste » reste mesuré par la
     * SUCCESION de frappe dédiée). Hors banc : ne pas appeler — le gel est
     * la stabilité de la popup en session.
     */
    public fun resetFrozenCompletion() {
        lockServices.withLock {
            serviceCompletion?.resetFrozen()
        }
    }

    /**
     * Note la SÉLECTION d'un item de complétion dans le compteur d'usage
     * OPT-IN (V-C3 — ADR 0026 (g) : statistiques locales, fenêtre glissante,
     * peseur D9). Sans compteur posé à la construction (défaut — vie privée),
     * l'appel est une NO-OP honnête.
     *
     * @param libelle le libellé choisi par l'utilisateur.
     */
    public fun noterSelectionCompletion(label: String) {
        counterUsage?.increment(label)
    }

    /**
     * Chaîne de service à trois niveaux (fiche 015) :
     * (1) arbre focalisé — double garde : contenu identique + offset DANS le
     * corps hôte (jamais hors du corps hôte) ;
     * (2) arbre réel du parseCache (offset translaté si réduction) ;
     * (3) résolution fraîche (réduction SourceFocuser au-delà du seuil),
     * qui REMPLIT le cache sans compter comme un hit.
     */
    private fun resolveForOffset(path: String, source: String, offset: Int): TargetRead? {
        val state = statesFast[path]
        if (state?.treeFocalise != null && state.source == source && state.bodyHost != null && state.bodyHost!!.contains(offset)) {
            counterFastResolve.incrementAndGet()
            return TargetRead(state.treeFocalise!!.tree, offset, state.treeFocalise!!.source) { p -> p }
        }
        val entry = cacheParse.obtain(path, source)
        if (entry != null) {
            counterCachedResolve.incrementAndGet()
            val position = entry.focused?.mapBefore(offset) ?: offset
            val sourceTree = entry.focused?.source() ?: source
            val remap: (Int) -> Int = entry.focused?.let { f -> { p -> f.mapBack(p) } } ?: { p -> p }
            return TargetRead(entry.unit.tree, position, sourceTree, remap)
        }
        val focused = SourceFocus.focusAndMap(source, offset)
        val response = lockCompilation.withLock { pontEcj().resolve(unit(path, focused.source()), generateCode = false) }
        val unitResolved = UnitResolved(response.tree, path, focused.source(), generateCode = false)
        cacheParse.ranger(
            path,
            source,
            unitResolved,
            generateCode = false,
            focused = if (focused.source().length != source.length) focused else null,
        )
        val remap: (Int) -> Int = { p -> focused.mapBack(p) }
        return TargetRead(response.tree, focused.offset(), focused.source(), remap)
    }

    /**
     * Cible de lecture : arbre + position d'interrogation + source dans le
     * système de l'arbre + traduction inverse réduite → ORIGINALE
     * (identité quand la résolution n'a pas réduit la source — fiche 062 :
     * les plages rendues au client vivent TOUJOURS en coordonnées
     * originales).
     */
    private class TargetRead(
        val tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration?,
        val position: Int,
        val sourceTree: String,
        val remap: (Int) -> Int,
    )

    // ------------------------------------------------------------------ //
    // Requêtes d'index (fiche 032) — filtre « $ » sur les trois surfaces
    // ------------------------------------------------------------------ //

    /**
     * Types par préfixe de nom simple (fiche 032) : les FQCN binaires bruts
     * avec `$` ne doivent JAMAIS atteindre le client — le filtre s'applique
     * en AVAL de l'index, même contre un index imparfait.
     */
    public fun findTypesByPrefix(prefix: String, limit: Int): List<String> {
        val index = indexNames ?: return emptyList()
        return index.namesPerPrefix(prefix, limit)
            .flatMap { name -> index.fqnsForSimpleName(name) }
            .filter { fqcn -> !fqcn.contains('$') }
            .distinct()
            .take(limit)
    }

    /**
     * FQCN importables pour un nom simple (fiche 032) — filtre `$ » appliqué.
     */
    public fun fqnsForSimpleName(name: String): List<String> {
        val index = indexNames ?: return emptyList()
        return index.fqnsForSimpleName(name).filter { fqcn -> !fqcn.contains('$') }
    }

    /**
     * Types d'un paquet pour la complétion d'import (fiche 032) : le type de
     * premier niveau reste proposé, les imbriquées brutes jamais.
     */
    public fun typesInPkg(pkg: String): List<String> {
        val index = indexNames ?: return emptyList()
        return index.typesInPkg(pkg).filter { fqcn -> !fqcn.contains('$') }
    }

    // ------------------------------------------------------------------ //
    // Étage N7 — confort éditeur : formatage, pliage, imports, hiérarchies
    // ------------------------------------------------------------------ //

    /**
     * Formate la source entière (étage N7 — cahier fiches 016/017).
     *
     * Le formateur est une fonction PURE du texte (clean-room Kotlin — le
     * jar ecj patché n'embarque pas le formateur JDT) : aucune résolution,
     * aucune dépendance au classpath — exécutable tel quel sur Android/ART.
     *
     * @param source le texte Java complet.
     * @param style le style de formatage (Eclipse par défaut).
     * @return le texte formaté, ou null si imparsable (jamais mutilé).
     */
    public fun format(source: String, style: StyleFormatting = StyleFormatting.ECLIPSE): String? =
        FormatterSource(compliance, style).format(source)

    /**
     * Formate la PLAGE demandée (fiche 016) — le résultat égale
     * l'application des éditions de [editionsFormatagePlage].
     *
     * @param source le texte Java complet.
     * @param debut le début de la plage.
     * @param longueur la longueur de la plage (0 → source inchangée).
     * @param style le style de formatage.
     * @return le texte résultat, ou null si imparsable.
     */
    public fun formatRange(
        source: String,
        start: Int,
        length: Int,
        style: StyleFormatting = StyleFormatting.ECLIPSE,
    ): String? = FormatterSource(compliance, style).formatRange(source, start, length)

    /**
     * Éditions de formatage de la PLAGE (fiche 016) : confinées à la plage,
     * ordre croissant, disjointes ; liste VIDE pour une plage vide (jamais
     * null) ; null pour une source imparsable.
     *
     * @param source le texte Java complet.
     * @param debut le début de la plage.
     * @param longueur la longueur de la plage.
     * @param style le style de formatage.
     * @return les éditions, une liste vide, ou null.
     */
    public fun editsFormattingRange(
        source: String,
        start: Int,
        length: Int,
        style: StyleFormatting = StyleFormatting.ECLIPSE,
    ): List<EditText>? = FormatterSource(compliance, style).editsRange(source, start, length)

    /**
     * Régions de pliage de l'unité (étage N7 — cahier fiches 011/052) :
     * fonction PURE du texte — le pliage ne dépend d'aucune résolution de
     * type (moteur vide au cahier).
     *
     * @param source le texte Java complet.
     * @return les régions en offsets (ordre du document).
     */
    public fun plis(source: String): List<Pli> = ServiceFolding.plis(source)

    /**
     * Organise les imports de l'unité (étage N7 — cahier fiche 022) :
     * identification par BINDINGS, exemptions (java.lang, même paquet,
     * on-demand), bloc trié, plage de remplacement.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @return la proposition, ou null (régime instantané / imparsable).
     */
    public fun organizeImports(path: String, source: String): ProposalImports? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud — la résolution se
        // verrouille seule, l'organisation est une lecture d'arbre.
        if (!modePlein()) return null
        val tree = resolveUnit(path, source, generateCode = false)?.tree ?: return null
        return OrganizerImports.organize(tree, source)
    }

    /**
     * Type au caret dans la hiérarchie (étage N7 — cahier fiche 018) :
     * référence ou déclaration, localisée dans les SOURCES du projet —
     * jamais d'URI factice pour un binaire (règle D3).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @return la cible, ou null.
     */
    public fun typeAuCaret(path: String, source: String, offset: Int): TargetTypeHierarchy? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre.
        if (!modePlein()) return null
        return serviceHierarchies().typeAuCaret(path, source, offset)
    }

    /**
     * Supertypes DIRECTS du type au caret (fiche 018) : superclasse et
     * interfaces, localisées dans les sources du projet.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré du type).
     * @return les supertypes directs (binaires écartés).
     */
    public fun supertypesDirects(path: String, source: String, offset: Int): List<TargetTypeHierarchy> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud.
        if (!modePlein()) return emptyList()
        return serviceHierarchies().supertypesDirects(path, source, offset)
    }

    /**
     * Sous-types du type au caret (fiche 018) : balayage des racines
     * sources du projet (balayage froid — l'index CIDX arrive en N4).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré du type).
     * @return les sous-types localisés.
     */
    public fun subTypes(path: String, source: String, offset: Int): List<TargetTypeHierarchy> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre.
        if (!modePlein()) return emptyList()
        return serviceHierarchies().subTypes(path, source, offset)
    }

    /**
     * Méthode au caret (fiche 018) : l'appel résolu vers sa déclaration,
     * ou la déclaration elle-même — localisée dans les sources projet.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @return la cible, ou null.
     */
    public fun methodAuCaret(path: String, source: String, offset: Int): TargetMethodHierarchy? {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud.
        if (!modePlein()) return null
        return serviceHierarchies().methodAuCaret(path, source, offset)
    }

    /**
     * Appels ENTRANTS de la méthode au caret (fiche 018) : balayage des
     * racines, groupés par méthode appelante (une entrée, sites multiples).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré de la méthode).
     * @return les appelants entrants (vide sans méthode au caret).
     */
    public fun callsIncoming(path: String, source: String, offset: Int): List<CallerIncoming> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud, balayage libre.
        if (!modePlein()) return emptyList()
        return serviceHierarchies().callsIncoming(path, source, offset)
    }

    /**
     * Appels OUTANTS de la méthode au caret (fiche 018) : résolus vers des
     * déclarations SOURCE du projet — cibles binaires écartées (règle D3).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré de la méthode).
     * @return les cibles sortantes avec leurs sites.
     */
    public fun callsOutgoing(path: String, source: String, offset: Int): List<TargetOutgoing> {
        // Périmètre MODULE (V-F2) : prologue : sonde de régime sans verrou à chaud.
        if (!modePlein()) return emptyList()
        return serviceHierarchies().callsOutgoing(path, source, offset)
    }

    // ------------------------------------------------------------------ //
    // Invalidations et cycle de vie
    // ------------------------------------------------------------------ //

    /**
     * Invalide les entrées du cache de parse d'un chemin (didChange : le
     * flux LSP invalide le cache à chaque édition du document).
     *
     * @param chemin le chemin du document édité.
     */
    public fun invalidateParseCache(path: String) {
        // Périmètre FEUILLE (V-F2) : le cache de parse porte son propre
        // verrou interne (méthodes @Synchronized) — pas de verrou de
        // compilation ici (didChange ne se met jamais derrière une
        // résolution en vol).
        cacheParse.invalidate(path)
    }

    /**
     * Invalide le cache de présence source (événement Created d'un `.java`
     * observé — fiche 006 : la nouvelle classe devient visible immédiatement)
     * ET l'index de mots des sources (étage N4 : les fichiers créés ou
     * disparus deviennent candidats — la reconstruction est froide et
     * paresseuse, à la prochaine requête d'usages).
     */
    public fun invalidateSourcePresence() {
        lockCompilation.withLock {
            environmentNames().cachePresence.invalidate()
        }
        indexWordsSourcesPresent()?.invalidate()
    }

    /**
     * Libère le moteur : caches vidés, environnement disposé. Le moteur
     * reste utilisable (l'environnement se reconstruit paresseusement) —
     * les entrées suivantes construisent des arbres distincts.
     */
    public fun dispose() {
        lockCompilation.withLock {
            cacheParse.clear()
            statesFast.clear()
            environment?.dispose()
            environment = null
            pont = null
        }
    }

    /** Nombre d'entrées du cache de parse (sonde des tests du cahier). */
    public fun parseCacheSize(): Int = cacheParse.taille()

    /**
     * Le total des coûts ESTIMÉS du cache de parse (sonde V-F3 — budget
     * d'octets observable par le banc mémoire).
     */
    public fun parseCacheBytesEstimated(): Long = cacheParse.bytesEstimated()

    /**
     * Le shim `onTrimMemory` (vague V-F3 — ADR 0029 phase 3, exécution de
     * l'ADR 0011 point 5) : l'hôte Android relaie ici le signal de
     * `ComponentCallbacks2.onTrimMemory(level)` avec le MÊME ENTIER (les
     * valeurs de [NiveauxPressionMemoire] sont celles de la plateforme).
     *
     * Politique CUMULATIVE (documentée, jamais d'exception — un niveau
     * inconnu prend le traitement le plus doux) :
     *
     *  - **RUNNING_\*** (5/10/15) et **UI_HIDDEN** (20) : le cache de
     *    PARSE seul part (les arbres résolus — le morceau le plus lourd,
     *    reconstruit paresseusement) ; le MÉMO de diagnose reste (la
     *    frappe reste servie au chemin chaud) — aucune prise du verrou de
     *    compilation (périmètre FEUILLE) ;
     *  - **BACKGROUND** (40) / **MODERATE** (60) : en plus, les MÉMOS de
     *    diagnose et les NÉGATIFS de localisation partent (les positifs
     *    gardent leurs handles ouverts) ;
     *  - **COMPLETE** (80) : libération INTÉGRALE — [dispose] sous le
     *    verrou de compilation (drainage des calculs en vol), le moteur
     *    reste utilisable (reconstruction paresseuse, contrat dispose).
     *
     * L'environnement de noms n'est JAMAIS CONSTRUIT par ce chemin (la
     * référence volatile est lue, pas résolue) : un signal de pression
     * mémoire ne paie jamais jrt/jars.
     *
     * @param niveau le niveau reçu (miroir ComponentCallbacks2).
     * @return le rapport CHIFFRÉ de ce qui a été libéré (journalisable).
     */
    public fun pressureMemory(level: Int): ReportPressureMemory {
        if (ONTRIM_DISABLED) return ReportPressureMemory.nothing(level)
        // Premier plan / interface cachée : les arbres résolus seuls.
        if (level < LevelsPressureMemory.BACKGROUND) {
            val released = cacheParse.clear()
            return ReportPressureMemory(level, released, 0, 0, false)
        }
        // Arrière-plan : + mémos de diagnose + négatifs de localisation.
        if (level < LevelsPressureMemory.COMPLETE) {
            val parse = cacheParse.clear()
            val memos = statesFast.size
            statesFast.clear()
            // La référence volatile sans verrou : on ne CONSTRUIT jamais
            // l'environnement sur un signal mémoire (le trim ne paie pas
            // jrt) ; les caches trimés sont de périmètre FEUILLE.
            val negative = environment?.cacheLocation?.evictNegative() ?: 0
            return ReportPressureMemory(level, parse, memos, negative, false)
        }
        // Le système va tuer : tout (drainage par le verrou de compilation).
        val parse = cacheParse.taille()
        dispose()
        return ReportPressureMemory(level, parse, 0, 0, true)
    }

    /** Nombre de diagnostiques COMPLETS depuis la naissance (fiche 014). */
    public val fullDiagnoseCount: Int
        get() = counterFullDiagnose.get()

    /** Nombre de diagnostiques RAPIDES et mémos depuis la naissance (fiche 014). */
    public val fastDiagnoseHits: Int
        get() = counterFastDiagnose.get()

    /** Nombre de services par l'arbre FOCALISÉ depuis la naissance (fiche 015). */
    public val fastResolveHits: Int
        get() = counterFastResolve.get()

    /** Nombre de services par l'arbre RÉEL du cache de parse (fiche 015). */
    public val cachedResolveHits: Int
        get() = counterCachedResolve.get()

    /** Nombre de passes PRIORITAIRES depuis la naissance (sonde V-F4). */
    public val priorityDiagnoseCount: Int
        get() = counterPriority.get()

    // ------------------------------------------------------------------ //
    // Internes
    // ------------------------------------------------------------------ //

    /**
     * Sonde de régime PLEIN sans verrou à chaud (V-F2) : la référence
     * [environnement] est volatile — une fois l'environnement construit, la
     * sonde ne prend AUCUN verrou (`plateformeResolvable` ne lit que des
     * états sûrs : phases de l'annuaire sous leur verrou, jrt immuable) ;
     * seuls le PREMIER appel (construction) et un environnement en cours
     * de libération reprennent le verrou de compilation. C'est la clef du
     * chemin de frappe : le prologue de complétion/hover ne se met jamais
     * derrière une résolution en vol.
     */
    private fun modePlein(): Boolean {
        val env = environment
        if (env != null) {
            return try {
                env.plateformeResolvable()
            } catch (_: Exception) {
                // Environnement en cours de libération : décision sous verrou
                // (reconstruction paresseuse ou repli honnête instantané).
                lockCompilation.withLock {
                    runCatching { environmentNames().plateformeResolvable() }.getOrDefault(false)
                }
            }
        }
        return lockCompilation.withLock {
            runCatching { environmentNames().plateformeResolvable() }.getOrDefault(false)
        }
    }

    /** Sonde interne de plateforme (sous verrou de compilation). */
    private fun isLikelyUsableInternal(): Boolean = environmentNames().plateformeResolvable()

    /** Service de hiérarchies (paresseux — racines + résolution + annuaire). */
    private fun serviceHierarchies(): ServiceHierarchies = lockServices.withLock {
        serviceHierarchies ?: ServiceHierarchies(
            roots = roots,
            resolve = { path, source -> resolveUnit(path, source, generateCode = false)?.tree },
            locate = { fqcn -> lockCompilation.withLock { runCatching { environmentNames().findFqcn(fqcn) }.getOrNull() } },
            enumererFiles = { indexWordsSources().files() },
        ).also { serviceHierarchies = it }
    }

    /** Index de mots des sources (paresseux — construction froide unique). */
    private fun indexWordsSources(): IndexWordsSources = lockServices.withLock {
        indexWordsSources ?: IndexWordsSources(roots).also { indexWordsSources = it }
    }

    /** L'index de mots S'IL existe déjà (sans forcer sa construction). */
    private fun indexWordsSourcesPresent(): IndexWordsSources? = lockServices.withLock { indexWordsSources }

    /** Routeur de navigation (paresseux — résolution + annuaire + hiérarchies). */
    private fun serviceNavigation(): ServiceNavigation = lockServices.withLock {
        serviceNavigation ?: ServiceNavigation(
            resolve = { path, source -> resolveUnit(path, source, generateCode = false)?.tree },
            locate = { fqcn -> lockCompilation.withLock { runCatching { environmentNames().findFqcn(fqcn) }.getOrNull() } },
            subTypesOfFqn = { fqn -> serviceHierarchies().subTypesOfFqn(fqn) },
            targetFieldSynthetic = { fqcnDeclaring, field ->
                fabriqueLegere?.targetField(fqcnDeclaring, field)
            },
        ).also { serviceNavigation = it }
    }

    /** Service de décompilation (paresseux — environnement + home JDK). */
    private fun serviceDecompilation(): ServiceDecompilation = lockServices.withLock {
        serviceDecompilation ?: ServiceDecompilation(
            environment = { environmentNames() },
            jdkHomeExplicit = jdkHome,
        ).also { serviceDecompilation = it }
    }

    /** Service de sélection (paresseux — résolution de la source complète). */
    private fun serviceSelection(): ServiceSelection = lockServices.withLock {
        serviceSelection ?: ServiceSelection(
            resolve = { path, source -> resolveUnit(path, source, generateCode = false)?.tree },
        ).also { serviceSelection = it }
    }

    /** Exécuteur de requêtes d'usages (paresseux — index + résolution). */
    private fun serviceUsages(): ServiceUsages = lockServices.withLock {
        serviceUsages ?: ServiceUsages(
            roots = roots,
            indexWords = indexWordsSources(),
            resolve = { path, source -> resolveUnit(path, source, generateCode = false)?.tree },
            isCut = { tokenEpoch.isCancelled() },
        ).also { serviceUsages = it }
    }

    /** Moteur de renommage par phases (paresseux — index + résolution + diagnose + annuaire). */
    private fun engineRename(): EngineRename = lockServices.withLock {
        engineRename ?: EngineRename(
            roots = roots,
            indexWords = indexWordsSources(),
            resolve = { path, source -> resolveUnit(path, source, generateCode = false)?.tree },
            diagnose = { path, source -> diagnose(path, source) },
            locate = { fqcn ->
                lockCompilation.withLock {
                    (runCatching { environmentNames().findFqcn(fqcn) }.getOrNull()
                        as? jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Source)?.file
                }
            },
        ).also { engineRename = it }
    }

    /** Service de code actions v2 (paresseux — correcteurs texte + index des noms). */
    private fun serviceActionsCode(): jo.codeide.lsp.java.codeactions.ServiceActionsCode = lockServices.withLock {
        serviceActionsCode ?: jo.codeide.lsp.java.codeactions.ServiceActionsCode(engine = this)
            .also { serviceActionsCode = it }
    }

    /**
     * Remappe une cible vers la source ORIGINALE quand elle vit dans le
     * document courant (les plages de l'unité courante sont calculées sur
     * la source de l'arbre — potentiellement réduite, fiche 062) ; les
     * cibles PROJET et BINAIRE vivent dans LEUR source (disque / URI
     * synthétique) : identité.
     */
    private fun remapperCurrent(target: TargetNavigation, remap: (Int) -> Int): TargetNavigation {
        if (target.kind != jo.codeide.lsp.java.navigation.KindTarget.SOURCE_CURRENT) return target
        return target.copy(range = TextRange(remap(target.range.startOffset), remap(target.range.endOffset)))
    }

    /** Environnement de noms paresseux (jrt + jars ouverts au premier usage) — à n'appeler QUE sous [verrouCompilation]. */
    private fun environmentNames(): EnvironmentNames {
        environment?.let { return it }
        val providers = listOfNotNull(fabriqueLegere, declarationsKotlin)
        val env = EnvironmentNames(roots, jars, jdkHome, providers)
        environment = env
        return env
    }

    /** Pont ecj paresseux — à n'appeler QUE sous [verrouCompilation]. */
    private fun pontEcj(): PontEcj {
        pont?.let { return it }
        val pont = PontEcj(environmentNames(), compliance)
        this.pont = pont
        return pont
    }

    /** Service de complétion paresseux (étage N2 — V-C3 : ressources, index, stats). */
    private fun serviceCompletion(): ServiceCompletion = lockServices.withLock {
        serviceCompletion ?: ServiceCompletion(
            pontProvider = { lockCompilation.withLock { pontEcj() } },
            environmentProvider = { lockCompilation.withLock { environmentNames() } },
            treeOriginal = { path, source -> treeOriginal(path, source) },
            chainPersonnalisee = chainCompletion,
            isCut = { tokenEpoch.isCancelled() },
            resourcesProvider = { repositoryResources },
            indexProvider = { indexNames },
            counter = counterUsage,
        ).also { serviceCompletion = it }
    }

    /**
     * Arbre résolu de la source ORIGINALE (cache de parse puis résolution
     * fraîche) — la sonde à chaud de la complétion y lit les récepteurs.
     */
    private fun treeOriginal(path: String, source: String): org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration? {
        val existing = cacheParse.obtain(path, source)
        if (existing != null) return existing.unit.tree
        // Périmètre MODULE (V-F2) : le HIT est sans verrou (chemin chaud de
        // la complétion) ; seul le MISS reprend le verrou de compilation.
        val response = lockCompilation.withLock { pontEcj().resolve(unit(path, source), generateCode = false) }
        val unitResolved = UnitResolved(response.tree, path, source, generateCode = false)
        cacheParse.ranger(path, source, unitResolved, generateCode = false, focused = null)
        return response.tree
    }

    /** Unité de compilation en mémoire. */
    private fun unit(path: String, source: String): ICompilationUnit =
        UnitsSource.EnMemory(path, source)

    /**
     * Les dépendances disque d'une passe, empreintées (P8 — fraîcheur du
     * mémo) : chaque fichier source servi par l'environnement de noms pendant
     * la fenêtre de pistage est empreinté par STAT (mtime+taille — coût
     * microseconde, cf. [DiagnoseRapide.empreinteFichier]) — le mémo ne sera
     * servi que si TOUTES ces empreintes restent valables (voir
     * [DiagnoseRapide.Etat.dependancesInchangees]).
     *
     * @param piste l'ensemble des fichiers consignés par la passe.
     * @return la carte chemin → empreinte (vide si la passe n'a rien lu).
     */
    private fun fingerprints(track: MutableSet<java.nio.file.Path>): Map<java.nio.file.Path, String> =
        track.associateWith { DiagnoseFast.fingerprintFile(it) ?: "" }

    /**
     * Les signaux analytiques HORS CORPS d'un diagnose complet (vague V-A,
     * ADR 0025) : les familles UNUSED (import, membre privé) hors de tout
     * corps de méthode — la SOURCE DE PORTAGE persistante des passes
     * rapides suivantes ([DiagnoseRapide.Etat.analytiquesHorsCorps]). Les
     * signaux DANS un corps ne portent pas (recalculés frais ou portés par
     * [DiagnoseRapide.portables] selon le corps).
     *
     * @param diagnostics le résultat frais du diagnose complet.
     * @param corps les plages de corps de la même source.
     * @return les seuls signaux analytiques hors corps.
     */
    private fun analyticsOutsideBody(
        diagnostics: List<Diagnostic>,
        body: List<RangeBody>,
    ): List<Diagnostic> = diagnostics.filter { diagnostic ->
        val famille = jo.codeide.lsp.java.codeactions.FamilleProbleme.fromCode(diagnostic.code)
        if (famille != jo.codeide.lsp.java.codeactions.FamilleProbleme.UNUSED_IMPORT &&
            famille != jo.codeide.lsp.java.codeactions.FamilleProbleme.UNUSED_DECLARATION
        ) {
            return@filter false
        }
        body.none { range ->
            range.startInside <= diagnostic.range.startOffset &&
                diagnostic.range.endOffset <= range.endInside
        }
    }

    /**
     * Index des types du moteur (sondes fiche 039 : `find`, `hasBinarySource`).
     */
    public inner class IndexTypesEngine internal constructor() {
        /**
         * Sonde de résolution d'un FQCN : sources → jars → jrt → stubs.
         *
         * @param fqcn nom entièrement qualifié en points.
         * @return la localisation, ou null si introuvable.
         */
        public fun find(fqcn: String): EnvironmentNames.Location? = lockCompilation.withLock {
            environmentNames().findFqcn(fqcn)
        }

        /**
         * Sonde de source binaire remplie (fiche 004 : `hasBinarySource`).
         */
        public fun hasBinarySource(): Boolean = lockCompilation.withLock {
            environmentNames().aSourceBinary()
        }
    }
}

/**
 * Le verdict de suppression sûre (vague V-D2 — ADR 0027 (e) : safe delete =
 * usages + conflits, socle ADR 0028) : le miroir moteur du dialogue « Safe
 * Delete » de la référence — le moteur FOURNIT la détection, le client
 * décide de la suite (ADR 0014).
 *
 * @property cible le nom lisible du symbole visé (« calculer », « MAX »…).
 * @property genre le genre machine : local / field / method / type / parameter.
 * @property motifRefus le motif de refus honnête (null = pas de refus
 *   structurel) : « override » (la clé d'usages ne suit pas la hiérarchie —
 *   tranche 3), « parametre » (change signature, tranche 3).
 * @property usagesBloquants les usages HORS déclaration, MULTI-FICHIERS,
 *   exhaustifs par clé de binding — non vide ⇒ la suppression est fermée.
 * @property editions les éditions de suppression (mono-fichier : la
 *   déclaration vit dans le fichier courant), ou null (usages bloquants /
 *   refus honnête).
 */
public data class RemovalSure(
    public val target: String,
    public val kind: String,
    public val patternRefusal: String?,
    public val usagesBlocking: List<Usage>,
    public val edits: List<jo.codeide.lsp.java.tools.EditText>?,
)

/**
 * Le verdict de changement de signature (vague V-D3 — ADR 0027 (e) :
 * suppression d'un paramètre + re-écriture des APPELANTS).
 *
 * @property nomParametre le nom du paramètre visé.
 * @property motifRefus le motif de refus honnête (null = éditions
 *   servies) : « utilise » (lu dans le corps), « varargs » (le rang d'un
 *   argument ne se sait pas à l'appel), « hierarchie » (override —
 *   famille suppression hiérarchique), « referenceMethode » (un `X::m`
 *   fixe la forme), « parametre » (caret sans paramètre).
 * @property appelants le nombre d'APPELANTS retouchables (v0 : sans
 *   les références de méthode — elles refusent).
 * @property editions les éditions par FICHIER (déclaration + appelants),
 *   ou null (refus honnête).
 */
public data class ChangeSignatureSure(
    public val nameParameter: String,
    public val patternRefusal: String?,
    public val callers: Int,
    public val edits: Map<String, List<jo.codeide.lsp.java.tools.EditText>>?,
)

/**
 * Le verdict d'ajout de paramètres (complément de catalogue — ADR 0032) :
 * la signature étendue au site fautif + les appelants retouchés.
 *
 * @property selecteur le sélecteur lisible (méthode) ou le nom du type
 *   (constructeur).
 * @property motifRefus le motif de refus honnête (null = éditions servies).
 * @property ajoutes le nombre de paramètres AJOUTÉS.
 * @property appelants le nombre d'appelants retouchés (hors site fautif).
 * @property editions les éditions par fichier (null = refus).
 */
public data class AdditionParametersSure(
    public val selector: String,
    public val patternRefusal: String?,
    public val added: Int,
    public val callers: Int,
    public val edits: Map<String, List<jo.codeide.lsp.java.tools.EditText>>?,
)

/**
 * Un maillon de la chaîne d'overrides (vague V-D3) : la déclaration
 * localisée dans SON fichier.
 *
 * @property chemin le fichier DISQUE du maillon.
 * @property debut le début de la déclaration (bornes complètes).
 * @property fin la fin de la déclaration (inclusive).
 * @property selecteur le sélecteur lisible.
 * @property estCible vrai ssi le maillon EST la cible au caret.
 */
public data class MemberHierarchical(
    public val path: String,
    public val start: Int,
    public val end: Int,
    public val selector: String,
    public val isTarget: Boolean,
)

/**
 * Le verdict de suppression hiérarchique (vague V-D3 — ADR 0027 (e)) :
 * la chaîne d'overrides ENTIÈRE, les usages BLOQUANTS (hors chaîne) et
 * — sans blocage — les éditions par fichier.
 *
 * @property cible le sélecteur de la cible au caret.
 * @property membres la chaîne COMPLÈTE (la cible comprise, triée par
 *   (fichier, offset)).
 * @property bloquants les sites d'appel hors chaîne (non vide ⇒ la
 *   suppression est fermée ; les appels INTERNES à la chaîne
 *   disparaissent avec elle).
 * @property editions les éditions par fichier, ou null (blocage).
 */
public data class RemovalHierarchicalSure(
    public val target: String,
    public val members: List<MemberHierarchical>,
    public val blocking: List<Usage>,
    public val edits: Map<String, List<jo.codeide.lsp.java.tools.EditText>>?,
)
