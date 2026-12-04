// CodeIDE — le serveur de langage Kotlin (module :kotlin, étage 6 vague 6e
// — ADR 0118 option 1, miroir :java N8 : le MODÈLE architectural Java
// transposé, jamais son code). Code NEUF jjoblab.
package jo.codeide.lsp.kotlin.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import jo.codeide.lsp.kotlin.format.StyleFormattingKotlin
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindActionKotlin
import jo.codeide.lsp.kotlin.api.PlanActionKotlin
import jo.codeide.lsp.kotlin.api.KindIndexKotlin
import jo.codeide.lsp.kotlin.api.KindRangePliable
import jo.codeide.lsp.kotlin.api.KindHighlightingKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.Color
import org.eclipse.lsp4j.ColorInformation
import org.eclipse.lsp4j.DocumentColorParams
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.CallHierarchyIncomingCall
import org.eclipse.lsp4j.CallHierarchyIncomingCallsParams
import org.eclipse.lsp4j.CallHierarchyItem
import org.eclipse.lsp4j.CallHierarchyOutgoingCall
import org.eclipse.lsp4j.CallHierarchyOutgoingCallsParams
import org.eclipse.lsp4j.CallHierarchyPrepareParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.DocumentOnTypeFormattingParams
import org.eclipse.lsp4j.DocumentRangeFormattingParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentSymbolParams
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
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.SignatureInformation
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WillSaveTextDocumentParams
import org.eclipse.lsp4j.TypeDefinitionParams
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService

/**
 * Le serveur de langage Kotlin (étage 6 — ADR 0118 option 1) :
 * l'implémentation des trois interfaces lsp4j ([LanguageServer],
 * [TextDocumentService], [WorkspaceService]) au-dessus d'une SESSION du
 * moteur (le chemin de production D6 — le SPI, jamais une classe interne).
 *
 * **Cycle de vie** : UNINITIALIZED → INITIALIZING (après la RÉPONSE de
 * `initialize`) → INITIALIZED (notification `initialized`) → SHUTDOWN →
 * EXITED. Le mode in-process (défaut) ne tue JAMAIS la JVM sur `exit` —
 * le mode autonome l'arrête.
 *
 * **Gardes protocolaires** (miroir N8) :
 *  - I2 — toute requête AVANT `initialized` est rejetée SYNCHRONOUSMENT
 *    par `ServerNotInitialized` (-32002) ;
 *  - I2 — toute requête APRÈS `shutdown` est rejetée par `InvalidRequest`
 *    (-32600) ;
 *  - I3 — un second `initialize` est rejeté par `InvalidRequest` (-32600),
 *    le message contient « initialize » ;
 *  - les NOTIFICATIONS hors fenêtre (avant initialize comme après
 *    shutdown) sont IGNORÉES silencieusement — une notification n'a pas
 *    de réponse d'erreur, la spec demande d'ignorer.
 *
 * **Synchronisation** : plein texte — `didOpen`/`didChange`/`didSave`/
 * `didClose` maintiennent le magasin copy-on-write ([EtatsDocuments]) ET
 * la session moteur (le miroir exact : chaque mutation de buffer devient
 * une mutation de document de session) ; les publications de diagnostics
 * partent en asynchrone débouncées ([PublicateurDiagnostics]).
 *
 * **Époque copy-on-write** (« 0 réponse périmée ») : les requêtes de
 * document calculent sur l'instantané VIVANT et VÉRIFIENT la fraîcheur
 * avant de répondre — une réponse calculée contre un texte révolu est
 * RECALCULÉE sur le nouveau (borné, [EtatsDocuments.calculerFraiche]).
 *
 * **Racines sources** : la racine annoncée à `initialize` nourrit le scan
 * paresseux de la session (le classpath des sources du projet) ; le
 * rafraîchissement des fichiers surveillés repart sur un fil dédié (le
 * fil JSON-RPC n'attend jamais un scan).
 *
 * @param fabriqueSession la fabrique de la session pour la racine annoncée
 *   à `initialize` (null = protocole pur, sans racine) ;
 * @param rappelArret le rappel d'arrêt (shutdown puis exit), ou null.
 */
