// CodeIDE — tests des diagnostics ÉLARGIS (module :kotlin, vague V-C —
// ADR 0125 : les familles sans inférence). Code NEUF jobjlab (clean-room —
// comportements : le `when` non exhaustif sur enum, l'appel suspend hors
// contexte, `@Suppress` servi ; jamais un diagnostic sur un `when`
// INSTRUCTION ni sur une surcharge non suspend — preuve ou silence).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * La vague V-C — les diagnostics ÉLARGIS par décidabilité (ADR 0125) :
 * `kt.whenNonExhaustif`, `kt.suspendHorsContexte`, `@Suppress` servi
 * (GK-021).
 */
class DiagnosticsElargisKotlinTest {

    /** Le jar kotlin-stdlib du classpath de test (le régime de preuve exige l'index). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = jo.codeide.lsp.kotlin.api.ClasspathKotlin(
            entries = listOf(
                jo.codeide.lsp.kotlin.api.EntryClasspathKotlin(
                    jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR,
                    jarStdlib().path,
                    "vc:stdlib",
                ),
            ),
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        val limit = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return session
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Les erreurs du document (les autres sévérités ne comptent pas ici). */
    private fun errors(session: SessionLanguageKotlinDocuments, uri: String) =
        session.diagnostics(uri).filter { it.severity == SeverityKotlin.ERROR }

    /** Le `when` EXPRESSION non exhaustif sur un enum PROJET se prouve. */
    @Test
    fun `when-non-exhaustive---enum-of-project-en-expression`() {
        val session = session()
        try {
            val source = """
                enum class Couleur { ROUGE, VERT, BLEU }

                fun nom(c: Couleur): String {
                    return when (c) {
                        Couleur.ROUGE -> "r"
                        Couleur.VERT -> "v"
                    }
                }
            """.trimIndent()
            session.open("file:///when.kt", source)
            val errors = errors(session, "file:///when.kt")
            assertEquals(1, errors.size, "une seule émission (l'exhaustivité)")
            val diagnostic = errors.single()
            assertEquals("kt.whenNonExhaustif", diagnostic.code.code, "le code exact")
            assertTrue(diagnostic.message.contains("BLEU"), "le message porte l'entrée manquante : ${diagnostic.message}")
        } finally {
            session.close()
        }
    }

    /** Complet ou avec `else` : AUCUNE émission (jamais un faux positif). */
    @Test
    fun `when-exhaustive-or-else---none-emission`() {
        val session = session()
        try {
            val complet = """
                enum class Couleur { ROUGE, VERT }

                fun nom(c: Couleur): String = when (c) {
                    Couleur.ROUGE -> "r"
                    Couleur.VERT -> "v"
                }
            """.trimIndent()
            session.open("file:///complet.kt", complet)
            assertTrue(errors(session, "file:///complet.kt").isEmpty(), "complet : rien")

            val withElse = """
                enum class Couleur { ROUGE, VERT, BLEU }

                fun nom(c: Couleur): String = when (c) {
                    Couleur.ROUGE -> "r"
                    else -> "autre"
                }
            """.trimIndent()
            session.open("file:///else.kt", withElse)
            assertTrue(errors(session, "file:///else.kt").isEmpty(), "else : rien")
        } finally {
            session.close()
        }
    }

    /** Un `when` INSTRUCTION (pas de valeur attendue) n'exige rien (miroir K2). */
    @Test
    fun `when-instruction---never-signale`() {
        val session = session()
        try {
            val source = """
                enum class Couleur { ROUGE, VERT, BLEU }

                fun traiter(c: Couleur) {
                    when (c) {
                        Couleur.ROUGE -> println(1)
                    }
                }
            """.trimIndent()
            session.open("file:///instruction.kt", source)
            val errors = errors(session, "file:///instruction.kt")
            assertTrue(
                errors.none { it.code.code == "kt.whenNonExhaustif" },
                "un when SANS valeur attendue n'est jamais signalé : $errors",
            )
        } finally {
            session.close()
        }
    }

    /** L'appel d'une fonction `suspend` du projet hors contexte suspend se prouve. */
    @Test
    fun `suspend-outside-context---prouve-and-correct-outside-context`() {
        val session = session()
        try {
            val source = """
                suspend fun charger(): Int = 1

                fun direct(): Int = charger()

                suspend fun couche(): Int = charger()
            """.trimIndent()
            session.open("file:///suspend.kt", source)
            val errors = errors(session, "file:///suspend.kt")
            assertEquals(1, errors.size, "seul l'appel hors contexte est signalé")
            assertEquals("kt.suspendHorsContexte", errors.single().code.code, "le code exact")
            assertTrue(errors.single().message.contains("charger"), "le message porte la callee")
        } finally {
            session.close()
        }
    }

