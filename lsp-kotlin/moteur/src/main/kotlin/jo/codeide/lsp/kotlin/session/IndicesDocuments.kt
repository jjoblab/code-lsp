// CodeIDE — indices en ligne d'un document Kotlin (module :kotlin, étage 6
// vague 6b). Code NEUF jjoblab (contrat : fiche 015 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ — les trois familles d'indices :
// PARAMETRE aux appels positionnels prouvés, TYPE des déclarations sans
// type écrit, LAMBDA des `it` implicites). L'honnêteté D3 est le cœur :
// sans preuve, AUCUN indice (un appel non résolu, une initialisation
// composée, un suffixe non modélisé, une arité divergente).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KindIndexKotlin
import jo.codeide.lsp.kotlin.api.IndexKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.StackThis
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Calcul des INDICES EN LIGNE d'un document (pur — aucun état, appelé sous
 * verrou de lecture).
 *
 * ## Les trois familles (fiche 015)
 *
 *  - **PARAMETRE** : à un appel dont la candidate est PROUVÉE (fonction du
 *    projet — modèle de symboles), chaque argument POSITIONNEL porte le
 *    nom de son paramètre (ancré sur l'argument, libellé AVANT). Un
 *    argument NOMMÉ (`b = 2`) porte déjà son nom : JAMAIS d'indice. Quand
 *    plusieurs candidates existent, l'indice n'est émis que si elles
 *    s'ACCORDENT sur le nom du paramètre à cet index (surcharges
 *    homonymes divergentes : silence).
 *  - **TYPE** : une déclaration (`val`/`var`) sans type écrit dont
 *    l'initialiseur est d'un type CERTAIN (littéral modélisé,
 *    constructeur du projet) porte son type (ancré sur le NOM). Les
 *    initialiseurs COMPOSÉS (somme d'appels), les RÉFÉRENCES nues et
 *    les suffixes non modélisés (`1u`) restent MUETS.
 *  - **LAMBDA** : un littéral lambda SANS paramètre écrit (`{ println(it) }`)
 *    dont l'attente se prouve à UN paramètre porte le libellé COMPLET
 *    `it: Type` (ancré sur l'accolade ouvrante) ; un littéral À
 *    paramètres écrits sans type (`{ x, y -> … }`) porte un TYPE par nom
 *    — à condition que l'arité ÉGALE l'attente (divergente : AUCUN
 *    indice, un nom déjà typé n'en reçoit pas).
 */
internal object IndicesDocuments {

    /**
     * Rend les indices de la plage demandée.
     *
     * @param document le document ouvert visé ;
     * @param univers l'univers des preuves (modèle + index + vue JVM) ;
     * @param debutPlage l'offset de début de la plage ;
     * @param finPlage l'offset de fin de la plage ;
     * @return les indices en ordre du document, ancres dans la plage ;
     * liste VIDE sans preuve (D3).
     */
    internal fun indices(
        document: DocumentOpened,
        univers: UniversPreuves?,
        startRange: Int,
        endRange: Int,
    ): List<IndexKotlin> {
        val result = mutableListOf<IndexKotlin>()
        val link = univers?.let {
            MarcheTypee.Link(tree = it.tree, univers = it, region = null)
        }
        walk(document.tree.node, univers, link, startRange, endRange, result)
        return result.sortedWith(compareBy({ it.start }, { it.kind.ordinal }))
    }

    /**
     * La marche récursive : collecte les indices des trois familles en
     * ordre du document (les nœuds se visitent en profondeur, l'ordre de
     * collecte suit l'ordre d'écriture).
     */
    private fun walk(
        node: NodeTree,
        univers: UniversPreuves?,
        link: MarcheTypee.Link?,
        startRange: Int,
        endRange: Int,
        result: MutableList<IndexKotlin>,
    ) {
        // Le nœud doit INTERSECTER la plage pour porter des indices (la
        // borne de la fiche : les indices ne sortent JAMAIS de la plage).
        if (node.end <= startRange || node.start >= endRange) return
        when (node.kind) {
            KtNodeTypes.PROPERTY -> {
                indicesProperty(node, univers, link, startRange, endRange, result)
                node.children.forEach { walk(it, univers, link, startRange, endRange, result) }
            }
            KtNodeTypes.CALL_EXPRESSION -> {
                indicesCall(node, univers, startRange, endRange, result)
                node.children.forEach { walk(it, univers, link, startRange, endRange, result) }
            }
            KtNodeTypes.FUNCTION_LITERAL -> {
                indicesLiteral(literal = node, univers, link, startRange, endRange, result)
                node.children.forEach { walk(it, univers, link, startRange, endRange, result) }
            }
            else -> node.children.forEach { walk(it, univers, link, startRange, endRange, result) }
        }
    }

    // ------------------------------------------------------------------
    // Famille TYPE : les déclarations sans type écrit.
    // ------------------------------------------------------------------

    /**
     * Les indices TYPE d'une propriété sans type écrit : l'initialiseur
     * d'un type CERTAIN type la déclaration (ancré sur le NOM).
     */
    private fun indicesProperty(
        property: NodeTree,
        univers: UniversPreuves?,
        link: MarcheTypee.Link?,
        startRange: Int,
        endRange: Int,
        result: MutableList<IndexKotlin>,
    ) {
        if (univers == null || link == null) return
        // Un type ÉCRIT porte déjà l'information : aucun indice.
        if (property.children.any { it.kind == KtNodeTypes.TYPE_REFERENCE }) return
        val name = property.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER } ?: return
        if (name.start < startRange || name.start >= endRange) return
        val initializer = initializerOf(property) ?: return
        val type = typeCertainOf(initializer, univers, link) ?: return
        result.add(
            IndexKotlin(label = type, kind = KindIndexKotlin.TYPE, start = name.start, end = name.start + 1),
        )
    }

    /**
     * L'initialiseur d'une propriété (le dernier enfant expression —
     * miroir de [MarcheTypee] : type écrit, délégue et accesseurs exclus).
     */
    private fun initializerOf(property: NodeTree): NodeTree? {
        return property.children.lastOrNull {
            it.kind != KtNodeTypes.TYPE_REFERENCE &&
                it.kind != KtNodeTypes.MODIFIER_LIST &&
                it.kind != KtNodeTypes.PROPERTY_DELEGATE &&
                it.kind != KtNodeTypes.PROPERTY_ACCESSOR
        }
    }

    /**
     * Le type CERTAIN d'un initialiseur (fiche 015 : « types certains ») :
     * les LITTÉRAUX modélisés (suffixes non modélisés `u`/`U` exclus — le
     * type ne se décide pas), sinon le typage borné (constructeurs du
     * projet). Une expression COMPOSÉE ou une RÉFÉRENCE nue reste `null`
     * (le typage borné ne les décide pas — conservateur par construction).
     *
     * @return le nom SIMPLE du type (`Int`, `Vue`) ; `null` si incertain.
     */
    private fun typeCertainOf(
        initializer: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
    ): String? {
        // Les suffixes non modélisés : l'entier non signé (`1u`) n'a pas de
        // type décidable à cet étage (fiche 015 : « suffixe non modélisé »).
        if (initializer.kind == KtNodeTypes.INTEGER_CONSTANT ||
            initializer.kind == KtNodeTypes.FLOAT_CONSTANT
        ) {
            val text = initializer.textCanonique
            if (text.endsWith("u") || text.endsWith("U")) return null
        }
        return when (val type = TypingBound.typeOfLexpression(initializer, univers, link)) {
            null -> null
            is TypeValue.Project -> type.type.nameSimple
            is TypeValue.Jvm -> nameSimple(type.fqcn)
        }
    }

    /** Le nom SIMPLE d'un FQCN (`kotlin.String` → `String`, `A$B` → `B`). */
    private fun nameSimple(fqcn: String): String =
        fqcn.substringAfterLast('.').substringAfterLast('$')

    // ------------------------------------------------------------------
    // Famille PARAMETRE : les appels positionnels prouvés.
    // ------------------------------------------------------------------

    /**
     * Les indices PARAMETRE d'un appel : chaque argument POSITIONNEL dont
     * le nom du paramètre est PROUVÉ porte son nom (ancré sur l'argument).
     */
    private fun indicesCall(
        call: NodeTree,
        univers: UniversPreuves?,
        startRange: Int,
        endRange: Int,
        result: MutableList<IndexKotlin>,
    ) {
        if (univers == null) return
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return
        val list = call.children
            .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST } ?: return
        val arguments = list.children.filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }
        if (arguments.isEmpty()) return
        // Les candidates du projet (modèle de symboles — document courant,
        // scan des racines) : les paramètres par nom.
        val candidates = univers.model.callables(name, univers.pkg)
        if (candidates.isEmpty()) return
        for ((index, argument) in arguments.withIndex()) {
            // Un argument NOMMÉ porte déjà son nom : JAMAIS d'indice.
            if (argument.children.any { it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME }) continue
            if (argument.start < startRange || argument.start >= endRange) continue
            // Les noms proposés par les candidates à CET index : l'indice
            // n'est émis que si elles s'ACCORDENT (divergence : silence).
            val names = candidates
                .mapNotNull { it.parameters.getOrNull(index)?.name }
                .filter { it.isNotEmpty() }
                .distinct()
            if (names.size != 1) continue
            result.add(
                IndexKotlin(
                    label = names.single(),
                    kind = KindIndexKotlin.PARAMETER,
                    start = argument.start,
                    end = argument.start + 1,
                ),
            )
        }
    }

    // ------------------------------------------------------------------
    // Famille LAMBDA : les `it` implicites et les paramètres non typés.
    // ------------------------------------------------------------------

    /**
     * Les indices d'un littéral lambda : le `it` IMPLICITE (libellé complet
     * `it: Type`, ancre sur l'accolade ouvrante) quand le littéral est SANS
     * paramètre écrit et l'attente à UN paramètre ; sinon un TYPE par
     * paramètre écrit SANS type, à arité ÉGALE seulement.
     */
    private fun indicesLiteral(
        literal: NodeTree,
        univers: UniversPreuves?,
        link: MarcheTypee.Link?,
        startRange: Int,
        endRange: Int,
        result: MutableList<IndexKotlin>,
    ) {
        if (univers == null) return
        val tree = univers.tree
        val listParams = literal.children
            .firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
        if (listParams == null) {
            // `it` implicite : l'attente à UN paramètre seul le prouve
            // (une locale nommée `it` prime — garde TypageBorne).
            if (literal.start < startRange || literal.start >= endRange) return
            val wait = TypingBound.waitLambdaAuPoint(
                tree, literal.start, univers, link, StackThis.VIDE,
            ) ?: return
            if (wait.size != 1) return
            result.add(
                IndexKotlin(
                    label = "it: ${wait.single()}",
                    kind = KindIndexKotlin.LAMBDA,
                    start = literal.start,
                    end = literal.start + 1,
                ),
            )
            return
        }
        // Paramètres EXPLICITES : un TYPE par nom sans type écrit, à arité
        // ÉGALE de l'attente (divergente : AUCUN indice du littéral).
        val params = listParams.children.filter { it.kind == KtNodeTypes.VALUE_PARAMETER }
        if (params.isEmpty()) return
        val wait = TypingBound.waitLambdaAuPoint(
            tree, literal.start, univers, link, StackThis.VIDE,
        ) ?: return
        if (wait.size != params.size) return
        for ((index, parameter) in params.withIndex()) {
            if (parameter.children.any { it.kind == KtNodeTypes.TYPE_REFERENCE }) continue
            val name = parameter.tokensPropres
                .firstOrNull { it.kind == KtTokens.IDENTIFIER } ?: continue
            if (name.start < startRange || name.start >= endRange) continue
            val type = wait.getOrNull(index) ?: continue
            result.add(
                IndexKotlin(
                    label = type,
                    kind = KindIndexKotlin.TYPE,
                    start = name.start,
                    end = name.start + 1,
                ),
            )
        }
    }
}
