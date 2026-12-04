package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ArrangementListKotlin
import jo.codeide.lsp.kotlin.api.ChainRankingKotlin
import jo.codeide.lsp.kotlin.api.CounterUsageKotlin
import jo.codeide.lsp.kotlin.api.ContextRankingKotlin
import jo.codeide.lsp.kotlin.api.MappingGraduatedKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.ScorerAlphabetiqueKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Les contrats de la CHAÎNE DE CLASSEMENT (étage 3 vague 3c — ADR 0113,
 * miroir de l'ADR 0012 Java) : grades de correspondance, priorités de
 * nature par contexte, liftShorter, départage alphabétique déterministe,
 * GEL des têtes (contrat « zéro saut de liste »), trim honnête (plafond +
 * total réel), compteur d'usage local (cycle de vie), injection de la
 * chaîne naïve (le comparatif du banc de qualité).
 *
 * Ces tests ne sont PAS une fiche du cahier : ils verrouillent le
 * MÉCANISME livré en 3c (les fiches 043/045 verrouillent la parité).
 */
@Suppress("LargeClass")
class RankingCompletionTest {

    /** La racine temporaire du compteur d'usage. */
    @TempDir
    lateinit var root: Path

    private fun proposal(label: String, nature: NatureProposalKotlin = NatureProposalKotlin.FUNCTION) =
        ProposalKotlin(label = label, nature = nature)

    // ── Correspondance graduée ─────────────────────────────────────────

    @Test
    fun `grade---exact,-prefix,-insensitive,-hump,-substring,-outside`() {
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.EXACT,
            MappingGraduatedKotlin.grade("compte", "compte"),
            "la frappe complète est EXACT",
        )
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.PREFIX,
            MappingGraduatedKotlin.grade("compter", "compte"),
            "le début sensible à la casse est PREFIXE",
        )
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.PREFIX_INSENSITIVE,
            MappingGraduatedKotlin.grade("Compte", "compte"),
            "le début sans la casse est PREFIXE_INSENSIBLE",
        )
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.HUMP,
            MappingGraduatedKotlin.grade("TextView", "TV"),
            "les bossages épousés sont HUMP",
        )
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.SUBSTRING,
            MappingGraduatedKotlin.grade("requestLayout", "questL"),
            "l'intérieur est SUBSTRING",
        )
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.OUTSIDE,
            MappingGraduatedKotlin.grade("append", "requ"),
            "aucune correspondance est HORS",
        )
        assertEquals(
            jo.codeide.lsp.kotlin.api.GradeMappingKotlin.PREFIX,
            MappingGraduatedKotlin.grade("nimporte", ""),
            "le préfixe vide est neutre (PREFIXE)",
        )
    }

    // ── La chaîne standard ─────────────────────────────────────────────

    @Test
    fun `chain-standard---mapping-dominante-then-nature-then-length`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = listOf(
            proposal("companion", NatureProposalKotlin.WORD_KEY),
            proposal("compteRendu", NatureProposalKotlin.VARIABLE),
            proposal("compte", NatureProposalKotlin.VARIABLE),
            proposal("compterTotal", NatureProposalKotlin.FUNCTION),
        )
        val arrangementList = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = "compte"),
        )
        assertEquals(
            listOf("compte", "compteRendu", "compterTotal", "companion"),
            arrangementList.proposals.map { it.label },
            "EXACT d'abord, puis nature (variable avant mot-clé), puis longueur (liftShorter)",
        )
    }

    @Test
    fun `chain-standard---nature-dependante-of-context-member`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = listOf(
            proposal("append", NatureProposalKotlin.FUNCTION),
            proposal("text", NatureProposalKotlin.PROPERTY),
        )
        val list = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.MEMBER, prefix = ""),
        )
        assertEquals(
            listOf("text", "append"),
            list.proposals.map { it.label },
            "en contexte membre, la propriété précède la fonction",
        )
    }

    @Test
    fun `chain-standard---nature-dependante-of-context-import`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = listOf(
            proposal("TextView", NatureProposalKotlin.CLASSE),
            proposal("widget", NatureProposalKotlin.PKG),
        )
        val list = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.IMPORT, prefix = ""),
        )
        assertEquals(
            listOf("widget", "TextView"),
            list.proposals.map { it.label },
            "en contexte d'import, le paquet domine le type (miroir fiche 008 Java)",
        )
    }

    @Test
    fun `chain-standard---tiebreak-alphabetique-deterministic`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = listOf(
            proposal("abc", NatureProposalKotlin.WORD_KEY),
            proposal("xyz", NatureProposalKotlin.WORD_KEY),
            proposal("mno", NatureProposalKotlin.WORD_KEY),
        )
        val list = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = ""),
        )
        assertEquals(
            listOf("abc", "mno", "xyz"),
            list.proposals.map { it.label },
            "les égaux se départagent alphabétiquement (ordre total déterministe)",
        )
    }

    // ── Le gel (contrat « zéro saut de liste ») ────────────────────────

    @Test
    fun `frozen---a-head-frozen-ne-descend-never-quand-the-prefix-saffine`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = listOf(
            proposal("compte"),
            proposal("compteRendu"),
            proposal("compter"),
            proposal("compteTotal"),
            proposal("compteAnnexe"),
            proposal("compterTotal"),
            proposal("compteActif"),
            proposal("compteBase"),
            proposal("compteCle"),
            proposal("compteDelta"),
        )
        // Frappe 1 : "compte" — la tête se gèle.
        val first = arrangement.arranger(
            keyContext = "session|NOM|42",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = "compte"),
        )
        // Frappe 2 : "compter" — le préfixe s'affine, les items disparaissent
        // (filtre simulé : le client retire les non-correspondants).
        val second = arrangement.arranger(
            keyContext = "session|NOM|42",
            candidates = candidates.filter { it.label.startsWith("compter") },
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = "compter"),
        )
        val headFirst = first.proposals.take(ArrangementListKotlin.FROZEN_MAX).map { it.label }
        val headSecond = second.proposals.map { it.label }
        for ((rank, label) in headFirst.withIndex()) {
            if (label !in headSecond) continue // ne survit pas au filtre : légal
            val newRank = headSecond.indexOf(label)
            assertTrue(
                newRank <= rank,
                "« $label » rang $rank → $newRank : une tête gelée ne peut que MONTER (disparition des items au-dessus), jamais descendre",
            )
        }
    }

    @Test
    fun `frozen---un-new-venu-ne-deplace-pas-a-head-frozen`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        // Frappe 1 : une seule candidate.
        val first = arrangement.arranger(
            keyContext = "cle",
            candidates = listOf(proposal("compte")),
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = "c"),
        )
        assertEquals(listOf("compte"), first.proposals.map { it.label })
        // Frappe 2 : trois candidates dont deux nouvelles qui BATTRAIENT
        // "compte" à l'ordre de la chaîne (courtes, alphabétiquement
        // avant) — le gel maintient "compte" à SON rang (premier).
        val second = arrangement.arranger(
            keyContext = "cle",
            candidates = listOf(proposal("compte"), proposal("cb"), proposal("ca")),
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = "c"),
        )
        assertEquals(
            "compte",
            second.proposals.first().label,
            "le gel fige la tête déjà affichée : le nouveau venu ne la déplace pas (ordre brut : ${second.proposals.map { it.label }})",
        )
    }

    @Test
    fun `frozen---keys-distinctes,-gels-independants`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        arrangement.arranger(
            keyContext = "doc-a|NOM|10",
            candidates = listOf(proposal("alpha")),
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = "a"),
        )
        val other = arrangement.arranger(
            keyContext = "doc-b|NOM|10",
            candidates = listOf(proposal("alpha"), proposal("beta")),
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = ""),
        )
        assertEquals(
            listOf("beta", "alpha"),
            other.proposals.map { it.label },
            "sans gel sous cette clé, l'ordre de la chaîne s'applique (liftShorter : beta 4 lettres < alpha 5)",
        )
    }

    // ── Le trim honnête ────────────────────────────────────────────────

    @Test
    fun `trim---cap-and-total-real-honnêtes`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = (1..200).map { proposal("item%03d".format(it)) }
        val list = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = ""),
            limit = ArrangementListKotlin.LIMIT_DISPLAY,
        )
        assertEquals(ArrangementListKotlin.LIMIT_DISPLAY, list.proposals.size, "la liste est plafonnée")
        assertEquals(200, list.totalAvailable, "le total réel voyage (le plafond ne ment pas)")
        assertTrue(list.tronquee, "la troncature est signalée")
    }

    @Test
    fun `trim-member---the-chain-of-receiver-is-served-whole`() {
        val arrangement = ArrangementListKotlin(ChainRankingKotlin())
        val candidates = (1..300).map { proposal("membre%03d".format(it)) }
        val list = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.MEMBER, prefix = ""),
            limit = ArrangementListKotlin.LIMIT_MEMBER,
        )
        assertEquals(300, list.proposals.size, "un espace membre borné (≤ 512) se sert ENTIER (frontière RPC)")
        assertEquals(300, list.totalAvailable)
        assertTrue(!list.tronquee)
    }

    // ── Le compteur d'usage (opt-in) ───────────────────────────────────

    @Test
    fun `counter-usage---increment,-compte-,-purge-(cycle-of-vie)`() {
        val file = root.resolve("etat/usage.properties")
        val counter = CounterUsageKotlin(file)
        assertEquals(0, counter.compter("compte"), "inconnu : compte nul")
        counter.increment("compte")
        counter.increment("compte")
        counter.increment("text")
        assertEquals(2, counter.compter("compte"))
        assertEquals(1, counter.compter("text"))
        // Le fichier d'état est écrit (persistance locale).
        assertTrue(Files.isRegularFile(file), "l'état persiste localement")
        // Une NOUVELLE instance relit le même fichier.
        val relue = CounterUsageKotlin(file)
        assertEquals(2, relue.compter("compte"), "l'état se recharge")
        // Purge : comptes vidés, fichier supprimé.
        counter.purger()
        assertEquals(0, counter.compter("compte"))
        assertTrue(!Files.exists(file), "la purge supprime le fichier d'état")
    }

    // ── La chaîne naïve (le comparatif du banc) ────────────────────────

    @Test
    fun `chain-naive---alphabetique-sole-(the-statu-quo-without-design)`() {
        val naive = ChainRankingKotlin(listOf(ScorerAlphabetiqueKotlin()))
        val arrangement = ArrangementListKotlin(naive)
        val candidates = listOf(
            proposal("zeta", NatureProposalKotlin.VARIABLE),
            proposal("alpha", NatureProposalKotlin.WORD_KEY),
            proposal("milieu", NatureProposalKotlin.FUNCTION),
        )
        val list = arrangement.arranger(
            keyContext = "cle",
            candidates = candidates,
            context = ContextRankingKotlin(KindContextKotlin.NAME, prefix = ""),
        )
        assertEquals(
            listOf("alpha", "milieu", "zeta"),
            list.proposals.map { it.label },
            "la chaîne naïve trie alphabétiquement SEULE (la baseline du banc)",
        )
    }
}
