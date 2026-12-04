package jo.codeide.lsp.host

import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentColorParams
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentRangeFormattingParams
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.LinkedEditingRangeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests de BOUT EN BOUT des capacités L3 XML (plan 1.3.0) — VRAI
 * serveur LSP4J branché à un client espion (même montage que
 * KotlinLanguageServerL2Test) : initialize → didOpen → requête par le
 * service de documents (chemin de production du traducteur LSP) →
 * vérification → didClose. Ces preuves alimentent la colonne « E2E »
 * de la matrice des capacités (critère 4 de l'ADR 0201).
 *
 * Le projet vit sur DISQUE (racine avec `res/` DEDANS, contrat de
 * l'index des ressources) : les déclarants `values` y sont lus.
 */
@Suppress("DEPRECATION")
class XmlLanguageServerL3Test {
    /** Dossier temporaire des racines de projet (Jupiter). */
    @field:TempDir
    public lateinit var directoryTemp: File

    /** Façade + serveur RÉEL branché à l'espion (moteur réel). */
    private class Espace(
        public val facade: SessionLspXml,
        public val server: XmlLanguageServer,
        public val espion: EspionClient,
    ) {
        public fun close() = facade.close()
    }

    /** Client espion minimal (même contrat que l'espion des autres suites). */
    private class EspionClient : org.eclipse.lsp4j.services.LanguageClient {
        public val received: MutableList<org.eclipse.lsp4j.PublishDiagnosticsParams> =
            java.util.concurrent.CopyOnWriteArrayList()

        override fun telemetryEvent(objet: Any?) {
            // Ignoré : la télémétrie ne concerne pas l'espion.
        }

        override fun publishDiagnostics(diagnostics: org.eclipse.lsp4j.PublishDiagnosticsParams) {
            received.add(diagnostics)
        }

        override fun showMessage(params: org.eclipse.lsp4j.MessageParams) {
            // Ignoré : l'espion ne collecte que publishDiagnostics.
        }

        override fun showMessageRequest(
            params: org.eclipse.lsp4j.ShowMessageRequestParams,
        ): java.util.concurrent.CompletableFuture<org.eclipse.lsp4j.MessageActionItem> =
            java.util.concurrent.CompletableFuture
                .completedFuture(null)

        override fun logMessage(params: org.eclipse.lsp4j.MessageParams) {
            // Ignoré : l'espion ne collecte que publishDiagnostics.
        }
    }

    /** Ouvre une façade + serveur réel, branché à un client espion. */
    private fun espaceAvecEspion(): Espace {
        val facade = SessionLspXml(directoryTemp.resolve("projet-${System.nanoTime()}"))
        val espion = EspionClient()
        val server = facade.server() as XmlLanguageServer
        server.connect(espion)
        return Espace(facade, server, espion)
    }

    /**
     * Projet minimal portant une MINI-PLATEFORME (patron
     * XmlLanguageServerTest) ; la racine source est INJECTÉE (l'index
     * des ressources y lit ses déclarants `values`).
     */
    private fun projetMiniPlateforme(rootSources: File): jo.codeide.lsp.model.ProjetLsp {
        val plateforme = directoryTemp.resolve("platforms/android-${System.nanoTime()}")
        val data = plateforme.resolve("data").apply { mkdirs() }
        data.resolve("widgets.txt").writeText(
            "Wandroid.widget.Button android.widget.TextView android.view.View java.lang.Object\n",
        )
        val values = data.resolve("res/values").apply { mkdirs() }
        values.resolve("attrs.xml").writeText(
            "<resources>" +
                "<declare-styleable name=\"TextView\"><attr name=\"text\" format=\"string\"/></declare-styleable>" +
                "</resources>",
        )
        val androidJar = plateforme.resolve("android.jar").apply { writeBytes(byteArrayOf(1)) }
        return jo.codeide.lsp.model.ProjetLsp(
            directoryTemp.path,
            listOf(
                jo.codeide.lsp.model.ModuleLsp(
                    name = ":app",
                    type = jo.codeide.lsp.model.TypeModuleLsp.JVM,
                    variant = null,
                    sources =
                        jo.codeide.lsp.model.EnsemblesSources(
                            principal = listOf(rootSources.path),
                            test = emptyList(),
                            generes = emptyList(),
                        ),
                    classpath =
                        jo.codeide.lsp.model
                            .ClasspathInstantane(emptyList(), "instantane"),
                    dependancesModules = emptyList(),
                    androidJar = androidJar.path,
                    ignore = false,
                    raisonIgnore = null,
                    warnings = emptyList(),
                    fingerprint = "module-app",
                ),
            ),
            "projet",
        )
    }

    /** Position (ligne, colonne) du PREMIER caractère de [marqueur]. */
    private fun positionOf(
        text: String,
        marker: String,
    ): Position {
        val offset = text.indexOf(marker)
        var line = 0
        var column = 0
        for (index in 0 until offset) {
            if (text[index] == '\n') {
                line += 1
                column = 0
            } else {
                column += 1
            }
        }
        return Position(line, column)
    }

    @Test
    fun `initialize - les six capacites L3 declarees`() {
        val space = espaceAvecEspion()
        val capabilities =
            space.server
                .initialize(InitializeParams())
                .join()
                .capabilities
        assertTrue(capabilities.referencesProvider.left, "références déclarées (L3)")
        assertTrue(capabilities.documentHighlightProvider.left, "surlignage déclaré (L3)")
        assertTrue(capabilities.documentRangeFormattingProvider.left, "formatage de plage déclaré (L3)")
        assertTrue(capabilities.linkedEditingRangeProvider.left, "édition liée déclarée (L3)")
        assertTrue(capabilities.selectionRangeProvider.left, "plage de sélection déclarée (L3)")
        assertTrue(capabilities.colorProvider.left, "couleurs de document déclarées (L3)")
        space.close()
    }

    @Test
    fun `references et documentHighlight - par le transport reel, declarant du disque`() {
        // Projet : le déclarant values vit sur disque (l'index le prouve).
        val root = directoryTemp.resolve("src-${System.nanoTime()}")
        File(root, "res/values/strings.xml").apply {
            parentFile?.mkdirs()
            writeText("<resources><string name=\"app_nom\">CodeIDE</string></resources>")
        }
        val space = espaceAvecEspion()
        // Ordre du test « hover et definition » (qui marche) : le
        // modèle AVANT initialize, la façade pousse le classpath.
        space.facade.appliquerModele(projetMiniPlateforme(root), null)
        space.server.initialize(InitializeParams()).join()
        val uri = "file:///res/layout/main.xml"
        val text = "<linear><bouton texte=\"@string/app_nom\"/></linear>"
        space.server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
        // Références : la déclaration (disque) + l'usage du document ouvert.
        val params = ReferenceParams()
        params.textDocument = TextDocumentIdentifier(uri)
        params.position =
            positionOf(text, "app_nom").let { position -> Position(position.line, position.character + 2) }
        params.context = ReferenceContext(true)
        val references =
            space.server.textDocumentService
                .references(params)
                .join()
        val surlignageSonde = DocumentHighlightParams()
        surlignageSonde.textDocument = TextDocumentIdentifier(uri)
        surlignageSonde.position = params.position

        assertEquals(2, references.size)
        assertTrue(references.any { it.uri.endsWith("strings.xml") })
        assertEquals(1, references.count { it.uri == uri })
        // Surlignage du document courant : l'usage (lecture).
        val highlighting = DocumentHighlightParams()
        highlighting.textDocument = TextDocumentIdentifier(uri)
        highlighting.position = positionOf(text, "app_nom")
        val highlights =
            space.server.textDocumentService
                .documentHighlight(highlighting)
                .join()
        assertEquals(1, highlights.size)
        assertEquals(positionOf(text, "app_nom"), highlights.single().range.start)
        space.server.textDocumentService.didClose(
            DidCloseTextDocumentParams(TextDocumentIdentifier(uri)),
        )
        space.close()
    }

    @Test
    fun `rangeFormatting - editions dans la plage uniquement`() {
        val uri = "fixture://x.xml"
        val text = "<a>\n<b/>\n<c/>\n</a>\n"
        val space = espaceAvecEspion()
        space.server.initialize(InitializeParams()).join()
        space.server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
        val options = FormattingOptions()
        options.tabSize = 4
        val params =
            DocumentRangeFormattingParams(
                TextDocumentIdentifier(uri),
                options,
                // La plage couvre les lignes 1 et 2 (<b/> et <c/>).
                Range(Position(1, 0), Position(2, 3)),
            )
        val edits =
            space.server.textDocumentService
                .rangeFormatting(params)
                .join()
        // Les DEUX lignes de la plage s'indentent ; </a> (ligne 3, hors
        // plage) JAMAIS.
        assertEquals(listOf(Position(1, 0), Position(2, 0)), edits.map { it.range.start })
        assertTrue(edits.all { it.newText == "    " })
        space.close()
    }

    @Test
    fun `linkedEditingRange - ouvrante et fermante, hors balise null`() {
        val uri = "fixture://x.xml"
        val text = "<linear><bouton/></linear>"
        val space = espaceAvecEspion()
        space.server.initialize(InitializeParams()).join()
        space.server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
        val params = LinkedEditingRangeParams(TextDocumentIdentifier(uri), positionOf(text, "linear"))
        val ranges =
            space.server.textDocumentService
                .linkedEditingRange(params)
                .join()
        assertNotNull(ranges)
        assertEquals(2, ranges.ranges.size)
        assertEquals(positionOf(text, "linear"), ranges.ranges[0].start)
        val attendueFermante = positionOf(text, "</linear>")
        attendueFermante.character = attendueFermante.character + 2
        assertEquals(attendueFermante, ranges.ranges[1].start)
        // L'auto-fermante : aucune liaison.
        val sansLiaison =
            LinkedEditingRangeParams(TextDocumentIdentifier(uri), positionOf(text, "bouton"))
        assertEquals(
            null,
            space.server.textDocumentService
                .linkedEditingRange(sansLiaison)
                .join(),
        )
        space.close()
    }

    @Test
    fun `selectionRange - chaine profonde jusqu au fichier`() {
        val uri = "fixture://x.xml"
        val text = "<linear><bouton texte=\"Ok\"/></linear>"
        val space = espaceAvecEspion()
        space.server.initialize(InitializeParams()).join()
        space.server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
        val params = SelectionRangeParams()
        params.textDocument = TextDocumentIdentifier(uri)
        params.positions = listOf(positionOf(text, "texte"))
        val chains =
            space.server.textDocumentService
                .selectionRange(params)
                .join()
        assertEquals(1, chains.size)
        var maillon = chains.single()
        while (maillon.parent != null) maillon = maillon.parent
        assertEquals(Position(0, 0), maillon.range.start)
        assertEquals(Position(0, text.length), maillon.range.end)
        assertEquals(positionOf(text, "texte"), chains.single().range.start)
        space.close()
    }

    @Test
    fun `documentColor - litteral et reference resolue par le transport`() {
        val root = directoryTemp.resolve("src-${System.nanoTime()}")
        File(root, "res/values/colors.xml").apply {
            parentFile?.mkdirs()
            writeText("<resources><color name=\"principal\">#00FF00</color></resources>")
        }
        val space = espaceAvecEspion()
        space.server.initialize(InitializeParams()).join()
        space.facade.appliquerModele(projetMiniPlateforme(root), null)
        val uri = "fixture://x.xml"
        val text = "<a fond=\"#FF0000\" autre=\"@color/principal\" />"
        space.server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
        val params = DocumentColorParams()
        params.textDocument = TextDocumentIdentifier(uri)
        val couleurs =
            space.server.textDocumentService
                .documentColor(params)
                .join()
        // Le littéral + la référence RÉSOLUE (le déclarant du disque).
        assertEquals(2, couleurs.size)
        assertTrue(couleurs.any { it.color.red == 1.0 && it.color.green == 0.0 })
        assertTrue(couleurs.any { it.color.green == 1.0 && it.color.red == 0.0 })
        space.close()
    }
}
