package jo.codeide.lsp.host

import jo.lspxml.api.CanauxCouleurXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.GenreCompletionXml
import jo.lspxml.api.GenreSymboleXml
import jo.lspxml.api.PropositionCompletionXml
import jo.lspxml.api.SessionLangageXml
import jo.lspxml.api.SeveriteXml
import jo.lspxml.api.SymboleDocumentXml
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionKind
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
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentColorParams
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentRangeFormattingParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.LinkedEditingRangeParams
import org.eclipse.lsp4j.LinkedEditingRanges
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameOptions
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SelectionRange
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentSyncKind
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Serveur LSP4J du moteur XML (XE1, LSP_XML.md §4.1 « session », §4.2
 * pipeline) — adaptateur MINCE : le protocole vit ici, la langue vit
 * dans la [SessionLangageXml] du moteur (types neutres, X2 : le moteur
 * ne connaît pas LSP4J, l'hôte ne connaît pas le parseur).
 *
 * Cycle de vie : une instance par CONNEXION (le supplier de la définition
 * cel-lsp fabrique, [SessionLspXml.serveur]) — initialize → initialized
 * → didOpen/didChange/didClose → shutdown → exit. Le client est injecté
 * par le transport in-process (cel-lsp appelle `connect` par réflexion,
 * même contrat que les serveurs des moteurs réécrits du dépôt
code-lsp).
 *
 * Capacités déclarées (honnêtes, LSP 3.17) : synchronisation de document
 * COMPLÈTE + publication de diagnostics — RIEN d'autre à XE1 (la
 * complétion arrive XE2, le survol/définition XE3 ; l'éditeur cèle sur
 * les capacités, les méthodes LSP4J non surchargées restent les défauts).
 *
 * Les notifications tardives (entre shutdown et exit) sont tolérées : la
 * session moteur les ignore déjà, ce serveur en fait autant.
 *
 * @param session la session moteur de CETTE connexion (fermée à
 *        shutdown/exit — jamais avant).
 * @param versionServeur version du moteur (serverInfo, traçabilité).
 * @param aLArret rappel de décompte à l'arrêt du serveur (la façade
 *        [SessionLspXml] retire la session des vivantes — contrat
 *        « 0 ressource orpheline »).
 */
