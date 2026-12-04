package jo.codeide.lsp.kotlin.documentation

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.ParseurKotlin
import jo.codeide.lsp.kotlin.parse.kt.KtClass
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration

/**
 * Fiche 007 — DocumentationKotlinTest : le moteur de KDoc du cahier
 * (hover-inlay — S2, survol riche, KDocParser vendoré) — 9
 * comportements du cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le moteur est la REPRISE voie C R8 (manifeste
 * lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3) : extraction du DOC_COMMENT
 * porté par la déclaration, rendu en texte neutre (sections libres +
 * tags). Tolérance D3 : rien ne lève.
 *
 * Chaque comportement porte le nom exact du test source (identifiant
 * de traçabilité du cahier).
 */
class Fiche007DocumentationKotlinTest {

    /** Le parseur du test (sans état). */
    private val parseur = ParseurKotlin()

    /** La première déclaration du fichier analysé, avec les commentaires du document. */
    private fun firstDeclaration(text: String): Pair<KtDeclaration, List<TokenRaw>> {
        val file = parseur.tree(text)
        return Pair(file.declarations().single(), file.node.comments)
    }

    @Test
    fun `kdoc-simple---text-free-rendered,-asteriskes-and-blancs-detaches`() {
        val (declaration, comments) =
            firstDeclaration(
                "/**\n" +
                    " * La vue de rendu.\n" +
                    " * Un paragraphe de plus.\n" +
                    " */\n" +
                    "class Rendu\n",
            )
        assertEquals(
            "La vue de rendu.\nUn paragraphe de plus.",
            DocumentationKotlin.kdocOf(declaration, comments),
        )
    }

    @Test
    fun `kdoc-with-tags---param-and-return-rendered-en-lines`() {
        val (declaration, comments) =
            firstDeclaration(
                "/**\n" +
                    " * Calcule la taille.\n" +
                    " *\n" +
                    " * @param x le nombre de colonnes\n" +
                    " * @param y la hauteur\n" +
                    " * @return le total\n" +
                    " */\n" +
                    "class Rendu(val x: Int, val y: Int) {\n" +
                    "    fun total(): Int = x + y\n" +
                    "}\n",
            )
        assertEquals(
            "Calcule la taille.\n" +
                "@param x — le nombre de colonnes\n" +
                "@param y — la hauteur\n" +
                "@return le total",
            DocumentationKotlin.kdocOf(declaration, comments),
        )
    }

    @Test
    fun `kdoc-d-un-member---function-documentée`() {
        val file = parseur.tree(
            "class A {\n" +
                "    /** Rend la taille. */\n" +
                "    fun taille(): Int = 1\n" +
                "}\n",
        )
        val classe = file.declarations().single() as KtClass
        val member = classe.members().single()
        assertEquals("Rend la taille.", DocumentationKotlin.kdocOf(member, file.node.comments))
    }

    @Test
    fun `kdoc-before-annotations---gate-quand-same-per-the-declaration`() {
        val (declaration, comments) =
            firstDeclaration(
                "/** La doc malgré l'annotation. */\n" +
                    "@Deprecated\n" +
                    "class Vieux\n",
            )
        assertEquals("La doc malgré l'annotation.", DocumentationKotlin.kdocOf(declaration, comments))
    }

    @Test
    fun `without-kdoc---null`() {
        val (declaration, comments) = firstDeclaration("class Nue\n")
        assertNull(DocumentationKotlin.kdocOf(declaration, comments))
    }

    @Test
    fun `block-comment-n-is-pas-un-kdoc---null`() {
        val (declaration, comments) =
            firstDeclaration(
                "/* un bloc, pas une doc */\n" +
                    "class A\n",
            )
        assertNull(DocumentationKotlin.kdocOf(declaration, comments))
    }

    @Test
    fun `kdoc-vide---etoiles-only,-null`() {
        val (declaration, comments) =
            firstDeclaration(
                "/**\n" +
                    " *\n" +
                    " */\n" +
                    "class A\n",
            )
        assertNull(DocumentationKotlin.kdocOf(declaration, comments))
    }

    @Test
    fun `kdoc-a-line---rendered-without-entourage`() {
        val (declaration, comments) = firstDeclaration("/** Doc tenue courte. */\nclass A\n")
        assertEquals("Doc tenue courte.", DocumentationKotlin.kdocOf(declaration, comments))
    }

    @Test
    fun `tag-without-contenu---rendered-degage-without-exception`() {
        val (declaration, comments) =
            firstDeclaration(
                "/**\n * Rend.\n * @return\n */\nclass A\n",
            )
        val rendered = DocumentationKotlin.kdocOf(declaration, comments)
        assertTrue(rendered!!.contains("@return"), "le tag nu est rendu")
        assertTrue(rendered.contains("Rend."), "le texte libre est rendu")
    }
}
