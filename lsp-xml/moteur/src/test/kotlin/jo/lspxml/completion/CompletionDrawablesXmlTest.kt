package jo.lspxml.completion

import jo.lspxml.context.Context
import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests de la complétion du genre DRAWABLE (XE5) — racines, enfants
 * selon le parent (X4 : parent inconnu = silence), attributs par
 * balise (parent-conscients pour `item`), xmlns en frappe,
 * énumérations.
 */
class CompletionDrawablesXmlTest {
    private val parseur = ParseurXml()

    private fun contextBalise(source: String, offset: Int): Context.NameOfBalise =
        jo.lspxml.context.ContextCursor.analyze(source, offset, parseur.analyze(source))
            as Context.NameOfBalise

    private fun contextAttribute(source: String, offset: Int): Context.NameAttribute =
        jo.lspxml.context.ContextCursor.analyze(source, offset, parseur.analyze(source))
            as Context.NameAttribute

    private fun contextValue(source: String, offset: Int): Context.Value =
        jo.lspxml.context.ContextCursor.analyze(source, offset, parseur.analyze(source))
            as Context.Value

    @Test
    fun `balises — roots offered without parent`() {
        val source = "<sha"
        val labels = CompletionDrawablesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.contains("shape"))
        // Le préfixe filtre : ni selector ni vector ne matchent « sha ».
        assertTrue(!labels.contains("selector"))
        assertTrue(!labels.contains("vector"))
    }

    @Test
    fun `balises — all all roots a prefix vide`() {
        val source = "<"
        val labels = CompletionDrawablesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.contains("shape"))
        assertTrue(labels.contains("selector"))
        assertTrue(labels.contains("layer-list"))
        assertTrue(labels.contains("ripple"))
        assertTrue(labels.contains("vector"))
        assertTrue(labels.contains("bitmap"))
        assertTrue(labels.contains("animation-list"))
    }

    @Test
    fun `balises — children of shape`() {
        val source = "<shape><"
        val labels = CompletionDrawablesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("corners", "gradient", "solid", "stroke", "padding", "size")))
        // Une racine n'est pas un enfant d'elle-même.
        assertTrue(!labels.contains("shape"))
        assertTrue(!labels.contains("item"))
    }

    @Test
    fun `balises — children of vector and of group`() {
        val source = "<vector><group><"
        val labels = CompletionDrawablesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("group", "path", "clip-path")))
        val sourceDirect = "<vector><"
        val labelsDirect =
            CompletionDrawablesXml.balises(contextBalise(sourceDirect, sourceDirect.length)).map { it.label }
        assertTrue(labelsDirect.contains("path"))
        assertTrue(!labelsDirect.contains("corners"))
    }

    @Test
    fun `balises — item sub selector`() {
        val source = "<selector><"
        val labels = CompletionDrawablesXml.balises(contextBalise(source, source.length)).map { it.label }
        assertEquals(listOf("item"), labels)
    }

    @Test
    fun `balises — parent unknown, silence (X4)`() {
        val source = "<inconnu><ca"
        assertTrue(CompletionDrawablesXml.balises(contextBalise(source, source.length)).isEmpty())
    }

    @Test
    fun `attributes — per balise (stroke)`() {
        val source = "<stroke "
        val labels = CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(
            labels.containsAll(
                listOf("android:width", "android:color", "android:dashWidth", "android:dashGap"),
            ),
        )
        assertTrue(!labels.contains("android:radius"))
    }

    @Test
    fun `attributes — name local matche the prefix (wi)`() {
        val source = "<stroke wi"
        val labels = CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertEquals(listOf("android:width"), labels)
    }

    @Test
    fun `attributes — item of selector gate all states`() {
        val source = "<selector><item "
        val labels = CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(labels.contains("android:state_pressed"))
        assertTrue(labels.contains("android:state_focused"))
        assertTrue(labels.contains("android:drawable"))
        assertTrue(!labels.contains("android:duration"))
        assertTrue(!labels.contains("android:left"))
    }

    @Test
    fun `attributes — item of layer-list gate all calques`() {
        val source = "<layer-list><item "
        val labels = CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(
            labels.containsAll(listOf("android:left", "android:top", "android:right", "android:bottom")),
        )
        assertTrue(!labels.contains("android:state_pressed"))
    }

    @Test
    fun `attributes — item d animation-list gate the duration`() {
        val source = "<animation-list><item "
        val labels = CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(labels.contains("android:duration"))
        assertTrue(!labels.contains("android:state_pressed"))
    }

    @Test
    fun `attributes — balise unknown, silence`() {
        val source = "<inconnu "
        assertTrue(CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).isEmpty())
    }

    @Test
    fun `attributes — xmlns en frappe on the root`() {
        val source = "<shape xmln"
        val labels = CompletionDrawablesXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(labels.contains("xmlns:android"))
        assertTrue(labels.contains("xmlns:tools"))
    }

    @Test
    fun `values — enum of shape`() {
        val source = "<shape android:shape=\""
        val labels = CompletionDrawablesXml.values(contextValue(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("rectangle", "oval", "line", "ring")))
    }

    @Test
    fun `values — enum filtree per prefix (r)`() {
        val source = "<shape android:shape=\"r"
        val labels = CompletionDrawablesXml.values(contextValue(source, source.length)).map { it.label }
        assertEquals(listOf("rectangle", "ring"), labels)
    }

    @Test
    fun `values — enum of type of gradient`() {
        val source = "<gradient android:type=\""
        val labels = CompletionDrawablesXml.values(contextValue(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("linear", "radial", "sweep")))
    }

    @Test
    fun `values — attribute unknown, silence`() {
        val source = "<solid android:color=\""
        assertTrue(CompletionDrawablesXml.values(contextValue(source, source.length)).isEmpty())
    }
}
