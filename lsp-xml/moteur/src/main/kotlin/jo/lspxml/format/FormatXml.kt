package jo.lspxml.format

import jo.lspxml.api.EditXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement

/**
 * FORMATEUR XML borné (S3 — plan de stabilisation LSP §3.3 « formateur
 * XML (restant) ») : RÉ-INDENTATION canonique seule.
 *
 * ## Le choix borné
 * Le DOM ne modélise PAS les commentaires ni les PI (le parseur les
 * consomme sans les garder) : un formateur qui RÉÉCRIRAIT l'arbre les
 * détruirait. Le formateur ne touche donc JAMAIS le contenu d'une
 * ligne — seule la PLENTE de tête est remplacée, par la profondeur
 * logique calculée depuis le DOM :
 *
 *  - ligne qui OUVRE une balise (`<elem` en tête) : profondeur = nombre
 *    d'ancêtres de l'élément (la racine est au niveau 0) ;
 *  - ligne qui FERME (`</elem`) : profondeur de l'élément fermé ;
 *  - ligne qui CONTINUE une balise multi-ligne (attributs alignés) :
 *    UN niveau PLUS PROFOND que la balise continuée (convention
 *    Android Studio — les attributs vivent sous l'ouvrante) ;
 *  - ligne de TEXTE/commentaire/CDATA : profondeur de contenu — le
 *    nombre d'éléments FERMÉS englobant strictement la position (le
 *    texte d'une entrée `values` vit un niveau SOUS ses balises).
 *
 * Les lignes VIDES gardent leur état (jamais d'édition) ; les lignes
 * déjà justes ne produisent pas d'édition.
 *
 * ## Refus honnête (X4)
 * Document avec reprises du parseur OU balise non fermée : liste VIDE
 * — on ne reformate pas ce qu'on ne comprend pas, une profondeur
 * calculée sur un arbre incomplet serait une invention. Une ligne
 * mélangeant texte et balise (`<string>ok</string>`) reste entière :
 * son PREMIER jeton décide (la balise ouvrante), le reste de la ligne
 * voyage intact.
 */
internal object FormatXml {
    /**
     * Éditions de ré-indentation de [document] (texte [texte],
     * [tailleIndentation] espaces par niveau) — ordonnées, jamais
     * superposées ; liste VIDE si refus ou rien à changer.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — refus honnête
     * (arbre incomplet) et rien à changer sont des RÉGIMES distincts.
     */
    @Suppress("ReturnCount")
internal fun editer(
        document: DocumentXml,
        text: CharSequence,
        tailleIndentation: Int,
    ): List<EditXml> = editer(document, text, tailleIndentation, 0, text.length)

    /**
     * Éditions de ré-indentation BORNÉES à la PLAGE [debutPlage, finPlage)
     * (lot L3 — `textDocument/rangeFormatting`) : mêmes règles que le
     * document entier (refus sur arbre cassé, contenu jamais touché,
     * idempotence), seules les lignes qui INTERSECTENT la plage sont
     * candidates — toute édition reste DANS la plage (une édition hors
     * plage décalerait le buffer du client).
     */
    @Suppress("ReturnCount")
    internal fun editer(
        document: DocumentXml,
        text: CharSequence,
        tailleIndentation: Int,
        startRange: Int,
        endRange: Int,
    ): List<EditXml> {
        // Refus honnête : arbre incomplet ou réparé — profondeur non
        // prouvable. Plage vide : rien à servir.
        if (document.recuperations.isNotEmpty() || startRange >= endRange) return emptyList()
        val elements = elementsOf(document)
        if (elements.any { !it.isClosed }) return emptyList()

        val analysis = Analysis(elements)
        val edits = mutableListOf<EditXml>()
        var startLine = 0
        val length = text.length
        while (startLine < length) {
            val endLine =
                text.indexOf('\n', startLine).let { if (it < 0) length else it }
            // La ligne INTERSECTE la plage demandée ? (le client
            // sélectionne par lignes — une ligne à cheval sur une
            // borne est candidate.)
            if (startLine < endRange && endLine > startRange) {
                val target = analysis.levelOf(text, startLine, endLine)
                if (target != null) {
                    addEditSiDecalee(text, startLine, target, tailleIndentation, edits)
                }
            }
            startLine = endLine + 1
        }
        return edits
    }

