package jo.lspxml.resources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Tests de l'INDEX des ressources du projet (XE3, §4.1 « resources ») —
 * entrées nommées de `values`, ressources de DOSSIER (layouts…), scan
 * INCREMENTAL par mtime, purge des fichiers disparus.
 */
class IndexResourcesTest {
    @get:Rule
    public val directoryTemp: TemporaryFolder = TemporaryFolder()

    /** Racine source avec res/ complet (values + layout + drawable). */
    private fun rootProject(): File {
        val root = directoryTemp.newFolder("src")
        val values = root.resolve("res/values").apply { mkdirs() }
        values.resolve("strings.xml").writeText(
            "<resources>" +
                "<string name=\"app_nom\">CodeIDE</string>" +
                "<string name=\"autre\">Autre</string>" +
                "<dimen name=\"marge\">8dp</dimen>" +
                "</resources>",
        )
        // Le COLOR vit dans styles.xml : il doit SURVIVRE à la
        // suppression de strings.xml (fixture du test de purge).
        values.resolve("styles.xml").writeText(
            "<resources>" +
                "<color name=\"principal\">#FF0000</color>" +
                "<style name=\"Theme.App\" parent=\"Theme.Material\"/>" +
                "</resources>",
        )
        val layout = root.resolve("res/layout").apply { mkdirs() }
        layout.resolve("activity_main.xml").writeText("<merge/>")
        root.resolve("res/layout-land").apply { mkdirs() }
            .resolve("secondaire.xml").writeText("<merge/>")
        val drawable = root.resolve("res/drawable").apply { mkdirs() }
        drawable.resolve("ic_logo.xml").writeText("<vector/>")
        drawable.resolve("photo.png").writeBytes(byteArrayOf(1))
        return root
    }

    @Test
    fun `scan — entries nommees and resources of directory`() {
        val index = IndexResources()
        index.definir(listOf(rootProject()))
        assertTrue(index.isHot)
        // Entrées nommées (values).
        assertEquals(
            listOf("app_nom", "autre"),
            index.namesPerType("string"),
        )
        assertEquals(listOf("principal"), index.namesPerType("color"))
        assertEquals(listOf("marge"), index.namesPerType("dimen"))
        assertEquals(listOf("Theme.App"), index.namesPerType("style"))
        // Ressources de dossier (layout, layout-land, drawable).
        assertEquals(setOf("activity_main", "secondaire"), index.namesPerType("layout").toSet())
        assertEquals(setOf("ic_logo", "photo"), index.namesPerType("drawable").toSet())
        // Le déclarant d'une entrée nommée pointe le FICHIER + la plage du nom.
        val declaration = index.resolve("string", "app_nom")
        assertNotNull(declaration)
        assertEquals("strings.xml", declaration!!.file.name)
        assertTrue(declaration.range.start > 0)
        // Le déclarant d'une ressource de dossier : le fichier, plage 0.
        val layout = index.resolve("layout", "activity_main")
        assertNotNull(layout)
        assertEquals("activity_main.xml", layout!!.file.name)
        assertEquals(0, layout.range.start)
    }

    @Test
    fun `roots without res ignorees — none entry`() {
        val index = IndexResources()
        val jvm = directoryTemp.newFolder("jvm")
        jvm.resolve("Main.java").writeText("class Main {}")
        index.definir(listOf(jvm))
        // Les racines SONT définies (pas de dumb mode) mais sans res/ :
        // aucune entrée — le verdict « non résolu » resterait honnête.
        assertTrue(index.isHot)
        assertTrue(index.types().isEmpty())
        // SANS racine : index froid (dumb mode, X4).
        assertFalse(IndexResources().isHot)
    }

    @Test
    fun `convention AGP — res of SOURCE SET parent some roots of code`() {
        // Rapport 0.134.31 : les racines livrées sont src/main/java et
        // src/main/kotlin — le res/ vit SUR LE SOURCE SET (src/main/res),
        // pas dans la racine de code. Sans le correctif, l'index projet
        // restait VIDE (complétion @color/ muette, tout diagnostiqué
        // non résolu).
        val code = directoryTemp.newFolder("app/src/main/java")
        File(code, "Main.kt").writeText("class Main")
        val sourceSet = File(directoryTemp.root, "app/src/main")
        val values = sourceSet.resolve("res/values").apply { mkdirs() }
        values.resolve("colors.xml").writeText(
            "<resources><color name=\"primary_color\">#43559E</color></resources>",
        )
        sourceSet.resolve("res/layout").apply { mkdirs() }
            .resolve("activity_main.xml").writeText("<merge/>")
        val index = IndexResources()
        index.definir(listOf(code))
        assertEquals(listOf("primary_color"), index.namesPerType("color"))
        assertEquals(listOf("activity_main"), index.namesPerType("layout"))
    }

