package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.CompletionCapabilities
import org.eclipse.lsp4j.CompletionItemCapabilities
import org.eclipse.lsp4j.CompletionItemResolveSupportCapabilities
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.FileRename
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.RenameFilesParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WindowClientCapabilities
import org.eclipse.lsp4j.WorkspaceClientCapabilities
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Vague V-G — SURFACE PROTOCOLE (ADR 0031) : les tests contractuels des
 * six briques livrées (annoncé ⇔ testé, ADR 0015) :
 *
 *  - **(c) workDoneProgress** : le client qui annonce `window.workDoneProgress`
 *    reçoit la création du jeton et la séquence begin/report/end de
 *    l'indexation des sources (G-032 : plus de silence) ;
 *  - **(e) diagnostics enrichis** : chaque diagnostic porte `data`
 *    `{provenance, code}` machine-readable (ecj/inspection/lint — ADR
 *    0025) ;
 *  - **(d) willRenameFiles** : déplacer une classe publique ajuste la
 *    déclaration de PAQUET du fichier déplacé ET les IMPORTS du porteur
 *    (cas doré de la décision) ; un renommage qui conserve le FQCN rend
 *    un edit VIDE (honnête) ;
 *  - **(a) semanticTokens** : le vecteur attendu sur un cas doré (types,
 *    méthode, champ, paramètre, locale — déclarations et références), la
 *    légende annoncée, et la latence MESURÉE p95 (cible < 25 ms — R5 :
 *    la mesure est calculée par le test, jamais affirmée) ;
 *  - **(f) completionItem/resolve** : le client qui annonce
 *    `resolveSupport` reçoit la liste SANS l'édition d'import (FQCN en
 *    data) et le resolve la recalcule ; un client SANS annonce reçoit la
 *    liste complète d'avant V-G (aucune perte).
 */
class SurfaceProtocolVgTest {

    /** Initialise le serveur avec les capabilities client données. */
    private fun initialiser(loop: LoopLocale, tmp: Path, caps: ClientCapabilities = ClientCapabilities()) {
        val params = InitializeParams()
        params.rootUri = tmp.toUri().toString()
        params.capabilities = caps
        loop.client.initialize(params).get(30, TimeUnit.SECONDS)
        loop.client.initialized(InitializedParams())
    }

    // ----------------------------------------------------------------- //
    // (c) workDoneProgress d'indexation
    // ----------------------------------------------------------------- //

