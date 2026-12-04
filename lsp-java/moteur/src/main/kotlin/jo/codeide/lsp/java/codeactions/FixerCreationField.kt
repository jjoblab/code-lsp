package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.ASTNode
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * CRÉATION DE CHAMP SUR UndefinedField (vague V-D TRANCHE 3, ADR 0027 —
 * « création de champ sur UndefinedField ») : un champ non résolu en
 * position de CHAMP (`this.foo = …`, `x.foo` où le type de `x` est
 * SOURCE) reçoit sa déclaration `private Type foo = <défaut>;` en tête
 * des membres du type DÉCLARANT — qui peut vivre dans un AUTRE fichier
 * (miroir de la référence : Create Field).
 *
 * Le TYPE est inféré de l'AFFECTATION quand la référence en est la
 * CIBLE (`this.foo = expr` → le type RÉSOLU de `expr` — bindings, pas
 * littéral reniflé) ; sinon `Object` (repli générique honnête). La
 * VALEUR par défaut est compilable (`false`/`0`/`null` — jamais un champ
 * non initialisé).
 *
 * **Refus honnêtes (R1)** : récepteur de type BINAIRE (la déclaration
 * devrait naître dans android.jar ou un jar — pas dans les sources),
 * récepteur non résolu, type déclarant introuvable. L'action voyage
 * DIFFÉRÉE (ADR 0027 (f)) : la liste ne porte que clé + position, les
 * éditions — possiblement dans un AUTRE fichier — se calculent au
 * resolve (la forme multi-fichiers du WorkspaceEdit appartient au
 * client, ADR 0014).
 *
 * L'ID ecj d'UndefinedField (« The field T.foo is undefined », sonde du
 * jar — fiche 065) : 33554502.
 */
internal object FixerCreationField {

    /** L'ID ecj d'UndefinedField. */
    private const val ID_UNDEFINED_FIELD: Long = 33554502L

    /** La clé différée du générateur. */
    internal const val KEY_CREATE_FIELD: String = "quickfix.creerChamp"

    /**
     * L'action « Créer le champ » d'un diagnostic UndefinedField (servie
     * à la LISTE — différée, clé + position ; les refus se paient au
     * resolve, rien d'eager).
     *
     * @param diagnostic le diagnostic UndefinedField RÉEL du moteur.
     * @return l'action, ou null (autre famille).
     */
    internal fun action(diagnostic: Diagnostic): ActionCode? {
        if (diagnostic.code?.removePrefix("ecj:")?.toLongOrNull() != ID_UNDEFINED_FIELD) return null
        val endName = diagnostic.range.endOffset
        val startName = diagnostic.range.startOffset
        if (endName <= startName) return null
        val name = diagnostic.arguments.firstOrNull() ?: ""
        return ActionCode(
            kind = "quickfix.create.field",
            title = if (name.isEmpty()) "Créer le champ" else "Créer le champ « $name »",
            commande = ModCommande.Differee(KEY_CREATE_FIELD, listOf(startName.toString())),
            diagnostic = diagnostic,
        )
    }

