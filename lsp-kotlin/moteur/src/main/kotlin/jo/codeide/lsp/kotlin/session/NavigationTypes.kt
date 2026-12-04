// CodeIDE — navigation de TYPES (module :kotlin, étage 4 vague 4b). Code
// NEUF jjoblab (clean-room — contrat : fiche 053 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ : `textDocument/typeDefinition` et
// `textDocument/implementation` L2, plan 1.3.0 — la PREUVE PAR FQCN : une
// cible n'est servie que si son nom résout par les IMPORTS du fichier du
// curseur (ou par le fichier lui-même, ou par unicité projet) ; un
// héritier n'est listé que si son supertype ÉCRIT résout par les imports
// de SON PROPRE fichier — jamais par homonymie de nom simple).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.resolve.TypeProject
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le moteur de NAVIGATION DE TYPES (étage 4 — fiche 053) : la définition
 * du type sous le point et ses implémentations — les héritiers PROUVÉS du
 * projet, multi-fichiers (document courant en tête, fichiers fermés du
 * scan ensuite).
 *
 * ## typeDefinition — la déclaration du type désigné
 *
 * - le caret sur une RÉFÉRENCE DE TYPE (`param: Base`, la clause
 *   `class D : Base()`, le type de retour) : le nom écrit résout vers la
 *   DÉCLARATION du type du projet ;
 * - le caret sur le NOM d'une PROPRIÉTÉ ou d'un PARAMÈTRE typé : son type
 *   ÉCRIT résout pareillement (le type inféré d'un initialiseur n'est pas
 *   de cette vague — conservateur, D3) ;
 * - le caret sur un APPEL DE CONSTRUCTEUR (`Base()`) : la classe
 *   construite.
 *
 * ## implementations — la preuve par FQCN
 *
 * Un type déclaré H est un héritier de la cible si un supertype ÉCRIT de
 * H résout — par les IMPORTS du fichier de H d'abord, puis son paquet
 * courant, puis l'unicité projet — vers le FQCN de la cible. Deux `Base`
 * de paquets distincts ne se confondent JAMAIS ; l'incertain rend VIDE.
 *
 * Le montage (documents ouverts + fichiers du scan re-parsés
 * paresseusement) est celui des occurrences prouvées —
 * [OccurrencesProuvees.Montage].
 */
internal object NavigationTypes {

    // ------------------------------------------------------------------
    // Les entrées (appelées par la session, HORS verrou).
    // ------------------------------------------------------------------

    /**
     * Rend les DÉFINITIONS DE TYPE du symbole sous le point (fiche 053).
     *
     * @param document le document ouvert consulté ;
     * @param uri l'URI du document consulté ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @return l'emplacement de la déclaration du type visé ; liste vide
     * sans type projet prouvable (classpath, littéral, position vide).
     */
    internal fun typeDefinition(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): List<LocationKotlin> {
        val type = typeProjectSubPoint(document, uri, move, assembly) ?: return emptyList()
        val treeDeclaring = assembly.treeOf(type.uri ?: return emptyList()) ?: return emptyList()
        val pkgDeclaring = treeDeclaring.directivePackage()?.nameQualifie().orEmpty()
        val range = rangeNameOfType(treeDeclaring, pkgDeclaring, type.fqcn) ?: return emptyList()
        return listOf(LocationKotlin(uri = type.uri ?: return emptyList(), range = range))
    }

    /**
     * Rend les IMPLÉMENTATIONS du type sous le point (fiche 053) : les
     * héritiers PROUVÉS — document courant en tête (ordre du document),
     * puis les fichiers fermés du scan (ordre de marche).
     *
     * @param document le document ouvert consulté ;
     * @param uri l'URI du document consulté ;
     * @param deplacement l'offset du caret (sur le supertype écrit ou le
     * nom du type) ;
     * @param montage la matière de la preuve ;
     * @return les emplacements des déclarations héritières ; liste vide
     * sans type prouvé.
     */
    internal fun implementations(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): List<LocationKotlin> {
        val target = typeProjectSubPoint(document, uri, move, assembly) ?: return emptyList()
        val result = mutableListOf<LocationKotlin>()
        for (uriFile in assembly.filesPerContenu(target.nameSimple, uri)) {
            val tree = assembly.treeOf(uriFile) ?: continue
            val pkgF = tree.directivePackage()?.nameQualifie().orEmpty()
            for (typeDecl in typesDeclares(tree)) {
                val isHeritier = typeDecl.supertypesEcrits.any { ecrit ->
                    val resolved = typeOfNameEcrit(ecrit, tree, pkgF, assembly)
                    resolved != null && resolved.fqcn == target.fqcn
                }
                if (isHeritier) {
                    result.add(LocationKotlin(uri = uriFile, range = typeDecl.rangeName))
                }
            }
        }
        return result
    }

