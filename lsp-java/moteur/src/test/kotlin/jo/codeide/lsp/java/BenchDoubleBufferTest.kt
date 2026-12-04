package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Severity
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Vague V-F1 — BANC DE MESURE du double-tampon (ADR 0029 phase 1, style
 * `Fiche033BancLatenceTest` : AUCUN seuil de latence asserté — le banc
 * PRODUIT des nombres à comparer entre versions et à consigner au PV ;
 * la seule assertion est STRUCTURELLE : pendant une reconstruction
 * ARTIFICIELLEMENT TENUE OUVERTE, la rafale de frappe se solde ENTIERE —
 * le figage d'avant V-F1 (requêtes empilées derrière la reconstruction,
 * 11–12 s côté appareil, G-030/H2) ferait EXPIRER l'attente).
 *
 * Mesures imprimées (R5 — aucune valeur fabriquée) :
 *  - latence NOMINALE de frappe (diagnose mémo chaud, medians/p95 sur la
 *    rafale) ;
 *  - latence PENDANT la fenêtre de reconstruction (mêmes requêtes, le fil
 *    de reconstruction tenu par un loquet — la durée du loquet est une
 *    CONDITION du banc, pas une mesure) ;
 *  - durée RÉELLE de reconstruction à réchauffeur par défaut (jrt du
 *    runtime — le coût que l'appareil paie, ici borné JVM) ;
 *  - coût du REJEU : une requête coupée par le swap est exécutée DEUX fois
 *    (l'ancienne passe solde, la neuve livre) — le banc compte les passes.
 */
class BenchDoubleBufferTest {

    private val source = """
        package demo;
        public class Main {
            public void go() {
                Y y = new Y();
            }
        }
    """.trimIndent()

    private fun root(withY: Boolean): Path {
        val directory = Files.createTempDirectory("vf1-banc-${if (withY) "apres" else "avant"}")
        val demo = Files.createDirectories(directory.resolve("demo"))
        demo.resolve("X.java").writeText("package demo;\npublic class X { }\n")
        if (withY) demo.resolve("Y.java").writeText("package demo;\npublic class Y { }\n")
        return directory
    }

    /** Les p50/p95 d'un échantillon de latences MICROSECONDES (calcul par tri — jamais une valeur fabriquée). */
    private fun percentiles(sample: List<Long>): Pair<Long, Long> {
        val sorted = sample.sorted()
        val p50 = sorted[sorted.size / 2]
        val p95 = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)]
        return p50 to p95
    }

    @Test
    fun benchDoubleBufferLatencyPendantReconstruction() {
        val environment = CompilationEnvironment()
        environment.routerFileModule = { _: String -> ":app" }
        environment.replaceContextModule(":app", listOf(root(withY = false)))
        val path = "/demo/Main.java"
        val moteur1 = environment.engine(":app")

        // --- Mesure 0 : la reconstruction RÉELLE (réchauffeur par défaut,
        // jrt du runtime) — le coût que la vague déplace hors du fil de
        // frappe. Deux syncs pour deux époques mesurées.
        var durationRealMs = -1L
        var durationReelle2Ms = -1L
        run {
            environment.replaceContextModule(":app", listOf(root(withY = true)))
            val start = System.nanoTime()
            assertTrue(environment.attendreReconstructions(), "reconstruction réelle 1")
            durationRealMs = (System.nanoTime() - start) / 1_000_000
            val after = environment.engine(":app")
            assertNotSame(moteur1, after, "sync réelle : moteur neuf en place")
            // Chauffe du neuf (mémo) puis re-sync pour la seconde mesure.
            assertEquals(0, after.diagnose(path, source).count { it.severity == Severity.ERROR })
            environment.replaceContextModule(":app", listOf(root(withY = true)))
            val debut2 = System.nanoTime()
            assertTrue(environment.attendreReconstructions(), "reconstruction réelle 2")
            durationReelle2Ms = (System.nanoTime() - debut2) / 1_000_000
        }

        // --- Nominal : la frappe sur l'époque vivante (mémo chaud).
        val moteur2 = environment.engine(":app")
        moteur2.diagnose(path, source) // chauffe du mémo
        val nominales = ArrayList<Long>(64)
        repeat(48) {
            val start = System.nanoTime()
            moteur2.diagnose(path, source)
            nominales.add((System.nanoTime() - start) / 1_000) // µs
        }
        val (nominalP50, nominalP95) = percentiles(nominales)

        // --- Fenêtre : reconstruction TENUE OUVERTE (loquet) ; la rafale
        //     ne démarre qu'une fois la reconstruction SOUMISE — TOUTE la
        //     rafale vit donc dans la fenêtre, servie par l'ancien moteur.
        val release = CountDownLatch(1)
        environment.preheater = { release.await(30, TimeUnit.SECONDS) }
        environment.replaceContextModule(":app", listOf(root(withY = true)))
        val deadlineSubmission = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(10_000)
        while (environment.reconstructionsEnCours() == 0) {
            assertTrue(System.nanoTime() < deadlineSubmission, "la reconstruction est soumise")
            Thread.sleep(2)
        }
        val latenciesWindow = ArrayList<Long>(64)
        val burst = Thread {
            repeat(48) {
                val start = System.nanoTime()
                environment.computeFresh(path) { m -> m.diagnose(path, source) }
                latenciesWindow.add((System.nanoTime() - start) / 1_000) // µs
            }
        }
        burst.start()

        // Assertion STRUCTURELLE (anti-figage) : la rafale se solde
        // TOUTE ENTIERE pendant que le réchauffeur tient le fil —
        // avant V-F1, chaque requête aurait attendu la reconstruction.
        burst.join(20_000)
        assertTrue(!burst.isAlive, "0 figage : la rafale entière est servie pendant la reconstruction tenue")
        assertEquals(48, latenciesWindow.size, "48 requêtes servies DANS la fenêtre")
        release.countDown()
        assertTrue(environment.attendreReconstructions(), "drainage final")
        val (windowP50, windowP95) = percentiles(latenciesWindow)

        // --- Rejeu : une requête coupée par le swap compte DEUX passes,
        //     seule la neuve livre.
        val passees = AtomicInteger(0)
        val started = CountDownLatch(1)
        val releaseCoupee = CountDownLatch(1)
        val executeur = java.util.concurrent.Executors.newSingleThreadExecutor()
        val future = executeur.submit<Int> {
            environment.computeFresh(path) { m ->
                val numero = passees.incrementAndGet()
                if (numero == 1) {
                    started.countDown()
                    releaseCoupee.await(20, TimeUnit.SECONDS)
                }
                m.diagnose(path, source).count { it.severity == Severity.ERROR }
            }
        }
        started.await(10, TimeUnit.SECONDS)
        environment.replaceContextModule(":app", listOf(root(withY = true)))
        assertTrue(environment.attendreReconstructions(), "swap pendant la requête coupée")
        releaseCoupee.countDown()
        val errorsLivrees = future.get(20, TimeUnit.SECONDS)
        executeur.shutdown()

        val ratioP50 = if (nominalP50 == 0L) "n/a" else "%.2f".format(windowP50.toDouble() / nominalP50)
        val ratioP95 = if (nominalP95 == 0L) "n/a" else "%.2f".format(windowP95.toDouble() / nominalP95)
        println("[BANC V-F1] reconstruction réelle (jrt runtime, 2 mesures) : $durationRealMs ms / $durationReelle2Ms ms")
        println("[BANC V-F1] frappe nominale (48 requêtes, mémo chaud) : p50 ${nominalP50} µs, p95 ${nominalP95} µs")
        println(
            "[BANC V-F1] frappe PENDANT reconstruction tenue (48 requêtes) : p50 ${windowP50} µs (×$ratioP50), " +
                "p95 ${windowP95} µs (×$ratioP95) — budget ADR : p95 ≤ 2× nominal",
        )
        println("[BANC V-F1] requête coupée par le swap : ${passees.get()} passes, livrée avec $errorsLivrees erreur(s) (0 attendu — rejeu sur l'époque neuve)")

        assertEquals(0, errorsLivrees, "la requête coupée livre le verdict de l'époque NEUVE")
        assertEquals(2, passees.get(), "exactement deux passes : solde de l'ancienne, livraison de la neuve")
    }
}
