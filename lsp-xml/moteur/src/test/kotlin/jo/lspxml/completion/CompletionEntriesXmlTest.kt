package jo.lspxml.completion

import jo.lspxml.parse.ParseurXml
import jo.lspxml.resources.IndexResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests de la complétion du genre VALUES (XE4) — entrées nommées,
 * attributs d'entrée, styles du `parent=` (projet + framework).
 */
class CompletionEntriesXmlTest {
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    private val parseur = ParseurXml()

    /** Catalogue fixture avec thèmes framework. */
    private fun catalog(): jo.lspxml.catalog.CatalogPlateforme? {
        val directory = directoryTemp.newFolder("plateforme")
        directory.resolve("data").apply { mkdirs() }
            .resolve("widgets.txt")
            .writeText("Wandroid.widget.Button android.view.View java.lang.Object\n")
        directory.resolve("data/res/values").apply { mkdirs() }
            .resolve("attrs.xml")
            .writeText("<resources><declare-styleable name=\"View\"/></resources>")
        directory.resolve("data/res/values")
            .resolve("public-final.xml")
            .writeText(
                "<resources>" +
                    "<public type=\"style\" name=\"Theme.Material\" id=\"0x1\"/>" +
                    "<public type=\"style\" name=\"Theme.Material.Light\" id=\"0x2\"/>" +
                    "</resources>",
            )
        return jo.lspxml.catalog.CatalogPlateforme.load(directory)
    }

    /** Index avec deux styles de projet. */
    private fun index(): IndexResources {
        val root = directoryTemp.newFolder("src")
        root.resolve("res/values").apply { mkdirs() }
            .resolve("styles.xml")
            .writeText(
                "<resources>" +
                    "<style name=\"Theme.App\"/>" +
                    "<style name=\"Theme.App.Sombre\"/>" +
                    "</resources>",
            )
        val index = IndexResources()
        index.definir(listOf(root))
        return index
    }

    private fun contextBalise(source: String, offset: Int) =
        jo.lspxml.context.ContextCursor.analyze(
            source,
            offset,
            parseur.analyze(source),
        ) as jo.lspxml.context.Context.NameOfBalise

    private fun contextAttribute(source: String, offset: Int) =
        jo.lspxml.context.ContextCursor.analyze(
            source,
            offset,
            parseur.analyze(source),
        ) as jo.lspxml.context.Context.NameAttribute

    private fun contextValue(source: String, offset: Int) =
        jo.lspxml.context.ContextCursor.analyze(
            source,
            offset,
            parseur.analyze(source),
        ) as jo.lspxml.context.Context.Value

    @Test
    fun `balises — entries nommees offered`() {
        val source = "<resources><st"
        val labels = CompletionEntriesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.contains("string"))
        assertTrue(labels.contains("style"))
        assertTrue(labels.contains("string-array"))
        assertTrue(!labels.contains("item"))
        assertTrue(!labels.contains("dimen"))
    }

    @Test
    fun `balises — item sub un style`() {
        val source = "<resources><style name=\"s\"><"
        val labels = CompletionEntriesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.contains("item"))
    }

    @Test
    fun `attributes — name en head, parent and translatable`() {
        val source = "<resources><string "
        val proposals = CompletionEntriesXml.attributes(contextAttribute(source, source.length))
        assertEquals("name", proposals.first().label)
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("parent"))
        assertTrue(labels.contains("translatable"))
    }

    @Test
    fun `values — parent offer styles of project then framework`() {
        val index = index()
        val catalog = catalog()
        // parent=" : styles du PROJET.
        val source = "<resources><style name=\"x\" parent=\""
        val proposals =
            CompletionEntriesXml.values(contextValue(source, source.length), catalog, index)
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("Theme.App"))
        assertTrue(labels.contains("Theme.App.Sombre"))
        // Préfixe @android:style/ : thèmes du FRAMEWORK.
        val sourceFw = "<resources><style name=\"x\" parent=\"@android:style/Theme.M"
        val labelsFw =
            CompletionEntriesXml.values(contextValue(sourceFw, sourceFw.length), catalog, index)
                .map { it.label }
        // Les deux thèmes matchent le préfixe « Theme.M ».
        assertTrue(labelsFw.contains("@android:style/Theme.Material"))
        assertTrue(labelsFw.contains("@android:style/Theme.Material.Light"))
        assertTrue(labelsFw.none { !it.startsWith("@android:style/Theme.M") })
    }

    @Test
    fun `values — outside parent, silence`() {
        val source = "<resources><string name=\"x\" translatable=\"du te"
        assertTrue(
            CompletionEntriesXml.values(
                contextValue(source, source.length),
                catalog(),
                index(),
            ).isEmpty(),
        )
    }
}
