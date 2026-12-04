package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.parse.ParseurXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests des RÈGLES DE STRUCTURE (XE1, §4.4) — une fixture PAR CODE de
 * diagnostic, plus les gardes conservatoires X4 (ce que la règle ne
 * sait pas, elle ne le dit pas).
 *
 * Convention des fixtures LAYOUT : la racine porte `layout_width`/
 * `layout_height` (ou est une balise SPÉCIALE) — la règle des tailles
 * est éprouvée SEULE sur les éléments qui la déclenchent.
 */
class ReglesStructureTest {
    private val parseur = ParseurXml()

    private fun diagnose(
        source: String,
        kind: KindDocument,
    ) = ReglesStructure.diagnose(parseur.analyze(source), kind)

    private fun codes(source: String, kind: KindDocument) = diagnose(source, kind).map { it.code }

    private val rootSaine = "<r xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\">"

    // ── GenreDocument ──────────────────────────────────────────────

    @Test
    fun `kind deduit of l'URI`() {
        assertEquals(KindDocument.LAYOUT, KindDocument.sinceUri("file:///p/res/layout/main.xml"))
        assertEquals(KindDocument.LAYOUT, KindDocument.sinceUri("file:///p/res/layout-land/main.xml"))
        assertEquals(KindDocument.VALUES, KindDocument.sinceUri("file:///p/res/values/strings.xml"))
        assertEquals(KindDocument.VALUES, KindDocument.sinceUri("file:///p/res/values-night/themes.xml"))
        assertEquals(KindDocument.MANIFEST, KindDocument.sinceUri("file:///p/app/src/main/AndroidManifest.xml"))
        // XE5 : drawables et menus ont leurs genres propres.
        assertEquals(KindDocument.DRAWABLE, KindDocument.sinceUri("file:///p/res/drawable/ic.xml"))
        assertEquals(KindDocument.DRAWABLE, KindDocument.sinceUri("file:///p/res/drawable-v24/ic.xml"))
        assertEquals(KindDocument.MENU, KindDocument.sinceUri("file:///p/res/menu/main.xml"))
        // XP12 : res/xml est un genre PROPRE désormais (configurations d'application).
        assertEquals(KindDocument.XML_APP, KindDocument.sinceUri("file:///p/res/xml/inconnu.xml"))
        assertEquals(KindDocument.OTHER, KindDocument.sinceUri("file:///p/res/truc/inconnu.xml"))
        assertEquals(KindDocument.OTHER, KindDocument.sinceUri("file:///p/note.txt"))
    }

    // ── Règles génériques ──────────────────────────────────────────

    @Test
    fun `attribute duplicated — marker on the name of second holder`() {
        val source = "<r a=\"1\" a=\"2\" />"
        val diagnostics = diagnose(source, KindDocument.OTHER)
        val diagnostic = diagnostics.single { it.code == CodesDiagnosticsXml.ATTRIBUTE_DUPLICATED }
        assertEquals(SeverityXml.ERROR, diagnostic.severity)
        assertEquals("a", source.substring(diagnostic.start, diagnostic.end))
    }

    @Test
    fun `attributes distincts — silence`() {
        assertEquals(0, codes("<r a=\"1\" b=\"2\" />", KindDocument.OTHER).size)
    }

