package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 023 — ReproductionAppelablesBuiltinTest : REPRODUCTION (mission
 * fiabilisation, étape A.3 — découverte du test différentiel
 * [jo.lspkotlin.classpath.LecteurClassBrutDifferentielTest]) : les
 * FONCTIONS BUILTIN `arrayOf` et `intArrayOf` du stdlib — 2 comportements
 * du cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le moteur prouve l'absence d'un nom nu par la voie 6 (appelables de
 * premier niveau du classpath — ADR 0203) : le jar kotlin-stdlib RÉEL du
 * classpath de test est posé comme ENTRÉE, ses facades `*Kt` décodées par
 * le moteur — AUCUNE vue factice. Les intrinsèques réputées restent MUETTES
 * (silence conservateur D3 : aucune émission hors preuve), les contrôles
 * (`listOf`, `emptyArray`, `println`) pareillement.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche023ReproductionCallablesBuiltinTest {

    /** La racine temporaire de la copie du jar. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une copie isolée du jar (le classpath de test reste intact). */
    private fun copieStdlib(): java.io.File {
        val copie = Files.createTempFile(root, "f023-stdlib", ".jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        return copie
    }

    /** Session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val jar = copieStdlib()
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f023:stdlib")),
            rootsSources = emptyList(),
        )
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
    fun `builtins-arrayOf-and-intArrayOf---intrinsics-réputées,-muets`() {
        val session = session()
        val source =
            """
            fun demo() {
              val a = arrayOf(1, 2, 3)
              val b = intArrayOf(1, 2)
              val c = a.size + b.size
            }
            """.trimIndent()
        val uri = "file:///builtins.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Les intrinseques reputees : MUETS — le stdlib reel est pose en
        // entree, la preuve par absence ne les atteint JAMAIS (D3).
        assertTrue(received.none { it.contains("arrayOf") || it.contains("intArrayOf") },
            "arrayOf et intArrayOf muets : $received",
        )
        session.close()
    }

    @Test
    fun `controls---listOf,-emptyArray-and-println-restent-muets`() {
        val session = session()
        val source =
            """
            fun demo() {
              val l = listOf(1, 2)
              val v = emptyArray<String>()
              println(l.size + v.size)
            }
            """.trimIndent()
        val uri = "file:///builtins-controles.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(
            received.none { it.contains("listOf") || it.contains("emptyArray") || it.contains("println") },
            "listOf, emptyArray et println muets : $received",
        )
        session.close()
    }
}
