// CodeIDE — previews Compose d'un document (module :kotlin, zone preview
// — REPRISE VOIE C, manifeste lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md §3 R3).
// Origine : codeide-lsp
// lsp/kotlin/src/main/kotlin/jo/lspkotlin/preview/PreviewsDocumentKotlin.kt
// @ bc11253 (auteur jjoblab, dépôt propriétaire) — contrôle R9.4 PASSÉ
// (en-têtes sans mention tierce ; re-contrôle au moment de la copie,
// vague 5c). Adaptations de câblage SEULEMENT, listées ici : paquet
// jo.codeide.lsp.kotlin.preview ; le SPI est le modèle NEUF
// `api/PreviewsKotlin.kt` (l'ancien `api/` est zone NOYAU en lecture
// interdite — réécrit cahier en main, fiche 050) ; la façade est la
// neuve `parse.kt.*` (KtFichier/KtClasse/KtFonction/KtAnnotationEntree
// — nom(), arguments(), parametres(), membres()) ; les extensions
// d'expression de l'ancienne façade (nomAppele, genreLitteral,
// recepteurQualifie, selecteurQualifie — zone noyau jamais lue) sont
// réécrites ici en helpers PRIVÉS depuis le contrat de la fiche 050 ;
// la preuve FQCN d'un nom d'annotation (fqcnDuNomEcrit — l'ancienne
// vivait dans le resolveur noyau, jamais lu) est réécrite ici depuis
// sa sémantique documentée (imports exacts, jokers de paquets PROJET,
// unicité projet) sur le modèle neuf `resolve.ModeleProjet` ; les
// déclarations du projet sont les `AppelableProjet` du modèle neuf
// (étendus de estFonction/debutNom pour la reprise — frontière
// consignée au manifeste). Le cœur (preuve FQCN des annotations,
// réduction du corps en arbre d'appels, inlining borné cycles/budgets,
// paramètres tranchés, lignes d'annotation) est repris TEL QUEL.
package jo.codeide.lsp.kotlin.preview

import jo.codeide.lsp.kotlin.api.CallFunctionKotlin
import jo.codeide.lsp.kotlin.api.ArgumentCallKotlin
import jo.codeide.lsp.kotlin.api.ExpressionNonInterpreteeKotlin
import jo.codeide.lsp.kotlin.api.KindArgumentCallKotlin
import jo.codeide.lsp.kotlin.api.KindInlineKotlin
import jo.codeide.lsp.kotlin.api.NodeCallKotlin
import jo.codeide.lsp.kotlin.api.ParameterPreviewKotlin
import jo.codeide.lsp.kotlin.api.PreviewKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtClass
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration
import jo.codeide.lsp.kotlin.parse.kt.KtDirectiveImport
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.KtFunction
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.CallableProject
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.resolve.nameEffectifImport
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Collecte des fonctions `@Preview @Composable` d'un document (preview
 * Compose C1) — la session pioche le document courant et délègue TOUTE
 * la marche ici : preuve FQCN des annotations, lecture des paramètres
 * `@Preview`, réduction du corps en ARBRE D'APPELS NEUTRE, inlining
 * des composables du projet (cycles + budgets).
 *
 * Garde-fous (PC4 côté moteur) : budget TOTAL de nœuds [BUDGET_NOEUDS]
 * et profondeur d'inline [PROFONDEUR_INLINE] — une marche qui touche un
 * plafond est TRONQUÉE et signalée ([PreviewKotlin.coupureBudget]),
 * jamais silencieuse (PC1 : jamais un faux rendu).
 *
 * Conservateur (D3) : annotation non résolue par les imports = pas de
 * preview ; composable du projet non prouvé = pas d'inline (le rendu
 * en tire une erreur typée) ; corps absent = preview SANS corps.
 */
internal object PreviewsDocumentKotlin {
    /** FQCN de l'annotation `@Preview` (ui-tooling-preview). */
    private const val FQCN_PREVIEW: String = "androidx.compose.ui.tooling.preview.Preview"

    /** FQCN de l'annotation `@Composable` (runtime). */
    private const val FQCN_COMPOSABLE: String = "androidx.compose.runtime.Composable"

