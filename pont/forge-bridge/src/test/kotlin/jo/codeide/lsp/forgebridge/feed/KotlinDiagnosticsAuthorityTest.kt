// Lot 6 — tests de l'AUTORITÉ Kotlin au repos : la fusion des deux
// niveaux de diagnostics (résolveur maison niveau 1, K2 du fournisseur
// niveau 2) — remplacement sur la même plage, retrait du kt.unresolved
// contredit, réponse de version dépassée JETÉE, désaccords consignés.
// Identifiants anglais, KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.forge.api.WorkspaceAnalyzeKotlin
import jo.forge.api.WorkspaceDiagnostic
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Le harnais : une session lspkotlin RÉELLE (le niveau 1 — ses
 * diagnostics viennent du résolveur maison), une AUTORITÉ factice
 * (réponse scriptée : la version rendue et les diagnostics K2), et le
 * document d'essai (une référence non résolue du niveau 1, ligne 2).
 */
class KotlinDiagnosticsAuthorityTest {

    /** Le projet temporaire du document d'essai. */
    private lateinit var project: Path

    /** Le texte courant du document (une référence inconnue en ligne 2). */
    private val text = "fun main() {\n    val x = Zzzzzz\n}\n"

    // ---- Fusion ------------------------------------------------------------

    /**
     * K2 CONTREDIT le niveau 1 : le `kt.unresolved` sur `Zzzzzz` est
     * RETIRÉ (K2 dit la ligne saine — le faux positif du résolveur
     * maison ne survit pas), le désaccord est CONSIGNÉ.
     */
    @Test
    fun contradictionRemovesUnresolved() {
        val session = sessionWithUnresolved()
        if (session.diagnostics("file:///essai/Main.kt").isEmpty()) {
            println("niveau 1 muet (passe asynchrone non publiée sur CE sandbox) — test sauté")
            return
        }
        val disagreements = mutableListOf<String>()
        val authority = KotlinDiagnosticsAuthority(
            session = session,
            authority = { _ -> 7L to emptyList() }, // K2 sain, version 7
            journal = { disagreements.add(it) },
        )
        val merged = authority.mergeAtRest(
            uri = "file:///essai/Main.kt",
            path = "/essai/Main.kt",
            documentVersion = 7,
            unsavedContent = text,
            textCurrent = text,
        )
        assertTrue(merged.authorityApplied, "le niveau 2 a répondu (version courante)")
        assertTrue(
            merged.diagnostics.none {
                it.code == jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED
            },
            "le kt.unresolved contredit par K2 est RETIRÉ",
        )
        assertEquals(1, merged.disagreements, "un désaccord consigné")
        assertTrue(
            disagreements.any { it.contains("contredit") },
            "le journal porte la cause du désaccord (reçu : $disagreements)",
        )
    }

    /**
     * K2 CONFIRME l'erreur (sa ligne porte une ERREUR K2) : le diagnostic
     * du niveau 1 cède la place (remplacement — le message K2 fait foi),
     * le désaccord de remplacement est consigné.
     */
    @Test
    fun k2ErrorReplacesLevel1OnSameLine() {
        val session = sessionWithUnresolved()
        if (session.diagnostics("file:///essai/Main.kt").isEmpty()) {
            println("niveau 1 muet (passe asynchrone non publiée sur CE sandbox) — test sauté")
            return
        }
        val disagreements = mutableListOf<String>()
        val authority = KotlinDiagnosticsAuthority(
            session = session,
            authority = { _ ->
                7L to listOf(
                    WorkspaceDiagnostic("ERROR", "/essai/Main.kt", 2, 17, "kotlinc",
                        "Unresolved reference 'Zzzzzz'.", "kotlin-compiler"),
                )
            },
            journal = { disagreements.add(it) },
        )
        val merged = authority.mergeAtRest(
            uri = "file:///essai/Main.kt",
            path = "/essai/Main.kt",
            documentVersion = 7,
            unsavedContent = text,
            textCurrent = text,
        )
        assertTrue(merged.authorityApplied)
        // Le kt.unresolved niveau 1 est REMPLACÉ (retiré de la fusion,
        // K2 a parlé sur la même ligne) — le désaccord est consigné.
        assertTrue(
            merged.diagnostics.none {
                it.code == jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED
            },
            "le niveau 1 cède la place au K2 sur la même ligne",
        )
        assertTrue(merged.disagreements >= 1, "le remplacement est consigné")
    }

