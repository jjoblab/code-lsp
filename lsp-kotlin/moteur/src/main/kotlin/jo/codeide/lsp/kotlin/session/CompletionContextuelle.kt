// CodeIDE — complétion CONTEXTUELLE v1 (module :kotlin, étage 3 vague 3b —
// ADR 0113 : reprise en parité des trois contextes du moteur Java 1.16.0,
// ADR 0228 ancien) : arguments NOMMÉS d'un appel résolu, CONSTANTES d'enum
// des branches d'un `when` à sujet typé, ATTRIBUTS d'une annotation
// résolue — chaque contexte porte sa borne conservatrice D3 (position de
// valeur muette, candidat inconnu : repli honnête sur le régime de nom).
// Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import com.intellij.platform.syntax.SyntaxElementType
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.resolve.KindTypeProject
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.StackThis
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le résultat d'un contexte contextuel : le genre classifié et les
 * propositions EXCLUSIVES du contexte (aucun mot-clé ne suit — le contexte
 * est prouvé, il remplace le régime de nom).
 *
 * @property genre le genre du contexte ;
 * @property propositions les propositions du contexte.
 */
internal class ResultContextual internal constructor(
    internal val kind: KindContextKotlin,
    internal val proposals: List<ProposalKotlin>,
)

/**
 * La complétion contextuelle v1 (fiche 043 — ADR 0113/0228) : trois
 * contextes, chacun PROUVÉ avant d'être servi — la classification se fait
 * sur l'arbre ET la résolution (l'appel se résout, le sujet du `when` se
 * type, l'annotation se résout) ; un contexte non prouvable rend `null` et
 * le pipeline retombe sur le régime de NOM (repli honnête, jamais une
 * invention).
 *
 * Les positions de VALEUR (après `=` d'un argument nommé, dans un littéral
 * en cours de frappe) ne sont PAS des positions de nom : elles rendent
 * `null` (le régime de nom reprend — mots-clés visibles).
 */
internal object CompletionContextuelle {

    /**
     * Les ARGUMENTS NOMMÉS d'un appel résolu (fiche 043) : les paramètres
     * des surcharges du projet non encore fournis en forme nommée, à
     * insertion avec séparateur (`nom = `), le détail portant la signature
     * écrite de l'appelable.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région porteuse ;
     * @param pile la pile des this au caret ;
     * @param deplacement l'offset du caret ;
     * @return le contexte et ses propositions ; `null` hors d'une position
     * de nom d'argument d'un appel résolu.
     */
    internal fun argumentsNommes(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis,
        move: Int,
    ): ResultContextual? {
        // La liste d'arguments d'APPEL couvrant le caret (la plus profonde).
        val (list, call) = listArgumentsCouvrante(tree.node, move, KtNodeTypes.CALL_EXPRESSION)
            ?: return null
        // Position de NOM : le caret n'est pas dans le slot de VALEUR d'un
        // argument nommé (après son `=`).
        if (!isPositionOfName(list, move)) return null

        val fournis = namesFournis(list)
        val prefix = CompletionContexts.prefixAuPoint(tree.node, move)

        // L'appel NU : les surcharges du projet du même nom (le document
        // courant et le scan du même package — l'union des paramètres).
        val nameNu = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        val proposals = mutableListOf<ProposalKotlin>()
        if (nameNu.isNotEmpty()) {
            for (callable in univers.model.callables(nameNu, univers.pkg)) {
                val detail = signatureEcrit(
                    nameNu,
                    callable.parameters.mapNotNull { parameter ->
                        parameter.name?.let { it to parameter.typeEcrit }
                    },
                )
                for (parameter in callable.parameters) {
                    val name = parameter.name ?: continue
                    if (name in fournis) continue
                    if (prefix.isNotEmpty() && !name.startsWith(prefix)) continue
                    proposals.add(
                        ProposalKotlin(
                            label = "$name =",
                            nature = NatureProposalKotlin.PARAMETER,
                            detail = detail,
                            textInsertion = "$name = ",
                        ),
                    )
                }
            }
            if (proposals.isNotEmpty()) {
                return ResultContextual(KindContextKotlin.ARGUMENTS_NOMMES, proposals)
            }
            return null
        }

        // L'appel MEMBRE QUALIFIÉ : le récepteur se type, le membre se lit
        // dans SES déclarations (les paramètres du MEMBRE, pas de la
        // clôture entière).
        val member = memberAppele(tree, call, univers, link, stack, move) ?: return null
        val detail = signatureEcrit(
            member.first,
            member.second.mapNotNull { parameter ->
                parameter.name?.let { it to parameter.typeEcrit }
            },
        )
        for (parameter in member.second) {
            val name = parameter.name ?: continue
            if (name in fournis) continue
            if (prefix.isNotEmpty() && !name.startsWith(prefix)) continue
            proposals.add(
                ProposalKotlin(
                    label = "$name =",
                    nature = NatureProposalKotlin.PARAMETER,
                    detail = detail,
                    textInsertion = "$name = ",
                ),
            )
        }
        if (proposals.isEmpty()) return null
        return ResultContextual(KindContextKotlin.ARGUMENTS_NOMMES, proposals)
    }

