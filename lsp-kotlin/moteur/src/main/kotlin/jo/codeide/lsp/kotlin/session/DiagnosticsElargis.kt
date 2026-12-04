// CodeIDE — diagnostics ÉLARGIS par décidabilité (module :kotlin, vague
// V-C — ADR 0125 : les familles SANS inférence d'abord — `when` non
// exhaustif sur enum, appel `suspend` hors contexte — puis la contrainte
// simple de types projet). Code NEUF jjoblab (clean-room — bornologie :
// chaque preuve se décide sur l'arbre + le modèle ; `@Suppress` est SERVI
// (GK-021) : une annotation `@Suppress(code)` sur une déclaration
// englobante éteint le code dans SA région).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.resolve.TypingBound
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.KindTypeProject
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens

/**
 * Les familles ÉLARGIES (V-C) de la passe des diagnostics — appelée sous
 * la garde par déclaration (miroir de [DiagnosticsTypage]) :
 *
 * - `kt.whenNonExhaustif` : un `when` utilisé en EXPRESSION (initialiseur
 *   de propriété, `return`, argument) sur un sujet ENUM TYPÉ (projet ou
 *   classpath binaire — superclasse `java.lang.Enum`) dont les entrées ne
 *   sont pas toutes couvertes et sans branche `else` ;
 * - `kt.suspendHorsContexte` : l'appel nu d'une fonction `suspend`
 *   PROUVÉE du projet (le modificateur est écrit) hors d'une fonction
 *   `suspend` englobante.
 */
internal object DiagnosticsElargis {

    /**
     * Calcule les diagnostics élargis d'une région propre.
     *
     * @param region la déclaration propre visitée ;
     * @param univers l'univers des preuves ;
     * @param suspendEnglobant la déclaration englobante est-elle `suspend` ;
     * @param diagnostics l'accumulateur des émissions.
     */
    internal fun verify(
        region: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        suspendEnglobant: Boolean,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        val suspendLocal = suspendEnglobant || holderSuspend(region)
        walk(region, univers, link, suspendLocal, diagnostics)
    }

    /** La marche des deux familles (mutuellement indépendantes). */
    private fun walk(
        node: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        suspendEnglobant: Boolean,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        when (node.kind) {
            KtNodeTypes.WHEN -> verifyWhen(node, univers, link, diagnostics)
            KtNodeTypes.CALL_EXPRESSION -> verifySuspend(node, univers, suspendEnglobant, diagnostics)
            else -> Unit
        }
        for (child in node.children) {
            // Une fonction LOCALE `suspend` rouvre le contexte dans son corps.
            val childSuspend = if (child.kind == KtNodeTypes.FUN) {
                suspendEnglobant || holderSuspend(child)
            } else {
                suspendEnglobant
            }
            walk(child, univers, link, childSuspend, diagnostics)
        }
    }

    // ── kt.whenNonExhaustif ─────────────────────────────────────────────

