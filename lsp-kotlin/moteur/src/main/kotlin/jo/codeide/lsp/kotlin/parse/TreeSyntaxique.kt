// CodeIDE — reconstruction de l'arbre syntaxique depuis les marqueurs de la
// grammaire Kotlin officielle (module :kotlin, étage 1 vague 1a — noyau
// parse/session). Code NEUF jjoblab écrit pour code-lsp (clean-room : le code
// de l'ancien moteur codeide-lsp n'est pas consulté — le cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ est le contrat, fiches 012/013).
package jo.codeide.lsp.kotlin.parse

import com.intellij.platform.syntax.SyntaxElementType
import com.intellij.platform.syntax.lexer.TokenList
import com.intellij.platform.syntax.parser.SyntaxTreeBuilder
import com.intellij.platform.syntax.parser.prepareProduction
import org.jetbrains.kotlin.kmp.parser.AbstractParser
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Reconstruction de l'arbre syntaxique immuable depuis la liste plate des
 * marqueurs de production rendue par la grammaire vendorée (interne au
 * module — la surface publique est la façade `Kt*` du package
 * `jo.codeide.lsp.kotlin.parse.kt`).
 *
 * ## Encodage de la liste des marqueurs (sondé à l'étage 1, fiches 012/013)
 *
 * La liste `productionMarkers` de [prepareProduction] suit un encodage
 * équilibré en ordre du document, vérifié par sonde sur des sources valides
 * ET hostiles (troncatures) :
 *
 *  - chaque marqueur de production apparaît DEUX fois : une entrée
 *    d'OUVERTURE (`isDoneMarker == false`, `isErrorMarker == false`) puis une
 *    entrée de FERMETURE (`isDoneMarker == true`), les deux référençant le
 *    MÊME objet marqueur (identité vérifiée) — la fermeture suit toutes les
 *    entrées des enfants ;
 *  - les marqueurs d'erreur posés par `builder.error(message)` apparaissent
 *    en UNE seule entrée (`isDoneMarker == false`, `isErrorMarker == true`),
 *    de plage nulle : ce sont des FEUILLES rattachées au nœud ouvert courant ;
 *  - les nœuds `ERROR_ELEMENT` fermés proprement (paires ouverture/fermeture)
 *    portent leur message via `getErrorMessage()` — les fautes se lisent,
 *    jamais ne lèvent (contrat D3).
 *
 * La reconstruction suit donc une discipline de pile : ouverture → empilement,
 * fermeture → dépilation et rattachement au parent. Des chemins défensifs
 * (jamais observés — la grammaire rend toujours un arbre complet) garantissent
 * que [construire] ne lève JAMAIS : tout déséquilibre éventuel est résorbé
 * sans exception (tolérance d'édition, fiches 011/012).
 */
internal object TreeSyntaxique {

    /**
     * Reconstruit l'arbre complet du source analysé par [constructeur].
     *
     * @param constructeur le constructeur d'arbre déjà parcouru par la
     * grammaire vendorée (le parseur a déjà fait `parse(constructeur)`) ;
     * @param parseur le parseur amont dont on lit les ensembles de blancs et
     * de commentaires (pour le calcul des jetons propres et du texte
     * canonique de chaque nœud) ;
     * @return la racine IMMUABLE de l'arbre reconstruit — jamais nulle : si
     * la liste des marqueurs était vide (jamais observé), une racine fichier
     * vide est fabriquée pour honorer le contrat de tolérance.
     */
    internal fun build(constructor: SyntaxTreeBuilder, parseur: AbstractParser): NodeTree {
        val productions = prepareProduction(constructor).productionMarkers
        val tokens = constructor.tokens

        val stack = ArrayDeque<NodeEnConstruction>()
        var root: NodeEnConstruction? = null

        for (index in 0 until productions.size) {
            val marker = productions.getMarker(index)
            when {
                productions.isDoneMarker(index) -> {
                    // FERMETURE d'un marqueur ouvert : apparier au sommet de
                    // pile (par identité d'objet — l'encodage est équilibré).
                    val closed = depilerJusqua(stack, marker)
                    if (closed == null) continue
                    val parent = stack.lastOrNull()
                    if (parent == null) {
                        root = closed
                    } else {
                        parent.children.add(closed)
                    }
                }
                marker.isErrorMarker() -> {
                    // Feuille d'erreur MONO-ENTRÉE (error(message) du
                    // constructeur) : rattachée au nœud ouvert courant.
                    val feuille = NodeEnConstruction(
                        kind = marker.getNodeType(),
                        start = marker.getStartOffset(),
                        end = marker.getEndOffset(),
                        startTokens = marker.getStartTokenIndex(),
                        endTokens = marker.getEndTokenIndex(),
                        messageError = marker.getErrorMessage(),
                    )
                    val parent = stack.lastOrNull()
                    if (parent == null) {
                        if (root == null) root = feuille
                    } else {
                        parent.children.add(feuille)
                    }
                }
                else -> {
                    // OUVERTURE d'un marqueur : empilement.
                    stack.addLast(
                        NodeEnConstruction(
                            kind = marker.getNodeType(),
                            start = marker.getStartOffset(),
                            end = marker.getEndOffset(),
                            startTokens = marker.getStartTokenIndex(),
                            endTokens = marker.getEndTokenIndex(),
                            messageError = marker.getErrorMessage(),
                        ),
                    )
                }
            }
        }

        // Chemin défensif (jamais observé) : marqueurs jamais fermés —
        // rattachés à la racine plutôt que perdus.
        var rootSure = root
        while (stack.isNotEmpty()) {
            val orphelin = stack.removeLast()
            if (rootSure == null) {
                rootSure = orphelin
            } else {
                rootSure.children.add(orphelin)
            }
        }

        // Chemin défensif (jamais observé) : liste vide — racine fichier vide.
        if (rootSure == null) {
            rootSure = NodeEnConstruction(
                kind = KtNodeTypes.KT_FILE,
                start = 0,
                end = 0,
                startTokens = 0,
                endTokens = 0,
                messageError = null,
            )
        }

        val rootFige = rootSure.figer(
            tokens = tokens,
            blancs = parseur.whitespaces,
            comments = parseur.comments,
        )

        // Vague 1b (fiche 049) : les jetons de COMMENTAIRES du document sont
        // des trivia hors productions — l'arbre ne les porte pas. La racine
        // les collecte pour les services qui en ont besoin (KDoc du survol
        // S2, pliage des blocs de documentation).
        val commentsDoc = mutableListOf<TokenRaw>()
        for (index in 0 until tokens.tokenCount) {
            val kind = tokens.getTokenType(index) ?: continue
            if (!parseur.comments.contains(kind)) continue
            val text = tokens.getTokenText(index) ?: continue
            commentsDoc.add(
                TokenRaw(
                    kind = kind,
                    text = text.toString(),
                    start = tokens.getTokenStart(index),
                    end = tokens.getTokenEnd(index),
                ),
            )
        }
        return rootFige.withComments(commentsDoc)
    }

    /**
     * Re-construit la racine en lui attachant la liste des commentaires du
     * document (copie immuable — seul le niveau racine les porte).
     *
     * @param commentaires les jetons de commentaire du document, en ordre du
     * document ;
     * @return la racine portant [NoeudArbre.commentaires].
     */
    private fun NodeTree.withComments(comments: List<TokenRaw>): NodeTree {
        return NodeTree(
            kind = kind,
            start = start,
            end = end,
            startTokens = startTokens,
            endTokens = endTokens,
            messageError = messageError,
            children = children,
            tokensPropres = tokensPropres,
            textCanonique = textCanonique,
            comments = comments,
        )
    }

    /**
     * Dépile jusqu'au marqueur fermé (identité d'objet). Les éventuels nœuds
     * ouverts intermédiaires (déséquilibre — jamais observé) sont rattachés
     * au nœud fermé plutôt que perdus.
     *
     * @param pile la pile des nœuds ouverts ;
     * @param ferme le marqueur dont on traite la fermeture ;
     * @return le nœud dépilé correspondant, ou `null` si aucun nœud ouvert ne
     * correspond (fermeture orpheline — ignorée, jamais observé).
     */
    private fun depilerJusqua(
        stack: ArrayDeque<NodeEnConstruction>,
        closed: SyntaxTreeBuilder.Production,
    ): NodeEnConstruction? {
        val responses = ArrayDeque<NodeEnConstruction>()
        var found: NodeEnConstruction? = null
        while (stack.isNotEmpty()) {
            val top = stack.removeLast()
            if (top.kind == closed.getNodeType() &&
                top.start == closed.getStartOffset() &&
                top.startTokens == closed.getStartTokenIndex()
            ) {
                found = top
                break
            }
            responses.addLast(top)
        }
        // Les intermédiaires (jamais observé) deviennent enfants du fermé.
        while (responses.isNotEmpty()) {
            found?.children?.add(responses.removeLast())
        }
        return found
    }
}

/**
 * Nœud en cours de reconstruction (phase mutable, interne à [ArbreSyntaxique]).
 *
 * @property genre le genre du nœud dans le vocabulaire du compilateur
 * (`KtNodeTypes`, vendored) ;
 * @property debut l'offset (inclus) de début du nœud dans le source ;
 * @property fin l'offset (exclu) de fin du nœud dans le source ;
 * @property debutJetons l'indice (inclus) du premier jeton du nœud ;
 * @property finJetons l'indice (exclu) du dernier jeton du nœud ;
 * @property messageErreur le message d'erreur porté par un nœud
 * `ERROR_ELEMENT` (null pour un nœud sain).
 */
private class NodeEnConstruction(
    val kind: SyntaxElementType,
    val start: Int,
    val end: Int,
    val startTokens: Int,
    val endTokens: Int,
    val messageError: String?,
) {
    val children: MutableList<NodeEnConstruction> = mutableListOf()

    /**
     * Fige ce nœud et sa descendance en [NoeudArbre] immuable, en calculant
     * au passage les jetons propres et le texte canonique.
     *
     * @param jetons la séquence de jetons du lexeur (source de vérité des
     * positions) ;
     * @param blancs les genres de jetons considérés comme blancs ;
     * @param commentaires les genres de jetons considérés comme commentaires ;
     * @return le nœud immuable figé, avec ses enfants figés (ordre du
     * document).
     */
    fun figer(
        tokens: TokenList,
        blancs: Set<SyntaxElementType>,
        comments: Set<SyntaxElementType>,
    ): NodeTree {
        val childrenFiges = children.map { it.figer(tokens, blancs, comments) }

        // Jetons PROPRES au nœud : indices de [debutJetons, finJetons) hors
        // des plages couvertes par les enfants (les enfants sont en ordre du
        // document), blancs et commentaires exclus.
        val tokensPropres = mutableListOf<TokenRaw>()
        var indexChild = 0
        for (i in startTokens until endTokens) {
            while (indexChild < childrenFiges.size && childrenFiges[indexChild].endTokens <= i) {
                indexChild++
            }
            val couvert = indexChild < childrenFiges.size && childrenFiges[indexChild].startTokens <= i
            if (couvert) continue
            addTokenSiSignificatif(tokens, i, blancs, comments, tokensPropres)
        }

        // Texte canonique : TOUS les jetons de la plage (enfants compris),
        // blancs et commentaires exclus, dans l'ordre — c'est la forme écrite
        // sans trivia (noms qualifiés, noms d'annotations).
        val canonique = StringBuilder()
        for (i in startTokens until endTokens) {
            val kind = tokens.getTokenType(i) ?: continue
            if (blancs.contains(kind) || comments.contains(kind)) continue
            canonique.append(tokens.getTokenText(i))
        }

        return NodeTree(
            kind = kind,
            start = start,
            end = end,
            startTokens = startTokens,
            endTokens = endTokens,
            messageError = messageError,
            children = childrenFiges,
            tokensPropres = tokensPropres,
            textCanonique = canonique.toString(),
        )
    }

    /**
     * Ajoute à [cible] le jeton d'indice [i] s'il est significatif (ni blanc
     * ni commentaire).
     */
    private fun addTokenSiSignificatif(
        tokens: TokenList,
        i: Int,
        blancs: Set<SyntaxElementType>,
        comments: Set<SyntaxElementType>,
        target: MutableList<TokenRaw>,
    ) {
        val kind = tokens.getTokenType(i) ?: return
        if (blancs.contains(kind) || comments.contains(kind)) return
        val text = tokens.getTokenText(i) ?: return
        target.add(
            TokenRaw(
                kind = kind,
                text = text.toString(),
                start = tokens.getTokenStart(i),
                end = tokens.getTokenEnd(i),
            ),
        )
    }
}

/**
 * Nœud immuable de l'arbre syntaxique reconstruit (interne au module — la
 * façade publique `Kt*` l'enveloppe).
 *
 * @property genre le genre du nœud dans le vocabulaire du compilateur
 * (identité d'objet avec les constantes `KtNodeTypes`/`KtTokens` vendored) ;
 * @property debut l'offset (inclus) de début du nœud dans le source ;
 * @property fin l'offset (exclu) de fin du nœud dans le source ;
 * @property debutJetons l'indice (inclus) du premier jeton du nœud ;
 * @property finJetons l'indice (exclu) du dernier jeton du nœud ;
 * @property messageErreur le message d'erreur porté par un nœud
 * `ERROR_ELEMENT` (null pour un nœud sain) — c'est la matière première des
 * diagnostics de syntaxe (fiche 049, étage 1) ;
 * @property enfants les enfants directs du nœud, en ordre du document ;
 * @property jetonsPropres les jetons significatifs situés DIRECTEMENT dans
 * la plage du nœud (hors plages des enfants), blancs et commentaires exclus ;
 * @property texteCanonique le texte écrit du nœud sans trivia (tous les
 * jetons de la plage, enfants compris, blancs et commentaires exclus) ;
 * @property commentaires les jetons de COMMENTAIRE du document — portés par
 * la RACINE uniquement (vague 1b : KDoc du survol, pliage), vide pour tout
 * autre nœud ; les commentaires sont des trivia hors productions.
 */
internal class NodeTree(
    internal val kind: SyntaxElementType,
    internal val start: Int,
    internal val end: Int,
    internal val startTokens: Int,
    internal val endTokens: Int,
    internal val messageError: String?,
    internal val children: List<NodeTree>,
    internal val tokensPropres: List<TokenRaw>,
    internal val textCanonique: String,
    internal val comments: List<TokenRaw> = emptyList(),
)

/**
 * Un jeton significatif directement rattaché à un nœud (blancs et
 * commentaires exclus).
 *
 * @property genre le genre du jeton (identité d'objet avec les constantes
 * `KtTokens` vendored — par ex. `KtTokens.IDENTIFIER`) ;
 * @property texte le texte exact du jeton dans le source ;
 * @property debut l'offset (inclus) du début du jeton dans le source ;
 * @property fin l'offset (exclu) de la fin du jeton dans le source.
 */
internal class TokenRaw(
    internal val kind: SyntaxElementType,
    internal val text: String,
    internal val start: Int,
    internal val end: Int,
)
