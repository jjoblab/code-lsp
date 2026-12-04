package jo.codeide.lsp.java

import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vague V-F2 — VERROUS PAR PÉRIMÈTRE (ADR 0029 phase 2, exécution de l'ADR
 * 0010 schéma B, écart G-029) : le moniteur d'instance du moteur est
 * remplacé par des verrous nommés (compilation / services / feuilles),
 * avec un ordre global documenté.
 *
 * Invariants éprouvés ici :
 *  - **métrique CI** : le comptage `synchronized(` dans `java/src/main`
 *    est < 6 (critère ADR 0010 — il vaut 0 depuis V-F2) ;
 *  - **les chemins sans ecj ne prennent pas le verrou de compilation** :
 *    mémo de diagnose, sondes et compteurs répondent PENDANT qu'un fil
 *    détient délibérément le verrou (test boîte blanche — le banc de
 *    charge prouve le même gain en comportement) ;
 *  - **le verrou de compilation est bien réel** : une diagnose de source
 *    fraîche (mémo manquant) BLOQUE tant que le verrou est détenu, puis
 *    se solde après libération — la sémantique de drainage est préservée.
 */
class LocksPerimetreTest {

    /** Localise la racine des sources du module java (métrique CI). */
    private fun rootSources(): Path? {
        val candidates = listOf(Path.of("src/main"), Path.of("lsp-java/moteur/src/main"), Path.of("../java/src/main"))
        return candidates.firstOrNull { Files.isDirectory(it) }
    }

    @Test
    fun `the counting synchronized of module java is lower a six`() {
        val root = rootSources()
        assertNotNull(root, "racine src/main du module java introuvable (CWD = ${Path.of("").toAbsolutePath()})")
        var total = 0
        Files.walk(root).use { stream ->
            stream.filter { it.toString().endsWith(".kt") }.forEach { file ->
                val occurrences = file.toFile().readText().split("synchronized(").size - 1
                if (occurrences > 0) {
                    println("  ${root.relativize(file)} : $occurrences")
                }
                total += occurrences
            }
        }
        println("Comptage synchronized( dans src/main : $total (cible ADR 0010 : < 6)")
        assertTrue(total < 6, "comptage synchronized( = $total — la cible ADR 0010 est < 6")
    }

    @Test
    fun `memo, sondes and actions text repondent pendant que the lock of compilation is detenu`() {
        val root = Files.createTempDirectory("vf2-sondes")
        Files.createDirectories(root.resolve("demo")).resolve("A.java")
            .writeText("package demo;\npublic class A { public int unChamp = 1; }\n")
        val engine = JavaEngine(roots = listOf(root))
        val path = "/demo/A.java"
        val source = "package demo;\npublic class A { public int unChamp = 1; }\n"

        // Chauffe : la première diagnose construit l'environnement et remplit
        // le mémo (elle prend le verrou elle-même — aucun fil ne le détient) ;
        // la complétion est chauffée de la même façon (sonde à chaud). La
        // SECONDE diagnose (frappe identique) touche le MÉMO : le compteur
        // fastDiagnoseHits vaut 1 AVANT les fils concurrents — la sonde
        // `fastDiagnoseHits >= 1` du fil « sondes » ne dépend PLUS de
        // l'ordre d'exécution des fils (sur un runner chargé, l'ancienne
        // forme lisait 0 quand le fil sondes passait avant le fil mémo).
        assertTrue(
            engine.diagnose(path, source).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR },
            "fixture saine : 0 erreur",
        )
        assertTrue(
            engine.diagnose(path, source).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR },
            "fixture saine : 0 erreur (le second passage prouve le HIT mémo)",
        )
        engine.completer(path, source, source.indexOf("unChamp"))

        // Le verrou de compilation, saisi PAR LE TEST (boîte blanche) : un
        // fil hostile détient le périmètre MODULE comme le ferait une longue
        // résolution d'un AUTRE fichier.
        val field = JavaEngine::class.java.getDeclaredField("lockCompilation")
        field.isAccessible = true
        val lock = field.get(engine) as ReentrantLock
        lock.lock()
        try {
            // (1) Les chemins SANS périmètre compilation répondent (bornés).
            val fait = CountDownLatch(4)
            val reussites = java.util.concurrent.atomic.AtomicInteger(0)
            Thread {
                // Mémo de diagnose (frappe identique — le chemin chaud).
                if (engine.diagnose(path, source).isEmpty()) reussites.incrementAndGet()
                fait.countDown()
            }.start()
            Thread {
                // Sondes observables.
                if (engine.parseCacheSize() >= 0 && engine.fullDiagnoseCount >= 0 &&
                    engine.fastDiagnoseHits >= 1 && engine.fqcnFor(root.resolve("demo/A.java")) == "demo.A"
                ) {
                    reussites.incrementAndGet()
                }
                fait.countDown()
            }.start()
            Thread {
                // Actions de code (service TEXTE pur — sans moteur).
                val actions = engine.actionsCode(path, source, emptyList())
                if (actions.isEmpty()) reussites.incrementAndGet() // liste vide honnête, sans bloquer
                fait.countDown()
            }.start()
            Thread {
                // FQCN + complétion de tête (prologue bref, corps sans verrou
                // sur chemin chaud — la réponse est attendue endéans la borne).
                val response = engine.completer(path, source, source.indexOf("unChamp"))
                if (response.totalAvailable >= 0) reussites.incrementAndGet()
                fait.countDown()
            }.start()
            assertTrue(
                fait.await(5, TimeUnit.SECONDS),
                "les chemins sans ecj doivent répondre pendant que le verrou de compilation est détenu",
            )
            assertEquals(4, reussites.get(), "les 4 familles de chemins sans ecj ont répondu")

            // (2) Le verrou est BIEN réel : une diagnose de source FRAÎCHE
            // (mémo manquant → diagnose complet → ecj) bloque jusqu'à
            // libération — la sémantique « une résolution à la fois » et la
            // drainage de dispose sont préservées.
            val sourceFresh = source.replace("unChamp = 1", "unChamp = 2")
            val completed = java.util.concurrent.atomic.AtomicBoolean(false)
            val bloquante = Thread { engine.diagnose(path, sourceFresh); completed.set(true) }
            bloquante.isDaemon = true
            bloquante.start()
            Thread.sleep(400)
            assertTrue(!completed.get(), "la diagnose fraîche doit attendre le verrou de compilation")
        } finally {
            lock.unlock()
        }
        // Libéré : la diagnose bloquée se solde (drainage).
        val deadline = System.nanoTime() + 10_000_000_000L
        while (engine.fullDiagnoseCount < 2 && System.nanoTime() < deadline) {
            Thread.sleep(20)
        }
        assertTrue(engine.fullDiagnoseCount >= 2, "la diagnose fraîche s'est soldée après libération")
    }
}
