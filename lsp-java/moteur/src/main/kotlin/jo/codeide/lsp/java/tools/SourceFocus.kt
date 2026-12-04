package jo.codeide.lsp.java.tools

/**
 * Source focalisé — résultat de la réduction [SourceFocuser].
 *
 * Contrat de surface (fiche 041) : [source] (réduite), [offset] (position du
 * caret dans la source réduite) et [mapBack] (traduction inverse réduite →
 * originale). L'aller-retour du caret est garanti :
 * `mapBack(offset())` rend EXACTEMENT l'offset original.
 */
public class Focused internal constructor(
    private val sourceOriginal: String,
    private val offsetOriginal: Int,
    private val sourceReduced: String,
    private val offsetReduced: Int,
    private val cuts: List<Cut>,
) {

    /** Source réduite (identique à l'originale si aucune réduction n'a eu lieu). */
    public fun source(): String = sourceReduced

    /** Position du caret dans la source réduite. */
    public fun offset(): Int = offsetReduced

    /**
     * Traduit une position de la source réduite vers la source originale.
     *
     * Règles (contrat fiche 041) :
     *  - position AVANT une coupe : identique (aucun décalage amont) ;
     *  - position DANS le jeton inséré `{}` (y compris sur son `}`) : position
     *    de REPRISE — juste après l'accolade fermante du corps original ;
     *  - position APRÈS les coupes : restituée à sa position originale ;
     *  - fin de la source réduite → fin de la source originale ;
     *  - source non réduite : identité partout.
     *
     * @param position position dans la source réduite.
     * @return la position correspondante dans la source originale.
     */
    public fun mapBack(position: Int): Int {
        var result = position
        for (cut in cuts) {
            val startToken = cut.positionReduced // position du `{` du jeton `{}`
            if (position <= startToken) break // avant cette coupe : aucun décalage amont
            if (position <= startToken + 1) {
                // Dans le jeton inséré : reprise juste après le `}` du corps original.
                return cut.endOriginal + 1
            }
            result += cut.lengthOriginal
        }
        return result.coerceAtMost(sourceOriginal.length)
    }

    /**
     * Traduit une position de la source originale vers la source réduite
     * (sens direct, utilisé par le moteur pour interroger l'arbre résolu sur
     * la source réduite avec un offset d'origine).
     *
     * @param position position dans la source originale.
     * @return la position correspondante dans la source réduite.
     */
    public fun mapBefore(position: Int): Int {
        var result = position
        for (cut in cuts) {
            if (position <= cut.startOriginal) break // avant la coupe : identique
            if (position < cut.endOriginal) {
                // À l'intérieur d'un corps effacé : clamp au jeton inséré.
                return cut.positionReduced + 1
            }
            result -= cut.lengthOriginal
        }
        return result.coerceAtMost(sourceReduced.length)
    }

    /** Une coupe : intérieur d'un corps de méthode remplacé par le jeton `{}`. */
    internal class Cut(
        val startOriginal: Int, // premier caractère de l'intérieur effacé (après `{`)
        val endOriginal: Int, // accolade fermante du corps original (exclue de l'effacement)
        val positionReduced: Int, // position du `{` du jeton `{}` dans la source réduite
    ) {
        val lengthOriginal: Int get() = endOriginal - startOriginal
    }
}

/**
 * Focalisation de source (étage N1, cahier fiche 041) — technique de
 * réduction à la java-language-server.
 *
 * Réduire un gros source en effaçant les CORPS des méthodes hors du caret
 * (remplacés par le bloc vide `{}`), pour accélérer les opérations de
 * binding, tout en préservant :
 *  - intégralement la méthode contenant l'offset (le « corps hôte ») ;
 *  - les SIGNATURES de toutes les méthodes (résolution de surcharges et
 *    d'héritage conservée) ;
 *  - tout ce qui n'est pas un corps de méthode (champs, initialiseurs,
 *    types imbriqués, imports).
 *
 * L'appariement d'accolades est insensible aux accolades parasites des
 * chaînes et commentaires (délégué à [ScannerCorps]). En dessous du seuil
 * de 2 000 caractères, ou lorsque l'offset est hors de toute méthode, la
 * source est rendue INCHANGÉE (réduction = identité).
 */
public object SourceFocus {

    /** Seuil d'activation de la réduction (contrat observable de la fiche 041). */
    public const val THRESHOLD_REDUCTION: Int = 2_000

    /**
     * Focalise le source autour de l'offset, sans translation.
     *
     * @param source le source Java complet.
     * @param offset offset du caret (position d'intérêt) dans le source.
     * @return le [Focused] (source réduite ou identité).
     */
    @JvmStatic
    public fun focus(source: String, offset: Int): Focused = focusAndMap(source, offset)

    /**
     * Focalise le source autour de l'offset et rend la traduction inverse.
     *
     * @param source le source Java complet.
     * @param offset offset du caret dans le source original.
     * @return le [Focused] portant la source réduite, l'offset réduit et
     *   [Focused.mapBack].
     */
    @JvmStatic
    public fun focusAndMap(source: String, offset: Int): Focused {
        if (source.length < THRESHOLD_REDUCTION) {
            return Focused(source, offset, source, offset, emptyList())
        }
        val body = ScannerBody.bodyOfMethods(source) ?: return Focused(source, offset, source, offset, emptyList())
        // Corps hôte = le PLUS EXTERIEUR contenant l'offset (une méthode locale
        // imbriquée vit dans le texte du corps englobant : c'est lui qu'il faut
        // préserver intégralement).
        val host = body.firstOrNull { it.contains(offset) } ?: return Focused(source, offset, source, offset, emptyList())

        // Effacer l'intérieur de chaque corps SAUF le corps hôte.
        val cuts = mutableListOf<Focused.Cut>()
        val constructor = StringBuilder(source.length)
        var cursor = 0
        var boundaryCutPrevious = -1 // fin (exclusive) de la dernière coupe posée
        for (range in body) {
            if (range === host || range.startInside >= range.endInside) continue
            if (range.startInside < boundaryCutPrevious) continue // corps imbriqué déjà couvert
            constructor.append(source, cursor, range.startInside)
            val positionReduced = constructor.length - 1 // position du `{` qui précède
            // Jeton inséré : le bloc vide `{}` — l'intérieur est simplement omis.
            cuts.add(Focused.Cut(range.startInside, range.endInside, positionReduced))
            boundaryCutPrevious = range.endInside
            cursor = range.endInside
        }
        constructor.append(source, cursor, source.length)
        val reduced = constructor.toString()
        // Traduction du caret : le corps hôte est intact, le décalage est purement amont.
        var offsetReduced = offset
        for (cut in cuts) {
            if (cut.startOriginal < offset) {
                offsetReduced -= cut.lengthOriginal
            }
        }
        return Focused(source, offset, reduced, offsetReduced, cuts)
    }
}
