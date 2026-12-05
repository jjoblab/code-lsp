package jo.codeide.lsp.java.internal

import jo.codeide.lsp.java.completion.GradeMapping
import jo.codeide.lsp.java.diagnostics.TextRange
import org.eclipse.jdt.internal.compiler.ASTVisitor
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Argument
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.BinaryExpression
import org.eclipse.jdt.internal.compiler.ast.CastExpression
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.CompoundAssignment
import org.eclipse.jdt.internal.compiler.ast.ConditionalExpression
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration
import org.eclipse.jdt.internal.compiler.ast.EqualExpression
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.ImportReference
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.PostfixExpression
import org.eclipse.jdt.internal.compiler.ast.PrefixExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.BlockScope
import org.eclipse.jdt.internal.compiler.lookup.ClassScope
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodScope
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding

/**
 * Marqueur `data` d'un item de complétion : constante TYPEDEF (V-C3, fiche
 * C-04 — les constantes autorisées dominent le classement, badge client).
 */
public const val MARKER_TYPEDEF: String = "typedef"

/**
 * Marqueur `data` d'un item de complétion : membre INACCESSIBLE du second
 * appel (V-C3, fiche C-08 D1 — proposé marqué, jamais silencieux).
 */
public const val MARKER_INACCESSIBLE: String = "inaccessible"

/**
 * Nature d'un item de complétion (étage N1, cahier fiche 028) — kinds
 * DISTINCTS exigés par le contrat : FIELD / VARIABLE / KEYWORD / CLASS /
 * METHOD / PARAMETER.
 *
 * Étage N2 (complétion & classement) : le répertoire s'étend aux candidats
 * des fiches 007/008/043/044/050 — paquets (kind LSP Module), interfaces,
 * constantes d'enum (kind LSP Enum), snippets (stubs d'override, fiche 007)
 * et types annotation (kind LSP Class + marqueur `data` — fiche 050). Les
 * valeurs s'ajoutent EN FIN : l'ordre de l'énumération ordonne le repli
 * instantané N1 (contrat préservé).
 */
public enum class NatureItem {
    /** Type déclaré dans l'unité courante. */
    CLASSE,

    /** Méthode déclarée dans l'unité courante. */
    METHOD,

    /** Champ de l'unité courante. */
    FIELD,

    /** Locale de la méthode englobante. */
    VARIABLE,

    /** Paramètre de la méthode englobante. */
    PARAMETER,

    /** Mot-clé du langage Java. */
    WORD_KEY,

    /** Sous-paquet (segment simple) — kind LSP Module (fiche 050). */
    PKG,

    /** Type interface — kind LSP Interface (fiche 050). */
    INTERFACE,

    /** Type annotation (`@interface`) — kind LSP Class + data "annotation" (fiche 050). */
    ANNOTATION,

    /** Constante d'enum (labels de switch, valeurs d'annotation) — kind LSP Enum (fiche 007). */
    CONSTANTE_ENUM,

    /** Extrait de code — stub d'override (fiche 007) — kind LSP Snippet. */
    EXTRACTED,
}

