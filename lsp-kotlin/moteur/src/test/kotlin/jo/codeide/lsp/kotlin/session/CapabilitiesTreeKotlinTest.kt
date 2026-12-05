// CodeIDE — tests des capacités ARBRE (module :kotlin, vague V-I1 — ADR
// 0136 étape B.2 : linkedEditingRange, documentColor, onTypeFormatting).
// Code NEUF jjoblab (clean-room — comportements : la paire appariée
// couvre le caret ; les couleurs hexadécimales Android 6/8 chiffres ; la
// ré-indentation bornée à la ligne ; documents inconnus/fermés = vides).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * La vague V-I1 — les TROIS capacités arbre (ADR 0136 étape B.2, avant le
 * palier 2) : les plages liées des délimiteurs appariés, les couleurs
 * littérales, la ré-indentation à la frappe.
 */
class CapabilitiesTreeKotlinTest {

    /** Une session directe (sans classpath — les capacités arbre n'en dépendent pas). */
    private fun session(): SessionLanguageKotlinDocuments =
        (KotlinLanguageEngineService.unique as KotlinLanguageEngineCore).createSession()
            as SessionLanguageKotlinDocuments

    // ── linkedEditingRange ──────────────────────────────────────────────

    /** La paire `(`…`)` couvrant le caret se rend, l'ouvrant comme le fermant. */
    @Test
    fun `range-liee---pair-of-parentheses-appariees`() {
        val session = session()
        try {
            val text = "fun demo() {\n  calculer(1, 2)\n}\n"
            session.open("file:///lie.kt", text)
            val opening = text.indexOf('(')
            val closing = text.indexOf(')')
            val onOpening = session.rangesLiees("file:///lie.kt", opening + 1)
            assertNotNull(onOpening, "le caret sur l'ouvrant rend la paire")
            assertEquals(opening, onOpening.rangeOpening.start, "la plage ouvrante est exacte")
            assertEquals(closing, onOpening.rangeClosing.start, "la plage fermante est appariée")
            val onClosing = session.rangesLiees("file:///lie.kt", closing)
            assertNotNull(onClosing, "le caret sur le fermant rend la paire")
            assertEquals(opening, onClosing.rangeOpening.start, "le caret sur le fermant rend la MÊME paire")
        } finally {
            session.close()
        }
    }

    /** Les chevrons ne s'apparient QUE dans une liste d'arguments de TYPE. */
    @Test
    fun `range-liee---chevrons-some-arguments-of-type-()-never-all-comparaisons`() {
        val session = session()
        try {
            val text = "val xs: List<Int> = emptyList()\nval b = 1 < 2\n"
            session.open("file:///chevrons.kt", text)
            val lt = text.indexOf('<')
            val gt = text.indexOf('>')
            val pair = session.rangesLiees("file:///chevrons.kt", lt)
            assertNotNull(pair, "le chevron OUVRANT d'une liste de type rend la paire")
            assertEquals(gt, pair.rangeClosing.start, "le chevron fermant apparié")
            // Le `<` de la COMPARAISON n'apparie rien (jamais de paire inventée).
            val comparaison = text.lastIndexOf('<')
            assertNull(
                session.rangesLiees("file:///chevrons.kt", comparaison),
                "un chevron de comparaison n'apparie RIEN",
            )
        } finally {
            session.close()
        }
    }

    /** Hors délimiteur : `null` honnête (un identifiant n'est pas un délimiteur). */
    @Test
    fun `range-liee---outside-delimiteur-null-honest`() {
        val session = session()
        try {
            val text = "fun demo() { calculer(1) }\n"
            session.open("file:///hors.kt", text)
            assertNull(
                session.rangesLiees("file:///hors.kt", text.indexOf("demo")),
                "un caret sur un identifiant ne rend aucune paire",
            )
            assertNull(session.rangesLiees("file:///inconnu.kt", 0), "un document inconnu rend null")
        } finally {
            session.close()
        }
    }

    // ── documentColor ───────────────────────────────────────────────────

