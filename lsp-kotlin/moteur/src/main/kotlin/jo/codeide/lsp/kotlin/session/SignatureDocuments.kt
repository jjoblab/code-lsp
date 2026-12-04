// CodeIDE — aide à la signature d'un document Kotlin (module :kotlin, étage
// 6 vague 6d). Code NEUF jjoblab (contrat : fiches 051 et 018 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ — l'aide à la signature S1 : l'appel
// englobant le plus profond, les candidates projet ET classpath, l'arité
// compatible, le paramètre actif, la KDoc qui accompagne).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.AideSignatureKotlin
import jo.codeide.lsp.kotlin.api.SignatureKotlin
import jo.codeide.lsp.kotlin.documentation.DocumentationKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtClass
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration
import jo.codeide.lsp.kotlin.parse.kt.KtFunction
import jo.codeide.lsp.kotlin.parse.kt.KtObject
import jo.codeide.lsp.kotlin.resolve.CallableProject
import jo.codeide.lsp.kotlin.resolve.DescriptorsJvm
import jo.codeide.lsp.kotlin.resolve.Couches
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.MemberChainJvm
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Calcul de l'AIDE À LA SIGNATURE (pur — consulte les documents ouverts et
 * le snapshot du scan, appelé sous verrou de lecture).
 *
 * ## L'appel englobant (fiche 051)
 *
 * Le caret désigne une place dans une liste d'arguments : la chaîne des
 * appels ANCESTRES se parcourt du PLUS PROFOND au plus externe — le
 * premier qui porte des candidates gagne (l'appel niché prime). Un caret
 * HORS liste (avant la parenthèse, après l'appel FERMÉ) ne désigne rien :
 * silence (D3).
 *
 * ## Le paramètre actif (fiche 051)
 *
 * Zéro après la parenthèse ouvrante, +1 après chaque virgule (le compte
 * des arguments ÉCRITS avant le caret) ; un lambda FINAL en position
 * compte pour l'argument SUIVANT (le caret dans le littéral désigne la
 * place après les arguments de la liste).
 *
 * ## Les candidates (fiches 051/018)
 *
 * Le MEMBRE VIF de la classe englobante d'abord (le membre ombrage), puis
 * les FONCTIONS du projet (surcharges comprises — la signature ACTIVE est
 * l'arité compatible : assez de paramètres pour servir la place du caret,
 * les défauts élargissant l'arité légale), le CONSTRUCTEUR PRIMAIRE, puis
 * le CLASSPATH (appelables de premier niveau par l'index réel). Un appel
 * QUALIFIÉ (`v.setText(…)`) résout par le type du RÉCEPTEUR : la méthode
 * JVM de la vue (le bytecode ne nomme pas ses paramètres — types seuls).
 *
 * ## La KDoc des candidates (fiche 018)
 *
 * La candidate du document COURANT porte la KDoc de son arbre VIF ; une
 * candidate d'un fichier tiers OUVERT porte celle de l'arbre VIVANT (le
 * disque périmé n'est jamais consulté) ; une candidate d'un fichier FERMÉ
 * porte celle du PORT (lecture bornée au scan) ; la candidate du
 * CLASSPATH reste MUETTE (le bytecode ne porte pas de documentation, D3).
 */
internal object SignatureDocuments {

    /**
     * Rend l'aide à la signature au point demandé.
     *
     * @param cible le document ouvert visé ;
     * @param autres les autres documents ouverts (arbres VIVANTS) ;
     * @param scan le snapshot du scan publié (`null` sans rafraîchissement) ;
     * @param deplacement l'offset du caret ;
     * @param univers l'univers des preuves (modèle + index + vue JVM) ;
     * @return l'aide ; `null` hors appel ou sans candidate (silence D3).
     */
    internal fun signature(
        target: DocumentOpened,
        others: List<Pair<String, DocumentOpened>>,
        scan: ScanSources?,
        move: Int,
        univers: UniversPreuves?,
    ): AideSignatureKotlin? {
        // La chaîne des ancêtres du caret, du plus profond à la racine :
        // les APPELS s'y lisent dans l'ordre de priorité (le niché gagne).
        val chain = chainAncestors(target.tree.node, move).asReversed()
        for (node in chain) {
            if (node.kind != KtNodeTypes.CALL_EXPRESSION) continue
            val activeParam = parameterActive(node, move) ?: continue
            val candidates = candidates(target, others, scan, node, univers) ?: continue
            if (candidates.isEmpty()) continue
            val active = candidates.indexOfFirst { it.parameters.size > activeParam }.takeIf { it >= 0 } ?: 0
            return AideSignatureKotlin(
                signatures = candidates,
                signatureActive = active,
                parameterActive = activeParam,
            )
        }
        return null
    }

    // ------------------------------------------------------------------
    // La place du caret dans la liste d'arguments.
    // ------------------------------------------------------------------

    /**
     * Le paramètre ACTIF de l'appel au point demandé.
     *
     * @param appel le nœud `CALL_EXPRESSION` ;
     * @param deplacement l'offset du caret ;
     * @return l'index du paramètre actif ; `null` si le caret est HORS de
     * la liste (avant la parenthèse, après l'appel fermé).
     */
    private fun parameterActive(call: NodeTree, move: Int): Int? {
        val list = call.children.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST } ?: return null
        val callee = call.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
        val endCallee = callee?.end ?: call.start
        val lambda = call.children.firstOrNull { it.kind == KtNodeTypes.LAMBDA_ARGUMENT }
        // La liste est OUVERTE en (finCallee, fin) — le caret sur la
        // parenthèse fermante désigne ENCORE la dernière place, le caret
        // APRÈS l'appel fermé ne désigne plus rien (fiche 051 : silence).
        val inList = move > endCallee && move < list.end
        val inLambda = lambda != null && move >= lambda.start && move < lambda.end
        if (!inList && !inLambda) return null
        val arguments = list.children.filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }
        return if (inLambda && !inList) {
            // Le lambda FINAL compte pour l'argument SUIVANT : la place
            // active est celle d'après les arguments de la liste.
            arguments.size
        } else {
            arguments.count { it.end <= move }
        }
    }

    // ------------------------------------------------------------------
    // Les candidates de l'appel.
    // ------------------------------------------------------------------

    /**
     * Les candidates de l'appel : QUALIFIÉ (le sélecteur d'un récepteur
     * typé — la méthode JVM ou le membre projet du récepteur) ou NU (le
     * membre vif de la classe englobante, la fonction du projet, le
     * constructeur primaire, l'appelable de premier niveau du classpath).
     */
    private fun candidates(
        target: DocumentOpened,
        others: List<Pair<String, DocumentOpened>>,
        scan: ScanSources?,
        call: NodeTree,
        univers: UniversPreuves?,
    ): List<SignatureKotlin>? {
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return null
        if (univers == null) return null

        // Un appel QUALIFIÉ : le sélecteur d'une expression qualifiée — le
        // RÉCEPTEUR marche (son type porte la candidate).
        val qualifie = qualifieeCouvrante(target.tree.node, call)
        if (qualifie != null) {
            candidatesQualifies(target, call, name, qualifie, univers)?.let { return it }
        }

        // Le MEMBRE VIF de la classe englobante (le membre ombrage le
        // premier niveau — `ranger()` dans sa classe).
        membersEnglobants(target, univers, call, name)?.let { return it }

        // Les FONCTIONS du projet (surcharges comprises).
        val functions = univers.model.callables(name, univers.pkg)
        if (functions.isNotEmpty()) {
            return functions.map { callable ->
                SignatureKotlin(
                    label = labelProject(name, callable.parameters.map(::renderedParameter), callable.typeResultNomme),
                    parameters = callable.parameters.map(::renderedParameter),
                    documentation = kdocCandidate(target, others, scan, callable.name, callable.uri, callable.isFunction),
                )
            }
        }

        // Le CONSTRUCTEUR PRIMAIRE d'une classe du projet.
        val type = univers.typeProjectEcrit(name)
        if (type != null && type.parametersPrimaire.isNotEmpty()) {
            val parameters = type.parametersPrimaire.map(::renderedParameter)
            return listOf(
                SignatureKotlin(
                    label = labelProject(name, parameters, null),
                    parameters = parameters,
                    documentation = null,
                ),
            )
        }
        if (type != null) {
            val parameters = type.parametersPrimaire.map(::renderedParameter)
            return listOf(
                SignatureKotlin(label = labelProject(name, parameters, null), parameters = parameters, documentation = null),
            )
        }

        // Les APPELABLES de premier niveau du CLASSPATH (index réel — le
        // stdlib `listOf` ; la documentation reste MUETTE, bytecode D3).
        // La visibilité suit la PORTÉE Kotlin : le paquet du document,
        // les paquets IMPORTÉS par le document (`androidx.compose
        // .material3.Text` — l'import écrit rend l'appelable visible,
        // miroir du comportement IDE) et les paquets par défaut.
        val visible = pkgsVisible(target, univers)
        val top = univers.index?.topPerName(name)
            ?.filter { it.pkg in visible }
            .orEmpty()
        if (top.isNotEmpty()) {
            return top.map { callable ->
                val parameters = callable.parameters.map { parameter ->
                    when {
                        parameter.name != null && parameter.type != null -> "${parameter.name}: ${parameter.type}"
                        parameter.type != null -> parameter.type
                        else -> parameter.name.orEmpty()
                    }
                }
                SignatureKotlin(
                    label = labelProject(name, parameters, callable.typeResult),
                    parameters = parameters,
                    documentation = null,
                )
            }
        }
        return null
    }

    /**
     * Les candidates d'un appel QUALIFIÉ : le type du RÉCEPTEUR porte la
     * candidate — projet (la clôture d'héritage) ou bibliothèque (la vue
     * JVM, descripteurs seuls).
     */
    private fun candidatesQualifies(
        target: DocumentOpened,
        call: NodeTree,
        name: String,
        qualifie: NodeTree,
        univers: UniversPreuves,
    ): List<SignatureKotlin>? {
        val receiver = qualifie.children.firstOrNull() ?: return null
        if (receiver.end > call.start) return null
        val region = regionContenant(target.tree.node, call.start)
        val link = MarcheTypee.Link(tree = target.tree, univers = univers, region = region)
        val stack = Couches.aPosition(target.tree, univers, link, call.start)
        val type = TypingBound.typeOfLexpression(receiver, univers, link, stack) ?: return null
        return when (type) {
            is TypeValue.Project -> {
                // Le membre DÉCLARÉ du type du projet (les paramètres y
                // sont portés) ; un membre seulement HÉRITÉ (clôture sans
                // paramètres lisibles) reste muet — jamais une signature
                // inventée (D3).
                val member = type.type.member(name) ?: return null
                if (member.kind != jo.codeide.lsp.kotlin.resolve.KindMemberProject.FUNCTION) return null
                val parameters = member.parameters.map(::renderedParameter)
                listOf(
                    SignatureKotlin(
                        label = labelProject(name, parameters, member.typeResultNomme),
                        parameters = parameters,
                        documentation = kdocOfDocument(target, name),
                    ),
                )
            }
            is TypeValue.Jvm -> {
                val view = univers.viewJvm ?: return null
                val chain = view.memberChain(univers.mapeJvm(type.fqcn), name) ?: return null
                // Le rendu EXACT depuis les descripteurs BRUTS du
                // PROPRIÉTAIRE DÉCLARANT : le `V` du void s'y rend
                // `Unit` (fiche 018 : `setText(CharSequence): Unit`) —
                // le dépouillement standard muet le void, la signature
                // ne se tait jamais sur lui.
                val methods = view.membersDeclares(chain.owner)
                    ?.members
                    ?.filter { !it.isField && it.name == name }
                    .orEmpty()
                if (methods.isNotEmpty()) {
                    return methods.map { method ->
                        val parameters = method.parameters().orEmpty().map(::nameSimple)
                        val result = resultJvm(method.descriptor)
                        SignatureKotlin(
                            label = "$name(${parameters.joinToString(", ")})" +
                                (result?.let { ": $it" } ?: ""),
                            parameters = parameters,
                            documentation = null,
                        )
                    }
                }
                listOf(renderedJvm(chain, name))
            }
        }
    }

    /**
     * Le RETOUR d'un descripteur de méthode : `V` (void) se rend `Unit`
     * (fiche 018), un type d'objet son nom simple, un TABLEAU reste muet
     * (D3 — jamais un type inventé).
     */
    private fun resultJvm(descriptor: String): String? {
        val closing = descriptor.indexOf(')')
        if (closing < 0) return null
        return when (val reste = descriptor.substring(closing + 1)) {
            "V" -> "Unit"
            "" -> null
            else -> DescriptorsJvm.typeNu(reste)?.let(::nameSimple)
        }
    }

    /** Le rendu d'une méthode JVM : types SEULS (le bytecode ne nomme pas). */
    private fun renderedJvm(chain: MemberChainJvm, name: String): SignatureKotlin {
        val first = chain.signatures.firstOrNull() ?: return SignatureKotlin(name, emptyList(), null)
        val parameters = first.parameters.orEmpty().map(::nameSimple)
        val result = first.result?.let(::nameSimple)
        val label = "$name(${parameters.joinToString(", ")})" + (result?.let { ": $it" } ?: "")
        return SignatureKotlin(label = label, parameters = parameters, documentation = null)
    }

    /**
     * Les MEMBRES VIFS de la classe englobante de l'appel : la classe (ou
     * l'objet) la plus proche dans la chaîne des ancêtres porte le membre
     * du nom — le membre ombrage le premier niveau.
     */
    private fun membersEnglobants(
        target: DocumentOpened,
        univers: UniversPreuves,
        call: NodeTree,
        name: String,
    ): List<SignatureKotlin>? {
        val englobante = chainAncestors(target.tree.node, call.start)
            .lastOrNull { it.kind == KtNodeTypes.CLASS || it.kind == KtNodeTypes.OBJECT_DECLARATION }
            ?: return null
        val nameClass = englobante.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text ?: return null
        val type = univers.typeProjectEcrit(nameClass) ?: return null
        val members = type.members.filter { it.name == name && it.kind == jo.codeide.lsp.kotlin.resolve.KindMemberProject.FUNCTION }
        if (members.isEmpty()) return null
        return members.map { member ->
            val parameters = member.parameters.map(::renderedParameter)
            SignatureKotlin(
                label = labelProject(name, parameters, member.typeResultNomme),
                parameters = parameters,
                documentation = kdocMemberEnglobant(target, name),
            )
        }
    }

    // ------------------------------------------------------------------
    // Les rendus.
    // ------------------------------------------------------------------

    /** L'étiquette d'une candidate du projet : `nom(params): Retour?`. */
    private fun labelProject(name: String, parameters: List<String>, result: String?): String =
        "$name(${parameters.joinToString(", ")})" + (result?.let { ": $it" } ?: "")

    /** Le rendu d'un paramètre du projet : `nom: Type` (le type écrit seul sinon). */
    private fun renderedParameter(parameter: jo.codeide.lsp.kotlin.resolve.ParameterProject): String = when {
        parameter.name != null && parameter.typeEcrit != null -> "${parameter.name}: ${parameter.typeEcrit}"
        parameter.typeEcrit != null -> parameter.typeEcrit
        parameter.name != null -> parameter.name
        else -> ""
    }

    /** Le nom SIMPLE d'un FQCN (`java.lang.CharSequence` → `CharSequence`). */
    private fun nameSimple(fqcn: String): String =
        fqcn.substringAfterLast('.').substringAfterLast('$')

    // ------------------------------------------------------------------
    // La visibilité des appelables du classpath.
    // ------------------------------------------------------------------

    /**
     * Les PAQUETS VISIBLES du document pour un appelable de premier
     * niveau du classpath : le paquet du document, les paquets IMPORTÉS
     * (directs et jokers — `import androidx.compose.material3.Text`
     * rend `androidx.compose.material3` visible, `import java.util.*`
     * rend `java.util` visible) et les paquets importés PAR DÉFAUT de la
     * spécification Kotlin.
     *
     * @param cible le document ouvert visé (ses directives d'import) ;
     * @param univers l'univers des preuves (le paquet du document) ;
     * @return l'ensemble des paquets où un appelable est visible.
     */
    private fun pkgsVisible(target: DocumentOpened, univers: UniversPreuves): Set<String> {
        val visible = HashSet<String>(UniversPreuves.PKGS_DEFAUT)
        visible.add(univers.pkg)
        for (directive in target.tree.imports()) {
            val path = directive.nameQualifie() ?: continue
            if (directive.isJoker()) {
                // `import androidx.compose.material3.*` : le PAQUET est
                // visible tout entier.
                visible.add(path)
            } else {
                // `import androidx.compose.material3.Text` : le paquet
                // PORTEUR (le chemin moins la feuille) devient visible
                // pour SES appelables — la feuille peut être une fonction
                // top-level (`Text`), pas seulement un type.
                visible.add(path.substringBeforeLast('.', ""))
            }
        }
        return visible
    }

    // ------------------------------------------------------------------
    // La KDoc des candidates (fiche 018).
    // ------------------------------------------------------------------

    /**
     * La KDoc d'une candidate du projet : le document COURANT par son
     * arbre VIF, un fichier tiers OUVERT par son arbre VIVANT (le disque
     * périmé n'est jamais consulté), un fichier FERMÉ par le PORT (la KDoc
     * du scan).
     */
    private fun kdocCandidate(
        target: DocumentOpened,
        others: List<Pair<String, DocumentOpened>>,
        scan: ScanSources?,
        name: String,
        uri: String,
        isFunction: Boolean,
    ): String? {
        if (!isFunction) return null
        // Le document COURANT (l'URI vide de sa contribution).
        if (uri.isEmpty()) return kdocOfDocument(target, name)
        // Un fichier tiers OUVERT : l'arbre VIVANT évince le disque
        // périmé (fiche 018 — la KDoc vient de l'arbre vif).
        val tiers = others.firstOrNull { (uriDocument, _) -> uriDocument == uri }
        if (tiers != null) return kdocOfDocument(tiers.second, name)
        // Un fichier FERMÉ : la KDoc du PORT (lecture bornée au scan).
        return scan?.declaration(name)?.documentation
    }

    /** La KDoc d'une FONCTION NOMMÉE d'un arbre VIVANT (la plus proche). */
    private fun kdocOfDocument(document: DocumentOpened, name: String): String? {
        val declaration = HoverDocuments.declarationsRecursives(document.tree)
            .filterIsInstance<KtFunction>()
            .firstOrNull { it.name() == name }
            ?: return null
        return DocumentationKotlin.kdocOf(declaration, document.tree.node.comments)
    }

    /**
     * La KDoc du MEMBRE de la classe englobante : la déclaration VIVE de
     * la fonction nommée dans le document courant (la classe la plus
     * proche porte le membre — la KDoc vive de la fiche 018).
     */
    private fun kdocMemberEnglobant(target: DocumentOpened, name: String): String? =
        kdocOfDocument(target, name)

    // ------------------------------------------------------------------
    // La navigation.
    // ------------------------------------------------------------------

    /**
     * La chaîne des ancêtres du point (de la racine au plus profond).
     */
    private fun chainAncestors(root: NodeTree, position: Int): List<NodeTree> {
        val chain = mutableListOf<NodeTree>()
        var current: NodeTree = root
        chain.add(current)
        while (position >= current.start && position < current.end) {
            val child = current.children.firstOrNull {
                it.start <= position && position < it.end
            } ?: break
            chain.add(child)
            current = child
        }
        return chain
    }

    /**
     * L'expression QUALIFIÉE couvrante d'un appel (le sélecteur en
     * DERNIER enfant d'un `DOT_QUALIFIED_EXPRESSION`/
     * `SAFE_ACCESS_EXPRESSION`).
     */
    private fun qualifieeCouvrante(root: NodeTree, call: NodeTree): NodeTree? {
        val chain = chainAncestors(root, call.start)
        val index = chain.indexOf(call)
        if (index <= 0) return null
        val parent = chain[index - 1]
        if (parent.kind != KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
            parent.kind != KtNodeTypes.SAFE_ACCESS_EXPRESSION
        ) {
            return null
        }
        if (parent.children.lastOrNull() != call) return null
        return parent
    }

    /**
     * La RÉGION de portée contenant le point (miroir de la marche typée —
     * la fonction englobante dont les locales lient).
     */
    private fun regionContenant(root: NodeTree, position: Int): NodeTree? =
        chainAncestors(root, position).lastOrNull { it.kind == KtNodeTypes.FUN }
}
