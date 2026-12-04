package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.diagnostics.ServiceDiagnostics
import jo.codeide.lsp.java.internal.NatureItem
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 028 — EcjSyntaxInstantTest : lot h4 « LSP instantané » — le régime
 * de repli quand la plateforme manque (classpath vide AVANT la première
 * sync, jdkHome sans `lib/modules`).
 */
class Fiche028FallbackSyntaxTest {

    /** Home factice SANS lib/modules : image jrt neutralisée. */
    private val falseJdk: Path = Files.createTempDirectory("fiche028-fauxjdk")

    private fun engineFallback(): JavaEngine = JavaEngine(jdkHome = falseJdk)

    private val syntaxBroken = """
        public class Test {
            public void m() {
                int x = 42
                System.out.println(x;
            }
        }
    """.trimIndent()

    private val saineNonResolved = """
        public class Test {
            public void m() {
                String s = "x";
                System.out.println(s);
            }
        }
    """.trimIndent()

    private val complet = """
        public class Main {
            private int compteurTotal = 0;

            public void premiere() {
                int localePremiere = 1;
                compteurTotal = compteurTotal + localePremiere;
            }

            public void seconde(String parametre) {
                int localeSeconde = 2;
                compteurTotal = compteurTotal + localeSeconde;
            }
        }
    """.trimIndent()

    @Test
    fun preconditionTheEngineWithoutPlateformeIsUnusable() {
        val engine = engineFallback()
        assertFalse(engine.isLikelyUsable(), "classpath vide + jdkHome sans lib/modules : régime instantané")
    }

    @Test
    fun theSyntaxBrokenRendSesErrorsWithoutPlateforme() {
        val engine = engineFallback()
        val diagnostics = engine.diagnoseSyntax("/Test.java", syntaxBroken)
        assertTrue(
            diagnostics.any { it.severity == Severity.ERROR },
            "au moins un diagnostic ERROR (garantie ①)",
        )
        for (diagnostic in diagnostics) {
            assertTrue(diagnostic.range.startOffset >= 0, "startOffset >= 0")
            assertTrue(diagnostic.range.endOffset > diagnostic.range.startOffset, "endOffset > startOffset")
        }
    }

    @Test
    fun theSourceSaineNonResolvedResteQuiet() {
        val engine = engineFallback()
        val diagnostics = engine.diagnoseSyntax("/Test.java", saineNonResolved)
        assertEquals(0, diagnostics.size, "garantie ② : zéro « cannot be resolved » fabriqué par le repli")
    }

    @Test
    fun diagnoseSyntaxTriPerOffset() {
        val engine = engineFallback()
        val diagnostics = engine.diagnoseSyntax("/Test.java", syntaxBroken)
        assertTrue(diagnostics.size >= 2, "les deux fautes sont signalées")
        assertEquals(diagnostics.map { it.range.startOffset }, diagnostics.map { it.range.startOffset }.sorted(), "tri par offset croissant")
    }

    @Test
    fun theServiceRendTheSyntaxQuandThePlateformeManque() {
        val environment = CompilationEnvironment(jdkHome = falseJdk)
        val service = ServiceDiagnostics(environment)
        val diagnostics = service.diagnose("Test.java", syntaxBroken)
        assertTrue(
            diagnostics.any { it.severity == Severity.ERROR },
            "le service sert la syntaxe en repli (≥ 1 ERROR)",
        )
    }

    @Test
    fun theServiceResteQuietOnOfSainNonResolved() {
        val environment = CompilationEnvironment(jdkHome = falseJdk)
        val service = ServiceDiagnostics(environment)
        val diagnostics = service.diagnose("Test.java", saineNonResolved)
        assertEquals(0, diagnostics.size, "liste VIDE : le repli du service ne fabrique rien")
    }

