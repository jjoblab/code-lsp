// CodeIDE — capacités ARBRE d'un document (module :kotlin, vague V-I1 —
// ADR 0136 étape B.2 : linkedEditingRange, documentColor, onTypeFormatting
// — les trois familles décidables sur l'arbre/le texte SEUL, avant le
// palier 2). Code NEUF jjoblab (clean-room — bornologie : la paire de
// délimiteurs vit dans les JETONS de l'arbre ; la couleur est un LITTÉRAL
// hexadécimal ; la ré-indentation est LOCALE à la ligne — miroir borné du
// formateur ADR 0115, jamais une re-formatisation complète).
package jo.codeide.lsp.kotlin.session

import com.intellij.platform.syntax.SyntaxElementType
import jo.codeide.lsp.kotlin.api.CouleurDocumentKotlin
import jo.codeide.lsp.kotlin.api.EditTextKotlin
import jo.codeide.lsp.kotlin.api.RangesLieesKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import org.jetbrains.kotlin.kmp.lexer.KtTokens

/**
 * Les capacités ARBRE (V-I1) : trois familles HONNÊTES décidables sans la
 * résolution —
 *
 * - [plagesLiees] : la paire de DÉLIMITEURS appariés couvrant le point
 *   (`()`/`{}`/`[]` par empilement lexical, `<>` UNIQUEMENT dans les
 *   listes d'arguments de TYPE — jamais les comparaisons) ;
 * - [couleurs] : les LITTÉRAUX hexadécimaux Android du document
 *   (`0xAARRGGBB`, `0xRRGGBB`) avec canaux normalisés ;
 * - [formatageFrappé] : la RÉ-INDENTATION d'une ligne après frappe
 *   (retour à la ligne : l'indent de la ligne précédente + l'ouverture
 *   nette de ses délimiteurs ; accolade fermante : l'indent de la ligne
 *   de l'OUVRANT apparié) — miroir borné du formateur, jamais une
 *   re-formatisation du document.
 */
internal object CapabilitiesTree {

    // ── linkedEditingRange ──────────────────────────────────────────────

    /**
     * Les plages LIÉES au point : la paire de délimiteurs appariés dont
     * l'un couvre le caret (offset sur le délimiteur).
     *
     * Les paires `()`/`{}`/`[]` s'apparient par EMPILEMENT lexical (un
     * délimiteur ouvrant attend son fermant de MÊME genre — un fermant
     * orphelin est ignoré, jamais une paire inventée). Les paires `<>` ne
     * vivent QUE dans les listes d'arguments de TYPE (`List<Int>`) : les
     * chevrons de COMPARAISON ne s'apparient jamais.
     *
     * @param arbre le document porteur ;
     * @param deplacement l'offset du caret ;
     * @return la paire couvrante ; `null` si le caret n'est pas sur un
     * délimiteur apparié (jamais d'exception).
     */
    internal fun rangesLiees(tree: KtFile, move: Int): RangesLieesKotlin? {
        val pairs = pairsOfDelimiteurs(tree)
        for ((opening, closing) in pairs) {
            if (move >= opening.start && move <= opening.end) {
                return RangesLieesKotlin(rangeOpening = opening, rangeClosing = closing)
            }
            if (move >= closing.start && move <= closing.end) {
                return RangesLieesKotlin(rangeOpening = opening, rangeClosing = closing)
            }
        }
        return null
    }

    /**
     * Les PAIRES de délimiteurs du document, en ordre d'ouverture :
     * l'empilement lexical pour `()`/`{}`/`[]`, les bornes `<`…`>` des
     * listes d'arguments de TYPE pour les chevrons.
     */
    private fun pairsOfDelimiteurs(tree: KtFile): List<Pair<RangeText, RangeText>> {
        val tokens = tokensSorted(tree)
        val pairs = mutableListOf<Pair<RangeText, RangeText>>()

        // 1. L'empilement lexical des délimiteurs `()`, `{}`, `[]` (les
        // genres de jetons sont en IDENTITÉ d'objet avec KtTokens).
        val ouvrants = ArrayDeque<Pair<SyntaxElementType, RangeText>>()
        for (token in tokens) {
            when (token.kind) {
                KtTokens.LPAR -> ouvrants.addLast(Pair(KtTokens.RPAR, token.range))
                KtTokens.LBRACE -> ouvrants.addLast(Pair(KtTokens.RBRACE, token.range))
                KtTokens.LBRACKET -> ouvrants.addLast(Pair(KtTokens.RBRACKET, token.range))
                KtTokens.RPAR, KtTokens.RBRACE, KtTokens.RBRACKET -> {
                    // Le DERNIER ouvrant du même genre ferme (LIFO) — les
                    // ouvrants d'un AUTRE genre attendent leur tour ; un
                    // fermant orphelin est ignoré (document hostile :
                    // jamais une paire inventée).
                    val attendu = token.kind
                    var index = -1
                    for (i in ouvrants.indices.reversed()) {
                        if (ouvrants[i].first === attendu) {
                            index = i
                            break
                        }
                    }
                    if (index >= 0) {
                        val opening = ouvrants.removeAt(index)
                        pairs.add(Pair(opening.second, token.range))
                    }
                }
                else -> Unit
            }
        }

        // 2. Les chevrons des listes d'arguments de TYPE (`List<Int>`) :
        // les bornes `<` et `>` de la liste — jamais les comparaisons.
        walk(tree.node) { node ->
            if (node.kind == KtNodeTypes.TYPE_ARGUMENT_LIST) {
                val chevrons = node.tokensPropres.filter {
                    it.kind === KtTokens.LT || it.kind === KtTokens.GT
                }
                if (chevrons.isNotEmpty()) {
                    val first = chevrons.first()
                    val last = chevrons.last()
                    if (first.kind === KtTokens.LT && last.kind === KtTokens.GT) {
                        pairs.add(
                            Pair(
                                RangeText(first.start, first.end),
                                RangeText(last.start, last.end),
                            ),
                        )
                    }
                }
            }
        }
        return pairs.sortedBy { it.first.start }
    }

