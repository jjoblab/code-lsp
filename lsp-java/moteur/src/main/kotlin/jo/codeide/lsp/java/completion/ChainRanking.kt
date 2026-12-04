package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.internal.ItemCompletion
import jo.codeide.lsp.java.internal.NatureItem
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Genre de contexte de complétion (étage N2) — la classification du caret
 * produite par l'analyseur de contexte, consommée par la collecte ET par la
 * chaîne de classement (les priorités de nature dépendent du contexte).
 */
public enum class KindContext {
    /** Complétion de MEMBRES : `recepteur.prefixe|` (récepteur instance). */
    MEMBER,

    /** Complétion de MEMBRES STATIQUES : `Type.prefixe|` (qualifier de type). */
    MEMBER_STATIC,

    /** Complétion de TYPE : position de type (déclaration, paramètre, clause). */
    TYPE,

    /** Complétion de NOM : instruction/expression (locales, membres, mots-clés). */
    NAME,

    /** Contexte d'IMPORT : `import paquet.tape.prefixe|`. */
    IMPORT,

    /** Référence de PAQUET hors import : `java.util.prefixe|` en expression. */
    REFERENCE_PKG,

    /** Position de MEMBRE de classe (corps de type, hors méthode) : stubs d'override. */
    BODY_CLASS,

    /** Position de NOM de déclaration : suggestion de noms dérivés du type. */
    NAME_DECLARATION,

    /** Label de `switch` sur enum : constantes de l'enum sélecteur. */
    CASE_LABEL,

    /** Valeur d'attribut d'annotation de type enum : constantes de l'enum. */
    VALUE_ANNOTATION,

    /**
     * Position de TOP LEVEL (hors de tout corps de type — la zone des
     * imports et des déclarations de types) : les MOTS-CLÉS de déclaration
     * de type (v1.1.6 — l'écart consigné INTEGRATION-CODEIDE §13.4 : `i|`,
     * `im|` avant l'espace rendaient 0 item là où Android Studio propose
     * `import`/`interface`).
     */
    TOP_LEVEL,

    /**
     * Littéral de CHAÎNE en position de RESSOURCE (V-C3 — ADR 0026 (f),
     * B11/G-017) : le caret vit DANS un littéral de chaîne qui occupe un
     * argument annoté `@…Res` — les NOMS de ressources du type attendu sont
     * proposés (référentiel ADR 0020). Jamais d'invention sans référentiel.
     */
    LITERAL_RESSOURCE,

    /** Contexte non classé (repli honnête : liste vide ou inventaire). */
    UNKNOWN,
}

/**
 * Contexte de classement (étage N2) : les données dont les peseurs ont
 * besoin — le genre du contexte et le préfixe tapé.
 *
 * @property genre le genre du contexte au caret.
 * @property prefixe le préfixe tapé (éventuellement vide).
 */
public class ContextRanking(
    public val kind: KindContext,
    public val prefix: String,
)

/**
 * Peseur de la chaîne de classement (design D8 « en naissance », ADR 0012 —
 * miroir Kotlin des weighers IntelliJ) : produit le poids d'un item sur UNE
 * dimension.
 *
 * La convention du domaine (ADR 0012, risque R1 — « lower = higher
 * priority ») : **plus petit poids = plus prioritaire**.
 */
public interface Scorer {
    /** Nom du peseur (diagnostic, banc de qualité). */
    public val name: String

    /**
     * Poids d'un item sur la dimension de ce peseur.
     *
     * @param item l'item évalué.
     * @param contexte le contexte de classement (genre + préfixe).
     * @return le poids (plus petit = plus prioritaire).
     */
    public fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*>
}