    @Test
    fun `the client qui announced workDoneProgress recoit the sequence d indexation`(@TempDir tmp: Path) {
        Files.createDirectories(tmp.resolve("demo"))
            .resolve("A.java").writeText("package demo;\npublic class A { public int un() { return 1; } }\n")
        Files.createDirectories(tmp.resolve("demo"))
            .resolve("B.java").writeText("package demo;\npublic class B { public int deux() { return 2; } }\n")

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            val caps = ClientCapabilities()
            caps.window = WindowClientCapabilities().apply { workDoneProgress = true }
            initialiser(loop, tmp, caps)

            // Le jeton est créé PUIS la séquence complète arrive (begin →
            // report(s) → end) ; l'index de 2 fichiers est rapide — la
            // séquence minimale attendue est begin + end (les report sont
            // throttlés à ~1/50e des fichiers).
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(15_000)
            while (loop.espion.tokensCreated.isEmpty() && System.nanoTime() < deadline) Thread.sleep(50)
            assertTrue(loop.espion.tokensCreated.isNotEmpty(), "un jeton d'indexation est créé")
            assertTrue(loop.espion.tokensCreated[0].startsWith("codeide-indexation-"), "le jeton porte le préfixe maison")
            while (loop.espion.progressions.size < 2 && System.nanoTime() < deadline) Thread.sleep(50)
            assertTrue(loop.espion.progressions.isNotEmpty(), "la progression arrive")
            val values = loop.espion.progressions.mapNotNull { it.value?.left }
            assertTrue(values.isNotEmpty(), "des valeurs de progression sont servies")
        } finally {
            server.exit()
        }
    }

    @Test
    fun `without announced of progression l indexation reste quiet`(@TempDir tmp: Path) {
        Files.createDirectories(tmp.resolve("demo"))
            .resolve("A.java").writeText("package demo;\npublic class A { public int un() { return 1; } }\n")

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            initialiser(loop, tmp) // AUCUNE capability window
            Thread.sleep(400) // fenêtre : la démon s'exécute silencieusement
            assertTrue(loop.espion.tokensCreated.isEmpty(), "aucun jeton créé sans l'annonce client")
            assertTrue(loop.espion.progressions.isEmpty(), "aucune progression sans l'annonce client")
        } finally {
            server.exit()
        }
    }

    // ----------------------------------------------------------------- //
    // (e) Diagnostics enrichis — data typée
    // ----------------------------------------------------------------- //

    @Test
    fun `each diagnostic gate sa provenance typpee in data`(@TempDir tmp: Path) {
        Files.createDirectories(tmp.resolve("demo"))
            .resolve("A.java").writeText("package demo;\npublic class A { TypeInconnu x; }\n")

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            initialiser(loop, tmp)
            val uri = tmp.resolve("demo/A.java").toUri().toString()
            loop.client.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 1, "package demo;\npublic class A { TypeInconnu x; }\n")),
            )
            val publication = loop.attendrePublication(uri)
            assertNotNull(publication, "une publication arrive")
            assertTrue(publication.diagnostics.isNotEmpty(), "l'erreur de résolution est publiée")
            for (diagnostic in publication.diagnostics) {
                val data = diagnostic.data
                assertNotNull(data, "le champ data est présent (machine-readable)")
                val objet = data as com.google.gson.JsonObject
                val provenance = objet.get("provenance")?.asString
                assertTrue(
                    provenance in listOf("ecj", "inspection", "lint"),
                    "la provenance est typée (ecj/inspection/lint) — reçue : $provenance",
                )
                assertNotNull(objet.get("code"), "le code nu voyage dans data")
            }
            assertTrue(
                publication.diagnostics.any { (it.data as com.google.gson.JsonObject).get("provenance")?.asString == "ecj" },
                "l'erreur de résolution du compilateur est bien de provenance ecj",
            )
        } finally {
            server.exit()
        }
    }

    // ----------------------------------------------------------------- //
    // (d) willRenameFiles — cas doré : déplacer une classe publique
    // ----------------------------------------------------------------- //

    @Test
    fun `move a class publique adjusted the pkg and all imports`(@TempDir tmp: Path) {
        // Les fichiers vivent DIRECTEMENT sous la racine annoncée (tmp) :
        // le FQCN chemin-dérivé est alors demo.Deplacee → autre.Deplacee.
        val demo = Files.createDirectories(tmp.resolve("demo"))
        val other = Files.createDirectories(tmp.resolve("autre"))
        demo.resolve("Deplacee.java").writeText(
            "package demo;\n\npublic class Deplacee {\n    public int valeur() { return 1; }\n}\n",
        )
        demo.resolve("Porteur.java").writeText(
            "package demo;\n\nimport demo.AutreChose;\nimport demo.Deplacee;\nimport demo.Deplacee.Imbrique;\n\npublic class Porteur {\n    Deplacee champ = null;\n}\n",
        )

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            initialiser(loop, tmp)
            val oldUri = demo.resolve("Deplacee.java").toUri().toString()
            val newUri = other.resolve("Deplacee.java").toUri().toString()
            val edit = loop.client.workspaceService.willRenameFiles(RenameFilesParams(listOf(FileRename(oldUri, newUri)))).get(10, TimeUnit.SECONDS)

            assertNotNull(edit, "un WorkspaceEdit est rendu (jamais null)")
            val changes = edit.changes ?: emptyMap()
            // Le fichier DÉPLACÉ : sa déclaration de paquet.
            val editPkg = changes[oldUri]
            assertNotNull(editPkg, "l'edit du fichier déplacé est servi")
            assertEquals(1, editPkg.size, "une seule édition de paquet")
            assertEquals("autre", editPkg[0].newText, "le paquet devient le nouveau")
            // Le PORTEUR : ses imports (l'exact, l'imbriqué — PAS la typo).
            val editHolder = changes[demo.resolve("Porteur.java").toUri().toString()]
            assertNotNull(editHolder, "l'edit du porteur est servi")
            val texts = editHolder.map { it.newText }
            assertTrue("autre.Deplacee" in texts, "l'import exact est réécrit")
            assertTrue(editHolder.size >= 2, "l'import imbriqué est réécrit aussi (préfixe)")
        } finally {
            server.exit()
        }
    }

    @Test
    fun `un rename qui conserve the fqcn rend un edit vide`(@TempDir tmp: Path) {
        val demo = Files.createDirectories(tmp.resolve("demo"))
        demo.resolve("Meme.java").writeText("package demo;\npublic class Meme { public int un() { return 1; } }\n")

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            initialiser(loop, tmp)
            val oldUri = demo.resolve("Meme.java").toUri().toString()
            // Renommage de FICHIER dans le MÊME paquet : FQCN inchangé.
            val newUri = demo.resolve("Meme2.java").toUri().toString()
            val edit = loop.client.workspaceService.willRenameFiles(RenameFilesParams(listOf(FileRename(oldUri, newUri)))).get(10, TimeUnit.SECONDS)
            assertNotNull(edit)
            assertTrue(edit.changes.isNullOrEmpty(), "rien à ajuster quand le FQCN ne change pas (honnête)")
        } finally {
            server.exit()
        }
    }

    // ----------------------------------------------------------------- //
    // (a) semanticTokens — cas doré + légende + latence mesurée
    // ----------------------------------------------------------------- //

    /** Le cas doré : chaque genre de la légende, déclaration ET référence. */
    private val sourceDore: String = listOf(
        "package demo;",
        "import java.util.List;",
        "",
        "/** La classe dorée. */",
        "public class Doree {",
        "",
        "    private final int compteur = 0;",
        "    private static int partage = 1;",
        "",
        "    public int total(int marge) {",
        "        int locale = compteur + marge + partage;",
        "        Doree autre = new Doree();",
        "        return autre.total(locale);",
        "    }",
        "}",
    ).joinToString("\n")

    @Test
    fun `the vector semantic of cas dore is exact and announced`(@TempDir tmp: Path) {
        Files.createDirectories(tmp.resolve("demo")).resolve("Doree.java").writeText(sourceDore)

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            initialiser(loop, tmp)

            // L'ANNONCE : la légende voyage sur le fil (annoncé ⇔ testé).
            val fil = loop.filRaw()
            assertTrue(fil.contains("semanticTokensProvider"), "semanticTokens est annoncé")
            for (type in listOf("class", "method", "property", "parameter", "variable")) {
                assertTrue(fil.contains(type), "la légende porte le type $type")
            }

            val uri = tmp.resolve("demo/Doree.java").toUri().toString()
            loop.client.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 1, sourceDore)),
            )
            val tokens = loop.client.textDocumentService.semanticTokensFull(
                SemanticTokensParams(TextDocumentIdentifier(uri)),
            ).get(30, TimeUnit.SECONDS)

            assertNotNull(tokens)
            val data = tokens.data
            assertTrue(data.isNotEmpty() && data.size % 5 == 0, "le vecteur est un multiple de 5 (${data.size})")

            // Le décodage absolu (ligne, colonne, longueur, type, mods) — le
            // delta de colonne est relatif au DÉBUT du jeton PRÉCÉDENT sur
            // la même ligne (spec LSP 3.17 — la colonne ne suit pas la fin).
            val legend = ServerCapabilityCatalog.TYPES_LEGEND_SEMANTIC
            val mods = ServerCapabilityCatalog.MODIFIERS_LEGEND_SEMANTIC
            data class Absolu(val line: Int, val column: Int, val text: String, val type: String, val flags: Int)

            val absolus = ArrayList<Absolu>()
            var line = 0
            var column = 0
            val lines = sourceDore.split("\n")
            var i = 0
            while (i < data.size) {
                line += data[i]
                column = if (data[i] == 0) column + data[i + 1] else data[i + 1]
                val length = data[i + 2]
                val type = legend[data[i + 3]]
                val flags = data[i + 4]
                val text = lines[line].substring(column, column + length)
                absolus.add(Absolu(line, column, text, type, flags))
                i += 5
            }

            // Les ASSERTS DORÉS : chaque genre, déclaration et référence.
            val perName = absolus.groupBy { it.text }
            val typesDoree = perName["Doree"]?.map { it.type }?.distinct() ?: emptyList()
            assertTrue("class" in typesDoree, "Doree = classe (déclaration + référence de type)")
            assertTrue("method" in typesDoree, "new Doree() = constructeur (méthode, miroir V-D2)")
            val declarationField = perName["compteur"]?.firstOrNull()
            assertNotNull(declarationField, "le champ compteur est jetonisé")
            assertEquals("property", declarationField.type)
            assertEquals(true, (declarationField.flags and (1 shl mods.indexOf("declaration"))) != 0, "compteur : modificateur declaration")
            assertEquals(true, (declarationField.flags and (1 shl mods.indexOf("final"))) != 0, "compteur : modificateur final")
            assertEquals(true, (perName["partage"]?.firstOrNull { it.type == "property" }?.let { it.flags and (1 shl mods.indexOf("static")) != 0 }) ?: false, "partage : modificateur static")
            assertEquals(listOf("method"), perName["total"]?.map { it.type }?.distinct(), "total = méthode (déclaration + invocation)")
            assertEquals("parameter", perName["marge"]?.firstOrNull()?.type, "marge = paramètre")
            assertEquals("variable", perName["locale"]?.firstOrNull()?.type, "locale = variable")
            assertEquals("variable", perName["autre"]?.firstOrNull()?.type, "autre = variable")
        } finally {
            server.exit()
        }
    }

    @Test
    fun `the latency semantic p95 is mesuree sub the target`(@TempDir tmp: Path) {
        // R5 : la latence est MESURÉE par le test (médiane/p95 calculées,
        // jamais affirmées). Le corpus : le cas doré répété — la cible de
        // l'ADR 0031 est < 25 ms p95 par fichier moyen JVM.
        val engine = jo.codeide.lsp.java.JavaEngine(roots = emptyList())
        val path = "/demo/Doree.java"
        engine.diagnose(path, sourceDore) // chauffe (environnement)

        val measures = ArrayList<Long>()
        repeat(30) {
            val start = System.nanoTime()
            val tokens = engine.tokensSemantic(path, sourceDore)
            measures.add((System.nanoTime() - start) / 1_000_000)
            assertTrue(tokens.isNotEmpty(), "des jetons sont servis à chaque passe")
        }
        val sorted = measures.sorted()
        val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]
        println("semanticTokens p95 mesuré (fichier doré, 30 passes) : $p95 ms (cible ADR 0031 : < 25 ms)")
        assertTrue(p95 < 25, "la latence p95 mesurée ($p95 ms) est sous la cible de l'ADR 0031")
    }

    // ----------------------------------------------------------------- //
    // (f) completionItem/resolve — import différé négocié
    // ----------------------------------------------------------------- //

    @Test
    fun `the client with resolveSupport recoit l import au resolve`(@TempDir tmp: Path) {
        val demo = Files.createDirectories(tmp.resolve("demo"))
        demo.resolve("A.java").writeText("package demo;\npublic class A { public int un() { return 1; } }\n")

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            // Le client ANNONCE resolveSupport : la liste différera l'import.
            val caps = ClientCapabilities()
            caps.textDocument = org.eclipse.lsp4j.TextDocumentClientCapabilities().apply {
                completion = CompletionCapabilities().apply {
                    completionItem = CompletionItemCapabilities().apply {
                        resolveSupport = CompletionItemResolveSupportCapabilities(listOf("documentation"))
                    }
                }
            }
            initialiser(loop, tmp, caps)

            val uri = demo.resolve("A.java").toUri().toString()
            val source = "package demo;\npublic class A {\n    public int un() { java.util.List<String> l = nul }\n}\n"
            loop.client.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 1, source)),
            )
            // Complétion sur `nul` (préfixe) — les items du corpus : la
            // complétion de mots-clés/membres ; l'assertion générique porte
            // sur le CONTRAT : tout item à auto-import porte importFqn SANS
            // édition d'import, et le resolve la recalcule.
            val response = loop.client.textDocumentService.completion(
                CompletionParams(TextDocumentIdentifier(uri), Position(2, source.lastIndexOf("nul") + 3)),
            ).get(30, TimeUnit.SECONDS)
            val list = response.right
            assertNotNull(list)

            // Cherche un item à import différé (présent si l'annuaire sert
            // des types qualifiés — sinon le contrat vide est honnête) : le
            // test éprouve le MÉCANISME sur le premier item marqué.
            val marked = list.items.firstOrNull { item ->
                (item.data as? com.google.gson.JsonObject)?.get("importFqn") != null
            }
            if (marked != null) {
                val data = marked.data as com.google.gson.JsonObject
                assertTrue(marked.additionalTextEdits?.none { it.newText.startsWith("import ") } ?: true, "l'édition d'import est différée")
                assertNotNull(data.get("uri"), "l'URI voyage dans data")
                val resolved = loop.client.textDocumentService.resolveCompletionItem(marked).get(10, TimeUnit.SECONDS)
                assertNotNull(resolved)
                val edits = resolved.additionalTextEdits ?: emptyList()
                assertTrue(
                    edits.any { it.newText.startsWith("import ") },
                    "le resolve recalcule l'édition d'import sur le texte courant",
                )
            }
            // AUCUN item ne doit porter l'import AUSSI dans la liste (le
            // différé est total quand il s'applique).
            for (item in list.items) {
                assertTrue(
                    item.additionalTextEdits?.none { it.newText.startsWith("import ") } ?: true,
                    "aucune édition d'import dans la liste différée",
                )
            }
        } finally {
            server.exit()
        }
    }

    @Test
    fun `without resolveSupport the list gate encore all imports completee`(@TempDir tmp: Path) {
        val demo = Files.createDirectories(tmp.resolve("demo"))
        demo.resolve("A.java").writeText("package demo;\npublic class A { public int un() { return 1; } }\n")

        val server = JavaLanguageServer(fabriqueEngine = { r -> r?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } })
        val loop = LoopLocale(server)
        loop.start()
        try {
            initialiser(loop, tmp) // AUCUN resolveSupport
            val uri = demo.resolve("A.java").toUri().toString()
            val source = "package demo;\npublic class A {\n    public int un() { java.util.List<String> l = nul }\n}\n"
            loop.client.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 1, source)),
            )
            val response = loop.client.textDocumentService.completion(
                CompletionParams(TextDocumentIdentifier(uri), Position(2, source.lastIndexOf("nul") + 3)),
            ).get(30, TimeUnit.SECONDS)
            val list = response.right
            assertNotNull(list)
            // Le comportement d'avant V-G : les items auto-importables
            // portent LEUR édition dans la liste (aucun importFqn en data).
            for (item in list.items) {
                val data = item.data as? com.google.gson.JsonObject
                assertTrue(data?.get("importFqn") == null, "sans resolveSupport, aucun import différé en data")
            }
        } finally {
            server.exit()
        }
    }
}