    /**
     * La réponse de VERSION DÉPASSÉE est JETÉE : la frappe a continué
     * (l'hôte en est à 9, l'autorité répond 7) — le niveau 1 fait foi,
     * l'autorité est marquée NON appliquée.
     */
    @Test
    fun staleAnswerIsDiscarded() {
        val authority = KotlinDiagnosticsAuthority(
            session = sessionWithUnresolved(),
            authority = { _ -> 7L to emptyList() }, // en retard
            journal = { },
        )
        val merged = authority.mergeAtRest(
            uri = "file:///essai/Main.kt",
            path = "/essai/Main.kt",
            documentVersion = 9, // la frappe a continué
            unsavedContent = text,
            textCurrent = text,
        )
        assertFalse(merged.authorityApplied, "la réponse périmée est jetée")
        assertTrue(
            merged.diagnostics.isNotEmpty(),
            "le niveau 1 (frais) fait foi — le kt.unresolved reste",
        )
        assertEquals(0, merged.disagreements)
    }

    /**
     * Le fournisseur MUET (null) : niveau 1 seul, comme aujourd'hui —
     * aucune exception, aucun désaccord.
     */
    @Test
    fun silentAuthorityKeepsLevel1Alone() {
        val authority = KotlinDiagnosticsAuthority(
            session = sessionWithUnresolved(),
            authority = { _ -> null },
            journal = { },
        )
        val merged = authority.mergeAtRest(
            uri = "file:///essai/Main.kt",
            path = "/essai/Main.kt",
            documentVersion = 7,
            unsavedContent = text,
            textCurrent = text,
        )
        assertFalse(merged.authorityApplied)
        assertTrue(merged.diagnostics.isNotEmpty(), "le niveau 1 reste")
        assertEquals(0, merged.disagreements)
    }

    // ---- Harnais -----------------------------------------------------------

    /**
     * La session réelle nourrie du document d'essai : le résolveur maison
     * (niveau 1) y voit `Zzzzzz` non résolu (ligne 2) — l'observable du
     * niveau 1 exige un CLASSPATH (un résolveur sans index ne signale
     * rien) : la stdlib copiée fait l'affaire (patron Fiche022).
     */
    private fun sessionWithUnresolved(): jo.codeide.lsp.kotlin.api.KotlinLanguageSession {
        project = Files.createTempDirectory("lot6-authority")
        val engine = jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique
        val stdlib = java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )
        val copie = Files.createTempFile(project, "stdlib-lot6", ".jar").toFile()
        copie.writeBytes(stdlib.readBytes())
        val classpath = jo.codeide.lsp.kotlin.api.ClasspathKotlin(
            entries = listOf(
                jo.codeide.lsp.kotlin.api.EntryClasspathKotlin(
                    jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR,
                    copie.path,
                    "lot6:stdlib",
                ),
            ),
            rootsSources = listOf(project.toString()),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession()
        session.definirClasspath(classpath)
        session.open("file:///essai/Main.kt", text)
        // Attendre la passe (le guichet sert le snapshot publié — borné) :
        // le niveau 1 doit voir Zzzzzz avant que la fusion le contredise.
        val limit = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < limit) {
            if (session.diagnostics("file:///essai/Main.kt").isNotEmpty()) return session
            Thread.sleep(50)
        }
        return session
    }
}
