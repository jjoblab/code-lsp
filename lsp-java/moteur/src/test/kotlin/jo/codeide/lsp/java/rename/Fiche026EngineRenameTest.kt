package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fiche 026 — EcjRenameEngineTest : le moteur de renommage sûr
 * STRUCTUREL — identification de cible par BINDINGS (méthode, champ,
 * locale, type — clé structurelle « kind:paquet.Classe.membre »),
 * collecte des références (déclaration + usages simples et qualifiés +
 * imports + constructeurs pour un type), non-retouchage des homonymes
 * d'une autre classe, balayage multi-fichiers des racines sources et
 * court-circuit file-local des locales.
 *
 * Fixtures du cahier : classes `demo.Main`, `demo.Other`, `demo.Config`
 * (un fichier) ; un projet avec `demo/Helper.java` (source réelle) et
 * `app/Main.java` (import + extends) ; un projet multi-fichiers
 * `demo` avec `User` (champ `name`), `Printer` (usage qualifié
 * `user.name`), `Order` (champ homonyme `name`) et `Unrelated`
 * (méthode `name()` sans le champ).
 */
class Fiche026EngineRenameTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path
        lateinit var ROOT_A: Path
        lateinit var ROOT_B: Path
        lateinit var ROOT_C: Path

        val SOURCE_MAIN = """
            package demo;

            public class Main {
                int counter;

                public Main() {
                }

                public void greet() {
                }

                public int get() {
                    return 0;
                }

                public int next() {
                    int total = counter + 1;
                    counter = total;
                    counter++;
                    return 0;
                }

                public int appelHomonyme(Other other) {
                    get();
                    return other.get();
                }

                public int lireDelai() {
                    Config config = new Config();
                    return config.timeout;
                }
            }

            class Other {
                public int get() {
                    return 1;
                }
            }

            class Config {
                int timeout;
            }
        """.trimIndent()

        val SOURCE_HELPER = """
            package demo;

            public class Helper {
                public void secourir() {
                }
            }
        """.trimIndent()

        val SOURCE_MAIN_EXTENDED = """
            package app;

            import demo.Helper;

            public class Main extends Helper {
                public Main() {
                }
            }
        """.trimIndent()

        val SOURCE_USER = """
            package demo;

            public class User {
                String name;

                public String getName() {
                    return name;
                }
            }
        """.trimIndent()

        val SOURCE_PRINTER = """
            package demo;

            public class Printer {
                public String rendre(User user) {
                    return user.name;
                }
            }
        """.trimIndent()

        val SOURCE_ORDER = """
            package demo;

            public class Order {
                String name;
            }
        """.trimIndent()

        val SOURCE_UNRELATED = """
            package demo;

            public class Unrelated {
                public int name() {
                    return 1;
                }
            }
        """.trimIndent()

        fun text(root: Path, name: String): String = root.resolve(name).toFile().readText()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        /** La ligne contenant l'offset (vérification « ligne import »). */
        fun lineA(source: String, offset: Int): String {
            var start = 0
            for (i in 0 until offset) {
                if (source[i] == '\n') start = i + 1
            }
            var end = source.indexOf('\n', offset)
            if (end < 0) end = source.length
            return source.substring(start, end)
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("renommage-026")
            ROOT_A = Files.createDirectories(PROJECT.resolve("a/demo")).parent!!
            ROOT_B = Files.createDirectories(PROJECT.resolve("b/demo")).parent!!
            ROOT_C = Files.createDirectories(PROJECT.resolve("c/demo")).parent!!
            Files.createDirectories(PROJECT.resolve("b/app"))
            ROOT_A.resolve("demo/Main.java").writeText(SOURCE_MAIN)
            ROOT_B.resolve("demo/Helper.java").writeText(SOURCE_HELPER)
            ROOT_B.resolve("app/Main.java").writeText(SOURCE_MAIN_EXTENDED)
            ROOT_C.resolve("demo/User.java").writeText(SOURCE_USER)
            ROOT_C.resolve("demo/Printer.java").writeText(SOURCE_PRINTER)
            ROOT_C.resolve("demo/Order.java").writeText(SOURCE_ORDER)
            ROOT_C.resolve("demo/Unrelated.java").writeText(SOURCE_UNRELATED)
            ENGINE = JavaEngine(
                roots = listOf(ROOT_A, ROOT_B, ROOT_C),
                jars = emptyList(),
                compliance = "17",
            )
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — renommage ignoré")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** targetAtOnMethodDeclaration — cible méthode à la déclaration. */
    @Test
    fun targetAtOnMethodDeclaration() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "void greet()") + "void ".length
        val target = ENGINE.targetRenameA("demo/Main.java", source, caret)
        assertNotNull(target, "la cible est servie")
        assertEquals("greet", target.nameCurrent, "oldName « greet »")
        assertEquals("method", target.kindLabel, "kind « method »")
        assertTrue(target.keyStructural!!.startsWith("method:demo.Main.greet("), "clé structurelle : ${target.keyStructural}")
    }

    /** targetAtOnField — cible champ, clé exacte. */
    @Test
    fun targetAtOnField() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "int counter;") + "int ".length
        val target = ENGINE.targetRenameA("demo/Main.java", source, caret)
        assertNotNull(target, "la cible est servie")
        assertEquals("field", target.kindLabel, "kind « field »")
        assertEquals("field:demo.Main.counter", target.keyStructural, "clé exacte")
    }

    /** targetAtOnLocalIsFileLocal — une locale est file-local. */
    @Test
    fun targetAtOnLocalIsFileLocal() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "int total =") + "int ".length
        val target = ENGINE.targetRenameA("demo/Main.java", source, caret)
        assertNotNull(target, "la cible est servie")
        assertTrue(target.fileLocal, "le renommage ne sortira pas du fichier")
    }

    /** targetAtOnType — cible type, clé exacte. */
    @Test
    fun targetAtOnType() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "class Main {") + "class ".length
        val target = ENGINE.targetRenameA("demo/Main.java", source, caret)
        assertNotNull(target, "la cible est servie")
        assertTrue(target.isType, "isType")
        assertEquals("type:demo.Main", target.keyStructural, "clé exacte")
    }

    /** targetAtOutsideNameIsNull — hors nom : null. */
    @Test
    fun targetAtOutsideNameIsNull() {
        val source = text(ROOT_A, "demo/Main.java")
        assertNull(ENGINE.targetRenameA("demo/Main.java", source, 0), "offset 0 : aucune cible")
    }

    /** referencesIncludeDeclarationAndUses — 4 occurrences couvrant exactement « counter ». */
    @Test
    fun referencesIncludeDeclarationAndUses() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "int counter;") + "int ".length
        val occurrences = ENGINE.renameProject("demo/Main.java", source, caret)
            .filterKeys { it.endsWith("demo/Main.java") }
            .values.flatten()
        assertEquals(4, occurrences.size, "1 déclaration + 3 usages : ${occurrences.size}")
        for (occurrence in occurrences) {
            assertEquals(
                "counter",
                source.substring(occurrence.range.startOffset, occurrence.range.endOffset),
                "CHAQUE occurrence couvre exactement « counter »",
            )
        }
    }

    /** homonymMethodOfDifferentClassIsNotRenamed — l'appel other.get() n'est PAS retouché. */
    @Test
    fun homonymMethodOfDifferentClassIsNotRenamed() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "public int get()") + "public int ".length
        val occurrences = ENGINE.renameProject("demo/Main.java", source, caret)
            .filterKeys { it.endsWith("demo/Main.java") }
            .values.flatten()
        assertEquals(2, occurrences.size, "déclaration + appel nu (l'homonyme Other.get est exclu)")
        val startQualifie = offsetOf(source, "other.get();") + "other.".length
        for (occurrence in occurrences) {
            assertTrue(
                occurrence.range.startOffset != startQualifie,
                "l'appel qualifié other.get() n'est PAS retouché",
            )
            assertEquals("get", source.substring(occurrence.range.startOffset, occurrence.range.endOffset))
        }
    }

    /** qualifiedFieldReferenceIsCaught — usage qualifié de champ capté. */
    @Test
    fun qualifiedFieldReferenceIsCaught() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "int timeout;") + "int ".length
        val target = ENGINE.targetRenameA("demo/Main.java", source, caret)
        assertNotNull(target, "la cible est servie")
        assertEquals("field:demo.Config.timeout", target.keyStructural, "clé exacte")
        val occurrences = ENGINE.renameProject("demo/Main.java", source, caret)
            .filterKeys { it.endsWith("demo/Main.java") }
            .values.flatten()
        assertEquals(2, occurrences.size, "déclaration + usage qualifié (même fichier, autre classe)")
    }

    /** typeRenameIncludesDeclarationConstructorAndImports — l'import est retouché. */
    @Test
    fun typeRenameIncludesDeclarationConstructorAndImports() {
        val source = text(ROOT_B, "app/Main.java")
        val caret = offsetOf(source, "import demo.Helper;") + "import demo.".length
        val target = ENGINE.targetRenameA("app/Main.java", source, caret)
        assertNotNull(target, "cible sur le segment d'import")
        assertEquals("type:demo.Helper", target.keyStructural, "le segment importé vise le type")
        val perFile = ENGINE.renameProject("app/Main.java", source, caret)
        val total = perFile.values.sumOf { it.size }
        assertTrue(total >= 2, "≥ 2 occurrences (import + extends + déclaration) : $total")
        val occurrencesMain = perFile.filterKeys { it.endsWith("app/Main.java") }.values.flatten()
        val onImport = occurrencesMain.any { lineA(source, it.range.startOffset).trim().startsWith("import") }
        assertTrue(onImport, "l'IMPORT est retouché (une occurrence vit sur une ligne « import »)")
    }

    /** constructorDeclarationCountsForTypeRename — le constructeur compte pour le type. */
    @Test
    fun constructorDeclarationCountsForTypeRename() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "public Main()") + "public ".length
        val target = ENGINE.targetRenameA("demo/Main.java", source, caret)
        assertNotNull(target, "la cible est servie")
        assertTrue(target.isType, "la cible prise sur le constructeur est le TYPE")
        val occurrences = ENGINE.renameProject("demo/Main.java", source, caret)
            .filterKeys { it.endsWith("demo/Main.java") }
            .values.flatten()
        assertEquals(2, occurrences.size, "« class Main » + « Main() » : ${occurrences.size}")
        for (occurrence in occurrences) {
            assertEquals("Main", source.substring(occurrence.range.startOffset, occurrence.range.endOffset))
        }
    }

    /** projectRenameSweepsSourceRoots — balayage projet multi-fichiers, homonymes exclus. */
    @Test
    fun projectRenameSweepsSourceRoots() {
        val source = text(ROOT_C, "demo/User.java")
        val caret = offsetOf(source, "String name;") + "String ".length
        val perFile = ENGINE.renameProject("demo/User.java", source, caret)
        val user = perFile.entries.firstOrNull { it.key.endsWith("demo/User.java") }
        val printer = perFile.entries.firstOrNull { it.key.endsWith("demo/Printer.java") }
        assertNotNull(user, "User.java est dans la map")
        assertNotNull(printer, "Printer.java est dans la map")
        assertEquals(2, user.value.size, "User : déclaration + return name")
        assertEquals(1, printer.value.size, "Printer : user.name")
        assertTrue(perFile.keys.none { it.endsWith("demo/Order.java") }, "Order.java est ABSENT (homonyme non retouché)")
        assertTrue(perFile.keys.none { it.endsWith("demo/Unrelated.java") }, "Unrelated non retouché")
    }

    /** fileLocalRenameSkipsProjectSweep — file-local : pas de balayage projet. */
    @Test
    fun fileLocalRenameSkipsProjectSweep() {
        val source = text(ROOT_A, "demo/Main.java")
        val caret = offsetOf(source, "int total =") + "int ".length
        val perFile = ENGINE.renameProject("demo/Main.java", source, caret)
        assertEquals(1, perFile.size, "UNE seule entrée (le fichier courant) : ${perFile.keys}")
        val occurrences = perFile.values.first()
        assertEquals(2, occurrences.size, "déclaration + usage")
        for (occurrence in occurrences) {
            assertEquals("total", source.substring(occurrence.range.startOffset, occurrence.range.endOffset))
        }
    }
}