    // ------------------------------------------------------------------
    // Le type projet sous le point.
    // ------------------------------------------------------------------

    /**
     * Le TYPE DU PROJET désigné sous le point : la référence de type
     * visée, le type ÉCRIT de la déclaration nommée (propriété,
     * paramètre), la classe CONSTRUITE d'un appel — résolu par les
     * imports du fichier, le fichier lui-même, puis l'unicité projet.
     *
     * @param document le document consulté ;
     * @param uri l'URI du document ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @return le type du projet ; `null` sans preuve (classpath, littéral,
     * position vide — jamais deviné, D3).
     */
    private fun typeProjectSubPoint(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): TypeProject? {
        val tree = document.tree
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        val token = tokenIdentifierA(tree.node, move) ?: return null

        // 1. Le NOM D'UNE DÉCLARATION typée : son type ÉCRIT (une
        // propriété, un paramètre — le type inféré d'un initialiseur
        // n'est pas de cette vague, D3) ; le nom d'un TYPE désigne
        // lui-même.
        val declaration = declarationTyppeeAuSite(tree, token)
        if (declaration != null) {
            return when {
                declaration.isType -> typeOfNameEcrit(declaration.name, tree, pkg, assembly)
                declaration.nameEcritType != null ->
                    typeOfNameEcrit(declaration.nameEcritType!!, tree, pkg, assembly)
                else -> null
            }
        }

        // 2. Une RÉFÉRENCE sous le caret : le nom écrit (référence de
        // type, callee de constructeur — le nom d'une expression ne
        // désigne un type que s'il RÉSOUT en type du projet, ce que la
        // résolution par nom simple tranche honnêtement).
        val name = nameReferenceA(tree.node, token) ?: return null
        return typeOfNameEcrit(name, tree, pkg, assembly)
    }

    /**
     * La déclaration TYPAÉE dont le NOM est sous le caret (propriété avec
     * type écrit, paramètre avec type écrit, type déclaré) — la plus
     * profonde dont le nom couvre exactement le jeton.
     */
    private class DeclarationTyppee(
        internal val isType: Boolean,
        internal val name: String,
        internal val nameEcritType: String?,
    )

