package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.tools.applyEdits
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Vague V-D — FAMILLES ECJ ÉTENDUES (ADR 0027 (a) : « étendre la table
 * ID→famille aux IDs ecj à fix réel ») : stubs des méthodes abstraites
 * manquantes, corps de méthode manquant, retour de valeur en void,
 * import en conflit, cast redondant (signal de l'inspection V-C1).
 *
 * Critères (ADR 0027 / P5) : chaque fix appliqué → le diagnostic CIBLE
 * disparaît, zéro NOUVELLE erreur, texte COMPILABLE (fixtures par
 * ailleurs valides).
 */
class FamillesExtendedTest {

    /** Le moteur et le chemin d'une fixture écrite sur disque. */
    private fun engineWith(source: String): Pair<JavaEngine, String> {
        val root = Files.createTempDirectory("vd-familles")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(source)
        return JavaEngine(roots = listOf(root)) to "/demo/Main.java"
    }

    /** Le cycle P5 complet d'une fixture : diagnostiquer → actions → appliquer → re-diagnostiquer. */
    private fun cycle(source: String): Triple<String, List<jo.codeide.lsp.java.diagnostics.Diagnostic>, List<String>> {
        val (engine, path) = engineWith(source)
        val before = engine.diagnose(path, source)
        val actions = engine.actionsCode(path, source, before)
        val reports = mutableListOf<String>()
        for (action in actions) {
            val after = applyEdits(source, action.edits)
            val witness = Files.createTempDirectory("vd-verifie")
            Files.createDirectories(witness.resolve("demo"))
            witness.resolve("demo").resolve("Main.java").writeText(after)
            val errorsAfter = JavaEngine(roots = listOf(witness)).diagnose("/demo/Main.java", after)
                .filter { it.severity == Severity.ERROR }
            val target = action.diagnostic
            val targetDisparue = target == null || errorsAfter.none {
                it.code == target.code && it.message == target.message
            } && (target == null || run {
                // la cible peut être une INSPECTION (INFO) : re-vérifier par code+message
                val witnessAll = JavaEngine(roots = listOf(witness)).diagnose("/demo/Main.java", after)
                witnessAll.none { it.code == target.code && it.message == target.message }
            })
            if (!targetDisparue) reports.add("« ${action.title} » : la cible survit")
            if (errorsAfter.isNotEmpty()) reports.add("« ${action.title} » : ${errorsAfter.size} erreur(s) : ${errorsAfter.map { it.message }}")
        }
        return Triple(source, before, reports)
    }

    @Test
    fun `all stubs implement the method abstract missing (cycle P5)`() {
        val (_, before, reports) = cycle(
            """
            package demo;
            public class Main implements Runnable {
            }
            """.trimIndent(),
        )
        assertTrue(before.any { it.code == "67109264" }, "AbstractMethodMustBeImplemented émis : ${before.map { it.code }}")
        assertEquals(0, reports.size, "cycle propre : $reports")
    }

    @Test
    fun `the body missing s'inserted and compile (cycle P5)`() {
        val (_, before, reports) = cycle(
            """
            package demo;
            public class Main {
                void go();
            }
            """.trimIndent(),
        )
        assertTrue(before.any { it.code == "603979883" }, "MethodRequiresBody émis")
        assertEquals(0, reports.size, "cycle propre : $reports")
    }

    @Test
    fun `the result of value en void disparait (cycle P5)`() {
        val (_, before, reports) = cycle(
            """
            package demo;
            public class Main {
                void go() { return 5; }
            }
            """.trimIndent(),
        )
        assertTrue(before.any { it.code == "67108969" }, "VoidMethodReturnsValue émis")
        assertEquals(0, reports.size, "cycle propre : $reports")
    }

    @Test
    fun `l'import en conflict se removed (cycle P5)`() {
        val (_, before, reports) = cycle(
            """
            package demo;
            import java.util.List;
            import java.awt.List;
            public class Main {
                List<String> noms;
            }
            """.trimIndent(),
        )
        assertTrue(before.any { it.code == "268435842" }, "DuplicateImport (collides) émis : ${before.map { it.code }}")
        assertEquals(0, reports.size, "cycle propre : $reports")
    }

    @Test
    fun `the cast redondant of l'inspection se removed (cycle P5)`() {
        val (_, before, reports) = cycle(
            """
            package demo;
            public class Main {
                String go() { return (String) "x"; }
            }
            """.trimIndent(),
        )
        assertTrue(before.any { it.code == "RedundantCast" }, "l'inspection V-C1 signale le cast : ${before.map { it.code }}")
        assertEquals(0, reports.size, "cycle propre : $reports")
    }

    @Test
    fun `the table extended mappe all nouveaux IDs (fiche 065 extended)`() {
        // Extraits du jar ecj 3.40.0 par lecture du format de classe (javap) —
        // jamais codés « de mémoire » (règle du dépôt).
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.METHODS_ABSTRACT, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(67109264L))
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.METHODS_ABSTRACT, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(67109282L))
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.METHODS_ABSTRACT, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(67109622L))
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.BODY_MISSING, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(603979883L))
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.RESULT_VOID, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(67108969L))
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.IMPORT_CONFLICT, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(268435841L))
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.IMPORT_CONFLICT, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromId(268435842L))
        // L'alias NOMMÉ de l'inspection V-C1 (code non numérique).
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.CAST_USELESS, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromCode("RedundantCast"))
        // La priorité de l'ID numérique reste INTACTE (fiche 065).
        assertEquals(jo.codeide.lsp.java.codeactions.FamilleProbleme.UNRESOLVED_REFERENCE, jo.codeide.lsp.java.codeactions.FamilleProbleme.fromCode("16777218"))
    }
}
