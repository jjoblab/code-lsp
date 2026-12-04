package jo.codeide.lsp.kotlin.protocol

import org.junit.jupiter.api.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Session 5 (15/11/2026) — l'INFÉRENCE des FABRIQUES stdlib depuis les
 * ARGUMENTS DE VALEUR : la limite connue du rapport test (le modèle
 * conservateur ADR 0107 ne substituait QUE les arguments de type
 * ÉCRITS — `= mutableMapOf("cle" to Note())` sans type écrit restait
 * muet). Les fabriques simples sont maintenant inférées, et la PREUVE
 * passe par la complétion membre : `n.` dans `for (n in notes.values)`
 * propose `titre` SI `values` a rendu MutableSet<Note> (la chaîne
 * complète : fabrique → liaison → values → élément).
 */
class InférenceFabriquesStdlibTest {

    /** Le jar STDLIB du runtime (la fabrique y vit — miroir Fiche043). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** La session avec CLASSPATH stdlib et INDEX PRÊT (sondage borné). */
    private fun sessionWith(uri: String, source: String): jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments {
        val engine = jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique
            as jo.codeide.lsp.kotlin.session.KotlinLanguageEngineCore
        val classpath = jo.codeide.lsp.kotlin.api.ClasspathKotlin(
            entries = listOf(
                jo.codeide.lsp.kotlin.api.EntryClasspathKotlin(
                    jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR,
                    jarStdlib().path,
                    "fab:stdlib",
                ),
            ),
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        // L'index doit être prêt (miroir attendreCouvert Fiche043).
        val limit = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) break
            Thread.sleep(10)
        }
        session.open(uri, source)
        return session
    }

    @Test
    fun `mapOf per argument of value - l element of values is completé`() {
        val uri = "fixture://fabriques.kt"
        val source = """
            package exo

            data class Note(val titre: String)

            val notes = mutableMapOf("cle" to Note("a"))

            fun parcours() {
                notes.values.filter { it. }
            }
        """.trimIndent()
        val session = sessionWith(uri, source)

        // La complétion après « n. » : `titre` figure SI n est un Note —
        // la preuve que values a rendu MutableSet<Note>.
        val pointMember = source.indexOf("it.") + 3
        val completions = session.completion(uri, pointMember)
        assertNotNull(completions, "la complétion membre résout")
        assertTrue(
            completions.any { it.label.startsWith("titre") },
            "l'élément de values est un Note (titre complété via it.) — reçu : ${completions.map { it.label }.take(12)}",
        )
        session.close()
    }

    @Test
    fun `mutableListOf per argument of value - l element is completé`() {
        val uri = "fixture://liste.kt"
        val source = """
            package exo

            data class Article(val nom: String)

            val panier = mutableListOf(Article("stylo"))

            fun go() {
                panier.filter { it. }
            }
        """.trimIndent()
        val session = sessionWith(uri, source)
        // La preuve par la complétion dans filter { it. } : `nom`
        // figure SI l'élément est un Article — la même chaîne que
        // values (fabrique → liaison → attente lambda de filter).
        val pointMember = source.indexOf("it.") + 3
        val completions = session.completion(uri, pointMember)
        assertNotNull(completions, "la complétion membre résout")
        assertTrue(
            completions.any { it.label.startsWith("nom") },
            "l'élément de la liste est un Article (nom complété via it.) — reçu : ${completions.map { it.label }.take(12)}",
        )
        session.close()
    }

    @Test
    fun `all arguments ecrits restent the contract (non regression)`() {
        val uri = "fixture://ecrits.kt"
        val source = """
            package exo

            data class Note(val titre: String)

            val notes = mutableMapOf<String, Note>()

            fun parcours() {
                notes.values.filter { it. }
            }
        """.trimIndent()
        val session = sessionWith(uri, source)
        val pointMember = source.indexOf("it.") + 3
        val completions = session.completion(uri, pointMember)
        assertNotNull(completions, "la complétion membre résout")
        assertTrue(
            completions.any { it.label.startsWith("titre") },
            "les arguments ÉCRITS continuent de typer (contrat inchangé) — reçu : ${completions.map { it.label }.take(12)}",
        )
        session.close()
    }
}