    /** Budget TOTAL de nœuds rendus par document (garde-fou PC4). */
    internal const val BUDGET_NODES: Int = 500

    /** Profondeur MAXIMALE d'inline composable-projet (A → B → C…). */
    internal const val DEPTH_INLINE: Int = 6

    /** Troncature du texte d'une expression non interprétée. */
    private const val LENGTH_EXPRESSION: Int = 120

    /** Troncature du nom de repli d'un appel en édition. */
    private const val LENGTH_NAME_FALLBACK: Int = 32

    /**
     * Le contexte de nommage d'UN fichier (adaptation de câblage :
     * l'ancien `ResolutionKotlin.ContexteNom` vivait dans le noyau en
     * lecture interdite — la sémantique conservée est celle documentée
     * par la fiche 050 : le package courant et les imports du fichier).
     *
     * @property paquet le package du fichier (`""` si aucun) ;
     * @property imports les directives d'import du fichier, en ordre
     * d'écriture.
     */
    internal class ContextName internal constructor(
        internal val pkg: String,
        internal val imports: List<KtDirectiveImport>,
    )

    /**
     * Accès de la collecte au RESTE du projet : arbre + texte d'un
     * fichier QUELCONQUE (document ouvert d'abord, fichier du scan
     * ensuite) et contexte de nommage d'un arbre — implémenté par la
     * session, qui possède les documents et le scan partagé.
     */
    internal interface Port {
        /** Arbre + texte du fichier [uri], ou null (illisible/inconnu). */
        fun fileOf(uri: String): Pair<KtFile, CharSequence>?

        /** Contexte de nommage (imports, paquet) du fichier donné. */
        fun contextNameOf(file: KtFile): ContextName
    }

    /**
     * Le document à parcourir : son identité, son texte, son contexte
     * de nommage, le modèle de symboles du projet, les appelables du
     * PROJET (document + scan) et le port vers les autres fichiers.
     */
    internal class Context(
        internal val uri: String,
        internal val text: CharSequence,
        internal val contextName: ContextName,
        internal val model: ModelProject,
        internal val declarationsProject: List<CallableProject>,
        internal val port: Port,
    )

    /**
     * Collecte les previews du document, dans l'ordre du document
     * (fonctions top-level puis membres de classes, profondeur
     * d'abord). Le budget est PARTAGÉ par toutes les previews du
     * fichier ; une fonction SANS preview n'en consomme AUCUN (la
     * marche du corps ne démarre que pour une preview retenue). La
     * fonction RETENUE est SEMÉE dans la pile d'inline AVANT la marche
     * de son corps — une auto-récursion (`Apercu()` s'appelant) est un
     * CYCLE typé, jamais une boucle infinie (garde-fou PC4).
     */
    internal fun collect(
        context: Context,
        root: NodeTree,
        pkg: String?,
    ): List<PreviewKotlin> {
        val state = State(BUDGET_NODES)
        val previews = mutableListOf<PreviewKotlin>()
        val functions = functionsOf(KtFile(root, context.text))
        var index = 0
        while (index < functions.size && state.budget > 0) {
            Marche(context, state)
                .previewOf(functions[index], pkg)
                ?.let { previews.add(it) }
            index++
        }
        return previews
    }

    /** Fonctions du fichier : top-level, puis membres de chaque classe. */
    private fun functionsOf(file: KtFile): List<KtFunction> =
        file.declarations().flatMap { declaration ->
            when (declaration) {
                is KtFunction -> listOf(declaration)
                is KtClass -> declaration.members().filterIsInstance<KtFunction>()
                else -> emptyList()
            }
        }

