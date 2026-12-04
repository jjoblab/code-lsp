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
 * Fiche 031 — ReproductionKmpTest : REPRODUCTION du template Kotlin
 * Multiplatform (KMP) d'Android Studio au niveau MOTEUR — 5 comportements
 * du cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le module `shared` a DEUX racines sources : commonMain (les `expect`) et
 * androidMain (les `actual`) — le paquet y vit DEUX fois, le scan des
 * racines nourrit le modèle des DEUX côtés, les usages de chaque côté ne
 * voient AUCUN faux positif. Le go-to-definition de l'usage commonMain
 * va vers l'`expect` (fiche 031 : URI de fichier + plage du nom du scan).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche031ReproductionKmpTest {

    /** La racine temporaire du module shared. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Sème un fichier dans un dossier donné et rend le dossier. */
    private fun semer(directory: Path, nameFile: String, contenu: String): Path {
        Files.createDirectories(directory)
        Files.writeString(directory.resolve(nameFile), contenu)
        return directory
    }

    /** Les DEUX racines du module shared : commonMain et androidMain. */
    private fun rootsKmp(): List<Path> {
        val common = semer(
            root.resolve("shared/src/commonMain/kotlin/com/exemple/kmp"),
            "Platform.kt",
            """
            package com.exemple.kmp

            expect fun platformName(): String

            expect class Platform
            """.trimIndent(),
        )
        semer(
            root.resolve("shared/src/commonMain/kotlin/com/exemple/kmp"),
            "Greeting.kt",
            """
            package com.exemple.kmp

            class Greeting {
              fun saluer(): String = "Bonjour " + platformName()
            }
            """.trimIndent(),
        )
        val android = semer(
            root.resolve("shared/src/androidMain/kotlin/com/exemple/kmp"),
            "Platform.android.kt",
            """
            package com.exemple.kmp

            actual fun platformName(): String = "Android"

            class AndroidPlatform

            actual typealias Platform = AndroidPlatform
            """.trimIndent(),
        )
        return listOf(common, android)
    }

    /** Session branchée sur les deux racines + stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val copieStdlib = Files.createTempFile(root, "f031-stdlib", ".jar").toFile()
        copieStdlib.writeBytes(jarStdlib().readBytes())
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copieStdlib.path, "f031:stdlib")),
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
    fun `kmp---commonMain,-expect-and-usages,-zero-false-positive`() {
        val session = session()
        val source =
            """
            package com.exemple.kmp

            fun demo(p: Platform): String = platformName() + Greeting().saluer()
            """.trimIndent()
        val uri = "file:///kmp-common-usages.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // commonMain : les usages de l'expect (fonction, classe) et de la
        // classe voisine ne voient AUCUN faux positif — le scan des deux
        // racines nourrit le modèle.
        assertTrue(received.isEmpty(), "usages commonMain sans faux positif : $received")
        session.close()
    }

    @Test
    fun `kmp---expect-declasse-and-function,-file-same,-zero-false-positive`() {
        val session = session()
        val source =
            """
            package com.exemple.kmp

            expect fun calculer(): Int

            expect class Conteneur

            fun demo(c: Conteneur): Int = calculer() + c.toString().length
            """.trimIndent()
        val uri = "file:///kmp-expect-meme-fichier.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // L'expect de classe et de fonction dans le MÊME fichier que les
        // usages : aucun faux positif.
        assertTrue(received.isEmpty(), "expect et usages du même fichier sans faux positif : $received")
        session.close()
    }

    @Test
    fun `kmp---androidMain,-actual-and-usages,-zero-false-positive`() {
        val session = session()
        val source =
            """
            package com.exemple.kmp

            actual fun versionAndroid(): String = "15"

            fun demo(): String = platformName() + versionAndroid() + AndroidPlatform().toString()
            """.trimIndent()
        val uri = "file:///kmp-android-usages.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // androidMain : les actual (la fonction actual platformName vit
        // dans la racine) et les usages croisés ne voient AUCUN faux
        // positif.
        assertTrue(received.isEmpty(), "usages androidMain sans faux positif : $received")
        session.close()
    }

    @Test
    fun `kmp---hover-of-l-expect-platformName-since-commonMain`() {
        val session = session()
        val source =
            """
            package com.exemple.kmp

            fun demo(): String = platformName()
            """.trimIndent()
        val uri = "file:///kmp-survol-expect.kt"
        session.open(uri, source)
        // Le SURVOL de l'usage rend la signature de l'EXPECT (le scan des
        // racines porte la déclaration externe).
        val hover = session.hover(uri, source.indexOf("platformName"))
        assertTrue(
            hover != null && hover.signature.contains("platformName") && hover.signature.contains("String"),
            "le survol de platformName rend la signature de l'expect : ${hover?.signature}",
        )
        session.close()
    }

    @Test
    fun `kmp---definition-go-to-since-l-usage-common-to-l-expect`() {
        val session = session()
        val source =
            """
            package com.exemple.kmp

            fun demo(): String = platformName()
            """.trimIndent()
        val uri = "file:///kmp-definition-expect.kt"
        session.open(uri, source)
        // Le GO-TO-DEFINITION de l'usage commonMain va vers l'EXPECT :
        // l'URI de FICHIER du scan (Platform.kt de commonMain) et la plage
        // du nom de la déclaration.
        val locations = session.definition(uri, source.indexOf("platformName"))
        assertEquals(1, locations.size, "un emplacement de définition : $locations")
        val target = locations.single()
        assertTrue(
            target.uri.endsWith("Platform.kt"),
            "la définition vit dans Platform.kt de commonMain : ${target.uri}",
        )
        assertTrue(target.range.start >= 0 && target.range.end > target.range.start, "la plage du nom est rendue")
        session.close()
    }
}
