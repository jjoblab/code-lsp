package jo.lspxml.session

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.rules.KindDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests SESSION du genre DRAWABLE/MENU (XE5) — complétion par URI,
 * extension des règles xmlns/ids aux nouveaux genres, quick-fix
 * xmlns sur une racine drawable.
 */
class SessionXe5Test {
    private val uriDrawable = "file:///projets/app/src/main/res/drawable/fond.xml"
    private val uriMenu = "file:///projets/app/src/main/res/menu/principal.xml"

    private fun session(): SessionLanguageXmlImpl = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())

    @Test
    fun `kind — uris drawables and menus, qualifiers compris`() {
        assertEquals(KindDocument.DRAWABLE, KindDocument.sinceUri("file:///a/res/drawable/f.xml"))
        assertEquals(KindDocument.DRAWABLE, KindDocument.sinceUri("file:///a/res/drawable-v24/f.xml"))
        assertEquals(KindDocument.MENU, KindDocument.sinceUri("file:///a/res/menu/main.xml"))
        // XP12 : res/xml est un genre PROPRE désormais — le silence
        // AUTRE se vérifie sur un dir toujours inconnu.
        assertEquals(KindDocument.OTHER, KindDocument.sinceUri("file:///a/res/truc/inconnu.xml"))
        assertEquals(KindDocument.LAYOUT, KindDocument.sinceUri("file:///a/res/layout-land/main.xml"))
    }

    @Test
    fun `kind — manifest a the root d un container composite (XP13, v01344)`() {
        // Un manifest AAR à la racine du conteneur (sans slash de tête
        // après !/) : avant v0.134.4 il retombait AUTRE (règles
        // génériques seules).
        assertEquals(KindDocument.MANIFEST, KindDocument.sinceUri("jar:file:///b/x.aar!/AndroidManifest.xml"))
        // Le manifest complet d'un projet reste MANIFEST.
        assertEquals(KindDocument.MANIFEST, KindDocument.sinceUri("file:///a/app/src/main/AndroidManifest.xml"))
    }

    @Test
    fun `completion drawable — root au prefix, children selon the parent`() {
        val session = session()
        session.openDocument(uriDrawable, "<shape><")
        // Racine : le préfixe « shape » ne laisse que shape.
        session.modifierDocument(uriDrawable, "<shape")
        assertEquals(listOf("shape"), session.completion(uriDrawable, 6).map { it.label })
        // Enfant de shape : les six balises de forme.
        session.modifierDocument(uriDrawable, "<shape><")
        val labels = session.completion(uriDrawable, 8).map { it.label }
        assertTrue(
            labels.containsAll(listOf("corners", "gradient", "solid", "stroke", "padding", "size")),
        )
    }

    @Test
    fun `completion drawable — attributes per balise and enumerations`() {
        val session = session()
        val source =
            "<shape xmlns:android=\"http://schemas.android.com/apk/res/android\"><stroke "
        session.openDocument(uriDrawable, source)
        val labels = session.completion(uriDrawable, source.length).map { it.label }
        assertTrue(labels.containsAll(listOf("android:width", "android:color", "android:dashWidth")))
        // Énumération de la forme.
        val sourceForme = "<shape android:shape=\""
        session.modifierDocument(uriDrawable, sourceForme)
        val values = session.completion(uriDrawable, sourceForme.length).map { it.label }
        assertTrue(values.containsAll(listOf("rectangle", "oval", "line", "ring")))
    }

    @Test
    fun `completion menu — attributes d item and fanions showAsAction`() {
        val session = session()
        val source = "<menu><item android:showAsAction=\""
        session.openDocument(uriMenu, source)
        val attributions = "<menu><item "
        val attributes = session.completion(uriMenu, attributions.length).map { it.label }
        assertTrue(attributes.contains("android:showAsAction"))
        assertTrue(attributes.contains("app:showAsAction"))
        val fanions = session.completion(uriMenu, source.length).map { it.label }
        assertTrue(fanions.containsAll(listOf("never", "ifRoom", "always", "withText")))
    }

    @Test
    fun `completion — uri outside kinds previewables, silence`() {
        val session = session()
        val uri = "file:///a/res/truc/inconnu.xml"
        session.openDocument(uri, "<inconnu attri")
        assertTrue(session.completion(uri, 14).isEmpty())
    }

    @Test
    fun `diagnostics drawable — xmlns missing signale, quick-fix available`() {
        val session = session()
        session.openDocument(
            uriDrawable,
            "<shape android:shape=\"rectangle\"><solid android:color=\"#fff\"/></shape>",
        )
        val diagnostics = session.diagnostics(uriDrawable)
        assertTrue(diagnostics.any { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID })
        // Le quick-fix d'insertion xmlns vit au DÉBUT du nom de racine.
        val diagnostic = diagnostics.first { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID }
        assertTrue(session.quickfixes(uriDrawable, diagnostic.start).isNotEmpty())
    }

    @Test
    fun `diagnostics drawable — xmlns declare, silence some regles of kind`() {
        val session = session()
        session.openDocument(
            uriDrawable,
            "<shape xmlns:android=\"http://schemas.android.com/apk/res/android\" " +
                "android:shape=\"rectangle\"><solid android:color=\"#fff\"/></shape>",
        )
        assertTrue(
            session.diagnostics(uriDrawable)
                .none { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID },
        )
    }

    @Test
    fun `diagnostics menu — id duplicated signale`() {
        val session = session()
        session.openDocument(
            uriMenu,
            "<menu xmlns:android=\"http://schemas.android.com/apk/res/android\">" +
                "<item android:id=\"@+id/action\"/>" +
                "<item android:id=\"@+id/action\"/>" +
                "</menu>",
        )
        assertTrue(
            session.diagnostics(uriMenu).any { it.code == CodesDiagnosticsXml.ID_DUPLICATED },
        )
    }
}