    // ── documentColor ───────────────────────────────────────────────────

    /**
     * Les COULEURS littérales du document : les entiers hexadécimaux
     * Android à 6 chiffres (`0x1A73E8` — opaque) ou 8 chiffres
     * (`0xFF1A73E8` — alpha en TÊTE, convention Android) ; les autres
     * littéraux ne sont pas des couleurs (jamais une couleur inventée).
     *
     * @param arbre le document porteur ;
     * @return les couleurs en ordre du document ; liste vide sans littéral
     * hexadécimal de la bonne largeur.
     */
    internal fun couleurs(tree: KtFile): List<CouleurDocumentKotlin> {
        val couleurs = mutableListOf<CouleurDocumentKotlin>()
        for (token in tokensSorted(tree)) {
            if (token.kind !== KtTokens.INTEGER_LITERAL) continue
            val hexa = token.text
                .removeSuffix("u").removeSuffix("U")
                .removePrefix("0x").removePrefix("0X")
            if (hexa.length != 6 && hexa.length != 8) continue
            if (hexa.any { Character.digit(it, 16) < 0 }) continue
            val channels = if (hexa.length == 8) {
                listOf(
                    hexa.substring(0, 2), hexa.substring(2, 4),
                    hexa.substring(4, 6), hexa.substring(6, 8),
                )
            } else {
                listOf("ff", hexa.substring(0, 2), hexa.substring(2, 4), hexa.substring(4, 6))
            }
            couleurs.add(
                CouleurDocumentKotlin(
                    range = token.range,
                    alpha = channels[0].toInt(16) / 255.0,
                    rouge = channels[1].toInt(16) / 255.0,
                    vert = channels[2].toInt(16) / 255.0,
                    bleu = channels[3].toInt(16) / 255.0,
                ),
            )
        }
        return couleurs
    }

    // ── onTypeFormatting ────────────────────────────────────────────────

    /**
     * La RÉ-INDENTATION d'une ligne après frappe (miroir borné du
     * formateur ADR 0115 — l'édition ne touche QUE le blanc de tête de la
     * ligne concernée, jamais une re-formatisation du document) :
     *
     * - frappe `\\n` : la NOUVELLE ligne reçoit l'indent de la ligne
     *   précédente + une indent par OUVERTURE NETTE de cette ligne
     *   (ouvrants − fermants) ;
     * - frappe `}` : la ligne de l'accolade reçoit l'indent de la ligne
     *   de son OUVRANT apparié (recherche en arrière par empilement).
     *
     * @param texte le texte du document ;
     * @param deplacement l'offset du caret APRÈS la frappe ;
     * @param caractere le caractère frappé (`\\n` ou `}`) ;
     * @param tailleIndentation la taille d'un niveau d'indentation ;
     * @return ZÉRO ou UNE édition (le blanc de tête de la ligne) — liste
     * vide quand la forme ne se décide pas (jamais une exception).
     */
    internal fun onTypeFormatting(
        text: CharSequence,
        move: Int,
        caractere: Char,
        tailleIndentation: Int,
    ): List<EditTextKotlin> {
        if (tailleIndentation <= 0) return emptyList()
        return when (caractere) {
            '\n' -> indentAfterResultLine(text, move, tailleIndentation)
            '}' -> indentBraceClosing(text, move, tailleIndentation)
            else -> emptyList()
        }
    }