/**
 * Un item de complétion.
 *
 * Étage N2 : l'item porte le CONTRAT CLIENT complet des fiches 007/008/
 * 036/043/044/050 — texte d'insertion distinct du libellé (segment simple
 * pour un paquet, extrait de code pour un stub), détail (FQN du paquet,
 * signature de méthode), proposition d'auto-import, marqueur `data` LSP
 * (p. ex. `annotation`) et grade de correspondance (banc de qualité).
 * Les champs nouveaux ont des VALEURS PAR DÉFAUT : les appels N1
 * (`ItemCompletion(libelle, nature)`) restent valides — compatibilité de
 * source conservée.
 *
 * @property libelle le texte affiché proposé au client (p. ex. `toString(`
 *   pour un stub d'override — fiche 007).
 * @property nature la nature de l'item (kind LSP côté hôte).
 * @property texteInsertion le texte inséré (null = le libellé) — JAMAIS un
 *   FQN en contexte de paquet déjà tapé (règle d'or 5, fiche 044).
 * @property detail le détail affichable (FQN complet d'un paquet — règle
 *   d'or 5 ; signature d'une méthode).
 * @property autoImportFqn l'import proposé avec l'item (null = aucun) —
 *   JAMAIS en contexte d'import déjà tapé (règle d'or 4, fiche 044).
 * @property extrait vrai ssi l'item est un snippet LSP (stubs d'override,
 *   fiche 007 : `$0` final obligatoire).
 * @property marqueur le champ `data` LSP (p. ex. `annotation` pour un type
 *   annotation — fiche 050 : badge « @ » côté client).
 * @property correspondance le grade de matching du préfixe (banc de
 *   qualité — la dominance du préfixe, fiche 008).
 * @property pertinence la pertinence contractuelle des gabarits (étage N7,
 *   fiche 029 : 2500 clé exacte — en tête, 100 clé partielle — discrète ;
 *   null = l'item ordinaire n'en porte pas).
 * @property editionsAdditionnelles les éditions ADDITIONNELLES du snippet
 *   (étage N7, fiche 029) : suppression du récepteur d'une postfixe,
 *   insertion d'import — en offsets de la source ORIGINALE, JAMAIS en
 *   chevauchement de la plage principale (contrainte LSP).
 * @property compatibilite la compatibilité au TYPE ATTENDU du contexte
 *   (vague V-C3 — ADR 0026 (a), fiche C-03) : 0 = type-compatible (remonte),
 *   1 = inconnu (neutre), 2 = incompatible (descend, JAMAIS caché — S5).
 *   Le filtrage par type n'ORDONNE que : la liste plafonnée honnête et le
 *   filtrage par préfixe restent intacts.
 * @property degrade vrai ssi l'item est un membre INACCESSIBLE proposé au
 *   SECOND appel (fiche C-08 D1 : marqué — `data.marqueur = "inaccessible"`
 *   sur le fil — et rangé DERRIÈRE les accessibles, jamais caché).
 * @property importStatiqueFqn l'import STATIQUE proposé avec l'item au
 *   second appel (fiche C-08 D2 : `java.lang.Math.asin`) — porte une édition
 *   additionnelle `import static <fqn>;\n` au point d'insertion des imports
 *   (insertion compilable, P6).
 */
public data class ItemCompletion(
    public val label: String,
    public val nature: NatureItem,
    public val textInsertion: String? = null,
    public val detail: String? = null,
    public val autoImportFqn: String? = null,
    public val extracted: Boolean = false,
    public val marker: String? = null,
    public val mapping: GradeMapping? = null,
    public val relevance: Int? = null,
    public val editsAdditional: List<jo.codeide.lsp.java.tools.EditText> = emptyList(),
    public val compatibility: Int = 1,
    public val degrade: Boolean = false,
    public val importStaticFqn: String? = null,
)

/**
 * Un candidat de signature pour l'aide de signature.
 *
 * @property libelle le libellé affichable (p. ex. `int add(int, int)`).
 * @property parametres les noms (ou types) des paramètres, dans l'ordre.
 */
public data class CandidateSignature(
    public val label: String,
    public val parameters: List<String>,
)

/**
 * L'aide de signature rendue au caret (étage N1, fiche 015).
 *
 * @property signatures les candidats (le résolu en premier).
 * @property signatureActive l'index de la signature active.
 * @property parametreActif l'index du paramètre en cours de saisie.
 */
public data class AideSignature(
    public val signatures: List<CandidateSignature>,
    public val signatureActive: Int,
    public val parameterActive: Int,
)

/**
 * Lecture des formes d'arbre consommées par le moteur (étage N1, fiches
 * 015/028/031/040) : hover, aide de signature, complétion de membres,
 * complétion instantanée et dump empirique des formes AST.
 *
 * La traversée est **résiliente** (fiche 040) : chaque visite est protégée —
 * un AST en recovery ne fait jamais échouer la requête qui le lit ; les nœuds
 * fautifs sont simplement ignorés.
 */
public object ReadAst {

