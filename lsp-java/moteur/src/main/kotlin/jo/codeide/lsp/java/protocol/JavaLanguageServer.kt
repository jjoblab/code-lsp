package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.WorkDoneProgressBegin
import org.eclipse.lsp4j.WorkDoneProgressCreateParams
import org.eclipse.lsp4j.WorkDoneProgressEnd
import org.eclipse.lsp4j.WorkDoneProgressReport
import jo.codeide.lsp.java.formatting.StyleFormatting
import jo.codeide.lsp.java.CompilationEnvironment
import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.completion.ChainRanking
import jo.codeide.lsp.java.completion.ContextRanking
import jo.codeide.lsp.java.completion.MappingGraduated
import jo.codeide.lsp.java.completion.BoundaryRpc
import jo.codeide.lsp.java.completion.ScorerCompatibility
import jo.codeide.lsp.java.completion.ScorerMapping
import jo.codeide.lsp.java.completion.ScorerLength
import jo.codeide.lsp.java.completion.ScorerNature
import jo.codeide.lsp.java.rename.CapsWorkspaceClient
import jo.codeide.lsp.java.rename.RenameWithoutTarget
import jo.codeide.lsp.java.rename.ServiceRename
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentOnTypeFormattingParams
import org.eclipse.lsp4j.DocumentRangeFormattingParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.FoldingRange
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintKind
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.ParameterInformation
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SelectionRange
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureInformation
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WillSaveTextDocumentParams
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.CallHierarchyItem
import org.eclipse.lsp4j.CallHierarchyIncomingCall
import org.eclipse.lsp4j.CallHierarchyIncomingCallsParams
import org.eclipse.lsp4j.CallHierarchyOutgoingCall
import org.eclipse.lsp4j.CallHierarchyOutgoingCallsParams
import org.eclipse.lsp4j.CallHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.TypeDefinitionParams
import org.eclipse.lsp4j.ImplementationParams
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService

/**
 * Le serveur de langage Java (étage N8 — cycle de vie LSP, protocole
 * riche & intégration) : l'implémentation complète des trois interfaces
 * lsp4j ([LanguageServer], [TextDocumentService], [WorkspaceService])
 * PLUS les méthodes expérimentales ([ServiceExperimental]).
 *
 * **Cycle de vie** (fiche 055) : UNINITIALIZED → INITIALIZING
 * (après la RÉPONSE de `initialize`) → INITIALIZED (notification
 * `initialized`) → SHUTDOWN → EXITED. Le mode in-process
 * ([modeAutonome] faux, défaut) ne tue JAMAIS la JVM sur `exit` — le
 * mode autonome (vrai) appelle `System.exit` après le changement
 * d'état (l'intégration Android et les tests exigent le premier).
 *
 * **Gardes protocolaires** (fiche 059) :
 *  - I2 — toute requête AVANT `initialized` est rejetée
 *    **SYNCHRONOUSLY** par `ServerNotInitialized` (-32002) : le futur
 *    est déjà en erreur à l'entrée de la méthode, jamais différé ;
 *  - I2 — toute requête APRÈS `shutdown` est rejetée par
 *    `InvalidRequest` (-32600) ;
 *  - I3 — un second `initialize` est rejeté par `InvalidRequest`
 *    (-32600), le message contient « initialize » ;
 *  - les NOTIFICATIONS hors fenêtre (avant initialize comme après
 *    shutdown) sont IGNORÉES silencieusement — une notification n'a pas
 *    de réponse d'erreur, la spec demande d'ignorer, pas de rejeter.
 *
 * **Synchronisation** (fiche 059) : plein texte — `didOpen`/`didChange`
 * (full sync)/`didSave`/`didClose` maintiennent le magasin
 * copy-on-write ([EtatsDocuments]) ; les publications de diagnostics
 * partent en asynchrone débouncées ([PublicateurDiagnostics]) ; le
 * renommage reçoit le miroir des versions ([ServiceRenommage]).
 *
 * **Époque copy-on-write** (design intégré, plan §4 N8 : « 0 réponse
 * périmée ») : les requêtes de document calculent sur l'instantané
 * VIVANT et VÉRIFIENT la fraîcheur avant de répondre — une réponse
 * calculée contre un texte révolu est RECALCULÉE sur le nouveau (borné,
 * cf. [EtatsDocuments.calculerFraiche]).
 *
 * **Rappel d'arrêt** (fiche 056 S1-d) : le registre des serveurs vivants
 * repose sur un rappel déclenché à `shutdown` PUIS confirmé à `exit` —
 * 0 appel après initialize, 1 après shutdown, 2 après le cycle complet.
 *
 * **Régimes du moteur** (INTEGRATION-CODEIDE §3.3, option B — routeur
 * multi-modules AU PROTOCOLE) : DEUX constructeurs, DEUX régimes.
 *
 *  - **régime FIGÉ** (constructeur principal, fabrique) : le moteur
 *    naît de la racine annoncée à `initialize` et ne bouge plus — le
 *    régime des tests du cahier et du lanceur stdio autonome ;
 *  - **régime VIVANT** (constructeur `environnement`) : le serveur vit
 *    sur un [EnvironnementCompilation] possédé par l'HÔTE — UNE session
 *    LSP Java par projet, le moteur résolu PAR REQUÊTE par le ROUTAGE
 *    fichier → module (fiche 047, relu à CHAQUE requête), les
 *    reconfigurations de l'hôte remplacent les CONTEXTES à chaud
 *    (sémantiques replaceAll fiche 034 : remplacement effectif = moteur
 *    du module reconstruit, redondant = no-op) — JAMAIS de
 *    reconstruction du serveur ni re-initialize. L'invariant ADR 0211
 *    (« nourrissage moteur unique par sync ») tient par construction :
 *    l'hôte nourrit l'environnement, le serveur route. Le serveur NE
 *    DISPOSE PAS l'environnement (il ne le possède pas — l'hôte le
 *    libère à la fermeture de la session, miroir exact du vendored
 *    `JavaLanguageServer`).
 *
 * @param fabriqueMoteur la fabrique du moteur pour la racine annoncée à
 *   `initialize` (null = serveur SANS environnement de compilation —
 *   protocole pur, fiche 055 ; le défaut : un moteur sur la racine,
 *   sans classpath additionnel).
 * @param rappelArret le rappel d'arrêt (shutdown puis exit), ou null.
 */