    /** L'indent de la NOUVELLE ligne (la frappe `\\n` vient d'avoir lieu). */
    private fun indentAfterResultLine(
        text: CharSequence,
        move: Int,
        tailleIndentation: Int,
    ): List<EditTextKotlin> {
        val lines = boundsOfLine(text, move) ?: return emptyList()
        val previous = lines.previous ?: return emptyList()
        val contenuPrevious = text.substring(previous.start, previous.end)
        val base = lengthBlancOfHead(contenuPrevious)
        val openingNette = contenuPrevious.count { it == '{' || it == '(' || it == '[' } -
            contenuPrevious.count { it == '}' || it == ')' || it == ']' }
        if (openingNette <= 0) return emptyList()
        val target = base + openingNette * tailleIndentation
        return editOfBlancOfHead(text, lines.current, target)
    }

    /** L'indent de la ligne de l'accolade FERMANTE frappée. */
    private fun indentBraceClosing(
        text: CharSequence,
        move: Int,
        tailleIndentation: Int,
    ): List<EditTextKotlin> {
        val lines = boundsOfLine(text, move) ?: return emptyList()
        val current = text.substring(lines.current.start, lines.current.end)
        // La ligne doit COMMENCER (après blanc) par l'accolade fermante
        // frappée — une accolade en fin d'expression reste à sa place.
        val blanc = lengthBlancOfHead(current)
        if (blanc >= current.length || current[blanc] != '}') return emptyList()

        // L'OUVRANT apparié : empilement en ARRIÈRE depuis l'accolade.
        var depth = 0
        var opening: Int = -1
        var i = lines.current.start + blanc - 1
        while (i >= 0) {
            when (text[i]) {
                '}' -> depth++
                '{' -> {
                    if (depth == 0) {
                        opening = i
                        break
                    }
                    depth--
                }
            }
            i--
        }
        if (opening < 0) return emptyList()
        val lineOpening = boundsOfLine(text, opening) ?: return emptyList()
        val target = lengthBlancOfHead(
            text.substring(lineOpening.current.start, lineOpening.current.end),
        )
        return editOfBlancOfHead(text, lines.current, target)
    }

    /** L'édition du BLANC DE TÊTE de la ligne vers la longueur cible. */
    private fun editOfBlancOfHead(
        text: CharSequence,
        line: RangeText,
        target: Int,
    ): List<EditTextKotlin> {
        val contenu = text.substring(line.start, line.end)
        val current = lengthBlancOfHead(contenu)
        if (current == target) return emptyList()
        return listOf(
            EditTextKotlin(
                range = RangeText(line.start, line.start + current),
                text = " ".repeat(target),
            ),
        )
    }

    /** La longueur du BLANC DE TÊTE d'une ligne (espaces et tabulations). */
    private fun lengthBlancOfHead(line: String): Int {
        var i = 0
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        return i
    }

    /** Les bornes (précédente, courante) de la ligne couvrant l'offset. */
    private fun boundsOfLine(text: CharSequence, move: Int): BoundsLines? {
        if (move < 0 || text.isEmpty()) return null
        if (move > text.length) return null
        var start = text.lastIndexOf('\n', (move - 1).coerceAtLeast(0))
        start = if (start < 0) 0 else start + 1
        var end = text.indexOf('\n', start)
        if (end < 0) end = text.length
        // Après une frappe \n, le caret est sur la NOUVELLE ligne (souvent
        // vide) : la ligne courante est celle qui SUIT le dernier \n.
        if (move > end && end < text.length) {
            start = end + 1
            end = text.indexOf('\n', start)
            if (end < 0) end = text.length
        }
        val previousEnd = start - 1
        val previous = if (previousEnd >= 0) {
            val previousStart = text.lastIndexOf('\n', previousEnd - 1).let {
                if (it < 0) 0 else it + 1
            }
            if (previousEnd >= previousStart) RangeText(previousStart, previousEnd) else null
        } else {
            null
        }
        return BoundsLines(previous, RangeText(start, end))
    }

    /** Les bornes (précédente, courante) d'une ligne du document. */
    private class BoundsLines(internal val previous: RangeText?, internal val current: RangeText)

    // ── Jetons ──────────────────────────────────────────────────────────

    /** Tous les jetons SIGNIFICATIFS du document, TRIÉS par position. */
    private fun tokensSorted(tree: KtFile): List<TokenPositionne> {
        val tokens = mutableListOf<TokenPositionne>()
        walk(tree.node) { node ->
            for (token in node.tokensPropres) {
                tokens.add(TokenPositionne(token.kind, RangeText(token.start, token.end), token.text))
            }
        }
        return tokens.sortedBy { it.range.start }
    }

    /** La marche de tout l'arbre (préfixe — l'ordre du document suit le tri). */
    private fun walk(node: NodeTree, visit: (NodeTree) -> Unit) {
        visit(node)
        node.children.forEach { walk(it, visit) }
    }

    /** Un jeton positionné (genre + plage + texte). */
    private class TokenPositionne(
        internal val kind: SyntaxElementType,
        internal val range: RangeText,
        internal val text: String,
    )
}
