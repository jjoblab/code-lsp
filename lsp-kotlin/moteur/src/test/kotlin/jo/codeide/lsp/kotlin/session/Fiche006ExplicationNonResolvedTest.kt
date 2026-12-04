package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.resolve.ExplicationsNonResolus
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 006 — ExplicationNonResoluTest : JOURNAL « EXPLAIN » des
 * `kt.unresolved` ÉMIS (mission fiabilisation, étape A.1 — instrumentation) :
 * chaque émission est consignée en niveau FINE — forme syntaxique de la
 * référence, issue de la sélection par types complets (ADR 0223, la « voie
 * de preuve » qui a conclu à l'absence), récepteur TYPÉ et état de
 * l'univers des preuves (scan projet, index portant, régime script).
 *
 * Ce test EST la « commande qui rend le journal » : il branche un
 * [Handler] JUL sur [ExplicationsNonResolus.journal], joue un document
 * porteur d'un vrai négatif NU et d'un vrai négatif QUALIFIÉ, et vérifie le
 * rendu greppable (`clé=valeur`) ligne par ligne. Les références RÉSOLUES ne
 * journalisent RIEN (le journal ne parle que des émissions), et le niveau
 * INFO de production ne rend rien du tout.
 *
 * Le classpath porte le VRAI jar stdlib (copie isolée — l'index doit
 * CONNAÎTRE des entrées pour prouver l'absence d'EXTENSION, ADR 0223) et
 * les racines sources nourrissent le scan projet, miroir du patron de la
 * fiche 022 (câblage de production D6 : moteur nourricier + session
 * branchée + guichet attendu par sondage borné).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 */
class Fiche006ExplicationNonResolvedTest {

    /** La racine temporaire des sources du projet. */
    @TempDir
    lateinit var root: Path

    // ── Capture du journal FINE de l'instrumentation ──────────────────

    private val journal: Logger = Logger.getLogger(ExplicationsNonResolus::class.java.name)
    private val linesJournal: MutableList<String> = mutableListOf()
    private var oldLevel: Level? = null
    private val ecouteur: Handler =
        object : Handler() {
            override fun publish(recording: LogRecord) {
                linesJournal += recording.message
            }

            override fun flush() {
                // Rien à vider — la capture vit en mémoire du test.
            }

            override fun close() {
                // Rien à fermer — le test retire l'écouteur lui-même.
            }
        }

    @BeforeEach
    fun ecouter() {
        oldLevel = journal.level
        journal.level = Level.FINE
        journal.addHandler(ecouteur)
        linesJournal.clear()
    }

    @AfterEach
    fun taire() {
        journal.removeHandler(ecouteur)
        journal.level = oldLevel
        linesJournal.clear()
    }

    // ── Session branchée : stdlib réel (copie) + racines du scan ──────

    /** Sème une classe projet SANS héritage écrit (preuve d'absence fondée). */
    private fun semerSources(): Path {
        val rootSources = Files.createDirectories(root.resolve("src-explain").resolve("com/ex/app"))
        Files.writeString(
            rootSources.resolve("Boite.kt"),
            """
            package com.ex.app

            class Boite(var contenu: String) {
                fun ouvrir(): Int = contenu.length
            }
            """.trimIndent(),
        )
        return root.resolve("src-explain")
    }

    private fun session(roots: List<Path>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val copie = Files.createTempFile(root, "stdlib-explain", ".jar").toFile()
        copie.writeBytes(
            java.io.File(
                kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                    .codeSource.location.toURI(),
            ).readBytes(),
        )
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "explain:stdlib")),
            rootsSources = roots.map { it.toAbsolutePath().toString() },
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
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

    private fun nonResolved(
        session: SessionLanguageKotlinDocuments,
        uri: String,
    ): List<String> = session.diagnostics(uri)
        .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
        .map { it.message }

    private fun lineAttendue(
        source: String,
        marker: String,
    ): Int = 1 + source.substring(0, source.indexOf(marker)).count { it == '\n' }

    // ── Le journal rend chaque émission ────────────────────────────────

    @Test
    fun `name-nu---the-journal-rend-the-forme,-l-issue-unknown-and-l-state-some-preuves`() {
        val session = session(listOf(semerSources()))
        val source =
            """
            package com.ex.app

            fun demo() {
                val precedent = grincher(1)
            }
            """.trimIndent()
        val uri = "file:///explain-nom-nu.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(received.any { it.contains("grincher") }, "grincher (vrai négatif NU) doit être signalé : $received")
        val line = linesJournal.filter { it.contains("« grincher »") }
        assertTrue(
            line.size == 1,
            "le journal doit contenir UNE ligne pour « grincher » : $linesJournal",
        )
        assertTrue(line.single().contains("forme=nom-nu"), "forme du nom nu : $line")
        assertTrue(
            line.single().contains("selection=INCONNU"),
            "issue de la sélection (voie normale — pas de récepteur) : $line",
        )
        assertTrue(
            line.single().contains("recepteur=aucun"),
            "récepteur absent d'un nom nu : $line",
        )
        assertTrue(
            line.single().contains("scan=complet") &&
                line.single().contains("index=portant") &&
                line.single().contains("script=non"),
            "l'univers des preuves doit être rendu (scan complet, index portant, pas un script) : $line",
        )
        assertTrue(
            line.single().contains("${lineAttendue(source, "grincher")}:"),
            "position ligne attendue : $line",
        )
    }

    @Test
    fun `selector-qualifie---the-journal-rend-l-ABSENCE_PROUVEE-and-the-receiver-type`() {
        val session = session(listOf(semerSources()))
        val source =
            """
            package com.ex.app

            fun demo(b: Boite) {
                val x = b.contenu
                val u = b.champInconnu
            }
            """.trimIndent()
        val uri = "file:///explain-selecteur.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(received.none { it.contains("« contenu »") }, "contenu (déclaré) muet : $received")
        assertTrue(
            received.any { it.contains("champInconnu") },
            "champInconnu (membre inexistant d'une classe sans héritage, scan complet) doit être signalé : $received",
        )
        val line = linesJournal.filter { it.contains("« champInconnu »") }
        assertTrue(
            line.size == 1,
            "le journal doit contenir UNE ligne pour « champInconnu » : $linesJournal",
        )
        assertTrue(
            line.single().contains("selection=ABSENCE_PROUVEE"),
            "voie de preuve = absence prouvée par types complets : $line",
        )
        assertTrue(
            line.single().contains("forme=selecteur-qualifie-absence-prouvee"),
            "forme du sélecteur à absence prouvée : $line",
        )
        assertTrue(
            line.single().contains("recepteur=com.ex.app.Boite"),
            "le récepteur TYPÉ doit être rendu : $line",
        )
        assertTrue(
            line.single().contains("scan=complet") && line.single().contains("index=portant"),
            "l'univers des preuves doit être rendu : $line",
        )
    }

    @Test
    fun `references-resolved---the-journal-ne-dit-nothing`() {
        val session = session(listOf(semerSources()))
        val source =
            """
            package com.ex.app

            fun demo(b: Boite) {
                val x = b.contenu
                val y = b.ouvrir()
                val t = b.toString()
            }
            """.trimIndent()
        val uri = "file:///explain-silence.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(received.isEmpty(), "document sain : aucun non résolu, $received")
        assertTrue(
            linesJournal.isEmpty(),
            "aucune référence résolue ne journalise (le journal ne parle que des émissions) : $linesJournal",
        )
    }

    @Test
    fun `journal-eteint-per-defaut---none-rendered-without-ecouteur-FINE`() {
        // La production ne branche AUCUN handler et le niveau par défaut
        // (INFO) filtre FINE : l'enregistrement paresseux ne construit
        // RIEN. Prouvé en baissant le niveau sous FINE pendant l'émission.
        journal.level = Level.INFO
        val session = session(listOf(semerSources()))
        val source =
            """
            package com.ex.app

            fun demo() {
                val precedent = grincher(1)
            }
            """.trimIndent()
        val uri = "file:///explain-eteint.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        session.close()
        assertTrue(received.any { it.contains("grincher") })
        assertTrue(
            linesJournal.isEmpty(),
            "niveau INFO (production) : le journal ne rend RIEN : $linesJournal",
        )
    }
}
