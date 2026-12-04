package jo.codeide.lsp.kotlin.session

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 042 — SessionLangageKotlinA211Test : tests ADR 0211/0212 (demandes
 * D1/D2 de CodeIDE) — BRANCHEMENT et SOUS-LECTURE de la session.
 *
 * Le câblage est éprouvé sur les coutures INTERNES du module (le moteur
 * nourricier et son guichet d'index — la fiche nomme `nourrissageParMoteur`
 * et le snapshot publié) : le contrat DE SESSION de la fiche 049 se teste
 * par le SPI, le MÉCANISME de branchement se teste ici, câblé main — c'est
 * l'usage direct documenté par l'ADR 0211 (« tests, packs anciens »).
 *
 * - quand le MOTEUR possède le nourrissage (`nourrissageParMoteur`),
 *   `definirClasspath` NE RE-LECT RIEN : l'index reste tel quel (le snapshot
 *   publié, par identité) et les requêtes qui prouvent par l'ABSENCE se
 *   TAISENT tant que l'index n'est pas couvert (aucun faux négatif) ;
 * - hors moteur nourricier, le contrat SYNCHRONE historique tient : la
 *   définition nourrit ICI (couverture immédiate, vue locale) ;
 * - le verrou lecture-écriture (ADR 0212) sert les requêtes EN PARALLÈLE —
 *   écritures : mutations et définitions ; jamais d'interblocage.
 *
 * Depuis la vague 1d la passe du moteur est RÉELLE (segments décodés sur
 * le fil dédié du pilote — fiche 009) : les classpaths de branchement
 * portent une COPIE du stdlib réel (jamais l'original) et l'aboutissement
 * de la passe s'attend par SONDAGE BORNÉ du guichet — le contrat
 * d'IDENTITÉ (le snapshot publié est servi TEL QUEL) est ce que ces tests
 * verrouillent.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/). Les requêtes
 * qui prouvent par l'absence à `DiagnosticKotlin` proprement dit
 * (`kt.unresolved`) naissent à l'étage 2 : la sous-lecture s'atteste par
 * l'état du guichet d'index (`indexSiPret` — null tant que rien n'est
 * publié) et la guérison par le rendu du snapshot À LA REQUÊTE SUIVANTE,
 * sans nouvel appel de définition.
 */
class Fiche042SessionLanguageKotlinA211Test {

    /** La racine temporaire des sources (preuve comportementale du scan L1). */
    @TempDir
    lateinit var root: Path

