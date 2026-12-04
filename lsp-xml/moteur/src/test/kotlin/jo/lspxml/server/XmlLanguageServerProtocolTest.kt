package jo.lspxml.server

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.services.LanguageClient
import org.junit.Test

/**
 * Tests du PROTOCOLE du serveur `lspxml` ([XmlLanguageServer]) — l'étape
 * « autonomie des serveurs ». Le serveur est monté IN-PROCESS sur le vrai
 * moteur (résolution ServiceLoader du classpath de test) avec un client
 * ESPION (proxy dynamique enregistrant les publications de diagnostics).
 *
 * Le contrat testé :
 *  - la MATRICE DE CAPABILITÉS est honnête (annoncées = servies ;
 *    non-annoncées = absentes — miroir de la règle du dépôt, jamais de
 *    capability fantôme) ;
 *  - les GARDES protocolaires : requête avant `initialized` → -32002,
 *    après `shutdown` → -32600, second `initialize` → -32600 ;
 *  - la CONVERSION décalages ↔ positions (les plages des diagnostics
 *    tombent sur les bonnes lignes/colonnes du document ouvert) ;
 *  - le CYCLE de documents : publication débouncée à l'ouverture, vidée
 *    à la fermeture.
 */
class XmlLanguageServerProtocolTest {

    /**
     * Le client espion : proxy dynamique sur [LanguageClient] — seules les
     * PUBLICATIONS de diagnostics comptent (enregistrées), tout le reste
     * rend null ou un futur complété.
     */
    private class SpyClient {
        val published = AtomicReference<PublishDiagnosticsParams?>()

        /** Le proxy branché sur le serveur (connect). */
        val proxy: LanguageClient = java.lang.reflect.Proxy.newProxyInstance(
            LanguageClient::class.java.classLoader,
            arrayOf(LanguageClient::class.java),
        ) { _, method, args ->
            if (method.name == "publishDiagnostics") {
                published.set(args?.get(0) as PublishDiagnosticsParams)
            }
            if (method.returnType == CompletableFuture::class.java) {
                CompletableFuture.completedFuture(null)
            } else {
                null
            }
        } as LanguageClient

