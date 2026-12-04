package jo.codeide.lsp.kotlin.parse

import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fiche 012 — ParseurKotlinTest : tests du harnais sur des sources
 * représentatives (l'autre moitié de la suite de parité K1 : la fiche 010
 * balaye le dépôt entier, ces fixtures épinglent des formes précises,
 * jeton par jeton).
 */
class Fiche012ParseurKotlinTest {

    private val parseur = ParseurKotlin()

    /** Fixture valide complète : la plupart des formes de premier niveau. */
    private val fixtureValid: String = """
        package demo.parse

        import java.util.ArrayList
        import kotlin.math.PI as constante

        /**
         * Documentation de la classe.
         */
        class Exemple(
            val identifiant: Int,
            var libelle: String = "défaut",
        ) {
            private val cache = ArrayList<String>()

            fun calculer(facteur: Int): Double {
                val rayon = identifiant * facteur
                return 2.0 * constante * rayon
            }

            val descriptif: String
                get() = "Exemple ${'$'}identifiant: ${'$'}libelle"
        }

        fun utilitaire(exemple: Exemple): String = exemple.descriptif.trim()
    """.trimIndent() + "\n"

    @Test
    fun `file-vide---tree-root-KT_FILE-without-error`() {
        val result = parseur.analysis("")
        // Vocabulaire amont : le nœud racine d'un fichier est enregistré
        // « kotlin.FILE » (KtNodeTypes.KT_FILE du KMP — la fiche porte le
        // nom historique KT_FILE du monde PSI ; même nœud, nom fidèle amont).
        assertEquals("kotlin.FILE", result.kindRoot, "la racine d'un fichier vide est le nœud fichier")
        assertEquals(0, result.nombreMarkersError, "un fichier vide n'a aucun marqueur d'erreur")
    }

    @Test
    fun `accessors-non-whitespace---text-of-token-exact`() {
        val result = parseur.analysis("val compteur = 42\n")
        val texts = result.tokensNonBlancs.map { it.text }
        assertEquals(
            listOf("val", "compteur", "=", "42"),
            texts,
            "le texte de chaque jeton non blanc est exact (blancs et commentaires exclus)",
        )
        assertEquals(
            "compteur",
            result.tokensNonBlancs.first { it.kind == "IDENTIFIER" }.text,
            "le genre IDENTIFIER porte le texte exact de l'identifiant",
        )
    }

    @Test
    fun `file-valid-complet---none-marker-d'error`() {
        val result = parseur.analysis(fixtureValid)
        assertEquals(
            0,
            result.nombreMarkersError,
            "une source valide et complète ne produit aucun marqueur d'erreur",
        )
        assertEquals("kotlin.FILE", result.kindRoot)
        assertTrue(result.nombreProductions > 40, "l'arbre d'une fixture complète est riche")
    }

    @Test
    fun `brace-missing---tree-built-and-error-marked`() {
        val source = """
            class Demo {
                fun f() {
                    val x = 1
            }
        """.trimIndent() + "\n"
        val result = parseur.analysis(source)
        assertEquals("kotlin.FILE", result.kindRoot, "l'arbre est construit malgré l'accolade manquante")
        assertTrue(
            result.nombreMarkersError > 0,
            "l'accolade manquante est MARQUÉE en erreur dans l'arbre (elle ne lève pas)",
        )
    }

    @Test
    fun `text-tronque-en-plein-identifiant---parse-without-lever`() {
        val complet = "fun calculInteressant(x: Int): Int = x + 1\n"
        val tronque = complet.substring(0, "fun calculInteres".length)
        val result = parseur.analysis(tronque)
        assertEquals("kotlin.FILE", result.kindRoot, "le texte tronqué en plein identifiant se parse")
    }

    @Test
    fun `chain-non-closed---parse-without-lever`() {
        // La fiche n'exige QUE le sans-lever (tolérance d'édition) : la
        // grammaire amont est tolérante sur la chaîne non fermée — le jeton
        // est émis, l'arbre est construit, RIEN ne lève.
        val result = parseur.analysis("val message = \"jamais fermé\n")
        assertEquals("kotlin.FILE", result.kindRoot, "la chaîne non fermée se parse sans lever")
    }

    @Test
    fun `script-kts---directives-autorisees-en-root`() {
        val script = """
            @file:Suppress("unused")

            import java.io.File

            println(File(".").absolutePath)

            val configuration = mapOf("cle" to 1)
        """.trimIndent() + "\n"
        // En mode script, la grammaire enveloppe le tout d'un nœud SCRIPT
        // sous la racine fichier (amont : parseScript marque file puis
        // script) — les directives et instructions de premier niveau y
        // sont acceptées SANS marqueur d'erreur. Constat honnête : la
        // grammaire KMP est tolérante — ces mêmes instructions ne sont pas
        // marquées non plus en mode fichier (le rejet des instructions en
        // racine de fichier relève de la sémantique du compilateur, pas de
        // la couche grammaticale) : le présent test épingle ce que le cahier
        // exige — l'acceptation SILENCIEUSE en mode script.
        val result = parseur.analysis(script, script = true)
        assertEquals("kotlin.FILE", result.kindRoot, "la racine reste le nœud fichier (SCRIPT est un enfant)")
        assertEquals(
            0,
            result.nombreMarkersError,
            "les directives et instructions de premier niveau sont autorisées en racine d'un script",
        )
        assertTrue(
            result.nombreProductions > 10,
            "l'arbre du script est construit (directives et instructions analysées)",
        )
    }

    @Test
    fun `determinisme---two-analyses-of-same-text-donnent-the-same-digeste`() {
        val first = parseur.analysis(fixtureValid)
        val second = parseur.analysis(fixtureValid)
        assertEquals(
            first.digesteStructurel,
            second.digesteStructurel,
            "deux analyses du même texte donnent le même digeste structurel",
        )
        assertNotEquals(
            first.digesteStructurel,
            parseur.analysis(fixtureValid.replace("val cache", "var cache")).digesteStructurel,
            "un changement de FORME (val → var change le genre du jeton) déplace le digeste",
        )
    }

    @Test
    fun `positions---offsets-of-tokens-in-the-text-source`() {
        val source = "val aire = 3.14 * rayon\n"
        val result = parseur.analysis(source)
        for (token in result.tokensNonBlancs) {
            assertTrue(
                token.start >= 0 && token.end <= source.length && token.start < token.end,
                "offsets hors bornes : [$token.debut, $token.fin) pour « ${token.text} »",
            )
            assertEquals(
                token.text,
                source.substring(token.start, token.end),
                "l'offset du jeton « ${token.kind} » pointe son texte exact dans le source",
            )
        }
        val identifiant = result.tokensNonBlancs.first { it.text == "rayon" }
        assertEquals(source.indexOf("rayon"), identifiant.start, "l'offset de « rayon » est sa position réelle")
    }
}
