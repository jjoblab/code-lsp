package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.ExplicitConstructorCall
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * AJOUT DE PARAMÈTRES — la résolution multi-fichiers (complément de
 * catalogue, ADR 0032 — reste consigné du PV V-D3) : l'appel FAUTIF
 * (`calcul(3, "x", 4L)` sur `calcul(int)`, `new Main(1, "y")` sur
 * `Main(int)`) ÉTEND la signature de la méthode visée — les paramètres
 * ajoutés sont TYPÉS par les types RÉSOLUS des arguments excédentaires
 * (bindings du site fautif — jamais un type reniflé), et chaque AUTRE
 * appelant de l'ancienne signature reçoit la VALEUR PAR DÉFAUT du type
 * (`0`/`false`/`null` — miroir du préremplissage du dialogue Change
 * Signature de la référence).
 *
 * **MESURÉ au banc (sonde du 01/11, R5)** : le site fautif MÉTHODE porte
 * un `MethodBinding` LISIBLE (`problemId()` = 0, `declaringClass` bon —
 * ecj garde le candidat le plus proche) : il est donc COLLECTÉ par le
 * graphe d'appelants à l'ANCIENNE arité — la règle « chaque site dont le
 * nombre d'arguments DÉPASSE l'ancienne arité ne se retouche PAS »
 * (l'appel fautif porte DÉJÀ les futurs paramètres). Le site fautif
 * CONSTRUCTEUR porte un `ProblemMethodBinding` (NotFound) — le type visé
 * se lit sur le NOM du type de l'allocation.
 *
 * **Refus honnêtes (R1 — jamais de transformation fausse)** :
 *  - « siteIntrouvable » : plus d'appel/allocation au caret (le document
 *    a bougé), ou bornes folles ;
 *  - « mismatch » : l'appel ne passe PAS d'arguments excédentaires (pur
 *    mismatch de types) ;
 *  - « typeIllisible » : un argument excédentaire est le littéral `null`
 *    ou un type non résolu ;
 *  - « binaire » : le type déclarant vit hors des sources (SDK/jar) ;
 *  - « surcharge » : le type déclarant porte PLUSIEURS méthodes du même
 *    sélecteur (l'extension du candidat le plus proche est le choix
 *    d'ecj, pas celui de l'utilisateur) ;
 *  - « sansConstructeur » : aucun constructeur explicite (le constructeur
 *    par défaut est synthétique — rien à étendre) ;
 *  - « varargs » : la signature cible est varargs (le rang d'un argument
 *    étalé ne se sait pas à l'appel) ;
 *  - « hierarchie » : la méthode outrepasse ou est outrépassée ;
 *  - « referenceMethode » : un `X::m` fixe la forme.
 *
 * @param arbre l'arbre RÉSOLU de l'unité courante (site fautif).
 * @param source la source Java complète de l'unité courante.
 * @param cheminCourant le chemin DISQUE de l'unité courante.
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param localiser localise le fichier source d'un FQN.
 * @param sitesPour le graphe des appelants d'une clé de méthode (socle
 *   ADR 0028 — fourni par le moteur).
 */
