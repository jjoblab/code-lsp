// CodeIDE — CHANTIER F (« Optimize imports on the fly », 14/11/2026) :
// à la sauvegarde (willSaveWaitUntil), le serveur rend les éditions
// d'ORGANISATION des imports — le MÊME organisateur que l'action de code
// source (KC-10). Un bloc PROPRE ne rend RIEN (idempotence I1 : une
// sauvegarde ne réécrit jamais un document propre).
package jo.codeide.lsp.kotlin.protocol

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextDocumentSaveReason
import org.eclipse.lsp4j.WillSaveTextDocumentParams

/**
 * Le chantier F : l'organisation des imports À LA SAUVEGARDE.
 *
 * **Les cas verrouillés** :
 *  - un document avec imports EN DÉSORDRE reçoit les éditions
 *    d'organisation (tri + retrait des inutilisés prouvés) ;
 *  - un bloc DÉJÀ PROPRE reçoit une liste VIDE (idempotence I1) ;
 *  - les capacités annoncent willSaveWaitUntil + save.includeText.
 */
class ChantierFOrganisationSauvegardeTest {

    /** Un serveur SANS racine — la session PAR DÉFAUT porte l'organisateur (KC-10). */
    private fun server(): ServerLanguageKotlin = ServerLanguageKotlin()

    /** Le montage complet : boucle démarrée, initialisation faite. */
    private fun monte(): ServerLanguageKotlin {
        val server = server()
        val loop = LoopLocale(server)
        loop.start()
        server.initialize(InitializeParams()).get(15, TimeUnit.SECONDS)
        server.initialized(org.eclipse.lsp4j.InitializedParams())
        return server
    }

    @Test
    fun `chantierF---sauvegarde-organise-all-imports-en-desordre`() {
        val server = monte()
        val uri = "file:///cf1.kt"
        val source =
            "package demo\n" +
                "import java.util.List\n" +
                "import java.util.ArrayList\n" +
                "import kotlin.io.println\n" +
                "\n" +
                "fun demo(): List<String> = ArrayList()\n"
        server.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 1, source)))
        val response = server.willSaveWaitUntil(
            WillSaveTextDocumentParams(TextDocumentIdentifier(uri), TextDocumentSaveReason.Manual),
        ).get(15, TimeUnit.SECONDS)
        assertTrue(response.isNotEmpty(), "la sauvegarde devait rendre les éditions d'organisation : $response")
        // L'application des éditions rend le bloc ORGANISÉ (tri) et
        // RETIRE l'inutilisé prouvé.
        val text = apply(source, response)
        assertTrue(
            text.indexOf("import java.util.ArrayList") < text.indexOf("import java.util.List"),
            "le bloc trié place ArrayList avant List : <<$text>>",
        )
        assertTrue(
            "import kotlin.io.println" !in text,
            "l'import INUTILISÉ devait être retiré par la sauvegarde : <<$text>>",
        )
    }

    @Test
    fun `chantierF---bloc-propre-rend-nothing`() {
        val server = monte()
        val uri = "file:///cf2.kt"
        val source =
            "package demo\n" +
                "import java.util.ArrayList\n" +
                "import java.util.List\n" +
                "\n" +
                "fun demo(): List<String> = ArrayList()\n"
        server.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 1, source)))
        val response = server.willSaveWaitUntil(
            WillSaveTextDocumentParams(TextDocumentIdentifier(uri), TextDocumentSaveReason.Manual),
        ).get(15, TimeUnit.SECONDS)
        assertTrue(response.isEmpty(), "un bloc PROPRE ne devait rien rendre (idempotence I1) : $response")
    }

    @Test
    fun `chantierF---capabilities-annoncent-willSaveWaitUntil-and-includeText`() {
        val server = server()
        val loop = LoopLocale(server)
        loop.start()
        val init = server.initialize(InitializeParams()).get(15, TimeUnit.SECONDS)
        server.initialized(org.eclipse.lsp4j.InitializedParams())
        val sync = init.capabilities.textDocumentSync
        assertTrue(sync.isRight, "la synchronisation devait être en forme OPTIONS")
        val options = sync.right
        assertTrue(options.willSaveWaitUntil, "willSaveWaitUntil devait être annoncé")
        assertEquals(true, options.save?.right?.includeText, "save.includeText devait être annoncé")
    }

    /** L'application NAÏVE des éditions (une passe, plages disjointes, ordre inverse). */
    private fun apply(source: String, edits: List<org.eclipse.lsp4j.TextEdit>): String {
        var text = source
        val sorted = edits.sortedByDescending { it.range.start.line * 100000 + it.range.start.character }
        for (edit in sorted) {
            // Positions UTF-16 → offsets (le texte du banc n'a pas de
            // surrogate pair — la conversion directe est exacte).
            fun offsetOf(p: org.eclipse.lsp4j.Position): Int {
                var line = 0
                var start = 0
                for (i in 0 until text.length) {
                    if (line == p.line) break
                    if (text[i] == '\n') {
                        line++
                        start = i + 1
                    }
                }
                return start + p.character
            }
            val start = offsetOf(edit.range.start)
            val end = offsetOf(edit.range.end)
            text = text.substring(0, start) + edit.newText + text.substring(end)
        }
        return text
    }
}
