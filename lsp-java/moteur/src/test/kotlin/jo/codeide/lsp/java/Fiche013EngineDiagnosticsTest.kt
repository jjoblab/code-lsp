package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Severity
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Fiche 013 — EcjCompilerEngineTest : le moteur ecj in-process sur JVM
 * desktop (jar ecj PATCHÉ via :ecj-art — les shims satisfont les références
 * réécrites ; la plateforme vient de l'image jrt du JDK courant).
 */
class Fiche013EngineDiagnosticsTest {

    @Test
    fun engineIsUsableOnDesktopViaJrt() {
        val engine = JavaEngine()
        assertTrue(engine.isLikelyUsable(), "l'image jrt du JDK courant rend le moteur utilisable")
    }

    @Test
    fun validCodeProducesNoErrors() {
        val engine = JavaEngine()
        val errors = engine.diagnose("/demo/Main.java", CorpusCommun.MAIN_OK)
            .filter { it.severity == Severity.ERROR }
        assertEquals(0, errors.size, "code valide : 0 erreur — reçues : ${errors.map { it.message }}")
    }

    @Test
    fun undefinedVariableIsReported() {
        val engine = JavaEngine()
        val source = """
            public class Main {
                public void m() {
                    int x = undefinedVariable;
                }
            }
        """.trimIndent()
        val errors = engine.diagnose("/demo/Main.java", source).filter { it.severity == Severity.ERROR }
        assertTrue(errors.isNotEmpty(), "au moins une erreur attendue")
        assertTrue(
            errors.any { it.message.contains("undefinedVariable") },
            "le message nomme undefinedVariable : ${errors.map { it.message }}",
        )
    }

    @Test
    fun typeMismatchIsReported() {
        val engine = JavaEngine()
        val errors = engine.diagnose("/demo/Main.java", CorpusCommun.MAIN_ERR)
            .filter { it.severity == Severity.ERROR }
        assertTrue(errors.isNotEmpty())
        assertTrue(
            errors.any { it.message.contains("mismatch", ignoreCase = true) },
            "le message porte « mismatch » : ${errors.map { it.message }}",
        )
    }

    @Test
    fun voidMethodReturnIsReported() {
        val engine = JavaEngine()
        val source = """
            public class Main {
                public void m() {
                    return 42;
                }
            }
        """.trimIndent()
        val errors = engine.diagnose("/demo/Main.java", source).filter { it.severity == Severity.ERROR }
        assertTrue(errors.isNotEmpty())
        assertTrue(
            errors.any { it.message.contains("void", ignoreCase = true) },
            "« Void methods cannot return a value » attendu : ${errors.map { it.message }}",
        )
    }

    @Test
    fun brokenCodeStillYieldsLocatedDiagnostics() {
        val engine = JavaEngine()
        val source = """
            public class Main {
                void m() { if (x.
            """.trimIndent()
        val diagnostics = engine.diagnose("/demo/Main.java", source)
        assertTrue(diagnostics.isNotEmpty(), "code cassé : diagnostics non vides")
        for (diagnostic in diagnostics) {
            assertTrue(
                diagnostic.range.endOffset > diagnostic.range.startOffset ||
                    diagnostic.range.endOffset == diagnostic.range.startOffset + 1,
                "plage localisée (au plus dégénérée de 1) : ${diagnostic.range} — ${diagnostic.message}",
            )
        }
    }

    @Test
    fun crossFileResolutionFromSourceRoot() {
        val root = Files.createTempDirectory("fiche013-racine")
        val pkg = root.resolve("demo")
        Files.createDirectories(pkg)
        pkg.resolve("Helper.java").writeText(
            """
            package demo;
            public class Helper {
                public static final int ANSWER = 42;
            }
            """.trimIndent(),
        )
        val source = """
            public class Main {
                public int reponse() {
                    return demo.Helper.ANSWER;
                }
            }
        """.trimIndent()
        val engine = JavaEngine(roots = listOf(root))
        val errors = engine.diagnose("/demo/Main.java", source).filter { it.severity == Severity.ERROR }
        assertEquals(0, errors.size, "résolution inter-fichiers sans build — reçues : ${errors.map { it.message }}")
    }

    @Test
    fun jarClasspathResolvesTypes() {
        // Le jar de classpath est localisé dynamiquement : le jar JUnit du
        // runtime de test (fiche 013 : « jar JUnit du classpath de test »).
        val jarJupiter = locateJarJupiter()
        assertNotNull(jarJupiter, "jar JUnit Jupiter localisé dans le runtime de test")
        val source = """
            public class Main {
                @org.junit.jupiter.api.Test
                public void essai() {
                }
            }
        """.trimIndent()
        val engine = JavaEngine(jars = listOf(jarJupiter!!))
        val errors = engine.diagnose("/demo/Main.java", source).filter { it.severity == Severity.ERROR }
        assertEquals(0, errors.size, "résolution binaire depuis le jar — reçues : ${errors.map { it.message }}")
    }

    /** Localise le jar junit-jupiter-api du classpath de test courant. */
    private fun locateJarJupiter(): Path? {
        val classe = org.junit.jupiter.api.Test::class.java
        val url = classe.protectionDomain.codeSource.location
        return try {
            Path.of(url.toURI())
        } catch (_: Exception) {
            null
        }
    }
}
