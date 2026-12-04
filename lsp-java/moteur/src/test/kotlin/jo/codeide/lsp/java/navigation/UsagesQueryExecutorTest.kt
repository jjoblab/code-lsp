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
 * QueryExecutor des usages (étage N4 — ADR 0014, design intégré) :
 * `references`/`documentHighlight` EXHAUSTIFS par clé de binding sur
 * l'index de mots des sources — le critère de sortie de l'étage :
 *
 *  - **rappel usages = oracle** : la requête INDEXÉE rend EXACTEMENT le
 *    même ensemble que l'oracle (balayage complet + même correspondance) ;
 *  - **`Files.walk` retiré du chemin chaud** : l'index de mots se
 *    construit UNE fois (compteur observable), jamais par requête ;
 *  - l'overlay tampons-ouverts prime sur le disque (le document interrogé
 *    est analysé sur la source DONNÉE) ; l'invalidation par événement
 *    Created découvre les fichiers nouveaux.
 */
class UsagesQueryExecutorTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path
        lateinit var DIRECTORY: Path

        val SOURCE_CALC = """
            package demo;

            public class Calc {
                int memoire;

                public int ajouter(int a, int b) {
                    return a + b;
                }

                public int doubler(int n) {
                    return ajouter(n, n);
                }
            }
        """.trimIndent()

        val SOURCE_VIEW = """
            package demo;

            public class Vue {
                public int rendu(Calc c) {
                    int total = c.ajouter(1, 2);
                    c.memoire = total;
                    total += 3;
                    total++;
                    ++total;
                    c.memoire += 1;
                    int relu = c.memoire;
                    return c.doubler(total);
                }
            }
        """.trimIndent()

        val SOURCE_OTHER = """
            package demo;

            public class Autre {
                public int appel() {
                    Calc c = new Calc();
                    return c.ajouter(3, 4);
                }

                public int ajouter(int x) {
                    return x + 1;
                }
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
            PROJECT = Files.createTempDirectory("usages-qe")
            DIRECTORY = Files.createDirectories(PROJECT.resolve("demo"))
            DIRECTORY.resolve("Calc.java").writeText(SOURCE_CALC)
            DIRECTORY.resolve("Vue.java").writeText(SOURCE_VIEW)
            DIRECTORY.resolve("Autre.java").writeText(SOURCE_OTHER)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — usages ignorés")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** references_methode_rappelEgalOracle — la requête indexée égale l'oracle (rappel 100 %). */
    @Test
    fun referencesMethodCallbackEgalOracle() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "c.ajouter(1, 2)") + 2
        val indexed = ENGINE.references("demo/Vue.java", source, caret)
        val oracle = ENGINE.referencesPerScanComplet("demo/Vue.java", source, caret)
        assertTrue(indexed.isNotEmpty(), "des usages sont trouvés")
        assertTrue(oracle.isNotEmpty(), "l'oracle trouve des usages")
        assertEquals(oracle.toSet(), indexed.toSet(), "rappel usages = oracle (méthode) :\nindexée=$indexed\noracle=$oracle")
    }

    /** references_champ_rappelEgalOracle — un champ, écritures et lectures comprises. */
    @Test
    fun referencesFieldCallbackEgalOracle() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "c.memoire = total") + 2
        val indexed = ENGINE.references("demo/Vue.java", source, caret)
        val oracle = ENGINE.referencesPerScanComplet("demo/Vue.java", source, caret)
        assertTrue(indexed.size >= 3, "déclaration (Calc) + écriture + lecture : ${indexed.size}")
        assertEquals(oracle.toSet(), indexed.toSet(), "rappel usages = oracle (champ)")
    }

    /** references_type_rappelEgalOracle — un type (références de type et allocations). */
    @Test
    fun referencesTypeCallbackEgalOracle() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "Calc c")
        val indexed = ENGINE.references("demo/Vue.java", source, caret)
        val oracle = ENGINE.referencesPerScanComplet("demo/Vue.java", source, caret)
        assertTrue(indexed.size >= 4, "déclaration + références de type + allocation : ${indexed.size}")
        assertEquals(oracle.toSet(), indexed.toSet(), "rappel usages = oracle (type)")
    }

    /** references_homonymes_departages — la clé (propriétaire + arité) départage les homonymes. */
    @Test
    fun referencesHomonymesDepartages() {
        val source = text("Autre.java")
        // L'invocation de Calc.ajouter(int, int) — l'HOMONYME Autre.ajouter(int)
        // (même sélecteur, propriétaire et arité différents) ne doit PAS fuiter.
        val caret = offsetOf(source, "c.ajouter(3, 4)") + 2
        val usages = ENGINE.references("demo/Autre.java", source, caret)
        val files = usages.map { it.path }.distinct()
        assertTrue(files.any { it.endsWith("demo/Calc.java") }, "le déclarant Calc est couvert")
        val occurrencesOther = usages.count { it.path.endsWith("demo/Autre.java") }
        assertEquals(1, occurrencesOther, "seule L'INVOCATION de Autre.java (ni l'homonyme déclaré, ni sa déclaration)")
        assertEquals(true, usages.any { it.isDeclaration }, "la DÉCLARATION de Calc.ajouter est comprise")
    }

    /** filesWalk_retire_du_chemin_chaud — l'index se construit UNE fois pour N requêtes. */
    @Test
    fun filesWalkRemovedOfPathHot() {
        val source = text("Vue.java")
        // Premier appel : la construction froide (balayage + lexage uniques).
        ENGINE.references("demo/Vue.java", source, offsetOf(source, "c.ajouter(1, 2)") + 2)
        val afterFirst = ENGINE.constructionsIndexWords()
        // N requêtes suivantes : plus AUCUN balayage d'arborescence.
        repeat(8) {
            ENGINE.references("demo/Vue.java", source, offsetOf(source, "c.memoire = total") + 2)
            ENGINE.references("demo/Calc.java", text("Calc.java"), offsetOf(text("Calc.java"), "ajouter(n, n)"))
        }
        assertEquals(afterFirst, ENGINE.constructionsIndexWords(), "le compteur de constructions ne bouge plus (Files.walk hors chemin chaud)")
        assertEquals(1, ENGINE.constructionsIndexWords(), "une seule construction froide depuis la naissance")
    }

    /** documentHighlight_variable — lectures et écritures de la locale. */
    @Test
    fun documentHighlightVariableReadsAndEcritures() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "int total =") + "int ".length
        val highlights = ENGINE.highlights("demo/Vue.java", source, caret)
        assertTrue(highlights.size >= 3, "déclaration + écriture (c.memoire = total) + lecture (doubler(total)) : ${highlights.size}")
        val kinds = highlights.map { it.kind }
        assertTrue(KindHighlight.WRITE in kinds, "la déclaration est une ÉCRITURE")
        assertTrue(KindHighlight.READ in kinds, "les lectures sont des LECTURES")
        // Les plages désignent le JETON « total ».
        for (s in highlights) {
            assertEquals("total", source.substring(s.range.startOffset, s.range.endOffset), "plage du jeton total")
        }
    }

    /** Le genre de(s) l'occurrence(s) portée(s) par la LIGNE d'un extrait anchored. */
    private fun kindOfTheLine(source: String, highlights: List<Highlight>, ancre: String): KindHighlight {
        val index = source.indexOf(ancre)
        assertTrue(index >= 0, "ancre absente de la fixture : $ancre")
        val line = source.substring(0, index).count { it == '\n' }
        val kinds = highlights
            .filter { source.substring(0, it.range.startOffset).count { c -> c == '\n' } == line }
            .map { it.kind }
            .distinct()
        assertEquals(1, kinds.size, "un seul genre sur la ligne de « $ancre » — trouvé : $kinds")
        return kinds.single()
    }

    /**
     * documentHighlight_affectations_composées — `+=`, `x++` et `++x`
     * ÉCRIVENT leur cible (vague V-E, G-026 — ADR 0028 (b)). La
     * hiérarchie ecj (Assignment ← CompoundAssignment ← Postfix/Prefix)
     * route ces nœuds hors du pont visit(Assignment) : sans ponts
     * dédiés, une composée était typée LECTURE.
     */
    @Test
    fun documentHighlightAssignmentsComposeesAndIncrements() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "int total =") + "int ".length
        val highlights = ENGINE.highlights("demo/Vue.java", source, caret)

        assertEquals(KindHighlight.WRITE, kindOfTheLine(source, highlights, "int total ="), "la déclaration est une ÉCRITURE")
        assertEquals(KindHighlight.WRITE, kindOfTheLine(source, highlights, "total += 3"), "l'affectation composée += ÉCRIT total")
        assertEquals(KindHighlight.WRITE, kindOfTheLine(source, highlights, "total++"), "le postfixe x++ ÉCRIT total")
        assertEquals(KindHighlight.WRITE, kindOfTheLine(source, highlights, "++total"), "le préfixe ++x ÉCRIT total")
        assertEquals(KindHighlight.READ, kindOfTheLine(source, highlights, "c.memoire = total"), "l'opérande de DROITE est une LECTURE")
        assertEquals(KindHighlight.READ, kindOfTheLine(source, highlights, "doubler(total)"), "l'argument d'appel est une LECTURE")
    }

    /** documentHighlight_champ_composé — le segment écrit d'un champ qualifié (c.memoire += 1) est une ÉCRITURE. */
    @Test
    fun documentHighlightFieldAssignmentComposee() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "c.memoire += 1") + 2 // sur « memoire »
        val highlights = ENGINE.highlights("demo/Vue.java", source, caret)
        assertEquals(3, highlights.size, "3 occurrences du champ dans le document SEUL (écriture simple, composée, lecture) : ${highlights.size}")
        assertEquals(KindHighlight.WRITE, kindOfTheLine(source, highlights, "c.memoire = total"), "l'écriture simple du champ")
        assertEquals(KindHighlight.WRITE, kindOfTheLine(source, highlights, "c.memoire += 1"), "l'affectation composée du champ ÉCRIT le segment")
        assertEquals(KindHighlight.READ, kindOfTheLine(source, highlights, "int relu = c.memoire"), "la lecture du champ")
        // Les plages désignent le JETON « memoire » (le SEGMENT, pas « c.memoire »).
        for (s in highlights) {
            assertEquals("memoire", source.substring(s.range.startOffset, s.range.endOffset), "plage du jeton memoire")
        }
    }

    /** documentHighlight_methode — occurrences textuelles dans le document seul. */
    @Test
    fun documentHighlightMethod() {
        val source = text("Calc.java")
        val caret = offsetOf(source, "ajouter(n, n)")
        val highlights = ENGINE.highlights("demo/Calc.java", source, caret)
        assertEquals(2, highlights.size, "la déclaration + l'invocation de doubler, dans le document SEUL")
        assertTrue(highlights.all { it.kind == KindHighlight.TEXT }, "méthode → TEXTE")
    }

    /** references_inclureDeclaration_false — le paramètre LSP filtre les déclarations. */
    @Test
    fun referencesIncludeDeclarationFalse() {
        val source = text("Vue.java")
        val caret = offsetOf(source, "c.ajouter(1, 2)") + 2
        val with = ENGINE.references("demo/Vue.java", source, caret, includeDeclaration = true)
        val without = ENGINE.references("demo/Vue.java", source, caret, includeDeclaration = false)
        assertEquals(with.size - 1, without.size, "seule la DÉCLARATION est retranchée")
        assertTrue(with.any { it.isDeclaration } && without.none { it.isDeclaration }, "le drapeau est reporté")
    }

    /** overlay_tampons_prime — le document interrogé est analysé sur la source DONNÉE. */
    @Test
    fun overlayBuffersPrime() {
        val source = text("Vue.java")
        // Le tampon OUVERT ajoute un appel SANS toucher au disque.
        val buffer = source.replace(
            "return c.doubler(total);",
            "int encore = c.ajouter(9, 9);\n                    return c.doubler(total);",
        )
        val caret = offsetOf(buffer, "c.ajouter(1, 2)") + 2
        val usages = ENGINE.references("demo/Vue.java", buffer, caret)
        // Le tampon PRIME : les DEUX invocations de Vue — (1,2) existante et
        // (9,9) AJOUTÉE au tampon — vivent dans le document courant.
        val occurrences = usages.count { it.path.endsWith("demo/Vue.java") }
        assertEquals(2, occurrences, "l'appel AJOUTÉ au tampon est trouvé (overlay > disque)")

        // Le tampon RETIRE un appel : l'usage disparaît — l'occurrence rendue
        // est celle du TAMPON (9,9), jamais celle du disque (1,2) restée en
        // dessous (l'overlay des AUTRES documents est porté par la couche
        // LSP de N8 — le moteur ne connaît que le document interrogé).
        val bufferRemoved = buffer.replace("int total = c.ajouter(1, 2);\n        ", "")
        val caretRemoved = offsetOf(bufferRemoved, "c.ajouter(9, 9)") + 2
        val usagesRemoved = ENGINE.references("demo/Vue.java", bufferRemoved, caretRemoved)
        val occurrencesView = usagesRemoved.filter { it.path.endsWith("demo/Vue.java") }
        assertEquals(1, occurrencesView.size, "l'appel retiré du tampon disparaît (le disque ne fuit pas)")
        assertEquals(
            offsetOf(bufferRemoved, "c.ajouter(9, 9)") + 2,
            occurrencesView.single().range.startOffset,
            "l'occurrence est celle du TAMPON (9,9), pas celle du disque (1,2)",
        )
    }

    /** invalidation_fichier_cree — l'événement Created découvre les fichiers nouveaux. */
    @Test
    fun invalidationFileCreated() {
        val source = text("Autre.java")
        val caret = offsetOf(source, "c.ajouter(3, 4)") + 2
        val before = ENGINE.references("demo/Autre.java", source, caret).size

        // Un NOUVEAU fichier (postérieur à la construction de l'index) appelle ajouter.
        val new = """
            package demo;

            public class Nouveau {
                public int frais() {
                    Calc c = new Calc();
                    return c.ajouter(5, 6);
                }
            }
        """.trimIndent()
        DIRECTORY.resolve("Nouveau.java").writeText(new)

        // Sans invalidation : le fichier nouveau n'est PAS candidat (le
        // branchement didSave/watcher arrive en N8 — comportement documenté).
        val withoutInvalidation = ENGINE.references("demo/Autre.java", source, caret).size
        assertEquals(before, withoutInvalidation, "le fichier créé n'est pas découvert avant l'invalidation")

        // Avec invalidation (événement Created — fiche 006) : découvert.
        ENGINE.invalidateSourcePresence()
        val after = ENGINE.references("demo/Autre.java", source, caret)
        assertEquals(before + 1, after.size, "l'invalidation découvre le fichier nouveau (rappel rétabli)")
    }
}
