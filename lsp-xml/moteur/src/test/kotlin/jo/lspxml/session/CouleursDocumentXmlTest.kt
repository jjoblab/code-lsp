package jo.lspxml.session

import jo.lspxml.api.ChannelsCouleurXml
import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.ServiceEngineLanguageXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests des COULEURS DE DOCUMENT XML (lot L3 du plan 1.3.0) — par le
 * SPI (chemin de production D6), moteur RÉEL, montage projet (le
 * déclarant `values` vit sur disque, l'index le prouve).
 *
 * Le cœur éprouvé : les QUATRE formes de littéraux (#RGB, #ARGB,
 * #RRGGBB, #AARRGGBB — alpha en tête), les références @color RÉSOLUES
 * par l'index (la valeur du déclarant), et l'honnêteté D3 : une
 * référence non résolue ne rend RIEN, jamais de couleur inventée.
 */
class CouleursDocumentXmlTest {
    /** Dossier temporaire du projet (racines des ressources). */
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    /** Décalage du PREMIER caractère de [occurrence] dans [texte]. */
    private fun offsetOf(
        text: String,
        occurrence: String,
    ): Int = text.indexOf(occurrence)

    private fun sessionNeuve() = ServiceEngineLanguageXml.unique().createSession()

    @Test
    fun `literals - all quatre formes, channels 0 a 1, alpha en head`() {
        val text =
            "<a fond=\"#FF0000\" " +
                "canal=\"#F0F0\" " +
                "simple=\"#ABC\" " +
                "opaque=\"#80FF00FF\" />"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        val couleurs = session.couleurs("fixture://x.xml")
        assertEquals(4, couleurs.size)
        val perFond = couleurs.associateBy { text.substring(it.start - 1, it.end) }
        // #RRGGBB : rouge pur.
        val rouge = perFond.getValue("#FF0000")
        assertEquals(1.0, rouge.rouge, 0.001)
        assertEquals(0.0, rouge.vert, 0.001)
        assertEquals(0.0, rouge.bleu, 0.001)
        assertEquals(1.0, rouge.alpha, 0.001)
        // #ARGB (canal simple) : alpha F, rouge 0, vert 0, bleu 0.
        val channel = perFond.getValue("#F0F0")
        assertEquals(1.0, channel.alpha, 0.01)
        assertEquals(0.0, channel.rouge, 0.01)
        // #RGB : ABC → canaux simples.
        val simple = perFond.getValue("#ABC")
        assertEquals(10 / 15.0, simple.rouge, 0.01)
        assertEquals(11 / 15.0, simple.vert, 0.01)
        assertEquals(12 / 15.0, simple.bleu, 0.01)
        // #AARRGGBB : alpha 0x80 en TÊTE, rouge FF.
        val translucide = perFond.getValue("#80FF00FF")
        assertEquals(0x80 / 255.0, translucide.alpha, 0.001)
        assertEquals(1.0, translucide.rouge, 0.001)
        assertEquals(0.0, translucide.vert, 0.001)
        assertEquals(1.0, translucide.bleu, 0.001)
        session.close()
    }

    @Test
    fun `reference color resolved per l index - pastille of declaring`() {
        val couleursValues =
            "<resources>" +
                "<color name=\"principal\">#00FF00</color>" +
                "</resources>"
        val root = directoryTemp.newFolder("src${System.nanoTime()}")
        File(root, "res/values/colors.xml").apply {
            parentFile.mkdirs()
            writeText(couleursValues)
        }
        val layout = "<a fond=\"@color/principal\" />"
        val session = sessionNeuve()
        session.definirClasspath(
            ClasspathXml(directoryPlateforme = null, rootsSources = listOf(root), viewNames = null),
        )
        session.openDocument("fixture://x.xml", layout)
        val couleurs = session.couleurs("fixture://x.xml")
        // La référence RÉSOLUE : pastille verte sur le SEGMENT nom.
        assertEquals(1, couleurs.size)
        val couleur = couleurs.single()
        assertEquals(offsetOf(layout, "principal"), couleur.start)
        assertEquals(0.0, couleur.rouge, 0.001)
        assertEquals(1.0, couleur.vert, 0.001)
        assertEquals(0.0, couleur.bleu, 0.001)
        session.close()
    }

    @Test
    fun `presentation - label canonique and edit, non resolved vide, unknown vide`() {
        val text = "<a fond=\"#FF8800\" autre=\"@color/absente\" />"
        val session = sessionNeuve()
        session.openDocument("fixture://x.xml", text)
        val presentations =
            session.presentationCouleur(
                "fixture://x.xml",
                offsetOf(text, "FF8800"),
                offsetOf(text, "FF8800") + "FF8800".length,
                ChannelsCouleurXml(
                    rouge = 1.0,
                    vert = 0x88 / 255.0,
                    bleu = 0.0,
                    alpha = 1.0,
                ),
            )
        // Le libellé canonique opaque + l'édition de la plage d'origine.
        assertEquals(1, presentations.size)
        assertEquals("#ff8800", presentations.single().label)
        assertEquals(offsetOf(text, "FF8800"), presentations.single().start)
        // Référence NON résolue : aucune couleur, aucune présentation.
        assertTrue(session.couleurs("fixture://x.xml").none { it.start == offsetOf(text, "absente") })
        // Document inconnu : vide, jamais d'exception.
        assertTrue(session.couleurs("fixture://inconnu.xml").isEmpty())
        session.close()
    }
}
