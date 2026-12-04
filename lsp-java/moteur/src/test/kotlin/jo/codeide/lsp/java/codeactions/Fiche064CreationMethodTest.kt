package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fiche 064 — CreateMethodFixTest : le quick-fix « Créer la méthode »
 * (famille UNDEFINED_METHOD) — stub `private [static]` inséré APRÈS la
 * méthode englobante, types des paramètres déduits des ARGUMENTS
 * STRUCTURÉS du diagnostic ecj, retour `void` (appel-instruction) ou
 * `Object` (appel-expression), corps en `UnsupportedOperationException`.
 *
 * Les diagnostics viennent du VRAI moteur (diagnose) — plage et arguments
 * réels, pas synthétiques ; le premier comportement RE-DIAGNOSE le texte
 * corrigé et exige la disparition de l'erreur (« 0 UndefinedMethod après
 * correction » — critère de sortie de l'étage N6).
 *
 * Gate requalifiée (note de réécriture fiche 063 appliquée au montage de
 * la fiche 064) : l'hypothèse android.jar de `@BeforeAll` était un artefact
 * du montage vendored — la réécriture n'a besoin que de l'image jrt du JDK
 * (UndefinedMethod ne consulte pas android.jar) ; le banc s'exécute partout
 * où le moteur est utilisable.
 */
