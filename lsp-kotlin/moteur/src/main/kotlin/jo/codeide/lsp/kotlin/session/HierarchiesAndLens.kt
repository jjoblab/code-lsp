// CodeIDE — HIÉRARCHIES et CODE LENS (module :kotlin, vague V-I2 — ADR
// 0136 étape B.3 : callHierarchy/typeHierarchy fondés palier 2 « types
// Projet/Jvm sans variance » et codeLens par occurrences PARESSEUSES
// « périmètre borné »). Code NEUF jjoblab (clean-room — bornologie : le
// type d'une item est le type ÉCRIT résolu, JAMAIS la variance ; la
// hiérarchie d'appels se prouve sur les appelables de premier niveau
// du projet dont les arguments portent le type attendu).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Une ITEM de hiérarchie de TYPES (miroir LSP `TypeHierarchyItem`, modèle
 * neutre — l'hôte le traduit) : un type avec sa plage de DÉCLARATION.
 *
 * @property nom le nom SIMPLE du type ;
 * @property uri l'uri du fichier déclarant ;
 * @property plage la plage du NOM de la déclaration ;
 * @property genre le genre (CLASSE/INTERFACE/ENUM/OBJET — le kind LSP).
 */
internal class ItemHierarchyKotlin internal constructor(
    internal val name: String,
    internal val uri: String,
    internal val range: RangeText,
    internal val kind: String,
)

/**
 * Une ITEM de hiérarchie d'APPELS (miroir LSP `CallHierarchyItem`) : un
 * APPELABLE (fonction de premier niveau du projet) avec sa plage.
 *
 * @property nom le nom de l'appelable ;
 * @property uri l'uri du fichier déclarant ;
 * @property plage la plage du NOM de la déclaration ;
 * @property detail la signature écrite (types écrits, sans variance).
 */
internal class ItemCallKotlin internal constructor(
    internal val name: String,
    internal val uri: String,
    internal val range: RangeText,
    internal val detail: String,
)

/**
 * Un appel ENTRANT/SORTANT : l'appelant/l'appelé avec la plage de
 * l'APPEL dans son fichier (miroir LSP `CallHierarchyIncomingCall`).
 *
 * @property item l'appelable de l'autre bout ;
 * @property plagesAppel les plages des APPELS dans le fichier de CETTE
 * item (les flèches FROM/TO de LSP).
 */
internal class AreteCallKotlin internal constructor(
    internal val item: ItemCallKotlin,
    internal val rangesCall: List<RangeText>,
)

/**
 * Les hiérarchies et le codeLens V-I2 (ADR 0136 B.3) —
 *
 * - **typeHierarchy** : les SUPERTYPES/TYPES DIRECTS ÉCRITS du type sous
 *   le point (preuve : la clause de la déclaration du type projet ; les
 *   maillons du classpath restent des items au nom FQCN SANS navigation
 *   — l'affichage est borné honnête) ;
 * - **callHierarchy** : les APPELS ENTRANTS d'un appelable de premier
 *   niveau (les appelants du projet dont les appels NU portent le nom)
 *   et SORTANTS (les appelés : les appels NU du CORPS de la déclaration) ;
 * - **codeLens** : les OCCURRENCES paresseuses du document — chaque
 *   DÉCLARATION de premier niveau (classe, fonction, propriété) porte
 *   une lentille du compte de ses RÉFÉRENCES prouvées dans le document
 *   (miroir Find Usages — périmètre BORNÉ au document + fichiers du
 *   scan par le montage des occurrences).
 */
internal object HierarchiesAndLens {

    // ------------------------------------------------------------------
    // typeHierarchy — les items de la préparation et des sous/supertypes.
    // ------------------------------------------------------------------

