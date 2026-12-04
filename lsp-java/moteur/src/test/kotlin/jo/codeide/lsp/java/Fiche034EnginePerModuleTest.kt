package jo.codeide.lsp.java

import jo.codeide.lsp.java.diagnostics.Severity
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Fiche 034 — MoteurParModuleTest : moteur PAR module de l'environnement de
 * compilation (lot E v0.97.0) — isolation des verrous et caches, sémantiques
 * replaceAll par module, compliance par projet, champ partagé index,
 * dispose global, redirection des clés vides et concurrence bi-module.
 */
class Fiche034EnginePerModuleTest {

    private fun directory(vararg parts: String): Path {
        val directory = Files.createTempDirectory("fiche034-" + parts.joinToString("-"))
        return directory
    }

    @Test
    fun theLockOfModuleANeBloquePlusTheModuleB() {
        val environment = CompilationEnvironment()
        val engineA = environment.engine(":app")
        val engineB = environment.engine(":lib")
        // Chauffe : un diagnose de MAIN_OK chacun.
        engineA.diagnose("/demo/Main.java", CorpusCommun.MAIN_OK)
        engineB.diagnose("/demo/Main.java", CorpusCommun.MAIN_OK)
        assertNotSame(engineA, engineB, "deux moteurs distincts")

        val holder = CountDownLatch(1)
        val relache = CountDownLatch(1)
        val thread = Thread {
            synchronized(engineA) { // le monitor du moteur A est TENU 3 s
                holder.countDown()
                try {
                    relache.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
            }
        }
        thread.start()
        holder.await(5, TimeUnit.SECONDS)

        val errorsB = AtomicInteger(0)
        val executur = Executors.newSingleThreadExecutor()
        val future = executur.submit {
            val diags = engineB.diagnose("/demo/Main.java", CorpusCommun.MAIN_ERR)
            errorsB.set(diags.count { it.severity == Severity.ERROR })
        }
        future.get(2, TimeUnit.SECONDS)
        relache.countDown()
        thread.join(5_000)
        executur.shutdown()
        assertTrue(errorsB.get() >= 1, "le diagnostic du moteur B rend ≥ 1 erreur pendant que le monitor de A est tenu")
    }

    @Test
    fun invalidateAVideTheEngineOfAOnly() {
        val environment = CompilationEnvironment()
        val srcA = directory("src-a").also { it.resolve("X.java").writeText("class X { }\n") }
        val srcB = directory("src-b").also { it.resolve("Y.java").writeText("class Y { }\n") }
        environment.replaceContextModule(":a", listOf(srcA))
        environment.replaceContextModule(":b", listOf(srcB))
        val engineA1 = environment.engine(":a")
        val engineB1 = environment.engine(":b")
        // Chauffe : cache de parse rempli de chaque côté.
        engineA1.diagnose("/demo/A.java", CorpusCommun.MAIN_OK)
        engineB1.diagnose("/demo/B.java", CorpusCommun.MAIN_OK)
        assertTrue(engineA1.parseCacheSize() >= 1, "cache de A rempli")
        assertTrue(engineB1.parseCacheSize() >= 1, "cache de B rempli")

        // Re-sync Gradle de :a SEUL avec une autre racine.
        val srcA2 = directory("src-a-2").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":a", listOf(srcA2))
        // V-F1 (amendement) : la reconstruction est DÉSORMAIS asynchrone
        // (double-tampon — l'ancien moteur sert pendant la construction du
        // neuf) ; la fiche attend la DRAINAGE avant d'observer le neuf.
        assertTrue(environment.attendreReconstructions(), "la reconstruction de :a draine")

        val engineA2 = environment.engine(":a")
        val engineB2 = environment.engine(":b")
        assertNotSame(engineA1, engineA2, "le moteur de :a est reconstruit")
        assertEquals(0, engineA2.parseCacheSize(), "cache de parse vide pour le nouveau moteur de A")
        assertSame(engineB1, engineB2, "le moteur de :b RESTE la même instance")
        assertTrue(engineB2.parseCacheSize() >= 1, "le cache de parse de B reste rempli")
    }