    /** Mots-clés du langage proposés par la complétion instantanée (repli). */
    public val WORDS_KEYS: List<String> = listOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
        "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
        "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
        "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
        "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
        "volatile", "while", "true", "false", "null", "var", "record", "yield", "sealed", "permits",
    )

    /**
     * Hover minimal par-frappe : rend le texte descriptif du nœud le plus
     * profond couvrant l'offset.
     *
     * Formats (neutres, stables — l'équivalence du cahier se joue moteur
     * contre témoin, même fonction des deux côtés) :
     *  - référence de variable/locale/paramètre : `<type> <nom>` ;
     *  - invocation : `<retour> <sélecteur>(<types paramètres>)` ;
     *  - allocation : `new <type>(<types paramètres>)` ;
     *  - référence de type : le nom lisible du type.
     *
     * @param arbre l'arbre RÉSOLU (bindings vivants).
     * @param offset la position interrogée (dans le système de l'arbre).
     * @return le texte de hover, ou null si aucun nœud résolu ne couvre.
     */
    public fun hover(tree: CompilationUnitDeclaration?, offset: Int): String? {
        val collector = HoverCollector(offset)
        traverseResilient(tree, collector)
        return collector.best
    }

    /**
     * Aide de signature au caret : cherche l'invocation la plus profonde dont
     * la liste d'arguments couvre l'offset.
     *
     * @param arbre l'arbre résolu.
     * @param offset la position du caret.
     * @return l'aide (candidat résolu + paramètre actif), ou null si aucun
     *   appel ne couvre l'offset.
     */
    public fun aideSignature(tree: CompilationUnitDeclaration?, offset: Int): AideSignature? {
        val collector = CallsCollector()
        traverseResilient(tree, collector)
        val enveloppant = collector.calls
            .filter { it.contains(offset) }
            .minByOrNull { it.end - it.start } ?: return null
        return enveloppant.aide(offset)
    }

    /**
     * Complétion de MEMBRES minimale : au caret, trouve l'expression
     * qualifiée la plus profonde se terminant à l'offset (`recepteur.prefixe`)
     * et énumère les membres du type résolu du récepteur, filtrés par préfixe.
     *
     * @param arbre l'arbre résolu.
     * @param source le texte source DANS LE SYSTÈME DE L'ARBRE (réduit le cas échéant).
     * @param offset la position du caret (même système).
     * @return les items de membre (méthodes et champs), filtrés par préfixe.
     */
    public fun completionMembers(tree: CompilationUnitDeclaration?, source: String, offset: Int): List<ItemCompletion> {
        val collector = MembersCollector(offset)
        traverseResilient(tree, collector)
        val target = collector.candidates.lastOrNull() ?: return emptyList()
        val text = try {
            source.substring(target.start, target.end.coerceAtMost(source.length))
        } catch (_: Exception) {
            return emptyList()
        }
        val lastPoint = text.lastIndexOf('.')
        if (lastPoint < 0) return emptyList()
        val prefix = text.substring(lastPoint + 1)
        val type = target.typeReceiver ?: return emptyList()
        if (type !is ReferenceBinding) return emptyList()
        val items = mutableListOf<ItemCompletion>()
        for (field in type.availableFields() ?: emptyArray()) {
            if (String(field.name).startsWith(prefix)) {
                items.add(ItemCompletion(String(field.name), NatureItem.FIELD))
            }
        }
        for (method in type.availableMethods() ?: emptyArray()) {
            if (method.isConstructor()) continue
            if (String(method.selector).startsWith(prefix)) {
                items.add(ItemCompletion(String(method.selector), NatureItem.METHOD))
            }
        }
        return items.distinctBy { it.label }.sortedBy { it.label }
    }

    /**
     * Inventaire du fichier pour la complétion INSTANTANÉE (fiche 028) :
     * types, méthodes, champs de l'unité + locales et paramètres de la
     * méthode englobante du caret.
     *
     * V-C3 (ADR 0026 (a), fiche C-03) : l'option `evaluateur` porte le filtrage
     * SMART — chaque item construit sur un binding vivant (locale, paramètre,
     * champ, méthode) est tamponné de sa compatibilité au type attendu du
     * contexte (0 compatible / 1 inconnu / 2 incompatible). Sans évaluateur
     * (null — repli, complétion instantanée), tout item reste neutre.
     *
     * @param arbre l'arbre PARSÉ (résolution non requise — le repli n'a pas
     *   de plateforme).
     * @param offset la position du caret.
     * @param evaluateur la fonction type résolu → compatibilité (null = neutre).
     * @return les items du fichier (non filtrés par préfixe).
     */
    public fun inventoryFile(
        tree: CompilationUnitDeclaration?,
        offset: Int,
        evaluator: (TypeBinding?) -> Int = { _ -> 1 },
    ): List<ItemCompletion> {
        val collector = InventoryCollector(offset, evaluator)
        traverseResilient(tree, collector)
        return collector.items
    }

    /**
     * Dump empirique des formes AST (fiche 040) : lambdas, envois,
     * allocations — impressions des champs observables, AUCUNE assertion.
     *
     * @param arbre l'arbre résolu.
     * @return les lignes du dump (à imprimer/journaliser).
     */
    public fun dumpFormes(tree: CompilationUnitDeclaration?): List<String> {
        val lines = mutableListOf<String>()
        traverseResilient(tree, object : VisitorResilient() {
            override fun visitLambda(node: LambdaExpression, scope: BlockScope?): Boolean {
                val arguments = node.arguments ?: emptyArray()
                lines.add(
                    "[LAMBDA] elision=${node.argumentsTypeElided()} args=${arguments.size} " +
                        arguments.joinToString(" | ") { arg ->
                            val type = arg.type?.resolvedType
                            "${arg.name} : ${type?.readableName()?.let(::String) ?: "?"} @${arg.sourceStart}..${arg.sourceEnd}"
                        },
                )
                return true
            }

            override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
                val namePos = node.nameSourcePosition
                val nameStart = (namePos ushr 32).toInt()
                val nameEnd = namePos.toInt()
                lines.add(
                    "[SEND] ${String(node.selector)} recepteur=${node.receiver?.javaClass?.simpleName ?: "?"} " +
                        "typeRecepteur=${readable(node.actualReceiverType) ?: "?"} " +
                        "nom@$nameStart..$nameEnd finRecepteur=${node.receiver?.sourceEnd ?: -1}",
                )
                return true
            }

            override fun visitAllocation(node: AllocationExpression, scope: BlockScope?): Boolean {
                val binding = node.binding
                lines.add(
                    "[ALLOC] classe=${node.javaClass.simpleName} binding=${binding?.readableName()?.let(::String) ?: "?"} " +
                        "constructeur=${binding?.isConstructor() ?: false} declarante=${binding?.declaringClass?.readableName()?.let(::String) ?: "?"} " +
                        "args=${node.arguments?.size ?: 0}",
                )
                return true
            }
        })
        return lines
    }

    /**
     * Traversée résiliente de l'arbre : les exceptions de visite sont
     * avalées nœud par nœud (fiche 040 — un AST en recovery ne fait jamais
     * échouer la lecture).
     *
     * @param arbre l'arbre à traverser.
     * @param visiteur le visiteur (surcharges protégées par try/catch).
     */
    public fun traverseResilient(tree: CompilationUnitDeclaration?, visitor: VisitorResilient) {
        if (tree == null) return
        try {
            tree.traverse(visitor, tree.scope)
        } catch (_: Exception) {
            // La traversée racine peut elle-même échouer sur un arbre très cassé :
            // les nœuds déjà visités ont été collectés — propriété conservée.
        }
    }

    /**
     * La plage du JETON sélecteur d'un envoi de message (fin EXCLUE —
     * convention [TextRange]).
     *
     * Piège des envois CHAÎNÉS (mesuré sur le banc projet réel, 04/12/2026) :
     * le `sourceStart` d'un [MessageSend] démarre au RÉCEPTEUR — sur un
     * chaînage `a.m().m()`, il couvre TOUT le chaînage, et chercher le
     * sélecteur depuis là rend CHAQUE maillon sur la position du PREMIER
     * (plages dupliquées dans les usages et le renommage).
     * `nameSourcePosition` — le compact JDT « start shl 32 ou end » posé par
     * l'analyseur — porte la position EXACTE du nom : elle sert en premier.
     * Le repli borne la recherche du jeton à l'envoi seul (arbre bâti sans
     * position de nom — repli identique à l'ancien comportement pour les
     * envois simples).
     *
     * @param node l'envoi de message résolu.
     * @param source la source EXACTE ayant produit l'arbre.
     * @return la plage du sélecteur (fin exclue), ou null si la position
     *   manque ET que le jeton est introuvable dans l'envoi.
     */
    public fun rangeSelector(node: MessageSend, source: String): TextRange? {
        val compact = node.nameSourcePosition
        val start = (compact ushr 32).toInt()
        val end = compact.toInt()
        if (start > 0 && end >= start && end < source.length) return TextRange(start, end + 1)
        val name = runCatching { String(node.selector) }.getOrNull() ?: return null
        return rangeToken(node, source, name)
    }

    /**
     * Le repli de [rangeSelector] : le JETON identifiant cherché dans la
     * plage de l'envoi seul (première occurrence bornée identifiants).
     */
    private fun rangeToken(node: MessageSend, source: String, name: String): TextRange? {
        val bound = node.sourceEnd.coerceAtMost(source.length)
        val start = node.sourceStart
        if (start >= bound) return null
        val head = source.substring(start, bound)
        var i = 0
        while (i < head.length) {
            if (head[i].isJavaIdentifierStart() && head.regionMatches(i, name, 0, name.length)) {
                val after = i + name.length
                val boundBefore = i == 0 || !head[i - 1].isJavaIdentifierPart()
                val boundAfter = after >= head.length || !head[after].isJavaIdentifierPart()
                if (boundBefore && boundAfter) return TextRange(start + i, start + after)
            }
            i++
        }
        return null
    }

    /** Base des visiteurs résilients : chaque visite est protégée. */
    public abstract class VisitorResilient : ASTVisitor() {
        override fun visit(singleNameReference: SingleNameReference, scope: BlockScope?): Boolean = protected { visitReferenceSimple(singleNameReference, scope) }
        override fun visit(singleTypeReference: SingleTypeReference, scope: BlockScope?): Boolean = protected { visitReferenceType(singleTypeReference, scope) }
        override fun visit(qualifiedTypeReference: QualifiedTypeReference, scope: BlockScope?): Boolean = protected { visitReferenceType(qualifiedTypeReference, scope) }
        override fun visit(singleTypeReference: SingleTypeReference, scope: ClassScope?): Boolean = protected { visitReferenceType(singleTypeReference, null) }
        override fun visit(qualifiedNameReference: QualifiedNameReference, scope: BlockScope?): Boolean = protected { visitReferenceQualifiee(qualifiedNameReference, scope) }
        override fun visit(fieldReference: FieldReference, scope: BlockScope?): Boolean = protected { visitReferenceField(fieldReference, scope) }
        override fun visit(messageSend: MessageSend, scope: BlockScope?): Boolean = protected { visitSending(messageSend, scope) }
        override fun visit(allocation: AllocationExpression, scope: BlockScope?): Boolean = protected { visitAllocation(allocation, scope) }
        override fun visit(lambda: LambdaExpression, scope: BlockScope?): Boolean = protected { visitLambda(lambda, scope) }
        override fun visit(localDeclaration: LocalDeclaration, scope: BlockScope?): Boolean = protected { visitLocale(localDeclaration, scope) }
        override fun visit(fieldDeclaration: FieldDeclaration, scope: MethodScope?): Boolean = protected { visitField(fieldDeclaration, scope) }
        override fun visit(methodDeclaration: MethodDeclaration, scope: ClassScope?): Boolean = protected { visitMethod(methodDeclaration, scope) }
        override fun visit(constructorDeclaration: ConstructorDeclaration, scope: ClassScope?): Boolean = protected { visitConstructor(constructorDeclaration, scope) }
        override fun visit(typeDeclaration: TypeDeclaration, scope: ClassScope?): Boolean = protected { visitType(typeDeclaration, scope) }
        override fun visit(typeDeclaration: TypeDeclaration, scope: CompilationUnitScope?): Boolean = protected { visitType(typeDeclaration, null) }
        override fun visit(argument: Argument, scope: BlockScope?): Boolean = protected { visitArgument(argument, scope) }
        override fun visit(importReference: ImportReference, scope: CompilationUnitScope?): Boolean = protected { visitImport(importReference, scope) }
        override fun visit(assignment: Assignment, scope: BlockScope?): Boolean = protected { visitAssignment(assignment, scope) }
        override fun visit(compoundAssignment: CompoundAssignment, scope: BlockScope?): Boolean = protected { visitAssignmentComposee(compoundAssignment, scope) }
        override fun visit(returnStatement: ReturnStatement, scope: BlockScope?): Boolean = protected { visitResult(returnStatement, scope) }
        override fun visit(conditionalExpression: ConditionalExpression, scope: BlockScope?): Boolean = protected { visitConditional(conditionalExpression, scope) }
        override fun visit(postfixExpression: PostfixExpression, scope: BlockScope?): Boolean = protected { visitPostfixe(postfixExpression, scope) }
        override fun visit(prefixExpression: PrefixExpression, scope: BlockScope?): Boolean = protected { visitPrefix(prefixExpression, scope) }
        override fun visit(equalExpression: EqualExpression, scope: BlockScope?): Boolean = protected { visitEquality(equalExpression, scope) }
        override fun visit(binaryExpression: BinaryExpression, scope: BlockScope?): Boolean = protected { visitBinary(binaryExpression, scope) }
        override fun visit(castExpression: CastExpression, scope: BlockScope?): Boolean = protected { visitCast(castExpression, scope) }
        override fun endVisit(methodDeclaration: MethodDeclaration, scope: ClassScope?): Unit = protectedUnit { endMethod(methodDeclaration, scope) }
        override fun endVisit(constructorDeclaration: ConstructorDeclaration, scope: ClassScope?): Unit = protectedUnit { endConstructor(constructorDeclaration, scope) }

        private fun protected(body: () -> Boolean): Boolean = try {
            body()
        } catch (_: Exception) {
            false // nœud fautif : ne pas descendre
        }

        private fun protectedUnit(body: () -> Unit) {
            try {
                body()
            } catch (_: Exception) {
                // idem
            }
        }

        // --- points d'extension (tout retourne « descendre » par défaut) ---
        public open fun visitReferenceSimple(node: SingleNameReference, scope: BlockScope?): Boolean = true
        public open fun visitReferenceType(node: org.eclipse.jdt.internal.compiler.ast.TypeReference, scope: BlockScope?): Boolean = true
        public open fun visitReferenceQualifiee(node: QualifiedNameReference, scope: BlockScope?): Boolean = true
        public open fun visitReferenceField(node: FieldReference, scope: BlockScope?): Boolean = true
        public open fun visitSending(node: MessageSend, scope: BlockScope?): Boolean = true
        public open fun visitAllocation(node: AllocationExpression, scope: BlockScope?): Boolean = true
        public open fun visitLambda(node: LambdaExpression, scope: BlockScope?): Boolean = true
        public open fun visitLocale(node: LocalDeclaration, scope: BlockScope?): Boolean = true
        public open fun visitField(node: FieldDeclaration, scope: MethodScope?): Boolean = true
        public open fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean = true
        public open fun visitConstructor(node: ConstructorDeclaration, scope: ClassScope?): Boolean = true
        public open fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean = true
        public open fun visitArgument(node: Argument, scope: BlockScope?): Boolean = true
        public open fun visitImport(node: ImportReference, scope: CompilationUnitScope?): Boolean = true

        // --- écritures composées (V-E, G-026 — ADR 0028 (b)) ---
        // La hiérarchie ecj : Assignment (x = y) est la SUPERCLASSE de
        // CompoundAssignment (x += y), elle-même mère de PostfixExpression
        // (x++) et PrefixExpression (++x). Le répartiteur statique d'ecj
        // (surcharges visit) route chaque nœud vers SA signature : un
        // override de visit(Assignment) ne voit JAMAIS les composées ni les
        // incréments — d'où ces trois ponts dédiés.
        public open fun visitAssignmentComposee(node: CompoundAssignment, scope: BlockScope?): Boolean = true
        public open fun visitPostfixe(node: PostfixExpression, scope: BlockScope?): Boolean = true
        public open fun visitPrefix(node: PrefixExpression, scope: BlockScope?): Boolean = true

        // --- affectations simples, retours et ternaires (V-C3 — ADR 0026 (a)) ---
        // Même discipline de routage : ces ponts exposent les nœuds
        // porteurs de TYPE ATTENDU à la sonde de complétion (affectation
        // `x = |`, `return |`, ternaire `c ? | : x`).
        public open fun visitAssignment(node: Assignment, scope: BlockScope?): Boolean = true
        public open fun visitResult(node: ReturnStatement, scope: BlockScope?): Boolean = true
        public open fun visitConditional(node: ConditionalExpression, scope: BlockScope?): Boolean = true

        // --- égalités et binaires (V-C1 — ADR 0023 : inspections pilotes) ---
        // NOTE de routage : EqualExpression ÉTEND BinaryExpression — le
        // répartiteur statique d'ecj route `==`/`!=` vers visit(EqualExpression)
        // et les autres opérateurs vers visit(BinaryExpression) : les deux
        // ponts sont disjoints (même discipline que Assignment/CompoundAssignment).
        public open fun visitEquality(node: EqualExpression, scope: BlockScope?): Boolean = true
        public open fun visitBinary(node: BinaryExpression, scope: BlockScope?): Boolean = true
        public open fun visitCast(node: CastExpression, scope: BlockScope?): Boolean = true
        public open fun endMethod(node: MethodDeclaration, scope: ClassScope?): Unit {}
        public open fun endConstructor(node: ConstructorDeclaration, scope: ClassScope?): Unit {}
    }

    /** Traduction lisible et sûre d'un type résolu. */
    internal fun readable(type: TypeBinding?): String? = try {
        type?.readableName()?.let(::String)
    } catch (_: Exception) {
        null
    }

    /** Texte de hover d'une référence nommée (locale, paramètre, champ ou type). */
    private fun textReference(name: String, binding: org.eclipse.jdt.internal.compiler.lookup.Binding?): String? {
        return when (binding) {
            is LocalVariableBinding -> {
                val type = readable(binding.type) ?: return null
                "$type $name"
            }

            is FieldBinding -> {
                val type = readable(binding.type) ?: return null
                "$type $name"
            }

            is VariableBinding -> {
                val type = readable(binding.type) ?: return null
                "$type $name"
            }

            is ReferenceBinding -> readable(binding)
            is MethodBinding -> null
            else -> null
        }
    }

    /** Collecteur de hover : retient le candidat le plus profond couvrant l'offset. */
    private class HoverCollector(private val offset: Int) : VisitorResilient() {
        var best: String? = null
        private var depthBest = -1

        override fun visitReferenceSimple(node: SingleNameReference, scope: BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, textReference(String(node.token), node.binding), DEPTH_NAME)
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, readable(node.resolvedType), DEPTH_NAME)
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, textReference(String(node.token), node.binding), DEPTH_NAME)
            return true
        }

        override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
            val binding = node.binding
            val text = if (binding is MethodBinding) {
                val result = readable(binding.returnType) ?: "?"
                val params = (binding.parameters ?: emptyArray()).joinToString(", ") { readable(it) ?: "?" }
                "$result ${String(node.selector)}($params)"
            } else {
                readable(node.resolvedType)
            }
            considerer(node.sourceStart, node.sourceEnd, text, DEPTH_CALL)
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: BlockScope?): Boolean {
            val binding = node.binding
            val text = if (binding is MethodBinding) {
                val params = (binding.parameters ?: emptyArray()).joinToString(", ") { readable(it) ?: "?" }
                "new ${readable(binding.declaringClass) ?: "?"}($params)"
            } else {
                readable(node.resolvedType)
            }
            considerer(node.sourceStart, node.sourceEnd, text, DEPTH_CALL)
            return true
        }

        override fun visitLocale(node: LocalDeclaration, scope: BlockScope?): Boolean {
            val type = readable(node.type?.resolvedType)
                ?: readable((node.binding as? VariableBinding)?.type)
            if (type != null) {
                considerer(node.sourceStart, node.sourceEnd, "$type ${String(node.name)}", DEPTH_NAME)
            }
            return true
        }

        // Déclarations (étage N3 — fiche 020 : le hover sert aussi le NOM
        // d'une méthode, d'un champ ou d'un type DÉCLARÉ, pas seulement les
        // références). Priorité la plus basse : une référence ou un appel
        // plus serré couvrant le caret gagne toujours.
        override fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean {
            val binding = node.binding
            val text = if (binding != null) {
                val result = readable(binding.returnType) ?: "?"
                val params = (binding.parameters ?: emptyArray()).joinToString(", ") { readable(it) ?: "?" }
                "$result ${String(node.selector)}($params)"
            } else {
                null
            }
            considerer(node.sourceStart, node.declarationSourceEnd, text, DEPTH_DECLARATION)
            return true
        }

        override fun visitField(node: FieldDeclaration, scope: MethodScope?): Boolean {
            val type = readable(node.binding?.type) ?: readable(node.type?.resolvedType)
            considerer(node.sourceStart, node.declarationSourceEnd, type?.let { "$it ${String(node.name)}" }, DEPTH_DECLARATION)
            return true
        }

        override fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean {
            considerer(node.sourceStart, node.declarationSourceEnd, readable(node.binding), DEPTH_DECLARATION)
            return true
        }

        private fun considerer(start: Int, end: Int, text: String?, depth: Int) {
            if (text == null) return
            if (offset < start || offset > end) return
            if (depth < depthBest) return
            best = text
            depthBest = depth
        }

        companion object {
            const val DEPTH_NAME = 2
            const val DEPTH_CALL = 1
            const val DEPTH_DECLARATION = 0
        }
    }

    /** Un appel de méthode repéré, avec sa plage d'arguments. */
    private class CallEnveloppant(
        val start: Int,
        val end: Int,
        val arguments: List<Pair<Int, Int>>,
        val binding: MethodBinding?,
        val selector: String,
    ) {
        fun contains(offset: Int): Boolean = offset in start..end

        /**
         * Construit l'aide au caret : le paramètre ACTIF est l'index de
         * l'argument en cours de saisie — le nombre d'arguments COMPLETS
         * situés avant le caret (un argument est complet quand il FINIT
         * avant le caret) ; borné au nombre de paramètres de la signature.
         */
        fun aide(caret: Int): AideSignature {
            val candidates = mutableListOf<CandidateSignature>()
            if (binding != null) {
                val label = buildString {
                    append(readable(binding.returnType) ?: "?")
                    append(' ')
                    append(selector)
                    append('(')
                    append((binding.parameters ?: emptyArray()).joinToString(", ") { readable(it) ?: "?" })
                    append(')')
                }
                val names = binding.parameterNames.map { String(it) }
                candidates.add(CandidateSignature(label, names))
            }
            val nbParameters = binding?.parameters?.size ?: arguments.size
            val active = arguments.count { (_, end) -> end < caret }.coerceAtMost(nbParameters)
            return AideSignature(
                signatures = candidates,
                signatureActive = 0,
                parameterActive = active,
            )
        }
    }

    /** Collecteur des appels (plage récepeur→parenthèse fermante + arguments). */
    private class CallsCollector : VisitorResilient() {
        val calls = mutableListOf<CallEnveloppant>()

        override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
            val arguments = node.arguments ?: emptyArray()
            val ranges = arguments.map { it.sourceStart to it.sourceEnd }
            calls.add(
                CallEnveloppant(
                    start = node.sourceStart,
                    end = node.sourceEnd,
                    arguments = ranges,
                    binding = node.binding,
                    selector = String(node.selector),
                ),
            )
            return true
        }
    }

    /** Candidat de complétion de membres : expression qualifiée finissant au caret. */
    private class TargetMembers(val start: Int, val end: Int, val typeReceiver: TypeBinding?)

    /** Collecteur des expressions qualifiées pour la complétion de membres. */
    private class MembersCollector(private val caret: Int) : VisitorResilient() {
        val candidates = mutableListOf<TargetMembers>()

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, typeReceiverOf(node))
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.actualReceiverType)
            return true
        }

        override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.actualReceiverType)
            return true
        }

        /**
         * Type du RÉCEPTEUR d'une référence qualifiée `recepteur.prefixe` :
         * pour la forme à deux fragments (le cas de la complétion de
         * membres), le binding du PREMIER fragment est le récepteur —
         * `actualReceiverType` reste sur le type ENGLOBANT quand le dernier
         * fragment ne résout pas (frappe en cours), il est donc inutilisable.
         */
        private fun typeReceiverOf(node: QualifiedNameReference): TypeBinding? {
            val fragments = node.tokens?.size ?: 0
            if (fragments == 2) {
                (node.binding as? VariableBinding)?.let { return it.type }
            }
            return node.actualReceiverType
        }

        private fun considerer(start: Int, end: Int, type: TypeBinding?) {
            if (caret < start || caret > end + 1) return
            candidates.add(TargetMembers(start, end, type))
        }
    }

    /** Inventaire du fichier pour la complétion instantanée (fiche 028). */
    private class InventoryCollector(
        private val caret: Int,
        private val evaluator: (TypeBinding?) -> Int,
    ) : VisitorResilient() {
        val items = mutableListOf<ItemCompletion>()
        private val stackMethods = ArrayDeque<RangeMethod>()

        override fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean {
            items.add(ItemCompletion(String(node.name), NatureItem.CLASSE))
            return true
        }

        override fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean {
            val result = try {
                node.binding?.returnType
            } catch (_: Exception) {
                null
            }
            items.add(ItemCompletion(String(node.selector), NatureItem.METHOD, compatibility = evaluator(result)))
            val bodyStart = node.bodyStart
            val bodyEnd = node.bodyEnd
            if (bodyStart >= 0 && bodyEnd >= 0) {
                stackMethods.addLast(RangeMethod(bodyStart, bodyEnd))
            }
            // Paramètres : uniquement ceux de la méthode ENGLOBANT le caret
            // (contrat fiche 028 — portée = méthode englobante). La borne de
            // FIN est la fin de DÉCLARATION (le sourceEnd d'ecj s'arrête à
            // l'en-tête, le corps est couvert par declarationSourceEnd).
            if (node.sourceStart >= 0 && node.declarationSourceEnd >= 0 &&
                caret in node.sourceStart..node.declarationSourceEnd
            ) {
                for (argument in node.arguments ?: emptyArray()) {
                    val typeArgument = try {
                        argument.binding?.type
                    } catch (_: Exception) {
                        null
                    }
                    items.add(ItemCompletion(String(argument.name), NatureItem.PARAMETER, compatibility = evaluator(typeArgument)))
                }
            }
            return true
        }

        override fun endMethod(node: MethodDeclaration, scope: ClassScope?) {
            if (stackMethods.isNotEmpty()) stackMethods.removeLast()
        }

        override fun visitField(node: FieldDeclaration, scope: MethodScope?): Boolean {
            val type = try {
                node.binding?.type
            } catch (_: Exception) {
                null
            }
            items.add(ItemCompletion(String(node.name), NatureItem.FIELD, compatibility = evaluator(type)))
            return true
        }

        override fun visitLocale(node: LocalDeclaration, scope: BlockScope?): Boolean {
            // Les locales ne comptent que pour la méthode ENGLOBANTE du caret.
            val englobante = stackMethods.lastOrNull { it.contains(caret) }
            if (englobante != null) {
                val type = try {
                    node.binding?.type
                } catch (_: Exception) {
                    null
                }
                items.add(ItemCompletion(String(node.name), NatureItem.VARIABLE, compatibility = evaluator(type)))
            }
            return true
        }
    }

    /** Plage de corps de méthode pour l'attribution des locales. */
    private class RangeMethod(private val start: Int, private val end: Int) {
        fun contains(offset: Int): Boolean = offset in start..end
    }
}
