package jo.codeide.lsp.java

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Fumée du noyau N1 — vérification d'intégrité du pont ecj avant la suite
 * du cahier (usage interne de mise au point, conservé comme banc minimal).
 */
class FumeeNoyauTest {

    private val mainOk = """
        public class Main {
            public static void main(String[] args) {
                String message = "Hello, " + args.length;
                System.out.println(message);
            }
        }
    """.trimIndent()

    private val mainErr = """
        public class Main {
            public static void main(String[] args) {
                String s = 42;
            }
        }
    """.trimIndent()

    @Test
    fun diagnoseCodeValidZeroError() {
        val engine = JavaEngine()
        assertTrue(engine.isLikelyUsable(), "l'image jrt du runtime doit rendre le moteur utilisable")
        val diagnostics = engine.diagnose("/demo/Main.java", mainOk)
        val errors = diagnostics.filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
        assertEquals(0, errors.size, "code valide : 0 erreur — reçues : ${errors.map { it.message }}")
    }

    @Test
    fun diagnoseMismatchSignale() {
        val engine = JavaEngine()
        val diagnostics = engine.diagnose("/demo/Main.java", mainErr)
        val errors = diagnostics.filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
        assertTrue(errors.isNotEmpty(), "au moins une erreur attendue")
        assertTrue(errors.any { it.message.contains("mismatch", ignoreCase = true) }, "message mismatch attendu : ${errors.map { it.message }}")
    }
}
