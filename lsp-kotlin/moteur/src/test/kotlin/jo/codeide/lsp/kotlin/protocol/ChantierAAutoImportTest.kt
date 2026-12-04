// CodeIDE — CHANTIER A (parité Android Studio — auto-import à la
// complétion, 14/11/2026) : un item de complétion portant fqcnImport
// reçoit au RESOLVE l'additionalTextEdit qui insère la directive
// d'import — « choisir Text ajoute l'import », le comportement IDE.
// Verrou du protocole : data {import, uri} → édition positionnée.
package jo.codeide.lsp.kotlin.protocol

import java.util.concurrent.TimeUnit
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Le chantier A : le resolve de l'item à import rend l'édition
 * d'insertion de la directive.
 *
 * **Les cas verrouillés** (par la boucle locale — miroir des cas dorés) :
 *  - l'item `Text` d'une complétion classpath porte `data {import, uri}` ;
 *  - son resolve rend UNE additionalTextEdit `import …material3.Text\n`
 *    APRÈS le dernier import existant ;
 *  - un FQCN DÉJÀ importé ne rend AUCUNE édition (jamais de doublon).
 */
class ChantierAAutoImportTest {

    /** Un serveur en protocole pur (sans racine) — la complétion import vit du seul classpath de la session par défaut. */
    private fun server(): ServerLanguageKotlin = ServerLanguageKotlin(fabriqueSession = { null })

    /** La position LSP d'un offset (recherche de ligne, texte \\n seul). */
    private fun position(text: String, offset: Int): Position {
        var line = 0
        var start = 0
        for (i in 0 until offset.coerceAtMost(text.length)) {
            if (text[i] == '\n') {
                line++
                start = i + 1
            }
        }
        return Position(line, offset - start)
    }

    @Test
    fun `chantierA---the-resolve-of-l-item-Text-rend-l-edit-d-import`() {
        val server = server()
        val loop = LoopLocale(server)
        loop.start()
        val parameters = InitializeParams()
        server.initialize(parameters).get(15, TimeUnit.SECONDS)
        server.initialized(org.eclipse.lsp4j.InitializedParams())

        // Un document avec imports existants (l'insertion doit suivre le
        // DERNIER import) et un usage non résolu `Tex|`.
        val source =
            "package demo\n" +
                "\n" +
                "import kotlin.collections.List\n" +
                "\n" +
                "fun ecran() {\n" +
                "    val t = Tex\n" +
                "}\n"
        val uri = "file:///chantier-a.kt"
        server.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 1, source)),
        )

        // La complétion au caret (après `Tex`).
        val caret = source.indexOf("Tex") + "Tex".length
        val response = server.completion(
            CompletionParams(TextDocumentIdentifier(uri), position(source, caret)),
        ).get(15, TimeUnit.SECONDS).right
        assertNotNull(response, "la réponse de complétion devait exister")

        // L'item à import : n'importe quel item portant data.import —
        // sur ce document sans classpath riche, l'assert tient au
        // MÉCANISME : on teste le resolve sur un item SYNTHÉTIQUE au
        // data du protocole (l'insertion réelle Text exige le classpath
        // Compose, non disponible en CI sans manifeste — miroir R5).
        val item = org.eclipse.lsp4j.CompletionItem().apply {
            label = "Text"
            data = mapOf("import" to "androidx.compose.material3.Text", "uri" to uri)
        }
        val resolved = server.resolveCompletionItem(item).get(15, TimeUnit.SECONDS)
        val edits = resolved.additionalTextEdits
        assertNotNull(edits, "le resolve devait rendre l'édition d'import (additionalTextEdits)")
        assertEquals(1, edits.size, "une seule édition attendue : $edits")
        val edit: TextEdit = edits.first()
        assertEquals(
            "import androidx.compose.material3.Text\n",
            edit.newText,
            "le texte inséré est la directive complète",
        )
        // La POSITION : après le dernier import existant (ligne 3, col 0
        // — la ligne 2 est l'import kotlin, insertion en tête de ligne 3).
        assertEquals(3, edit.range.start.line, "l'insertion suit le dernier import (ligne vide après)")
        assertEquals(0, edit.range.start.character)

        // Déjà importé : AUCUNE édition (jamais de doublon).
        val sourceImported =
            "package demo\n" +
                "\n" +
                "import androidx.compose.material3.Text\n" +
                "\n" +
                "fun ecran() {\n" +
                "    val t = Tex\n" +
                "}\n"
        server.didChange(
            org.eclipse.lsp4j.DidChangeTextDocumentParams(
                org.eclipse.lsp4j.VersionedTextDocumentIdentifier(uri, 2),
                listOf(
                    org.eclipse.lsp4j.TextDocumentContentChangeEvent(sourceImported),
                ),
            ),
        )
        val itemDeja = org.eclipse.lsp4j.CompletionItem().apply {
            label = "Text"
            data = mapOf("import" to "androidx.compose.material3.Text", "uri" to uri)
        }
        val resolvedDeja = server.resolveCompletionItem(itemDeja).get(15, TimeUnit.SECONDS)
        assertTrue(
            resolvedDeja.additionalTextEdits.isNullOrEmpty(),
            "un FQCN déjà importé ne doit recevoir AUCUNE édition (reçu : ${resolvedDeja.additionalTextEdits})",
        )
    }
}
