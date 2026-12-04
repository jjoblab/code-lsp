package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.services.LanguageServer
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * REPRODUCTION des retours appareil du 30/10/2026 (CodeIDE 0.204.2,
 * moteur v1.1.2, logs codeide-logs-2026-10-30-025629.zip) : la chaîne
 * complète est FRANCHIE mais deux familles de fonctionnalités ne se
 * montrent pas à l'utilisateur —
 *
 *  1. **Complétion d'import** : « j'ai tapé "import ", il n'y a pas de
 *     suggestions de package ; j'ai même essayé "import com.", j'aurais
 *     dû avoir "exemple" » ;
 *  2. **Diagnostics analytiques** : « le fichier des imports non
 *     utilisés, variables non utilisées et autres, il ne les affiche
 *     pas » ;
 *  3. **superDefinition** : le journal appareil porte
 *     `Unsupported request method: textDocument/superDefinition` — le
 *     client cel-lsp appelle la méthode par son nom COMPLET
 *     (`textDocument/superDefinition`, cf. CodeIdeLanguageServer), pas
 *     par le nom nu enregistré par le serveur.
 *
 * Le montage reproduit le CHEMIN DE PRODUCTION : serveur réel sur un
 * dossier temporaire (racine source `com/exemple/monip` — le paquet du
 * projet de l'utilisateur), client LSP4J réel via [BoucleLocale]. Le
 * client de superDefinition utilise une interface MIRROR DE CEL-LSP
 * ([ClientCelLsp] — @JsonRequest explicite « textDocument/… ») : c'est
 * le seul moyen d'éprouver le NOM SUR LE FIL, pas le nom du harnais.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Repro20261030AppareilTest {

    /** La racine des fixtures (MANUELLE — motif Fiche026/066/054). */
    private lateinit var directory: Path

    /** La boucle locale de la suite. */
    private var loop: LoopLocale? = null

    /** La boucle mirror cel-lsp (noms de méthodes COMPLETS sur le fil). */
    private var remoteCel: ClientCelLsp? = null

    // ---------------------------------------------------------------- //
    // Sources — le paquet du projet utilisateur est com.exemple.monip
    // ---------------------------------------------------------------- //

    /** Fichier valide PORTANT des signaux « unused » (import, champ, locale). */
    private val sourceUnused = """
        package com.exemple.monip;

        import java.util.ArrayList;

        public class Main {
            private int jamaisUtilise = 3;

            public int travail() {
                int x = 42;
                return 0;
            }
        }
    """.trimIndent() + "\n"

    /** Fichier valide pour la complétion/surbrillance/inlay (une vraie méthode utilisée). */
    private val sourceWork = """
        package com.exemple.monip;

        import java.util.List;

        public class Travail {
            private int total = 0;

            public int cumule(List<Integer> valeurs) {
                for (int v : valeurs) {
                    total += v;
                }
                return total;
            }
        }
    """.trimIndent() + "\n"

    /** « import » sans préfixe au TOP (position valide — ce que l'utilisateur a tapé). */
    private val sourceImportVide = """
        package com.exemple.monip;

        import ${' '}

        public class Main {
        }
    """.trimIndent() + "\n"

    /** « import com. » au TOP (position valide). */
    private val sourceImportCom = """
        package com.exemple.monip;

        import com.

        public class Main {
        }
    """.trimIndent() + "\n"

    /** « import com. » DANS le corps de la classe (le contexte CASSÉ des logs appareil). */
    private val sourceImportInBody = """
        package com.exemple.monip;

        public class Main {
            void essai() {
                import com.
            }
        }
    """.trimIndent() + "\n"

    // ---------------------------------------------------------------- //
    // Montage
    // ---------------------------------------------------------------- //

    @BeforeAll
    fun beforeAll() {
        directory = Files.createTempDirectory("repro-20261030")
        val pkg = directory.resolve("com/exemple/monip")
        Files.createDirectories(pkg)
        Files.writeString(pkg.resolve("Main.java"), "package com.exemple.monip;\n\npublic class Main {\n}\n")

        val jdk = jo.codeide.lsp.java.navigation.JdkOfTest.home()
        org.junit.jupiter.api.Assumptions.assumeTrue(
            jdk != null,
            "JDK de test indisponible (lib/modules) — repro ignorée (gate visible)",
        )

        val server = JavaLanguageServer(
            fabriqueEngine = { root ->
                root?.let {
                    jo.codeide.lsp.java.JavaEngine(
                        roots = listOf(it),
                        jars = emptyList(),
                        jdkHome = jdk,
                    )
                }
            },
        )
        loop = LoopLocale(server).also { b ->
            b.start()
            b.client.initialize(InitializeParams().apply { rootUri = directory.toUri().toString() }).get()
            b.client.initialized(InitializedParams())
        }

        // La boucle MIRROR CEL-LSP : un SECOND serveur (le protocole
        // n'autorise qu'un initialize par session), un client dont
        // l'interface porte les noms COMPLETS (@JsonRequest explicites)
        // — le chemin exact de CodeIdeLanguageServer côté production.
        val serverCel = JavaLanguageServer(
            fabriqueEngine = { root ->
                root?.let {
                    jo.codeide.lsp.java.JavaEngine(
                        roots = listOf(it),
                        jars = emptyList(),
                        jdkHome = jdk,
                    )
                }
            },
        )
        val serverToClient = java.io.PipedOutputStream()
        val clientToServer = java.io.PipedOutputStream()
        val entryClient = java.io.PipedInputStream(serverToClient)
        val entryServer = java.io.PipedInputStream(clientToServer)
        val launcherServer = org.eclipse.lsp4j.jsonrpc.Launcher.Builder<org.eclipse.lsp4j.services.LanguageClient>()
            .setLocalService(serverCel)
            .setRemoteInterface(org.eclipse.lsp4j.services.LanguageClient::class.java)
            .setInput(entryServer)
            .setOutput(serverToClient)
            .create()
        serverCel.connect(launcherServer.remoteProxy)
        launcherServer.startListening()
        val launcherClient = org.eclipse.lsp4j.jsonrpc.Launcher.Builder<ClientCelLsp>()
            .setLocalService(ClientEspion())
            .setRemoteInterface(ClientCelLsp::class.java)
            .setInput(entryClient)
            .setOutput(clientToServer)
            .create()
        launcherClient.startListening()
        remoteCel = launcherClient.remoteProxy
        remoteCel!!.initialize(InitializeParams().apply { rootUri = directory.toUri().toString() }).get()
        remoteCel!!.initialized(InitializedParams())
    }

    /** Ouvre un document de test et rend son identifiant. */
    private fun open(name: String, text: String, version: Int = 0): TextDocumentIdentifier {
        val b = loop ?: fail("boucle absente")
        val uri = directory.resolve("com/exemple/monip/$name").toUri().toString()
        b.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", version, text)),
        )
        return TextDocumentIdentifier(uri)
    }

    /** La position (ligne, colonne) d'un texte cherché dans une source. */
    private fun positionOf(source: String, find: String, occurrence: Int = 0): Position {
        var index = -1
        repeat(occurrence + 1) { index = source.indexOf(find, index + 1) }
        val line = source.substring(0, index).count { it == '\n' }
        val startLine = source.lastIndexOf('\n', index - 1) + 1
        return Position(line, index - startLine)
    }

    /** La position (ligne, colonne) d'un texte cherché dans une source, décalée d'un suffixe. */
    private fun positionAfter(source: String, find: String): Position {
        val base = positionOf(source, find)
        return Position(base.line, base.character + find.length)
    }

    /** Une complétion au caret après un texte cherché. */
    private fun completion(source: String, after: String): List<org.eclipse.lsp4j.CompletionItem> {
        val document = open("Completion.java", source)
        val params = CompletionParams()
        params.textDocument = document
        params.position = positionAfter(source, after)
        val response = loop!!.client.textDocumentService.completion(params).get()
        return if (response.isLeft) response.left else response.right.items
    }

    /** L'attente bornée d'une valeur (polling 50 ms). */
    private fun <T> attendre(delayMs: Long = 5_000, provider: () -> T?): T? {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs)
        var last: T? = null
        while (System.nanoTime() < end) {
            last = provider()
            if (last != null) return last
            Thread.sleep(50)
        }
        return last
    }

    // ---------------------------------------------------------------- //
    // 1. Complétion d'import — « import » / « import com. » au TOP
    // ---------------------------------------------------------------- //

    @Test
    fun completion_import_vide_offer_all_pkgs_of_first_level() {
        val items = completion(sourceImportVide, "import ")
        val labels = items.map { it.label }
        println("[REPRO] import (vide) → ${labels.size} items : ${labels.take(20)}")
        assertTrue(labels.isNotEmpty(), "la complétion d'import vide rend des items — reçu : $labels")
        assertTrue("com" in labels, "« com » (paquet projet) est proposé — reçu : ${labels.take(12)}")
        assertTrue("java" in labels, "« java » (surface publique jrt) est proposé — reçu : ${labels.take(12)}")
    }

    @Test
    fun completion_import_com_offer_exemple() {
        val items = completion(sourceImportCom, "import com.")
        val labels = items.map { it.label }
        println("[REPRO] import com. → ${labels.size} items : ${labels.take(20)}")
        assertTrue("exemple" in labels, "« exemple » (paquet du projet) est proposé — reçu : ${labels.take(20)}")
    }

    @Test
    fun completion_import_com_exemple_offer_monip() {
        val source = sourceImportCom.replace("import com.", "import com.exemple.")
        val items = completion(source, "import com.exemple.")
        val labels = items.map { it.label }
        println("[REPRO] import com.exemple. → ${labels.size} items : $labels.take(20)}")
        assertTrue("monip" in labels, "« monip » est proposé — reçu : ${labels.take(20)}")
    }

    @Test
    fun completion_import_com_in_the_body_of_class_ne_ment_pas() {
        // Le contexte des LOGS APPAREIL : l'utilisateur a tapé son import
        // DANS le corps de la classe (erreur de syntaxe). La réponse doit
        // rester HONNÊTE (pas de crash, pas de mots-clés parasites
        // massifs) — on consigne ce que le moteur rend dans ce cas.
        val items = completion(sourceImportInBody, "import com.")
        val labels = items.map { it.label }
        println("[REPRO] import com. DANS le corps → ${labels.size} items : ${labels.take(20)}")
        // Aucun contrat strict ici : la position est invalide, la réponse
        // peut être vide — le test CONSIGNE le comportement pour décider.
    }

    // ---------------------------------------------------------------- //
    // 2. Diagnostics analytiques — unused import / locale / champ
    // ---------------------------------------------------------------- //

    @Test
    fun diagnostics_import_inutilise_published() {
        val uri = directory.resolve("com/exemple/monip/Main.java").toUri().toString()
        open("Main.java", sourceUnused)
        val publication = attendre {
            loop!!.espion.publications.lastOrNull { it.uri == uri && it.diagnostics.isNotEmpty() }
        } ?: fail("aucune publication de diagnostics pour Main.java")
        val messages = publication.diagnostics.map { "${it.severity}:${it.message}" }
        println("[REPRO] diagnostics full → $messages")
        assertTrue(
            messages.any { it.contains("The import java.util.ArrayList is never used") },
            "l'import inutilisé est publié — reçu : $messages",
        )
    }

    @Test
    fun diagnostics_variable_locale_inutilisee_published() {
        val uri = directory.resolve("com/exemple/monip/Main.java").toUri().toString()
        open("Main.java", sourceUnused)
        val publication = attendre {
            loop!!.espion.publications.lastOrNull { it.uri == uri && it.diagnostics.isNotEmpty() }
        } ?: fail("aucune publication de diagnostics pour Main.java")
        val messages = publication.diagnostics.map { it.message }
        println("[REPRO] diagnostics full → $messages")
        assertTrue(
            messages.any { it.contains("The value of the local variable x is not used") },
            "la locale inutilisée est publiée — reçu : $messages",
        )
    }

    @Test
    fun diagnostics_field_private_inutilise_published() {
        val uri = directory.resolve("com/exemple/monip/Main.java").toUri().toString()
        open("Main.java", sourceUnused)
        val publication = attendre {
            loop!!.espion.publications.lastOrNull { it.uri == uri && it.diagnostics.isNotEmpty() }
        } ?: fail("aucune publication de diagnostics pour Main.java")
        val messages = publication.diagnostics.map { it.message }
        println("[REPRO] diagnostics full → $messages")
        assertTrue(
            messages.any { it.contains("jamaisUtilise") && it.contains("not used") },
            "le champ privé inutilisé est publié — reçu : $messages",
        )
    }

    @Test
    fun diagnostics_frappe_in_un_body_l_import_inutilise_survit() {
        val uri = directory.resolve("com/exemple/monip/Main.java").toUri().toString()
        open("Main.java", sourceUnused, version = 0)
        attendre {
            loop!!.espion.publications.lastOrNull { it.uri == uri && it.diagnostics.isNotEmpty() }
        } ?: fail("aucune publication initiale")

        // didChange : une frappe CONFINÉE dans le corps de travail() —
        // le cas de production (l'utilisateur tape dans une méthode).
        val frappee = sourceUnused.replace("return 0;", "return 0; ")
        val identifiant = VersionedTextDocumentIdentifier(uri, 1)
        loop!!.client.textDocumentService.didChange(
            DidChangeTextDocumentParams(identifiant, listOf(TextDocumentContentChangeEvent(frappee))),
        )

        val after = attendre {
            val last = loop!!.espion.publications.lastOrNull { it.uri == uri }
            last?.takeIf { (it.version ?: 0) >= 1 }
        } ?: fail("aucune publication après la frappe dans le corps")
        val messages = after.diagnostics.map { it.message }
        println("[REPRO] diagnostics après frappe dans le corps → $messages")
        assertTrue(
            messages.any { it.contains("The import java.util.ArrayList is never used") },
            "l'import inutilisé SURVIT à la frappe dans un corps — reçu : $messages",
        )
    }

    // ---------------------------------------------------------------- //
    // 3. superDefinition — le nom COMPLET sur le fil (mirror cel-lsp)
    // ---------------------------------------------------------------- //

    /**
     * L'interface MIRROR du client de production (cel-lsp
     * CodeIdeLanguageServer) : les extensions maison voyagent par leur
     * nom COMPLET `textDocument/superDefinition` — pas le nom nu du
     * harnais du dépôt. C'est le chemin exact qui a produit
     * `Unsupported request method` dans les logs appareil.
     */
    public interface ClientCelLsp : LanguageServer {

        @JsonRequest("textDocument/superDefinition")
        public fun superDefinition(params: TextDocumentPositionParams): CompletableFuture<List<TargetSuperRpc>>
    }

    @Test
    fun superDefinition_per_son_name_complet_is_servi() {
        val remote = remoteCel ?: fail("client mirror cel-lsp absent")
        val uri = directory.resolve("com/exemple/monip/Travail.java").toUri().toString()
        remote.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, sourceWork)),
        )
        val params = TextDocumentPositionParams(TextDocumentIdentifier(uri), positionOf(sourceWork, "cumule"))
        try {
            val targets = remote.superDefinition(params).get(5, TimeUnit.SECONDS)
            println("[REPRO] textDocument/superDefinition → ${targets.size} cible(s)")
            // Le contrat honnête : pas d'exception — la méthode EST servie.
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is ResponseErrorException) {
                fail(
                    "textDocument/superDefinition est RECONNU par le serveur — " +
                        "reçu : ${cause.responseError.message}",
                )
            }
            throw e
        }
    }

    // ---------------------------------------------------------------- //
    // 4. Surbrillance et inlay — les « no results » des logs appareil
    // ---------------------------------------------------------------- //

    @Test
    fun documentHighlight_on_un_identifiant_rend_ses_occurrences() {
        val uri = directory.resolve("com/exemple/monip/Travail.java").toUri().toString()
        open("Travail.java", sourceWork)
        val params = DocumentHighlightParams()
        params.textDocument = TextDocumentIdentifier(uri)
        params.position = positionOf(sourceWork, "total")
        val highlights = loop!!.client.textDocumentService.documentHighlight(params).get()
        println("[REPRO] documentHighlight(total) → ${highlights?.size ?: 0} occurrence(s)")
        assertTrue(
            !highlights.isNullOrEmpty(),
            "les occurrences de « total » sont rendues (2 dans la source)",
        )
    }

    @Test
    fun inlayHint_on_un_code_sain_rend_ses_indices() {
        val uri = directory.resolve("com/exemple/monip/Travail.java").toUri().toString()
        open("Travail.java", sourceWork)
        val params = InlayHintParams()
        params.textDocument = TextDocumentIdentifier(uri)
        params.range = org.eclipse.lsp4j.Range(Position(0, 0), Position(20, 0))
        val indices = loop!!.client.textDocumentService.inlayHint(params).get()
        println("[REPRO] inlayHint → ${indices?.size ?: 0} indice(s)")
        // Consigne : les indices (lambda/paramètres) dépendent du code —
        // on exige au minimum une liste NON NULLE (jamais d'exception).
        org.junit.jupiter.api.Assertions.assertNotNull(indices)
    }
}