    /**
     * La déclaration externe de preuve : résolvable par le survol après
     * rafraichirSources — les racines posées par la définition servent.
     */
    private fun writeDeclarationExterne() {
        Files.writeString(
            root.resolve("Fabrique.kt"),
            "/** Fabrique des instances. */\nclass Fabrique {\n    fun creer(): Int = 1\n}\n",
        )
    }

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): File =
        File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /**
     * Le classpath de branchement : une COPIE isolée du stdlib réel (le
     * jar original n'est jamais touché) + les racines de preuve.
     */
    private fun classpathOfBranchement(): ClasspathKotlin {
        val copie = Files.createTempFile(root, "stdlib-a211", ".jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        return ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "test:a211-stdlib")),
            rootsSources = listOf(root.toAbsolutePath().toString()),
            directoryIndex = Files.createTempDirectory(root, "idx-a211").toFile().path,
        )
    }

    /**
     * Attend (sondage borné) que le guichet de la session serve le
     * snapshot publié par la passe du moteur.
     */
    private fun attendreCouvert(
        session: SessionLanguageKotlinDocuments,
        seconds: Long = 90,
    ) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    @Test
    fun `contract-synchrone---outside-engine-nourricier,-definirClasspath-nourrit-ici`() {
        writeDeclarationExterne()
        // Usage DIRECT : session sans moteur nourricier (tests, packs
        // anciens — ADR 0211) — la définition nourrit ICI, synchronement.
        val session = SessionLanguageKotlinDocuments(engine = null)
        session.definirClasspath(
            ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.toAbsolutePath().toString())),
        )
        assertNotNull(session.indexSiPret(), "hors moteur nourricier : la vue est couverte IMMÉDIATEMENT (nourrie ici)")

        // Comportement : les racines posées servent le scan local.
        val uri = "file:///principal.kt"
        val text = "val usine = Fabrique()\n"
        session.open(uri, text)
        session.refreshSources()
        assertNotNull(
            session.hover(uri, text.indexOf("Fabrique")),
            "la session autonome résout la déclaration externe depuis SES racines",
        )
    }

    @Test
    fun `branchement---engine-nourricier,-definirClasspath-ne-re-lect-nothing`() {
        writeDeclarationExterne()
        val engine = KotlinLanguageEngineCore()
        val classpath = classpathOfBranchement()
        assertTrue(engine.definirClasspath(classpath), "le moteur noyau est nourricier : la passe rend true")

        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        // La passe du moteur aboutit (segments décodés + snapshot publié)
        // — le guichet de la session branchée le sert À LA REQUÊTE.
        attendreCouvert(session)
        assertSame(
            engine.snapshotCurrent,
            session.indexSiPret(),
            "branchement : la session porte le snapshot PUBLIÉ tel quel — aucune re-lecture locale",
        )

        // Comportement : les racines posées par le branchement servent le scan.
        val uri = "file:///principal.kt"
        val text = "val usine = Fabrique()\n"
        session.open(uri, text)
        session.refreshSources()
        assertNotNull(session.hover(uri, text.indexOf("Fabrique")), "le branchement ne casse ni racines ni scan")
    }

    @Test
    fun `sub-read-guerit---the-snapshot-published-rend-l-index-a-the-request-following`() {
        writeDeclarationExterne()
        val engine = KotlinLanguageEngineCore()
        val classpath = classpathOfBranchement()
        val session = engine.createSession() as SessionLanguageKotlinDocuments

        // Branchement AVANT toute passe moteur : rien n'est couvert — la
        // session ne nourrit PAS à la place du moteur (aucune fausse vue).
        session.definirClasspath(classpath)
        assertNull(session.indexSiPret(), "sous-lecture : index non couvert — les requêtes par absence se taisent")

        // La passe moteur PUBLIE — SANS retoucher la session.
        engine.definirClasspath(classpath)
        attendreCouvert(session)
        assertSame(
            engine.snapshotCurrent,
            session.indexSiPret(),
            "guérison : le snapshot publié rend l'index À LA REQUÊTE SUIVANTE, sans nouvel appel de définition",
        )
    }

    @Test
    fun `lock-read-write---requests-paralleles-without-deadlock`() {
        writeDeclarationExterne()
        val engine = KotlinLanguageEngineCore()
        val session = engine.createSession()
        session.definirClasspath(
            ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.toAbsolutePath().toString())),
        )

        val uris = (1..3).map { "file:///doc$it.kt" }
        val executor = Executors.newFixedThreadPool(6)
        try {
            val tasks = (1..6).map { numero ->
                executor.submit(
                    Callable {
                        repeat(150) { iteration ->
                            when ((numero + iteration) % 6) {
                                0 -> session.open(uris[iteration % 3], "val x$iteration = ${if (iteration % 2 == 0) "1" else ""}\n")
                                1 -> session.diagnostics(uris[iteration % 3])
                                2 -> session.rangesPliables(uris[iteration % 3])
                                3 -> session.hover(uris[iteration % 3], 0)
                                4 -> session.close(uris[iteration % 3])
                                else -> if (iteration % 25 == 0) session.refreshSources()
                            }
                        }
                    },
                )
            }
            // Aucune tâche n'a levé (les lectures vont EN PARALLÈLE, les
            // écritures attendent leur tour — jamais l'inverse).
            executor.shutdown()
            assertTrue(
                executor.awaitTermination(60, TimeUnit.SECONDS),
                "aucun interblocage : toutes les requêtes parallèles s'achèvent",
            )
            tasks.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        // Le verrou reste sain après la tempête : cohérence finale.
        session.open("file:///final.kt", "val x = ")
        assertEquals(1, session.diagnostics("file:///final.kt").size, "cohérence post-tempête : les diagnostics vivent")
        session.close()
        assertEquals(0, session.diagnostics("file:///final.kt").size, "fermeture saine après tempête")
    }
}
