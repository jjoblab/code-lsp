// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) : la couche
// PROTOCOLE du pack XML — l'adaptateur LSP4J au-dessus du SPI neutre
// [jo.lspxml.api.SessionLangageXml]. Jusqu'ici cette couche vivait dans
// l'hôte Android (`:host` via cel-lsp) : le pack était autonome comme
// BIBLIOTHÈQUE mais inutilisable seul. Le voici embarqué : `lspxml` devient
// un serveur de langage COMPLET et autonome, miroir des couches protocole
// de lspjava (N8) et lspkotlin (étage 6).
//
// Règle propriétaire du 04/12/2026 : les IDENTIFIANTS du code neuf sont en
// ANGLAIS, seuls les commentaires et la KDoc restent en français.
//
// Honnêteté (matrice verrouillée par les tests) : seules les capacités
// VRAIMENT servies par la session sont annoncées — aucune capability
// fantôme (règle du dépôt, miroir ADR 0015).
package jo.lspxml.server

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.QuickfixXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.LocationXml
import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.KindHighlightingXml
import jo.lspxml.api.KindSymbolXml
import jo.lspxml.api.XmlLanguageEngine
import jo.lspxml.api.ServiceEngineLanguageXml
import jo.lspxml.api.XmlLanguageSession
import jo.lspxml.api.SeverityXml
import jo.lspxml.api.SymbolDocumentXml
import java.net.URI
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.Color
import org.eclipse.lsp4j.ColorInformation
import org.eclipse.lsp4j.ColorPresentation
import org.eclipse.lsp4j.ColorPresentationParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentColorParams
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.FoldingRange
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameOptions
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SelectionRange
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService

/** Le nom exact annoncé dans serverInfo.name (miroir « lspjava »/« lspkotlin »). */
private const val SERVER_NAME: String = "lspxml"

/** Chemin du descripteur de pack embarqué (version honnête, jamais codée). */
private const val PACK_RESOURCE: String = "/jo/lspxml/pack/version.properties"

/** Repli de version si le descripteur manque (DÉNONCÉ par le test du protocole). */
private const val UNKNOWN_VERSION: String = "inconnue"

/** Latence de débogage des diagnostics (ms) — miroir du patron des serveurs frères. */
private const val DIAGNOSTICS_DEBOUNCE_MS: Long = 100

/**
 * Le serveur de langage XML (`lspxml`) : l'implémentation des trois
 * interfaces lsp4j ([LanguageServer], [TextDocumentService],
 * [WorkspaceService]) au-dessus d'une SESSION du moteur, résolu par
 * ServiceLoader ([ServiceMoteurLangageXml.unique]).
 *
 * **Cycle de vie** : UNINITIALIZED → INITIALIZING (après la RÉPONSE de
 * `initialize`) → INITIALIZED (notification `initialized`) → SHUTDOWN →
 * EXITED. Le mode in-process (défaut) ne tue JAMAIS la JVM sur `exit` —
 * le mode autonome ([setStandaloneMode] vrai, armé par le lanceur) l'arrête.
 *
 * **Gardes protocolaires** (miroir des serveurs frères) :
 *  - toute requête AVANT `initialized` est rejetée par
 *    `ServerNotInitialized` (-32002) ;
 *  - toute requête APRÈS `shutdown` est rejetée par `InvalidRequest`
 *    (-32600) ;
 *  - un second `initialize` est rejeté par `InvalidRequest` (-32600) ;
 *  - les notifications hors fenêtre (avant initialize, après shutdown)
 *    sont IGNORÉES silencieusement — une notification n'a pas de réponse
 *    d'erreur, la spec demande d'ignorer.
 *
 * **Synchronisation** : plein texte — [openDocument]/[changeDocument]/
 * [closeDocument] maintiennent le MIROIR du texte (la conversion
 * décalages ↔ positions LSP est le travail de cette couche : le moteur
 * parle en DÉCALAGES, le protocole en lignes/colonnes UTF-16) et les
 * publications de diagnostics partent DÉBOUNCÉES (100 ms par URI) sur le
 * canal client.
 *
 * **Nourrissage** : le [classpathFactory] rend le classpath du projet
 * (plateforme SDK + racines sources + AAR des dépendances — voir
 * [ClasspathXml]) pour la racine annoncée à `initialize` ; le moteur est
 * nourri AVANT la création de la session (pré-chauffage de l'état partagé :
 * index des ressources + catalogue plateforme — le coût quitte la première
 * frappe), puis la session s'y branche. Un classpath null laisse la
 * session en régime dégradé honnête (syntaxe + règles structurelles,
 * miroir X4).
 *
 * @param classpathFactory la fabrique du classpath pour la racine annoncée
 *   à `initialize` (null = pas de nourrissage — régime dégradé) ;
 * @param engineProvider le fournisseur du moteur (par défaut : résolution
 *   ServiceLoader — remplaçable pour les tests).
 */
