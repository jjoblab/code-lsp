package jo.codeide.lsp.kotlin.index

import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.StateEntryWorkKotlin
import jo.codeide.lsp.kotlin.api.EventIndexationKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.PhaseDetailleeIndexationKotlin
import jo.codeide.lsp.kotlin.api.PhaseIndexationKotlin
import jo.codeide.lsp.kotlin.session.ScanProjectParesseux
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 009 — PasseurIndexationKotlinTest : tests du PILOTE de passages
 * d'indexation (ADR 0211/0213/0214 — demandes D1/D3/D4/D5 de CodeIDE) :
 * SÉQUENCE d'événements (bibliothèques puis sources puis PRET/PARTIEL),
 * ANNULATION coopérative (PARTIEL « annulé par l'utilisateur », l'acquis
 * est publié), REPRISE ciblée (les entrées saines deviennent REPRIS du
 * cache, seuls les échecs sont re-payés) et no-op chaud des syncs
 * redondantes.
 *
 * Le stdlib RÉEL du classpath de test sert d'entrée froide (copie sous
 * empreinte de test — le jar original n'est JAMAIS touché) ; les
 * attentes sont des SONDAGES bornés (le passeur n'expose volontairement
 * aucune primitive d'attente publique).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 */
class Fiche009PasseurIndexationKotlinTest {

    /** La racine temporaire (copies isolées et dossiers d'index). */
    @TempDir
    lateinit var directory: Path

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): File =
        File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une COPIE ISOLÉE du stdlib sous [empreinte] (jamais l'original). */
    private fun copieStdlib(fingerprint: String): EntryClasspathKotlin {
        val copie = directory.resolve("stdlib-$fingerprint.jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        return EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, fingerprint)
    }

    /** Une entrée ABSENTE (écart honnête — PARTIEL). */
    private fun entryAbsente(fingerprint: String): EntryClasspathKotlin =
        EntryClasspathKotlin(KindEntryKotlin.JAR, "/inexistant-$fingerprint.jar", fingerprint)

    /** Un classpath de test (dossier d'index isolé par appel). */
    private fun classpath(
        entries: List<EntryClasspathKotlin>,
        roots: List<String> = emptyList(),
    ): ClasspathKotlin =
        ClasspathKotlin(
            entries = entries,
            rootsSources = roots,
            directoryIndex = directory.resolve("idx-${System.nanoTime()}").toFile().apply { mkdirs() }.path,
        )

    /** Un passeur sur index + scan NEUFS (chaque test vit sa propre vie). */
    private fun passeurNeuf(): PasseurIndexationKotlin =
        PasseurIndexationKotlin(IndexCallablesKotlin(), ScanProjectParesseux())

    /**
     * Le collecteur d'événements : accumulation thread-safe + attente
     * BORNÉE de l'événement final (PRET ou PARTIEL).
     */
    private class Collector {
        val events = CopyOnWriteArrayList<EventIndexationKotlin>()

        fun reset() = events.clear()

        fun attendreFinal(
            seconds: Long = 90,
        ): EventIndexationKotlin {
            val limit = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < limit) {
                events
                    .lastOrNull {
                        it.phase == PhaseIndexationKotlin.PRET || it.phase == PhaseIndexationKotlin.PARTIAL
                    }?.let { return it }
                Thread.sleep(10)
            }
            throw AssertionError("aucun événement final (${events.size} événements)")
        }
    }

    @Test
    fun `sequence---libraries-then-sources-then-partial-with-deviation`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        val poignee = passeur.record { collector.events.add(it) }
        try {
            val sain = copieStdlib("test:seq-sain")
            val absent = entryAbsente("test:seq-absent")
            passeur.definirClasspath(classpath(listOf(sain, absent)))

            val final = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PARTIAL, final.phase)
            assertEquals(2, final.total)
            assertEquals(2, final.faits)
            // L'écart est ECARTE et signé dans les avertissements.
            assertEquals(
                StateEntryWorkKotlin.ECARTE,
                final.listWork.first { it.name == absent.path }.state,
            )
            assertTrue(final.warnings.any { it.contains(absent.path) })
            assertTrue(final.settled, "l'écart n'est pas une annulation : le passage est settled")
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `sequence-complete---list-of-work,-breakdown-and-bilan-paritaires`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        val poignee = passeur.record { collector.events.add(it) }
        try {
            val sain = copieStdlib("test:riche-sain")
            passeur.definirClasspath(classpath(listOf(sain)))
            val final = collector.attendreFinal()

            assertEquals(PhaseIndexationKotlin.PRET, final.phase)
            assertTrue(final.settled, "le passage abouti est settled")
            assertEquals(1, final.total)
            assertEquals(1, final.faits)
            assertEquals(
                StateEntryWorkKotlin.TERMINE,
                final.listWork.single().state,
            )
            // ADR 0213 : breakdown à DEUX indexeurs (segments, scan).
            assertEquals(2, final.breakdownIndexeurs.size)
            assertTrue(final.breakdownIndexeurs.any { it.identifiant == "kidx-segments" })
            assertTrue(final.breakdownIndexeurs.any { it.identifiant == "scan-warm" })
            assertNotNull(final.durationsPhases)
            assertNotNull(final.bilanLastPassage)
            assertEquals(1, final.bilanLastPassage!!.artefactsTotal)
            // La SÉQUENCE : au moins un événement BIBLIOTHEQUES puis un
            // SOURCES avant le final.
            val phases = collector.events.map { it.phaseDetaillee }
            assertTrue(
                phases.indexOf(PhaseDetailleeIndexationKotlin.LIBRARIES) >= 0 &&
                    phases.indexOf(PhaseDetailleeIndexationKotlin.SOURCES) >
                    phases.indexOf(PhaseDetailleeIndexationKotlin.LIBRARIES),
                "BIBLIOTHEQUES précède SOURCES",
            )
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `sync-redondante---all-is-REPRIS,-none-relecture`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        val poignee = passeur.record { collector.events.add(it) }
        try {
            val entries = listOf(copieStdlib("test:redondant"))
            val cp = classpath(entries)
            passeur.definirClasspath(cp)
            val first = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PRET, first.phase)
            assertEquals(
                StateEntryWorkKotlin.TERMINE,
                first.listWork.single().state,
                "premier passage : décodage à froid",
            )
            // Sync REDONDANTE (classpath identique) : le snapshot couvre,
            // tout est REPRIS — le cache mémoire rend la reprise gratuite.
            collector.reset()
            passeur.definirClasspath(cp)
            val second = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PRET, second.phase)
            assertEquals(
                StateEntryWorkKotlin.REPRIS,
                second.listWork.single().state,
            )
            assertEquals(1, second.reprises)
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `cancellation---partial-cancelled-per-l-user,-l-acquis-is-published`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        var cancelledRequest = false
        val poignee =
            passeur.record { event ->
                collector.events.add(event)
                // Annulation déclenchée DEPUIS l'observateur dès la
                // première entrée traitée : déterministe (le drapeau est
                // posé avant le point coopératif suivant).
                val enLibraries =
                    event.phase == PhaseIndexationKotlin.CONSTRUCTION &&
                        event.phaseDetaillee == PhaseDetailleeIndexationKotlin.LIBRARIES
                if (!cancelledRequest && enLibraries && event.faits >= 1) {
                    cancelledRequest = true
                    passeur.cancelPassage()
                }
            }
        try {
            passeur.definirClasspath(
                classpath(
                    listOf(
                        copieStdlib("test:annul-1"),
                        copieStdlib("test:annul-2"),
                        copieStdlib("test:annul-3"),
                    ),
                ),
            )
            val final = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PARTIAL, final.phase)
            assertFalse(final.settled, "un passage annulé n'est pas settled")
            assertTrue(
                final.warnings.any { it.contains("annulé par l'utilisateur") },
                "l'avertissement d'annulation est publié",
            )
            // L'ACQUIS est publié : la première entrée est traitée, les
            // suivantes restent EN_ATTENTE (pendances de la reprise).
            assertEquals(
                StateEntryWorkKotlin.TERMINE,
                final.listWork.first { it.name.contains("annul-1") }.state,
            )
            assertTrue(
                final.listWork
                    .filter { it.name.contains("annul-2") || it.name.contains("annul-3") }
                    .all { it.state == StateEntryWorkKotlin.EN_WAIT },
                "les suivantes pendent",
            )
            // La REPRISE complète le passage : l'acquis est REPRIS du
            // cache, les pendances aboutissent.
            collector.reset()
            assertTrue(passeur.reesayerFailures(), "des pendances existent")
            val resume = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PRET, resume.phase)
            assertTrue(resume.settled)
            assertEquals(
                StateEntryWorkKotlin.REPRIS,
                resume.listWork.first { it.name.contains("annul-1") }.state,
            )
            assertTrue(
                resume.listWork.all { it.state != StateEntryWorkKotlin.EN_WAIT },
            )
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `failure-isole---reesayerEchecs-retente-l-deviation-and-the-guerit`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        val poignee = passeur.record { collector.events.add(it) }
        try {
            val sain = copieStdlib("test:echec-sain")
            // L'entrée échouée : un jar PUIS un jar SAIN (le disque est
            // réparé entre les deux passages — la reprise le voit).
            val fileEnPanne = directory.resolve("en-panne.jar").toFile()
            fileEnPanne.writeBytes(byteArrayOf(1, 2, 3)) // pas un jar
            val enPanne =
                EntryClasspathKotlin(KindEntryKotlin.JAR, fileEnPanne.path, "test:echec-panne")
            passeur.definirClasspath(classpath(listOf(sain, enPanne)))
            val first = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PARTIAL, first.phase)
            assertEquals(
                StateEntryWorkKotlin.ECARTE,
                first.listWork.first { it.name == enPanne.path }.state,
            )

            // RÉPARATION du disque + reprise ciblée : l'écart seul est
            // re-payé (le sain devient REPRIS du cache).
            fileEnPanne.writeBytes(jarStdlib().readBytes())
            collector.reset()
            assertTrue(passeur.reesayerFailures(), "un écart existe")
            val resume = collector.attendreFinal()
            assertEquals(PhaseIndexationKotlin.PRET, resume.phase)
            assertEquals(
                StateEntryWorkKotlin.REPRIS,
                resume.listWork.first { it.name == sain.path }.state,
            )
            assertEquals(
                StateEntryWorkKotlin.TERMINE,
                resume.listWork.first { it.name == enPanne.path }.state,
            )
            assertTrue(resume.warnings.none { it.contains(enPanne.path) })

            // Plus RIEN à retenter : la demande suivante refuse.
            assertFalse(passeur.reesayerFailures())
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `outside-vol---annulerPassage-and-reesayerEchecs-refusent-honestly`() {
        val passeur = passeurNeuf()
        assertFalse(passeur.cancelPassage(), "rien en vol")
        assertFalse(passeur.reesayerFailures(), "aucun passage passé")
        // Après un passage PRET sans écart : toujours rien à retenter.
        val collector = Collector()
        val poignee = passeur.record { collector.events.add(it) }
        try {
            passeur.definirClasspath(classpath(listOf(copieStdlib("test:hors-vol"))))
            collector.attendreFinal()
            assertFalse(passeur.reesayerFailures())
            assertFalse(passeur.cancelPassage())
        } finally {
            poignee.close()
        }
    }
}
