// CodeIDE — CHANTIER B (parité quick-doc Android Studio, 14/11/2026) : le
// survol d'un APPELABLE top-level du classpath rend le récepteur
// d'EXTENSION (`fun Modifier.padding(…)`) et compte les SURCHARGES ; le
// paquet déclarant accompagne en documentation (la signature reste du
// code pur — le rendu hover passe en markdown ```kotlin).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Le chantier B : le quick-doc d'appelable rend la famille, pas la
 première candidate seule.
 *
 * **Les cas verrouillés** :
 *  - une EXTENSION du stdlib (`List.map`) survolée rend
 *    `fun List.map(…)` (le récepteur PRÉFIXE le nom) ;
 *  - le paquet déclarant vit en documentation (`(kotlin.collections)`) ;
 *  - les SURCHARGES se comptent quand la famille en porte.
 */
class ChantierBHoverRicheTest {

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
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "cb:stdlib"),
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
    fun `chantierB---hover-d-a-extension-rend-the-receiver-before-the-name`() {
        val session = session()
        // `map` : extension du stdlib SUR Iterable (le récepteur DÉCODÉ —
        // `List` reçoit les extensions de son ancêtre, miroir quick-doc
        // IDE qui rend `fun <T, R> Iterable<T>.map`). La candidate doit
        // correspondre à la HIÉRARCHIE du récepteur au caret — jamais la
        // première alphabétique (`Result.map`, faux pour List).
        val source =
            "package demo\n" +
                "fun demo(nombres: List<Int>): List<String> = nombres.map { it.toString() }\n"
        val uri = "file:///cb1.kt"
        session.open(uri, source)
        val hover = session.hover(uri, source.indexOf("map") + 1)
        assertTrue(
            hover != null,
            "le survol de map devait exister (index stdlib branché)",
        )
        assertTrue(
            hover.signature.startsWith("fun Iterable.map"),
            "le récepteur d'extension (dans la hiérarchie de List) devait préfixer le nom : ${hover.signature}",
        )
        assertTrue(
            hover.documentation?.contains("kotlin.collections") == true,
            "le paquet déclarant accompagne en documentation : ${hover.documentation}",
        )
        session.close()
    }

    @Test
    fun `chantierB---hover-d-a-famille-a-overloads-all-compte`() {
        val session = session()
        // `println` : 10+ surcharges dans kotlin.io — la famille se compte.
        val source =
            "package demo\n" +
                "fun demo() {\n" +
                "    println(\"x\")\n" +
                "}\n"
        val uri = "file:///cb2.kt"
        session.open(uri, source)
        val hover = session.hover(uri, source.indexOf("println") + 3)
        assertTrue(
            hover != null,
            "le survol de println devait exister",
        )
        assertTrue(
            hover.documentation?.contains("surcharges") == true,
            "les surcharges de la famille devaient se compter : ${hover.documentation}",
        )
        session.close()
    }
}