public class ServerLanguageKotlin(
    private val fabriqueSession: (root: Path?) -> KotlinLanguageSession? = { root ->
        val session = KotlinLanguageEngineService.unique.createSession()
        root?.let {
            session.definirClasspath(
                ClasspathKotlin(entries = emptyList(), rootsSources = listOf(it.toString())),
            )
        }
        session
    },
    private val callbackStop: Runnable? = null,
) : LanguageServer, TextDocumentService, WorkspaceService {

    /** La machine à états du cycle de vie (observable par l'hôte/tests). */
    public val cycle: CycleVie = CycleVie()

    /** Le magasin des documents ouverts (copy-on-write + époques). */
    private val states: StatesDocuments = StatesDocuments()

    /** Le client LSP (branché par le lanceur — `connect`). */
    @Volatile
    private var client: LanguageClient? = null

    /** La session du moteur (construite à initialize). */
    @Volatile
    private var session: KotlinLanguageSession? = null

    /** Le publicateur asynchrone des diagnostics. */
    private var publisher: PublisherDiagnostics? = null

    /** Le fil dédié des rafraîchissements du scan (fichiers surveillés). */
    private val filRafraichissement = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lspkotlin-rafraichissement").apply { isDaemon = true }
    }

    /** Mode autonome : exit() tue le processus (vrai) ou pas (faux, défaut). */
    @Volatile
    private var modeAutonome: Boolean = false

    /**
     * L'état exposé du cycle de vie — raccourci de [cycle.etat].
     *
     * @return l'état courant.
     */
    public fun state(): CycleVie.State = cycle.state()

    /**
     * Le mode autonome (mode in-process, défaut des tests : `exit` ne tue
     * pas la JVM hôte).
     *
     * @param valeur vrai pour le mode processus autonome.
     */
    public fun setStandaloneMode(value: Boolean) {
        modeAutonome = value
    }

    /**
     * Branche le client LSP (appelé par le lanceur après construction).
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
        // contenant « initialize » (code exact -32600).
        if (cycle.state() != CycleVie.State.UNINITIALIZED) {
            return refused(
                ResponseErrorCode.InvalidRequest,
                "initialize a déjà été appelé — le protocole LSP n'autorise qu'un seul initialize par session",
            )
        }
        // La session naît de la racine annoncée (null → protocole pur).
        val root = params.rootUri?.let { LspConverter.pathOfUri(it) }
            ?.let { Path.of(it) }
            ?.takeIf { Files.isDirectory(it) }
        session = fabriqueSession(root)
        session?.let { s ->
            publisher = PublisherDiagnostics(clientOrMuet(), s, states)
            // L'amorce du scan part sur le fil dédié (le fil JSON-RPC
            // n'attend JAMAIS un scan — la palette d'espace s'enrichit à
            // la publication).
            filRafraichissement.execute { s.refreshSources() }
        }
        cycle.onInitialize()
        return CompletableFuture.completedFuture(ServerCapabilityCatalog.responseInitialize())
    }

    override fun initialized(params: org.eclipse.lsp4j.InitializedParams) {
        // La transition finale ; les notifications didOpen deviennent
        // efficaces à partir d'ici (garde ci-dessous).
        cycle.onInitialized()
    }

    override fun shutdown(): CompletableFuture<Any> {
        cycle.onShutdown()
        callbackStop?.run()
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        cycle.onExit()
        publisher?.close()
        filRafraichissement.shutdownNow()
        session?.close()
        // Second appel du rappel (confirmation).
        callbackStop?.run()
        // Mode autonome uniquement : le processus s'arrête (en mode
        // in-process, JAMAIS de System.exit).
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
     * La garde de requête (I2) : avant `initialized` → rejet SYNCHRONE
     * ServerNotInitialized (-32002) ; après `shutdown` → rejet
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
    private fun clientOrMuet(): LanguageClient = client ?: ClientMuet

    /** Un client muet (aucun lanceur — les publications se perdent honnêtement). */
    private object ClientMuet : LanguageClient {
        override fun telemetryEvent(object_: Any?) = Unit
        override fun publishDiagnostics(diagnostics: org.eclipse.lsp4j.PublishDiagnosticsParams?) = Unit
        override fun showMessage(messageParams: org.eclipse.lsp4j.MessageParams?) = Unit
        override fun showMessageRequest(
            requestParams: org.eclipse.lsp4j.ShowMessageRequestParams?,
        ): CompletableFuture<org.eclipse.lsp4j.MessageActionItem> {
            @Suppress("UNCHECKED_CAST")
            return CompletableFuture.completedFuture(null) as CompletableFuture<org.eclipse.lsp4j.MessageActionItem>
        }
        override fun logMessage(message: org.eclipse.lsp4j.MessageParams?) = Unit
        override fun logTrace(params: org.eclipse.lsp4j.LogTraceParams?) = Unit
    }

    // ----------------------------------------------------------------- //
    // Synchronisation des documents (plein texte — fiche 059 Java)
    // ----------------------------------------------------------------- //

    override fun didOpen(params: DidOpenTextDocumentParams) {
        if (!cycle.requestsPermitted()) return // notification hors fenêtre : ignorée
        val document = params.textDocument
        states.open(document.uri, document.text, document.version.toLong())
        session?.open(document.uri, document.text)
        publisher?.request(document.uri)
    }

    override fun didChange(params: DidChangeTextDocumentParams) {
        if (!cycle.requestsPermitted()) return
        val identifiant = params.textDocument
        // Sync PLEINE : le dernier changement porte le texte intégral.
        val text = params.contentChanges.lastOrNull()?.text ?: return
        states.changer(identifiant.uri, text, identifiant.version.toLong())
        session?.modifier(identifiant.uri, text)
        publisher?.request(identifiant.uri)
    }

    override fun didSave(params: DidSaveTextDocumentParams) {
        if (!cycle.requestsPermitted()) return
        // didSave SANS includeText : republier depuis le buffer VIVANT (la
        // publication porte la version COURANTE). Un document JAMAIS ouvert
        // ne republie pas.
        if (states.snapshot(params.textDocument.uri) == null) return
        states.sauver(params.textDocument.uri, null)
        params.text?.let { session?.modifier(params.textDocument.uri, it) }
        publisher?.request(params.textDocument.uri)
    }

    override fun willSaveWaitUntil(params: WillSaveTextDocumentParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        // Chantier F — « Optimize imports on the fly » : AVANT l'écriture
        // disque, le serveur rend les éditions d'ORGANISATION des imports
        // (KC-10 — le MÊME organisateur que l'action de code source : tri
        // stable, inutilisés PROUVÉS retirés, doublons fusionnés). Le
        // bloc PROPRE ne rend RIEN (idempotence I1 — une sauvegarde ne
        // doit JAMAIS réécrire un document propre).
        val uri = params.textDocument.uri
        val plan = computationFresh(uri) { text ->
            val plans: List<PlanActionKotlin> = session?.actions(uri, 0).orEmpty()
            plans.firstOrNull { it.kind == KindActionKotlin.ORGANIZE_IMPORTS }
        } ?: return CompletableFuture.completedFuture(emptyList())
        // La traduction : les éditions du plan rendues en TextEdit LSP.
        val snapshot = states.snapshot(uri) ?: return CompletableFuture.completedFuture(emptyList())
        val map = LspConverter.map(snapshot.text)
        return CompletableFuture.completedFuture(
            plan.edits.flatMap { file ->
                LspConverter.edits(file.edits, map)
            },
        )
    }

    override fun didClose(params: DidCloseTextDocumentParams) {
        if (!cycle.requestsPermitted()) return
        states.close(params.textDocument.uri)
        session?.close(params.textDocument.uri)
    }

    // ----------------------------------------------------------------- //
    // Espace de travail
    // ----------------------------------------------------------------- //

    override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
        // Aucune configuration dynamique servie — tolérée, ignorée.
    }

    override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
        if (!cycle.requestsPermitted()) return
        // Les fichiers surveillés ont changé sur le DISQUE : le scan des
        // racines se rafraîchit sur le FIL DÉDIÉ (le fil JSON-RPC
        // n'attend jamais un scan ; la session ne sert le nouveau snapshot
        // qu'à l'issue — jamais faux en chemin).
        session?.let { s -> filRafraichissement.execute { s.refreshSources() } }
    }

    override fun executeCommand(params: ExecuteCommandParams): CompletableFuture<Any> {
        guard<Any>()?.let { return it }
        return refused(ResponseErrorCode.MethodNotFound, "commande inconnue : ${params.command}")
    }

    override fun symbol(
        params: WorkspaceSymbolParams,
    ): CompletableFuture<Either<List<SymbolInformation>, List<org.eclipse.lsp4j.WorkspaceSymbol>>> {
        guard<Either<List<SymbolInformation>, List<org.eclipse.lsp4j.WorkspaceSymbol>>>()?.let { return it }
        // Requête vide → tout ; sans correspondance → liste VIDE (I9) ;
        // la réponse prend la forme GAUCHE (liste) — jamais null.
        val symbols = session?.symbolsSpace(params.query ?: "").orEmpty()
        // CHANTIER J — la forme DROITE (WorkspaceSymbol) : les symboles
        // BIBLIOTHÈQUE (classpath) y portent leur FQCN en `data` — leur
        // location se résout à la demande (workspaceSymbol/resolve) ;
        // les symboles du PROJET portent leur location directement.
        val rendered = symbols.map { symbol ->
            // La plage du nom si le document est OUVERT (le repère y
            // vit), la position d'origine sinon (le client n'ouvre pas).
            val range = symbol.rangeName?.let { range ->
                states.snapshot(symbol.uri)?.let { snapshot ->
                    LspConverter.map(snapshot.text).range(range)
                }
            } ?: Range(Position(0, 0), Position(0, 0))
            val rendered = org.eclipse.lsp4j.WorkspaceSymbol()
            rendered.name = symbol.name
            rendered.kind = LspConverter.kindSymbol(symbol.kind)
            // BIBLIOTHÈQUE : sans location (le jar n'a pas
            // d'offsets) — le FQCN en data pour le resolve.
            if (symbol.fqcn != null) {
                rendered.containerName = symbol.fqcn.substringBeforeLast('.', "")
                rendered.data = symbol.fqcn
            } else {
                rendered.setLocation(
                    org.eclipse.lsp4j.jsonrpc.messages.Either.forLeft(
                        Location(symbol.uri, range),
                    ),
                )
            }
            rendered
        }
        return CompletableFuture.completedFuture(Either.forRight(rendered))
    }

    override fun resolveWorkspaceSymbol(symbol: org.eclipse.lsp4j.WorkspaceSymbol): CompletableFuture<org.eclipse.lsp4j.WorkspaceSymbol> {
        guard<org.eclipse.lsp4j.WorkspaceSymbol>()?.let { return it }
        // CHANTIER J — la résolution DIFFÉRÉE : le FQCN de `data` se
        // cherche dans les documents OUVERTS (la source du projet peut
        // définir la classe) ; sinon le symbole reste SANS location —
        // honnête (le jar ne porte pas d'offsets, jamais d'invention).
        val fqcn = symbol.data as? String ?: return CompletableFuture.completedFuture(symbol)
        val nameSimple = fqcn.substringAfterLast('.')
        val candidates = session?.symbolsSpace(nameSimple).orEmpty()
            .filter { it.fqcn == null && it.name == nameSimple && it.rangeName != null }
        val found = candidates.firstOrNull() ?: return CompletableFuture.completedFuture(symbol)
        val snapshot = states.snapshot(found.uri)
            ?: return CompletableFuture.completedFuture(symbol)
        val range = LspConverter.map(snapshot.text).range(found.rangeName!!)
        symbol.location = org.eclipse.lsp4j.jsonrpc.messages.Either
            .forLeft<Location, org.eclipse.lsp4j.WorkspaceSymbolLocation>(Location(found.uri, range))
        return CompletableFuture.completedFuture(symbol)
    }

    // ----------------------------------------------------------------- //
    // Les aides de requête (instantané frais + repère + offset)
    // ----------------------------------------------------------------- //

    /**
     * Le calcul FRAIS d'un document (« 0 réponse périmée ») : le calcul
     * part de l'instantané VIVANT, se rejoue si le document a muté
     * PENDANT (borné à 3 relances).
     */
    private fun <T> computationFresh(uri: String, computation: (String) -> T): T? =
        states.computeFresh(uri) { snapshot -> computation(snapshot.text) }

    /** L'offset d'une position LSP dans le texte VIVANT du document. */
    private fun offsetOf(text: String, position: Position): Int =
        LspConverter.map(text).offset(position)

    // ----------------------------------------------------------------- //
    // Survol, complétion, signature
    // ----------------------------------------------------------------- //

    override fun hover(params: HoverParams): CompletableFuture<Hover> {
        guard<Hover>()?.let { return it }
        val uri = params.textDocument.uri
        // Convention I9 : hover → null quand il n'y a rien (le client a un
        // repli) — jamais une structure vide.
        val hover = computationFresh(uri) { text ->
            session?.hover(uri, offsetOf(text, params.position))
        }
        return CompletableFuture.completedFuture(hover?.let(::hoverLsp))
    }

    /**
     * Le Hover LSP d'un survol moteur (markdown ```kotlin + KDoc sinon
     * plaintext). CHANTIER L — l'ORIGINE (fichier déclarant ≠ document
     * courant) s'écrit en tête : « **Défini dans** chemin » — le saut
     * reste textDocument/definition, la ligne INFORME.
     */
    private fun hoverLsp(hover: jo.codeide.lsp.kotlin.api.HoverKotlin): Hover {
        val origine = hover.origine?.let { "**Défini dans** `$it`\n\n" } ?: ""
        val value = if (hover.documentation != null) {
            MarkupContent(
                "markdown",
                "${origine}```kotlin\n${hover.signature}\n```\n${hover.documentation}",
            )
        } else if (origine.isNotEmpty()) {
            // SANS KDoc mais AVEC origine : le markdown porte la ligne
            // d'origine + la signature en bloc.
            MarkupContent("markdown", "${origine}```kotlin\n${hover.signature}\n```")
        } else {
            MarkupContent("plaintext", hover.signature)
        }
        return Hover(value)
    }

    override fun completion(
        params: CompletionParams,
    ): CompletableFuture<Either<List<CompletionItem>, CompletionList>> {
        guard<Either<List<CompletionItem>, CompletionList>>()?.let { return it }
        val uri = params.textDocument.uri
        // Le repère DES PROPOSITIONS : construit sur le texte du calcul
        // (les plages de remplacement du chantier I s'y traduisent).
        var mapProposals: LspConverter.Map? = null
        val response = computationFresh(uri) { text ->
            mapProposals = LspConverter.map(text)
            session?.completionArrangee(uri, offsetOf(text, params.position))
        }
        val list = CompletionList()
        list.setIsIncomplete(false)
        list.items = response?.proposals.orEmpty().map { proposal ->
            val item = CompletionItem()
            item.label = proposal.label
            item.kind = LspConverter.kindCompletion(proposal.nature)
            proposal.detail?.let { item.detail = it }
            // filterText STRICTEMENT ÉGAL au label (miroir I12 Java).
            item.filterText = proposal.label
            // CHANTIER I — une proposition à PLAGE DE REMPLACEMENT
            // (postfixe de contrôle : `valeur.if|` réécrit l'expression
            // entière) se traduit en TextEdit LSP unique ; sinon
            // l'insertion remplace le préfixe seul.
            val rangeI = proposal.rangeReplacement
            if (rangeI != null && proposal.textInsertion != null && mapProposals != null) {
                item.textEdit =
                    org.eclipse.lsp4j.jsonrpc.messages.Either.forLeft(
                        org.eclipse.lsp4j.TextEdit(
                            mapProposals!!.range(rangeI),
                            proposal.textInsertion,
                        ),
                    )
            } else {
                item.insertText = proposal.textInsertion ?: proposal.label
            }
            if (proposal.textInsertion != null && proposal.textInsertion.contains("$")) {
                item.insertTextFormat = InsertTextFormat.Snippet
            }
            // data = {import?, symbole?, uri} : le RESOLVE en tire
            // l'édition d'import (chantier A — auto-import) et la KDoc
            // de la déclaration du document (chantier K — doc différée).
            val data = mutableMapOf<String, Any>("uri" to uri)
            proposal.fqcnImport?.let { fqcn -> data["import"] = fqcn }
            // CHANTIER K — la proposition dont le LIBELLÉ est une
            // déclaration TOP-LEVEL du document porte son nom : la KDoc
            // se résout à la demande (documentationSymbole).
            if (session?.documentationSymbol(uri, proposal.label) != null) {
                data["symbole"] = proposal.label
            }
            if (data.size > 1) item.data = data
            item
        }
        return CompletableFuture.completedFuture(Either.forRight(list))
    }

    override fun resolveCompletionItem(unresolved: CompletionItem): CompletableFuture<CompletionItem> {
        guard<CompletionItem>()?.let { return it }
        // CHANTIER A (parité Android Studio — auto-import à la complétion)
        // : l'item porte `data = {import: fqcn}` quand sa sélection exige un
        // import ; le RESOLVE rend l'additionalTextEdit qui INSÈRE la
        // directive — le client applique les deux (symbole + import), le
        // comportement « choisir Text ajoute l'import » de l'IDE.
        val data = unresolved.data
        if (data is Map<*, *>) {
            // CHANTIER K — la KDoc de la déclaration du document (doc
            // différée : la complétion marque, le resolve rend).
            val symbol = data["symbole"] as? String
            if (!symbol.isNullOrEmpty()) {
                val uriDoc = data["uri"] as? String
                if (uriDoc != null) {
                    val doc = session?.documentationSymbol(uriDoc, symbol)
                    if (!doc.isNullOrEmpty()) {
                        unresolved.documentation =
                            org.eclipse.lsp4j.jsonrpc.messages.Either.forRight(
                                org.eclipse.lsp4j.MarkupContent("markdown", doc),
                            )
                    }
                }
            }
            val fqcn = data["import"] as? String
            if (!fqcn.isNullOrEmpty()) {
                val uri = data["uri"] as? String
                if (uri != null) {
                    val snapshot = states.snapshot(uri)
                    if (snapshot != null) {
                        val edit = editImport(fqcn, snapshot.text)
                        if (edit != null) {
                            unresolved.additionalTextEdits = listOf(edit)
                        }
                    }
                }
            }
        }
        return CompletableFuture.completedFuture(unresolved)
    }

    /**
     * L'édition LSP qui INSÈRE la directive d'import du FQCN dans le texte
     * (chantier A) : après le dernier import existant, sinon après la
     * directive de package (ligne suivante), sinon en tête. La position
     * est calculée sur le texte de l'instantané du document visé.
     *
     * @param fqcn l'import à écrire (`androidx.compose.material3.Text`) ;
     * @param texte le texte VIVANT du document au moment du resolve ;
     * @return l'édition `import fqcn\n` ; `null` si l'import y figure déjà.
     */
    private fun editImport(fqcn: String, text: CharSequence): TextEdit? {
        // Déjà importé (exact) : rien à faire — le client appliquerait un
        // doublon.
        val patternExact = Regex("(?m)^import\\s+$fqcn\\s*$")
        if (patternExact.containsMatchIn(text)) return null
        // Le point d'insertion : fin du DERNIER import, sinon fin de la
        // directive package, sinon offset 0 (avant tout).
        var insertion = 0
        var afterPackage = false
        val lines = text.split('\n')
        var startLine = 0
        for (line in lines) {
            val range = startLine..(startLine + line.length)
            when {
                line.trimStart().startsWith("import ") && range.last <= text.length -> {
                    insertion = startLine + line.length + 1
                }
                line.trimStart().startsWith("package ") && !afterPackage -> {
                    insertion = startLine + line.length + 1
                    afterPackage = true
                }
            }
            startLine += line.length + 1
        }
        val position = LspConverter.map(text.toString()).position(insertion.coerceIn(0, text.length))
        return TextEdit(Range(position, position), "import $fqcn\n")
    }

    override fun signatureHelp(params: SignatureHelpParams): CompletableFuture<SignatureHelp> {
        guard<SignatureHelp>()?.let { return it }
        val uri = params.textDocument.uri
        val aide = computationFresh(uri) { text ->
            session?.signature(uri, offsetOf(text, params.position))
        }
        val rendered = SignatureHelp()
        if (aide != null) {
            rendered.signatures = aide.signatures.map { candidate ->
                val information = SignatureInformation()
                information.label = candidate.label
                information.parameters = candidate.parameters.map { ParameterInformation(it) }
                candidate.documentation?.let { documentation ->
                    information.documentation = Either.forLeft<String, MarkupContent>(documentation)
                }
                information
            }
            rendered.activeSignature = aide.signatureActive
            rendered.activeParameter = aide.parameterActive
        }
        return CompletableFuture.completedFuture(rendered)
    }

    // ----------------------------------------------------------------- //
    // Navigation
    // ----------------------------------------------------------------- //

    override fun definition(
        params: org.eclipse.lsp4j.DefinitionParams,
    ): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
        guard<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>>()?.let { return it }
        val uri = params.textDocument.uri
        val targets = computationFresh(uri) { text ->
            session?.definition(uri, offsetOf(text, params.position)).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(Either.forLeft(locations(targets, uri)))
    }

    override fun typeDefinition(
        params: TypeDefinitionParams,
    ): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
        guard<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>>()?.let { return it }
        val uri = params.textDocument.uri
        val targets = computationFresh(uri) { text ->
            session?.typeDefinition(uri, offsetOf(text, params.position)).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(Either.forLeft(locations(targets, uri)))
    }

    override fun implementation(
        params: org.eclipse.lsp4j.ImplementationParams,
    ): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
        guard<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>>()?.let { return it }
        val uri = params.textDocument.uri
        val targets = computationFresh(uri) { text ->
            session?.implementations(uri, offsetOf(text, params.position)).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(Either.forLeft(locations(targets, uri)))
    }

    override fun references(params: ReferenceParams): CompletableFuture<List<Location>> {
        guard<List<Location>>()?.let { return it }
        val uri = params.textDocument.uri
        val includeDeclaration = params.context?.isIncludeDeclaration ?: false
        val targets = computationFresh(uri) { text ->
            session?.references(uri, offsetOf(text, params.position), includeDeclaration).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(locations(targets, uri))
    }

    override fun documentHighlight(params: org.eclipse.lsp4j.DocumentHighlightParams): CompletableFuture<List<DocumentHighlight>> {
        guard<List<DocumentHighlight>>()?.let { return it }
        val uri = params.textDocument.uri
        val highlights = computationFresh(uri) { text ->
            session?.highlightsDocument(uri, offsetOf(text, params.position)).orEmpty()
        }.orEmpty()
        val uriCurrent = uri
        val rendered = highlights.mapNotNull { highlighting ->
            val snapshot = states.snapshot(uriCurrent) ?: return@mapNotNull null
            val map = LspConverter.map(snapshot.text)
            DocumentHighlight(
                map.range(highlighting.range),
                if (highlighting.kind == KindHighlightingKotlin.WRITE) {
                    DocumentHighlightKind.Write
                } else {
                    DocumentHighlightKind.Read
                },
            )
        }
        return CompletableFuture.completedFuture(rendered)
    }

    override fun documentSymbol(
        params: DocumentSymbolParams,
    ): CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> {
        guard<List<Either<SymbolInformation, DocumentSymbol>>>()?.let { return it }
        val uri = params.textDocument.uri
        val symbols = computationFresh(uri) { _ ->
            session?.symbols(uri).orEmpty()
        }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val rendered = symbols.map { symbol ->
            val document = DocumentSymbol(
                symbol.name,
                LspConverter.kindSymbol(symbol.kind),
                map?.range(symbol.range) ?: Range(Position(0, 0), Position(0, 0)),
                map?.range(symbol.rangeName) ?: Range(Position(0, 0), Position(0, 0)),
            )
            Either.forRight<SymbolInformation, DocumentSymbol>(document)
        }
        return CompletableFuture.completedFuture(rendered)
    }

    override fun selectionRange(params: SelectionRangeParams): CompletableFuture<List<SelectionRange>> {
        guard<List<SelectionRange>>()?.let { return it }
        val uri = params.textDocument.uri
        val chains = computationFresh(uri) { text ->
            val offsets = params.positions.map { position -> offsetOf(text, position) }
            session?.selections(uri, offsets).orEmpty()
        }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val rendered = chains.map { chain ->
            // Les maillons du PROFOND au fichier : la chaîne se construit
            // de l'EXTERNAL (le fichier, sans parent) vers le PROFOND —
            // chaque maillon porte le précédent en PARENT.
            var construite: SelectionRange? = null
            for (range in chain.ranges.asReversed()) {
                val rendered = SelectionRange(
                    map?.range(range) ?: Range(Position(0, 0), Position(0, 0)),
                    construite,
                )
                construite = rendered
            }
            construite ?: SelectionRange(Range(Position(0, 0), Position(0, 0)), null)
        }
        return CompletableFuture.completedFuture(rendered)
    }

    /** Les localisations LSP d'emplacements moteur (le repère du document courant). */
    private fun locations(targets: List<jo.codeide.lsp.kotlin.api.LocationKotlin>, uriCurrent: String): List<Location> {
        return targets.map { target ->
            val snapshot = states.snapshot(target.uri)
                ?: states.snapshot(uriCurrent)
            val map = snapshot?.let { LspConverter.map(it.text) }
            Location(
                target.uri,
                map?.range(target.range) ?: Range(Position(0, 0), Position(0, 0)),
            )
        }
    }

    // ----------------------------------------------------------------- //
    // Édition assistée : formatage, pliage, actions, indices
    // ----------------------------------------------------------------- //

    override fun formatting(params: DocumentFormattingParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        val uri = params.textDocument.uri
        // Session 5 : le STYLE des options LSP — officiel (4, défaut),
        // android (2), custom (indentSize libre borné 1..16).
        val taille = StyleFormattingKotlin.sinceOptions(
            params.options?.properties?.get("style"),
            params.options?.properties?.get("indentSize")?.toIntOrNull(),
            params.options?.tabSize,
        )
        val edits = computationFresh(uri) { _ ->
            session?.formatting(uri, taille).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(editsLsp(edits, uri))
    }

    override fun rangeFormatting(params: DocumentRangeFormattingParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        val uri = params.textDocument.uri
        // Session 5 : le style des options, miroir du document entier.
        val taille = StyleFormattingKotlin.sinceOptions(
            params.options?.properties?.get("style"),
            params.options?.properties?.get("indentSize")?.toIntOrNull(),
            params.options?.tabSize,
        )
        val edits = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            val start = map.offset(params.range.start)
            val end = map.offset(params.range.end)
            session?.formattingRange(uri, start, end, taille).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(editsLsp(edits, uri))
    }

    /** Les éditions LSP d'une liste moteur (le repère du document courant). */
    private fun editsLsp(edits: List<jo.codeide.lsp.kotlin.api.EditTextKotlin>, uri: String): List<TextEdit> {
        val snapshot = states.snapshot(uri) ?: return emptyList()
        val map = LspConverter.map(snapshot.text)
        return LspConverter.edits(edits, map)
    }

    override fun onTypeFormatting(params: DocumentOnTypeFormattingParams): CompletableFuture<List<TextEdit>> {
        guard<List<TextEdit>>()?.let { return it }
        // V-I1 — la RÉ-INDENTATION après frappe (ADR 0136 B.2, miroir borné
        // ADR 0115) : le blanc de tête de la ligne concernée.
        val uri = params.textDocument.uri
        val edits = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            val move = map.offset(params.position)
            session?.formattingFrappé(
                uri,
                move,
                params.ch.singleOrNull() ?: ' ',
                params.options.tabSize,
            ).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(editsLsp(edits, uri))
    }

    // ----------------------------------------------------------------- //
    // Capacités arbre — couleurs et délimiteurs (V-I1, ADR 0136 B.2)
    // ----------------------------------------------------------------- //

    override fun documentColor(params: DocumentColorParams): CompletableFuture<List<ColorInformation>> {
        guard<List<ColorInformation>>()?.let { return it }
        val uri = params.textDocument.uri
        val couleurs = computationFresh(uri) { _ -> session?.couleursDocument(uri).orEmpty() }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val rendered = couleurs.map { couleur ->
            ColorInformation(
                map?.let { it.range(couleur.range) } ?: org.eclipse.lsp4j.Range(
                    org.eclipse.lsp4j.Position(0, 0),
                    org.eclipse.lsp4j.Position(0, 0),
                ),
                org.eclipse.lsp4j.Color(
                    couleur.rouge, couleur.vert, couleur.bleu, couleur.alpha,
                ),
            )
        }
        return CompletableFuture.completedFuture(rendered)
    }

    override fun colorPresentation(params: org.eclipse.lsp4j.ColorPresentationParams): CompletableFuture<List<org.eclipse.lsp4j.ColorPresentation>> {
        guard<List<org.eclipse.lsp4j.ColorPresentation>>()?.let { return it }
        // V-I1 — la PRÉSENTATION de couleur (ADR 0136 étape B.2) : le
        // color picker édite la couleur via cette requête — l'édition
        // rendue est le LITTÉRAL hexadécimal Android à 8 chiffres
        // (0xAARRGGBB, la forme servie par couleursDocument), recalculée
        // des canaux normalisés [0, 1].
        val a = couleurChannel(params.color.alpha)
        val r = couleurChannel(params.color.red)
        val g = couleurChannel(params.color.green)
        val b = couleurChannel(params.color.blue)
        val litre = "0x${a}${r}${g}${b}"
        val rendered =
            org.eclipse.lsp4j.ColorPresentation(litre).apply {
                textEdit = org.eclipse.lsp4j.TextEdit(params.range, litre)
            }
        return CompletableFuture.completedFuture(listOf(rendered))
    }

    /** Canal [0, 1] → hexadécimal 2 chiffres (borné, jamais négatif). */
    private fun couleurChannel(canaland: Double): String {
        val bound = canaland.coerceIn(0.0, 1.0)
        return String.format("%02X", (bound * 255).toInt())
    }

    override fun linkedEditingRange(
        params: org.eclipse.lsp4j.LinkedEditingRangeParams,
    ): CompletableFuture<org.eclipse.lsp4j.LinkedEditingRanges> {
        guard<org.eclipse.lsp4j.LinkedEditingRanges>()?.let { return it }
        val uri = params.textDocument.uri
        val ranges = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            val move = map.offset(params.position)
            session?.rangesLiees(uri, move)
        }
        val rendered = ranges?.let { pair ->
            val snapshot = states.snapshot(uri)
            val map = snapshot?.let { LspConverter.map(snapshot.text) }
            if (map != null) {
                listOf(map.range(pair.rangeOpening), map.range(pair.rangeClosing))
            } else {
                null
            }
        }
        return CompletableFuture.completedFuture(
            org.eclipse.lsp4j.LinkedEditingRanges(rendered ?: emptyList(), null),
        )
    }

    override fun foldingRange(params: FoldingRangeRequestParams): CompletableFuture<List<FoldingRange>> {
        guard<List<FoldingRange>>()?.let { return it }
        val uri = params.textDocument.uri
        val ranges = computationFresh(uri) { _ ->
            session?.rangesPliables(uri).orEmpty()
        }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val rendered = ranges.map { range ->
            val start = map?.position(range.range.start) ?: Position(0, 0)
            val end = map?.position(range.range.end) ?: Position(0, 0)
            FoldingRange(start.line, end.line).apply {
                // Le genre neutre du moteur : les commentaires et imports
                // portent leur kind LSP, le reste reste SANS kind.
                kind = when (range.kind) {
                    KindRangePliable.KDOC -> "comment"
                    KindRangePliable.IMPORTS -> "imports"
                    else -> null
                }
            }
        }
        return CompletableFuture.completedFuture(rendered)
    }

    // ----------------------------------------------------------------- //
    // Capacités palier 2 — semanticTokens, hiérarchies, codeLens (V-I2,
    // ADR 0136 B.3 : fondées sur la résolution bornée ADR 0123 — le jeton
    // ne porte JAMAIS la variance ni la nullabilité inférées, KH1).
    // ----------------------------------------------------------------- //

    override fun semanticTokensFull(params: org.eclipse.lsp4j.SemanticTokensParams): CompletableFuture<org.eclipse.lsp4j.SemanticTokens> {
        guard<org.eclipse.lsp4j.SemanticTokens>()?.let { return it }
        // V-I2 — la coloration SÉMANTIQUE bornée : la réponse est le
        // VECTEUR ENCODÉ EN DELTAS RELATIFS (5 entiers par jeton :
        // deltaLigne, deltaColonne, longueur, type, modificateurs —
        // miroir exact du vecteur Java V-G). Document absent ou guichet
        // muet : data VIDE (I9 — jamais null, jamais d'exception).
        val uri = params.textDocument.uri
        val tokens = computationFresh(uri) { _ -> session?.tokensSemantic(uri).orEmpty() }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val data = ArrayList<Int>(tokens.size * 5)
        var linePrevious = 0
        var columnPrevious = 0
        for (token in tokens) {
            val position = map?.position(token.offset) ?: Position(0, 0)
            val line = position.line
            val column = position.character
            data.add(line - linePrevious)
            data.add(if (line == linePrevious) column - columnPrevious else column)
            data.add(token.length)
            data.add(ServerCapabilityCatalog.LEGEND_TYPES_SEMANTIC.indexOf(nameTypeLsp(token.kind)).let { if (it < 0) 0 else it })
            data.add(bitfieldModifiers(token))
            linePrevious = line
            columnPrevious = column
        }
        return CompletableFuture.completedFuture(org.eclipse.lsp4j.SemanticTokens(data))
    }

    override fun codeLens(params: org.eclipse.lsp4j.CodeLensParams): CompletableFuture<List<org.eclipse.lsp4j.CodeLens>> {
        guard<List<org.eclipse.lsp4j.CodeLens>>()?.let { return it }
        // V-I2 — les LENTILLES d'occurrences paresseuses : chaque
        // déclaration top-level porte le compte de ses usages dans le
        // document (périmètre BORNÉ) — le command reste À LA CHARGE du
        // client (le titre « N usages » et la navigation relèvent du
        // client, miroir du contrat LSP).
        val uri = params.textDocument.uri
        val lenses = computationFresh(uri) { _ -> session?.lenses(uri).orEmpty() }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val rendered = lenses.map { lens ->
            org.eclipse.lsp4j.CodeLens(
                map?.let { it.range(lens.range) } ?: org.eclipse.lsp4j.Range(
                    Position(0, 0),
                    Position(0, 0),
                ),
            ).apply {
                data = mapOf("nom" to lens.name, "usages" to lens.usages)
            }
        }
        return CompletableFuture.completedFuture(rendered)
    }

    override fun resolveCodeLens(params: org.eclipse.lsp4j.CodeLens): CompletableFuture<org.eclipse.lsp4j.CodeLens> {
        guard<org.eclipse.lsp4j.CodeLens>()?.let { return it }
        // PAS de résolution différée : la lentille est complète (le
        // resolveProvider est annoncé faux).
        return CompletableFuture.completedFuture(params)
    }

    override fun prepareTypeHierarchy(
        params: org.eclipse.lsp4j.TypeHierarchyPrepareParams,
    ): CompletableFuture<List<org.eclipse.lsp4j.TypeHierarchyItem>> {
        guard<List<org.eclipse.lsp4j.TypeHierarchyItem>>()?.let { return it }
        // V-I2 — la PRÉPARATION : la déclaration du type projet sous le
        // point (un maillon classpath ne se prépare pas — D3, la liste
        // VIDE est le repli honnête).
        val uri = params.textDocument.uri
        val item = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            session?.prepareHierarchyTypes(uri, map.offset(params.position))
        }
        val rendered = item?.let {
            // Le constructeur 5-args de lsp4j : (name, kind, uri, range,
            // selectionRange) — le 3e argument EST l'uri.
            org.eclipse.lsp4j.TypeHierarchyItem(
                it.name,
                LspConverter.kindSymbol(kindSymbolOf(it.kind)),
                it.uri,
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
            )
        }
        return CompletableFuture.completedFuture(listOfNotNull(rendered))
    }

    override fun typeHierarchySupertypes(
        params: org.eclipse.lsp4j.TypeHierarchySupertypesParams,
    ): CompletableFuture<List<org.eclipse.lsp4j.TypeHierarchyItem>> {
        guard<List<org.eclipse.lsp4j.TypeHierarchyItem>>()?.let { return it }
        // V-I2 — les SUPERTYPES : la clause ÉCRITE résolue — les maillons
        // du projet naviguent, les maillons classpath rendent l'affichage
        // borné (item au nom simple, sans uri navigable).
        val itemLsp = params.item
        val uriDocument = itemLsp.uri ?: return CompletableFuture.completedFuture(emptyList())
        val items = computationFresh(uriDocument) { _ ->
            session?.supertypesHierarchy(
                uriDocument,
                jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi(
                    itemLsp.name.orEmpty(),
                    uriDocument,
                    jo.codeide.lsp.kotlin.parse.kt.RangeText(0, 0),
                    itemLsp.kind?.toString().orEmpty(),
                ),
            ).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(items.map { rendreItemHierarchy(it) })
    }

    override fun typeHierarchySubtypes(
        params: org.eclipse.lsp4j.TypeHierarchySubtypesParams,
    ): CompletableFuture<List<org.eclipse.lsp4j.TypeHierarchyItem>> {
        guard<List<org.eclipse.lsp4j.TypeHierarchyItem>>()?.let { return it }
        // V-I2 — les SOUS-TYPES : les types du modèle dont la clause
        // ÉCRITE résout vers l'item (preuve par FQCN, miroir
        // d'implementations).
        val itemLsp = params.item
        val uriDocument = itemLsp.uri ?: return CompletableFuture.completedFuture(emptyList())
        val items = computationFresh(uriDocument) { _ ->
            session?.subTypesHierarchy(
                uriDocument,
                jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi(
                    itemLsp.name.orEmpty(),
                    uriDocument,
                    jo.codeide.lsp.kotlin.parse.kt.RangeText(0, 0),
                    itemLsp.kind?.toString().orEmpty(),
                ),
            ).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(items.map { rendreItemHierarchy(it) })
    }

    override fun prepareCallHierarchy(
        params: org.eclipse.lsp4j.CallHierarchyPrepareParams,
    ): CompletableFuture<List<org.eclipse.lsp4j.CallHierarchyItem>> {
        guard<List<org.eclipse.lsp4j.CallHierarchyItem>>()?.let { return it }
        // V-I2 — la PRÉPARATION d'appels : la déclaration de l'appelable
        // de premier niveau sous le point.
        val uri = params.textDocument.uri
        val item = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            session?.prepareHierarchyCalls(uri, map.offset(params.position))
        }
        val rendered = item?.let {
            // Le constructeur 5-args de lsp4j : (name, kind, uri, range,
            // selectionRange) — le kind d'un appelable est Function.
            org.eclipse.lsp4j.CallHierarchyItem(
                it.name,
                org.eclipse.lsp4j.SymbolKind.Function,
                it.uri,
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
            ).apply { detail = it.detail }
        }
        return CompletableFuture.completedFuture(listOfNotNull(rendered))
    }

    override fun callHierarchyIncomingCalls(
        params: org.eclipse.lsp4j.CallHierarchyIncomingCallsParams,
    ): CompletableFuture<List<org.eclipse.lsp4j.CallHierarchyIncomingCall>> {
        guard<List<org.eclipse.lsp4j.CallHierarchyIncomingCall>>()?.let { return it }
        // V-I2 — les APPELS ENTRANTS : les appelants dont le corps appelle
        // le nom — les flèches FROM portent les plages des appels.
        val itemLsp = params.item
        val uriDocument = itemLsp.uri ?: return CompletableFuture.completedFuture(emptyList())
        val aretes = computationFresh(uriDocument) { _ ->
            session?.callsIncoming(
                uriDocument,
                jo.codeide.lsp.kotlin.api.ItemCallKotlinApi(
                    itemLsp.name,
                    uriDocument,
                    jo.codeide.lsp.kotlin.parse.kt.RangeText(0, 0),
                    itemLsp.detail.orEmpty(),
                ),
            ).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(aretes.map { rendreAreteCall(it) })
    }

    override fun callHierarchyOutgoingCalls(
        params: org.eclipse.lsp4j.CallHierarchyOutgoingCallsParams,
    ): CompletableFuture<List<org.eclipse.lsp4j.CallHierarchyOutgoingCall>> {
        guard<List<org.eclipse.lsp4j.CallHierarchyOutgoingCall>>()?.let { return it }
        // V-I2 — les APPELS SORTANTS : les appelables appelés NU dans le
        // corps de la déclaration — les flèches TO portent les plages.
        val itemLsp = params.item
        val uriDocument = itemLsp.uri ?: return CompletableFuture.completedFuture(emptyList())
        val aretes = computationFresh(uriDocument) { _ ->
            session?.callsOutgoing(
                uriDocument,
                jo.codeide.lsp.kotlin.api.ItemCallKotlinApi(
                    itemLsp.name,
                    uriDocument,
                    jo.codeide.lsp.kotlin.parse.kt.RangeText(0, 0),
                    itemLsp.detail.orEmpty(),
                ),
            ).orEmpty()
        }.orEmpty()
        return CompletableFuture.completedFuture(aretes.map { rendreAreteOutgoing(it) })
    }

    /** Le nom LSP d'un genre de jeton sémantique (l'index de la légende). */
    private fun nameTypeLsp(kind: jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin): String = when (kind) {
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.CLASSE -> "class"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.INTERFACE -> "interface"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.ENUM -> "enum"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.ANNOTATION -> "decorator"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.METHOD -> "method"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.PROPERTY -> "property"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.PARAMETER -> "parameter"
        jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin.VARIABLE -> "variable"
    }

    /** Le bitfield des modificateurs d'un jeton (l'ordre de la légende). */
    private fun bitfieldModifiers(token: jo.codeide.lsp.kotlin.api.TokenSemanticKotlin): Int {
        var bits = 0
        if (token.declaration) bits = bits or (1 shl 0)
        if (token.static) bits = bits or (1 shl 1)
        if (token.final) bits = bits or (1 shl 2)
        if (token.abstrait) bits = bits or (1 shl 3)
        return bits
    }

    /** Le genre neutre d'un genre de hiérarchie écrit (« CLASSE »…). */
    private fun kindSymbolOf(kindEcrit: String): jo.codeide.lsp.kotlin.api.KindSymbolKotlin = when {
        kindEcrit.contains("INTERFACE") -> jo.codeide.lsp.kotlin.api.KindSymbolKotlin.INTERFACE
        kindEcrit.contains("ENUM") -> jo.codeide.lsp.kotlin.api.KindSymbolKotlin.ENUM
        kindEcrit.contains("OBJET") -> jo.codeide.lsp.kotlin.api.KindSymbolKotlin.OBJET
        else -> jo.codeide.lsp.kotlin.api.KindSymbolKotlin.CLASSE
    }

    /** L'item LSP d'une item de hiérarchie du moteur. */
    private fun rendreItemHierarchy(
        item: jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi,
    ): org.eclipse.lsp4j.TypeHierarchyItem =
        org.eclipse.lsp4j.TypeHierarchyItem(
            item.name,
            LspConverter.kindSymbol(kindSymbolOf(item.kind)),
            item.uri,
            org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
            org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
        )

    /** L'arête LSP d'un appel ENTRANT (l'appelant + les plages FROM). */
    private fun rendreAreteCall(
        arete: jo.codeide.lsp.kotlin.api.AreteCallKotlinApi,
    ): org.eclipse.lsp4j.CallHierarchyIncomingCall =
        org.eclipse.lsp4j.CallHierarchyIncomingCall(
            org.eclipse.lsp4j.CallHierarchyItem(
                arete.item.name,
                org.eclipse.lsp4j.SymbolKind.Function,
                arete.item.uri,
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
            ).apply { detail = arete.item.detail },
            arete.rangesCall.map { org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)) },
        )

    /** L'arête LSP d'un appel SORTANT (l'appelé + les plages TO). */
    private fun rendreAreteOutgoing(
        arete: jo.codeide.lsp.kotlin.api.AreteCallKotlinApi,
    ): org.eclipse.lsp4j.CallHierarchyOutgoingCall =
        org.eclipse.lsp4j.CallHierarchyOutgoingCall(
            org.eclipse.lsp4j.CallHierarchyItem(
                arete.item.name,
                org.eclipse.lsp4j.SymbolKind.Function,
                arete.item.uri,
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
                org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)),
            ).apply { detail = arete.item.detail },
            arete.rangesCall.map { org.eclipse.lsp4j.Range(Position(0, 0), Position(0, 0)) },
        )

    override fun inlayHint(params: InlayHintParams): CompletableFuture<List<InlayHint>> {
        guard<List<InlayHint>>()?.let { return it }
        val uri = params.textDocument.uri
        val indices = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            val start = params.range?.let { map.offset(it.start) } ?: 0
            val end = params.range?.let { map.offset(it.end) } ?: text.length
            session?.indices(uri, start, end).orEmpty()
        }.orEmpty()
        val snapshot = states.snapshot(uri)
        val map = snapshot?.let { LspConverter.map(it.text) }
        val rendered = indices.map { index ->
            val rendered = InlayHint()
            rendered.position = map?.position(index.start) ?: Position(0, 0)
            rendered.label = Either.forLeft<String, List<org.eclipse.lsp4j.InlayHintLabelPart>>(index.label)
            rendered.kind = when (index.kind) {
                KindIndexKotlin.PARAMETER -> InlayHintKind.Parameter
                KindIndexKotlin.TYPE, KindIndexKotlin.LAMBDA -> InlayHintKind.Type
            }
            rendered
        }
        return CompletableFuture.completedFuture(rendered)
    }

    // ----------------------------------------------------------------- //
    // Renommage
    // ----------------------------------------------------------------- //

    override fun prepareRename(
        params: PrepareRenameParams,
    ): CompletableFuture<Either3<Range, PrepareRenameResult, org.eclipse.lsp4j.PrepareRenameDefaultBehavior>> {
        guard<Either3<Range, PrepareRenameResult, org.eclipse.lsp4j.PrepareRenameDefaultBehavior>>()?.let { return it }
        val uri = params.textDocument.uri
        val preparation = computationFresh(uri) { text ->
            session?.rangeRenamable(uri, offsetOf(text, params.position))
        }
        // Null = pas renommable à cette position (le client désactive le
        // rename) — la forme RENDUE est le couple plage + placeholder.
        return CompletableFuture.completedFuture(
            preparation?.let {
                val snapshot = states.snapshot(uri)
                val map = snapshot?.let { text -> LspConverter.map(text.text) }
                Either3.forSecond(
                    PrepareRenameResult(
                        map?.range(it.range) ?: Range(Position(0, 0), Position(0, 0)),
                        it.placeholder,
                    ),
                )
            },
        )
    }

    override fun rename(params: RenameParams): CompletableFuture<WorkspaceEdit> {
        guard<WorkspaceEdit>()?.let { return it }
        val uri = params.textDocument.uri
        val locations = computationFresh(uri) { text ->
            session?.rename(uri, offsetOf(text, params.position)).orEmpty()
        }.orEmpty()
        val edit = WorkspaceEdit()
        if (locations.isEmpty()) {
            // Sans cible prouvée : un renommage VIDE (l'hôte en fait une
            // erreur typée) — jamais un renommage partiel silencieux.
            return CompletableFuture.completedFuture(edit)
        }
        val perUri = HashMap<String, MutableList<TextEdit>>()
        for (location in locations) {
            val snapshot = states.snapshot(location.uri)
            val map = snapshot?.let { LspConverter.map(it.text) } ?: continue
            perUri.getOrPut(location.uri) { mutableListOf() }.add(
                TextEdit(map.range(location.range), params.newName),
            )
        }
        edit.changes = perUri
        return CompletableFuture.completedFuture(edit)
    }

    // ----------------------------------------------------------------- //
    // Actions de code
    // ----------------------------------------------------------------- //

    override fun codeAction(params: CodeActionParams): CompletableFuture<List<Either<Command, CodeAction>>> {
        guard<List<Either<Command, CodeAction>>>()?.let { return it }
        val uri = params.textDocument.uri
        val plans = computationFresh(uri) { text ->
            val map = LspConverter.map(text)
            val offset = map.offset(params.range.start)
            session?.actions(uri, offset).orEmpty()
        }.orEmpty()
        val rendered = plans.map { plan ->
            val action = CodeAction()
            action.title = plan.title
            // V-F — le kind EXACT par genre (KC-11 Q4 : le moteur ne
            // ment jamais sur le kind — extractions → refactor.extract,
            // organisation → source.organizeImports).
            action.kind = when (plan.kind) {
                KindActionKotlin.FAST -> CodeActionKind.QuickFix
                KindActionKotlin.SOURCE -> CodeActionKind.Source
                KindActionKotlin.ORGANIZE_IMPORTS -> CodeActionKind.SourceOrganizeImports
                KindActionKotlin.EXTRACT_VARIABLE -> CodeActionKind.RefactorExtract
                KindActionKotlin.EXTRACT_FUNCTION -> CodeActionKind.RefactorExtract
                KindActionKotlin.REECRIRE -> CodeActionKind.RefactorRewrite
                KindActionKotlin.INLINER_VARIABLE -> CodeActionKind.RefactorInline
            }
            val edit = WorkspaceEdit()
            val perUri = HashMap<String, MutableList<TextEdit>>()
            for (file in plan.edits) {
                val snapshot = states.snapshot(file.uri)
                val map = snapshot?.let { LspConverter.map(it.text) } ?: continue
                perUri.getOrPut(file.uri) { mutableListOf() }
                    .addAll(LspConverter.edits(file.edits, map))
            }
            edit.changes = perUri
            action.edit = edit
            Either.forRight<Command, CodeAction>(action)
        }
        return CompletableFuture.completedFuture(rendered)
    }

    override fun resolveCodeAction(params: CodeAction): CompletableFuture<CodeAction> {
        guard<CodeAction>()?.let { return it }
        // V-F — codeAction/resolve (ADR 0131) : l'action rendue par
        // `codeAction` est DÉJÀ COMPLÈTE (titre + kind + edit — les
        // plans se re-prouvent à la requête, ADR 0115 : un plan périmé
        // n'existe pas) ; le resolve est l'IDENTITÉ — le client peut
        // appeler, la réponse est stable.
        return CompletableFuture.completedFuture(params)
    }

}
