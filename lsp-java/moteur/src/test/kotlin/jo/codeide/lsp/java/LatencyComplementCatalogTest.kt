package jo.codeide.lsp.java

import java.nio.file.Files
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * COMPLÉMENT DE CATALOGUE — TRANSCRIPT DE LATENCE de la liste
 * `codeAction` AVEC les nouvelles familles (ADR 0032 : réordonnancement de
 * paramètres au caret, quickfix d'ajout de paramètres sur l'appel fautif —
 * critère du plan 04 §V-D : liste p95 < 30 ms JVM ; R5 : aucune valeur
 * fabriquée, les chiffres ci-dessous sont MESURÉS au banc du bac à sable).
 *
 * Le profil mesuré : la requête intentions COMPLÈTE (le déplacement du
 * paramètre au caret) ET la passe quickfix sur les diagnostics du document
 * (l'ajout de paramètres sur l'appel fautif) — les deux ne portent que des
 * clés + positions, les gardes multi-fichiers vivent au resolve (ADR
 * 0027 (f)).
 */
class LatencyComplementCatalogTest {

    @Test
    fun `transcript of latency of the list codeAction with all familles of complement (p95 target sub 30 ms JVM)`() {
        val source = """
            package demo;
            public class Main {
                String formater(int nombre, String texte) { return texte + nombre; }
                String appel() { return formater(3, "x"); }
                int total(int a) { return a; }
                int fautif() { return total(3, "x", 4L); }
            }
        """.trimIndent()
        val root = Files.createTempDirectory("cat-latence")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(source)
        val engine = JavaEngine(roots = listOf(root))
        val path = "demo/Main.java"

        // Les positions CIBLÉES : CARET sur chaque paramètre déplaçable
        // (réordonnancement) et le DIAGNOSTIC de l'appel fautif (ajout).
        val positionsParameter = listOf(
            source.indexOf("nombre"),
            source.indexOf("texte"),
        )
        val diagnostics = engine.diagnose(path, source)

        // Échauffement (le cache de parse et le mémo se remplissent) — et
        // preuve que les familles du complément sont bien SERVIES.
        var moves = 0
        var ajouts = 0
        for (position in positionsParameter) {
            moves += engine.intents(path, source, position, position)
                .count { it.kind == "refactor.rewrite.signature" && it.title.startsWith("Déplacer") }
        }
        ajouts = engine.actionsCode(path, source, diagnostics)
            .count { (it.commande as? jo.codeide.lsp.java.codeactions.ModCommande.Differee)?.key == jo.codeide.lsp.java.codeactions.FixerAdditionParameters.KEY_ADD_PARAMETERS }
        assertTrue(moves >= 2, "les déplacements sont servis sur les paramètres : $moves")
        assertEquals(1, ajouts, "l'ajout de paramètres est servi sur l'appel fautif")

        val durations = ArrayList<Long>()
        for (tour in 0 until 12) {
            for (position in positionsParameter) {
                val start = System.nanoTime()
                engine.intents(path, source, position, position)
                durations.add((System.nanoTime() - start) / 1_000)
            }
            val startQuickfix = System.nanoTime()
            engine.actionsCode(path, source, diagnostics)
            durations.add((System.nanoTime() - startQuickfix) / 1_000)
        }
        val sorted = durations.sorted()
        val p50 = sorted[sorted.size / 2]
        val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]
        val max = sorted.last()
        println("LATENCE-COMPLEMENT nb=${durations.size} p50=${p50}µs p95=${p95}µs max=${max}µs")
        assertTrue(p95 < 30_000, "liste p95 < 30 ms JVM (mesuré ${p95} µs)")
    }
}
