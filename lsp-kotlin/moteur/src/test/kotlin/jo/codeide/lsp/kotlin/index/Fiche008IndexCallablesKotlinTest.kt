package jo.codeide.lsp.kotlin.index

import java.io.File
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 008 — IndexAppelablesKotlinTest : tests de l'index des appelables
 * (K3) — le CONTRAT DISQUE est le cœur du test : un segment écrit puis
 * relu SANS le jar d'origine (supprimé) prouve la persistance ; un
 * segment CORROMPU se re-décoderait (jar absent → partiel honnête, jamais
 * d'exception).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/). Le stdlib
 * RÉEL du classpath de test sert d'entrée froide (COPIE sous empreinte de
 * test — le jar original n'est JAMAIS touché).
 */
class Fiche008IndexCallablesKotlinTest {

    /** La racine temporaire (segments et copies isolées). */
    @TempDir
    lateinit var directory: Path

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): File =
        File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une entrée pointant le stdlib du classpath, sous empreinte de test. */
    private fun entryStdlib(fingerprint: String): EntryClasspathKotlin =
        EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, fingerprint)

    /** Une COPIE isolée du stdlib sous [empreinte] (jamais l'original). */
    private fun copieStdlib(fingerprint: String): Pair<EntryClasspathKotlin, File> {
        val copie = directory.resolve("stdlib-$fingerprint.jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        return EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, fingerprint) to copie
    }

    @Test
    fun `segment-persiste---the-jar-removed-is-encore-servi-per-the-cache`() {
        val stockage = directory.resolve("index").toFile().apply { mkdirs() }
        val (entry, copie) = copieStdlib("test:stdlib-1")

        val index = IndexCallablesKotlin()
        index.definir(listOf(entry), stockage)
        assertFalse(index.extensionsOn("kotlin.String").isEmpty(), "le stdlib doit offrir des extensions de String")

        // Le jar DISPARAÎT : la redéfinition doit être servie par le
        // SEGMENT (l'index est un cache — le contrat de persistance).
        assertTrue(copie.delete(), "la copie de travail doit exister pour ce test")
        val indexRelu = IndexCallablesKotlin()
        indexRelu.definir(listOf(entry), stockage)
        assertFalse(indexRelu.extensionsOn("kotlin.String").isEmpty(), "segment attendu : les extensions doivent survivre au jar")
    }

    @Test
    fun `memory-sole---index-functional-without-directory`() {
        val index = IndexCallablesKotlin()
        index.definir(listOf(entryStdlib("test:mem")), null)
        assertFalse(index.extensionsOn("kotlin.String").isEmpty())
        assertTrue(index.namesTopPerPrefix("tri", 10).isNotEmpty())
        assertFalse(index.topPerName("trim").isEmpty())
    }

    @Test
    fun `entry-inexistante---partial-honest,-never-d'exception`() {
        val index = IndexCallablesKotlin()
        index.definir(
            listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, "/inexistant.jar", "test:absent")),
            directory.resolve("index2").toFile().apply { mkdirs() },
        )
        assertTrue(index.extensionsOn("kotlin.String").isEmpty())
        assertTrue(index.topPerName("trim").isEmpty())
    }

    /**
     * Rejeu §4 (étape B) : les TYPEALIAS publics du corpus réel
     * kotlinx-datetime vivent dans une carte DÉDIÉE — les appelables et
     * la complétion de noms n'en sont PAS pollués, les gardes les sondent
     * par nom et par FQCN complet.
     */
    @Test
    fun `typealias---carte-dediee,-callables-and-completion-non-pollues`() {
        val entryDatetime =
            EntryClasspathKotlin(
                KindEntryKotlin.JAR,
                File(
                    kotlinx.datetime.DateTimePeriod::class.java.protectionDomain
                        .codeSource
                        .location
                        .toURI(),
                ).path,
                "test:alias-1",
            )
        val index = IndexCallablesKotlin()
        index.definir(listOf(entryDatetime), null)
        val zone = index.aliasTopPerName("ZoneOffset")
        assertTrue(
            zone.isNotEmpty() && zone.all { it.kind == KindCallable.ALIAS },
            "l'alias ZoneOffset est indexé en genre ALIAS (corpus kotlinx-datetime)",
        )
        assertEquals("kotlinx.datetime", zone.first().pkg)
        // La carte des APPELABLES reste pure : complétion, survol et
        // signatures d'appel ne voient JAMAIS les alias.
        assertTrue(
            index.topPerName("ZoneOffset").none { it.kind == KindCallable.ALIAS },
            "topParNom ne rend pas les alias",
        )
        assertTrue(
            index.namesTopPerPrefix("Zone", 10).none { it == "ZoneOffset" },
            "la complétion de noms top ne propose pas les alias",
        )
        // Gardes : le FQCN complet d'un alias est CONNU...
        assertTrue(index.isTypeAliasKnown("kotlinx.datetime.ZoneOffset"))
        assertTrue(index.isTypeAliasKnown("kotlinx.datetime.Month"))
        assertTrue(index.isTypeAliasKnown("kotlinx.datetime.DayOfWeek"))
        // ... l'inconnu et le nom SANS paquet ne le sont pas (D3).
        assertFalse(index.isTypeAliasKnown("kotlinx.datetime.Inexistant"))
        assertFalse(index.isTypeAliasKnown("ZoneOffset"))
    }

    @Test
    fun `search-per-prefix---binary-bornee-and-limit-respectee`() {
        val index = IndexCallablesKotlin()
        index.definir(listOf(entryStdlib("test:prefixe")), null)
        val cinq = index.namesTopPerPrefix("tr", 5)
        assertTrue(cinq.size <= 5)
        assertTrue(cinq.all { it.startsWith("tr") })
        // Préfixe introuvable : liste vide (pas de scan complet).
        assertTrue(index.namesTopPerPrefix("zzzzzzzz", 5).isEmpty())
    }

    // ── ADR 0211/0214 (demandes D1/D4 de CodeIDE) ──────────────────────

    @Test
    fun `guard-d-fingerprints---definir-two-times-is-un-no-op-hot`() {
        val index = IndexCallablesKotlin()
        val saine = entryStdlib("test:garde-1")
        val other = entryStdlib("test:garde-2")
        val entries = listOf(saine, other)
        assertEquals(
            IndexCallablesKotlin.ResultDefin.RECONSTRUIT,
            index.definir(entries, null),
        )
        // Deuxième appel : le snapshot COUVRE — aucune relecture (l'issue
        // d'observation ne se déclenche JAMAIS).
        var issues = 0
        val result =
            index.definir(entries, null) { _, issue ->
                if (issue != null) issues++
                true
            }
        assertEquals(IndexCallablesKotlin.ResultDefin.DEJA_COUVERT, result)
        assertEquals(0, issues)
        assertTrue(index.covers(entries))
        assertFalse(index.covers(entries.reversed()), "un ordre différent n'est pas couvert")
        assertFalse(index.covers(listOf(saine)), "une entrée différente n'est pas couverte")
    }

    @Test
    fun `cache-memory---the-directory-efface-ne-re-relit-nothing`() {
        val stockage = directory.resolve("index-cache").toFile().apply { mkdirs() }
        val (entryA, copie) = copieStdlib("test:cache-a")
        val entryB = EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "test:cache-b")
        val index = IndexCallablesKotlin()
        // Les DEUX empreintes vivent en cache mémoire (chacune a été lue
        // une fois, à des ordres différents — la garde ne bloque que la
        // liste EXACTE).
        index.definir(listOf(entryA), stockage)
        index.definir(listOf(entryB, entryA), stockage)
        assertFalse(index.extensionsOn("kotlin.String").isEmpty())

        // Le disque DISPARAÎT tout entier (segments ET jar) : une
        // redéfinition à ordre DIFFÉRENT échappe à la garde mais est
        // servie par le CACHE MÉMOIRE — tout est REPRIS, aucune lecture.
        stockage.deleteRecursively()
        assertTrue(copie.delete(), "la copie de travail doit exister pour ce test")
        var reprises = 0
        val result =
            index.definir(listOf(entryA, entryB), stockage) { _, issue ->
                if (issue == IndexCallablesKotlin.IssueSegment.REPRIS) reprises++
                true
            }
        assertEquals(IndexCallablesKotlin.ResultDefin.RECONSTRUIT, result)
        assertEquals(2, reprises, "les deux entrées sont reprises du cache mémoire")
        assertFalse(index.extensionsOn("kotlin.String").isEmpty(), "les extensions survivent au disque effacé")
        assertTrue(index.covers(listOf(entryA, entryB)))
    }

    @Test
    fun `failure-never-en-cache---the-resume-retente-toujours-l-illisible`() {
        val stockage = directory.resolve("index-echec").toFile().apply { mkdirs() }
        val saine = entryStdlib("test:echec-saine")
        val absente = EntryClasspathKotlin(KindEntryKotlin.JAR, "/inexistant-reprise.jar", "test:echec-absente")
        val index = IndexCallablesKotlin()
        val issuesFirst = mutableListOf<IndexCallablesKotlin.IssueSegment>()
        index.definir(listOf(saine, absente), stockage) { _, issue ->
            if (issue != null) issuesFirst.add(issue)
            true
        }
        assertEquals(
            listOf(IndexCallablesKotlin.IssueSegment.TERMINE, IndexCallablesKotlin.IssueSegment.ECARTE),
            issuesFirst,
        )
        // La REPRISE ciblée : la saine est REPRIS du cache, l'absente est
        // RETENTÉE (un échec n'est jamais mis en cache).
        val issuesResume = mutableListOf<IndexCallablesKotlin.IssueSegment>()
        index.definir(listOf(saine, absente), stockage) { _, issue ->
            if (issue != null) issuesResume.add(issue)
            true
        }
        assertEquals(
            listOf(IndexCallablesKotlin.IssueSegment.REPRIS, IndexCallablesKotlin.IssueSegment.ECARTE),
            issuesResume,
        )
        // Le snapshot couvre les entrées SAINES seules (l'absente n'y
        // entre pas) — la couverture exige la liste EXACTE.
        assertFalse(index.covers(listOf(saine, absente)))
    }

    @Test
    fun `cancellation---the-snapshot-partial-is-the-verite`() {
        val stockage = directory.resolve("index-annul").toFile().apply { mkdirs() }
        val (first, copie) = copieStdlib("test:annul-1")
        val second = EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "test:annul-2")
        val index = IndexCallablesKotlin()
        val result =
            index.definir(listOf(first, second), stockage) { _, _ -> false } // annule après la 1re
        assertEquals(IndexCallablesKotlin.ResultDefin.PARTIAL_CANCELLED, result)
        // L'ACQUIS de la première entrée est publié — la seconde pend.
        assertFalse(index.extensionsOn("kotlin.String").isEmpty())
        assertFalse(index.covers(listOf(first, second)))
        assertTrue(index.covers(listOf(first)), "la première entrée seule est couverte")
    }
}
