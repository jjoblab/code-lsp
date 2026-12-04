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
 * Fiche 024 — ReproductionCompanionTest : REPRODUCTION des COMPANION
 * OBJECTS (ADR 0222) — le quatrième monde Kotlin pour la parité Android
 * Studio — 7 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Les compagnons PROJET (anonymes et nommés) vivent dans le document :
 * `Boite.creer()` (membres du compagnon accessibles par le NOM de la
 * classe — portée STATIQUE du conteneur), `Boite.Fabrique.creer()` (la
 * marche imbriquée), le `this` implicite du corps. Les compagnons
 * CLASSPATH (`Regex.escape`, `UInt.MAX_VALUE`) se lisent du jar
 * kotlin-stdlib RÉEL posé en entrée : `kotlin.text.Regex$Companion` porte
 * `escape`, le champ `MAX_VALUE` est typé par son descripteur.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche024ReproductionCompanionTest {

    /** La racine temporaire de la copie du jar. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Le jar android.jar AOSP du classpath de test (Maven Central, API 16). */
    private fun jarAndroid(): java.io.File =
        java.io.File(
            android.util.Log::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une copie isolée d'un jar (le classpath de test reste intact). */
    private fun copieOf(jar: java.io.File, suffix: String): java.io.File {
        val copie = Files.createTempFile(root, "f024-$suffix", ".jar").toFile()
        copie.writeBytes(jar.readBytes())
        return copie
    }

    /** Session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments = sessionOn(listOf(copieOf(jarStdlib(), "stdlib")))

    /**
     * Le jar de fixture du compagnon AUTOCONTENU : `exo.lib.Boussole` et
     * son compagnon `exo.lib.Boussole$Companion` (une méthode d'instance
     * `echappe`, un champ STATIQUE `SEUIL` — la structure exacte d'un
     * compagnon compilé), SANS supertype externe — la chaîne se ferme sur
     * le terminal connu Object, la preuve de la garde D3 s'exerce VRAIMENT
     * (le stdlib réel ne s'y prête pas : `Regex` implémente
     * `java.io.Serializable`, `UInt` implémente `java.lang.Comparable` —
     * des maillons absents des jars de test, la chaîne resterait ouverte).
     */
    private fun jarCompagnonAutocontenu(): java.io.File =
        ToolsJarFixture.Batisseur()
            .classe(
                "exo.lib.Boussole", null,
                ToolsJarFixture.fieldStatic("Companion", "Lexo/lib/Boussole\$Companion;"),
            )
            .classe(
                "exo.lib.Boussole\$Companion", null,
                ToolsJarFixture.method("echappe", "(Ljava/lang/String;)Ljava/lang/String;"),
                ToolsJarFixture.fieldStatic("SEUIL", "I"),
            )
            .write(root, "fixture-compagnon.jar")

    /** Session branchée sur les jars donnés (guichet attendu par sondage borné). */
    private fun sessionOn(jars: List<java.io.File>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f024:$i:${jar.name}")
            },
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Session SANS classpath (les compagnons projet seuls — guichet muet attendu). */
    private fun sessionWithoutClasspath(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(entries = emptyList(), rootsSources = emptyList())
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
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
    fun `companion-anonyme---box-point-create(),-zero-false-positive-and-capabilities`() {
        val session = sessionWithoutClasspath()
        val source =
            """
            class Boite(val contenu: String) {
              companion object {
                fun creer(): Boite = Boite("neuve")
              }
            }

            fun demo(): Boite = Boite.creer()
            """.trimIndent()
        val uri = "file:///companion-anonyme.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("creer") },
            "Boite.creer() (compagnon anonyme) muet : $received",
        )
        // Les CAPACITÉS : la complétion après `Boite.` propose `creer`
        // (portée STATIQUE du conteneur — miroir Android Studio).
        val point = source.indexOf("Boite.creer()") + "Boite.".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("creer" in proposals,
            "la complétion de Boite. propose creer : $proposals",
        )
        session.close()
    }

    @Test
    fun `companion-nomme---members-sub-the-class-and-sub-l-object`() {
        val session = sessionWithoutClasspath()
        val source =
            """
            class Boite(val contenu: String) {
              companion object Fabrique {
                fun creer(): Boite = Boite("neuve")
              }
            }

            fun demo(): Boite {
              val a = Boite.creer()
              val b = Boite.Fabrique.creer()
              return a
            }
            """.trimIndent()
        val uri = "file:///companion-nomme.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Les membres du compagnon nommé sont atteints sous la CLASSE
        // (`Boite.creer()`) ET sous l'OBJET (`Boite.Fabrique.creer()`).
        assertTrue(received.none { it.contains("creer") },
            "Boite.creer() ET Boite.Fabrique.creer() muets : $received",
        )
        session.close()
    }

    @Test
    fun `body-of-compagnon---this-implicite-some-members`() {
        val session = sessionWithoutClasspath()
        val source =
            """
            class Boite(val contenu: String) {
              companion object {
                const val CLE = "boite"

                fun creer(): Boite = Boite(nom())

                fun nom(): String = CLE
              }
            }
            """.trimIndent()
        val uri = "file:///corps-compagnon.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le CORPS du compagnon : `nom()` et `CLE` nus (le this implicite
        // du compagnon) — jamais signalés.
        assertTrue(received.none { it.contains("nom") || it.contains("CLE") },
            "this implicite du compagnon muet : $received",
        )
        session.close()
    }

    @Test
    fun `object-simple-non-regression---ADR-0220-inchangée`() {
        val session = sessionWithoutClasspath()
        val source =
            """
            object Util {
              fun aide(): Int = 1
            }

            fun demo(): Int = Util.aide()
            """.trimIndent()
        val uri = "file:///objet-simple.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("aide") },
            "Util.aide() (objet simple, ADR 0220) muet : $received",
        )
        session.close()
    }

    @Test
    fun `companion-of-classpath---Regex-point-escape-resolve-and-s-offre`() {
        val session = session()
        val source =
            """
            fun demo(): String = Regex.escape("a.b")
            """.trimIndent()
        val uri = "file:///regex-escape.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // `escape` vit sur kotlin.text.Regex$Companion (méthode d'instance
        // du compagnon) : le sélecteur sur la CLASSE résout.
        assertTrue(received.none { it.contains("escape") },
            "Regex.escape (compagnon du classpath) muet : $received",
        )
        // ET S'OFFRE : la complétion après `Regex.` propose `escape`.
        val point = source.indexOf("Regex.escape") + "Regex.".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("escape" in proposals,
            "la complétion de Regex. propose escape : $proposals",
        )
        session.close()
    }

    @Test
    fun `companion-of-classpath---UInt-point-MAX_VALUE-field-typé`() {
        val session = session()
        val source =
            """
            import kotlin.UInt

            fun demo(): Int = UInt.MAX_VALUE
            """.trimIndent()
        val uri = "file:///uint-maxvalue.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("MAX_VALUE") },
            "UInt.MAX_VALUE (champ du classpath) muet : $received",
        )
        // Le champ est TYPÉ : le survol rend la signature dépouillée du
        // descripteur (`MAX_VALUE: Int` — le champ statique I de
        // kotlin.UInt) avec son propriétaire déclarant.
        val hover = session.hover(uri, source.indexOf("MAX_VALUE"))
        assertTrue(hover != null && hover.signature.contains("MAX_VALUE") && hover.signature.contains("Int"),
            "le survol de UInt.MAX_VALUE rend le champ typé : ${hover?.signature}",
        )
        session.close()
    }

    @Test
    fun `guard-D3---member-notFound-of-compagnon-reste-signale`() {
        val session = sessionOn(listOf(jarCompagnonAutocontenu()))
        val source =
            """
            import exo.lib.Boussole

            fun demo(): String = Boussole.echappe("x") + Boussole.MEMBRE_INTROUVABLE
            """.trimIndent()
        val uri = "file:///garde-compagnon.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le compagnon est CLOSE et énumérable : `echappe` (membre du
        // compagnon) est muet, un nom qui n'y vit PAS reste SIGNALÉ (la
        // garde D3 de la fiche — l'émission est attendue, le harnais ne
        // valide pas un « tout muet »).
        assertTrue(received.none { it.contains("echappe") },
            "Boussole.echappe (membre du compagnon) muet : $received",
        )
        assertEquals(1, received.size, "un membre introuvable du compagnon reste signalé : $received")
        assertTrue(received.single().contains("MEMBRE_INTROUVABLE"))
        session.close()
    }
}
