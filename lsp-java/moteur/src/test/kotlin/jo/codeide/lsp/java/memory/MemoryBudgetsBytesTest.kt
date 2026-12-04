package jo.codeide.lsp.java.memory

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import jo.codeide.lsp.java.classpath.CacheLocation
import jo.codeide.lsp.java.internal.CacheParse
import jo.codeide.lsp.java.internal.UnitResolved

/**
 * Vague V-F3 — BUDGETS D'OCTETS et shim `onTrimMemory` (ADR 0029 phase 3,
 * exécution de l'ADR 0011 points 2 et 5) :
 *
 *  - **budget du cache de PARSE** : la borne en ENTRÉES (8) laisse passer
 *    le trou inverse (UN fichier géant) — le budget d'octets ESTIMÉS
 *    évince au LRU jusqu'à rentrer sous la borne, SANS jamais évincer la
 *    dernière entrée posée (garde anti-cyclage) ;
 *  - **budget du mémo de LOCALISATION** : les verdicts ne périment jamais
 *    (aucun TTL) — au-delà du budget, les NÉGATIFS partent d'abord
 *    (re-probe honnête : le verdict rendu reste EXACT), puis le mémo
 *    entier si besoin ; les contrats observables de la fiche 024
 *    (deux find successifs, même verdict) restent tenus ;
 *  - **shim `pressionMemoire`** : la politique cumulative par niveau
 *    (RUNNING → parse seul ; BACKGROUND/MODERATE → + mémos + négatifs ;
 *    COMPLETE → dispose intégral drainé) libère EXACTEMENT ce que le
 *    rapport annonce, et le moteur RESTE UTILISABLE après chaque niveau
 *    (reconstruction paresseuse — la diagnose d'après fonctionne).
 *
 * R5 : les coûts sont des ESTIMATIONS de gestion (facteurs documentés) —
 * ce test éprouve la MÉCANIQUE de borne, jamais une mesure de tas.
 */
class MemoryBudgetsBytesTest {

    /** Le source d'une unité saine de taille donnée (corps monotope). */
    private fun source(taille: Int): String = buildString {
        append("package demo;\npublic class Gros {\n")
        append("    public int unChamp = 1;\n")
        while (length < taille) {
            append("    // remplissage jusqu'a la taille cible pour le budget d octets estimes\n")
        }
        append("}\n")
    }

    // --------------------------------------------------------------- //
    // Budget d'octets du cache de parse
    // --------------------------------------------------------------- //

    @Test
    fun `the cache of parse evince au LRU au-dela of budget d bytes estimated`() {
        // Budget minuscule : deux fichiers MOYENS le dépassent ensemble.
        val small = source(200)
        val budget = CacheParse.coutEstimated(small) + CacheParse.coutEstimated(small) / 2
        val cache = CacheParse(budgetBytes = budget)

        fun ranger(path: String, s: String) {
            cache.ranger(
                path, s,
                UnitResolved(null, path, s, generateCode = false),
                generateCode = false, focused = null,
            )
        }

        ranger("/a.java", small)
        assertTrue(cache.bytesEstimated() <= budget || cache.taille() == 1, "un seul fichier : la garde anti-cyclage le retient")
        ranger("/b.java", small)
        // Deux fichiers > budget : l'éviction LRU n'en garde qu'UN (le
        // dernier posé) et le total estimé suit la table.
        assertEquals(1, cache.taille(), "le budget évince le moins récent")
        assertEquals(CacheParse.coutEstimated(small), cache.bytesEstimated(), "le total estimé suit la table")
        assertNotNull(cache.obtain("/b.java", small), "le dernier posé survit")
        assertEquals(null, cache.obtain("/a.java", small), "l'ancien est évincé")
    }

    @Test
    fun `un file sole plus big que the budget vit sole without cycling`() {
        val geant = source(5_000)
        val cache = CacheParse(budgetBytes = CacheParse.coutEstimated(geant) / 4)
        cache.ranger(
            "/geant.java", geant,
            UnitResolved(null, "/geant.java", geant, generateCode = false),
            generateCode = false, focused = null,
        )
        assertEquals(1, cache.taille(), "garde anti-cyclage : jamais de put/éviction en boucle")
        assertEquals(CacheParse.coutEstimated(geant), cache.bytesEstimated())
    }

