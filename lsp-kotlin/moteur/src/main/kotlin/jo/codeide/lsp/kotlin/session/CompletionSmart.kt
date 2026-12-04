// CodeIDE — complétion SMART (module :kotlin, vague V-D — KC-01/KC-02/
// KC-04/KC-05, ADR 0126) : le TYPE ATTENDU démontable au caret ordonne le
// régime de NOM (le tri ne cache jamais — KC-01 T6), les membres OUVRABLES
// des supertypes s'offrent après `override fun|val|var ` (KC-05), les
// EXTENSIONS APPLICABLES du récepteur typé atteignant le type attendu se
// proposent en chaînes de profondeur ≤ 2 (KC-02), et les constantes DÉJÀ
// CITÉES d'un `when` se déclassent (KC-04 W1). Code NEUF jjoblab
// (clean-room — conservateur par construction : chaque preuve se décide
// sur l'arbre + la résolution, une position sans preuve ne réordonne RIEN).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.resolve.KindMemberInherited
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.StackThis
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le résultat du contexte OVERRIDE (KC-05) : les propositions et les
 * libellés DÉCLASSÉS (les membres OUVERTS derrière les ABSTRAITS, O1).
 *
 * @property genre le genre du contexte (OVERRIDE) ;
 * @property propositions les membres ouvrables (abstraits + ouverts) ;
 * @property ouverts les libellés des membres OUVERTS (déclassés en fin
 * de liste par le contexte de classement — jamais cachés).
 */
internal class ResultOverride internal constructor(
    internal val kind: KindContextKotlin,
    internal val proposals: List<ProposalKotlin>,
    internal val opened: Set<String>,
)

/**
 * La complétion smart V-D (ADR 0126) — trois preuves indépendantes, chacune
 * CONSERVATRICE (D3 : ce qui ne se décide pas rend `null`/vide, jamais une
 * invention) :
 *
 * - **le TYPE ATTENDU au caret** (KC-01) : argument d'appel typé, `return`
 *   de fonction typée, initialisateur de propriété typée, branche
 *   d'`if`/`when` expression typée par ses branches complètes — rendu au
 *   pipeline pour le contexte de CLASSEMENT (le peseur `typeAttendu`
 *   ordonne, T6 : sans preuve, la liste reste dans l'ordre standard) ;
 * - **les membres OUVRABLES** (KC-05) : après `override fun|val|var ` dans
 *   le corps d'une classe qui DÉCLARE des supertypes — les membres
 *   ABSTRAITS ou `open` des supertypes PROJET et CLASSPATH non déjà
 *   surchargés, à insertion de la SIGNATURE COMPLÈTE (corps `= TODO(nom)`,
 *   miroir de [MembresManquants]) ;
 * - **les CHAÎNES D'EXTENSIONS** (KC-02) : les extensions applicables du
 *   récepteur TYPÉ d'un sélecteur, retournant le TYPE ATTENDU, chaînes de
 *   profondeur ≤ 2 (chaque maillon démontrable — un maillon manquant
 *   n'offre AUCUNE chaîne) ;
 * - **le DÉCLASSEMENT des constantes citées** (KC-04 W1) : les entrées
 *   d'un `when` déjà couvertes descendent en fin de liste — elles
 *   restent proposées.
 */
internal object CompletionSmart {

    /**
     * Les types ATTENDUS démontables au caret (KC-01 T1–T4) : les noms
     * ÉCRITS (simples ou FQCN) du type que la position exige.
     *
     * Les preuves, dans l'ordre de la fiche :
     *  - **T1** argument d'appel : le type du paramètre à la place de
     *    l'argument couvrant le caret (appelable du PROJET lu du modèle —
     *    surcharges comprises) ;
     *  - **T2** `return` : le type de retour ÉCRIT de la fonction
     *    englobante ;
     *  - **T3** initialisateur : le type ÉCRIT de la propriété dont le
     *    jeton `=` s'achève juste avant le caret (l'initialisateur vide —
     *    le nœud PROPERTY s'arrête après le `=` ; le caret suit le `=`) ;
     *  - **T4** branche d'`if`/`when` expression : le type de la PREMIÈRE
     *    branche complète (les branches complètes lisibles typent
     *    l'attente — l'inférence complète relève du compilateur, la
     *    première lisible est la preuve honnête du palier).
     *
     * La preuve T5 (argument de lambda typé) vit déjà dans l'attente des
     * lambdas (fiche 046) : le paramètre `it`/explicite y est TYPÉ, ses
     * propositions portent le type en détail — le peseur y lit l'attente
     * par le même champ.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région porteuse ;
     * @param deplacement l'offset du caret ;
     * @return les noms écrits des types attendus ; VIDE sans preuve
     * (le tri ne s'applique alors jamais, T6).
     */
    internal fun typesAttendus(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        move: Int,
    ): Set<String> {
        val rendered = mutableSetOf<String>()

        // T1 — l'argument d'appel typé : la liste d'arguments couvrant le
        // caret, la place de l'argument, le paramètre correspondant des
        // surcharges du projet du même nom.
        waitArgument(tree, univers, link, move)?.let { rendered.addAll(it) }

        // T2 — le `return` de la fonction typée : la fonction englobante
        // la plus profonde porte un type de retour écrit.
        waitResult(tree, move)?.let { rendered.add(it) }

        // T3 — l'initialisateur de propriété typée : la propriété dont le
        // jeton `=` s'achève au caret (l'initialiseur vide suit le `=`).
        waitProperty(tree, move)?.let { rendered.add(it) }

        // T4 — la branche d'`if`/`when` expression : la première branche
        // complète LISIBLE type l'attente.
        waitBranche(tree, univers, link, move)?.let { rendered.add(it) }

        return rendered.filter { it.isNotEmpty() }.toSet()
    }