public class XmlLanguageServer(
    private val classpathFactory: (Path?) -> ClasspathXml? = { null },
    private val engineProvider: () -> XmlLanguageEngine = { ServiceEngineLanguageXml.unique() },
) : LanguageServer, TextDocumentService, WorkspaceService {

    /**
     * Le régime VIVANT (refonte fournisseur d'espace de travail, lot 3-ter) :
     * le serveur sert la SESSION possédée par l'appelant (déjà alimentée par
     * le pont `:forge-bridge`) — initialize ne crée NI ne nourrit, la
     * session vit pour toute la durée du processus et l'appelant ne la
     * ferme PAS (shutdown la ferme, miroir du comportement standard : le
     * serveur est le dernier propriétaire effectif).
     *
     * @param session la session de langage vivante, alimentée par le pont.
     * @param engine le moteur qui l'a créée (shutdown l'interroge peu).
     */
    public constructor(
        session: XmlLanguageSession,
        engine: XmlLanguageEngine,
    ) : this(classpathFactory = { _ -> null }, engineProvider = { engine }) {
        sessionLive = session
    }

    /** La session vivante branchée (null = régime figé). */
    @Volatile
    private var sessionLive: XmlLanguageSession? = null

    /** La machine à états du cycle de vie (observable par les tests). */
    public val state: LifecycleState = LifecycleState()

    /** Le client LSP (branché par le lanceur — [connect]). */
    @Volatile
    private var client: LanguageClient? = null

    /** La session du moteur (construite à initialize, fermée à shutdown). */
    @Volatile
    private var session: XmlLanguageSession? = null

    /** Mode autonome : exit() tue le processus (vrai) ou pas (faux, défaut). */
    @Volatile
    private var standaloneMode: Boolean = false

    /** Les documents ouverts : miroir du texte + index de lignes + version. */
    private val documents = ConcurrentHashMap<String, OpenDocument>()

    /** Index de lignes des fichiers CIBLES (définitions/usages hors documents ouverts). */
    private val foreignIndexes = ConcurrentHashMap<String, LineIndex>()

    /** Le planificateur des publications débouncées de diagnostics. */
    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "lspxml-diagnostics").apply { isDaemon = true }
    }

    /** Les publications en attente (une par URI, remplacée à chaque frappe). */
    private val pendingPublications = ConcurrentHashMap<String, ScheduledFuture<*>>()

    /**
     * Branche le client LSP (appelé par le lanceur après la création du
     * câble lsp4j).
     *
     * @param remoteProxy le proxy du client.
     */
    public fun connect(remoteProxy: LanguageClient) {
        client = remoteProxy
    }

    /**
     * Le mode autonome : `exit` arrête le processus (vrai — le lanceur de
     * ligne de commande l'arme) ou ne l'arrête pas (faux, défaut — tests
     * in-process).
     *
     * @param value vrai pour armer l'arrêt du processus à `exit`.
     */
    public fun setStandaloneMode(value: Boolean) {
        standaloneMode = value
    }

    // ----------------------------------------------------------------- //
    // Cycle de vie : initialize / initialized / shutdown / exit
    // ----------------------------------------------------------------- //

    override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> {
        if (state.current() != LifecycleState.Phase.UNINITIALIZED) {
            return failedRequest(
                ResponseError(
                    -32600,
                    "initialize refusé : le serveur est déjà initialisé",
                    null,
                ),
            )
        }
        state.transitionTo(LifecycleState.Phase.INITIALIZING)

        // Le moteur d'abord : la résolution échouée est une erreur HONNÊTE
        // (message lisible), pas une réponse fantôme.
        val engine = try {
            engineProvider()
        } catch (e: Exception) {
            return failedRequest(
                ResponseError(-32603, "moteur XML introuvable : ${e.message}", null),
            )
        }

        // Nourrissage AVANT la session : l'état partagé (index des
        // ressources, catalogue plateforme) se pré-chauffe — les sessions
        // créées ensuite se branchent sans re-balayage.
        val classpath = classpathFactory(rootOf(params))
        sessionLive?.let { vivante ->
            // Régime VIVANT : la session alimentée par le pont est servie
            // telle quelle (aucune création, aucun nourrissage — déjà posé).
            session = vivante
            return CompletableFuture.completedFuture(
                InitializeResult(capabilities(), ServerInfo(SERVER_NAME, packVersion())),
            )
        }
        if (classpath != null) {
            engine.definirClasspath(classpath)
        }
        session = engine.createSession().also { s ->
            if (classpath != null) s.definirClasspath(classpath)
        }

        return CompletableFuture.completedFuture(
            InitializeResult(capabilities(), ServerInfo(SERVER_NAME, packVersion())),
        )
    }

    override fun initialized(params: org.eclipse.lsp4j.InitializedParams) {
        if (state.current() != LifecycleState.Phase.INITIALIZING) return
        state.transitionTo(LifecycleState.Phase.INITIALIZED)
    }

    override fun shutdown(): CompletableFuture<Any> {
        if (state.current() == LifecycleState.Phase.SHUTDOWN ||
            state.current() == LifecycleState.Phase.EXITED
        ) {
            // Idempotent (miroir des serveurs frères) : un second shutdown
            // reste une réponse null, pas une erreur.
            return CompletableFuture.completedFuture(null)
        }
        state.transitionTo(LifecycleState.Phase.SHUTDOWN)
        pendingPublications.values.forEach { it.cancel(false) }
        pendingPublications.clear()
        runCatching { session?.close() }
        session = null
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        state.transitionTo(LifecycleState.Phase.EXITED)
        scheduler.shutdownNow()
        runCatching { session?.close() }
        // Mode autonome uniquement : le processus s'arrête (miroir fiche
        // 055 des serveurs frères — en mode in-process, JAMAIS de halt).
        if (standaloneMode) {
            Runtime.getRuntime().halt(0)
        }
    }

    override fun getTextDocumentService(): TextDocumentService = this

    override fun getWorkspaceService(): WorkspaceService = this

    // ----------------------------------------------------------------- //
    // Synchronisation des documents (plein texte) + diagnostics
    // ----------------------------------------------------------------- //

    override fun didOpen(params: DidOpenTextDocumentParams) {
        if (state.current() != LifecycleState.Phase.INITIALIZED) return
        val document = params.textDocument
        documents[document.uri] = OpenDocument(document.text, document.version.toLong())
        session?.openDocument(document.uri, document.text)
        scheduleDiagnostics(document.uri)
    }

    override fun didChange(params: DidChangeTextDocumentParams) {
        if (state.current() != LifecycleState.Phase.INITIALIZED) return
        val uri = params.textDocument.uri
        // Sync PLEIN TEXTE : le dernier changement porte le document entier
        // (miroir des serveurs frères) ; sans changement, le solde vivant.
        val text = params.contentChanges.lastOrNull()?.text
            ?: documents[uri]?.text
            ?: return
        val version = params.textDocument.version.toLong()
        documents[uri] = OpenDocument(text, version)
        session?.modifierDocument(uri, text)
        scheduleDiagnostics(uri)
    }

    override fun didSave(params: DidSaveTextDocumentParams) {
        // La fraîcheur repose sur didChange (plein texte) ; didSave est
        // muet, miroir des serveurs frères (I4).
    }

    override fun didClose(params: DidCloseTextDocumentParams) {
        if (state.current() != LifecycleState.Phase.INITIALIZED) return
        val uri = params.textDocument.uri
        documents.remove(uri)
        foreignIndexes.remove(uri)
        session?.closeDocument(uri)
        // Nettoyage honnête des marqueurs du client (publication vide).
        client?.publishDiagnostics(PublishDiagnosticsParams(uri, emptyList()))
    }

    override fun didChangeConfiguration(params: org.eclipse.lsp4j.DidChangeConfigurationParams) {
        // Aucune configuration d'espace consommée : silence (miroir des
        // serveurs frères).
    }

    override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
        if (state.current() != LifecycleState.Phase.INITIALIZED) return
        // Les index des fichiers hors éditeur sont PÉRIMÉS ; l'index des
        // RESSOURCES du moteur est re-scanné (delta mtime) puis les
        // documents ouverts sont republiés (une ressource créée hors
        // éditeur devient visible).
        params.changes.forEach { change ->
            val uri = change.uri
            if (documents[uri] == null) foreignIndexes.remove(uri)
        }
        session?.refreshSources()
        documents.keys.forEach(::scheduleDiagnostics)
    }

    // ----------------------------------------------------------------- //
    // Complétion, survol, définitions, références
    // ----------------------------------------------------------------- //

    override fun completion(position: CompletionParams): CompletableFuture<Either<List<CompletionItem>, CompletionList>> {
        guardRequest()
        val uri = position.textDocument.uri
        val proposals = session?.completion(uri, offsetOf(uri, position.position)) ?: emptyList()
        val items = proposals.map { proposal ->
            CompletionItem().apply {
                label = proposal.label
                kind = completionKindOf(proposal.kind)
                proposal.detail?.let { detail = it }
                sortText = proposal.textTri
            }
        }
        return CompletableFuture.completedFuture(
            Either.forRight<List<CompletionItem>, CompletionList>(CompletionList(false, items)),
        )
    }

    override fun resolveCompletionItem(unresolved: CompletionItem): CompletableFuture<CompletionItem> {
        guardRequest()
        // Aucun enrichissement serveur (resolveProvider NON annoncé) :
        // l'item voyage tel quel.
        return CompletableFuture.completedFuture(unresolved)
    }

    override fun hover(params: HoverParams): CompletableFuture<Hover> {
        guardRequest()
        val uri = params.textDocument.uri
        val content = session?.hover(uri, offsetOf(uri, params.position))
            ?: return CompletableFuture.completedFuture(null)
        val markup = MarkupContent()
        markup.kind = "plaintext"
        markup.value = content.value
        val hover = Hover()
        // Hover.contents : Either<String, Either<List<Either<String, MarkedString>>, MarkupContent>>.
        // contents : Either<List<Either<String, MarkedString>>, MarkupContent> — forme MarkupContent.
        hover.contents = Either.forRight<List<Either<String, org.eclipse.lsp4j.MarkedString>>, MarkupContent>(markup)
        return CompletableFuture.completedFuture(hover)
    }

    override fun definition(params: DefinitionParams): CompletableFuture<Either<List<Location>, List<LocationLink>>> {
        guardRequest()
        val uri = params.textDocument.uri
        val places = session?.definitions(uri, offsetOf(uri, params.position)) ?: emptyList()
        return CompletableFuture.completedFuture(Either.forLeft(places.map(::locationOf)))
    }

    override fun references(params: ReferenceParams): CompletableFuture<List<Location>> {
        guardRequest()
        val uri = params.textDocument.uri
        val places = session?.references(
            uri,
            offsetOf(uri, params.position),
            params.context.isIncludeDeclaration,
        ) ?: emptyList()
        return CompletableFuture.completedFuture(places.map(::locationOf))
    }

    override fun documentHighlight(params: DocumentHighlightParams): CompletableFuture<List<DocumentHighlight>> {
        guardRequest()
        val uri = params.textDocument.uri
        val highlights = session?.highlightsDocument(uri, offsetOf(uri, params.position)) ?: emptyList()
        return CompletableFuture.completedFuture(
            highlights.map { highlight ->
                DocumentHighlight(
                    rangeOf(uri, highlight.start, highlight.end),
                    when (highlight.kind) {
                        KindHighlightingXml.READ -> DocumentHighlightKind.Read
                        KindHighlightingXml.WRITE -> DocumentHighlightKind.Write
                    },
                )
            },
        )
    }

    // ----------------------------------------------------------------- //
    // Symboles, pliage, formatage, sélection, édition liée
    // ----------------------------------------------------------------- //

    override fun documentSymbol(params: org.eclipse.lsp4j.DocumentSymbolParams): CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> {
        guardRequest()
        val uri = params.textDocument.uri
        val symbols = session?.symbolsDocument(uri) ?: emptyList()
        return CompletableFuture.completedFuture(
            symbols.map { Either.forRight<SymbolInformation, DocumentSymbol>(symbolOf(uri, it)) },
        )
    }

    override fun foldingRange(params: FoldingRangeRequestParams): CompletableFuture<List<FoldingRange>> {
        guardRequest()
        val uri = params.textDocument.uri
        val ranges = session?.rangesPliables(uri) ?: emptyList()
        return CompletableFuture.completedFuture(
            ranges.map { foldable ->
                val start = positionOf(uri, foldable.start)
                val end = positionOf(uri, foldable.end)
                FoldingRange(start.line, end.line)
            },
        )
    }

    override fun formatting(params: org.eclipse.lsp4j.DocumentFormattingParams): CompletableFuture<List<TextEdit>> {
        guardRequest()
        val uri = params.textDocument.uri
        val edits = session?.formatter(uri, params.options.tabSize) ?: emptyList()
        return CompletableFuture.completedFuture(edits.map { editOf(uri, it.start, it.end, it.text) })
    }

    override fun rangeFormatting(params: org.eclipse.lsp4j.DocumentRangeFormattingParams): CompletableFuture<List<TextEdit>> {
        guardRequest()
        val uri = params.textDocument.uri
        val start = offsetOf(uri, params.range.start)
        val end = offsetOf(uri, params.range.end)
        val edits = session?.formatter(uri, start, end, params.options.tabSize) ?: emptyList()
        return CompletableFuture.completedFuture(edits.map { editOf(uri, it.start, it.end, it.text) })
    }

    override fun selectionRange(params: SelectionRangeParams): CompletableFuture<List<SelectionRange>> {
        guardRequest()
        val uri = params.textDocument.uri
        val chains = session?.selections(uri, params.positions.map { offsetOf(uri, it) }) ?: emptyList()
        return CompletableFuture.completedFuture(
            chains.map { chain ->
                // Le plus PROFOND d'abord : chaque maillon englobe le suivant.
                var parent: SelectionRange? = null
                for (link in chain.ranges.asReversed()) {
                    val selection = SelectionRange()
                    selection.range = rangeOf(uri, link.start, link.end)
                    parent?.let { selection.parent = it }
                    parent = selection
                }
                parent ?: SelectionRange().also { it.range = rangeOf(uri, 0, 0) }
            },
        )
    }

    override fun linkedEditingRange(params: org.eclipse.lsp4j.LinkedEditingRangeParams): CompletableFuture<org.eclipse.lsp4j.LinkedEditingRanges> {
        guardRequest()
        val uri = params.textDocument.uri
        val linked = session?.rangesLiees(uri, offsetOf(uri, params.position))
            ?: return CompletableFuture.completedFuture(null)
        return CompletableFuture.completedFuture(
            org.eclipse.lsp4j.LinkedEditingRanges(
                listOf(
                    rangeOf(uri, linked.opening.start, linked.opening.end),
                    rangeOf(uri, linked.closing.start, linked.closing.end),
                ),
            ),
        )
    }

    // ----------------------------------------------------------------- //
    // Renommage (préparé), actions de code
    // ----------------------------------------------------------------- //

    override fun prepareRename(params: PrepareRenameParams): CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> {
        guardRequest()
        val uri = params.textDocument.uri
        val renamable = session?.rangeRenamable(uri, offsetOf(uri, params.position))
            ?: return CompletableFuture.completedFuture(null)
        return CompletableFuture.completedFuture(
            Either3.forSecond(
                PrepareRenameResult(rangeOf(uri, renamable.range.start, renamable.range.end), renamable.placeholder),
            ),
        )
    }

    override fun rename(params: RenameParams): CompletableFuture<WorkspaceEdit> {
        guardRequest()
        val uri = params.textDocument.uri
        val places = session?.rename(uri, offsetOf(uri, params.position)) ?: emptyList()
        val changes = mutableMapOf<String, List<TextEdit>>()
        for (place in places) {
            changes.merge(
                place.uri,
                listOf(editOf(place.uri, place.start, place.end, params.newName)),
                List<TextEdit>::plus,
            )
        }
        val edit = WorkspaceEdit()
        edit.changes = changes
        return CompletableFuture.completedFuture(edit)
    }

    override fun codeAction(params: CodeActionParams): CompletableFuture<List<Either<Command, CodeAction>>> {
        guardRequest()
        val uri = params.textDocument.uri
        // Les correctifs vivent aux DÉCALAGES des diagnostics : les
        // plages du contexte servent d'ancres (à défaut, la plage requête).
        val anchors = params.context.diagnostics.mapNotNull { it.range?.start }
            .ifEmpty { listOfNotNull(params.range?.start) }
        val actions = mutableListOf<Either<Command, CodeAction>>()
        for (anchor in anchors) {
            val fixes = session?.quickfixes(uri, offsetOf(uri, anchor)) ?: continue
            for (fix in fixes) {
                actions.add(Either.forRight(codeActionOf(uri, fix)))
            }
        }
        return CompletableFuture.completedFuture(actions)
    }

    // ----------------------------------------------------------------- //
    // Couleurs de document
    // ----------------------------------------------------------------- //

    override fun documentColor(params: DocumentColorParams): CompletableFuture<List<ColorInformation>> {
        guardRequest()
        val uri = params.textDocument.uri
        val colors = session?.couleurs(uri) ?: emptyList()
        return CompletableFuture.completedFuture(
            colors.map { color ->
                ColorInformation(
                    rangeOf(uri, color.start, color.end),
                    Color(color.rouge, color.vert, color.bleu, color.alpha),
                )
            },
        )
    }

    override fun colorPresentation(params: ColorPresentationParams): CompletableFuture<List<ColorPresentation>> {
        guardRequest()
        val uri = params.textDocument.uri
        val start = offsetOf(uri, params.range.start)
        val end = offsetOf(uri, params.range.end)
        val channels = jo.lspxml.api.ChannelsCouleurXml(
            params.color.red,
            params.color.green,
            params.color.blue,
            params.color.alpha,
        )
        val presentations = session?.presentationCouleur(uri, start, end, channels) ?: emptyList()
        return CompletableFuture.completedFuture(
            presentations.map { presentation ->
                ColorPresentation().apply {
                    label = presentation.label
                    textEdit = editOf(uri, presentation.start, presentation.end, presentation.label)
                }
            },
        )
    }

    // ----------------------------------------------------------------- //
    // Service espace (workspace) : non annoncé, silencieux
    // ----------------------------------------------------------------- //

    override fun symbol(
        params: org.eclipse.lsp4j.WorkspaceSymbolParams,
    ): CompletableFuture<Either<List<SymbolInformation>, List<org.eclipse.lsp4j.WorkspaceSymbol>>> {
        // Non annoncé (honnêteté) : réponse vide, jamais d'exception.
        return CompletableFuture.completedFuture(Either.forLeft(emptyList()))
    }

    // ----------------------------------------------------------------- //
    // Conversions : décalages moteur ↔ positions LSP (UTF-16)
    // ----------------------------------------------------------------- //

    /** Le décalage d'une position LSP dans le document ouvert (borné). */
    private fun offsetOf(uri: String, position: Position): Int =
        documents[uri]?.index?.offsetOf(position) ?: 0

    /** La position LSP d'un décalage du document ouvert (bornée). */
    private fun positionOf(uri: String, offset: Int): Position =
        documents[uri]?.index?.positionOf(offset) ?: Position(0, 0)

    /** La plage LSP d'un couple de décalages du document ouvert. */
    private fun rangeOf(uri: String, start: Int, end: Int): Range =
        Range(positionOf(uri, start), positionOf(uri, end))

    /** L'édition LSP d'un couple de décalages et d'un texte de remplacement. */
    private fun editOf(uri: String, start: Int, end: Int, newText: String): TextEdit =
        TextEdit(rangeOf(uri, start, end), newText)

    /**
     * La LOCALISATION LSP d'un emplacement moteur — le fichier CIBLE peut
     * être hors documents ouverts : son index de lignes est lu depuis le
     * disque (cache, invalidé par didChangeWatchedFiles) ; illisible, la
     * plage dégénère honnêtement en (0,0)–(0,0) plutôt qu'un faux offset.
     */
    private fun locationOf(place: LocationXml): Location =
        Location(place.uri, rangeInFile(place.uri, place.start, place.end))

    /** La plage LSP dans un fichier QUELCONQUE (ouvert ou lu au disque). */
    private fun rangeInFile(uri: String, start: Int, end: Int): Range {
        val index = documents[uri]?.index ?: foreignIndexOf(uri) ?: return Range(Position(0, 0), Position(0, 0))
        return Range(index.positionOf(start), index.positionOf(end))
    }

    /** L'index de lignes d'un fichier hors éditeur (cache, lecture disque). */
    private fun foreignIndexOf(uri: String): LineIndex? {
        if (foreignIndexes.containsKey(uri)) return foreignIndexes[uri]
        val index = runCatching {
            val path = Path.of(URI.create(uri))
            if (!java.nio.file.Files.isRegularFile(path)) {
                null
            } else {
                LineIndex(java.nio.file.Files.readString(path))
            }
        }.getOrNull() ?: return null
        foreignIndexes[uri] = index
        return index
    }

    /** Le diagnostic LSP d'un diagnostic moteur (même document). */
    private fun diagnosticOf(uri: String, diagnostic: DiagnosticXml): Diagnostic {
        val result = Diagnostic()
        result.code = Either.forLeft<String, Int>(diagnostic.code)
        result.severity = when (diagnostic.severity) {
            SeverityXml.ERROR -> DiagnosticSeverity.Error
            SeverityXml.WARNING -> DiagnosticSeverity.Warning
        }
        result.message = diagnostic.message
        result.range = rangeOf(uri, diagnostic.start, diagnostic.end)
        return result
    }

    /** Le symbole de document LSP (hiérarchique, récursif). */
    private fun symbolOf(uri: String, symbol: SymbolDocumentXml): DocumentSymbol = DocumentSymbol().apply {
        name = symbol.name
        symbol.detail?.let { detail = it }
        kind = symbolKindOf(symbol.kind)
        range = rangeOf(uri, symbol.startRange, symbol.endRange)
        selectionRange = rangeOf(uri, symbol.startSelection, symbol.endSelection)
        children = symbol.children.map { symbolOf(uri, it) }
    }

    /** Le kind LSP d'un genre de symbole moteur (couverture complète de l'énumération). */
    private fun symbolKindOf(kind: KindSymbolXml): SymbolKind = when (kind) {
        KindSymbolXml.ROOT -> SymbolKind.File
        KindSymbolXml.VIEW -> SymbolKind.Class
        KindSymbolXml.CONTAINER -> SymbolKind.Class
        KindSymbolXml.INCLUSION -> SymbolKind.Module
        KindSymbolXml.ENTRY_VALUES -> SymbolKind.Variable
        KindSymbolXml.STYLE -> SymbolKind.Interface
        KindSymbolXml.ITEM -> SymbolKind.Field
        KindSymbolXml.OTHER -> SymbolKind.Field
    }

    /** Le kind LSP d'un genre de complétion moteur (couverture complète). */
    private fun completionKindOf(kind: KindCompletionXml): CompletionItemKind = when (kind) {
        KindCompletionXml.BALISE -> CompletionItemKind.Class
        KindCompletionXml.ATTRIBUTE -> CompletionItemKind.Property
        KindCompletionXml.VALUE_ENUM -> CompletionItemKind.EnumMember
        KindCompletionXml.VALUE_FANION -> CompletionItemKind.EnumMember
        KindCompletionXml.REFERENCE -> CompletionItemKind.Reference
        KindCompletionXml.ENTRY_VALUES -> CompletionItemKind.Variable
        KindCompletionXml.STYLE -> CompletionItemKind.Class
    }

    /** L'action de code LSP d'un correctif moteur (éditions DANS le fichier courant). */
    private fun codeActionOf(uri: String, fix: QuickfixXml): CodeAction {
        val edit = WorkspaceEdit()
        edit.changes = mapOf(uri to fix.edits.map { editOf(uri, it.start, it.end, it.text) })
        return CodeAction().apply {
            title = fix.title
            kind = CodeActionKind.QuickFix
            this.edit = edit
        }
    }

    // ----------------------------------------------------------------- //
    // Diagnostics : publication débouncée
    // ----------------------------------------------------------------- //

    /** Programme la publication des diagnostics de l'URI (remplace la pendante). */
    private fun scheduleDiagnostics(uri: String) {
        pendingPublications.remove(uri)?.cancel(false)
        pendingPublications[uri] = scheduler.schedule(
            { publishDiagnostics(uri) },
            DIAGNOSTICS_DEBOUNCE_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    /** Publie les diagnostics courants de l'URI (et retire la pendante). */
    private fun publishDiagnostics(uri: String) {
        pendingPublications.remove(uri)
        val diagnostics = session?.diagnostics(uri) ?: return
        val version = documents[uri]?.version
        val params = PublishDiagnosticsParams(uri, diagnostics.map { diagnosticOf(uri, it) })
        if (version != null) params.version = version.toInt()
        client?.publishDiagnostics(params)
    }

    // ----------------------------------------------------------------- //
    // Gardes protocolaires
    // ----------------------------------------------------------------- //

    /** Rejette la requête si la fenêtre protocolaire n'est pas ouverte. */
    private fun guardRequest() {
        val phase = state.current()
        if (phase == LifecycleState.Phase.UNINITIALIZED ||
            phase == LifecycleState.Phase.INITIALIZING
        ) {
            throw ResponseErrorException(
                ResponseError(-32002, "requête avant initialized — serveur non initialisé", null),
            )
        }
        if (phase == LifecycleState.Phase.SHUTDOWN || phase == LifecycleState.Phase.EXITED) {
            throw ResponseErrorException(
                ResponseError(-32600, "requête après shutdown — serveur arrêté", null),
            )
        }
    }

    /** Un futur ÉCHOUÉ typé réponse (lsp4j le sérialise en erreur propre). */
    private fun failedRequest(error: ResponseError): CompletableFuture<InitializeResult> =
        CompletableFuture.failedFuture(ResponseErrorException(error))

    /** La racine annoncée à initialize (rootUri puis dossiers d'espace). */
    private fun rootOf(params: InitializeParams): Path? {
        params.rootUri?.let { uri ->
            return runCatching { Path.of(URI.create(uri)) }.getOrNull()
        }
        params.workspaceFolders?.firstOrNull()?.let { folder ->
            return runCatching { Path.of(URI.create(folder.uri)) }.getOrNull()
        }
        return null
    }

    /** Les capabilities annoncées — EXACTEMENT ce qui est servi ci-dessus. */
    private fun capabilities(): ServerCapabilities = ServerCapabilities().apply {
        positionEncoding = "utf-16"
        textDocumentSync = Either.forLeft(org.eclipse.lsp4j.TextDocumentSyncKind.Full) // plein texte
        completionProvider = CompletionOptions(false, listOf("<", "/", ":", "=", "@", "."))
        hoverProvider = Either.forLeft(true)
        definitionProvider = Either.forLeft(true)
        referencesProvider = Either.forLeft(true)
        documentHighlightProvider = Either.forLeft(true)
        documentSymbolProvider = Either.forLeft(true)
        foldingRangeProvider = Either.forLeft(true)
        documentFormattingProvider = Either.forLeft(true)
        documentRangeFormattingProvider = Either.forLeft(true)
        renameProvider = Either.forRight(RenameOptions().apply { prepareProvider = true })
        codeActionProvider = Either.forRight(
            CodeActionOptions().apply { codeActionKinds = listOf(CodeActionKind.QuickFix) },
        )
        colorProvider = Either.forLeft(true)
        selectionRangeProvider = Either.forLeft(true)
        linkedEditingRangeProvider = Either.forLeft(true)
    }

    /** La version du PACK lue du descripteur embarqué (jamais codée en dur). */
    private fun packVersion(): String = runCatching {
        val properties = Properties()
        javaClass.getResourceAsStream(PACK_RESOURCE)?.use { stream ->
            properties.load(stream)
        }
        properties.getProperty("version")?.takeIf { it.isNotBlank() } ?: UNKNOWN_VERSION
    }.getOrDefault(UNKNOWN_VERSION)

    // ----------------------------------------------------------------- //
    // Types internes : machine d'états, documents, index de lignes
    // ----------------------------------------------------------------- //

    /** La machine à états du cycle de vie (phases LSP, lecture seule côté tests). */
    public class LifecycleState {
        /** Les phases du protocole, dans l'ordre. */
        public enum class Phase { UNINITIALIZED, INITIALIZING, INITIALIZED, SHUTDOWN, EXITED }

        @Volatile
        private var phase: Phase = Phase.UNINITIALIZED

        /** La phase courante. */
        public fun current(): Phase = phase

        /** La transition (seule la machine interne écrit). */
        internal fun transitionTo(next: Phase) {
            phase = next
        }
    }

    /** Le miroir d'un document ouvert : texte + version + index de lignes. */
    private class OpenDocument(val text: String, val version: Long) {
        val index: LineIndex = LineIndex(text)
    }

    /**
     * L'index de lignes d'un texte : conversion décalages ↔ positions LSP.
     * Le compte de Kotlin String EST en unités UTF-16 (contrat LSP des
     * positions) — aucune conversion d'encodage à faire.
     */
    private class LineIndex(text: String) {
        /** Le décalage de DÉBUT de chaque ligne (la ligne 0 commence à 0). */
        private val lineStarts: IntArray = run {
            val starts = mutableListOf(0)
            var offset = 0
            for (character in text) {
                if (character == '\n') starts.add(offset + 1)
                offset++
            }
            starts.toIntArray()
        }

        /** Le texte total (borne supérieure des décalages). */
        private val length: Int = text.length

        /** Le décalage d'une position (borné à la ligne/colonne existantes). */
        fun offsetOf(position: Position): Int {
            val line = position.line.coerceIn(0, lineStarts.size - 1)
            val nextStart = if (line + 1 < lineStarts.size) lineStarts[line + 1] - 1 else length
            val maxColumn = (nextStart - lineStarts[line]).coerceAtLeast(0)
            val column = position.character.coerceIn(0, maxColumn)
            return (lineStarts[line] + column).coerceAtMost(length)
        }

        /** La position d'un décalage (recherche dichotomique de la ligne). */
        fun positionOf(offset: Int): Position {
            val bounded = offset.coerceIn(0, length)
            var low = 0
            var high = lineStarts.size - 1
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (lineStarts[middle] <= bounded) low = middle else high = middle - 1
            }
            return Position(low, bounded - lineStarts[low])
        }
    }
}
