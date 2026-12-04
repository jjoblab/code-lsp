package jo.codeide.lsp.java.bench

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * FormatEchange — tests du format d'échange du banc de parité croisé
 * (étage T, ADR 0016) : aller-retour corpus/résultats (marqueur « ¦ »,
 * échappements, non-ASCII), grammaire REFUSIVE (clé inconnue, contenu
 * résiduel, entrée tronquée = échec bruyant, jamais de silence).
 */
class FormatExchangeTest {

    /** Aller-retour corpus : le marqueur de caret et les sauts de ligne survivent. */
    @Test
    fun `aller result corpus with marker and results line`() {
        val corpus = CorpusRaw(
            positions = listOf(
                PositionBrute("membre-longueur", "return s.le¦"),
                PositionBrute(
                    "source-multiple-lignes",
                    "package demo;\n\npublic class Main {\n    void m() {\n        return \"a\\\"b\".le¦\n    }\n}\n",
                ),
            ),
            succession = listOf(PositionBrute("frappe-0", "return s.¦")),
        )
        val relu = FormatExchange.lireCorpus(FormatExchange.writeCorpus(corpus))
        assertEquals(corpus, relu)
    }

    /** Aller-retour résultats : l'ORDRE des libellés est l'information de parité. */
    @Test
    fun `aller result results conserve l order`() {
        val results = listOf(
            ResultPosition("membre-z-champ", listOf("zAdd", "zCount")),
            ResultPosition("nom-locale-domine", listOf("abd", "abc", "abstract")),
            ResultPosition("vide", emptyList()),
        )
        val relu = FormatExchange.lireResults(FormatExchange.writeResults(results))
        assertEquals(results, relu)
    }

    /** La sortie est ASCII PURE (le marqueur « ¦ » part en \u00a6) : transportable par n'importe quel charset. */
    @Test
    fun `output ascii pure per escape unicode`() {
        val corpus = CorpusRaw(
            listOf(PositionBrute("case-ROUGE", "case RO¦")),
            emptyList(),
        )
        val text = FormatExchange.writeCorpus(corpus)
        assertTrue(text.chars().allMatch { it in 0x20..0x7E || it == '\n'.code || it == '\t'.code })
        assertEquals(corpus, FormatExchange.lireCorpus(text))
    }

    /** Clé inconnue = rejet (dérive de format = échec bruyant). */
    @Test
    fun `key unknown rejetee`() {
        assertFailsWith<IllegalArgumentException> {
            FormatExchange.lireCorpus("{ \"positions\": [], \"succession\": [], \"extra\": 1 }")
        }
    }

    /** Contenu résiduel après la racine = rejet. */
    @Test
    fun `contenu residual rejete`() {
        val text = FormatExchange.writeResults(listOf(ResultPosition("a", listOf("b"))))
        assertFailsWith<IllegalArgumentException> {
            FormatExchange.lireResults(text + "débris")
        }
    }

    /** Chaîne non fermée = rejet avec position (fichier corrompu). */
    @Test
    fun `chain tronquee rejetee`() {
        assertFailsWith<IllegalArgumentException> {
            FormatExchange.lireCorpus("{ \"positions\": [ { \"nom\": \"a")
        }
    }

    /** Les échappements JSON usuels passent à l'aller-retour. */
    @Test
    fun `escapes usuels preserves`() {
        val source = "a\\\\b \"c\" d\te\nf"
        val corpus = CorpusRaw(listOf(PositionBrute("x", source)), emptyList())
        assertEquals(source, FormatExchange.lireCorpus(FormatExchange.writeCorpus(corpus)).positions[0].source)
    }
}
