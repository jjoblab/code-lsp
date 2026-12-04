package jo.lspxml.resolution

import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.parse.TextRange
import jo.lspxml.resources.IndexResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests de la RÉSOLUTION de références (XE3, décision X5) — extraction
 * (`@type/nom`, `@+id`, `@android:`, `?attr/`), résolution (projet +
 * framework + dumb mode), survol et définitions.
 */
class ReferencesXmlTest {
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    // ── Extraction ─────────────────────────────────────────────────

    @Test
    fun `reference project — type, name and range`() {
        val reference = ReferencesXml.referenceSub("@string/hello", 8, TextRange(20, 33))!!
        assertEquals("string", reference.type)
        assertEquals("hello", reference.name)
        assertFalse(reference.framework)
        assertFalse(reference.declaring)
        assertFalse(reference.attributeStyle)
        // Plage du NOM : 20 + « @string/ ».length = 28.
        assertEquals(TextRange(28, 33), reference.rangeName)
    }

    @Test
    fun `reference declaring — at plus id`() {
        val reference = ReferencesXml.referenceSub("@+id/bouton", 10, TextRange(0, 11))!!
        assertTrue(reference.declaring)
        assertEquals("id", reference.type)
        assertEquals("bouton", reference.name)
    }

    @Test
    fun `reference framework — android two-points`() {
        val reference = ReferencesXml.referenceSub("@android:string/ok", 8, TextRange(0, 19))!!
        assertTrue(reference.framework)
        assertEquals("string", reference.type)
        assertEquals("ok", reference.name)
    }

    @Test
    fun `reference private — etoile android`() {
        val reference = ReferencesXml.referenceSub("@*android:drawable/fond", 8, TextRange(0, 23))!!
        assertTrue(reference.framework)
        assertEquals("drawable", reference.type)
    }

    @Test
    fun `attribute of style — interrogation attr`() {
        val reference = ReferencesXml.referenceSub("?attr/colorPrimary", 10, TextRange(0, 18))!!
        assertTrue(reference.attributeStyle)
        assertEquals("attr", reference.type)
        assertEquals("colorPrimary", reference.name)
        // La forme courte héritée `?colorPrimary` marche aussi.
        val courte = ReferencesXml.referenceSub("?colorPrimary", 10, TextRange(0, 13))!!
        assertEquals("attr", courte.type)
        assertEquals("colorPrimary", courte.name)
    }

    @Test
    fun `pas of reference — null`() {
        assertNull(ReferencesXml.referenceSub("match_parent", 5, TextRange(0, 12)))
        assertNull(ReferencesXml.referenceSub("@", 1, TextRange(0, 1)))
        assertNull(ReferencesXml.referenceSub("@type/", 6, TextRange(0, 6)))
    }

    // ── Résolution (couture index + catalogue) ─────────────────────

    /** Index chaud avec une string « hello ». */
    private fun indexWithHello(): IndexResources {
        val root = directoryTemp.newFolder("src")
        val values = root.resolve("res/values").apply { mkdirs() }
        values.resolve("strings.xml").writeText("<resources><string name=\"hello\">Salut</string></resources>")
        val index = IndexResources()
        index.definir(listOf(root))
        return index
    }

    /** Catalogue factice avec une ressource framework « ok ». */
    private fun catalogWithFramework(): CatalogPlateforme? =
        CatalogPlateforme.load(plateformeFramework())

    private fun plateformeFramework(): File {
        val directory = directoryTemp.newFolder("platforms/android-test")
        val data = directory.resolve("data").apply { mkdirs() }
        data.resolve("widgets.txt").writeText(
            "Wandroid.widget.Button android.widget.TextView android.view.View java.lang.Object\n",
        )
        val values = data.resolve("res/values").apply { mkdirs() }
        values.resolve("attrs.xml").writeText(
            "<resources><declare-styleable name=\"View\"><attr name=\"id\"/></declare-styleable></resources>",
        )
        values.resolve("public-final.xml").writeText(
            "<resources><public type=\"string\" name=\"ok\" id=\"0x1\"/></resources>",
        )
        return directory
    }

