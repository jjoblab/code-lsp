package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests du RENOMMAGE BORNÉ (S3 — plan de stabilisation LSP §3.3) :
 * `plageRenommable` (prepareRename) et `renommage` (rename) de la
 * session XML — référence `@type/nom`, déclarante `values`, bornage
 * (documents ouverts + déclarants de l'index), honnêteté (framework,
 * ressources par fichier, sans cible).
 */
class RenameXmlTest {
    /** Dossiers temporaires (JUnit4 — plateforme fixture XE2). */
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    private val session = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())

    /** values/strings.xml déclarant `titre`, sur disque (fermé par défaut). */
    private lateinit var stringsXml: File

    private fun rootSources(): File {
        val root = directoryTemp.newFolder("src", "main")
        val values = root.resolve("res/values").apply { mkdirs() }
        stringsXml =
            values.resolve("strings.xml").apply {
                writeText(
                    "<resources>\n    <string name=\"titre\">Bonjour</string>\n</resources>",
                )
            }
        return root
    }

    private fun prepare(): String {
        val root = rootSources()
        session.definirClasspath(
            ClasspathXml(directoryPlateforme = null, rootsSources = listOf(root), viewNames = null),
        )
        return "file://" + stringsXml.absolutePath
    }

    /** Le layout de référence (curseur sur `titre` de @string/titre). */
    private fun layoutUri(text: String): Pair<String, Int> {
        val uri = "file://" + directoryTemp.root.resolve("src/main/res/layout/main.xml").absolutePath
        session.openDocument(uri, text)
        return uri to text.indexOf("@string/titre")
    }

    @Test
    fun `prepareRename on a reference project rend the range of name`() {
        prepare()
        val (uri, base) = layoutUri("<TextView android:text=\"@string/titre\"/>")
        // Curseur sur le SEGMENT nom (après le `@string/`).
        val range = session.rangeRenamable(uri, base + "@string/".length + 2)
        assertNotNull(range)
        assertEquals("titre", range!!.placeholder)
        assertEquals("titre", session.openText(uri).substring(range.range.start, range.range.end))
    }

    @Test
    fun `prepareRename on the declaring values rend the range of name`() {
        val uriDecl = prepare()
        val text = stringsXml.readText()
        session.openDocument(uriDecl, text)
        val base = text.indexOf("name=\"titre\"") + "name=\"".length
        val range = session.rangeRenamable(uriDecl, base + 1)
        assertNotNull(range)
        assertEquals("titre", range!!.placeholder)
        assertEquals("titre", text.substring(range.range.start, range.range.end))
    }

    @Test
    fun `prepareRename on a reference framework refused`() {
        prepare()
        val (uri, _) = layoutUri("<TextView android:text=\"@android:string/ok\"/>")
        val text = session.openText(uri)
        val base = text.indexOf("@android:string/ok")
        assertNull(session.rangeRenamable(uri, base + 5))
    }

    @Test
    fun `prepareRename on a resource per file refused`() {
        prepare()
        val (uri, _) = layoutUri("<include layout=\"@layout/autre\"/>")
        val text = session.openText(uri)
        val base = text.indexOf("@layout/autre")
        assertNull(session.rangeRenamable(uri, base + "@layout/".length + 1))
    }

    @Test
    fun `rename met a day declaring disk and references some opened`() {
        val uriDecl = prepare()
        val l1 = layoutUri("<TextView android:text=\"@string/titre\"/>")
        val texte2 = "<TextView android:text=\"@string/titre\" android:id=\"@+id/a\"/>"
        val uri2 = "file://" + directoryTemp.root.resolve("src/main/res/layout/second.xml").absolutePath
        session.openDocument(uri2, texte2)

        val locations = session.rename(l1.first, l1.second + "@string/".length + 1)
        assertEquals(3, locations.size)
        // DÉCLARATION d'abord — le fichier déclarant fermé (disque).
        val declaration = locations[0]
        assertEquals(uriDecl, declaration.uri)
        val textDecl = stringsXml.readText()
        assertEquals("titre", textDecl.substring(declaration.start, declaration.end))
        // RÉFÉRENCES ensuite — les deux documents ouverts.
        val urisRefs = locations.drop(1).map { it.uri }.toSet()
        assertEquals(setOf(l1.first, uri2), urisRefs)
        for (ref in locations.drop(1)) {
            assertEquals("titre", session.openText(ref.uri).substring(ref.start, ref.end))
        }
    }

    @Test
    fun `rename preferred the buffer opened of declaring`() {
        val uriDecl = prepare()
        // Le déclarant est OUVERT avec une modification non sauvegardée.
        val textVif =
            "<resources>\n    <string name=\"titre\">Vif</string>\n    <string name=\"autre\">X</string>\n</resources>"
        session.openDocument(uriDecl, textVif)
        val (uri, base) = layoutUri("<TextView android:text=\"@string/titre\"/>")
        val locations = session.rename(uri, base + "@string/".length + 1)
        // Déclaration sur le TAMPON vif (plage exacte du vif, pas du disque).
        assertEquals(uriDecl, locations[0].uri)
        assertEquals("titre", textVif.substring(locations[0].start, locations[0].end))
    }

    @Test
    fun `rename d'a declaring plus-id without values — references only`() {
        prepare()
        val texte1 = "<Button android:id=\"@+id/valider\"/>"
        val uri1 = "file://" + directoryTemp.root.resolve("src/main/res/layout/form.xml").absolutePath
        session.openDocument(uri1, texte1)
        val texte2 = "<Button android:id=\"@id/valider\"/>"
        val uri2 = "file://" + directoryTemp.root.resolve("src/main/res/layout/confirm.xml").absolutePath
        session.openDocument(uri2, texte2)

        val locations = session.rename(uri1, texte1.indexOf("@+id/valider") + "@+id/".length)
        assertEquals(2, locations.size)
        assertEquals(setOf(uri1, uri2), locations.map { it.uri }.toSet())
    }

    @Test
    fun `rename without target — list vide`() {
        prepare()
        val uri = "file://" + directoryTemp.root.resolve("src/main/res/layout/main.xml").absolutePath
        session.openDocument(uri, "<TextView android:text=\"pas une reference\"/>")
        assertTrue(session.rename(uri, 3).isEmpty())
    }

    @Test
    fun `rename on un document unknown or closed — list vide`() {
        prepare()
        assertTrue(session.rename("file:///inconnu.xml", 2).isEmpty())
        val (uri, _) = layoutUri("<TextView android:text=\"@string/titre\"/>")
        session.closeDocument(uri)
        assertTrue(session.rename(uri, 3).isEmpty())
    }

    /** Sondage de test : le texte vivant d'un document ouvert. */
    private fun SessionLanguageXmlImpl.openText(uri: String): String =
        textDocumentInternal(uri) ?: error("document non ouvert: $uri")
}
