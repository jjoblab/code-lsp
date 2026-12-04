package jo.codeide.lsp.java

import jo.codeide.lsp.java.internal.CacheParse
import jo.codeide.lsp.java.internal.PontEcj
import jo.codeide.lsp.java.internal.UnitResolved
import jo.codeide.lsp.java.internal.UnitsSource
import org.eclipse.jdt.internal.compiler.env.INameEnvironment
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Fiche 025 — EcjParseCacheTest : hit sur même (path, source), miss sur
 * changement de source, invalidation ciblée et globale, cohabitation
 * multi-entrées (W8), éviction LRU bornée, partage diagnostics/hover et
 * non-dégradation d'une entrée codegen.
 *
 * Le cache est testé AU-DESSUS du pont ecj avec l'environnement de noms du
 * moteur (résolution réelle, jrt du runtime).
 */
class Fiche025CacheParseTest {

    private lateinit var pont: PontEcj
    private lateinit var cache: CacheParse
    private lateinit var environment: INameEnvironment

    @BeforeEach
    fun prepare() {
        val env = jo.codeide.lsp.java.classpath.EnvironmentNames(emptyList(), emptyList(), null)
        environment = env
        pont = PontEcj(environment, "17")
        cache = CacheParse()
    }

    @AfterEach
    fun release() {
        (environment as jo.codeide.lsp.java.classpath.EnvironmentNames).dispose()
    }

    private val sourceA = "package demo; public class A { int x; }\n"
    private val sourceA2 = "package demo; public class A { int y; }\n"
    private val sourceB = "package demo; public class B { int x; }\n"

    private fun resolve(source: String): UnitResolved {
        val response = pont.resolve(UnitsSource.EnMemory("/demo/X.java", source), generateCode = false)
        return UnitResolved(response.tree, "/demo/X.java", source, generateCode = false)
    }

    @Test
    fun sameSourceReturnsCachedTree() {
        val tree = resolve(sourceA)
        cache.ranger("/demo/A.java", sourceA, tree, generateCode = false, focused = null)
        val first = cache.obtain("/demo/A.java", sourceA)
        val second = cache.obtain("/demo/A.java", sourceA)
        assertSame(first?.unit, second?.unit, "la MÊME instance d'arbre est retournée (identité référentielle)")
        assertSame(first?.unit, tree)
    }

    @Test
    fun changedSourceTriggersMiss() {
        val v1 = resolve(sourceA)
        val v2 = resolve(sourceA2)
        cache.ranger("/demo/A.java", sourceA, v1, generateCode = false, focused = null)
        cache.ranger("/demo/A.java", sourceA2, v2, generateCode = false, focused = null)
        val lecture1 = cache.obtain("/demo/A.java", sourceA)
        val lecture2 = cache.obtain("/demo/A.java", sourceA2)
        assertNotSame(lecture1?.unit, lecture2?.unit, "deux arbres DISTINCTS — jamais un arbre périmé")
    }

    @Test
    fun invalidateParseCacheForcesMiss() {
        val tree = resolve(sourceA)
        cache.ranger("/demo/A.java", sourceA, tree, generateCode = false, focused = null)
        assertEquals(1, cache.invalidate("/demo/A.java"))
        assertNull(cache.obtain("/demo/A.java", sourceA), "invalidation ciblée : plus d'entrée")
    }

    @Test
    fun diagnosticsFillThenHoverHits() {
        // diagnose (avec codegen) remplit ; resolveUnit (sans codegen) sert.
        val treeDiagnose = resolve(sourceA)
        cache.ranger("/demo/A.java", sourceA, treeDiagnose, generateCode = true, focused = null)
        val read = cache.obtain("/demo/A.java", sourceA)
        assertSame(treeDiagnose, read?.unit, "l'arbre mis en cache par diagnose est servi tel quel")
        assertEquals(true, read?.generateCode)
    }

    @Test
    fun disposeInvalidatesCache() {
        val tree = resolve(sourceA)
        cache.ranger("/demo/A.java", sourceA, tree, generateCode = false, focused = null)
        cache.clear()
        assertNull(cache.obtain("/demo/A.java", sourceA), "dispose invalide tout le cache")
    }

    @Test
    fun alternatingFilesKeepBothEntries() {
        val treeA = resolve(sourceA)
        val treeB = resolve(sourceB)
        cache.ranger("/demo/A.java", sourceA, treeA, generateCode = false, focused = null)
        cache.ranger("/demo/B.java", sourceB, treeB, generateCode = false, focused = null)
        assertSame(treeA, cache.obtain("/demo/A.java", sourceA)?.unit)
        assertSame(treeB, cache.obtain("/demo/B.java", sourceB)?.unit)
        assertSame(treeA, cache.obtain("/demo/A.java", sourceA)?.unit, "retour à A : hit (cohabitation W8)")
    }

    @Test
    fun capacityEvictsLeastRecentlyUsed() {
        val first = resolve(sourceA)
        cache.ranger("/demo/F0.java", sourceA, first, generateCode = false, focused = null)
        // MAX_ENTREES fichiers DISTINCTS ensuite : F0 devient le moins
        // récemment utilisé et doit être évincé.
        for (i in 1..CacheParse.MAX_ENTRIES) {
            val tree = resolve(sourceA)
            cache.ranger("/demo/F$i.java", sourceA, tree, generateCode = false, focused = null)
            assertTrue(cache.taille() <= CacheParse.MAX_ENTRIES, "taille bornée à MAX_ENTREES")
        }
        assertNull(
            cache.obtain("/demo/F0.java", sourceA),
            "F0 (le moins récemment utilisé) a été évincé",
        )
    }

    @Test
    fun invalidateOnePathKeepsOthers() {
        val treeA = resolve(sourceA)
        val treeB = resolve(sourceB)
        cache.ranger("/demo/A.java", sourceA, treeA, generateCode = false, focused = null)
        cache.ranger("/demo/B.java", sourceB, treeB, generateCode = false, focused = null)
        cache.invalidate("/demo/A.java")
        assertSame(treeB, cache.obtain("/demo/B.java", sourceB)?.unit, "B reste un hit")
        assertNull(cache.obtain("/demo/A.java", sourceA), "seul A re-parse")
    }

    @Test
    fun codegenEntryIsNeverDowngraded() {
        // diagnose (put AVEC codegen) puis resolveUnit (put SANS codegen) :
        // l'entrée codegen survit — le diagnostic de re-diagnose est servi
        // par l'arbre conservé, pas re-parse en mode inférieur.
        val treeCodegen = resolve(sourceA)
        cache.ranger("/demo/A.java", sourceA, treeCodegen, generateCode = true, focused = null)
        val treeRead = resolve(sourceA)
        val retained = cache.ranger("/demo/A.java", sourceA, treeRead, generateCode = false, focused = null)
        assertSame(treeCodegen, retained.unit, "l'entrée codegen survit au put sans codegen")
        assertEquals(true, retained.generateCode, "l'attribut codegen est conservé")
    }
}
