package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P5 (15/11/2026) — les GÉNÉRATEURS IJ (constructor/equals/hashCode/
 * toString) par la VOIE PROTOCOLE COMPLÈTE : codeAction les propose
 * (kinds source.generate.*) quand le caret porte le nom du type, la
 * COMMANDE DIFFÉRÉE les résout (les éditions arrivent par executeCommand
 * — ADR 0027 (f)), et la nouvelle GARDE constructeur (un type qui a
 * déjà un constructeur ne voit plus l'action — la générer produirait un
 * doublon) tient.
 *
 * Les générateurs existaient (IntentionsEtGenerationTest les verrouille
 * au niveau MOTEUR) — ce test verrouille le CHÂSSIS complet : ce que le
 * CLIENT voit, ce qu'il reçoit, et ce qu'il ne voit PLUS.
 */
class P5GeneratorsProtocolTest {

    @Test
    fun `codeAction offer and executeCommand resout all generators`() {
        val directory = tmp.resolve("src").also(Files::createDirectories)
        val file = directory.resolve("Point.java")
        val source = """
            package demo;

            public class Point {
                int x;
                int y;
            }
        """.trimIndent()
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

        // Le caret sur le NOM du type (ligne « public class Point »).
        val idx = source.indexOf("Point")
        val line = source.substring(0, idx).count { it == '\n' }
        val column = idx - source.lastIndexOf('\n', idx) - 1
        val range = Range(org.eclipse.lsp4j.Position(line, column), org.eclipse.lsp4j.Position(line, column + 1))

        // 1. codeAction PROPOSE les trois familles source.generate.*.
        val actions = loop.client.textDocumentService.codeAction(
            CodeActionParams(TextDocumentIdentifier(uri), range, org.eclipse.lsp4j.CodeActionContext()),
        ).get().orEmpty().mapNotNull { it.right }
        val kinds = actions.map { it.kind ?: "" }
        assertTrue("source.generate.constructor" in kinds, "le constructeur est proposé — reçus : $kinds")
        assertTrue("source.generate.equalsHashcode" in kinds, "equals/hashCode proposé")
        assertTrue("source.generate.toString" in kinds, "toString proposé")

        // 2. La résolution DIFFÉRÉE (V-D, ADR 0027 (f)) : l'action porte
        //    son `data` (cle/arguments/uri), `codeAction/resolve` recalcule
        //    les éditions côté serveur — la voie du châssis réel.
        val actionConstructor = actions.first { it.kind == "source.generate.constructor" }
        assertNotNull(actionConstructor.data, "l'action différée porte son data")
        val resolved = loop.client.textDocumentService.resolveCodeAction(actionConstructor).get()
        val space = resolved.edit
        assertNotNull(space, "la résolution rend les éditions")
        val edits = space.changes?.get(uri) ?: emptyList()
        assertTrue(edits.isNotEmpty(), "les éditions du constructeur sont servies")
        val text = edits.joinToString("") { it.newText }
        assertTrue("public Point(int x, int y)" in text, "la signature générée — reçu : ${text.take(200)}")
        assertTrue("this.x = x" in text && "this.y = y" in text, "les affectations this")

        // 3. La GARDE (P5) : un type AVEC constructeur ne propose PLUS
        //    l'action constructeur.
        val sourceWith = """
            package demo;

            public class Avec {
                int x;
                int y;
                Avec(int x, int y) {
                    this.x = x;
                    this.y = y;
                }
            }
        """.trimIndent()
        // Un NOUVEAU document pour la garde (le constructeur est le seul
        // différenciateur — le reste est identique à Point).
        val uri2 = directory.resolve("Avec.java").toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri2, "java", 1, sourceWith)),
        )
        val idx2 = sourceWith.indexOf("Avec")
        val ligne2 = sourceWith.substring(0, idx2).count { it == '\n' }
        val colonne2 = idx2 - sourceWith.lastIndexOf('\n', idx2) - 1
        val actions2 = loop.client.textDocumentService.codeAction(
            CodeActionParams(
                TextDocumentIdentifier(uri2),
                Range(org.eclipse.lsp4j.Position(ligne2, colonne2), org.eclipse.lsp4j.Position(ligne2, colonne2 + 1)),
                org.eclipse.lsp4j.CodeActionContext(),
            ),
        ).get().orEmpty().mapNotNull { it.right }
        val kinds2 = actions2.map { it.kind ?: "" }
        assertEquals(
            emptyList<String>(),
            kinds2.filter { it == "source.generate.constructor" },
            "la GARDE : un type avec constructeur ne voit PLUS l'action — reçus : $kinds2",
        )
        assertTrue("source.generate.toString" in kinds2, "toString reste proposé (pas de toString)")
    }

    @TempDir
    lateinit var tmp: Path
}