/**
 * Chaîne de classement (design D8, ADR 0012) : une liste ORDONNÉE de
 * [Peseur] comparés dimension par dimension, paresseusement — le miroir
 * Kotlin du `WeighingComparable` d'IntelliJ : la dimension k d'un item n'est
 * calculée QUE si les dimensions 0..k-1 des deux items comparés sont
 * égales ; chaque dimension calculée est mémorisée par item (une seule
 * évaluation par item et par dimension et par arrangement).
 *
 * La chaîne standard de l'étage N2, dans l'ordre :
 *  1. [PeseurCorrespondance] — la dominance du préfixe (fiche 008) ;
 *  2. [PeseurCompatibilite] — le filtrage SMART gradué (V-C3, ADR 0026 (a) :
 *   type-compatibles en tête, incompatibles en bas, JAMAIS cachés — les
 *   items inaccessibles du second appel en dessous) ;
 *  3. [PeseurNature] — la priorité par nature, dépendante du contexte ;
 *  4. [PeseurLongueur] — liftShorter : les items courts remontent ;
 *  5. [PeseurAlphabetique] — départage déterministe ;
 *  6. [PeseurStatistiques] — compteur d'usage local, OPT-IN (désactivé par
 *     défaut : vie privée — local uniquement, documenté ADR 0012).
 */
public class ChainRanking(
    private val scorers: List<Scorer>,
) {

    /**
     * Construit la chaîne standard de l'étage N2.
     *
     * @param statistiques le compteur d'usage local (null = statistiques
     *   désactivées — défaut, opt-in côté hôte).
     * @return la chaîne ordonnée.
     */
    public constructor(statistics: CounterUsage? = null) : this(
        listOfNotNull(
            ScorerMapping(),
            ScorerCompatibility(),
            ScorerNature(),
            ScorerLength(),
            ScorerAlphabetique(),
            statistics?.let { ScorerStatistics(it) },
        ),
    )

    /** Les peseurs de la chaîne, dans l'ordre (diagnostic/banc). */
    public val dimensions: List<Scorer>
        get() = scorers

    /**
     * Compareur de la chaîne : dimension par dimension, paresseusement.
     *
     * @param contexte le contexte de classement.
     * @return le comparateur (ordre total déterministe).
     */
    public fun comparator(context: ContextRanking): Comparator<WeightScored> =
        Comparator { a, b ->
            for (dimension in scorers.indices) {
                val result = comparerDimensions(a, b, dimension, context)
                if (result != 0) return@Comparator result
            }
            0
        }

    /** Comparaison générique de deux poids de même dimension (cast contrôlé). */
    @Suppress("UNCHECKED_CAST")
    private fun comparerDimensions(
        a: WeightScored,
        b: WeightScored,
        dimension: Int,
        context: ContextRanking,
    ): Int {
        val weightA = a.dimension(dimension, context) as Comparable<Any>
        val weightB = b.dimension(dimension, context) as Comparable<Any>
        return weightA.compareTo(weightB)
    }

    /**
     * Prépare les poids paresseux d'une liste de candidats.
     *
     * @param candidats les items à classer.
     * @return les enveloppes de poids (une par item).
     */
    public fun prepare(candidates: List<ItemCompletion>): List<WeightScored> =
        candidates.map { WeightScored(it, this) }

    /** Poids d'une dimension précise (interne — voir [PoidsPese.dimension]). */
    internal fun weightOf(item: ItemCompletion, dimension: Int, context: ContextRanking): Comparable<*> =
        scorers[dimension].weight(item, context)
}

/**
 * Enveloppe de poids d'un item (le miroir Kotlin du `WeighingComparable`)
 * : chaque dimension est calculée UNE fois, à la demande, et mémorisée.
 */
public class WeightScored internal constructor(
    private val item: ItemCompletion,
    private val chain: ChainRanking,
) {
    /** Mémoires de dimensions (null = non calculée). */
    private val memories = arrayOfNulls<Comparable<*>?>(chain.dimensions.size)

    /** L'item porteur (diagnostic). */
    public val gate: ItemCompletion
        get() = item

    /**
     * Poids de la dimension k — calculé au premier appel seulement.
     *
     * @param dimension l'indice de la dimension.
     * @param contexte le contexte de classement.
     * @return le poids mémorisé ou fraîchement calculé.
     */
    internal fun dimension(dimension: Int, context: ContextRanking): Comparable<*> {
        memories[dimension]?.let { return it }
        val weight = chain.weightOf(item, dimension, context)
        memories[dimension] = weight
        return weight
    }
}

/** Peseur de correspondance (dimension dominante) : le bonus du grade de matching (fiche 008). */
public class ScorerMapping : Scorer {
    override val name: String = "correspondance"

    override fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*> =
        MappingGraduated.bonus(item.mapping ?: GradeMapping.PREFIX)
}

