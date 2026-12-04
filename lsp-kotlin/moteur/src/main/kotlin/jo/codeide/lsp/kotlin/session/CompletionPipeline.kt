// CodeIDE — PIPELINE de complétion (module :kotlin, étage 3 vague 3a —
// ADR 0113 : « la chaîne de classement de l'ADR 0012 est la spécification
// du pipeline de complétion Kotlin neuf » ; le pipeline CLASSIFIE le caret,
// collecte par régime, puis ARRANGE — classement en chaîne, gel des têtes,
// trim honnête). Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ArrangementListKotlin
import jo.codeide.lsp.kotlin.api.ContextRankingKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.api.ResponseCompletionKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.resolve.ContributionFile
import jo.codeide.lsp.kotlin.resolve.StateScan
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import jo.codeide.lsp.kotlin.resolve.ViewJvmMembers
import jo.codeide.lsp.kotlin.index.ViewCallables
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le pipeline de complétion (étage 3 — ADR 0113) : le germe de la vague 2a
 * (`CompletionMembres.proposer` monolithique) est devenu une CHAÎNE de
 * régimes pilotée par la classification du caret :
 *
 *  1. **CLASSIFIER** — [CompletionContextes.auPoint] décide du genre sur
 *     l'arbre seul (import, membre, nom) ;
 *  2. **SONDER LES CONTEXTES** — les contextuels v1 (fiche 043) se
 *     prouvent sur l'arbre ET la résolution, avant le régime membre ;
 *  3. **COLLECTER** — le régime ouvert rassemble ses candidates (chacun
 *     conservateur : un contexte non prouvable rend une liste vide,
 *     jamais une invention — D3) ;
 *  4. **ARRANGER** — classement par la CHAÎNE (peseurs dimension par
 *     dimension paresseusement), GEL des têtes (contrat « zéro saut de
 *     liste »), PLAFOND d'affichage honnête avec total réel.
 *
 * L'arrangement est À SESSION (les gels ne fuient pas entre sessions) ;
 * la chaîne est INJECTABLE (le banc de qualité compare la chaîne livrée à
 * la chaîne naïve alphabétique — ADR 0113/0119).
 */
internal object CompletionPipeline {

