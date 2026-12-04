// CodeIDE — tests du SPI mémoire de la session (module :kotlin, vague V-A —
// ADR 0117/0134 : budgets octets + observateur onTrimMemory). Code NEUF
// jjoblab (clean-room — comportements : la vidange est HONNÊTE, tout se
// reconstruit ; la session fermée ignore silencieusement ; le budget
// d'octets vidange au plafond).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.LevelMemoryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.resolve.CacheBoundBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * La vague V-A — le SPI MÉMOIRE : [SessionLangageKotlin.reduireMemoire]
 * (l'hôte traduit ses rappels plateforme en niveaux neutres) et les
 * BUDGETS D'OCTETS des caches de la vue JVM (vidange au plafond,
 * reconstruction à la demande — jamais une perte de justesse).
 */
class MemorySessionKotlinTest {

    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "memoire:stdlib"),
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

    /**
     * Le BUDGET D'OCTETS vidange au plafond : un cache dont le budget est
     * dépassé se vide ENTIÈREMENT avant d'accueillir la nouvelle entrée
     * (jamais de croissance silencieuse, jamais de perte de justesse — la
     * relecture reconstruit).
     */
    @Test
    fun `budget-bytes---vidange-whole-au-cap`() {
        val cache = CacheBoundBytes<String, String>(budgetBytes = 200L) { key, value ->
            40L + 2L * (key.length + value.length)
        }
        // Trois entrées d'environ 100 octets : la troisième dépasse 200.
        cache["aaaa"] = "valeur-aaaa"
        cache["bbbb"] = "valeur-bbbb"
        assertEquals(2 * (40L + 2L * 15), cache.bytesEstimated, "deux entrées budgétées")
        cache["cccc"] = "valeur-cccc"
        assertEquals(40L + 2L * 15, cache.bytesEstimated, "la vidange au plafond ne garde que la nouvelle entrée")
        assertEquals(null, cache["aaaa"], "l'entrée d'avant plafond est partie")
        assertEquals("valeur-cccc", cache["cccc"], "la nouvelle entrée vit")
        cache.clear()
        assertEquals(0L, cache.bytesEstimated, "la vidange explicite remet le compteur à zéro")
    }

    /**
     * Le budget d'octets compte AUSSI les témoins `null` (l'introuvable
     * caché est une entrée qui occupe — jamais de table infinie de
     * négatifs).
     */
    @Test
    fun `budget-bytes---witness-null-compte-and-serves`() {
        val cache = CacheBoundBytes<String, Nothing?>(budgetBytes = 1L) { key, _ -> 40L + 2L * key.length }
        cache["introuvable"] = null
        assertTrue(cache.contains("introuvable"), "le témoin null est servi")
        assertEquals(null, cache["introuvable"], "la valeur null est retournée telle quelle")
        assertTrue(cache.bytesEstimated > 0L, "le témoin null occupe son budget")
    }

    /**
     * reduireMemoire(FAIBLE) vidange les caches de lecture paresseuse de la
     * vue JVM — et la REQUÊTE suivante reconstruit : le diagnostic d'avant
     * et d'après la vidange est IDENTIQUE (jamais une perte de justesse).
     */
    @Test
    fun `reduire-memory---vidange-then-reconstruit-identique`() {
        val session = session()
        try {
            val source = "fun demo() { Intrinsics introuvable = 1 }\n"
            session.open("file:///memoire.kt", source)
            val before = session.diagnostics("file:///memoire.kt")
            assertTrue(before.isNotEmpty(), "le document porte des diagnostics (syntaxe/typage)")
            val occupation = session.indexSiPret()?.viewJvm?.occupationBytesEstimee() ?: 0L
            session.reduireMemory(LevelMemoryKotlin.WEAK)
            val afterVidange = session.indexSiPret()?.viewJvm?.occupationBytesEstimee() ?: 0L
            assertEquals(0L, afterVidange, "la vidange FAIBLE remet l'occupation à zéro (était $occupation)")
            val after = session.diagnostics("file:///memoire.kt")
            assertEquals(before.map { it.code to it.range.start }, after.map { it.code to it.range.start },
                "la reconstruction rend le diagnostic identique")
        } finally {
            session.close()
        }
    }

    /** Une session FERMÉE ignore silencieusement la réduction (no-op honnête). */
    @Test
    fun `reduire-memory---session-closed-no-op-quiet`() {
        val session = session()
        session.close()
        session.reduireMemory(LevelMemoryKotlin.URGENT)
        assertEquals(emptyList(), session.diagnostics("file:///quelconque.kt"), "fermée = vide, jamais d'exception")
    }

    /** Les niveaux forment une échelle croissante (l'hôte traduit sa plateforme dessus). */
    @Test
    fun `levels---scale-croissante-documentee`() {
        assertTrue(LevelMemoryKotlin.UI_MASQUEE < LevelMemoryKotlin.WEAK)
        assertTrue(LevelMemoryKotlin.WEAK < LevelMemoryKotlin.CRITICAL)
        assertTrue(LevelMemoryKotlin.CRITICAL < LevelMemoryKotlin.URGENT)
    }

    /** Le cache borné ne s'utilise qu'en interne : l'estimation négative est impossible (défensif). */
    @Test
    fun `budget-bytes---reecriture-d-a-key-ne-leak-pas`() {
        val cache = CacheBoundBytes<String, String>(budgetBytes = 10_000L) { key, value ->
            40L + 2L * (key.length + value.length)
        }
        cache["cle"] = "première-valeur-longue-pour-le-budget"
        val first = cache.bytesEstimated
        cache["cle"] = "x"
        assertTrue(cache.bytesEstimated < first, "la réécriture remplace le coût, elle ne l'accumule pas")
        assertEquals("x", cache["cle"], "la valeur remplacée est servie")
    }
}