    /** Édition du SEUL blanc de tête, si la ligne est décalée. */
    private fun addEditSiDecalee(
        text: CharSequence,
        startLine: Int,
        level: Int,
        tailleIndentation: Int,
        edits: MutableList<EditXml>,
    ) {
        var first = startLine
        while (first < text.length && text[first].isWhitespace() && text[first] != '\n') {
            first += 1
        }
        val target = " ".repeat(level.coerceAtLeast(0) * tailleIndentation)
        // Déjà juste : aucune édition (une édition à l'identique serait
        // du bruit pour l'éditeur — un TextEdit sans effet).
        if (text.substring(startLine, first) == target) return
        edits.add(EditXml(startLine, first, target))
    }

    /**
     * L'ANALYSE de profondeur d'un document — les index d'ouvrantes/
     * fermantes sont construits UNE fois, chaque ligne est classée en
     * O(éléments) au pire (documents cibles ≤ 1 500 lignes : budget
     * largement tenu).
     */
    private class Analysis(
        elements: List<XmlElement>,
    ) {
        /** Ouvrante début → élément (classification (a)). */
        private val openingPerStart = HashMap<Int, XmlElement>()

        /** Fermante début → élément (classification (b)). */
        private val closingPerStart = HashMap<Int, XmlElement>()

        /** Tous les éléments (classifications (c) et (d)). */
        private val elements: List<XmlElement> = elements

        init {
            for (element in elements) {
                openingPerStart[element.rangeOpening.start] = element
                element.rangeClosing?.let { closingPerStart[it.start] = element }
            }
        }

        /**
         * Niveau de profondeur cible de la ligne [debutLigne,
         * [finLigne]) — `null` pour une ligne blanche (aucune édition)
         * ou hors arbre (texte avant/après racine : niveau 0 rendu).
         */
        fun levelOf(
            text: CharSequence,
            startLine: Int,
            endLine: Int,
        ): Int? {
            var first = startLine
            while (first < endLine && text[first].isWhitespace()) first += 1
            if (first >= endLine) return null // ligne blanche : le vide ne bouge pas

            val continuant = elementContinuant(first)
            return when {
                // (a) la ligne OUVRE une balise — profondeur de l'élément.
                openingPerStart[first] != null ->
                    ancestorsOf(openingPerStart[first]!!)
                // (b) la ligne FERME — profondeur de l'élément fermé.
                closingPerStart[first] != null ->
                    ancestorsOf(closingPerStart[first]!!)
                // (c) continuation d'une balise multi-ligne (attribut
                // aligné SOUS l'ouvrante — un niveau plus profond).
                continuant != null -> ancestorsOf(continuant) + 1
                // (d) contenu (texte/commentaire/CDATA/PI) — nombre
                // d'éléments FERMÉS englobant strictement la position.
                else -> contenuDepth(first)
            }
        }

        /**
         * Élément dont la balise OUVRANTE déborde sur la ligne (ouverte
         * avant, fermée après la position) — l'attribut aligné sous
         * l'ouvrante hérite de sa profondeur (+1).
         */
        private fun elementContinuant(position: Int): XmlElement? =
            elements.firstOrNull { element ->
                position > element.rangeOpening.start && position < element.rangeOpening.end
            }

        /**
         * Profondeur de CONTENU : nombre d'éléments fermés englobant la
         * position (ouvrante finie AVANT, fermante commençant à ou
         * après — le texte DANS un élément compte cet élément ; un
         * élément dont la fermante commence ICI est classé (b)).
         */
        private fun contenuDepth(position: Int): Int =
            elements.count { element ->
                !element.autoClosing && element.rangeClosing != null &&
                    element.rangeOpening.end <= position &&
                    element.rangeClosing!!.start >= position
            }

        /** Nombre d'ancêtres d'un élément (la racine est au niveau 0). */
        private fun ancestorsOf(element: XmlElement): Int {
            var level = 0
            var current: XmlElement? = element.parent
            while (current != null) {
                level += 1
                current = current.parent
            }
            return level
        }
    }

    /** Tous les éléments du document, en FLUX plat (miroir session). */
    private fun elementsOf(document: DocumentXml): List<XmlElement> =
        document.roots.flatMap { listOf(it) + it.descendants() }
}
