package jo.lspxml.session

import jo.lspxml.api.KindHighlightingXml
import jo.lspxml.api.ServiceEngineLanguageXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests du FORMATAGE DE PLAGE, de l'ÉDITION LIÉE des balises et des
 * CHAÎNES DE SÉLECTION XML (lot L3 du plan 1.3.0) — par le SPI
 * (chemin de production D6), moteur RÉEL.
 *
 * Le cœur éprouvé : le bornage (les éditions de plage restent DANS la
 * plage ; le contenu n'est jamais réécrit), la liaison honnête (le nom
 * d'ouvrante ↔ fermante du MÊME élément, jamais d'auto-fermante) et
 * la croissance STRICTE des chaînes de sélection jusqu'au fichier.
 */
class FormattingRangeSelectionXmlTest {
    /** Décalage du PREMIER caractère de [occurrence] dans [texte]. */
    private fun offsetOf(
        text: String,
        occurrence: String,
        numero: Int = 0,
    ): Int {
        var index = -1
        repeat(numero + 1) {
            index = text.indexOf(occurrence, index + 1)
        }
        return index
    }

    private fun sessionNeuve() = ServiceEngineLanguageXml.unique().createSession()

    // ── Formatage de plage ───────────────────────────────────────────

    @Test
    fun `range - only all lines qui intersectent the range bougent`() {
        val text =
            "<a>\n" +
                "<b/>\n" +
                "<c>\n" +
                "<d/>\n" +
                "</c>\n" +
                "</a>\n"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        // Plage = les lignes de <c>…</c> (la ligne de <d/> est DANS la
        // plage : elle vit entre les bornes).
        val startRange = offsetOf(text, "<c>")
        val endRange = offsetOf(text, "</a>")
        val edits = session.formatter("fixture://x.xml", startRange, endRange, 4)
        // La ligne de <b/> (hors plage) ne reçoit AUCUNE édition ; les
        // éditions restent DANS la plage.
        assertTrue(edits.isNotEmpty())
        assertTrue(edits.all { it.start >= startRange && it.end <= endRange })
        // Les TROIS lignes de la plage se ré-indentent : <c> et </c> à
        // 1 niveau, <d/> (enfant) à 2 niveaux.
        assertEquals(
            listOf(offsetOf(text, "<c>"), offsetOf(text, "<d/>"), offsetOf(text, "</c>")),
            edits.map { it.start },
        )
        assertEquals(listOf("    ", "        ", "    "), edits.map { it.text })
        session.close()
    }

    @Test
    fun `range - document broken or range vide, list VIDE`() {
        val session = sessionNeuve()
        session.openDocument("fixture://casse.xml", "<a>\n<b>\n")
        assertTrue(session.formatter("fixture://casse.xml", 0, 10, 4).isEmpty())
        // Plage vide : rien à servir.
        session.openDocument("fixture://ok.xml", "<a>\n<b/>\n</a>\n")
        assertTrue(session.formatter("fixture://ok.xml", 5, 5, 4).isEmpty())
        // Document inconnu : vide, jamais d'exception.
        assertTrue(session.formatter("fixture://inconnu.xml", 0, 10, 4).isEmpty())
        session.close()
    }

    // ── Édition liée ─────────────────────────────────────────────────

    @Test
    fun `edit liee - opening and closing of same element, closing comprise`() {
        val text = "<linear><bouton texte=\"Ok\"/></linear>"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        // Curseur sur le NOM de l'ouvrante de <linear>.
        val onOpening = session.rangesLiees("fixture://x.xml", offsetOf(text, "linear"))
        assertEquals(offsetOf(text, "linear"), onOpening?.opening?.start)
        assertEquals(offsetOf(text, "</linear>") + 2, onOpening?.closing?.start)
        // Curseur sur le nom de la FERMANTE : mêmes plages liées.
        val onClosing = session.rangesLiees("fixture://x.xml", offsetOf(text, "</linear>") + 3)
        assertEquals(onOpening, onClosing)
        session.close()
    }

    @Test
    fun `edit liee - outside name, auto-closing or unknown, null`() {
        val text = "<linear><bouton texte=\"Ok\"/></linear>"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        // L'auto-fermante <bouton/> n'a PAS de fermante : aucune liaison.
        assertNull(session.rangesLiees("fixture://x.xml", offsetOf(text, "bouton")))
        // Le nom d'ATTRIBUT n'est pas une balise : aucune liaison.
        assertNull(session.rangesLiees("fixture://x.xml", offsetOf(text, "texte")))
        // Document inconnu : null, jamais d'exception.
        assertNull(session.rangesLiees("fixture://inconnu.xml", 0))
        session.close()
    }

    // ── Chaînes de sélection ─────────────────────────────────────────

    @Test
    fun `selection - chain strictly croissante of l_attribut au file`() {
        val text = "<linear><bouton texte=\"Ok\"/></linear>"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        val chains = session.selections("fixture://x.xml", listOf(offsetOf(text, "texte")))
        assertEquals(1, chains.size)
        val ranges = chains.single().ranges
        // Le maillon le plus profond : le NOM de l'attribut (la chaîne
        // entière est décroissante du profond au fichier).
        assertTrue("plages=$ranges", ranges.first().start == offsetOf(text, "texte"))
        // Le FICHIER ENTIER ferme la chaîne.
        assertEquals(0, ranges.last().start)
        assertEquals(text.length, ranges.last().end)
        // STRICTEMENT croissant (chaque maillon contient le précédent).
        ranges.zipWithNext { current, following ->
            assertTrue(
                "maillons non croissants : $ranges",
                following.start <= current.start && following.end >= current.end,
            )
        }
        // <linear> couvre TOUT le document : ses frontières fusionnent
        // avec le maillon fichier (une expansion sans effet n'est pas
        // un maillon). Les niveaux restants : bouton (8..28) puis
        // l'attribut texte (16..21).
        assertEquals(3, ranges.size)
        assertEquals(
            listOf(
                offsetOf(text, "texte") to offsetOf(text, "texte") + "texte".length,
                offsetOf(text, "<bouton") to offsetOf(text, "/>") + 2,
                0 to text.length,
            ),
            ranges.map { it.start to it.end },
        )
        session.close()
    }

    @Test
    fun `selection - outside tree file sole, order conserve, unknown vide`() {
        val text = "<a><b/></a>"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        val chains = session.selections("fixture://x.xml", listOf(0, text.length + 5))
        assertEquals(2, chains.size)
        // Hors arbre : la chaîne du FICHIER SEUL.
        assertEquals(1, chains[1].ranges.size)
        assertEquals(0, chains[1].ranges.single().start)
        assertEquals(text.length, chains[1].ranges.single().end)
        // Document inconnu : liste VIDE, jamais d'exception.
        assertTrue(session.selections("fixture://inconnu.xml", listOf(0)).isEmpty())
        session.close()
    }
}