/**
 * Peseur de COMPATIBILITÉ au type attendu (V-C3 — ADR 0026 (a), fiche
 * C-03 S5) : le filtrage gradué — les items type-compatibles (0) remontent,
 * les inconnus (1) restent neutres, les incompatibles (2) descendent ; les
 * membres INACCESSIBLES du second appel passent DERRIÈRE tout le monde
 * (fiche C-08 D1 — marqués, jamais cachés).
 *
 * La dimension est NEUTRE (constante 1) hors contexte à type attendu et
 * hors second appel : la chaîne des vagues antérieures est inchangée de
 * fait sur ces positions (non-régression par construction).
 */
public class ScorerCompatibility : Scorer {
    override val name: String = "compatibilite"

    override fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*> =
        (if (item.degrade) 4 else 0) +
            item.compatibility.coerceIn(0, 2) -
            (if (item.marker == jo.codeide.lsp.java.internal.MARKER_TYPEDEF) 1 else 0)
}

/**
 * Peseur de nature : priorité par nature, DÉPENDANTE du contexte (p. ex. en
 * contexte d'import, les sous-paquets dominent les types — fiche 008 :
 * « dominants sur les seuls types directs »).
 */
public class ScorerNature : Scorer {
    override val name: String = "nature"

    override fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*> =
        priority(item.nature, context.kind)

    /** Priorité d'une nature dans un genre de contexte (plus petite = d'abord). */
    private fun priority(nature: NatureItem, kind: KindContext): Int = when (kind) {
        KindContext.IMPORT, KindContext.REFERENCE_PKG ->
            when (nature) {
                NatureItem.PKG -> 0
                NatureItem.CLASSE, NatureItem.INTERFACE, NatureItem.ANNOTATION, NatureItem.CONSTANTE_ENUM -> 1
                else -> 2
            }

        KindContext.MEMBER, KindContext.MEMBER_STATIC ->
            when (nature) {
                NatureItem.FIELD -> 0
                NatureItem.METHOD -> 1
                else -> 2
            }

        KindContext.CASE_LABEL, KindContext.VALUE_ANNOTATION ->
            when (nature) {
                NatureItem.CONSTANTE_ENUM -> 0
                NatureItem.FIELD -> 1 // constantes typedef (V-C3, fiche C-04)
                else -> 2
            }

        KindContext.LITERAL_RESSOURCE ->
            when (nature) {
                NatureItem.FIELD -> 0 // noms de ressources (V-C3, B11)
                else -> 1
            }

        KindContext.TOP_LEVEL ->
            when (nature) {
                // La zone de top level ne propose QUE des mots-clés de
                // déclaration (v1.1.6) — les autres natures n'y paraissent
                // pas, la branche n'existe que pour l'exhaustivité honnête.
                NatureItem.WORD_KEY -> 0
                else -> 1
            }

        else -> // NOM, TYPE, CORPS_CLASSE, NOM_DECLARATION, INCONNU
            when (nature) {
                NatureItem.VARIABLE -> 0
                NatureItem.PARAMETER -> 1
                NatureItem.FIELD -> 2
                NatureItem.METHOD, NatureItem.EXTRACTED, NatureItem.CONSTANTE_ENUM -> 3
                NatureItem.CLASSE, NatureItem.INTERFACE, NatureItem.ANNOTATION -> 4
                NatureItem.PKG -> 5
                NatureItem.WORD_KEY -> 6
            }
    }
}

/** Peseur de longueur (liftShorter) : les items COURTS remontent parmi les égaux. */
public class ScorerLength : Scorer {
    override val name: String = "longueur"

    override fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*> =
        item.label.length
}

/** Peseur alphabétique : départage déterministe (jamais de classement instable). */
public class ScorerAlphabetique : Scorer {
    override val name: String = "alphabetique"

    override fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*> =
        item.label
}