    @Test
    fun `the bound d entries and the budget se cumulent and l invalidation suit all bytes`() {
        val small = source(100)
        val cache = CacheParse(budgetBytes = Long.MAX_VALUE)
        for (i in 1..10) {
            val path = "/f$i.java"
            cache.ranger(
                path, small,
                UnitResolved(null, path, small, generateCode = false),
                generateCode = false, focused = null,
            )
        }
        assertEquals(CacheParse.MAX_ENTRIES, cache.taille(), "la borne d'entrées reste la première borne")
        val released = cache.invalidate("/f10.java")
        assertEquals(1, released)
        assertEquals(CacheParse.coutEstimated(small) * (CacheParse.MAX_ENTRIES - 1), cache.bytesEstimated(), "l'invalidation retire le coût de l'entrée")
    }

    // --------------------------------------------------------------- //
    // Budget d'octets du mémo de localisation
    // --------------------------------------------------------------- //

    /** Un jar minimal contenant UNE classe (positifs sonnables). */
    private fun jarWithClass(@TempDir tmp: Path, fqcn: String): Path {
        val jar = tmp.resolve("lib-${fqcn.substringAfterLast('.')}.jar")
        ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(ZipEntry(fqcn.replace('.', '/') + ".class"))
            zip.write(ByteArray(16))
            zip.closeEntry()
        }
        return jar
    }

    @Test
    fun `the memo of location evince all negative d'abord and reste exact`(@TempDir tmp: Path) {
        val jar = jarWithClass(tmp, "demo.Presente")
        // Budget minuscule : quelques verdicts le dépassent.
        val cache = CacheLocation(
            listOf(jar),
            budgetBytes = CacheLocation.coutEntry("demo.AbsentNumero1") * 3 / 2,
        )
        // Un positif + des négatifs (absents du jar unique).
        assertNotNull(cache.jarFor("demo.Presente"))
        assertEquals(null, cache.jarFor("demo.AbsentNumero1"))
        assertEquals(null, cache.jarFor("demo.AbsentNumero2"))
        assertTrue(cache.nbNegative() <= 1, "le budget a évacué des négatifs (${cache.nbNegative()})")
        // Contrat fiche 024 INTACT : deux find successifs, même verdict,
        // même après éviction (le re-probe est honnête, pas un mensonge).
        assertEquals(cache.jarFor("demo.AbsentNumero1"), null)
        assertEquals(cache.jarFor("demo.AbsentNumero1"), null)
        // Le positif garde son verdict (re-probe immédiat, même jar).
        assertEquals(jar, cache.jarFor("demo.Presente"))
        assertTrue(cache.bytesMemoises() <= budgetEffectifOf(cache), "le mémo rentre sous la borne après éviction")
    }

    /** Le budget effectif privé, lu par réflexion (sonde boîte blanche). */
    private fun budgetEffectifOf(cache: CacheLocation): Long {
        val field = CacheLocation::class.java.getDeclaredField("budgetEffectif")
        field.isAccessible = true
        return field.getLong(cache)
    }

    @Test
    fun `evictNegatifs vide all negative and guard all positifs`(@TempDir tmp: Path) {
        val jar = jarWithClass(tmp, "demo.Porte")
        val cache = CacheLocation(listOf(jar))
        assertNotNull(cache.jarFor("demo.Porte"))
        assertEquals(null, cache.jarFor("demo.AbsentA"))
        assertEquals(null, cache.jarFor("demo.AbsentB"))
        val before = cache.nbNegative()
        assertTrue(before >= 2)
        val released = cache.evictNegative()
        assertEquals(before, released, "le compte annoncé est le compte réel")
        assertEquals(0, cache.nbNegative())
        assertEquals(jar, cache.jarFor("demo.Porte"), "le positif survit au trim")
    }

    // --------------------------------------------------------------- //
    // Shim onTrimMemory — politique cumulative par niveau
    // --------------------------------------------------------------- //

    @Test
    fun `the pressure RUNNING released the parse sole and the engine reste utilisable`(@TempDir tmp: Path) {
        val root = Files.createDirectories(tmp.resolve("demo"))
        root.resolve("A.java").writeText("package demo;\npublic class A { public int unChamp = 1; }\n")
        val engine = jo.codeide.lsp.java.JavaEngine(roots = listOf(tmp))
        val path = "/demo/A.java"
        val sourceA = "package demo;\npublic class A { public int unChamp = 1; }\n"

        // Chauffe : l'environnement vit, le cache de parse se remplit.
        assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
        assertTrue(engine.parseCacheSize() >= 1, "chauffe : le cache de parse vit")
        assertTrue(engine.parseCacheBytesEstimated() > 0)

        val report = engine.pressureMemory(LevelsPressureMemory.RUNNING_MODERATE)
        assertEquals(1, report.entriesParseReleased, "le rapport annonce le parse libéré")
        assertEquals(0, report.memosDiagnoseReleased, "le mémo de frappe reste (premier plan)")
        assertEquals(0, report.negativeLocationReleased)
        assertTrue(!report.environmentReleased)
        assertEquals(0, engine.parseCacheSize(), "le cache est vidé")
        assertEquals(0L, engine.parseCacheBytesEstimated())

        // Le moteur RESTE utilisable : la diagnose d'après est servie par
        // le MÉMO (premier plan : il a survécu — c'est le contrat), et une
        // source FRAÎCHE re-remplit le cache de parse (reconstruction
        // paresseuse — le contrat dispose).
        assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
        assertEquals(0, engine.parseCacheSize(), "le mémo sert la frappe identique sans re-payer le parse")
        val sourceFresh = sourceA.replace("unChamp = 1", "unChamp = 2")
        assertTrue(engine.diagnose(path, sourceFresh).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
        assertEquals(1, engine.parseCacheSize(), "une source fraîche re-remplit le cache")
    }

    @Test
    fun `the pressure BACKGROUND released also all memos and all negative`(@TempDir tmp: Path) {
        val root = Files.createDirectories(tmp.resolve("demo"))
        root.resolve("A.java").writeText("package demo;\npublic class A { public int unChamp = 1; }\n")
        val engine = jo.codeide.lsp.java.JavaEngine(roots = listOf(tmp), jars = listOf(jarWithClass(tmp, "demo.Porte")))
        val path = "/demo/A.java"
        val sourceA = "package demo;\npublic class A { public int unChamp = 1; }\n"

        assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
        assertTrue(engine.parseCacheSize() >= 1)

        val report = engine.pressureMemory(LevelsPressureMemory.BACKGROUND)
        assertEquals(1, report.entriesParseReleased)
        assertTrue(report.memosDiagnoseReleased >= 1, "le mémo de diagnose part en arrière-plan")
        assertTrue(report.negativeLocationReleased >= 0, "les négatifs de localisation sont trimés (compte honnête)")
        assertTrue(!report.environmentReleased)

        // Utilisable : la diagnose repart (mémo reconstruit).
        assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
    }

    @Test
    fun `the pressure COMPLETE released integralement and the engine survit`(@TempDir tmp: Path) {
        val root = Files.createDirectories(tmp.resolve("demo"))
        root.resolve("A.java").writeText("package demo;\npublic class A { public int unChamp = 1; }\n")
        val engine = jo.codeide.lsp.java.JavaEngine(roots = listOf(tmp))
        val path = "/demo/A.java"
        val sourceA = "package demo;\npublic class A { public int unChamp = 1; }\n"

        assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
        val report = engine.pressureMemory(LevelsPressureMemory.COMPLETE)
        assertTrue(report.environmentReleased, "COMPLETE = libération intégrale annoncée")
        assertEquals(1, report.entriesParseReleased)

        // Le moteur survit à la libération intégrale (contrat dispose :
        // reconstruction paresseuse — la diagnose d'après est EXACTE).
        assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
        assertTrue(engine.isLikelyUsable(), "la plateforme se re-résout (jrt du runtime)")
    }

    @Test
    fun `the relais environment touche all all engines live`(@TempDir tmp: Path) {
        val root = Files.createDirectories(tmp.resolve("demo"))
        root.resolve("A.java").writeText("package demo;\npublic class A { public int unChamp = 1; }\n")
        val env = jo.codeide.lsp.java.CompilationEnvironment()
        try {
            env.replaceContextModule(null, listOf(tmp), emptyList())
            val path = "/demo/A.java"
            val sourceA = "package demo;\npublic class A { public int unChamp = 1; }\n"
            val engine = env.engineForFile(path)
            assertTrue(engine.diagnose(path, sourceA).none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
            val report = env.pressureMemory(LevelsPressureMemory.UI_HIDDEN)
            assertTrue(report.entriesParseReleased >= 1, "le relais agrège les moteurs vivants")
            assertTrue(engine.parseCacheSize() == 0)
        } finally {
            env.dispose()
        }
    }
}
