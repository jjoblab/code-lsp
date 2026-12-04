package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.parse.ParseurXml
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests SESSION du volet BIBLIOTHÈQUES (P3, racine de XP1) — les `res/`
 * des AAR de dépendances sont indexés depuis les conteneurs : une
 * référence `@style/Theme.Material3…` n'est PLUS un faux positif (la
 * gravité remonte à ERREUR légitime — ADR 0120), le survol porte le
 * détail « bibliothèque », la complétion propose styles/attrs des
 * dépendances, les définitions restent PROJET (D3 : pas de saut dans
 * une archive), un AAR corrompu redescend en AVERTISSEMENT (doute X4).
 */
class SessionP3Test {
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    private val uriLayout = "file:///projets/app/src/main/res/layout/main.xml"
    private val uriValues = "file:///projets/app/src/main/res/values/styles.xml"

    /** Layout minimal avec xmlns:android (les règles de structure taisent). */
    private fun layout(value: String): String =
        "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\" " +
            "android:text=\"$value\"/>"

    /** Session nourrie d'une racine projet (strings.xml) ET d'un AAR Material fictif. */
    private fun sessionNourrie(corrompreAar: Boolean = false): SessionLanguageXmlImpl {
        val root = directoryTemp.newFolder("src")
        root.resolve("res/values").apply { mkdirs() }
            .resolve("strings.xml")
            .writeText("<resources><string name=\"app_nom\">CodeIDE</string></resources>")
        val aar = directoryTemp.newFolder("libs").resolve("material-1.12.0.aar")
        if (corrompreAar) {
            aar.writeBytes(byteArrayOf(9, 8, 7, 6)) // PAS un ZIP
        } else {
            val values =
                "<resources>" +
                    "<style name=\"Theme.Material3.DayNight\" parent=\"android:Theme.Material\"/>" +
                    "<attr name=\"material_btn\" format=\"reference\"/>" +
                    "<declare-styleable name=\"MaterialButton\"><attr name=\"material_shape\"/></declare-styleable>" +
                    "</resources>"
            ZipOutputStream(aar.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("res/values/values.xml"))
                zip.write(values.toByteArray())
                zip.closeEntry()
            }
        }
        val session = SessionLanguageXmlImpl(ParseurXml())
        session.definirClasspath(
            ClasspathXml(
                directoryPlateforme = null,
                rootsSources = listOf(root),
                viewNames = null,
                rootsAar = listOf(aar),
            ),
        )
        return session
    }

    // ── Résolution (fin du faux positif XP1) ───────────────────────

    @Test
    fun `reference lib — material resolved, unknown project en error legitime`() {
        val session = sessionNourrie()
        session.openDocument(uriLayout, layout("@style/Theme.Material3.DayNight"))
        assertTrue(
            "une référence de DÉPENDANCE indexée n'est plus signalée",
            session.diagnostics(uriLayout).none { it.code == CodesDiagnosticsXml.REFERENCE_NON_RESOLVED },
        )
        // Le PROJET et la BIBLIOTHÈQUE se valent : app_nom (projet) OK aussi.
        session.modifierDocument(uriLayout, layout("@string/app_nom"))
        assertTrue(session.diagnostics(uriLayout).none { it.code == CodesDiagnosticsXml.REFERENCE_NON_RESOLVED })
        // L'inconnu des TROIS sources est un VRAI positif — ERREUR.
        session.modifierDocument(uriLayout, layout("@string/inconnu"))
        val diagnostic = session.diagnostics(uriLayout).single { it.code == CodesDiagnosticsXml.REFERENCE_NON_RESOLVED }
        assertEquals(SeverityXml.ERROR, diagnostic.severity)
        assertTrue(diagnostic.message.contains("bibliothèques"))
    }

    @Test
    fun `doute — aar corrompu, the gravite redescend en warning`() {
        val session = sessionNourrie(corrompreAar = true)
        session.openDocument(uriLayout, layout("@string/inconnu"))
        val diagnostic = session.diagnostics(uriLayout).single { it.code == CodesDiagnosticsXml.REFERENCE_NON_RESOLVED }
        assertEquals(SeverityXml.WARNING, diagnostic.severity)
    }

    // ── Survol (détail bibliothèque) ───────────────────────────────

    @Test
    fun `hover — project, bibliothèque, unknown`() {
        val session = sessionNourrie()
        session.openDocument(uriLayout, layout("@string/app_nom"))
        val sourceProject = layout("@string/app_nom")
        assertEquals(
            "string « app_nom » — projet, strings.xml",
            session.hover(uriLayout, sourceProject.indexOf("app_nom") + 2)?.value,
        )
        val sourceLib = layout("@style/Theme.Material3.DayNight")
        session.modifierDocument(uriLayout, sourceLib)
        assertEquals(
            "style « Theme.Material3.DayNight » — bibliothèque, material-1.12.0.aar",
            session.hover(uriLayout, sourceLib.indexOf("DayNight") + 2)?.value,
        )
        val sourceUnknown = layout("@string/inconnu")
        session.modifierDocument(uriLayout, sourceUnknown)
        assertEquals(
            null,
            session.hover(uriLayout, sourceUnknown.indexOf("inconnu") + 2)?.value,
        )
    }

    // ── Complétion (styles/attrs des dépendances) ──────────────────

    @Test
    fun `completion — types, names and attrs of bibliothèque`() {
        val session = sessionNourrie()
        // @sty : le TYPE style vient de la BIBLIOTHÈQUE (aucun style projet).
        val sourceTypes = layout("@sty")
        session.openDocument(uriLayout, sourceTypes)
        val types = session.completion(uriLayout, sourceTypes.indexOf("@sty") + 4)
        assertTrue(types.any { it.label == "@style/" && it.detail?.contains("bibliothèques") == true })
        // @style/Th : le NOM de la dépendance est proposé.
        val sourceNames = layout("@style/Th")
        session.modifierDocument(uriLayout, sourceNames)
        val names = session.completion(uriLayout, sourceNames.indexOf("@style/Th") + 9)
        assertTrue(names.any { it.label == "@style/Theme.Material3.DayNight" && it.detail == "bibliothèque" })
        // ?attr/mate : les attrs de la dépendance (styleable compris).
        val sourceAttr = layout("?attr/mate")
        session.modifierDocument(uriLayout, sourceAttr)
        val attrs =
            session
                .completion(uriLayout, sourceAttr.indexOf("?attr/mate") + 10)
                .map { it.label }
        assertTrue(attrs.contains("?attr/material_btn"))
        assertTrue(attrs.contains("?attr/material_shape"))
    }

    @Test
    fun `completion parent — styles of bibliothèque proposés`() {
        val session = sessionNourrie()
        val source = "<resources><style name=\"App\" parent=\"Theme.Mate\"/></resources>"
        session.openDocument(uriValues, source)
        val proposals =
            session
                .completion(uriValues, source.indexOf("Theme.Mate") + "Theme.Mate".length)
                .map { it.label }
        assertTrue(
            "le thème Material de la dépendance apparaît dans parent=",
            proposals.contains("Theme.Material3.DayNight"),
        )
    }

    // ── Définitions (projet seul — D3 : pas de saut dans une archive) ─

    @Test
    fun `definitions — project sole, bibliothèque without jump`() {
        val session = sessionNourrie()
        val sourceProject = layout("@string/app_nom")
        session.openDocument(uriLayout, sourceProject)
        assertEquals(1, session.definitions(uriLayout, sourceProject.indexOf("app_nom") + 2).size)
        val sourceLib = layout("@style/Theme.Material3.DayNight")
        session.modifierDocument(uriLayout, sourceLib)
        assertTrue(
            "aucune définition factice vers un conteneur AAR",
            session.definitions(uriLayout, sourceLib.indexOf("DayNight") + 2).isEmpty(),
        )
    }
}
