// CodeIDE — quick-fix « IMPLÉMENTER LES MEMBRES MANQUANTS » (module
// :kotlin, étage 2 vague 2f — fiche 020 du cahier, chantier P1-C ADR
// 0229). Code NEUF jjoblab (clean-room) : la clôture des supertypes
// (PROJET par le modèle — membres ABSTRAITS seuls —, CLASSPATH par la vue
// JVM — getters/setters appariés en propriétés), la substitution des
// paramètres de type par la clause ÉCRITE, l'insertion après le dernier
// membre, le corps créé en fin d'en-tête, le corps vide remplacé.
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.QuickfixTextKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.KindMemberProject
import jo.codeide.lsp.kotlin.resolve.KindTypeProject
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.MemberProject
import jo.codeide.lsp.kotlin.resolve.TypeProject
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le générateur du correctif « implémenter les membres manquants » (pur —
 * aucun état, appelé sous verrou de lecture).
 *
 * ## Le contrat (fiche 020)
 *
 * - la CIBLE est une classe ou un objet du document (l'caret dans son
 *   nom) qui DÉCLARE des supertypes — une cible interface ou abstraite
 *   ELLE-MÊME ne reçoit RIEN (D3) ;
 * - les membres manquants viennent des supertypes PROJET (membres
 *   ABSTRAITS seuls — un membre concret du supertype n'est JAMAIS
 *   collecté) et des supertypes CLASSPATH (les méthodes de l'interface
 *   binaire, getters/setters APPARIÉS en propriétés) ;
 * - les paramètres de TYPE du supertype sont SUBSTITUÉS par la clause
 *   écrite (`: Depot<String>` → `T` devient `String`) ; une clause NUE
 *   sur un supertype GÉNÉRIQUE laisse le membre muet (D3) ;
 * - l'INSERTION se fait après le DERNIER membre du corps, dans un corps
 *   CRÉÉ en fin d'en-tête s'il est absent, ou REMPLACE un corps vide.
 */
internal object MembersManquants {

