package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import jo.lspxml.catalog.CataloguesPartages
import jo.lspxml.parse.ParseurXml
import jo.lspxml.resources.IndexResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests ADR 0211 (annexe D1-d de CodeIDE) — BRANCHEMENT de la session
 * XML : quand le MOTEUR possède le nourrissage
 * (`IndexRessources.nourrissageParMoteur`), `definirClasspath` NE
 * RE-BALAYE RIEN (l'index reste froid jusqu'à la publication de la
 * passe) ; hors moteur nourricier, le contrat SYNCHRONE historique
 * tient (le balayage a lieu ici et maintenant).
 */
class SessionLanguageXmlA211Test {
    @JvmField
    @Rule
    public val directoryTemporary: TemporaryFolder = TemporaryFolder()

    /** Racine source avec res/ minimal. */
    private fun rootWithRes(): File {
        val root = directoryTemporary.newFolder("src")
        val values = root.resolve("res/values").apply { mkdirs() }
        values.resolve("strings.xml").writeText(
            "<resources><string name=\"app_nom\">CodeIDE</string></resources>",
        )
        return root
    }

    private fun classpathXml(roots: List<File>): ClasspathXml =
        ClasspathXml(
            directoryPlateforme = null,
            rootsSources = roots,
            viewNames = null,
            rootsAar = emptyList(),
        )

    /** Session sur index + catalogues NEUFS (miroir de la construction moteur). */
    private fun sessionNeuve(): Triple<SessionLanguageXmlImpl, IndexResources, CataloguesPartages> {
        val index = IndexResources()
        val catalogues = CataloguesPartages()
        return Triple(SessionLanguageXmlImpl(ParseurXml(), catalogues, index), index, catalogues)
    }

    @Test
    fun `contract synchrone - outside engine nourricier, definirClasspath balaye ici`() {
        val (session, index, _) = sessionNeuve()
        assertFalse(index.feedingPerEngine)
        session.definirClasspath(classpathXml(listOf(rootWithRes())))
        assertTrue("l'index est chaud après le balayage synchrone", index.isHot)
        assertEquals(listOf("app_nom"), index.namesPerType("string"))
        session.close()
    }

    @Test
    fun `branchement - engine nourricier, definirClasspath ne re-balaye nothing`() {
        val (session, index, _) = sessionNeuve()
        // Le moteur SONNE sa prise en main (passe en vol — l'index n'a
        // pas encore été nourri).
        index.sonnerFeedingEngine()
        assertTrue(index.feedingPerEngine)
        session.definirClasspath(classpathXml(listOf(rootWithRes())))
        // BRANCHEMENT : l'index est resté FROID (la passe moteur
        // nourrira) — le supplier de connexion ne paie aucun balayage.
        assertFalse("la session n'a pas balayé sous moteur nourricier", index.isHot)
        assertTrue(index.namesPerType("string").isEmpty())
        session.close()
    }

    @Test
    fun `sub-read guerit - the passe engine nourrit l index sharing`() {
        val (session, index, _) = sessionNeuve()
        index.sonnerFeedingEngine()
        val root = rootWithRes()
        session.definirClasspath(classpathXml(listOf(root)))
        assertFalse(index.isHot)
        // La passe moteur ABOUTIT (le moteur nourrit l'index PARTAGÉ) :
        // la session — qui tient le MÊME index par référence — voit les
        // ressources à la requête suivante.
        index.definir(listOf(root))
        assertTrue(index.isHot)
        assertEquals(listOf("app_nom"), index.namesPerType("string"))
        session.close()
    }
}
