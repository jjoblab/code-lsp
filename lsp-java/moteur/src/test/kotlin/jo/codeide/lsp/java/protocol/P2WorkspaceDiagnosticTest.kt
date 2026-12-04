package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceDiagnosticParams
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P2 (15/11/2026) — `workspace/diagnostic` : le rapport d'ESPACE (LSP
 * 3.17, suite du chantier J). Le serveur ne pose pas d'identifiant de
 * rapport : chaque tir est COMPLET — chaque document OUVERT rend sa
 * forme PLEINE (WorkspaceFullDocumentDiagnosticReport : la même diagnose
 * moteur que documentDiagnostic, avec uri et version), les documents
 * fermés n'apparaissent pas, les XML sont sautés (ADR 0032).
 *
 * Contrats verrouillés :
 *  - chaque document ouvert rend UN rapport plein (uri + version) ;
 *  - le diagnostic d'erreur du document en faute y figure ;
 *  - aucun document fermé n'apparaît ;
 *  - la capability diagnosticProvider annonce workspaceDiagnostics=true
 *    (P2) et executeCommandProvider annonce la commande du chantier H.
 */
class P2WorkspaceDiagnosticTest {

    @Test
    fun `space - un report plein per document opened`() {
        val directory = tmp.resolve("demo").also(Files::createDirectories)
        val fileBon = directory.resolve("Bon.java")
        Files.writeString(fileBon, "package demo;\n\npublic class Bon {\n    int x = 1;\n}\n")
        val fileFalse = directory.resolve("Faux.java")
        Files.writeString(fileFalse, "package demo;\n\npublic class Faux {\n    Inexistant champ;\n}\n")
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())

        // DEUX documents ouverts (le bon + le faux).
        for (file in listOf(fileBon, fileFalse)) {
            loop.client.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(file.toUri().toString(), "java", 1, Files.readString(file)),
                ),
            )
        }
        // Un TROISIÈME sur disque mais JAMAIS ouvert : il ne doit PAS
        // apparaître dans le rapport d'espace.
        Files.writeString(directory.resolve("Ferme.java"), "package demo;\n\npublic class Ferme {\n}\n")

        val report = loop.client.workspaceService.diagnostic(WorkspaceDiagnosticParams()).get()
        assertNotNull(report, "le rapport existe (jamais null)")
        // items est une liste de WRAPPERS (Full | Unchanged) — on extrait
        // la forme pleine de chaque (le serveur ne rend jamais unchanged).
        val items = report.items.mapNotNull { it.left }
        assertEquals(2, items.size, "DEUX rapports (les documents OUVERTS) — reçus : ${items.map { it.uri }}")

        // Les URI des documents ouverts, chacun avec sa version.
        val uris = items.map { it.uri }.toSet()
        assertTrue(fileBon.toUri().toString() in uris, "Bon.java ouvert → rapport")
        assertTrue(fileFalse.toUri().toString() in uris, "Faux.java ouvert → rapport")
        assertTrue(
            directory.resolve("Ferme.java").toUri().toString() !in uris,
            "Ferme.java jamais ouvert → ABSENT du rapport",
        )
        items.forEach { assertEquals(1, it.version, "la version du document ouvert voyage") }

        // Le document en faute porte son ERREUR dans le rapport d'espace.
        val reportFalse = items.first { it.uri == fileFalse.toUri().toString() }
        val plein = reportFalse as? org.eclipse.lsp4j.WorkspaceFullDocumentDiagnosticReport
        assertNotNull(plein, "la forme PLEINE (pas unchanged)")
        assertTrue(
            plein.items.any { it.message.contains("Inexistant") },
            "l'erreur du Faux.java figure dans le rapport d'espace — reçus : ${plein.items.map { it.message }}",
        )
        // Le document sain ne rend aucune ERREUR (l'inspection paquet FAIBLE
        // du harnais assumée, miroir ChantierJ).
        val reportBon = items.first { it.uri == fileBon.toUri().toString() } as org.eclipse.lsp4j.WorkspaceFullDocumentDiagnosticReport
        assertTrue(
            reportBon.items.none { it.severity == org.eclipse.lsp4j.DiagnosticSeverity.Error },
            "Bon.java sain : aucune erreur — reçues : ${reportBon.items.map { it.message }}",
        )
    }

    @Test
    fun `space vide - report honest without documents`() {
        val server = JavaLanguageServer(fabriqueEngine = { null })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams()).get()
        loop.client.initialized(InitializedParams())
        val report = loop.client.workspaceService.diagnostic(WorkspaceDiagnosticParams()).get()
        assertNotNull(report, "jamais d'exception — rapport vide honnête (I9)")
        assertTrue(report.items.isEmpty(), "aucun document ouvert ⇒ liste vide")
    }

    @Test
    fun `capabilities - workspaceDiagnostics and commande H annoncées`() {
        val server = JavaLanguageServer(fabriqueEngine = { null })
        val capabilities = server.initialize(InitializeParams()).get().capabilities
        val options = capabilities.diagnosticProvider
        assertNotNull(options, "diagnosticProvider annoncé (chantier J)")
        assertTrue(options.isWorkspaceDiagnostics, "workspaceDiagnostics=true (P2)")
        val commandes = capabilities.executeCommandProvider
        assertNotNull(commandes, "executeCommandProvider annoncé (chantier H)")
        assertTrue(
            "codeide.decompiledSource" in (commandes.commands ?: emptyList()),
            "la commande de la source décompilée est annoncée",
        )
    }

    @TempDir
    lateinit var tmp: Path
}
