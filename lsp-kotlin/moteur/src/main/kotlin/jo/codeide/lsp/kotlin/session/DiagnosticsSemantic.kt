// CodeIDE — diagnostics SÉMANTIQUES d'un document (module :kotlin, étage 2
// vague 2a — fiches 017/022/006 ; vague 2b — fiche 046 : sélecteurs sur
// récepteurs CLASSPATH typés par la vue JVM). Code NEUF jjoblab (clean-room
// — l'ancien `diagnostics/` est en lecture interdite R9.1 ; cette passe est
// écrite cahier en main : garde par déclaration P1-A, preuve d'absence sur
// les types du projet ET de la bibliothèque, journal explain, familles K4
// de la passe typée [DiagnosticsTypage]).
package jo.codeide.lsp.kotlin.session

import com.intellij.platform.syntax.SyntaxElementType
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.index.ViewCallables
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.resolve.ClotureInheritance
import jo.codeide.lsp.kotlin.resolve.Clotures
import jo.codeide.lsp.kotlin.resolve.ContributionFile
import jo.codeide.lsp.kotlin.resolve.Couches
import jo.codeide.lsp.kotlin.resolve.LayerThis
import jo.codeide.lsp.kotlin.resolve.StateScan
import jo.codeide.lsp.kotlin.resolve.ExplicationsNonResolus
import jo.codeide.lsp.kotlin.resolve.FormeReference
import jo.codeide.lsp.kotlin.resolve.KindMemberInherited
import jo.codeide.lsp.kotlin.resolve.KindMemberProject
import jo.codeide.lsp.kotlin.resolve.IssueSelection
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.MemberInherited
import jo.codeide.lsp.kotlin.resolve.MemberProject
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.resolve.StackThis
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.TypeProject
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import jo.codeide.lsp.kotlin.resolve.ViewJvmMembers
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * La passe SÉMANTIQUE des diagnostics d'un document (pure — aucun état,
 * appelée sous verrou de lecture) : `kt.unresolved` (preuve d'absence) et
 * `kt.missingReturn` (preuve locale), selon la garde PAR DÉCLARATION du
 * chantier P1-A (fiche 017).
 *
 * ## La garde par déclaration (fiche 017)
 *
 * - un document portant des marqueurs d'erreur n'est plus écarté EN BLOC :
 *   seules les DÉCLARATIONS dont le sous-arbre parse proprement sont
 *   diagnostiquées (« régions propres ») ;
 * - un nom DÉCLARÉ n'importe où dans le document (déclaration en cours de
 *   frappe ou avalie par la récupération d'erreur) n'est JAMAIS signalé ;
 * - une ZONE package/import brisée coupe la preuve d'absence pour TOUT le
 *   document (les noms importés ne sont plus fiables) ;
 * - un EN-TÊTE de classe brisée (supertypes, paramètres de type) rend les
 *   membres hérités illisibles : les membres propres restent diagnostiqués
 *   (preuves locales) mais PAS absence-fiables.
 *
 * ## Les univers ouverts (fiche 022 — jamais de faux positif)
 *
 * Un héritage ÉCRIT, un enum, une data class ouvrent l'univers des membres :
 * noms nus muets à l'intérieur de ces classes, sélecteurs muets sur ces
 * récepteurs (le jeu de membres complet ne peut pas être constitué).
 *
 * ## Le régime dégradé (fiche 046, garde « sans classpath jamais signalé »)
 *
 * La passe ne prouve RIEN tant que le guichet d'index est muet (classpath
 * non posé ou passe non publiée — fiche 042) ou que le scan est PARTIEL.
 */
internal object DiagnosticsSemantic {

    /**
     * Calcule les diagnostics sémantiques du document.
     *
     * @param document le document ouvert (texte + arbre) ;
     * @param uri l'identifiant du document (le régime script se déduit du
     * suffixe `.kts`) ;
     * @param contributionsScan les contributions du scan des racines (le
     * document COURANT exclu — la session filtre son doublon périmé) ;
     * @param etatScan l'état du scan des racines ;
     * @param index la vue des appelables du classpath (guichet de la fiche
     * 042) ; `null` = régime dégradé, TOUTE la passe se tait ;
     * @param vueJvm la vue JVM des membres du classpath (vague 2b — ADR
     * 0223) ; `null` = les sélecteurs sur récepteurs de bibliothèque
     * restent muets.
     * @return les diagnostics sémantiques en ordre du document ; liste vide
     * en régime dégradé (jamais d'exception).
     */
    internal fun compute(
        document: DocumentOpened,
        uri: String,
        contributionsScan: List<ContributionFile>,
        stateScan: StateScan,
        index: ViewCallables?,
        viewJvm: ViewJvmMembers? = null,
    ): List<DiagnosticKotlin> {
        // Régime dégradé : le guichet est muet — AUCUNE preuve (fiche 046,
        // comportement « kt-unresolved---sans-classpath,-jamais-signale »).
        if (index == null) return emptyList()

        val tree = document.tree
        val script = uri.endsWith(".kts")
        val pkg = tree.directivePackage()?.nameQualifie().orEmpty()

        // Le modèle du document PRIME (premier ajouté : ses FQCN gagnent).
        val batisseur = ModelProject.Batisseur()
        batisseur.add(ModelProject.contributionKotlin(tree, uri = ""))
        contributionsScan.forEach(batisseur::add)
        val model = batisseur.figer()

        val univers = UniversPreuves(
            tree = tree,
            pkg = pkg,
            model = model,
            index = index,
            stateScan = stateScan,
            script = script,
            viewJvm = viewJvm,
        )

        val contexts = Contexts(
            document = document,
            univers = univers,
            namesDeclares = collectNamesDeclares(tree),
            directivesBruisees = directivesPortentError(tree.node),
        )

        val diagnostics = mutableListOf<DiagnosticKotlin>()
        for (declaration in declarationsHighLevel(tree)) {
            visitDeclaration(
                declaration, contexts, diagnostics,
                stack = StackThis.VIDE,
                path = emptyList(),
                namesZone = emptySet(),
                enteteBrisee = false,
            )
        }
        // V-C — `@Suppress` SERVI (GK-021) : les annotations @Suppress des
        // déclarations englobantes éteignent leurs codes dans leurs régions
        // (le joker "*"/"all" couvre tout — miroir kotlinc).
        return diagnostics.filterNot {
            DiagnosticsElargis.removedA(univers, it.range.start, it.code.code)
        }
    }

