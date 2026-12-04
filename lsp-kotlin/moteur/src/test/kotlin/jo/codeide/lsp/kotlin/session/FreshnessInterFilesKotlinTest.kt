// CodeIDE — tests de la fraîcheur inter-fichiers par empreinte STAT
// (module :kotlin, vague V-A — GK-038, miroir du schéma Java ADR 0025).
// Code NEUF jjoblab (clean-room — comportement : une modification EXTERNE
// d'un fichier du scan (hors éditeur) est DÉTECTÉE au consult suivant par
// sonde STAT throttlée, la passe delta-only la reprend, le consult d'après
// voit l'état frais — jamais un diagnostic périmé durable).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * La vague V-A(c) — la FRAÎCHEUR INTER-FICHIERS (GK-038) : le document B
 * ouvert voit les changements EXTERNES du fichier A (frère du scan) après
 * la sonde STAT + la passe delta-only — le miroir Kotlin du schéma
 * d'empreintes de l'ADR 0025 Java.
 */
class FreshnessInterFilesKotlinTest {

    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée sur le stdlib + les racines données (sondage borné). */
    private fun session(roots: List<Path>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "fraicheur:stdlib"),
            ),
            rootsSources = roots.map { it.toString() },
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        session.refreshSources()
        return session
    }

    /**
     * L'édition EXTERNE de A (hors éditeur — pas de didChange) est vue par
     * les diagnostics de B : la sonde STAT détecte le disque qui bouge, la
     * passe delta-only reprend A, le consult suivant rend B À JOUR (le
     * symbole disparu de A devient non résolu dans B).
     */
    @Test
    fun `edit-externe-of-A---diagnostics-of-B-fresh-au-consult-following`() {
        val a = root.resolve("A.kt")
        val b = root.resolve("B.kt")
        Files.writeString(a, "package p\n\nfun partage(): Int = 1\n")
        Files.writeString(b, "package p\n\nfun consommateur(): Int = partage()\n")
        val session = session(listOf(root))
        try {
            val uriB = b.toUri().toString()
            session.open(uriB, Files.readString(b))
            val before = session.diagnostics(uriB)
            assertTrue(
                before.none { it.severity == SeverityKotlin.ERROR },
                "B sain tant que A porte partage() (diags: ${before.map { it.code.code }})",
            )

            // Édition EXTERNE : A perd partage() — aucun didChange, aucun
            // événement hôte : le disque seul a bougé.
            Thread.sleep(50)
            Files.writeString(a, "package p\n\nfun remplace(): Int = 2\n")

            // Le premier consult déclenche la sonde (throttle écoulé) et
            // amorce la passe ; on REJOINT l'état frais par sondage borné
            // (la re-publication est un bloc — miroir du cycle hôte réel).
            val limit = System.currentTimeMillis() + 30_000
            var after = session.diagnostics(uriB)
            while (System.currentTimeMillis() < limit &&
                after.none { it.severity == SeverityKotlin.ERROR }
            ) {
                Thread.sleep(100)
                after = session.diagnostics(uriB)
            }
            assertTrue(
                after.any { it.severity == SeverityKotlin.ERROR },
                "B voit la disparition de partage() une fois la passe delta-only publiée " +
                    "(diags: ${after.map { it.code.code }})",
            )
        } finally {
            session.close()
        }
    }

    /**
     * Le scanneur lui-même expose la sonde : un disque intact rend `false`,
     * un mtime qui bouge rend `true` (le contrat de l'empreinte STAT).
     */
    @Test
    fun `probe-stat---intacte-then-perimee-au-change`() {
        val a = root.resolve("A.kt")
        Files.writeString(a, "package p\n\nfun un(): Int = 1\n")
        val session = session(listOf(root))
        try {
            assertTrue(!scanneurExpired(session), "disque intact : la sonde rend faux")
            Thread.sleep(50)
            Files.writeString(a, "package p\n\nfun deux(): Int = 2\n")
            assertTrue(scanneurExpired(session), "mtime bougé : la sonde rend vrai")
        } finally {
            session.close()
        }
    }

    /** Accès de test au scanneur de la session (sonde STAT). */
    private fun scanneurExpired(session: SessionLanguageKotlinDocuments): Boolean {
        val field = SessionLanguageKotlinDocuments::class.java.getDeclaredField("scanneur")
        field.isAccessible = true
        val scanneur = field.get(session) as ScanProjectParesseux
        return scanneur.expiredAuStat()
    }
}
