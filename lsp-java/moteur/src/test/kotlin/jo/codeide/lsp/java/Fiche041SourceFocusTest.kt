package jo.codeide.lsp.java

import jo.codeide.lsp.java.tools.Focused
import jo.codeide.lsp.java.tools.SourceFocus
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fiche 041 — SourceFocuserTest : focalisation du source (réduction à la
 * java-language-server) — corps hors portée effacés, signatures préservées,
 * appariement d'accolades insensible aux strings/commentaires, traduction
 * inverse mapBack.
 */
class Fiche041SourceFocusTest {

    /** Classe de 3 méthodes de [lignesParMethode] lignes chacune. */
    private fun classThreeMethods(linesPerMethod: Int): String {
        fun body(prefix: String): String = (1..linesPerMethod).joinToString(" ") { "int ${prefix}$it = $it;" }
        return """
            public class Gen {
                void m1() { ${body("a")} }
                void m2() { ${body("b")} int cible = ${linesPerMethod + 1}; String here = "here"; }
                void m3() { ${body("c")} }
            }
        """.trimIndent()
    }

    @Test
    fun shortSourceIsReturnedUnchanged() {
        val court = "class C { void m() { int x = 1; } }\n"
        val focused = SourceFocus.focusAndMap(court, 20)
        assertEquals(court, focused.source(), "source court rendu INCHANGÉ (aucune réduction sous le seuil)")
    }

    @Test
    fun methodBodiesOutsideOffsetAreErased() {
        val source = classThreeMethods(200)
        assertTrue(source.length > SourceFocus.THRESHOLD_REDUCTION, "source > 2 000 caractères")
        val offset = source.indexOf("\"here\"")
        val focused = SourceFocus.focusAndMap(source, offset)
        val reduced = focused.source()
        assertTrue(reduced.contains("\"here\""), "la méthode focalisée (m2) reste INTÉGRALE")
        assertFalse(reduced.contains("a150 = 150"), "le corps de m1 est effacé")
        assertFalse(reduced.contains("c150 = 150"), "le corps de m3 est effacé")
        for (signature in listOf("void m1()", "void m2()", "void m3()")) {
            assertTrue(reduced.contains(signature), "la signature $signature reste présente")
        }
    }

    @Test
    fun stringsAndCommentsDoNotConfuseMatcher() {
        val source = classThreeMethods(300)
        // m1 reçoit un string avec une accolade échappée et un commentaire
        // contenant une accolade : l'appariement doit les ignorer.
        val piege = source.replace(
            "void m1() {",
            "void m1() { String s = \"a{b\"; /* un commentaire avec { */",
        )
        val offset = piege.indexOf("\"target\"")
        val withTarget = piege.replace("\"here\"", "\"target\"")
        val focused = SourceFocus.focusAndMap(withTarget, withTarget.indexOf("\"target\""))
        val reduced = focused.source()
        assertTrue(reduced.contains("\"target\""), "m2 (focalisée) préservée")
        assertFalse(reduced.contains("a150 = 150"), "m1 effacée malgré les accolades parasites")
    }

    @Test
    fun offsetOutsideMethodDoesNotReduce() {
        val source = classThreeMethods(400)
        val offsetField = source.indexOf("class Gen") // niveau CLASSE, hors méthode
        val focused = SourceFocus.focusAndMap(source, offsetField)
        assertEquals(source, focused.source(), "offset hors méthode : source rendue INCHANGÉE")
    }

    @Test
    fun mapBackUnreducedSourceIsIdentity() {
        val court = "class C { void m() { int x = 1; } }\n"
        val focused = SourceFocus.focusAndMap(court, 10)
        assertEquals(10, focused.mapBack(10), "position 10 → 10 (identité sans réduction)")
        assertEquals(court.length, focused.mapBack(court.length), "fin de source → fin de source")
    }

    @Test
    fun mapBackTranslatesPositionsAfterErasedBodies() {
        val source = classThreeMethods(200)
        val offset = source.indexOf("\"here\"")
        val focused = SourceFocus.focusAndMap(source, offset)
        val reduced = focused.source()
        // Une position AVANT la première coupe est identique.
        assertEquals(source.indexOf("void m1()"), focused.mapBack(reduced.indexOf("void m1()")), "avant la première coupe : identique")
        // La signature de m3, décalée dans la réduite, restituée à SA position originale.
        val positionM3Reduced = reduced.indexOf("void m3()")
        assertEquals(source.indexOf("void m3()"), focused.mapBack(positionM3Reduced), "m3 restituée à sa position ORIGINALE")
        // La fin de la source réduite correspond à la fin originale.
        assertEquals(source.length, focused.mapBack(reduced.length), "fin réduite → fin originale")
    }

    @Test
    fun mapBackInsideInsertedTokenMapsToResumePosition() {
        val source = classThreeMethods(200)
        val offset = source.indexOf("\"here\"")
        val focused = SourceFocus.focusAndMap(source, offset)
        val reduced = focused.source()
        // Position du `}` du jeton `{}` inséré à la place du corps de m1 :
        // elle mappe sur la REPRISE (juste après le `}` du corps original de m1).
        val tokenM1 = reduced.indexOf("void m1()") + "void m1()".length + 1 // position du `{` du jeton
        val closingToken = tokenM1 + 1 // position du `}` du jeton
        val bodyOriginalM1End = source.indexOf("void m2()") - 2 // juste avant « } m2 »… recalcul ci-dessous
        val endBodyM1 = source.indexOf("}", source.indexOf("void m1()")) // premier } après l'ouverture de m1
        assertEquals(endBodyM1 + 1, focused.mapBack(closingToken), "position dans le jeton inséré → reprise (fermeture + 1)")
    }

    @Test
    fun mapBackRoundTripsTheCaretOffset() {
        val source = classThreeMethods(200)
        val offset = source.indexOf("\"here\"")
        val focused = SourceFocus.focusAndMap(source, offset)
        assertEquals(offset, focused.mapBack(focused.offset()), "l'aller-retour du caret restitue EXACTEMENT l'offset original")
    }
}
