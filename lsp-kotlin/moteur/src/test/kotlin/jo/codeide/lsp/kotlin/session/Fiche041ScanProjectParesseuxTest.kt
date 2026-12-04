package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 041 — ScanProjetTest : tests du scan des RACINES SOURCES (L1 —
 * KP6 du plan de stabilisation) sur la couture interne du module (le
 * scanneur paresseux de la vague 1c, câblé main — miroir de la méthode de
 * la fiche 042 : le contrat de SESSION se teste par le SPI, le MÉCANISME
 * de scan se teste ici).
 *
 * Comportements éprouvés : le contrat fonctionnel (scan paresseux des
 * `.kt`, exclusion du document courant, invalidation au changement de
 * racines, amorce warm à la définition, incrémental mtime, rafraîchissement
 * externe L1) et les accès CONCURRENTS — plusieurs lecteurs simultanés
 * doivent voir un état cohérent : la paire (racines, snapshot servi) est
 * mutée sous le verrou du scan, la visibilité mémoire est garantie par les
 * champs volatils. La MARCHE précède le PARSE (progression à total connu),
 * l'annulation est COOPÉRATIVE (l'acquis publié, le passage partiel abouti,
 * la reprise le complète).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier). Les fixtures forcent le mtime (+60 s) quand un
 * contenu change : la granularité du système de fichiers masquerait un
 * mtime trop proche (l'échec du forçage serait un refus du FS, pas un
 * silence du scan — l'assertion l'éprouve).
 */
class Fiche041ScanProjectParesseuxTest {

    /** La racine temporaire des sources du scan. */
    @TempDir
    lateinit var directory: Path

    /** Le scanneur éprouvé (un NEUF par test — états indépendants). */
    private val scan = ScanProjectParesseux()

    /**
     * Une racine de N fichiers d'une déclaration chacun (noms distincts).
     *
     * @param nombre le nombre de fichiers à semer ;
     * @param nom le nom du dossier racine ;
     * @return la racine créée (chemin absolu).
     */
    private fun rootWithFiles(nombre: Int, name: String = "src"): Path {
        val root = directory.resolve(name)
        Files.createDirectories(root)
        (1..nombre).forEach { index ->
            Files.writeString(root.resolve("F$index.kt"), "val f$index = $index\n")
        }
        return root
    }

    /**
     * Réécrit un fichier puis FORCE son mtime dans le futur (le contenu
     * change ET la date — le cache incrémental ne peut pas les confondre).
     *
     * @param racine la racine du fichier ;
     * @param nom le nom du fichier ;
     * @param texte le nouveau contenu complet.
     */
    private fun reecrireEnForcantMtime(root: Path, name: String, text: String) {
        val file = root.resolve(name)
        Files.writeString(file, text)
        val accepted = file.toFile().setLastModified(System.currentTimeMillis() + 60_000L)
        assertTrue(accepted, "mtime forcé accepté par le FS (refus = échec du FS, pas du scan)")
    }

    // ------------------------------------------------------------------
    // Contrat fonctionnel du scan paresseux.
    // ------------------------------------------------------------------

    @Test
    fun `without-roots---none-declaration`() {
        assertTrue(scan.declarations().isEmpty(), "aucune racine posée : aucune déclaration")
    }

