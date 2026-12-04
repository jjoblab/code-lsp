// CodeIDE — complétion de NOM au point (module :kotlin, étage 3 vague 3a —
// ADR 0113 : le régime de repli honnête du pipeline ; le germe de la vague
// 2e/2f s'étend en propositions RICHES — natures, détails, mots-clés,
// auto-import des types du classpath). Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.resolve.KindMemberInherited
import jo.codeide.lsp.kotlin.resolve.KindTypeProject
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.StackThis
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import jo.codeide.lsp.kotlin.resolve.ViewJvmMembers
import jo.codeide.lsp.kotlin.index.ViewCallables
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le régime de NOM (étage 3 — ADR 0113) : le caret vit dans un
 * identifiant SANS sélecteur qualifié — le régime de repli honnête du
 * pipeline. Les sources, dans l'ordre de rencontre :
 *
 *  1. les PARAMÈTRES et LOCALES de la région porteuse (portée de frappe) ;
 *  2. les MEMBRES du récepteur IMPLICITE (pile des this — `with`/`apply`,
 *     classes englobantes, objets anonymes) ;
 *  3. les TYPES du projet (nom simple) ;
 *  4. le catalogue KP8 (types bien connus des paquets par défaut) ;
 *  5. les APPELABLES de premier niveau de l'index (par préfixe, bornés) ;
 *  6. les TYPES du classpath par préfixe (auto-import : FQCN en détail et
 *     en import éditable) ;
 *  7. les MOTS-CLÉ du langage (liste finie — toujours proposés, même à
 *     préfixe vide : c'est le témoin visible du régime de repli, fiche
 *     043).
 *
 * Les sources INFINIES (index, classpath) ne se consultent qu'à préfixe
 * NON VIDE (le germe 2e est resté honnête : jamais l'avalanche du préfixe
 * vide — les mots-clés seuls y vivent).
 */
internal object CompletionNames {

    /** La limite des propositions de l'index par préfixe (miroir du germe 2e). */
    private const val LIMIT_INDEX: Int = 24

    /**
     * V-A — la borne du catalogue KP8 à préfixe VIDE (ordre alphabétique
     * déterministe) : le plafond d'affichage laisse vivre le TÉMOIN
     * mots-clés du régime de repli (fiche 043) quand le catalogue s'élargit.
     */
    private const val LIMIT_CATALOG_VIDE: Int = 80

    /**
     * Les MOTS-CLÉ proposés au régime de nom : le vocabulaire STATEMENT et
     * DÉCLARATION du langage (mots durs et modificateurs utiles à une
     * position d'identifiant — liste FINIE, jamais l'avalanche).
     */
    private val WORDS_KEYS: List<String> = listOf(
        "as", "break", "by", "class", "companion", "const", "continue", "data",
        "do", "else", "enum", "expect", "actual", "false", "final", "for",
        "fun", "if", "import", "in", "init", "interface", "internal", "is",
        "lateinit", "null", "object", "open", "override", "package",
        "private", "protected", "public", "return", "sealed", "super",
        "suspend", "this", "throw", "true", "try", "typealias", "val",
        "var", "when", "while",
    )

