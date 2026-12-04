package jo.lspxml.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests du parseur TOLÉRANT (XE1, décision X1) — chaque comportement de
 * reprise du cadrage §4.2 a sa fixture : le parseur ne lève JAMAIS, le
 * buffer à moitié tapé produit un ARBRE (pas un rejet), les erreurs
 * voyagent comme recouvrements [DocumentXml.recuperations].
 */
class ParseurXmlTest {
    private val parseur = ParseurXml()

    // ── Document sain ──────────────────────────────────────────────

    @Test
    fun `document sain — tree complet without recouvrement`() {
        val document =
            parseur.analyze(
                """<?xml version="1.0"?>
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
                    android:layout_width="match_parent">
                    <TextView android:text="@string/hello" />
                    <Button>Ok</Button>
                </LinearLayout>""",
            )
        assertEquals("LinearLayout", document.root?.name)
        assertEquals(2, document.root?.children?.size)
        assertEquals(0, document.recuperations.size)
        val textView = document.root?.children?.get(0)
        assertTrue(textView?.autoClosing == true)
        assertEquals("@string/hello", textView?.valueOf("android:text"))
        val bouton = document.root?.children?.get(1)
        assertEquals("Button", bouton?.name)
        assertNotNull(bouton?.rangeClosing)
        assertTrue(bouton?.isClosed == true)
    }

    @Test
    fun `entities decodees in all values`() {
        val document = parseur.analyze("""<a v="Tom &amp; Jerry &lt;3 &#65;" />""")
        assertEquals("Tom & Jerry <3 A", document.root?.valueOf("v"))
    }

    @Test
    fun `attributes without value and quotes simples`() {
        val document = parseur.analyze("""<root outils='x' nuage />""")
        assertEquals("x", document.root?.attribute("outils")?.value)
        assertNull(document.root?.attribute("nuage")?.value)
        assertEquals(2, document.root?.attributes?.size)
    }

    @Test
    fun `prefix and locale some attributes`() {
        val document = parseur.analyze("""<r xmlns:tools="u" android:id="@+id/x" />""")
        val xmlns = document.root?.attribute("xmlns:tools")
        assertEquals("xmlns", xmlns?.prefix)
        assertEquals("tools", xmlns?.locale)
        assertTrue(xmlns?.isXmlns == true)
        assertEquals("tools", xmlns?.prefixDeclare)
        val id = document.root?.attribute("android:id")
        assertEquals("android", id?.prefix)
        assertEquals("id", id?.locale)
    }

    @Test
    fun `parents and ancestors relies in l'tree`() {
        val document = parseur.analyze("<a><b><c/></b></a>")
        val a = document.root!!
        val b = a.children.single()
        val c = b.children.single()
        assertEquals(b, c.parent)
        assertEquals(listOf(a), b.ancestors())
        assertEquals(listOf(b, a), c.ancestors())
        // Ordre du document : b précède c.
        assertEquals(listOf<XmlElement>(b, c), a.descendants())
    }

    @Test
    fun `CDATA comments PI and DOCTYPE consommes without bruit`() {
        val document =
            parseur.analyze(
                "<r><!-- un commentaire --><![CDATA[<raw>& ]]><?pi data?>" +
                    "<!DOCTYPE r><e/></r>",
            )
        assertEquals("r", document.root?.name)
        assertEquals(1, document.root?.children?.size)
        assertEquals(0, document.recuperations.size)
    }

    @Test
    fun `text vide and without balise`() {
        assertEquals(0, parseur.analyze("").recuperations.size)
        assertNull(parseur.analyze("du texte seul").root)
        assertNull(parseur.analyze("").root)
        assertEquals(0, parseur.analyze("").roots.size)
    }

    // ── Balise non fermée ──────────────────────────────────────────

    @Test
    fun `balise non closed — diagnostic on son name`() {
        val document = parseur.analyze("<a><b></b>")
        assertEquals(1, document.recuperations.size)
        val recuperation = document.recuperations.single()
        assertEquals("xml.tagNonFermee", recuperation.code)
        // Le marqueur porte sur le NOM de la balise ouverte.
        assertEquals(document.root?.rangeName, recuperation.range)
    }

    @Test
    fun `balise en edit — none marker a hot`() {
        // Le `>` n'est pas encore tapé : l'élément existe (complétion),
        // AUCUN diagnostic ne descend SOUS LE CURSEUR (guillemet en
        // cours, balise b en édition) ; l'ANCÊTRE ouvert, lui, porte
        // son marqueur — il se dissipe à la refermeture (contrat de la
        // spec, seul l'élément en édition est exempté).
        val document = parseur.analyze("<a><b attr=\"va")
        val codes = document.recuperations.map { it.code }
        assertTrue(codes.contains("xml.tagNonFermee"))
        assertTrue(!codes.contains("xml.guillemetNonFerme"))
        val a = document.root!!
        assertEquals("a", a.name)
        val b = a.children.single()
        assertTrue(b.enEdit)
        assertEquals("va", b.valueOf("attr"))
        assertNull(b.rangeClosing)
    }

    // ── Fermantes ──────────────────────────────────────────────────

    @Test
    fun `closing orpheline — ignoree with diagnostic`() {
        val document = parseur.analyze("<a></b></a>")
        val codes = document.recuperations.map { it.code }
        assertTrue(codes.contains("xml.tagOrpheline"))
        assertEquals("a", document.root?.name)
        // L'arbre vit : la fermante parasite n'a rien cassé.
        assertTrue(document.root?.isClosed == true)
    }

