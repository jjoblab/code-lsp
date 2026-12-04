package jo.codeide.lsp.kotlin.plis

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import jo.codeide.lsp.kotlin.parse.ParseurKotlin

/**
 * Fiche 014 — PlisDocumentKotlinTest : le moteur de pliage complet du
 * cahier (folding, S2 — plan de stabilisation LSP §3.2) — 7
 * comportements du cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le moteur est la REPRISE voie C R7 (manifeste
 * lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3) : chaque corps à accolades est
 * UNE plage (de la première accolade ouvrante à la dernière fermante —
 * JAMAIS du début du nœud), le bloc d'imports entier en est un, les
 * commentaires multi-lignes aussi ; déduplication BODY/BLOCK ;
 * tolérance D3 (jamais d'exception).
 *
 * Chaque comportement porte le nom exact du test source (identifiant
 * de traçabilité du cahier).
 */
class Fiche014PlisDocumentKotlinTest {

    /** Le parseur du test (sans état). */
    private val parseur = ParseurKotlin()

    /** Les plages pliables du texte (moteur R7, chemin direct). */
    private fun rangesOf(text: String) = PlisDocumentKotlin.since(parseur.tree(text).node)

    @Test
    fun `body-of-class-and-of-functions---a-range-per-pair-d-braces`() {
        val text =
            "class Rendu {\n" +
                "    fun taille(): Int {\n" +
                "        return 1\n" +
                "    }\n" +
                "\n" +
                "    fun vide() {}\n" +
                "}\n"
        val ranges = rangesOf(text)
        // Le corps de `vide()` est MONO-LIGNE : il reste ÉMIS par le
        // moteur (l'hôte filtre) — deux blocs de fonction + la classe.
        assertEquals(3, ranges.size)
        val classe = ranges.first()
        assertEquals(text.indexOf('{'), classe.range.start, "le pli CLASSE commence à l'accolade")
        assertEquals(text.lastIndexOf('}') + 1, classe.range.end, "…et finit à la fermante")
        val taille = ranges[1]
        assertEquals(text.indexOf('{', text.indexOf("taille")), taille.range.start)
        assertEquals(text.indexOf('}', text.indexOf("return")) + 1, taille.range.end)
    }

    @Test
    fun `list-d-imports---of-first-au-last`() {
        val text =
            "package jo.essai\n" +
                "\n" +
                "import android.view.View\n" +
                "import android.view.ViewGroup\n" +
                "import android.widget.TextView\n" +
                "\n" +
                "class A\n"
        val ranges = rangesOf(text)
        val imports = ranges.first()
        assertEquals(text.indexOf("import"), imports.range.start, "début du PREMIER import")
        assertEquals(
            text.indexOf("TextView") + "TextView".length,
            imports.range.end,
            "fin du DERNIER import",
        )
    }

    @Test
    fun `comment-multi-line---KDoc-and-bloc-pliables`() {
        val text =
            "/**\n" +
                " * La doc.\n" +
                " */\n" +
                "class A {\n" +
                "    /* bloc\n" +
                "     * multi */\n" +
                "    fun f() {}\n" +
                "}\n"
        val ranges = rangesOf(text)
        val kdoc = ranges.first()
        assertEquals(0, kdoc.range.start, "le KDoc commence à 0")
        assertEquals(text.indexOf("*/") + 2, kdoc.range.end, "…et finit à son `*/`")
        // Ordre du document : le KDoc, la classe, le bloc, la fonction.
        val bloc = ranges.first { it.range.start == text.indexOf("/*", kdoc.range.end) }
        assertEquals(
            text.indexOf("multi */") + "multi */".length,
            bloc.range.end,
            "fin du bloc multi-ligne",
        )
    }

    @Test
    fun `lambda-and-when---pliés-per-braces,-pas-of-duplicate`() {
        val text =
            "fun f(v: Int): String {\n" +
                "    val g = { x: Int -> x + 1 }\n" +
                "    return when (v) {\n" +
                "        0 -> \"zero\"\n" +
                "        else -> \"autre\"\n" +
                "    }\n" +
                "}\n"
        val ranges = rangesOf(text)
        // AUCUN doublon : les paires (debut, fin) sont dédupliquées.
        assertEquals(ranges.size, ranges.distinctBy { it.range.start to it.range.end }.size)
        // Le when est plié à ses accolades (pas au mot-clé) :
        val pliWhen = ranges.last { it.range.start == text.indexOf('{', text.indexOf("when")) }
        assertEquals(
            text.indexOf('}', text.indexOf("zero")) + 1,
            pliWhen.range.end,
            "fin du when (accolades, pas le mot-clé)",
        )
        // Le lambda mono-ligne reste émis (filtre hôte) :
        assertTrue(
            ranges.any { it.range.start == text.indexOf('{', text.indexOf("val g")) },
            "le lambda est pliable",
        )
    }

    @Test
    fun `structures-of-control---if-for-while-without-duplicate-BODY-BLOCK`() {
        val text =
            "fun f(xs: List<Int>) {\n" +
                "    if (xs.isNotEmpty()) {\n" +
                "        for (x in xs) {\n" +
                "            while (x > 0) {\n" +
                "                println(x)\n" +
                "            }\n" +
                "        }\n" +
                "    }\n" +
                "}\n"
        val ranges = rangesOf(text)
        assertEquals(ranges.size, ranges.distinctBy { it.range.start to it.range.end }.size, "aucun doublon")
        // Quatre blocs distincts : f, if, for, while.
        assertEquals(4, ranges.size)
    }

    @Test
    fun `edit-en-cours---brace-closing-absente,-sub-report-without-exception`() {
        val text = "fun f() {\n    val x = 1\n"
        val ranges = rangesOf(text)
        assertTrue(ranges.isEmpty(), "sans paire d'accolades, aucun pli")
    }

    @Test
    fun `document-vide-or-mono-line---rendered-honest,-filter-host-ensuite`() {
        assertTrue(rangesOf("").isEmpty())
        // `fun f() {}` tout sur une ligne : la plage est émise (le
        // filtre mono-ligne appartient à l'hôte, qui voit les lignes).
        val ranges = rangesOf("fun f() {}")
        assertEquals(1, ranges.size)
        assertEquals(8, ranges.single().range.start, "accolade ouvrante")
        assertEquals(10, ranges.single().range.end, "après la fermante")
    }
}
