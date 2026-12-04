package jo.codeide.lsp.java.formatting

import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.applyEdits
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 017 — EcjFormatterTest : le formateur in-process, style Eclipse
 * par défaut (indentation 4 espaces, repli à 120 colonnes) et style Google
 * (2 espaces), idempotence, syntaxe Java 17 (record, bloc-texte), formatage
 * de plage, reformatage des commentaires/javadoc, et contrats de sûreté
 * (imparsable, source vide).
 *
 * Le harnais du domaine éprouvait le formateur Eclipse JDT au travers des
 * jars patchés (tâche `patchEclipseForArt`) — la réécriture verrouille le
 * MIROIR MOTEUR : [FormateurSource], formateur Kotlin clean-room (le jar
 * ecj 3.40.0 patché n'embarque pas les classes du formateur JDT — note de
 * réécriture de la fiche : « la réécriture Kotlin devra offrir un
 * équivalent exécutable sur Android/ART »).
 *
 * Les assertions sont par sous-chaînes (le cahier ne fixe PAS le texte
 * intégral de sortie) : invariants d'espacement/indentation seulement.
 */
class Fiche017FormatterTest {

    private companion object {

        /** Le formateur « 17 » du cahier, style Eclipse par défaut. */
        val FORMATTER = FormatterSource("17", StyleFormatting.ECLIPSE)

        /** Classe publique tassée, affectations sans espaces (fixture MESSY). */
        val MESSY = """
            package demo;public class Main{private int counter=0;
            public String greet(String name){String message="Hello, "+name;
            return message;}}
        """.trimIndent()

        /** Record Java 17 compact. */
        val RECORD = "public record Point(int x,int y){int doubler(){return x*2;}}"
    }

    /** formatsIndentationAndSpacing — style Eclipse : espacement et indentation 4. */
    @org.junit.jupiter.api.Test
    fun formatsIndentationAndSpacing() {
        val result = FORMATTER.format(MESSY)
        assertNotNull(result, "une source saine doit se formater")
        assertTrue("public class Main {" in result, "accolade de classe espacée — obtenu : $result")
        assertTrue("private int counter = 0;" in result, "espaces autour de = — obtenu : $result")
        assertTrue("public String greet(String name) {" in result, "signature espacée — obtenu : $result")
        assertTrue("\"Hello, \" + name" in result, "espaces autour de + — obtenu : $result")
        assertTrue("\n    private int counter" in result, "corps de classe indenté de 4 — obtenu : $result")
        assertTrue("\n        String message" in result, "corps de méthode indenté de 8 — obtenu : $result")
    }

    /** googleStyleUsesTwoSpaces — style Google : indentation 2. */
    @org.junit.jupiter.api.Test
    fun googleStyleUsesTwoSpaces() {
        val google = FormatterSource("17", StyleFormatting.GOOGLE)
        val result = google.format(MESSY)
        assertNotNull(result)
        assertTrue("\n  private int counter" in result, "corps de classe indenté de 2 — obtenu : $result")
        assertTrue("\n    String message" in result, "corps de méthode indenté de 4 — obtenu : $result")
    }

    /** formattedOutputIsStable — idempotence du formatage. */
    @org.junit.jupiter.api.Test
    fun formattedOutputIsStable() {
        val once = FORMATTER.format(MESSY)
        assertNotNull(once)
        val twoTimes = FORMATTER.format(once)
        assertEquals(once, twoTimes, "format(format(s)) == format(s)")
    }

    /** formatsModernSyntax — records Java 17 formatables. */
    @org.junit.jupiter.api.Test
    fun formatsModernSyntax() {
        val result = FORMATTER.format(RECORD)
        assertNotNull(result)
        assertTrue(
            "public record Point(int x, int y) {" in result,
            "en-tête du record espacé — obtenu : $result",
        )
    }

    /** formatRangeOnlyTouchesRange — le formatage de plage n'atteint que la plage. */
    @org.junit.jupiter.api.Test
    fun formatRangeOnlyTouchesRange() {
        val source = "class T {\n    void a() {\n        int a = 1;\n    }\n\n    void b() {\nint b = 2;\n    }\n}\n"
        // Plage = la ligne « int b = 2; » uniquement.
        val start = source.indexOf("int b = 2;")
        val result = FORMATTER.formatRange(source, start, "int b = 2;".length)
        assertNotNull(result)
        assertTrue("        int a = 1;" in result, "ligne hors plage intacte — obtenu : $result")
        assertTrue("        int b = 2;" in result, "ligne dans la plage indentée — obtenu : $result")
    }

    /** unparseableSourceIsNeverMangled — imparsable : null ou inchangé. */
    @org.junit.jupiter.api.Test
    fun unparseableSourceIsNeverMangled() {
        val source = "class {{{{ nope"
        val result = FORMATTER.format(source)
        assertTrue(result == null || result == source, "jamais une version déformée — obtenu : $result")
    }

    /** emptySourceIsReturnedAsIs — source vide retournée telle quelle. */
    @org.junit.jupiter.api.Test
    fun emptySourceIsReturnedAsIs() {
        assertEquals("", FORMATTER.format(""))
    }

    /** formatsCommentsAndJavadoc — la javadoc est reformatée. */
    @org.junit.jupiter.api.Test
    fun formatsCommentsAndJavadoc() {
        val source = "class C {\n/**Javadoc    mal   espacée.*/\nint x = 1;\n/*bloc    aéré   */\nint y = 2;\n}\n"
        val result = FORMATTER.format(source)
        assertNotNull(result)
        assertFalse("/**Javadoc    mal   espacée.*/" in result, "la javadoc mal espacée doit être reformatée — obtenu : $result")
        assertTrue("/** Javadoc mal espacée. */" in result, "contenu resserré — obtenu : $result")
        assertFalse("/*bloc    aéré   */" in result, "le bloc de commentaire est ré-espacé — obtenu : $result")
    }

    /** lineWrappingRespectsWidth — repli de ligne à la largeur configurée. */
    @org.junit.jupiter.api.Test
    fun lineWrappingRespectsWidth() {
        val chains = (1..14).joinToString(", ") { "\"chaine$it\"" }
        val source = "import java.util.Arrays;\nclass W {\n    java.util.List<String> toutes = Arrays.asList($chains);\n}\n"
        val result = FORMATTER.format(source)
        assertNotNull(result)
        val overflow = result.lines().filter { it.length > 130 }
        assertTrue(overflow.isEmpty(), "aucune ligne ne dépasse 130 caractères — fautives : $overflow")
        // Idempotence du repli : les lignes repliées restent en place.
        assertEquals(result, FORMATTER.format(result), "le repli est stable")
    }
}
