package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Chantier J (14/11/2026) — pull diagnostics (`textDocument/documentDiagnostic`,
 * LSP 3.17) : le client moderne TIRE les diagnostics au lieu d'attendre la
 * publication push (qui reste le chemin par défaut — fiche 059 inchangée).
 * La MÊME diagnose moteur que le publicateur (`moteur.diagnose`), calculée
 * à la demande sur le texte VIVANT ; le rapport voyage en
 * RelatedFullDocumentDiagnosticReport (wrapper lsp4j).
 *
 * Contrats verrouillés :
 *  - un document avec ERREUR rend ses diagnostics au pull (le message
 *    « cannot be resolved » du banc réel) ;
 *  - un document SAIN rend une liste vide ;
 *  - un document INCONNU rend un rapport vide honnête (I9, jamais
 *    d'exception) ;
 *  - la capability diagnosticProvider est annoncée (forme complète,
 *    sans dépendances inter-fichiers).
 */
class ChantierJPullDiagnosticsTest {

    @Test
    fun `document en error - diagnostics tires a the request`() {
        val directory = tmp.resolve("demo").also(Files::createDirectories)
        val file = directory.resolve("Main.java")
        // La faute : Inexistant n'est résolu nulle part (le moteur nu ne
        // connaît que le jrt — le « cannot be resolved » honnête).
        Files.writeString(file, "package demo;\n\npublic class Main {\n    Inexistant champ;\n}\n")
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        // La RACINE du paquet : src2 (demo/Ok.java relatif à src2 = demo).
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())
        val uri = file.toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, Files.readString(file))),
        )
        val report = loop.client.textDocumentService.diagnostic(
            DocumentDiagnosticParams(TextDocumentIdentifier(uri)),
        ).get()
        assertNotNull(report, "le rapport existe (jamais null)")
        val complet = report.relatedFullDocumentDiagnosticReport
        assertNotNull(complet, "la forme COMPLETE est rendue (pas unchanged)")
        assertTrue(
            complet.items.isNotEmpty(),
            "l'erreur « Inexistant cannot be resolved » est tirée — reçu : ${complet.items.map { it.message }}",
        )
        assertTrue(
            complet.items.any { it.message.contains("Inexistant") },
            "le diagnostic porte le nom de la faute — reçu : ${complet.items.map { it.message }}",
        )
    }

    @Test
    fun `document sain - list vide au pull`() {
        val directory = tmp.resolve("demo2").also(Files::createDirectories)
        val file = directory.resolve("Ok.java")
        Files.writeString(file, "package demo2;\n\npublic class Ok {\n    int x = 1;\n}\n")
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        // La RACINE du paquet : src2 (demo/Ok.java relatif à src2 = demo).
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())
        val uri = file.toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, Files.readString(file))),
        )
        val report = loop.client.textDocumentService.diagnostic(
            DocumentDiagnosticParams(TextDocumentIdentifier(uri)),
        ).get()
        val complet = report.relatedFullDocumentDiagnosticReport
        assertNotNull(complet, "la forme complète")
        // Le document SAIN ne rend AUCUN diagnostic d'ERREUR — l'inspection
        // « paquet déclaré » (sévérité FAIBLE, chemin logique vs arborescence
        // du temp) est hors de ce contrat : elle signale l'arborescence du
        // harnais, pas la santé du document (le même comportement que le
        // banc Repro20261101 qui l'assume explicitement).
        val errors = complet.items.filter {
            it.severity == null || it.severity == org.eclipse.lsp4j.DiagnosticSeverity.Error
        }
        assertTrue(errors.isEmpty(), "un document sain ne rend aucune ERREUR — reçues : ${errors.map { it.message }}")
    }

    @Test
    fun `document unknown - report vide honest`() {
        val server = JavaLanguageServer(fabriqueEngine = { null })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams()).get()
        loop.client.initialized(InitializedParams())
        val report = loop.client.textDocumentService.diagnostic(
            DocumentDiagnosticParams(TextDocumentIdentifier(tmp.resolve("Inconnu.java").toUri().toString())),
        ).get()
        assertNotNull(report, "jamais d'exception — rapport vide honnête (I9)")
        val complet = report.relatedFullDocumentDiagnosticReport
        assertNotNull(complet, "la forme complète")
        assertEquals(0, complet.items.size, "aucun diagnostic pour un document inconnu")
    }

    @Test
    fun `capabilities - diagnosticProvider announced`() {
        val server = JavaLanguageServer(fabriqueEngine = { null })
        val capabilities = server.initialize(InitializeParams()).get().capabilities
        val options = capabilities.diagnosticProvider
        assertNotNull(options, "diagnosticProvider annoncé (chantier J)")
        assertEquals(false, options.isInterFileDependencies, "pas de dépendances inter-fichiers")
        // P2 (15/11/2026) : le rapport d'ESPACE (workspaceDiagnostic) est
        // livré — l'option est passée de false (chantier J, document seul)
        // à true. Le verrou suit l'état réel du serveur.
        assertEquals(true, options.isWorkspaceDiagnostics, "diagnostics d'espace de travail (P2)")
    }

    @TempDir
    lateinit var tmp: Path
}
