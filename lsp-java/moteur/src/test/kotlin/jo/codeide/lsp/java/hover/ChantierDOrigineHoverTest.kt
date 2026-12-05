package jo.codeide.lsp.java.hover

import jo.codeide.lsp.java.JavaEngine
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Chantier D (14/11/2026) — origine « Défini dans … » dans le hover : le
 * survol d'un symbole dont la déclaration vit dans un AUTRE fichier rend
 * une ligne d'ORIGINE (le nom du fichier déclarant) en tête du hover —
 * miroir exact du chantier L Kotlin (même libellé « Défini dans », même
 * position, même contrat : la ligne INFORME, le saut reste
 * textDocument/definition).
 *
 * Le niveau MOTEUR exige un classpath RÉEL (le binding d'un type binaire
 * ne résout que contre un jar plateforme) : les tests d'origine utilisent
 * le VRAI SDK Android du poste (local.properties → platforms/android-37.2
 * + sources/android-37.2 — sandbox et CI les installent), avec un IGNORE
 * EXPLICITE hors poste SDK (jamais rouge, jamais vert silencieux). Les
 * contrats PÉRIMÈTRE (document courant, absence d'invention) sont
 * autoportés (jrt seul, aucun SDK requis).
 */
class ChantierDOrigineHoverTest {

    // --------------------------------------------------------------- //
    // Autoporté — aucun SDK requis
    // --------------------------------------------------------------- //

    @Test
    fun `symbol of document current - never d'origine`() {
        val engine = JavaEngine(roots = emptyList(), jars = emptyList())
        val offset = SOURCE_LOCALE.indexOf("somme(1") + 1
        val hover = engine.hoverRiche("/demo/Main.java", SOURCE_LOCALE, offset)
        assertNotNull(hover, "le survol de la méthode locale doit résoudre")
        assertTrue(hover.signature.startsWith("int somme"), "signature : ${hover.signature}")
        assertNull(hover.origine, "aucune origine pour le document courant — rien à dire")
        assertNotNull(hover.documentation, "la javadoc locale reste rendue")
    }

    @Test
    fun `without sources attachees - origine null never inventee`() {
        // length() du jrt : le JDK du poste n'a pas de src.zip ⇒ canal zip
        // absent ⇒ origine null (R5 : jamais inventée).
        val engine = JavaEngine(roots = emptyList(), jars = emptyList())
        val source = """
            package demo;

            public class Demo {
                int n() {
                    String s = "abc";
                    return s.length();
                }
            }
        """.trimIndent()
        val offset = source.indexOf("length") + 1
        val hover = engine.hoverRiche("/demo/Demo.java", source, offset)
        assertNotNull(hover, "le survol de la méthode jrt doit résoudre")
        assertTrue(hover.signature.contains("length"), "signature : ${hover.signature}")
        assertNull(hover.origine, "sans canal de sources, aucune origine — null honnête")
    }

    // --------------------------------------------------------------- //
    // Vrai SDK — origine des sources attachées réelles
    // --------------------------------------------------------------- //

    @Test
    fun `type binary of true sdk - origine of file some sources`() {
        val sdk = sdkOfPoste() ?: return ignored("SDK Android absent du poste")
        val jar = sdk.resolve("platforms/android-37.2/android.jar")
        val sources = sdk.resolve("sources/android-37.2")
        if (!Files.isRegularFile(jar) || !Files.isDirectory(sources)) {
            return ignored("SDK sans plateforme 37.2 ou sans sources")
        }
        val engine = JavaEngine(roots = emptyList(), jars = listOf(jar))
        val demo = """
            package demo;

            import android.app.Activity;

            public class Demo extends Activity {
            }
        """.trimIndent()
        val offset = demo.indexOf("extends Activity") + "extends ".length + 1
        val hover = engine.hoverRiche("/demo/Demo.java", demo, offset)
        assertNotNull(hover, "le survol du type android doit résoudre (jar réel)")
        assertEquals("android.app.Activity", hover.signature, "le nom LONG du binding est rendu")
        assertEquals("Activity.java", hover.origine, "l'origine est le fichier des sources attachées")
        assertNotNull(hover.documentation, "la javadoc réelle du SDK (chantier A) accompagne")
    }

    @Test
    fun `method binary of true sdk - origine of declaring`() {
        val sdk = sdkOfPoste() ?: return ignored("SDK Android absent du poste")
        val jar = sdk.resolve("platforms/android-37.2/android.jar")
        val sources = sdk.resolve("sources/android-37.2")
        if (!Files.isRegularFile(jar) || !Files.isDirectory(sources)) {
            return ignored("SDK sans plateforme 37.2 ou sans sources")
        }
        val engine = JavaEngine(roots = emptyList(), jars = listOf(jar))
        // findViewById est documenté dans les sources réelles d'Activity.
        val demo = """
            package demo;

            import android.app.Activity;

            public class Demo extends Activity {
                void go() {
                    Object v = findViewById(0x7f080001);
                }
            }
        """.trimIndent()
        val offset = demo.indexOf("findViewById") + 1
        val hover = engine.hoverRiche("/demo/Demo.java", demo, offset)
        assertNotNull(hover, "le survol de la méthode binaire doit résoudre (jar réel)")
        assertEquals("Activity.java", hover.origine, "l'origine est le fichier déclarant")
        assertNotNull(hover.documentation, "la javadoc de findViewById vient des sources réelles")
        assertTrue(
            hover.documentation!!.isNotBlank(),
            "la javadoc rendue n'est pas vide",
        )
    }

    // --------------------------------------------------------------- //
    // Fixtures
    // --------------------------------------------------------------- //

    private val SOURCE_LOCALE = """
        package demo;

        public class Main {
            /**
             * Additionne et rend la somme.
             */
            int somme(int a, int b) {
                return a + b;
            }

            void utilise() {
                int r = somme(1, 2);
            }
        }
    """.trimIndent()

    /** Le SDK Android du poste (local.properties — sandbox et CI le posent). */
    private fun sdkOfPoste(): Path? {
        for (candidate in listOf(Path.of("local.properties"), Path.of("../../local.properties"))) {
            if (!Files.isRegularFile(candidate)) continue
            val sdk = runCatching {
                val props = java.util.Properties()
                Files.newInputStream(candidate).use { props.load(it) }
                props.getProperty("sdk.dir")?.let(Path::of)
            }.getOrNull()
            if (sdk != null && Files.isDirectory(sdk)) return sdk
        }
        return null
    }

    /** Un ignore explicite (jamais vert silencieux). */
    private fun ignored(reason: String) {
        println("[ChantierD] test SDK ignoré : $reason")
    }

    @TempDir
    lateinit var tmp: Path
}