    /**
     * Les éditions de la création (servies au RESOLVE) : la déclaration
     * insérée en tête des membres du type DÉCLARANT — dans SON fichier
     * (le récepteur peut mener hors de l'unité courante ; `this.foo` et
     * `x.foo` avec x du type ENGLOBANT restent dans le fichier courant,
     * sur la source DONNÉE — l'overlay tampon).
     *
     * @param arbre l'arbre RÉSOLU de l'unité courante.
     * @param source la source Java complète de l'unité courante.
     * @param cheminCourant le chemin DISQUE de l'unité courante.
     * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
     * @param localiser localise le fichier source d'un FQN.
     * @param debutNom le début du jeton du champ non résolu.
     * @return les éditions par fichier, ou null (refus honnête).
     */
    internal fun edits(
        tree: CompilationUnitDeclaration?,
        source: String,
        pathCurrent: String,
        resolve: (String, String) -> CompilationUnitDeclaration?,
        locate: (String) -> Path?,
        startName: Int,
    ): Map<String, List<EditText>>? {
        val collector = ReferenceField(startName)
        ReadAst.traverseResilient(tree ?: return null, collector)
        val reference = collector.reference ?: return null
        val name = reference.name ?: return null

        // Le type DÉCLARANT : le type du RÉCEPTEUR (this → le type
        // englobant ; x → le type résolu de x ; X.foo statique → X).
        val fqnDeclaring = reference.fqnReceiver() ?: return null

        // Le type déclarant vit-il dans l'UNITÉ COURANTE (overlay) ? Le
        // collecteur ne voit que les types DÉCLARÉS de cet arbre.
        val typeCurrent = TypeOfFqn(fqnDeclaring)
        ReadAst.traverseResilient(tree, typeCurrent)
        val typeLocal = typeCurrent.found
        val (fileTarget, textTarget, treeTarget, typeDecl) = if (typeLocal != null) {
            Quadruplet(pathCurrent, source, tree, typeLocal)
        } else {
            val file = locate(fqnDeclaring)?.toString() ?: return null
            val text = try {
                Path.of(file).readText()
            } catch (_: Exception) {
                return null
            }
            val treeFile = runCatching { resolve(file, text) }.getOrNull() ?: return null
            val collectorRemote = TypeOfFqn(fqnDeclaring)
            ReadAst.traverseResilient(treeFile, collectorRemote)
            val type = collectorRemote.found ?: return null
            Quadruplet(file, text, treeFile, type)
        }

        // Le TYPE inféré : la valeur affectée à la référence, sinon Object.
        val type = reference.typeAssigned() ?: "java.lang.Object"
        val value = valuePerDefaut(type)

        // La VISIBILITÉ (mesuré au banc : `private` depuis un AUTRE type ne
        // compile pas — « The field T.f is not visible ») : privé dans le
        // type de l'UNITÉ COURANTE ; sinon package (même paquet) ou public
        // (paquet différent) — miroir du Create Field de la référence.
        val modifier = if (typeLocal != null) {
            "private"
        } else {
            val pkgCurrent = namePkg(tree)
            val pkgTarget = namePkg(treeTarget)
            if (pkgCurrent == pkgTarget) "" else "public"
        }

        // L'ANCRE : début de ligne du PREMIER MEMBRE RÉEL (le constructeur
        // par défaut synthétique ne compte jamais — mesuré V-D2) ; corps
        // vide : juste après l'accolade ouvrante, ligne propre.
        val ancre = ancreMember(treeTarget, typeDecl, textTarget) ?: return null
        val indentation = indentationOf(ancre, textTarget)
        val declaration = StringBuilder(indentation).apply {
            if (modifier.isNotEmpty()) {
                append(modifier)
                append(' ')
            }
            append(type)
            append(' ')
            append(name)
            append(" = ")
            append(value)
            append(";\n")
        }.toString()
        return mapOf(fileTarget to listOf(EditText(ancre, 0, declaration)))
    }

    /** Le nom du PAQUET d'une unité (chaîne vide pour le défaut). */
    private fun namePkg(tree: CompilationUnitDeclaration): String = runCatching {
        tree.currentPackage?.tokens?.joinToString(".") { String(it) } ?: ""
    }.getOrDefault("")

    /** Un quadruplet interne (Kotlin n'en a pas de standard). */
    private data class Quadruplet<A, B, C, D>(val first: A, val second: B, val third: C, val quatrieme: D)

    // ------------------------------------------------------------------ //
    // La référence au champ non résolu
    // ------------------------------------------------------------------ //

    /**
     * La référence de champ couvrant l'offset : `this.foo` (FieldReference),
     * `x.foo` (FieldReference ou QualifiedNameReference — le DERNIER
     * segment porte le champ, le premier le récepteur, convention ecj).
     */
    private class ReferenceField(private val offset: Int) : ReadAst.VisitorResilient() {
        var reference: Info? = null
        private val assignments = HashMap<IntRange, Expression>()

        override fun visitAssignment(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            runCatching {
                val target = node.lhs
                val value = node.expression
                if (target != null && value != null) {
                    assignments[target.sourceStart..target.sourceEnd] = value
                }
            }
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val tokenStart = runCatching { node.sourceStart }.getOrDefault(-1)
            val tokenEnd = runCatching { node.sourceEnd }.getOrDefault(-1)
            if (tokenStart < 0 || tokenEnd < tokenStart) return true
            if (offset < tokenStart || offset > tokenEnd) return true
            if (reference == null) {
                reference = Info(
                    name = runCatching { String(node.token) }.getOrNull(),
                    nodeStart = tokenStart,
                    nodeEnd = tokenEnd,
                    receiverType = { runCatching { node.receiver?.resolvedType }.getOrNull() },
                    bindingReceiver = null,
                    assignments = assignments,
                )
            }
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val positions = runCatching { node.sourcePositions }.getOrNull() ?: return true
            if (positions.isEmpty()) return true
            val pLast = positions.last()
            val tokenStart = (pLast ushr 32).toInt()
            val tokenEnd = pLast.toInt()
            if (offset < tokenStart || offset > tokenEnd) return true
            if (reference == null) {
                reference = Info(
                    name = runCatching { node.tokens?.lastOrNull()?.let { String(it) } }.getOrNull(),
                    nodeStart = node.sourceStart,
                    nodeEnd = node.sourceEnd,
                    receiverType = { null },
                    bindingReceiver = runCatching { node.binding }.getOrNull(),
                    assignments = assignments,
                )
            }
            return true
        }
    }

