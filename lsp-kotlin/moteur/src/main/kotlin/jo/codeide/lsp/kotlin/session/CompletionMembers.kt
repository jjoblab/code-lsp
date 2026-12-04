// CodeIDE — complétion MEMBRE (module :kotlin, étage 2 vague 2a — le GERME
// requis par la fiche 022 du cahier ; vague 2b — fiche 046 : les récepteurs
// de BIBLIOTHÈQUE (vue JVM), les SMART CASTS positionnels et les ATTENTES
// de lambda type le récepteur ; étage 3 vague 3a — ADR 0113 : le régime
// MEMBRE du pipeline, propositions DÉTAILLÉES — natures et types de
// présentation). Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.Couches
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.StackThis
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le régime MEMBRE du pipeline (étage 3 — ADR 0113) : les membres d'un
 * récepteur TYPÉ après le point (fiche 022 — `copy` proposé après `p.` ;
 * fiche 046 — récepteurs de bibliothèque par la vue JVM, smart cast
 * positionnel, attente de lambda ; fiches 044/040 — les membres HÉRITÉS de
 * la clôture, `this.` dans une Activity propose `layoutInflater` ; fiche
 * 045 — champ et méthode le long de la chaîne de supertypes, avec nature
 * et type de présentation).
 *
 * Le régime est CONSERVATEUR : un point dont le récepteur n'est pas typable
 * (classpath illisible, littéral hors famille, non typable) rend une liste
 * VIDE honnête — jamais une invention (D3). La liste n'est PAS filtrée par
 * préfixe : le re-filtrage local par frappe est la frontière RPC de l'hôte
 * (ADR 0113/0118 — le serveur envoie la liste et son classement).
 */
internal object CompletionMembers {

    /**
     * Collecte les propositions du régime MEMBRE au point.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région porteuse ;
     * @param deplacement l'offset du caret (juste après le point) ;
     * @return les propositions détaillées du récepteur typé ; liste vide
     * sans récepteur typable — jamais d'exception.
     */
    internal fun collect(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        move: Int,
    ): List<ProposalKotlin> {
        // Le récepteur : la PLUS PROFONDE expression qualifiée couvrant le
        // point (le caret vit juste après le point du sélecteur).
        val qualifiee = receiverQualifie(tree.node, move) ?: return emptyList()
        val receiver = qualifiee.children.firstOrNull() ?: return emptyList()

        // La PILE DES THIS au caret (vague 2c — fiches 028/040 : `this.`
        // type la couche profonde, les membres implicites hérités
        // `layoutInflater` type le récepteur, les lambdas d'application
        // portent le leur).
        val stack = Couches.aPosition(tree, univers, link, move)
        val typeReceiver = TypingBound.typeOfLexpression(receiver, univers, link, stack)
            ?: return emptyList()
        val proposals = univers.proposalsMembersDetaillees(typeReceiver).map {
            ProposalKotlin(label = it.name, nature = it.nature, detail = it.detail)
        }.toMutableList()

        // CHANTIER C (parité Android Studio — complétion postfixe) : les
        // POSTFIXES usuels se proposent avec leur SNIPPET de
        // transformation (`x.le|` → item `let` insérant `let { $0 }`) —
        // le point est déjà tapé, l'item complète le sélecteur. Les
        // mots-clés de contrôle (`if`, `for`) ne sont pas des membres :
        // ils se proposent UNIQUEMENT en postfixe ici.
        val prefix = prefixAuPoint(tree.node, move)
        for ((name, snippet, detail) in POSTFIXES) {
            if (prefix.isNotEmpty() && !name.startsWith(prefix)) continue
            if (proposals.any { it.label == name }) continue
            proposals.add(
                ProposalKotlin(
                    label = name,
                    nature = NatureProposalKotlin.FUNCTION,
                    detail = detail,
                    textInsertion = snippet,
                ),
            )
        }
        // CHANTIER I — les postfixes DE CONTRÔLE : le snippet réécrit
        // toute l'expression (`valeur.if|` → `if (valeur) { $0 }`), la
        // plage de remplacement couvre l'expression qualifiée ENTIÈRE
        // (le récepteur + le point + le préfixe tapé — l'hôte rend un
        // TextEdit LSP unique). Le texte du récepteur est repris TEL
        // QUEL dans le snippet.
        val textReceiver = tree.source.substring(qualifiee.start, receiver.end)
        for ((name, snippet, detail) in POSTFIXES_CONTROL) {
            if (prefix.isNotEmpty() && !name.startsWith(prefix)) continue
            if (proposals.any { it.label == name }) continue
            proposals.add(
                ProposalKotlin(
                    label = name,
                    nature = NatureProposalKotlin.WORD_KEY,
                    detail = detail,
                    textInsertion = snippet.replace("recepteur", textReceiver),
                    rangeReplacement = RangeText(start = qualifiee.start, end = move),
                ),
            )
        }
        return proposals
    }

    /** Le préfixe FRAPPÉ au caret (l'identifiant en cours, tronqué au caret). */
    private fun prefixAuPoint(root: NodeTree, move: Int): String {
        var found: String = ""
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.REFERENCE_EXPRESSION) {
                val cut = (move - node.start).coerceIn(0, node.textCanonique.length)
                if (cut > found.length) found = node.textCanonique.take(cut)
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /**
     * Les POSTFIXES usuels (chantier C — miroir des postfix templates
     * Kotlin de l'IDE, périmètre borné aux quatre familles quotidiennes)
     * : label, snippet inséré (position LSP — `$0` le caret final), détail.
     */
    private val POSTFIXES: List<Triple<String, String, String>> = listOf(
        Triple("let", "let { ${'$'}0 }", "postfix — scope let { it }"),
        Triple("also", "also { ${'$'}0 }", "postfix — scope also { it }"),
        Triple("apply", "apply { ${'$'}0 }", "postfix — scope apply { this }"),
        Triple("run", "run { ${'$'}0 }", "postfix — scope run { this }"),
    )

    /**
     * Les POSTFIXES DE CONTRÔLE (chantier I — miroir des postfix
     * templates `if`/`for`/`while` de l'IDE) : ils RÉÉCRIVENT toute
     * l'expression réceptrice (`valeur.if|` → `if (valeur) { }`) — le
     * snippet est le CORPS complet, la plage de remplacement couvre
     * l'expression qualifiée ENTIÈRE (du début du récepteur au caret).
     */
    private val POSTFIXES_CONTROL: List<Triple<String, String, String>> = listOf(
        Triple("if", "if (recepteur) { ${'$'}0 }", "postfix — if (recepteur) { }"),
        Triple("for", "for (element in recepteur) { ${'$'}0 }", "postfix — for (element in recepteur) { }"),
        Triple("while", "while (recepteur) { ${'$'}0 }", "postfix — while (recepteur) { }"),
    )

    /**
     * La plus profonde expression qualifiée (point ou accès sûr) dont la
     * plage couvre le point AVANT le caret (le caret vit juste après le
     * point du sélecteur).
     *
     * @param racine la racine de l'arbre du document ;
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
}