    /**
     * Les libellés DÉCLASSÉS (KC-04 W1) : les constantes d'enum DÉJÀ
     * CITÉES dans les conditions des branches du `when` couvrant le caret
     * — elles restent proposées (le contexte CONSTANTES_ENUM est exclusif)
     * mais descendent derrière les non citées.
     *
     * @param arbre l'arbre du document ;
     * @param deplacement l'offset du caret (zone de condition du `when`) ;
     * @return les noms cités ; vide hors d'un `when` à sujet enum.
     */
    internal fun citeesOfQuand(tree: KtFile, move: Int): Set<String> {
        val quand = quandCouvrant(tree.node, move) ?: return emptySet()
        val citees = mutableSetOf<String>()
        for (entry in quand.children.filter { it.kind == KtNodeTypes.WHEN_ENTRY }) {
            if (entry.tokensPropres.any { it.kind == KtTokens.ELSE_KEYWORD }) continue
            for (condition in entry.children) {
                if (condition.kind != KtNodeTypes.WHEN_CONDITION_EXPRESSION) continue
                // Le DERNIER segment dénomme l'entrée (miroir V-C).
                citees.add(condition.textCanonique.substringAfterLast('.').trim())
            }
        }
        citees.remove("")
        return citees
    }

    // ------------------------------------------------------------------
    // KC-05 — les membres ouvrables après `override fun|val|var `.
    // ------------------------------------------------------------------

