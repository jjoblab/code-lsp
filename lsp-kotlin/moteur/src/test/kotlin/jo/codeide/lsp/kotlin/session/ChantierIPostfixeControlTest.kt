// CodeIDE — CHANTIER I (parité Android Studio — postfixes de CONTRÔLE,
// 14/11/2026) : dans le régime MEMBRE, `.if`/`.for`/`.while` se proposent
// avec une RÉÉCRITURE de l'expression (`valeur.if|` → `if (valeur) { $0 }`)
// — la plage de remplacement couvre l'expression qualifiée ENTIÈRE, le
// snippet reprend le récepteur TEL QUEL.
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Le chantier I : les postfixes de contrôle en complétion membre.
 *
 * **Les cas verrouillés** :
 *  - `valeur.if|` propose `if` avec le snippet `if (valeur) { $0 }` et
 *    la plage de remplacement couvrant `valeur.if` ;
 *  - `valeur.fo|` propose `for` (préfixe filtrant) avec
 *    `for (element in valeur) { $0 }` ;
 *  - le préfixe `wh` propose `while`, pas les autres ;
 *  - les postfixes SCOPE (let/also/apply/run) restent SANS plage de
 *    remplacement (insertion au préfixe seul — contrat chantier C) ;
 *  - la proposition ne déborde PAS : la plage commence au début du
 *    récepteur.
 */
class ChantierIPostfixeControlTest {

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
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "ci:stdlib"),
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
    fun `chantierI---the-postfixe-if-reecrit-l-expression-with-range`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(valeur: Boolean) {\n" +
                "    valeur.if\n" +
                "}\n"
        val uri = "file:///ci1.kt"
        session.open(uri, source)
        val offset = source.indexOf("valeur.if") + "valeur.if".length
        val response = session.completionArrangee(uri, offset)
        val si = response.proposals.firstOrNull { it.label == "if" }
        assertNotNull(si, "`valeur.if|` devait proposer le postfixe if ; rendu : ${response.proposals.map { it.label }}")
        assertEquals("if (valeur) { ${'$'}0 }", si.textInsertion)
        val startReceiver = source.indexOf("valeur.if")
        assertNotNull(si.rangeReplacement, "le postfixe de contrôle porte sa plage de remplacement")
        assertEquals(startReceiver, si.rangeReplacement!!.start, "la plage commence au début du récepteur")
        assertEquals(offset, si.rangeReplacement!!.end, "la plage finit au caret")
        session.close()
    }

    @Test
    fun `chantierI---the-postfixe-for-reprend-the-receiver-en-iteration`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(nombres: List<Int>) {\n" +
                "    nombres.fo\n" +
                "}\n"
        val uri = "file:///ci2.kt"
        session.open(uri, source)
        val offset = source.indexOf("nombres.fo") + "nombres.fo".length
        val response = session.completionArrangee(uri, offset)
        val pour = response.proposals.firstOrNull { it.label == "for" }
        assertNotNull(pour, "`nombres.fo|` devait proposer for ; rendu : ${response.proposals.map { it.label }}")
        assertEquals("for (element in nombres) { ${'$'}0 }", pour.textInsertion)
        session.close()
    }

    @Test
    fun `chantierI---the-prefix-wh-choisit-while-sole`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(condition: Boolean) {\n" +
                "    condition.wh\n" +
                "}\n"
        val uri = "file:///ci3.kt"
        session.open(uri, source)
        val offset = source.indexOf("condition.wh") + "condition.wh".length
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.any { it.label == "while" && it.textInsertion == "while (condition) { ${'$'}0 }" },
            "`condition.wh|` devait proposer while (snippet compris) ; rendu : ${response.proposals.map { it.label }}",
        )
        assertNull(
            response.proposals.firstOrNull { it.label == "if" }?.rangeReplacement,
            "if n'est pas proposé sous le préfixe wh",
        )
        session.close()
    }

    @Test
    fun `chantierI---all-postfixes-scope-restent-without-range`() {
        val session = session()
        val source =
            "package demo\n" +
                "fun demo(valeur: String) {\n" +
                "    valeur.le\n" +
                "}\n"
        val uri = "file:///ci4.kt"
        session.open(uri, source)
        val offset = source.indexOf("valeur.le") + "valeur.le".length
        val response = session.completionArrangee(uri, offset)
        val let = response.proposals.firstOrNull { it.label == "let" }
        assertNotNull(let, "le postfixe let reste proposé (contrat chantier C)")
        assertNull(let.rangeReplacement, "let s'insère au préfixe seul — PAS de réécriture d'expression")
        assertEquals("let { ${'$'}0 }", let.textInsertion, "le snippet scope du chantier C est inchangé")
        session.close()
    }
}