    /**
     * Propose la complétion ARRANGÉE au point demandé.
     *
     * @param document le document ouvert (texte + arbre) ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret ;
     * @param contributionsScan les contributions du scan (document exclu) ;
     * @param etatScan l'état du scan ;
     * @param index la vue des appelables du classpath (`null` = guichet
     * muet : les extensions classpath manquent, jamais de propositions
     * fausses) ;
     * @param vueJvm la vue JVM des membres du classpath (`null` = les
     * récepteurs de bibliothèque ne proposent rien — D3) ;
     * @param arrangement l'arrangement de la session (chaîne + gels).
     * @return la réponse arrangée (genre + propositions ≤ plafond + total
     * réel) ; jamais `null`, jamais d'exception.
     */
    internal fun offer(
        document: DocumentOpened,
        uri: String,
        move: Int,
        contributionsScan: List<ContributionFile>,
        stateScan: StateScan,
        index: ViewCallables?,
        viewJvm: ViewJvmMembers?,
        arrangement: ArrangementListKotlin,
    ): ResponseCompletionKotlin {
        val tree = document.tree
        val context = CompletionContexts.auPoint(tree, move)

        // V-G (ADR 0130 G4) — le CATALOGUE de versions : un accès
        // `libs.<préfixe>|` dans un `.kts` propose les SEGMENTS suivants
        // du catalogue lu du DISQUE (lecture TOML directe, PAS les
        // accesseurs générés) — le contexte EXCLUSIF précède les régimes
        // (l'accès catalogue est une convention Gradle, pas une
        // expression Kotlin) ; sans catalogue ou hors `libs.` : muet.
        if (uri.endsWith(".kts")) {
            val directory = directoryDocument(uri)
            val segments = AccesCatalog.segmentsAuPoint(tree, directory, move)
            if (segments.isNotEmpty()) {
                return ResponseCompletionKotlin(
                    kind = KindContextKotlin.MEMBER,
                    proposals = segments.map { segment ->
                        jo.codeide.lsp.kotlin.api.ProposalKotlin(
                            label = segment,
                            nature = jo.codeide.lsp.kotlin.api.NatureProposalKotlin.PROPERTY,
                            detail = "catalogue de versions",
                        )
                    },
                    totalAvailable = segments.size,
                )
            }
        }

        // L'univers, la liaison de la RÉGION contenant le point et la pile
        // des this — les régimes les partagent (une seule construction).
        fun univers(): UniversPreuves {
            val batisseur = ModelProject.Batisseur()
            batisseur.add(ModelProject.contributionKotlin(tree, uri = ""))
            contributionsScan.forEach(batisseur::add)
            return UniversPreuves(
                tree = tree,
                pkg = tree.directivePackage()?.nameQualifie().orEmpty(),
                model = batisseur.figer(),
                index = index,
                stateScan = stateScan,
                script = uri.endsWith(".kts"),
                viewJvm = viewJvm,
            )
        }

        // La collecte : (genre effectif, candidates) — les contextuels
        // courent AVANT le régime membre (un caret dans la liste
        // d'arguments d'un appel membre est une position d'ARGUMENT).
        val kindEffectif: KindContextKotlin
        val candidates: List<ProposalKotlin>
        // V-D — les données SMART du caret : types attendus démontables
        // (KC-01) et constantes déjà citées d'un `when` (KC-04 W1) ; les
        // chaînes d'extensions (KC-02) se sondent au régime MEMBRE.
        val typesAttendus: Set<String>
        val citeesOfQuand: Set<String>
        var openedOverride: Set<String> = emptySet()
        if (context.kind == KindContextKotlin.IMPORT) {
            kindEffectif = KindContextKotlin.IMPORT
            candidates = CompletionImports.collect(context.pathImport.orEmpty(), viewJvm, index)
            typesAttendus = emptySet()
            citeesOfQuand = emptySet()
        } else {
            val univers = univers()
            val region = regionContenant(tree.node, move)
            val link = MarcheTypee.Link(tree = tree, univers = univers, region = region)
            val stack = jo.codeide.lsp.kotlin.resolve.Couches.aPosition(tree, univers, link, move)
            typesAttendus = CompletionSmart.typesAttendus(tree, univers, link, move)
            citeesOfQuand = CompletionSmart.citeesOfQuand(tree, move)
            val contextual = CompletionContextuelle.argumentsNommes(tree, univers, link, stack, move)
                ?: CompletionContextuelle.constantesEnum(tree, univers, link, stack, move)
                ?: CompletionContextuelle.attributesAnnotation(tree, univers, move)
            val override = CompletionSmart.overrideAuPoint(tree, univers, link, move)
            if (override != null) {
                // V-D — KC-05 : les membres OUVRABLES des supertypes
                // après `override fun|val|var ` (le contexte EXCLUSIF :
                // les abstraits devant les ouverts par le contexte de
                // classement, libellés déclassés).
                kindEffectif = override.kind
                candidates = override.proposals
                openedOverride = override.opened
            } else if (contextual != null) {
                kindEffectif = contextual.kind
                candidates = if (contextual.kind == KindContextKotlin.ARGUMENTS_NOMMES) {
                    // V-D — KC-01 T1 (amendement de la fiche 043 consigné
                    // dans la fiche de comportement) : la position
                    // d'argument D'UN APPEL TYPOGRAPHIQUE propose les
                    // arguments nommés ET les expressions de la portée
                    // (le type attendu du paramètre ordonne — jamais
                    // l'exclusivité muette) ; les contextes CONSTANTES_ENUM
                    // et ATTRIBUTS_ANNOTATION restent EXCLUSIFS.
                    contextual.proposals + CompletionNames.collect(
                        tree = tree,
                        univers = univers,
                        link = link,
                        stack = stack,
                        move = move,
                        index = index,
                        viewJvm = viewJvm,
                    )
                } else {
                    contextual.proposals
                }
            } else if (context.kind == KindContextKotlin.MEMBER) {
                kindEffectif = KindContextKotlin.MEMBER
                candidates = CompletionMembers.collect(tree, univers, link, move) +
                    // V-D — KC-02 : les CHAÎNES D'EXTENSIONS applicables
                    // du récepteur typé atteignant le type attendu
                    // (profondeur ≤ 2) se proposent EN PLUS des membres —
                    // la passe se tait sans preuve complète (E4).
                    CompletionSmart.chainsExtensions(
                        tree, univers, link, stack, move, typesAttendus,
                    )
            } else {
                kindEffectif = KindContextKotlin.NAME
                candidates = CompletionNames.collect(
                    tree = tree,
                    univers = univers,
                    link = link,
                    stack = stack,
                    move = move,
                    index = index,
                    viewJvm = viewJvm,
                )
            }
        }

        // L'ARRANGEMENT : classement en chaîne + gel des têtes + plafond
        // honnête. Le plafond suit le RÉGIME : l'espace de membre est BORNÉ
        // par la chaîne du récepteur (le re-filtrage local du client,
        // frontière RPC, y travaille sur l'espace complet) ; les espaces
        // non bornés (noms, imports) plafonnent à l'affichage.
        val limit = if (kindEffectif == KindContextKotlin.MEMBER) {
            ArrangementListKotlin.LIMIT_MEMBER
        } else {
            ArrangementListKotlin.LIMIT_DISPLAY
        }
        // V-D — KC-05 : les membres OUVERTS se déclassent derrière les
        // ABSTRAITS du contexte OVERRIDE (O1 : « les abstraits devant les
        // ouverts ») ; les citées du `when` (KC-04 W1) se déclassent
        // pareillement — jamais cachées.
        val labelsDeclasses = citeesOfQuand + openedOverride
        val arrangees = arrangement.arranger(
            keyContext = keyContext(uri, kindEffectif, tree.node, move),
            candidates = candidates,
            context = ContextRankingKotlin(
                kind = kindEffectif,
                prefix = context.prefix,
                // V-D — le classement SMART : les types attendus
                // démontables ordonnent (KC-01), les libellés déclassés
                // descendent (KC-04 W1 : citées du `when`).
                typesAttendus = typesAttendus,
                labelsDeclasses = labelsDeclasses,
            ),
            limit = limit,
        )
        return ResponseCompletionKotlin(
            kind = kindEffectif,
            proposals = arrangees.proposals,
            totalAvailable = arrangees.totalAvailable,
        )
    }