    @Test
    fun `convention AGP — java and kotlin dedoublonnent the same res`() {
        // Deux racines de code du MÊME source set : le res/ parent est
        // scanné UNE FOIS (dédoublonnage) — les entrées n'apparaissent
        // pas en double.
        val java = directoryTemp.newFolder("app/src/main/java")
        File(directoryTemp.root, "app/src/main/kotlin").apply { mkdirs() }
            .resolve("Main.kt").writeText("class Main")
        val sourceSet = File(directoryTemp.root, "app/src/main")
        sourceSet.resolve("res/values").apply { mkdirs() }
            .resolve("strings.xml").writeText(
                "<resources><string name=\"titre\">Bonjour</string></resources>",
            )
        val index = IndexResources()
        index.definir(listOf(java, File(directoryTemp.root, "app/src/main/kotlin")))
        assertEquals(listOf("titre"), index.namesPerType("string"))
        // Le candidat DIRECT prime encore quand il existe (contrat
        // historique : un client qui livre src/main tout entier).
        val direct = directoryTemp.newFolder("direct")
        direct.resolve("res/values").apply { mkdirs() }
            .resolve("v.xml").writeText("<resources><dimen name=\"m\">4dp</dimen></resources>")
        index.definir(listOf(direct))
        assertEquals(listOf("m"), index.namesPerType("dimen"))
    }

    @Test
    fun `resolution — unknown null, second declaring resolved`() {
        val index = IndexResources()
        index.definir(listOf(rootProject()))
        assertNull(index.resolve("string", "inconnu"))
        assertNull(index.resolve("genreAbsent", "x"))
        assertNotNull(index.resolve("drawable", "photo"))
    }

    @Test
    fun `scan increment — mtime inchangé ne re-parse pas, file change re-scanne`() {
        val root = rootProject()
        val index = IndexResources()
        index.definir(listOf(root))
        assertEquals(listOf("app_nom", "autre"), index.namesPerType("string"))
        // Ré-définition des MÊMES racines : le fichier inchangé garde
        // son entrée (mtime identique — pas de re-parse).
        index.definir(listOf(root))
        assertEquals(listOf("app_nom", "autre"), index.namesPerType("string"))
        // Ajout d'une entrée : le fichier CHANGE (mtime), re-scan. Le mtime
        // est POSÉ explicitement — sur un filesystem rapide (tmpfs), l'écrit
        // successive peut tomber dans le MÊME grain d'horloge que le scan
        // précédent : le re-scan ne déclencherait pas et le test serait flaky
        // (mesuré sur le build complet du 05/12/2026).
        root.resolve("res/values/strings.xml").writeText(
            "<resources>" +
                "<string name=\"app_nom\">CodeIDE</string>" +
                "<string name=\"nouvelle\">X</string>" +
                "</resources>",
        )
        val cheminStrings = root.resolve("res/values/strings.xml").toPath()
        val mtime = java.nio.file.attribute.FileTime.fromMillis(
            java.nio.file.Files.getLastModifiedTime(cheminStrings).toMillis() + 60_000,
        )
        java.nio.file.Files.setLastModifiedTime(cheminStrings, mtime)
        index.definir(listOf(root))
        assertEquals(listOf("app_nom", "nouvelle"), index.namesPerType("string"))
    }

    @Test
    fun `purge — un file disparu removed ses entrées`() {
        val root = rootProject()
        val index = IndexResources()
        index.definir(listOf(root))
        assertNotNull(index.resolve("color", "principal"))
        root.resolve("res/values/strings.xml").delete()
        index.definir(listOf(root))
        assertNull("les entrées du fichier disparu partent", index.resolve("string", "app_nom"))
        // Les AUTRES fichiers survivent.
        assertNotNull(index.resolve("color", "principal"))
    }

    @Test
    fun `clear — all part`() {
        val index = IndexResources()
        index.definir(listOf(rootProject()))
        index.clear()
        assertFalse(index.isHot)
        assertTrue(index.types().isEmpty())
    }

    // ── P3 — volet BIBLIOTHÈQUES (AAR) ─────────────────────────────

