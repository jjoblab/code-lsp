// CodeIDE — classification du CONTEXTE de complétion (module :kotlin,
// étage 3 vague 3a — ADR 0113 : le pipeline classe le caret AVANT la
// collecte ; les contextes contextuels v1 — arguments nommés, constantes
// d'enum, attributs d'annotation — arrivent en vague 3b). Code NEUF
// jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le contexte de complétion AU POINT : le genre classifié et les données
 * du régime (le préfixe frappé, le chemin d'import en cours).
 *
 * @property genre le genre du contexte (le régime de collecte) ;
 * @property prefixe le préfixe FRAPPÉ au caret (l'identifiant en cours,
 * tronqué au caret — vide sans identifiant) ;
 * @property cheminImport le chemin TAPÉ d'une directive d'import en
 * édition (`android.wid` — genre [GenreContexteKotlin.IMPORT] seul).
 */
internal class ContextCompletion internal constructor(
    internal val kind: KindContextKotlin,
    internal val prefix: String,
    internal val pathImport: String? = null,
)

/**
 * Le classificateur du caret (étage 3 — ADR 0113) : le genre de contexte
 * se décide sur l'ARBRE SEUL, AVANT toute collecte — chaque genre ouvre
 * son régime et ses bornes conservatrices (un contexte non prouvable
 * retombe sur le régime de NOM, jamais une invention).
 *
 * L'ordre de décision :
 *  1. **IMPORT** — le caret vit dans une directive d'import (le chemin
 *     tapé se coupe au caret) ;
 *  2. **MEMBRE** — le caret vit juste après le point d'un sélecteur
 *     qualifié (le récepteur se typera à la collecte — un récepteur non
 *     typable rend une liste VIDE, D3) ;
 *  3. **NOM** — le reste des positions d'identifiant (le régime de
 *     repli honnête : locales, membres implicites, types, mots-clés).
 *
 * Les genres CONTEXTUELS v1 (arguments nommés, constantes d'enum des
 * branches d'un `when`, attributs d'annotation — fiche 043) se sondent
 * dans le PIPELINE entre le régime membre et le repli de nom : leur
 * classification exige la RÉSOLUTION (appel résolu, sujet enum typé,
 * annotation résolue), pas l'arbre seul — voir `CompletionContextuelle`.
 */
internal object CompletionContexts {

    /** La longueur du mot-clé `import` (le préfixe du chemin tapé). */
    private const val LENGTH_IMPORT: Int = "import".length

    /**
     * Classe le caret du document.
     *
     * @param arbre l'arbre du document ;
     * @param deplacement l'offset du caret ;
     * @return le contexte classifié (jamais `null` — le repli est le
     * régime de NOM à préfixe vide).
     */
    internal fun auPoint(tree: KtFile, move: Int): ContextCompletion {
        // 1. IMPORT : le caret vit dans une directive d'import.
        for (directive in tree.imports()) {
            if (move < directive.range.start || move > directive.range.end) continue
            val path = pathImportTape(tree, directive.range.start, move)
            // Sans point, TOUT le chemin tapé est le préfixe du niveau
            // racine (parent vide) — `import andr|` filtre le niveau 1.
            val prefix = path.substringAfterLast('.')
            return ContextCompletion(
                kind = KindContextKotlin.IMPORT,
                prefix = prefix,
                pathImport = path,
            )
        }

        // 2. MEMBRE : le caret vit après le point du SÉLECTEUR d'une
        // expression qualifiée (la plus profonde couvrant le caret MOINS
        // un — le caret vit juste après le point).
        val prefix = prefixAuPoint(tree.node, move)
        if (isPositionMember(tree.node, move)) {
            return ContextCompletion(kind = KindContextKotlin.MEMBER, prefix = prefix)
        }

        // 3. NOM : le repli honnête.
        return ContextCompletion(kind = KindContextKotlin.NAME, prefix = prefix)
    }

    /**
     * Le chemin TAPÉ d'une directive d'import en édition : le texte brut
     * du début de la directive au caret, moins le mot-clé `import`, tronqué
     * au caret — la forme honnête d'une frappe en cours (`android.wi`).
     *
     * @param arbre l'arbre porteur (la source) ;
     * @param debut le début de la directive ;
     * @param deplacement l'offset du caret ;
     * @return le chemin tapé (`android.wid`) ; vide si rien n'est tapé.
     */
    private fun pathImportTape(tree: KtFile, start: Int, move: Int): String {
        val end = move.coerceAtMost(tree.source.length).coerceAtLeast(start)
        if (end <= start) return ""
        val raw = tree.source.subSequence(start, end).toString()
        val withoutWordKey = raw.removePrefix("import")
        return withoutWordKey.trim().substringBeforeLast(' ').trim(' ', '*')
    }

    /**
     * Le caret est-il en position de MEMBRE : la plus profonde expression
     * qualifiée (point ou accès sûr) couvrant le caret MOINS UN existe et
     * porte un récepteur — la règle du GERME 2a à l'identique (fiche 047 :
     * le caret posé juste après le `R` de `R.layout` complète le
     * récepteur `R` — le classement fin des positions relève de la
     * chaîne, pas du classificateur).
     *
     * @param racine la racine de l'arbre ;
     * @param deplacement l'offset du caret ;
     * @return `true` en position de sélecteur.
     */
    private fun isPositionMember(root: NodeTree, move: Int): Boolean {
        return receiverQualifie(root, move) != null
    }

    /**
     * La plus profonde expression qualifiée (point ou accès sûr) dont la
     * plage couvre le point AVANT le caret (le caret vit juste après le
     * point du sélecteur).
     *
     * @param racine la racine de l'arbre ;
     * @param deplacement l'offset du caret ;
     * @return le nœud qualifié portant le récepteur ; `null` si le point
     * n'est pas dans un sélecteur.
     */
    private fun receiverQualifie(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move - 1 < node.start || move - 1 >= node.end) return
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION ||
                node.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /**
     * Le PRÉFIXE frappé au point : l'identifiant sous le caret (fin
     * comprise — le caret vit juste après les caractères frappés), tronqué
     * à la position du caret ; vide si le caret ne désigne pas un
     * identifiant en cours de frappe.
     */
    internal fun prefixAuPoint(root: NodeTree, move: Int): String {
        var found: String? = null
        fun walk(node: NodeTree) {
            for (token in node.tokensPropres) {
                if (token.kind == KtTokens.IDENTIFIER &&
                    token.start <= move && move <= token.end
                ) {
                    val cut = (move - token.start).coerceIn(0, token.text.length)
                    found = token.text.substring(0, cut)
                }
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found.orEmpty()
    }
}
