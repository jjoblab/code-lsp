package jo.lspxml.resolution

import jo.lspxml.api.RangeSelectionXml
import jo.lspxml.api.ChainSelectionXml
import jo.lspxml.api.RangeLieeXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement

/**
 * ÉDITION LIÉE des balises (`textDocument/linkedEditingRange`, lot L3
 * du plan 1.3.0) et PLAGE DE SÉLECTION (`textDocument/selectionRange`,
 * lot L3) — deux navigations DOM pures.
 *
 * ## Édition liée
 * Le curseur sur le NOM (ouvrante ou fermante) d'un élément NON
 * auto-fermé rend les DEUX plages des noms : modifier l'une modifie
 * l'autre côté client. Hors nom (attribut, texte, auto-fermante) :
 * `null` — jamais de liaison inventée (D3).
 *
 * ## Plage de sélection
 * Pour une position, la chaîne des nœuds englobants du PLUS PROFOND
 * (l'attribut ou le texte sous le curseur) au FICHIER ENTIER —
 * l'expansion progressive de la sélection. Chaque maillon englobe
 * STRICTEMENT le précédent (les productions aux mêmes frontières
 * fusionnent) ; une position hors arbre rend le fichier seul.
 */
internal object EditLieeSelectionXml {
    /**
     * Plages LIÉES du nom de balise sous [decalage] — l'ouvrante et la
     * fermante du même élément ; `null` hors nom d'élément fermé.
     *
     * Exemption detekt ciblée (règle 16) : LoopWithTooManyJumpStatements
     * — les continue du balayage (auto-fermante, fermante absente, nom
     * de fermante illisible) sont des états DISTINCTS du DOM.
     */
    @Suppress("LoopWithTooManyJumpStatements")
    internal fun rangeLiee(
        document: DocumentXml,
        offset: Int,
    ): RangeLieeXml? {
        for (element in elementsOf(document)) {
            if (element.autoClosing || element.rangeClosing == null) continue
            val nameClosing = rangesNameClosing(element) ?: continue
            // Curseur sur le NOM de l'ouvrante ou sur le nom de la fermante.
            val onOpening = covers(element.rangeName, offset)
            val onClosing = covers(nameClosing, offset)
            if (onOpening || onClosing) {
                return RangeLieeXml(
                    RangeSelectionXml(element.rangeName.start, element.rangeName.end),
                    RangeSelectionXml(nameClosing.start, nameClosing.end),
                )
            }
        }
        return null
    }

    /** Plage du NOM dans la balise fermante (`</nom>`). */
    private fun rangesNameClosing(element: XmlElement): TextRange? {
        val closing = element.rangeClosing ?: return null
        // `</nom…` : le nom suit « </ » — même longueur que le nom ouvrant.
        val start = closing.start + 2
        val end = start + element.name.length
        return TextRange(start, end)
    }

    /** La plage couvre-t-elle le décalage (bornes inclusives ?) — curseur DANS le nom. */
    private fun covers(
        range: TextRange,
        offset: Int,
    ): Boolean = offset >= range.start && offset <= range.end

    /**
     * Chaîne des nœuds englobants de [decalage] — du plus profond au
     * FICHIER ENTIER, strictement croissante (fusion des plages égales).
     */
    internal fun chain(
        document: DocumentXml,
        offset: Int,
    ): ChainSelectionXml {
        val ranges = mutableListOf<TextRange>()
        // Attribut sous le curseur (le maillon le plus profond) : la
        // plage du NOM de l'attribut (plage englobante = l'élément).
        for (element in elementsOf(document)) {
            for (attribute in element.attributes) {
                if (covers(attribute.rangeName, offset)) {
                    ranges.add(attribute.rangeName)
                    break
                }
            }
        }
        // Éléments englobants, du plus profond au premier.
        for (element in elementsOf(document)) {
            val range = element.rangeOpening
            if (offset >= range.start && offset <= range.end) {
                ranges.add(range)
            }
        }
        // Le FICHIER ENTIER ferme la chaîne.
        ranges.add(TextRange(0, document.length))
        // Fusion des frontières égales (deux productions aux mêmes
        // bornes ne font qu'un maillon) et ordre DU PLUS PROFOND AU
        // PLUS ENGINTEGRANT (début décroissant — le fichier ferme la
        // marche), contrat de ChaineSelectionXml.
        val fusionnees = mutableListOf<TextRange>()
        for (range in ranges.sortedByDescending { it.start }) {
            if (fusionnees.isEmpty() || range != fusionnees.last()) {
                fusionnees.add(range)
            }
        }
        return ChainSelectionXml(fusionnees.map { RangeSelectionXml(it.start, it.end) })
    }

    /** Tous les éléments du document, en FLUX plat (miroir session). */
    private fun elementsOf(document: DocumentXml): Sequence<XmlElement> =
        document.roots.asSequence().flatMap { sequenceOf(it) + it.descendants().asSequence() }
}