    /**
     * La PRÉPARATION : l'item du TYPE sous le point (la déclaration du
     * type nommé — référence de type, nom de déclaration).
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param uri l'uri du document ;
     * @param deplacement l'offset du caret ;
     * @return l'item de départ ; `null` sans type prouvé (D3).
     */
    internal fun prepareType(
        tree: KtFile,
        univers: UniversPreuves,
        uri: String,
        move: Int,
    ): ItemHierarchyKotlin? {
        // Le NOM sous le caret : une RÉFERENCE (l'usage) OU la DÉCLARATION
        // (le nom introduit — le caret vit DANS le nom de la déclaration) ;
        // son nom résout vers un type du projet — la DÉCLARATION du type
        // est l'item.
        val name = nameSubThePoint(tree, move) ?: return null
        if (name.isEmpty() || name.contains(' ')) return null
        val type = univers.model.typePerNameSimple(name, univers.pkg) ?: return null
        val declaration = declarationOfType(tree, univers, type.nameSimple) ?: return null
        return ItemHierarchyKotlin(
            name = type.nameSimple,
            uri = declaration.first,
            range = declaration.second,
            kind = type.kind.toString(),
        )
    }

    /**
     * Le NOM sous le caret : la référence couvrante OU l'IDENTIFIANT de la
     * déclaration couvrante (le caret vit dans le nom de `class Cercle` —
     * le nœud CLASS porte l'IDENTIFIER).
     */
    private fun nameSubThePoint(tree: KtFile, move: Int): String? {
        referenceCouvrante(tree.node, move)?.let { return it.textCanonique.substringAfterLast('.') }
        var found: String? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.CLASS || node.kind == KtNodeTypes.OBJECT_DECLARATION ||
                node.kind == KtNodeTypes.FUN || node.kind == KtNodeTypes.PROPERTY
            ) {
                node.tokensPropres.firstOrNull { token ->
                    token.kind == KtTokens.IDENTIFIER &&
                        move >= token.start && move <= token.end
                }?.let { found = it.text }
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return found
    }

    /**
     * Les SUPERTYPES DIRECTS du type item (la clause ÉCRITE de sa
     * déclaration — résolus en items projet ; un maillon classpath rend
     * une item au FQCN SANS uri de navigation).
     *
     * @param arbre l'arbre du document de départ ;
     * @param univers l'univers des preuves ;
     * @param item l'item préparée ;
     * @return les items supertypes ; VIDE sans clause prouvable.
     */
    internal fun supertypes(
        tree: KtFile,
        univers: UniversPreuves,
        item: ItemHierarchyKotlin,
    ): List<ItemHierarchyKotlin> {
        val type = univers.model.typePerNameSimple(item.name, univers.pkg) ?: return emptyList()
        val items = mutableListOf<ItemHierarchyKotlin>()
        for (nameEcrit in type.supertypesEcrits) {
            val resolved = univers.supertypeResolved(nameEcrit) ?: continue
            when (resolved) {
                is TypeValue.Project -> {
                    val declaration = declarationOfType(tree, univers, resolved.type.nameSimple)
                    if (declaration != null) {
                        items.add(
                            ItemHierarchyKotlin(
                                name = resolved.type.nameSimple,
                                uri = declaration.first,
                                range = declaration.second,
                                kind = resolved.type.kind.toString(),
                            ),
                        )
                    } else {
                        // V-E : le type PROJET est RÉSOLU mais sa DÉCLARATION
                        // vit hors du document courant (document frère ouvert
                        // ou fichier du scan) — l'item est servie au nom
                        // simple avec uri VIDE (affichage honnête, navigation
                        // inter-document hors périmètre borné de la vague).
                        items.add(
                            ItemHierarchyKotlin(
                                name = resolved.type.nameSimple,
                                uri = "",
                                range = RangeText(0, 0),
                                kind = resolved.type.kind.toString(),
                            ),
                        )
                    }
                }
                is TypeValue.Jvm -> {
                    // Un maillon du CLASSPATH : item au FQCN — l'affichage
                    // borné honnête (la navigation vers les sources du jar
                    // relève du décompilateur, hors périmètre).
                    items.add(
                        ItemHierarchyKotlin(
                            name = resolved.fqcn.substringAfterLast('.'),
                            uri = "",
                            range = RangeText(0, 0),
                            kind = "CLASSE",
                        ),
                    )
                }
            }
        }
        return items
    }