    /**
     * Les CONSTANTES d'enum des branches d'un `when` à sujet ENUM TYPÉ
     * (fiche 043) : le contexte est EXCLUSIF — les entrées de l'enum et
     * RIEN d'autre (aucun mot-clé) ; un sujet non enum rend `null` (repli
     * honnête sur le régime de nom).
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région porteuse ;
     * @param pile la pile des this au caret ;
     * @param deplacement l'offset du caret ;
     * @return le contexte et ses propositions ; `null` hors d'une position
     * de condition d'un `when` à sujet enum.
     */
    internal fun constantesEnum(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis,
        move: Int,
    ): ResultContextual? {
        // Le WHEN couvrant le caret, en ZONE DE CONDITION (après le sujet,
        // hors des CORPS de branches).
        val quand = quandCouvrant(tree.node, move) ?: return null
        val sujet = sujetOfQuand(quand) ?: return null
        val typeSujet = TypingBound.typeOfLexpression(sujet, univers, link, stack) ?: return null

        val prefix = CompletionContexts.prefixAuPoint(tree.node, move)
        val proposals = mutableListOf<ProposalKotlin>()
        when (typeSujet) {
            is TypeValue.Project -> {
                if (typeSujet.type.kind != KindTypeProject.ENUM) return null
                for (entry in typeSujet.type.entriesEnum) {
                    if (prefix.isNotEmpty() && !entry.startsWith(prefix)) continue
                    proposals.add(
                        ProposalKotlin(
                            label = entry,
                            nature = NatureProposalKotlin.ENUM,
                            detail = typeSujet.type.nameSimple,
                        ),
                    )
                }
            }
            is TypeValue.Jvm -> {
                // Les constantes d'enum BINAIRES : la superclasse du type
                // est `java.lang.Enum` (le marqueur binaire d'un enum —
                // l'INSTANCE d'un singleton typé par lui-même n'y entre
                // pas) ; les constantes sont les champs STATIQUES typés
                // par l'enum ELLE-MÊME (`Ldemo/Couleur;`) — `name`/
                // `ordinal` (String/Int) n'y entrent pas.
                val declares = univers.viewJvm?.membersDeclares(univers.mapeJvm(typeSujet.fqcn))
                    ?: return null
                if (declares.superFqcn != "java.lang.Enum") return null
                val descriptorEnum = "L${typeSujet.fqcn.replace('.', '/')};"
                for (member in declares.members) {
                    if (!member.isField) continue
                    if (member.descriptor != descriptorEnum) continue
                    if (prefix.isNotEmpty() && !member.name.startsWith(prefix)) continue
                    proposals.add(
                        ProposalKotlin(
                            label = member.name,
                            nature = NatureProposalKotlin.ENUM,
                            detail = typeSujet.fqcn.substringAfterLast('.'),
                        ),
                    )
                }
            }
        }
        if (proposals.isEmpty()) return null
        return ResultContextual(KindContextKotlin.CONSTANTES_ENUM, proposals)
    }

