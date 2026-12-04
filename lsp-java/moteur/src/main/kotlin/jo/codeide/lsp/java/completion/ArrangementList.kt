package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.internal.ItemCompletion

/**
 * Réponse de l'arrangement (étage N2) : la liste ordonnée, plafonnée à
 * l'affichage, AVEC la publicité honnête du total disponible (le trim ne
 * mente jamais sur la taille de l'espace de candidats — fiche 043 : le
 * dump est plafonné à 120 items, le total réel reste consultable).
 *
 * @property items les items ordonnés (≤ [LIMITE_AFFICHAGE]).
 * @property totalDisponible le nombre RÉEL de candidats correspondants
 *   (avant trim — l'honnêteté du plafond).
 */
public class ResponseArrangement(
    public val items: List<ItemCompletion>,
    public val totalAvailable: Int,
) {
    /** Vrai ssi la liste a été raccourcie par le plafond d'affichage. */
    public val tronquee: Boolean
        get() = totalAvailable > items.size
}

/**
 * Arrangement de liste de complétion (design D8 « en naissance », ADR 0012) :
 * le miroir Kotlin de l'arrangement IntelliJ — **gel** des items affichés en
 * tête (les items déjà montrés ne sautent pas quand le préfixe s'affine) et
 * **trim honnête** (plafond d'affichage + total réel communiqué).
 *
 * Le gel (`freezeTopItems`) : après chaque arrangement sous une même clé de
 * contexte (même document, même genre, même ancre d'expression — le
 * qualificatif/receveur tapé), les [GEL_MAX] premiers libellés sont
 * mémorisés ; à l'arrangement SUIVANT sous la même clé, chaque survivant du
 * gel OCCUPE EXACTEMENT son rang précédent — un nouveau venu ne déplace
 * JAMAIS un item déjà affiché en tête (contrat « zéro saut de liste » du
 * banc de qualité).
 *
 * Le trim : la liste rendue est plafonnée à [LIMITE_AFFICHAGE] items
 * (fiche 043 : « affichage plafonné à 120 items ») ; le total disponible
 * voyage avec la réponse — le client SAIT que la liste est tronquée.
 *
 * @param chaine la chaîne de classement (peseurs ordonnés).
 */
public class ArrangementList(
    private val chain: ChainRanking,
) {

    /** Items gelés par clé de contexte (libellé → rang). */
    private val gels = HashMap<String, List<String>>()

    /**
     * Arrange les candidats : classement par la chaîne, gel des têtes,
     * plafond honnête.
     *
     * @param cleContexte la clé de stabilité (document + genre + ancre) —
     *   deux arrangements successifs de frappes successives partagent la clé.
     * @param candidats les items collectés, non ordonnés.
     * @param contexte le contexte de classement.
     * @return la réponse arrangée (items ≤ limite + total réel).
     */
    public fun arranger(
        keyContext: String,
        candidates: List<ItemCompletion>,
        context: ContextRanking,
    ): ResponseArrangement {
        val total = candidates.size
        val weight = chain.prepare(candidates)
        val ordered = weight.sortedWith(chain.comparator(context)).map { it.gate }
        val frozen = applyFrozen(keyContext, ordered)
        memoriserFrozen(keyContext, frozen)
        val items = frozen.take(LIMIT_DISPLAY)
        return ResponseArrangement(items, total)
    }

    /**
     * Applique le gel aux items ordonnés : les survivants de la tête gelée
     * précédente reprennent LEUR rang exact, les autres comblent les trous
     * dans l'ordre de la chaîne.
     *
     * Cas de rétrécissement (découvert par la fiche 020) : quand le préfixe
     * s'affine, la liste ordonnée peut compter MOINS d'items que la tête
     * gelée précédente — les places non comblables restent alors vides,
     * JAMAIS d'exception (le contrat « jamais null » de la fiche 035 ne
     * doit pas servir de masque à un crash du gel : la levée avalée se
     * manifestait comme une liste VIDE silencieuse).
     */
    private fun applyFrozen(keyContext: String, ordered: List<ItemCompletion>): List<ItemCompletion> {
        val frozen = gels[keyContext] ?: return ordered
        if (frozen.isEmpty()) return ordered
        val ranks = HashMap<String, Int>()
        frozen.forEachIndexed { rank, label -> ranks[label] = rank }
        val places = arrayOfNulls<ItemCompletion>(ordered.size.coerceAtLeast(frozen.size))
        val epargnes = mutableListOf<ItemCompletion>()
        // 1. Les survivants du gel reprennent leur rang.
        for (item in ordered) {
            val rank = ranks[item.label]
            if (rank != null && rank < places.size && places[rank] == null) {
                places[rank] = item
            } else {
                epargnes.add(item)
            }
        }
        // 2. Les autres comblent les trous, dans l'ordre de la chaîne ; si
        // la liste a rétréci, les places restantes restent vides (honnête).
        var cursor = 0
        val result = mutableListOf<ItemCompletion>()
        for (place in places) {
            if (place != null) {
                result.add(place)
                continue
            }
            val epargne = epargnes.getOrNull(cursor)
            if (epargne != null) {
                result.add(epargne)
                cursor++
            }
        }
        // 3. Le reliquat (au-delà des places gelées) suit.
        while (cursor < epargnes.size) result.add(epargnes[cursor++])
        return result.filterNotNull()
    }

    /** Mémorise la nouvelle tête gelée (les [GEL_MAX] premiers libellés). */
    private fun memoriserFrozen(keyContext: String, ordered: List<ItemCompletion>) {
        gels[keyContext] = ordered.take(FROZEN_MAX).map { it.label }
    }

    /** Oublie tout gel (test/nouvelle session). */
    public fun reset() {
        gels.clear()
    }

    public companion object {
        /**
         * Plafond d'affichage de la liste rendue (fiche 043 : « affichage
         * plafonné à 120 items par dump » ; fiche 044 : l'avalanche du
         * préfixe vide reste listée).
         */
        public const val LIMIT_DISPLAY: Int = 120

        /** Nombre d'items gelés en tête par clé de contexte. */
        public const val FROZEN_MAX: Int = 8
    }
}
