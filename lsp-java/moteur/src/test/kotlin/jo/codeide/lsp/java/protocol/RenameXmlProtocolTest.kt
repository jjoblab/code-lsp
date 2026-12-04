package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * COMPLÉMENT DE CATALOGUE — le RENAME DEPUIS UN XML au niveau PROTOCOLE
 * (ADR 0032) : `textDocument/prepareRename` et `textDocument/rename` sur
 * un document XML du module servent la ressource au caret ; un document
 * XML OUVERT ne publie JAMAIS de diagnostics Java (garde du publicateur —
 * l'intention documentée de V-B devient une garde posée).
 */
class RenameXmlProtocolTest {

    /** Un dossier de module Android minimal : sources + res/. */
    private fun directoryModule(): Path {
        val root = Files.createTempDirectory("cat-xml-proto")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(
            """
            package demo;
            public class Main {
                int texte() { return R.string.bonjour; }
            }
            """.trimIndent(),
        )
        Files.createDirectories(root.resolve("res/values"))
        root.resolve("res/values").resolve("strings.xml").writeText(
            "<resources><string name=\"bonjour\">Salut</string></resources>",
        )
        Files.createDirectories(root.resolve("res/layout"))
        root.resolve("res/layout").resolve("activity.xml").writeText(
            "<LinearLayout><TextView android:text=\"@string/bonjour\"/></LinearLayout>",
        )
        return root
    }

    private fun serverOn(root: Path): JavaLanguageServer = JavaLanguageServer(
        fabriqueEngine = { r ->
            r?.let {
                jo.codeide.lsp.java.JavaEngine(
                    roots = listOf(it),
                    jars = emptyList(),
                    jdkHome = null,
                    compliance = "17",
                    levelRequest = null,
                    indexNames = null,
                    projectAndroid = jo.codeide.lsp.java.androidproject.ContractAndroidEngine(
                        namespace = "demo",
                        directoriesRes = listOf(it.resolve("res")),
                    ),
                )
            }
        },
    )

    @Test
    fun `prepareRename and rename servent the ressource d un document xml (protocol)`() {
        val root = directoryModule()
        val loop = LoopLocale(serverOn(root))
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = root.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())

        val uriXml = root.resolve("res/layout/activity.xml").toUri().toString()
        val textXml = root.resolve("res/layout/activity.xml").toFile().readText()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uriXml, "xml", 0, textXml)),
        )

        // AUCUN diagnostic Java publié pour le document XML (garde ADR 0032).
        Thread.sleep(200) // le debounce du publicateur (50 ms) a le temps de tirer
        assertNull(
            loop.espion.publications.firstOrNull { it.uri == uriXml },
            "un document XML ne publie JAMAIS de diagnostics Java",
        )

        // prepareRename : le placeholder EXACT et la plage EXACTE du nom.
        val offset = textXml.indexOf("bonjour")
        val line = textXml.substring(0, offset).count { it == '\n' }
        val result = textXml.lastIndexOf('\n', offset - 1)
        val column = offset - (if (result < 0) 0 else result + 1)
        val preparation = loop.client.textDocumentService
            .prepareRename(PrepareRenameParams(TextDocumentIdentifier(uriXml), Position(line, column)))
            .get()
        val prepareResult = preparation?.second
        assertNotNull(prepareResult, "prepareRename sert la ressource XML")
        assertEquals("bonjour", prepareResult!!.placeholder)

        // rename : la propagation multi-fichiers (Java + XML).
        val edit = loop.client.textDocumentService
            .rename(RenameParams(TextDocumentIdentifier(uriXml), Position(line, column), "salutations"))
            .get()
        assertNotNull(edit)
        val files = (edit.changes?.keys ?: emptyList())
        assertTrue(files.any { it.endsWith("Main.java") }, "le code Java est retouché : $files")
        assertTrue(files.any { it.endsWith("values/strings.xml") }, "la déclaration est retouchée : $files")
        assertTrue(files.contains(uriXml), "le document XML courant voyage sous SON URI : $files")

        loop.client.shutdown().get()
        loop.client.exit()
    }
}
