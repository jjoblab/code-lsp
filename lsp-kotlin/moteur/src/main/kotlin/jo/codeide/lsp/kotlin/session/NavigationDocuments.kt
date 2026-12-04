// CodeIDE — navigation d'un document Kotlin (module :kotlin, étage 2 vague
// 2e). Code NEUF jjoblab (clean-room — contrat : fiches 031/025 du cahier :
// go-to-definition de l'usage commonMain vers l'`expect` KMP, symboles de
// document d'un fichier Compose-like, références d'une fonction projet).
// Chaîne conservatrice miroir du survol : document courant → documents
// ouverts → scan des racines (URI de fichier + plage du nom).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.api.KindSymbolKotlin
import jo.codeide.lsp.kotlin.api.SymbolDocumentKotlin
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.FabriqueKt
import jo.codeide.lsp.kotlin.parse.kt.KtClass
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.KtFunction
import jo.codeide.lsp.kotlin.parse.kt.KtProperty
import jo.codeide.lsp.kotlin.parse.kt.KtTypealias
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * La navigation d'un document ouvert (pur — aucun état, appelé sous verrou
 * de lecture) : DÉFINITION du nom sous le point, SYMBOLES du document et
 * RÉFÉRENCES du nom sous le point.
 *
 * ## Les chaînes conservatrices (miroir du survol, fiche 049)
 *
 * - **Définition** : le caret désigne un IDENTIFIANT ; la déclaration se
 *   cherche dans le document courant (le SITE désigné d'abord, puis la
 *   première déclaration du même nom), puis les autres documents ouverts,
 *   puis le SCAN des racines (l'URI de fichier du scanner + la plage du
 *   nom — fiche 031 : l'usage commonMain va vers l'`expect`).
 * - **Symboles** : les déclarations NOMMÉES du document en ordre du
 *   document, récursivement (premier niveau + membres) — liste PLATE (la
 *   hiérarchie relève du classement de l'étage 3).
 * - **Références** : le site de déclaration (s'il vit dans le document)
 *   puis chaque RÉFÉRENCE du même nom dans le document — périmètre
 *   DOCUMENT, honnête (les usages des sources externes relèvent de
 *   l'étage 3).
 *
 * Introuvable ⇒ liste vide (silence honnête D3 — jamais d'exception).
 */
internal object NavigationDocuments {

    /**
     * Le jeton nom du PARAMÈTRE de la fonction englobante portant ce nom
     * (la portée paramètre précède TOUTE autre résolution — un usage dans
     * une fonction désigne son paramètre avant toute propriété homonyme).
     *
     * @param fichier l'arbre du document ;
     * @param deplacement l'offset de l'usage ;
     * @param nom le nom cherché ;
     * @return le jeton du nom du paramètre ; `null` si aucune fonction
     * englobante ne porte ce paramètre.
     */
    private fun parameterEnglobant(file: KtFile, move: Int, name: String): TokenRaw? {
        // La chaîne des ancêtres du point : les fonctions FUN couvrantes,
        // de la PLUS PROCHE à la plus externe.
        var current: NodeTree = file.node
        val functions = mutableListOf<NodeTree>()
        while (move >= current.start && move < current.end) {
            val child = current.children.firstOrNull { it.start <= move && move < it.end } ?: break
            if (child.kind == KtNodeTypes.FUN) functions.add(child)
            current = child
        }
        // La plus proche d'abord (l'ombrage des portées imbriquées).
        for (function in functions.asReversed()) {
            val list = function.children.firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST } ?: continue
            for (parameter in list.children.filter { it.kind == KtNodeTypes.VALUE_PARAMETER }) {
                val token = parameter.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER && it.text == name }
                if (token != null) return token
            }
        }
        return null
    }

    /**
     * Rend les emplacements de DÉFINITION du nom sous le point.
     *
     * @param cible le document ouvert visé ;
     * @param uriCible l'identifiant du document visé ;
     * @param autres les autres documents ouverts (URI + document, ordre
     * d'ouverture) ;
     * @param scan le scan des racines publié (L1) — `null` tant qu'aucun
     * rafraichirSources n'a abouti ;
     * @param deplacement l'offset du caret DANS l'identifiant usage ;
     * @return les emplacements (le premier est le meilleur candidat) ;
     * liste vide sans identifiant ou sans déclaration trouvable.
     */
    internal fun definition(
        target: DocumentOpened,
        uriTarget: String,
        others: List<Pair<String, DocumentOpened>>,
        scan: ScanSources?,
        move: Int,
        external: List<Pair<String, String>> = emptyList(),
        univers: UniversPreuves? = null,
    ): List<LocationKotlin> {
        val identifiant = tokenIdentifierA(target.tree.node, move) ?: return emptyList()
        val name = identifiant.text

        // 0. Le PARAMÈTRE de la fonction englobante portant ce nom (la
        // portée la plus proche l'emporte — comportement IDE : `repository`
        // dans `EcranNoteRepository(repository: NoteRepository)` désigne
        // SON paramètre, jamais une propriété homonyme d'un autre fichier).
        parameterEnglobant(target.tree, move, name)?.let { token ->
            return listOf(LocationKotlin(uri = uriTarget, range = RangeText(token.start, token.end)))
        }

        // 1. Le document courant : le SITE de déclaration désigné d'abord
        // (le caret SUR le nom d'une déclaration), puis la première
        // déclaration du même nom.
        val declarations = HoverDocuments.declarationsRecursives(target.tree)
        val auSite = declarations.firstOrNull { declaration ->
            tokenName(declaration)?.let { it.start == identifiant.start && it.end == identifiant.end } == true
        }
        if (auSite != null) {
            return locationsOf(auSite, uriTarget)
        }
        declarations.firstOrNull { it.name() == name }?.let { result ->
            return locationsOf(result, uriTarget)
        }

        // 2. Les autres documents ouverts (ordre d'ouverture).
        for ((uriOther, document) in others) {
            HoverDocuments.declarationsRecursives(document.tree)
                .firstOrNull { it.name() == name }
                ?.let { return locationsOf(it, uriOther) }
        }

        // 3. Les déclarations externes du scan (L1) — l'URI de fichier du
        // scanner et la plage du nom (fiche 031 : l'usage va vers
        // l'`expect` de commonMain).
        val externe = scan?.declaration(name)
        if (externe != null) {
            val range = externe.rangeName ?: return emptyList()
            return listOf(LocationKotlin(uri = externe.uri, range = range))
        }

        // 4. Les types du MODÈLE externe (vague 2f — fiche 047 : la
        // définition d'une référence Kotlin OUVRE LE JAVA du scan ; la
        // classe ViewBinding ouvre le FICHIER DE LAYOUT — l'URI portée par
        // la contribution, la plage nulle d'une source non lue).
        for ((nameSimple, uriExterne) in external) {
            if (nameSimple == name && uriExterne.isNotEmpty()) {
                return listOf(LocationKotlin(uri = uriExterne, range = RangeText(0, 0)))
            }
        }

        // 5. Les APPELABLES de premier niveau du CLASSPATH (miroir
        // signature/survol) : un nom IMPORTÉ (`padding`, `Text`) ou visible
        // par défaut désigne la FAÇADE DE FICHIER du jar porteur — l'URI
        // `jar:…!/TextKt.class` (comportement IDE : la définition d'une
        // bibliothèque ouvre le jar décompilé). La visibilité suit la
        // portée Kotlin : paquet du document, paquets importés, défauts.
        if (univers != null) {
            val visible = HashSet<String>(UniversPreuves.PKGS_DEFAUT)
            visible.add(univers.pkg)
            for (directive in target.tree.imports()) {
                val path = directive.nameQualifie() ?: continue
                visible.add(
                    if (directive.isJoker()) path else path.substringBeforeLast('.', ""),
                )
            }
            val callable = univers.index?.topPerName(name)
                ?.firstOrNull { it.pkg in visible }
            if (callable != null) {
                val jar = univers.viewJvm?.fileHolder(callable.container)
                if (jar != null) {
                    return listOf(
                        LocationKotlin(
                            uri = "jar:file:${jar.absolutePath}!/${callable.container.replace('.', '/')}.class",
                            range = RangeText(0, 0),
                        ),
                    )
                }
            }
        }
        return emptyList()
    }

    /**
     * Rend les SYMBOLES du document (le plan du fichier).
     *
     * @param cible le document ouvert visé ;
     * @return les symboles en ordre du document ; liste vide sans
     * déclaration nommée.
     */
    internal fun symbols(target: DocumentOpened): List<SymbolDocumentKotlin> {
        val result = mutableListOf<SymbolDocumentKotlin>()
        for (declaration in HoverDocuments.declarationsRecursives(target.tree)) {
            val name = declaration.name() ?: continue
            val token = tokenName(declaration) ?: continue
            result.add(
                SymbolDocumentKotlin(
                    name = name,
                    kind = kindOf(declaration),
                    range = RangeText(declaration.node.start, declaration.node.end),
                    rangeName = RangeText(token.start, token.end),
                ),
            )
        }
        return result
    }

    /**
     * Rend les RÉFÉRENCES du nom sous le point : le site de déclaration
     * (s'il vit dans le document) puis chaque référence du même nom, en
     * ordre du document.
     *
     * @param cible le document ouvert visé ;
     * @param uriCible l'identifiant du document visé ;
     * @param deplacement l'offset du caret DANS le nom (usage ou
     * déclaration) ;
     * @return les emplacements ; liste vide sans identifiant ou sans
     * occurrence.
     */
    internal fun occurrences(
        target: DocumentOpened,
        uriTarget: String,
        move: Int,
    ): List<LocationKotlin> {
        val identifiant = tokenIdentifierA(target.tree.node, move) ?: return emptyList()
        val name = identifiant.text
        val result = mutableListOf<LocationKotlin>()

        // Les SITES de déclaration du document portant ce nom.
        for (declaration in HoverDocuments.declarationsRecursives(target.tree)) {
            if (declaration.name() != name) continue
            tokenName(declaration)?.let { token ->
                result.add(LocationKotlin(uri = uriTarget, range = RangeText(token.start, token.end)))
            }
        }

        // Les RÉFÉRENCES du même nom (expressions de référence — les
        // callee d'appels comprises), en ordre du document.
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.REFERENCE_EXPRESSION && node.textCanonique == name) {
                result.add(LocationKotlin(uri = uriTarget, range = RangeText(node.start, node.end)))
            }
            node.children.forEach(::walk)
        }
        walk(target.tree.node)
        return result
    }

    /** Les emplacements d'une déclaration du DOCUMENT (plage du nom seul). */
    private fun locationsOf(declaration: KtDeclaration, uri: String): List<LocationKotlin> {
        val token = tokenName(declaration) ?: return emptyList()
        return listOf(LocationKotlin(uri = uri, range = RangeText(token.start, token.end)))
    }

    /** Le genre NEUTRE d'une déclaration typée. */
    private fun kindOf(declaration: KtDeclaration): KindSymbolKotlin = when (declaration) {
        is KtFunction -> KindSymbolKotlin.FUNCTION
        is KtProperty -> KindSymbolKotlin.PROPERTY
        is KtTypealias -> KindSymbolKotlin.TYPEALIAS
        is jo.codeide.lsp.kotlin.parse.kt.KtObject -> KindSymbolKotlin.OBJET
        is KtClass -> when (declaration.kindClass) {
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.CLASSE -> KindSymbolKotlin.CLASSE
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.INTERFACE -> KindSymbolKotlin.INTERFACE
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.ENUM -> KindSymbolKotlin.ENUM
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.OBJET -> KindSymbolKotlin.OBJET
        }
        else -> KindSymbolKotlin.CLASSE
    }

    /** Le jeton NOM d'une déclaration (premier identifiant propre). */
    private fun tokenName(declaration: KtDeclaration): TokenRaw? {
        return declaration.node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
    }

    /** Le jeton IDENTIFIER qui contient l'offset du caret. */
    private fun tokenIdentifierA(root: NodeTree, move: Int): TokenRaw? {
        var found: TokenRaw? = null
        fun walk(n: NodeTree) {
            for (token in n.tokensPropres) {
                if (token.kind == KtTokens.IDENTIFIER && token.start <= move && move < token.end) {
                    found = token
                }
            }
            n.children.forEach { walk(it) }
        }
        walk(root)
        return found
    }
}
