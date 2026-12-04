package jo.codeide.lsp.java

import jo.codeide.lsp.java.concurrency.EpochRemoved
import jo.codeide.lsp.java.diagnostics.Severity
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Vague V-F2 — CHAOS TEST multi-fils (ADR 0029 phase 2 / ADR 0010) :
 * entrelacements délibérés de TOUTES les familles d'opérations sur un
 * environnement à DEUX modules, avec syncs (double-tampon + époques),
 * rafraîchissements XML, invalidations et libérations.
 *
 * Critères (ADR 0029 « Tests de non-régression ») :
 *  - **zéro interblocement** : chaque fil termine endéans la borne (un
 *    dépassement VIDE les piles de TOUS les fils dans le rapport avant
 *    l'échec — dump de diagnostic) ;
 *  - **zéro exception non attendue** : seules les [EpoqueRetiree] sont
 *    tolérées (coupure honnête d'un moteur retiré par un swap — le
 *    protocole d'époque les rejoue) ;
 *  - **le verdict survit au chaos** (fiche 012) : après la tempête et la
 *    drainage des reconstructions, MAIN_OK diagnostique 0 erreur et
 *    MAIN_ERR au moins une — quel que soit l'entrelacement subi.
 */
class ChaosConcurrencyTest {

    private val sourceOk = "package demo;\npublic class Main {\n    public void go() {\n        int x = 1 + 2;\n    }\n}\n"
    private val sourceErr = "package demo;\npublic class Main {\n    public void go() {\n        Inconnu i = null;\n    }\n}\n"

    private fun root(name: String, withUnknown: Boolean): Path {
        val root = Files.createTempDirectory("vf2-chaos-$name")
        val demo = Files.createDirectories(root.resolve("demo"))
        demo.resolve("Main.java").writeText(sourceOk)
        demo.resolve("Aide.java").writeText("package demo;\npublic class Aide { public void aider() { } }\n")
        if (withUnknown) {
            demo.resolve("Extra.java").writeText("package demo;\npublic class Extra { }\n")
        }
        return root
    }

    @Test
    fun `chaos multi-fils without deadlock ni exception non attendue`() {
        val environment = CompilationEnvironment()
        environment.routerFileModule = { path ->
            if (path.startsWith("/b/")) ":b" else ":a"
        }
        environment.replaceContextModule(":a", listOf(root("a", withUnknown = false)))
        environment.replaceContextModule(":b", listOf(root("b", withUnknown = true)))
        val engineA = environment.engine(":a")
        // Chauffe initiale : environnement + mémo (régime plein, jrt runtime).
        // Les chemins logiques portent le paquet « demo » (paquet = dossier
        // du chemin logique — le routeur distingue les modules par préfixe).
        assertTrue(
            engineA.diagnose("/a/demo/Main.java", sourceOk).none { it.severity == Severity.ERROR },
            "fixture :a saine",
        )
        assertTrue(
            environment.engine(":b").diagnose("/b/demo/Main.java", sourceOk).none { it.severity == Severity.ERROR },
            "fixture :b saine",
        )

        val iterations = 90
        val fils = 6
        val attendu = CountDownLatch(fils)
        val exceptions = CopyOnWriteArrayList<Throwable>()
        val cutsEpoch = AtomicInteger(0)
        val xml = Files.createTempFile("vf2-chaos", ".xml")

        for (fil in 0 until fils) {
            Thread({
                try {
                    repeat(iterations) { i ->
                        try {
                            when ((fil * 7 + i) % 9) {
                                0 -> { // Diagnose alternée (travail réel, mémo impossible).
                                    val source = if (i % 2 == 0) sourceOk.replace("1 + 2", "1 + $i") else sourceErr
                                    environment.computeFresh("/a/demo/Main.java") { it.diagnose("/a/demo/Main.java", source) }
                                }
                                1 -> environment.computeFresh("/a/demo/Main.java") { it.hoverAt("/a/demo/Main.java", sourceOk, 30) }
                                2 -> environment.computeFresh("/a/demo/Main.java") {
                                    it.completer("/a/demo/Main.java", sourceOk, sourceOk.indexOf("int x"))
                                }
                                3 -> environment.computeFresh("/a/demo/Main.java") {
                                    it.references("/a/demo/Main.java", sourceOk, sourceOk.indexOf("go"), true)
                                }
                                4 -> if (i % 5 == 0) {
                                    // Sync : remplacement effectif → époque + double-tampon.
                                    environment.replaceContextModule(":a", listOf(root("a2-$fil$i", withUnknown = true)))
                                } else {
                                    environment.computeFresh("/b/demo/Main.java") { it.diagnose("/b/demo/Main.java", sourceOk) }
                                }
                                5 -> environment.engineForFile("/a/demo/Main.java").refreshFileXml(xml)
                                6 -> {
                                    val engine = environment.engineForFile("/a/demo/Main.java")
                                    engine.invalidateParseCache("/a/demo/Main.java")
                                    engine.invalidateSourcePresence()
                                }
                                7 -> environment.computeFresh("/a/demo/Main.java") {
                                    it.highlights("/a/demo/Main.java", sourceOk, sourceOk.indexOf("go"))
                                }
                                else -> environment.computeFresh("/a/demo/Main.java") {
                                    it.chainsSelection("/a/demo/Main.java", sourceOk, listOf(sourceOk.indexOf("go")))
                                }
                            }
                        } catch (e: EpochRemoved) {
                            // Coupure honnête : le moteur servi a été retiré par
                            // un swap pendant le calcul — tolérée (rejouée par le
                            // protocole en production ; le chaos l'observe brute).
                            cutsEpoch.incrementAndGet()
                        }
                    }
                } catch (t: Throwable) {
                    exceptions.add(t)
                } finally {
                    attendu.countDown()
                }
            }, "vf2-chaos-$fil").apply { isDaemon = true }.start()
        }

        // Borne d'interblocement : 120 s (le chaos paie des résolutions réelles).
        val balance = attendu.await(120, TimeUnit.SECONDS)
        if (!balance) {
            // DUMP DE DIAGNOSTIC (ADR 0010 : « timeout + dump en échec »).
            System.err.println("=== CHAOS : fils non soldés — piles de TOUS les fils ===")
            for ((fil, stack) in Thread.getAllStackTraces()) {
                System.err.println("--- ${fil.name} (${fil.state}) ---")
                for (element in stack) {
                    System.err.println("    $element")
                }
            }
        }
        assertTrue(balance, "aucun interblocement : tous les fils se sont soldés en 120 s")

        // Drainage des reconstructions de double-tampon en vol.
        assertTrue(
            environment.attendreReconstructions(60_000),
            "les reconstructions de double-tampon se sont drainées",
        )
        Thread.sleep(200) // lasse finir les retraits en vol

        assertEquals(0, exceptions.size, "zéro exception non attendue (reçues : ${exceptions.take(3)})")
        println("Chaos : $fils fils × $iterations itérations ; coupures d'époque honnêtes observées : ${cutsEpoch.get()}")

        // Le verdict survit (fiche 012) : sur l'époque courante, MAIN_OK est
        // propre et MAIN_ERR est fautif — quel que soit l'entrelacement subi.
        assertTrue(
            environment.computeFresh("/a/demo/Main.java") { it.diagnose("/a/demo/Main.java", sourceOk) }
                .none { it.severity == Severity.ERROR },
            "après le chaos, MAIN_OK diagnostique 0 erreur",
        )
        assertTrue(
            environment.computeFresh("/a/demo/Main.java") { it.diagnose("/a/demo/Main.java", sourceErr) }
                .any { it.severity == Severity.ERROR },
            "après le chaos, MAIN_ERR diagnostique au moins une erreur",
        )
        environment.dispose()
    }
}
