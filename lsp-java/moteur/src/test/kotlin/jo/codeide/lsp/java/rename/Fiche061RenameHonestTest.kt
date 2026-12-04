package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fiche 061 — RenameHonneteTest : le lot S0-b « rename honnête » (I8) —
 * le miroir moteur de `textDocument/prepareRename` et
 * `textDocument/rename` :
 *
 *  - `prepareRename` rend le placeholder EXACT et la plage EXACTE du
 *    jeton (caret au milieu du nom compris) ;
 *  - `rename` sans cible REJETTE par l'erreur TYPOÉE
 *    [RenommageSansCible] (RequestFailed -32803, message FR, `data`
 *    structuré « renommage.sansCible ») — jamais d'édition vide
 *    silencieuse ;
 *  - le renommage nominal sous les DEUX formes négociées du
 *    `WorkspaceEdit` — `changes` (héritée) quand le client n'annonce
 *    pas `workspace.workspaceEdit.documentChanges`,
 *    `documentChanges` versionnée quand il l'annonce.
 *
 * Fixture du cahier : classe `Panier` (champ `total` affecté/retourné,
 * méthodes `ajouter`/`somme`).
 */
class Fiche061RenameHonestTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path
        lateinit var URI_BASKET: String

        /** Le serveur LEGACY : le client cel-lsp n'annonce pas documentChanges. */
        lateinit var SERVER_LEGACY: ServiceRename

        /** Le second serveur : caps `documentChanges` négociées. */
        lateinit var SERVER_NEGOCIE: ServiceRename

        val SOURCE_BASKET = """
            package demo;

            public class Panier {
                int total;

                public void ajouter(int montant) {
                    total = total + montant;
                }

                public int somme() {
                    return total;
                }
            }
        """.trimIndent()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("renommage-061")
            val directory = Files.createDirectories(PROJECT.resolve("demo"))
            directory.resolve("Panier.java").writeText(SOURCE_BASKET)
            URI_BASKET = "file://" + directory.resolve("Panier.java").toAbsolutePath()
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — renommage ignoré")
            SERVER_LEGACY = ServiceRename(ENGINE, CapsWorkspaceClient())
            SERVER_NEGOCIE = ServiceRename(ENGINE, CapsWorkspaceClient(documentChanges = true))
            // didOpen de Panier.java (version 0) sur les deux serveurs.
            SERVER_LEGACY.openDocument(URI_BASKET, 0)
            SERVER_NEGOCIE.openDocument(URI_BASKET, 0)
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** prepareRenamePlaceholderExactCaretMilieuDuNom — placeholder et plage exacts du jeton. */
    @Test
    fun prepareRenamePlaceholderExactCaretMilieuOfName() {
        val source = SOURCE_BASKET
        val name = offsetOf(source, "ajouter")
        val caret = name + 3 // AU MILIEU du nom
        val preparation = SERVER_LEGACY.prepareRename("demo/Panier.java", source, caret)
        assertNotNull(preparation, "la préparation est servie en forme { range, placeholder }")
        assertEquals("ajouter", preparation.placeholder, "placeholder EXACT « ajouter »")
        assertEquals(name, preparation.range.startOffset, "début de plage = DÉBUT du nom")
        assertEquals(name + "ajouter".length, preparation.range.endOffset, "fin de plage = FIN du nom")
        assertEquals("ajouter", source.substring(preparation.range.startOffset, preparation.range.endOffset))
    }

    /** prepareRenameHorsNomRendNull — hors jeton renommable : null. */
    @Test
    fun prepareRenameOutsideNameRendNull() {
        val source = SOURCE_BASKET
        val caret = offsetOf(source, "package demo;")
        assertNull(
            SERVER_LEGACY.prepareRename("demo/Panier.java", source, caret),
            "un mot-clé n'est pas un jeton renommable",
        )
    }

    /** renameSansCibleErreurTypeeRequestFailed — sans cible : erreur typée (I8). */
    @Test
    fun renameWithoutTargetErrorTypeeRequestFailed() {
        val source = SOURCE_BASKET
        val caret = offsetOf(source, "public class Panier")
        val error = assertFailsWith<RenameWithoutTarget> {
            SERVER_LEGACY.rename(URI_BASKET, "demo/Panier.java", source, caret, "autre")
        }
        assertEquals(RenameWithoutTarget.CODE_REQUEST_FAILED, error.codeLsp, "code d'erreur exact -32803")
        assertTrue(
            error.message!!.contains("Aucun symbole renommable"),
            "message FR contenant « Aucun symbole renommable » : ${error.message}",
        )
        assertNotNull(error.data, "data structuré non-null")
        assertEquals("renommage.sansCible", error.data.code, "code machine exact")
        assertNotNull(error.data.position, "la position est transportée")
    }

    /** renommageNominalFormeChangesQuandClientNeDeclarePas — forme changes (caps legacy). */
    @Test
    fun renameNominalFormeChangesQuandClientNeDeclarePas() {
        val source = SOURCE_BASKET
        val caret = offsetOf(source, "int total;") + "int ".length
        val edit = SERVER_LEGACY.rename(URI_BASKET, "demo/Panier.java", source, caret, "solde")
        assertNotNull(edit.changes, "changes non-null (forme héritée)")
        assertNull(edit.documentChanges, "documentChanges NULL (les deux formes ne coexistent jamais)")
        val edits = edit.changes!![URI_BASKET]
        assertNotNull(edits, "l'URI ouvert y figure")
        assertEquals(4, edits.size, "exactement 4 éditions (déclaration + 2 usages + return)")
        for (e in edits) {
            assertEquals("total", source.substring(e.offset, e.offset + e.length), "plage = exactement « total »")
            assertEquals("solde", e.text, "remplacement par « solde »")
        }
    }

    /** renommageNominalFormeDocumentChangesVersionneeQuandNegociee — forme versionnée négociée. */
    @Test
    fun renameNominalFormeDocumentChangesVersionneeQuandNegociee() {
        val source = SOURCE_BASKET
        val caret = offsetOf(source, "public int somme()") + "public int ".length
        val edit = SERVER_NEGOCIE.rename(URI_BASKET, "demo/Panier.java", source, caret, "cumul")
        assertNotNull(edit.documentChanges, "documentChanges non-null (forme négociée)")
        assertTrue(edit.changes == null || edit.changes.isEmpty(), "jamais les deux formes")
        assertEquals(1, edit.documentChanges.size, "exactement 1 TextDocumentEdit")
        val entry = edit.documentChanges.first()
        assertEquals(URI_BASKET, entry.uri, "pour l'URI ouvert")
        assertEquals(0L, entry.version, "la version COURANTE du document (0 — posée par le didOpen)")
        assertEquals(1, entry.edits.size, "exactement 1 édition (la déclaration seule de « somme »)")
        val e = entry.edits.first()
        assertEquals("somme", source.substring(e.offset, e.offset + e.length))
        assertEquals("cumul", e.text)
    }
}