/**
 * Compteur d'usage local à FENÊTRE GLISSANTE (V-C3 — ADR 0026 (g), écart
 * G-018 : « compteur local opt-in », la réponse au `StatisticsWeigher` de la
 * référence SANS son ML — rejeté en v1, gain/cost défavorable sans logs
 * massifs) : un fichier local `nom=horodatages`, local au poste, OPT-IN.
 *
 * Chaque libellé retient ses [MAX_HORODATAGES] derniers USAGES (millis) ;
 * [compter] ne compte que les usages tombés DANS la fenêtre glissante
 * ([FENETRE_MS], défaut 30 jours — l'usage ancien s'éteint, la fraîcheur
 * du classement est préservée). Désactivé par défaut (null à la
 * construction du moteur) ; purgé à la désactivation (cycle de vie testé).
 *
 * Format du fichier : `label=millis,Millis,…` — les lignes de l'ANCIEN
 * format `label=fréquence` (v1) sont IGNORÉES au chargement (état local
 * opt-in purgable, jamais une donnée d'utilisateur — la rupture est
 * documentée USAGE §7.21).
 *
 * @param fichier le fichier d'état (créé paresseusement à la première écriture).
 * @param fenetreMs la fenêtre glissante en millisecondes (défaut 30 jours).
 * @param horloge l'horloge injectée (tests : fenêtre simulée).
 */
public class CounterUsage(
    private val file: Path,
    private val windowMs: Long = WINDOW_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Usages en mémoire : libellé → horodatages (les plus récents derniers). */
    private val usages = HashMap<String, ArrayDeque<Long>>()

    /**
     * Verrou du compteur (V-F2 — ADR 0010 : verrou NOMMÉ, jamais de moniteur
     * anonyme) : les usages sont peu nombreux et les écritures rares (une
     * par SÉLECTION utilisateur) — UN verrou suffit.
     */
    private val lock = java.util.concurrent.locks.ReentrantLock()

    /** Vrai ssi le fichier d'état existe (chargé alors paresseusement). */
    private val charge = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Note un USAGE d'un libellé (la sélection de l'utilisateur).
     *
     * @param libelle le libellé choisi.
     */
    public fun increment(label: String) {
        lock.withLock {
            load()
            val file = usages.getOrPut(label) { ArrayDeque() }
            file.addLast(clock())
            while (file.size > MAX_TIMESTAMPS) file.removeFirst()
            write()
        }
    }

    /**
     * Compte d'usage d'un libellé DANS LA FENÊTRE (les usages plus anciens
     * ne comptent pas — fenêtre glissante).
     *
     * @param libelle le libellé interrogé.
     * @return le nombre d'usages récents (0 si inconnu ou périmé).
     */
    public fun compter(label: String): Int = lock.withLock {
        load()
        val file = usages[label] ?: return@withLock 0
        val bound = clock() - windowMs
        file.count { it >= bound }
    }

    /** Purge complète : usages vidés, fichier supprimé (test de cycle de vie). */
    public fun purger() {
        lock.withLock {
            usages.clear()
            try {
                Files.deleteIfExists(file)
            } catch (_: Exception) {
                // purge au mieux
            }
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
                if (key.isEmpty()) continue
                val file = ArrayDeque<Long>()
                for (value in line.substring(egale + 1).split(',')) {
                    val millis = value.toLongOrNull() ?: continue
                    file.addLast(millis)
                    if (file.size > MAX_TIMESTAMPS) file.removeFirst()
                }
                if (file.isNotEmpty()) usages[key] = file
            }
        } catch (_: Exception) {
            // état illisible : repart à vide (honnête)
        }
    }

    /** Écrit le fichier d'état (à chaque incrément — fichier petit). */
    private fun write() {
        try {
            Files.createDirectories(file.parent)
            Files.writeString(file, usages.entries.joinToString("\n") { (key, file) ->
                "$key=${file.joinToString(",")}"
            })
        } catch (_: Exception) {
            // écriture impossible : l'état reste en mémoire
        }
    }

    public companion object {
        /** Fenêtre glissante par défaut : 30 jours (ADR 0026 (g)). */
        public const val WINDOW_MS: Long = 30L * 24 * 60 * 60 * 1000

        /** Horodatages retenus par libellé (borne mémoire du fichier d'état). */
        public const val MAX_TIMESTAMPS: Int = 16
    }
}

/** Peseur de statistiques d'usage (opt-in) : plus utilisé = plus prioritaire. */
public class ScorerStatistics(
    private val counter: CounterUsage,
) : Scorer {
    override val name: String = "statistiques"

    override fun weight(item: ItemCompletion, context: ContextRanking): Comparable<*> =
        -counter.compter(item.label)
}