    @Test
    fun `resolution — project then framework, declaring never signalée`() {
        val index = indexWithHello()
        val catalog = catalogWithFramework()
        val project = ReferencesXml.referenceSub("@string/hello", 10, TextRange(0, 13))!!
        val unknown = ReferencesXml.referenceSub("@string/inconnu", 10, TextRange(0, 15))!!
        val framework = ReferencesXml.referenceSub("@android:string/ok", 10, TextRange(0, 18))!!
        val frameworkFalse = ReferencesXml.referenceSub("@android:string/absent", 10, TextRange(0, 22))!!
        val declaring = ReferencesXml.referenceSub("@+id/x", 5, TextRange(0, 6))!!
        assertTrue(ReferencesXml.isResolved(project, index, catalog))
        // Projet + framework consultés : inconnu des deux = NON résolu.
        assertFalse(ReferencesXml.isResolved(unknown, index, catalog))
        assertTrue(ReferencesXml.isResolved(framework, index, catalog))
        assertFalse(ReferencesXml.isResolved(frameworkFalse, index, catalog))
        assertTrue(ReferencesXml.isResolved(declaring, index, catalog))
    }

    @Test
    fun `dumb mode — index cold = silence, framework without catalog = silence`() {
        val cold = IndexResources()
        val unknown = ReferencesXml.referenceSub("@string/inconnu", 10, TextRange(0, 15))!!
        // Index FROID : tout est résolu (dumb mode, X4).
        assertTrue(ReferencesXml.isResolved(unknown, cold, catalogWithFramework()))
        // Catalogue SANS ressources framework : une référence framework
        // n'est JAMAIS signalée.
        val index = indexWithHello()
        val withoutPublic = ReferencesXml.isResolved(
            ReferencesXml.referenceSub("@android:string/absent", 10, TextRange(0, 22))!!,
            index,
            null,
        )
        assertTrue(withoutPublic)
    }

    @Test
    fun `hover — project with déclarant, framework, declaring`() {
        val index = indexWithHello()
        val catalog = catalogWithFramework()
        val project = ReferencesXml.referenceSub("@string/hello", 10, TextRange(0, 13))!!
        assertEquals(
            "string « hello » — projet, strings.xml",
            ReferencesXml.hover(project, index)?.value,
        )
        val framework = ReferencesXml.referenceSub("@android:string/ok", 10, TextRange(0, 18))!!
        assertEquals(
            "string « ok » — framework android",
            ReferencesXml.hover(framework, index)?.value,
        )
        val declaring = ReferencesXml.referenceSub("@+id/x", 5, TextRange(0, 6))!!
        assertEquals(
            "id « x » — déclaré ici (@+)",
            ReferencesXml.hover(declaring, index)?.value,
        )
        val unknown = ReferencesXml.referenceSub("@string/inconnu", 10, TextRange(0, 15))!!
        assertNull(ReferencesXml.hover(unknown, index))
    }

    @Test
    fun `definitions — project only, range of déclarant`() {
        val index = indexWithHello()
        val project = ReferencesXml.referenceSub("@string/hello", 10, TextRange(0, 13))!!
        val locations = ReferencesXml.definitions(project, index)
        assertEquals(1, locations.size)
        val location = locations.single()
        assertTrue(location.uri.endsWith("strings.xml"))
        assertTrue(location.uri.startsWith("file://"))
        assertTrue(location.start > 0)
        // Framework et déclarante : aucune définition locale.
        val framework = ReferencesXml.referenceSub("@android:string/ok", 10, TextRange(0, 18))!!
        assertTrue(ReferencesXml.definitions(framework, index).isEmpty())
        val declaring = ReferencesXml.referenceSub("@+id/x", 5, TextRange(0, 6))!!
        assertTrue(ReferencesXml.definitions(declaring, index).isEmpty())
    }
}
