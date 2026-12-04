package jo.codeide.lsp.kotlin.format

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService

/**
 * Fiche 019 — FormateurKotlinTest : le FORMATEUR BORNÉ du cahier
 * (formatage, L2 — plan 1.3.0, `textDocument/formating` et
 * `rangeFormatting`, ADR 0202 miroir) — 9 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/, par le SPI (chemin de production
 * D6), moteur RÉEL (la REPRISE voie C R6, manifeste
 * lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3).
 *
 * Le contrat éprouvé est celui de l'honnêteté D3 : ré-indentation
 * canonique SEULE (le contenu des lignes n'est jamais réécrit),
 * intouchables préservés (jeton multi-ligne : chaîne brute,
 * commentaire de bloc, KDoc), refus sur arbre en erreur, idempotence,
 * et le formatage de plage ne touche QUE la plage demandée.
 *
 * Chaque comportement porte le nom exact du test source (identifiant
 * de traçabilité du cahier).
 */
class Fiche019FormatterKotlinTest {

    /** Une session NEUVE par comportement (moteur réel, chemin D6). */
    private fun sessionNeuve() = KotlinLanguageEngineService.unique.createSession()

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

    @Test
    fun `document-sain---ré-indentation-canonique,-lines-déjà-justes-intactes`() {
        val text =
            "fun a() {\n" +
                "val x = 1\n" +
                "    }\n"
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        val edits = session.formatting("fixture://a.kt", 4)
        // Deux éditions : +4 espaces pour le corps, retrait du blanc
        // excédentaire de l'accolade fermante (le fermant vit à la
        // profondeur de son bloc). Le contenu des lignes ne bouge pas.
        assertEquals(2, edits.size)
        val editBody = edits.single { it.text == "    " }
        assertEquals(offsetOf(text, "val x = 1"), editBody.range.start)
        assertEquals(offsetOf(text, "val x = 1"), editBody.range.end)
        val editClosing = edits.single { it.text.isEmpty() }
        assertEquals(offsetOf(text, "    }"), editClosing.range.start)
        assertEquals(offsetOf(text, "    }") + 4, editClosing.range.end)
        session.close()
    }

    @Test
    fun `idempotence---reformater-un-document-formaté-ne-change-nothing`() {
        val text =
            "fun a() {\n" +
                "    val x = 1\n" +
                "}\n"
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        assertTrue(session.formatting("fixture://a.kt", 4).isEmpty())
        session.close()
    }

    @Test
    fun `chain-brute-multi-lines---the-contenu-between-all-délimiteurs-is-inchangé`() {
        val text =
            "fun a() {\n" +
                "val s = \"\"\"\n" +
                "      contenu  mal   indenté\n" +
                "  \"\"\"\n" +
                "}\n"
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        val edits = session.formatting("fixture://a.kt", 4)
        // La chaîne brute ENTRE SES DÉLIMITEURS (inclus) est du
        // CONTENU : AUCUNE édition ne la chevauche — le blanc de tête
        // des lignes internes (y compris celui devant le délimiteur
        // fermant) est du contenu de la chaîne, jamais réécrit.
        val startChain = offsetOf(text, "\"\"\"")
        val endChain = offsetOf(text, "\"\"\"", 1) + "\"\"\"".length
        assertTrue(
            edits.none { it.range.start < endChain && it.range.end > startChain },
            "une édition traverse la chaîne brute : $edits",
        )
        // La ligne PORTEUSE (hors chaîne) est ré-indentée.
        assertTrue(edits.any { it.range.start == offsetOf(text, "val s") && it.text == "    " })
        session.close()
    }

