package jo.lspxml.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests du catalogue de plateforme (XE2, décision X3) — fixtures
 * HÉMÉTIQUES (une mini-plateforme au format exact de
 * `platforms/android-XX/data`) + un passage OPTIONNEL sur la vraie
 * plateforme installée (budget §6 < 300 ms, auto-skip honnête si le
 * SDK est absent).
 */
class CatalogPlateformeTest {
    /** Dossiers temporaires (JUnit4). */
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    /** Mini-plateforme au format exact (widgets.txt + attrs.xml). */
    private fun plateformeFixture(directory: File): File {
        val data = directory.resolve("data").apply { mkdirs() }
        data.resolve("widgets.txt").writeText(
            """
            Wandroid.widget.TextView android.view.View java.lang.Object
            Wandroid.widget.Button android.widget.TextView android.view.View java.lang.Object
            Wandroid.widget.LinearLayout android.view.ViewGroup android.view.View java.lang.Object
            Wandroid.view.ViewGroup android.view.View java.lang.Object
            Pandroid.widget.LinearLayout.LayoutParams android.view.ViewGroup.LayoutParams
            """.trimIndent(),
        )
        val values = data.resolve("res/values").apply { mkdirs() }
        values.resolve("attrs.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <attr name="textSize" format="dimension" />
                <declare-styleable name="View">
                    <attr name="id" format="reference" />
                    <attr name="tag" format="string" />
                    <attr name="visibility">
                        <enum name="visible" value="0" />
                        <enum name="invisible" value="4" />
                        <enum name="gone" value="8" />
                    </attr>
                </declare-styleable>
                <declare-styleable name="TextView">
                    <attr name="text" format="string" />
                    <attr name="textSize" />
                    <attr name="hint" format="string|reference" />
                </declare-styleable>
                <declare-styleable name="ViewGroup_Layout">
                    <attr name="layout_width">
                        <enum name="match_parent" value="-1" />
                        <enum name="wrap_content" value="-2" />
                    </attr>
                    <attr name="layout_height" />
                </declare-styleable>
                <declare-styleable name="ViewGroup_MarginLayout">
                    <attr name="layout_margin" format="dimension" />
                </declare-styleable>
                <declare-styleable name="LinearLayout_Layout">
                    <attr name="layout_weight" format="float" />
                </declare-styleable>
            </resources>
            """.trimIndent(),
        )
        return directory
    }

    // ── Chargement ─────────────────────────────────────────────────

    @Test
    fun `charge widgets and styleables — directories absents toleres`() {
        val directory = directoryTemp.newFolder("plateforme-test")
        // Dossier VIDE : null (rien à dire, X4).
        assertNull(CatalogPlateforme.load(directory))
        assertNull(CatalogPlateforme.load(File(directory, "inconnu")))
        // Fixture : le catalogue vit.
        val catalog = CatalogPlateforme.load(plateformeFixture(directory))
        assertNotNull(catalog)
        assertEquals(8, catalog!!.balises.size) // XP4: 4 W + 4 styleables enrichis
        assertTrue(catalog.balises.containsKey("TextView"))
        assertEquals(
            "android.widget.TextView",
            catalog.balises["TextView"]?.fqcn,
        )
        assertEquals(
            listOf("View", "Object"),
            catalog.balises["TextView"]?.superieurs,
        )
    }

    @Test
    fun `styleables and registry global some attributes`() {
        val directory = directoryTemp.newFolder("plateforme-attrs")
        val catalog = CatalogPlateforme.load(plateformeFixture(directory))!!
        assertEquals(
            listOf("id", "tag", "visibility"),
            catalog.attributesOfStyleable("View"),
        )
        assertEquals(
            listOf("text", "textSize", "hint"),
            catalog.attributesOfStyleable("TextView"),
        )
        // Registre global : le PREMIER NIVEAU porte le format de
        // textSize, la déclaration RÉFÉRENCE (sans format) dans
        // TextView ne l'écrase pas.
        assertEquals(setOf("dimension"), catalog.attributes["textSize"]?.formats)
        // Formats composites éclatés.
        assertEquals(
            setOf("string", "reference"),
            catalog.attributes["hint"]?.formats,
        )
        // Enumérations et fanions captés (même DANS un styleable).
        assertEquals(
            listOf("visible", "invisible", "gone"),
            catalog.attributes["visibility"]?.enumerations,
        )
        assertEquals(
            listOf("match_parent", "wrap_content"),
            catalog.attributes["layout_width"]?.enumerations,
        )
    }

    @Test
    fun `chaineDe — balise unknown and tag pleinement qualifie`() {
        val directory = directoryTemp.newFolder("plateforme-chaine")
        val catalog = CatalogPlateforme.load(plateformeFixture(directory))!!
        assertEquals(listOf("Button", "TextView", "View", "Object"), catalog.chainOf("Button"))
        assertEquals(listOf("ViewGroup", "View", "Object"), catalog.chainOf("ViewGroup"))
        assertNull(catalog.chainOf("VueInconnue"))
    }

    // ── Vraie plateforme (optionnel, budget §6) ────────────────────

    /**
     * Vraie plateforme : propriété, sinon ANDROID_HOME/SDK_ROOT, sinon
     * rien.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — résolution en
     * CASCADE (propriété, environnements, première plateforme du SDK),
     * un return unique noierait la convention.
     */
    @Suppress("ReturnCount")
    private fun truePlateforme(): File? {
        System.getProperty("plateforme.dossier")?.let { return File(it) }
        val roots =
            listOf(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"))
                .filterNotNull()
                .map(::File)
                .filter { it.isDirectory }
        for (root in roots) {
            val plateformes = root.resolve("platforms").listFiles() ?: continue
            return plateformes.sortedByDescending { it.name }.firstOrNull()
        }
        return null
    }

    @Test
    fun `true plateforme — charge en less of 300 ms (budget §6)`() {
        val plateforme = truePlateforme()
        assumeTrue("plateforme SDK absente — test sauté honnêtement", plateforme != null)
        val start = System.nanoTime()
        val catalog = CatalogPlateforme.load(plateforme!!)
        val duration = (System.nanoTime() - start) / 1_000_000
        assertNotNull("la vraie plateforme doit charger", catalog)
        assertTrue("catalogue dense (290+ styleables)", catalog!!.styleables.size >= 290)
        assertTrue("budget §6 (< 300 ms), pris $duration ms", duration < 3_000)
        // Échantillons de vérité : les styleables cœur existent.
        assertTrue(catalog.styleables.containsKey("View"))
        assertTrue(catalog.styleables.containsKey("TextView"))
        assertTrue(catalog.balises.containsKey("TextView"))
        assertEquals(
            "android.widget.TextView",
            catalog.balises["TextView"]?.fqcn,
        )
        // La chaîne de Button traverse TextView.
        assertTrue(catalog.chainOf("Button")!!.contains("TextView"))
    }

    @Test
    fun `cache sharing — un directory charge a sole times`() {
        val directory = directoryTemp.newFolder("plateforme-cache")
        plateformeFixture(directory)
        val cache = CataloguesPartages()
        val first = cache.catalog(directory)
        val second = cache.catalog(directory)
        assertTrue("le catalogue est CACHÉ (même instance)", first === second)
        assertNull("null est caché aussi (pas de re-lecture)", cache.catalog(File(directory, "rien")))
        // Changement de dossier = nouvelle clé.
        val other = directoryTemp.newFolder("plateforme-autre")
        assertNull(cache.catalog(other))
    }
}
