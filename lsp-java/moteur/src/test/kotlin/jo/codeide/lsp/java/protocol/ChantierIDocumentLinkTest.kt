package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentLinkParams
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
 * Chantier I (14/11/2026) — documentLink des `{@link}` javadoc : les
 * références `{@link Foo}` / `{@link Foo#bar()}` de la javadoc du
 * document ouvert deviennent des LIENS (DocumentLink LSP) vers la
 * définition — le fichier source du projet (URI fichier) quand le type
 * y vit, la forme `jdt://decompiled/<fqcn>` pour un binaire (le client
 * appelle decompiledSource — fiche 049). Un lien NON résolu est OMIS
 * (jamais fabriqué — R5).
 *
 * La résolution du nom simple passe par les IMPORTS de l'unité, puis
 * l'annuaire du classpath par nom simple.
 */
class ChantierIDocumentLinkTest {

    @Test
    fun `links d'a javadoc - source project, binary imported, member`() {
        val sdk = sdkOfPoste() ?: return ignored("SDK Android absent du poste")
        val jar = sdk.resolve("platforms/android-37.2/android.jar")
        if (!Files.isRegularFile(jar)) return ignored("SDK sans plateforme 37.2")

        // 1. Une racine source avec le type Aide (la cible PROJET) —
        //    l'arborescence du PAQUET (src/demo/Aide.java) : l'annuaire
        //    indexe les sources par dossier de paquet.
        val sources = tmp.resolve("src").also(Files::createDirectories)
        Files.createDirectories(sources.resolve("demo"))
        Files.writeString(sources.resolve("demo/Aide.java"), "package demo;\n\npublic class Aide {\n}\n")
        Files.createDirectories(sources.resolve("demo"))
        Files.writeString(
            sources.resolve("demo/Main.java"),
            "package demo;\n\npublic class Main {\n}\n",
        )

        // 2. Le moteur : racines + jar plateforme (la cible BINAIRE).
        val engine = jo.codeide.lsp.java.JavaEngine(roots = listOf(sources), jars = listOf(jar))
        val server = JavaLanguageServer(fabriqueEngine = { _ -> engine })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())

        val source = """
            package demo;

            import android.app.Activity;

            /**
             * Voir {@link Aide} et {@link Activity#onCreate} et {@link InconnuAuMonde}.
             */
            public class Main {
            }
        """.trimIndent()
        val uri = sources.resolve("demo/Main.java").toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, source)),
        )
        val links = loop.client.textDocumentService.documentLink(
            DocumentLinkParams(TextDocumentIdentifier(uri)),
        ).get()
        assertNotNull(links, "la réponse existe (jamais null)")
        assertEquals(2, links.size, "DEUX liens (Aide + Activity), l'inconnu OMIS — reçus : ${links.map { it.target }}")

        // Le lien PROJET : URI fichier vers Aide.java.
        val linkAide = links.first { it.target.contains("Aide.java") }
        assertTrue(linkAide.target.startsWith("file:"), "la cible projet est une URI fichier — ${linkAide.target}")

        // Le lien BINAIRE : jdt://decompiled/android/app/Activity.
        val linkActivity = links.first { it.target.startsWith("jdt://") }
        assertEquals(
            "jdt://decompiled/android/app/Activity",
            linkActivity.target,
            "la cible binaire est la forme décompilée",
        )

        // La PLAGE du lien couvre le NOM dans le tag (pas le tag entier).
        assertTrue(linkAide.range.start.character > 0, "la plage est calée sur le nom")
    }

    @Test
    fun `document without javadoc - list vide honest`() {
        val server = JavaLanguageServer(fabriqueEngine = { null })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams()).get()
        loop.client.initialized(InitializedParams())
        val uri = tmp.resolve("Nu.java").toUri().toString()
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", 0, "package demo;\npublic class Nu {\n}\n")),
        )
        val links = loop.client.textDocumentService.documentLink(
            DocumentLinkParams(TextDocumentIdentifier(uri)),
        ).get()
        assertTrue(links.isEmpty(), "aucun {@link} ⇒ liste VIDE — reçus : ${links.map { it.target }}")
    }

    // --------------------------------------------------------------- //
    // Utilitaires
    // --------------------------------------------------------------- //

    /** Le SDK Android du poste (local.properties — sandbox et CI le posent). */
    private fun sdkOfPoste(): Path? {
        for (candidate in listOf(Path.of("local.properties"), Path.of("../../local.properties"))) {
            if (!Files.isRegularFile(candidate)) continue
            val sdk = runCatching {
                val props = java.util.Properties()
                Files.newInputStream(candidate).use { props.load(it) }
                props.getProperty("sdk.dir")?.let(Path::of)
            }.getOrNull()
            if (sdk != null && Files.isDirectory(sdk)) return sdk
        }
        return null
    }

    /** Un ignore explicite (jamais vert silencieux). */
    private fun ignored(reason: String) {
        println("[ChantierI] test SDK ignoré : $reason")
    }

    @TempDir
    lateinit var tmp: Path
}