    /** Le répertoire du document (URI file:) — `null` sinon (document virtuel). */
    private fun directoryDocument(uri: String): java.nio.file.Path? {
        if (!uri.startsWith("file:")) return null
        return try {
            java.nio.file.Path.of(java.net.URI(uri)).parent
        } catch (_: Exception) {
            null
        }
    }

    /**
     * La CLÉ DE STABILITÉ du gel : document + genre + ANCRE — le début
     * (offset STABLE pendant la frappe) de la plus profonde production
     * ANCRANTE couvrant le caret (sélecteur qualifié, appel, `when`,
     * annotation, déclaration porteuse, directive d'import). Deux frappes
     * successives de la MÊME expression partagent la clé : le gel y
     * maintient les têtes à leur rang.
     *
     * @param uri l'identifiant du document ;
     * @param genre le genre effectif du contexte ;
     * @param racine la racine de l'arbre ;
     * @param deplacement l'offset du caret ;
     * @return la clé de contexte.
     */
    private fun keyContext(uri: String, kind: KindContextKotlin, root: NodeTree, move: Int): String {
        var ancre = 0
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind in PRODUCTIONS_ANCRANTES) {
                ancre = node.start
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return "$uri|${kind.name}|$ancre"
    }

    /** Les productions ANCRANTES du gel (leurs DÉBUTS sont stables pendant la frappe). */
    private val PRODUCTIONS_ANCRANTES: Set<com.intellij.platform.syntax.SyntaxElementType> = setOf(
        KtNodeTypes.DOT_QUALIFIED_EXPRESSION,
        KtNodeTypes.SAFE_ACCESS_EXPRESSION,
        KtNodeTypes.CALL_EXPRESSION,
        KtNodeTypes.WHEN,
        KtNodeTypes.ANNOTATION_ENTRY,
        KtNodeTypes.FUN,
        KtNodeTypes.PROPERTY,
        KtNodeTypes.IMPORT_DIRECTIVE,
    )    /**
     * La RÉGION contenant le point : la plus profonde déclaration de
     * fonction ou de propriété (les paramètres et locales y vivent — le
     * miroir des régions propres de la passe de diagnostics).
     *
     * @param racine la racine de l'arbre du document ;
     * @param deplacement l'offset du caret ;
     * @return la région porteuse ; `null` au niveau du document.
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
