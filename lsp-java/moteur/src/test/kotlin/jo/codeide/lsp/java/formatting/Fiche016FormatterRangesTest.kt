package jo.codeide.lsp.java.formatting

import jo.codeide.lsp.java.tools.applyEdits
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 016 — EcjFormatterRangeTest : les éditions de formatage de PLAGE
 * (`editionsRange`), substrat du handler LSP `textDocument/rangeFormatting`.
 *
 * Sémantique imposée par le cahier : les éditions ne touchent QUE la plage
 * demandée (l'unité entière est néanmoins parsée pour le contexte) ; elles
 * voyagent en ordre CROISSANT d'offset et sont disjointes ; source
 * imparsable → null ou no-op ; plage vide → liste vide ; plage pleine page
 * équivaut au formatage intégral.
 *
 * Le harnais du domaine éprouvait `EcjFormatter` (JDT patché) ; la
 * réécriture verrouille le miroir moteur [FormateurSource] (formateur
 * Kotlin clean-room — voir la fiche 017 pour le motif).
 */
class Fiche016FormatterRangesTest {

    private companion object {

        /** Le formateur « 17 » du cahier, style Eclipse. */
        val FORMATTER = FormatterSource("17", StyleFormatting.ECLIPSE)

        /** Classe Ex à deux méthodes volontairement mal formatées. */
        val SOURCE = """
            public class Ex {
            void a() {
            int x=1;
            }
            void b() {
            int y=2;
            }
            }
        """.trimIndent()

        /** La plage = la méthode `b` entière, de « void b() » à son accolade fermante incluse. */
        fun rangeMethodB(): Pair<Int, Int> {
            val start = SOURCE.indexOf("void b()")
            assertNotNull(start)
            val end = SOURCE.indexOf('}', SOURCE.indexOf("int y=2;")) + 1
            return start to end
        }
    }

    /** editionsConfineesALaPlage — les éditions restent dans la plage demandée. */
    @org.junit.jupiter.api.Test
    fun editsConfineesATheRange() {
        val (start, end) = rangeMethodB()
        val edits = FORMATTER.editsRange(SOURCE, start, end - start)
        assertNotNull(edits, "une source saine rend des éditions (jamais null)")
        assertTrue(edits.isNotEmpty(), "la méthode b mal formatée produit des éditions")
        for (edit in edits) {
            assertTrue(
                edit.offset >= start && edit.offset + edit.length <= end,
                "l'édition $edit doit être entièrement contenue dans [$start, $end]",
            )
        }
        val applied = applyEdits(SOURCE, edits)
        assertTrue("int x=1;" in applied, "le code hors plage contient toujours « int x=1; » inchangé")
        assertTrue("int y = 2;" in applied, "le code dans la plage contient « int y = 2; » formaté")
    }

    /** editionsTrieesCroissantesEtDisjointes — offsets strictement croissants. */
    @org.junit.jupiter.api.Test
    fun editsSortedCroissantesAndDisjointes() {
        val edits = FORMATTER.editsRange(SOURCE, 0, SOURCE.length)
        assertNotNull(edits)
        var bound = -1
        for (edit in edits) {
            assertTrue(edit.offset > bound, "offsets strictement croissants — éditions : $edits")
            assertTrue(edit.length >= 0, "longueur ≥ 0")
            assertTrue(edit.offset <= SOURCE.length, "offset ≤ longueur de la source")
            bound = edit.offset + edit.length
        }
    }

    /** plageVideListeVide — plage vide → liste vide (jamais null). */
    @org.junit.jupiter.api.Test
    fun rangeVideListVide() {
        val edits = FORMATTER.editsRange(SOURCE, 10, 0)
        assertNotNull(edits, "une plage vide rend une liste, jamais null")
        assertTrue(edits.isEmpty(), "une plage vide ne produit aucune édition")
    }

    /** sourceImparsableNeMutilleJamais — imparsable → null ou aucune édition. */
    @org.junit.jupiter.api.Test
    fun sourceUnparseableNeMutilleNever() {
        val source = "class {{{"
        val edits = FORMATTER.editsRange(source, 0, source.length)
        assertTrue(edits == null || edits.isEmpty(), "editionsRange : null ou liste vide")
        val range = FORMATTER.formatRange(source, 0, source.length)
        assertTrue(range == null || range == source, "formatRange : null ou source strictement inchangée")
    }

    /** pleinePageEquivautAuFormatDocument — pleine page ≡ format intégral. */
    @org.junit.jupiter.api.Test
    fun pleinePageEquivautAuFormatDocument() {
        val edits = FORMATTER.editsRange(SOURCE, 0, SOURCE.length)
        assertNotNull(edits)
        val applied = applyEdits(SOURCE, edits)
        assertEquals(FORMATTER.format(SOURCE), applied, "pleine page ≡ format intégral")
    }

    /** formatRangeResteCoherentAvecLesEditions — formatRange ≡ éditions appliquées. */
    @org.junit.jupiter.api.Test
    fun formatRangeResteConsistentWithAllEdits() {
        val (start, end) = rangeMethodB()
        val edits = FORMATTER.editsRange(SOURCE, start, end - start)
        assertNotNull(edits)
        val attendu = applyEdits(SOURCE, edits)
        val rendered = FORMATTER.formatRange(SOURCE, start, end - start)
        assertEquals(attendu, rendered, "formatRange rend le texte des éditions appliquées")
        assertTrue("int x=1;" in rendered!!, "hors plage intact")
        assertTrue("int y = 2;" in rendered, "plage formatée")
    }
}