    @Test
    fun `KDoc-and-comment-of-bloc---the-contenu-is-inchangé,-the-line-porteuse-s'indented`() {
        val text =
            "/**\n" +
                "   * doc mal indentée\n" +
                "*/\n" +
                "fun a() {\n" +
                "/* bloc\n" +
                "     mal indenté */\n" +
                "val x = 1\n" +
                "}\n"
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        val edits = session.formatting("fixture://a.kt", 4)
        // Les lignes INTERNES des jetons multi-lignes (KDoc, bloc)
        // gardent leur blanc de tête ; la ligne PORTEUSE d'un bloc
        // (le commentaire s'ouvre dessus) est du CODE — elle
        // s'indente avec son bloc. Le CONTENU des commentaires n'est
        // JAMAIS chevauché par une édition.
        val kdoc = offsetOf(text, "/**")
        val endKdoc = offsetOf(text, "*/") + 2
        val bloc = offsetOf(text, "/* bloc")
        val endBloc = offsetOf(text, "*/", 1) + 2
        assertTrue(
            edits.none { it.range.start < endKdoc && it.range.end > kdoc },
            "une édition traverse le KDoc : $edits",
        )
        assertTrue(
            edits.none { it.range.start < endBloc && it.range.end > bloc },
            "une édition traverse le commentaire de bloc : $edits",
        )
        assertEquals(
            listOf(offsetOf(text, "/* bloc"), offsetOf(text, "val x = 1")),
            edits.map { it.range.start },
        )
        assertTrue(edits.all { it.text == "    " })
        session.close()
    }

    @Test
    fun `document-en-error-of-syntax---list-d'éditions-VIDE`() {
        val session = sessionNeuve()
        session.open("fixture://a.kt", "fun a() {\nval x = (\n}\n")
        assertTrue(session.diagnostics("fixture://a.kt").isNotEmpty())
        assertTrue(session.formatting("fixture://a.kt", 4).isEmpty())
        session.close()
    }

    @Test
    fun `range---only-all-lines-qui-intersectent-the-range-bougent`() {
        val text =
            "fun un() {\n" +
                "val a = 1\n" +
                "}\n" +
                "\n" +
                "fun deux() {\n" +
                "val b = 2\n" +
                "}\n"
        val startRange = offsetOf(text, "fun deux")
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        val edits = session.formattingRange("fixture://a.kt", startRange, text.length, 4)
        // La ligne mal indentée de la première fonction (hors plage) ne
        // reçoit AUCUNE édition ; celles de la plage restent DANS la
        // plage (une édition hors plage décalerait le buffer client).
        assertTrue(edits.isNotEmpty())
        assertTrue(edits.all { it.range.start >= startRange && it.range.end <= text.length })
        assertEquals(
            listOf(offsetOf(text, "val b = 2")),
            edits.map { it.range.start },
        )
        session.close()
    }

    @Test
    fun `continuation-of-list---éléments-un-level-sub-l'opening,-closing-at-the-base`() {
        val text =
            "fun somme(\n" +
                "a: Int,\n" +
                "b: Int,\n" +
                "): Int {\n" +
                "return a + b\n" +
                "}\n"
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        val edits = session.formatting("fixture://a.kt", 4)
        // Les éléments de la liste vivent UN niveau sous l'ouvrante ;
        // la ligne qui FERME la liste revient à la base (0) — déjà
        // juste, aucune édition ; le corps de la fonction est à 1.
        assertEquals(
            listOf(offsetOf(text, "a: Int"), offsetOf(text, "b: Int"), offsetOf(text, "return a + b")),
            edits.map { it.range.start },
        )
        assertTrue(edits.all { it.text == "    " })
        session.close()
    }

    @Test
    fun `taille-d'indentation---two-spaces-per-level-on-request-of-client`() {
        val text = "fun a() {\nval x = 1\n}\n"
        val session = sessionNeuve()
        session.open("fixture://a.kt", text)
        val edits = session.formatting("fixture://a.kt", 2)
        assertEquals(listOf("  "), edits.map { it.text })
        session.close()
    }

    @Test
    fun `document-unknown-or-fermé---list-VIDE,-never-d'exception`() {
        val session = sessionNeuve()
        assertTrue(session.formatting("fixture://inconnu.kt", 4).isEmpty())
        session.open("fixture://a.kt", "fun a() {\nval x = 1\n}\n")
        session.close("fixture://a.kt")
        assertTrue(session.formatting("fixture://a.kt", 4).isEmpty())
        session.close()
    }
}