    /**
     * Les membres OUVRABLES des supertypes de la classe porteuse (KC-05
     * O1) : le caret vit juste après `override fun `/`override val `/`
     * `override var ` dans le CORPS d'une classe qui DÉCLARE des
     * supertypes.
     *
     * Les ouvrables : les membres ABSTRAITS d'abord, les membres `open`
     * ensuite — les membres `final` (concrets sans `open`) et les membres
     * DÉJÀ SURCHARGÉS (par nom) n'entrent jamais (O1) ; un membre non
     * LISIBLE du supertype classpath n'entre pas non plus (O5 : preuve ou
     * silence).
     *
     * L'INSERTION (O2/O3) porte la signature COMPLÈTE (`override fun
     * mesurer(): Boolean = TODO("mesurer")` — miroir de
     * [MembresManquants.stubProjet]) : le libellé reste le nom NU (le
     * re-filtrage local par frappe est la frontière RPC), le texte
     * d'insertion porte la signature.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région porteuse ;
     * @param deplacement l'offset du caret ;
     * @return le contexte OVERRIDE (propositions + libellés déclassés des
     * OUVERTS) ; `null` hors d'une position `override` prouvée.
     */
    internal fun overrideAuPoint(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        move: Int,
    ): ResultOverride? {
        // La déclaration `override` EN COURS : le modificateur est écrit
        // dans la fenêtre du caret — soit la DÉCLARATION couvre le caret
        // (le parseur rend `override fun x|` en FUN complet), soit la
        // déclaration S'ARRÊTE juste avant (le nœud de récupération
        // `override fun |` s'arrête après le mot-clé — le caret suit aux
        // blancs près).
        val declaration = declarationOverrideCouvrante(tree.node, move) ?: return null
        val classe = classPorteuse(tree.node, declaration.start) ?: return null
        val clauses = clausesSupertypes(classe)
        if (clauses.isEmpty()) return null

        // Les membres déjà surchargés (par nom) dans le corps de la classe.
        val deja = membersDeclares(classe).toSet()

        val abstraits = mutableListOf<ProposalKotlin>()
        val opened = mutableSetOf<String>()
        val proposalsOuvertes = mutableListOf<ProposalKotlin>()
        for (clause in clauses) {
            val supertype = univers.supertypeResolved(clause) ?: continue
            when (supertype) {
                is TypeValue.Project -> {
                    for (member in supertype.type.members) {
                        if (member.kind == jo.codeide.lsp.kotlin.resolve.KindMemberProject.TYPE_NESTED) continue
                        if (member.name in deja) continue
                        // V-D — l'ABSTRAIT se lit sur l'ARBRE (un `fun` SANS
                        // bloc ; le prédicat modèle `estAbstrait` blanchit
                        // BLOCK par erreur latente — jamais compté ici) ;
                        // un membre CONCRET d'INTERFACE est ouvrable par
                        // nature, un membre de CLASSE ne l'est que si SA
                        // déclaration porte `open` (O1).
                        if (isAbstraitDeclaration(univers, supertype.type, member.name)) {
                            abstraits.add(proposalOverrideProject(member, supertype.type.nameSimple))
                        } else if (isOpened(univers, supertype.type, member.name)) {
                            opened.add(member.name)
                            proposalsOuvertes.add(proposalOverrideProject(member, supertype.type.nameSimple))
                        }
                    }
                }
                is TypeValue.Jvm -> {
                    val view = univers.viewJvm ?: continue
                    val declares = view.membersDeclares(univers.mapeJvm(supertype.fqcn)) ?: continue
                    for (member in declares.members) {
                        if (member.isField) continue
                        if (member.name in deja) continue
                        if (member.isAbstrait) {
                            abstraits.add(proposalOverrideJvm(member, supertype.fqcn.substringAfterLast('.')))
                        } else if (isOpenedJvm(declares.accesClass, member)) {
                            opened.add(member.name)
                            proposalsOuvertes.add(proposalOverrideJvm(member, supertype.fqcn.substringAfterLast('.')))
                        }
                    }
                }
            }
        }
        if (abstraits.isEmpty() && proposalsOuvertes.isEmpty()) return null
        // E5 — les candidats du projet AVANT le classpath, puis ordre
        // alphabétique stable ; le peseur déclasse les OUVERTS derrière
        // les ABSTRAITS (O1 — le pipeline porte `ouverts` au contexte de
        // classement).
        val proposals = (abstraits + proposalsOuvertes).sortedBy { it.label }
        return ResultOverride(KindContextKotlin.OVERRIDE, proposals, opened)
    }

    // ------------------------------------------------------------------
    // KC-02 — les chaînes d'extensions applicables.
    // ------------------------------------------------------------------