@Suppress("TooManyFunctions")
internal class XmlLanguageServer(
    private val session: SessionLangageXml,
    private val versionServeur: String,
    private val aLArret: () -> Unit = {},
) : LanguageServer {
    /** Client distant (injecté par le transport). */
    @Volatile
    private var client: LanguageClient? = null

    /** Textes LSP courants (offsets moteur → positions LSP, versions). */
    private val documents = ConcurrentHashMap<String, DocumentLsp>()

    /** Service de documents (didOpen/didChange/didClose/didSave). */
    private val serviceDocuments: TextDocumentService = ServiceDocuments()

    /** Service d'espace de travail (notifications vides à XE1). */
    private val serviceEspace: WorkspaceService = ServiceEspace()

    /** Connecté par le transport in-process (réflexion cel-lsp). */
    public fun connect(client: LanguageClient) {
        this.client = client
    }

    // ── LanguageServer ──────────────────────────────────────────────────

    override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> {
        val dossiers = params.workspaceFolders?.size ?: 0
        LOGGER.info { "initialize: workspaceFolders=$dossiers (XE1, mono-espace)" }
        // v0.134.4 — XP9 CORRIGÉ : les fournisseurs (hover, définition,
        // quick-fixes, outline) sont déclarés INCONDITIONNELLEMENT.
        // La négociation par capacités clientes (v0.134.1) sous-déclarait :
        // le client cel-lsp n'envoie PAS textDocument.definition dans ses
        // ClientCapabilities alors qu'il CONSOMME la définition (gate
        // LspLanguage sur capabilities) — la définition XML était perdue.
        // Sémantique LSP correcte : le serveur annonce ce qu'il SAIT faire ;
        // un client qui ne consomme pas une capacité ne l'appelle simplement
        // pas. Les capacités clientes restent lues pour le FORMAT du survol
        // (KP14 : MarkupContent si supporté).
        val capabilities = ServerCapabilities()
        capabilities.setTextDocumentSync(TextDocumentSyncKind.Full)
        // XE2 : complétion (déclencheurs `<` (nouvelle balise), `=`
        // (valeur), `:` (espace de noms) et `"` (v0.134.4 : ouverture
        // d'une valeur d'attribut — le client cel-ui n'ouvre le popup
        // à préfixe VIDE qu'après un char déclencheur ; sans `"`, la
        // complétion de valeur juste après la quote ouvrante
        // n'était jamais demandée).
        val completion = CompletionOptions()
        completion.triggerCharacters = listOf("<", "=", ":", "\"")
        completion.resolveProvider = false
        capabilities.setCompletionProvider(completion)
        // XE3 : SURVOL et DÉFINITION (déclarés — voir note XP9 ci-dessus).
        capabilities.setHoverProvider(true)
        capabilities.setDefinitionProvider(true)
        // XE4 : QUICK-FIXES (codeAction).
        capabilities.setCodeActionProvider(true)
        // S1 : OUTLINE documentSymbol.
        capabilities.setDocumentSymbolProvider(true)
        // XP11 (v0.134.8) : PLIAGE foldingRange — chaque balise fermée
        // est pliable (le DOM porte les plages), l'hôte traduit en
        // lignes LSP.
        capabilities.setFoldingRangeProvider(true)
        // S3 (lot du 19/10) : RENAME BORNÉ des entrées values +
        // références documents ouverts — miroir du « rename honnête »
        // Java/Kotlin (prepareRename = plage + placeholder, rename
        // borné = WorkspaceEdit legacy `changes`, le client cel-lsp
        // n'annonce PAS documentChanges). Framework et ressources par
        // fichier : jamais renommables (sous-rapport honnête).
        val rename = RenameOptions()
        rename.prepareProvider = true
        capabilities.setRenameProvider(rename)
        // S3 (lot du 19/10) : FORMATAGE — ré-indentation canonique
        // seule (profondeur DOM, contenu des lignes intact — les
        // commentaires/CDATA ne sont pas modélisés : jamais réécrits).
        capabilities.setDocumentFormattingProvider(true)
        // L3 (plan 1.3.0) : RÉFÉRENCES et SURLIGNAGE d'occurrences des
        // ressources projet (même preuve que le renommage borné).
        capabilities.setReferencesProvider(true)
        capabilities.setDocumentHighlightProvider(true)
        // L3 (suite) : formatage de PLAGE (ré-indentation bornée),
        // ÉDITION LIÉE des balises (ouvrante ↔ fermante) et PLAGE DE
        // SÉLECTION (chaîne DOM).
        capabilities.setDocumentRangeFormattingProvider(true)
        capabilities.setLinkedEditingRangeProvider(true)
        capabilities.setSelectionRangeProvider(true)
        // L3 (suite) : COULEURS de document (littéraux + @color résolus)
        // — le client ne les consomme pas encore (écart consigné).
        capabilities.setColorProvider(true)
        // KP14 (v0.129.20) : hover en MarkupContent si le client supporte
        // le MarkupContent, sinon MarkedString (déprécié LSP 3.0).
        // Le client cel-lsp supporte MarkupContent → on l'utilise.
        val result = InitializeResult(capabilities)
        val info = ServerInfo()
        info.name = NOM_SERVEUR
        info.version = versionServeur
        result.serverInfo = info
        return CompletableFuture.completedFuture(result)
    }

    override fun initialized(params: org.eclipse.lsp4j.InitializedParams) {
        LOGGER.fine { "initialized" }
    }

    override fun shutdown(): CompletableFuture<Any> {
        LOGGER.info { "shutdown — fermeture de la session moteur XML" }
        session.close()
        aLArret()
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        LOGGER.info { "exit" }
        // Ceinture et bretelles : exit sans shutdown (client brutal) —
        // session.close() est idempotente, aLArret() aussi (no-op si déjà
        // retirée).
        session.close()
        aLArret()
    }

    override fun getTextDocumentService(): TextDocumentService = serviceDocuments

    override fun getWorkspaceService(): WorkspaceService = serviceEspace

    // ── Publication ─────────────────────────────────────────────────────

    /**
     * Publie les diagnostics du document [uri] : traduction offsets →
     * positions LSP (UTF-16), plages VIDES élargies d'un caractère quand
     * le texte le permet (un marqueur en fin de texte doit se VOIR), puis
     * push LSP au client.
     *
     * v0.134.4 — XP15 CORRIGÉ : le convertisseur vit dans le [DocumentLsp]
     * (construit UNE fois par version du document) au lieu d'être
     * reconstruit à CHAQUE traduction (scan O(n) par diagnostic).
     */
    private fun publier(uri: String) {
        val clientCourant = client ?: return
        val document = documents[uri]
        val diagnostics =
            document?.let { traduire(session.diagnostics(uri), it.convertisseur) } ?: emptyList()
        val params = PublishDiagnosticsParams(uri, diagnostics)
        document?.version?.let { params.version = it }
        try {
            clientCourant.publishDiagnostics(params)
        } catch (t: Throwable) {
            LOGGER.log(Level.WARNING, "publication diagnostics XML échouée ($uri)", t)
        }
    }

    /**
     * REPUBLIE les documents OUVERTS (ADR 0211/0213 — miroir du serveur
     * Kotlin) : appelé par la façade quand la passe d'indexation XML
     * ABOUTIT — les références publiées pendant la fenêtre de
     * sous-lecture (index ressources encore froid : garde « dumb mode =
     * silence » X4) se re-diagnostiquent dès que l'index est nourri.
     */
    internal fun republierDocumentsOuverts() {
        documents.keys.forEach { publier(it) }
    }

    /** Traduit les diagnostics neutres en diagnostics LSP. */
    private fun traduire(
        diagnostics: List<DiagnosticXml>,
        convertisseur: ConvertisseurPositions,
    ): List<Diagnostic> =
        diagnostics.map { diagnostic ->
            val start = convertisseur.positionDe(diagnostic.start)
            val end = convertisseur.positionDe(diagnostic.end)
            val range =
                if (end == start && diagnostic.end < convertisseur.length) {
                    Range(start, convertisseur.positionDe(diagnostic.end + 1))
                } else {
                    Range(start, end)
                }
            Diagnostic(
                range,
                diagnostic.message,
                severiteLspDe(diagnostic.severity),
                NOM_SERVEUR,
                diagnostic.code,
            )
        }

    /** Position LSP (ligne, colonne UTF-16) d'un décalage du texte.
     *  v0.134.4 — XP15 : le convertisseur vient du [DocumentLsp] (partagé
     *  pour tout le document, jamais reconstruit par appel). */
    private fun positionDe(
        offset: Int,
        convertisseur: ConvertisseurPositions,
    ): Position = convertisseur.positionDe(offset)

    /** Gravité LSP d'une gravité neutre. */
    private fun severiteLspDe(severity: SeveriteXml): DiagnosticSeverity =
        when (severity) {
            SeveriteXml.ERREUR -> DiagnosticSeverity.Error
            SeveriteXml.WARNING -> DiagnosticSeverity.Warning
        }

    // ── Services ────────────────────────────────────────────────────────

    /** Document LSP courant : texte (pour les positions) + version.
     *  v0.134.4 — XP15 : le convertisseur offset↔position est construit
     *  UNE fois à la création (le texte d'un DocumentLsp est IMMUTABLE —
     *  chaque didChange en crée un nouveau). */
    private class DocumentLsp(
        public val text: String,
        public val version: Int?,
    ) {
        /** Convertisseur partagé de CE texte (scan O(n) une seule fois). */
        public val convertisseur: ConvertisseurPositions = ConvertisseurPositions.pour(text)
    }

    /**
     * Service de documents : didOpen/didChange/didClose branchés sur la
     * session moteur, publication après chaque frappe ; didSave sans
     * effet (les diagnostics vivent au fil de l'eau). La COMPLÉTION
     * (XE2) traduit position→offset, consulte le moteur, traduit les
     * propositions neutres en CompletionItems (kind, détail, sortText
     * — le tri total voyage dans la clé, motif du LSP Java/Kotlin).
     */
    private inner class ServiceDocuments : TextDocumentService {
        override fun didOpen(params: DidOpenTextDocumentParams) {
            val document = params.textDocument
            val uri = document.uri
            documents[uri] = DocumentLsp(document.text, document.version)
            session.ouvrirDocument(uri, document.text)
            publier(uri)
        }

        override fun didChange(params: DidChangeTextDocumentParams) {
            val uri = params.textDocument.uri
            val version = params.textDocument.version
            val current = documents[uri]
            // Version obsolète (frappe arrivée en désordre) : ignorée —
            // la dernière gagne, comme la validation atomique de lsp:java.
            if (version != null && current?.version != null && version < current.version!!) return
            var text = current?.text ?: ""
            for (changement in params.contentChanges) {
                val range = changement.range
                text =
                    if (range == null) {
                        // Synchronisation complète (capacité déclarée).
                        changement.text
                    } else {
                        // Changement par plage (client non conforme) :
                        // appliqué au texte courant, jamais d'exception.
                        appliquerPlage(text, range, changement.text)
                    }
            }
            documents[uri] = DocumentLsp(text, version)
            session.modifierDocument(uri, text)
            publier(uri)
        }

        override fun didClose(params: DidCloseTextDocumentParams) {
            val uri = params.textDocument.uri
            documents.remove(uri)
            session.fermerDocument(uri)
            // Vidange LSP : les squiggles partent avec le document.
            try {
                client?.publishDiagnostics(PublishDiagnosticsParams(uri, emptyList()))
            } catch (t: Throwable) {
                LOGGER.log(Level.WARNING, "vidange diagnostics XML échouée ($uri)", t)
            }
        }

        override fun didSave(params: DidSaveTextDocumentParams) {
            // XP3+XP7 : didSave republice les diagnostics — utile après
            // un push de classpath (rescan des ressources).
            publier(params.textDocument.uri)
        }

        /** Complétion au curseur (XE2) — traductions seules, moteur neutre. */
        override fun completion(
            params: CompletionParams,
        ): CompletableFuture<Either<List<CompletionItem>, CompletionList>> {
            val uri = params.textDocument.uri
            val document = documents[uri]
            val offset = document?.convertisseur?.decalageDe(params.position) ?: 0
            val proposals =
                try {
                    if (document != null) session.completion(uri, offset) else emptyList()
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "complétion XML échouée ($uri)", t)
                    emptyList()
                }
            val items = proposals.map { proposition -> itemLspDe(proposition) }
            // v0.134.1 — XP16 : isIncomplete=true si le plafond est atteint.
            // Le moteur limite à PLAFOND_PROPOSITIONS (60) — si on a exactement
            // ce nombre, il y a potentiellement PLUS de propositions disponibles
            // que ce qu'on rend. Le client doit savoir qu'il ne doit pas cacher
            // d'autres résultats de filtrage.
            val incomplet = items.size >= SEUIL_COMPLETION_INCOMPLETE
            return CompletableFuture.completedFuture(Either.forRight(CompletionList(incomplet, items)))
        }

        /**
         * Quick-fixes (XE4) : pour chaque diagnostic `xml.*` de la
         * requête, le moteur rend des ÉDITIONS neutres (CorrectifXml) —
         * l'hôte les traduit en CodeAction (il possède le document
         * LSP, les positions UTF-16 sont locales).
         *
         * Exemption detekt ciblée (règle 16) : LoopWithTooMany-
         * JumpStatements — les gardes du balayage (code absent, code
         * hors moteur) sont des états DISTINCTS du protocole.
         */
        @Suppress("LoopWithTooManyJumpStatements")
        override fun codeAction(params: CodeActionParams): CompletableFuture<List<Either<Command, CodeAction>>> {
            val uri = params.textDocument.uri
            val document = documents[uri]
            val actions = mutableListOf<CodeAction>()
            for (diagnostic in params.context.diagnostics) {
                val code = diagnostic.code?.left ?: continue
                if (!code.startsWith(PREFIXE_CODE)) continue
                val convertisseur = document?.convertisseur ?: continue
                val offset = convertisseur.decalageDe(diagnostic.range.start)
                val quickfixes =
                    try {
                        session.quickfixes(uri, offset)
                    } catch (t: Throwable) {
                        LOGGER.log(Level.WARNING, "quick-fixes XML échoués ($uri)", t)
                        emptyList()
                    }
                quickfixes.forEach { correctif ->
                    val edits =
                        correctif.edits.map { edit ->
                            TextEdit(
                                Range(
                                    positionDe(edit.start, convertisseur),
                                    positionDe(edit.end, convertisseur),
                                ),
                                edit.text,
                            )
                        }
                    val action = CodeAction(correctif.title)
                    action.kind = CodeActionKind.QuickFix
                    action.diagnostics = listOf(diagnostic)
                    action.edit = WorkspaceEdit(linkedMapOf(uri to edits))
                    actions.add(action)
                }
            }
            return CompletableFuture.completedFuture(
                actions.map { action -> Either.forRight<Command, CodeAction>(action) },
            )
        }

        /** Survol (XE3) : contenu texte simple, `null` si non résolu. */
        override fun hover(params: HoverParams): CompletableFuture<Hover?> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(null)
            val offset = document.convertisseur.decalageDe(params.position)
            val contenu =
                try {
                    session.hover(uri, offset)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "survol XML échoué ($uri)", t)
                    null
                }
            val result =
                contenu?.let {
                    Hover(org.eclipse.lsp4j.MarkupContent(org.eclipse.lsp4j.MarkupKind.PLAINTEXT, it.value))
                }
            return CompletableFuture.completedFuture(result)
        }

        /**
         * Définition (XE3) : emplacements neutres traduits en Locations
         * LSP — la cible se relit sur disque (FUSE), illisible = omise.
         */
        override fun definition(
            params: DefinitionParams,
        ): CompletableFuture<Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyLeft())
            val offset = document.convertisseur.decalageDe(params.position)
            val locations =
                try {
                    session.definitions(uri, offset)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "définition XML échouée ($uri)", t)
                    emptyList()
                }
            val locations =
                locations.mapNotNull { location ->
                    locationLspDe(location)
                }
            return CompletableFuture.completedFuture(Either.forLeft(locations))
        }

        /**
         * prepareRename (S3 — rename borné des entrées values) : la
         * plage du NOM + le placeholder (nom courant) si le curseur
         * porte une cible renommable, `null` sinon (l'éditeur ne
         * propose pas le geste — jamais de renommage silencieux à
         * l'aveugle).
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount +
         * SwallowedException — document inconnu, cible absente et
         * défaut hôte sont des RÉGIMES distincts (miroir Kotlin : le
         * catch est le contrat — une panne de session ne tue pas
         * l'hôte).
         */
        @Suppress("ReturnCount", "SwallowedException")
        override fun prepareRename(
            params: PrepareRenameParams,
        ): CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(null)
            val rangeRenamable =
                try {
                    session.rangeRenamable(uri, document.convertisseur.decalageDe(params.position))
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "prepareRename XML échoué ($uri)", t)
                    null
                } ?: return CompletableFuture.completedFuture(null)
            val result =
                PrepareRenameResult(
                    Range(
                        document.convertisseur.positionDe(rangeRenamable.range.start),
                        document.convertisseur.positionDe(rangeRenamable.range.end),
                    ),
                    rangeRenamable.placeholder,
                )
            return CompletableFuture.completedFuture(Either3.forSecond(result))
        }

        /**
         * Renommage borné (S3 — miroir I8 « rename honnête » Java) : la
         * déclaration (entrées values, chaque fichier déclarant) + les
         * références des documents ouverts deviennent des TextEdits
         * groupés par fichier (forme legacy `changes` — le client
         * cel-lsp n'annonce PAS documentChanges). AUCUN échec
         * silencieux : sans cible = erreur TYPOÉE RequestFailed
         * (-32803) avec data {code: renommage.sansCible}.
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount — document
         * inconnu et sans cible sont des RÉGIMES distincts (erreur
         * TYPOÉE I8 — jamais de succès vide silencieux).
         */
        @Suppress("ReturnCount")
        override fun rename(params: RenameParams): CompletableFuture<WorkspaceEdit> {
            val uri = params.textDocument.uri
            val document =
                documents[uri]
                    ?: return futureEnEchec(sansCible(uri, params.position))
            val locations =
                try {
                    session.rename(uri, document.convertisseur.decalageDe(params.position))
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "rename XML échoué ($uri)", t)
                    throw org.eclipse.lsp4j.jsonrpc.ResponseErrorException(
                        org.eclipse.lsp4j.jsonrpc.messages.ResponseError(
                            org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode.RequestFailed.value,
                            "Renommage échoué : $t",
                            null,
                        ),
                    )
                }
            if (locations.isEmpty()) {
                return futureEnEchec(sansCible(uri, params.position))
            }
            return CompletableFuture.completedFuture(editionsRenommage(locations, params.newName))
        }

        /**
         * Références (L3) : occurrences PROUVÉES de la ressource sous
         * le curseur — déclarations de l'index puis références des
         * documents ouverts, traduites en Locations LSP (même
         * mécanique que la définition). Liste VIDE sans cible prouvée
         * (référence framework, curseur hors ressource).
         */
        override fun references(params: ReferenceParams): CompletableFuture<List<Location>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val offset = document.convertisseur.decalageDe(params.position)
            val locations =
                try {
                    session.references(uri, offset, params.context.isIncludeDeclaration)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "references XML échoué ($uri)", t)
                    emptyList()
                }
            val locations =
                locations.mapNotNull { location ->
                    locationLspDe(location)
                }
            return CompletableFuture.completedFuture(locations)
        }

        /**
         * Surlignage d'occurrences (L3) : décalages neutres →
         * DocumentHighlight LSP (déclarante = Write, références =
         * Read) du document COURANT seul. Liste VIDE sans cible.
         */
        override fun documentHighlight(params: DocumentHighlightParams): CompletableFuture<List<DocumentHighlight>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val offset = document.convertisseur.decalageDe(params.position)
            val highlights =
                try {
                    session.highlightsDocument(uri, offset)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "documentHighlight XML échoué ($uri)", t)
                    emptyList()
                }
            val result =
                highlights.map { highlighting ->
                    DocumentHighlight(
                        Range(
                            document.convertisseur.positionDe(highlighting.start),
                            document.convertisseur.positionDe(highlighting.end),
                        ),
                        if (highlighting.kind == jo.lspxml.api.GenreSurlignageXml.WRITE) {
                            DocumentHighlightKind.Write
                        } else {
                            DocumentHighlightKind.Read
                        },
                    )
                }
            return CompletableFuture.completedFuture(result)
        }

        /**
         * Formatage de PLAGE (L3) : mêmes règles que [formatting],
         * restreintes aux lignes qui INTERSECTENT la plage — les
         * éditions ne sortent JAMAIS de la plage demandée (une édition
         * hors plage décalerait le buffer du client). Document cassé :
         * liste VIDE (succès sans édition, jamais d'exception).
         */
        override fun rangeFormatting(params: DocumentRangeFormattingParams): CompletableFuture<List<TextEdit>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val taille = styleDesOptions(params.options)
            val start = document.convertisseur.decalageDe(params.range.start)
            val end = document.convertisseur.decalageDe(params.range.end)
            val edits =
                try {
                    session.formatter(uri, start, end, taille)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "rangeFormatting XML échoué ($uri)", t)
                    emptyList()
                }
            val edits =
                edits.map { edit ->
                    TextEdit(
                        Range(
                            document.convertisseur.positionDe(edit.start),
                            document.convertisseur.positionDe(edit.end),
                        ),
                        edit.text,
                    )
                }
            return CompletableFuture.completedFuture(edits)
        }

        /**
         * Édition liée des balises (L3) : le nom de l'ouvrante ↔ le nom
         * de la fermante du même élément. `null` hors nom de balise
         * fermée (la spec : réponse null = pas de liaison — jamais
         * d'invention).
         */
        @Suppress("ReturnCount")
        override fun linkedEditingRange(params: LinkedEditingRangeParams): CompletableFuture<LinkedEditingRanges> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(null)
            val offset = document.convertisseur.decalageDe(params.position)
            val ranges =
                try {
                    session.rangesLiees(uri, offset)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "linkedEditingRange échoué ($uri)", t)
                    null
                } ?: return CompletableFuture.completedFuture(null)
            val plagesLieesLsp =
                LinkedEditingRanges(
                    listOf(
                        Range(
                            document.convertisseur.positionDe(ranges.opening.start),
                            document.convertisseur.positionDe(ranges.opening.end),
                        ),
                        Range(
                            document.convertisseur.positionDe(ranges.closing.start),
                            document.convertisseur.positionDe(ranges.closing.end),
                        ),
                    ),
                )
            return CompletableFuture.completedFuture(plagesLieesLsp)
        }

        /**
         * Chaînes de sélection (L3) : pour CHAQUE position demandée,
         * la chaîne des nœuds englobants (du plus profond — attribut —
         * au fichier entier), SelectionRanges LSP imbriqués. L'ordre
         * de la requête est conservé.
         */
        override fun selectionRange(params: SelectionRangeParams): CompletableFuture<List<SelectionRange>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val chaines =
                try {
                    session.selections(
                        uri,
                        params.positions.map { position ->
                            document.convertisseur.decalageDe(position)
                        },
                    )
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "selectionRange XML échoué ($uri)", t)
                    emptyList()
                }
            return CompletableFuture.completedFuture(
                chaines.map { chain ->
                    val ranges =
                        chain.ranges.map { range ->
                            Range(
                                document.convertisseur.positionDe(range.start),
                                document.convertisseur.positionDe(range.end),
                            )
                        }
                    var result = SelectionRange(ranges.last(), null as SelectionRange?)
                    for (index in ranges.indices.reversed().drop(1)) {
                        result = SelectionRange(ranges[index], result)
                    }
                    result
                },
            )
        }

        /**
         * Couleurs du document (L3) : littéraux `#RGB`/`#ARGB`/
         * `#RRGGBB`/`#AARRGGBB` et références `@color/…` résolues —
         * ColorInformation LSP (plage + canaux 0..1). Liste VIDE
         * pour un document inconnu (jamais d'exception).
         */
        override fun documentColor(params: DocumentColorParams): CompletableFuture<List<ColorInformation>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val couleurs =
                try {
                    session.couleurs(uri)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "documentColor échoué ($uri)", t)
                    emptyList()
                }
            val result =
                couleurs.map { couleur ->
                    ColorInformation(
                        Range(
                            document.convertisseur.positionDe(couleur.start),
                            document.convertisseur.positionDe(couleur.end),
                        ),
                        Color(couleur.rouge, couleur.vert, couleur.bleu, couleur.alpha),
                    )
                }
            return CompletableFuture.completedFuture(result)
        }

        /**
         * Présentation d'une couleur (L3) : le libellé canonique et
         * l'édition de remplacement de la plage d'origine. Liste VIDE
         * sans couleur sur la plage (l'éditeur garde sa forme).
         */
        override fun colorPresentation(params: ColorPresentationParams): CompletableFuture<List<ColorPresentation>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val start = document.convertisseur.decalageDe(params.range.start)
            val end = document.convertisseur.decalageDe(params.range.end)
            val presentations =
                try {
                    session.presentationCouleur(
                        uri,
                        start,
                        end,
                        CanauxCouleurXml(
                            rouge = params.color.red,
                            vert = params.color.green,
                            bleu = params.color.blue,
                            alpha = params.color.alpha,
                        ),
                    )
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "colorPresentation échoué ($uri)", t)
                    emptyList()
                }
            val result =
                presentations.map { presentation ->
                    val rendered = ColorPresentation(presentation.libelle)
                    rendered.textEdit =
                        TextEdit(
                            Range(
                                document.convertisseur.positionDe(presentation.start),
                                document.convertisseur.positionDe(presentation.end),
                            ),
                            presentation.libelle,
                        )
                    rendered
                }
            return CompletableFuture.completedFuture(result)
        }

        /**
         * Formatage (S3) : les éditions de ré-indentation du moteur
         * (décalages) deviennent des TextEdits LSP sur le document
         * courant (convertisseur partagé du DocumentLsp — XP15).
         * Refus du moteur (document cassé) = liste VIDE (succès sans
         * édition : le document reste tel quel, jamais d'exception).
         */
        override fun formatting(params: DocumentFormattingParams): CompletableFuture<List<TextEdit>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val edits =
                try {
                    session.formatter(uri, optionsIndentation(params))
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "formatting XML échoué ($uri)", t)
                    emptyList()
                }
            val edits =
                edits.map { edit ->
                    TextEdit(
                        Range(
                            document.convertisseur.positionDe(edit.start),
                            document.convertisseur.positionDe(edit.end),
                        ),
                        edit.text,
                    )
                }
            return CompletableFuture.completedFuture(edits)
        }

        /**
         * Taille d'indentation demandée (options du client, défaut 4).
         * Session 5 : le STYLE des FormattingOptions — clé « style »
         * (« android » = 4 espaces, la convention Android Studio ;
         * « custom » = indentSize libre borné 1..16) ; la mesure
         * `indentSize` surcharge tout, le tabSize reste le repli (le
         * contrat S3 « options du client » est inchangé) — la lecture
         * vit dans [styleDesOptions].
         */
        /** Le style + mesures des options LSP (session 5). */
        private fun styleDesOptions(
            options: org.eclipse.lsp4j.FormattingOptions?,
        ): Int {
            @Suppress("DEPRECATION") val proprietes = options?.properties
            return jo.lspxml.format.StyleFormattageXml.sinceOptions(
                proprietes?.get("style"),
                proprietes?.get("indentSize")?.toIntOrNull(),
                options?.takeIf { it.tabSize > 0 }?.tabSize,
            )
        }

        private fun optionsIndentation(params: DocumentFormattingParams): Int =
            styleDesOptions(params.options)

        /** Erreur TYPOÉE « sans cible » (miroir Java/Kotlin — data FR). */
        private fun sansCible(
            uri: String,
            position: Position,
        ): org.eclipse.lsp4j.jsonrpc.ResponseErrorException =
            org.eclipse.lsp4j.jsonrpc.ResponseErrorException(
                org.eclipse.lsp4j.jsonrpc.messages.ResponseError(
                    org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode.RequestFailed.value,
                    "Aucune ressource renommable à la position du curseur.",
                    java.util.Map.of(
                        "code",
                        "renommage.sansCible",
                        "uri",
                        uri,
                        "line",
                        position.line,
                        "character",
                        position.character,
                    ),
                ),
            )

        /** Future en échec, compatible API 26 (miroir Kotlin). */
        private fun <T> futureEnEchec(erreur: Throwable): CompletableFuture<T> =
            CompletableFuture<T>().apply { completeExceptionally(erreur) }

        /**
         * Emplacements neutres → WorkspaceEdit legacy `changes` : le
         * texte cible vient du document ouvert (version vive) ou du
         * disque (fichier fermé — le déclarant n'est pas forcément
         * ouvert) ; illisible = emplacement OMIS (jamais une édition
         * fausse — miroir locationLspDe).
         *
         * Exemption detekt ciblée (règle 16) : SwallowedException — la
         * lecture disque best-effort EST le contrat (fichier illisible
         * = occurrence OMISE, jamais une édition fausse).
         */
        @Suppress("SwallowedException")
        private fun editionsRenommage(
            locations: List<jo.lspxml.api.EmplacementXml>,
            nouveauNom: String,
        ): WorkspaceEdit {
            val changes = LinkedHashMap<String, List<TextEdit>>()
            for (location in locations) {
                val texteFichier =
                    documents[location.uri]?.text
                        ?: try {
                            java.io.File(java.net.URI(location.uri)).readText()
                        } catch (t: Throwable) {
                            null
                        }
                        ?: continue // illisible : occurrence OMISE
                val convertisseur = ConvertisseurPositions.pour(texteFichier)
                val edit =
                    TextEdit(
                        Range(
                            convertisseur.positionDe(location.start),
                            convertisseur.positionDe(location.end),
                        ),
                        nouveauNom,
                    )
                changes[location.uri] = (changes[location.uri] ?: emptyList()) + edit
            }
            return WorkspaceEdit(changes)
        }

        /**
         * Outline (S1) : `textDocument/documentSymbol` — la session
         * rend l'arbre DOM neutre, l'hôte traduit en `DocumentSymbol`
         * LSP (kinds, ranges UTF-16, enfants imbriqués). Liste VIDE
         * pour un document inconnu ou fermé (jamais d'exception).
         */
        override fun documentSymbol(
            params: DocumentSymbolParams,
        ): CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val symbols =
                try {
                    session.symbolesDocument(uri)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "documentSymbol XML échoué ($uri)", t)
                    emptyList()
                }
            val result =
                symbols.map { symbole ->
                    Either.forRight<SymbolInformation, DocumentSymbol>(symboleLspDe(symbole, document.convertisseur))
                }
            return CompletableFuture.completedFuture(result)
        }

        /** Version vide typée de la réponse définition. */
        private fun emptyLeft(): Either<List<Location>, List<org.eclipse.lsp4j.LocationLink>> =
            Either.forLeft(emptyList())

        /**
         * Pliage (XP11) : `textDocument/foldingRange` — la session rend
         * les plages DOM neutres (décalages), l'hôte traduit en lignes
         * LSP. Une plage mono-ligne (ouvrante et fermante sur la même
         * ligne) N'EST PAS émise : un pli qui ne replie rien n'est que
         * du bruit pour le client (choix documenté, testé). Document
         * inconnu/fermé : liste VIDE (jamais d'exception).
         */
        override fun foldingRange(
            params: org.eclipse.lsp4j.FoldingRangeRequestParams,
        ): CompletableFuture<List<org.eclipse.lsp4j.FoldingRange>> {
            val uri = params.textDocument.uri
            val document = documents[uri] ?: return CompletableFuture.completedFuture(emptyList())
            val ranges =
                try {
                    session.rangesPliables(uri)
                } catch (t: Throwable) {
                    LOGGER.log(Level.WARNING, "foldingRange XML échoué ($uri)", t)
                    emptyList()
                }
            val result =
                ranges.mapNotNull { range ->
                    val start = document.convertisseur.positionDe(range.start)
                    val end = document.convertisseur.positionDe(range.end)
                    if (end.line <= start.line) {
                        return@mapNotNull null
                    }
                    org.eclipse.lsp4j.FoldingRange(start.line, end.line)
                }
            return CompletableFuture.completedFuture(result)
        }

        /**
         * Emplacement neutre → Location LSP : la cible se relit sur
         * disque (lecture bornée par requête — FUSE).
         *
         * Exemption detekt ciblée (règle 16) : SwallowedException — une
         * cible illisible = définition OMISE (X4 : jamais fausse),
         * l'exception est le signal, pas une perte.
         */
        @Suppress("SwallowedException")
        private fun locationLspDe(location: jo.lspxml.api.EmplacementXml): Location? {
            // Le tampon OUVERT du serveur domine (version vive — un
            // document ouvert sans fichier réel reste servable), le
            // disque sert les fichiers fermés ; illisible = emplacement
            // OMIS (jamais une position fausse — miroir D3).
            val texteCible =
                documents[location.uri]?.text
                    ?: try {
                        java.io.File(java.net.URI(location.uri)).readText()
                    } catch (t: Throwable) {
                        null
                    }
            val text = texteCible ?: return null
            // v0.134.4 — XP15 : convertisseur local au texte cible (une
            // lecture = une construction, le fichier cible n'a pas de
            // DocumentLsp côté hôte).
            val convertisseur = ConvertisseurPositions.pour(text)
            return Location(
                location.uri,
                Range(convertisseur.positionDe(location.start), convertisseur.positionDe(location.end)),
            )
        }

        /** Proposition neutre → CompletionItem LSP (kind, détail, tri). */
        private fun itemLspDe(proposition: PropositionCompletionXml): CompletionItem {
            val item = CompletionItem(proposition.libelle)
            item.kind = genreLspDe(proposition.kind)
            proposition.detail?.let { item.detail = it }
            item.sortText = proposition.texteTri
            return item
        }

        /** Genre neutre → CompletionItemKind. */
        private fun genreLspDe(kind: GenreCompletionXml): CompletionItemKind =
            when (kind) {
                GenreCompletionXml.BALISE -> CompletionItemKind.Class

                GenreCompletionXml.ATTRIBUT -> CompletionItemKind.Field

                GenreCompletionXml.VALEUR_ENUM,
                GenreCompletionXml.VALEUR_FANION,
                -> CompletionItemKind.EnumMember

                GenreCompletionXml.REFERENCE -> CompletionItemKind.Reference

                GenreCompletionXml.ENTREE_VALEURS -> CompletionItemKind.Value

                GenreCompletionXml.STYLE -> CompletionItemKind.Struct
            }

        /**
         * Symbole neutre → DocumentSymbol LSP : nom, détail, kind,
         * plage (balise complète) et selectionRange (nom seul), enfants
         * récursifs. La conversion offset → Position UTF-16 est partagée
         * avec le reste du serveur (decalageDe / positionDe).
         */
        private fun symboleLspDe(
            symbole: SymboleDocumentXml,
            convertisseur: ConvertisseurPositions,
        ): DocumentSymbol {
            val range =
                Range(convertisseur.positionDe(symbole.debutSelection), convertisseur.positionDe(symbole.finSelection))
            val selection =
                Range(convertisseur.positionDe(symbole.startRange), convertisseur.positionDe(symbole.endRange))
            val children = symbole.children.map { enfant -> symboleLspDe(enfant, convertisseur) }
            val sym =
                DocumentSymbol(
                    // name =
                    symbole.nom,
                    // kind =
                    kindLspDe(symbole.kind),
                    // range =
                    range,
                    // selectionRange =
                    selection,
                )
            symbole.detail?.let { sym.detail = it }
            if (children.isNotEmpty()) sym.children = children
            return sym
        }

        /** Genre neutre → SymbolKind LSP. */
        private fun kindLspDe(kind: GenreSymboleXml): SymbolKind =
            when (kind) {
                GenreSymboleXml.ROOT -> SymbolKind.Module
                GenreSymboleXml.VUE -> SymbolKind.Class
                GenreSymboleXml.CONTENEUR -> SymbolKind.Class
                GenreSymboleXml.INCLUSION -> SymbolKind.Object
                GenreSymboleXml.ENTREE_VALEURS -> SymbolKind.Field
                GenreSymboleXml.STYLE -> SymbolKind.Struct
                GenreSymboleXml.ITEM -> SymbolKind.Object
                GenreSymboleXml.OTHER -> SymbolKind.Object
            }

        /** Applique un changement par plage (client non conforme, robustesse). */
        private fun appliquerPlage(
            text: String,
            range: Range,
            remplacement: String,
        ): String {
            val convertisseur = ConvertisseurPositions.pour(text)
            val start = convertisseur.decalageDe(range.start)
            val end = convertisseur.decalageDe(range.end)
            return StringBuilder(text).replace(start, end.coerceAtLeast(start), remplacement).toString()
        }
    }

    /** Service d'espace : notifications acceptées, sans effet à XE1. */
    private inner class ServiceEspace : WorkspaceService {
        override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
            // XE1 : aucune configuration d'espace consommée.
        }

        override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
            // XP8 + lot L1 : RAFRAÎCHIR l'index des ressources (le scan
            // suit les événements — une ressource créée/modifiée hors
            // éditeur change la résolution des références), PUIS
            // republier les diagnostics des documents ouverts.
            try {
                session.refreshSources()
            } catch (t: Throwable) {
                LOGGER.log(Level.WARNING, "rafraîchissement des ressources échoué (ignoré)", t)
            }
            for (uri in documents.keys) {
                publier(uri)
            }
        }
    }

    private companion object {
        /** Taille d'indentation par défaut (convention Android). */
        private const val INDENTATION_DEFAUT = 4

        private val LOGGER: Logger = Logger.getLogger(XmlLanguageServer::class.java.name)

        /** Nom du serveur (serverInfo, source des diagnostics). */
        private const val NOM_SERVEUR: String = "codeide-xml"

        /** Préfixe des codes de diagnostics QUICK-FIXABLES du moteur. */
        private const val PREFIXE_CODE: String = "xml."

        /** v0.134.1 — XP16 : seuil au-delà duquel la complétion est marquée
         *  isIncomplete=true (le moteur limite à 60 propositions). */
        private const val SEUIL_COMPLETION_INCOMPLETE: Int = 60
    }
}