    /**
     * Collecte les propositions du régime de NOM au point.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves (document + scan + index) ;
     * @param liaison la liaison de la région porteuse ;
     * @param pile la pile des this au caret ;
     * @param deplacement l'offset du caret ;
     * @param index la vue des appelables (`null` = guichet muet) ;
     * @param vueJvm la vue JVM (`null` = pas d'annuaire de types) ;
     * @return les propositions (non filtrées par plafond — le pipeline
     * arrange) ; liste vide sans sources.
     */
    internal fun collect(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis,
        move: Int,
        index: ViewCallables?,
        viewJvm: ViewJvmMembers?,
    ): List<ProposalKotlin> {
        val prefix = CompletionContexts.prefixAuPoint(tree.node, move)
        val proposals = LinkedHashMap<String, ProposalKotlin>()

        fun place(label: String, nature: NatureProposalKotlin, detail: String? = null, fqcnImport: String? = null) {
            if (label.isEmpty() || label in proposals) return
            if (prefix.isNotEmpty() && !label.startsWith(prefix)) return
            proposals[label] = ProposalKotlin(
                label = label,
                nature = nature,
                detail = detail,
                fqcnImport = fqcnImport,
            )
        }

        // 1. Les paramètres et locales de la région porteuse.
        for ((label, nature, detail) in localesAndParameters(tree.node, move)) {
            place(label, nature, detail)
        }

        // 2. Les membres du récepteur IMPLICITE (pile des this).
        for (member in stack.membersDetaillesSomeCouches) {
            when (member.kind) {
                KindMemberInherited.FUNCTION -> place(member.name, NatureProposalKotlin.FUNCTION)
                KindMemberInherited.PROPERTY ->
                    place(member.name, NatureProposalKotlin.PROPERTY, member.typeEcrit)
                KindMemberInherited.TYPE_NESTED -> place(member.name, NatureProposalKotlin.CLASSE)
            }
        }

        // 3. Les types du projet (nom simple — la nature fine se lit du
        // modèle par consultation : un nom simple peut être interface,
        // classe, objet ou enum).
        for (nameSimple in univers.model.typesPerNameSimple()) {
            place(nameSimple, natureOfTypeProject(univers, nameSimple))
        }

        // 3-bis. Les APPELABLES de premier niveau du projet (fiche 025 : la
        // complétion de nom dans un corps propose les déclarés par préfixe
        // — `charg` propose `chargerDonnees`).
        for (name in univers.model.namesCallables()) {
            place(name, NatureProposalKotlin.FUNCTION)
        }

        // 4. Le catalogue KP8 (types bien connus des paquets par défaut).
        //    V-A — à préfixe VIDE, la source se BORNE (ordre alphabétique
        //    déterministe, LIMITE_CATALOGUE_VIDE) : le plafond d'affichage
        //    doit laisser vivre le TÉMOIN mots-clés du régime de repli
        //    (fiche 043 — l'élargissement du catalogue par la vague V-A
        //    repoussait les mots-clés au-delà de la coupe).
        val catalog = if (prefix.isEmpty()) {
            UniversPreuves.CATALOG_TYPES_DEFAUT.sorted().take(LIMIT_CATALOG_VIDE)
        } else {
            UniversPreuves.CATALOG_TYPES_DEFAUT
        }
        for (name in catalog) {
            place(name, NatureProposalKotlin.CLASSE)
        }

        // Les sources INFINIES ne se consultent qu'à préfixe NON VIDE
        // (jamais l'avalanche du préfixe vide — miroir du germe 2e).
        if (prefix.isNotEmpty()) {
            // 5. Les appelables de premier niveau de l'index (bornés).
            if (index != null) {
                for (name in index.namesTopPerPrefix(prefix, LIMIT_INDEX)) {
                    val callables = index.topPerName(name)
                    val nature = when (callables.firstOrNull()?.kind) {
                        jo.codeide.lsp.kotlin.index.KindCallable.PROPERTY ->
                            NatureProposalKotlin.PROPERTY
                        else -> NatureProposalKotlin.FUNCTION
                    }
                    place(name, nature, callables.firstOrNull()?.typeResult)
                }
            }

            // 6. Les types du classpath (auto-import : FQCN en détail ET en
            // import éditable — l'hôte arbitre par import).
            if (viewJvm != null) {
                for (fqcn in viewJvm.fqcnPerPrefix(prefix, LIMIT_INDEX)) {
                    place(fqcn.substringAfterLast('.'), NatureProposalKotlin.CLASSE, fqcn, fqcn)
                }
            }
        }

        // 7. Les mots-clés (toujours proposés — le témoin du régime de
        // repli, fiche 043 : « le régime de nom reprend (mots-clés) »).
        WORDS_KEYS.forEach { place(it, NatureProposalKotlin.WORD_KEY) }

        return proposals.values.toList()
    }

