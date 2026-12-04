// CodeIDE — CHANTIER C (parité Android Studio — complétion postfixe,
// 14/11/2026) : dans le régime MEMBRE, les postfixes usuels (let, also,
// apply, run) se proposent avec leur SNIPPET de transformation —
// `x.le|` rend l'item `let` insérant `let { $0 }` (le point déjà tapé).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Le chantier C : les postfixes du quotidien se proposent en complétion
 * membre avec leur snippet.
 *
 * **Les cas verrouillés** :
 *  - `valeur.le|` propose `let` avec `texteInsertion = "let { $0 }"` ;
 *  - le préfixe FILTRE (aucun postfix hors préfixe : `le` ne rend pas
 *    `also`) ;
 *  - un récepteur STRING propose `let` (le postfixe est UNIVERSEL — il
 *    vit sur tout récepteur typé, jamais sur un récepteur muet).
 */
class ChantierCCompletionPostfixeTest {

    /** Le jar kotlin-stdlib du RUNTIME (ancre de classe, miroir banc). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "cc:stdlib"),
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
        return session
    }

    @Test
    fun `chantierC---the-postfixe-let-se-offer-with-son-snippet`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(): String {\n" +
                "    val valeur = \"x\"\n" +
                "    return valeur.le\n" +
                "}\n"
        val uri = "file:///cc1.kt"
        session.open(uri, source)
        val offset = source.indexOf("valeur.le") + "valeur.le".length
        val response = session.completionArrangee(uri, offset)
        val let = response.proposals.firstOrNull { it.label == "let" }
        assertNotNull(let, "`valeur.le|` devait proposer le postfixe let ; rendu : ${response.proposals.map { it.label }}")
        assertTrue(
            let.textInsertion == "let { ${'$'}0 }",
            "le snippet du postfixe let devait être inséré, reçu : ${let.textInsertion}",
        )
        session.close()
    }

    @Test
    fun `chantierC---the-prefix-filter-all-postfixes`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(): String {\n" +
                "    val valeur = \"x\"\n" +
                "    return valeur.al\n" +
                "}\n"
        val uri = "file:///cc2.kt"
        session.open(uri, source)
        val offset = source.indexOf("valeur.al") + "valeur.al".length
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.any { it.label == "also" && it.textInsertion == "also { ${'$'}0 }" },
            "`valeur.al|` devait proposer also (snippet compris) ; rendu : ${response.proposals.map { it.label }}",
        )
        assertTrue(
            response.proposals.none { it.label == "let" },
            "le préfixe `al` ne devait PAS rendre let (filtrage par préfixe) ; rendu : ${response.proposals.map { it.label }}",
        )
        session.close()
    }
}
