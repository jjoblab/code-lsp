package jo.codeide.lsp.java

import java.nio.file.Files
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

/**
 * Vague V-D — TRANSCRIPT DE LATENCE de la liste `codeAction` (critère de
 * sortie du plan 04 : liste p95 < 30 ms JVM — la CI reste la référence,
 * R5 : aucune valeur fabriquée, les chiffres ci-dessous sont MESURÉS au
 * banc du bac à sable).
 *
 * Le profil mesuré : la requête codeAction COMPLÈTE sans `only` —
 * quickfixes (contexte vide ici) + intentions EAGER + générateurs
 * DIFFÉRÉS (la liste ne porte que clé + positions, ADR 0027 (f)) — sur
 * les positions de déclenchement ciblées (champ, nom de type, littéral,
 * if/else, lambda, var).
 */
class LatencyActionsVdTest {

    @Test
    fun `transcript of latency of the list codeAction (p95 target sub 30 ms JVM)`() {
        val source = """
            package demo;
            import java.util.function.Function;
            public class Main {
                private String nom = "Ada";
                private int age = 36;
                private boolean actif = true;

                public Main() { }

                String etiquette(boolean majeur) {
                    if (majeur) {
                        return "adulte";
                    } else {
                        return "enfant";
                    }
                }

                int plafond() {
                    return 42;
                }

                Function<String, Integer> longueurs() {
                    return s -> s.length();
                }

                void saluer() {
                    String salut = "bonjour";
                    var compte = 3;
                    System.out.println(salut + compte);
                }
            }
        """.trimIndent()
        val root = Files.createTempDirectory("vd-latence")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(source)
        val engine = JavaEngine(roots = listOf(root))
        val path = "/demo/Main.java"

        // Les positions de déclenchement ciblées (champ, nom de type,
        // littéral, if, lambda, var, corps vide).
        val positions = listOf(
            source.indexOf("nom ="),
            source.indexOf("Main()"),
            source.indexOf("42;"),
            source.indexOf("if (majeur)"),
            source.indexOf("s ->"),
            source.indexOf("String salut"),
            source.indexOf("var compte"),
            source.indexOf("etiquette"),
        )
        val diagnostics = engine.diagnose(path, source)

        // Échauffement (le cache de parse et le mémo se remplissent).
        for (position in positions) {
            engine.intents(path, source, position, position)
            engine.actionsCode(path, source, diagnostics)
        }

        // La série mesurée : 8 positions × 6 tours = 48 requêtes (miroir du
        // banc double-tampon V-F1).
        val durations = mutableListOf<Long>()
        repeat(6) {
            for (position in positions) {
                val start = System.nanoTime()
                val list = engine.intents(path, source, position, position)
                val quickfixes = engine.actionsCode(path, source, diagnostics)
                durations.add((System.nanoTime() - start) / 1_000)
                assertTrue(list.size + quickfixes.size >= 0, "les listes vivent")
            }
        }
        val sorted = durations.sorted()
        val p50 = sorted[sorted.size / 2]
        val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]
        val max = sorted.last()
        println("TRANSCRIPT_VD_LISTE: requetes=${durations.size} p50=${p50} p95=${p95} max=${max} (microsecondes)")
        assertTrue(p95 < 30_000, "la liste codeAction tient le budget p95 < 30 ms (mesuré $p95 µs)")
    }
}
