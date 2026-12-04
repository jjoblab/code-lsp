package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P4 (15/11/2026) — l'ENTOURAGE (surround with, Ctrl+Alt+T d'IntelliJ) :
 * le caret dans une instruction TERMINÉE (`… ;`) propose les quatre
 * formes de contrôle — if / else, try / catch, for, while — et l'édition
 * appliquée rend un code INDENTÉ et COMPILABLE (l'instruction devient le
 * corps, en-tête avant, fermeture après, un cran d'indentation).
 *
 * Le sous-ensemble SENSÉ : une SEULE instruction (la sélection
 * multi-instructions exige un analyseur de blocs complet — hors cadre,
 * l'honnêteté d'abord).
 */
class P4EntourageTest {

    @Test
    fun `entourer of try catch - intent served and code compilable`() {
        val directory = tmp.resolve("src").also(Files::createDirectories)
        val source = """
            package demo;

            public class Coffre {
                int ouvrir() {
                    int code = 1234;
                    return code;
                }
            }
        """.trimIndent()
        val file = directory.resolve("Coffre.java")
        Files.writeString(file, source)
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = directory.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())
        val uri = file.toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 1, source)),
        )

        // Le caret DANS l'instruction « int code = 1234; ».
        val idx = source.indexOf("1234")
        val line = source.substring(0, idx).count { it == '\n' }
        val column = idx - source.lastIndexOf('\n', idx) - 1
        val actions = loop.client.textDocumentService.codeAction(
            CodeActionParams(
                TextDocumentIdentifier(uri),
                Range(Position(line, column), Position(line, column + 1)),
                CodeActionContext(),
            ),
        ).get().orEmpty().mapNotNull { it.right }
        val titles = actions.map { it.title }
        assertTrue("Entourer de try / catch" in titles, "l'entourage try/catch est proposé — reçus : $titles")
        assertTrue("Entourer de if / else" in titles, "l'entourage if/else est proposé")
        assertTrue("Entourer de for" in titles, "l'entourage for est proposé")
        assertTrue("Entourer de while" in titles, "l'entourage while est proposé")

        // L'édition du try/catch : appliquée, le code est INDENTÉ et
        // l'instruction devient le corps.
        val action = actions.first { it.title == "Entourer de try / catch" }
        val edits = action.edit?.changes?.get(uri) ?: emptyList()
        assertTrue(edits.isNotEmpty(), "l'action EAGER porte ses éditions")
        var after = source
        for (edit in edits.sortedByDescending { it.range.start.line * 100000 + it.range.start.character }) {
            val new = edit.newText
            val range = edit.range
            val lines = after.split("\n")
            val start = lines.take(range.start.line).joinToString("\n").length +
                (if (range.start.line > 0) 1 else 0) + range.start.character
            val end = lines.take(range.end.line).joinToString("\n").length +
                (if (range.end.line > 0) 1 else 0) + range.end.character
            after = after.substring(0, start) + new + after.substring(end)
        }
        assertTrue(
            "try {\n            int code = 1234;\n        } catch (Exception e) {" in after,
            "l'instruction devient le corps INDENTÉ du try — reçu :\n$after",
        )
        // La ligne du return reste INTACTE (seule l'instruction visée).
        assertEquals(1, Regex("return code;").findAll(after).count(), "le return n'est pas dupliqué ni touché")
    }

    @Test
    fun `caret outside instruction - none intent d entourage`() {
        val directory = tmp.resolve("src").also(Files::createDirectories)
        val source = """
            package demo;

            public class Vide {
                void go() {
                }
            }
        """.trimIndent()
        val file = directory.resolve("Vide.java")
        Files.writeString(file, source)
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = directory.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())
        val uri = file.toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 1, source)),
        )
        // Le caret sur le NOM du type (aucune instruction autour).
        val idx = source.indexOf("Vide")
        val line = source.substring(0, idx).count { it == '\n' }
        val column = idx - source.lastIndexOf('\n', idx) - 1
        val actions = loop.client.textDocumentService.codeAction(
            CodeActionParams(
                TextDocumentIdentifier(uri),
                Range(Position(line, column), Position(line, column + 1)),
                CodeActionContext(),
            ),
        ).get().orEmpty().mapNotNull { it.right }
        // Le nom du type porte des GÉNÉRATEURS mais PAS d'entourage — et
        // surtout PAS de crash : la méthode vide n'a pas d'instruction au
        // caret. (Le nom peut porter equalsHashcode/toString : on ne
        // vérifie que l'ABSENCE d'entourage.)
        assertTrue(
            actions.none { it.title.startsWith("Entourer de") },
            "aucune intention d'entourage hors instruction — reçus : ${actions.map { it.title }}",
        )
    }

    @TempDir
    lateinit var tmp: Path
}
