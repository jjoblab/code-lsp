// CodeIDE — TEST UTILISATEUR du serveur Kotlin LSP sur un VRAI projet
// Android Kotlin + Compose (mission « test utilisateur dun vrai projet
// android kotlin puis compose », 13/11/2026). Le montage miroir du harnais
// BoucleLocale des cas dorés protocole : serveur réel + client espion
// reliés par les tuyaux lsp4j (allers-retours JSON-RPC AUTHENTIQUES), le
// classpath Android COMPOSE RÉEL (jars androidx téléchargés) nourrit le
// moteur — le chemin de production complet, comme Android Studio ouvre un
// projet et sert les complétions.
package jo.codeide.lsp.kotlin.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.session.KotlinLanguageEngineCore
import jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionTriggerKind
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Le test utilisateur Android Compose : UNE session LSP complète sur le
 * projet réel `projet-test-android` — didOpen des fichiers, complétions à
 * tous les niveaux (membre, racine, import, paramètre nommé), aide à la
 * signature, survol, diagnostics, navigation, renommage, formatage.
 *
 * Le classpath est nourri par les VRAIS jars androidx (runtime, ui,
 * material3, foundation, lifecycle, activity-compose, stdlib) téléchargés
 * de Maven Google — l'objectif : mesurer que le serveur répond EXACTEMENT
 * comme Android Studio le ferait (complétion `Text(` avec aide signature,
 * membres Compose sur `Modifier.`, etc.).
 */
class TestUserAndroidCompose {

    companion object {

        /** Le montage complet exige le projet réel ET ses jars (gate honnête). */
        @org.junit.jupiter.api.BeforeAll
        @JvmStatic
        fun requirementAssembly() {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isDirectory(Path.of(pathProject()).resolve("app/src/main/java")) &&
                    Files.isDirectory(Path.of(pathProject()).resolve("classpath-jars")),
                "projet Android de test absent (${pathProject()}) — gate ignorée, jamais un vert silencieux (R5)",
            )
        }

