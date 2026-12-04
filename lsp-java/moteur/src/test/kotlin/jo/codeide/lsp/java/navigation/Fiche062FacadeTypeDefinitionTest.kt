package jo.codeide.lsp.java.navigation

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
 * Fiche 062 — TypeDefinitionFacadeTest : `textDocument/typeDefinition`
 * (le type du symbole au caret) et les offsets de `textDocument/definition`
 * sur les gros fichiers réduits par SourceFocuser (> 2000 caractères) —
 * les plages rendues doivent être en coordonnées de la source ORIGINALE.
 *
 * Fixtures du cahier : `Holder` (classe interne `Item` et variable
 * locale), `Box` (référence de type sur soi), `UsesString` (type binaire
 * java.lang.String), `Counts` (type de base int), `BigFile` (générée :
 * 120 lignes de remplissage dans `big()`, au-delà du seuil de réduction).
 */
class Fiche062FacadeTypeDefinitionTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path
        lateinit var DIRECTORY: Path

        val SOURCE_HOLDER = """
            package demo;

            public class Holder {
                class Item {
                    String name;
                }

                public void garder() {
                    Item it = new Item();
                    it.name = "x";
                }
            }
        """.trimIndent()

        val SOURCE_BOX = """
            package demo;

            public class Box {
                public void emballer() {
                    Box b = this;
                }
            }
        """.trimIndent()

        val SOURCE_USES_STRING = """
            package demo;

            public class UsesString {
                public String transformer() {
                    String s = "x";
                    return s;
                }
            }
        """.trimIndent()

        val SOURCE_COUNTS = """
            package demo;

            public class Counts {
                public int compter() {
                    int n = 3;
                    return n;
                }
            }
        """.trimIndent()

        /** La source RÉDUISIBLE : remplissage de 120 lignes dans big() (> seuil 2 000). */
        val SOURCE_BIG_FILE = buildBigFile()

        fun buildBigFile(): String {
            val filling = (1..120).joinToString("\n") { "        int filler$it = $it;" }
            return """
                package demo;

                public class BigFile {
                    public void caller() {
                        big();
                    }

                    public void big() {
                $filling
                    }
                }
            """.trimIndent()
        }

        fun text(name: String): String = DIRECTORY.resolve(name).toFile().readText()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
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

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("fiche062")
            DIRECTORY = Files.createDirectories(PROJECT.resolve("demo"))
            DIRECTORY.resolve("Holder.java").writeText(SOURCE_HOLDER)
            DIRECTORY.resolve("Box.java").writeText(SOURCE_BOX)
            DIRECTORY.resolve("UsesString.java").writeText(SOURCE_USES_STRING)
            DIRECTORY.resolve("Counts.java").writeText(SOURCE_COUNTS)
            DIRECTORY.resolve("BigFile.java").writeText(SOURCE_BIG_FILE)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — fiche ignorée")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** typeDefinition_localVariableResolvesItsDeclaredType — locale → déclaration de son type. */
    @Test
    fun typeDefinitionLocalVariableResolvesItsDeclaredType() {
        val source = text("Holder.java")
        val caret = offsetOf(source, "it.name")
        val targets = ENGINE.typeDefinition("demo/Holder.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertEquals(KindTarget.SOURCE_CURRENT, target.kind, "Item vit dans le fichier courant")
        assertEquals("Item", source.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom Item")
        // Ligne et colonne EXACTES du nom « Item » de la classe interne.
        val attendu = lineCaractere(source, offsetOf(source, "class Item") + "class ".length)
        assertEquals(attendu, lineCaractere(source, target.range.startOffset), "position ligne + colonne exacte du nom")
    }

    /** typeDeclaration_onTypeReferenceResolvesItself — référence de type → sa propre déclaration. */
    @Test
    fun typeDefinitionOnTypeReferenceResolvesItself() {
        val source = text("Box.java")
        val caret = offsetOf(source, "Box b")
        val targets = ENGINE.typeDefinition("demo/Box.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertEquals("Box", source.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom Box")
        val attendu = lineCaractere(source, offsetOf(source, "class Box") + "class ".length)
        assertEquals(attendu, lineCaractere(source, target.range.startOffset), "position exacte du nom")
    }

    /** typeDeclaration_binaryTypeYieldsNoTarget — type binaire → URI synthétique décompilée, plage vide. */
    @Test
    fun typeDefinitionBinaryTypeYieldsSyntheticUri() {
        val source = text("UsesString.java")
        val caret = offsetOf(source, "String s = \"x\"")
        val targets = ENGINE.typeDefinition("demo/UsesString.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertEquals("jdt://decompiled/java/lang/String.java", target.uri, "URI synthétique EXACTE")
        assertEquals(0, target.range.startOffset, "plage VIDE 0:0")
        assertEquals(0, target.range.endOffset, "plage VIDE 0:0")
    }

    /** typeDeclaration_intLiteralYieldsNoTarget — type de base → aucune cible. */
    @Test
    fun typeDefinitionIntYieldsNoTarget() {
        val source = text("Counts.java")
        val caret = offsetOf(source, "int n = 3")
        assertTrue(ENGINE.typeDefinition("demo/Counts.java", source, caret).isEmpty(), "un type de base n'a pas de déclaration")
    }

    /** definition_afterFocusedMethod_landsOnExactOriginalOffset — offsets sur source réduite. */
    @Test
    fun definitionAfterFocusedMethodLandsOnExactOriginalOffset() {
        val source = text("BigFile.java")
        assertTrue(source.length > 2000, "fixture au-delà du seuil de réduction (${source.length} caractères)")
        val caret = offsetOf(source, "big();")
        val targets = ENGINE.definition("demo/BigFile.java", source, caret)
        assertTrue(targets.isNotEmpty(), "au moins 1 cible")
        val target = targets.first()
        assertEquals("big", source.substring(target.range.startOffset, target.range.endOffset), "la première cible désigne le NOM « big »")
        // Position EXACTE dans la source ORIGINALE — pas en coordonnées réduites.
        val attendu = lineCaractere(source, offsetOf(source, "public void big()") + "public void ".length)
        assertEquals(attendu, lineCaractere(source, target.range.startOffset), "ligne et colonne exactes de la source ORIGINALE")
        assertNotNull(target.range)
    }
}
