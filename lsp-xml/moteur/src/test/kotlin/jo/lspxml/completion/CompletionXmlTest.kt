package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.context.Context
import jo.lspxml.context.ContextCursor
import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests des CONTRIBUTEURS de complétion (XE2, §4.3) — balises du
 * catalogue (fréquentes d'abord, préfixe), attributs de la chaîne de
 * classes + mise en page du PARENT + tools:, déclarations xmlns en
 * frappe. Le catalogue est la FIXTURE hermétique (patron
 * CataloguePlateformeTest).
 */
class CompletionXmlTest {
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    private val parseur = ParseurXml()

    /** Catalogue fixture (même montage que CataloguePlateformeTest). */
    private fun catalog(): CatalogPlateforme? {
        val directory = directoryTemp.newFolder("plateforme")
        val data = directory.resolve("data").apply { mkdirs() }
        data.resolve("widgets.txt").writeText(
            """
            Wandroid.widget.TextView android.view.View java.lang.Object
            Wandroid.widget.Button android.widget.TextView android.view.View java.lang.Object
            Wandroid.widget.LinearLayout android.view.ViewGroup android.view.View java.lang.Object
            Wandroid.view.ViewGroup android.view.View java.lang.Object
            """.trimIndent(),
        )
        val values = data.resolve("res/values").apply { mkdirs() }
        values.resolve("attrs.xml").writeText(
            """
            <resources>
                <declare-styleable name="View">
                    <attr name="id" format="reference" />
                    <attr name="tag" format="string" />
                </declare-styleable>
                <declare-styleable name="TextView">
                    <attr name="text" format="string" />
                </declare-styleable>
                <declare-styleable name="ViewGroup_Layout">
                    <attr name="layout_width">
                        <enum name="match_parent" value="-1" />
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
        return CatalogPlateforme.load(directory)
    }

    /** Contexte d'attribut pour un texte/élément. */
    private fun contextAttribute(
        source: String,
        offset: Int,
    ): Context.NameAttribute =
        ContextCursor.analyze(source, offset, parseur.analyze(source)) as Context.NameAttribute

    private fun contextBalise(
        source: String,
        offset: Int,
    ): Context.NameOfBalise =
        ContextCursor.analyze(source, offset, parseur.analyze(source)) as Context.NameOfBalise

    // ── Balises ────────────────────────────────────────────────────

    @Test
    fun `balises — views of catalog + spéciales, ranking fréquentes`() {
        val catalog = catalog()
        val proposals = CompletionXml.balises(contextBalise("<LinearLayout><", 15), catalog)
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("TextView"))
        assertTrue(labels.contains("Button"))
        assertTrue(labels.contains("LinearLayout"))
        assertTrue(labels.contains("merge"))
        assertTrue(labels.contains("include"))
        // Une balise du catalogue porte son FQCN en détail.
        val textView = proposals.single { it.label == "TextView" }
        assertEquals("android.widget.TextView", textView.detail)
        assertEquals(KindCompletionXml.BALISE, textView.kind)
        // Tri par la clé (croissant).
        assertTrue(proposals.map { it.textTri }.zipWithNext().all { (a, b) -> a <= b })
    }

    @Test
    fun `balises — préfixe filter`() {
        val proposals =
            CompletionXml.balises(contextBalise("<Text", 5), catalog())
        assertTrue(proposals.isNotEmpty())
        assertTrue(proposals.all { it.label.startsWith("Text") })
    }

    @Test
    fun `balises — without catalog, silence honest`() {
        assertTrue(CompletionXml.balises(contextBalise("<", 1), null).isEmpty())
    }

    // ── Attributs ──────────────────────────────────────────────────

    @Test
    fun `attributes — chain of classes + layout of parent + tools`() {
        // Button DANS LinearLayout : attrs de Button/TextView/View +
        // layout_* du PARENT (LinearLayout_Layout : layout_weight).
        val text = "<LinearLayout><Button "
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("android:text"))
        assertTrue(labels.contains("android:id"))
        assertTrue(labels.contains("android:tag"))
        assertTrue(labels.contains("android:layout_width"))
        assertTrue(labels.contains("android:layout_height"))
        assertTrue(labels.contains("android:layout_weight"))
        assertTrue(labels.contains("android:layout_margin"))
        assertTrue(labels.any { it.startsWith("tools:") })
    }

    @Test
    fun `attributes — root without parent, layout universels seuls`() {
        // TextView en RACINE : pas de parent → ViewGroup_Layout +
        // MarginLayout, SANS layout_weight ( LinearLayout_Layout).
        val text = "<TextView "
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("android:layout_width"))
        assertTrue(labels.contains("android:layout_margin"))
        assertTrue(!labels.contains("android:layout_weight"))
        assertTrue(labels.contains("android:text"))
    }

    @Test
    fun `attributes — préfixe with two-points filter l'space of names`() {
        val text = "<Button android:"
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        assertTrue(proposals.isNotEmpty())
        assertTrue(proposals.all { it.label.startsWith("android:") })
        assertTrue(!proposals.any { it.label.startsWith("tools:") })
    }

    @Test
    fun `attributes — préfixe local without two-points`() {
        // `te` → android:text (nom local), pas android:tag.
        val text = "<Button te"
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("android:text"))
        assertTrue(!labels.contains("android:tag"))
    }

    @Test
    fun `attributes — détail gate the format`() {
        val source = "<Button "
        val proposals = CompletionXml.attributes(contextAttribute(source, source.length), catalog())
        val attrText = proposals.single { it.label == "android:text" }
        assertEquals("format: string", attrText.detail)
        val layoutWidth = proposals.single { it.label == "android:layout_width" }
        assertEquals("enum: match_parent", layoutWidth.detail)
    }

    @Test
    fun `attributes — ranking id then layout then current`() {
        val text = "<LinearLayout><Button "
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        assertTrue(proposals.map { it.textTri }.zipWithNext().all { (a, b) -> a <= b })
        assertEquals("android:id", proposals.first().label)
    }

    @Test
    fun `xmlns en frappe — déclarations offered`() {
        val text = "<LinearLayout xmln"
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("xmlns:android"))
        assertTrue(labels.contains("xmlns:tools"))
        assertTrue(labels.contains("xmlns:app"))
        assertEquals(
            "http://schemas.android.com/apk/res/android",
            proposals.single { it.label == "xmlns:android" }.detail,
        )
    }

    @Test
    fun `attributes — élément unknown of catalog, View en fallback`() {
        // Vue PERSONNALISÉE inconnue : les attrs de View restent
        // proposables (toute vue Android EST une View — aapt le sait).
        val text = "<MonBouton "
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), catalog())
        val labels = proposals.map { it.label }
        assertTrue(labels.contains("android:id"))
        assertTrue(!labels.contains("android:text"))
    }

    @Test
    fun `attributes — without catalog, tools seuls`() {
        val text = "<Button "
        val proposals = CompletionXml.attributes(contextAttribute(text, text.length), null)
        assertTrue(proposals.isNotEmpty())
        assertTrue(proposals.all { it.label.startsWith("tools:") })
    }
}
