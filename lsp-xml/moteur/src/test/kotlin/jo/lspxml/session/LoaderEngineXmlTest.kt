package jo.lspxml.session

import jo.lspxml.api.ServiceEngineLanguageXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contrat de pack du moteur XML (XE1, miroir ChargeurMoteurKotlinTest) —
 * le descripteur `jo/lspxml/pack/version.properties` fait PARTIE du
 * contrat : un moteur qui y recourt (repli « inconnue ») est un bug de
 * packaging, le test échoue explicitement.
 */
class LoaderEngineXmlTest {
    @Test
    fun `ServiceLoader resolve the engine unique`() {
        val engine = ServiceEngineLanguageXml.unique()
        assertEquals("jo.codeide.lsp.xml", engine.identifiant)
    }

    @Test
    fun `the descriptor of pack is complet — pas of fallback unknown`() {
        val engine = ServiceEngineLanguageXml.unique()
        assertEquals("jo.codeide.lsp.xml", engine.identifiant)
        assertTrue(
            "version de pack lisible : « ${engine.version} »",
            engine.version != "inconnue",
        )
        assertTrue(
            "version minimale d'app lisible : « ${engine.versionMinimaleApp} »",
            engine.versionMinimaleApp != "inconnue",
        )
    }

    @Test
    fun `analyserSource — the same parseur que the session`() {
        val engine = ServiceEngineLanguageXml.unique()
        val document = engine.analyzeSource("<a><b/></a>")
        assertEquals("a", document.root?.name)
        assertEquals("b", document.root?.children?.single()?.name)
    }

    @Test
    fun `creerSession — sessions distinctes, states confines`() {
        val engine = ServiceEngineLanguageXml.unique()
        val first = engine.createSession()
        val second = engine.createSession()
        first.openDocument("file:///a.xml", "<a/>")
        assertEquals(1, first.nombreDocuments)
        assertEquals(0, second.nombreDocuments)
        first.close()
        // La seconde vit sa vie (confitement par session).
        second.openDocument("file:///b.xml", "<b/>")
        assertEquals(1, second.nombreDocuments)
        second.close()
    }
}