    /** La déclaration typée au site du jeton (ou `null`). */
    private fun declarationTyppeeAuSite(tree: KtFile, token: TokenRaw): DeclarationTyppee? {
        var result: DeclarationTyppee? = null
        var depth = Int.MAX_VALUE

        fun nameOf(node: NodeTree): String? =
            node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

        fun typeEcritOf(node: NodeTree): String? =
            node.children
                .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                ?.textCanonique?.takeIf { it.isNotEmpty() }

        fun walk(node: NodeTree) {
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION, KtNodeTypes.TYPEALIAS -> {
                    val tokenName = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                    if (tokenName != null && tokenName.start == token.start && tokenName.end == token.end) {
                        val taille = node.end - node.start
                        if (taille < depth) {
                            depth = taille
                            result = DeclarationTyppee(isType = true, name = tokenName.text, nameEcritType = null)
                        }
                    }
                }
                KtNodeTypes.PROPERTY, KtNodeTypes.VALUE_PARAMETER -> {
                    val tokenName = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                    if (tokenName != null && tokenName.start == token.start && tokenName.end == token.end) {
                        val taille = node.end - node.start
                        if (taille < depth) {
                            depth = taille
                            result = DeclarationTyppee(
                                isType = false,
                                name = tokenName.text,
                                nameEcritType = typeEcritOf(node),
                            )
                        }
                    }
                }
                else -> Unit
            }
            for (child in node.children) walk(child)
        }
        walk(tree.node)
        return result
    }

    /**
     * Le NOM de la référence qui couvre le jeton (référence de type dans
     * une TYPE_REFERENCE, callee d'un appel de constructeur, référence
     * d'expression) — le texte canonique de la plus profonde production
     * de référence couvrante.
     */
    private fun nameReferenceA(root: NodeTree, token: TokenRaw): String? {
        var name: String? = null
        fun walk(node: NodeTree) {
            if (token.start < node.start || token.end > node.end) return
            if (node.kind == KtNodeTypes.REFERENCE_EXPRESSION &&
                node.start == token.start && node.end == token.end
            ) {
                name = node.textCanonique.ifEmpty { null }
            }
            for (child in node.children) walk(child)
        }
        walk(root)
        return name
    }

    // ------------------------------------------------------------------
    // La résolution d'un nom de type ÉCRIT dans un fichier.
    // ------------------------------------------------------------------

    /**
     * Le TYPE DU PROJET désigné par un nom ÉCRIT dans un fichier : les
     * imports EXACTS du fichier D'ABORD (l'import prime le paquet courant
     * — sémantique du compilateur), puis le fichier LUI-MÊME (un type
     * déclaré du même nom y prime), puis le paquet courant, puis
     * l'unicité projet. Un nom qualifié (`o.Base`) se résout par FQCN
     * direct du modèle.
     *
     * @param nomEcrit le nom écrit (`Base`, `o.Base`) ;
     * @param arbreF l'arbre du fichier de l'écrit ;
     * @param paquetF le paquet du fichier de l'écrit ;
     * @param montage la matière (le modèle du projet) ;
     * @return le type du projet ; `null` si le nom désigne le classpath
     * ou rien (jamais deviné, D3).
     */
    internal fun typeOfNameEcrit(
        nameEcrit: String,
        treeF: KtFile,
        pkgF: String,
        assembly: OccurrencesProuvees.Assembly,
    ): TypeProject? {
        val name = nameEcrit.trim()
        if (name.isEmpty()) return null

        // Un nom QUALIFIÉ : le FQCN direct du modèle.
        if ('.' in name) return assembly.model.type(name)

        // 1. Les imports EXACTS du fichier (l'import PRIME le paquet —
        // `package z ; import o.Base` y désigne o.Base).
        for (directive in treeF.imports()) {
            if (directive.isJoker()) continue
            val path = directive.nameQualifie() ?: continue
            if (path.substringAfterLast('.') != name && directive.alias() != name) continue
            assembly.model.type(path)?.let { return it }
        }

        // 2. Le fichier LUI-MÊME : un type déclaré du même nom y prime.
        for (typeDecl in typesDeclares(treeF)) {
            if (typeDecl.nameSimple != name) continue
            val fqcn = (listOf(pkgF) + typeDecl.path + name)
                .filter { it.isNotEmpty() }
                .joinToString(".")
            assembly.model.type(fqcn)?.let { return it }
        }

        // 3. Le paquet courant, puis l'unicité projet (le modèle tranche).
        return assembly.model.typePerNameSimple(name, pkgF)
    }

    // ------------------------------------------------------------------
    // Les types déclarés d'un document.
    // ------------------------------------------------------------------

    /** Un type déclaré : sa plage de nom, son nom, son chemin, ses clauses. */
    private class TypeDecl(
        internal val rangeName: RangeText,
        internal val nameSimple: String,
        internal val path: List<String>,
        internal val supertypesEcrits: List<String>,
    )

    /**
     * Les TYPES DÉCLARÉS d'un document (top-level et imbriqués), en ordre
     * du document, avec leurs clauses de supertypes ÉCRITES.
     */
    private fun typesDeclares(tree: KtFile): List<TypeDecl> {
        val result = mutableListOf<TypeDecl>()

        fun nameOf(node: NodeTree): String? =
            node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

        fun walk(node: NodeTree, path: List<String>) {
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                    val name = nameOf(node) ?: return
                    val token = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                    if (token != null) {
                        result.add(
                            TypeDecl(
                                rangeName = RangeText(token.start, token.end),
                                nameSimple = name,
                                path = path,
                                supertypesEcrits = ModelProject.supertypesEcrits(node),
                            ),
                        )
                    }
                    for (child in node.children) {
                        if (child.kind == KtNodeTypes.CLASS_BODY) walk(child, path + name)
                    }
                }
                else -> {
                    for (child in node.children) walk(child, path)
                }
            }
        }
        for (child in tree.node.children) walk(child, emptyList())
        return result
    }

    /**
     * La PLAGE du NOM du type déclaré par FQCN dans SON document (le
     * paquet du document est CONNU — le suffixe du FQCN se décompose en
     * chemin des englobants + nom, miroir du modèle).
     */
    internal fun rangeNameOfType(tree: KtFile, pkg: String, fqcn: String): RangeText? {
        val suffix = if (pkg.isEmpty()) fqcn else fqcn.removePrefix("$pkg.")
        if (suffix == fqcn && pkg.isNotEmpty() && fqcn != pkg) return null
        val segments = suffix.split('.').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        val name = segments.last()
        val path = segments.dropLast(1)
        for (typeDecl in typesDeclares(tree)) {
            if (typeDecl.nameSimple == name && typeDecl.path == path) return typeDecl.rangeName
        }
        return null
    }

    /** Le jeton IDENTIFIER qui contient l'offset du caret (ou `null`). */
    private fun tokenIdentifierA(root: NodeTree, move: Int): TokenRaw? {
        var found: TokenRaw? = null
        fun walk(node: NodeTree) {
            for (token in node.tokensPropres) {
                if (token.kind == KtTokens.IDENTIFIER && token.start <= move && move < token.end) {
                    found = token
                }
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }
}