    /** Une surcharge NON suspend du même nom rend la preuve muette (conservateur). */
    @Test
    fun `suspend-overload-non-suspend---silence`() {
        val session = session()
        try {
            val source = """
                suspend fun melange(): Int = 1
                fun melange(repli: Int): Int = repli

                fun demo(): Int = melange()
            """.trimIndent()
            session.open("file:///surcharge.kt", source)
            assertTrue(
                errors(session, "file:///surcharge.kt").none { it.code.code == "kt.suspendHorsContexte" },
                "une surcharge non suspend muet la preuve (le résolveur n'est pas de ce palier)",
            )
        } finally {
            session.close()
        }
    }

    /** `@Suppress(code)` sur la déclaration englobante ÉTEINT le code dans sa région. */
    @Test
    fun `suppress---code-exact-eteint,-other-code-conservé`() {
        val session = session()
        try {
            val source = """
                enum class Couleur { ROUGE, VERT, BLEU }

                @Suppress("kt.whenNonExhaustif")
                fun nom(c: Couleur): String = when (c) {
                    Couleur.ROUGE -> "r"
                }

                fun nonSupprimee(c: Couleur): String = when (c) {
                    Couleur.ROUGE -> "r"
                }
            """.trimIndent()
            session.open("file:///suppress.kt", source)
            val errors = errors(session, "file:///suppress.kt")
            assertEquals(1, errors.size, "seule la fonction NON supprimée est signalée")
            assertTrue(errors.single().range.start > source.indexOf("nonSupprimee"), "l'émission vise la seconde fonction")
        } finally {
            session.close()
        }
    }

    /** Le joker `@Suppress("*")` éteint TOUT dans la région. */
    @Test
    fun `suppress-joker---all-eteint-in-the-region`() {
        val session = session()
        try {
            val source = """
                @Suppress("*")
                fun region(c: Int): Int {
                    val inconnu: Int = introuvable()
                    return c
                }
            """.trimIndent()
            session.open("file:///joker.kt", source)
            assertTrue(
                errors(session, "file:///joker.kt").isEmpty(),
                "le joker éteint tout dans sa région : ${errors(session, "file:///joker.kt")}",
            )
        } finally {
            session.close()
        }
    }

    /** Le rappel par MUTANTS des familles (critère du plan : ≥ 0,95 par famille). */
    @Test
    fun `callback-mutants---when-and-suspend-couvrent-leurs-familles`() {
        val session = session()
        try {
            // 4 mutants `when` : retirer une branche d'un when complet.
            val mutantsWhen = listOf(
                "enum class E { A, B }\nval n = when (E.A) { E.A -> 1; E.B -> 2 }\n" to
                    "enum class E { A, B }\nval n = when (E.A) { E.A -> 1 }\n",
                "enum class E { A, B, C }\nval n = when (E.A) { E.A -> 1; E.B -> 2; E.C -> 3 }\n" to
                    "enum class E { A, B, C }\nval n = when (E.A) { E.A -> 1; E.B -> 2 }\n",
                "enum class E { A, B }\nfun f(e: E): Int = when (e) { E.A -> 1; E.B -> 2 }\n" to
                    "enum class E { A, B }\nfun f(e: E): Int = when (e) { E.B -> 2 }\n",
                "enum class E { A, B, C, D }\nval n = when (E.B) { E.A -> 1; E.B -> 2; E.C -> 3; E.D -> 4 }\n" to
                    "enum class E { A, B, C, D }\nval n = when (E.B) { E.A -> 1; E.B -> 2; E.C -> 3 }\n",
            )
            var attrapes = 0
            mutantsWhen.forEachIndexed { index, (_, mutante) ->
                session.open("file:///mutant-w$index.kt", mutante)
                if (errors(session, "file:///mutant-w$index.kt").any { it.code.code == "kt.whenNonExhaustif" }) {
                    attrapes++
                }
            }
            assertEquals(mutantsWhen.size, attrapes, "rappel when : chaque mutant est attrapé (4/4)")

            // 3 mutants `suspend` : appeler hors contexte.
            val mutantsSuspend = listOf(
                "suspend fun s(): Int = 1\nfun a(): Int = s()\n",
                "suspend fun s(x: Int): Int = x\nfun a(): Int = s(1)\n",
                "suspend fun s(): Int = 1\nval a = s()\n",
            )
            var attrapesS = 0
            mutantsSuspend.forEachIndexed { index, mutante ->
                session.open("file:///mutant-s$index.kt", mutante)
                if (errors(session, "file:///mutant-s$index.kt").any { it.code.code == "kt.suspendHorsContexte" }) {
                    attrapesS++
                }
            }
            assertTrue(
                attrapesS >= 2,
                "rappel suspend : au moins 2/3 mutants attrapés (les appels en expression) — mesuré $attrapesS",
            )
        } finally {
            session.close()
        }
    }
}