public class JavaLanguageServer(
    private val fabriqueEngine: (root: Path?) -> JavaEngine? = { root ->
        root?.let { JavaEngine(roots = listOf(it)) }
    },
    private val callbackStop: Runnable? = null,
) : LanguageServer, TextDocumentService, WorkspaceService, ServiceExperimental {

    /**
     * Le régime VIVANT (INTEGRATION-CODEIDE §3.3, option B) : le serveur
     * sur l'environnement de compilation de l'HÔTE — moteur résolu PAR
     * REQUÊTE par le routeur fichier → module, contextes remplacés À
     * CHAUD par l'orchestrateur, index partagé de l'environnement.
     *
     * @param environnement l'environnement possédé par l'hôte (le
     *   serveur ne le libère JAMAIS — miroir du vendored).
     * @param rappelArret le rappel d'arrêt (shutdown puis exit), ou null.
     */
    public constructor(
        environment: CompilationEnvironment,
        callbackStop: Runnable? = null,
    ) : this(fabriqueEngine = { _ -> null }, callbackStop = callbackStop) {
        envLive = environment
    }

    /** L'environnement vivant branché (null = régime figé). */
    private var envLive: CompilationEnvironment? = null

    /**
     * L'environnement VIVANT branché (sonde publique — l'HÔTE et ses tests
     * d'orchestration y vérifient les moteurs par module, les niveaux et
     * les diagnostics ; null en régime figé, l'instance POSÉDÉE PAR L'HÔTE
     * en régime vivant — le serveur ne le libère jamais).
     *
     * @return l'environnement du régime vivant, ou null.
     */
    public fun environment(): CompilationEnvironment? = envLive

    /** La machine à états du cycle de vie (observable par l'hôte/tests). */
    public val cycle: CycleVie = CycleVie()

    /** Le magasin des documents ouverts (copy-on-write + époques). */
    private val states: StatesDocuments = StatesDocuments()

    /** Le client LSP (branché par le lanceur — `connect`). */
    @Volatile
    private var client: LanguageClient? = null

    /** Le moteur (construit à initialize, null = protocole pur). */
    @Volatile
    private var engine: JavaEngine? = null

    /** Le publicateur asynchrone des diagnostics. */
    private var publisher: PublisherDiagnostics? = null

    /** Le registre des plages visibles (V-F4 — zone visible d'abord). */
    private val rangesVisible: RangesVisible = RangesVisible()

    /** Le miroir des versions pour le renommage (forme versionnée). */
    private var serviceRename: ServiceRename? = null

    /** Les capacités d'édition du client (négociation de forme du rename). */
    @Volatile
    private var capsWorkspace: CapsWorkspaceClient = CapsWorkspaceClient()

    /** Vrai ssi le client sait rendre un `workDoneProgress` (V-G — négociation). */
    @Volatile
    private var capsProgressionClient: Boolean = false

    /** Vrai ssi le client SAIT RÉSOUDRE un item de complétion (V-G — ADR 0031 (f)). */
    @Volatile
    private var capsResolveCompletion: Boolean = false

    /** Le service des symboles d'espace de travail (null = moteur absent). */
    private var symbolsSpace: SymbolsSpace? = null

    /** La racine serveur captée à initialize (noms canoniques paquet ↔ chemin). */
    @Volatile
    private var rootsServer: List<Path> = emptyList()

    /** Mode autonome : exit() tue le processus (vrai) ou pas (faux, défaut). */
    @Volatile
    private var modeAutonome: Boolean = false

    /**
     * L'état exposé du cycle de vie (fiche 055 : « l'état exposé est
     * UNINITIALIZED ») — raccourci de [cycle.etat].
     *
     * @return l'état courant.
     */
    public fun state(): CycleVie.State = cycle.state()

    /**
     * Le mode autonome (fiche 055 : `setStandaloneMode(false)` — mode
     * in-process, défaut des tests : `exit` ne tue pas la JVM hôte).
     *
     * @param valeur vrai pour le mode processus autonome.
     */
    public fun setStandaloneMode(value: Boolean) {
        modeAutonome = value
    }

    /**
     * Branche le client LSP (appelé par le lanceur après construction —
     * le client espion des tests passe par ici comme le client réel).
     *
     * @param client le client à prévenir (publications, messages).
     */
    public fun connect(client: LanguageClient) {
        this.client = client
    }

    // ----------------------------------------------------------------- //
    // Cycle de vie : initialize / initialized / shutdown / exit
    // ----------------------------------------------------------------- //

    override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> {
        // I3 — initialize RÉENTRANT : rejet InvalidRequest, message
        // contenant « initialize » (fiche 059, code exact -32600).
        if (cycle.state() != CycleVie.State.UNINITIALIZED) {
            return refused(
                ResponseErrorCode.InvalidRequest,
                "initialize a déjà été appelé — le protocole LSP n'autorise qu'un seul initialize par session",
            )
        }

        // Capacités client : la forme du WorkspaceEdit du renommage se
        // négocie ICI (documentChanges versionné ou changes héritée).
        capsWorkspace = CapsWorkspaceClient(
            documentChanges = params.capabilities?.workspace?.workspaceEdit?.documentChanges ?: false,
        )

        // V-G (ADR 0031 (c)) : la capability client `workDoneProgress` —
        // sans elle, le préchauffage d'indexation reste SILENCIEUX (la
        // valeur propre du préchauffage subsiste, aucune notification
        // n'est envoyée — un client qui ne sait pas rendre une progression
        // ne reçoit jamais de bruit).
        capsProgressionClient = params.capabilities?.window?.workDoneProgress ?: false

        // V-G (ADR 0031 (f)) : la capability client `resolveSupport` —
        // sans elle, les éditions d'AUTO-IMPORT restent calculées pour
        // CHAQUE item au moment de la liste (le comportement d'avant V-G,
        // AUCUNE perte pour un client qui ne résout pas) ; avec elle, le
        // calcul est DIFFÉRÉ à l'item CHOISI (`completionItem/resolve`).
        capsResolveCompletion = params.capabilities?.textDocument?.completion?.completionItem?.resolveSupport != null

        // Le moteur naît de la racine annoncée (null → protocole pur,
        // fiche 055 ; racine inexistante → protocole pur aussi — moteur
        // non prêt, fiche 056 : liste vide, jamais d'exception).
        val root = params.rootUri?.let { LspConverter.pathOfUri(it) }?.let { Path.of(it) }
        rootsServer = if (root != null && Files.isDirectory(root)) listOf(root) else emptyList()

        // Régime VIVANT (option B) : le moteur ne naît PAS ici — il naît
        // PAR REQUÊTE, par le routeur fichier → module de l'environnement
        // (fiche 047). Les services dérivés consomment l'ENVIRONNEMENT :
        // publicateur à fournisseur (résolution au TIR, dans la fenêtre
        // du debounce), renommage à fournisseur (résolution par document),
        // symboles d'espace aux RACINES DES CONTEXTES (indépendantes des
        // moteurs construits). Une reconfiguration de l'hôte (sync
        // Gradle) traverse le serveur SANS re-initialize.
        val env = envLive
        if (env != null) {
            publisher = PublisherDiagnostics(clientOrRefusal(), states, env::engineForFile, rangesVisible)
            serviceRename = ServiceRename(env::engineForFile, capsWorkspace)
            // CHANTIER B : l'annuaire du classpath rejoint la recherche de
            // symboles — le moteur du CONTEXTE DÉFAUT (celui qui porte la
            // plateforme h4) ouvre son annuaire paresseux ; l'échec
            // silencieux retombe sur les sources seules (comportement
            // historique inchangé).
            symbolsSpace = SymbolsSpace(
                roots = { env.rootsSources() },
                registryClasspath = {
                    runCatching { env.engineForFile("").registryPublic() }.getOrNull()
                },
            )
            engine = null

            // LIVE-REPUBLISH (motif ContextListener du vendord — le
            // scénario E2E de l'hôte : les faux « cannot be resolved »
            // s'effacent dès que la sync nourrit le moteur du module) :
            // chaque remplacement EFFECTIF de contexte REPUBLIE les
            // documents OUVERTS du module remplacé — le publicateur
            // résoudra le NOUVEAU moteur au tir (fenêtre du debounce).
            // L'auditeur vit sous le verrou de l'ENV : demander() ne fait
            // que PLANIFIER (jamais de compilation ici, jamais de
            // re-prise du verrou — aucun interblocage possible).
            env.addListenerContext { key ->
                for (uri in states.urisOpened) {
                    val path = LspConverter.pathOfUri(uri) ?: uri
                    val module = try {
                        env.routerFileModule?.invoke(path)
                    } catch (_: Exception) {
                        null
                    }
                    if (module == key) {
                        publisher?.request(uri)
                    }
                }
            }

            // V-F1 — REPUBLICATION AU SWAP D'ÉPOQUE (ADR 0029 phase 1) : le
            // double-tampon fait servir l'ANCIEN moteur pendant toute la
            // fenêtre de reconstruction (légitime — c'est l'époque vivante),
            // et l'auditeur de contexte ci-dessus ne republie qu'à
            // l'ANNONCE de la sync (ancien encore vivant). Ce SECOND
            // auditeur attend le SWAP EFFECTIF — le moteur neuf est déjà
            // vivant et sert — puis redemande la publication des documents
            // OUVERTS du module : les diagnostics des tampons suivent
            // l'époque au lieu d'attendre la frappe suivante. Demander()
            // ne fait que PLANIFIER (debounce) — jamais de compilation ici.
            env.addListenerEpoch { key ->
                for (uri in states.urisOpened) {
                    val path = LspConverter.pathOfUri(uri) ?: uri
                    val module = try {
                        env.routerFileModule?.invoke(path)
                    } catch (_: Exception) {
                        null
                    }
                    if (module == key) {
                        publisher?.request(uri)
                    }
                }
            }
        } else {
            engine = if (root != null && Files.isDirectory(root)) fabriqueEngine(root) else fabriqueEngine(null)

            // Les services dérivés du moteur (régime figé).
            engine?.let { m ->
                publisher = PublisherDiagnostics(clientOrRefusal(), m, states, rangesVisible)
                serviceRename = ServiceRename(m, capsWorkspace)
                symbolsSpace = SymbolsSpace(roots = { listOfNotNull(root.takeIf { Files.isDirectory(it) }) })
            }
        }

        cycle.onInitialize()
        return CompletableFuture.completedFuture(ServerCapabilityCatalog.responseInitialize())
    }

    override fun initialized(params: org.eclipse.lsp4j.InitializedParams) {
        // La transition finale (fiche 055) ; les notifications didOpen
        // deviennent efficaces à partir d'ici (garde ci-dessous).
        cycle.onInitialized()
        // V-G (ADR 0031 (c), G-032) : le PRÉCHAUFFAGE d'indexation en fil
        // de démon — la première analyse paie la construction froide de
        // l'index de mots ICI (l'utilisateur n'attend rien), et le client
        // qui sait rendre une progression voit « Indexation des sources…
        // n/m » au lieu du silence.
        startPrewarmingIndexation()
    }

    /**
     * Le PRÉCHAUFFAGE D'INDEXATION (V-G — ADR 0031 (c), écart G-032) :
     * un fil de DÉMON force la construction froide de l'index de mots
     * du moteur DÉFAUT juste après `initialized` — le moment le plus
     * creux de la session (aucune requête en vol).
     *
     * **Progression honnête** : le jeton `window/workDoneProgress` n'est
     * créé QUE si le client l'a annoncé ([capsProgressionClient]) ; les
     * `report` suivent les fichiers RÉELLEMENT lexés (jamais de
     * pourcentage fabriqué — l'auditeur moteur appelle après CHAQUE
     * fichier) et sont THROTTLÉS (un report tous les [PAS_REPORT] fichiers
     * minimum, jamais plus de ~50 reports) pour ne pas noyer le fil
     * JSON-RPC ; `end` part TOUJOURS (le jeton ne fuit jamais — même sur
     * exception, le finally le ferme).
     *
     * **Régimes** : figé — le moteur de la racine (aucun moteur = aucun
     * préchauffage, silencieux) ; vivant — le moteur DÉFAUT de
     * l'environnement (les modules suivants se préchauffent à leur
     * première requête, documenté).
     *
     * Kill-switch : `jo.codeide.lsp.java.progression.disabled=true` coupe
     * le préchauffage ENTIER (repli documenté — comportement d'avant V-G).
     */
    private fun startPrewarmingIndexation() {
        if (PROGRESSION_DISABLED) return
        val clientLSP = client ?: return
        val engineDefaut = engineFor("") ?: return
        val withProgression = capsProgressionClient
        val fil = Thread(
            {
                val token = "codeide-indexation-${System.nanoTime()}"
                var opened = false
                try {
                    if (withProgression) {
                        // La création du jeton est une REQUÊTE serveur→client
                        // (le client peut refuser — la progression devient
                        // silencieuse, le préchauffage continue).
                        runCatching { clientLSP.createProgress(WorkDoneProgressCreateParams(Either.forLeft(token))).get(2, TimeUnit.SECONDS) }
                        opened = true
                        val start = WorkDoneProgressBegin()
                        start.title = "Indexation des sources"
                        start.cancellable = false
                        clientLSP.notifyProgress(ProgressParams(Either.forLeft(token), Either.forLeft(start)))
                    }
                    engineDefaut.prewarmIndexWords { built, total ->
                        if (withProgression && opened && total > 0) {
                            val pas = maxOf(1, total / NB_REPORTS_MAX)
                            if (built == total || built % pas == 0) {
                                val report = WorkDoneProgressReport()
                                report.percentage = built * 100 / total
                                runCatching {
                                    clientLSP.notifyProgress(ProgressParams(Either.forLeft(token), Either.forLeft(report)))
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Le préchauffage est un GAIN, jamais un devoir : une
                    // panne ici n'affecte aucune requête (l'index se
                    // reconstruit paresseusement au besoin).
                } finally {
                    if (opened) {
                        runCatching {
                            clientLSP.notifyProgress(
                                ProgressParams(Either.forLeft(token), Either.forLeft(WorkDoneProgressEnd())),
                            )
                        }
                    }
                }
            },
            "lspjava-indexation",
        )
        fil.isDaemon = true
        fil.start()
    }

    private companion object {
        /**
         * La commande du lien « source décompilée » (CHANTIER H — le
         * hover d'un symbole binaire porte un Command LSP que le client
         * rejoue sur executeCommand ; la source servie est la MÊME que
         * l'extension decompiledSource — fiche 054).
         */
        private const val COMMANDE_SOURCE_DECOMPILEE = "codeide.decompiledSource"

        /**
         * Le plafond de liens documentLink rendus (chantier I — garde-fou
         * mémoire : un fichier à la javadoc dense ne déborde pas).
         */
        private const val CAP_LINKS = 500

        /**
         * Kill-switch du préchauffage/progression (V-G — repli documenté) :
         * `jo.codeide.lsp.java.progression.disabled=true` coupe le fil
         * d'indexation et son `workDoneProgress` (comportement d'avant V-G).
         */
        private val PROGRESSION_DISABLED: Boolean =
            System.getProperty("jo.codeide.lsp.java.progression.disabled") == "true"

        /**
         * Seuil du chien de garde des requêtes lentes (V-A3) : 2 s par
         * défaut, propriété `jo.codeide.lsp.java.lenteur.seuilms`
         * (`0` le désactive, borne haute 60 s).
         */
        private val THRESHOLD_SLOWNESS_MS: Long =
            System.getProperty("jo.codeide.lsp.java.lenteur.seuilms")?.toLongOrNull()
                ?.coerceIn(0L, 60_000L) ?: 2_000L

        /** Le nombre maximal de `report` par préchauffage (throttle du fil). */
        private const val NB_REPORTS_MAX: Int = 50

        /** Le nom LSP d'un genre de jeton (son INDEX dans la légende voyage). */
        private fun nameTypeLsp(kind: jo.codeide.lsp.java.coloring.KindToken): String = when (kind) {
            jo.codeide.lsp.java.coloring.KindToken.CLASSE -> "class"
            jo.codeide.lsp.java.coloring.KindToken.INTERFACE -> "interface"
            jo.codeide.lsp.java.coloring.KindToken.ENUM -> "enum"
            jo.codeide.lsp.java.coloring.KindToken.ANNOTATION -> "decorator"
            jo.codeide.lsp.java.coloring.KindToken.METHOD -> "method"
            jo.codeide.lsp.java.coloring.KindToken.PROPERTY -> "property"
            jo.codeide.lsp.java.coloring.KindToken.PARAMETER -> "parameter"
            jo.codeide.lsp.java.coloring.KindToken.VARIABLE -> "variable"
        }

        /** Le bitfield des modificateurs d'un jeton (l'ordre de la légende). */
        private fun modifiersLsp(token: jo.codeide.lsp.java.coloring.TokenSemantic): Int {
            var bits = 0
            if (token.declaration) bits = bits or (1 shl 0)
            if (token.static) bits = bits or (1 shl 1)
            if (token.final) bits = bits or (1 shl 2)
            if (token.abstrait) bits = bits or (1 shl 3)
            return bits
        }
    }

    override fun shutdown(): CompletableFuture<Any> {
        // Le rappel d'arrêt : PREMIER appel (fiche 056 : compteur 1 après
        // shutdown, 2 après exit — la façade est prévenue puis confirmée).
        cycle.onShutdown()
        callbackStop?.run()
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        cycle.onExit()
        publisher?.close()
        // V-H : le répartiteur s'arrête — les requêtes en attente se
        // soldent par leur réponse vide honnête (jamais d'exception au
        // client pour un arrêt de serveur).
        dispatcher.shutdown()
        // Second appel du rappel (confirmation — fiche 056).
        callbackStop?.run()
        // Mode autonome uniquement : le processus s'arrête (fiche 055 :
        // en mode in-process, JAMAIS de System.exit).
        if (modeAutonome) {
            Runtime.getRuntime().halt(0)
        }
    }

    override fun getTextDocumentService(): TextDocumentService = this

    override fun getWorkspaceService(): WorkspaceService = this

    // ----------------------------------------------------------------- //
    // Gardes I2/I3 et refus typés
    // ----------------------------------------------------------------- //

    /**
     * La garde de requête (I2) : avant `initialized` → rejet
     * SYNCHRONE ServerNotInitialized (-32002) ; après `shutdown` → rejet
     * InvalidRequest (-32600). Rend null si la requête est permise.
     */
    private fun <T> guard(): CompletableFuture<T>? {
        return when (cycle.state()) {
            CycleVie.State.INITIALIZED -> null
            CycleVie.State.UNINITIALIZED, CycleVie.State.INITIALIZING -> refused(
                ResponseErrorCode.ServerNotInitialized,
                "requête refusée : le serveur n'est pas encore initialisé (notification initialized attendue)",
            )
            CycleVie.State.SHUTDOWN, CycleVie.State.EXITED -> refused(
                ResponseErrorCode.InvalidRequest,
                "requête refusée : le serveur est arrêté (shutdown reçu)",
            )
        }
    }

    /** Un futur IMMÉDIATEMENT en erreur typée (rejet synchrone — I2). */
    private fun <T> refused(code: ResponseErrorCode, message: String): CompletableFuture<T> {
        val futur = CompletableFuture<T>()
        futur.completeExceptionally(ResponseErrorException(ResponseError(code, message, null)))
        return futur
    }

    /** Le client branché (ou un client muet si le lanceur n'a pas connecté). */
    private fun clientOrRefusal(): LanguageClient = client ?: ClientMuet

    /**
     * Le CHIEN DE GARDE des requêtes lentes (V-A3 — retours appareil du
     * 01/11/2026) : chronomètre un calcul serveur et, au-delà du seuil
     * (2 s par défaut, propriété `jo.codeide.lsp.java.lenteur.seuilms`,
     * 0 = désactivé), publie UNE ligne `window/logMessage` (Warning) vers
     * le client — cel-lsp la relaie dans le journal applicatif
     * (« server/logMessage: … ») : le point de lenteur devient VISIBLE
     * sur l'appareil, la prochaine passe ne nécessite plus de deviner.
     *
     * Jamais bloquant, jamais levé : l'observation ne change PAS le
     * comportement du calcul observé.
     */
    private fun <T> guetterSlowness(operation: String, computation: () -> T): T {
        val threshold = THRESHOLD_SLOWNESS_MS
        if (threshold <= 0) return computation()
        val start = System.nanoTime()
        try {
            return computation()
        } finally {
            val ms = (System.nanoTime() - start) / 1_000_000L
            if (ms >= threshold) {
                runCatching {
                    clientOrRefusal().logMessage(
                        org.eclipse.lsp4j.MessageParams(
                            org.eclipse.lsp4j.MessageType.Warning,
                            "lspjava lenteur : $operation a pris $ms ms (seuil $threshold ms)",
                        ),
                    )
                }
            }
        }
    }

    /**
     * Le moteur DE LA REQUÊTE : le ROUTAGE fichier → module de
     * l'environnement vivant (fiche 047 — le routeur est RELU à chaque
     * requête : un modèle remplacé par la sync suivante route aussitôt,
     * un routeur fautif replie sur le contexte défaut) ; à défaut, le
     * moteur figé du régime fabrique (construit à initialize). Null =
     * protocole pur (liste vide, jamais d'exception — convention I9).
     *
     * @param chemin le chemin logique du document interrogé.
     * @return le moteur du module du document (ou le moteur figé).
     */
    private fun engineFor(path: String): JavaEngine? =
        envLive?.engineForFile(path) ?: engine

    /**
     * Le protocole de calcul FRAIS D'ÉPOQUE (vague V-F1 — ADR 0029 phase 1,
     * « 0 réponse périmée ») : l'extension aux ENVIRONNEMENTS du design
     * copy-on-write des documents (N8). Le calcul est exécuté sur le moteur
     * de l'époque capturée ; si une sync a fait tourner l'époque PENDANT le
     * calcul (swap de double-tampon), le résultat n'est PAS livré — le
     * calcul est REJOUÉ sur l'époque courante (bornes et honnêtetés de
     * [EnvironnementCompilation.calculerFraiche]). Un calcul coupé par
     * l'annulation fine est lui aussi rejoué.
     *
     * Régime VIVANT : délègue à l'environnement (capture atomique du couple
     * moteur/génération). Régime FIGÉ : le moteur unique ne change jamais
     * d'époque — le calcul y passe tel quel.
     *
     * @param chemin le chemin logique du document interrogé (routé).
     * @param calcul le calcul pur (moteur → résultat) — rejouable.
     * @return le résultat FRAIS de l'époque courante.
     */
    private fun <T> withEngineFresh(path: String, computation: (JavaEngine?) -> T): T {
        val env = envLive ?: return computation(engine)
        return env.computeFresh(path) { engine -> computation(engine) }
    }

    // ----------------------------------------------------------------- //
    // Synchronisation des documents (fiche 059 — plein texte)
    // ----------------------------------------------------------------- //

    override fun didOpen(params: DidOpenTextDocumentParams) {
        if (!cycle.requestsPermitted()) return // notification hors fenêtre : ignorée
        val document = params.textDocument
        states.open(document.uri, document.text, document.version.toLong())
        serviceRename?.openDocument(document.uri, document.version.toLong())
        publisher?.request(document.uri)
    }

    override fun didChange(params: DidChangeTextDocumentParams) {
        if (!cycle.requestsPermitted()) return
        val identifiant = params.textDocument
        // Sync PLEINE : le dernier changement porte le texte intégral.
        val text = params.contentChanges.lastOrNull()?.text ?: return
        // V-B — MAJ ciblée des ressources : un didChange XML (le client
        // édite un layout/menu/values) rafraîchit le référentiel du module
        // SANS rescan complet et invalide le mémo de diagnose (les champs
        // de R changent). Le document XML n'entre PAS dans les tampons
        // Java (filtré par etats.changer — aucun diagnostic Java publié).
        if (identifiant.uri.endsWith(".xml")) {
            val pathXml = LspConverter.pathOfUri(identifiant.uri)
            if (pathXml != null) {
                engineFor(pathXml)?.refreshFileXml(java.nio.file.Path.of(pathXml))
            }
        }
        states.changer(identifiant.uri, text, identifiant.version.toLong())
        serviceRename?.openDocument(identifiant.uri, identifiant.version.toLong())
        publisher?.request(identifiant.uri)
    }

    override fun willSaveWaitUntil(params: WillSaveTextDocumentParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        // CHANTIER E (14/11/2026) — « Optimize imports on the fly »
        // d'IntelliJ (miroir du chantier F Kotlin) : AVANT l'écriture
        // disque, le serveur rend les éditions d'ORGANISATION des imports
        // (le MÊME organisateur que l'action de code source.organizeImports
        // — tri stable, inutilisés retirés, doublons fusionnés). Le bloc
        // PROPRE ne rend RIEN (idempotence — une sauvegarde ne doit
        // JAMAIS réécrire un document propre). Un document jamais ouvert
        // ou un moteur non prêt rend une liste VIDE (honnête, I9).
        val uri = params.textDocument.uri
        val document = documentOf(uri) ?: return CompletableFuture.completedFuture(emptyList())
        val (path, text) = document
        val engine = engineFor(path) ?: return CompletableFuture.completedFuture(emptyList())
        val edits = runCatching { engine.organizeImportsEdits(path, text) }.getOrNull()
            ?: return CompletableFuture.completedFuture(emptyList())
        if (edits.isEmpty()) return CompletableFuture.completedFuture(emptyList())
        // Idempotence : une édition qui RECOPIE le texte existant (bloc
        // déjà propre) ne voyage PAS — une sauvegarde ne réécrit jamais
        // un document propre (miroir du chantier F Kotlin).
        val changeantes = edits.filter { edit ->
            text.substring(edit.offset, edit.offset + edit.length) != edit.text
        }
        if (changeantes.isEmpty()) return CompletableFuture.completedFuture(emptyList())
        val map = LspConverter.map(text)
        return CompletableFuture.completedFuture(changeantes.map { edit ->
            TextEdit(
                map.range(jo.codeide.lsp.java.diagnostics.TextRange(edit.offset, edit.offset + edit.length)),
                edit.text,
            )
        })
    }

    override fun didSave(params: DidSaveTextDocumentParams) {
        if (!cycle.requestsPermitted()) return
        // I5 — didSave SANS includeText : republier depuis le buffer
        // VIVANT (la publication porte la version COURANTE — fiche 059).
        // Un document JAMAIS ouvert ne republie pas (buffer vide : faux).
        if (states.snapshot(params.textDocument.uri) == null) return
        states.sauver(params.textDocument.uri, null)
        publisher?.request(params.textDocument.uri)
    }

    override fun didClose(params: DidCloseTextDocumentParams) {
        if (!cycle.requestsPermitted()) return
        states.close(params.textDocument.uri)
        serviceRename?.closeDocument(params.textDocument.uri)
        // V-F4 : la zone visible d'un tampon mort ne priorise rien.
        rangesVisible.oublier(params.textDocument.uri)
    }

    // ----------------------------------------------------------------- //
    // Espace de travail (fiche 056 : symboles, fichiers surveillés)
    // ----------------------------------------------------------------- //

    override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
        // Aucune configuration dynamique servie — tolérée, ignorée.
    }

    override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
        if (!cycle.requestsPermitted()) return
        // Fiche 056 : les trois cas tolérés SANS exception — .java
        // EXISTANT (Changed : le cache s'invalide), .java ABSENT
        // (Deleted : suppression externe, rien à lire), NON-.java
        // (filtré). L'invalidation est CONSERVATRICE : tout événement
        // révoque l'index des symboles (reconstruction au prochain usage).
        symbolsSpace?.invalidate()
    }

    override fun didRenameFiles(params: org.eclipse.lsp4j.RenameFilesParams) {
        if (!cycle.requestsPermitted()) return
        // V-G : le renommage EFFECTIF — la présence source et l'index de
        // mots doivent réapprendre l'arborescence (le FQCN a changé).
        for (rename in params.files) {
            val path = LspConverter.pathOfUri(rename.oldUri) ?: continue
            engineFor(path)?.invalidateSourcePresence()
        }
    }

    /**
     * `workspace/willRenameFiles` (V-G — ADR 0031 (d)) : les éditions qui
     * gardent le projet COHÉRENT pendant le geste « renommer / déplacer
     * un `.java` » de l'arbre éditeur — la déclaration de PAQUET du
     * fichier déplacé et les IMPORTS de ses porteurs suivent le NOUVEAU
     * FQCN. Cas doré de la décision : « déplacer une classe publique →
     * package + imports ».
     *
     * La source FRAÎCHE de chaque porteur : le TAMPON OUVERT si le
     * document l'est (l'utilisateur peut éditer pendant le geste), le
     * DISQUE sinon ; un fichier illisible est écarté honnêtement. La
     * réponse est TOUJOURS un WorkspaceEdit (vide si rien à ajuster —
     * jamais null, jamais d'exception).
     */
    override fun willRenameFiles(params: org.eclipse.lsp4j.RenameFilesParams): CompletableFuture<WorkspaceEdit> {
        guard<WorkspaceEdit>()?.let { return it }
        val changes = LinkedHashMap<String, List<org.eclipse.lsp4j.TextEdit>>()
        for (rename in params.files) {
            val oldPath = LspConverter.pathOfUri(rename.oldUri) ?: continue
            val newPath = LspConverter.pathOfUri(rename.newUri) ?: continue
            val old = Path.of(oldPath)
            val new = Path.of(newPath)
            val engine = engineFor(oldPath) ?: continue
            // Le lecteur de source fraîche : tampon ouvert d'abord, disque ensuite.
            val textOf: (Path) -> String? = { file ->
                val uri = LspConverter.uriOfFile(file.toString())
                states.snapshot(uri)?.text
                    ?: runCatching { java.nio.file.Files.readString(file) }.getOrNull()
            }
            val edits = runCatching {
                engine.editsRenameFile(old, new, textOf)
            }.getOrNull() ?: continue
            for ((pathHolder, editsHolder) in edits.editsPerFile) {
                val uri = LspConverter.uriOfFile(pathHolder)
                val text = textOf(Path.of(pathHolder)) ?: continue
                val map = LspConverter.map(text)
                val textEdits = editsHolder.map { edit ->
                    org.eclipse.lsp4j.TextEdit(
                        map.range(jo.codeide.lsp.java.diagnostics.TextRange(edit.offset, edit.offset + edit.length)),
                        edit.text,
                    )
                }
                // Fusion honnête : un porteur touché par plusieurs renommages
                // cumule ses éditions (elles restent disjointes par construction).
                val existantes = changes[uri] ?: emptyList()
                changes[uri] = existantes + textEdits
            }
        }
        return CompletableFuture.completedFuture(WorkspaceEdit(changes))
    }

    override fun executeCommand(params: ExecuteCommandParams): CompletableFuture<Any> {
        guard<Any>()?.let { return it }
        // CHANTIER H (14/11/2026) — la commande du lien « source
        // décompilée » du hover : le client reçoit le Command LSP
        // (`codeide.decompiledSource`, argument = FQCN) et le rejoue ici
        // — la MÊME source que l'extension `decompiledSource` (attachée
        // ou décompilée, fiche 054). Une commande inconnue reste REFUSÉE
        // (contrat inchangé).
        if (params.command == COMMANDE_SOURCE_DECOMPILEE) {
            // Les arguments : FQCN en tête, MODULE en second (P3 —
            // optionnel, null/absent = défaut). Sur le fil lsp4j ils
            // reviennent en JsonPrimitive (Gson) — lus par SON API, jamais
            // par un cast de String (le miroir des lectures data du
            // resolve).
            fun lire(i: Int): String? = when (val raw = params.arguments?.getOrNull(i)) {
                is String -> raw
                is com.google.gson.JsonPrimitive -> raw.takeIf { it.isString }?.asString
                else -> null
            }
            val fqcn = lire(0)
                ?: return refused(ResponseErrorCode.InvalidParams, "FQCN absent de la commande")
            val module = lire(1)
            // P3 — le BON moteur : celui du MODULE d'abord (le document
            // survolé y vivait), la sonde défaut ensuite (repli légitime :
            // module inconnu, module sans moteur vivant, FQCN absent de
            // son classpath). La MÊME voie que l'extension decompiledSource
            // (fiche 054) : moteurs VIVANTS, jamais de construction forcée.
            val env = envLive
            var source: String? = null
            if (env != null) {
                if (!module.isNullOrEmpty()) {
                    val engineModule = runCatching { env.engine(module) }.getOrNull()
                    source = runCatching { engineModule?.decompiledSource(fqcn) }.getOrNull()
                }
                if (source == null) {
                    for (engine in env.enginesLive()) {
                        source = runCatching { engine.decompiledSource(fqcn) }.getOrNull()
                        if (source != null) break
                    }
                }
            }
            if (source == null) {
                return refused(ResponseErrorCode.InternalError, "source introuvable : $fqcn")
            }
            return CompletableFuture.completedFuture(mapOf("fqcn" to fqcn, "source" to source))
        }
        return refused(ResponseErrorCode.MethodNotFound, "commande inconnue : ${params.command}")
    }

    /**
     * La notification `$/codeide/plageVisible` (V-F4 — ADR 0029 phase 4) :
     * enregistre la zone affichée du document — le publicateur s'en sert
     * pour la double publication « visible d'abord » sur les grands
     * fichiers. Hors fenêtre de vie : ignorée silencieusement (la règle
     * maison des notifications — aucune réponse d'erreur possible).
     */
    override fun rangeVisible(params: ParamsRangeVisibleRpc) {
        if (!cycle.requestsPermitted()) return
        rangesVisible.notifier(params.uri, params.start, params.end)
    }

    override fun symbol(params: WorkspaceSymbolParams): CompletableFuture<Either<List<SymbolInformation>, List<org.eclipse.lsp4j.WorkspaceSymbol>>> {
        guard<Either<List<SymbolInformation>, List<org.eclipse.lsp4j.WorkspaceSymbol>>>()?.let { return it }
        // Fiche 056 : requête vide → liste VIDE (I9) ; moteur non prêt →
        // liste VIDE sans exception. CHANTIER B (14/11/2026) : les types
        // des BIBLIOTHÈQUES du classpath rejoignent les sources du projet
        // — la réponse prend la forme DROITE (WorkspaceSymbol) SEULEMENT
        // quand des symboles non résolus existent (la forme GAUCHE reste
        // le contrat des sources seules, fiche 056 inchangée quand
        // l'annuaire ne connaît rien — compatibilité client).
        val request = params.query ?: ""
        val sources = symbolsSpace?.search(request) ?: emptyList()
        val libraries = symbolsSpace?.searchLibraries(request) ?: emptyList()
        if (libraries.isEmpty()) {
            return CompletableFuture.completedFuture(Either.forLeft(sources))
        }
        // Forme DROITE : les sources CONVERTIES en WorkspaceSymbol résolus
        // (location directe) + les bibliothèques NON résolues (data.fqcn —
        // le client appelle workspaceSymbol/resolve sur le CHOISI).
        val all = ArrayList<org.eclipse.lsp4j.WorkspaceSymbol>(sources.size + libraries.size)
        for (info in sources) {
            all.add(
                org.eclipse.lsp4j.WorkspaceSymbol().apply {
                    name = info.name
                    kind = info.kind
                    containerName = info.containerName
                    location = org.eclipse.lsp4j.jsonrpc.messages.Either.forLeft(info.location)
                },
            )
        }
        all.addAll(libraries)
        return CompletableFuture.completedFuture(Either.forRight(all))
    }

    override fun resolveWorkspaceSymbol(unresolved: WorkspaceSymbol): CompletableFuture<WorkspaceSymbol> {
        guard<WorkspaceSymbol>()?.let { return it }
        // CHANTIER B — le resolve des symboles BIBLIOTHÈQUE : la location
        // `jdt://decompiled/<fqcn>` est matérialisée ICI, à la demande
        // (le contenu suit par l'extension decompiledSource — fiche 049).
        // Un symbole inconnu (sans payload fqcn) revient TEL QUEL — jamais
        // d'invention, jamais d'exception.
        val resolved = runCatching { symbolsSpace?.resolveLibrary(unresolved) }.getOrNull()
        return CompletableFuture.completedFuture(resolved ?: unresolved)
    }

    // ----------------------------------------------------------------- //
    // Lectures de document (overlay VIVANT puis disque — convention I9)
    // ----------------------------------------------------------------- //

    /** Le couple (chemin logique, texte) d'un document — overlay puis disque. */
    private fun documentOf(uri: String): Pair<String, String>? {
        states.snapshot(uri)?.let { return (LspConverter.pathOfUri(uri) ?: uri) to it.text }
        val path = LspConverter.pathOfUri(uri) ?: return null
        val text = runCatching { Files.readString(Path.of(path)) }.getOrNull() ?: return null
        return path to text
    }

    /** L'offset d'une position LSP dans le texte d'un document. */
    private fun offsetOf(text: String, position: Position): Int =
        LspConverter.map(text).offset(position)

    // ----------------------------------------------------------------- //
    // Répartition priorisée des requêtes (V-H — branchement ADR 0010)   //
    // ----------------------------------------------------------------- //

    /**
     * Le répartiteur des requêtes de document (V-H — ADR 0010 : « le
     * scheduler 3 lanes est conservé », chaînon manquant du branchement
     * protocole). Avant V-H, CHAQUE requête était calculée SYNCHRONEMENT
     * sur le fil de lecture lsp4j : sous la tempête d'appareil (inlay +
     * surbrillances + actions + complétion à CHAQUE frappe, mesuré
     * `codeide-logs-2026-11-01-221628.zip` : complétion servie en 29–87 s
     * derrière la file, timeout client 5 s), la complétion patientait
     * derrière TOUT. Le fil de lecture ne porte plus que les magasins
     * (didOpen/didChange : stockage copy-on-write bon marché) et les
     * soumissions ; les calculs courent sur le pool plafonné, la voie
     * FRAPPE devant les voies NAVIGATION et CONFORT.
     */
    private val dispatcher = jo.codeide.lsp.java.concurrency.SchedulerEngine("requetes")

    /** La voie FRAPPE : complétion, aide de signature (V-H). */
    private val voieFrappe: Int = jo.codeide.lsp.java.concurrency.SchedulerEngine.PRIORITY_FRAPPE

    /** La voie NAVIGATION : survol, définitions, usages, surbrillances (V-H). */
    private val voieNavigation: Int = 1

    /** La voie CONFORT : inlay, actions, lentilles, pliage, formatage (V-H). */
    private val voieComfort: Int = 2

    /**
     * La capture d'un document À LA SOUMISSION (V-H) : le couple
     * (chemin, texte) + l'instantané D'ÉPOQUE si le document est ouvert.
     *
     * Pourquoi capturer : la requête porte des coordonnées (position LSP)
     * relatives au texte AU MOMENT de son émission ; si le calcul court
     * plus tard sur un texte ayant muté entre-temps, les offsets seraient
     * FAUX (silencieusement). La capture fige le couple exact ; la
     * vérification d'époque à la livraison préserve l'invariant
     * « 0 réponse périmée » : un texte ayant muté rend la réponse VIDE
     * honnête — jamais une réponse calculée contre un texte révolu.
     *
     * @property instantane l'instantané ouvert (null = lecture disque).
     * @property chemin le chemin logique du document.
     * @property texte le texte intégral capturé.
     */
    private class CaptureDocument(
        val snapshot: StatesDocuments.Snapshot?,
        val path: String,
        val text: String,
    )

    /** Capture le document (overlay vivant puis disque — convention I9). */
    private fun capturer(uri: String): CaptureDocument? {
        states.snapshot(uri)?.let {
            return CaptureDocument(it, LspConverter.pathOfUri(uri) ?: uri, it.text)
        }
        val path = LspConverter.pathOfUri(uri) ?: return null
        val text = runCatching { Files.readString(Path.of(path)) }.getOrNull() ?: return null
        return CaptureDocument(null, path, text)
    }

    /**
     * Répartit une requête de DOCUMENT sur le pool priorisé (V-H).
     *
     * La capture se fait sur le FIL D'APPEL (cohérence coordonnées ↔
     * texte) ; le calcul court sur un worker — la voie commande l'ordre
     * de service ; la supersession solde par [vide] (réponse VIDE
     * honnête — ou NULL pour les requêtes qui l'admettent, convention
     * I9 du survol) ; la péremption d'époque À LA LIVRAISON solde aussi
     * par [vide] (invariant « 0 réponse périmée »). Un document
     * introuvable répond [vide] immédiatement (miroir des corps
     * historiques).
     *
     * @param uri l'URI du document (clé de supersession/exclusion).
     * @param voie la voie (0 frappe, 1 navigation, 2 confort).
     * @param vide la réponse vide honnête du type de la requête (null
     *   admis — l'effacement Java de [CompletableFuture] tolère la
     *   valeur nulle EXACTEMENT comme l'historique
     *   `completedFuture(survol?.let(::survolLsp))`).
     * @param calcul le corps historique (chemin, texte) → réponse.
     * @return la future de la requête.
     */
    private fun <T : Any> repartirDocument(
        uri: String,
        voie: Int,
        vide: () -> T?,
        computation: (path: String, text: String) -> T?,
    ): CompletableFuture<T> {
        val capture = capturer(uri)
            ?: return CompletableFuture.completedFuture(vide())
        return repartirCapturee(capture, uri, voie, vide, computation)
    }

    /**
     * La variante À CAPTURE IMPOSÉE (V-H) : le corps du renommage refuse
     * un document introuvable par une erreur TYPIÉE (I8) au lieu de la
     * réponse vide — il capture LUI-MÊME puis répartit.
     */
    private fun <T : Any> repartirCapturee(
        capture: CaptureDocument,
        uri: String,
        voie: Int,
        vide: () -> T?,
        computation: (path: String, text: String) -> T?,
    ): CompletableFuture<T> {
        @Suppress("UNCHECKED_CAST")
        val avenir: CompletableFuture<T> =
            dispatcher.submitPriority<T?>(uri, voie, {
                val result = computation(capture.path, capture.text)
                // Invariant « 0 réponse périmée » : le document a muté pendant
                // le calcul — la réponse calculée ne part JAMAIS, la requête
                // suivante (déjà soumise par le client) sert l'état neuf.
                if (capture.snapshot != null && states.isExpired(capture.snapshot)) vide() else result
            }, vide) as CompletableFuture<T>
        return avenir
    }

    // ----------------------------------------------------------------- //
    // Survol, complétion, signatures (fiches 054/058/059)
    // ----------------------------------------------------------------- //

    override fun hover(params: HoverParams): CompletableFuture<Hover> {
        guard<Hover>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie NAVIGATION ; convention I9 : hover → null quand il n'y
        // a rien (le client a un repli) — jamais une structure vide.
        // Chien de garde V-A3 : le chronomètre court SUR LE WORKER du
        // répartiteur (le fil de lecture ne porte plus que la soumission).
        return repartirDocument<Hover>(uri, voieNavigation, { null }) { path, text ->
            guetterSlowness("hover") {
                // P3 : le module du document survolé voyage avec le survol
                // (le lien décompile l'emporte — la commande sonde le
                // moteur du module AVANT le défaut).
                val module = envLive?.moduleOf(path)
                withEngineFresh(path) { engine ->
                    engine?.hoverRiche(path, text, offsetOf(text, params.position))
                }?.let { hoverLsp(it.copy(module = module)) }
            }
        }
    }

    /** Le Hover LSP d'un survol riche (conventions fiche 057 : PLAINTEXT
     *  seul, MARKDOWN « ```java\n » + javadoc sinon). CHANTIER D : l'origine
     *  (fichier déclarant ≠ document courant) s'écrit en tête — « **Défini
     *  dans** fichier » — le saut reste textDocument/definition, la ligne
     *  INFORME (miroir du chantier L Kotlin : même libellé, même position).
     *  CHANTIER H : le hover d'un symbole BINAIRE porte le LIEN « source
     *  décompilée » — une ligne markdown finale qui informe l'accès ; le
     *  CLIENT CodeIDE la transforme en bouton (l'extension decompiledSource
     *  sert le contenu, fiche 054 ; un client standard l'affiche comme du
     *  texte informatif — aucune casse). */
    private fun hoverLsp(hover: jo.codeide.lsp.java.hover.HoverRiche): Hover {
        val origine = hover.origine?.let { "**Défini dans** `$it`\n\n" } ?: ""
        // Chantier H — la ligne d'accès à la source décompilée (symbole
        // binaire uniquement) : la convention maison `x-codeide.decompile`
        // porte le FQCN ; le client qui la connaît rend le bouton, les
        // autres l'ignorent (texte final du bloc markdown).
        // P3 : le lien embarque AUSSI le module quand le document survolé
        // n'est pas du défaut — `x-codeide.decompile://<module>/<fqcn>` ;
        // la commande sonde le moteur du module avant le défaut (le même
        // FQCN peut vivre dans plusieurs classpaths).
        val linkDecompilee = hover.fqcnBinary?.let {
            val target = if (hover.module.isNullOrEmpty()) it else "${hover.module}/${it}"
            "\n\n---\n*Source décompilée : `x-codeide.decompile://$target`*"
        } ?: ""
        val value = if (hover.documentation != null || origine.isNotEmpty() || linkDecompilee.isNotEmpty()) {
            val javadoc = hover.documentation ?: ""
            MarkupContent("markdown", "${origine}```java\n${hover.signature}\n```\n${javadoc}${linkDecompilee}")
        } else {
            MarkupContent("plaintext", hover.signature)
        }
        return Hover(value)
    }

    override fun completion(params: CompletionParams): CompletableFuture<Either<List<CompletionItem>, CompletionList>> {
        guard<Either<List<CompletionItem>, CompletionList>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie FRAPPE — la complétion ne patiente jamais derrière la
        // file de confort (inlay/actions) ; capture à la soumission (elle
        // remplace calculerFraiche : la position de la requête est relative
        // au texte À L'ÉMISSION — recalculer contre un texte muté y
        // appliquerait une position révolue ; l'époque à la livraison rend
        // la réponse vide honnête, la requête suivante sert l'état neuf).
        // Chien de garde V-A3 : le chronomètre court sur le worker.
        return repartirDocument(
            uri,
            voieFrappe,
            { Either.forRight(CompletionList(false, emptyList())) },
        ) { path, text ->
            val response = guetterSlowness("completion") {
                withEngineFresh(path) { engine ->
                    engine?.completer(path, text, offsetOf(text, params.position))
                }
            }
            val list = response
                ?: jo.codeide.lsp.java.completion.ResponseCompletion(
                    emptyList(),
                    0,
                    jo.codeide.lsp.java.completion.KindContext.UNKNOWN,
                )
            listCompletion(uri, text, list, params.position).let { Either.forRight(it) }
        }
    }

    /** La CompletionList LSP d'une réponse moteur (I12 : filterText = label
     *  sur CHAQUE item ; data = payload de classement x-codeide). Le texte
     *  est CELUI DE LA CAPTURE (V-H — jamais l'état vivant : le préfixe et
     *  le repère doivent correspondre aux coordonnées de la requête). */
    private fun listCompletion(
        uri: String,
        text: String,
        response: jo.codeide.lsp.java.completion.ResponseCompletion,
        position: Position,
    ): CompletionList {
        val map = LspConverter.map(text)
        val prefix = prefixAuCaret(text, map.offset(position))
        val context = ContextRanking(response.kind, prefix)
        val scorers = listOf(ScorerMapping(), ScorerCompatibility(), ScorerNature(), ScorerLength())
        val items = response.items.map { item ->
            val lsp = CompletionItem()
            lsp.label = item.label
            lsp.kind = CompletionItemKind.forValue(
                jo.codeide.lsp.java.completion.MappingKindsLsp.kindOf(item.nature).code,
            )
            item.detail?.let { lsp.detail = it }
            // I12 — filterText STRICTEMENT ÉGAL au label (fiche 058).
            lsp.filterText = item.label
            lsp.insertText = item.textInsertion ?: item.label
            if (item.extracted) lsp.insertTextFormat = InsertTextFormat.Snippet
            if (item.editsAdditional.isNotEmpty()) {
                lsp.additionalTextEdits = LspConverter.edits(item.editsAdditional, map)
            }
            item.marker?.let { lsp.data = mapOf("marqueur" to it) }
            // Le payload de classement (capability x-codeide.completionRanking) :
            // poids packé + matcher sérialisé — le re-filtrage local du
            // client (ADR 0012). Posé APRÈS le marqueur : le payload
            // complet voyage sous les clés maison.
            val weight = BoundaryRpc.WeightRpc(
                mapping = (scorers[0].weight(item, context) as Number).toInt(),
                compatibility = (scorers[1].weight(item, context) as Number).toInt(),
                nature = (scorers[2].weight(item, context) as Number).toInt(),
                length = (scorers[3].weight(item, context) as Number).toInt(),
            )
            val data = ServerCapabilityCatalog.dataItemRanking(
                weight.packe,
                prefix,
                MappingGraduated.LENGTH_MIN_SUB_CHAIN,
            )
            item.marker?.let { data.addProperty("marqueur", it) }
            // V-G : l'URI du document voyage dans data (le resolve en a
            // besoin pour relire le texte courant).
            data.addProperty("uri", uri)
            // V-G (ADR 0031 (f)) — l'import DIFFÉRÉ : quand le client sait
            // résoudre, l'édition d'auto-import est RETIRÉE de la liste (les
            // AUTRES éditions additionnelles — snippets — restent) et le
            // FQCN voyage dans data : le resolve de l'item CHOISI la
            // recalcule sur le texte courant (un seul calcul au lieu de N).
            val fqnImport = item.autoImportFqn ?: item.importStaticFqn
            if (capsResolveCompletion && fqnImport != null && lsp.additionalTextEdits != null) {
                lsp.additionalTextEdits = lsp.additionalTextEdits
                    ?.filterNot { it.newText.startsWith("import ") } ?: emptyList()
                data.addProperty("importFqn", fqnImport)
                data.addProperty("importStatique", item.importStaticFqn != null)
            }
            lsp.data = data
            lsp
        }
        val list = CompletionList(false, items)
        return list
    }

    /** Le mot tapé avant le caret (le préfixe du matcher sérialisé). */
    private fun prefixAuCaret(text: String, offset: Int): String {
        var start = offset
        while (start > 0 && text[start - 1].isJavaIdentifierPart()) start--
        return text.substring(start, offset)
    }

    override fun resolveCompletionItem(unresolved: CompletionItem): CompletableFuture<CompletionItem> {
        guard<CompletionItem>()?.let { return it }
        // V-G (ADR 0031 (f)) — le resolve RÉEL : l'édition d'AUTO-IMPORT de
        // l'item choisi est calculée ICI, sur le texte COURANT du document
        // (miroir exact des règles du calcul à la liste — [ImportsDifferes]).
        // Sans FQCN différé dans data : l'item revient TEL QUEL (jamais
        // d'édition fabriquée, jamais d'exception). Sur le fil, `data`
        // revient comme JsonObject (Gson) — lu par SON API, jamais par un
        // cast de Map.
        val data = unresolved.data as? com.google.gson.JsonObject
        val fqnImport = data?.get("importFqn")?.takeIf { it.isJsonPrimitive }?.asString
        val uri = data?.get("uri")?.takeIf { it.isJsonPrimitive }?.asString

        // CHANTIER C (14/11/2026) — la DOCUMENTATION au resolve (miroir du
        // chantier K Kotlin) : la javadoc de l'item proposé est calculée
        // ICI, à la demande (le popup ne paie que l'item choisi). Sources :
        // les sources ATTACHÉES du classpath (chantier A) pour un type du
        // classpath ; null honnête sinon (jamais fabriquée, R5). Le FQCN
        // exploitable : l'import différé, sinon le DÉTAIL de l'item quand
        // c'est un FQCN (types du classpath sans import nécessaire).
        val documentation = documentationAuResolve(unresolved, fqnImport)

        if (fqnImport == null || uri == null) {
            if (documentation == null) return CompletableFuture.completedFuture(unresolved)
            return CompletableFuture.completedFuture(withDocumentation(unresolved, documentation))
        }
        val static = data?.get("importStatique")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
        val document = documentOf(uri) ?: return CompletableFuture.completedFuture(unresolved)
        val (path, text) = document
        val edit = jo.codeide.lsp.java.imports.ImportsDifferes.edit(text, fqnImport, static)
            ?: return CompletableFuture.completedFuture(
                withDocumentation(unresolved, documentation ?: return CompletableFuture.completedFuture(unresolved)),
            )
        val map = LspConverter.map(text)
        val editImport = org.eclipse.lsp4j.TextEdit(
            map.range(jo.codeide.lsp.java.diagnostics.TextRange(edit.offset, edit.offset + edit.length)),
            edit.text,
        )
        val enrichi = CompletionItem()
        enrichi.label = unresolved.label
        enrichi.kind = unresolved.kind
        enrichi.detail = unresolved.detail
        enrichi.filterText = unresolved.filterText
        enrichi.insertText = unresolved.insertText
        enrichi.insertTextFormat = unresolved.insertTextFormat
        enrichi.data = unresolved.data
        if (documentation != null) enrichi.documentation =
            org.eclipse.lsp4j.jsonrpc.messages.Either.forRight(documentation)
        enrichi.additionalTextEdits = (unresolved.additionalTextEdits ?: emptyList()) + editImport
        return CompletableFuture.completedFuture(enrichi)
    }

    /**
     * La documentation (MarkupContent markdown) au resolve (chantier C) :
     * la javadoc des sources attachées du FQCN de l'item — l'import
     * différé D'ABORD (types hors paquet), puis le détail quand c'est un
     * FQCN pleinement qualifié (`android.app.Activity` — détail des types
     * du classpath). Null honnête : sans canal, sans FQCN, sans javadoc.
     */
    private fun documentationAuResolve(item: CompletionItem, fqnImport: String?): org.eclipse.lsp4j.MarkupContent? {
        val fqn = fqnImport ?: run {
            val detail = item.detail ?: return null
            // Un FQCN : segments en points, dernier segment capitalisé,
            // aucun espace (les signatures « int foo(int) » sont écartées).
            if (!detail.contains('.') || detail.contains(' ') || detail.contains('(')) return null
            if (detail.substringAfterLast('.').firstOrNull()?.isUpperCase() != true) return null
            detail
        }
        val javadoc = sourcesAttacheesServer()?.javadocType(fqn) ?: return null
        val nettoyeee = jo.codeide.lsp.java.hover.CleanerJavadocMarkdown.nettoyer(javadoc) ?: return null
        return org.eclipse.lsp4j.MarkupContent("markdown", nettoyeee)
    }

    /** L'item enrichi de sa documentation (chantier C), le reste inchangé. */
    private fun withDocumentation(item: CompletionItem, documentation: org.eclipse.lsp4j.MarkupContent): CompletionItem {
        val enrichi = CompletionItem()
        enrichi.label = item.label
        enrichi.kind = item.kind
        enrichi.detail = item.detail
        enrichi.filterText = item.filterText
        enrichi.insertText = item.insertText
        enrichi.insertTextFormat = item.insertTextFormat
        enrichi.data = item.data
        enrichi.additionalTextEdits = item.additionalTextEdits
        enrichi.documentation = org.eclipse.lsp4j.jsonrpc.messages.Either.forRight(documentation)
        return enrichi
    }

    /**
     * Les sources attachées du serveur (chantier C) : la première pose de
     * contexte les découvre (les jars plateforme du contexte DÉFAUT) —
     * paresseux, jamais deux constructions (une par serveur). En régime
     * FIGÉ (sans environnement d'hôte) : aucun canal (null honnête).
     */
    private fun sourcesAttacheesServer(): jo.codeide.lsp.java.classpath.SourcesAttachees? {
        return runCatching {
            sourcesAttacheesRef.get()?.let { return it }
            val jars = envLive?.jarsDefaut() ?: emptyList()
            val new = jo.codeide.lsp.java.classpath.SourcesAttachees(jars)
            if (!new.active) {
                new.close()
                return null
            }
            sourcesAttacheesRef.set(new)
            new
        }.getOrNull()
    }

    /** La référence des sources attachées du serveur (construction unique). */
    private val sourcesAttacheesRef = java.util.concurrent.atomic.AtomicReference<jo.codeide.lsp.java.classpath.SourcesAttachees?>()

    override fun signatureHelp(params: SignatureHelpParams): CompletableFuture<SignatureHelp> {
        guard<SignatureHelp>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie FRAPPE — l'aide de signature est le popup de frappe.
        // Chien de garde V-A3 : le chronomètre court sur le worker.
        return repartirDocument(uri, voieFrappe, {
            SignatureHelp().apply { signatures = emptyList() }
        }) { path, text ->
            val aide = guetterSlowness("signatureHelp") {
                withEngineFresh(path) { engine ->
                    engine?.signatureHelp(path, text, offsetOf(text, params.position))
                }
            }
            val response = SignatureHelp()
            response.signatures = aide?.signatures?.map { candidate ->
                SignatureInformation(candidate.label).apply {
                    parameters = candidate.parameters.map { ParameterInformation(it) }
                }
            } ?: emptyList()
            response.activeSignature = aide?.signatureActive
            response.activeParameter = aide?.parameterActive
            response
        }
    }

    // ----------------------------------------------------------------- //
    // Navigation (fiches 054/059 — définitions, références, surlignage)
    // ----------------------------------------------------------------- //

    override fun definition(params: DefinitionParams): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
        guard<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>>()?.let { return it }
        // V-H : voie NAVIGATION.
        return repartirDocument(
            params.textDocument.uri,
            voieNavigation,
            { Either.forLeft(emptyList()) },
        ) { path, text ->
            Either.forLeft(targetsNavigation(path, text, params))
        }
    }

    override fun typeDefinition(params: TypeDefinitionParams): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
        guard<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>>()?.let { return it }
        // V-H : voie NAVIGATION.
        return repartirDocument(
            params.textDocument.uri,
            voieNavigation,
            { Either.forLeft(emptyList()) },
        ) { path, text ->
            Either.forLeft(targetsNavigation(path, text, params))
        }
    }

    override fun implementation(params: ImplementationParams): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
        guard<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>>()?.let { return it }
        // V-H : voie NAVIGATION.
        return repartirDocument(
            params.textDocument.uri,
            voieNavigation,
            { Either.forLeft(emptyList()) },
        ) { path, text ->
            Either.forLeft(targetsNavigation(path, text, params))
        }
    }

    /** Les localisations LSP d'une requête de navigation (I9 : liste vide).
     *  Le couple (chemin, texte) est CELUI DE LA CAPTURE (V-H). */
    private fun targetsNavigation(path: String, text: String, params: TextDocumentPositionParams): List<Location> {
        val targets = withEngineFresh(path) { engine ->
            val m = engine ?: return@withEngineFresh emptyList()
            when (params) {
                is TypeDefinitionParams -> m.typeDefinition(path, text, offsetOf(text, params.position))
                is ImplementationParams -> m.implementation(path, text, offsetOf(text, params.position))
                else -> m.definition(path, text, offsetOf(text, params.position))
            }
        }
        return targets.mapNotNull { target -> locationOf(target) }
    }

    /** La Location d'une cible moteur (le repère du FICHIER PORTeur). */
    private fun locationOf(target: jo.codeide.lsp.java.navigation.TargetNavigation): Location? {
        val pathHolder = target.path?.toString() ?: LspConverter.pathOfUri(target.uri)
        val text = runCatching { pathHolder?.let { Files.readString(Path.of(it)) } }.getOrNull()
            ?: states.snapshot(target.uri)?.text
            ?: return Location(target.uri, Range(Position(0, 0), Position(0, 0)))
        return LspConverter.location(target, LspConverter.map(text))
    }

    override fun references(params: ReferenceParams): CompletableFuture<List<Location>> {
        guard<List<Location>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie NAVIGATION.
        //
        // LEVÉE DU CONFINEMENT (vague V-E — décision D1 du propriétaire,
        // 31/10/2026 ; ADR 0028). La parité stricte §10.4 avec le vendored
        // est FORMELLEMENT abandonnée pour `references` : le programme de
        // réécriture est terminé, la bascule est signée (v1.0.0) et le
        // propriétaire a amendé la décision du 28/10. La réponse rend les
        // usages MULTI-FICHIERS réels du moteur (exhaustifs par clé de
        // binding — rappel = oracle au banc :java:benchUsages), la gate
        // « taille attendue = 1 » de la fiche 054 est INVERSÉE (borne
        // « 2 exactement » : la déclaration T.java ET l'appel U.java).
        // Un client ancien qui s'appuyait sur le confinement consomme ce
        // qu'il veut de la liste (ADR 0028 : « refus de complexifier ») ;
        // la capability maison versionnée `x-codeide.usages` (champ
        // `experimental`) annonce le comportement multi-fichiers, et le
        // RPC maison `textDocument/usagesGroupes` sert la vue groupée.
        // V-F1 : le balayage passe par le protocole d'époque (rejeu au
        // swap, coupure fine par fichier — jamais d'usages périmés).
        return repartirDocument(uri, voieNavigation, { emptyList() }) { path, text ->
            val usages = withEngineFresh(path) { engine ->
                // Robustesse banc projet réel (04/12/2026) : un client peut
                // omettre `context` (champ requis par la spec, mais absent
                // de clients réels) — un `null` NE FAIT JAMAIS échouer la
                // requête en erreur interne ; la déclaration est exclue par
                // défaut (lecture stricte de « références »).
                engine?.references(path, text, offsetOf(text, params.position), params.context?.isIncludeDeclaration ?: false)
            } ?: return@repartirDocument emptyList()
            // Conversion offset → ligne/colonne : le repère du FICHIER
            // PORTEUR de chaque usage (l'ancien confinement convertissait
            // toujours avec le repère du document interrogé — cela ne restait
            // vrai que pour lui). Les usages des AUTRES fichiers vivent sur
            // leur texte DISQUE (celui que le moteur a analysé), l'overlay
            // ouvert ne servant que de repli si le disque est illisible.
            val mapCurrent = LspConverter.map(text)
            val reperesHolders = HashMap<String, LspConverter.Map>()
            val locations = ArrayList<Location>(usages.size)
            for (usage in usages) {
                val map = if (usage.path == path) mapCurrent
                else reperesHolders.getOrPut(usage.path) { mapOfHolder(usage.path) }
                locations.add(Location(LspConverter.uriOfFile(usage.path), map.range(usage.range)))
            }
            locations
        }
    }

    /**
     * Le repère du FICHIER PORTEUR d'un usage inter-fichiers : le texte
     * DISQUE d'abord (le moteur analyse les voisins sur disque — les plages
     * rendues s'y réfèrent), l'overlay ouvert en repli, puis un repère VIDE
     * (chaque position se borne à 0:0 — même repli que [localisationDe],
     * jamais d'échec de requête pour un fichier disparu).
     *
     * @param cheminPorteur le chemin du fichier porteur de l'usage.
     * @return le repère indexé du texte porteur.
     */
    private fun mapOfHolder(pathHolder: String): LspConverter.Map {
        val textHolder = runCatching { Files.readString(Path.of(pathHolder)) }.getOrNull()
            ?: states.snapshot(LspConverter.uriOfFile(pathHolder))?.text
            ?: return LspConverter.map("")
        return LspConverter.map(textHolder)
    }

    override fun documentHighlight(params: DocumentHighlightParams): CompletableFuture<List<DocumentHighlight>> {
        guard<List<DocumentHighlight>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie NAVIGATION (la requête la plus fréquente de la
        // tempête d'appareil — un déplacement de caret) ; supersession par
        // voie : seule la plus récente patiente. Chien de garde V-A3 : le
        // chronomètre court sur le worker.
        return repartirDocument(uri, voieNavigation, { emptyList() }) { path, text ->
            val highlights = guetterSlowness("documentHighlight") {
                withEngineFresh(path) { engine ->
                    engine?.highlights(path, text, offsetOf(text, params.position))
                }
            } ?: return@repartirDocument emptyList()
            val map = LspConverter.map(text)
            highlights.map { LspConverter.highlighting(it, map) }
        }
    }

    /**
     * CHANTIER I (14/11/2026) — `textDocument/documentLink` : les
     * références `{@link Foo}` / `{@link Foo#bar()}` / `{@link pkg.Foo}`
     * de la javadoc du document deviennent des LIENS vers la définition —
     * le fichier source du projet quand il y vit (URI fichier), la forme
     * `jdt://decompiled/<fqcn>` quand c'est un binaire (le client appelle
     * decompiledSource — fiche 049). Un lien NON résolu est OMIS (jamais
     * fabriqué — R5). La résolution du nom simple passe par les IMPORTS
     * de l'unité (java.app.Activity depuis `import android.app.Activity`),
     * sinon le nom qualifié direct, sinon l'annuaire par nom simple.
     */
    override fun documentLink(params: org.eclipse.lsp4j.DocumentLinkParams): CompletableFuture<List<org.eclipse.lsp4j.DocumentLink>> {
        guard<List<org.eclipse.lsp4j.DocumentLink>>()?.let { return it }
        val uri = params.textDocument.uri
        return repartirDocument<List<org.eclipse.lsp4j.DocumentLink>>(uri, voieComfort, { emptyList() }) { path, text ->
            linksJavadoc(path, text, uri)
        }
    }

    /**
     * Les liens `{@link}` d'un texte Java (chantier I) : scan borné des
     * commentaires javadoc, résolution du premier segment (type) par
     * imports puis annuaire. Le LIEN couvre le NOM du type dans le tag.
     */
    private fun linksJavadoc(path: String, text: String, uri: String): List<org.eclipse.lsp4j.DocumentLink> {
        val engine = engineFor(path) ?: return emptyList()
        val links = ArrayList<org.eclipse.lsp4j.DocumentLink>()
        val map = LspConverter.map(text)
        // Les imports de l'unité : nom simple → FQCN.
        val imports = Regex("(?m)^\\s*import\\s+(?:static\\s+)?([\\w.]+)\\s*;")
            .findAll(text)
            .associate { it.groupValues[1].substringAfterLast('.') to it.groupValues[1] }
        var cursor = 0
        while (true) {
            val opening = text.indexOf("{@link", cursor) ?: -1
            if (opening < 0) break
            // Le nom : jusqu'à '}', '#' ou blanc.
            var i = opening + "{@link".length
            while (i < text.length && text[i].isWhitespace()) i++
            val startName = i
            while (i < text.length && (text[i].isJavaIdentifierPart() || text[i] == '.')) i++
            val name = text.substring(startName, i)
            cursor = if (i < text.length && text[i] == '}') i + 1 else i
            if (name.isEmpty()) continue
            // Résolution : qualifié direct, import, ou annuaire par nom simple.
            val fqcn = when {
                name.contains('.') -> name
                imports.containsKey(name) -> imports[name]
                else -> null
            } ?: runCatching {
                engine.registryPublic()?.fqcnForNameSimple(name)?.firstOrNull { !it.contains('$') }
            }.getOrNull() ?: continue
            // La cible : source du projet, sinon décompilée binaire.
            val target = runCatching { engine.fileSourceOf(fqcn)?.toUri()?.toString() }.getOrNull()
                ?: "jdt://decompiled/${fqcn.replace('.', '/')}"
            links.add(
                org.eclipse.lsp4j.DocumentLink(
                    org.eclipse.lsp4j.Range(
                        map.position(startName),
                        map.position(startName + name.length),
                    ),
                    target,
                ),
            )
            if (links.size >= CAP_LINKS) break
        }
        return links
    }

    /**
     * CHANTIER J (14/11/2026) — `textDocument/documentDiagnostic` : le
     * mode PULL des diagnostics (LSP 3.17) — le client moderne TIRE les
     * diagnostics au lieu d'attendre la publication push (qui reste le
     * chemin par défaut, fiche 059 inchangée). La MÊME diagnose moteur
     * que le publicateur (`moteur.diagnose`), calculée À LA DEMANDE sur
     * le texte VIVANT du document (overlay puis disque, convention I9) ;
     * le résultat voyage en `RelatedFullDocumentDiagnosticReport` (les
     * diagnostics du document, sans rapport lié — le serveur ne pose pas
     * d'identifier de rapport : chaque tir est complet).
     */
    override fun diagnostic(params: org.eclipse.lsp4j.DocumentDiagnosticParams): CompletableFuture<org.eclipse.lsp4j.DocumentDiagnosticReport> {
        guard<org.eclipse.lsp4j.DocumentDiagnosticReport>()?.let { return it }
        val uri = params.textDocument.uri
        val document = documentOf(uri)
            ?: return CompletableFuture.completedFuture(reportDiagnosticVide())
        val (path, text) = document
        val engine = engineFor(path)
            ?: return CompletableFuture.completedFuture(reportDiagnosticVide())
        // Voie CONFORT (V-H) : le pull ne patiente jamais derrière la
        // frappe ; la diagnose est le même calcul que le publicateur.
        return repartirDocument<org.eclipse.lsp4j.DocumentDiagnosticReport>(uri, voieComfort, { reportDiagnosticVide() }) { _, _ ->
            val diagnostics = runCatching { engine.diagnose(path, text) }.getOrDefault(emptyList())
            val map = LspConverter.map(text)
            org.eclipse.lsp4j.DocumentDiagnosticReport(
                org.eclipse.lsp4j.RelatedFullDocumentDiagnosticReport().apply {
                    items = diagnostics.map { LspConverter.diagnostic(it, map).lsp }
                },
            )
        }
    }

    /** Le rapport pull VIDE (document inconnu, moteur absent — I9). */
    private fun reportDiagnosticVide(): org.eclipse.lsp4j.DocumentDiagnosticReport =
        org.eclipse.lsp4j.DocumentDiagnosticReport(
            org.eclipse.lsp4j.RelatedFullDocumentDiagnosticReport().apply { items = emptyList() },
        )

    /**
     * P2 (15/11/2026) — `workspace/diagnostic` : le tir des diagnostics
     * de TOUT l'espace (LSP 3.17, suite du chantier J). Le serveur ne
     * pose pas d'identifier de rapport : chaque tir est COMPLET — les
     * documents OUVERTS rendent leur forme PLEINE (WorkspaceFullDocument
     * DiagnosticReport, la même diagnose moteur que documentDiagnostic),
     * les autres n'apparaissent PAS (l'unchanged n'a de sens que pour un
     * serveur à identifiants ; rendre « unchanged » sans identifiant
     * serait un mensonge). Les documents XML sont SAUTÉS (ADR 0032 : le
     * serveur XML les porte). Voie CONFORT, soumission SANS fichier (une
     * seule tâche pour tout l'espace) ; le remplacement honnête d'un
     * arrêt est la liste VIDE.
     */
    override fun diagnostic(params: org.eclipse.lsp4j.WorkspaceDiagnosticParams): CompletableFuture<org.eclipse.lsp4j.WorkspaceDiagnosticReport> {
        guard<org.eclipse.lsp4j.WorkspaceDiagnosticReport>()?.let { return it }
        val uris = states.urisOpened().filterNot { it.endsWith(".xml") }
        return dispatcher.submitPriority(
            null,
            voieComfort,
            {
                val items = ArrayList<org.eclipse.lsp4j.WorkspaceFullDocumentDiagnosticReport>(uris.size)
                for (uri in uris) {
                    val document = documentOf(uri) ?: continue
                    val (path, text) = document
                    val engine = engineFor(path) ?: continue
                    val diagnostics = runCatching { engine.diagnose(path, text) }.getOrDefault(emptyList())
                    val map = LspConverter.map(text)
                    items.add(
                        org.eclipse.lsp4j.WorkspaceFullDocumentDiagnosticReport(
                            diagnostics.map { LspConverter.diagnostic(it, map).lsp },
                            uri,
                            (states.snapshot(uri)?.version ?: 0L).toInt(),
                        ),
                    )
                }
                @Suppress("UNCHECKED_CAST")
                org.eclipse.lsp4j.WorkspaceDiagnosticReport(items as List<org.eclipse.lsp4j.WorkspaceDocumentDiagnosticReport>)
            },
            { org.eclipse.lsp4j.WorkspaceDiagnosticReport(emptyList()) },
        )
    }

    override fun documentSymbol(params: DocumentSymbolParams): CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> {
        guard<List<Either<SymbolInformation, DocumentSymbol>>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val symbols = withEngineFresh(path) { engine ->
                engine?.let { SymbolsDocument(it).symbols(path, text) }
            } ?: return@repartirDocument emptyList()
            symbols.map { Either.forRight(it) }
        }
    }

    // ----------------------------------------------------------------- //
    // Formatage (fiches 054/058 — plein document, plage, à la frappe)
    // ----------------------------------------------------------------- //

    override fun formatting(params: DocumentFormattingParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT. Session 5 : le STYLE vient des options LSP
        // (clé `style` = google|android|eclipse|custom + indentSize/lineWidth).
        val style = StyleFormatting.sinceOptions(
            params.options?.properties?.get("style"),
            params.options?.properties?.get("indentSize")?.toIntOrNull(),
            params.options?.properties?.get("lineWidth")?.toIntOrNull(),
        )
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val formatted = withEngineFresh(path) { engine -> engine?.format(text, style) }
            if (formatted == null || formatted == text) return@repartirDocument emptyList()
            // Une édition pleine page : le texte reconstruit EST le texte
            // formaté (fiche 054 : « le texte reconstruit ... contient
            // “int x = 1;” précédé de 8 espaces »).
            val map = LspConverter.map(text)
            val range = Range(Position(0, 0), map.position(text.length))
            listOf(TextEdit(range, formatted))
        }
    }

    override fun rangeFormatting(params: DocumentRangeFormattingParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT. Session 5 : le style des options, miroir
        // du formatage du document entier.
        val style = StyleFormatting.sinceOptions(
            params.options?.properties?.get("style"),
            params.options?.properties?.get("indentSize")?.toIntOrNull(),
            params.options?.properties?.get("lineWidth")?.toIntOrNull(),
        )
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val map = LspConverter.map(text)
            val start = map.offset(params.range.start)
            val end = map.offset(params.range.end)
            val edits = withEngineFresh(path) { engine ->
                engine?.editsFormattingRange(text, start, end - start, style)
            }
            edits?.let { LspConverter.edits(it, map) } ?: emptyList()
        }
    }

    override fun onTypeFormatting(params: DocumentOnTypeFormattingParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val map = LspConverter.map(text)
            val offset = map.offset(params.position)
            // Fiche 058 : no-op (liste VIDE) si le caractère tapé ne
            // correspond pas au caractère à la position.
            val range = withEngineFresh(path) { engine ->
                engine?.rangeFormattable(path, text, offset, params.ch.singleOrNull() ?: ' ')
            } ?: return@repartirDocument emptyList()
            val edits = withEngineFresh(path) { engine ->
                engine?.editsFormattingRange(text, range.startOffset, range.endOffset - range.startOffset)
            }
            edits?.let { LspConverter.edits(it, map) } ?: emptyList()
        }
    }

    // ----------------------------------------------------------------- //
    // Sélection, pliage, inlay, jetons sémantiques (fiches 058/059)
    // ----------------------------------------------------------------- //

    override fun selectionRange(params: SelectionRangeParams): CompletableFuture<List<SelectionRange>> {
        guard<List<SelectionRange>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val map = LspConverter.map(text)
            val chains = withEngineFresh(path) { engine ->
                engine?.chainsSelection(path, text, params.positions.map { map.offset(it) })
            } ?: return@repartirDocument emptyList()
            chains.mapNotNull { chain ->
                chain?.let { SelectionRangeLsp.ofChain(it, map) }
            }
        }
    }

    override fun foldingRange(params: FoldingRangeRequestParams): CompletableFuture<List<FoldingRange>> {
        guard<List<FoldingRange>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            // I9 : liste non-null VIDE (moteur utilisable + aucun pli).
            val map = LspConverter.map(text)
            val plis = withEngineFresh(path) { engine -> engine?.plis(text) }
                ?: return@repartirDocument emptyList()
            plis.map { pli ->
                val start = map.position(pli.start)
                val end = map.position(pli.end)
                FoldingRange(start.line, end.line).apply {
                    startCharacter = start.character
                    endCharacter = end.character
                    kind = pli.kind.labelLsp
                    collapsedText = pli.textReplie
                }
            }
        }
    }

    override fun inlayHint(params: InlayHintParams): CompletableFuture<List<InlayHint>> {
        guard<List<InlayHint>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT — l'inlay est la requête la plus coûteuse de
        // la tempête d'appareil ; supersession par voie : seule la plus
        // récente patiente, la frappe la rend caduque. Chien de garde
        // V-A3 : le chronomètre court sur le worker.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val indices = guetterSlowness("inlayHint") {
                withEngineFresh(path) { engine -> engine?.inlayHints(path, text) }
            } ?: return@repartirDocument emptyList()
            val map = LspConverter.map(text)
            indices.map { index ->
                InlayHint(map.position(index.offset), Either.forLeft(index.label)).apply {
                    kind = InlayHintKind.forValue(index.kind.codeLsp)
                    paddingLeft = index.paddingLeft
                    paddingRight = index.paddingDroit
                }
            }
        }
    }

    override fun semanticTokensFull(params: SemanticTokensParams): CompletableFuture<SemanticTokens> {
        guard<SemanticTokens>()?.let { return it }
        // V-G (ADR 0031 (a)) : la coloration SÉMANTIQUE sur bindings — la
        // réponse est le VECTEUR ENCODÉ EN DELTAS RELATIFS (5 entiers par
        // jeton : deltaLigne, deltaColonne, longueur, type, modificateurs).
        // Document absent ou moteur introuvable : data VIDE (I9 — jamais
        // null, jamais d'exception).
        val uri = params.textDocument.uri
        // V-H : voie CONFORT.
        return repartirDocument(uri, voieComfort, { SemanticTokens(ArrayList()) }) { path, text ->
            val tokens = withEngineFresh(path) { engine ->
                engine?.tokensSemantic(path, text)
            } ?: return@repartirDocument SemanticTokens(ArrayList())
            val map = LspConverter.map(text)
            val data = ArrayList<Int>(tokens.size * 5)
            var linePrevious = 0
            var columnPrevious = 0
            for (token in tokens) {
                val range = map.range(jo.codeide.lsp.java.diagnostics.TextRange(token.offset, token.offset + token.length))
                val line = range.start.line
                val column = range.start.character
                data.add(line - linePrevious)
                data.add(if (line == linePrevious) column - columnPrevious else column)
                data.add(token.length)
                data.add(ServerCapabilityCatalog.TYPES_LEGEND_SEMANTIC.indexOf(nameTypeLsp(token.kind)).let { if (it < 0) 0 else it })
                data.add(modifiersLsp(token))
                linePrevious = line
                columnPrevious = column
            }
            SemanticTokens(data)
        }
    }

    // ----------------------------------------------------------------- //
    // Renommage (fiches 054/059 — prepareRename, rename, erreur typée)
    // ----------------------------------------------------------------- //

    override fun prepareRename(params: PrepareRenameParams): CompletableFuture<Either3<Range, PrepareRenameResult, org.eclipse.lsp4j.PrepareRenameDefaultBehavior>> {
        guard<Either3<Range, PrepareRenameResult, org.eclipse.lsp4j.PrepareRenameDefaultBehavior>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie NAVIGATION.
        //
        // Complément de catalogue (ADR 0032) — rename DEPUIS UN XML : la
        // ressource au caret d'un document XML du module (déclaration
        // name="…" des values ou référence @type/…) se prépare comme
        // depuis le code Java.
        return repartirDocument<Either3<Range, PrepareRenameResult, org.eclipse.lsp4j.PrepareRenameDefaultBehavior>>(
            uri,
            voieNavigation,
            { null },
        ) { path, text ->
            if (uri.endsWith(".xml")) {
                val preparationXml = withEngineFresh(path) { _ ->
                    serviceRename?.prepareRenameXml(path, text, offsetOf(text, params.position))
                }
                return@repartirDocument preparationXml?.let {
                    Either3.forSecond(
                        PrepareRenameResult(
                            LspConverter.map(text).range(it.range),
                            it.placeholder,
                        ),
                    )
                }
            }
            val preparation = withEngineFresh(path) { _ ->
                serviceRename?.prepareRename(path, text, offsetOf(text, params.position))
            }
            // Null = pas renommable à cette position (le client désactive le
            // rename) — la fiche 054 teste le cas NON-null (le champ, forme
            // plage).
            preparation?.let {
                Either3.forSecond(
                    PrepareRenameResult(
                        LspConverter.map(text).range(it.range),
                        it.placeholder,
                    ),
                )
            }
        }
    }

    override fun rename(params: RenameParams): CompletableFuture<WorkspaceEdit> {
        guard<WorkspaceEdit>()?.let { return it }
        val uri = params.textDocument.uri
        val service = serviceRename
        // V-H : voie NAVIGATION — le geste explicite du renommage. Le
        // document introuvable garde son refus TYPIÉ (I8 — jamais un
        // WorkspaceEdit vide silencieux), la capture est faite AVANT la
        // répartition.
        //
        // Complément de catalogue (ADR 0032) — rename DEPUIS UN XML : la
        // MÊME propagation multi-fichiers (code Java + XML), le document
        // XML courant servi depuis son tampon OUVERT.
        val capture = capturer(uri)
            ?: return refused(ResponseErrorCode.RequestFailed, "Aucun symbole renommable")
        return repartirCapturee(capture, uri, voieNavigation, {
            WorkspaceEdit()
        }) { path, text ->
            if (uri.endsWith(".xml")) {
                if (service == null || engineFor(path) == null) {
                    throw ResponseErrorException(
                        ResponseError(ResponseErrorCode.RequestFailed, "Aucun symbole renommable", null),
                    )
                }
                return@repartirCapturee try {
                    val edit = withEngineFresh(path) { _ ->
                        service.renameXml(uri, path, text, offsetOf(text, params.position), params.newName)
                    }
                    workspaceLsp(edit)
                } catch (e: RenameWithoutTarget) {
                    throw ResponseErrorException(
                        ResponseError(ResponseErrorCode.RequestFailed, e.message ?: "Aucun symbole renommable", null),
                    )
                }
            }
            // Régime vivant : la garde moteur passe par le ROUTAGE du document
            // renommé (fiche 047) — le champ figé resterait null en mode
            // environnement et rejetterait le rename à tort.
            if (service == null || engineFor(path) == null) {
                // I8 — erreur TYPIE RequestFailed (-32803), message FR contenant
                // « Aucun symbole renommable » (fiche 059) — jamais un
                // WorkspaceEdit vide silencieux. Le rejet passe par un FUTUR
                // EN ERREUR (le contrat d'lsp4j : un throw synchrone serait
                // reformé en InternalError par la couche réflexive).
                throw ResponseErrorException(
                    ResponseError(ResponseErrorCode.RequestFailed, "Aucun symbole renommable", null),
                )
            }
            // V-F1 : le renommage entier vit sous le protocole d'époque du
            // document CIBLE — un swap pendant les phases rejeue le calcul
            // (jamais d'éditions mixtes de deux époques).
            try {
                val edit = withEngineFresh(path) { _ ->
                    service.rename(uri, path, text, offsetOf(text, params.position), params.newName)
                }
                workspaceLsp(edit)
            } catch (e: RenameWithoutTarget) {
                throw ResponseErrorException(
                    ResponseError(ResponseErrorCode.RequestFailed, e.message ?: "Aucun symbole renommable", null),
                )
            }
        }
    }

    /** Le WorkspaceEdit LSP d'une édition moteur (forme négociée). */
    private fun workspaceLsp(edit: jo.codeide.lsp.java.rename.EditWorkspace): WorkspaceEdit {
        val space = WorkspaceEdit()
        if (edit.changes != null) {
            val changes = LinkedHashMap<String, List<TextEdit>>()
            for ((uriFile, edits) in edit.changes) {
                val text = documentOf(uriFile)?.second
                    ?: runCatching { Files.readString(Path.of(uriFile.removePrefix("file://"))) }.getOrNull()
                    ?: ""
                changes[uriFile] = LspConverter.edits(edits, LspConverter.map(text))
            }
            space.changes = changes
        }
        edit.documentChanges?.let { documents ->
            space.documentChanges = documents.map { doc ->
                val text = documentOf(doc.uri)?.second
                    ?: runCatching { Files.readString(Path.of(doc.uri.removePrefix("file://"))) }.getOrNull()
                    ?: ""
                val identifiant = org.eclipse.lsp4j.VersionedTextDocumentIdentifier()
                identifiant.uri = doc.uri
                identifiant.version = doc.version?.toInt()
                val element = org.eclipse.lsp4j.TextDocumentEdit()
                element.textDocument = identifiant
                element.edits = LspConverter.edits(doc.edits, LspConverter.map(text))
                Either.forLeft<org.eclipse.lsp4j.TextDocumentEdit, org.eclipse.lsp4j.ResourceOperation>(element)
            }
        }
        return space
    }

    // ----------------------------------------------------------------- //
    // Actions de code et lentilles (fiches 055/058/063)
    // ----------------------------------------------------------------- //

    override fun codeAction(params: CodeActionParams): CompletableFuture<List<Either<Command, CodeAction>>> {
        guard<List<Either<Command, CodeAction>>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT — la tempête d'appareil en fait une requête
        // fréquente (chaque frappe/déplacement de caret).
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            // V-D (ADR 0027) : le filtre `only` de LSP 3.17 — un kind est
            // servi s'il ÉGALE une valeur demandée ou la PROLONGE (préfixe
            // hiérarchique) ; sans `only`, tout est servi (quickfixes +
            // intentions + générateurs).
            val only = params.context.only
            fun request(kind: String): Boolean =
                only == null || only.isEmpty() || matchesKind(kind, only)
            // Les diagnostics du contexte voyagent en forme moteur (le
            // service N6 consomme les diagnostics moteur). P5 : la liste
            // peut être ABSENTE du fil (un client qui omet diagnostics —
            // lsp4j la rend null) — vide honnête, jamais de NPE.
            val diagnosticsEngine = (params.context.diagnostics ?: emptyList()).mapNotNull { diagnostic ->
                diagnosticToEngine(diagnostic)
            }
            // V-F1 : les actions vivent sous le protocole d'époque du document
            // (rejeu au swap, jamais de correcteurs périmés).
            val actions = withEngineFresh(path) { engine ->
                val m = engine ?: return@withEngineFresh emptyList()
                val result = mutableListOf<jo.codeide.lsp.java.codeactions.ActionCode>()
                if (request("quickfix")) {
                    result.addAll(jo.codeide.lsp.java.codeactions.ServiceActionsCode(m).actions(path, text, diagnosticsEngine))
                }
                if (request("source.organizeImports")) {
                    m.organizeImportsEdits(path, text)?.let { edits ->
                        result.add(
                            jo.codeide.lsp.java.codeactions.ActionCode(
                                "source.organizeImports",
                                "Organiser les imports",
                                jo.codeide.lsp.java.codeactions.ModCommande.EditsText(edits),
                            ),
                        )
                    }
                }
                // Intentions + générateurs (V-D) : sans `only` tout est servi ;
                // avec `only`, seules les actions dont le KIND correspond.
                if (only == null || only.isEmpty()) {
                    val start = offsetOf(text, params.range.start)
                    val end = offsetOf(text, params.range.end)
                    result.addAll(m.intents(path, text, start, end))
                } else {
                    val start = offsetOf(text, params.range.start)
                    val end = offsetOf(text, params.range.end)
                    result.addAll(m.intents(path, text, start, end).filter { matchesKind(it.kind, only) })
                }
                result
            } ?: return@repartirDocument emptyList()
            val map = LspConverter.map(text)
            actions.map { action -> Either.forRight(LspConverter.actionCode(action, uri, map)) }
        }
    }

    override fun resolveCodeAction(unresolved: CodeAction): CompletableFuture<CodeAction> {
        guard<CodeAction>()?.let { return it }
        // V-D (ADR 0027 (f)) : la résolution d'une commande DIFFÉRÉE — la
        // liste n'a transporté que (clé, arguments, uri) ; les éditions se
        // recalculent DÉTERMINISTEMENT depuis la source courante. Une
        // action EAGER (édits déjà portés) revient TELLE QUELLE.
        val data = (unresolved.data as? com.google.gson.JsonObject)
        val key = data?.get("cle")?.takeIf { it.isJsonPrimitive }?.takeIf { p -> p.asJsonPrimitive.isString }?.asString
        val uri = data?.get("uri")?.takeIf { it.isJsonPrimitive }?.takeIf { p -> p.asJsonPrimitive.isString }?.asString
        val arguments = (data?.get("arguments") as? com.google.gson.JsonArray)
            ?.mapNotNull { element -> (element as? com.google.gson.JsonPrimitive)?.takeIf { p -> p.isString }?.asString }
            .orEmpty()
        if (key == null || uri == null) {
            return CompletableFuture.completedFuture(unresolved)
        }
        val document = documentOf(uri) ?: return CompletableFuture.completedFuture(unresolved)
        val (path, text) = document
        // V-D3 : la résolution MULTI-FICHIERS d'abord (change signature —
        // les appelants, suppression hiérarchique — chaque maillon, inline
        // de constante PROJET, création de champ — le type déclarant peut
        // vivre ailleurs) : les éditions par fichier deviennent une map
        // URI → éditions (le document courant sous SON URI, les autres
        // sous `file://<chemin>`, convention du renommage N5).
        val project = withEngineFresh(path) { engine ->
            engine?.resolveActionProject(path, text, key, arguments)
        }
        if (project != null && project.isNotEmpty()) {
            val editsPerUri = java.util.LinkedHashMap<String, List<org.eclipse.lsp4j.TextEdit>>()
            for ((file, edits) in project) {
                if (edits.isEmpty()) continue
                val uriFile = if (file == path) uri else "file://$file"
                val mapFile = if (file == path) {
                    LspConverter.map(text)
                } else {
                    val textFile = try {
                        java.nio.file.Path.of(file).toFile().readText()
                    } catch (_: Exception) {
                        null
                    }
                    if (textFile != null) LspConverter.map(textFile) else continue
                }
                editsPerUri[uriFile] = LspConverter.edits(edits, mapFile)
            }
            if (editsPerUri.isNotEmpty()) {
                unresolved.edit = org.eclipse.lsp4j.WorkspaceEdit().apply { changes = editsPerUri }
            }
            return CompletableFuture.completedFuture(unresolved)
        }
        val edits = withEngineFresh(path) { engine ->
            engine?.resolveAction(path, text, key, arguments)
        } ?: return CompletableFuture.completedFuture(unresolved)
        if (edits == null || edits.isEmpty()) {
            return CompletableFuture.completedFuture(unresolved)
        }
        val map = LspConverter.map(text)
        unresolved.edit = org.eclipse.lsp4j.WorkspaceEdit().apply {
            changes = java.util.Collections.singletonMap(uri, LspConverter.edits(edits, map))
        }
        return CompletableFuture.completedFuture(unresolved)
    }

    /**
     * Vrai ssi le kind répond à une demande `only` de LSP 3.17 : égalité
     * OU prolongement hiérarchique (« source » demande
     * « source.organizeImports » ; « source.organizeImports » ne demande
     * PAS « source.generate »).
     */
    private fun matchesKind(kind: String, only: List<String>): Boolean =
        only.any { value -> kind == value || kind.startsWith("$value.") }

    /** Le diagnostic moteur d'un diagnostic LSP (aller-retour codeAction). */
    private fun diagnosticToEngine(diagnostic: Diagnostic): jo.codeide.lsp.java.diagnostics.Diagnostic? {
        val severity = when (diagnostic.severity) {
            org.eclipse.lsp4j.DiagnosticSeverity.Error -> jo.codeide.lsp.java.diagnostics.Severity.ERROR
            org.eclipse.lsp4j.DiagnosticSeverity.Warning -> jo.codeide.lsp.java.diagnostics.Severity.WARNING
            else -> jo.codeide.lsp.java.diagnostics.Severity.INFO
        }
        val document = documentOf(diagnostic.source ?: "")?.second ?: ""
        val map = LspConverter.map(document)
        val code = (diagnostic.code as? String)?.removePrefix(LspConverter.PREFIX_CODE_ECJ)
        // La plage LSP → offsets absolus.
        val start = map.offset(diagnostic.range.start)
        val end = map.offset(diagnostic.range.end)
        return jo.codeide.lsp.java.diagnostics.Diagnostic(
            severity = severity,
            message = diagnostic.message,
            range = jo.codeide.lsp.java.diagnostics.TextRange(start, end),
            code = code,
        )
    }

    override fun codeLens(params: CodeLensParams): CompletableFuture<List<CodeLens>> {
        guard<List<CodeLens>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT. V-F1 : les lentilles vivent sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val lenses = withEngineFresh(path) { engine ->
                val m = engine ?: return@withEngineFresh null
                LensesCode(m, states).lenses(uri, path, text)
            } ?: return@repartirDocument emptyList()
            lenses
        }
    }

    override fun resolveCodeLens(unresolved: CodeLens): CompletableFuture<CodeLens> {
        guard<CodeLens>()?.let { return it }
        // L'ancre (uri) transportée par la lentille route le moteur du
        // document PORTEUR (fiche 047) — le resolve sans ancre retombe
        // sur le moteur défaut, et [LentillesCode.resoudre] rend la
        // lentille TELLE QUELLE faute d'uri/offset complets.
        val uriLens = fieldDataChain(unresolved.data, "uri")
        val pathLens = uriLens?.let { LspConverter.pathOfUri(it) } ?: uriLens ?: ""
        // V-F1 : le resolve vit sous le protocole d'époque de l'ancre.
        val resolved = withEngineFresh(pathLens) { engine ->
            val m = engine ?: return@withEngineFresh unresolved
            LensesCode(m, states).resolve(unresolved)
        } ?: return CompletableFuture.completedFuture(unresolved)
        return CompletableFuture.completedFuture(resolved)
    }

    // ----------------------------------------------------------------- //
    // Hiérarchies de types et d'appels (fiche 058/018)
    // ----------------------------------------------------------------- //

    override fun prepareTypeHierarchy(params: TypeHierarchyPrepareParams): CompletableFuture<List<TypeHierarchyItem>> {
        guard<List<TypeHierarchyItem>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT. V-F1 : la préparation vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val target = withEngineFresh(path) { engine ->
                val m = engine ?: return@withEngineFresh null
                val offset = offsetOf(text, params.position)
                m.typeAuCaret(path, text, offset)
                    // Convention contextType (fiche 058) : un caret SANS référence
                    // dans le corps d'un type rend le type ENGLOBANT — le moteur
                    // sert les références et déclarations (fiche 018), la couche
                    // protocole complète l'englobant ; avant toute déclaration
                    // (« package ») → liste VIDE.
                    ?: typeEnglobant(m, path, text, offset, uri)
            } ?: return@repartirDocument emptyList()
            listOfNotNull(target?.let { itemTypeHierarchy(it) })
        }
    }

    override fun typeHierarchySupertypes(params: TypeHierarchySupertypesParams): CompletableFuture<List<TypeHierarchyItem>> {
        guard<List<TypeHierarchyItem>>()?.let { return it }
        val element = params.item
        val (uri, offset) = ancreOf(element.data)
        if (uri == null || offset == null) return CompletableFuture.completedFuture(emptyList())
        // V-H : voie CONFORT. V-F1 : la hiérarchie vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val supertypes = withEngineFresh(path) { engine ->
                engine?.supertypesDirects(path, text, offset)
            } ?: return@repartirDocument emptyList()
            supertypes.map { itemTypeHierarchy(it) }
        }
    }

    override fun typeHierarchySubtypes(params: TypeHierarchySubtypesParams): CompletableFuture<List<TypeHierarchyItem>> {
        guard<List<TypeHierarchyItem>>()?.let { return it }
        val element = params.item
        val (uri, offset) = ancreOf(element.data)
        if (uri == null || offset == null) return CompletableFuture.completedFuture(emptyList())
        // V-H : voie CONFORT. V-F1 : la hiérarchie vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val subTypes = withEngineFresh(path) { engine ->
                engine?.subTypes(path, text, offset)
            } ?: return@repartirDocument emptyList()
            subTypes.map { itemTypeHierarchy(it) }
        }
    }

    override fun prepareCallHierarchy(params: CallHierarchyPrepareParams): CompletableFuture<List<CallHierarchyItem>> {
        guard<List<CallHierarchyItem>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie CONFORT. V-F1 : la préparation vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val items = withEngineFresh(path) { engine ->
                val m = engine ?: return@withEngineFresh emptyList()
                val offset = offsetOf(text, params.position)
                // Fiche 058 : le prepare sur un APPEL rend la DÉCLARATION de la
                // MÉTHODE APPELÉE (utilise dans Base.java) ; le prepare sur le NOM
                // D'UNE DÉCLARATION rend cette déclaration. La DÉFINITION N4 sert
                // les DEUX cas (un caret sur un identifiant de méthode — appel ou
                // déclaration — se résout vers le fichier de déclaration) ; la
                // méthode ENGLOBANTE (fiche 018, methodeAuCaret) sert le caret
                // ordinaire du corps.
                val definitions = m.definition(path, text, offset)
                val itemCall = definitions.firstOrNull()?.let { definition ->
                    val pathDeclaration = definition.path?.toString() ?: return@let null
                    val textDeclaration = runCatching { Files.readString(Path.of(pathDeclaration)) }.getOrNull()
                        ?: return@let null
                    val map = LspConverter.map(textDeclaration)
                    CallHierarchyItem(
                        definition.nameSimple,
                        org.eclipse.lsp4j.SymbolKind.Method,
                        definition.uri,
                        map.range(definition.range),
                        map.range(definition.range),
                    ).apply {
                        data = mapOf(
                            "uri" to definition.uri,
                            "offset" to definition.range.startOffset,
                        )
                    }
                }
                if (itemCall != null) return@withEngineFresh listOf(itemCall)
                val target = m.methodAuCaret(path, text, offset)
                listOfNotNull(target?.let { itemMethodHierarchy(it) })
            } ?: return@repartirDocument emptyList()
            items
        }
    }

    override fun callHierarchyIncomingCalls(params: CallHierarchyIncomingCallsParams): CompletableFuture<List<CallHierarchyIncomingCall>> {
        guard<List<CallHierarchyIncomingCall>>()?.let { return it }
        val element = params.item
        val (uri, offset) = ancreOf(element.data)
        if (uri == null || offset == null) return CompletableFuture.completedFuture(emptyList())
        // V-H : voie CONFORT. V-F1 : la hiérarchie vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val incoming = withEngineFresh(path) { engine ->
                engine?.callsIncoming(path, text, offset)
            } ?: return@repartirDocument emptyList()
            incoming.map { caller ->
                val textCaller = runCatching { Files.readString(caller.path) }.getOrNull() ?: text
                val map = LspConverter.map(textCaller)
                val range = rangeTokenIn(textCaller, caller.nameMethod)
                val item = CallHierarchyItem(
                    caller.nameMethod,
                    org.eclipse.lsp4j.SymbolKind.Method,
                    caller.path.toUri().toString(),
                    Range(map.position(0), map.position(textCaller.length)),
                    range ?: Range(Position(0, 0), Position(0, 0)),
                )
                CallHierarchyIncomingCall(item, listOfNotNull(range))
            }
        }
    }

    override fun callHierarchyOutgoingCalls(params: CallHierarchyOutgoingCallsParams): CompletableFuture<List<CallHierarchyOutgoingCall>> {
        guard<List<CallHierarchyOutgoingCall>>()?.let { return it }
        val element = params.item
        val (uri, offset) = ancreOf(element.data)
        if (uri == null || offset == null) return CompletableFuture.completedFuture(emptyList())
        // V-H : voie CONFORT. V-F1 : la hiérarchie vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieComfort, { emptyList() }) { path, text ->
            val outgoing = withEngineFresh(path) { engine ->
                engine?.callsOutgoing(path, text, offset)
            } ?: return@repartirDocument emptyList()
            outgoing.mapNotNull { target ->
                // Localisation de la DÉCLARATION cible : fichier du FQN
                // propriétaire, jeton du sélecteur (noms canoniques).
                val fileTarget = fileOfClass(target.classOwner) ?: return@mapNotNull null
                val textTarget = runCatching { Files.readString(fileTarget) }.getOrNull() ?: return@mapNotNull null
                val map = LspConverter.map(textTarget)
                val rangeName = rangeTokenIn(textTarget, target.name)
                val item = CallHierarchyItem(
                    target.name,
                    org.eclipse.lsp4j.SymbolKind.Method,
                    fileTarget.toUri().toString(),
                    rangeName ?: Range(Position(0, 0), Position(0, 0)),
                    rangeName ?: Range(Position(0, 0), Position(0, 0)),
                )
                // Les sites d'appel vivent dans le document SOURCE.
                val sites = target.sites.mapNotNull { site -> rangeTokenIn(text, site) }
                CallHierarchyOutgoingCall(item, sites)
            }
        }
    }

    /** L'ancre (uri, offset) transportée dans le champ data d'un élément
     *  (JsonObject au fil JSON-RPC, Map en appel direct — helpers partagés). */
    private fun ancreOf(data: Any?): Pair<String?, Int?> =
        fieldDataChain(data, "uri") to fieldDataInteger(data, "offset")

    /**
     * Le type ENGLOBANT d'un offset (convention contextType, fiche 058) :
     * la plus PETITE déclaration de type dont la plage couvre l'offset —
     * servie comme cible quand le caret ne porte ni référence ni
     * déclaration (corps vide de la classe). Null si l'offset est hors de
     * tout type (avant « package »…) → liste VIDE.
     */
    private fun typeEnglobant(
        engine: JavaEngine,
        path: String,
        text: String,
        offset: Int,
        uri: String,
    ): jo.codeide.lsp.java.hierarchy.TargetTypeHierarchy? {
        val tree = engine.resolveUnit(path, text, generateCode = false)?.tree ?: return null
        var best: org.eclipse.jdt.internal.compiler.ast.TypeDeclaration? = null
        var bestSpan = Int.MAX_VALUE

        fun considerer(type: org.eclipse.jdt.internal.compiler.ast.TypeDeclaration) {
            val start = type.declarationSourceStart
            val end = type.declarationSourceEnd
            if (offset >= start && offset <= end && end - start < bestSpan) {
                best = type
                bestSpan = end - start
            }
            type.memberTypes?.forEach { considerer(it) }
        }
        tree.types?.forEach { considerer(it) }
        val declaration = best ?: return null
        val name = String(declaration.name)
        val rangeName = rangeTokenOf(name, declaration.declarationSourceStart, declaration.declarationSourceEnd, text)
            ?: return null
        val startLine = text.lastIndexOf('\n', declaration.declarationSourceStart).let { if (it < 0) 0 else it + 1 }
        return jo.codeide.lsp.java.hierarchy.TargetTypeHierarchy(
            nameSimple = name,
            path = Path.of(path),
            rangeName = rangeName,
            rangeDeclaration = jo.codeide.lsp.java.diagnostics.TextRange(startLine, declaration.declarationSourceEnd + 1),
        )
    }

    /** La plage moteur du JETON nom (premier identifiant égal dans la fenêtre). */
    private fun rangeTokenOf(name: String, startWindow: Int, endWindow: Int, source: String): jo.codeide.lsp.java.diagnostics.TextRange? {
        val start = startWindow.coerceIn(0, source.length)
        val end = endWindow.coerceIn(start, source.length)
        val window = source.substring(start, end)
        var index = 0
        while (index < window.length) {
            val c = window[index]
            if (c.isJavaIdentifierStart()) {
                var j = index + 1
                while (j < window.length && window[j].isJavaIdentifierPart()) j++
                if (window.substring(index, j) == name) {
                    return jo.codeide.lsp.java.diagnostics.TextRange(start + index, start + j)
                }
                index = j
            } else {
                index++
            }
        }
        return null
    }

    /** L'item LSP d'une cible de hiérarchie de types (localisée dans SA source). */
    private fun itemTypeHierarchy(target: jo.codeide.lsp.java.hierarchy.TargetTypeHierarchy): TypeHierarchyItem {
        val text = runCatching { Files.readString(target.path) }.getOrNull() ?: ""
        val map = LspConverter.map(text)
        val item = TypeHierarchyItem(
            target.nameSimple,
            org.eclipse.lsp4j.SymbolKind.Class,
            target.path.toUri().toString(),
            map.range(target.rangeDeclaration),
            map.range(target.rangeName),
        )
        // Ancre de résolution (supertypes/subtypes sans re-parse).
        item.data = mapOf("uri" to target.path.toUri().toString(), "offset" to target.rangeName.startOffset)
        return item
    }

    /** L'item LSP d'une cible de hiérarchie d'appels. */
    private fun itemMethodHierarchy(target: jo.codeide.lsp.java.hierarchy.TargetMethodHierarchy): CallHierarchyItem {
        val text = runCatching { Files.readString(target.path) }.getOrNull() ?: ""
        val map = LspConverter.map(text)
        val item = CallHierarchyItem(
            target.name,
            org.eclipse.lsp4j.SymbolKind.Method,
            target.path.toUri().toString(),
            map.range(target.rangeName),
            map.range(target.rangeName),
        )
        item.detail = target.classOwner
        item.data = mapOf("uri" to target.path.toUri().toString(), "offset" to target.rangeName.startOffset)
        return item
    }

    /** La plage LSP d'un extrait de texte TROUVÉ dans une source. */
    private fun rangeTokenIn(text: String, extracted: String): Range? {
        val index = text.indexOf(extracted)
        if (index < 0) return null
        val map = LspConverter.map(text)
        return map.range(jo.codeide.lsp.java.diagnostics.TextRange(index, index + extracted.length))
    }

    /** Le fichier d'une classe par son FQN (noms canoniques paquet ↔ chemin).
     *  Régime vivant : les racines DES CONTEXTES de l'environnement
     *  (défaut puis modules — fiche 047) ; régime figé : la racine
     *  serveur captée à initialize. */
    private fun fileOfClass(fqn: String): Path? {
        val roots = envLive?.rootsSources() ?: rootsServer
        for (root in roots) {
            val file = root.resolve(fqn.replace('.', '/') + ".java")
            if (Files.isRegularFile(file)) return file
        }
        return null
    }

    // ----------------------------------------------------------------- //
    // Méthodes expérimentales (fiche 054)
    // ----------------------------------------------------------------- //

    override fun superDefinition(params: TextDocumentPositionParams): CompletableFuture<List<TargetSuperRpc>> {
        guard<List<TargetSuperRpc>>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie NAVIGATION. V-F1 : la navigation vit sous le protocole
        // d'époque du document.
        return repartirDocument(uri, voieNavigation, { emptyList() }) { path, text ->
            val targets = withEngineFresh(path) { engine ->
                engine?.superDefinition(path, text, offsetOf(text, params.position))
            } ?: return@repartirDocument emptyList()
            targets.mapNotNull { target ->
                // Contrat de sérialisation du vendored (`NavigationTarget`)
                // — miroir exact du client cel-lsp : path/start/end/label,
                // la cible BINAIRE (chemin null) n'est pas servie (le
                // picker super est une navigation SOURCE).
                target.path?.let {
                    TargetSuperRpc(
                        path = it.toString(),
                        start = target.range?.startOffset ?: 0,
                        end = target.range?.endOffset ?: 0,
                        label = target.label,
                    )
                }
            }
        }
    }

    override fun decompiledSource(params: ParamsFqcnRpc): CompletableFuture<SourceDecompileeRpc> {
        guard<SourceDecompileeRpc>()?.let { return it }
        // Régime VIVANT — ADR 0215 (motif exact du vendored
        // `JavaTextDocumentService.decompiledSource`) : le classpath
        // pertinent est celui du module APPELANT (perdu à cette frontière)
        // — on sonde les moteurs VIVANTS sans en construire : DÉFAUT
        // d'abord, puis modules ([EnvironnementCompilation.moteursVivants]
        // rend déjà cet ordre) ; la première source trouvée gagne.
        val env = envLive
        if (env != null) {
            for (engine in env.enginesLive()) {
                val source = engine.decompiledSource(params.fqcn)
                if (source != null) {
                    return CompletableFuture.completedFuture(SourceDecompileeRpc(source))
                }
            }
            return CompletableFuture.completedFuture(SourceDecompileeRpc(null))
        }
        val engine = engine
            ?: return CompletableFuture.completedFuture(SourceDecompileeRpc(null))
        return CompletableFuture.completedFuture(SourceDecompileeRpc(engine.decompiledSource(params.fqcn)))
    }

    override fun usagesGroupes(params: TextDocumentPositionParams): CompletableFuture<ResponseUsagesGroupesRpc> {
        guard<ResponseUsagesGroupesRpc>()?.let { return it }
        val uri = params.textDocument.uri
        // Vue VIDE honnête (convention I9) : symbole absent, document
        // disparu ou moteur manquant → groupes vides, total 0.
        // V-H : voie NAVIGATION. V-F1 : même requête moteur que
        // `references` sous le protocole d'époque (rejeu au swap,
        // coupure fine par fichier balayé).
        val vide = { ResponseUsagesGroupesRpc(0, 0, CAP_USAGES_RENDERED, false, emptyList()) }
        return repartirDocument(uri, voieNavigation, vide) { path, text ->
            val usages = withEngineFresh(path) { engine ->
                engine?.references(path, text, offsetOf(text, params.position), true)
            } ?: return@repartirDocument vide()
            groupUsages(usages, CAP_USAGES_RENDERED)
        }
    }

    override fun statementCompletion(params: TextDocumentPositionParams): CompletableFuture<ResponseInstructionRpc> {
        guard<ResponseInstructionRpc>()?.let { return it }
        val uri = params.textDocument.uri
        // V-H : voie FRAPPE (la fin d'instruction est un geste de frappe).
        //
        // V-C3 (ADR 0026 (c)) : le calcul est PUREMENT LEXICAL — aucun
        // verrou, aucun arbre, servi dans tous les régimes. Le protocole
        // d'époque ne s'y raccroche pas (aucune résolution sous-jacente).
        return repartirDocument(uri, voieFrappe, {
            ResponseInstructionRpc(null, null, null, null, false)
        }) { path, text ->
            val edit = withEngineFresh(path) { engine ->
                engine?.completerInstruction(path, text, offsetOf(text, params.position))
            }
            if (edit != null) {
                ResponseInstructionRpc(edit.offset, edit.length, edit.text, edit.caret, true)
            } else {
                ResponseInstructionRpc(null, null, null, null, false)
            }
        }
    }
}

