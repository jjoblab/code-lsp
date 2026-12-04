// CodeIDE — diagnostics TYPÉS de la famille K4 (module :kotlin, étage 2
// vague 2b — fiche 046 du cahier). Code NEUF jjoblab (clean-room — l'ancien
// `diagnostics/` est en lecture interdite R9.1 ; cette passe est écrite
// cahier en main : `kt.typeMismatch`, `kt.argumentCount`,
// `kt.unsafeNullable`, `kt.unreachable`, `kt.valReassign` — la politique
// « preuve ou silence » de l'ADR 0107/0112 : un diagnostic n'est émis que
// si l'erreur se DÉCIDE sur l'arbre + la résolution bornée).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.ParameterProject
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * La passe TYPÉE des diagnostics d'une RÉGION PROPRE (pure — appelée sous
 * la garde par déclaration de la fiche 017, après la marche des références)
 * : les cinq familles sémantiques K4 de la fiche 046.
 *
 * ## Les familles (fiche 046 — bornologie conservatrice)
 *
 * - `kt.typeMismatch` : un LITTÉRAL de famille connue affecté à un type
 *   ÉCRIT d'une AUTRE famille (chaîne vers `Int`…) ; les conversions
 *   légitimes (numérique → numérique, nullabilité) et tout ce qui n'est
 *   pas un littéral restent muets ;
 * - `kt.argumentCount` : un appel NU dont l'arité ne cadre avec AUCUN
 *   témoin PROPRE (fonction de premier niveau ou constructeur primaire du
 *   projet — la surcharge en cours de frappe est ÉCARTÉE, fiche 017) ;
 *   défauts, `vararg` et arguments nommés éteignent le témoin ;
 * - `kt.unsafeNullable` : un POINT sur un récepteur au type ÉCRIT NULLABLE
 *   sans raffinement de non-nullité en position (l'accès sûr `?.` et les
 *   gardes `!= null` éteignent — les smart casts positionnels 2b) ;
 * - `kt.unreachable` : la DÉCLARATION qui suit directement un `return` ou
 *   un `throw` FRÈRE dans le même bloc (un `return` imbriqué n'est pas un
 *   terminal — sous-rapport assumé) ;
 * - `kt.valReassign` : une affectation (`=`) dont la cible est un nom lié
 *   à un `val` PROPRE (locale, paramètre, propriété) ; `var` et cibles
 *   introuvables restent muets.
 */
internal object DiagnosticsTyping {

    /**
     * Calcule les diagnostics typés d'une région propre.
     *
     * @param region la déclaration propre visitée (fonction, propriété) ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison nom → type écrit de la région ;
     * @param diagnostics l'accumulateur des émissions.
     */
    internal fun verify(
        region: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        walk(region, univers, link, region, diagnostics)
    }

    /** La marche typée : chaque famille y regarde ses nœuds. */
    private fun walk(
        node: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        region: NodeTree,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        when (node.kind) {
            KtNodeTypes.PROPERTY -> verifyTypeMismatch(node, diagnostics)
            KtNodeTypes.BLOCK -> verifyInatteignable(node, diagnostics)
            KtNodeTypes.BINARY_EXPRESSION -> {
                verifyValReaffectation(node, univers, region, link, diagnostics)
                verifyAccesNonOn(node, univers, link, diagnostics)
            }
            KtNodeTypes.DOT_QUALIFIED_EXPRESSION, KtNodeTypes.SAFE_ACCESS_EXPRESSION -> {
                verifyAccesNonOn(node, univers, link, diagnostics)
                // Le RÉCEPTEUR marche seul ; le SÉLECTEUR qualifié n'est pas
                // un appel NU (ses arités relèvent des membres — sous-rapport)
                // mais ses ARGUMENTS marchent (les preuves y vivent).
                node.children.firstOrNull()?.let { walk(it, univers, link, region, diagnostics) }
                val selector = node.children.lastOrNull()
                if (selector != null && selector.kind == KtNodeTypes.CALL_EXPRESSION) {
                    selector.children
                        .filter { it.kind != KtNodeTypes.REFERENCE_EXPRESSION }
                        .forEach { walk(it, univers, link, region, diagnostics) }
                }
                return
            }
            KtNodeTypes.CALL_EXPRESSION -> verifyArity(node, univers, region, diagnostics)
            else -> Unit
        }
        for (child in node.children) {
            walk(child, univers, link, region, diagnostics)
        }
    }

