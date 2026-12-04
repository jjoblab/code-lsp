// CodeIDE — le GO-TO SUPER (module :kotlin, étage 4 vague 4c). Code NEUF
// jjoblab (clean-room — contrat : fiche 052 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ : ADR 0210,
// `textDocument/superDefinition`, miroir des scénarios NavigationFacadeTest
// du LSP Java). Les DEUX chemins du picker : (1) MEMBRE au caret
// (déclaration outrepassante, ou usage RÉSOLU non ambigu — un homonyme
// ambigu n'est jamais présumé, borne O3) → le même-nommé dans chaque
// supertype TRANSITIF projet ; (2) sinon le type en contexte (référence
// de type, à défaut la classe englobante) → ses supertypes DIRECTS.
// Chaque supertype est prouvé PAR FQCN (les imports de SON fichier) —
// jamais par homonymie ; un supertype sans source projet est ABSENT.
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.TargetSuperKotlin
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.resolve.Couches
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.resolve.TypeProject
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le moteur du GO-TO SUPER (étage 4 — fiche 052, ADR 0210) : les cibles
 * super du symbole sous le point.
 *
 * ## Le chemin MEMBRE
 *
 * Le caret désigne un membre — la DÉCLARATION OUTREPASSANTE (le site de
 * déclaration dans une classe) ou un USAGE RÉSOLU NON AMBIGU (un sélecteur
 * qualifié dont le nom vit dans EXACTEMENT UN type de la chaîne du
 * récepteur — deux homonymes dans la chaîne rendent le silence, borne O3 :
 * le moteur ne présage JAMAIS le membre d'un récepteur de type projet).
 * La cible est alors (le nom, le type déclarant) et le moteur rend le
 * MÊME-NOMMÉ dans chaque supertype TRANSITIF projet du déclarant —
 * `« run  ·  Base »`, triés par libellé.
 *
 * ## Le chemin TYPE (la retombée)
 *
 * Sans membre désigné — ou sans même-nommé dans les supertypes — le type
 * EN CONTEXTE : la référence de type sous le caret, à défaut la classe
 * ENGLOBANTE. Le moteur rend ses supertypes DIRECTS ÉCRITS, prouvés par
 * FQCN dans le fichier du type — `« Base  ·  demo »`. Un supertype
 * classpath sans source projet est ABSENT (garde D3 : jamais un faux
 * jalon).
 */
internal object NavigationSuper {

    // ------------------------------------------------------------------
    // L'entrée (appelée par la session, HORS verrou).
    // ------------------------------------------------------------------

    /**
     * Rend les CIBLES SUPER du symbole sous le point (fiche 052).
     *
     * @param document le document ouvert consulté ;
     * @param uri l'URI du document consulté ;
     * @param deplacement l'offset du caret ;
     * @param montage la matière de la preuve ;
     * @return les cibles (chemin membre : les même-nommés des supertypes
     * transitifs, triés par libellé ; retombée type : les supertypes
     * directs du type en contexte) ; liste vide sans preuve.
     */
    internal fun superDefinition(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): List<TargetSuperKotlin> {
        // 1. Le chemin MEMBRE : la déclaration outrepassante ou l'usage
        // résolu NON AMBIGU → le même-nommé dans chaque supertype transitif.
        val targetsMember = pathMember(document, uri, move, assembly)
        if (targetsMember.isNotEmpty()) return targetsMember

        // 2. La retombée TYPE : le type en contexte (référence de type, à
        // défaut la classe englobante) → ses supertypes DIRECTS écrits.
        return pathType(document, uri, move, assembly)
    }

    // ------------------------------------------------------------------
    // Le chemin MEMBRE.
    // ------------------------------------------------------------------

    /**
     * Le chemin MEMBRE : la cible (nom, type déclarant) puis le
     * même-nommé dans chaque supertype TRANSITIF projet du déclarant.
     */
    private fun pathMember(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): List<TargetSuperKotlin> {
        val tree = document.tree
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        val token = tokenIdentifierA(tree.node, move) ?: return emptyList()

        // La DÉCLARATION au site : un MEMBRE (corps de classe ou propriété
        // de constructeur) — la déclaration OUTREPASSANTE désignée.
        val site = declarationMemberAuSite(tree, token)
        if (site != null) {
            return targetsSameNomme(site.name, site.fqcnDeclaring, assembly)
        }

        // L'USAGE RÉSOLU NON AMBIGU : un sélecteur QUALIFIÉ dont le nom vit
        // dans EXACTEMENT UN type de la chaîne du récepteur (deux homonymes
        // = ambiguïté, borne O3 : le moteur ne présage jamais), ou un nom
        // NU dont la pile des this porte le membre avec la même unicité.
        val usage = usageMemberA(tree, uri, token, assembly) ?: return emptyList()
        return targetsSameNomme(usage.name, usage.fqcnDeclaring, assembly)
    }

    /** Un site de déclaration MEMBRE (nom + FQCN de la classe porteuse). */
    private class SiteMember(
        internal val name: String,
        internal val fqcnDeclaring: String,
    )

    /** La déclaration MEMBRE dont le NOM est sous le caret (ou `null`). */
    private fun declarationMemberAuSite(tree: KtFile, token: TokenRaw): SiteMember? {
        var result: SiteMember? = null
        var depth = Int.MAX_VALUE
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()

        fun walk(node: NodeTree, path: List<String>, inMember: Boolean) {
            val tokenName = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
            val isMember = node.kind == KtNodeTypes.FUN ||
                node.kind == KtNodeTypes.PROPERTY ||
                node.kind == KtNodeTypes.ENUM_ENTRY
            if (isMember && inMember && tokenName != null &&
                tokenName.start == token.start && tokenName.end == token.end
            ) {
                val taille = node.end - node.start
                if (taille < depth) {
                    depth = taille
                    val fqcn = (listOf(pkg) + path).filter { it.isNotEmpty() }.joinToString(".")
                    if (fqcn.isNotEmpty()) {
                        result = SiteMember(name = tokenName.text, fqcnDeclaring = fqcn)
                    }
                }
            }
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                    val name = tokenName?.text ?: return
                    for (child in node.children) {
                        walk(
                            child,
                            path + name,
                            child.kind == KtNodeTypes.CLASS_BODY ||
                                child.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR ||
                                child.kind == KtNodeTypes.VALUE_PARAMETER_LIST,
                        )
                    }
                }
                else -> {
                    for (child in node.children) {
                        // Un BLOC de fonction N'EST PAS un corps de classe :
                        // les locales d'une méthode ne sont pas des membres.
                        walk(child, path, inMember && child.kind != KtNodeTypes.BLOCK)
                    }
                }
            }
        }
        for (child in tree.node.children) walk(child, emptyList(), false)
        return result
    }

    /** Un usage de membre résolu non ambigu (nom + FQCN du déclarant). */
    private class UsageMember(
        internal val name: String,
        internal val fqcnDeclaring: String,
    )

    /**
     * L'USAGE DE MEMBRE sous le caret, résolu NON AMBIGU : un sélecteur
     * QUALIFIÉ (`a.run()`) par le typage du récepteur, un nom NU par la
     * pile des this — le nom doit vivre dans EXACTEMENT UN type de la
     * chaîne du récepteur (deux homonymes = ambiguïté, borne O3).
     */
    private fun usageMemberA(
        tree: KtFile,
        uri: String,
        token: TokenRaw,
        assembly: OccurrencesProuvees.Assembly,
    ): UsageMember? {
        val univers = assembly.universOf(uri) ?: return null
        val name = nameReferenceA(tree.node, token) ?: return null

        // Le récepteur du sélecteur qualifié couvrant le jeton (ou `null`
        // pour un nom nu).
        val receiver = receiverOfSelector(tree.node, token)
        val typeReceiver: TypeProject = when {
            receiver != null -> {
                val link = assembly.linkA(uri, receiver.start) ?: return null
                when (val type = TypingBound.typeOfLexpression(receiver, univers, link)) {
                    is TypeValue.Project -> type.type
                    else -> return null
                }
            }
            else -> {
                val link = assembly.linkA(uri, token.start) ?: return null
                val stack = Couches.aPosition(tree, univers, link, token.start)
                val owner = stack.member(name)?.ownerFqcn ?: return null
                assembly.model.type(owner) ?: return null
            }
        }

        // La garde d'AMBIGUÏTÉ (borne O3) : le nom doit vivre dans
        // EXACTEMENT UN type de la chaîne du récepteur — deux homonymes
        // (un override ET sa déclaration) rendent le silence : le moteur
        // ne présage JAMAIS le membre d'un récepteur de type projet.
        val chain = chainTransitive(typeReceiver, assembly)
        val holders = chain.filter { type -> type.members.any { it.name == name } }
        if (holders.size != 1) return null
        return UsageMember(name = name, fqcnDeclaring = holders.single().fqcn)
    }

    /** Le RÉCEPTEUR du sélecteur qualifié couvrant le jeton (ou `null`). */
    private fun receiverOfSelector(root: NodeTree, token: TokenRaw): NodeTree? {
        var receiver: NodeTree? = null
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION ||
                node.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION
            ) {
                val rec = node.children.firstOrNull()
                val sel = node.children.lastOrNull()
                if (rec != null && sel != null && rec !== sel && sel.start <= token.start && token.end <= sel.end) {
                    receiver = rec
                }
            }
            for (child in node.children) walk(child)
        }
        walk(root)
        return receiver
    }

    /**
     * Les cibles du MÊME-NOMMÉ : chaque supertype TRANSITIF projet du
     * déclarant qui DÉCLARE un membre du même nom — `« nom  ·  Simple »`,
     * triées par libellé (l'ordre du picker).
     */
    private fun targetsSameNomme(
        name: String,
        fqcnDeclaring: String,
        assembly: OccurrencesProuvees.Assembly,
    ): List<TargetSuperKotlin> {
        val declaring = assembly.model.type(fqcnDeclaring) ?: return emptyList()
        val result = mutableListOf<TargetSuperKotlin>()
        for (superType in chainTransitive(declaring, assembly).drop(1)) {
            if (superType.members.none { it.name == name }) continue
            val uriSuper = superType.uri ?: continue
            val treeSuper = assembly.treeOf(uriSuper) ?: continue
            val pkgSuper = treeSuper.directivePackage()?.nameQualifie().orEmpty()
            val range = OccurrencesProuvees.siteMemberOf(treeSuper, pkgSuper, superType.fqcn, name)
                ?: continue
            result.add(
                TargetSuperKotlin(
                    uri = uriSuper,
                    label = "$name  ·  ${superType.nameSimple}",
                    range = range,
                ),
            )
        }
        return result.sortedBy { it.label }
    }

    // ------------------------------------------------------------------
    // Le chemin TYPE (la retombée).
    // ------------------------------------------------------------------

    /**
     * Le chemin TYPE : le type EN CONTEXTE (la référence de type sous le
     * caret, à défaut la classe ENGLOBANTE) → ses supertypes DIRECTS
     * ÉCRITS, prouvés par FQCN dans le fichier du type — `« Simple  ·
     * paquet »`.
     */
    private fun pathType(
        document: DocumentOpened,
        uri: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): List<TargetSuperKotlin> {
        val tree = document.tree
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()
        val token = tokenIdentifierA(tree.node, move) ?: return emptyList()

        // Le type en contexte : la référence de TYPE sous le caret (ou le
        // nom d'une DÉCLARATION DE TYPE — le type lui-même), à défaut la
        // classe ENGLOBANTE du caret.
        val typeContext = typeEnContext(tree, pkg, token, assembly)
            ?: classEnglobante(tree, pkg, move, assembly)
            ?: return emptyList()

        // Ses supertypes DIRECTS ÉCRITS, résolus PAR FQCN dans le fichier
        // DU TYPE (les imports de SON fichier — jamais par homonymie).
        val uriType = typeContext.uri ?: return emptyList()
        val treeType = assembly.treeOf(uriType) ?: return emptyList()
        val pkgType = treeType.directivePackage()?.nameQualifie().orEmpty()
        val nodeType = typeNodeOf(treeType, typeContext, pkgType) ?: return emptyList()
        val result = mutableListOf<TargetSuperKotlin>()
        for (ecrit in ModelProject.supertypesEcrits(nodeType)) {
            val superType = NavigationTypes.typeOfNameEcrit(ecrit, treeType, pkgType, assembly)
                ?: continue
            val uriSuper = superType.uri ?: continue
            val treeSuper = assembly.treeOf(uriSuper) ?: continue
            val pkgSuper = treeSuper.directivePackage()?.nameQualifie().orEmpty()
            val range = NavigationTypes.rangeNameOfType(treeSuper, pkgSuper, superType.fqcn)
                ?: continue
            result.add(
                TargetSuperKotlin(
                    uri = uriSuper,
                    label = "${superType.nameSimple}  ·  $pkgSuper",
                    range = range,
                ),
            )
        }
        return result
    }

    /**
     * Le TYPE EN CONTEXTE sous le caret : une référence de TYPE (le jeton
     * vit dans une TYPE_REFERENCE) ou le nom d'une déclaration de type —
     * résolu par les imports du fichier du curseur ; `null` sinon.
     */
    private fun typeEnContext(
        tree: KtFile,
        pkg: String,
        token: TokenRaw,
        assembly: OccurrencesProuvees.Assembly,
    ): TypeProject? {
        val inTypeReference = referenceOfTypeA(tree.node, token)
        if (inTypeReference) {
            val name = nameReferenceA(tree.node, token) ?: return null
            return NavigationTypes.typeOfNameEcrit(name, tree, pkg, assembly)
        }
        // Le nom d'une DÉCLARATION DE TYPE : le type lui-même.
        val declaration = declarationTypeAuSite(tree, token)
        if (declaration != null) {
            return NavigationTypes.typeOfNameEcrit(declaration, tree, pkg, assembly)
        }
        return null
    }

    /** La référence sous le jeton vit-elle dans une TYPE_REFERENCE ? */
    private fun referenceOfTypeA(root: NodeTree, token: TokenRaw): Boolean {
        var found = false
        fun walk(node: NodeTree, inType: Boolean) {
            if (token.start < node.start || token.end > node.end) return
            if (inType && node.kind == KtNodeTypes.REFERENCE_EXPRESSION &&
                node.start == token.start && node.end == token.end
            ) {
                found = true
            }
            for (child in node.children) {
                walk(child, inType || child.kind == KtNodeTypes.TYPE_REFERENCE)
            }
        }
        walk(root, false)
        return found
    }

    /** Le nom d'une DÉCLARATION DE TYPE sous le jeton (ou `null`). */
    private fun declarationTypeAuSite(tree: KtFile, token: TokenRaw): String? {
        var name: String? = null
        var depth = Int.MAX_VALUE
        fun walk(node: NodeTree) {
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION, KtNodeTypes.TYPEALIAS -> {
                    val tokenName = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                    if (tokenName != null && tokenName.start == token.start && tokenName.end == token.end) {
                        val taille = node.end - node.start
                        if (taille < depth) {
                            depth = taille
                            name = tokenName.text
                        }
                    }
                }
                else -> Unit
            }
            for (child in node.children) walk(child)
        }
        walk(tree.node)
        return name
    }

    /**
     * La CLASSE ENGLOBANTE du caret : le type déclaré le plus profond
     * couvrant la position, résolu dans le modèle par son FQCN.
     */
    private fun classEnglobante(
        tree: KtFile,
        pkg: String,
        move: Int,
        assembly: OccurrencesProuvees.Assembly,
    ): TypeProject? {
        var fqcn: String? = null
        fun walk(node: NodeTree, path: List<String>) {
            if (move < node.start || move > node.end) return
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                    val name = node.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text ?: return
                    fqcn = (listOf(pkg) + path + name)
                        .filter { it.isNotEmpty() }
                        .joinToString(".")
                    for (child in node.children) {
                        if (child.kind == KtNodeTypes.CLASS_BODY) walk(child, path + name)
                    }
                }
                else -> {
                    for (child in node.children) walk(child, path)
                }
            }
        }
        walk(tree.node, emptyList())
        return fqcn?.let { assembly.model.type(it) }
    }

    /**
     * Le NŒUD de déclaration du type dans SON arbre (pour lire ses
     * supertypes ÉCRITS) — recherché par FQCN.
     */
    private fun typeNodeOf(tree: KtFile, type: TypeProject, pkg: String): NodeTree? {
        val suffix = if (pkg.isEmpty()) type.fqcn else type.fqcn.removePrefix("$pkg.")
        val segments = suffix.split('.').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        var result: NodeTree? = null
        fun walk(node: NodeTree, pathCurrent: List<String>) {
            when (node.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                    val nameDecl = node.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text ?: return
                    if (pathCurrent + nameDecl == segments) {
                        result = node
                        return
                    }
                    for (child in node.children) {
                        if (child.kind == KtNodeTypes.CLASS_BODY) walk(child, pathCurrent + nameDecl)
                    }
                }
                else -> {
                    for (child in node.children) walk(child, pathCurrent)
                }
            }
        }
        walk(tree.node, emptyList())
        return result
    }

    // ------------------------------------------------------------------
    // Les aides.
    // ------------------------------------------------------------------

    /**
     * La CHAÎNE TRANSITIVE des supertypes PROJET d'un type : le type
     * lui-même puis chaque supertype ÉCRIT résolu PAR FQCN dans le
     * fichier de SON sous-type (garde de cycle, ordre de fermeture —
     * les maillons classpath sont ABSENTS, jamais devinés).
     */
    private fun chainTransitive(type: TypeProject, assembly: OccurrencesProuvees.Assembly): List<TypeProject> {
        val chain = mutableListOf<TypeProject>()
        val visites = HashSet<String>()
        fun close(current: TypeProject) {
            if (!visites.add(current.fqcn)) return
            chain.add(current)
            val uriCurrent = current.uri ?: return
            val treeCurrent = assembly.treeOf(uriCurrent) ?: return
            val pkgCurrent = treeCurrent.directivePackage()?.nameQualifie().orEmpty()
            val node = typeNodeOf(treeCurrent, current, pkgCurrent) ?: return
            for (ecrit in ModelProject.supertypesEcrits(node)) {
                val superType = NavigationTypes.typeOfNameEcrit(ecrit, treeCurrent, pkgCurrent, assembly)
                if (superType != null) close(superType)
            }
        }
        close(type)
        return chain
    }

    /**
     * Le NOM de la référence qui couvre le jeton (le texte canonique de
     * la production de référence couvrante).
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
