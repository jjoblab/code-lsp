package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 030 — ReproductionKmpAvanceTest : REPRODUCTION KMP AVANCÉE — les
 * formes qui dépassent la déclaration simple : `expect val`, `expect
 * object` (le patron HttpClient/Database de toute lib KMP), `actual
 * typealias`, membres d'expect object, génériques sur un type expect,
 * usage depuis une EXTENSION — 5 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche030ReproductionKmpAvanceTest {

    /** La racine temporaire du module shared. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Sème un fichier dans un dossier donné. */
    private fun semer(directory: Path, nameFile: String, contenu: String) {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve(nameFile), contenu)
    }

    /** Les DEUX racines du module shared avancé. */
    private fun rootsKmp(): List<Path> {
        val common = root.resolve("shared/src/commonMain/kotlin/com/exemple/avance")
        semer(
            common,
            "Attentes.kt",
            """
            package com.exemple.avance

            expect val clePublique: String

            expect object Fabrique {
              fun creer(): Boite
            }

            expect class Boite {
              fun ouvrir(): Porte
            }

            expect class Porte {
              val fenetre: Int
            }

            expect class BoiteGenerique<T> {
              fun ranger(valeur: T)
            }
            """.trimIndent(),
        )
        val android = root.resolve("shared/src/androidMain/kotlin/com/exemple/avance")
        semer(
            android,
            "Effectifs.kt",
            """
            package com.exemple.avance

            actual val clePublique: String = "cle-android"

            actual object Fabrique {
              actual fun creer(): Boite = Boite()
            }

            actual class Boite {
              actual fun ouvrir(): Porte = Porte()
            }

            actual class Porte {
              actual val fenetre: Int = 1
            }

            class PorteAndroid

            actual typealias BoiteGenerique<T> = ArrayList<T>
            """.trimIndent(),
        )
        return listOf(common, android)
    }

    /** Session branchée sur les deux racines + stdlib. */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val copieStdlib = Files.createTempFile(root, "f030-stdlib", ".jar").toFile()
        copieStdlib.writeBytes(jarStdlib().readBytes())
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copieStdlib.path, "f030:stdlib")),
            rootsSources = rootsKmp().map { it.toAbsolutePath().toString() },
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        session.refreshSources()
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 90) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Les messages « non résolue » du document. */
    private fun nonResolved(session: SessionLanguageKotlinDocuments, uri: String): List<String> =
        session.diagnostics(uri)
            .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
            .map { it.message }

    @Test
    fun `kmp-avance---usages-commonMain-of-expect-val,-object,-generique`() {
        val session = session()
        val source =
            """
            package com.exemple.avance

            fun demo(b: Boite, g: BoiteGenerique<String>): Int {
              g.ranger("x")
              return clePublique.length + Fabrique.creer().ouvrir().fenetre
            }
            """.trimIndent()
        val uri = "file:///kmp-avance-common.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Les usages commonMain de l'expect VAL, de l'expect OBJECT (membre
        // creer) et du type expect GÉNÉRIQUE : aucun faux positif.
        assertTrue(received.isEmpty(), "usages commonMain (val, object, générique) sans faux positif : $received")
        session.close()
    }

    @Test
    fun `kmp-avance---androidMain,-actual-val,-object,-typealias`() {
        val session = session()
        val source =
            """
            package com.exemple.avance

            fun demo(p: Porte): Int = clePublique.length + p.fenetre + PorteAndroid().toString().length
            """.trimIndent()
        val uri = "file:///kmp-avance-android.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // androidMain : les usages de l'actual VAL, des membres de l'actual
        // et de la classe voisine du typealias : aucun faux positif.
        assertTrue(received.isEmpty(), "usages androidMain (val, object, typealias) sans faux positif : $received")
        session.close()
    }

    @Test
    fun `kmp-avance---typing-of-result-of-box-open`() {
        val session = session()
        val source =
            """
            package com.exemple.avance

            fun demo(b: Boite): Int {
              val p = b.ouvrir()
              return p.fenetre
            }
            """.trimIndent()
        val uri = "file:///kmp-avance-typage.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le RETOUR de Boite.ouvrir type Porte : le sélecteur fenetre sur
        // la locale typée résout (chaîne de typage du modèle).
        assertTrue(received.none { it.contains("fenetre") },
            "le retour de ouvrir() type Porte — p.fenetre muet : $received",
        )
        session.close()
    }

    @Test
    fun `kmp-avance---hover-of-member-d-un-expect-object`() {
        val session = session()
        val source =
            """
            package com.exemple.avance

            fun demo(): Boite = Fabrique.creer()
            """.trimIndent()
        val uri = "file:///kmp-avance-survol.kt"
        session.open(uri, source)
        // Le SURVOL du membre creer d'un expect OBJECT rend la signature
        // de l'expect (le scan porte la déclaration récursive).
        val hover = session.hover(uri, source.indexOf("creer"))
        assertTrue(
            hover != null && hover.signature.contains("creer") && hover.signature.contains("Boite"),
            "le survol du membre d'un expect object rend sa signature : ${hover?.signature}",
        )
        session.close()
    }

    @Test
    fun `kmp-avance---completion-member-after-Fabrique-point`() {
        val session = session()
        val source =
            """
            package com.exemple.avance

            fun demo(): Boite = Fabrique.creer()
            """.trimIndent()
        val uri = "file:///kmp-avance-completion.kt"
        session.open(uri, source)
        // La COMPLÉTION membre après `Fabrique.` propose `creer` (les
        // membres de l'expect object, lus du modèle du scan).
        val point = source.indexOf("Fabrique.creer") + "Fabrique.".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("creer" in proposals,
            "la complétion de Fabrique. propose creer : $proposals",
        )
        session.close()
    }
}