    /**
     * FQCN d'un nom d'annotation ÉCRIT (adaptation de câblage :
     * l'ancien `fqcnDuNomEcrit` vivait dans le résolveur noyau, jamais
     * lu — réécrit depuis sa sémantique documentée) : un nom DÉJÀ
     * QUALIFIÉ (`@androidx.compose.runtime.Composable`) EST le FQCN tel
     * qu'écrit — comparaison directe ; un nom COURT passe par les
     * imports EXACTS du fichier (alias compris), puis les imports
     * JOKERS (le nom doit être un TYPE DU PROJET sous le paquet importé
     * — un joker de paquet hors projet ne prouve RIEN), puis l'unicité
     * projet (paquet courant d'abord). Conservateur, null si non résolu
     * (D3).
     */
    private fun fqcnAnnotation(
        nameEcrit: String?,
        contextName: ContextName,
        model: ModelProject,
    ): String? {
        if (nameEcrit == null) return null
        if ('.' in nameEcrit) return nameEcrit
        for (directive in contextName.imports) {
            if (directive.isJoker()) continue
            if (directive.nameEffectifImport() == nameEcrit) return directive.nameQualifie()
        }
        for (directive in contextName.imports) {
            if (!directive.isJoker()) continue
            val pkgJoker = directive.nameQualifie() ?: continue
            model.type("$pkgJoker.$nameEcrit")?.let { return it.fqcn }
        }
        model.typePerNameSimple(nameEcrit, contextName.pkg)?.let { return it.fqcn }
        return null
    }

    /** Le BLOCK d'un lambda final (LAMBDA_ARGUMENT → … → BLOCK). */
    private fun blocOfLambda(lambdaArgument: NodeTree): NodeTree? {
        val portee =
            lambdaArgument.children.firstOrNull { it.kind == KtNodeTypes.LAMBDA_EXPRESSION }
                ?: lambdaArgument.children.firstOrNull { it.kind == KtNodeTypes.FUNCTION_LITERAL }
        val literal =
            portee?.children?.firstOrNull { it.kind == KtNodeTypes.FUNCTION_LITERAL } ?: portee
        val container = literal ?: lambdaArgument
        return container.children.firstOrNull { it.kind == KtNodeTypes.BLOCK }
    }

    /** La fonction du fichier dont le NOM commence à [debutNom]. */
    private fun functionAName(
        root: NodeTree,
        text: CharSequence,
        startName: Int,
    ): KtFunction? =
        functionsOf(KtFile(root, text)).firstOrNull { function ->
            tokenName(function)?.start == startName
        }

