// CodeIDE — SPI du moteur Kotlin LSP : chaîne de CLASSEMENT (module
// :kotlin, étage 3 vague 3c — ADR 0113 option 1 : la chaîne de l'ADR 0012
// Java est « la spécification du pipeline de complétion Kotlin neuf » —
// weighers comparés dimension par dimension PARESSEUSEMENT, arrangement
// avec GEL des têtes et TRIM honnête). Code NEUF jjoblab (clean-room —
// la transposition des designs IntelliJ étudiés par l'ADR 0012, jamais
// leur code).
package jo.codeide.lsp.kotlin.api

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Le GRADE de correspondance d'une proposition au préfixe frappé (étage 3
 * — ADR 0113, miroir des grades de l'ADR 0012 Java) : la dimension
 * DOMINANTE du classement.
 *
 * L'ordre va du meilleur au pire ; [HORS] ferme la marche — le régime
 * membre ne filtre PAS par préfixe (le re-filtrage local par frappe est la
 * frontière RPC de l'hôte, ADR 0118) : les propositions hors préfixe se
 * classent en fin de liste, jamais écartées.
 */
public enum class GradeMappingKotlin {

    /** Le libellé EST le préfixe frappé (frappe complète). */
    EXACT,

    /** Le libellé COMMENCE par le préfixe (sensible à la casse). */
    PREFIX,

    /** Le libellé commence par le préfixe SANS la casse. */
    PREFIX_INSENSITIVE,

    /** Les caractères du préfixe épousent les BOSSAGES du libellé (`TV` → `TextView`). */
    HUMP,

    /** Le préfixe vit À L'INTÉRIEUR du libellé. */
    SUBSTRING,

    /** AUCUNE correspondance (le régime membre propose tout — le client filtre). */
    OUTSIDE,
}

/**
 * La correspondance GRADUÉE (étage 3 — ADR 0113) : le grade d'un libellé
 * face à un préfixe, et le BONUS de classement qui en dérive.
 */
public object MappingGraduatedKotlin {

    /**
     * Le grade d'un libellé face au préfixe frappé.
     *
     * @param libelle le libellé de la proposition ;
     * @param prefixe le préfixe frappé (vide = neutre : PREFIXE) ;
     * @return le grade (du meilleur au pire).
     */
    public fun grade(label: String, prefix: String): GradeMappingKotlin {
        if (prefix.isEmpty()) return GradeMappingKotlin.PREFIX
        if (label == prefix) return GradeMappingKotlin.EXACT
        if (label.startsWith(prefix)) return GradeMappingKotlin.PREFIX
        if (label.startsWith(prefix, ignoreCase = true)) {
            return GradeMappingKotlin.PREFIX_INSENSITIVE
        }
        if (isHump(label, prefix)) return GradeMappingKotlin.HUMP
        if (label.contains(prefix, ignoreCase = true)) {
            return GradeMappingKotlin.SUBSTRING
        }
        return GradeMappingKotlin.OUTSIDE
    }

    /**
     * Le BONUS de classement d'un grade (plus petit = plus prioritaire —
     * la convention du domaine, ADR 0113/0012 risque R1 : « lower = higher
     * priority », le piège documenté du transport).
     */
    public fun bonus(grade: GradeMappingKotlin): Int = when (grade) {
        GradeMappingKotlin.EXACT -> 0
        GradeMappingKotlin.PREFIX -> 1
        GradeMappingKotlin.PREFIX_INSENSITIVE -> 2
        GradeMappingKotlin.HUMP -> 3
        GradeMappingKotlin.SUBSTRING -> 4
        GradeMappingKotlin.OUTSIDE -> 5
    }

    /**
     * Les caractères du préfixe épousent-ils les BOSSAGES du libellé
     * (`TV` → `TextView`, `vA` → `viewModel`) : chaque caractère du préfixe
     * se pose sur une OUVERTURE de bossage (début, majuscule, après tiret
     * bas), dans l'ordre.
     */
    private fun isHump(label: String, prefix: String): Boolean {
        if (prefix.isEmpty() || prefix.length > label.length) return false
        var index = 0
        for (caractere in prefix) {
            var pose = false
            while (index < label.length) {
                val opening = index == 0 ||
                    label[index].isUpperCase() ||
                    label[index - 1] == '_'
                if (opening && label[index].equals(caractere, ignoreCase = true)) {
                    pose = true
                    index++
                    break
                }
                index++
            }
            if (!pose) return false
        }
        return true
    }
}

/**
 * Le contexte de CLASSEMENT (étage 3 — ADR 0113) : les données dont les
 * peseurs ont besoin — le genre du contexte au caret et le préfixe
 * frappé.
 *
 * V-D (ADR 0126) y ajoute les données du classement SMART, toutes
 * OPTIONNELLES (vides = la chaîne standard, inchangée) :
 *
 * @property genre le genre du contexte (les priorités de nature en
 * dépendent) ;
 * @property prefixe le préfixe frappé (éventuellement vide) ;
 * @property typesAttendus les noms ÉCRITS (simples ou FQCN) des types
 * attendus DÉMONTRABLES au caret (KC-01 : argument d'appel typé, `return`
 * de fonction typée, initialisateur typé, branche d'`if`/`when`
 * expression) — vide sans preuve (le tri ne s'applique alors JAMAIS,
 * T6 : jamais de tri mensonger) ;
 * @property libellesDeclasses les libellés DÉCLASSÉS en fin de liste
 * (KC-04 W1 : les constantes DÉJÀ CITÉES d'un `when` ; KC-05 O1 : les
 * membres OUVERTS derrière les ABSTRAITS) — ils restent proposés,
 * jamais cachés.
 */
public class ContextRankingKotlin(
    public val kind: KindContextKotlin,
    public val prefix: String,
    public val typesAttendus: Set<String> = emptySet(),
    public val labelsDeclasses: Set<String> = emptySet(),
)

/**
 * Un PESEUR de la chaîne de classement (étage 3 — ADR 0113 : le miroir
 * Kotlin des weighers IntelliJ étudiés par l'ADR 0012) : produit le poids
 * d'une proposition sur UNE dimension.
 *
 * La convention du domaine (ADR 0012, risque R1 — « lower = higher
 * priority ») : **plus petit poids = plus prioritaire**.
 */
public interface ScorerKotlin {

    /** Le nom du peseur (diagnostique, banc de qualité). */
    public val name: String

    /**
     * Le poids d'une proposition sur la dimension de ce peseur.
     *
     * @param proposition la proposition évaluée ;
     * @param contexte le contexte de classement (genre + préfixe) ;
     * @return le poids (plus petit = plus prioritaire).
     */
    public fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*>
}

/**
 * La chaîne de classement (étage 3 — ADR 0113, miroir de l'ADR 0012) :
 * une liste ORDONNÉE de [PeseurKotlin] comparés dimension par dimension,
 * PARESSEUSEMENT — la dimension k d'une proposition ne se calcule QUE si
 * les dimensions 0..k-1 des deux propositions comparées sont égales ;
 * chaque dimension calculée est MÉMORISÉE (une seule évaluation par
 * proposition, par dimension et par arrangement).
 *
 * La chaîne standard de l'étage 3, dans l'ordre :
 *  1. [PeseurCorrespondanceKotlin] — la dominance du préfixe ;
 *  2. [PeseurNatureKotlin] — la priorité par nature, dépendante du
 *     contexte ;
 *  3. [PeseurLongueurKotlin] — liftShorter : les libellés courts
 *     remontent parmi les égaux ;
 *  4. [PeseurAlphabetiqueKotlin] — départage déterministe (jamais de
 *     classement instable) ;
 *  5. [PeseurStatistiquesKotlin] — compteur d'usage local, OPT-IN
 *     (désactivé par défaut : vie privée — local uniquement, documenté).
 *
 * @property peseurs les peseurs, dans l'ordre des dimensions.
 */
public class ChainRankingKotlin(
    public val scorers: List<ScorerKotlin>,
) {

    /**
     * La chaîne STANDARD de l'étage 3.
     *
     * V-D (ADR 0126) : le peseur SMART de type attendu s'insère EN SECOND —
     * la correspondance du préfixe reste dominante, le type attendu décide
     * À ÉGALITÉ de correspondance (la frappe reste le premier signal).
     * Sans types attendus ni déclassés dans le contexte, le peseur se TAIT
     * (poids constant) : la chaîne est alors l'ancienne à l'identique.
     *
     * @param statistiques le compteur d'usage local (`null` = statistiques
     *   désactivées — le défaut, opt-in côté hôte).
     */
    public constructor(statistics: CounterUsageKotlin? = null) : this(
        listOfNotNull(
            ScorerMappingKotlin(),
            ScorerTypeAttenduKotlin(),
            ScorerNatureKotlin(),
            ScorerLengthKotlin(),
            ScorerAlphabetiqueKotlin(),
            statistics?.let { ScorerStatisticsKotlin(it) },
        ),
    )

    /**
     * Prépare les poids PARESSEUX d'une liste de candidates.
     *
     * @param candidates les propositions à classer ;
     * @return les enveloppes de poids (une par proposition).
     */
    internal fun prepare(candidates: List<ProposalKotlin>): List<WeightScoredKotlin> =
        candidates.map { WeightScoredKotlin(it, this) }

    /**
     * Le comparateur de la chaîne : dimension par dimension,
     * paresseusement (chaque dimension ne se calcule qu'à égalité des
     * précédentes).
     *
     * @param contexte le contexte de classement ;
     * @return le comparateur (ordre total déterministe).
     */
    public fun comparator(context: ContextRankingKotlin): Comparator<WeightScoredKotlin> =
        Comparator { a, b ->
            for (dimension in scorers.indices) {
                val result = comparerDimensions(a, b, dimension, context)
                if (result != 0) return@Comparator result
            }
            0
        }

    /** La comparaison générique de deux poids de même dimension. */
    @Suppress("UNCHECKED_CAST")
    private fun comparerDimensions(
        a: WeightScoredKotlin,
        b: WeightScoredKotlin,
        dimension: Int,
        context: ContextRankingKotlin,
    ): Int {
        val weightA = a.dimension(dimension, context) as Comparable<Any>
        val weightB = b.dimension(dimension, context) as Comparable<Any>
        return weightA.compareTo(weightB)
    }
}

/**
 * L'enveloppe de poids d'une proposition (le miroir Kotlin du
 * `WeighingComparable` étudié par l'ADR 0012) : chaque dimension se
 * calcule UNE fois, à la demande, et se mémorise.
 */
public class WeightScoredKotlin internal constructor(
    private val proposal: ProposalKotlin,
    private val chain: ChainRankingKotlin,
) {

    /** Les mémoires de dimensions (`null` = non calculée). */
    private val memories = arrayOfNulls<Comparable<*>?>(chain.scorers.size)

    /** La proposition porteuse (diagnostique, arrangement). */
    public val gate: ProposalKotlin
        get() = proposal

    /**
     * Le poids de la dimension k — calculé au premier appel seulement.
     *
     * @param dimension l'indice de la dimension ;
     * @param contexte le contexte de classement ;
     * @return le poids mémorisé ou fraîchement calculé.
     */
    internal fun dimension(dimension: Int, context: ContextRankingKotlin): Comparable<*> {
        memories[dimension]?.let { return it }
        val weight = chain.scorers[dimension].weight(proposal, context)
        memories[dimension] = weight
        return weight
    }
}

/** Le peseur de CORRESPONDANCE (dimension dominante) : le bonus du grade du libellé face au préfixe. */
public class ScorerMappingKotlin : ScorerKotlin {
    override val name: String = "correspondance"

    override fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*> =
        MappingGraduatedKotlin.bonus(
            MappingGraduatedKotlin.grade(proposal.label, context.prefix),
        )
}

/**
 * Le peseur SMART de type attendu (V-D — KC-01, ADR 0126) : les
 * propositions dont le TYPE DE PRESENTATION correspond à un type attendu
 * DÉMONTRABLE remontent d'une dimension ENTIÈRE — les autres restent
 * visibles mais descendent (le tri ne CACHE jamais, T6).
 *
 * La correspondance se lit sur le DÉTAIL de présentation quand il porte
 * un type écrit (le type d'une propriété `Ecran`, le retour d'une
 * fonction `creer(): Ecran`, le FQCN d'un type du classpath
 * `android.widget.TextView`) ou sur le FQCN d'import : le nom SIMPLE
 * (dernier segment du FQCN) suffit — deux écritures du MÊME type
 * (`Ecran` et `com.ex.Ecran`) doivent correspondre.
 *
 * Le peseur se TAIT (poids 1 pour tous) sans types attendus : la liste
 * reste dans l'ordre de la chaîne standard — jamais de tri mensonger
 * (KC-01 T6 : la position sans preuve ne réordonne RIEN).
 *
 * Les LIBELLÉS DÉCLASSÉS (KC-04 W1 : constantes déjà citées d'un `when`
 * ; KC-05 O1 : membres ouverts derrière les abstraits) descendent d'une
 * dimension : ils précèdent néanmoins les hors-attente de même détail
 * (déclassement = +1, hors-attente = +2).
 */
public class ScorerTypeAttenduKotlin : ScorerKotlin {
    override val name: String = "typeAttendu"

    override fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*> {
        if (context.typesAttendus.isEmpty() && context.labelsDeclasses.isEmpty()) return 1
        if (proposal.label in context.labelsDeclasses) return 2
        if (context.typesAttendus.isEmpty()) return 1
        return if (matches(proposal, context.typesAttendus)) 0 else 1
    }

    /**
     * La proposition correspond-elle à l'un des types attendus : le
     * DÉTAIL de présentation (type écrit, retour de signature, FQCN) ou
     * le FQCN d'import porte le nom SIMPLE attendu.
     *
     * @param proposition la proposition évaluée ;
     * @param typesAttendus les noms écrits (simples ou FQCN) attendus ;
     * @return `true` si un nom attendu vit dans le détail de la proposition.
     */
    private fun matches(proposal: ProposalKotlin, typesAttendus: Set<String>): Boolean {
        val attendus = typesAttendus.map { it.substringAfterLast('.') }
        val candidates = sequenceOf(proposal.detail, proposal.fqcnImport)
            .filterNotNull()
            .flatMap { detail -> sequenceOf(detail.substringBefore('('), detail) }
            .flatMap { ecrit ->
                // Le type écrit (`Ecran`), le retour de signature
                // (`creer(): Ecran` → `Ecran`), le FQCN (`com.ex.Ecran`).
                sequenceOf(ecrit.substringAfterLast(')').trim(), ecrit.substringAfterLast('.'))
            }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return attendus.any { it in candidates }
    }
}

/**
 * Le peseur de NATURE : la priorité par nature, DÉPENDANTE du contexte
 * (en contexte d'import les paquets dominent les types ; en membre les
 * propriétés dominent les fonctions ; en nom les locales dominent tout).
 */
public class ScorerNatureKotlin : ScorerKotlin {
    override val name: String = "nature"

    override fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*> =
        priority(proposal.nature, context.kind)

    /** La priorité d'une nature dans un genre de contexte (plus petite = d'abord). */
    private fun priority(nature: NatureProposalKotlin, kind: KindContextKotlin): Int = when (kind) {
        KindContextKotlin.IMPORT ->
            when (nature) {
                NatureProposalKotlin.PKG -> 0
                NatureProposalKotlin.CLASSE,
                NatureProposalKotlin.INTERFACE,
                NatureProposalKotlin.ANNOTATION,
                NatureProposalKotlin.ENUM,
                -> 1
                else -> 2
            }

        KindContextKotlin.MEMBER ->
            when (nature) {
                NatureProposalKotlin.PROPERTY -> 0
                NatureProposalKotlin.FUNCTION -> 1
                else -> 2
            }

        KindContextKotlin.ARGUMENTS_NOMMES ->
            when (nature) {
                NatureProposalKotlin.PARAMETER -> 0
                else -> 1
            }

        KindContextKotlin.CONSTANTES_ENUM ->
            when (nature) {
                NatureProposalKotlin.ENUM -> 0
                else -> 1
            }

        KindContextKotlin.ATTRIBUTES_ANNOTATION ->
            when (nature) {
                NatureProposalKotlin.PROPERTY -> 0
                else -> 1
            }

        KindContextKotlin.OVERRIDE ->
            when (nature) {
                // KC-05 O1 : les abstraits devant les ouverts — le
                // déclassement des OUVERTS relève du pipeline (libellés
                // déclassés), la nature FONCTION reste le genre des deux.
                NatureProposalKotlin.FUNCTION -> 0
                NatureProposalKotlin.PROPERTY -> 1
                else -> 2
            }

        else -> // NOM, INCONNU
            when (nature) {
                NatureProposalKotlin.VARIABLE -> 0
                NatureProposalKotlin.PARAMETER -> 1
                NatureProposalKotlin.PROPERTY -> 2
                NatureProposalKotlin.FUNCTION, NatureProposalKotlin.ENUM -> 3
                NatureProposalKotlin.CLASSE, NatureProposalKotlin.INTERFACE, NatureProposalKotlin.ANNOTATION -> 4
                NatureProposalKotlin.PKG -> 5
                NatureProposalKotlin.WORD_KEY -> 6
            }
    }
}

/** Le peseur de LONGUEUR (liftShorter) : les libellés COURTS remontent parmi les égaux. */
public class ScorerLengthKotlin : ScorerKotlin {
    override val name: String = "longueur"

    override fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*> =
        proposal.label.length
}

/** Le peseur ALPHABÉTIQUE : départage déterministe (jamais de classement instable). */
public class ScorerAlphabetiqueKotlin : ScorerKotlin {
    override val name: String = "alphabetique"

    override fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*> =
        proposal.label
}

/**
 * Le compteur d'usage LOCAL (ADR 0113 : le `StatisticsWeigher` réécrit sur
 * un simple compteur d'usage local persistant — miroir de l'ADR 0012) : un
 * fichier de propriétés `nom=fréquence`, local au poste, OPT-IN.
 * Désactivé par défaut ; purgé à la désactivation.
 *
 * @param fichier le fichier d'état (créé paresseusement à la première écriture).
 */
public class CounterUsageKotlin(
    private val file: Path,
) {

    /** Les comptes en mémoire (chargés une fois, écrits à chaque incrément). */
    private val comptes = ConcurrentHashMap<String, Int>()

    /** Vrai ssi le fichier d'état existe (chargé alors paresseusement). */
    private val charge = AtomicBoolean(false)

    /**
     * Incrémente le compte d'usage d'un libellé.
     *
     * @param libelle le libellé choisi par l'utilisateur.
     */
    public fun increment(label: String) {
        load()
        comptes.merge(label, 1, Int::plus)
        write()
    }

    /**
     * Le compte d'usage d'un libellé.
     *
     * @param libelle le libellé interrogé ;
     * @return le compte (0 si inconnu).
     */
    public fun compter(label: String): Int {
        load()
        return comptes[label] ?: 0
    }

    /** Purge complète : comptes vidés, fichier supprimé (cycle de vie). */
    public fun purger() {
        comptes.clear()
        try {
            Files.deleteIfExists(file)
        } catch (_: Exception) {
            // purge au mieux
        }
    }

    /** Charge le fichier d'état une fois (paresseux). */
    private fun load() {
        if (!charge.compareAndSet(false, true)) return
        if (!Files.isRegularFile(file)) return
        try {
            for (line in Files.readAllLines(file)) {
                val egale = line.indexOf('=')
                if (egale <= 0) continue
                val key = line.substring(0, egale)
                val value = line.substring(egale + 1).toIntOrNull() ?: continue
                if (key.isNotEmpty()) comptes[key] = value
            }
        } catch (_: Exception) {
            // état illisible : repart à vide (honnête)
        }
    }

    /** Écrit le fichier d'état (à chaque incrément — fichier petit). */
    private fun write() {
        try {
            Files.createDirectories(file.parent)
            Files.writeString(file, comptes.entries.joinToString("\n") { "${it.key}=${it.value}" })
        } catch (_: Exception) {
            // écriture impossible : l'état reste en mémoire
        }
    }
}

/** Le peseur de STATISTIQUES d'usage (opt-in) : plus utilisé = plus prioritaire. */
public class ScorerStatisticsKotlin(
    private val counter: CounterUsageKotlin,
) : ScorerKotlin {
    override val name: String = "statistiques"

    override fun weight(proposal: ProposalKotlin, context: ContextRankingKotlin): Comparable<*> =
        -counter.compter(proposal.label)
}

/**
 * La liste ARRANGÉE (étage 3 — ADR 0113) : la liste ordonnée, plafonnée à
 * l'affichage, AVEC le total réel de l'espace de candidats (le plafond ne
 * ment jamais).
 *
 * @property propositions les propositions ordonnées (≤ plafond) ;
 * @property totalDisponible le nombre RÉEL de candidates avant plafond.
 */
public class ListArrangeeKotlin(
    public val proposals: List<ProposalKotlin>,
    public val totalAvailable: Int,
) {

    /** Vrai ssi la liste a été raccourcie par le plafond d'affichage. */
    public val tronquee: Boolean
        get() = totalAvailable > proposals.size
}

/**
 * L'arrangement de liste de complétion (étage 3 — ADR 0113 : le miroir
 * Kotlin de l'arrangement IntelliJ étudié par l'ADR 0012) : CLASSEMENT
 * par la chaîne, GEL des têtes affichées, TRIM honnête.
 *
 * Le GEL (`freezeTopItems`) : après chaque arrangement sous une même clé
 * de contexte (même document, même genre, même ancre d'expression — le
 * récepteur ou la déclaration porteuse), les [GEL_MAX] premiers libellés
 * sont mémorisés ; à l'arrangement SUIVANT sous la même clé, chaque
 * survivant du gel OCCUPE EXACTEMENT son rang précédent — un nouveau venu
 * ne déplace JAMAIS un item déjà affiché en tête (contrat « zéro saut de
 * liste » du banc de qualité).
 *
 * Le TRIM : la liste rendue est plafonnée ; le total réel voyage avec la
 * réponse — le client SAIT que la liste est tronquée.
 *
 * L'instance est À SESSION (états étanches) : deux sessions ne partagent
 * jamais leurs gels.
 *
 * @param chaine la chaîne de classement (peseurs ordonnés).
 */
public class ArrangementListKotlin(
    private val chain: ChainRankingKotlin,
) {

    /** Les items gelés par clé de contexte (libellé → rang). */
    private val gels = HashMap<String, List<String>>()

    /**
     * Arrange les candidates : classement par la chaîne, gel des têtes,
     * plafond honnête.
     *
     * @param cleContexte la clé de stabilité (document + genre + ancre) —
     *   deux arrangements successifs de frappes successives partagent la
     *   clé ;
     * @param candidates les propositions collectées, non ordonnées ;
     * @param contexte le contexte de classement ;
     * @param limite le plafond d'affichage de CE régime ;
     * @return la liste arrangée (propositions ≤ limite + total réel).
     */
    public fun arranger(
        keyContext: String,
        candidates: List<ProposalKotlin>,
        context: ContextRankingKotlin,
        limit: Int = LIMIT_DISPLAY,
    ): ListArrangeeKotlin {
        val total = candidates.size
        val weight = chain.prepare(candidates)
        val ordered = weight.sortedWith(chain.comparator(context)).map { it.gate }
        val frozen = applyFrozen(keyContext, ordered)
        memoriserFrozen(keyContext, frozen)
        return ListArrangeeKotlin(frozen.take(limit.coerceAtLeast(0)), total)
    }

    /**
     * Applique le gel aux propositions ordonnées : les survivants de la
     * tête gelée précédente reprennent LEUR rang exact, les autres
     * comblent les trous dans l'ordre de la chaîne. Les places non
     * comblables (liste rétrécie) restent vides — jamais d'exception.
     */
    private fun applyFrozen(keyContext: String, ordered: List<ProposalKotlin>): List<ProposalKotlin> {
        val frozen = gels[keyContext] ?: return ordered
        if (frozen.isEmpty()) return ordered
        val ranks = HashMap<String, Int>()
        frozen.forEachIndexed { rank, label -> ranks[label] = rank }
        val places = arrayOfNulls<ProposalKotlin>(ordered.size.coerceAtLeast(frozen.size))
        val epargnees = mutableListOf<ProposalKotlin>()
        for (proposal in ordered) {
            val rank = ranks[proposal.label]
            if (rank != null && rank < places.size && places[rank] == null) {
                places[rank] = proposal
            } else {
                epargnees.add(proposal)
            }
        }
        var cursor = 0
        val result = mutableListOf<ProposalKotlin>()
        for (place in places) {
            if (place != null) {
                result.add(place)
                continue
            }
            val epargnee = epargnees.getOrNull(cursor)
            if (epargnee != null) {
                result.add(epargnee)
                cursor++
            }
        }
        while (cursor < epargnees.size) result.add(epargnees[cursor++])
        return result.filterNotNull()
    }

    /** Mémorise la nouvelle tête gelée (les [GEL_MAX] premiers libellés). */
    private fun memoriserFrozen(keyContext: String, ordered: List<ProposalKotlin>) {
        gels[keyContext] = ordered.take(FROZEN_MAX).map { it.label }
    }

    /** Oublie tout gel (test, nouvelle session). */
    public fun reset() {
        gels.clear()
    }

    public companion object {

        /**
         * Le plafond d'affichage standard (les espaces NON BORNÉS —
         * régime de nom, imports : le classpath est profond).
         */
        public const val LIMIT_DISPLAY: Int = 120

        /**
         * Le plafond d'affichage du régime MEMBRE : l'espace est BORNÉ par
         * construction (les membres de la chaîne du récepteur, profondeur
         * 7 — ADR 0219) — le plafond couvre la chaîne entière pour que le
         * re-filtrage local du client (frontière RPC, ADR 0118) travaille
         * sur l'espace complet.
         */
        public const val LIMIT_MEMBER: Int = 512

        /** Le nombre d'items gelés en tête par clé de contexte. */
        public const val FROZEN_MAX: Int = 8
    }
}
