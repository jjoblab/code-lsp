package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.KindHighlightingXml
import jo.lspxml.api.ServiceEngineLanguageXml
import jo.lspxml.api.XmlLanguageSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests des RÉFÉRENCES et du SURLIGNAGE d'occurrences XML (lot L3 du
 * plan 1.3.0) — par le SPI (chemin de production D6), moteur RÉEL,
 * montage projet : fichier `values` DÉCLARANT sur disque (l'index des
 * ressources le prouve) + documents OUVERTS (le bornage du balayage).
 *
 * Le cœur éprouvé : la MÊME preuve que le renommage borné — ce que
 * l'index ne prouve pas n'apparaît pas ; la référence framework
 * (`@android:…`) ne rend RIEN ; le surlignage distingue la DÉCLARANTE
 * `@+id` (écriture) des références (lectures) dans le document courant.
 */
class ReferencesXmlTest {
    /** Dossier temporaire du projet (racines des ressources). */
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    /** Décalage du PREMIER caractère de [occurrence] dans [texte]. */
    private fun offsetOf(
        text: String,
        occurrence: String,
        numero: Int = 0,
    ): Int {
        var index = -1
        repeat(numero + 1) {
            index = text.indexOf(occurrence, index + 1)
        }
        return index
    }

    /**
     * Session dont l'index connaît [fichiers] (racines sources du
     * classpath — le scan des ressources y lit les fichiers fermés).
     */
    private fun sessionWithRoots(vararg files: Pair<String, String>): XmlLanguageSession {
        // Contrat d'index : le `res/` vit DANS la racine livrée
        // (racine/res/values/… — miroir du montage IndexRessourcesTest).
        val root = directoryTemp.newFolder("src${System.nanoTime()}")
        for ((path, contenu) in files) {
            val file = File(root.resolve("res"), path)
            file.parentFile.mkdirs()
            file.writeText(contenu)
        }
        val session = ServiceEngineLanguageXml.unique().createSession()
        session.definirClasspath(
            ClasspathXml(directoryPlateforme = null, rootsSources = listOf(root), viewNames = null),
        )
        return session
    }

    @Test
    fun `references d'un string - declaration of l'index then usages some documents opened`() {
        val strings =
            """
            <resources>
                <string name="app_nom">CodeIDE</string>
            </resources>
            """.trimIndent()
        val layout =
            """
            <LinearLayout>
                <TextView text="@string/app_nom" />
                <Button text="@string/app_nom" />
                <TextView text="@string/autre" />
            </LinearLayout>
            """.trimIndent()
        val session = sessionWithRoots("values/strings.xml" to strings, "layout/main.xml" to layout)
        session.openDocument("fixture://main.xml", layout)
        val references =
            session.references("fixture://main.xml", offsetOf(layout, "app_nom"), includeDeclaration = true)
        // La DÉCLARATION (fichier values, disque) en tête, puis les
        // DEUX usages du document ouvert ; l'autre string n'apparaît pas.
        assertEquals(3, references.size)
        val declaration = references.first()
        assertTrue(declaration.uri.endsWith("strings.xml"))
        assertEquals(offsetOf(strings, "app_nom"), declaration.start)
        assertTrue(references.drop(1).all { it.uri == "fixture://main.xml" })
        // Les usages portent la plage du SEGMENT NOM (après « @string/ »).
        assertEquals(
            listOf(
                offsetOf(layout, "@string/app_nom") + "@string/".length,
                offsetOf(layout, "@string/app_nom", 1) + "@string/".length,
            ),
            references.drop(1).map { it.start },
        )
        // Sans la déclaration : les deux usages seulement.
        assertEquals(
            2,
            session.references("fixture://main.xml", offsetOf(layout, "app_nom"), includeDeclaration = false).size,
        )
        session.close()
    }

    @Test
    fun `references d'un id declare @+id - declaring en write, usages en read`() {
        val layout =
            """
            <LinearLayout>
                <Button id="@+id/valider" />
                <Button id="@id/valider" />
            </LinearLayout>
            """.trimIndent()
        val session = sessionWithRoots("layout/main.xml" to layout)
        session.openDocument("fixture://main.xml", layout)
        // Curseur sur la DÉCLARANTE `@+id/valider`.
        val highlights = session.highlightsDocument("fixture://main.xml", offsetOf(layout, "valider"))
        assertEquals(2, highlights.size)
        // La déclarante en ÉCRITURE, la référence en LECTURE.
        assertEquals(KindHighlightingXml.WRITE, highlights.first().kind)
        assertEquals(KindHighlightingXml.READ, highlights.last().kind)
        assertEquals(offsetOf(layout, "valider"), highlights.first().start)
        assertEquals(offsetOf(layout, "valider", 1), highlights.last().start)
        session.close()
    }

    @Test
    fun `references framework and inconnues - vide, never devine`() {
        val layout =
            """
            <LinearLayout id="@android:id/texte">
                <Button text="@string/absente" />
            </LinearLayout>
            """.trimIndent()
        val session = sessionWithRoots("layout/main.xml" to layout)
        session.openDocument("fixture://main.xml", layout)
        // Référence framework : ressource SYSTÈME, jamais servie.
        val uriMain = "fixture://main.xml"
        assertTrue(
            session.references(uriMain, offsetOf(layout, "id/texte"), includeDeclaration = true).isEmpty(),
        )
        assertTrue(
            session.highlightsDocument("fixture://main.xml", offsetOf(layout, "id/texte")).isEmpty(),
        )
        // Curseur hors ressource : vide.
        assertTrue(
            session.references(uriMain, offsetOf(layout, "LinearLayout"), includeDeclaration = true).isEmpty(),
        )
        // Document inconnu : vide, jamais d'exception.
        assertTrue(session.references("fixture://inconnu.xml", 0, includeDeclaration = true).isEmpty())
        session.close()
    }
}