    /** Archive AAR synthétique (ZIP) portant values + layout + drawable. */
    private fun writeAar(
        directory: File,
        name: String,
        values: String,
    ): File {
        val aar = directory.resolve(name)
        java.util.zip.ZipOutputStream(aar.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("res/values/values.xml"))
            zip.write(values.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("res/layout/eleve.xml"))
            zip.write("<merge/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("res/drawable-hdpi/puce.png"))
            zip.write(byteArrayOf(1, 2))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("AndroidManifest.xml"))
            zip.write("<manifest/>".toByteArray())
            zip.closeEntry()
        }
        return aar
    }

    /** Values d'AAR Material fictif : named entries + styleable + item. */
    private fun valuesMaterial(): String =
        "<resources>" +
            "<string name=\"material_hello\">Bonjour</string>" +
            "<color name=\"material_red\">#FF0000</color>" +
            "<style name=\"Theme.Material3.Day\" parent=\"android:Theme.Material\"/>" +
            "<attr name=\"material_btn\" format=\"reference\"/>" +
            "<declare-styleable name=\"MaterialButton\">" +
            "<attr name=\"material_shape\"/>" +
            "<attr name=\"material_btn\"/>" +
            "</declare-styleable>" +
            "<item type=\"id\" name=\"material_id\"/>" +
            "</resources>"

    @Test
    fun `scan aar — entries nommees, attrs of styleable, item type, directories`() {
        val index = IndexResources()
        val aar = writeAar(directoryTemp.newFolder("libs"), "material-1.12.0.aar", valuesMaterial())
        index.definirAar(listOf(aar))
        assertTrue(index.isHotLib)
        assertFalse(index.douteux)
        // Entrées nommées (values).
        assertEquals(listOf("material_hello"), index.namesLibPerType("string"))
        assertEquals(listOf("material_red"), index.namesLibPerType("color"))
        assertEquals(listOf("Theme.Material3.Day"), index.namesLibPerType("style"))
        // Fidélité aapt : l'attr porté par un declare-styleable existe.
        assertEquals(setOf("material_btn", "material_shape"), index.namesLibPerType("attr").toSet())
        // item type="id" : la ressource vit sous le type nommé.
        assertEquals(listOf("material_id"), index.namesLibPerType("id"))
        // Ressources de dossier (layout, drawable — qualifier compris).
        assertEquals(listOf("eleve"), index.namesLibPerType("layout"))
        assertEquals(listOf("puce"), index.namesLibPerType("drawable"))
        // Le déclarant pointe le CONTENEUR (chemin de l'AAR).
        assertEquals(aar.path, index.resolveLib("string", "material_hello"))
        assertEquals(aar.path, index.resolveLib("layout", "eleve"))
        // Types du volet lib.
        assertEquals(
            setOf("string", "color", "style", "attr", "id", "layout", "drawable"),
            index.typesLib(),
        )
        // Le volet PROJET reste vierge (cartes séparées).
        assertNull(index.resolve("string", "material_hello"))
        assertTrue(index.types().isEmpty())
    }

    @Test
    fun `scan aar — increment mtime, purge some disparus`() {
        val index = IndexResources()
        val directory = directoryTemp.newFolder("libsincrement")
        val aar = writeAar(directory, "material.aar", valuesMaterial())
        index.definirAar(listOf(aar))
        assertEquals(listOf("material_hello"), index.namesLibPerType("string"))
        // Ré-définition IDENTIQUE : no-op chaud (l'AAR inchangé n'est
        // jamais re-décodé — les entrées restent).
        index.definirAar(listOf(aar))
        assertEquals(listOf("material_hello"), index.namesLibPerType("string"))
        // L'AAR CHANGE (re-écriture + mtime avancé) : re-scan.
        val new =
            writeAar(directory, "material.aar", "<resources><string name=\"autre\">X</string></resources>")
        new.setLastModified(aar.lastModified() + 5_000)
        index.definirAar(listOf(new))
        assertEquals(listOf("autre"), index.namesLibPerType("string"))
        // Les entrées de l'ANCIENNES version ont disparu (index honnête).
        assertNull(index.resolveLib("style", "Theme.Material3.Day"))
        // L'AAR DISPARU de la liste purge TOUT son volet.
        index.definirAar(emptyList())
        assertTrue(index.typesLib().isEmpty())
        assertTrue("le volet reste alimenté (même vide)", index.isHotLib)
        assertFalse(index.douteux)
    }

    @Test
    fun `scan aar — archive corrompue = doute persistant, all saines survivent`() {
        val index = IndexResources()
        val directory = directoryTemp.newFolder("libsdoute")
        val sain = writeAar(directory, "material.aar", valuesMaterial())
        val corrompu = directory.resolve("casse.aar")
        corrompu.writeBytes(byteArrayOf(0, 1, 2, 3, 4)) // PAS un ZIP
        index.definirAar(listOf(sain, corrompu))
        assertTrue("un AAR illisible marque le doute (X4)", index.douteux)
        // Les entrées de l'AAR SAINE survivent.
        assertEquals(listOf("material_hello"), index.namesLibPerType("string"))
        // Le doute PERSISTE tant que l'AAR ne change pas (les passes
        // suivantes l'épargnent par mtime — le doute ne s'efface pas).
        index.definirAar(listOf(sain, corrompu))
        assertTrue(index.douteux)
    }

    @Test
    fun `clear — the volet bibliothèques part also`() {
        val index = IndexResources()
        index.definir(listOf(rootProject()))
        val aar = writeAar(directoryTemp.newFolder("libsvider"), "m.aar", valuesMaterial())
        index.definirAar(listOf(aar))
        assertTrue(index.isHotLib)
        index.clear()
        assertFalse(index.isHotLib)
        assertFalse(index.douteux)
        assertTrue(index.typesLib().isEmpty())
        assertNull(index.resolveLib("string", "material_hello"))
    }
}
