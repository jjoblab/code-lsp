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
 * Fiche 037 — ReproductionTypealiasClasspathTest : REPRODUCTION (mission
 * fiabilisation, étape B — rejeu du non-concluant §4 du rapport faux
 * positifs) : un TYPEALIAS PUBLIC d'une bibliothèque Kotlin — 5
 * comportements du cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Aucun miroir bytecode : la sonde [jo.lspkotlin.classpath.SondeTypealiasKotlinxTest]
 * a établi que le corpus kotlinx-datetime 0.6.1 en porte trois
 * (`DayOfWeek`, `Month`, `ZoneOffset`) — la facade `*Kt` est leur seule
 * existence. Le jar RÉEL du classpath de test est posé en entrée : le
 * décodeur @Metadata du moteur en tire les alias publics, la résolution
 * des types qualifiés les consulte (chemin d-bis, vague 2d).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche037ReproductionTypealiasClasspathTest {

    /** La racine temporaire de la copie du jar. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlinx-datetime du classpath de test (jar physique réel). */
    private fun jarDatetime(): java.io.File =
        java.io.File(
            kotlinx.datetime.Clock::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une copie isolée du jar (le classpath de test reste intact). */
    private fun copieDatetime(): java.io.File {
        val copie = Files.createTempFile(root, "f037-datetime", ".jar").toFile()
        copie.writeBytes(jarDatetime().readBytes())
        return copie
    }

    /** Session branchée sur kotlinx-datetime (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val jar = copieDatetime()
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f037:datetime")),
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
    fun `typealias-imported-explicitly---type-nu-muet`() {
        val session = session()
        val source =
            """
            import kotlinx.datetime.DayOfWeek

            fun demo(j: DayOfWeek): Int = 1
            """.trimIndent()
        val uri = "file:///typealias-importe.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le type NU derrière l'import EXPLICITE : muet (l'import exact
        // résout par son nom effectif, l'alias n'a pas de miroir bytecode).
        assertTrue(received.none { it.contains("DayOfWeek") },
            "DayOfWeek importé explicitement : type nu muet : $received",
        )
        session.close()
    }

    @Test
    fun `typealias-qualifie-complet---last-segment-muet`() {
        val session = session()
        val source =
            """
            fun demo(j: kotlinx.datetime.DayOfWeek): Int = 1
            """.trimIndent()
        val uri = "file:///typealias-qualifie.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le chemin QUALIFIÉ COMPLET : le dernier segment reste muet —
        // l'alias public du classpath se consulte par son FQCN (chemin
        // d-bis, vague 2d) alors qu'aucune classe ne le porte.
        assertTrue(received.none { it.contains("DayOfWeek") },
            "kotlinx.datetime.DayOfWeek qualifié : dernier segment muet : $received",
        )
        session.close()
    }

    @Test
    fun `typealias-behind-import-joker---type-nu-muet`() {
        val session = session()
        val source =
            """
            import kotlinx.datetime.*

            fun demo(j: Month): Int = 1
            """.trimIndent()
        val uri = "file:///typealias-joker.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le type NU derrière un import JOKER d'un package non énumérable :
        // muet (l'univers est ouvert, D3 — un joker classpath ne prouve
        // jamais qu'un nom n'y vit pas).
        assertTrue(received.none { it.contains("Month") },
            "Month derrière import joker : type nu muet : $received",
        )
        session.close()
    }

    @Test
    fun `controls---class-real-of-corpus-muette-en-import-and-en-qualifie`() {
        val session = session()
        val source =
            """
            import kotlinx.datetime.Clock

            fun demo(a: Clock, b: kotlinx.datetime.Instant): Int = 1
            """.trimIndent()
        val uri = "file:///controles-classe-reelle.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Les classes RÉELLES du corpus (Clock, Instant — class-files
        // présents dans le jar) : muettes en IMPORT (nom effectif) et en
        // QUALIFIÉ (chemin de classe classpath, voie d).
        assertTrue(
            received.none { it.contains("Clock") || it.contains("Instant") },
            "les classes réelles du corpus sont muettes en import et en qualifié : $received",
        )
        session.close()
    }

    @Test
    fun `control-d3---name-unknown-en-qualifie-reste-signale`() {
        val session = session()
        val source =
            """
            fun demo(j: kotlinx.datetime.NomQuiNExistePas): Int = 1
            """.trimIndent()
        val uri = "file:///controle-d3-qualifie.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le vrai négatif de contrôle : ni classe ni alias ne porte ce nom
        // dans le package — le DERNIER segment reste SIGNALÉ.
        assertEquals(1, received.size, "un nom inconnu en qualifié reste signalé : $received")
        assertTrue(received.single().contains("NomQuiNExistePas"))
        session.close()
    }
}
