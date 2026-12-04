package jo.lspxml.completion

import jo.lspxml.context.Context
import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests de la complétion du genre MENU (XE5) — hiérarchie menu →
 * item/group → sous-menu, attributs par balise (préfixe `app:`
 * AppCompat compris), fanions `showAsAction`, énumérations.
 */
class CompletionMenusXmlTest {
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
    fun `balises — menu sole en root`() {
        val source = "<m"
        val labels = CompletionMenusXml.balises(contextBalise(source, source.length)).map { it.label }
        assertEquals(listOf("menu"), labels)
    }

    @Test
    fun `balises — item and group sub menu`() {
        val source = "<menu><"
        val labels = CompletionMenusXml.balises(contextBalise(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("item", "group")))
        assertTrue(!labels.contains("menu"))
    }

    @Test
    fun `balises — item sole sub group, sub-menu in un item`() {
        val source = "<menu><group><"
        val labels = CompletionMenusXml.balises(contextBalise(source, source.length)).map { it.label }
        assertEquals(listOf("item"), labels)
        val sourceSub = "<menu><item android:id=\"@+id/a\"><"
        val labelsSub =
            CompletionMenusXml.balises(contextBalise(sourceSub, sourceSub.length)).map { it.label }
        assertEquals(listOf("menu"), labelsSub)
    }

    @Test
    fun `attributes — item gate the trinité id title icon then showAsAction`() {
        val source = "<menu><item "
        val proposals = CompletionMenusXml.attributes(contextAttribute(source, source.length))
        val labels = proposals.map { it.label }
        assertTrue(labels.take(3).containsAll(listOf("android:id", "android:title", "android:icon")))
        assertTrue(labels.contains("android:showAsAction"))
        assertTrue(labels.contains("app:showAsAction"))
        assertTrue(labels.contains("android:orderInCategory"))
        assertTrue(labels.contains("android:actionLayout"))
    }

    @Test
    fun `attributes — group gate checkableBehavior`() {
        val source = "<menu><group "
        val labels = CompletionMenusXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(labels.contains("android:checkableBehavior"))
        assertTrue(!labels.contains("android:title"))
    }

    @Test
    fun `attributes — root menu, xmlns seuls`() {
        val source = "<menu xmln"
        val labels = CompletionMenusXml.attributes(contextAttribute(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("xmlns:android", "xmlns:app", "xmlns:tools")))
        val sourceRoot = "<menu "
        assertTrue(
            CompletionMenusXml.attributes(contextAttribute(sourceRoot, sourceRoot.length)).isEmpty(),
        )
    }

    @Test
    fun `attributes — balise unknown, silence`() {
        val source = "<menu><inconnu "
        assertTrue(CompletionMenusXml.attributes(contextAttribute(source, source.length)).isEmpty())
    }

    @Test
    fun `values — showAsAction en fanions combinables`() {
        val source = "<menu><item android:showAsAction=\""
        val proposals = CompletionMenusXml.values(contextValue(source, source.length))
        val labels = proposals.map { it.label }
        assertTrue(labels.containsAll(listOf("never", "ifRoom", "always", "withText", "collapseActionView")))
        assertEquals(jo.lspxml.api.KindCompletionXml.VALUE_FANION, proposals.first().kind)
    }

    @Test
    fun `values — showAsAction repond au prefix app also`() {
        val source = "<menu><item app:showAsAction=\"if"
        val labels = CompletionMenusXml.values(contextValue(source, source.length)).map { it.label }
        assertEquals(listOf("ifRoom"), labels)
    }

    @Test
    fun `values — menuCategory and checkableBehavior en enums`() {
        val source = "<menu><item android:menuCategory=\""
        val labels = CompletionMenusXml.values(contextValue(source, source.length)).map { it.label }
        assertTrue(labels.containsAll(listOf("container", "system", "secondary", "alternative")))
        val sourceGroupe = "<menu><group android:checkableBehavior=\""
        val labelsGroupe =
            CompletionMenusXml.values(contextValue(sourceGroupe, sourceGroupe.length)).map { it.label }
        assertTrue(labelsGroupe.containsAll(listOf("none", "all", "single")))
    }

    @Test
    fun `values — attribute unknown, silence`() {
        val source = "<menu><item android:title=\""
        assertTrue(CompletionMenusXml.values(contextValue(source, source.length)).isEmpty())
    }
}
