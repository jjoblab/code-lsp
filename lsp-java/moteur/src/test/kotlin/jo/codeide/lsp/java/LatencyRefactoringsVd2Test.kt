package jo.codeide.lsp.java

import java.nio.file.Files
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Vague V-D TRANCHE 2 — TRANSCRIPT DE LATENCE de la liste `codeAction`
 * AVEC les refactorings lourds (critère de sortie du plan 04 : liste
 * p95 < 30 ms JVM — la CI reste la référence ; R5 : aucune valeur
 * fabriquée, les chiffres ci-dessous sont MESURÉS au banc du bac à
 * sable).
 *
 * Le profil mesuré : la requête intentions COMPLÈTE (tranche 1 :
 * intentions légères + générateurs différés ; V-D2 : extractions sur
 * SÉLECTION + inline + safe delete au caret — la liste ne porte que des
 * clés + positions, la garde des usages du safe delete vit au resolve,
 * ADR 0027 (f)) sur les positions de déclenchement ciblées des deux
 * régimes (sélection et caret).
 */
class LatencyRefactoringsVd2Test {

    @Test
    fun `transcript of latency of the list codeAction with refactorings (p95 target sub 30 ms JVM)`() {
        val source = """
            package demo;
            public class Main {
                private static final int MAX = 100;
                private int base = 1;

                public int plafond(int valeur) {
                    int total = valeur + base;
                    total = total * 2;
                    return Math.min(total, MAX);
                }

                private int obsolete() {
                    return base;
                }

                void saluer() {
                    String salut = "bonjour";
                    int compte = salut.length();
                    System.out.println(salut + compte);
                }
            }
        """.trimIndent()
        val root = Files.createTempDirectory("vd2-latence")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(source)
        val engine = JavaEngine(roots = listOf(root))
        val path = "demo/Main.java"

        // Les positions CIBLÉES des deux régimes : SÉLECTIONS (extractions :
        // expression d'initialisateur, expression d'affectation, plage
        // d'instructions, littéral de constante) et CARETS (inline locale,
        // inline constante, safe delete méthode/champ).
        val selectionExpression = source.indexOf("valeur + base")
        val endSelectionExpression = selectionExpression + "valeur + base".length
        val selectionAssignment = source.indexOf("total * 2")
        val endSelectionAssignment = selectionAssignment + "total * 2".length
        val selectionInstructions = source.indexOf("total = valeur + base;")
        val endSelectionInstructions = source.indexOf("total * 2;") + "total * 2;".length
        val selectionLiteral = source.indexOf("100;")
        val endSelectionLiteral = selectionLiteral + "100".length
        val positions: List<Pair<Int, Int>> = listOf(
            selectionExpression to endSelectionExpression,
            selectionAssignment to endSelectionAssignment,
            selectionInstructions to endSelectionInstructions,
            selectionLiteral to endSelectionLiteral,
            source.indexOf("salut =") to source.indexOf("salut ="),
            source.indexOf("MAX =") to source.indexOf("MAX ="),
            source.indexOf("obsolete()") to source.indexOf("obsolete()"),
            source.indexOf("base =") to source.indexOf("base ="),
        )

        // Échauffement (le cache de parse et le mémo se remplissent) — et
        // preuve que les actions sont bien SERVIES sur les positions visées.
        var extractions = 0
        var inlines = 0
        var suppressions = 0
        for ((start, end) in positions) {
            val list = engine.intents(path, source, start, end)
            extractions += list.count { it.kind.startsWith("refactor.extract") }
            inlines += list.count { it.kind.startsWith("refactor.inline") }
            suppressions += list.count { it.kind == "refactor.rewrite.delete" }
        }
        assertTrue(extractions > 0, "les extractions sont servies sur sélection ($extractions)")
        assertTrue(inlines > 0, "les inlines sont servis au caret ($inlines)")
        assertTrue(suppressions > 0, "les safe deletes sont servis au caret ($suppressions)")

        // La série mesurée : 8 positions × 6 tours = 48 requêtes (miroir du
        // banc tranche 1).
        val durations = mutableListOf<Long>()
        repeat(6) {
            for ((start, end) in positions) {
                val startNanos = System.nanoTime()
                engine.intents(path, source, start, end)
                durations.add((System.nanoTime() - startNanos) / 1_000)
            }
        }
        val sorted = durations.sorted()
        val p50 = sorted[sorted.size / 2]
        val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]
        val max = sorted.last()
        println("TRANSCRIPT_VD2_LISTE: requetes=${durations.size} p50=${p50} p95=${p95} max=${max} (microsecondes)")
        assertEquals(48, durations.size, "48 requêtes mesurées")
        assertTrue(p95 < 30_000, "la liste codeAction tient le budget p95 < 30 ms (mesuré $p95 µs)")
    }
}