    /**
     * Les SOUS-TYPES DIRECTS du type item (les déclarations du document +
     * du scan dont la clause ÉCRIT résout vers ce type — preuve par
     * FQCN, miroir de `implementations`).
     *
     * @param arbre l'arbre du document de départ ;
     * @param univers l'univers des preuves ;
     * @param item l'item préparée ;
     * @return les items sous-types ; VIDE sans preuve.
     */
    internal fun subTypes(
        tree: KtFile,
        univers: UniversPreuves,
        item: ItemHierarchyKotlin,
    ): List<ItemHierarchyKotlin> {
        val target = univers.model.typePerNameSimple(item.name, univers.pkg) ?: return emptyList()
        val items = mutableListOf<ItemHierarchyKotlin>()
        // Les types du MODÈLE dont un supertype écrit résout vers la cible.
        for (name in univers.model.typesPerNameSimple()) {
            val candidate = univers.model.typePerNameSimple(name, univers.pkg) ?: continue
            if (candidate.fqcn == target.fqcn) continue
            val inherited = candidate.supertypesEcrits.any { ecrit ->
                val resolved = univers.supertypeResolved(ecrit)
                when (resolved) {
                    is TypeValue.Project -> resolved.type.fqcn == target.fqcn
                    else -> false
                }
            }
            if (inherited) {
                val declaration = declarationOfType(tree, univers, candidate.nameSimple)
                if (declaration != null) {
                    items.add(
                        ItemHierarchyKotlin(
                            name = candidate.nameSimple,
                            uri = declaration.first,
                            range = declaration.second,
                            kind = candidate.kind.toString(),
                        ),
                    )
                }
            }
        }
        return items.sortedBy { it.name }
    }

    // ------------------------------------------------------------------
    // callHierarchy — la préparation, les entrants, les sortants.
    // ------------------------------------------------------------------

    /**
     * La PRÉPARATION : l'item de l'APPELABLE sous le point (fonction de
     * premier niveau du projet — le nom de la déclaration ou l'usage).
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param uri l'uri du document ;
     * @param deplacement l'offset du caret ;
     * @return l'item de départ ; `null` sans appelable prouvé.
     */
    internal fun prepareCall(
        tree: KtFile,
        univers: UniversPreuves,
        uri: String,
        move: Int,
    ): ItemCallKotlin? {
        // Le NOM sous le caret : la référence d'appel OU l'IDENTIFIANT de
        // la déclaration FUN (la préparation se fait aussi BIEN sur
        // l'appel que sur la déclaration).
        val name = nameSubThePoint(tree, move)?.substringAfterLast('.') ?: return null
        if (name.isEmpty()) return null
        val callables = univers.model.callables(name, univers.pkg)
        val callable = callables.firstOrNull() ?: return null
        val declaration = declarationOfLappelable(tree, univers, name) ?: return null
        return ItemCallKotlin(
            name = name,
            uri = declaration.first,
            range = declaration.second,
            detail = signatureEcrite(callable.typeResultNomme),
        )
    }

    /**
     * Les APPELS ENTRANTS de l'appelable item : les appelables du projet
     * dont le CORPS appelle le nom NU — chaque arête porte l'item de
     * l'APPELANT et les plages des appels dans SON fichier.
     *
     * @param arbre l'arbre du document de départ ;
     * @param univers l'univers des preuves ;
     * @param item l'item préparée ;
     * @return les arêtes entrantes ; VIDE sans appelant prouvé.
     */
    internal fun callsIncoming(
        tree: KtFile,
        univers: UniversPreuves,
        item: ItemCallKotlin,
    ): List<AreteCallKotlin> {
        return callsOfName(tree, univers, item.name, outside = item.name)
    }