    /**
     * Les ATTRIBUTS d'une annotation RÉSOLUE (fiche 043) : les attributs
     * non encore fournis (forme nommée), à insertion avec séparateur
     * (`level = `), le détail portant le FQCN de l'annotation — le contexte
     * est EXCLUSIF.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param deplacement l'offset du caret ;
     * @return le contexte et ses propositions ; `null` hors d'une position
     * de nom d'argument d'une annotation résolue.
     */
    internal fun attributesAnnotation(
        tree: KtFile,
        univers: UniversPreuves,
        move: Int,
    ): ResultContextual? {
        val (list, entry) = listArgumentsCouvrante(tree.node, move, KtNodeTypes.ANNOTATION_ENTRY)
            ?: return null
        if (!isPositionOfName(list, move)) return null

        // Le nom ÉCRIT de l'annotation (CONSTRUCTOR_CALLEE → référence de
        // type) se résout en classe du classpath.
        val nameEcrit = entry.children
            .firstOrNull { it.kind == KtNodeTypes.CONSTRUCTOR_CALLEE }
            ?.children?.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.textCanonique.orEmpty()
        if (nameEcrit.isEmpty()) return null
        val type = univers.resolveTypeEcrit(nameEcrit) as? TypeValue.Jvm ?: return null
        val declares = univers.viewJvm?.membersDeclares(univers.mapeJvm(type.fqcn)) ?: return null

        // Les attributs d'annotation BINAIRES : les méthodes ABSTRAITES de
        // la classe (0x0401 — les accesseurs des attributs).
        val fournis = namesFournis(list)
        val prefix = CompletionContexts.prefixAuPoint(tree.node, move)
        val proposals = mutableListOf<ProposalKotlin>()
        for (member in declares.members) {
            if (member.isField || !member.isAbstrait) continue
            if (member.name in fournis) continue
            if (prefix.isNotEmpty() && !member.name.startsWith(prefix)) continue
            proposals.add(
                ProposalKotlin(
                    label = "${member.name} =",
                    nature = NatureProposalKotlin.PROPERTY,
                    detail = type.fqcn,
                    textInsertion = "${member.name} = ",
                ),
            )
        }
        if (proposals.isEmpty()) return null
        return ResultContextual(KindContextKotlin.ATTRIBUTES_ANNOTATION, proposals)
    }

    // ------------------------------------------------------------------
    // Structures (les formes de la grammaire officielle).
    // ------------------------------------------------------------------