        fun awaitPublication(timeoutMs: Long = 2_000): PublishDiagnosticsParams? {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                published.get()?.let { return it }
                Thread.sleep(10)
            }
            return published.get()
        }
    }

    /** Le serveur monté pour chaque test (moteur réel, sans nourrissage). */
    private fun freshServer(client: SpyClient): XmlLanguageServer =
        XmlLanguageServer().also { it.connect(client.proxy) }

    private fun initialize(server: XmlLanguageServer, rootUri: String? = null) {
        val params = InitializeParams()
        params.rootUri = rootUri
        server.initialize(params).get()
        server.initialized(InitializedParams())
    }

    private fun open(server: XmlLanguageServer, uri: String, text: String) {
        server.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
    }

    // ── Matrice de capacités (annoncées = servies) ───────────────────

    /** La réponse initialize : serverInfo exact + encodage UTF-16 + sync plein texte. */
    @Test
    fun serverInfoAndSyncKind() {
        val server = freshServer(SpyClient())
        val result = server.initialize(InitializeParams()).get()
        assertEquals("lspxml", result.serverInfo.name, "serverInfo.name exact « lspxml »")
        assertNotNull(result.serverInfo.version, "version lue du descripteur de pack")
        assertEquals("utf-16", result.capabilities.positionEncoding, "encodage annoncé")
        assertEquals(
            org.eclipse.lsp4j.TextDocumentSyncKind.Full,
            result.capabilities.textDocumentSync.getLeft(),
            "synchronisation plein texte",
        )
    }

    /** Les CAPACITÉS ANNONCÉES sont exactement celles servies par le serveur. */
    @Test
    fun announcedCapabilitiesAreServed() {
        val server = freshServer(SpyClient())
        val capabilities = server.initialize(InitializeParams()).get().capabilities
        assertTrue(capabilities.completionProvider.triggerCharacters.isNotEmpty())
        assertTrue(capabilities.hoverProvider.getLeft(), "hover servi")
        assertTrue(capabilities.definitionProvider.getLeft(), "definitions servies")
        assertTrue(capabilities.referencesProvider.getLeft(), "references servies")
        assertTrue(capabilities.documentHighlightProvider.getLeft(), "documentHighlight servi")
        assertTrue(capabilities.documentSymbolProvider.getLeft(), "documentSymbol servi")
        assertTrue(capabilities.foldingRangeProvider.getLeft(), "foldingRange servi")
        assertTrue(capabilities.documentFormattingProvider.getLeft(), "formatting servi")
        assertTrue(capabilities.documentRangeFormattingProvider.getLeft(), "rangeFormatting servi")
        assertTrue(capabilities.renameProvider.getRight().prepareProvider, "rename préparé servi")
        assertEquals(
            listOf("quickfix"),
            capabilities.codeActionProvider.getRight().codeActionKinds,
            "actions de code : quickfix",
        )
        assertTrue(capabilities.colorProvider.getLeft(), "documentColor servi")
        assertTrue(capabilities.selectionRangeProvider.getLeft(), "selectionRange servi")
        assertTrue(capabilities.linkedEditingRangeProvider.getLeft(), "linkedEditingRange servi")
    }

    /** Les capacités NON servies ne sont PAS annoncées (aucune fantôme). */
    @Test
    fun unservedCapabilitiesAreSilent() {
        val server = freshServer(SpyClient())
        val capabilities = server.initialize(InitializeParams()).get().capabilities
        assertNull(capabilities.semanticTokensProvider, "semanticTokens non annoncé")
        assertNull(capabilities.codeLensProvider, "codeLens non annoncé")
        assertNull(capabilities.inlayHintProvider, "inlayHint non annoncé")
        assertNull(capabilities.signatureHelpProvider, "signatureHelp non annoncé")
        assertNull(capabilities.workspaceSymbolProvider, "workspaceSymbol non annoncé")
        assertNull(capabilities.documentOnTypeFormattingProvider, "onTypeFormatting non annoncé")
        assertNull(capabilities.callHierarchyProvider, "callHierarchy non annoncé")
        assertNull(capabilities.typeHierarchyProvider, "typeHierarchy non annoncé")
    }

    // ── Gardes protocolaires ─────────────────────────────────────────

    /** Toute requête AVANT initialize est rejetée par -32002 (ServerNotInitialized). */
    @Test
    fun requestBeforeInitializeRejected() {
        val server = freshServer(SpyClient())
        val params = CompletionParams()
        params.textDocument = TextDocumentIdentifier("file:///x.xml")
        params.position = Position(0, 1)
        // Le rejet typé est JETÉ (lsp4j le sérialise en erreur sur le fil ;
        // in-process, il se propage depuis l'appel).
        val failure = runCatching { server.completion(params).get() }.exceptionOrNull()
        val cause = failure?.cause ?: failure
        assertTrue(cause is ResponseErrorException, "rejet typé -32002, reçu : $cause")
        assertEquals(-32002, (cause as ResponseErrorException).responseError.code, "code exact")
    }

    /** Un second initialize est rejeté par -32600 (InvalidRequest). */
    @Test
    fun secondInitializeRejected() {
        val server = freshServer(SpyClient())
        initialize(server)
        val failure = runCatching { server.initialize(InitializeParams()).get() }.exceptionOrNull()
        val cause = failure?.cause ?: failure
        assertTrue(cause is ResponseErrorException, "rejet typé -32600, reçu : $cause")
        assertEquals(-32600, (cause as ResponseErrorException).responseError.code, "code exact")
    }

    /** Toute requête APRÈS shutdown est rejetée par -32600 (InvalidRequest). */
    @Test
    fun requestAfterShutdownRejected() {
        val server = freshServer(SpyClient())
        initialize(server)
        server.shutdown().get()
        val params = CompletionParams()
        params.textDocument = TextDocumentIdentifier("file:///x.xml")
        params.position = Position(0, 1)
        val failure = runCatching { server.completion(params).get() }.exceptionOrNull()
        val cause = failure?.cause ?: failure
        assertTrue(cause is ResponseErrorException, "rejet typé -32600, reçu : $cause")
        assertEquals(-32600, (cause as ResponseErrorException).responseError.code, "code exact InvalidRequest")
    }

    // ── Documents : conversion des plages + publication ──────────────

    /** didOpen publie les diagnostics AVEC les plages converties (lignes/colonnes). */
    @Test
    fun diagnosticsPublishedWithConvertedRanges() {
        val client = SpyClient()
        val server = freshServer(client)
        initialize(server)
        // Balise ouverte jamais fermée : l'erreur vit sur la LIGNE 1.
        val uri = "file:///layout.xml"
        open(server, uri, "<LinearLayout>\n  <TextView\n")
        val publication = client.awaitPublication()
        assertNotNull(publication, "une publication arrive après didOpen (débogage 100 ms)")
        assertEquals(uri, publication.uri, "publication pour le bon document")
        assertTrue(publication.diagnostics.isNotEmpty(), "le XML malformé produit des diagnostics")
        // La balise non fermée est signalée SUR SA BALISE OUVRANTE : le nom
        // `<LinearLayout>` occupe les décalages 1..13 de la ligne 0 — la
        // conversion décalage → position doit retomber EXACTEMENT dessus.
        val diagnostic = publication.diagnostics.first()
        assertEquals(0, diagnostic.range.start.line, "ligne de l'erreur")
        assertEquals(1, diagnostic.range.start.character, "colonne de départ (après « < »)")
        assertEquals(0, diagnostic.range.end.line, "ligne de fin")
        assertEquals(13, diagnostic.range.end.character, "colonne de fin (fin du nom)")
    }

    /** didClose vide les marqueurs du client (publication vide). */
    @Test
    fun closeClearsMarkers() {
        val client = SpyClient()
        val server = freshServer(client)
        initialize(server)
        val uri = "file:///layout.xml"
        open(server, uri, "<LinearLayout>\n")
        client.awaitPublication()
        server.didClose(DidCloseTextDocumentParams(TextDocumentIdentifier(uri)))
        val cleared = client.awaitPublication()
        assertNotNull(cleared, "la fermeture publie (vide)")
        assertEquals(0, cleared.diagnostics.size, "marqueurs vidés à la fermeture")
    }

}
