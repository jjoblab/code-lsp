package jo.lspxml.context

import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests du scanner de POSITION du curseur (XE2, §4.1 « context ») —
 * chaque ZONE a ses fixtures : balise, attribut (préfixe, après nom,
 * fin de frappe), valeur (guillemets), muet (texte, fermante,
 * commentaire) ; le scan respecte les QUOTES (un `>` dans une valeur
 * ne clôt pas la balise).
 */
class ContextCursorTest {
    private val parseur = ParseurXml()

    private fun context(
        text: String,
        offset: Int,
    ): Context = ContextCursor.analyze(text, offset, parseur.analyze(text))

    // ── Nom de balise ──────────────────────────────────────────────

    @Test
    fun `chevron nu — name of balise vide`() {
        val context = context("<LinearLayout><", 15)
        assertTrue(context is Context.NameOfBalise)
        assertEquals("", (context as Context.NameOfBalise).prefixTape)
        // Le PARENT est le conteneur ouvert (LinearLayout).
        assertEquals("LinearLayout", context.parent?.name)
    }

    @Test
    fun `name partial — préfixe tape`() {
        val context = context("<LinearLayout><TextVi", 21)
        assertTrue(context is Context.NameOfBalise)
        assertEquals("TextVi", (context as Context.NameOfBalise).prefixTape)
        assertEquals("LinearLayout", context.parent?.name)
    }

    @Test
    fun `name complet without closing — encore un name of balise`() {
        val context = context("<Button", 7)
        assertTrue(context is Context.NameOfBalise)
        assertEquals("Button", (context as Context.NameOfBalise).prefixTape)
        assertNull(context.parent)
    }

    @Test
    fun `caret juste après the name — zone attribute`() {
        val context = context("<Button", 1)
        assertTrue(context is Context.NameOfBalise)
        assertEquals("", (context as Context.NameOfBalise).prefixTape)
    }

    // ── Nom d'attribut ─────────────────────────────────────────────

    @Test
    fun `attribute partial in balise opened`() {
        val context = context("<Button andr", 12)
        assertTrue(context is Context.NameAttribute)
        assertEquals("andr", (context as Context.NameAttribute).prefixTape)
        assertEquals("Button", context.element?.name)
    }

    @Test
    fun `after the name and un blanc — zone attribute opened`() {
        val context = context("<Button ", 8)
        assertTrue(context is Context.NameAttribute)
        assertEquals("", (context as Context.NameAttribute).prefixTape)
        assertEquals("Button", context.element?.name)
    }

    @Test
    fun `attribute complet before the egale`() {
        val context = context("<Button android:layout_width=", 28)
        // Le curseur est SUR le `=` : fin de nom → zone attribut.
        assertTrue(context is Context.NameAttribute)
    }

    @Test
    fun `attribute without value en end of frappe`() {
        val context = context("<Button android:layout_width", 28)
        assertTrue(context is Context.NameAttribute)
        assertEquals("android:layout_width", (context as Context.NameAttribute).prefixTape)
    }

    // ── Valeur ─────────────────────────────────────────────────────

    @Test
    fun `value en frappe between quotes`() {
        val context = context("<Button android:layout_width='ma", 32)
        assertTrue(context is Context.Value)
        val value = context as Context.Value
        assertEquals("ma", value.prefixTape)
        assertEquals("android:layout_width", value.attribute)
        assertEquals("Button", value.element?.name)
    }

    @Test
    fun `quote opening nu — value vide`() {
        val context = context("<Button android:layout_width='", 30)
        assertTrue(context is Context.Value)
        assertEquals("", (context as Context.Value).prefixTape)
    }

    @Test
    fun `chevron in a value ne clôt pas the balise`() {
        // La première valeur porte un `>` : elle ne clôt PAS la balise —
        // le curseur lit la seconde valeur EN FRAPPE (non fermée).
        val text = "<Button android:text='a>b' android:id='x"
        val context = context(text, text.length)
        assertTrue(context is Context.Value)
        assertEquals("x", (context as Context.Value).prefixTape)
        assertEquals("android:id", context.attribute)
    }

    // ── Muet ───────────────────────────────────────────────────────

    @Test
    fun `text between balises — muet`() {
        assertTrue(context("<TextView>du te|</TextView>", 14) is Context.Muet)
    }

    @Test
    fun `balise closing — muet`() {
        assertTrue(context("<TextView></TextVi", 17) is Context.Muet)
    }

    @Test
    fun `after the closing of the balise — muet`() {
        assertTrue(context("<TextView/>", 11) is Context.Muet)
    }

    @Test
    fun `comment and PI — muets`() {
        assertTrue(context("<!-- com|", 7) is Context.Muet)
        assertTrue(context("<?xml |", 6) is Context.Muet)
    }

    @Test
    fun `document vide — muet`() {
        assertTrue(context("", 0) is Context.Muet)
    }

    // ── Parent depuis le DOM ───────────────────────────────────────

    @Test
    fun `parent profond — the container the plus internal gagne`() {
        val text = "<A><B><C></C><"
        val context = context(text, text.length)
        // C est REFERMÉ : le parent est B.
        assertEquals("B", (context as Context.NameOfBalise).parent?.name)
    }

    @Test
    fun `element en cours retrouve per the DOM`() {
        val text = "<LinearLayout><Button andr"
        val context = context(text, text.length)
        assertEquals("Button", (context as Context.NameAttribute).element?.name)
    }
}