    /**
     * La preuve de NON-EXHAUSTIVITÉ : un `when` EN EXPRESSION (son parent
     * est un initialisateur, un `return` ou un argument — un `when`
     * INSTRUCTION n'a pas à l'être) sur un sujet ENUM TYPÉ dont les
     * entrées ne sont pas toutes couvertes, sans `else`.
     */
    private fun verifyWhen(
        quand: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        // Le sujet : premier enfant hors entrées — typé ENUM (projet :
        // genre ENUM ; classpath : superclasse binaire java.lang.Enum).
        val sujet = quand.children.firstOrNull { it.kind != KtNodeTypes.WHEN_ENTRY } ?: return
        val typeSujet = TypingBound.typeOfLexpression(sujet, univers, link) ?: return
        val entries = entriesEnum(typeSujet, univers) ?: return

        // Les conditions couvertes : les références aux ENTRÉES dans les
        // conditions des branches ; une branche `else` couvre tout.
        val couvertes = mutableSetOf<String>()
        var aElse = false
        for (entry in quand.children.filter { it.kind == KtNodeTypes.WHEN_ENTRY }) {
            // La branche `else` : l'entrée porte le JETON else (sa
            // condition n'est pas une WHEN_CONDITION_* — le parseur la
            // rend en jeton).
            if (entry.tokensPropres.any { it.kind == KtTokens.ELSE_KEYWORD } ||
                entry.textCanonique.startsWith("else")
            ) {
                aElse = true
            }
            for (condition in entry.children) {
                if (condition.kind != KtNodeTypes.WHEN_CONDITION_EXPRESSION &&
                    condition.kind != KtNodeTypes.WHEN_CONDITION_IS_PATTERN
                ) {
                    continue
                }
                val text = condition.textCanonique
                // La condition `Couleur.ROUGE` ou `ROUGE` : le DERNIER
                // segment dénomme l'entrée.
                entries.filter { text.endsWith(it) }.forEach { couvertes.add(it) }
            }
        }
        if (aElse || couvertes.containsAll(entries)) return

        // Le `when` doit être en POSITION D'EXPRESSION : son parent est un
        // initialisateur de propriété, un `return` ou un argument — un
        // `when` INSTRUCTION n'exige pas l'exhaustivité (K2 pareil).
        if (!enPositionExpression(quand, univers)) return

        val manquantes = entries.filter { it !in couvertes }
        val wordKey = quand.tokensPropres.firstOrNull { it.kind == KtTokens.WHEN_KEYWORD }
            ?: return
        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.WHEN_NON_EXHAUSTIVE,
                severity = SeverityKotlin.ERROR,
                range = RangeText(wordKey.start, wordKey.end),
                message = "« when » non exhaustif : ${manquantes.joinToString(", ")} " +
                    "n'est pas couvert (ajoutez la branche ou « else »)",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /** Les ENTRÉES d'un type enum (projet : modèle ; classpath : champs statiques). */
    private fun entriesEnum(type: TypeValue, univers: UniversPreuves): List<String>? {
        return when (type) {
            is TypeValue.Project ->
                if (type.type.kind == KindTypeProject.ENUM && type.type.entriesEnum.isNotEmpty()) {
                    type.type.entriesEnum
                } else {
                    null
                }
            is TypeValue.Jvm -> {
                val declares = univers.viewJvm?.membersDeclares(univers.mapeJvm(type.fqcn)) ?: return null
                if (declares.superFqcn != "java.lang.Enum") return null
                val descriptor = "L${type.fqcn.replace('.', '/')};"
                declares.members
                    .filter { it.isField && it.descriptor == descriptor }
                    .map { it.name }
                    .sorted()
                    .ifEmpty { null }
            }
        }
    }

    /** Le `when` est-il en POSITION D'EXPRESSION (initialisateur, return, argument) ? */
    private fun enPositionExpression(quand: NodeTree, univers: UniversPreuves): Boolean {
        val chain = parentsOf(quand, univers)
        val parent = chain.firstOrNull() ?: return false
        return when (parent.kind) {
            // PROPERTY (initialiseur), RETURN, argument — et le CORPS
            // D'EXPRESSION d'une fonction (`fun f(e: E): Int = when (e)`) :
            // le when est la VALEUR, l'exhaustivité s'exige.
            KtNodeTypes.PROPERTY, KtNodeTypes.RETURN, KtNodeTypes.VALUE_ARGUMENT, KtNodeTypes.FUN -> true
            else -> false
        }
    }

    /** Les parents immédiats (remonte les enveloppes — aide locale). */
    private fun parentsOf(node: NodeTree, univers: UniversPreuves): List<NodeTree> {
        val parents = mutableListOf<NodeTree>()
        fun walkRoot(current: NodeTree) {
            for (child in current.children) {
                if (child === node) {
                    parents.add(current)
                    return
                }
                walkRoot(child)
            }
        }
        walkRoot(univers.tree.node)
        return parents
    }

    // ── kt.suspendHorsContexte ──────────────────────────────────────────

    /**
     * La preuve d'appel SUSPEND hors contexte : la callee est une fonction
     * `suspend` du PROJET (le modificateur est ÉCRIT dans SA DÉCLARATION —
     * jamais une inférence) et la fonction englobante n'est PAS `suspend`.
     * Une surcharge NON suspend du même nom rend la preuve muette
     * (conservateur — le résolveur d'appel n'est pas de ce palier).
     */
    private fun verifySuspend(
        call: NodeTree,
        univers: UniversPreuves,
        suspendEnglobant: Boolean,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        if (suspendEnglobant) return
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?: return
        val text = name.textCanonique
        if (text.isEmpty()) return
        val candidates = univers.model.callables(text, univers.pkg)
        if (candidates.isEmpty()) return
        if (candidates.any { !it.isSuspend }) return
        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.SUSPEND_OUTSIDE_CONTEXT,
                severity = SeverityKotlin.ERROR,
                range = RangeText(name.start, name.end),
                message = "Appel suspendu hors contexte : « $text » est « suspend » — " +
                    "l'appelant doit être « suspend » ou lancer une coroutine",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /** La déclaration porte-t-elle le modificateur `suspend` ? */
    private fun holderSuspend(declaration: NodeTree): Boolean {
        return declaration.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == KtTokens.SUSPEND_MODIFIER } }
    }