    /** Les informations de la référence retenue. */
    private class Info(
        val name: String?,
        private val nodeStart: Int,
        private val nodeEnd: Int,
        /** Le type résolu du récepteur (FieldReference — `this.foo`, `x.foo`). */
        private val receiverType: () -> TypeBinding?,
        /** Le binding du récepteur (QualifiedNameReference — segment 0). */
        private val bindingReceiver: org.eclipse.jdt.internal.compiler.lookup.Binding?,
        private val assignments: Map<IntRange, Expression>,
    ) {
        /** Le FQN du type du RÉCEPTEUR (le type déclarant du champ à créer). */
        fun fqnReceiver(): String? = runCatching {
            receiverType()?.let { fqnOfType(it) } ?: when (val b = bindingReceiver) {
                is LocalVariableBinding -> fqnOfType(b.type)
                is FieldBinding -> fqnOfType(b.type)
                is ReferenceBinding -> fqnOfType(b)
                else -> null
            }
        }.getOrNull()

        /** Le type RÉSOLU de la valeur affectée à la référence (bindings). */
        fun typeAssigned(): String? {
            val expression = assignments[nodeStart..nodeEnd]
                ?: assignments.entries.firstOrNull { it.key.first <= nodeStart && it.key.last >= nodeEnd }?.value
                ?: return null
            return runCatching {
                expression.resolvedType?.readableName()?.let { String(it) }
            }.getOrNull()
        }
    }

    /** Le FQN source d'un TypeBinding. */
    private fun fqnOfType(type: TypeBinding): String? = runCatching {
        (type as? ReferenceBinding)?.compoundName?.joinToString(".") { String(it) }
    }.getOrNull()

    // ------------------------------------------------------------------ //
    // Outils
    // ------------------------------------------------------------------ //

    /** La valeur par défaut compilable d'un type (miroir V-A). */
    private fun valuePerDefaut(type: String): String = when (type) {
        "boolean" -> "false"
        "byte", "short", "int", "long", "char", "float", "double" -> "0"
        else -> "null"
    }

    /** L'indentation de la ligne portant l'offset. */
    private fun indentationOf(offset: Int, text: String): String {
        var start = offset
        while (start > 0 && text[start - 1] != '\n') start--
        var end = start
        while (end < text.length && (text[end] == ' ' || text[end] == '\t')) end++
        return text.substring(start, end)
    }

    /**
     * L'ancre d'insertion des membres (miroir tranche 1/2) : DÉBUT DE
     * LIGNE du premier membre RÉEL (champ ou méthode — le constructeur
     * PAR DÉFAUT synthétique ne compte JAMAIS, filtre
     * `declarationSourceStart >= bodyStart`).
     */
    private fun ancreMember(tree: CompilationUnitDeclaration, type: TypeDeclaration, text: String): Int? {
        val collector = MembersOfType(type)
        ReadAst.traverseResilient(tree, collector)
        val bodyStart = runCatching { type.bodyStart }.getOrDefault(-1)
        val members = collector.members.filter {
            bodyStart < 0 || startDeclaration(it) >= bodyStart
        }
        val first = members.minByOrNull { startDeclaration(it) }
        if (first != null) {
            var start = startDeclaration(first)
            if (start < 0) return null
            while (start > 0 && text[start - 1] != '\n') start--
            return start
        }
        // Corps vide : juste après l'accolade ouvrante, ligne propre.
        val endLine = text.indexOf('\n', runCatching { type.bodyStart }.getOrDefault(text.length))
        return if (endLine < 0) text.length else endLine + 1
    }

    /** Le début de DÉCLARATION d'un nœud (bornes complètes quand elles existent). */
    private fun startDeclaration(n: ASTNode): Int = runCatching {
        when (n) {
            is FieldDeclaration -> n.declarationSourceStart
            is org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration -> n.declarationSourceStart
            is TypeDeclaration -> n.declarationSourceStart
            else -> n.sourceStart
        }
    }.getOrDefault(-1)

    /** Les membres DÉCLARÉS d'un type (champs et méthodes). */
    private class MembersOfType(private val target: TypeDeclaration) : ReadAst.VisitorResilient() {
        val members = ArrayList<ASTNode>()

        override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            if (coversMember(target, node)) members.add(node)
            return true
        }

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (coversMember(target, node)) members.add(node)
            return true
        }

        private fun coversMember(large: ASTNode, small: ASTNode): Boolean {
            if (large === small) return false
            // bornes STRICTES (ASTNode) : le type couvre le membre déclaré.
            val gd = runCatching { large.sourceStart }.getOrDefault(-1)
            val gf = runCatching { large.sourceEnd }.getOrDefault(-1)
            val pd = runCatching { small.sourceStart }.getOrDefault(-1)
            val pf = runCatching { small.sourceEnd }.getOrDefault(-1)
            return gd >= 0 && gf >= gd && gd <= pd && gf >= pf
        }
    }

    /** Le type DÉCLARÉ portant un FQN dans l'unité. */
    private class TypeOfFqn(private val fqn: String) : ReadAst.VisitorResilient() {
        var found: TypeDeclaration? = null

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (found != null) return true
            val b = runCatching { node.binding as? ReferenceBinding }.getOrNull()
            val fqnLocal = runCatching { b?.compoundName?.joinToString(".") { String(it) } }.getOrNull()
            if (fqnLocal == fqn) found = node
            return true
        }
    }
}