    /**
     * Calcule le correctif de la déclaration sous le point.
     *
     * @param document le document ouvert ;
     * @param univers l'univers des preuves (modèle + vue JVM) ;
     * @param deplacement l'offset du caret DANS le nom de la déclaration ;
     * @return le correctif ; liste vide sans cible, sans supertype ou sous
     * garde D3.
     */
    internal fun compute(
        document: DocumentOpened,
        univers: UniversPreuves,
        move: Int,
    ): List<QuickfixTextKotlin> {
        val target = declarationVisee(document.tree, move) ?: return emptyList()
        val name = target.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text ?: return emptyList()

        // La cible : classe ou objet CONCRET (une interface ou une classe
        // abstraite ne reçoit rien — le correctif vise l'IMPLÉMENTATEUR).
        val typeTarget = univers.model.typePerNameSimple(name, univers.pkg) ?: return emptyList()
        if (typeTarget.kind == KindTypeProject.INTERFACE || typeTarget.kind == KindTypeProject.ENUM) {
            return emptyList()
        }
        if (isIsAbstract(target)) return emptyList()

        // Les supertypes ÉCRITS avec leurs clauses (nom + arguments).
        val clauses = clausesSupertypes(target)
        if (clauses.isEmpty()) return emptyList()

        // Les membres DÉJÀ déclarés (par nom) — l'appariement par nom
        // suffit au correctif (les surcharges relèvent de la résolution).
        val deja = target.membersDeclares().toSet()

        val stubs = mutableListOf<String>()
        for (clause in clauses) {
            val supertype = univers.supertypeResolved(clause.name) ?: continue
            when (supertype) {
                is TypeValue.Project -> {
                    val substitution = substitutionOf(clause, supertype.type) ?: return emptyList()
                    for (member in supertype.type.members) {
                        if (member.kind == KindMemberProject.TYPE_NESTED) continue
                        if (!member.isAbstrait) continue
                        if (member.name in deja) continue
                        stubs.add(stubProject(member, substitution))
                    }
                }
                is TypeValue.Jvm -> {
                    val view = univers.viewJvm ?: return emptyList()
                    val fqcn = supertype.fqcn
                    if (!view.possedeClass(fqcn)) continue
                    for (stub in stubsClasspath(view, fqcn, deja)) stubs.add(stub)
                }
            }
        }
        if (stubs.isEmpty()) return emptyList()

        // Le rendu du correctif selon la forme du corps.
        val body = target.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY }
        val indentation = indentationOf(document.text, target.start)
        val bodyVide = body != null && body.children.none {
            it.kind == KtNodeTypes.FUN || it.kind == KtNodeTypes.PROPERTY ||
                it.kind == KtNodeTypes.CLASS || it.kind == KtNodeTypes.OBJECT_DECLARATION ||
                it.kind == KtNodeTypes.SECONDARY_CONSTRUCTOR || it.kind == KtNodeTypes.ENUM_ENTRY ||
                it.kind == KtNodeTypes.CLASS_INITIALIZER
        }
        return when {
            bodyVide -> listOf(
                QuickfixTextKotlin(
                    title = "Implémenter les membres manquants (${stubs.size})",
                    range = RangeText(body!!.start, body.end),
                    text = "{\n" + stubs.joinToString("\n") { "$indentation  $it" } + "\n$indentation}",
                ),
            )
            body == null -> listOf(
                QuickfixTextKotlin(
                    title = "Implémenter les membres manquants (${stubs.size})",
                    range = RangeText(target.end, target.end),
                    text = " {\n" + stubs.joinToString("\n") { "$indentation  $it" } + "\n$indentation}",
                ),
            )
            else -> {
                val last = body.children.lastOrNull { it.kind == KtNodeTypes.FUN || it.kind == KtNodeTypes.PROPERTY }
                    ?: body.children.lastOrNull()
                val point = (last?.end ?: body.start + 1).coerceAtMost(body.end - 1)
                listOf(
                    QuickfixTextKotlin(
                        title = "Implémenter les membres manquants (${stubs.size})",
                        range = RangeText(point, point),
                        text = "\n" + stubs.joinToString("\n") { "$indentation  $it" },
                    ),
                )
            }
        }
    }

    /** La déclaration de type visée par le caret (son NOM la couvre). */
    private fun declarationVisee(tree: KtFile, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.CLASS || node.kind == KtNodeTypes.OBJECT_DECLARATION) {
                val name = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                if (name != null && name.start <= move && move <= name.end) found = node
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return found
    }

    /** La cible porte-t-elle le modificateur `abstract` ? */
    private fun isIsAbstract(target: NodeTree): Boolean =
        target.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == KtTokens.ABSTRACT_MODIFIER } }

    /** Les noms des membres FUN/PROPERTY déjà déclarés dans le corps. */
    private fun NodeTree.membersDeclares(): List<String> {
        val body = children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY } ?: return emptyList()
        return body.children.mapNotNull { member ->
            when (member.kind) {
                KtNodeTypes.FUN, KtNodeTypes.PROPERTY ->
                    member.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                else -> null
            }
        }
    }

    /** Une clause de supertype écrite (nom + arguments de type écrits). */
    private class Clause(val name: String, val arguments: List<String>)

    /** Les clauses de supertypes écrites de la cible (avec arguments). */
    private fun clausesSupertypes(target: NodeTree): List<Clause> {
        val clause = target.children.firstOrNull { it.kind == KtNodeTypes.SUPER_TYPE_LIST } ?: return emptyList()
        val clauses = mutableListOf<Clause>()
        for (entry in clause.children) {
            if (entry.kind != KtNodeTypes.SUPER_TYPE_ENTRY &&
                entry.kind != KtNodeTypes.SUPER_TYPE_CALL_ENTRY
            ) {
                continue
            }
            val reference = entry.children
                .firstOrNull { it.kind == KtNodeTypes.CONSTRUCTOR_CALLEE }
                ?.children?.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                ?: entry.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                ?: continue
            val user = reference.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE } ?: continue
            val name = user.textCanonique.substringBefore('<').trim()
            if (name.isEmpty()) continue
            val arguments = user.children
                .firstOrNull { it.kind == KtNodeTypes.TYPE_ARGUMENT_LIST }
                ?.children?.filter { it.kind == KtNodeTypes.TYPE_PROJECTION }
                ?.mapNotNull { it.textCanonique.trim().removePrefix("*").ifEmpty { null } }
                .orEmpty()
            clauses.add(Clause(name, arguments))
        }
        return clauses
    }

    /**
     * La substitution des paramètres de type du supertype par la clause
     * ÉCRITE (`T` → `String`) ; `null` quand la clause est NUE sur un
     * supertype GÉNÉRIQUE (le membre reste muet, D3).
     */
    private fun substitutionOf(clause: Clause, supertype: TypeProject): Map<String, String>? {
        if (supertype.parametersType.isEmpty()) return emptyMap()
        if (clause.arguments.isEmpty()) return null
        return supertype.parametersType.zip(clause.arguments).toMap()
    }

    /** Le stub d'un membre ABSTAIT du projet (substitution appliquée). */
    private fun stubProject(member: MemberProject, substitution: Map<String, String>): String {
        val substitue = { name: String? -> name?.let { substitution[it] ?: it } }
        return if (member.kind == KindMemberProject.FUNCTION) {
            val parameters = member.parameters.joinToString(", ") { parameter ->
                val type = substitue(parameter.typeEcrit) ?: "?"
                if (parameter.name == null) type else "${parameter.name}: $type"
            }
            val result = substitue(member.typeResultNomme)
            if (result == null || result == "Unit") {
                "override fun ${member.name}($parameters) = TODO(\"${member.name}\")"
            } else {
                "override fun ${member.name}($parameters): $result = TODO(\"${member.name}\")"
            }
        } else {
            "override val ${member.name}: ${substitue(member.typeResultNomme) ?: "?"} get() = TODO(\"${member.name}\")"
        }
    }

    /** Les stubs des membres d'une interface du CLASSPATH (vue JVM). */
    private fun stubsClasspath(
        view: jo.codeide.lsp.kotlin.resolve.ViewJvmMembers,
        fqcn: String,
        deja: Set<String>,
    ): List<String> {
        val declares = view.membersDeclares(fqcn) ?: return emptyList()
        val stubs = mutableListOf<String>()
        val apparies = mutableSetOf<String>()
        for (member in declares.members) {
            if (member.name in deja) continue
            if (!member.isField && member.isAbstrait) {
                // Getters/setters APPARIÉS en propriété (ADR 0219).
                if (member.name.startsWith("get") && member.name.length > 3) {
                    val property = member.name.substring(3).replaceFirstChar { it.lowercaseChar() }
                    val type = member.result() ?: continue
                    val aSetter = declares.members.any {
                        it.name == "set" + member.name.substring(3) && !it.isField && it.isAbstrait
                    }
                    if (property in deja) continue
                    apparies.add("set" + member.name.substring(3))
                    val kind = if (aSetter) "var" else "val"
                    stubs.add(
                        "override $kind $property: ${type.substringAfterLast('.')}" +
                            " get() = TODO(\"$property\")",
                    )
                    continue
                }
                if (member.name in apparies) continue
                if (member.name.startsWith("set") && member.name.length > 3) continue
                val parameters = member.parameters()?.joinToString(", ") { it.substringAfterLast('.') }.orEmpty()
                val result = member.result()
                val resultSimple = result?.let { ": " + it.substringAfterLast('.') }.orEmpty()
                val body = if (result == null || result == "kotlin.Unit") "" else resultSimple
                stubs.add(
                    "override fun ${member.name}($parameters)$body = TODO(\"${member.name}\")",
                )
            }
        }
        return stubs
    }

    /** L'indentation (préfixe blanc) de la ligne du décalage donné. */
    private fun indentationOf(text: CharSequence, offset: Int): String {
        val startLine = (0 until offset).lastOrNull { text[it] == '\n' }?.plus(1) ?: 0
        val line = text.substring(startLine, offset)
        return line.takeWhile { it == ' ' || it == '\t' }
    }
}
