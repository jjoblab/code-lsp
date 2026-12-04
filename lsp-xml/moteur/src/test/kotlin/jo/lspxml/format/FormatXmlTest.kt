package jo.lspxml.format

import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests du FORMATEUR XML borné (S3 — plan de stabilisation LSP §3.3) :
 * ré-indentation canonique depuis le DOM, contenu des lignes JAMAIS
 * touché (commentaires, CDATA, texte), refus honnête sur document
 * cassé, aucune édition superflue sur un document déjà juste.
 */
class FormatXmlTest {
    /** Applique les éditions (ordonnées) à un texte — vérifie le rendu. */
    private fun apply(
        text: String,
        edits: List<jo.lspxml.api.EditXml>,
    ): String {
        val sb = StringBuilder()
        var cursor = 0
        for (edit in edits) {
            sb.append(text, cursor, edit.start)
            sb.append(edit.text)
            cursor = edit.end
        }
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    @Test
    fun `re-indented canoniquement un document decale`() {
        val desordonne =
            "<resources>\n<string name=\"a\">Bonjour</string>\n<color name=\"c\">#FFF</color>\n</resources>\n"
        val document = ParseurXml().analyze(desordonne)
        val edits = FormatXml.editer(document, desordonne, 4)
        // Les 2 lignes intérieures (les balises racine ouvrante/fermante
        // sont déjà au niveau 0 — aucune édition superflue).
        assertEquals(2, edits.size)
        val rendered = apply(desordonne, edits)
        val attendu =
            "<resources>\n    <string name=\"a\">Bonjour</string>\n    <color name=\"c\">#FFF</color>\n</resources>\n"
        assertEquals(attendu, rendered)
    }

    @Test
    fun `document deja juste — none edit`() {
        val juste = "<resources>\n    <string name=\"a\">Bonjour</string>\n</resources>\n"
        val document = ParseurXml().analyze(juste)
        assertTrue(FormatXml.editer(document, juste, 4).isEmpty())
    }

    @Test
    fun `the contenu some lines voyage intact — comments and CDATA`() {
        val source =
            "<resources>\n<!-- catalogue -->\n<string name=\"a\"><![CDATA[<b>x</b>]]> texte</string>\n</resources>\n"
        val document = ParseurXml().analyze(source)
        val rendered = apply(source, FormatXml.editer(document, source, 4))
        // Même texte SANS le blanc de tête : seule l'indentation bouge.
        val normalise = { s: String -> s.lines().joinToString("\n") { it.trim() } }
        assertEquals(normalise(source), normalise(rendered))
        assertTrue(rendered.contains("    <!-- catalogue -->"))
        assertTrue(rendered.contains("<b>x</b>]]> texte"))
    }

    @Test
    fun `text d'a entry values vit un level sub ses balises`() {
        val source = "<resources>\n<string name=\"a\">\nBonjour\n</string>\n</resources>\n"
        val document = ParseurXml().analyze(source)
        val rendered = apply(source, FormatXml.editer(document, source, 4))
        val lines = rendered.lines()
        assertEquals("    <string name=\"a\">", lines[1])
        assertEquals("        Bonjour", lines[2]) // contenu : 2 niveaux
        assertEquals("    </string>", lines[3])
    }

    @Test
    fun `balise multi-line — all attributes continuent a sa depth`() {
        val source =
            "<resources>\n<LinearLayout\nandroid:layout_width=\"1\"\nandroid:layout_height=\"2\">\n" +
                "<TextView/>\n</LinearLayout>\n</resources>\n"
        val document = ParseurXml().analyze(source)
        val rendered = apply(source, FormatXml.editer(document, source, 4))
        val lines = rendered.lines()
        assertEquals("    <LinearLayout", lines[1])
        assertEquals("        android:layout_width=\"1\"", lines[2])
        assertEquals("        android:layout_height=\"2\">", lines[3])
        assertEquals("        <TextView/>", lines[4])
        assertEquals("    </LinearLayout>", lines[5])
    }

    @Test
    fun `document broken — refusal honest, list vide`() {
        // Balise non fermée : pas de re-formatage.
        val broken = "<resources>\n<string name=\"a\">Bonjour\n</resources>\n"
        val document = ParseurXml().analyze(broken)
        assertTrue(FormatXml.editer(document, broken, 4).isEmpty())
    }

    @Test
    fun `lines vides ne bougent pas — auto-closing reindentee`() {
        val source = "<resources>\n\n<ImageView/>\n</resources>\n"
        val document = ParseurXml().analyze(source)
        val edits = FormatXml.editer(document, source, 4)
        // La ligne vide ne produit PAS d'édition ; l'auto-fermante sous
        // la racine EST ré-indentée (1 niveau).
        assertEquals(1, edits.size)
        assertEquals("    <ImageView/>", apply(source, edits).lines()[2])
    }

    @Test
    fun `taille d'indentation parametrable`() {
        val source = "<r>\n<a/>\n</r>\n"
        val document = ParseurXml().analyze(source)
        val rendered = apply(source, FormatXml.editer(document, source, 2))
        assertEquals("<r>\n  <a/>\n</r>\n", rendered)
    }
}
