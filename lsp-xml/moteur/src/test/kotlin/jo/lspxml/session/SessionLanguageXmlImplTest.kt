package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.CodesDiagnosticsXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests de la session de langue XML (XE1) — cycle de vie, tolérance du
 * contrat (documents inconnus, remplacements, fermetures idempotentes)
 * et diagnostics recalculés au fil de l'eau.
 */
class SessionLanguageXmlImplTest {
    /** Dossiers temporaires (JUnit4 — plateforme fixture XE2). */
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    private val session = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())

    @Test
    fun `open and diagnose un layout`() {
        session.openDocument(
            "file:///p/res/layout/main.xml",
            "<LinearLayout android:id=\"@+id/x\"><Button /></LinearLayout>",
        )
        val diagnostics = session.diagnostics("file:///p/res/layout/main.xml")
        assertTrue(diagnostics.any { it.code == CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID })
        assertTrue(diagnostics.any { it.code == CodesDiagnosticsXml.TAILLES_MANQUANTES })
    }

    @Test
    fun `diagnostics ordonnes per position`() {
        session.openDocument(
            "file:///p/res/layout/main.xml",
            "<r xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\">" +
                "<b android:layout_width=\"1\" android:layout_height=\"2\" x=\"1\" x=\"2\"/></r>&",
        )
        val diagnostics = session.diagnostics("file:///p/res/layout/main.xml")
        assertTrue(diagnostics.map { it.start }.zipWithNext().all { (a, b) -> a <= b })
    }

    @Test
    fun `didChange remplace the text — diagnostics live`() {
        val uri = "file:///p/res/layout/main.xml"
        val saine =
            "<r xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\">" +
                "<b android:layout_width=\"1\" android:layout_height=\"2\" x=\"1\"/></r>"
        session.openDocument(uri, saine.replace("x=\"1\"/>", "x=\"1\" x=\"2\"/>"))
        assertEquals(1, session.diagnostics(uri).count { it.code == CodesDiagnosticsXml.ATTRIBUTE_DUPLICATED })
        session.modifierDocument(uri, saine)
        assertEquals(0, session.diagnostics(uri).size)
    }

    @Test
    fun `modifier un document unknown equivaut a l'open`() {
        val uri = "file:///p/res/values/strings.xml"
        session.modifierDocument(uri, "<resources><string/></resources>")
        assertEquals(1, session.diagnostics(uri).size)
        assertEquals(1, session.nombreDocuments)
    }

    @Test
    fun `reouvrir remplace — pas of leak of documents`() {
        val uri = "file:///p/res/values/strings.xml"
        session.openDocument(uri, "<resources/>")
        session.openDocument(uri, "<resources><string/></resources>")
        assertEquals(1, session.nombreDocuments)
        assertEquals(1, session.diagnostics(uri).size)
    }

    @Test
    fun `document unknown or closed — list vide, never d'exception`() {
        assertTrue(session.diagnostics("file:///p/inconnu.xml").isEmpty())
        session.openDocument("file:///p/a.xml", "<a/>")
        session.closeDocument("file:///p/a.xml")
        assertTrue(session.diagnostics("file:///p/a.xml").isEmpty())
        assertEquals(0, session.nombreDocuments)
        // Fermer un document inconnu : sans effet.
        session.closeDocument("file:///p/rien.xml")
        assertEquals(0, session.nombreDocuments)
    }

    @Test
    fun `text invalid ne leve never`() {
        val uri = "file:///p/res/layout/x.xml"
        session.openDocument(uri, "<<<>>>&\"'")
        // Le contrat X1 : aucun rejet, un diagnostic ou rien — jamais
        // une exception vers l'hôte.
        session.diagnostics(uri)
        assertTrue(true)
    }

    @Test
    fun `definirClasspath — stocke then vide a the closing`() {
        val uri = "file:///p/res/layout/x.xml"
        session.openDocument(uri, "<a/>")
        val classpath = ClasspathXml(null, emptyList(), null)
        session.definirClasspath(classpath)
        assertEquals(classpath, (session as SessionLanguageXmlImpl).classpathCurrent())
        session.close()
        assertNull(session.classpathCurrent())
    }

    @Test
    fun `close — idempotente and definitive`() {
        val uri = "file:///p/res/layout/x.xml"
        session.openDocument(uri, "<a/>")
        session.close()
        session.close()
        assertEquals(0, session.nombreDocuments)
        // Après close : ouvrir/définir sont des NO-OP honnêtes.
        session.openDocument(uri, "<b/>")
        session.definirClasspath(ClasspathXml(null, emptyList(), null))
        assertEquals(0, session.nombreDocuments)
        assertNull(session.classpathCurrent())
    }

    @Test
    fun `kind deduit per document — regles per uri`() {
        session.openDocument("file:///p/res/values/strings.xml", "<resources><string/></resources>")
        session.openDocument("file:///p/res/layout/main.xml", "<merge/>")
        assertTrue(session.diagnostics("file:///p/res/values/strings.xml").isNotEmpty())
        assertTrue(session.diagnostics("file:///p/res/layout/main.xml").isEmpty())
    }

    // ── XP11 — plages pliables (plan de stabilisation LSP §3.3 S2) ──

    @Test
    fun `ranges pliables — each balise closed, opening to closing`() {
        val uri = "file:///p/res/layout/main.xml"
        val text =
            "<LinearLayout>\n" +
                "    <TextView android:text=\"x\"/>\n" +
                "    <Button>\n" +
                "        <item/>\n" +
                "    </Button>\n" +
                "</LinearLayout>\n"
        session.openDocument(uri, text)
        val ranges = session.rangesPliables(uri)
        // DEUX plages : la racine et Button — les auto-fermantes
        // (TextView, item) ne produisent RIEN.
        assertEquals(2, ranges.size)
        val root = ranges.first()
        assertEquals(0, root.start)
        assertEquals(text.indexOf("</LinearLayout>") + "</LinearLayout>".length, root.end)
        val bouton = ranges.last()
        assertEquals(text.indexOf("<Button>"), bouton.start)
        assertEquals(text.indexOf("</Button>") + "</Button>".length, bouton.end)
    }

    @Test
    fun `ranges pliables — closing implicite of resume incluse (XP14)`() {
        val uri = "file:///p/res/layout/main.xml"
        // `</b>` referme IMPLICITEMENT <c> (reprise X1) : c est pliable,
        // sa plage s'arrête à la FIN de la fermante qui l'a refermé.
        val text = "<a><b><c></b></a>"
        session.openDocument(uri, text)
        val ranges = session.rangesPliables(uri)
        assertEquals(3, ranges.size)
        val implicite = ranges.first { it.start == text.indexOf("<c>") }
        assertEquals(text.indexOf("</b>") + "</b>".length, implicite.end)
    }

    @Test
    fun `ranges pliables — document unknown, closed or vide, never d exception`() {
        assertTrue(session.rangesPliables("file:///inconnu.xml").isEmpty())
        session.openDocument("file:///p/res/layout/main.xml", "")
        assertTrue(session.rangesPliables("file:///p/res/layout/main.xml").isEmpty())
        session.close()
        assertTrue(session.rangesPliables("file:///p/res/layout/main.xml").isEmpty())
    }

    // ── Complétion de VALEURS, survol, définitions (XE3) ─────────

    /** Racine source avec res/ + plateforme + classpath complets. */
    private fun projectComplet(): Pair<File, File> {
        val root = directoryTemp.newFolder("src")
        val values = root.resolve("res/values").apply { mkdirs() }
        values.resolve("strings.xml").writeText(
            "<resources><string name=\"hello\">Salut</string></resources>",
        )
        root.resolve("res/layout").apply { mkdirs() }
            .resolve("principal.xml").writeText("<merge/>")
        return root to plateformeFixture()
    }

    @Test
    fun `completion values — references of project and enums of catalog`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/layout/main.xml"
        // Valeur en frappe : `@` seul → les TYPES du projet.
        session.openDocument(uri, "<Button android:text=\"@str")
        val types = session.completion(uri, 23).map { it.label }
        assertTrue(types.contains("@string/"))
        assertTrue(types.contains("@drawable/") || types.contains("@layout/"))
        // `@string/he` → les NOMS du type filtrés.
        session.openDocument(uri, "<Button android:text=\"@string/he")
        val names = session.completion(uri, 32).map { it.label }
        assertTrue(names.contains("@string/hello"))
        assertTrue(names.none { it != "@string/hello" })
    }

    @Test
    fun `hover — reference project with declaring`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/layout/main.xml"
        val source = "<Button android:text=\"@string/hello\""
        session.openDocument(uri, source)
        val hover = session.hover(uri, source.indexOf("hello") + 2)
        assertEquals("string « hello » — projet, strings.xml", hover?.value)
    }

    @Test
    fun `hover — name of balise (class) and attribute (format)`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<Button android:id=\"x\"")
        assertEquals(
            "class android.widget.Button",
            session.hover(uri, 4)?.value,
        )
        // attribut id → format reference (fixture plateforme).
        assertEquals(
            "format: reference",
            session.hover(uri, 13)?.value,
        )
    }

    @Test
    fun `definitions — jump au values declaring`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/layout/main.xml"
        val source = "<Button android:text=\"@string/hello\""
        session.openDocument(uri, source)
        val locations = session.definitions(uri, source.indexOf("hello") + 2)
        assertEquals(1, locations.size)
        assertTrue(locations.single().uri.endsWith("strings.xml"))
        assertTrue(locations.single().start > 0)
    }

    @Test
    fun `hover and definitions muets — outside reference`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/layout/main.xml"
        val source = "<Button android:text=\"du texte"
        session.openDocument(uri, source)
        assertNull(session.hover(uri, source.length))
        assertTrue(session.definitions(uri, source.indexOf("texte")).isEmpty())
    }

    @Test
    fun `regle referenceNonResolue — project and framework consultes, dumb mode guard`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/layout/main.xml"
        val source =
            "<Button android:text=\"@string/hello\" android:id=\"@+id/x\" " +
                "android:hint=\"@string/absent\""
        session.openDocument(uri, source)
        val diagnostics = session.diagnostics(uri)
        val reference = diagnostics.single { it.code == "xml.referenceNonResolue" }
        // Le marqueur porte sur le NOM de la référence manquante.
        assertEquals("absent", source.substring(reference.start, reference.end))
        // Dumb mode : SANS classpath, la même référence est muette.
        val sessionFroide = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())
        sessionFroide.openDocument(uri, source)
        assertTrue(
            sessionFroide.diagnostics(uri).none { it.code == "xml.referenceNonResolue" },
        )
        sessionFroide.close()
    }

    // ── Complétion (XE2) ───────────────────────────────────────────

    /** Mini-plateforme pour le classpath de la session. */
    private fun plateformeFixture(): File {
        val directory = directoryTemp.newFolder("platforms/android-test")
        val data = directory.resolve("data").apply { mkdirs() }
        data.resolve("widgets.txt").writeText(
            "Wandroid.widget.Button android.widget.TextView android.view.View java.lang.Object\n" +
                "Wandroid.widget.LinearLayout android.view.ViewGroup android.view.View java.lang.Object\n",
        )
        val values = data.resolve("res/values").apply { mkdirs() }
        values.resolve("attrs.xml").writeText(
            "<resources>" +
                "<declare-styleable name=\"View\"><attr name=\"id\" format=\"reference\"/></declare-styleable>" +
                "<declare-styleable name=\"TextView\"><attr name=\"text\" format=\"string\"/></declare-styleable>" +
                "<declare-styleable name=\"ViewGroup_Layout\"><attr name=\"layout_width\"/></declare-styleable>" +
                "</resources>",
        )
        return directory
    }

    @Test
    fun `completion balise — catalog of the plateforme of classpath`() {
        session.definirClasspath(ClasspathXml(plateformeFixture(), emptyList(), null))
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<LinearLayout><But")
        val proposals = session.completion(uri, 15)
        assertTrue(proposals.any { it.label == "Button" })
        // La proposition porte le FQCN du catalogue.
        assertEquals(
            "android.widget.Button",
            proposals.single { it.label == "Button" }.detail,
        )
    }

    @Test
    fun `completion attribute — styleables of the chain`() {
        session.definirClasspath(ClasspathXml(plateformeFixture(), emptyList(), null))
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<LinearLayout><Button ")
        val labels = session.completion(uri, 27).map { it.label }
        assertTrue(labels.contains("android:text"))
        assertTrue(labels.contains("android:layout_width"))
        assertTrue(labels.contains("android:id"))
    }

    @Test
    fun `completion — without classpath, quiet (X4)`() {
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<LinearLayout><But")
        // Pas de catalogue : les ATTRIBUTS tools restent, les BALISES
        // se taisent (jamais de candidat inventé).
        assertTrue(session.completion(uri, 15).isEmpty())
    }

    @Test
    fun `completion — kind non layout, quiet (XE2, layout sole)`() {
        session.definirClasspath(ClasspathXml(plateformeFixture(), emptyList(), null))
        val uri = "file:///p/inconnu/fichier.xml"
        session.openDocument(uri, "<LinearLayout><But")
        assertTrue(session.completion(uri, 15).isEmpty())
    }

    // ── XE4 : manifest, balise inconnue, values, quick-fixes ─────

    /** Vue de noms factice (garde balise inconnue X4). */
    private class ViewNamesFake(private val connues: Set<String>) : jo.lspxml.api.ViewNamesXml {
        override fun namesCommencantPer(prefix: String, limit: Int): List<String> =
            connues.filter { it.endsWith(".$prefix") || it == prefix }
    }

    @Test
    fun `manifest moderne without package — silence (AGP 8+, v01344)`() {
        val uri = "file:///p/app/src/main/AndroidManifest.xml"
        session.openDocument(
            uri,
            "<manifest><application><activity/></application></manifest>",
        )
        val codes = session.diagnostics(uri).map { it.code }
        // v0.134.4 : manifestSansPackage retiré (faux positif AGP 8+ —
        // le namespace vit dans le build Gradle) ; seul composantSansNom
        // reste émis.
        assertFalse(codes.contains("xml.manifestSansPackage"))
        assertTrue(codes.contains("xml.composantSansNom"))
    }

    @Test
    fun `manifest sain — silence`() {
        val uri = "file:///p/app/src/main/AndroidManifest.xml"
        session.openDocument(
            uri,
            "<manifest package=\"p\"><application><activity android:name=\".A\"/></application></manifest>",
        )
        assertTrue(session.diagnostics(uri).isEmpty())
    }

    @Test
    fun `balise unknown — catalog and view of names d'accord`() {
        val plateforme = plateformeFixture()
        session.definirClasspath(
            ClasspathXml(plateforme, emptyList(), ViewNamesFake(emptySet())),
        )
        val uri = "file:///p/res/layout/main.xml"
        val source = "<LinearLayout><Buton/></LinearLayout>"
        session.openDocument(uri, source)
        val codes = session.diagnostics(uri).map { it.code }
        assertTrue(codes.contains("xml.tagInconnu"))
        // Sans vue de noms : silence (garde X4).
        val sessionMuette = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())
        sessionMuette.definirClasspath(ClasspathXml(plateforme, emptyList(), null))
        sessionMuette.openDocument(uri, source)
        assertTrue(sessionMuette.diagnostics(uri).none { it.code == "xml.tagInconnu" })
        sessionMuette.close()
    }

    @Test
    fun `balise unknown — known of classpath, silence`() {
        session.definirClasspath(
            ClasspathXml(
                plateformeFixture(),
                emptyList(),
                ViewNamesFake(setOf("com.ex.MonBouton")),
            ),
        )
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<LinearLayout><MonBouton/></LinearLayout>")
        assertTrue(session.diagnostics(uri).none { it.code == "xml.tagInconnu" })
    }

    @Test
    fun `completion values — entries and styles of parent`() {
        val (root, plateforme) = projectComplet()
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        val uri = "file:///p/res/values/styles.xml"
        session.openDocument(uri, "<resources><st")
        val balises = session.completion(uri, 15).map { it.label }
        assertTrue(balises.contains("style"))
        assertTrue(balises.contains("string"))
        // Attributs d'entrée.
        session.openDocument(uri, "<resources><string ")
        val attributes = session.completion(uri, 20).map { it.label }
        assertEquals("name", attributes.first())
        // parent= : styles du projet (fixture projetComplet : hello…
        // pas de style — la fixture en ajoute un ici).
        root.resolve("res/values/styles.xml").writeText(
            "<resources><style name=\"Theme.X\"/></resources>",
        )
        session.definirClasspath(ClasspathXml(plateforme, listOf(root), null))
        session.openDocument(uri, "<resources><style name=\"y\" parent=\"")
        val parents = session.completion(uri, 37).map { it.label }
        assertTrue(parents.contains("Theme.X"))
    }

    @Test
    fun `quickfixes — insertion xmlns android`() {
        val uri = "file:///p/res/layout/main.xml"
        val source = "<LinearLayout android:id=\"@+id/x\">"
        session.openDocument(uri, source)
        val diagnostic = session.diagnostics(uri).first { it.code == "xml.manqueXmlnsAndroid" }
        val quickfixes = session.quickfixes(uri, diagnostic.start)
        val quickfix = quickfixes.single()
        assertEquals("Insérer xmlns:android sur « LinearLayout »", quickfix.title)
        val edit = quickfix.edits.single()
        // Insertion JUSTE APRÈS le nom de la racine (fin du nom exclusif).
        val endName = "<LinearLayout".length
        assertEquals(endName, edit.start)
        assertEquals(endName, edit.end)
        assertEquals(
            " xmlns:android=\"http://schemas.android.com/apk/res/android\"",
            edit.text,
        )
    }

    @Test
    fun `quickfixes — did you mean renomme opening and closing`() {
        session.definirClasspath(
            ClasspathXml(plateformeFixture(), emptyList(), ViewNamesFake(emptySet())),
        )
        val uri = "file:///p/res/layout/main.xml"
        val source = "<LinearLayout><Buton></Buton></LinearLayout>"
        session.openDocument(uri, source)
        val diagnostic = session.diagnostics(uri).first { it.code == "xml.tagInconnu" }
        val quickfixes = session.quickfixes(uri, diagnostic.start)
        // Le candidat le plus proche de « Buton » est « Button ».
        val rename = quickfixes.first { it.title.contains("Button") }
        assertEquals(2, rename.edits.size)
        // Ouvrante : remplace « Buton » par Button — positions CALCULÉES
        // depuis la source (aucun décalage codé en dur).
        val startOpening = source.indexOf("Buton")
        val opening = rename.edits[0]
        assertEquals(startOpening, opening.start)
        assertEquals(startOpening + "Buton".length, opening.end)
        assertEquals("Button", opening.text)
        // Fermante : remplace « Buton » dans </Buton>.
        val startClosing = source.indexOf("</Buton>") + "</".length
        val closing = rename.edits[1]
        assertEquals(startClosing, closing.start)
        assertEquals(startClosing + "Buton".length, closing.end)
        assertEquals("Button", closing.text)
    }

    @Test
    fun `quickfixes — diagnostic unknown, list vide`() {
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<LinearLayout>")
        assertTrue(session.quickfixes(uri, 0).isEmpty())
    }

    @Test
    fun `completion — document unknown and zone muette, silencieuses`() {
        assertTrue(session.completion("file:///p/inconnu.xml", 0).isEmpty())
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<TextView>du texte</TextView>")
        assertTrue(session.completion(uri, 12).isEmpty())
    }

    @Test
    fun `completion — after close, quiet`() {
        val uri = "file:///p/res/layout/main.xml"
        session.openDocument(uri, "<LinearLayout><But")
        session.close()
        assertTrue(session.completion(uri, 15).isEmpty())
    }

    // ── L1 — rafraîchissement des sources externes (plan 1.3.0, W1) ────

    @Test
    fun `rafraichirSources — a resource externe created devient resolvable (L1)`() {
        // Le values déclarant @string/titre n'existe pas encore : le
        // layout OUVERT porte xml.referenceNonResolue. Une création
        // EXTERNE (build Gradle, terminal) du values déclarant, puis
        // rafraichirSources() (l'hôte l'appelle sur l'événement de
        // fichier du surveillant) : l'index re-scanne, la référence est
        // résolue — le chemin moteur du câblage L1 de l'hôte.
        val srcMain = directoryTemp.newFolder("projet").resolve("src/main").apply { mkdirs() }
        File(srcMain, "res/layout").mkdirs()
        val sessionLocale = SessionLanguageXmlImpl(jo.lspxml.parse.ParseurXml())
        sessionLocale.definirClasspath(ClasspathXml(null, listOf(srcMain), null))
        val uri = File(srcMain, "res/layout/activity.xml").toURI().toString()
        sessionLocale.openDocument(
            uri,
            "<TextView xmlns:android=\"http://schemas.android.com/apk/res/android\"" +
                " android:text=\"@string/titre\" />",
        )
        assertTrue(
            "@string/titre non déclarée : référence non résolue à l'ouverture",
            sessionLocale.diagnostics(uri).any { it.code == CodesDiagnosticsXml.REFERENCE_NON_RESOLVED },
        )

        // Création EXTERNE du values déclarant, puis rafraîchissement.
        File(srcMain, "res/values").apply { mkdirs() }
            .resolve("strings.xml")
            .writeText("<resources><string name=\"titre\">Titre</string></resources>")
        sessionLocale.refreshSources()

        assertTrue(
            "après rafraîchissement externe, @string/titre est résolue",
            sessionLocale.diagnostics(uri).none { it.code == CodesDiagnosticsXml.REFERENCE_NON_RESOLVED },
        )
        sessionLocale.close()
    }

    @Test
    fun `rafraichirSources — session closed or without classpath, no-op honest (L1)`() {
        // Sans classpath : rien à re-scanner, jamais d'exception.
        session.openDocument("file:///p/res/layout/main.xml", "<a/>")
        session.refreshSources()
        assertEquals(1, session.nombreDocuments)
        session.close()
        session.refreshSources()
        assertEquals(0, session.nombreDocuments)
    }
}
