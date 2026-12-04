package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fiche 060 — NavigationFacadeTest : `textDocument/implementation` (GO TO
 * « Implementations » — les héritiers DIRECTS du type en contexte,
 * multi-fichiers par balayage des racines sources) et
 * `textDocument/superDefinition` (GO TO « Super » — le membre outrépassé
 * dans chaque supertype, sinon les supertypes DIRECTS du type en
 * contexte).
 *
 * Fixtures du cahier : `Base`/`ImplA`/`ImplB` (héritage de classe),
 * `Greeter`/`EnGreeter` (implémentation d'interface), `Nest` (sous-classe
 * imbriquée dans le même fichier), `Solo` (sans descendance), `MyThread`
 * (supertype BINAIRE java.lang.Thread — aucune source navigable).
 */
class Fiche060FacadeNavigationTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path
        lateinit var DIRECTORY: Path

        val SOURCE_BASE = """
            package demo;

            public class Base {
                int counter;

                public void run() {
                }
            }
        """.trimIndent()

        val SOURCE_IMPL_A = """
            package demo;

            public class ImplA extends Base {
                String tag = "a";

                @Override
                public void run() {
                }
            }
        """.trimIndent()

        val SOURCE_IMPL_B = """
            package demo;

            public class ImplB extends Base {
            }
        """.trimIndent()

        val SOURCE_MAIN = """
            package demo;

            public class Main {
                public void use(Base b) {
                    b.run();
                }
            }
        """.trimIndent()

        val SOURCE_GREETER = """
            package demo;

            public interface Greeter {
                String greet();
            }
        """.trimIndent()

        val SOURCE_EN_GREETER = """
            package demo;

            public class EnGreeter implements Greeter {
                public String greet() {
                    return "hello";
                }
            }
        """.trimIndent()

        val SOURCE_NEST = """
            package demo;

            public class Nest {
                int tag;

                class Inner extends Nest {
                }
            }
        """.trimIndent()

        val SOURCE_SOLO = """
            package demo;

            public class Solo {
                int tag;
            }
        """.trimIndent()

        val SOURCE_MY_THREAD = """
            package demo;

            public class MyThread extends Thread {
                int tag;
            }
        """.trimIndent()

        fun text(name: String): String = DIRECTORY.resolve(name).toFile().readText()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("fiche060")
            DIRECTORY = Files.createDirectories(PROJECT.resolve("demo"))
            DIRECTORY.resolve("Base.java").writeText(SOURCE_BASE)
            DIRECTORY.resolve("ImplA.java").writeText(SOURCE_IMPL_A)
            DIRECTORY.resolve("ImplB.java").writeText(SOURCE_IMPL_B)
            DIRECTORY.resolve("Main.java").writeText(SOURCE_MAIN)
            DIRECTORY.resolve("Greeter.java").writeText(SOURCE_GREETER)
            DIRECTORY.resolve("EnGreeter.java").writeText(SOURCE_EN_GREETER)
            DIRECTORY.resolve("Nest.java").writeText(SOURCE_NEST)
            DIRECTORY.resolve("Solo.java").writeText(SOURCE_SOLO)
            DIRECTORY.resolve("MyThread.java").writeText(SOURCE_MY_THREAD)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — fiche ignorée")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** implementation_typeReference_findsCrossFileSubtypes — référence de type → héritiers inter-fichiers. */
    @Test
    fun implementationTypeReferenceFindsCrossFileSubtypes() {
        val source = text("Main.java")
        val caret = offsetOf(source, "use(Base b") + "use(".length
        val targets = ENGINE.implementation("demo/Main.java", source, caret)
        assertEquals(2, targets.size, "2 cibles exactement (ImplA et ImplB)")
        val perName = targets.associateBy { it.nameSimple }
        assertTrue("ImplA" in perName && "ImplB" in perName, "les deux héritiers directs : ${targets.map { it.nameSimple }}")
        for ((name, target) in perName) {
            assertTrue(target.path!!.endsWith("demo/$name.java"), "$name vit dans SON fichier")
            val textFile = target.path.toFile().readText()
            val attendu = lineCaractere(textFile, offsetOf(textFile, "class $name") + "class ".length)
            assertEquals(
                attendu,
                lineCaractere(textFile, target.range.startOffset),
                "la cible est positionnée sur le NOM de classe $name (ligne + colonne exactes)",
            )
            assertEquals("$name", textFile.substring(target.range.startOffset, target.range.endOffset), "le jeton visé est le nom")
        }
    }

    /** implementation_insideClass_findsSubtypes — caret dans la classe → classe englobante. */
    @Test
    fun implementationInsideClassFindsSubtypes() {
        val source = text("Base.java")
        val caret = offsetOf(source, "counter")
        val targets = ENGINE.implementation("demo/Base.java", source, caret)
        assertEquals(2, targets.size, "le contexte retombe sur la classe ENGLOBANTE (Base) → 2 cibles")
    }

    /** implementation_noSubclass_yieldsEmpty — sans descendance → vide. */
    @Test
    fun implementationNoSubclassYieldsEmpty() {
        val source = text("Solo.java")
        val caret = offsetOf(source, "tag")
        assertTrue(ENGINE.implementation("demo/Solo.java", source, caret).isEmpty(), "aucune sous-classe → liste VIDE")
    }

    /** implementation_interfaceImplementors — implémenteurs d'une interface. */
    @Test
    fun implementationInterfaceImplementors() {
        val source = text("EnGreeter.java")
        val caret = offsetOf(source, "implements Greeter") + "implements ".length
        val targets = ENGINE.implementation("demo/EnGreeter.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/EnGreeter.java"), "l'implémentante est EnGreeter")
        val textFile = target.path.toFile().readText()
        val attendu = lineCaractere(textFile, offsetOf(textFile, "class EnGreeter") + "class ".length)
        assertEquals(attendu, lineCaractere(textFile, target.range.startOffset), "colonne exacte du nom de classe")
        assertEquals("EnGreeter", textFile.substring(target.range.startOffset, target.range.endOffset))
    }

    /** implementation_nestedSubclass_sameFile — sous-classe imbriquée même fichier. */
    @Test
    fun implementationNestedSubclassSameFile() {
        val source = text("Nest.java")
        val caret = offsetOf(source, "int tag")
        val targets = ENGINE.implementation("demo/Nest.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertEquals("Inner", target.nameSimple, "la sous-classe imbriquée Inner")
        assertTrue(target.path!!.endsWith("demo/Nest.java"), "dans le MÊME fichier")
        val attendu = lineCaractere(source, offsetOf(source, "class Inner") + "class ".length)
        assertEquals(attendu, lineCaractere(source, target.range.startOffset), "colonne exacte de « class Inner »")
        assertEquals("Inner", source.substring(target.range.startOffset, target.range.endOffset))
    }

    /** super_onOverridingMethod_findsBaseMethod — super sur une redéfinition → méthode de base. */
    @Test
    fun superOnOverridingMethodFindsBaseMethod() {
        val source = text("ImplA.java")
        val caret = offsetOf(source, "public void run()")
        val targets = ENGINE.superDefinition("demo/ImplA.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/Base.java"), "la méthode de base vit dans Base.java")
        val textBase = target.path.toFile().readText()
        assertEquals("run", textBase.substring(target.range!!.startOffset, target.range!!.endOffset), "la plage désigne le NOM « run » dans la source de Base")
        assertEquals("run  ·  Base", target.label, "libellé exact du picker")
    }

    /** super_onTypeInsideImpl_findsBaseClass — super hors membre outrépassant → supertype direct. */
    @Test
    fun superOnTypeInsideImplFindsBaseClass() {
        val source = text("ImplA.java")
        val caret = offsetOf(source, "tag = \"a\"")
        val targets = ENGINE.superDefinition("demo/ImplA.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/Base.java"), "le supertype DIRECT de ImplA")
        val textBase = target.path.toFile().readText()
        assertEquals("Base", textBase.substring(target.range!!.startOffset, target.range!!.endOffset), "plage sur le NOM « Base »")
        assertEquals("Base  ·  demo", target.label, "libellé exact du picker")
    }

    /** super_binarySupertype_yieldsEmpty — supertype binaire → vide. */
    @Test
    fun superBinarySupertypeYieldsEmpty() {
        val source = text("MyThread.java")
        val caret = offsetOf(source, "int tag")
        assertTrue(
            ENGINE.superDefinition("demo/MyThread.java", source, caret).isEmpty(),
            "un supertype binaire (java.lang.Thread) n'a pas de source projet",
        )
    }

    /** super_overriddenViaInvocation_findsBaseMethod — super via une invocation → vide. */
    @Test
    fun superOverriddenViaInvocationYieldsEmpty() {
        val source = text("Main.java")
        val caret = offsetOf(source, "b.run()") + 2
        assertTrue(
            ENGINE.superDefinition("demo/Main.java", source, caret).isEmpty(),
            "rien au-dessus de la méthode liée (Base.run), et la retombée (Main → Object, binaire) ne donne aucune cible source",
        )
    }

    /** implementation_interfaceMethodReference_findsImplementor — sur la propre déclaration de l'interface. */
    @Test
    fun implementationInterfaceDeclarationFindsImplementor() {
        val source = text("Greeter.java")
        val caret = offsetOf(source, "interface Greeter") + "interface ".length
        val targets = ENGINE.implementation("demo/Greeter.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        assertTrue(targets.first().path!!.endsWith("demo/EnGreeter.java"), "les implémentations de l'interface")
    }

        /** La position ligne/caractère (0-indexées) d'un offset — le miroir LSP du test. */
        fun lineCaractere(source: String, offset: Int): Pair<Int, Int> {
            var line = 0
            var startLine = 0
            for (i in 0 until offset) {
                if (source[i] == '\n') {
                    line++
                    startLine = i + 1
                }
            }
            return line to (offset - startLine)
        }

        /** La ligne contenant l'offset (vérification ligne du cahier). */
        fun lineOf(source: String, offset: Int): String {
            val start = source.lastIndexOf('\n', offset - 1).let { if (it < 0) 0 else it + 1 }
            val end = source.indexOf('\n', offset).let { if (it < 0) source.length else it }
            return source.substring(start, end)
        }
}
