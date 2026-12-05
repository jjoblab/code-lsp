package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Argument
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration
import org.eclipse.jdt.internal.compiler.ast.ExplicitConstructorCall
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants
import org.eclipse.jdt.internal.compiler.lookup.Binding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding

/**
 * CHANGE SIGNATURE — suppression de paramètre (vague V-D TRANCHE 3, ADR 0027
 * (e) : « change signature (graphe d'appelants CIDX, dernier) ») : le refus
 * honnête de la tranche 2 (« supprimer un paramètre réécrit les APPELANTS —
 * périmètre change-signature, tranche 3 ») se débloque ici.
 *
 * Le contrat miroir de la référence (§A5) : la signature change ET chaque
 * site d'appel perd son argument au RANG du paramètre — le graphe des
 * appelants est servi par le socle d'usages différenciés (ADR 0028) : la
 * liste des candidats vient de l'index de mots, la correspondance est par
 * CLÉ DE BINDING (propriétaire top-niveau + sélecteur + arité), les envois
 * `m(…)`, les sites `new X(…)` (le binding d'une allocation EST le
 * constructeur) et les appels explicites `this(…)`/`super(…)` comptent.
 *
 * **Refus honnêtes (R1 — jamais de transformation fausse)** :
 *  - le paramètre est LU dans le corps de sa méthode (« utilise ») ;
 *  - le paramètre est VARARGS (les appelants légitimes passent un tableau
 *    ou une liste variable — le rang d'un argument ne se sait pas) ;
 *  - la méthode OUTREPASSE ou EST OUTREPASSÉE (la hiérarchie exigerait le
 *    même changement dans chaque sous-type — famille suppression
 *    hiérarchique, tranche 3 aussi) ;
 *  - une RÉFÉRENCE DE MÉTHODE `X::m` vise la méthode (sa forme doit
 *    correspondre à l'interface fonctionnelle — la changer la casserait).
 *
 * Les éditions voyagent DIFFÉRÉES ([ModCommande.Differee] : clé + position
 * du caret, ADR 0027 (f)) : la garde (usages du paramètre, hiérarchie,
 * références de méthode, collecte des appelants) se paie au RESOLVE — la
 * liste n'a jamais rien d'eager.
 *
 * Le kind `refactor.rewrite.signature` est une forme hiérarchique LSP 3.17
 * (prolongement de `refactor.rewrite`, consommable par préfixe K2).
 *
 * @param arbre l'arbre RÉSOLU de l'unité courante.
 * @param source la source Java complète de l'unité courante.
 * @param cheminCourant le chemin DISQUE de l'unité courante (clé de la
 *   map d'éditions — la déclaration vit toujours dedans).
 */