    /** Les littéraux hexadécimaux Android 8 chiffres rendent RGBA exact. */
    @Test
    fun `couleurs---hexadecimal-8-digits-argb-exact`() {
        val session = session()
        try {
            val text = "val primaire = 0xFF1A73E8\nval secondaire = 0x1A73E8\nval pasCouleur = 0xFFF\n"
            session.open("file:///couleurs.kt", text)
            val couleurs = session.couleursDocument("file:///couleurs.kt")
            assertEquals(2, couleurs.size, "les littéraux 8 et 6 chiffres seulement (0xFFF exclu)")
            val argb = couleurs[0]
            assertEquals(text.indexOf("0xFF1A73E8"), argb.range.start, "la plage du littéral 8 chiffres")
            assertEquals(1.0, argb.alpha, 1e-9, "alpha FF = 1.0")
            assertEquals(0x1A / 255.0, argb.rouge, 1e-9, "rouge 1A")
            assertEquals(0x73 / 255.0, argb.vert, 1e-9, "vert 73")
            assertEquals(0xE8 / 255.0, argb.bleu, 1e-9, "bleu E8")
            val rgb = couleurs[1]
            assertEquals(1.0, rgb.alpha, 1e-9, "6 chiffres = OPAQUE (alpha FF implicite)")
            assertEquals(0x1A / 255.0, rgb.rouge, 1e-9, "le premier canal est le ROUGE en 6 chiffres")
        } finally {
            session.close()
        }
    }

    /** Sans littéral de la bonne largeur : liste vide (jamais une couleur inventée). */
    @Test
    fun `couleurs---without-hexadecimal-list-vide`() {
        val session = session()
        try {
            session.open("file:///sans.kt", "val x = 42\nval y = \"0xFF1A73E8\"\n")
            assertTrue(session.couleursDocument("file:///sans.kt").isEmpty(), "un décimal et une CHAÎNE ne sont pas des couleurs")
            assertTrue(session.couleursDocument("file:///inconnu.kt").isEmpty(), "document inconnu = vide")
        } finally {
            session.close()
        }
    }

    // ── onTypeFormatting ────────────────────────────────────────────────

    /** La frappe `\n` après une ouverture nette indente la nouvelle ligne. */
    @Test
    fun `frappe-result-line---indent-of-l-opening-nette`() {
        val session = session()
        try {
            val text = "fun demo() {\n"
            session.open("file:///frappe.kt", text)
            val edits = session.onTypeFormatting("file:///frappe.kt", text.length, '\n', 2)
            assertEquals(1, edits.size, "une seule édition (le blanc de tête)")
            assertEquals("  ", edits.single().text, "deux espaces par ouverture nette de la ligne précédente")
            assertEquals(text.length, edits.single().range.start, "l'édition vise la NOUVELLE ligne (vide)")
        } finally {
            session.close()
        }
    }

    /** La frappe `}` aligne l'accolade sur la ligne de son OUVRANT apparié. */
    @Test
    fun `frappe-brace-closing---alignement-on-l-opening`() {
        val session = session()
        try {
            val text = "fun demo() {\n    calculer(1)\n}\n"
            session.open("file:///aligne.kt", text)
            // Le caret sur l'accolade fermante de la 3e ligne (indent 0 déjà juste).
            val fermente = text.lastIndexOf('}')
            val juste = session.onTypeFormatting("file:///aligne.kt", fermente + 1, '}', 2)
            assertTrue(juste.isEmpty(), "une ligne déjà alignée ne reçoit AUCUNE édition")
            // Ligne trop indentée : l'édition ramène le blanc de tête à 0.
            val mauvais = "fun demo() {\n    calculer(1)\n        }\n"
            session.modifier("file:///aligne.kt", mauvais)
            val fermenteMauvais = mauvais.lastIndexOf('}')
            val edits = session.onTypeFormatting("file:///aligne.kt", fermenteMauvais + 1, '}', 2)
            assertEquals(1, edits.size, "une édition du blanc de tête")
            assertEquals("", edits.single().text, "l'accolade s'aligne sur la colonne 0 de son ouvrant")
        } finally {
            session.close()
        }
    }

    /** Une frappe non gérée (autre caractère) : liste vide honnête. */
    @Test
    fun `frappe-other-caractere---list-vide`() {
        val session = session()
        try {
            session.open("file:///autre.kt", "val x = 1;")
            assertTrue(
                session.onTypeFormatting("file:///autre.kt", 10, ';', 2).isEmpty(),
                "un point-virgule ne déclenche RIEN",
            )
            assertTrue(
                session.onTypeFormatting("file:///inconnu.kt", 0, '\n', 2).isEmpty(),
                "document inconnu = vide",
            )
        } finally {
            session.close()
        }
    }
}