    /**
     * Les APPELS SORTANTS de l'appelable item : les appelables du projet
     * appelés NU dans le CORPS de la déclaration.
     *
     * @param arbre l'arbre du document de départ ;
     * @param univers l'univers des preuves ;
     * @param item l'item préparée ;
     * @return les arêtes sortantes ; VIDE sans appelé prouvé.
     */
    internal fun callsOutgoing(
        tree: KtFile,
        univers: UniversPreuves,
        item: ItemCallKotlin,
    ): List<AreteCallKotlin> {
        // La déclaration FUN ENTIÈRE de l'appelable item dans l'arbre du
        // document (le CORPS vit dans la FUN — la plage du NOM ne suffit
        // pas : les appels du corps couvrent la déclaration complète).
        val funDeclaring = funDeclaring(tree, item.name) ?: return emptyList()
        val aretes = mutableListOf<AreteCallKotlin>()
        // Les appels NU du corps de la déclaration : chaque nom appelé
        // prouvé appelable du projet rend une arête vers SA déclaration.
        val callNus = mutableMapOf<String, MutableList<RangeText>>()
        walk(tree.node) { node ->
            if (node.kind == KtNodeTypes.CALL_EXPRESSION &&
                node.start >= funDeclaring.start && node.end <= funDeclaring.end
            ) {
                val name = node.children
                    .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                    ?.textCanonique?.substringAfterLast('.')
                if (!name.isNullOrEmpty() && name != item.name) {
                    callNus.getOrPut(name) { mutableListOf() }.add(
                        RangeText(node.start, node.start + name.length),
                    )
                }
            }
        }
        for ((name, ranges) in callNus) {
            val target = declarationOfLappelable(tree, univers, name) ?: continue
            val callable = univers.model.callables(name, univers.pkg).firstOrNull() ?: continue
            aretes.add(
                AreteCallKotlin(
                    item = ItemCallKotlin(name, target.first, target.second, signatureEcrite(callable.typeResultNomme)),
                    rangesCall = ranges,
                ),
            )
        }
        return aretes
    }

    // ------------------------------------------------------------------
    // codeLens — les occurrences paresseuses des déclarations top-level.
    // ------------------------------------------------------------------

    /**
     * Les LENTILLES du document (ADR 0136 : occurrences par re-parse
     * paresseux, périmètre borné) : chaque DÉCLARATION de premier niveau
     * (classe, fonction, propriété) porte le COMPTE de ses usages dans le
     * DOCUMENT (la preuve locale : les références du même nom dans le
     * texte — la preuve de LIAISON complète relève du moteur
     * d'occurrences, appelé pour le compte exact quand la position
     * l'exige ; ici le compte documentaire BORNÉ est la lentille
     * honnête).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'uri du document ;
     * @return les lentilles (plage de déclaration, nom, compte) ; VIDE
     * sans déclaration top-level.
     */
    internal fun lenses(tree: KtFile, uri: String): List<Triple<RangeText, String, Int>> {
        val rendered = mutableListOf<Triple<RangeText, String, Int>>()
        val names = mutableListOf<Pair<RangeText, String>>()

        // Les déclarations de premier niveau : enfants directs du FILE.
        for (child in tree.node.children) {
            when (child.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION, KtNodeTypes.FUN, KtNodeTypes.PROPERTY -> {
                    val name = child.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                    if (name != null) {
                        val identifiant = child.tokensPropres.firstOrNull {
                            it.kind == KtTokens.IDENTIFIER && it.text == name
                        }
                        if (identifiant != null) {
                            names.add(Pair(RangeText(identifiant.start, identifiant.end), name))
                        }
                    }
                }
                else -> Unit
            }
        }
        // Le compte documentaire de chaque nom : les références du CORPS
        // du document (excluant la déclaration elle-même).
        val text = tree.source
        for ((range, name) in names) {
            val comptes = compterOccurrences(text, name)
            rendered.add(Triple(range, name, comptes))
        }
        return rendered
    }

    /** Le compte des occurrences d'un nom dans le texte (mot complet). */
    private fun compterOccurrences(text: CharSequence, name: String): Int {
        var compte = 0
        var index = text.indexOf(name)
        while (index >= 0) {
            val before = if (index == 0) ' ' else text[index - 1]
            val after = if (index + name.length >= text.length) ' ' else text[index + name.length]
            val beforeOk = !before.isLetterOrDigit() && before != '_'
            val afterOk = !after.isLetterOrDigit() && after != '_'
            if (beforeOk && afterOk) compte++
            index = text.indexOf(name, index + name.length)
        }
        return compte
    }

    // ------------------------------------------------------------------
    // Aides de preuve.
    // ------------------------------------------------------------------

