// CodeIDE — tests du versant « entrées » des classes synthétiques (module
// :kotlin, étage 1 vague 1e). Tests NEUFS jjoblab : AUCUN test source
// dédié à la zone synthetics/ n'existe dans le cahier (l'ancien dépôt
// n'en avait pas — la capacité y est éprouvée via les fiches 039/040/045/
// 047 des étages 2–3) ; le présent contrat est spécifié par le KDoc du
// module repris (R1 — partiel honnête D3, DOCTYPE refusé, bornes).
package jo.codeide.lsp.kotlin.synthetics

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Tests de [AnalyseRessourcesAndroid] — la lecture CONSERVATRICE des
 * ressources Android : manifeste, layouts, valeurs, noms de fichiers,
 * types de vues. Toute entrée illisible est ABSENTE (partiel honnête D3 —
 * jamais d'exception vers l'appelant) ; les dossiers qualifiés
 * (`layout-land`, `values-night`) sont parcourus ; les parcours sont
 * BORNÉS (troncation honnête au-delà).
 */
class AnalysisResourcesAndroidTest {

    /** La racine temporaire (projets factices isolés). */
    @TempDir
    lateinit var directory: Path

    /** Écrit un fichier (parents créés). */
    private fun write(path: Path, contenu: String): Path {
        Files.createDirectories(path.parent)
        Files.writeString(path, contenu)
        return path
    }

    // ------------------------------------------------------------------
    // Manifeste.
    // ------------------------------------------------------------------

    /** Le paquet déclaré du manifeste est lu tel quel. */
    @Test
    fun pkgOfManifestLu() {
        val manifest =
            write(
                directory.resolve("src/main/AndroidManifest.xml"),
                """<manifest package="com.ex.app"/>""",
            )
        assertEquals("com.ex.app", AnalysisResourcesAndroid.pkgOfManifest(manifest.toFile()))
    }

    /** Manifeste sans attribut `package` (ou blanc), ou absent : `null`. */
    @Test
    fun manifestWithoutPkgRendNull() {
        val withoutAttribute =
            write(directory.resolve("a/src/main/AndroidManifest.xml"), """<manifest/>""")
        assertNull(AnalysisResourcesAndroid.pkgOfManifest(withoutAttribute.toFile()))
        val blanc =
            write(directory.resolve("b/src/main/AndroidManifest.xml"), """<manifest package="  "/>""")
        assertNull(AnalysisResourcesAndroid.pkgOfManifest(blanc.toFile()))
        assertNull(
            AnalysisResourcesAndroid.pkgOfManifest(directory.resolve("inexistant.xml").toFile()),
        )
    }

    /** Un XML cassé est ABSENT (partiel honnête D3 — jamais d'exception). */
    @Test
    fun manifestIllisibleRendNull() {
        val broken =
            write(directory.resolve("src/main/AndroidManifest.xml"), "<manifest package=")
        assertNull(AnalysisResourcesAndroid.pkgOfManifest(broken.toFile()))
    }

    /** Un DOCTYPE est REFUSÉ (entrée externe = rejet du fichier). */
    @Test
    fun doctypeRefusedRendNull() {
        val withDoctype =
            write(
                directory.resolve("src/main/AndroidManifest.xml"),
                """<!DOCTYPE manifest SYSTEM "http://externe.example/entite"><manifest/>""",
            )
        assertNull(AnalysisResourcesAndroid.pkgOfManifest(withDoctype.toFile()))
    }

    // ------------------------------------------------------------------
    // Layouts.
    // ------------------------------------------------------------------

    /** Deux layouts avec identifiants, racines et ordre déterministe. */
    @Test
    fun layoutsLusWithIdsRootAndOrderDeterministic() {
        val res = directory.resolve("res")
        write(
            res.resolve("layout/activity_main.xml"),
            """
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <TextView android:id="@+id/textView"/>
                <Button android:id="@+id/action"/>
            </LinearLayout>
            """.trimIndent(),
        )
        write(
            res.resolve("layout/ecran_compte.xml"),
            """<FrameLayout/>""",
        )
        write(
            res.resolve("layout-land/vue_paysage.xml"),
            """<ScrollView/>""",
        )
        val layouts = AnalysisResourcesAndroid.layouts(res.toFile())
        assertEquals(
            listOf("activity_main.xml", "ecran_compte.xml", "vue_paysage.xml"),
            layouts.map { it.file.name },
        )
        val activityMain = layouts.first { it.file.name == "activity_main.xml" }
        assertEquals("LinearLayout", activityMain.root)
        assertEquals("android.widget.TextView", activityMain.ids["textView"])
        assertEquals("android.widget.Button", activityMain.ids["action"])
        assertTrue(!activityMain.dataBinding)
        assertEquals(emptyList(), activityMain.variables)
    }

    /** Le PREMIER porteur d'un identifiant gagne (doublon = premier). */
    @Test
    fun idsFirstHolderGagne() {
        val res = directory.resolve("res")
        write(
            res.resolve("layout/main.xml"),
            """
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <TextView android:id="@+id/meme"/>
                <Button android:id="@+id/meme"/>
            </LinearLayout>
            """.trimIndent(),
        )
        val ids = AnalysisResourcesAndroid.layouts(res.toFile()).single().ids
        assertEquals("android.widget.TextView", ids["meme"])
    }