    @Test
    fun `scan-paresseux---all-kt-some-roots-nourrissent-the-scan`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        val declarations = scan.declarations()
        assertEquals(2, declarations.size, "les deux fichiers nourrissent le scan")
        // Le contrat d'URI est le SCHÉMA `file:` (le chemin suit).
        assertTrue(declarations.all { it.uri.startsWith("file:") }, "URI de fichier")
    }

    @Test
    fun `document-current-exclu---son-duplicate-of-scan-ne-revient-pas`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        val uriExclue = scan.declarations().first().uri
        val withoutDuplicate = scan.declarations(uriExclue)
        assertEquals(1, withoutDuplicate.size, "le document courant exclu ne revient pas")
        assertTrue(withoutDuplicate.none { it.uri == uriExclue }, "aucun doublon du document courant")
    }

    @Test
    fun `change-of-roots---invalidation-then-re-scan`() {
        val first = rootWithFiles(1, name = "src1")
        scan.definirRoots(listOf(first.toString()))
        assertEquals(1, scan.declarations().size, "première racine : une déclaration")
        val second = rootWithFiles(2, name = "src2")
        scan.definirRoots(listOf(second.toString()))
        assertEquals(2, scan.declarations().size, "changement : invalidation puis re-scan complet")
    }

    @Test
    fun `roots-identiques---no-op-hot,-same-result`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        assertEquals(2, scan.declarations().size)
        // Synchronisation redondante : le contrat reste le même (pas d'état vide).
        scan.definirRoots(listOf(root.toString()))
        assertEquals(2, scan.declarations().size, "no-op chaud : le même résultat demeure servi")
    }

    @Test
    fun `primer-warm---declarations-joint-the-scan-lancé-at-the-définition`() {
        // La définition AMORCE la passe sur le fil dédié : une lecture
        // immédiate S'Y JOINT et voit le résultat COMPLET (jamais de double
        // scan) — le coût part à la définition, pas à la première frappe.
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        assertEquals(2, scan.declarations().size, "la lecture rejoint la passe amorcée à la définition")
        // Re-définition CHANGÉE puis lecture immédiate : le même chemin.
        val other = rootWithFiles(1, name = "autre")
        scan.definirRoots(listOf(other.toString()))
        assertEquals(1, scan.declarations().size, "changement + lecture immédiate : jointure encore")
    }

    @Test
    fun `incremental-mtime---the-file-changé-re-parse,-all-others-survivent`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        assertEquals(2, scan.declarations().size)
        // F2.kt change de contenu ET de mtime ; une racine RÉELLEMENT
        // différente déclenche la passe incrémentale (le même contenu serait
        // un no-op chaud par contrat).
        reecrireEnForcantMtime(root, "F2.kt", "val fDeux = 22\nval fTrois = 23\n")
        val rootAdded = rootWithFiles(0, name = "racine-ajoutee")
        scan.definirRoots(listOf(root.toString(), rootAdded.toString()))
        val names = scan.declarations().map { it.name }
        assertTrue("fDeux" in names, "les nouvelles déclarations du fichier changé apparaissent")
        assertTrue("f1" in names, "les déclarations du fichier inchangé survivent (cache mtime)")
        assertTrue("f2" !in names, "l'ancienne déclaration du fichier changé part")
    }

    // ------------------------------------------------------------------
    // Rafraîchissement externe (lot L1 — événement de fichier hors éditeur).
    // ------------------------------------------------------------------

    @Test
    fun `rafraichissement-externe---un-file-created-devient-visible-(L1)`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        assertEquals(2, scan.declarations().size)
        Files.writeString(root.resolve("F3.kt"), "val f3 = 3\n")
        scan.refresh()
        val names = scan.declarations().map { it.name }
        assertTrue("f3" in names, "le fichier créé devient visible après rafraîchissement externe")
        assertTrue("f1" in names && "f2" in names, "les déclarations antérieures survivent (cache mtime)")
    }

    @Test
    fun `rafraichissement-externe---un-file-modifie-remplace-ses-declarations-(L1)`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        assertEquals(2, scan.declarations().size)
        reecrireEnForcantMtime(root, "F2.kt", "val fDeux = 22\n")
        scan.refresh()
        val names = scan.declarations().map { it.name }
        assertTrue("fDeux" in names, "la nouvelle déclaration du fichier modifié est visible")
        assertTrue("f2" !in names, "l'ancienne déclaration du fichier modifié part")
    }

    @Test
    fun `without-roots---refresh-is-un-no-op-(L1)`() {
        scan.refresh()
        assertTrue(scan.declarations().isEmpty(), "sans racines : rafraîchir ne fait rien")
    }

    // ------------------------------------------------------------------
    // Accès concurrents (KP6).
    // ------------------------------------------------------------------

    @Test
    fun `acces-concurrents---each-session-voit-un-state-consistent-(KP6)`() {
        val root = rootWithFiles(2)
        scan.definirRoots(listOf(root.toString()))
        val depart = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(NB_FILS)
        val errors = mutableListOf<Throwable>()
        try {
            repeat(NB_FILS) { index ->
                pool.submit {
                    depart.await()
                    repeat(ITERATIONS) {
                        try {
                            // Le fil 0 re-pose les MÊMES racines (no-op chaud)
                            // pendant que les autres lisent : le verrou du scan
                            // sérialise, le résultat reste total.
                            if (index == 0) scan.definirRoots(listOf(root.toString()))
                            assertEquals(2, scan.declarations().size, "chaque lecteur voit l'état total")
                        } catch (lancee: Throwable) {
                            synchronized(errors) { errors.add(lancee) }
                        }
                    }
                }
            }
            depart.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(DELAY_SECONDS, TimeUnit.SECONDS), "aucun fil ne se bloque")
            assertEquals(emptyList<Throwable>(), errors, "aucun fil ne doit lever")
        } finally {
            pool.shutdownNow()
        }
    }

    // ------------------------------------------------------------------
    // Progression, annulation coopérative, reprise (demandes D1/D3).
    // ------------------------------------------------------------------

    @Test
    fun `progression---each-file-notifie,-the-total-is-known-(marche-d-abord)`() {
        val root = rootWithFiles(5, name = "src-progression")
        val notifications = mutableListOf<Pair<Int, Int>>()
        scan.definirObserver { faits, total, _ ->
            synchronized(notifications) { notifications.add(faits to total) }
            true
        }
        scan.definirRoots(listOf(root.toString()))
        scan.attendrePassageCurrent()
        scan.definirObserver(null)
        assertTrue(notifications.size >= 5, "chaque fichier traité notifie")
        // La MARCHE précède le PARSE : le total est connu dès le PREMIER tick
        // (vraie fraction faits/total, pas un total inconnu).
        assertEquals(5, notifications.first().second, "total connu dès le premier tick")
        assertEquals(5, notifications.last().first, "le dernier tick porte les cinq fichiers faits")
        assertEquals(5, scan.declarations().size, "le passage complet publie les cinq déclarations")
    }

    @Test
    fun `cancellation---l-acquis-is-published,-the-passage-is-abouti-same-en-partial`() {
        val root = rootWithFiles(4, name = "src-annulation")
        scan.definirObserver { _, _, _ -> false } // annulation après le premier fichier
        scan.definirRoots(listOf(root.toString()))
        scan.attendrePassageCurrent()
        scan.definirObserver(null)
        // L'ACQUIS (le premier fichier traité) est publié ; le PARTIEL annulé
        // est un état LÉGITIME abouti (pas de ré-amorce en boucle).
        assertEquals(1, scan.declarations().size, "l'acquis du passage annulé est publié")
        assertEquals(1, scan.statsLastPassage().faits, "un seul fichier traité avant l'annulation")
        assertEquals(4, scan.statsLastPassage().total, "le total réel demeure honnête")
    }

    @Test
    fun `resume-after-cancellation---refresh-complete-the-passage`() {
        val root = rootWithFiles(3, name = "src-reprise")
        scan.definirObserver { _, _, _ -> false }
        scan.definirRoots(listOf(root.toString()))
        scan.attendrePassageCurrent()
        scan.definirObserver(null)
        assertEquals(1, scan.declarations().size, "l'acquis partiel avant la reprise")
        // La REPRISE : le cache mtime épargne l'acquis, le rafraîchissement
        // complète le reste du passage.
        scan.refresh()
        scan.attendrePassageCurrent()
        assertEquals(3, scan.declarations().size, "le rafraîchissement complète le passage")
    }

    @Test
    fun `project-without-sources---passage-abouti,-pas-of-loop-d-bootstrap`() {
        val vide = directory.resolve("src-vide")
        Files.createDirectories(vide)
        scan.definirRoots(listOf(vide.toString()))
        scan.attendrePassageCurrent()
        assertTrue(scan.declarations().isEmpty(), "un projet sans .kt est un état légitime")
        // Le drapeau d'aboutissement ferme la boucle : attendre retourne
        // immédiatement, aucune ré-amorce perpétuelle.
        scan.attendrePassageCurrent()
        assertTrue(scan.declarations().isEmpty(), "le passage abouti (vide) ne ré-amorce pas")
    }

    private companion object {

        /** Fils concurrents (transitions d'onglets simulées). */
        private const val NB_FILS: Int = 4

        /** Itérations par fil (martèlement court, déterministe). */
        private const val ITERATIONS: Int = 50

        /** Budget d'attente du pool, en secondes. */
        private const val DELAY_SECONDS: Long = 30L
    }
}