    // ------------------------------------------------------------------
    // kt.typeMismatch — le littéral hors famille du type écrit.
    // ------------------------------------------------------------------

    /**
     * La preuve locale du TYPE INCOMPATIBLE : une propriété (locale,
     * membre ou de premier niveau) au type ÉCRIT de famille connue dont
     * l'INITIALISEUR est un LITTÉRAL d'une autre famille. Les familles :
     * chaîne, numériques (inter-conversions légitimes — sous-rapport
     * assumé), booléen, caractère ; la nullabilité écrite ne compte pas.
     */
    private fun verifyTypeMismatch(node: NodeTree, diagnostics: MutableList<DiagnosticKotlin>) {
        val typeEcrit = node.children
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.let(::nameTypeEcritOfReference) ?: return
        val familleEcrite = familleOfType(typeEcrit) ?: return
        val initializer = node.children.lastOrNull {
            it.kind != KtNodeTypes.TYPE_REFERENCE &&
                it.kind != KtNodeTypes.MODIFIER_LIST &&
                it.kind != KtNodeTypes.PROPERTY_DELEGATE &&
                it.kind != KtNodeTypes.PROPERTY_ACCESSOR
        } ?: return
        val familleLiteral = TypingBound.familleLiteral(initializer) ?: return
        if (familleOfType(familleLiteral) == familleEcrite) return
        if (familleEcrite == FamilleType.NUMERIQUE && familleOfType(familleLiteral) == FamilleType.NUMERIQUE) {
            return
        }
        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.TYPE_INCOMPATIBLE,
                severity = SeverityKotlin.ERROR,
                range = RangeText(initializer.start, initializer.end),
                message = "Type incompatible : le littéral est de la famille « $familleLiteral » " +
                    "mais le type écrit est « $typeEcrit »",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /** La famille d'un nom de type écrit (`null` si inconnue — silence). */
    private fun familleOfType(name: String): FamilleType? {
        return when (name) {
            "String" -> FamilleType.CHAIN
            "Int", "Long", "Short", "Byte", "Double", "Float" -> FamilleType.NUMERIQUE
            "Boolean" -> FamilleType.BOOLEEN
            "Char" -> FamilleType.CARACTERE
            else -> null
        }
    }

    /** Les familles de types décides sur l'arbre (fiche 046). */
    private enum class FamilleType {
        CHAIN,
        NUMERIQUE,
        BOOLEEN,
        CARACTERE,
    }

    // ------------------------------------------------------------------
    // kt.argumentCount — l'arité sans témoin propre.
    // ------------------------------------------------------------------

    /**
     * La preuve d'ARITÉ : un appel NU (callee sans récepteur) dont le
     * compte d'arguments ne cadre avec AUCUN témoin PROPRE du projet —
     * fonction de premier niveau ou constructeur primaire (le sélecteur
     * qualifié relève des membres : sous-rapport assumé). Les arguments
     * NOMMÉS, les paramètres à DÉFAUT et les `vararg` éteignent le témoin.
     */
    private fun verifyArity(
        call: NodeTree,
        univers: UniversPreuves,
        region: NodeTree,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return

        // V-A — une fonction LOCALE ou MEMBRE du même nom vit dans le
        // document (portée implicite `this` ou locale) : elle PRIME les
        // appelables de premier niveau — le témoin d'arité n'est plus
        // fiable (les arités des méthodes privées homonymes d'autres
        // fichiers fabriquaient les faux positifs « marcher »/« collecter »
        // de la mesure P1).
        if (functionNommeeInDocument(univers, name)) return

        // Les témoins : fonction de premier niveau, constructeur primaire.
        val witnesses = witnessesArity(name, univers, region)
        if (witnesses.isEmpty()) return

        // Le compte : arguments parenthésés + lambda en position.
        val list = call.children.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
        val arguments = list?.children?.filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }.orEmpty()

        // Un argument NOMMÉ éteint le témoin (la correspondance par nom
        // relève de la résolution complète — D3).
        if (arguments.any { argument -> argument.children.any { it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME } }) {
            return
        }
        val compte = arguments.size +
            call.children.count { it.kind == KtNodeTypes.LAMBDA_ARGUMENT }

        // Un témoin doit être PROPRE : les surcharges en cours de frappe
        // du DOCUMENT COURANT sont écartées (fiche 017).
        val witnessesPropres = witnesses.filter { witness ->
            witness.uri != "" || witness.isPropre
        }
        if (witnessesPropres.isEmpty()) return

        // Un défaut ou un vararg éteint le témoin entier (toute arité
        // partielle y est légale).
        if (witnessesPropres.any { witness -> witness.parameters.any { it.aDefaut || it.isVararg } }) return

        val attends = witnessesPropres.map { it.parameters.size }.distinct()
        if (compte in attends) return

        val nameAffiche = attends.joinToString(" ou ")
        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.NOMBRE_ARGUMENTS,
                severity = SeverityKotlin.ERROR,
                range = RangeText(call.start, call.end),
                message = "Nombre d'arguments : « $name » attend $nameAffiche argument(s), " +
                    "l'appel en porte $compte",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /** Un témoin d'arité (paramètres + propreté du document courant). */
    private class WitnessArity(
        internal val parameters: List<ParameterProject>,
        internal val uri: String,
        internal val isPropre: Boolean,
    )

    /**
     * Les témoins d'arité d'un nom : les fonctions de PREMIER NIVEAU du
     * projet (modèle) et le CONSTRUCTEUR PRIMAIRE du type du projet du
     * même nom — les témoins du document COURANT vérifient leur PROPRETÉ
     * sur l'arbre frais (fiche 017 : la surcharge cassée n'est pas un
     * témoin).
     */
    private fun witnessesArity(
        name: String,
        univers: UniversPreuves,
        region: NodeTree,
    ): List<WitnessArity> {
        val witnesses = mutableListOf<WitnessArity>()
        for (callable in univers.model.callables(name, univers.pkg)) {
            val propre = callable.uri != "" ||
                declarationPropreInDocument(univers, name, region)
            witnesses.add(WitnessArity(callable.parameters, callable.uri, propre))
        }
        univers.typeProjectEcrit(name)?.let { type ->
            // V-A — un CONSTRUCTEUR SECONDAIRE du type : le témoin du
            // PRIMAIRE n'est plus fiable (l'appel peut viser un secondaire
            // d'arité différente — silence).
            if (type.aConstructorSecondaire) return emptyList()
            if (type.parametersPrimaire.isNotEmpty()) {
                val propre = type.uri != null && type.uri != "" ||
                    declarationPropreInDocument(univers, name, region)
                witnesses.add(WitnessArity(type.parametersPrimaire, type.uri ?: "", propre))
            }
        }
        return witnesses
    }

    /**
     * V-A — une FUN NICHEE nommée `nom` est-elle déclarée dans le document
     * courant (fonction LOCALE dans un bloc, MEMBRE de classe ou d'objet) ?
     * La portée Kotlin la PRIME sur les appelables de premier niveau : le
     * témoin d'arité global n'est plus fiable (silence). Une FUN de PREMIER
     * NIVEAU du document (enfant direct de la racine — script compris)
     * reste un témoin LÉGITIME (c'est elle qu'on appelle).
     */
    private fun functionNommeeInDocument(univers: UniversPreuves, name: String): Boolean {
        var found = false
        fun walk(node: NodeTree, firstLevel: Boolean) {
            if (node.kind == KtNodeTypes.FUN) {
                val n = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                if (n == name && !firstLevel) found = true
            }
            // Seuls les enfants DIRECTS de la racine restent de premier
            // niveau — tout ce qui vit dans un corps (bloc, classe, objet)
            // est une locale ou un membre qui PRIME les appelables globaux.
            node.children.forEach { walk(it, firstLevel = false) }
        }
        univers.tree.node.children.forEach { walk(it, firstLevel = true) }
        return found
    }

    /**
     * La déclaration du document COURANT portant ce nom de premier niveau
     * est-elle PROPRE (sous-arbre sans marqueur d'erreur — fiche 017) ?
     */
    private fun declarationPropreInDocument(
        univers: UniversPreuves,
        name: String,
        region: NodeTree,
    ): Boolean {
        var found = false
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.FUN || node.kind == KtNodeTypes.CLASS) {
                val n = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                if (n == name) {
                    found = subTreePropre(node)
                }
            }
            node.children.forEach(::walk)
        }
        walk(univers.tree.node)
        return found
    }

    /** Le sous-arbre porte-t-il un nœud d'erreur ? */
    private fun subTreePropre(node: NodeTree): Boolean {
        if (node.messageError != null) return false
        return node.children.all(::subTreePropre)
    }

    // ------------------------------------------------------------------
    // kt.unsafeNullable — le point sur un récepteur nullable.
    // ------------------------------------------------------------------

    /**
     * La preuve d'ACCÈS NON SÛR : un POINT (jamais `?.`) sur un récepteur
     * NOMINAL dont le type écrit est NULLABLE et qu'aucun raffinement
     * positionnel de non-nullité ne couvre (garde `!= null`, garde à
     * sortie précoce `== null` — les smart casts 2b). Le récepteur non
     * nominal (appel, chaîne) ou au type non écrit reste muet (D3).
     */
    private fun verifyAccesNonOn(
        node: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        if (node.kind != KtNodeTypes.DOT_QUALIFIED_EXPRESSION) return
        val receiver = node.children.firstOrNull() ?: return
        if (receiver.kind != KtNodeTypes.REFERENCE_EXPRESSION) return
        val name = receiver.textCanonique
        if (name.isEmpty()) return

        // Le type ÉCRIT du récepteur : nullable au sens du texte (`?`
        // après dépouillement des génériques) — la consultation
        // POSITIONNELLE respecte les ombres internes.
        val typeEcrit = link(name, receiver.start)?.trim() ?: return
        if (!typeEcrit.substringBefore('<').trimEnd().endsWith("?")) return

        // V-A — les EXTENSIONS À RÉCEPTEUR NULLABLE : `x.let { }`,
        // `x.orEmpty()`, `x.isNullOrEmpty()`… sont LÉGALES sur un récepteur
        // nullable (le récepteur `T.` n'exige pas `T` non nul) — jamais un
        // accès non sûr prouvable.
        val selector = node.children.lastOrNull()
            ?.takeIf { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?: selectorCall(node)
        if (selector != null && selector in EXTENSIONS_NULLABLES) return

        // Un raffinement de NON-NULLITÉ en position éteint la preuve
        // (garde `!= null`, garde précoce `== null` — fiche 046).
        val raffinement = TypingBound.raffinementAuPoint(univers.tree, receiver.start, name)
        if (raffinement != null && (raffinement.nonNul || raffinement.typeName != null)) return

        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.ACCES_NON_ON,
                severity = SeverityKotlin.ERROR,
                range = RangeText(receiver.start, receiver.end),
                message = "Accès non sûr : « $name » est de type nullable « $typeEcrit » — " +
                    "utilisez l'accès sûr « ?. » ou une garde de nullité",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    // ------------------------------------------------------------------
    // kt.unreachable — la déclaration après un terminal.
    // ------------------------------------------------------------------

    /**
     * La preuve de CODE INATTEIGNABLE : la DÉCLARATION qui suit
     * DIRECTEMENT un `return` ou un `throw` FRÈRE dans le même bloc —
     * seule la PREMIÈRE est signalée (parité minimale) ; un `return`
     * imbriqué dans une sous-instruction n'est pas un terminal du bloc
     * (sous-rapport assumé, fiche 046).
     */
    private fun verifyInatteignable(bloc: NodeTree, diagnostics: MutableList<DiagnosticKotlin>) {
        val instructions = bloc.children
        for (i in 0 until instructions.size - 1) {
            val current = instructions[i]
            if (current.kind != KtNodeTypes.RETURN && current.kind != KtNodeTypes.THROW) continue
            val following = instructions[i + 1]
            if (following.kind != KtNodeTypes.PROPERTY && following.kind != KtNodeTypes.FUN) continue
            diagnostics.add(
                DiagnosticKotlin(
                    code = CodeDiagnosticKotlin.CODE_INATTEIGNABLE,
                    severity = SeverityKotlin.WARNING,
                    range = RangeText(following.start, following.end),
                    message = "Code inatteignable : la déclaration suit un « " +
                        (if (current.kind == KtNodeTypes.RETURN) "return" else "throw") +
                        " » terminal",
                    tags = emptyList(),
                    informationsLiees = emptyList(),
                ),
            )
        }
    }

    // ------------------------------------------------------------------
    // kt.valReassign — l'affectation à un val.
    // ------------------------------------------------------------------

    /**
     * La preuve de RÉAFFECTATION : une affectation (`=`) dont la cible est
     * un NOM SIMPLE lié à un `val` — la locale de la région, le paramètre
     * (toujours `val`) ou la propriété du document ; `var` et cibles
     * introuvables restent muets (fiche 046). Les cibles QUALIFIÉES
     * (`p.x = 1`) relèvent des membres : sous-rapport assumé.
     */
    private fun verifyValReaffectation(
        assignment: NodeTree,
        univers: UniversPreuves,
        region: NodeTree,
        link: MarcheTypee.Link,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        // L'opération est un `=` (les opérations composées et les arguments
        // nommés ne sont pas des réaffectations témoins).
        val operation = assignment.children
            .firstOrNull { it.kind == KtNodeTypes.OPERATION_REFERENCE } ?: return
        if (operation.tokensPropres.none { it.kind == KtTokens.EQ }) return

        // V-A — la cible est l'OPÉRANDE GAUCHE de l'affectation (l'enfant
        // AVANT l'opération) : `cible[clé] = valeur` et `p.x = valeur` ne
        // sont pas des réaffectations de nom simple (l'ancien premier
        // REFERENCE enfant élisait la VALEUR DE DROITE — faux positifs
        // « jeu »/« noms »/« poids » de la mesure P1) ; sous-rapport assumé
        // pour les cibles qualifiées/indexées (fiche 046).
        val indexOperation = assignment.children.indexOf(operation)
        if (indexOperation <= 0) return
        val target = assignment.children[indexOperation - 1]
        if (target.kind != KtNodeTypes.REFERENCE_EXPRESSION) return
        val name = target.textCanonique
        if (name.isEmpty()) return

        // La LIAISON tranche : un nom sans liaison dans la région n'est pas
        // une cible témoin (garde documentaire de la fiche 017 : un nom
        // déclaré n'importe où n'est jamais signalé).
        if (link(name) == null && !univers.possedeNameDeclare(name)) return

        when (mutabiliteOf(name, univers, region)) {
            Mutabilite.VAL -> Unit
            Mutabilite.VAR, Mutabilite.UNKNOWN -> return
        }

        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.REAFFECTATION_VAL,
                severity = SeverityKotlin.ERROR,
                range = RangeText(target.start, target.end),
                message = "Réaffectation impossible : « $name » est un « val » (utilisez « var » " +
                    "pour le rendre réaffectable)",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /** La mutabilité d'un nom lié (locale, paramètre, propriété). */
    private enum class Mutabilite {
        VAL,
        VAR,
        UNKNOWN,
    }

    /**
     * La MUTABILITÉ du nom : la locale de la région d'abord (la plus
     * profonde — l'ordre de la marche), puis les paramètres, puis les
     * propriétés du document. Un `var` quelconque l'emporte (conservateur
     * — jamais un faux positif) ; INCONNUE pour une cible sans déclaration
     * trouvable (membre hérité, extension… : silence).
     */
    private fun mutabiliteOf(
        name: String,
        univers: UniversPreuves,
        region: NodeTree,
    ): Mutabilite {
        var mutabilite: Mutabilite? = null
        fun noter(found: Mutabilite) {
            mutabilite = when (mutabilite) {
                null -> found
                Mutabilite.VAR -> Mutabilite.VAR
                Mutabilite.UNKNOWN -> found
                Mutabilite.VAL -> if (found == Mutabilite.VAR) Mutabilite.VAR else Mutabilite.VAL
            }
        }
        fun walk(node: NodeTree) {
            when (node.kind) {
                KtNodeTypes.PROPERTY -> {
                    val n = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                    if (n == name) {
                        val isVar = node.tokensPropres.any { it.kind == KtTokens.VAR_KEYWORD }
                        if (isVar) {
                            noter(Mutabilite.VAR)
                        } else if (aInitializer(node)) {
                            // V-A — un `val` AVEC initialisateur : toute
                            // affectation ultérieure est une réaffectation
                            // témoin. Un `val` SANS initialisateur
                            // (`val x: T` affecté dans les branches —
                            // définition garantie Kotlin) rend l'affectation
                            // INITIALISATRICE : jamais prouvable fausse.
                            noter(Mutabilite.VAL)
                        } else {
                            noter(Mutabilite.UNKNOWN)
                        }
                    }
                }
                KtNodeTypes.VALUE_PARAMETER -> {
                    val n = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                    if (n == name) noter(Mutabilite.VAL)
                }
                else -> Unit
            }
            node.children.forEach(::walk)
        }
        // La RÉGION d'abord (locales et paramètres), puis le document.
        walk(region)
        walk(univers.tree.node)
        return mutabilite ?: Mutabilite.UNKNOWN
    }

    /**
     * V-A — une PROPERTY porte-t-elle un INITIALISATEUR (`=`) ? Un `val`
     * SANS initialisateur se voit affecter sa valeur par DÉFINITION GARANTIE
     * (`val x: T ; if (…) x = a else x = b`) : l'affectation n'est jamais
     * une réaffectation témoin.
     */
    private fun aInitializer(property: NodeTree): Boolean {
        return property.children.any {
            it.kind != KtNodeTypes.TYPE_REFERENCE &&
                it.kind != KtNodeTypes.MODIFIER_LIST &&
                it.kind != KtNodeTypes.PROPERTY_DELEGATE &&
                it.kind != KtNodeTypes.PROPERTY_ACCESSOR
        }
    }

    /** Le nom simple ÉCRIT d'une référence de type (nullable déballée). */
    private fun nameTypeEcritOfReference(reference: NodeTree): String? {
        var holder: NodeTree =
            reference.children.firstOrNull { it.kind == KtNodeTypes.NULLABLE_TYPE } ?: reference
        if (holder.kind == KtNodeTypes.NULLABLE_TYPE) {
            holder = holder.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE } ?: return null
        }
        val user = holder.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE }
            ?: holder.takeIf { it.kind == KtNodeTypes.USER_TYPE }
            ?: return null
        return user.textCanonique.substringBefore('<').ifEmpty { null }
    }

    /**
     * V-A — le NOM du sélecteur APPELÉ d'une expression qualifiée (la
     * callee du CALL_EXPRESSION sélecteur), pour les extensions à
     * récepteur nullable.
     */
    private fun selectorCall(node: NodeTree): String? {
        val selector = node.children.lastOrNull() ?: return null
        if (selector.kind != KtNodeTypes.CALL_EXPRESSION) return null
        return selector.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique?.ifEmpty { null }
    }

    /**
     * V-A — les EXTENSIONS à RÉCEPTEUR NULLABLE de la bibliothèque standard
     * : leur récepteur `T?`/`T.` accepte un récepteur nullable — un `.`
     * dessus n'est JAMAIS un accès non sûr prouvable (catalogue borné,
     * miroir des implicites MEMBRES_IMPLICITS).
     */
    private val EXTENSIONS_NULLABLES: Set<String> = setOf(
        "let", "run", "also", "apply", "takeIf", "takeUnless",
        "orEmpty", "isNullOrEmpty", "isNullOrBlank", "ifEmpty", "ifBlank",
    )
}