    @Test
    fun `closing incoherente — intermediaires refermes implicitement`() {
        val document = parseur.analyze("<a><b><c></a>")
        val codes = document.recuperations.map { it.code }
        assertTrue(codes.contains("xml.tagFermanteIncoherente"))
        val a = document.root!!
        assertEquals("a", a.name)
        // b et c refermés IMPLICITEMENT par </a> — l'arbre est complet.
        assertEquals("b", a.children.single().name)
        assertEquals("c", a.children.single().children.single().name)
    }

    @Test
    fun `closing orpheline on stack vide`() {
        val document = parseur.analyze("</seul>")
        assertEquals(1, document.recuperations.size)
        assertEquals("xml.tagOrpheline", document.recuperations.single().code)
        assertNull(document.root)
    }

    // ── Guillemets et valeurs ──────────────────────────────────────

    @Test
    fun `quote non referme — value jusqu'au chevron following`() {
        // La valeur s'arrête au prochain `<` (le `>` de la balise est
        // englouti — la balise est cassée de toute façon), la balise
        // devient EN ÉDITION (pas de second marqueur en cascade).
        val document = parseur.analyze("<a x=\"1><b/></a>")
        val codes = document.recuperations.map { it.code }
        assertTrue(codes.contains("xml.guillemetNonFerme"))
        assertEquals("1>", document.root?.valueOf("x"))
        // L'élément suivant vit quand même dans l'arbre.
        assertTrue(document.root?.children?.single()?.name == "b")
    }

    @Test
    fun `quote en frappe a the end of text — none marker`() {
        // Fin de texte = guillemet qui VA se refermer : silence (X1,
        // aucun marqueur à chaud), l'élément existe pour la complétion.
        val document = parseur.analyze("<a x=\"va")
        assertEquals(0, document.recuperations.size)
        assertEquals("va", document.root?.valueOf("x"))
        assertTrue(document.root?.enEdit == true)
    }

    @Test
    fun `value non quotée — tolérée silencieusement`() {
        val document = parseur.analyze("<a x=1 />")
        assertEquals("1", document.root?.valueOf("x"))
        assertEquals(0, document.recuperations.size)
    }

    // ── Esperluettes ───────────────────────────────────────────────

    @Test
    fun `esperluettes brutes notees per section`() {
        val document = parseur.analyze("<r>Tom & Jerry &amp; Anna</r>")
        val sections = document.sectionsText.filter { it.esperluettes.isNotEmpty() }
        assertEquals(1, sections.size)
        // Une seule esperluette brute : celle de « Tom & Jerry ».
        assertEquals(1, sections.single().esperluettes.size)
    }

    @Test
    fun `entities numeriques and nommees valides in the text`() {
        val document = parseur.analyze("<r>&#65;&#x42;&amp;ok</r>")
        val sections = document.sectionsText.filter { it.esperluettes.isNotEmpty() }
        assertEquals(0, sections.size)
    }

    @Test
    fun `esperluette en end of frappe — notee mais non bloquante`() {
        val document = parseur.analyze("<r>a &")
        // Pas d'exception, l'esperluette seule est notée.
        assertEquals(1, document.sectionsText.count { it.esperluettes.isNotEmpty() })
    }

    // ── Racines multiples et reprise ───────────────────────────────

    @Test
    fun `roots soeurs — root first, all visible`() {
        val document = parseur.analyze("<a/><b/>")
        assertEquals(2, document.roots.size)
        assertEquals("a", document.root?.name)
        assertEquals("b", document.roots[1].name)
    }

    @Test
    fun `ranges coherentes with the source`() {
        val source = "<LinearLayout><Button /></LinearLayout>"
        val document = parseur.analyze(source)
        val root = document.root!!
        assertEquals("<LinearLayout>", source.substring(root.rangeOpening.start, root.rangeOpening.end))
        assertEquals("</LinearLayout>", source.substring(root.rangeClosing!!.start, root.rangeClosing!!.end))
        val bouton = root.children.single()
        assertEquals("<Button />", source.substring(bouton.rangeOpening.start, bouton.rangeOpening.end))
        assertEquals("Button", source.substring(bouton.rangeName.start, bouton.rangeName.end))
    }

    @Test
    fun `tag pleinement qualifie conserve tel which`() {
        val document =
            parseur.analyze("<androidx.constraintlayout.widget.ConstraintLayout />")
        assertEquals(
            "androidx.constraintlayout.widget.ConstraintLayout",
            document.root?.name,
        )
    }

    @Test
    fun `chevron isole in the text — conserve without diagnostic`() {
        val document = parseur.analyze("<r>1 < 2</r>")
        // Conservatoire X4 : le `<` isolé est hors périmètre XE1.
        assertEquals(0, document.recuperations.size)
        assertEquals("r", document.root?.name)
    }

    @Test
    fun `document profond — stack entierement refermee a the end`() {
        val document = parseur.analyze("<a><b><c><d></b>")
        val codes = document.recuperations.map { it.code }
        // </b> referme implicitement c et d ; a reste ouvert → tagNonFermee.
        assertTrue(codes.contains("xml.tagFermanteIncoherente"))
        assertTrue(codes.contains("xml.tagNonFermee"))
        val a = document.root!!
        assertEquals("d", a.children.single().children.single().children.single().name)
    }
}