    /**
     * Les CHAÎNES D'EXTENSIONS applicables (KC-02 E1/E2) : au point d'un
     * sélecteur `recepteur.|` dont le récepteur est TYPÉ, les extensions
     * (projet + classpath) applicables au récepteur qui atteignent le
     * TYPE ATTENDU de la position — les chaînes directes (profondeur 1)
     * d'abord, puis les chaînes de profondeur 2 (deux maillons
     * démontrables, proposées comme UN SEUL item).
     *
     * La passe se TAIT sans preuve (E4) : récepteur non typable, position
     * sans type attendu, ou aucun maillon — aucune spéculation.
     *
     * @param arbre l'arbre du document ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région porteuse ;
     * @param pile la pile des this au caret ;
     * @param deplacement l'offset du caret (juste après le point) ;
     * @param typesAttendus les types attendus démontables de la position ;
     * @return les propositions de chaînes ; VIDE sans preuve complète.
     */
    internal fun chainsExtensions(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis,
        move: Int,
        typesAttendus: Set<String>,
    ): List<ProposalKotlin> {
        if (typesAttendus.isEmpty()) return emptyList()
        val attendus = typesAttendus.map { it.substringAfterLast('.') }.toSet()

        // Le récepteur du sélecteur couvrant le caret, TYPÉ.
        val qualifiee = receiverQualifie(tree.node, move) ?: return emptyList()
        val receiver = qualifiee.children.firstOrNull() ?: return emptyList()
        val typeReceiver = TypingBound.typeOfLexpression(receiver, univers, link, stack)
            ?: return emptyList()
        val fqcnReceiver = when (typeReceiver) {
            is TypeValue.Project -> typeReceiver.type.fqcn
            is TypeValue.Jvm -> typeReceiver.fqcn
        }

        val proposals = mutableListOf<ProposalKotlin>()
        // E5 — le projet avant le classpath, puis l'ordre alphabétique
        // stable (les sources parcourent projet puis classpath ; le tri
        // final départage).
        val extensions = extensionsApplicables(univers, fqcnReceiver)

        // Profondeur 1 — l'extension retourne le type attendu.
        for (extension in extensions) {
            val result = extension.second ?: continue
            if (result.substringAfterLast('.') in attendus) {
                proposals.add(
                    ProposalKotlin(
                        label = extension.first,
                        nature = NatureProposalKotlin.FUNCTION,
                        detail = result,
                    ),
                )
            }
        }

        // Profondeur 2 — un maillon vers un type intermédiaire, puis un
        // maillon de l'intermédiaire vers l'attendu (chaîne UN SEUL item).
        val dejaDirectes = proposals.map { it.label }.toSet()
        for (first in extensions) {
            val intermediary = first.second ?: continue
            if (intermediary.substringAfterLast('.') in attendus) continue
            val seconds = extensionsApplicables(univers, intermediary)
            for (second in seconds) {
                if (second.first in dejaDirectes && second.second == intermediary) continue
                val result = second.second ?: continue
                if (result.substringAfterLast('.') !in attendus) continue
                proposals.add(
                    ProposalKotlin(
                        label = "${first.first}().${second.first}()",
                        nature = NatureProposalKotlin.FUNCTION,
                        detail = "chaîne : ${first.first}(): $intermediary → ${result.substringAfterLast('.')}",
                    ),
                )
            }
        }

        // E3 — le plafond s'applique au pipeline (le total réel voyage
        // avec la réponse) ; ici la passe se borne elle-même : les
        // chaînes directes dominent, les profondeurs 2 ferment la marche.
        return proposals.sortedBy { it.label }
    }

    // ------------------------------------------------------------------
    // Structures et aides (miroirs des passes voisines).
    // ------------------------------------------------------------------

    /** T1 — l'attente de la place d'argument de l'appel couvrant le caret. */
    private fun waitArgument(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        move: Int,
    ): Set<String>? {
        val (list, call) = listArgumentsCouvrante(tree.node, move) ?: return null
        if (!isPositionDArgument(list, move)) return null
        val nameNu = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (nameNu.isEmpty()) return null

        // La place de l'argument : les arguments AVANT le caret, hors
        // nommés (un argument nommé ne décale pas la place ordinale).
        var place = 0
        for (argument in list.children.filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }) {
            if (argument.end <= move && argument.children.none {
                    it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME
                }
            ) {
                place++
            }
        }

