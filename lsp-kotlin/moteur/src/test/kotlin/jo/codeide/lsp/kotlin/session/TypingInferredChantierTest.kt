// CodeIDE — CHANTIER TYPOAGE INFÉRÉ (parité Android Studio, 14/11/2026) :
// une propriété SANS type écrit dont l'initialisateur est une fabrique
// générique stdlib (`val m = mutableMapOf<Long, Note>()`) type le
// récepteur AVEC ses arguments de type — les complétions membres de la
// chaîne (`m.values.filter { it.ti }`) ne sont plus muettes. Verrou du
// comportement livré (TypageBorne CALL_EXPRESSION classpath + substitution
// + MarcheTypee.Liaison arguments voyagers).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Le chantier typage inféré (parité IDE) : l'initialisateur fabrique
 * générique type la propriété, arguments de type compris.
 *
 * **Les trois cas verrouillés** :
 *  - `mutableMapOf<K, V>()` → `.values.filter { it. }` propose les membres
 *    de V (le correctif Map.values → MutableSet<V> enchaîne) ;
 *  - `mutableListOf<T>()` / `listOf<T>()` → `.filter { it. }` propose les
 *    membres de T.
 *
 * Le montage est celui du cahier (stdlib du runtime, guichet attendu par
 * sondage borné) — aucune ressource externe.
 */
class TypingInferredChantierTest {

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
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "ti:stdlib"),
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
    fun `inferred---mutableMapOf-typé-values-filter-offer-all-members-of-V`() {
        val session = session()
        val source =
            "package demo\n" +
                "data class Note(val titre: String, val contenu: String)\n" +
                "val notes = mutableMapOf<Long, Note>()\n" +
                "fun c(): List<Note> = notes.values.filter { it.ti }\n"
        session.open("file:///ti1.kt", source)
        val offset = source.indexOf("it.ti") + 3
        val response = session.completionArrangee("file:///ti1.kt", offset)
        val labels = response.proposals.map { it.label }
        assertTrue(
            "titre" in labels,
            "`mutableMapOf<Long, Note>()` inféré devait typer values → MutableSet<Note> (titre proposé) ; rendu : $labels",
        )
        assertTrue(
            "contenu" in labels,
            "le membre `contenu` de Note devait être proposé ; rendu : $labels",
        )
        session.close()
    }

    @Test
    fun `inferred---mutableListOf-typé-filter-offer-all-members-of-T`() {
        val session = session()
        val source =
            "package demo\n" +
                "data class Note(val titre: String)\n" +
                "val notes = mutableListOf<Note>()\n" +
                "fun c(): List<Note> = notes.filter { it.ti }\n"
        session.open("file:///ti2.kt", source)
        val offset = source.indexOf("it.ti") + 3
        val response = session.completionArrangee("file:///ti2.kt", offset)
        val labels = response.proposals.map { it.label }
        assertTrue(
            "titre" in labels,
            "`mutableListOf<Note>()` inféré devait typer le récepteur (titre proposé) ; rendu : $labels",
        )
        session.close()
    }

    @Test
    fun `inferred---listOf-typé-filter-offer-all-members-of-T`() {
        val session = session()
        val source =
            "package demo\n" +
                "data class Note(val titre: String)\n" +
                "val notes = listOf<Note>()\n" +
                "fun c(): List<Note> = notes.filter { it.ti }\n"
        session.open("file:///ti3.kt", source)
        val offset = source.indexOf("it.ti") + 3
        val response = session.completionArrangee("file:///ti3.kt", offset)
        val labels = response.proposals.map { it.label }
        assertTrue(
            "titre" in labels,
            "`listOf<Note>()` inféré devait typer le récepteur (titre proposé) ; rendu : $labels",
        )
        session.close()
    }
}
