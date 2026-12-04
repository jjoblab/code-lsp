package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.StateEntryWorkXml
import jo.lspxml.api.EventIndexationXml
import jo.lspxml.api.PhaseDetailleeIndexationXml
import jo.lspxml.api.PhaseIndexationXml
import jo.lspxml.catalog.CataloguesPartages
import jo.lspxml.resources.IndexResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Tests du PILOTE de passages d'indexation XML (ADR 0211/0213/0214 —
 * demandes D1-annexe/D3/D4/D5 de CodeIDE) : SÉQUENCE (catalogue XE2
 * préchauffé + AAR P3 puis racines `res/`), ANNULATION coopérative
 * (PARTIEL « annulé par l'utilisateur », l'acquis reste, la purge ne
 * s'exécute PAS), REPRISE ciblée (un échec n'est jamais mis en cache
 * mtime) et PRET paritaire avec le contrat Java/Kotlin.
 */
class PasseurIndexationXmlTest {
    @JvmField
    @Rule
    public val directoryTemporary: TemporaryFolder = TemporaryFolder()

    /** Racine source avec res/ minimal (une string déclarée). */
    private fun rootWithRes(name: String = "src"): File {
        val root = directoryTemporary.newFolder(name)
        val values = root.resolve("res/values").apply { mkdirs() }
        values.resolve("strings.xml").writeText(
            "<resources><string name=\"app_nom\">CodeIDE</string></resources>",
        )
        return root
    }

    /** AAR factice : res/values/values.xml porte UNE string déclarée. */
    private fun aarFake(name: String): File {
        val aar = directoryTemporary.newFile("$name.aar")
        ZipOutputStream(aar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("res/values/values.xml"))
            zip.write("<resources><string name=\"lib_$name\">x</string></resources>".toByteArray())
            zip.closeEntry()
        }
        return aar
    }

    /** Fichier PAS un zip (écart honnête — doute X4). */
    private fun aarCorrompu(name: String): File {
        val aar = directoryTemporary.newFile("$name.aar")
        aar.writeBytes(byteArrayOf(1, 2, 3))
        return aar
    }

    private fun classpath(
        roots: List<File>,
        aars: List<File> = emptyList(),
        plateforme: File? = null,
    ): ClasspathXml =
        ClasspathXml(
            directoryPlateforme = plateforme,
            rootsSources = roots,
            viewNames = null,
            rootsAar = aars,
        )

    private fun passeurNeuf(): PasseurIndexationXml =
        PasseurIndexationXml(IndexResources(), CataloguesPartages())

    /** Collecteur d'événements + attente bornée du FINAL. */
    private class Collector {
        val events = CopyOnWriteArrayList<EventIndexationXml>()

        fun attach(passeur: PasseurIndexationXml): java.io.Closeable =
            passeur.record { events.add(it) }

        fun reset() = events.clear()

        fun attendreFinal(
            seconds: Long = 30,
        ): EventIndexationXml {
            val limit = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < limit) {
                events
                    .lastOrNull {
                        it.phase == PhaseIndexationXml.PRET || it.phase == PhaseIndexationXml.PARTIAL
                    }?.let { return it }
                Thread.sleep(10)
            }
            throw AssertionError("aucun événement final (${events.size} événements)")
        }
    }

    @Test
    fun `sequence - aar then roots then PRET, breakdown paritaire`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        val poignee = collector.attach(passeur)
        try {
            passeur.definirClasspath(classpath(listOf(rootWithRes()), listOf(aarFake("material"))))
            val final = collector.attendreFinal()
            assertEquals(PhaseIndexationXml.PRET, final.phase)
            assertTrue(final.settled)
            // Liste de travail : l'AAR + la racine res.
            assertEquals(2, final.total)
            assertEquals(2, final.faits)
            // ADR 0213 : breakdown à TROIS indexeurs (catalogue, AAR,
            // ressources) et bilan paritaire.
            assertEquals(3, final.breakdownIndexeurs.size)
            assertNotNull(final.durationsPhases)
            assertNotNull(final.bilanLastPassage)
            // La SÉQUENCE : bibliothèques puis sources.
            val phases = collector.events.map { it.phaseDetaillee }
            assertTrue(phases.contains(PhaseDetailleeIndexationXml.LIBRARIES))
            assertTrue(phases.contains(PhaseDetailleeIndexationXml.SOURCES))
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `aar corrompu - ECARTE then gueri per the resume ciblee`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        val poignee = collector.attach(passeur)
        try {
            val root = rootWithRes("src-panne")
            val sain = aarFake("sain")
            val panne = aarCorrompu("panne")
            passeur.definirClasspath(classpath(listOf(root), listOf(sain, panne)))
            val first = collector.attendreFinal()
            assertEquals(PhaseIndexationXml.PARTIAL, first.phase)
            assertEquals(
                StateEntryWorkXml.ECARTE,
                first.listWork.first { it.name == panne.path }.state,
            )

            // RÉPARATION du disque + reprise : l'écart seul est re-payé
            // (le sain est REPRIS du cache mtime — l'échec n'y vit pas).
            panne.writeBytes(aarFake("repare").readBytes())
            panne.setLastModified(panne.lastModified() + 10_000)
            collector.reset()
            assertTrue(passeur.reesayerFailures())
            val resume = collector.attendreFinal()
            assertEquals(PhaseIndexationXml.PRET, resume.phase)
            assertEquals(
                StateEntryWorkXml.TERMINE,
                resume.listWork.first { it.name == panne.path }.state,
            )
            assertTrue(resume.warnings.none { it.contains(panne.path) })
            assertFalse(passeur.reesayerFailures())
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `cancellation - partial cancelled, l acquis survit a the purge`() {
        val passeur = passeurNeuf()
        val collector = Collector()
        var cancelledRequest = false
        val poignee =
            passeur.record { event ->
                collector.events.add(event)
                val enLibraries =
                    event.phase == PhaseIndexationXml.CONSTRUCTION &&
                        event.phaseDetaillee == PhaseDetailleeIndexationXml.LIBRARIES
                if (!cancelledRequest && enLibraries && event.faits >= 1) {
                    cancelledRequest = true
                    passeur.cancelPassage()
                }
            }
        try {
            passeur.definirClasspath(
                classpath(
                    listOf(rootWithRes("src-annul")),
                    listOf(aarFake("annul-1"), aarFake("annul-2")),
                ),
            )
            val final = collector.attendreFinal()
            assertEquals(PhaseIndexationXml.PARTIAL, final.phase)
            assertFalse(final.settled)
            assertTrue(
                final.warnings.any { it.contains("annulé par l'utilisateur") },
            )
            // La REPRISE complète : l'acquis est REPRIS (mtime), les
            // pendances aboutissent.
            collector.reset()
            assertTrue(passeur.reesayerFailures())
            val resume = collector.attendreFinal()
            assertEquals(PhaseIndexationXml.PRET, resume.phase)
            assertTrue(resume.settled)
        } finally {
            poignee.close()
        }
    }

    @Test
    fun `outside vol - annulerPassage and reesayerEchecs refusent honestly`() {
        val passeur = passeurNeuf()
        assertFalse(passeur.cancelPassage())
        assertFalse(passeur.reesayerFailures())
    }
}