    /**
     * La NATURE d'un type du projet par nom simple (interface ou classe —
     * objet, enum et classe Java se proposent comme classes).
     */
    private fun natureOfTypeProject(univers: UniversPreuves, nameSimple: String): NatureProposalKotlin {
        val type = univers.typeProjectOfNameEcrit(nameSimple) ?: return NatureProposalKotlin.CLASSE
        return if (type.kind == KindTypeProject.INTERFACE) {
            NatureProposalKotlin.INTERFACE
        } else {
            NatureProposalKotlin.CLASSE
        }
    }

    /**
     * Les LOCALES et PARAMÈTRES de la région porteuse du caret : les
     * paramètres de la fonction porteuse (toujours en portée) et les
     * propriétés LOCALES déclarées AVANT le caret (l'ombre interne gagne —
     * miroir de la liaison).
     *
     * @param racine la racine de l'arbre ;
     * @param deplacement l'offset du caret ;
     * @return les (libellé, nature, détail) en ordre du document.
     */
    private fun localesAndParameters(root: NodeTree, move: Int): List<Triple<String, NatureProposalKotlin, String?>> {
        val region = regionContenant(root, move) ?: return emptyList()
        val found = mutableListOf<Triple<String, NatureProposalKotlin, String?>>()

        // V-D — les paramètres des fonctions ENGLOBANTES : une propriété
        // LOCALE est une région propre, mais la portée Kotlin garde les
        // paramètres de la fonction porteuse visibles dans l'initialiseur
        // (KC-01 T3 : `val principale: Ecran = |` propose les paramètres
        // `accueil`/`titre` de la fonction). Les paramètres se lisent de
        // la plus profonde fonction englobante (l'ombre interne gagne).
        var functionPorteuse: NodeTree? = null
        fun findFunction(node: NodeTree, inRegion: Boolean) {
            if (inRegion && node.kind == KtNodeTypes.FUN) functionPorteuse = node
            if (move < node.start || move > node.end) return
            for (child in node.children) {
                findFunction(child, inRegion || node === region)
            }
        }
        // La marche depuis la racine : la dernière FUN couvrant le caret
        // (la plus profonde) gagne.
        fun walkFunctions(node: NodeTree) {
            if (move >= node.start && move <= node.end && node.kind == KtNodeTypes.FUN) {
                functionPorteuse = node
            }
            node.children.forEach(::walkFunctions)
        }
        walkFunctions(root)
        val porteuse = functionPorteuse
        val listParameters = porteuse?.children?.firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
        for (parameter in listParameters?.children.orEmpty()) {
            if (parameter.kind != KtNodeTypes.VALUE_PARAMETER) continue
            val name = nameOfDeclaration(parameter) ?: continue
            found.add(Triple(name, NatureProposalKotlin.PARAMETER, typeEcritOf(parameter)))
        }

        // Les propriétés locales déclarées avant le caret (dans la région
        // OU dans la fonction porteuse — la portée de frappe).
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.PROPERTY && node.end <= move) {
                nameOfDeclaration(node)?.let { name ->
                    found.add(Triple(name, NatureProposalKotlin.VARIABLE, typeEcritOf(node)))
                }
            }
            node.children.forEach(::walk)
        }
        if (porteuse != null) walk(porteuse) else walk(region)
        return found
    }

    /** Le nom déclaré d'un nœud (premier IDENTIFIER propre). */
    private fun nameOfDeclaration(node: NodeTree): String? =
        node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

    /** Le type ÉCRIT d'une déclaration paramètre/propriété (`null` sinon). */
    private fun typeEcritOf(node: NodeTree): String? =
        node.children
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.textCanonique
            ?.takeIf { it.isNotEmpty() }

    /**
     * La RÉGION contenant le point : la plus profonde déclaration de
     * fonction ou de propriété (miroir du germe 2a — les paramètres et les
     * locales y vivent).
     */
    private fun regionContenant(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.FUN || node.kind == KtNodeTypes.PROPERTY) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }
}