    /** Le jeton NOM d'une déclaration (premier identifiant propre). */
    private fun tokenName(declaration: KtDeclaration): jo.codeide.lsp.kotlin.parse.TokenRaw? =
        declaration.node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }

    /** État MUTABLE partagé par les marches du document (budget + cycles). */
    private class State(
        var budget: Int,
        /** Chaîne d'inline en cours : « uri#nom » du composable visité. */
        val inlineEnCours: LinkedHashSet<String> = LinkedHashSet(),
    )

    /**
     * Marche d'UN fichier (le document, ou le fichier d'un composable
     * inliné) : tranche son texte, résout SES annotations, déduit du
     * budget PARTAGÉ [etat] et déclare ses cycles dans la pile commune.
     *
     * Exemption detekt ciblée (règle 16) : TooManyFunctions — la marche
     * épouse les PRODUCTIONS du parseur (preview, bloc, instruction,
     * appel, argument, valeur, inline ×3) : le compte épouse le
     * CONTRAT C1, pas une dérive.
     */
    @Suppress("TooManyFunctions")
    private class Marche(
        private val context: Context,
        private val state: State,
    ) {
        /**
         * La preview d'une fonction, ou null (pas `@Preview @Composable`).
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount — nom absent,
         * preuve d'annotation absente, rendu final : TROIS issues
         * distinctes du même contrat.
         */
        @Suppress("ReturnCount")
        fun previewOf(
            function: KtFunction,
            pkg: String?,
        ): PreviewKotlin? {
            val name = function.name() ?: return null
            val annotationPreview = annotationPreviewOf(function) ?: return null
            val nameToken = tokenName(function)
            val blocBody = blocBody(function)
            // Ligne 1-indexée de l'entrée d'annotation `@Preview` (le
            // marqueur de gouttière vit SUR cette ligne — écho picker de
            // la référence ; 0 si la plage est inconnue, le consommateur
            // renonce honnêtement à placer un marqueur).
            val lineAnnotation = lineOf(annotationPreview.node.start)
            // La fonction racine est SEMÉE dans la pile d'inline : son
            // propre rappel (direct ou via un composable inliné) est un
            // CYCLE typé — jamais une récursion infinie (PC4).
            state.inlineEnCours.add("${context.uri}#$name")
            val body = blocBody?.let { walkBloc(it) } ?: emptyList()
            state.inlineEnCours.remove("${context.uri}#$name")
            return PreviewKotlin(
                name = name,
                pkg = pkg,
                rangeName = RangeText(
                    start = nameToken?.start ?: function.node.start,
                    end = nameToken?.end ?: function.node.start,
                ),
                parameters =
                    annotationPreview.arguments().map { argument ->
                        ParameterPreviewKotlin(
                            name = argument.name(),
                            valueText = argument.rangeValue()?.let { slice(it.start, it.end) },
                        )
                    },
                body = body,
                cutBudget = state.budget <= 0,
                lineAnnotation = lineAnnotation,
            )
        }

        /**
         * L'annotation `@Preview` de la fonction, À CONDITION qu'elle
         * soit aussi `@Composable` (les DEUX preuves par FQCN, imports
         * du document) — sinon null (conservateur D3).
         */
        private fun annotationPreviewOf(function: KtFunction): jo.codeide.lsp.kotlin.parse.kt.KtAnnotationEntry? {
            val annotations = function.annotations()
            val composable =
                annotations.any { fqcnOf(it.name()) == FQCN_COMPOSABLE }
            val preview =
                annotations.firstOrNull { fqcnOf(it.name()) == FQCN_PREVIEW }
            return if (composable) preview else null
        }

        /**
         * FQCN d'un nom d'annotation ÉCRIT du fichier COURANT — noms
         * qualifiés comparés tels quels, noms courts par les imports
         * ([fqcnAnnotation]) ; conservateur, null si non résolu (D3).
         */
        private fun fqcnOf(nameEcrit: String?): String? =
            fqcnAnnotation(nameEcrit, context.contextName, context.model)

        /** Texte tranché dans la source (null si plage vide/inverse). */
        private fun slice(
            start: Int,
            end: Int,
        ): String? {
            if (start < 0 || end > context.text.length || start >= end) return null
            return context.text.substring(start, end)
        }

        /** Ligne 1-indexée d'un décalage. */
        private fun lineOf(offset: Int): Int {
            var line = 1
            for (i in 0 until offset.coerceAtMost(context.text.length)) {
                if (context.text[i] == '\n') line++
            }
            return line
        }

        /**
         * Marche d'un BLOC (corps, lambda final) : chaque instruction
         * directe devient appel interprétable ou expression non
         * interprétée honnête. Le budget épuisé coupe la marche.
         *
         * Exemption detekt ciblée (règle 16) :
         * LoopWithTooManyJumpStatements — la coupe de budget (break) et
         * l'instruction ignorée (continue) sont les DEUX bornes du
         * parcours.
         */
        @Suppress("LoopWithTooManyJumpStatements")
        fun walkBloc(bloc: NodeTree): List<NodeCallKotlin> {
            val nodes = mutableListOf<NodeCallKotlin>()
            for (child in bloc.children) {
                if (state.budget <= 0) break
                val node = instructionOf(child) ?: continue
                nodes.add(node)
            }
            return nodes
        }

        /** L'instruction directe d'un bloc, ou null si à ignorer. */
        private fun instructionOf(child: NodeTree): NodeCallKotlin? =
            when (child.kind) {
                KtNodeTypes.CALL_EXPRESSION -> walkCall(child)
                KtNodeTypes.PROPERTY,
                KtNodeTypes.FUNCTION_LITERAL, KtNodeTypes.IF, KtNodeTypes.WHEN,
                KtNodeTypes.FOR, KtNodeTypes.WHILE, KtNodeTypes.DO_WHILE,
                KtNodeTypes.TRY,
                -> expressionNonInterpretee(child)

                else ->
                    if (isExpressionSimple(child)) {
                        expressionNonInterpretee(child)
                    } else {
                        null
                    }
            }

        /** Une expression non appel, rendue honnêtement (erreur typée). */
        private fun expressionNonInterpretee(node: NodeTree): NodeCallKotlin {
            state.budget--
            val raw = slice(node.start, node.end) ?: ""
            return ExpressionNonInterpreteeKotlin(
                text = raw.replace('\n', ' ').take(LENGTH_EXPRESSION),
                line = lineOf(node.start),
            )
        }

        /** L'expression est-elle du TEXTE interprétable à trancher ? */
        private fun isExpressionSimple(node: NodeTree): Boolean =
            node.kind in TYPES_EXPRESSION_NON_CALL

        /**
         * Marche d'un APPEL : arguments explicites (nommés/positionnels,
         * littéraux distingués), contenu du LAMBDA FINAL, inlining du
         * composable du PROJET le cas échéant (le genre final reflète le
         * résultat de la tentative — jamais de faux inline).
         */
        private fun walkCall(call: NodeTree): NodeCallKotlin {
            state.budget--
            val name = nameAppele(call)
            val callee = call.children.firstOrNull()
            val receiver =
                if (callee != null &&
                    (callee.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION ||
                        callee.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION)
                ) {
                    receiverQualifie(callee)?.let { slice(it.start, it.end) }
                } else {
                    null
                }
            val arguments = walkArguments(call)
            val blocFinal =
                call.children
                    .firstOrNull { it.kind == KtNodeTypes.LAMBDA_ARGUMENT }
                    ?.let { blocOfLambda(it) }
            val contenuLambda = blocFinal?.let { walkBloc(it) } ?: emptyList()
            val (kindInline, contenu) = inlineProject(name, receiver, contenuLambda)
            return CallFunctionKotlin(
                name = name ?: slice(call.start, call.end)?.take(LENGTH_NAME_FALLBACK) ?: "",
                receiver = receiver,
                line = lineOf(call.start),
                arguments = arguments,
                contenu = contenu,
                kindInline = kindInline,
            )
        }

        /** Arguments explicites de l'appel (la liste entre parenthèses). */
        private fun walkArguments(call: NodeTree): List<ArgumentCallKotlin> {
            val list =
                call.children.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
                    ?: return emptyList()
            return list.children
                .filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }
                .mapNotNull(::argumentOf)
        }

        /** Un argument de l'appel, ou null (valeur absente — édition). */
        private fun argumentOf(argument: NodeTree): ArgumentCallKotlin? {
            val name =
                argument.children
                    .firstOrNull { child -> child.kind == KtNodeTypes.VALUE_ARGUMENT_NAME }
                    ?.let { tokensDescendants(it) }
                    ?.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                    ?.text
            val value =
                argument.children.firstOrNull { child ->
                    child.kind != KtNodeTypes.VALUE_ARGUMENT_NAME
                } ?: return null
            return ArgumentCallKotlin(
                name = name,
                kind = kindOfValue(value),
                text = slice(value.start, value.end),
            )
        }

        /** Le genre d'interprétation de la VALEUR d'un argument. */
        private fun kindOfValue(value: NodeTree): KindArgumentCallKotlin =
            when {
                kindLiteral(value) != null -> KindArgumentCallKotlin.LITERAL
                value.kind == KtNodeTypes.REFERENCE_EXPRESSION -> KindArgumentCallKotlin.REFERENCE
                (value.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION ||
                    value.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION) ->
                    // a.b : référence ; a.b() : APPEL qualifié — AUTRE.
                    if (selectorQualifie(value)?.kind == KtNodeTypes.CALL_EXPRESSION) {
                        KindArgumentCallKotlin.OTHER
                    } else {
                        KindArgumentCallKotlin.REFERENCE
                    }

                else -> KindArgumentCallKotlin.OTHER
            }

        /**
         * Tentative d'inline d'un appel vers un composable du PROJET :
         * candidate top-level homonyme SANS récepteur, prouvée
         * `@Composable` par les imports de SON PROPRE fichier, SANS
         * paramètres (C1 : les arguments ne traversent pas l'inline).
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount — les gardes
         * successives (appel non éligible, candidate absente, CYCLE,
         * BUDGET, délégation) sont des ISSUES DISTINCTES du même
         * garde-fou, pas une dérive.
         */
        @Suppress("ReturnCount")
        private fun inlineProject(
            name: String?,
            receiver: String?,
            contenuLambda: List<NodeCallKotlin>,
        ): Pair<KindInlineKotlin, List<NodeCallKotlin>> {
            if (name == null || receiver != null) return KindInlineKotlin.NONE to contenuLambda
            val candidate = candidateProject(name) ?: return KindInlineKotlin.NONE to contenuLambda
            val key = "${candidate.uri}#${candidate.name}"
            if (key in state.inlineEnCours) return KindInlineKotlin.PROJECT_CYCLE to contenuLambda
            if (state.inlineEnCours.size >= DEPTH_INLINE || state.budget <= 0) {
                return KindInlineKotlin.PROJECT_BUDGET to contenuLambda
            }
            return openCandidate(candidate, contenuLambda)
        }

        /** La candidate top-level du projet pour un appel simple, ou null. */
        private fun candidateProject(name: String): CallableProject? =
            context.declarationsProject.firstOrNull { declaration ->
                declaration.isFunction &&
                    declaration.receiverNomme == null &&
                    declaration.name == name
            }

        /**
         * Ouverture + preuve + marche du corps de la candidate — le
         * genre rendu reflète le résultat : [GenreInlineKotlin.PROJET_INLINE] avec le
         * corps marché en contenu, ou un genre d'échec TYPIQUE. Une
         * candidate qui n'est PAS composable retombe à [GenreInlineKotlin.AUCUN] (appel
         * inconnu du rendu — l'inline ne concerne que les COMPOSABLES).
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount — les issues
         * (illisible ×3, non-composable, paramétré) sont DISTINCTES.
         */
        @Suppress("ReturnCount")
        private fun openCandidate(
            candidate: CallableProject,
            contenuLambda: List<NodeCallKotlin>,
        ): Pair<KindInlineKotlin, List<NodeCallKotlin>> {
            val pair = context.port.fileOf(candidate.uri)
                ?: return KindInlineKotlin.PROJECT_ILLISIBLE to contenuLambda
            val (treeTarget, textTarget) = pair
            val functionTarget = functionAName(treeTarget.node, textTarget, candidate.startName)
                ?: return KindInlineKotlin.PROJECT_ILLISIBLE to contenuLambda
            val contextTarget = context.port.contextNameOf(treeTarget)
            val composable =
                functionTarget.annotations().any { annotation ->
                    fqcnAnnotation(
                        annotation.name(),
                        contextTarget,
                        context.model,
                    ) == FQCN_COMPOSABLE
                }
            if (!composable) return KindInlineKotlin.NONE to contenuLambda
            if (functionTarget.parameters().isNotEmpty()) {
                return KindInlineKotlin.PROJECT_PARAMETERS to contenuLambda
            }
            val blocTarget = blocBody(functionTarget)
                ?: return KindInlineKotlin.PROJECT_ILLISIBLE to contenuLambda
            val key = "${candidate.uri}#${candidate.name}"
            state.inlineEnCours.add(key)
            val marcheTarget =
                Marche(
                    Context(
                        uri = candidate.uri,
                        text = textTarget,
                        contextName = contextTarget,
                        model = context.model,
                        declarationsProject = context.declarationsProject,
                        port = context.port,
                    ),
                    state,
                )
            val nodes = marcheTarget.walkBloc(blocTarget)
            state.inlineEnCours.remove(key)
            return KindInlineKotlin.PROJECT_INLINE to nodes
        }
    }

    // ------------------------------------------------------------------
    // Helpers d'expression (adaptation de câblage : les extensions de
    // l'ancienne façade parse.kt — nomAppele, genreLitteral,
    // recepteurQualifie, selecteurQualifie — vivaient dans le NOYAU en
    // lecture interdite ; réécrites ici depuis le contrat de la fiche
    // 050, mêmes sémantiques).
    // ------------------------------------------------------------------

    /** Le BLOCK corps d'une fonction (corps de bloc `{ … }`), ou null. */
    private fun blocBody(function: KtFunction): NodeTree? =
        function.node.children.firstOrNull { it.kind == KtNodeTypes.BLOCK }

    /**
     * Le NOM APPELÉ d'un `CALL_EXPRESSION` : la référence simple de son
     * callee (`Text(…)` → `Text`) ou le SÉLECTEUR d'un callee qualifié
     * (`Modifier.fillMaxWidth()` → `fillMaxWidth`).
     */
    private fun nameAppele(call: NodeTree): String? {
        val callee = call.children.firstOrNull() ?: return null
        return when (callee.kind) {
            KtNodeTypes.REFERENCE_EXPRESSION ->
                callee.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

            KtNodeTypes.DOT_QUALIFIED_EXPRESSION,
            KtNodeTypes.SAFE_ACCESS_EXPRESSION,
            -> selectorQualifie(callee)?.let { tokensDescendants(it) }
                .orEmpty()
                .lastOrNull { it.kind == KtTokens.IDENTIFIER }
                ?.text

            else -> null
        }
    }

    /** Le RÉCEPTEUR d'une expression qualifiée (son premier enfant). */
    private fun receiverQualifie(qualifiee: NodeTree): NodeTree? =
        qualifiee.children.firstOrNull()

    /** Le SÉLECTEUR d'une expression qualifiée (son second enfant). */
    private fun selectorQualifie(qualifiee: NodeTree): NodeTree? =
        qualifiee.children.drop(1).firstOrNull()

    /**
     * Le genre LITTÉRAL d'une valeur (chaîne, nombre, booléen,
     * caractère) — `null` si la valeur n'est pas un littéral.
     */
    private fun kindLiteral(value: NodeTree): String? =
        when (value.kind) {
            KtNodeTypes.STRING_TEMPLATE,
            KtNodeTypes.INTEGER_CONSTANT,
            KtNodeTypes.FLOAT_CONSTANT,
            KtNodeTypes.BOOLEAN_CONSTANT,
            KtNodeTypes.CHARACTER_CONSTANT,
            -> value.kind.toString()

            else -> null
        }

    /**
     * Les jetons SIGNIFICATIFS du sous-arbre en ordre du document (les
     * jetons propres du nœud vivent AUTOUR de ceux de ses enfants — la
     * fusion se trie par position).
     */
    private fun tokensDescendants(node: NodeTree): List<jo.codeide.lsp.kotlin.parse.TokenRaw> {
        val tokens = mutableListOf<jo.codeide.lsp.kotlin.parse.TokenRaw>()
        tokens.addAll(node.tokensPropres)
        for (child in node.children) {
            tokens.addAll(tokensDescendants(child))
        }
        return tokens.sortedBy { it.start }
    }

    /** Les expressions non-appel qui se tranchent honnêtement (C1). */
    private val TYPES_EXPRESSION_NON_CALL: Set<com.intellij.platform.syntax.SyntaxElementType> =
        setOf(
            KtNodeTypes.REFERENCE_EXPRESSION,
            KtNodeTypes.DOT_QUALIFIED_EXPRESSION,
            KtNodeTypes.SAFE_ACCESS_EXPRESSION,
            KtNodeTypes.BINARY_EXPRESSION,
            KtNodeTypes.BINARY_WITH_TYPE,
            KtNodeTypes.PREFIX_EXPRESSION,
            KtNodeTypes.POSTFIX_EXPRESSION,
            KtNodeTypes.STRING_TEMPLATE,
            KtNodeTypes.INTEGER_CONSTANT,
            KtNodeTypes.FLOAT_CONSTANT,
            KtNodeTypes.BOOLEAN_CONSTANT,
            KtNodeTypes.RETURN,
            KtNodeTypes.OBJECT_LITERAL,
            KtNodeTypes.ANNOTATED_EXPRESSION,
            KtNodeTypes.DESTRUCTURING_DECLARATION,
            KtNodeTypes.IS_EXPRESSION,
            KtNodeTypes.LAMBDA_EXPRESSION,
        )
}