        // Les types des paramètres à la place, sur les surcharges du
        // PROJET du même nom (le document courant et le scan).
        val rendered = mutableSetOf<String>()
        for (callable in univers.model.callables(nameNu, univers.pkg)) {
            val parameter = callable.parameters.getOrNull(place) ?: continue
            parameter.typeEcrit?.let { rendered.add(it) }
        }
        if (rendered.isEmpty()) return null
        return rendered
    }

    /** T2 — le type de retour écrit de la fonction englobante la plus profonde. */
    private fun waitResult(tree: KtFile, move: Int): String? {
        val chain = chainAncestors(tree.node, move)
        val function = chain.lastOrNull { it.kind == KtNodeTypes.FUN } ?: return null
        // Le type de retour : la première référence de type HORS liste de
        // paramètres (une fonction `f(a: Int): Ecran` porte `Ecran`).
        for (child in function.children) {
            if (child.kind != KtNodeTypes.TYPE_REFERENCE) continue
            if (child.end <= (function.children
                    .firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }?.end ?: 0)
            ) {
                continue
            }
            val ecrit = child.textCanonique.trim()
            if (ecrit.isNotEmpty()) return ecrit
        }
        return null
    }

    /**
     * T3 — le type écrit de la propriété dont l'INITIALISATEUR couvre le
     * caret : le jeton `=` de la propriété précède le caret et le caret
     * vit dans la fenêtre de l'initialisateur (jusqu'à la fin du nœud —
     * l'initialisateur vide rend la fin ÉGALE au `=` ; deux blancs de
     * marge couvrent la frappe non commencée).
     */
    private fun waitProperty(tree: KtFile, move: Int): String? {
        var candidate: NodeTree? = null
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.PROPERTY) {
                val egale = node.tokensPropres.firstOrNull { it.kind == KtTokens.EQ }
                if (egale != null) {
                    val bound = maxOf(node.end, egale.end)
                    if (move >= egale.end && move <= bound + 2) candidate = node
                }
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        val property = candidate ?: return null
        return property.children
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.textCanonique?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    /**
     * T4 — la première branche COMPLETE lisible d'un `if`/`when` expression
     * dont une branche INCOMPLÈTE vit dans la ZONE du caret : la branche
     * vide a une plage NULLE — le caret vit entre la fin de la CONDITION
     * (ou du jeton `)` de l'en-tête) et le début de la branche suivante ;
     * l'attente vient des branches SŒURS complètes (THEN vide → l'ELSE
     * type ; ELSE vide → le THEN type ; branches de `when` sœurs
     * complètes).
     */
    private fun waitBranche(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        move: Int,
    ): String? {
        val chain = chainAncestors(tree.node, move)
        for (ancestor in chain.asReversed()) {
            when (ancestor.kind) {
                KtNodeTypes.IF -> {
                    val alors = ancestor.children.firstOrNull { it.kind == KtNodeTypes.THEN }
                    val sinon = ancestor.children.firstOrNull { it.kind == KtNodeTypes.ELSE }
                    val zoneAlors = zoneOfBranche(ancestor, alors, following = sinon)
                    val zoneElse = zoneOfBranche(ancestor, sinon, following = null)
                    val complet = when {
                        zoneAlors != null && move in zoneAlors -> sinon
                        zoneElse != null && move in zoneElse -> alors
                        else -> null
                    } ?: continue
                    val body = complet.children.lastOrNull() ?: continue
                    return typeEcritOf(body, tree, univers, link)
                }
                KtNodeTypes.WHEN -> {
                    val flecheCurrent = ancestor.children
                        .filter { it.kind == KtNodeTypes.WHEN_ENTRY }
                        .firstOrNull { covers(it, move) }
                        ?.tokensPropres?.firstOrNull { it.kind == KtTokens.ARROW }
                    if (flecheCurrent == null || move <= flecheCurrent.end) continue
                    for (entry in ancestor.children.filter { it.kind == KtNodeTypes.WHEN_ENTRY }) {
                        if (covers(entry, move)) continue
                        val fleche = entry.tokensPropres.firstOrNull { it.kind == KtTokens.ARROW }
                            ?: continue
                        val body = entry.children.lastOrNull { it.end > fleche.end } ?: continue
                        return typeEcritOf(body, tree, univers, link)
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    /**
     * La ZONE du caret d'une branche : la plage de la branche ÉTENDUE au
     * segment qui la PRÉCÈDE (depuis la fin de la condition / du jeton
     * précédent de l'`if` — une branche VIDE y absorbe le caret qui suit
     * la condition) jusqu'au début de la branche SŒUR suivante (ou la fin
     * de l'`if`).
     *
     * @param si le nœud IF porteur ;
     * @param branche la branche (THEN ou ELSE) ;
     * @param suivant la branche SŒUR suivante (`null` pour le ELSE) ;
     * @return la plage de la zone ; `null` sans branche.
     */
    private fun zoneOfBranche(si: NodeTree, branche: NodeTree?, following: NodeTree?): IntRange? {
        if (branche == null) return null
        // Le début de la zone : la fin du jeton `)` de l'en-tête de l'`if`
        // (la branche THEN vide absorbe le caret juste après la condition).
        val endEnHead = si.tokensPropres
            .filter { it.start < branche.start }
            .lastOrNull { it.kind == KtTokens.RPAR }
            ?.end ?: branche.start
        val start = minOf(branche.start, endEnHead)
        val end = when {
            following != null && following.start > start -> following.start
            else -> si.end
        }
        return start..end
    }

    /**
     * Le type ÉCRIT d'une expression complète : le type borné de
     * l'expression, rendu en nom SIMPLE pour le classement (le peseur
     * compare les derniers segments). La liaison se refonde sur la
     * FONCTION porteuse de l'expression (la région du caret peut être la
     * PROPRIÉTÉ locale dont l'initialiseur porte l'`if` — les paramètres
     * de la fonction restent visibles, KC-01 T3/T4).
     */
    private fun typeEcritOf(
        body: NodeTree,
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
    ): String? {
        // La plus profonde FUN couvrant l'expression (sa fonction porteuse).
        var porteuse: NodeTree? = null
        fun walk(node: NodeTree) {
            if (body.start >= node.start && body.start <= node.end && node.kind == KtNodeTypes.FUN) {
                porteuse = node
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        val linkEffective = if (porteuse != null) {
            MarcheTypee.Link(tree = tree, univers = univers, region = porteuse)
        } else {
            link
        }
        val type = TypingBound.typeOfLexpression(body, univers, linkEffective) ?: return null
        return when (type) {
            is TypeValue.Project -> type.type.nameSimple
            is TypeValue.Jvm -> type.fqcn
        }
    }

    /** La plus profonde liste d'arguments d'APPEL couvrant le caret (et son appel). */
    private fun listArgumentsCouvrante(
        root: NodeTree,
        move: Int,
    ): Pair<NodeTree, NodeTree>? {
        var found: Pair<NodeTree, NodeTree>? = null
        fun walk(node: NodeTree, parent: NodeTree?) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.VALUE_ARGUMENT_LIST && parent?.kind == KtNodeTypes.CALL_EXPRESSION) {
                found = node to parent
            }
            node.children.forEach { walk(it, node) }
        }
        walk(root, null)
        return found
    }

    /**
     * Le caret est-il à une PLACE D'ARGUMENT (pas dans le slot de valeur
     * d'un argument nommé — miroir de `estPositionDeNom` inversé pour
     * l'attente ordinale).
     */
    private fun isPositionDArgument(list: NodeTree, move: Int): Boolean {
        for (argument in list.children) {
            if (argument.kind != KtNodeTypes.VALUE_ARGUMENT) continue
            if (move < argument.start || move > argument.end) continue
            val nameEcrit = argument.children.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_NAME }
            if (nameEcrit != null && move > nameEcrit.end) return false
            if (nameEcrit != null) return false
        }
        return true
    }

    /**
     * La déclaration FUN/PROPERTY `override` EN COURS d'écriture : le
     * modificateur est écrit, la déclaration n'a pas de corps BLOCK, et
     * le caret vit DANS la déclaration ou la SUIT immédiatement (aux
     * blancs près — le nœud de récupération `override fun |` s'arrête
     * après le mot-clé `fun`, le caret vit juste après sa fin).
     */
    private fun declarationOverrideCouvrante(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if ((node.kind == KtNodeTypes.FUN || node.kind == KtNodeTypes.PROPERTY) &&
                gateOverride(node) &&
                node.children.none { it.kind == KtNodeTypes.BLOCK } &&
                move >= node.start && move <= node.end + 2
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** La déclaration porte-t-elle le modificateur `override` ? */
    private fun gateOverride(declaration: NodeTree): Boolean =
        declaration.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == KtTokens.OVERRIDE_MODIFIER } }

    /** La CLASSE (ou objet) dont le corps porte la déclaration. */
    private fun classPorteuse(root: NodeTree, position: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (position < node.start || position > node.end) return
            if (node.kind == KtNodeTypes.CLASS || node.kind == KtNodeTypes.OBJECT_DECLARATION) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** Les noms de supertypes ÉCRITS de la classe (noms simples, arguments exclus). */
    private fun clausesSupertypes(classe: NodeTree): List<String> {
        val clause = classe.children.firstOrNull { it.kind == KtNodeTypes.SUPER_TYPE_LIST } ?: return emptyList()
        val names = mutableListOf<String>()
        for (entry in clause.children) {
            if (entry.kind != KtNodeTypes.SUPER_TYPE_ENTRY &&
                entry.kind != KtNodeTypes.SUPER_TYPE_CALL_ENTRY
            ) {
                continue
            }
            val user = entry.children
                .firstOrNull { it.kind == KtNodeTypes.CONSTRUCTOR_CALLEE }
                ?.children?.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                ?: entry.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
                ?: continue
            val name = user.textCanonique.substringBefore('<').trim()
            if (name.isNotEmpty()) names.add(name)
        }
        return names
    }

    /** Les noms des membres FUN/PROPERTY déclarés dans le corps de la classe. */
    private fun membersDeclares(classe: NodeTree): List<String> {
        val body = classe.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY } ?: return emptyList()
        return body.children.mapNotNull { member ->
            when (member.kind) {
                KtNodeTypes.FUN, KtNodeTypes.PROPERTY ->
                    member.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                else -> null
            }
        }
    }

    /**
     * Un membre du type projet est-il ABSTRAIT : sa déclaration SOURCE
     * (relue dans l'arbre du document) est un `fun` SANS bloc ou une
     * propriété SANS initialiseur — le prédicat du modèle
     * (`estAbstrait` à liste blanche) est FAUVE pour les fonctions à
     * corps de bloc (bug latent V-D : `fermer() { }` y était abstraite).
     */
    private fun isAbstraitDeclaration(univers: UniversPreuves, type: jo.codeide.lsp.kotlin.resolve.TypeProject, nameMember: String): Boolean {
        val node = nodeDeclarationOfMember(univers, type.nameSimple, nameMember) ?: return false
        return when (node.kind) {
            KtNodeTypes.FUN -> node.children.none { it.kind == KtNodeTypes.BLOCK }
            KtNodeTypes.PROPERTY -> node.tokensPropres.none { it.kind == KtTokens.EQ }
            else -> false
        }
    }

    /**
     * Un membre CONCRET du type projet est-il OUVERT : le modificateur
     * `open` se lit sur SA déclaration — la déclaration SOURCE se relit
     * dans l'arbre du DOCUMENT (une déclaration hors du document n'est
     * PAS prouvée ouverte, O5 : preuve ou silence) ; une interface est
     * OUVERTE par nature (tout membre concret d'une interface est
     * ouvrable).
     */
    private fun isOpened(univers: UniversPreuves, type: jo.codeide.lsp.kotlin.resolve.TypeProject, nameMember: String): Boolean {
        if (type.kind == jo.codeide.lsp.kotlin.resolve.KindTypeProject.INTERFACE) return true
        val node = nodeDeclarationOfMember(univers, type.nameSimple, nameMember) ?: return false
        return node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == KtTokens.OPEN_MODIFIER } }
    }

    /** Le nœud de déclaration du membre du type projet dans l'arbre du document. */
    private fun nodeDeclarationOfMember(univers: UniversPreuves, nameSimple: String, nameMember: String): NodeTree? {
        var found: NodeTree? = null
        fun walkClass(node: NodeTree, inTarget: Boolean) {
            if (node.kind == KtNodeTypes.CLASS || node.kind == KtNodeTypes.OBJECT_DECLARATION) {
                val name = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                val target = inTarget || name == nameSimple
                val body = node.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY }
                if (target && body != null) {
                    for (member in body.children) {
                        if (member.kind == KtNodeTypes.FUN || member.kind == KtNodeTypes.PROPERTY) {
                            if (member.tokensPropres.any {
                                    it.kind == KtTokens.IDENTIFIER && it.text == nameMember
                                }
                            ) {
                                found = member
                            }
                        }
                    }
                }
                node.children.forEach { walkClass(it, target) }
                return
            }
            node.children.forEach { walkClass(it, inTarget) }
        }
        walkClass(univers.tree.node, false)
        return found
    }

    /** Un membre JVM CONCRET est-il ouvrable : classe non finale, méthode non finale. */
    private fun isOpenedJvm(accesClass: Int, member: jo.codeide.lsp.kotlin.resolve.MemberJvm): Boolean {
        val ACC_FINAL = 0x0010
        if (accesClass and ACC_FINAL != 0) return false
        return member.acces and ACC_FINAL == 0
    }

    /** La proposition OVERRIDE d'un membre du projet (signature complète, miroir MembresManquants). */
    private fun proposalOverrideProject(
        member: jo.codeide.lsp.kotlin.resolve.MemberProject,
        nameSupertype: String,
    ): ProposalKotlin {
        val substitution = { name: String? -> name }
        return if (member.kind == jo.codeide.lsp.kotlin.resolve.KindMemberProject.FUNCTION) {
            val parameters = member.parameters.joinToString(", ") { parameter ->
                val type = substitution(parameter.typeEcrit) ?: "?"
                if (parameter.name == null) type else "${parameter.name}: $type"
            }
            val result = substitution(member.typeResultNomme)
            val signature = if (result == null || result == "Unit") {
                "override fun ${member.name}($parameters) = TODO(\"${member.name}\")"
            } else {
                "override fun ${member.name}($parameters): $result = TODO(\"${member.name}\")"
            }
            ProposalKotlin(
                label = member.name,
                nature = NatureProposalKotlin.FUNCTION,
                detail = "$nameSupertype.${member.name}",
                textInsertion = signature,
            )
        } else {
            ProposalKotlin(
                label = member.name,
                nature = NatureProposalKotlin.PROPERTY,
                detail = "$nameSupertype.${member.name}",
                textInsertion = "override val ${member.name}: ${member.typeResultNomme ?: "?"} " +
                    "get() = TODO(\"${member.name}\")",
            )
        }
    }

    /** La proposition OVERRIDE d'un membre JVM du classpath. */
    private fun proposalOverrideJvm(
        member: jo.codeide.lsp.kotlin.resolve.MemberJvm,
        nameSupertype: String,
    ): ProposalKotlin {
        val parameters = member.parameters()?.joinToString(", ") { it.substringAfterLast('.') }.orEmpty()
        val result = member.result()
        val typeResult = result?.let { ": " + it.substringAfterLast('.') }.orEmpty()
        val body = if (result == null || result == "kotlin.Unit") "" else typeResult
        return ProposalKotlin(
            label = member.name,
            nature = NatureProposalKotlin.FUNCTION,
            detail = "$nameSupertype.${member.name}",
            textInsertion = "override fun ${member.name}($parameters)$body = TODO(\"${member.name}\")",
        )
    }

    /**
     * Les extensions APPLICABLES à un récepteur FQCN : le PROJET d'abord
     * ([ModeleProjet.extensionsSur] sur le FQCN et sa chaîne de
     * supertypes LISIBLE), puis le CLASSPATH ([VueAppelables] par les
     * récepteurs de la chaîne — miroir de `recepteursExtension`).
     *
     * @return les paires (nom, type de retour écrit) — le type de retour
     * `null` (illisible) n'entre PAS (un maillon non démontrable
     * n'offre aucune chaîne, E2).
     */
    private fun extensionsApplicables(univers: UniversPreuves, fqcnReceiver: String): List<Pair<String, String>> {
        val rendered = LinkedHashMap<String, String>()

        // Le projet : les extensions déclarées sur le récepteur exact.
        for (extension in univers.model.extensionsOn(fqcnReceiver)) {
            extension.typeResultNomme?.let { rendered[extension.name] = it }
        }

        // Le classpath : les extensions de l'index sur le récepteur et sa
        // chaîne de supertypes (le miroir Kotlin des types mappés inclus).
        if (univers.index != null) {
            for (receiver in receiversExtension(univers, fqcnReceiver)) {
                for (extension in univers.index.extensionsOn(receiver)) {
                    if (extension.kind != jo.codeide.lsp.kotlin.index.KindCallable.FUNCTION) continue
                    extension.typeResult?.let { rendered.putIfAbsent(extension.name, it) }
                }
            }
        }
        return rendered.map { it.key to it.value }
    }

    /**
     * Les récepteurs d'extension à consulter pour un FQCN (miroir de
     * `UniversPreuves.recepteursExtension` — récepteur exact, chaîne de
     * supertypes JVM, miroir Kotlin des types mappés, hiérarchie des
     * intégrées).
     */
    private fun receiversExtension(univers: UniversPreuves, fqcn: String): List<String> {
        val receivers = LinkedHashSet<String>()
        receivers.add(fqcn)
        val mappes = jo.codeide.lsp.kotlin.resolve.UniversPreuves.MAPPES_JVM[fqcn] ?: fqcn
        val maillons = univers.viewJvm?.chainsOf(mappes).orEmpty() +
            univers.viewJvm?.chainsOf(fqcn).orEmpty() +
            jo.codeide.lsp.kotlin.resolve.UniversPreuves.HIERARCHY_BUILTINS[fqcn].orEmpty()
        for (maillon in maillons) {
            receivers.add(maillon)
            jo.codeide.lsp.kotlin.resolve.UniversPreuves.MAPPES_JVM_INVERSE[maillon]?.let { receivers.add(it) }
        }
        return receivers.toList()
    }

    /** Le `when` couvrant le caret en zone de condition (miroir V-C). */
    private fun quandCouvrant(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.WHEN) {
                val sujet = node.children.firstOrNull { it.kind != KtNodeTypes.WHEN_ENTRY }
                if (sujet == null || move > sujet.end) found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        val quand = found ?: return null
        for (entry in quand.children) {
            if (entry.kind != KtNodeTypes.WHEN_ENTRY) continue
            if (move < entry.start || move > entry.end) continue
            val fleche = entry.tokensPropres.firstOrNull { it.kind == KtTokens.ARROW }
            if (fleche != null && move > fleche.start) return null
        }
        return quand
    }

    /** La plus profonde expression qualifiée couvrant le point AVANT le caret (miroir CompletionMembres). */
    private fun receiverQualifie(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move - 1 < node.start || move - 1 >= node.end) return
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION ||
                node.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** La chaîne des ancêtres couvrant la position (de la racine au plus profond). */
    private fun chainAncestors(root: NodeTree, position: Int): List<NodeTree> {
        val chain = mutableListOf<NodeTree>()
        var current: NodeTree? = root
        while (current != null && position >= current.start && position <= current.end) {
            chain.add(current)
            current = current.children.firstOrNull { position >= it.start && position <= it.end }
        }
        return chain
    }

    /** La plage du nœud couvre-t-elle la position ? */
    private fun covers(node: NodeTree, position: Int): Boolean =
        position >= node.start && position <= node.end
}