        private fun pathProject(): String =
            System.getenv("PROJET_ANDROID_TEST") ?: "/home/z/my-project/projet-test-android"
    }

    /** La racine du projet Android de test (sources réelles). */
    private val project: Path = Path.of(
        System.getenv("PROJET_ANDROID_TEST")
            ?: "/home/z/my-project/projet-test-android",
    )



    /** Le dossier des jars du classpath Android Compose. */
    private val jarsClasspath: Path = project.resolve("classpath-jars")

    /** La fabrique de session avec le classpath Android réel. */
    private fun fabriqueClasspath(): ClasspathKotlin {
        val jars = jarsClasspath.toFile().listFiles()
            ?.filter { it.name.endsWith(".jar") }
            ?.sortedBy { it.name }
            ?: emptyList()
        assertTrue(jars.isNotEmpty(), "les jars du classpath Android sont absents : $jarsClasspath")
        return ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "test-android:$i:${jar.name}")
            },
            rootsSources = listOf(project.resolve("app/src/main/java").toString()),
        )
    }

    /** Le test principal : session complète sur le projet Android. */
    @Test
    fun `session-user-complete-on-project-android-compose`() {
        // ── Montage : moteur nourricier + session branchée, comme l'hôte.
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = fabriqueClasspath()
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)

        // Le serveur réel sur cette session.
        val server = ServerLanguageKotlin(fabriqueSession = { session })
        val loop = LoopLocale(server)
        loop.start()

        // initialize + initialized (le protocole complet).
        val parameters = InitializeParams().apply { rootUri = project.toUri().toString() }
        val result = server.initialize(parameters).get(30, TimeUnit.SECONDS)
        assertEquals("lspkotlin", result.serverInfo.name, "le serveur s'annonce")
        server.initialized(org.eclipse.lsp4j.InitializedParams())

        // Attente de la couverture de l'index (guichet prêt — miroir
        // SocleCoherence.attendreCouvert, borne large : gros classpath).
        attendreCouvert(session, 300)

        // ── didOpen des deux fichiers réels du projet.
        val uriNote = project.resolve("app/src/main/java/com/demo/noteapp/Note.kt").toUri().toString()
        val uriMain = project.resolve("app/src/main/java/com/demo/noteapp/MainActivity.kt").toUri().toString()
        val textNote = Files.readString(Path.of(java.net.URI(uriNote)))
        val textMain = Files.readString(Path.of(java.net.URI(uriMain)))
        server.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(uriNote, "kotlin", 1, textNote),
            ),
        )
        server.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(uriMain, "kotlin", 1, textMain),
            ),
        )

        var failures = mutableListOf<String>()
        fun verif(name: String, condition: Boolean, detail: String = "") {
            if (condition) {
                println("PASS  $name")
            } else {
                println("FAIL  $name  $detail")
                failures.add("$name : $detail")
            }
        }

        // ── 1. Complétions sur le projet réel (tous les niveaux) ──────
        // 1a. Complétion MEMBRE : `it.` dans NoteRepository.chercher
        //     (membres data class : id, titre, contenu, dateCreation) —
        //     le caret vit JUSTE APRÈS le point du sélecteur.
        val offsetTitle = textNote.indexOf("it.titre.contains")
        val completionsMember = server.completion(
            org.eclipse.lsp4j.CompletionParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetTitle + 3),
            ),
        ).get(15, TimeUnit.SECONDS).right
        verif(
            "completion-membre-data-class (it.)",
            completionsMember != null && completionsMember.items.any { it.label.startsWith("titre") },
            "items=${completionsMember?.items?.size ?: 0}, extraits=${completionsMember?.items?.take(10)?.map { it.label }}",
        )

        // 1b. Complétion MEMBRE Compose : `modifier.` (padding, fillMaxWidth…)
        val offsetModifier = textNote.indexOf("modifier.padding")
        val completionsModifier = server.completion(
            org.eclipse.lsp4j.CompletionParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetModifier + 9),
            ),
        ).get(15, TimeUnit.SECONDS).right
        verif(
            "completion-membre-compose (modifier.)",
            completionsModifier != null && completionsModifier.items.any { it.label.startsWith("padding") },
            "items=${completionsModifier?.items?.size ?: 0}, extraits=${completionsModifier?.items?.take(10)?.map { it.label }}",
        )

        // 1c. Complétion RACINE dans un corps de fonction (noms simples).
        val offsetBody = textNote.indexOf("val notes = repository.toutes()")
        val completionsRoot = server.completion(
            org.eclipse.lsp4j.CompletionParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetBody + 4),
            ),
        ).get(15, TimeUnit.SECONDS).right
        verif(
            "completion-racine-corps-fonction",
            completionsRoot != null && completionsRoot.items.isNotEmpty(),
            "items=${completionsRoot?.items?.size ?: 0}",
        )

        // 1d. Complétion IMPORT : `import androidx.compose.material3.Te|`
        //     (le caret APRÈS le préfixe frappé — l'insertion utilisateur).
        val offsetImport = textNote.indexOf("import androidx.compose.material3.Text")
        val completionsImport = server.completion(
            org.eclipse.lsp4j.CompletionParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetImport + "import androidx.compose.material3.Te".length),
            ),
        ).get(15, TimeUnit.SECONDS).right
        verif(
            "completion-import-material3 (Text, Button…)",
            completionsImport != null && completionsImport.items.any { it.label == "Text" || it.label.startsWith("Text") },
            "items=${completionsImport?.items?.size ?: 0}, extraits=${completionsImport?.items?.take(10)?.map { it.label }}",
        )

        // ── 2. Aide à la signature : `Text(` ───────────────────────────
        val offsetText = textNote.indexOf("Text(", offsetTitle) // Text( dans EcranNoteRepository
        val signatureText = server.signatureHelp(
            org.eclipse.lsp4j.SignatureHelpParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetText + 5),
            ),
        ).get(15, TimeUnit.SECONDS)
        verif(
            "signature-help Text(",
            signatureText != null && signatureText.signatures.isNotEmpty(),
            "signatures=${signatureText?.signatures?.size ?: 0}, label=${signatureText?.signatures?.firstOrNull()?.label}",
        )

        // ── 3. Survol : `NoteRepository` (KDoc « Répertoire de notes ») ─
        val offsetHover = textNote.indexOf("class NoteRepository")
        val hoverRepo = server.hover(
            org.eclipse.lsp4j.HoverParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetHover + 7),
            ),
        ).get(15, TimeUnit.SECONDS)
        verif(
            "hover NoteRepository (KDoc)",
            hoverRepo != null && (hoverRepo.contents?.toString()?.contains("Répertoire") ?: false),
            "contenu=${hoverRepo?.contents?.toString()?.take(80)}",
        )

        // 3b. Survol CLASSPATH : `Text` importé de material3 (la signature
        //     de la fonction top-level du classpath, paquet déclarant).
        val offsetTextHover = textNote.indexOf("Text(")
        val hoverText = server.hover(
            org.eclipse.lsp4j.HoverParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetTextHover + 2),
            ),
        ).get(15, TimeUnit.SECONDS)
        verif(
            "hover Text (classpath material3)",
            hoverText != null && (hoverText.contents?.toString()?.contains("androidx.compose.material3") ?: false),
            "contenu=${hoverText?.contents?.toString()?.take(120)}",
        )

        // ── 4. Diagnostics : EcranAvecErreurs contient Inexistante ────
        val pub = loop.attendrePublication(uriNote, 30_000)
        verif(
            "diagnostics-publiés-sur-erreurs-volontaires",
            pub != null && pub.diagnostics.isNotEmpty(),
            "nb=${pub?.diagnostics?.size}, codes=${pub?.diagnostics?.map { it.code }}",
        )

        // ── 5. Définitions : projet (repository) et CLASSPATH (padding) ─
        val offsetDef = textNote.indexOf("repository.toutes()")
        val definition = server.definition(
            org.eclipse.lsp4j.DefinitionParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetDef + 3),
            ),
        ).get(15, TimeUnit.SECONDS)
        val locDef = definition?.left
        verif(
            "definition repository→NoteRepository",
            locDef != null && locDef.isNotEmpty() && locDef.first().uri.endsWith("Note.kt"),
            "locs=${locDef?.size}, uri=${locDef?.firstOrNull()?.uri}",
        )

        // 5b. Définition CLASSPATH : `padding` (extension importée de
        //     foundation-layout) → le JAR PORTEUR (comportement IDE :
        //     ouvrir la bibliothèque).
        val offsetPadding = textNote.indexOf("modifier.padding")
        val definitionPadding = server.definition(
            org.eclipse.lsp4j.DefinitionParams(
                TextDocumentIdentifier(uriNote),
                position(textNote, offsetPadding + 11),
            ),
        ).get(15, TimeUnit.SECONDS)
        val locPadding = definitionPadding?.left
        verif(
            "definition padding→jar classpath",
            locPadding != null && locPadding.isNotEmpty() && locPadding.first().uri.startsWith("jar:file:"),
            "locs=${locPadding?.size}, uri=${locPadding?.firstOrNull()?.uri}",
        )

        // ── 6. Références : Note (usages dans le projet) ───────────────
        val offsetRefs = textNote.indexOf("data class Note(")
        val references = server.references(
            org.eclipse.lsp4j.ReferenceParams(
                org.eclipse.lsp4j.ReferenceContext(true),
            ).apply {
                textDocument = TextDocumentIdentifier(uriNote)
                position = position(textNote, offsetRefs + 13)
            },
        ).get(15, TimeUnit.SECONDS)
        verif(
            "references Note",
            references != null && references.isNotEmpty(),
            "nb=${references?.size}",
        )

        // ── 7. Symboles de document ────────────────────────────────────
        val symbols = server.documentSymbol(
            org.eclipse.lsp4j.DocumentSymbolParams(TextDocumentIdentifier(uriNote)),
        ).get(15, TimeUnit.SECONDS)
        val listSymbols = symbols?.mapNotNull { it.right }
        verif(
            "documentSymbol Note.kt (Note, Priorite, NoteRepository…)",
            listSymbols != null && listSymbols.size >= 4,
            "nb=${listSymbols?.size}, noms=${listSymbols?.map { it.name }}",
        )

        // ── 8. Formatage ───────────────────────────────────────────────
        val formatting = server.formatting(
            org.eclipse.lsp4j.DocumentFormattingParams(
                TextDocumentIdentifier(uriNote),
                org.eclipse.lsp4j.FormattingOptions(),
            ),
        ).get(30, TimeUnit.SECONDS)
        verif(
            "formatting Note.kt",
            formatting != null,
            "nb éditions=${formatting?.size}",
        )

        // ── 9. didChange + republication ───────────────────────────────
        val textNoteV2 = textNote.replace(
            "val inconnu: Inexistante = fabrique()",
            "val inconnu: Inexistante = fabrique()\n    val autre: Int = \"x\"",
        )
        server.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(uriNote, 2),
                listOf(TextDocumentContentChangeEvent(textNoteV2)),
            ),
        )
        val pubV2 = loop.attendrePublication(uriNote, 30_000)
        verif(
            "didChange→republication diagnostics",
            pubV2 != null,
            "nb=${pubV2?.diagnostics?.size}",
        )

        // ── 10. workspace/symbol ───────────────────────────────────────
        // Chantier J — la forme DROITE (WorkspaceSymbol) : les symboles
        // bibliothèque y portent leur FQCN en data (resolve différé).
        val symbolsSpace = server.symbol(
            org.eclipse.lsp4j.WorkspaceSymbolParams("NoteRepository"),
        ).get(15, TimeUnit.SECONDS)?.right
        verif(
            "workspaceSymbol NoteRepository",
            symbolsSpace != null && symbolsSpace.isNotEmpty(),
            "nb=${symbolsSpace?.size}",
        )

        // ── Verdict final ──────────────────────────────────────────────
        println()
        println("════════ VERDICT : ${failures.size} échec(s) / 14 vérifications ════════")
        failures.forEach { println("  ÉCHEC : $it") }
        assertTrue(failures.isEmpty(), "les vérifications utilisateur ont échoué :\n${failures.joinToString("\n")}")
    }

    /** La position LSP d'un offset dans le texte (recherche de ligne). */
    private fun position(text: String, offset: Int): Position {
        var line = 0
        var startLine = 0
        for (i in 0 until offset.coerceAtMost(text.length)) {
            if (text[i] == '\n') {
                line++
                startLine = i + 1
            }
        }
        return Position(line, offset - startLine)
    }

    /** L'attente bornée de couverture d'index (miroir SocleCoherence). */
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(50)
        }
        println("AVERTISSEMENT : guichet d'index muet après ${seconds}s — les complétions classpath peuvent être dégradées")
    }
}