    @Test
    fun `esperluette brute in a value d'attribute`() {
        val source = "<r t=\"Tom & Jerry\" />"
        val diagnostics = diagnose(source, KindDocument.OTHER)
        assertEquals(1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertEquals(CodesDiagnosticsXml.ENTITY_INVALID, diagnostic.code)
        // Position de l'esperluette DANS LA SOURCE (plage de la valeur).
        assertEquals(source.indexOf('&'), diagnostic.start)
    }

    @Test
    fun `entity legale in a value — silence`() {
        assertEquals(0, codes("<r t=\"&amp;ok&#65;\" />", KindDocument.OTHER).size)
    }

    @Test
    fun `esperluette brute in the text`() {
        val diagnostics = diagnose("<r>Tom & Jerry</r>", KindDocument.OTHER)
        assertEquals(1, diagnostics.size)
        assertEquals(CodesDiagnosticsXml.ENTITY_INVALID, diagnostics.single().code)
    }

    // ── Layout : xmlns ─────────────────────────────────────────────

    @Test
    fun `xmlns android missing quand the prefix is used`() {
        val source = "<LinearLayout android:layout_width=\"1\" android:layout_height=\"2\"/>"
        val diagnostics = diagnose(source, KindDocument.LAYOUT)
        assertEquals(1, diagnostics.size)
        assertEquals(CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID, diagnostics.single().code)
        assertEquals("LinearLayout", source.substring(diagnostics.single().start, diagnostics.single().end))
    }

    @Test
    fun `xmlns android declare — silence same tardif`() {
        // La déclaration vit sur un ENFANT : XML l'autorise, la règle
        // reste silencieuse (conservatoire — aapt tranchera).
        assertEquals(
            0,
            codes(
                "$rootSaine<c xmlns:android=\"u\" android:id=\"x\" " +
                    "android:layout_width=\"1\" android:layout_height=\"2\"/></r>",
                KindDocument.LAYOUT,
            ).size,
        )
    }

    @Test
    fun `layout without prefix android — silence`() {
        assertEquals(0, codes("<merge tools:visibility=\"gone\"/>", KindDocument.LAYOUT).size)
    }

    // ── Layout : tailles ───────────────────────────────────────────

    @Test
    fun `tailles manquantes — warning (hint, pas error)`() {
        val source = "$rootSaine<Button android:layout_width=\"1\"/></r>"
        val diagnostics = diagnose(source, KindDocument.LAYOUT)
        val diagnostic = diagnostics.single { it.code == CodesDiagnosticsXml.TAILLES_MANQUANTES }
        assertEquals(SeverityXml.WARNING, diagnostic.severity)
        assertEquals("Button", source.substring(diagnostic.start, diagnostic.end))
    }

    @Test
    fun `tailles presentes — silence`() {
        assertEquals(
            0,
            codes(
                "$rootSaine<Button android:layout_width=\"1\" android:layout_height=\"2\"/></r>",
                KindDocument.LAYOUT,
            ).size,
        )
    }

    @Test
    fun `balises speciales without tailles exigees`() {
        val source = "<merge xmlns:android=\"u\"><include layout=\"@layout/x\"/></merge>"
        assertEquals(0, codes(source, KindDocument.LAYOUT).size)
    }

    // ── Layout : ids ───────────────────────────────────────────────

    @Test
    fun `id plus duplicated in the file`() {
        val source =
            "<r xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\" android:id=\"@+id/x\">" +
                "<a android:id=\"@+id/x\"/></r>"
        val diagnostics = diagnose(source, KindDocument.LAYOUT)
        val diagnostic = diagnostics.single { it.code == CodesDiagnosticsXml.ID_DUPLICATED }
        assertEquals("@+id/x", source.substring(diagnostic.start, diagnostic.end))
    }

    @Test
    fun `ids distincts or references simples — silence`() {
        val source =
            "<r xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\" android:id=\"@+id/x\">" +
                "<a android:layout_width=\"1\" android:layout_height=\"2\" android:id=\"@+id/y\"/>" +
                "<b android:layout_width=\"1\" android:layout_height=\"2\" android:id=\"@id/x\"/></r>"
        assertEquals(0, codes(source, KindDocument.LAYOUT).size)
    }

    // ── Layout : include / merge ───────────────────────────────────

    @Test
    fun `include without layout`() {
        val source = "$rootSaine<include/></r>"
        val diagnostics = diagnose(source, KindDocument.LAYOUT)
        assertEquals(1, diagnostics.size)
        assertEquals(CodesDiagnosticsXml.INCLUDE_WITHOUT_LAYOUT, diagnostics.single().code)
    }

    @Test
    fun `include with layout — silence`() {
        assertEquals(0, codes("$rootSaine<include layout=\"@layout/x\"/></r>", KindDocument.LAYOUT).size)
    }

    @Test
    fun `merge nested — error`() {
        val source = "$rootSaine<merge/></r>"
        val diagnostics = diagnose(source, KindDocument.LAYOUT)
        assertEquals(CodesDiagnosticsXml.MERGE_NON_ROOT, diagnostics.single().code)
        assertEquals("merge", source.substring(diagnostics.single().start, diagnostics.single().end))
    }

    @Test
    fun `merge en root — silence`() {
        assertEquals(0, codes("<merge/>", KindDocument.LAYOUT).size)
    }

    @Test
    fun `merge second root — error`() {
        assertEquals(
            1,
            codes("<a/><merge/>", KindDocument.LAYOUT).count { it == CodesDiagnosticsXml.MERGE_NON_ROOT },
        )
    }

    // ── Values ─────────────────────────────────────────────────────

    @Test
    fun `entry without name`() {
        val diagnostics = diagnose("<resources><string/></resources>", KindDocument.VALUES)
        assertEquals(1, diagnostics.size)
        assertEquals(CodesDiagnosticsXml.ENTRY_WITHOUT_NAME, diagnostics.single().code)
    }

    @Test
    fun `entry nommee — silence`() {
        assertEquals(0, codes("<resources><string name=\"a\">x</string></resources>", KindDocument.VALUES).size)
    }

    @Test
    fun `item sub style without name of first level — non exige`() {
        // `item` n'est jamais de premier niveau : PAS d'exigence name
        // (conservatoire — plurals utilise quantity).
        assertEquals(
            0,
            codes("<resources><style name=\"s\"><item>a</item></style></resources>", KindDocument.VALUES).size,
        )
    }

    @Test
    fun `name duplicated in the file`() {
        val source = "<resources><string name=\"a\">1</string><string name=\"a\">2</string></resources>"
        val diagnostics = diagnose(source, KindDocument.VALUES)
        assertEquals(1, diagnostics.size)
        assertEquals(CodesDiagnosticsXml.NAME_DUPLICATED, diagnostics.single().code)
        assertEquals("string", source.substring(diagnostics.single().start, diagnostics.single().end))
    }

    @Test
    fun `same name types distincts — silence (resources differentes)`() {
        val source = "<resources><string name=\"a\">1</string><color name=\"a\">2</color></resources>"
        assertEquals(0, codes(source, KindDocument.VALUES).size)
    }

    // ── Genres croisés (gardes X4) ─────────────────────────────────

    @Test
    fun `all regles of layout ne s'appliquent pas aux values`() {
        // Un values file n'a pas de layout_width à exiger.
        val source = "<resources><string name=\"a\">x</string></resources>"
        assertEquals(0, codes(source, KindDocument.VALUES).size)
    }

    @Test
    fun `all regles of values ne s'appliquent pas aux layouts`() {
        // Un layout sans `name` : rien à dire (les VUES n'ont pas de name).
        val source = "$rootSaine<Button android:layout_width=\"1\" android:layout_height=\"2\"/></r>"
        assertEquals(0, codes(source, KindDocument.LAYOUT).size)
    }

    @Test
    fun `kind other — regles generiques only`() {
        // drawable : pas de tailles, pas d'entrées nommées ; les
        // entités restent (XML générique).
        assertEquals(1, codes("<vector>&</vector>", KindDocument.OTHER).size)
    }

    @Test
    fun `diagnostics of document — all all regles of file concourent`() {
        val source =
            "<r xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\" android:id=\"@+id/x\">" +
                "<a android:layout_width=\"1\" android:layout_height=\"2\" android:id=\"@+id/x\"/>&</r>"
        val diagnostics = diagnose(source, KindDocument.LAYOUT)
        // L'ORDRE du document est posé par la SESSION (tri par
        // position) ; les règles rendent l'ordre du PARCOURS — ici :
        // l'id dupliqué de <a> ET l'esperluette finale, tous deux.
        assertEquals(
            setOf(CodesDiagnosticsXml.ID_DUPLICATED, CodesDiagnosticsXml.ENTITY_INVALID),
            diagnostics.map { it.code }.toSet(),
        )
    }
}