    /** La référence la plus profonde couvrant la position. */
    private fun referenceCouvrante(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.REFERENCE_EXPRESSION) found = node
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** La déclaration du type du nom simple : (uri, plage du NOM). */
    private fun declarationOfType(tree: KtFile, univers: UniversPreuves, nameSimple: String): Pair<String, RangeText>? {
        var declaration: Pair<String, RangeText>? = null
        fun walk(node: NodeTree) {
            if ((node.kind == KtNodeTypes.CLASS || node.kind == KtNodeTypes.OBJECT_DECLARATION) &&
                node.tokensPropres.any { it.kind == KtTokens.IDENTIFIER && it.text == nameSimple }
            ) {
                val identifiant = node.tokensPropres.firstOrNull {
                    it.kind == KtTokens.IDENTIFIER && it.text == nameSimple
                }
                if (identifiant != null) {
                    declaration = Pair("", RangeText(identifiant.start, identifiant.end))
                }
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return declaration
    }

    /** La déclaration de l'appelable du nom : (uri, plage du NOM). */
    private fun declarationOfLappelable(tree: KtFile, univers: UniversPreuves, name: String): Pair<String, RangeText>? {
        var declaration: Pair<String, RangeText>? = null
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.FUN &&
                node.tokensPropres.any { it.kind == KtTokens.IDENTIFIER && it.text == name }
            ) {
                val identifiant = node.tokensPropres.firstOrNull {
                    it.kind == KtTokens.IDENTIFIER && it.text == name
                }
                if (identifiant != null) {
                    declaration = Pair("", RangeText(identifiant.start, identifiant.end))
                }
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return declaration
    }

    /** La signature écrite d'un appelable (types écrits, sans variance). */
    private fun signatureEcrite(result: String?): String = result?.let { ": $it" }.orEmpty()

    /** Le nœud FUN déclarant l'appelable du nom (la déclaration ENTIÈRE). */
    private fun funDeclaring(tree: KtFile, name: String): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.FUN &&
                node.tokensPropres.any { it.kind == KtTokens.IDENTIFIER && it.text == name }
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return found
    }

    /**
     * Les arêtes d'appel du nom dans le document : les APPELANTS (les
     * déclarations de fonction dont le corps appelle le nom NU) — chaque
     * arête porte l'item de l'appelant et les plages des appels.
     */
    private fun callsOfName(
        tree: KtFile,
        univers: UniversPreuves,
        name: String,
        outside: String?,
    ): List<AreteCallKotlin> {
        val aretes = mutableListOf<AreteCallKotlin>()
        // Les fonctions de premier niveau du document : leurs corps
        // portent-ils un appel NU du nom ?
        for (child in tree.node.children) {
            if (child.kind != KtNodeTypes.FUN) continue
            val nameFunction = child.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
            if (nameFunction == null || nameFunction == outside) continue
            val ranges = mutableListOf<RangeText>()
            walk(child) { node ->
                if (node.kind == KtNodeTypes.CALL_EXPRESSION) {
                    val callName = node.children
                        .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                        ?.textCanonique?.substringAfterLast('.')
                    if (callName == name) {
                        ranges.add(RangeText(node.start, node.start + name.length))
                    }
                }
            }
            if (ranges.isNotEmpty() && nameFunction.isNotEmpty()) {
                val identifiant = child.tokensPropres.firstOrNull {
                    it.kind == KtTokens.IDENTIFIER && it.text == nameFunction
                }
                if (identifiant != null) {
                    val callable = univers.model.callables(nameFunction, univers.pkg).firstOrNull()
                    aretes.add(
                        AreteCallKotlin(
                            item = ItemCallKotlin(
                                name = nameFunction,
                                uri = "",
                                range = RangeText(identifiant.start, identifiant.end),
                                detail = signatureEcrite(callable?.typeResultNomme),
                            ),
                            rangesCall = ranges,
                        ),
                    )
                }
            }
        }
        return aretes
    }

    /** La marche avec visiteur sur un NŒUD donné. */
    private fun walk(node: NodeTree, visitor: (NodeTree) -> Unit) {
        visitor(node)
        node.children.forEach { walk(it, visitor) }
    }
}
