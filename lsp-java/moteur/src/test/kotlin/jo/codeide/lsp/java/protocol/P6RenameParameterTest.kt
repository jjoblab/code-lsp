package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P6 (15/11/2026) — le RENOMMAGE DE PARAMÈTRE, le troisième geste du
 * Change Signature (supprimer et déplacer sont livrés) : le paramètre
 * est déjà collecté comme LOCALE par le moteur de renommage, mais
 * AUCUN test ne verrouille le contrat — un renommage de paramètre qui
 * fuiterait hors de sa méthode (un appelant touché, une homonymie
 * d'une AUTRE méthode renommée) passerait inaperçu.
 *
 * Contrats verrouillés :
 *  - prepareRename résout le paramètre (plage du nom) ;
 *  - le renommage touche la DÉCLARATION et ses LECTURES dans la
 *    méthode, RIEN d'autre (pas l'appelant, pas l'homonyme d'une
 *    autre méthode — `largeur` de aire() reste intact quand on
 *    renomme `largeur` de perimetre()) ;
 *  - les éditions sont dans le FICHIER de la méthode (file-local).
 */
class P6RenameParameterTest {

    @Test
    fun `rename d un parameter - declaration and reads, nothing d other`() {
        val directory = tmp.resolve("src").also(Files::createDirectories)
        val file = directory.resolve("Calcul.java")
        val source = """
            package demo;

            public class Calcul {
                int perimetre(int largeur, int hauteur) {
                    return 2 * (largeur + hauteur);
                }
                int aire(int largeur) {
                    return largeur * largeur;
                }
            }
        """.trimIndent()
        Files.writeString(file, source)
        // L'APPELANT : un AUTRE fichier — il ne doit PAS bouger.
        val caller = directory.resolve("Main.java")
        Files.writeString(
            caller,
            """
            package demo;

            public class Main {
                int go() {
                    return new Calcul().perimetre(3, 4) + new Calcul().aire(5);
                }
            }
            """.trimIndent(),
        )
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

        // Le caret sur « largeur » de perimetre (PREMIÈRE occurrence :
        // la déclaration — « int largeur » avant « return 2 * (largeur »).
        val offset = source.indexOf("largeur")
        val line = source.substring(0, offset).count { it == '\n' }
        val column = offset - source.lastIndexOf('\n', offset) - 1

        // 1. prepareRename résout le paramètre.
        val range = loop.client.textDocumentService.prepareRename(
            PrepareRenameParams(TextDocumentIdentifier(uri), org.eclipse.lsp4j.Position(line, column)),
        ).get()
        assertNotNull(range, "prepareRename résout le paramètre")

        // 2. Le renommage : largeur → cote.
        val edit = loop.client.textDocumentService.rename(
            RenameParams(
                VersionedTextDocumentIdentifier(uri, 1),
                org.eclipse.lsp4j.Position(line, column),
                "cote",
            ),
        ).get()
        assertNotNull(edit, "le renommage rend un WorkspaceEdit")

        // Les éditions ne touchent QUE le fichier de la méthode.
        val urisTouches = (edit.documentChanges ?: emptyList()).mapNotNull { it.left?.textDocument?.uri } +
            (edit.changes ?: emptyMap()).keys
        assertEquals(setOf(uri), urisTouches.toSet(), "file-local : seul Calcul.java bouge — reçus : $urisTouches")

        // Le texte renommé : déclaration + lecture de perimetre touchées,
        // l'homonyme de aire() INTACT, l'appelant INTACT.
        val textAfter = apply(source, edit, uri)
        assertTrue("int cote, int hauteur" in textAfter, "la déclaration est renommée")
        assertTrue("2 * (cote + hauteur)" in textAfter, "la lecture dans perimetre est renommée")
        assertTrue("int aire(int largeur)" in textAfter, "l'homonyme de aire() reste INTACT")
        assertTrue("largeur * largeur" in textAfter, "les lectures de aire() restent INTACTES")
        // L'appelant Main.java reste INTACT octet pour octet.
        val textMain = Files.readString(caller)
        assertTrue(
            "perimetre(3, 4)" in textMain && "aire(5)" in textMain && "cote" !in textMain,
            "l'appelant Main.java n'est PAS retouché — reçu : $textMain",
        )
    }

    /** Applique les éditions du WorkspaceEdit (documentChanges d'abord). */
    private fun apply(text: String, edit: WorkspaceEdit, uri: String): String {
        val edits: List<Pair<String, org.eclipse.lsp4j.Range>> =
            edit.documentChanges
                ?.flatMap { c ->
                    c.left?.takeIf { it.textDocument.uri == uri }?.edits?.map { it.newText to it.range } ?: emptyList()
                }
                ?: edit.changes?.get(uri)?.map { it.newText to it.range }
                ?: emptyList()
        var result = text
        // De la fin au début : les offsets ne bougent pas.
        for ((new, range) in edits.sortedByDescending { it.second.start.line * 100000 + it.second.start.character }) {
            val lines = result.split("\n")
            val start = lines.dropLast(lines.size - range.start.line).joinToString("\n").length +
                (if (range.start.line > 0) 1 else 0) + range.start.character
            val end = lines.dropLast(lines.size - range.end.line).joinToString("\n").length +
                (if (range.end.line > 0) 1 else 0) + range.end.character
            result = result.substring(0, start) + new + result.substring(end)
        }
        return result
    }

    @TempDir
    lateinit var tmp: Path
}
