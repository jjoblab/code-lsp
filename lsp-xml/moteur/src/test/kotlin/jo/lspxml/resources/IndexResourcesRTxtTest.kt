// Lot 4 (fournisseur d'espace de travail) — test du volet R.txt de
// l'index des ressources : les R.txt des AAR EXPLOSÉS du fournisseur
// (pont :forge-bridge) nourrissent le volet BIBLIOTHÈQUES sans
// re-dézipper — idempotence par empreinte, purge à la disparition,
// styleables exclus (pas de champ éditeur). Identifiants anglais, KDoc
// française (règle du dépôt).
package jo.lspxml.resources

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Le volet R.txt de l'index (lot 4 — fournisseur d'espace de travail). */
class IndexResourcesRTxtTest {

    @get:Rule
    val temporary: TemporaryFolder = TemporaryFolder()

    /** Un R.txt réaliste (le format du générateur de ressources). */
    private fun rTxt(): Path {
        val file = temporary.newFile("R.txt").toPath()
        Files.writeString(
            file,
            "int id view_tree_on_back_pressed_dispatcher_owner 0x0\n" +
                "int layout activity_main 0x7f010000\n" +
                "int string library_string 0x7f020000\n" +
                "int[] styleable AppCompatTheme 0x7f030000\n" +
                "int styleable AppCompatTheme_windowMinMajor 0\n",
        )
        return file
    }

    @Test
    fun `definirRTxt enregistre les entrees comme bibliotheques`() {
        val index = IndexResources()
        val rTxt = rTxt()
        index.definirRTxt(listOf(rTxt.toFile()))
        assertEquals(
            "le layout de bibliothèque est résolu au R.txt déclarant",
            rTxt.toFile().path,
            index.resolveLib("layout", "activity_main"),
        )
        assertEquals(rTxt.toFile().path, index.resolveLib("string", "library_string"))
        assertEquals(
            rTxt.toFile().path,
            index.resolveLib("id", "view_tree_on_back_pressed_dispatcher_owner"),
        )
        assertNull(
            "le styleable N'EST PAS enregistré (tableaux sans champ éditeur)",
            index.resolveLib("styleable", "AppCompatTheme"),
        )
    }

    @Test
    fun `definirRTxt est idempotent puis purge a la disparition`() {
        val index = IndexResources()
        val rTxt = rTxt().toFile()
        index.definirRTxt(listOf(rTxt))
        index.definirRTxt(listOf(rTxt)) // re-lecture = zéro effet (mtime)
        assertEquals(rTxt.path, index.resolveLib("layout", "activity_main"))
        // Un R.txt DISPARU DU DISQUE purge ses entrées (l'index ne ment
        // jamais) — la liste VIDE est le régime sans fournisseur (garde).
        assertTrue("le R.txt est supprimé du disque", rTxt.delete())
        index.definirRTxt(listOf(rTxt))
        assertNull("l'entrée du R.txt disparu est purgée", index.resolveLib("layout", "activity_main"))
    }

    @Test
    fun `un RTxt absent est ignore sans erreur`() {
        val index = IndexResources()
        val absent = temporary.newFolder("exploded").toPath().resolve("R.txt").toFile()
        index.definirRTxt(listOf(absent)) // n'existe pas : aucun effet
        assertNull("l'entrée est absente", index.resolveLib("layout", "activity_main"))
    }
}