internal class ServiceAdditionParameters(
    private val tree: CompilationUnitDeclaration?,
    private val source: String,
    private val pathCurrent: String,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val locate: (String) -> Path?,
    private val sitesFor: (jo.codeide.lsp.java.navigation.KeyUsages.Method) -> List<ServiceChangeSignature.SiteCall>,
) {

    /** Le verdict du resolve : refus motivé OU éditions par fichier. */
    internal class VerdictAddition(
        /** Le sélecteur lisible (méthode) ou le nom du type (constructeur). */
        val selector: String,
        /** Le motif de refus honnête (null = éditions servies). */
        val refusal: String?,
        /** Le nombre de paramètres AJOUTÉS. */
        val added: Int,
        /** Le nombre d'APPELANTS retouchés (hors site fautif). */
        val callers: Int,
        /** Les éditions par fichier (déclaration + appelants). */
        val edits: Map<String, List<EditText>>,
    )

    /**
     * Les éditions de l'AJOUT : la signature étendue + la valeur par
     * défaut chez chaque autre appelant. Le calcul est payé ici (resolve)
     * — la garde d'abord, les éditions ensuite.
     *
     * @param offset le caret (le début du site fautif — sélecteur de
     *   l'envoi ou allocation entière).
     * @return le verdict (refus motivé ou éditions par fichier).
     */
    internal fun add(offset: Int): VerdictAddition {
        val site = siteFautifAu(offset) ?: return VerdictAddition("", "siteIntrouvable", 0, 0, emptyMap())

        // Le FQN du type DÉCLARANT (top-niveau — miroir des clés d'usages).
        val fqnDeclaring = site.fqnDeclaring() ?: return VerdictAddition(site.selector, "typeIllisible", 0, 0, emptyMap())

        // Le fichier DÉCLARANT : l'unité courante (overlay) ou une source
        // localisée — jamais un binaire.
        val declaring = unitDeclaring(fqnDeclaring)
            ?: return VerdictAddition(site.selector, "binaire", 0, 0, emptyMap())

        // La DÉCLARATION cible (méthode unique du sélecteur, ou l'unique
        // constructeur explicite).
        val target = declarationTarget(declaring.tree, site, fqnDeclaring)
            ?: return VerdictAddition(site.selector, site.patternDeclarationMissing ?: "surcharge", 0, 0, emptyMap())

        val arityOld = runCatching { target.arguments?.size ?: 0 }.getOrDefault(0)
        val extras = site.arguments.drop(arityOld)
        if (extras.isEmpty()) return VerdictAddition(site.selector, "mismatch", 0, 0, emptyMap())

        // Les TYPES des paramètres ajoutés : les types RÉSOLUS des
        // arguments excédentaires (bindings du site — jamais reniflés).
        val typesExtras = ArrayList<String>()
        for (argument in extras) {
            val name = runCatching { argument.resolvedType?.readableName()?.let { String(it) } }.getOrNull()
            if (name.isNullOrEmpty()) {
                return VerdictAddition(site.selector, "typeIllisible", 0, 0, emptyMap())
            }
            typesExtras.add(name)
        }

        // Garde VARARGS (mesuré V-D3 : le drapeau vit sur le BINDING).
        if (runCatching { target.binding?.isVarargs() == true }.getOrDefault(false)) {
            return VerdictAddition(site.selector, "varargs", 0, 0, emptyMap())
        }

        // Garde HÉRARCHIE (méthodes seulement — un constructeur ne
        // s'outrepasse pas).
        if (target is MethodDeclaration &&
            ServiceChangeSignature(declaring.tree, declaring.text, declaring.path).outrepasseOrIsOutrepassee(target)
        ) {
            return VerdictAddition(site.selector, "hierarchie", 0, 0, emptyMap())
        }

        // Le graphe des APPELANTS (clé à l'ancienne arité — socle ADR 0028).
        val key = jo.codeide.lsp.java.navigation.KeyUsages.Method(
            fqnDeclaring,
            if (target is ConstructorDeclaration) fqnDeclaring.substringAfterLast('.') else site.selector,
            arityOld,
        )
        val sites = sitesFor(key)
        if (sites.any { it.isReferenceMethod }) {
            return VerdictAddition(site.selector, "referenceMethode", 0, 0, emptyMap())
        }

        // Les NOMS disponibles : paramètres existants + locales du corps +
        // champs de l'unité déclarante (un nom de paramètre qui masquerait
        // un champ lu changerait la sémantique du corps — garde
        // conservatrice) + les types courts eux-mêmes.
        val pris = namesPris(declaring.tree, target)
        val shortcuts = typesExtras.map { FixerCreationMethod.raccourcirType(it) }
        val names = ArrayList<String>(typesExtras.size)
        for ((index, type) in typesExtras.withIndex()) {
            names.add(nameParameterAvailable(type, pris))
            pris.add(names.last())
            if (index < shortcuts.size) pris.add(shortcuts[index].court)
        }

        val edits = LinkedHashMap<String, MutableList<EditText>>()

        // La DÉCLARATION : `, Type nom` après le dernier paramètre (ou
        // `Type nom` dans les parenthèses vides).
        val textParams = shortcuts.mapIndexed { index, r -> "${r.court} ${names[index]}" }.joinToString(", ")
        val ancreDeclaration = ancreEndParameters(target, declaring.text)
            ?: return VerdictAddition(site.selector, "siteIntrouvable", 0, 0, emptyMap())
        edits.getOrPut(declaring.path) { mutableListOf() }
            .add(EditText(ancreDeclaration, 0, if (arityOld == 0) textParams else ", $textParams"))

        // Les IMPORTS des types raccourcis (dans le fichier DÉCLARANT).
        FixerCreationMethod.editsImports(declaring.text, shortcuts)?.let {
            edits.getOrPut(declaring.path) { mutableListOf() }.add(it)
        }

        // Les AUTRES appelants : la valeur PAR DÉFAUT de chaque type
        // ajouté, après le dernier argument. Les sites dont le nombre
        // d'arguments DÉPASSE l'ancienne arité ne se retouchent PAS —
        // l'appel fautif porte DÉJÀ les futurs paramètres (mesuré).
        val defauts = typesExtras.joinToString(", ") { valuePerDefaut(it) }
        var retouches = 0
        for (caller in sites) {
            if (caller.isReferenceMethod) continue
            if (caller.arguments.size != arityOld) continue
            val ancreCaller = ancreEndArguments(caller) ?: continue
            edits.getOrPut(caller.path) { mutableListOf() }.add(
                EditText(ancreCaller, 0, if (arityOld == 0) defauts else ", $defauts"),
            )
            retouches++
        }

        for (list in edits.values) {
            list.sortBy { it.offset }
        }
        return VerdictAddition(site.selector, null, typesExtras.size, retouches, edits)
    }

    // ------------------------------------------------------------------ //
    // Le site fautif
    // ------------------------------------------------------------------ //

    /** Le site fautif couvrant l'offset (le PLUS PETIT span gagne — l'envoi le plus profond). */
    private fun siteFautifAu(offset: Int): SiteFautif? {
        val collector = CollectorSitesFautifs(offset)
        ReadAst.traverseResilient(tree ?: return null, collector)
        return collector.sites.minByOrNull { it.end - it.start }
    }

    /** Un site d'appel fautif (envoi, allocation, appel explicite). */
    private inner class SiteFautif(
        /** Le début du site. */
        val start: Int,
        /** La fin du site. */
        val end: Int,
        /** Les arguments du site. */
        val arguments: List<Expression>,
        /** Le sélecteur LISIBLE (méthode ; nom du type pour un constructeur). */
        val selector: String,
        /** Le binding du site (méthode — le plus proche candidat pour un site fautif, mesuré). */
        val binding: MethodBinding?,
        /** Le type ALLOUÉ (allocations — le constructeur n'a pas de type propre). */
        val typeAllocated: ReferenceBinding?,
        /** Le motif de refus si la déclaration cible est introuvable/ambiguë. */
        var patternDeclarationMissing: String? = null,
    ) {
        /** Le FQN top-niveau du type DÉCLARANT (bindings). */
        fun fqnDeclaring(): String? = runCatching {
            var current: ReferenceBinding? = when {
                typeAllocated != null -> typeAllocated
                binding != null -> binding.declaringClass
                else -> return null
            }
            while (current?.enclosingType() != null) current = current.enclosingType()
            current?.compoundName?.joinToString(".") { String(it) }
        }.getOrNull()
    }

    /** Le collecteur des sites d'appel couvrant l'offset. */
    private inner class CollectorSitesFautifs(private val offset: Int) : ReadAst.VisitorResilient() {
        val sites = ArrayList<SiteFautif>()

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            runCatching {
                if (offset in node.sourceStart..node.sourceEnd) {
                    sites.add(
                        SiteFautif(
                            node.sourceStart,
                            node.sourceEnd,
                            node.arguments?.toList() ?: emptyList(),
                            String(node.selector),
                            node.binding as? MethodBinding,
                            null,
                        ),
                    )
                }
            }
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(
                node.arguments,
                node.sourceStart,
                node.sourceEnd,
                node.binding as? MethodBinding,
                node.type?.resolvedType as? ReferenceBinding ?: node.resolvedType as? ReferenceBinding,
            )
            return true
        }

        override fun visit(node: QualifiedAllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(
                node.arguments,
                node.sourceStart,
                node.sourceEnd,
                node.binding as? MethodBinding,
                node.type?.resolvedType as? ReferenceBinding ?: node.resolvedType as? ReferenceBinding,
            )
            return true
        }

        override fun visit(node: ExplicitConstructorCall, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            runCatching {
                if (offset in node.sourceStart..node.sourceEnd) {
                    val b = node.binding as? MethodBinding
                    val type = b?.declaringClass
                    if (type != null) {
                        sites.add(
                            SiteFautif(
                                node.sourceStart,
                                node.sourceEnd,
                                node.arguments?.toList() ?: emptyList(),
                                String(type.compoundName.last()),
                                b,
                                type,
                            ),
                        )
                    }
                }
            }
            return true
        }

        private fun considerer(
            arguments: Array<Expression>?,
            start: Int,
            end: Int,
            binding: MethodBinding?,
            type: ReferenceBinding?,
        ) {
            runCatching {
                if (type == null) return
                if (offset < start || offset > end) return
                sites.add(
                    SiteFautif(
                        start,
                        end,
                        arguments?.toList() ?: emptyList(),
                        String(type.compoundName.last()),
                        binding,
                        type,
                    ),
                )
            }
        }
    }

    // ------------------------------------------------------------------ //
    // La déclaration cible
    // ------------------------------------------------------------------ //

    /** L'unité DÉCLARANTE (chemin disque, texte, arbre résolu). */
    private data class UnitDeclaring(
        val path: String,
        val text: String,
        val tree: CompilationUnitDeclaration,
    )

    /** L'unité DÉCLARANTE : l'unité courante (overlay) si le type y vit, sinon la source localisée. */
    private fun unitDeclaring(fqn: String): UnitDeclaring? {
        if (tree != null) {
            val local = TypeOfFqnCollector(fqn)
            ReadAst.traverseResilient(tree, local)
            if (local.found != null) return UnitDeclaring(pathCurrent, source, tree)
        }
        val file = locate(fqn)?.toString() ?: return null
        val text = try {
            Path.of(file).readText()
        } catch (_: Exception) {
            return null
        }
        val treeFile = runCatching { resolve(file, text) }.getOrNull() ?: return null
        return UnitDeclaring(file, text, treeFile)
    }

    /**
     * La déclaration CIBLE dans l'arbre déclarant : la méthode du
     * sélecteur (UNIQUE même sélecteur dans le type déclarant — la
     * surcharge est un refus honnête), ou l'UNIQUE constructeur explicite
     * du type alloué. L'appartenance au type se lit par BINDING
     * (declaringClass) — jamais par bornes (un type imbriqué couvre les
     * mêmes plages que son englobant).
     */
    private fun declarationTarget(
        treeTarget: CompilationUnitDeclaration,
        site: SiteFautif,
        fqnDeclaring: String,
    ): AbstractMethodDeclaration? {
        val type = TypeOfFqnCollector(fqnDeclaring)
        ReadAst.traverseResilient(treeTarget, type)
        val declarationType = type.found ?: run {
            site.patternDeclarationMissing = "binaire"
            return null
        }
        val bindingType = runCatching { declarationType.binding }.getOrNull()
        val methods = MethodOfSelector(site.selector)
        ReadAst.traverseResilient(treeTarget, methods)
        val candidates = methods.found.filter { method ->
            runCatching {
                method.binding != null &&
                    (bindingType == null || method.binding?.declaringClass === bindingType)
            }.getOrDefault(false)
        }
        if (site.typeAllocated != null) {
            // CONSTRUCTEUR : l'unique explicite (le par défaut synthétique
            // ne compte JAMAIS — mesuré V-D1).
            val explicites = candidates.filter {
                it is ConstructorDeclaration && !runCatching { it.isDefaultConstructor() }.getOrDefault(false)
            }
            return when {
                explicites.isEmpty() -> {
                    site.patternDeclarationMissing = "sansConstructeur"
                    null
                }
                explicites.size > 1 -> {
                    site.patternDeclarationMissing = "surcharge"
                    null
                }
                else -> explicites.first()
            }
        }
        // MÉTHODE : l'unique du sélecteur (garde « surcharge »).
        if (candidates.size > 1) {
            site.patternDeclarationMissing = "surcharge"
            return null
        }
        return candidates.firstOrNull() ?: run {
            site.patternDeclarationMissing = "binaire"
            null
        }
    }

    // ------------------------------------------------------------------ //
    // Ancres d'insertion
    // ------------------------------------------------------------------ //

    /**
     * L'ancre de FIN des paramètres d'une déclaration : après le DERNIER
     * paramètre, ou juste après la parenthèse OUVRANTE (trouvée depuis le
     * JETON du sélecteur — les annotations parenthésées ne trompent pas
     * le scan).
     */
    private fun ancreEndParameters(method: AbstractMethodDeclaration, text: String): Int? {
        val arguments = runCatching { method.arguments }.getOrNull()
        if (!arguments.isNullOrEmpty()) {
            val end = arguments.last().declarationSourceEnd
            if (end in 0 until text.length) return end + 1
        }
        val token = jo.codeide.lsp.java.rename.rangeToken(
            text,
            method.declarationSourceStart,
            method.declarationSourceEnd + 1,
            String(method.selector),
        ) ?: return null
        var i = token.endOffset
        while (i < text.length && text[i].isWhitespace()) i++
        return if (i < text.length && text[i] == '(') i + 1 else null
    }

    /** L'ancre de FIN des arguments d'un site d'appel : après le dernier argument, ou après la '(' du jeton visé. */
    private fun ancreEndArguments(caller: ServiceChangeSignature.SiteCall): Int? {
        if (caller.arguments.isNotEmpty()) {
            val end = runCatching { caller.arguments.last().sourceEnd }.getOrDefault(-1)
            if (end in 0 until caller.text.length) return end + 1
        }
        val text = caller.text
        // La parenthèse qui suit le jeton visé (sélecteur de l'envoi, nom
        // du type d'une allocation, mot-clé this/super d'un appel
        // explicite — la plage du SITE la couvre, mesuré V-D2/V-D3).
        var i = caller.range.endOffset
        while (i < text.length && text[i].isWhitespace()) i++
        return if (i < text.length && text[i] == '(') i + 1 else null
    }

    // ------------------------------------------------------------------ //
    // Noms et défauts
    // ------------------------------------------------------------------ //

    /** Les noms PRIS pour un nouveau paramètre : paramètres, locales du corps, champs de l'unité déclarante. */
    private fun namesPris(treeTarget: CompilationUnitDeclaration, method: AbstractMethodDeclaration): HashSet<String> {
        val collector = NamesOfBody(method)
        ReadAst.traverseResilient(treeTarget, collector)
        val pris = HashSet<String>(collector.names)
        for (argument in runCatching { method.arguments ?: emptyArray() }.getOrDefault(emptyArray())) {
            argument.name?.let { pris.add(String(it)) }
        }
        return pris
    }

    /** Le collecteur des noms PRIS : locales du corps + champs de l'unité déclarante. */
    private class NamesOfBody(private val method: AbstractMethodDeclaration) : ReadAst.VisitorResilient() {
        val names = HashSet<String>()

        override fun visitLocale(node: org.eclipse.jdt.internal.compiler.ast.LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            runCatching {
                if (coversMethod(node.sourceStart, node.sourceEnd)) node.name?.let { names.add(String(it)) }
            }
            return true
        }

        override fun visitArgument(node: org.eclipse.jdt.internal.compiler.ast.Argument, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            runCatching {
                if (coversMethod(node.sourceStart, node.sourceEnd)) node.name?.let { names.add(String(it)) }
            }
            return true
        }

        override fun visitField(node: org.eclipse.jdt.internal.compiler.ast.FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            runCatching { node.name?.let { names.add(String(it)) } }
            return true
        }

        private fun coversMethod(start: Int, end: Int): Boolean = runCatching {
            method.declarationSourceStart <= start && method.declarationSourceEnd >= end
        }.getOrDefault(false)
    }

    /** Un nom de PARAMÈTRE disponible (heuristique par type — miroir du nommage V-D2, suffixe anti-collision). */
    private fun nameParameterAvailable(type: String, pris: Set<String>): String {
        val base = when {
            type == "boolean" -> "drapeau"
            type in setOf("int", "long", "short", "byte") -> "nombre"
            type in setOf("double", "float") -> "valeur"
            type == "char" -> "caractere"
            type.endsWith("String") -> "texte"
            else -> type.substringAfterLast('.').substringBefore('[').ifEmpty { "Objet" }.replaceFirstChar { it.lowercaseChar() }
        }
        var name = base
        var rank = 2
        while (name in pris) {
            name = base + rank
            rank++
        }
        return name
    }

    /** La valeur PAR DÉFAUT compilable d'un type (miroir V-A/V-D3 — le préremplissage de la référence). */
    private fun valuePerDefaut(type: String): String = when (type) {
        "boolean" -> "false"
        "byte", "short", "int", "long", "char", "float", "double" -> "0"
        else -> "null"
    }

    /** Le type DÉCLARÉ portant un FQN dans l'unité (miroir CorrecteurCreationChamp). */
    private class TypeOfFqnCollector(private val fqn: String) : ReadAst.VisitorResilient() {
        var found: TypeDeclaration? = null

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (found != null) return true
            val b = runCatching { node.binding as? ReferenceBinding }.getOrNull()
            val fqnLocal = runCatching { b?.compoundName?.joinToString(".") { String(it) } }.getOrNull()
            if (fqnLocal == fqn) found = node
            return true
        }
    }

    /** Les déclarations du sélecteur (dans l'unité traversée). */
    private class MethodOfSelector(private val selector: String) : ReadAst.VisitorResilient() {
        val found = ArrayList<AbstractMethodDeclaration>()

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (String(node.selector) == selector) found.add(node)
            return true
        }

        override fun visitConstructor(node: ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (String(node.selector) == selector) found.add(node)
            return true
        }
    }
}
