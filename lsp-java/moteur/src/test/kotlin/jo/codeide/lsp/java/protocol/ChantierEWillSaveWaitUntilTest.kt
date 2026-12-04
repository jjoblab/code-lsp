package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WillSaveTextDocumentParams
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Chantier E (14/11/2026) — organisation des imports À LA SAUVEGARDE :
 * `textDocument/willSaveWaitUntil` rend les éditions d'organisation des
 * imports AVANT l'écriture disque (« Optimize imports on the fly »
 * d'IntelliJ — miroir du chantier F Kotlin). Le MÊME organisateur que
 * l'action de code `source.organizeImports` : tri stable, inutilisés
 * retirés, doublons fusionnés.
 *
 * Contrats verrouillés :
 *  - les capacités annoncent willSaveWaitUntil + save.includeText
 *    (la négociation cliente en dépend) ;
 *  - un document avec imports NON TRIÉS reçoit les éditions de tri à la
 *    sauvegarde ;
 *  - un bloc d'imports PROPRE ne reçoit RIEN (idempotence — une
 *    sauvegarde ne réécrit jamais un document propre) ;
 *  - un document jamais ouvert reçoit une liste VIDE (honnête, I9).
 */
class ChantierEWillSaveWaitUntilTest {

    @Test
    fun `capabilities - willSaveWaitUntil and save includeText annonces`() {
        val server = JavaLanguageServer(fabriqueEngine = { null })
        val capabilities = server.initialize(
            InitializeParams().apply { rootUri = tmp.toUri().toString() },
        ).get().capabilities
        val sync = capabilities.textDocumentSync
        assertNotNull(sync, "la synchronisation est annoncée")
        assertTrue(sync.isRight, "la forme OPTIONS est posée (chantier E) — reçue : ${sync.left}")
        val options = sync.right
        assertEquals(
            org.eclipse.lsp4j.TextDocumentSyncKind.Full,
            options.change,
            "le kind reste FULL (fiche 059)",
        )
        assertTrue(options.willSaveWaitUntil, "willSaveWaitUntil annoncé")
        assertEquals(true, options.save?.right?.includeText, "save.includeText annoncé")
    }

    @Test
    fun `imports non sorted - edits of tri a the sauvegarde`() {
        val directory = tmp.resolve("src").also(Files::createDirectories)
        val file = directory.resolve("Main.java")
        // Bloc NON TRIÉ : java.util après java.io (l'ordre alphabétique
        // exige io < util), un import DOUBLÉ, un INUTILISÉ.
        val source = """
            package demo;

            import java.util.List;
            import java.io.File;
            import java.util.List;
            import java.text.SimpleDateFormat;

            public class Main {
                File f;
                List<String> l;
            }
        """.trimIndent()
        file.writeText(source)
        val loop = loopPrete(directory)
        val uri = file.toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, source)),
        )
        val edits = loop.client.textDocumentService.willSaveWaitUntil(
            WillSaveTextDocumentParams(TextDocumentIdentifier(uri), org.eclipse.lsp4j.TextDocumentSaveReason.Manual),
        ).get()
        assertTrue(edits.isNotEmpty(), "un bloc non trié reçoit des éditions — reçues : $edits")
        val text = edits.joinToString("") { it.newText }
        assertTrue(
            text.contains("import java.io.File"),
            "l'édition réorganisée contient l'import File — reçue : ${edits.map { it.newText }}",
        )
        assertTrue(
            text.indexOf("java.io.File") < text.indexOf("java.util.List"),
            "le tri alphabétique io < util est appliqué",
        )
        assertTrue(
            !text.contains("SimpleDateFormat"),
            "l'import INUTILISÉ est retiré du bloc",
        )
        // Le DOUBLON : une seule occurrence de java.util.List dans le texte.
        assertEquals(
            1,
            text.split("java.util.List").size - 1,
            "le doublon java.util.List est fusionné — texte : $text",
        )
    }

    @Test
    fun `imports propres - none edit (idempotence)`() {
        val directory = tmp.resolve("src2").also(Files::createDirectories)
        val file = directory.resolve("Main.java")
        val source = """
            package demo;

            import java.io.File;
            import java.util.List;

            public class Main {
                File f;
                List<String> l;
            }
        """.trimIndent()
        file.writeText(source)
        val loop = loopPrete(directory)
        val uri = file.toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, source)),
        )
        val edits = loop.client.textDocumentService.willSaveWaitUntil(
            WillSaveTextDocumentParams(TextDocumentIdentifier(uri), org.eclipse.lsp4j.TextDocumentSaveReason.Manual),
        ).get()
        assertTrue(edits.isEmpty(), "un bloc PROPRE ne reçoit RIEN — reçues : $edits")
    }

    @Test
    fun `document never opened - list vide honest`() {
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams()).get()
        loop.client.initialized(InitializedParams())
        val edits = loop.client.textDocumentService.willSaveWaitUntil(
            WillSaveTextDocumentParams(
                TextDocumentIdentifier(tmp.resolve("Inconnu.java").toUri().toString()),
                org.eclipse.lsp4j.TextDocumentSaveReason.Manual,
            ),
        ).get()
        assertTrue(edits.isEmpty(), "un document jamais ouvert rend une liste VIDE — reçues : $edits")
    }

    // --------------------------------------------------------------- //
    // Utilitaires
    // --------------------------------------------------------------- //

    /** Monte la boucle + initialise le serveur sur le dossier de sources. */
    private fun loopPrete(directory: Path): LoopLocale {
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = directory.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())
        return loop
    }

    @TempDir
    lateinit var tmp: Path
}