internal class ServiceChangeSignature(
    private val tree: CompilationUnitDeclaration?,
    private val source: String,
    private val pathCurrent: String,
) {

    /** Le paramètre au caret : la déclaration visée, son RANG et sa méthode. */
    internal data class ParameterTarget(
        /** Le nom lisible du paramètre. */
        val name: String,
        /** Le RANG (base 0) du paramètre dans la signature. */
        val rank: Int,
        /** La déclaration de la méthode porteuse. */
        val method: AbstractMethodDeclaration,
        /** La clé d'usages de la méthode (appelants multi-fichiers). */
        val key: jo.codeide.lsp.java.navigation.KeyUsages.Method,
    )

    /** Le verdict du resolve : refus motivé OU éditions par fichier. */
    internal class ChangeSignature(
        /** Le nom du paramètre visé. */
        val name: String,
        /** Le motif de refus honnête (null = éditions servies). */
        val refusal: String?,
        /** Les appelants multi-fichiers retouchés (chemin → éditions). */
        val edits: Map<String, List<EditText>>,
    )

    /**
     * La SERVABILITÉ LISTE (gardes LOCALES peu coûteuses, arbre courant
     * seul) : le caret porte un paramètre NON utilisé, NON varargs, d'une
     * méthode HORS hiérarchie d'overrides. Les gardes multi-fichiers
     * (référence de méthode `X::m`, appelants exotiques) restent au
     * resolve.
     *
     * @param offset le caret.
     * @return la cible servable, ou null (rien à servir — refus honnête).
     */
    internal fun servable(offset: Int): ParameterTarget? {
        val target = parameterAuCaret(offset) ?: return null
        if (parameterUsed(target)) return null
        // VARARGS (mesuré : le drapeau vit sur le BINDING, pas sur
        // Argument.modifiers — le paramètre varargs est toujours le dernier).
        val arguments = runCatching { target.method.arguments ?: emptyArray() }.getOrDefault(emptyArray())
        if (runCatching { target.method.binding?.isVarargs() == true }.getOrDefault(false) &&
            target.rank == arguments.size - 1
        ) {
            return null
        }
        if (outrepasseOrIsOutrepassee(target.method)) return null
        return target
    }

    /**
     * Le paramètre au caret (le caret porte le JETON du nom — mesuré :
     * sourceStart d'un Argument EST le début du nom, comme LocalDeclaration).
     *
     * @param offset le caret.
     * @return la cible, ou null (caret hors nom de paramètre).
     */
    internal fun parameterAuCaret(offset: Int): ParameterTarget? {
        val collector = CollectorParams(offset)
        ReadAst.traverseResilient(tree ?: return null, collector)
        return collector.target
    }

    /**
     * Les éditions de la SUPPRESSION du paramètre au caret : la signature
     * réécrite + chaque APPELANT multi-fichiers privé de son argument au
     * rang. Le calcul est payé ici (resolve) — la garde d'abord, les
     * éditions ensuite.
     *
     * @param offset le caret (sur le nom du paramètre).
     * @param appelants la collecte multi-fichiers des sites d'appel (clé de
     *   méthode → (chemin, texte, arguments)) — fournie par le moteur.
     * @return le verdict (refus motivé ou éditions par fichier).
     */
    internal fun removeParameter(
        offset: Int,
        callers: List<SiteCall>,
    ): ChangeSignature {
        val target = parameterAuCaret(offset)
            ?: return ChangeSignature("", "parametre", emptyMap())
        // Garde 1 — le paramètre est LU dans le corps : sa suppression
        // casserait la compilation (la référence miroir refuse aussi).
        if (parameterUsed(target)) {
            return ChangeSignature(target.name, "utilise", emptyMap())
        }
        // Garde 2 — VARARGS : le rang d'un argument ne se sait pas à l'appel
        // (un tableau passé nu occupe le dernier rang, une liste variable
        // s'étale) — refus honnête. MESURÉ : le drapeau AccVarargs n'est
        // PAS dans Argument.modifiers — il vit sur le BINDING de la
        // méthode (isVarargs), le paramètre varargs est TOUJOURS le dernier.
        val arguments = runCatching { target.method.arguments ?: emptyArray() }.getOrDefault(emptyArray())
        if (runCatching { target.method.binding?.isVarargs() == true }.getOrDefault(false) &&
            target.rank == arguments.size - 1
        ) {
            return ChangeSignature(target.name, "varargs", emptyMap())
        }
        // Garde 3 — HÉRARCHIE : la méthode outrepasse ou est outrépassée —
        // chaque surcharge devrait suivre (famille hiérarchique séparée).
        if (outrepasseOrIsOutrepassee(target.method)) {
            return ChangeSignature(target.name, "hierarchie", emptyMap())
        }
        // Garde 4 — RÉFÉRENCE DE MÉTHODE : `X::m` fixe la forme.
        if (callers.any { it.isReferenceMethod }) {
            return ChangeSignature(target.name, "referenceMethode", emptyMap())
        }
        // Garde 5 — un appelant sans liste d'arguments lisible (syntaxe
        // exotique, arbre incomplet) : refus plutôt qu'une édition fausse.
        if (callers.any { !it.isReferenceMethod && it.arguments.size <= target.rank }) {
            return ChangeSignature(target.name, "appelIncomplet", emptyMap())
        }

        val edits = LinkedHashMap<String, MutableList<EditText>>()
        // La DÉCLARATION : le paramètre et sa virgule quittent la signature.
        editDeclaration(target)?.let { edits.getOrPut(pathCurrent) { mutableListOf() }.add(it) }
        // Les APPELANTS : l'argument au rang et sa virgule quittent l'envoi.
        for (site in callers) {
            if (site.isReferenceMethod) continue
            editCaller(site, target.rank)?.let {
                edits.getOrPut(site.path) { mutableListOf() }.add(it)
            }
        }
        for (list in edits.values) {
            list.sortBy { it.offset }
        }
        return ChangeSignature(target.name, null, edits)
    }

    // ------------------------------------------------------------------ //
    // Réordonnancement (complément de catalogue — ADR 0032)
    // ------------------------------------------------------------------ //

    /**
     * La servabilité du DÉPLACEMENT d'un paramètre (gardes LOCALES — le
     * caret porte un paramètre dont le VOISIN de la direction existe ;
     * le paramètre PEUT être utilisé : il se déplace AVEC ses lectures,
     * contrairement à la suppression).
     *
     * @param offset le caret.
     * @return la cible et les directions possibles, ou null.
     */
    internal fun moveServable(offset: Int): MovePossible? {
        val target = parameterAuCaret(offset) ?: return null
        if (outrepasseOrIsOutrepassee(target.method)) return null
        val arguments = runCatching { target.method.arguments ?: emptyArray() }.getOrDefault(emptyArray())
        val varargs = runCatching { target.method.binding?.isVarargs() == true }.getOrDefault(false)
        val last = arguments.size - 1
        fun to(pas: Int): Boolean {
            val neighbor = target.rank + pas
            if (neighbor < 0 || neighbor > last) return false
            // VARARGS : le paramètre varargs est TOUJOURS le dernier — un
            // échange qui le TOUCHE change la sémantique des appels étalés.
            if (varargs && (target.rank == last || neighbor == last)) return false
            return true
        }
        return MovePossible(target, to(-1), to(+1))
    }

    /** La cible d'un déplacement et ses directions ouvertes. */
    internal class MovePossible(
        val target: ParameterTarget,
        val left: Boolean,
        val right: Boolean,
    )

    /**
     * Les éditions du DÉPLACEMENT d'un paramètre (±1 rang) : les DEUX
     * fragments de la signature s'ÉCHANGENT, et chaque APPELANT échange
     * ses arguments aux MÊMES rangs — la liaison expression↔paramètre est
     * PRÉSERVÉE (l'argument qui allait au paramètre déplacé le suit :
     * `m(a, b)` devient `m(b, a)` quand `(int a, String b)` devient
     * `(String b, int a)` — miroir du Change Signature de la référence).
     *
     * Gardes du resolve (R1) : hiérarchie, varargs frontal, référence de
     * méthode `X::m`, appelant à la liste d'arguments incomplète, et
     * SURCHARGE — une autre méthode du même sélecteur dans le type
     * déclarant (l'échange d'arguments aux sites d'appel pourrait
     * déplacer la résolution vers l'autre surcharge : refus honnête).
     *
     * @param offset le caret (sur le nom du paramètre).
     * @param pas le sens du déplacement (-1 = gauche, +1 = droite).
     * @param appelants la collecte multi-fichiers des sites d'appel.
     * @return le verdict (refus motivé ou éditions par fichier).
     */
    internal fun moveParameter(
        offset: Int,
        pas: Int,
        callers: List<SiteCall>,
    ): ChangeSignature {
        val target = parameterAuCaret(offset)
            ?: return ChangeSignature("", "parametre", emptyMap())
        val neighbor = target.rank + pas
        val arguments = runCatching { target.method.arguments ?: emptyArray() }.getOrDefault(emptyArray())
        if (neighbor < 0 || neighbor >= arguments.size) {
            return ChangeSignature(target.name, "borne", emptyMap())
        }
        if (outrepasseOrIsOutrepassee(target.method)) {
            return ChangeSignature(target.name, "hierarchie", emptyMap())
        }
        val varargs = runCatching { target.method.binding?.isVarargs() == true }.getOrDefault(false)
        val last = arguments.size - 1
        if (varargs && (target.rank == last || neighbor == last)) {
            return ChangeSignature(target.name, "varargs", emptyMap())
        }
        // SURCHARGE : un autre sélecteur homonyme dans le type déclarant —
        // l'échange d'arguments aux sites d'appel pourrait déplacer la
        // résolution (sémantique silencieuse) : refus honnête.
        runCatching {
            val b = target.method.binding ?: return ChangeSignature(target.name, "hierarchie", emptyMap())
            val homonymes = b.declaringClass.methods().count { String(it.selector) == String(b.selector) }
            if (homonymes > 1) return ChangeSignature(target.name, "surcharge", emptyMap())
        }
        if (callers.any { it.isReferenceMethod }) {
            return ChangeSignature(target.name, "referenceMethode", emptyMap())
        }
        val maximal = maxOf(target.rank, neighbor)
        if (callers.any { !it.isReferenceMethod && it.arguments.size <= maximal }) {
            return ChangeSignature(target.name, "appelIncomplet", emptyMap())
        }
        if (callers.any { !it.isReferenceMethod && it.arguments.size > arguments.size }) {
            return ChangeSignature(target.name, "appelIncomplet", emptyMap())
        }

        val edits = LinkedHashMap<String, MutableList<EditText>>()

        // La DÉCLARATION : les deux fragments s'échangent (les blancs et
        // la virgule INTERMÉDIAIRES restent — `(int a, String b)` devient
        // `(String b, int a)`).
        val fragmentRank = arguments[target.rank].declarationSourceStart..arguments[target.rank].declarationSourceEnd
        val fragmentNeighbor = arguments[neighbor].declarationSourceStart..arguments[neighbor].declarationSourceEnd
        editExchange(pathCurrent, source, fragmentRank, fragmentNeighbor)?.let {
            edits.getOrPut(pathCurrent) { mutableListOf() }.addAll(it)
        }

        // Les APPELANTS : les deux arguments aux mêmes rangs s'échangent.
        for (site in callers) {
            if (site.isReferenceMethod) continue
            val a = site.arguments.getOrNull(target.rank) ?: continue
            val b = site.arguments.getOrNull(neighbor) ?: continue
            val rangeA = a.sourceStart..a.sourceEnd
            val rangeB = b.sourceStart..b.sourceEnd
            editExchange(site.path, site.text, rangeA, rangeB)?.let {
                edits.getOrPut(site.path) { mutableListOf() }.addAll(it)
            }
        }
        for (list in edits.values) {
            list.sortBy { it.offset }
        }
        return ChangeSignature(target.name, null, edits)
    }

    /**
     * Les DEUX éditions d'un ÉCHANGE de plages disjointes : chaque plage
     * reçoit le TEXTE de l'autre (les plages se chevauchent → refus
     * honnête, null).
     */
    private fun editExchange(
        path: String,
        text: String,
        rangeA: IntRange,
        rangeB: IntRange,
    ): List<EditText>? {
        if (rangeA.first < 0 || rangeB.first < 0) return null
        if (rangeA.last >= text.length || rangeB.last >= text.length) return null
        if (rangeA.last >= rangeB.first && rangeB.last >= rangeA.first) return null // chevauchement
        val textA = text.substring(rangeA.first, rangeA.last + 1)
        val textB = text.substring(rangeB.first, rangeB.last + 1)
        val (first, second) = if (rangeA.first < rangeB.first) rangeA to rangeB else rangeB to rangeA
        val (textFirst, textSecond) = if (rangeA.first < rangeB.first) textA to textB else textB to textA
        return listOf(
            EditText(second.first, second.last + 1 - second.first, textFirst),
            EditText(first.first, first.last + 1 - first.first, textSecond),
        )
    }

    // ------------------------------------------------------------------ //
    // Gardes
    // ------------------------------------------------------------------ //

    /** Vrai ssi le corps de la méthode LIT le paramètre (lecture = usage). */
    private fun parameterUsed(target: ParameterTarget): Boolean {
        val binding = runCatching { target.method.arguments?.getOrNull(target.rank)?.binding }.getOrNull()
            as? LocalVariableBinding ?: return true // binding malade : refus prudent
        val collector = ReadsParameter(binding)
        ReadAst.traverseResilient(tree ?: return true, collector)
        return collector.used
    }

    /**
     * Vrai ssi la méthode OUTREPASSE un supertype ou EST OUTREPASSÉE par un
     * sous-type SOURCE (même sélecteur, même arité — au banc, les
     * implémentations binaires comptent par le binding, les sources par la
     * déclaration). La méthode par défaut synthétique ne compte jamais.
     */
    internal fun outrepasseOrIsOutrepassee(method: AbstractMethodDeclaration): Boolean {
        val b = runCatching { method.binding }.getOrNull() ?: return true
        val declaring = runCatching { b.declaringClass }.getOrNull() ?: return true
        val arity = runCatching { b.parameters?.size ?: 0 }.getOrDefault(0)
        fun findSuper(t: ReferenceBinding?, depth: Int): Boolean {
            if (t == null || depth > 12) return false
            for (m in runCatching { t.methods() }.getOrDefault(emptyArray())) {
                if (String(m.selector) == String(b.selector) && (runCatching { m.parameters?.size ?: 0 }.getOrDefault(0)) == arity) return true
            }
            return findSuper(runCatching { t.superclass() }.getOrNull(), depth + 1) ||
                runCatching { t.superInterfaces() }.getOrDefault(emptyArray()).any { findSuper(it, depth + 1) }
        }
        // EST-elle abstraite/interface ? Les implémentations des sous-types
        // sont des overrides à part entière.
        if (runCatching { b.isAbstract() || b.declaringClass?.isInterface() == true }.getOrDefault(false)) return true
        return findSuper(runCatching { declaring.superclass() }.getOrNull(), 0) ||
            runCatching { declaring.superInterfaces() }.getOrDefault(emptyArray()).any { findSuper(it, 0) }
    }

    // ------------------------------------------------------------------ //
    // Éditions
    // ------------------------------------------------------------------ //

    /** L'édition de la DÉCLARATION : le paramètre et sa virgule quittent la signature. */
    private fun editDeclaration(target: ParameterTarget): EditText? {
        val arguments = target.method.arguments ?: return null
        if (arguments.getOrNull(target.rank) == null) return null
        val bounds = arguments.map { it.declarationSourceStart to it.declarationSourceEnd }
        val range = rangeRemovalArgument(bounds, target.rank, source) ?: return null
        return EditText(range.first, range.last + 1 - range.first, "")
    }

    /**
     * L'édition d'un site d'APPEL : l'argument au rang et sa virgule
     * quittent la liste d'arguments.
     */
    private fun editCaller(site: SiteCall, rank: Int): EditText? {
        val arguments = site.arguments
        if (arguments.size <= rank) return null
        val text = site.text
        val bounds = arguments.map { it.sourceStart to it.sourceEnd }
        val range = rangeRemovalArgument(bounds, rank, text) ?: return null
        return EditText(range.first, range.last + 1 - range.first, "")
    }

    /**
     * La plage de suppression d'un argument : l'argument PLUS une virgule.
     *  - NON TERMINAL : l'argument, la virgule SUIVANTE et les blancs
     *    d'après partent ensemble (`(int bruit, int utile)` retire
     *    `int bruit, ` — le prochain argument reste collé à la parenthèse) ;
     *  - TERMINAL : depuis la FIN du PRÉCÉDENT (la virgule et les blancs
     *    intermédiaires compris — `m(a, b)` retire `, b`, jamais un `a,`
     *    orphelin) ;
     *  - SEUL : sans virgule (les parenthèses restent : `m()`).
     *
     * @param bornes les (début, fin) des arguments, dans l'ordre.
     * @param rang le rang de l'argument supprimé.
     * @param texte le texte du fichier porteur de la liste.
     * @return la plage [début, fin] inclusive, ou null (bornes folles).
     */
    private fun rangeRemovalArgument(
        bounds: List<Pair<Int, Int>>,
        rank: Int,
        text: String,
    ): IntRange? {
        val (start, end) = bounds.getOrNull(rank) ?: return null
        if (start < 0 || end < start || end >= text.length) return null
        // Virgule SUIVANTE : premier ',' non blanc après l'argument, puis
        // les blancs d'après (le re-partage va jusqu'au prochain argument).
        var i = end + 1
        while (i < text.length && text[i].isWhitespace()) i++
        if (i < text.length && text[i] == ',') {
            var j = i + 1
            while (j < text.length && text[j].isWhitespace()) j++
            return start..j - 1
        }
        // Pas de virgule suivante : argument TERMINAL — tout ce qui suit le
        // PRÉCÉDENT part avec lui (virgule et blancs intermédiaires).
        if (rank > 0) {
            val endPrevious = bounds[rank - 1].second
            if (endPrevious in 0 until start) {
                return endPrevious + 1..end
            }
        }
        // Argument seul : sans virgule.
        return start..end
    }

    // ------------------------------------------------------------------ //
    // Collecte
    // ------------------------------------------------------------------ //

    /** Un site d'appel multi-fichiers (le graphe des appelants). */
    internal data class SiteCall(
        /** Le fichier du site (chemin disque). */
        val path: String,
        /** Le texte du fichier du site. */
        val text: String,
        /** Les ARGUMENTS du site (ordres de la signature). */
        val arguments: List<Expression>,
        /** Vrai pour une référence de méthode `X::m` (aucun argument). */
        val isReferenceMethod: Boolean,
        /** La plage du JETON visé (sélecteur de l'envoi, nom du type d'une
         * allocation, mot-clé `this`/`super` d'un appel explicite). */
        val range: jo.codeide.lsp.java.diagnostics.TextRange,
    )

    /**
     * Le collecteur des sites d'appel d'une clé de méthode dans UNE unité
     * résolue : envois, allocations (le constructeur), allocations
     * qualifiées et appels explicites `this(…)`/`super(…)`.
     */
    internal class CollectorSitesCall(
        private val key: jo.codeide.lsp.java.navigation.KeyUsages.Method,
        private val path: String,
        private val text: String,
    ) : ReadAst.VisitorResilient() {

        val sites = ArrayList<SiteCall>()

        /** Le sélecteur LISIBLE (nom du type pour un constructeur — mesuré V-D2). */
        private fun selectorOf(b: MethodBinding): String = runCatching {
            if (b.isConstructor()) String(b.declaringClass.compoundName.last()) else String(b.selector)
        }.getOrDefault(String(b.selector))

        /** Vrai ssi le binding correspond à la clé (propriétaire top-niveau + sélecteur + arité). */
        private fun matches(b: MethodBinding): Boolean = runCatching {
            var current: ReferenceBinding? = b.declaringClass
            while (current?.enclosingType() != null) current = current.enclosingType()
            val owner = current?.compoundName?.joinToString(".") { String(it) } ?: return false
            owner == key.fqnOwner &&
                selectorOf(b) == key.selector &&
                (b.parameters?.size ?: 0) == key.nbParameters
        }.getOrDefault(false)

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = runCatching { node.binding }.getOrNull()
            if (b is MethodBinding && matches(b)) {
                // La position EXACTE du sélecteur (piège des envois chaînés —
                // un sourceStart d'envoi couvre TOUT le chaînage, voir
                // ReadAst.rangeSelector).
                val range = jo.codeide.lsp.java.internal.ReadAst.rangeSelector(node, text)
                if (range != null) {
                    sites.add(
                        SiteCall(
                            path, text,
                            node.arguments?.toList() ?: emptyList(),
                            isReferenceMethod = false,
                            range,
                        ),
                    )
                }
            }
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(
                node.binding,
                node.arguments,
                node.type?.sourceStart ?: node.sourceStart,
                node.type?.sourceEnd ?: node.sourceEnd,
            )
            return true
        }

        override fun visit(node: QualifiedAllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(
                node.binding,
                node.arguments,
                node.type?.sourceStart ?: node.sourceStart,
                node.type?.sourceEnd ?: node.sourceEnd,
            )
            return true
        }

        override fun visit(node: ExplicitConstructorCall, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            // Le jeton d'un appel explicite est le mot-clé `this`/`super` —
            // la plage du SITE (garde d'usages) couvre le mot-clé.
            val b = runCatching { node.binding }.getOrNull()
            if (b is MethodBinding && matches(b)) {
                sites.add(
                    SiteCall(
                        path, text,
                        node.arguments?.toList() ?: emptyList(),
                        isReferenceMethod = false,
                        jo.codeide.lsp.java.diagnostics.TextRange(node.sourceStart, node.sourceEnd + 1),
                    ),
                )
            }
            return true
        }

        // Les références de méthode `X::m` FIXENT la forme de la méthode :
        // le change signature les refuse (garde 4) mais il faut les VOIR.
        override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ReferenceExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = runCatching { node.getExactMethod() }.getOrNull()
            if (b is MethodBinding && matches(b)) {
                val name = runCatching { String(node.selector) }.getOrNull()
                if (name != null) {
                    val start = runCatching { node.nameSourceStart }.getOrDefault(node.sourceStart)
                    sites.add(
                        SiteCall(
                            path, text,
                            emptyList(),
                            isReferenceMethod = true,
                            jo.codeide.lsp.java.diagnostics.TextRange(start, start + name.length),
                        ),
                    )
                }
            }
            return true
        }

        private fun considerer(b: Binding?, arguments: Array<Expression>?, startType: Int, endType: Int) {
            if (b !is MethodBinding || !matches(b)) return
            // La LIMITE de plageJeton est EXCLUE et sourceEnd d'un type est
            // INCLUSIF (mesuré V-D2) : +1 pour ne pas couper la dernière
            // lettre du nom.
            val range = jo.codeide.lsp.java.rename.rangeToken(text, startType, endType + 1, selectorOf(b)) ?: return
            sites.add(
                SiteCall(
                    path, text,
                    arguments?.toList() ?: emptyList(),
                    isReferenceMethod = false,
                    range,
                ),
            )
        }
    }

    /** Le collecteur du paramètre au caret. */
    private inner class CollectorParams(private val offset: Int) : ReadAst.VisitorResilient() {
        var target: ParameterTarget? = null

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node)
            return true
        }

        override fun visitConstructor(node: ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node)
            return true
        }

        private fun considerer(node: AbstractMethodDeclaration) {
            if (node is ConstructorDeclaration && runCatching { node.isDefaultConstructor() }.getOrDefault(false)) return
            val arguments = runCatching { node.arguments }.getOrNull() ?: return
            for ((rank, argument) in arguments.withIndex()) {
                val name = argument.name ?: continue
                if (offset < argument.sourceStart || offset >= argument.sourceStart + name.size) continue
                val key = keyOf(node) ?: return
                target = ParameterTarget(String(name), rank, node, key)
                return
            }
        }

        /** La clé d'usages de la méthode (le graphe des appelants). */
        private fun keyOf(node: AbstractMethodDeclaration): jo.codeide.lsp.java.navigation.KeyUsages.Method? {
            val b = runCatching { node.binding }.getOrNull() ?: return null
            var current: ReferenceBinding? = runCatching { b.declaringClass }.getOrNull() ?: return null
            runCatching {
                while (current?.enclosingType() != null) current = current.enclosingType()
            }
            val owner = runCatching {
                current?.compoundName?.joinToString(".") { String(it) }
            }.getOrNull() ?: return null
            val selector = if (b.isConstructor()) String(b.declaringClass.compoundName.last()) else String(b.selector)
            return jo.codeide.lsp.java.navigation.KeyUsages.Method(
                owner,
                selector,
                runCatching { b.parameters?.size ?: 0 }.getOrDefault(0),
            )
        }
    }

    /** Le lecteur d'usages du paramètre dans le corps (garde 1). */
    private class ReadsParameter(private val binding: LocalVariableBinding) : ReadAst.VisitorResilient() {
        var used = false

        override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = runCatching { node.binding }.getOrNull()
            if (b is LocalVariableBinding && b === binding) used = true
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val positions = runCatching { node.sourcePositions }.getOrNull() ?: return true
            val b = runCatching { node.binding }.getOrNull()
            if (b is LocalVariableBinding && b === binding && positions.isNotEmpty()) used = true
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val receiver = runCatching { node.receiver }.getOrNull() as? SingleNameReference ?: return true
            val b = runCatching { receiver.binding }.getOrNull()
            if (b is LocalVariableBinding && b === binding) used = true
            return true
        }
    }
}
