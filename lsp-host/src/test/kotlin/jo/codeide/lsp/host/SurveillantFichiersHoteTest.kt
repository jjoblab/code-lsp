package jo.codeide.lsp.host

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.FileChangeType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests du surveillant de fichiers côté HÔTE (S1-d « watched files »,
 * plan de stabilisation §3.1 — I4 de l'audit Java : la voie protocole
 * n'est plus muette). Le DIFF d'instantanés est le cœur : Créé/Modifié/
 * Supprimé en ordre déterministe, baseline sans événement, extensions
 * et exclusions du balayage borné.
 */
class SurveillantFichiersHoteTest {
    @TempDir
    lateinit var project: File

    /** Surveillant NEUTRE (période ≤ 0) — les tours sont pilotés à la main. */
    private fun surveillant(): SurveillantFichiersHote = SurveillantFichiersHote(project, periodeMs = 0L)

    @Test
    fun `baseline - instantané stable, AUCUN événement sans changement`() {
        File(project, "src/com/ex/A.java").apply {
            parentFile!!.mkdirs()
            writeText("class A {}\n")
        }
        val s = surveillant()
        val baseline = s.snapshot()
        assertTrue(baseline.isNotEmpty(), "le .java des racines est suivi")
        // Rien ne bouge : la diff baseline → courant est VIDE (le watcher
        // installe sa baseline au premier tour — zéro événement synthétique).
        assertTrue(s.unTour(baseline, s.snapshot()).isEmpty())
    }

    @Test
    fun `diff - créé, modifié et supprimé en ordre du chemin`() {
        val a =
            File(project, "src/A.java").apply {
                parentFile!!.mkdirs()
                writeText("class A {}\n")
            }
        val b =
            File(project, "src/B.java").apply {
                parentFile!!.mkdirs()
                writeText("class B {}\n")
            }
        val s = surveillant()
        val before = s.snapshot()
        // Modification de A + suppression de B + création de C.
        a.writeText("class A2 {}\n")
        val mtimeAvant = b.lastModified()
        b.delete()
        val c = File(project, "src/C.java").apply { writeText("class C {}\n") }
        // mtime influe : on force un mtime distinct du précédent (1 ms de résolution).
        c.setLastModified(mtimeAvant + 5000)
        a.setLastModified(mtimeAvant + 4000)
        val events = s.unTour(before, s.snapshot())
        val types = events.map { it.uri.substringAfterLast('/') to it.type }
        assertEquals(3, events.size)
        assertEquals(FileChangeType.Created, types.first { it.first == "C.java" }.second)
        assertEquals(FileChangeType.Changed, types.first { it.first == "A.java" }.second)
        assertEquals(FileChangeType.Deleted, types.first { it.first == "B.java" }.second)
        // Ordre du chemin (déterministe) : A < B < C.
        assertEquals(
            listOf("A.java", "B.java", "C.java"),
            events.map { it.uri.substringAfterLast('/') },
        )
    }

    @Test
    fun `périmètre - les trois langues sont suivies, build et cachés exclus`() {
        File(project, "build/A.java").apply {
            parentFile!!.mkdirs()
            writeText("class A {}\n")
        }
        File(project, ".git/B.java").apply {
            parentFile!!.mkdirs()
            writeText("class B {}\n")
        }
        File(project, "src/notes.txt").apply {
            parentFile!!.mkdirs()
            writeText("texte")
        }
        File(project, "src/Reel.java").apply {
            parentFile!!.mkdirs()
            writeText("class Reel {}\n")
        }
        // Lot L1 : les événements externes atteignent les TROIS langues —
        // .kt, .kts et .xml sont suivis comme .java (plus Java seul S1-d).
        File(project, "src/Moteur.kt").apply { writeText("class Moteur\n") }
        File(project, "src/build.gradle.kts").apply { writeText("plugins {}\n") }
        File(project, "src/activity_main.xml").apply { writeText("<LinearLayout />\n") }
        val names =
            surveillant()
                .snapshot()
                .keys
                .map { it.substringAfterLast('/') }
                .sorted()
        assertEquals(
            listOf("Moteur.kt", "Reel.java", "activity_main.xml", "build.gradle.kts"),
            names,
        )
    }

    @Test
    fun `borne - le balayage tronque au plafond (troncation honnête)`() {
        for (i in 0 until 10) {
            File(project, "src/F$i.java").apply {
                parentFile!!.mkdirs()
                writeText("class F$i {}\n")
            }
        }
        // Le plafond réel est 2000 — on ne le franchit pas en test ; on
        // vérifie seulement que le total est cohérent (borné = complet ici).
        assertEquals(10, surveillant().snapshot().size)
    }

    @Test
    fun `boucle - destination reçoit les événements, tour fautif ne casse pas`() {
        val s = SurveillantFichiersHote(project, periodeMs = 50L)
        val received = mutableListOf<DidChangeWatchedFilesParams>()
        var fautif = true
        val scope = CoroutineScope(Dispatchers.Default)
        val job =
            s.loop(scope, Dispatchers.Default) { params ->
                if (fautif) {
                    fautif = false
                    error("destination fautive au premier tour (test)")
                }
                received.add(params)
            }
        // Premier fichier : la destination reçoit puis LÈVE (tour fautif —
        // événement perdu, baseline déjà avancée : sémantique documentée).
        Thread.sleep(80)
        File(project, "src/Tardif1.java").apply {
            parentFile!!.mkdirs()
            writeText("class T1 {}\n")
        }
        Thread.sleep(200)
        // Second fichier : le tour suivant pousse À NOUVEAU (la boucle a survécu).
        File(project, "src/Tardif2.java").apply { writeText("class T2 {}\n") }
        Thread.sleep(300)
        scope.cancel()
        assertTrue(received.isNotEmpty(), "la boucle a survécu et pousse les événements suivants")
        assertTrue(job.isCancelled || job.isCompleted)
    }
}