    /**
     * Les déclarations de PREMIER NIVEAU du document (vague 2e — fiche
     * 027) : les enfants DIRECTS de la racine pour un fichier, les enfants
     * du BLOC du SCRIPT pour un `.kts` — les instructions d'un script sont
     * des déclarations POUR LA PASSE SÉMANTIQUE (le Kotlin standard du
     * script résout, la garde D3 s'y exerce) ; la facade
     * `KtFichier.declarations()` reste sur sa frontière étage 1 (les
     * instructions ne sont pas des déclarations DOCUMENTAIRES).
     */
    private fun declarationsHighLevel(tree: KtFile): List<NodeTree> {
        val children = tree.node.children
        val blocScript = children
            .firstOrNull { it.kind == KtNodeTypes.SCRIPT }
            ?.children?.firstOrNull { it.kind == KtNodeTypes.BLOCK }
        val holders = blocScript?.children ?: children
        return holders.filter { it.kind in jo.codeide.lsp.kotlin.parse.kt.FabriqueKt.kindsDeclaration }
    }

    // ------------------------------------------------------------------
    // Régions (la garde par déclaration — fiche 017).
    // ------------------------------------------------------------------

    /**
     * Visite une déclaration : région propre si son sous-arbre est sain ;
     * une déclaration de type visite son EN-TÊTE (types de la clause et du
     * constructeur primaire) puis ses MEMBRES récursivement.
     *
     * La vague 2c y construit la PILE DES THIS (fiches 044/028/040) : une
     * classe NOMMÉE empile sa couche (le type du modèle + sa CLÔTURE
     * d'héritage — mixte projet/classpath), un OBJET ANONYME empile la
     * sienne (supertypes résolus + membres du corps) ; la ZONE DE
     * CONSTRUCTION porte les paramètres NUS du primaire (initialisateurs,
     * init — PAS les méthodes, fiche 028 : `contexte` hors zone est
     * SIGNALÉ, miroir kotlinc).
     *
     * @param noeud la déclaration visitée ;
     * @param contextes les contextes de la passe ;
     * @param diagnostics l'accumulateur des émissions ;
     * @param pile la pile des this des couches ENGLOBANTES ;
     * @param chemin les noms des types englobants (FQCN pointé du modèle) ;
     * @param nomsZone les noms en portée dans la ZONE DE CONSTRUCTION
     * courante (paramètres nus du primaire de la classe englobante) ;
     * @param enteteBrisee l'en-tête de la classe englobante est-elle brisée
     * (absence muette dans les membres — fiche 017).
     */
    private fun visitDeclaration(
        node: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        stack: StackThis,
        path: List<String>,
        namesZone: Set<String>,
        enteteBrisee: Boolean,
        suspendEnglobant: Boolean = false,
    ) {
        when (node.kind) {
            KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                val name = nameOfDeclaration(node)
                val body = node.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY }
                val enteteSaine = entetePropre(node, body)

                // La ZONE DE CONSTRUCTION de la classe : les paramètres NUS
                // du primaire (sans val/var — les val/var sont des MEMBRES,
                // gardés par la déclaration documentaire) y sont en portée
                // (initialisateurs, init, entrées d'enum) — PAS dans les
                // méthodes (fiche 028).
                val zone = if (name != null) parametersPrimaireNus(node) else emptySet()
                if (enteteSaine) {
                    // V-A — l'EN-TÊTE (dont la clause d'appel du SUPER) voit
                    // la zone de construction DE LA CLASSE MÊME : `) : KtNoeud(noeud,
                    // source)` — les arguments du super vivent des paramètres
                    // nus du PRIMAIRE DE LA CLASSE (fiche 028 — l'oubli
                    // fabriquait les faux positifs de la famille « source »).
                    visitZone(node, body, contexts, diagnostics, stack, zone)
                }

                // La COUCHE de la déclaration : nommée (modèle + clôture)
                // ou anonyme (supertypes résolus + membres du corps) — les
                // constructeurs PARTAGÉS de [Couches] (miroir de la pile par
                // position de la complétion/survol).
                val layer = if (name != null) {
                    Couches.nommee(contexts.univers, path, name)
                } else {
                    Couches.anonyme(contexts.univers, node)
                }
                val stackInternal = if (name != null || node.kind == KtNodeTypes.OBJECT_DECLARATION) {
                    stack.empiler(layer)
                } else {
                    stack
                }

                if (body != null) {
                    for (member in body.children) {
                        val zoneMember = when (member.kind) {
                            KtNodeTypes.FUN -> emptySet()
                            else -> zone
                        }
                        visitDeclaration(
                            member, contexts, diagnostics,
                            stackInternal,
                            if (name != null) path + name else path,
                            zoneMember,
                            !enteteSaine,
                            suspendEnglobant,
                        )
                    }
                }
            }
            else -> {
                // Fonction, propriété, typealias, entrée d'enum : une région
                // si le sous-arbre est propre (les déclarations cassées ne
                // diagnostiquent RIEN — leurs noms restent des gardes).
                if (subTreePropre(node)) {
                    visitRegion(node, contexts, diagnostics, stack, namesZone, enteteBrisee, suspendEnglobant)
                }
            }
        }
    }

    /**
     * Les noms des paramètres NUS du constructeur PRIMAIRE (sans `val`/
     * `var` — fiche 028 : ils ne vivent que dans la ZONE DE CONSTRUCTION).
     */
    private fun parametersPrimaireNus(node: NodeTree): Set<String> {
        val primaire = node.children.firstOrNull { it.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR }
        val list = primaire?.children?.firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
            ?: node.children.firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
            ?: return emptySet()
        val names = mutableSetOf<String>()
        for (parameter in list.children.filter { it.kind == KtNodeTypes.VALUE_PARAMETER }) {
            val isMember = parameter.tokensPropres.any {
                it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD
            }
            if (isMember) continue
            nameOfDeclaration(parameter)?.let { names.add(it) }
        }
        return names
    }

    /**
     * Visite l'EN-TÊTE d'une déclaration de type saine : le nœud SANS son
     * corps (les types de la clause de supertypes et du constructeur primaire
     * sont vérifiés — ce sont des positions de types à part entière ; la
     * clause d'appel du super voit la ZONE DE CONSTRUCTION, fiche 028).
     */
    private fun visitZone(
        node: NodeTree,
        body: NodeTree?,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        stack: StackThis,
        namesZone: Set<String>,
    ) {
        val link = contexts.linkOfDocument()
        for (child in node.children) {
            if (child === body) continue
            walk(child, contexts, diagnostics, link, stack, namesZone, enteteBrisee = false)
        }
    }

    /** Visite une RÉGION PROPRE (fonction, propriété, membre sain). */
    private fun visitRegion(
        node: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        stack: StackThis,
        namesZone: Set<String>,
        enteteBrisee: Boolean,
        suspendEnglobant: Boolean = false,
    ) {
        if (node.kind == KtNodeTypes.FUN) {
            verifyResultMissing(node, diagnostics)
        }
        val link = contexts.linkLocale(node)
        // V-A — le RÉCEPTEUR D'EXTENSION d'une fonction (`fun X.alea() { … }`)
        // : ses membres sont en portée IMPLICITE dans le corps (miroir de
        // la pile des this) — la couche TYPÉE résout `alias()`/
        // `nomQualifie()` nus ; un récepteur NON TYPABLE rend la couche
        // OPAQUE (ses membres sont invisibles : jamais un faux positif).
        val stackInternal = receiverExtension(node, contexts)?.let { stack.empiler(it) } ?: stack
        walk(node, contexts, diagnostics, link, stackInternal, namesZone, enteteBrisee)
        // La passe TYPÉE de la famille K4 (fiche 046 — vague 2b) : les cinq
        // familles sémantiques sur la région propre.
        DiagnosticsTyping.verify(node, contexts.univers, link, diagnostics)
        // V-C — les familles ÉLARGIES par décidabilité (ADR 0125 : le
        // `when` non exhaustif, l'appel suspend hors contexte).
        DiagnosticsElargis.verify(node, contexts.univers, link, suspendEnglobant, diagnostics)
    }

    /**
     * V-A — la COUCHE du RÉCEPTEUR D'EXTENSION d'une fonction (le TYPE
     * écrit AVANT la liste de paramètres) : typée quand le récepteur
     * résout (projet, import, catalogue), OPAQUE sinon (les membres d'un
     * récepteur inconnu ne se prouvent jamais absents).
     */
    private fun receiverExtension(function: NodeTree, contexts: Contexts): LayerThis? {
        if (function.kind != KtNodeTypes.FUN) return null
        val listParams = function.children
            .firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST } ?: return null
        val receiver = function.children
            .takeWhile { it !== listParams }
            .lastOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?: return null
        val nameType = receiver.textCanonique.substringBefore('<').trim().removeSuffix("?").trim()
        if (nameType.isEmpty()) return null
        val type = contexts.univers.resolveTypeEcrit(nameType)
        return if (type != null) {
            Couches.ofType(contexts.univers, type)
        } else {
            LayerThis(typeInternal = null, cloture = null, opaque = true)
        }
    }

    // ------------------------------------------------------------------
    // Preuve locale : le retour manquant (fiche 017 ; gardes 046 en 2b).
    // ------------------------------------------------------------------

    /**
     * La preuve locale du RETOUR MANQUANT (fiche 017, comportement « region
     * propre - preuve locale (retour manquant) pendant l'edition ailleurs » ;
     * les gardes complètes de la fiche 046 arrivent en vague 2b) : un corps
     * de BLOC, un type de retour ÉCRIT autre que `Unit`, et AUCUN `return`
     * NI `throw` dans le bloc (sous-rapport assumé : un `return` imbriqué
     * dans un lambda éteint la preuve — jamais faux).
     */
    private fun verifyResultMissing(node: NodeTree, diagnostics: MutableList<DiagnosticKotlin>) {
        val bloc = node.children.firstOrNull { it.kind == KtNodeTypes.BLOCK } ?: return
        val typeResult = typeResultEcritOfFunction(node) ?: return
        if (typeResult == "Unit") return
        if (containsKind(bloc, KtNodeTypes.RETURN) || containsKind(bloc, KtNodeTypes.THROW)) return
        val name = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER } ?: return
        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.RESULT_MISSING,
                severity = SeverityKotlin.ERROR,
                range = RangeText(name.start, name.end),
                message = "Retour manquant : la fonction « ${name.text} » déclare un type de retour " +
                    "« $typeResult » mais son corps de bloc ne retourne rien",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /** Le type de retour ÉCRIT d'une fonction (après la liste de paramètres). */
    private fun typeResultEcritOfFunction(node: NodeTree): String? {
        val children = node.children
        val listParams = children.indexOfFirst { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
        if (listParams < 0) return null
        for (i in (listParams + 1) until children.size) {
            if (children[i].kind != KtNodeTypes.TYPE_REFERENCE) continue
            return children[i].textCanonique.substringBefore('<').ifEmpty { null }
        }
        return null
    }

    // ------------------------------------------------------------------
    // Saineté des zones (les gardes de la fiche 017).
    // ------------------------------------------------------------------

    /** Le sous-arbre porte-t-il un nœud d'erreur (la région est-elle propre) ? */
    private fun subTreePropre(node: NodeTree): Boolean {
        if (node.messageError != null) return false
        return node.children.all { subTreePropre(it) }
    }

    /**
     * L'EN-TÊTE d'une déclaration de type (le nœud SANS son corps) est-elle
     * propre ? Les erreurs du CORPS ne contaminent pas l'en-tête (fiche 017 :
     * le membre propre d'une classe au membre cassé reste diagnostiqué).
     */
    private fun entetePropre(node: NodeTree, body: NodeTree?): Boolean {
        if (body == null) return subTreePropre(node)
        fun propreOutsideBody(n: NodeTree): Boolean {
            if (n === body) return true
            if (n.messageError != null) return false
            return n.children.all(::propreOutsideBody)
        }
        return propreOutsideBody(node)
    }

    /** Le nœud porte-t-il ce modificateur doux (MODIFIER_LIST comprise) ? */
    private fun holderModifier(node: NodeTree, modifier: SyntaxElementType): Boolean {
        return node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == modifier } }
    }

    /** Le nom d'un nœud déclaration (premier IDENTIFIER propre — aide 2c). */
    private fun nameOfDeclaration(node: NodeTree): String? {
        return node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
    }

    /** Les directives package/import portent-elles une erreur de syntaxe ? */
    private fun directivesPortentError(root: NodeTree): Boolean {
        return portentError(root, KtNodeTypes.PACKAGE_DIRECTIVE) ||
            portentError(root, KtNodeTypes.IMPORT_DIRECTIVE)
    }

    /** Une directive du genre donné porte-t-elle une erreur ? */
    private fun portentError(root: NodeTree, kind: SyntaxElementType): Boolean {
        fun porter(n: NodeTree): Boolean {
            if (n.kind == kind) return !subTreePropre(n)
            return n.children.any(::porter)
        }
        return porter(root)
    }

    /** Collecte les noms DÉCLARÉS du document (gardes : data synthétisés compris). */
    private fun collectNamesDeclares(tree: KtFile): Set<String> {
        val names = mutableSetOf<String>()
        fun collect(node: NodeTree, inPrimaire: Boolean) {
            // Un PARAMÈTRE NU du constructeur PRIMAIRE (sans `val`/`var`)
            // n'est PAS un nom déclaré du document : il ne vit que dans la
            // ZONE DE CONSTRUCTION (fiche 028 — `contexte` hors zone est
            // SIGNALÉ, miroir kotlinc) ; les `val`/`var` restent des
            // MEMBRES (garde documentaire inchangée).
            val parameterNuOfPrimaire = inPrimaire && node.kind == KtNodeTypes.VALUE_PARAMETER &&
                node.tokensPropres.none {
                    it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD
                }
            if (node.kind in UniversPreuves.KINDS_DECLARATION && !parameterNuOfPrimaire) {
                node.tokensPropres
                    .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                    ?.let { names.add(it) }
            }
            // Data class : les membres SYNTHÉTISÉS (copy, componentN) sont
            // accessibles sans sélecteur dans la classe — jamais signalés.
            if (node.kind == KtNodeTypes.CLASS && holderModifier(node, KtTokens.DATA_MODIFIER)) {
                names.add("copy")
                val primaire = node.children.firstOrNull { it.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR }
                val list = primaire?.children?.firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
                var properties = 0
                if (list != null) {
                    for (parameter in list.children.filter { it.kind == KtNodeTypes.VALUE_PARAMETER }) {
                        if (parameter.tokensPropres.any {
                                it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD
                            }
                        ) {
                            properties++
                        }
                    }
                }
                for (rank in 1..properties) names.add("component$rank")
            }
            for (child in node.children) {
                collect(child, inPrimaire || child.kind == KtNodeTypes.PRIMARY_CONSTRUCTOR)
            }
        }
        collect(tree.node, inPrimaire = false)
        return names
    }

    /** Le sous-arbre contient-il un nœud de ce genre ? */
    private fun containsKind(node: NodeTree, kind: SyntaxElementType): Boolean {
        if (node.kind == kind) return true
        return node.children.any { containsKind(it, kind) }
    }

    // ------------------------------------------------------------------
    // La marche des références.
    // ------------------------------------------------------------------

    /**
     * La MARCHE des références d'une zone : vérifie chaque référence (nom
     * nu, sélecteur qualifié, type écrit, CHEMIN FQN) et rend les arguments,
     * lambdas et expressions imbriquées à la marche.
     *
     * La vague 2c y tisse la PILE DES THIS : les OBJETS ANONYMES empilent
     * leur couche (le this implicite le plus profond d'abord), les lambdas
     * traînantes d'un `apply`/`also`/`run` sur récepteur TYPÉ portent le
     * récepteur en this implicite (fiche 028), et la ZONE DE CONSTRUCTION
     * (`field` des accesseurs, paramètres nus du primaire) garde ses noms.
     *
     * @param noeud le nœud visité ;
     * @param liaison la liaison nom → type écrit des portées locales ;
     * @param pile la pile des this de la position ;
     * @param nomsZone les noms de la ZONE DE CONSTRUCTION courante
     * (paramètres nus du primaire, `field` des accesseurs) ;
     * @param enteteBrisee l'en-tête de la classe englobante est brisée
     * (absence muette — fiche 017).
     */
    private fun walk(
        node: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        link: MarcheTypee.Link,
        stack: StackThis,
        namesZone: Set<String>,
        enteteBrisee: Boolean,
    ) {
        when (node.kind) {
            KtNodeTypes.USER_TYPE -> {
                if (node.children.none { it.kind == KtNodeTypes.USER_TYPE }) {
                    // Le type SIMPLE porte la vérification ; ses ARGUMENTS
                    // marchent — la RÉFÉRENCE du nom ne re-marche PAS en nom
                    // nu (elle est une position de TYPE, jamais un usage :
                    // l'émission y serait DOUBLÉE).
                    node.children
                        .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                        ?.let { verifyNameType(it, contexts, diagnostics, stack, enteteBrisee) }
                    node.children
                        .filter { it.kind != KtNodeTypes.REFERENCE_EXPRESSION }
                        .forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
                } else {
                    // Un type QUALIFIÉ (`android.os.Bundle`, `Aquarium.Bac`,
                    // `Conteneur.Fabrique` — vague 2c, fiches 044/028/029) :
                    // le CHEMIN COMPLET décide. S'il résout (projet imbriqué,
                    // import + `$` classpath, classe de packages), tous les
                    // segments restent MUETS ; sinon UN SEUL segment est
                    // faillible — le DERNIER (le nom de classe) — les
                    // segments amont sont des PAQUETS potentiels, jamais
                    // signalés (E4/E4bis).
                    verifyTypeQualifie(node, contexts, diagnostics, stack, enteteBrisee)
                    node.children
                        .filter { it.kind == KtNodeTypes.TYPE_ARGUMENT_LIST }
                        .forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
                }
            }
            KtNodeTypes.DOT_QUALIFIED_EXPRESSION, KtNodeTypes.SAFE_ACCESS_EXPRESSION -> {
                val receiver = node.children.firstOrNull()
                val selector = node.children.lastOrNull()
                if (receiver != null && selector != null && receiver !== selector) {
                    // Le CHEMIN FQN d'identifiants nus (vague 2c — fiche 028 :
                    // `exo.paq.ClassePublique()` sans import, `Aquarium.Bac()`)
                    // : si la RACINE ne résout PAS comme valeur et que le
                    // chemin complet RÉSOUT comme classe, TOUT est muet ; s'il
                    // ne résout pas, la racine ET la feuille appelée sont
                    // signalées, le MILIEU (paquet) muet — miroir kotlinc.
                    if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
                        walkPathFqn(node, receiver, selector, contexts, diagnostics, link, stack, namesZone, enteteBrisee)
                    ) {
                        return
                    }
                    // Le RÉCEPTEUR marche d'abord (nom nu candidat), le
                    // sélecteur est vérifié par le type complet du récepteur.
                    walk(receiver, contexts, diagnostics, link, stack, namesZone, enteteBrisee)
                    verifySelector(receiver, selector, contexts, diagnostics, link, stack, enteteBrisee)
                    // Les ARGUMENTS et lambdas de l'appel sélecteur marchent
                    // (la callee elle-même ne re-marche pas) ; la lambda
                    // traînante d'un `apply`/`also`/`run` sur récepteur typé
                    // porte le RÉCEPTEUR en this implicite (fiche 028).
                    if (selector.kind == KtNodeTypes.CALL_EXPRESSION) {
                        val nameSelector = selector.children
                            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                            ?.textCanonique.orEmpty()
                        val stackLambda = if (nameSelector in Couches.FUNCTIONS_APPLIQUANTES) {
                            // V-A — le récepteur TYPÉ prête ses membres ;
                            // un récepteur NON TYPABLE prête une couche
                            // OPAQUE (les membres de `this` implicite sont
                            // invisibles : jamais un faux positif sur le
                            // corps d'un `apply` du classpath non lisible).
                            when (val type = TypingBound.typeOfLexpression(receiver, contexts.univers, link, stack)) {
                                null -> stack.empiler(LayerThis(typeInternal = null, cloture = null, opaque = true))
                                else -> stack.empiler(Couches.ofType(contexts.univers, type))
                            }
                        } else {
                            null
                        }
                        selector.children
                            .filter { it.kind != KtNodeTypes.REFERENCE_EXPRESSION }
                            .forEach {
                                walk(
                                    it, contexts, diagnostics, link,
                                    stackLambda ?: stack, namesZone, enteteBrisee,
                                )
                            }
                    }
                }
            }
            KtNodeTypes.OBJECT_LITERAL, KtNodeTypes.OBJECT_DECLARATION -> {
                // La PILE DES THIS (vague 2c — fiche 028) : un objet ANONYME
                // en position d'EXPRESSION empile sa couche (ses supertypes
                // résolus + les membres de son corps) pour la marche de son
                // corps ; sa clause de supertypes marche dans la pile
                // EXTERNE (les arguments du super y sont évalués).
                if (node.kind == KtNodeTypes.OBJECT_LITERAL || nameOfDeclaration(node) == null) {
                    val layer = Couches.anonyme(contexts.univers, node)
                    val stackInternal = stack.empiler(layer)
                    for (child in node.children) {
                        if (child.kind == KtNodeTypes.SUPER_TYPE_LIST) {
                            walk(child, contexts, diagnostics, link, stack, namesZone, enteteBrisee)
                        } else {
                            walk(child, contexts, diagnostics, link, stackInternal, namesZone, enteteBrisee)
                        }
                    }
                } else {
                    node.children.forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
                }
            }
            KtNodeTypes.PROPERTY_ACCESSOR -> {
                // Un accesseur CUSTOM : `field` y est en portée (fiche 028 —
                // `set(valeur) { field = valeur + 1 }`) ; son paramètre est
                // une DÉCLARATION (garde documentaire).
                val zoneAccessor = namesZone + "field"
                node.children.forEach { walk(it, contexts, diagnostics, link, stack, zoneAccessor, enteteBrisee) }
            }
            KtNodeTypes.CALL_EXPRESSION -> {
                // Un appel NU : la callee est un nom nu candidat, les
                // arguments et lambdas marchent. Vague 2f (fiche 047) : la
                // lambda traînante d'un `with(récepteur) { … }` porte le
                // PREMIER ARGUMENT en this implicite (miroir de
                // `apply`/`also`/`run` — le récepteur vit dans les
                // ARGUMENTS, pas avant le point).
                node.children
                    .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                    ?.let { verifyNameNu(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
                val stackWith = stackImpliciteWith(node, contexts, link, stack)
                for (child in node.children) {
                    // La callee ne re-marche PAS (verifierNomNu l'a déjà
                    // couverte — l'émission y serait DOUBLÉE).
                    if (child.kind == KtNodeTypes.REFERENCE_EXPRESSION) continue
                    if (child.kind == KtNodeTypes.LAMBDA_ARGUMENT && stackWith != null) {
                        walk(child, contexts, diagnostics, link, stackWith, namesZone, enteteBrisee)
                    } else {
                        walk(child, contexts, diagnostics, link, stack, namesZone, enteteBrisee)
                    }
                }
            }
            KtNodeTypes.REFERENCE_EXPRESSION -> {
                verifyNameNu(node, contexts, diagnostics, link, stack, namesZone, enteteBrisee)
            }
            KtNodeTypes.CALLABLE_REFERENCE_EXPRESSION -> {
                // V-A — une RÉFÉRENCE APPELABLE `récepteur::membre` : le
                // RÉCEPTEUR marche comme nom nu candidat, le MEMBRE se
                // vérifie comme SÉLECTEUR sur le récepteur typé (l'ancienne
                // marche génétique le vérifiait comme nom NU — faux positifs
                // « add »/« ajouter » de la mesure P1).
                val receiver = node.children.firstOrNull()
                val member = node.children.lastOrNull()
                if (receiver != null && member != null && receiver !== member) {
                    walk(receiver, contexts, diagnostics, link, stack, namesZone, enteteBrisee)
                    verifySelector(receiver, member, contexts, diagnostics, link, stack, enteteBrisee)
                }
            }
            KtNodeTypes.LAMBDA_EXPRESSION -> {
                // Étage 3 vague 3d (fiche 038) : une lambda EN POSITION
                // dont l'ATTENTE porte un RÉCEPTEUR prête ce récepteur
                // comme this implicite du CORPS — `Etage { compter() }`
                // (PorteeMaison.() -> Unit, projet), `Ecran { bricoler() }`
                // (classpath), `buildList { add(…) }` (Function1 rendu par
                // l'index). Miroir de la pile des this de Couches.aPosition.
                val layerPortee = TypingBound.receiverAttenduOfLambda(
                    contexts.univers.tree,
                    node.start,
                    contexts.univers,
                )?.let { Couches.ofType(contexts.univers, it) }
                val stackPortee = if (layerPortee != null) stack.empiler(layerPortee) else stack
                node.children.forEach {
                    walk(it, contexts, diagnostics, link, stackPortee, namesZone, enteteBrisee)
                }
            }
            KtNodeTypes.VALUE_ARGUMENT -> {
                // Un argument NOMMÉ (`copy(x = 1)`) : le nom de l'argument
                // (production `VALUE_ARGUMENT_NAME`) n'est JAMAIS un usage —
                // la VALEUR marche seule.
                node.children
                    .filter { it.kind != KtNodeTypes.VALUE_ARGUMENT_NAME }
                    .forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
            }
            else -> {
                node.children.forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
            }
        }
    }

    /**
     * Marche un CHEMIN FQN d'identifiants nus (vague 2c — fiche 028) :
     * `exo.paq.ClassePublique()`, `Aquarium.Bac()`. La racine ne résout
     * pas comme VALEUR (nom nu SIGNALABLE) : si le chemin complet résout
     * comme CLASSE, tous les segments sont muets (seuls les ARGUMENTS de
     * l'appel feuille marchent) ; sinon la RACINE et la FEUILLE APPELÉE
     * sont émis, le MILIEU (paquet potentiel) muet.
     *
     * @return `true` si la marche est CONSOMMÉE par le chemin (l'appelant
     * ne re-marche PAS le récepteur) ; `false` pour la marche standard.
     */
    private fun walkPathFqn(
        node: NodeTree,
        receiver: NodeTree,
        selector: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        link: MarcheTypee.Link,
        stack: StackThis,
        namesZone: Set<String>,
        enteteBrisee: Boolean,
    ): Boolean {
        val segments = chainIdentifiants(node) ?: return false
        if (segments.size < 2) return false

        // La RACINE doit être un nom nu NON résolu (SIGNALABLE) : une racine
        // valeur (locale, paramètre, classe, import) ou un nom de la ZONE DE
        // CONSTRUCTION (paramètre nu du primaire — fiche 028 : le sélecteur
        // d'une valeur en zone relève de la marche standard) relève de la
        // marche standard par sélecteur.
        val root = segments.first()
        if (root in namesZone) return false
        val rootNode = nodeReferenceRoot(node) ?: return false
        // V-A — les gardes de la marche des noms nus couvrent AUSSI la
        // racine d'un chemin (`it.name`, `this.layoutInflater`…) : le
        // contournement par le chemin fabriquait les faux positifs MAJEURS
        // de la mesure P1 (familles « it » et « this »).
        if (!nameNuSignalable(rootNode, contexts, link, stack)) return false
        if (contexts.univers.resolveNameNu(root, contexts.namesDeclares, link, stack) !=
            UniversPreuves.Verdict.SIGNALABLE
        ) {
            return false
        }

        // Les ARGUMENTS de l'appel feuille marchent dans tous les cas.
        val arguments: List<NodeTree> = if (selector.kind == KtNodeTypes.CALL_EXPRESSION) {
            selector.children.filter { it.kind != KtNodeTypes.REFERENCE_EXPRESSION }
        } else {
            emptyList()
        }

        // Le chemin complet RÉSOUT : tout est muet (fiche 028 — « expression
        // complétée sans import »).
        if (contexts.univers.pathClass(segments) != null) {
            arguments.forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
            return true
        }

        // Le chemin de PACKAGE (vague 2e — fiche 025 : « appel complet
        // qualifié, premier segment (paquet) ») : le PRÉFIXE du chemin est
        // un package CONNU de l'index (`kotlin.io.println(…)` — la racine
        // et le milieu sont des PAQUETS, jamais signalés) ; la FEUILLE
        // seule est faillible, comme APPELABLE de ce package (voie 6).
        if (segments.size >= 2) {
            val prefix = segments.dropLast(1).joinToString(".")
            val index = contexts.univers.index
            if (index != null && index.pkgKnown(prefix)) {
                val feuilleName = segments.last()
                val appelee = selector.kind == KtNodeTypes.CALL_EXPRESSION
                if (appelee && contexts.univers.namesNusProuvables && !contexts.univers.script) {
                    if (index.topPerName(feuilleName).none { it.pkg == prefix }) {
                        selector.children
                            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                            ?.let { feuille ->
                                emettreNonResolved(
                                    reference = feuille,
                                    name = feuilleName,
                                    forme = FormeReference.NAME_NU,
                                    issue = IssueSelection.UNKNOWN,
                                    receiver = null,
                                    contexts = contexts,
                                    diagnostics = diagnostics,
                                )
                            }
                    }
                }
                arguments.forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
                return true
            }
        }

        // V-A — un PRÉFIXE du chemin est un PAQUET CONNU (projet ou index)
        // ou une CLASSE RÉSOLUE, ou le chemin AMORCE un import du document :
        // la RACINE est un nom de paquet/classe, jamais un récepteur
        // inconnu (`jo.codeide….Classe.ENTRÉE`, `org.jetbrains….KtNodeTypes.FUN`
        // — familles « racines » de la mesure P1). La FEUILLE reste
        // faillible uniquement quand le préfixe PARENT est un PAQUET du
        // PROJET dont elle ne vit pas (miroir de la branche classpath).
        if (pathPrimerKnown(segments, contexts)) {
            val feuilleName = segments.last()
            val prefixParent = segments.dropLast(1).joinToString(".")
            val appelee = selector.kind == KtNodeTypes.CALL_EXPRESSION
            if (appelee && segments.size >= 3 &&
                contexts.univers.namesNusProuvables && !contexts.univers.script &&
                prefixParent in contexts.univers.model.pkgsKnown() &&
                contexts.univers.pathClass(segments.dropLast(1)) == null
            ) {
                val vitIci = contexts.univers.model.callables(feuilleName, prefixParent).isNotEmpty() ||
                    contexts.univers.model.type("$prefixParent.$feuilleName") != null
                if (!vitIci) {
                    selector.children
                        .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                        ?.let { feuille ->
                            emettreNonResolved(
                                reference = feuille,
                                name = feuilleName,
                                forme = FormeReference.NAME_NU,
                                issue = IssueSelection.UNKNOWN,
                                receiver = null,
                                contexts = contexts,
                                diagnostics = diagnostics,
                            )
                        }
                }
            }
            arguments.forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
            return true
        }

        // Le chemin ne résout pas : la RACINE (récepteur inconnu — miroir
        // kotlinc « unresolved: exo ») est émise ; la FEUILLE APPELÉE ne
        // l'est que pour un chemin de CLASSE QUALIFIÉE (≥ 3 segments :
        // paquet.paquet.Classe — fiche 028) — un sélecteur de MÉTHODE sur
        // récepteur inconnel (2 segments : `contexte.toString()`) reste au
        // récepteur seul ; le MILIEU (paquet) reste toujours muet.
        if (contexts.univers.namesNusProuvables && !contexts.univers.script) {
            if (segments.size >= 3 && selector.kind == KtNodeTypes.CALL_EXPRESSION) {
                selector.children
                    .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                    ?.let { feuille ->
                        emettreNonResolved(
                            reference = feuille,
                            name = feuille.textCanonique,
                            forme = FormeReference.NAME_NU,
                            issue = IssueSelection.UNKNOWN,
                            receiver = null,
                            contexts = contexts,
                            diagnostics = diagnostics,
                        )
                    }
            }
            emettreNonResolved(
                reference = rootNode,
                name = root,
                forme = FormeReference.NAME_NU,
                issue = IssueSelection.UNKNOWN,
                receiver = null,
                contexts = contexts,
                diagnostics = diagnostics,
            )
        }
        arguments.forEach { walk(it, contexts, diagnostics, link, stack, namesZone, enteteBrisee) }
        return true
    }

    /**
     * V-A — le chemin amorce-t-il un PAQUET CONNU ou une CLASSE RÉSOLUE (un
     * PRÉFIXE propre du chemin — projet, index ou AMORCE d'un import du
     * document) ? La racine d'un tel chemin est un nom de paquet ou de
     * classe, jamais un récepteur inconnu signalable.
     */
    private fun pathPrimerKnown(segments: List<String>, contexts: Contexts): Boolean {
        val univers = contexts.univers
        for (k in 1 until segments.size) {
            val prefix = segments.subList(0, k).joinToString(".")
            if (prefix in univers.model.pkgsKnown()) return true
            if (univers.index?.pkgKnown(prefix) == true) return true
            if (univers.model.type(prefix) != null) return true
        }
        return univers.importPrimer(segments.first())
    }

    /**
     * Les SEGMENTS d'une chaîne qualifiée d'IDENTIFIANTS NUS (`exo.paq.X()`)
     * — `null` si la chaîne contient autre chose qu'une référence nue (un
     * appel au MILIEU, un littéral, un `this`) : ce n'est pas un chemin FQN.
     */
    private fun chainIdentifiants(node: NodeTree): List<String>? {
        val segments = mutableListOf<String>()
        var current: NodeTree = node
        while (current.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION) {
            val receiver = current.children.firstOrNull() ?: return null
            val selector = current.children.lastOrNull() ?: return null
            if (receiver === selector) return null
            when (selector.kind) {
                KtNodeTypes.REFERENCE_EXPRESSION -> segments.add(0, selector.textCanonique)
                KtNodeTypes.CALL_EXPRESSION -> {
                    // La feuille APPELÉE : sa callee doit être une référence
                    // nue ; le reste de la chaîne continue à gauche.
                    val callee = selector.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                        ?: return null
                    if (selector.children.count { it.kind == KtNodeTypes.REFERENCE_EXPRESSION } > 1) return null
                    segments.add(0, callee.textCanonique)
                }
                else -> return null
            }
            if (receiver.kind == KtNodeTypes.REFERENCE_EXPRESSION) {
                segments.add(0, receiver.textCanonique)
                return segments
            }
            current = receiver
        }
        return null
    }

    /** Le nœud RÉFÉRENCE racine d'une chaîne qualifiée (le plus à gauche). */
    private fun nodeReferenceRoot(node: NodeTree): NodeTree? {
        var current: NodeTree = node
        while (current.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION) {
            val receiver = current.children.firstOrNull() ?: return null
            if (receiver.kind == KtNodeTypes.REFERENCE_EXPRESSION) return receiver
            if (receiver.kind != KtNodeTypes.DOT_QUALIFIED_EXPRESSION) return null
            current = receiver
        }
        return null
    }

    /**
     * Vérifie un TYPE QUALIFIÉ (vague 2c — fiches 044 E4/E4bis, 028/029) :
     * le CHEMIN COMPLET des segments (`android.os.Bundle`, `Aquarium.Bac`,
     * `Conteneur.Fabrique`) résout (projet, import + `$` classpath, classe
     * de packages) → MUET ; sinon UN SEUL segment faillible : le DERNIER.
     */
    private fun verifyTypeQualifie(
        node: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        stack: StackThis,
        enteteBrisee: Boolean,
    ) {
        if (contexts.directivesBruisees || enteteBrisee) return
        val segments = segmentsTypeQualifie(node)
        if (segments.isEmpty()) return
        if (contexts.univers.pathClass(segments) != null) return
        // V-A — `X.Companion` en position de type (récepteur d'extension
        // `fun Char.Companion.…`) : le préfixe résout comme TYPE et la
        // feuille est le compagnon IMPLICITE — muet (la présence du
        // compagnon relève de la vue imbriquée, jamais une absence
        // prouvable à cet étage).
        if (segments.size == 2 && segments.last() == "Companion" &&
            contexts.univers.resolveTypeEcrit(segments.first()) != null
        ) {
            return
        }
        if (!contexts.univers.namesNusProuvables) return
        // Le DERNIER segment seul est faillible (le nom de classe) : les
        // segments amont sont des PAQUETS potentiels (E4bis).
        val feuille = node.children.lastOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?: return
        val name = feuille.textCanonique
        if (name.isEmpty()) return
        emettreNonResolved(
            reference = feuille,
            name = name,
            forme = FormeReference.NAME_NU,
            issue = IssueSelection.UNKNOWN,
            receiver = null,
            contexts = contexts,
            diagnostics = diagnostics,
        )
    }

    /** Les SEGMENTS d'un USER_TYPE qualifié (gauche → droite). */
    private fun segmentsTypeQualifie(node: NodeTree): List<String> {
        val segments = mutableListOf<String>()
        var current: NodeTree = node
        while (true) {
            val name = current.children
                .lastOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                ?.textCanonique
            if (name.isNullOrEmpty()) return emptyList()
            segments.add(0, name)
            val internal = current.children.firstOrNull { it.kind == KtNodeTypes.USER_TYPE } ?: break
            current = internal
        }
        return segments
    }


    /**
     * La pile du RÉCEPTEUR IMPLICITE d'un `with(récepteur) { … }` (vague
     * 2f — fiche 047) : le PREMIER ARGUMENT typé devient le this implicite
     * de la lambda traînante ; `null` pour tout autre appel.
     */
    private fun stackImpliciteWith(
        call: NodeTree,
        contexts: Contexts,
        link: MarcheTypee.Link,
        stack: StackThis,
    ): StackThis? {
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique
        if (name != "with") return null
        val firstArgument = call.children
            .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
            ?.children?.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT }
            ?.children?.firstOrNull() ?: return null
        val type = TypingBound.typeOfLexpression(firstArgument, contexts.univers, link, stack)
            ?: return null
        return stack.empiler(Couches.ofType(contexts.univers, type))
    }

    /** Vérifie un NOM NU (référence d'expression ou callee d'appel nu). */
    private fun verifyNameNu(
        reference: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        link: MarcheTypee.Link,
        stack: StackThis,
        namesZone: Set<String>,
        enteteBrisee: Boolean,
    ) {
        val name = reference.textCanonique
        if (name.isEmpty()) return
        if (contexts.directivesBruisees || enteteBrisee) return
        // Une couche ENGLOBANTE ouverte ou opaque bloque la preuve des noms
        // nus (vague 2c — la clôture ne se clôt pas : chaîne non fermée,
        // enum, couche illisible — jamais un faux positif).
        if (stack.bloqueNamesNus) return
        // La ZONE DE CONSTRUCTION (paramètres nus du primaire, `field` des
        // accesseurs — fiche 028).
        if (name in namesZone) return
        // V-A — les gardes des mots-clés et de l'implicite (this/super,
        // `it`, compagnon implicite) — PARTAGÉES avec la marche des chemins
        // FQN (le contournement par le chemin `it.name` fabriquait les faux
        // positifs majeurs de la mesure P1).
        if (!nameNuSignalable(reference, contexts, link, stack)) return
        val verdict = contexts.univers.resolveNameNu(name, contexts.namesDeclares, link, stack)
        if (verdict != UniversPreuves.Verdict.SIGNALABLE) return
        emettreNonResolved(
            reference = reference,
            name = name,
            forme = FormeReference.NAME_NU,
            issue = IssueSelection.UNKNOWN,
            receiver = null,
            contexts = contexts,
            diagnostics = diagnostics,
        )
    }

    /**
     * V-A — un nom nu est-il SIGNALABLE ? Les gardes de MOTS-CLÉS et de
     * l'IMPLICITE, partagées par la marche des noms nus et celle des
     * CHEMINS FQN :
     *
     * - `super` et `this` (le parseur les enveloppe de références — fiche
     *   044 E4 pour `super` ; `this` nu en miroir) : jamais des noms nus ;
     * - `Companion` (la référence implicite du compagnon — gabarit de
     *   chaîne `"$Companion"` ou compagnon englobant) : sa présence relève
     *   du compagnon, jamais une absence prouvable en nom nu ;
     * - `it` IMPLICITE (transverse T — fiche 021) : il NAÎT de l'attente de
     *   la lambda englobante — l'attente DÉMONTRÉE à EXACTEMENT un
     *   paramètre le déclare (silence), SANS attente démontrable la preuve
     *   manque (silence D3), une attente démontrée à une AUTRE arité le
     *   condamne (le nom ne peut pas exister, la preuve tient).
     *
     * @param reference la référence nue candidate ;
     * @return `true` si le nom peut être SIGNALABLE (les gardes ne
     * l'éteignent pas).
     */
    private fun nameNuSignalable(
        reference: NodeTree,
        contexts: Contexts,
        link: MarcheTypee.Link,
        stack: StackThis,
    ): Boolean {
        val name = reference.textCanonique
        when (name) {
            "super", "this", "Companion" -> return false
        }
        if (name == "it" && !contexts.univers.possedeNameDeclare("it")) {
            val wait =
                TypingBound.waitLambdaAuPoint(
                    contexts.univers.tree,
                    reference.start,
                    contexts.univers,
                    link,
                    stack,
                )
            if (wait == null || wait.size == 1) return false
        }
        return true
    }

    /** Vérifie un NOM DE TYPE (position `USER_TYPE`). */
    private fun verifyNameType(
        reference: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        stack: StackThis,
        enteteBrisee: Boolean,
    ) {
        val name = reference.textCanonique
        if (name.isEmpty()) return
        if (contexts.directivesBruisees || enteteBrisee) return
        // V-A — les PARAMÈTRES DE TYPE des déclarations ENGLOBANTES (classe
        // ou fonction) : `T` nu en position de type résout par sa
        // déclaration (`Stack<T>`, `fun <T> … : List<T>`) — l'oubli fabriquait
        // les faux positifs de la famille « T » de la mesure P1.
        if (parameterTypeEnglobant(contexts, reference.start, name)) return
        val verdict = contexts.univers.resolveNameType(name, stack)
        if (verdict != UniversPreuves.Verdict.SIGNALABLE) return
        emettreNonResolved(
            reference = reference,
            name = name,
            forme = FormeReference.NAME_NU,
            issue = IssueSelection.UNKNOWN,
            receiver = null,
            contexts = contexts,
            diagnostics = diagnostics,
        )
    }

    /**
     * V-A — la chaîne des ANCÊTRES couvrant la position (racine → feuille,
     * chaque nœud CONTIENT la position — miroir local de l'outil de
     * résolution, pour les paramètres de type).
     */
    private fun ancestorsCouvrants(root: NodeTree, position: Int): List<NodeTree> {
        val chain = mutableListOf<NodeTree>()
        var current: NodeTree? = root
        while (current != null && position >= current.start && position <= current.end) {
            chain.add(current)
            current = current.children.firstOrNull { position >= it.start && position <= it.end }
        }
        return chain
    }

    /**
     * V-A — `nom` est-il un PARAMÈTRE DE TYPE d'une déclaration englobante
     * (la liste `TYPE_PARAMETER_LIST` d'un FUN/CLASS ancêtre) ?
     */
    private fun parameterTypeEnglobant(contexts: Contexts, position: Int, name: String): Boolean {
        for (ancestor in ancestorsCouvrants(contexts.univers.tree.node, position)) {
            val list = ancestor.children.firstOrNull { it.kind == KtNodeTypes.TYPE_PARAMETER_LIST }
                ?: continue
            for (parameter in list.children.filter { it.kind == KtNodeTypes.TYPE_PARAMETER }) {
                if (nameOfDeclaration(parameter) == name) return true
            }
        }
        return false
    }

    /** Vérifie un SÉLECTEUR qualifié (callee ou propriété du récepteur). */
    private fun verifySelector(
        receiver: NodeTree,
        selector: NodeTree,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
        link: MarcheTypee.Link,
        stack: StackThis,
        enteteBrisee: Boolean,
    ) {
        if (contexts.directivesBruisees || enteteBrisee) return
        val nodeName = when (selector.kind) {
            KtNodeTypes.REFERENCE_EXPRESSION -> selector
            KtNodeTypes.CALL_EXPRESSION ->
                selector.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            else -> null
        } ?: return
        val name = nodeName.textCanonique
        if (name.isEmpty()) return

        // Le type du récepteur (ADR 0223 : la sélection par types complets
        // — un récepteur PROJET ou de BIBLIOTHÈQUE lisible dans la vue JVM
        // (vague 2b), sinon le sélecteur reste muet). La vague 2c y passe
        // la PILE DES THIS (`this.layoutInflater`, membres implicites).
        val typeReceiver = TypingBound.typeOfLexpression(receiver, contexts.univers, link, stack)
            ?: return
        val verdict = contexts.univers.verifySelector(typeReceiver, name, stack)
        if (verdict != UniversPreuves.Verdict.SIGNALABLE) return
        emettreNonResolved(
            reference = nodeName,
            name = name,
            forme = FormeReference.SELECTOR_QUALIFIE_ABSENCE_PROUVEE,
            issue = IssueSelection.ABSENCE_PROUVEE,
            receiver = receiverFqcn(typeReceiver),
            contexts = contexts,
            diagnostics = diagnostics,
        )
    }

    /** Le FQCN d'affichage d'un type de récepteur (journal explain). */
    private fun receiverFqcn(type: TypeValue): String = when (type) {
        is TypeValue.Project -> type.type.fqcn
        is TypeValue.Jvm -> type.fqcn
    }

    /** Émet un `kt.unresolved` et consigne le journal explain (fiche 006). */
    private fun emettreNonResolved(
        reference: NodeTree,
        name: String,
        forme: FormeReference,
        issue: IssueSelection,
        receiver: String?,
        contexts: Contexts,
        diagnostics: MutableList<DiagnosticKotlin>,
    ) {
        val (line, column) = contexts.position(reference.start)
        ExplicationsNonResolus.consigner(
            reference = name,
            forme = forme,
            issue = issue,
            receiverTypé = receiver,
            stateScan = contexts.univers.stateScan,
            indexPortant = contexts.univers.index != null,
            script = contexts.univers.script,
            line = line,
            column = column,
        )
        diagnostics.add(
            DiagnosticKotlin(
                code = CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED,
                severity = SeverityKotlin.ERROR,
                range = RangeText(reference.start, reference.end),
                message = "Référence non résolue : « $name »",
                tags = emptyList(),
                informationsLiees = emptyList(),
            ),
        )
    }

    /**
     * Les contextes partagés de la passe : l'univers des preuves, la garde
     * documentaire (noms déclarés) et la garde des directives brisées.
     */
    private class Contexts(
        private val document: DocumentOpened,
        internal val univers: UniversPreuves,
        internal val namesDeclares: Set<String>,
        internal val directivesBruisees: Boolean,
    ) {

        /** La ligne et colonne (1-based) d'un offset du document. */
        fun position(offset: Int): Pair<Int, Int> {
            var line = 1
            var startLine = 0
            val bound = offset.coerceAtMost(document.text.length)
            for (i in 0 until bound) {
                if (document.text[i] == '\n') {
                    line++
                    startLine = i + 1
                }
            }
            return Pair(line, offset - startLine + 1)
        }

        /** La liaison DU DOCUMENT (en-têtes de classes, zones hors fonction). */
        fun linkOfDocument(): MarcheTypee.Link =
            MarcheTypee.Link(tree = univers.tree, univers = univers, region = null)

        /**
         * La liaison LOCALE d'une région : les paramètres et locales de la
         * région d'abord (typés par leur type ÉCRIT ou leur initialiseur —
         * fiche 022 : `val q = p.copy(x = 1)`), puis la liaison du document
         * hors de la région.
         */
        fun linkLocale(region: NodeTree): MarcheTypee.Link =
            MarcheTypee.Link(tree = univers.tree, univers = univers, region = region)

    }
}