class Fiche064CreationMethodTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path

        /** L'ID ecj d'UndefinedMethod — le seul qui porte le correcteur. */
        const val ID_UNDEFINED_METHOD = 67108964L

        val SOURCE_MAIN = """
            package demo;

            public class Main {
                void run() {
                    compute(1, "x");
                }
            }
        """.trimIndent()

        val SOURCE_ASSIGN = """
            package demo;

            public class Assign {
                void run() {
                    int r = compute(1);
                    System.out.println(r);
                }
            }
        """.trimIndent()

        val SOURCE_STAT = """
            package demo;

            public class Stat {
                static void s() {
                    compute(1);
                }
            }
        """.trimIndent()

        val SOURCE_OTHER = """
            package demo;

            public class Other {
                void run() {
                    "abc".noSuchMethod(1);
                }
            }
        """.trimIndent()

        val SOURCE_FQN = """
            package demo;

            public class Fqn {
                void run(java.util.List<String> items) {
                    process(items);
                }
            }
        """.trimIndent()

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("creation-methode-064")
            val directory = Files.createDirectories(PROJECT.resolve("demo"))
            directory.resolve("Main.java").writeText(SOURCE_MAIN)
            directory.resolve("Assign.java").writeText(SOURCE_ASSIGN)
            directory.resolve("Stat.java").writeText(SOURCE_STAT)
            directory.resolve("Other.java").writeText(SOURCE_OTHER)
            directory.resolve("Fqn.java").writeText(SOURCE_FQN)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — création de méthode ignorée")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            if (this::ENGINE.isInitialized) ENGINE.dispose()
        }

        /** Le diagnostic UndefinedMethod RÉEL du moteur sur une source. */
        fun undefinedMethod(path: String, source: String) =
            ENGINE.diagnose(path, source).firstOrNull { it.code == ID_UNDEFINED_METHOD.toString() }

        /** Les actions du service pour TOUS les UndefinedMethod de la source. */
        fun creations(path: String, source: String): List<ActionCode> {
            val service = ServiceActionsCode(ENGINE)
            return ENGINE.diagnose(path, source)
                .filter { it.code == ID_UNDEFINED_METHOD.toString() }
                .flatMap { service.actions(path, source, it) }
                .filter { it.kind == "quickfix.create.method" }
        }
    }

    // ---- 1. statementCallCreatesVoidPrivateMethod ----------------------- //

    @Test
    fun `statementCallCreatesVoidPrivateMethod`() {
        val path = "/demo/Main.java"
        val diagnostic = undefinedMethod(path, SOURCE_MAIN)
        assertNotNull(diagnostic, "le diagnostic UndefinedMethod réel est présent")
        val creations = creations(path, SOURCE_MAIN)
        assertEquals(1, creations.size, "une action quickfix.create.method")
        val fixed = creations[0].preview(SOURCE_MAIN)

        // Le stub : private void, paramètres arg0/arg1 typés depuis les
        // arguments structurés du diagnostic.
        assertTrue(
            fixed.contains("private void compute(int arg0, String arg1) {"),
            "le stub inséré est « private void compute(int arg0, String arg1) { »",
        )
        assertTrue(
            fixed.contains("throw new UnsupportedOperationException(\"TODO: compute\");"),
            "le corps imposé est « throw new UnsupportedOperationException(\"TODO: compute\"); »",
        )
        // L'insertion se fait APRÈS la méthode englobante run().
        val closingRun = fixed.indexOf("}", fixed.indexOf("void run()"))
        assertTrue(
            fixed.indexOf("private void compute") > closingRun,
            "le stub est inséré APRÈS la méthode englobante run()",
        )
        // La boucle est bouclée : le texte corrigé re-diagnostiqué ne
        // contient PLUS AUCUN UndefinedMethod (compte exact).
        val after = ENGINE.diagnose(path, fixed)
        assertEquals(
            0,
            after.count { it.code == ID_UNDEFINED_METHOD.toString() },
            "0 UndefinedMethod après correction (borne de la fiche)",
        )
    }

    // ---- 2. assignmentCallCreatesObjectReturningMethod ------------------- //

    @Test
    fun `assignmentCallCreatesObjectReturningMethod`() {
        val path = "/demo/Assign.java"
        val diagnostic = undefinedMethod(path, SOURCE_ASSIGN)
        assertNotNull(diagnostic, "le diagnostic UndefinedMethod réel est présent")
        val creations = creations(path, SOURCE_ASSIGN)
        assertEquals(1, creations.size, "une action quickfix.create.method")
        val fixed = creations[0].preview(SOURCE_ASSIGN)
        assertTrue(
            fixed.contains("private Object compute(int arg0) {"),
            "retour Object quand la valeur de l'appel est utilisée (affectation)",
        )
    }

    // ---- 3. staticCallSiteCreatesStaticMethod ---------------------------- //

    @Test
    fun `staticCallSiteCreatesStaticMethod`() {
        val path = "/demo/Stat.java"
        val diagnostic = undefinedMethod(path, SOURCE_STAT)
        assertNotNull(diagnostic, "le diagnostic UndefinedMethod réel est présent")
        val creations = creations(path, SOURCE_STAT)
        assertEquals(1, creations.size, "une action quickfix.create.method")
        val fixed = creations[0].preview(SOURCE_STAT)
        assertTrue(
            fixed.contains("private static void compute(int arg0) {"),
            "le « static » suit le contexte du site d'appel",
        )
    }

    // ---- 4. qualifiedCallOnOtherTypeNotFixed ----------------------------- //

    @Test
    fun `qualifiedCallOnOtherTypeNotFixed`() {
        val path = "/demo/Other.java"
        // Le test ne vérifie le fix que si le diagnostic est présent
        // (vérification conditionnelle explicite de la fiche).
        val diagnostic = undefinedMethod(path, SOURCE_OTHER) ?: return
        val service = ServiceActionsCode(ENGINE)
        val actions = service.actions(path, SOURCE_OTHER, diagnostic)
        assertEquals(
            0,
            actions.count { it.kind == "quickfix.create.method" },
            "jamais de création de méthode pour un appel qualifié sur un autre type",
        )
    }

    // ---- 5. fqnParamsShortenedWithImportEdit ----------------------------- //

    @Test
    fun `fqnParamsShortenedWithImportEdit`() {
        val path = "/demo/Fqn.java"
        val diagnostic = undefinedMethod(path, SOURCE_FQN)
        assertNotNull(diagnostic, "le diagnostic UndefinedMethod réel est présent")
        val creations = creations(path, SOURCE_FQN)
        assertEquals(1, creations.size, "une action quickfix.create.method")
        val fixed = creations[0].preview(SOURCE_FQN)
        // Le stub utilise la forme RACCOURCIE.
        assertTrue(
            fixed.contains("process(List<String> arg0)"),
            "le stub utilise la forme raccourcie « process(List<String> arg0) »",
        )
        // Une édition SÉPARÉE ajoute l'import du type raccourci.
        assertTrue(
            creations[0].edits.any { it.text == "import java.util.List;\n" },
            "une édition séparée ajoute « import java.util.List; »",
        )
        assertTrue(fixed.contains("import java.util.List;"), "l'import est bien posé dans le texte corrigé")
    }
}
