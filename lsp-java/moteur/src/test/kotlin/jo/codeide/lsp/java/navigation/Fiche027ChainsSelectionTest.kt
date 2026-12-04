package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.JavaEngine
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Fiche 027 — EcjSelectionRangesTest (lot S2-b, fiche mixte) : la chaîne
 * de sélection (`selectionRange`) et la cible de formatage à la frappe
 * (`onTypeFormatting`). La chaîne doit être STRICTEMENT croissante en
 * longueur (chaque niveau contient strictement le précédent — contrat LSP
 * 3.17 pour `parent`) et couvrir l'escalade complète jeton → expression →
 * instruction → bloc → déclaration → type → unité. La cible de formatage
 * doit tomber sur la construction qui SE TERMINE au caractère tapé
 * (`}` → méthode, `;` → instruction).
 */
class Fiche027ChainsSelectionTest {

    private companion object {

        lateinit var ENGINE: JavaEngine

        val SOURCE = """
            package demo;

            public class Main {
                private int total = 0;

                public int somme(int a, int b) {
                    return a + b;
                }

                public void malIndente() {
                    int y=2;
                    return;
                }
            }
        """.trimIndent()

        fun offsetOf(word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = SOURCE.indexOf(word, position + 1) }
            return position
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            ENGINE = JavaEngine(roots = emptyList(), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — fiche ignorée")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** chaineStrictementCroissanteDepuisUneExpression — croissance stricte, sommet = unité. */
    @Test
    fun chainStrictlyCroissanteSinceAExpression() {
        // Caret au milieu du « + » de « a + b ».
        val caret = offsetOf("a + b") + 2
        val chain = ENGINE.chainsSelection("demo/Main.java", SOURCE, listOf(caret)).firstOrNull()
        assertNotNull(chain, "chaîne non vide")
        assertTrue(chain.taille >= 2, "au moins deux niveaux : ${chain.taille}")
        var previous: jo.codeide.lsp.java.diagnostics.TextRange? = null
        for (maillon in chain) {
            if (previous != null) {
                assertTrue(
                    maillon.range.startOffset <= previous.startOffset &&
                        maillon.range.endOffset >= previous.endOffset &&
                        maillon.range.endOffset - maillon.range.startOffset > previous.endOffset - previous.startOffset,
                    "chaque niveau est STRICTEMENT plus long ET contient le précédent",
                )
            }
            previous = maillon.range
        }
        val top = chain.top!!.range
        assertEquals(0, top.startOffset, "le sommet démarre à 0")
        assertEquals(SOURCE.length, top.endOffset, "le sommet couvre toute la source")
    }

    /** escaladeCompleteJusquaLaDeclaration — l'escalade traverse les niveaux attendus. */
    @Test
    fun escaladeCompleteJusquaTheDeclaration() {
        val caret = offsetOf("a + b") + 2
        val chain = ENGINE.chainsSelection("demo/Main.java", SOURCE, listOf(caret)).firstOrNull()
        assertNotNull(chain)
        val texts = chain.maillons.map { SOURCE.substring(it.range.startOffset, it.range.endOffset) }
        assertTrue(
            texts.any { it.trimStart().startsWith("return") },
            "un niveau INSTRUCTION commençant par « return » : $texts",
        )
        assertTrue(texts.any { it.contains("somme") }, "un niveau DÉCLARATION contenant « somme »")
        assertTrue(texts.any { it.contains("class Main") }, "un niveau TYPE contenant « class Main »")
    }

    /** jetonNomDuChampEtDeclarationComplete — jeton puis déclaration complète. */
    @Test
    fun tokenNameOfFieldAndDeclarationComplete() {
        val caret = offsetOf("total")
        val chain = ENGINE.chainsSelection("demo/Main.java", SOURCE, listOf(caret)).firstOrNull()
        assertNotNull(chain)
        assertTrue(chain.taille >= 2, "au moins deux niveaux : ${chain.taille}")
        // Le premier niveau est le jeton « total » EXACTEMENT.
        assertEquals("total", SOURCE.substring(chain.maillons[0].range.startOffset, chain.maillons[0].range.endOffset))
        // Le second niveau est la déclaration complète du champ.
        val second = SOURCE.substring(chain.maillons[1].range.startOffset, chain.maillons[1].range.endOffset)
        assertTrue(second.contains("private int total"), "le second niveau est la déclaration complète : « $second »")
    }

    /** offsetHorsBornesOuSourceVideChaineVide — entrées invalides : chaîne vide. */
    @Test
    fun offsetOutsideBoundsOrSourceVideChainVide() {
        val results = ENGINE.chainsSelection(
            "demo/Main.java",
            SOURCE,
            listOf(-1, SOURCE.length),
        )
        assertNull(results[0], "offset −1 → chaîne ABSENTE")
        assertNull(results[1], "offset = longueur → chaîne ABSENTE")
        assertNull(ENGINE.chainsSelection("demo/Vide.java", "", listOf(0)).firstOrNull(), "source vide → chaîne ABSENTE")
    }

    /** sourceImparsableNeProvoquePasDException — imparsable : plages bornées, pas de crash. */
    @Test
    fun sourceUnparseableNeProvoquePasDException() {
        val source = "class {{{{{"
        assertEquals(11, source.length, "la source d'imparsabilité du cahier fait 11 caractères")
        val chain = ENGINE.chainsSelection("demo/Pane.java", source, listOf(3)).firstOrNull()
        if (chain != null) {
            for (maillon in chain) {
                assertTrue(maillon.range.startOffset >= 0, "début ≥ 0")
                assertTrue(maillon.range.endOffset <= 11, "fin ≤ 11")
                assertTrue(maillon.range.startOffset < maillon.range.endOffset, "début < fin")
            }
        }
    }

    /** accoladeFermanteCibleLeBlocDeLaMethode — `}` cible le bloc de la méthode. */
    @Test
    fun braceClosingTargetTheBlocOfTheMethod() {
        // L'accolade fermante de malIndente() — la MÉTHODE entière est la cible
        // (l'en-tête porte le nom, le corps porte les instructions).
        val body = offsetOf("int y=2;")
        val endMethod = SOURCE.indexOf('}', body)
        val target = ENGINE.rangeFormattable("demo/Main.java", SOURCE, endMethod, '}')
        assertNotNull(target, "cible servie pour « } »")
        val text = SOURCE.substring(target.startOffset, target.endOffset)
        assertTrue(text.contains("int y=2;"), "la cible contient le corps mal indenté")
        assertTrue(text.contains("malIndente"), "la cible contient la méthode entière")
    }

    /** pointVirguleCibleLinstruction — `;` cible l'instruction. */
    @Test
    fun pointVirguleTargetLinstruction() {
        val point = offsetOf("int y=2;") + "int y=2".length
        val target = ENGINE.rangeFormattable("demo/Main.java", SOURCE, point, ';')
        assertNotNull(target, "cible servie pour « ; »")
        val text = SOURCE.substring(target.startOffset, target.endOffset)
        assertTrue(text.contains("int y=2;"), "la cible contient « int y=2; »")
        assertTrue(!text.contains("return"), "la cible ne déborde PAS sur l'instruction suivante")
    }

    /** caractereInattenduAucuneCible — caractère inattendu : null. */
    @Test
    fun caractereInattenduNoneTarget() {
        val point = offsetOf("int y=2;") + "int y=2".length
        // Un « ; » à l'offset avec déclencheur demandé « } ».
        assertNull(ENGINE.rangeFormattable("demo/Main.java", SOURCE, point, '}'), "le caractère à l'offset doit ÊTRE le déclencheur")
        // Déclencheur hors liste.
        assertNull(ENGINE.rangeFormattable("demo/Main.java", SOURCE, point, 'x'), "déclencheur non supporté")
    }
}