    /**
     * La plus profonde LISTE D'ARGUMENTS couvrant le caret dont le parent
     * porte le genre attendu (appel ou entrée d'annotation) — le PORTEUR
     * voyage avec la liste (l'arbre ne porte pas de pointeur parent).
     *
     * @param racine la racine de l'arbre ;
     * @param deplacement l'offset du caret ;
     * @param genreParent le genre du porteur (CALL_EXPRESSION ou
     * ANNOTATION_ENTRY) ;
     * @return la liste d'arguments et son porteur ; `null` si aucune ne
     * couvre.
     */
    private fun listArgumentsCouvrante(
        root: NodeTree,
        move: Int,
        kindParent: SyntaxElementType,
    ): Pair<NodeTree, NodeTree>? {
        var found: Pair<NodeTree, NodeTree>? = null
        fun walk(node: NodeTree, parent: NodeTree?) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.VALUE_ARGUMENT_LIST && parent?.kind == kindParent) {
                found = node to parent
            }
            node.children.forEach { walk(it, node) }
        }
        walk(root, null)
        return found
    }

    /**
     * Le caret est-il en POSITION DE NOM dans la liste d'arguments : il ne
     * vit ni dans le SLOT DE VALEUR d'un argument nommé (après son `=` —
     * la valeur s'y frappe, pas un nom), ni DANS une expression de valeur
     * (un littéral en cours de frappe couvre le caret), ni dans le slot de
     * valeur d'un argument nommé TRONQUÉ (nom écrit, valeur absente — le
     * caret le suit immédiatement).
     *
     * @param liste la liste d'arguments ;
     * @param deplacement l'offset du caret ;
     * @return `true` en position de nom.
     */
    private fun isPositionOfName(list: NodeTree, move: Int): Boolean {
        for (argument in list.children) {
            if (argument.kind != KtNodeTypes.VALUE_ARGUMENT) continue
            if (move < argument.start || move > argument.end) continue
            // L'argument COUVRANT le caret.
            val nameEcrit = argument.children.firstOrNull {
                it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME
            }
            if (nameEcrit != null && move > nameEcrit.end) return false
            val value = argument.children.lastOrNull {
                it.kind != KtNodeTypes.VALUE_ARGUMENT_NAME
            }
            if (value != null && value.kind != KtNodeTypes.REFERENCE_EXPRESSION &&
                move > value.start && move <= value.end
            ) {
                return false
            }
        }
        // Le caret ENTRE les arguments : s'il suit IMMÉDIATEMENT un
        // argument nommé TRONQUÉ (nom écrit sans valeur — les ERROR_ELEMENT
        // de plage nulle de la récupération d'erreur ne comptent pas comme
        // valeur), il vit dans son slot de valeur.
        val previous = list.children.lastOrNull {
            it.kind == KtNodeTypes.VALUE_ARGUMENT && it.end <= move
        }
        if (previous != null) {
            val nameEcrit = previous.children.firstOrNull {
                it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME
            }
            val value = previous.children.lastOrNull {
                it.kind != KtNodeTypes.VALUE_ARGUMENT_NAME && it.end > it.start
            }
            if (nameEcrit != null && value == null) return false
        }
        return true
    }

    /** Les noms DÉJÀ FOURNIS en forme nommée dans la liste. */
    private fun namesFournis(list: NodeTree): Set<String> {
        val fournis = mutableSetOf<String>()
        for (argument in list.children) {
            if (argument.kind != KtNodeTypes.VALUE_ARGUMENT) continue
            // Le nom écrit vit dans la production enfant VALUE_ARGUMENT_NAME
            // (sa forme canonique — l'identifiant s'y porte par référence).
            argument.children
                .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME }
                ?.textCanonique
                ?.takeIf { it.isNotEmpty() }
                ?.let { fournis.add(it) }
        }
        return fournis
    }

    /**
     * Le MEMBRE APPELÉ d'un appel QUALIFIÉ (`m.copier(`) : le récepteur se
     * type, le membre se lit dans les DÉCLARATIONS du type (ses paramètres
     * y vivent — un membre hérité du scan sans paramètres relus rend
     * `null`, D3).
     *
     * @return le nom du membre et ses paramètres.
     */
    private fun memberAppele(
        tree: KtFile,
        call: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis,
        move: Int,
    ): Pair<String, List<jo.codeide.lsp.kotlin.resolve.ParameterProject>>? {
        val nameMember = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (nameMember.isEmpty()) return null
        // Le récepteur : le DOT PORTEUR de l'appel (le nœud JUSTE AVANT
        // l'appel dans la chaîne des ancêtres — la chaîne descend de la
        // racine au plus profond, le parent précède).
        val chain = chainAncestors(tree.node, call.start)
        val dot = chain.getOrNull((chain.indexOf(call) - 1).coerceAtLeast(0)) ?: return null
        if (dot.kind != KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
            dot.kind != KtNodeTypes.SAFE_ACCESS_EXPRESSION
        ) {
            return null
        }
        val receiver = dot.children.firstOrNull() ?: return null
        val typeReceiver = TypingBound.typeOfLexpression(receiver, univers, link, stack)
            ?: return null
        if (typeReceiver !is TypeValue.Project) return null
        val member = typeReceiver.type.members.firstOrNull { it.name == nameMember } ?: return null
        return Pair(member.name, member.parameters)
    }

    /**
     * Le `when` couvrant le caret, en ZONE DE CONDITION : après la fin du
     * SUJET (hors des parenthèses du sujet) et hors des CORPS de branches
     * (après la flèche `->`).
     *
     * @param racine la racine de l'arbre ;
     * @param deplacement l'offset du caret ;
     * @return le nœud `when` ; `null` hors de sa zone de condition.
     */
    private fun quandCouvrant(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.WHEN) {
                val sujet = sujetOfQuand(node)
                if (sujet == null || move > sujet.end) found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        val quand = found ?: return null
        // Le caret vit-il dans le CORPS d'une branche (après la flèche) ?
        for (entry in quand.children) {
            if (entry.kind != KtNodeTypes.WHEN_ENTRY) continue
            if (move < entry.start || move > entry.end) continue
            val fleche = entry.tokensPropres.firstOrNull { it.kind == KtTokens.ARROW }
            if (fleche != null && move > fleche.start) return null
        }
        return quand
    }

    /**
     * Le SUJET d'un `when` : la première production enfant qui n'est ni une
     * entrée ni un jeton (l'expression entre les parenthèses).
     */
    private fun sujetOfQuand(quand: NodeTree): NodeTree? =
        quand.children.firstOrNull {
            it.kind != KtNodeTypes.WHEN_ENTRY
        }

    /** La signature ÉCRITE d'un appelable (`creer(nom: String, age: Int)`) — les paramètres SANS nom lus sont écartés (signatures de sources décompilées). */
    private fun signatureEcrit(name: String, parameters: List<Pair<String, String?>>): String {
        val rendered = parameters.map { (nameParameter, type) ->
            if (type == null) nameParameter else "$nameParameter: $type"
        }
        return "$name(${rendered.joinToString(", ")})"
    }

    /** La chaîne des ANCÊTRES d'un nœud (de la racine vers le nœud). */
    private fun chainAncestors(root: NodeTree, position: Int): List<NodeTree> {
        val chain = mutableListOf<NodeTree>()
        var current: NodeTree? = root
        while (current != null && position >= current.start && position <= current.end) {
            chain.add(current)
            current = current.children.firstOrNull { position >= it.start && position <= it.end }
        }
        return chain
    }
}