    @Test
    fun theCompletionSnapshotOfferTheFieldFilterPerPrefix() {
        val engine = engineFallback()
        val items = engine.complete("/Main.java", complet, positionOf(complet, "compteurTotal = compteurTotal + localePremiere;") + 3)
        assertTrue(items.any { it.label == "compteurTotal" && it.nature == NatureItem.FIELD }, "champ compteurTotal proposé (FIELD)")
        assertFalse(items.any { it.label == "premiere" && it.nature == NatureItem.METHOD }, "« premiere » non proposé : le préfixe filtre")
    }

    @Test
    fun theCompletionSnapshotOfferAllLocalesOfTheMethodEnglobante() {
        val engine = engineFallback()
        val items = engine.complete("/Main.java", complet, positionOf(complet, "localeSeconde;") + 7)
        assertTrue(items.any { it.label == "localeSeconde" && it.nature == NatureItem.VARIABLE }, "localeSeconde proposée")
        assertFalse(items.any { it.label == "localePremiere" && it.nature == NatureItem.VARIABLE }, "localePremiere de l'AUTRE méthode non proposée")
    }

    @Test
    fun theCompletionSnapshotOfferAllWordsKeysOfLanguage() {
        val engine = engineFallback()
        // « wh » tapé dans le corps de seconde() : le préfixe filtre les mots-clés.
        val withWh = complet.replace("int localeSeconde = 2;", "int localeSeconde = 2; int wh")
        val position = withWh.indexOf("int wh") + "int wh".length
        val items = engine.complete("/Main.java", withWh, position)
        assertTrue(items.any { it.label == "while" && it.nature == NatureItem.WORD_KEY }, "while (KEYWORD) proposé pour le préfixe « wh »")
    }

    @Test
    fun theCompletionSnapshotNeDevineNoneTypeOfJdk() {
        val engine = engineFallback()
        // « Str » tapé dans un corps : le repli ne connaît que le fichier courant.
        val withStr = complet.replace("int localeSeconde = 2;", "int localeSeconde = 2; int Str")
        val position = withStr.indexOf("int Str") + "int Str".length
        val items = engine.complete("/Main.java", withStr, position)
        assertFalse(items.any { it.label == "String" }, "NI String proposé")
        assertFalse(items.any { it.label == "StringBuilder" }, "NI StringBuilder proposé — zéro devinette de type JDK")
    }

    @Test
    fun theCompletionSnapshotOfferTypesAndMethodsOfFile() {
        val engine = engineFallback()
        // Préfixe VIDE : caret à blanc juste avant « int localeSeconde » dans seconde().
        val position = complet.indexOf("int localeSeconde") - 1
        val items = engine.complete("/Main.java", complet, position)
        assertTrue(items.any { it.label == "Main" && it.nature == NatureItem.CLASSE }, "Main (CLASS) présent")
        assertTrue(items.any { it.label == "seconde" && it.nature == NatureItem.METHOD }, "seconde (METHOD) présent")
        assertTrue(items.any { it.label == "premiere" && it.nature == NatureItem.METHOD }, "premiere (METHOD) présent")
        assertTrue(items.any { it.label == "compteurTotal" && it.nature == NatureItem.FIELD }, "compteurTotal (FIELD) présent")
        assertTrue(items.any { it.label == "parametre" && it.nature == NatureItem.PARAMETER }, "parametre (PARAMETER) présent")
    }

    @Test
    fun theCompletionSnapshotNeRendNeverNull() {
        val engine = engineFallback()
        assertNotNull(engine.complete("/Main.java", "", 0), "source vide : une liste, jamais null")
        assertNotNull(engine.complete("/Main.java", null, 0), "source null : une liste, jamais null")
        assertEquals(0, engine.complete("/Main.java", "", 0).size, "liste éventuellement vide")
    }

    /** Offset du caret pour un préfixe donné : début de l'occurrence + longueur du préfixe. */
    private fun positionOf(source: String, chunk: String): Int = source.indexOf(chunk).coerceAtLeast(0)
}