    @Test
    fun replacementRedondantIsUnNoOpSysteme() {
        val environment = CompilationEnvironment()
        val srcStable = directory("src-stable").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":app", listOf(srcStable))
        val notifications = AtomicInteger(0)
        environment.addListenerContext { notifications.incrementAndGet() }
        // Second remplacement avec les MÊMES listes.
        environment.replaceContextModule(":app", listOf(srcStable))
        val moteur1 = environment.engine(":app")
        val moteur2 = environment.engine(":app")
        assertSame(moteur1, moteur2, "même instance de moteur")
        assertEquals(0, notifications.get(), "zéro notification d'auditeur")
    }

    @Test
    fun replacementEffectifInvalidAndNotifie() {
        val environment = CompilationEnvironment()
        val srcBefore = directory("src-avant").also { it.resolve("X.java").writeText("class X { }\n") }
        val srcAfter = directory("src-apres").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":app", listOf(srcBefore))
        val notifications = AtomicInteger(0)
        environment.addListenerContext { notifications.incrementAndGet() }
        val moteur1 = environment.engine(":app")
        environment.replaceContextModule(":app", listOf(srcAfter))
        // V-F1 (amendement) : le moteur est reconstruit EN TÂCHE DE FOND
        // pendant que l'ancien sert (double-tampon) — la fiche attend le
        // swap avant d'observer l'instance neuve ; la NOTIFICATION d'apparition
        // d'auditeur reste, elle, EXACTEMENT une fois et SYNCHRONE à la sync.
        assertTrue(environment.attendreReconstructions(), "la reconstruction draine")
        val moteur2 = environment.engine(":app")
        assertNotSame(moteur1, moteur2, "le moteur est reconstruit")
        assertEquals(1, notifications.get(), "les auditeurs sont notifiés exactement une fois")
    }

    @Test
    fun theCompliancePerModuleDiagnostiqueSelonTheLevelOfProject() {
        val environment = CompilationEnvironment()
        val srcOld = directory("src-vieux")
        val srcModerne = directory("src-moderne")
        environment.replaceContextModule(":vieux", listOf(srcOld), level = "8")
        environment.replaceContextModule(":moderne", listOf(srcModerne), level = "21")

        val engineOld = environment.engine(":vieux")
        val engineModerne = environment.engine(":moderne")
        assertEquals("8", engineOld.complianceModule(), "niveau posé observable (:vieux)")
        assertEquals("21", engineModerne.complianceModule(), "niveau posé observable (:moderne)")
        assertEquals("8", engineOld.complianceDemandee(), "compliance demandée (:vieux)")
        assertEquals("21", engineModerne.complianceDemandee(), "compliance demandée (:moderne)")

        val varAndRecord = """
            public class Essai {
                record Point(int x, int y) { }
                public int somme(java.util.List<Integer> l) {
                    var total = 0;
                    for (var v : l) total += v;
                    return total;
                }
            }
        """.trimIndent()
        val recordAndSwitch = """
            public class Essai {
                record Forme(String genre) { }
                public String decrire(Object o) {
                    return switch (o) {
                        case Forme(String genre) -> "forme " + genre;
                        default -> "inconnu";
                    };
                }
            }
        """.trimIndent()
        val errorsOld = engineOld.diagnose("/Essai.java", varAndRecord).count { it.severity == Severity.ERROR }
        assertTrue(errorsOld >= 1, "var+record sous « 8 » : au moins 1 erreur ($errorsOld)")
        val errorsModerneRecord = engineModerne.diagnose("/Essai.java", recordAndSwitch).count { it.severity == Severity.ERROR }
        assertEquals(0, errorsModerneRecord, "record+switch à motifs sous « 21 » : 0 erreur")
        val errorsModerneVar = engineModerne.diagnose("/Essai.java", varAndRecord).count { it.severity == Severity.ERROR }
        assertEquals(0, errorsModerneVar, "le MÊME source var+record sous « 21 » : 0 erreur")
    }

    @Test
    fun semanticOfLevelJavaPerModule() {
        val environment = CompilationEnvironment()
        val src = directory("src-niveau").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":app", listOf(src), level = "8")
        val notifications = AtomicInteger(0)
        environment.addListenerContext { notifications.incrementAndGet() }

        // La surcharge 3 arguments IGNORANT le niveau le CONSERVE.
        environment.replaceContextModule(":app", listOf(src))
        assertEquals("8", environment.engine(":app").complianceModule(), "le niveau est conservé par la surcharge 3 arguments")
        assertEquals(0, notifications.get(), "sync redondant : 0 notification")

        // Un changement de niveau SEUL invalide le moteur et notifie une fois.
        environment.replaceContextModule(":app", listOf(src), level = "21")
        // V-F1 (amendement) : reconstruction asynchrone — drainage avant
        // observation du niveau du moteur neuf.
        assertTrue(environment.attendreReconstructions(), "la reconstruction du niveau draine")
        assertEquals("21", environment.engine(":app").complianceModule())
        assertEquals(1, notifications.get(), "changement de niveau : une notification")

        // null explicite : retour au défaut de l'environnement (« 17 »).
        environment.replaceContextModule(":app", listOf(src), level = null)
        assertTrue(environment.attendreReconstructions(), "la reconstruction du retour au défaut draine")
        assertNull(environment.engine(":app").complianceModule(), "null explicite : complianceModule rend null")
        assertEquals(2, notifications.get(), "2 notifications cumulées")
        assertEquals("17", environment.engine(":app").complianceDemandee(), "le moteur reconstruit hérite du niveau par défaut")
    }

    @Test
    fun attachLIndexInvalidDefautAndModules() {
        val environment = CompilationEnvironment()
        val src = directory("src-index").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":app", listOf(src))
        val engineDefaut1 = environment.engine()
        val engineApp1 = environment.engine(":app")

        val falseIndex = FalseIndexNamesVide()
        environment.setIndexNames(falseIndex)
        val engineDefaut2 = environment.engine()
        val engineApp2 = environment.engine(":app")
        assertNotSame(engineDefaut1, engineDefaut2, "l'attachement invalide le moteur défaut")
        assertNotSame(engineApp1, engineApp2, "l'attachement invalide le moteur du module")
        // Ré-attacher la même instance : idempotence.
        environment.setIndexNames(falseIndex)
        assertSame(engineDefaut2, environment.engine(), "ré-attachement de la MÊME instance : pas de re-invalidation")
        assertSame(engineApp2, environment.engine(":app"))
    }

    /** Index factice du cahier : jamais prêt, aucune entrée, observateur jamais notifié. */
    private class FalseIndexNamesVide : IndexNames {
        override fun isPret(): Boolean = false
        override fun addObserverPret(observer: () -> Unit) {
            // jamais notifié
        }

        override fun jarOf(fqcn: String): String? = null
        override fun namesPerPrefix(prefix: String, limit: Int): List<String> = emptyList()
        override fun fqnsForSimpleName(name: String): List<String> = emptyList()
        override fun isPkg(pkg: String): Boolean = false
        override fun subPkgsDirects(pkg: String): List<String> = emptyList()
        override fun typesInPkg(pkg: String): List<String> = emptyList()
        override fun membersStatic(fqcn: String): List<String> = emptyList()
    }

    @Test
    fun disposeReleasedDefautAndModules() {
        val environment = CompilationEnvironment()
        val src = directory("src-dispose").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":app", listOf(src))
        val engineDefaut = environment.engine()
        val engineApp = environment.engine(":app")

        assertTrue(environment.engineInitialise(null), "défaut initialisé")
        assertTrue(environment.engineInitialise(":app"), ":app initialisé")
        assertFalse(environment.engineInitialise(":jamaisConstruit"), "module jamais construit : faux")

        environment.dispose()
        assertFalse(environment.engineInitialise(null), "défaut libéré")
        assertFalse(environment.engineInitialise(":app"), ":app libéré")
        val newDefaut = environment.engine()
        val newApp = environment.engine(":app")
        assertNotSame(engineDefaut, newDefaut, "les prochains accès construisent des moteurs distincts")
        assertNotSame(engineApp, newApp)
    }

    @Test
    fun keyVideOrNullViseTheContextDefaut() {
        val environment = CompilationEnvironment()
        assertSame(environment.engine(null), environment.engine(), "jdt(null) = moteur du contexte défaut")
        assertSame(environment.engine(""), environment.engine(), "jdt(\"\") = moteur du contexte défaut")
        val src = directory("src-defaut").also { it.resolve("X.java").writeText("class X { }\n") }
        // La voie qualifiée vide applique les sémantiques replaceAll au défaut.
        environment.replaceContextModule("", listOf(src))
        val before = environment.engine()
        environment.replaceContextModule(null, listOf(src))
        assertSame(before, environment.engine(), "remplacement redondant via clé null : no-op")
        val other = directory("src-defaut-2").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(null, listOf(other))
        // V-F1 (amendement) : reconstruction asynchrone — drainage avant
        // l'observation du moteur reconstruit.
        assertTrue(environment.attendreReconstructions(), "la reconstruction du défaut draine")
        assertNotSame(before, environment.engine(), "remplacement effectif via clé null : moteur reconstruit")
    }

    @Test
    fun mixConcurrentOnTwoEnginesDistincts() {
        val environment = CompilationEnvironment()
        val src = directory("src-mix").also { it.resolve("X.java").writeText("class X { }\n") }
        environment.replaceContextModule(":app", listOf(src))
        val engineDefaut = environment.engine()
        val engineApp = environment.engine(":app")
        // Chauffe des deux moteurs.
        engineDefaut.diagnose("/demo/Main.java", CorpusCommun.MAIN_OK)
        engineApp.diagnose("/demo/Main.java", CorpusCommun.MAIN_OK)

        val failures = AtomicInteger(0)
        val executur = Executors.newFixedThreadPool(8)
        val futures = (0 until 8).map { i ->
            val engine = if (i % 2 == 0) engineDefaut else engineApp
            executur.submit {
                repeat(12) { iteration ->
                    try {
                        val source = if ((i + iteration) % 2 == 0) CorpusCommun.MAIN_OK else CorpusCommun.MAIN_ERR
                        val diags = engine.diagnose("/demo/Main.java", source)
                        val errors = diags.count { it.severity == Severity.ERROR }
                        if (source == CorpusCommun.MAIN_OK && errors != 0) {
                            throw AssertionError("MAIN_OK doit rendre 0 erreur (cache corrompu ?)")
                        }
                        if (source == CorpusCommun.MAIN_ERR && errors < 1) {
                            throw AssertionError("MAIN_ERR doit rendre au moins 1 erreur")
                        }
                        if (engine.resolveUnit("/demo/Main.java", source, false) == null) {
                            throw AssertionError("resolveUnit jamais null")
                        }
                        engine.hoverAt("/demo/Main.java", source, 60)
                    } catch (t: Throwable) {
                        failures.incrementAndGet()
                    }
                }
            }
        }
        futures.forEach { it.get(30, TimeUnit.SECONDS) }
        executur.shutdown()
        executur.awaitTermination(5, TimeUnit.SECONDS)
        assertEquals(0, failures.get(), "aucune exception sur le mix concurrent")
    }
}
