package jo.lspxml.rules

import jo.lspxml.api.ViewNamesXml
import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests des règles XE4 — MANIFEST (package, composants nommés) et
 * BALISE INCONNUE (couture conservatrice X4 : catalogue + vue de noms
 * TOUS d'accord).
 */
class ReglesXe4Test {
    private val parseur = ParseurXml()

    private fun manifest(source: String) = parseur.analyze(source)

    // ── Manifest ───────────────────────────────────────────────────

    @Test
    fun `manifest moderne without package — silence (v01344, AGP 8+)`() {
        val diagnostics =
            ReglesManifest.diagnose(manifest("<manifest><application/></manifest>"))
        // v0.134.4 : manifestSansPackage retiré (faux positif AGP 8+ —
        // l'attribut package est INTERDIT dans un manifest moderne).
        assertTrue(diagnostics.isEmpty())
    }

    @Test
    fun `manifest with package — silence also (attribute toléré)`() {
        val diagnostics =
            ReglesManifest.diagnose(
                manifest("<manifest package=\"com.exemple\"><application/></manifest>"),
            )
        assertTrue(diagnostics.isEmpty())
    }

    @Test
    fun `composant without android name — error, known — silence`() {
        val source =
            "<manifest package=\"p\"><application>" +
                "<activity android:name=\".Ok\"/>" +
                "<activity/>" +
                "<service android:name=\".S\"/>" +
                "<service/>" +
                "<provider/>" +
                "</application></manifest>"
        val diagnostics = ReglesManifest.diagnose(manifest(source))
        assertEquals(
            3,
            diagnostics.count { it.code == "xml.composantSansNom" },
        )
    }

    @Test
    fun `outside manifest — all règles ne s'appliquent pas`() {
        // La règle ne voit que les racines <manifest> (le genre est
        // déjà déduit de l'URI par l'appelant).
        val diagnostics =
            ReglesManifest.diagnose(manifest("<activity/>"))
        assertTrue(diagnostics.isEmpty())
    }

    // ── Balise inconnue (couture X4) ───────────────────────────────

    /** Vue de noms factice : ne connaît que « MonBouton ». */
    private class ViewNamesFake(private val connues: Set<String>) : ViewNamesXml {
        override fun namesCommencantPer(prefix: String, limit: Int): List<String> =
            connues.filter { it.endsWith(".$prefix") || it == prefix }
    }

    @Test
    fun `balise unknown — catalog and view d'accord`() {
        val catalog =
            CatalogFixture.withBalises(setOf("TextView", "Button", "LinearLayout"))
        val view = ViewNamesFake(emptySet())
        val document = parseur.analyze("<LinearLayout><TextVie/></LinearLayout>")
        val diagnostics = ReglesTagUnknown.diagnose(document, catalog, view)
        assertEquals(listOf("xml.tagInconnu"), diagnostics.map { it.code })
        // TextVie est bien le NOM visé.
        assertEquals("TextVie", document.root?.children?.single()?.name)
    }

    @Test
    fun `balise of catalog — silence`() {
        val catalog = CatalogFixture.withBalises(setOf("TextView", "LinearLayout"))
        val view = ViewNamesFake(emptySet())
        val document = parseur.analyze("<LinearLayout><TextView/></LinearLayout>")
        assertTrue(ReglesTagUnknown.diagnose(document, catalog, view).isEmpty())
    }

    @Test
    fun `balise of CLASSPATH (view of names) — silence`() {
        val catalog = CatalogFixture.withBalises(setOf("TextView", "LinearLayout"))
        val view = ViewNamesFake(setOf("com.exemple.MonBouton"))
        val document = parseur.analyze("<LinearLayout><MonBouton/></LinearLayout>")
        assertTrue(ReglesTagUnknown.diagnose(document, catalog, view).isEmpty())
    }

    @Test
    fun `guard X4 — catalog or view absents = silence total`() {
        val catalog = CatalogFixture.withBalises(setOf("TextView"))
        val document = parseur.analyze("<LinearLayout><TextVie/></LinearLayout>")
        assertTrue(ReglesTagUnknown.diagnose(document, null, null).isEmpty())
        val view = ViewNamesFake(emptySet())
        assertTrue(ReglesTagUnknown.diagnose(document, null, view).isEmpty())
        assertTrue(ReglesTagUnknown.diagnose(document, catalog, null).isEmpty())
    }

    @Test
    fun `balises speciales and qualifiees — never signalees`() {
        val catalog = CatalogFixture.withBalises(setOf("TextView"))
        val view = ViewNamesFake(emptySet())
        val document =
            parseur.analyze("<merge><include layout=\"@layout/x\"/><androidx.Foo/></merge>")
        assertTrue(ReglesTagUnknown.diagnose(document, catalog, view).isEmpty())
    }
}

/** Mini-catalogue à la volée (widgets + un styleable). */
internal object CatalogFixture {
    fun withBalises(balises: Set<String>): jo.lspxml.catalog.CatalogPlateforme? {
        val directory =
            java.io.File(
                System.getProperty("java.io.tmpdir"),
                "fixture-catalogue-${System.nanoTime()}",
            ).apply { mkdirs() }
        directory.resolve("data").apply { mkdirs() }
            .resolve("widgets.txt")
            .writeText(
                balises.joinToString("\n") { name ->
                    "Wandroid.widget.$name android.view.View java.lang.Object"
                },
            )
        directory.resolve("data/res/values").apply { mkdirs() }
            .resolve("attrs.xml")
            .writeText("<resources><declare-styleable name=\"View\"/></resources>")
        return jo.lspxml.catalog.CatalogPlateforme.load(directory)
    }
}
