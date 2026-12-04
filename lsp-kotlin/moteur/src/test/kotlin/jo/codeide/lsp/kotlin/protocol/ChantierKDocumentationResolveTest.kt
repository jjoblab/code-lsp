// CodeIDE — CHANTIER K (parité Android Studio — documentation différée à
// la complétion, 14/11/2026) : l'item d'une déclaration TOP-LEVEL du
// document porte son nom en `data` ; completionItem/resolve rend la KDoc
// en MarkupContent markdown — la charge ne porte QUE les items consultés.
package jo.codeide.lsp.kotlin.protocol

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextDocumentPositionParams

/**
 * Le chantier K : la KDoc au completionItem/resolve.
 *
 * **Les cas verrouillés** :
 *  - la complétion d'un nom déclaré avec KDoc porte `data.symbole` ;
 *  - le resolve rend la KDoc en markdown ;
 *  - une déclaration SANS KDoc ne porte PAS `data.symbole` (pas de doc
 *    à résoudre) ;
 *  - la capacité annonce completionProvider.resolveProvider = true.
 */
class ChantierKDocumentationResolveTest {

    /** Un serveur avec la session PAR DÉFAUT (les déclarations vivent dans le document ouvert). */
    private fun monte(): ServerLanguageKotlin {
        val server = ServerLanguageKotlin()
        val loop = LoopLocale(server)
        loop.start()
        server.initialize(InitializeParams()).get(15, TimeUnit.SECONDS)
        server.initialized(org.eclipse.lsp4j.InitializedParams())
        return server
    }

    @Test
    fun `chantierK---the-resolve-rend-the-kdoc-of-the-declaration`() {
        val server = monte()
        val uri = "file:///ck1.kt"
        val source =
            "package demo\n" +
                "\n" +
                "/** Additionne deux entiers.\n" +
                " * @param a le premier\n" +
                " */\n" +
                "fun additionner(a: Int, b: Int): Int = a + b\n" +
                "\n" +
                "fun demo(): Int {\n" +
                "    return addi\n" +
                "}\n"
        server.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 1, source)))
        val position = org.eclipse.lsp4j.Position(8, 15)
        val response = server.completion(
            CompletionParams(TextDocumentIdentifier(uri), position),
        ).get(15, TimeUnit.SECONDS).right
        val item = response.items.firstOrNull { it.label == "additionner" }
        assertNotNull(item, "la complétion devait proposer additionner ; rendu : ${response.items.map { it.label }}")
        assertNotNull(item.data, "l'item déclaré avec KDoc porte data (symbole)")
        // Le RESOLVE : la KDoc rendue en markdown.
        item.data = mapOf("symbole" to "additionner", "uri" to uri)
        val resolved = server.resolveCompletionItem(item).get(15, TimeUnit.SECONDS)
        val doc = resolved.documentation?.right
        assertNotNull(doc, "le resolve devait rendre la KDoc")
        assertEquals("markdown", doc.kind)
        assertTrue(
            doc.value.contains("Additionne deux entiers"),
            "la KDoc rendue porte le texte ; reçu : <<${doc.value}>>",
        )
        server.textDocumentService.didClose(
            org.eclipse.lsp4j.DidCloseTextDocumentParams(TextDocumentIdentifier(uri)),
        )
    }

    @Test
    fun `chantierK---declaration-without-kdoc-ne-gate-pas-symbol`() {
        val server = monte()
        val uri = "file:///ck2.kt"
        val source =
            "package demo\n" +
                "\n" +
                "fun calculer(x: Int): Int = x * 2\n" +
                "\n" +
                "fun demo(): Int {\n" +
                "    return calcu\n" +
                "}\n"
        server.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 1, source)))
        val position = org.eclipse.lsp4j.Position(5, 15)
        val response = server.completion(
            CompletionParams(TextDocumentIdentifier(uri), position),
        ).get(15, TimeUnit.SECONDS).right
        val item = response.items.firstOrNull { it.label == "calculer" }
        assertNotNull(item, "la complétion devait proposer calculer ; rendu : ${response.items.map { it.label }}")
        // SANS KDoc : data.symbole ne doit PAS exister (rien à résoudre).
        val data = item.data as? Map<*, *>
        assertNull(
            data?.get("symbole"),
            "une déclaration sans KDoc ne porte pas data.symbole ; data=$data",
        )
        server.textDocumentService.didClose(
            org.eclipse.lsp4j.DidCloseTextDocumentParams(TextDocumentIdentifier(uri)),
        )
    }

    @Test
    fun `chantierK---the-capacity-announced-the-resolve-of-completion`() {
        val server = monte()
        val init = ServerLanguageKotlin().initialize(InitializeParams()).get(15, TimeUnit.SECONDS)
        // (le serveur du montage a déjà initialisé — un NEUF porte la capacité)
        assertTrue(
            init.capabilities.completionProvider.resolveProvider == true,
            "completionProvider.resolveProvider devait être annoncé (contrat LSP du resolve)",
        )
    }
}