    /** Un layout `<merge>` nourrit les identifiants, racine `merge`. */
    @Test
    fun layoutMergeNourritAllIds() {
        val res = directory.resolve("res")
        write(
            res.resolve("layout/item.xml"),
            """<merge xmlns:android="http://schemas.android.com/apk/res/android"><TextView android:id="@+id/titre"/></merge>""",
        )
        val analysis = AnalysisResourcesAndroid.layouts(res.toFile()).single()
        assertEquals("merge", analysis.root)
        assertEquals("android.widget.TextView", analysis.ids["titre"])
    }

    /** Un layout DataBinding : racine `<layout>`, variables `<data>`. */
    @Test
    fun layoutDatabindingVariablesAndRootLayout() {
        val res = directory.resolve("res")
        write(
            res.resolve("layout/ecran.xml"),
            """
            <layout>
                <data>
                    <variable name="utilisateur" type="com.ex.app.Utilisateur"/>
                    <variable name=" " type="com.ex.app.Vide"/>
                </data>
                <LinearLayout/>
            </layout>
            """.trimIndent(),
        )
        val analysis = AnalysisResourcesAndroid.layouts(res.toFile()).single()
        assertTrue(analysis.dataBinding)
        assertEquals("layout", analysis.root)
        assertEquals(listOf("utilisateur" to "com.ex.app.Utilisateur"), analysis.variables)
    }

    // ------------------------------------------------------------------
    // Valeurs.
    // ------------------------------------------------------------------

    /** Familles de `values*` fusionnées, `string-array` → `array`, styles exclus. */
    @Test
    fun entriesValuesPerFamilleFusionnees() {
        val res = directory.resolve("res")
        write(
            res.resolve("values/strings.xml"),
            """
            <resources>
                <string name="app_nom">App</string>
                <string name="autre">Autre</string>
                <string-array name="roles">
                    <item>admin</item>
                </string-array>
                <style name="MonStyle"/>
                <string name=" "/>
            </resources>
            """.trimIndent(),
        )
        write(
            res.resolve("values-night/colors.xml"),
            """<resources><color name="nuit">#000000</color></resources>""",
        )
        write(
            res.resolve("values/dimens.xml"),
            """<resources><dimen name="marge">8dp</dimen></resources>""",
        )
        val familles = AnalysisResourcesAndroid.entriesValues(res.toFile())
        assertEquals(listOf("app_nom", "autre"), familles["string"])
        assertEquals(listOf("nuit"), familles["color"])
        assertEquals(listOf("marge"), familles["dimen"])
        assertEquals(listOf("roles"), familles["array"])
        assertNull(familles["style"])
    }

    // ------------------------------------------------------------------
    // Noms de fichiers et types de vues.
    // ------------------------------------------------------------------

    /** Noms de fichiers sans extension, dossiers qualifiés compris. */
    @Test
    fun namesFilesWithoutExtension() {
        val res = directory.resolve("res")
        write(res.resolve("drawable/ic_logo.xml"), "<vector/>")
        write(res.resolve("mipmap/ic_launcher.png"), "")
        write(res.resolve("raw/donnees.dat"), "")
        assertEquals(listOf("ic_logo"), AnalysisResourcesAndroid.namesFiles(res.toFile(), "drawable"))
        assertEquals(listOf("ic_launcher"), AnalysisResourcesAndroid.namesFiles(res.toFile(), "mipmap"))
        assertEquals(listOf("donnees"), AnalysisResourcesAndroid.namesFiles(res.toFile(), "raw"))
        assertEquals(emptyList(), AnalysisResourcesAndroid.namesFiles(res.toFile(), "anim"))
    }

    /** Un dossier QUALIFIÉ seul (sans dossier de base) ne produit rien. */
    @Test
    fun directoryQualifieSoleMuet() {
        val res = directory.resolve("res")
        write(res.resolve("mipmap-hdpi/ic_launcher.png"), "")
        assertEquals(emptyList(), AnalysisResourcesAndroid.namesFiles(res.toFile(), "mipmap"))
    }

    /** Types de vues : connus mappés, qualifiés tels quels, inconnu nu → View. */
    @Test
    fun typeViewKnownQualifieUnknown() {
        assertEquals("android.widget.TextView", AnalysisResourcesAndroid.typeView("TextView"))
        assertEquals("android.view.View", AnalysisResourcesAndroid.typeView("InconnuNu"))
        assertEquals("com.ex.vue.MaVue", AnalysisResourcesAndroid.typeView("com.ex.vue.MaVue"))
    }

    /** Troncation honnête : au-delà de la borne, les fichiers sont coupés. */
    @Test
    fun boundFilesTroncatureHonest() {
        val drawable = directory.resolve("res/drawable")
        Files.createDirectories(drawable)
        repeat(401) { index -> Files.writeString(drawable.resolve("f$index.xml"), "<vector/>") }
        assertEquals(
            400,
            AnalysisResourcesAndroid.namesFiles(directory.resolve("res").toFile(), "drawable").size,
        )
    }
}
