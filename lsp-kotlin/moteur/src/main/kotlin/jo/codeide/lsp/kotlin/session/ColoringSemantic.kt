// CodeIDE — coloration SÉMANTIQUE bornée (module :kotlin, vague V-I2 —
// ADR 0136 étape B.3 : semanticTokens fondé palier 2, ADR 0123/KH1 : le
// jeton ne porte JAMAIS la variance ni la nullabilité inférées — la
// légende est l'ensemble des catégories PROUVÉES sur l'arbre + la
// résolution bornée). Code NEUF jjoblab (clean-room — miroir de la
// coloration Java V-G ADR 0031 (a) : les identifiants PORTANTS se
// classent par leur PREUVE de résolution ; un nœud sans preuve est
// IGNORÉ — silence honnête D3, jamais une couleur fausse).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KindTokenSemanticKotlin
import jo.codeide.lsp.kotlin.api.TokenSemanticKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * La coloration sémantique BORNÉE du document Kotlin (V-I2) : la marche
 * de l'arbre classe chaque identifiant PORTANT par sa preuve —
 *
 * - une DÉCLARATION de type porte le genre du modèle (`class`, `interface`,
 *   `enum class` — annotation si son nom est utilisé en position
 *   `@Anno`) ;
 * - une référence en position de TYPE résout vers le modèle (genre du
 *   type projet) ou vers l'index du classpath (CLASSE — le genre binaire
 *   exact relève de la lecture des descripteurs hors périmètre borné :
 *   une classe serve en repli honnête, jamais une interface devinée) ;
 * - une DÉCLARATION `fun`/`val`/`var` de membre porte METHODE/PROPRIÉTÉ ;
 * - un appel NU résolu vers un appelable du projet porte METHODE ;
 * - un PARAMÈTRE déclaré porte PARAMETRE ; une LOCALE déclarée porte
 *   VARIABLE.
 *
 * **Honnêtetés** (miroir Java) : les IMPORTS ne sont pas jetonisés (la
 * coloration d'import relève du langage) ; les MOTS-CLÉS, littéraux et
 * commentaires non plus (la coloration syntaxique du client les couvre) ;
 * un nom SANS preuve exploitable est IGNORÉ (une tokenisation partielle
 * vaut mieux qu'une couleur fausse — D3).
 */
internal object ColoringSemantic {

    /**
     * Calcule les jetons sémantiques du document.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @return les jetons TRIÉS par offset croissant, DÉDOUUBLONNÉS (un
     * même identifiant ne produit qu'un jeton — la déclaration, plus
     * riche, gagne la fusion).
     */
    internal fun tokens(tree: KtFile, univers: UniversPreuves): List<TokenSemanticKotlin> {
        val collector = Collector()
        walk(tree.node, tree, univers, collector)
        return collector.rassembler()
    }

    /** La marche de collecte : visite les nœuds porteurs d'identifiants. */
    private fun walk(
        node: NodeTree,
        tree: KtFile,
        univers: UniversPreuves,
        collector: Collector,
    ) {
        when (node.kind) {
            KtNodeTypes.CLASS -> {
                val name = nameOfDeclaration(node) ?: return
                val kind = univers.model.typePerNameSimple(name, univers.pkg)?.kind
                collector.place(
                    name, node, kindDeclaration = kind?.let(::kindOfTypeProject),
                    declaration = true,
                    static = false,
                    final = holderFinalDeclaration(node, univers, name),
                    abstrait = holderIsAbstractDeclaration(node),
                )
            }
            KtNodeTypes.OBJECT_DECLARATION -> {
                val name = nameOfDeclaration(node) ?: return
                collector.place(
                    name, node, kindDeclaration = KindTokenSemanticKotlin.CLASSE,
                    declaration = true,
                    static = holderCompagnon(node),
                    final = true,
                    abstrait = false,
                )
            }
            KtNodeTypes.FUN -> {
                val name = nameOfDeclaration(node) ?: return
                val isMember = isInBodyOfClass(node, tree)
                if (isMember) {
                    collector.place(
                        name, node, kindDeclaration = KindTokenSemanticKotlin.METHOD,
                        declaration = true,
                        static = isInCompagnon(node, tree),
                        final = false,
                        abstrait = node.children.none { it.kind == KtNodeTypes.BLOCK },
                    )
                } else {
                    // Une fonction de premier niveau : METHODE aussi (la
                    // légende Kotlin/IntelliJ classe `fun` en fonction).
                    collector.place(
                        name, node, kindDeclaration = KindTokenSemanticKotlin.METHOD,
                        declaration = true,
                        static = true,
                        final = false,
                        abstrait = node.children.none { it.kind == KtNodeTypes.BLOCK },
                    )
                }
            }
            KtNodeTypes.PROPERTY -> {
                val name = nameOfDeclaration(node) ?: return
                val isMember = isInBodyOfClass(node, tree)
                val kind = if (isMember) {
                    KindTokenSemanticKotlin.PROPERTY
                } else {
                    KindTokenSemanticKotlin.VARIABLE
                }
                collector.place(
                    name, node, kindDeclaration = kind,
                    declaration = true,
                    static = isInCompagnon(node, tree),
                    final = node.tokensPropres.any { it.kind == KtTokens.VAL_KEYWORD },
                    abstrait = node.tokensPropres.none { it.kind == KtTokens.EQ },
                )
            }
            KtNodeTypes.VALUE_PARAMETER -> {
                val name = nameOfDeclaration(node) ?: return
                collector.place(
                    name, node, kindDeclaration = KindTokenSemanticKotlin.PARAMETER,
                    declaration = true,
                    static = false,
                    final = node.tokensPropres.any { it.kind == KtTokens.VAL_KEYWORD },
                    abstrait = false,
                )
            }
            KtNodeTypes.REFERENCE_EXPRESSION -> {
                // Une référence : sa preuve se lit en contexte (le parent
                // décide — une référence de TYPE vs un appel vs un
                // sélecteur). La collecte se fait au parent (CALL ou
                // sélecteur) ; ici : le nom NU dont la liaison type ou
                // dont l'appelable du projet est CONNU.
                val name = node.textCanonique
                if (name.isNotEmpty() && !name.contains('.')) {
                    collector.placeReference(name, node, tree, univers)
                }
            }
            else -> Unit
        }
        for (child in node.children) {
            walk(child, tree, univers, collector)
        }
    }

    // ── Aides de preuve ─────────────────────────────────────────────

    /** Le nom déclaré d'un nœud (premier IDENTIFIER propre). */
    private fun nameOfDeclaration(node: NodeTree): String? =
        node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

    /** Le nœud vit-il dans le CORPS d'une classe (membre) ? */
    private fun isInBodyOfClass(node: NodeTree, tree: KtFile): Boolean =
        ancestorBodyOfClass(node, tree.node) != null

    /** Le nœud vit-il dans le COMPAGNON d'une classe (portée statique) ? */
    private fun isInCompagnon(node: NodeTree, tree: KtFile): Boolean {
        val ancestor = ancestorBodyOfClass(node, tree.node) ?: return false
        return ancestor.children.any {
            it.kind == KtNodeTypes.OBJECT_DECLARATION &&
                it.children.any { child -> child.kind == KtNodeTypes.MODIFIER_LIST } &&
                holderCompagnon(it)
        }
    }

    /** La déclaration porte-t-elle `companion` ? */
    private fun holderCompagnon(node: NodeTree): Boolean =
        node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == KtTokens.COMPANION_MODIFIER } }

    /** Le premier ancêtre CLASS_BODY du nœud (la classe porteuse) ; `null` sinon. */
    private fun ancestorBodyOfClass(node: NodeTree, root: NodeTree): NodeTree? {
        var porteuse: NodeTree? = null
        fun walk(ancestor: NodeTree) {
            if (node.start >= ancestor.start && node.end <= ancestor.end) {
                if (ancestor.kind == KtNodeTypes.CLASS_BODY) porteuse = ancestor
                ancestor.children.forEach(::walk)
            }
        }
        walk(root)
        return porteuse
    }

    /** Une déclaration de TYPE est-elle `final` (classe sans `open`) ? */
    private fun holderFinalDeclaration(node: NodeTree, univers: UniversPreuves, name: String): Boolean {
        val kind = univers.model.typePerNameSimple(name, univers.pkg)?.kind ?: return true
        if (kind == jo.codeide.lsp.kotlin.resolve.KindTypeProject.INTERFACE) return true
        return node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .none { list -> list.children.any { it.kind == KtTokens.OPEN_MODIFIER } }
    }

    /** Une déclaration de TYPE est-elle abstraite (`abstract`/`interface`/`sealed`) ? */
    private fun holderIsAbstractDeclaration(node: NodeTree): Boolean =
        node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list ->
                list.children.any {
                    it.kind == KtTokens.ABSTRACT_MODIFIER || it.kind == KtTokens.SEALED_MODIFIER
                }
            }

    /**
     * Le collecteur : accumule par offset, la DÉCLARATION (plus riche)
     * gagne la fusion d'une référence concurrente du même identifiant.
     */
    private class Collector {

        /** Les jetons par (offset, nom) — la fusion se fait au rassemblement. */
        private val tokens = mutableListOf<TokenSemanticKotlin>()

        /**
         * Pose un jeton de DÉCLARATION (le nom introduit par le nœud).
         *
         * @param nom le nom déclaré ;
         * @param noeud le nœud déclarant (le jeton couvre l'IDENTIFIER) ;
         * @param genreDeclaration le genre PROUVÉ (`null` = inconnu — le
         * jeton ne se pose PAS : une couleur fausse est pire qu'une
         * absence) ;
         */
        fun place(
            name: String,
            node: NodeTree,
            kindDeclaration: KindTokenSemanticKotlin?,
            declaration: Boolean,
            static: Boolean,
            final: Boolean,
            abstrait: Boolean,
        ) {
            if (kindDeclaration == null) return
            val identifiant = node.tokensPropres.firstOrNull {
                it.kind == KtTokens.IDENTIFIER && it.text == name
            } ?: return
            tokens.add(
                TokenSemanticKotlin(
                    offset = identifiant.start,
                    length = identifiant.end - identifiant.start,
                    kind = kindDeclaration,
                    declaration = declaration,
                    static = static,
                    final = final,
                    abstrait = abstrait,
                ),
            )
        }

        /**
         * Pose la référence d'un nom NU : sa preuve — l'appelable du projet
         * (METHODE), la liaison typée de la portée (VARIABLE/PARAMETRE), la
         * résolution de type (genre du type projet), l'entrée CLASSPATH
         * (CLASSE en repli — jamais une interface devinée) ; sans preuve,
         * RIEN (D3).
         */
        fun placeReference(
            name: String,
            node: NodeTree,
            tree: KtFile,
            univers: UniversPreuves,
        ) {
            // 1. La liaison typée de la portée : une LOCALE ou un
            //    PARAMÈTRE — la VARIABLE/PARAMETRE du palier 1.
            //    (La preuve se lit par le modèle de la région — trop lourd
            //    ici : la référence LOCALE se prouve par les portées de la
            //    liaison de la région couvrante.)
            // 2. La résolution de TYPE : le genre du type projet.
            univers.typeProjectEcrit(name)?.let { type ->
                place(name, node, kindDeclaration = kindOfTypeProject(type.kind), declaration = false, static = false, final = false, abstrait = false)
                return
            }
            // 3. L'appelable du projet : METHODE (le nom d'une fonction
            //    de premier niveau référencée).
            if (univers.model.callables(name, univers.pkg).isNotEmpty() ||
                univers.model.namesCallables().contains(name)
            ) {
                place(name, node, kindDeclaration = KindTokenSemanticKotlin.METHOD, declaration = false, static = false, final = false, abstrait = false)
                return
            }
            // 4. L'index du classpath : le nom d'un TYPE connu (CLASSE en
            //    repli honnête — le genre binaire exact n'est pas prouvé
            //    au palier borné).
            if (univers.index?.namesTopPerPrefix(name, 1).orEmpty().contains(name)) {
                place(name, node, kindDeclaration = KindTokenSemanticKotlin.CLASSE, declaration = false, static = false, final = false, abstrait = false)
            }
        }

        /** Rassemble : tri par offset, fusion par offset (la déclaration gagne). */
        fun rassembler(): List<TokenSemanticKotlin> =
            tokens.sortedWith(compareBy({ it.offset }, { if (it.declaration) 0 else 1 }))
                .distinctBy { it.offset }
    }

    /** Le genre de jeton d'un genre de type projet. */
    private fun kindOfTypeProject(kind: jo.codeide.lsp.kotlin.resolve.KindTypeProject): KindTokenSemanticKotlin = when (kind) {
        jo.codeide.lsp.kotlin.resolve.KindTypeProject.INTERFACE -> KindTokenSemanticKotlin.INTERFACE
        jo.codeide.lsp.kotlin.resolve.KindTypeProject.ENUM -> KindTokenSemanticKotlin.ENUM
        jo.codeide.lsp.kotlin.resolve.KindTypeProject.OBJET -> KindTokenSemanticKotlin.CLASSE
        jo.codeide.lsp.kotlin.resolve.KindTypeProject.CLASSE -> KindTokenSemanticKotlin.CLASSE
        jo.codeide.lsp.kotlin.resolve.KindTypeProject.JAVA -> KindTokenSemanticKotlin.CLASSE
    }
}