    // ── @Suppress servi (GK-021) ────────────────────────────────────────

    /**
     * Les CODES supprimés à la position : les annotations `@Suppress(...)`
     * des DÉCLARATIONS englobantes (fonction, classe, propriété — la
     * suppression couvre toute la région de la déclaration) servent leur
     * liste de codes (ou le joker `"*"` / `"all"` — miroir kotlinc).
     *
     * @param univers l'univers des preuves ;
     * @param position l'offset du diagnostic candidat ;
     * @param code le code `kt.*` à tester ;
     * @return `true` si une déclaration englobante supprime CE code.
     */
    internal fun removedA(univers: UniversPreuves, position: Int, code: String): Boolean {
        return removedIn(univers.tree.node, position, code)
    }

    /** La marche récursive de la suppression (une déclaration couvre sa région). */
    private fun removedIn(node: NodeTree, position: Int, code: String): Boolean {
        for (child in node.children) {
            if (child.start <= position && position <= child.end) {
                if (codesRemovedOf(node)?.let { code in it || "*" in it || "all" in it } == true) {
                    return true
                }
                return removedIn(child, position, code)
            }
        }
        // La position est SUR ce nœud (feuille) : le parent a déjà été
        // consulté à la récursion précédente.
        return codesRemovedOf(node)?.let { code in it || "*" in it || "all" in it } ?: false
    }

    /** Les codes d'un `@Suppress(...)` porté par le nœud (ou `null`). */
    private fun codesRemovedOf(node: NodeTree): Set<String>? {
        val modifiers = node.children.firstOrNull { it.kind == KtNodeTypes.MODIFIER_LIST }
            ?: return null
        var codes: Set<String>? = null
        for (annotation in modifiers.children.filter { it.kind == KtNodeTypes.ANNOTATION_ENTRY }) {
            // La construction : @ Suppress ( "code" , … ) — les chaînes des
            // ARGUMENTS sont les codes (ils vivent sous la liste
            // d'arguments de l'annotation ; les autres formes restent muettes).
            val chains = annotation.children
                .filter { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
                .flatMap { list -> list.children }
                .filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }
                .flatMap { argument -> argument.children }
                .filter { it.kind == KtNodeTypes.STRING_TEMPLATE }
                .mapNotNull { template ->
                    // Le texte du gabarit SANS les guillemets (les jetons
                    // de la partie littérale vivent imbriqués).
                    template.textCanonique.removePrefix("\"").removeSuffix("\"").ifEmpty { null }
                }
            if (chains.isEmpty()) continue
            // L'annotation doit ÊTRE Suppress (l'identifiant du type, nu
            // ou qualifié — `kotlin.Suppress` légal).
            if (!annotation.textCanonique.substringBefore('(').endsWith("Suppress")) continue
            codes = (codes ?: emptySet()) + chains
        }
        return codes
    }
}
