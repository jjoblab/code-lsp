package jo.codeide.lsp.java.inspections

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.inspections.BaseApiAndroid.nameInternalOf
import jo.codeide.lsp.java.inspections.BaseApiAndroid.levelField
import jo.codeide.lsp.java.inspections.BaseApiAndroid.sinceClass
import jo.codeide.lsp.java.inspections.BaseApiAndroid.sinceMethod
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.ASTNode
import org.eclipse.jdt.internal.compiler.ast.Block
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.IfStatement
import org.eclipse.jdt.internal.compiler.ast.MemberValuePair
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.Statement
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding

/** La provenance des diagnostics LINT (ADR 0024 — distincte des inspections). */
public const val SOURCE_LINT: String = "lint"

/**
 * Les contrôles Android LINT à valeur Java, mono-fichier (vague V-C2 —
 * ADR 0024, écart G-011) : des [InspectionMoteur] spécialisés, sévérité
 * LSP Warning par défaut (règle ADR 0023/0024 : un contrôle lint ne
 * remplace pas ecj — NewApi signale du code VALIDE pour la compilation
 * mais invalide à l'exécution sur minSdk), suppression `@SuppressLint`.
 *
 * Garde commune (miroir de la référence) : sur une unité portant une
 * ERREUR de résolution, la passe lint est muette — les liaisons ne sont
 * pas fiables, jamais de signal fallacieux.
 */

// ------------------------------------------------------------------ //
// NewApi + InlinedApi + ObsoleteSdkInt — le détecteur de niveaux d'API
// ------------------------------------------------------------------ //

/**
 * **NewApi** : appel d'une méthode/champ/classe du SDK dont le niveau
 * `since` dépasse le minSdk du module — avec les ÉCHAPPATOIRES de la
 * référence : `@RequiresApi(n)`/`@TargetApi(n)` sur la méthode ou classe
 * englobante (n ≥ since), et GARDE `Build.VERSION.SDK_INT >= n` encadrant
 * l'accès dans la méthode (n ≥ since, intra-méthode). **InlinedApi** :
 * champ marqué `inlined` au-delà du minSdk (constante inlinée à la
 * construction — signal faible). **ObsoleteSdkInt** : comparaison
 * `SDK_INT < minSdk` (branche morte par construction).
 */
public object ControlNewApi : InspectionEngine {
    override val id: String = "NewApi"
    override val label: String = "API requise plus récente que le minSdk"
    override val groupe: String = "Correctitude Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING
    override val provenance: String get() = SOURCE_LINT

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val minSdk = context.minSdk ?: return
        if (context.errorsEcj.isNotEmpty()) return // garde de la référence
        val tree = context.tree ?: return
        // Pré-passe : les @RequiresApi/@TargetApi posés par déclaration
        // (méthodes et types) — l'échappatoire la plus courante.
        val requirements = mutableMapOf<TextRange, Int>()
        val collectorAnnotations = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                levelRequisOf(node.annotations)?.let { requirements[TextRange(node.declarationSourceStart, node.declarationSourceEnd + 1)] = it }
                return true
            }

            override fun visitType(node: org.eclipse.jdt.internal.compiler.ast.TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                levelRequisOf(node.annotations)?.let { requirements[TextRange(node.declarationSourceStart, node.declarationSourceEnd + 1)] = it }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collectorAnnotations)

        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                if (node.statements != null) {
                    walk(node.statements!!.toList(), minSdk, requirements, reporter)
                }
                return true
            }

            override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                if (node.statements != null) {
                    walk(node.statements!!.toList(), minSdk, requirements, reporter)
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, visitor)
    }

    /** Marche les instructions en pistant les gardes SDK_INT englobantes. */
    private fun walk(instructions: List<Statement>, minSdk: Int, requirements: Map<TextRange, Int>, reporter: ReporterInspection) {
        for (instruction in instructions) {
            walk(instruction, minSdk, requirements, emptyList(), reporter)
        }
    }

    private fun walk(instruction: Statement, minSdk: Int, requirements: Map<TextRange, Int>, guards: List<Pair<TextRange, Int>>, reporter: ReporterInspection) {
        val newGuards = guards + guardSdkIntOf(instruction, minSdk, reporter)
        when (instruction) {
            is MessageSend -> examiner(instruction, minSdk, requirements, newGuards, reporter)
            is org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference -> examinerField(instruction, minSdk, requirements, newGuards, reporter)
            is Block -> instruction.statements?.forEach { walk(it, minSdk, requirements, newGuards, reporter) }
            is IfStatement -> {
                instruction.thenStatement?.let { walk(it, minSdk, requirements, newGuards, reporter) }
                instruction.elseStatement?.let { walk(it, minSdk, requirements, newGuards, reporter) }
            }
            is org.eclipse.jdt.internal.compiler.ast.ForStatement -> instruction.action?.let { walk(it, minSdk, requirements, newGuards, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.WhileStatement -> instruction.action?.let { walk(it, minSdk, requirements, newGuards, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.DoStatement -> instruction.action?.let { walk(it, minSdk, requirements, newGuards, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.TryStatement -> {
                val trial = instruction
                trial.tryBlock?.statements?.forEach { walk(it, minSdk, requirements, newGuards, reporter) }
                trial.finallyBlock?.statements?.forEach { walk(it, minSdk, requirements, newGuards, reporter) }
                for (bloc in trial.catchBlocks ?: emptyArray()) {
                    bloc.statements?.forEach { walk(it, minSdk, requirements, newGuards, reporter) }
                }
            }
            is org.eclipse.jdt.internal.compiler.ast.SynchronizedStatement -> {
                instruction.block?.statements?.forEach { walk(it, minSdk, requirements, newGuards, reporter) }
            }
            is org.eclipse.jdt.internal.compiler.ast.LabeledStatement -> instruction.statement?.let { walk(it, minSdk, requirements, newGuards, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.ReturnStatement -> {
                (instruction.expression as? MessageSend)?.let { examiner(it, minSdk, requirements, newGuards, reporter) }
                (instruction.expression as? org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference)?.let {
                    examinerField(it, minSdk, requirements, newGuards, reporter)
                }
            }
            is org.eclipse.jdt.internal.compiler.ast.Expression -> {
                // instruction-expression nue : un appel jeté ou une
                // référence de champ (p. ex. une constante lue pour rien).
                (instruction as? MessageSend)?.let { examiner(it, minSdk, requirements, newGuards, reporter) }
                (instruction as? org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference)?.let {
                    examinerField(it, minSdk, requirements, newGuards, reporter)
                }
            }
            else -> {}
        }
    }

    /** La garde `SDK_INT >= n` (ou `> n-1`) d'une instruction if — sinon null ; + ObsoleteSdkInt. */
    private fun guardSdkIntOf(instruction: Statement, minSdk: Int, reporter: ReporterInspection): List<Pair<TextRange, Int>> {
        if (instruction !is IfStatement) return emptyList()
        val condition = instruction.condition
        val bitsOperator = (condition as? org.eclipse.jdt.internal.compiler.ast.BinaryExpression)?.bits ?: return emptyList()
        val operator = (bitsOperator and 0x1F00) ushr 8
        if (operator != org.eclipse.jdt.internal.compiler.ast.OperatorIds.GREATER_EQUAL &&
            operator != org.eclipse.jdt.internal.compiler.ast.OperatorIds.GREATER &&
            operator != org.eclipse.jdt.internal.compiler.ast.OperatorIds.LESS &&
            operator != org.eclipse.jdt.internal.compiler.ast.OperatorIds.LESS_EQUAL
        ) {
            return emptyList()
        }
        val binary = condition as org.eclipse.jdt.internal.compiler.ast.BinaryExpression
        val coteVersion = listOf(binary.left, binary.right).firstOrNull { isFieldSdkInt(it) } ?: return emptyList()
        val coteNombre = listOf(binary.left, binary.right).firstOrNull { it != coteVersion && it is org.eclipse.jdt.internal.compiler.ast.IntLiteral } ?: return emptyList()
        val nombre = runCatching { String((coteNombre as org.eclipse.jdt.internal.compiler.ast.IntLiteral).source()).toInt() }.getOrNull() ?: return emptyList()
        val range = TextRange(instruction.sourceStart, (instruction.thenStatement?.sourceEnd ?: instruction.sourceEnd) + 1)
        return when (operator) {
            org.eclipse.jdt.internal.compiler.ast.OperatorIds.GREATER_EQUAL -> listOf(range to nombre)
            org.eclipse.jdt.internal.compiler.ast.OperatorIds.GREATER -> listOf(range to (nombre + 1))
            // `< n` / `<= n` : la branche ALORS vit sous le niveau — ce n'est
            // pas une échappatoire ; et sous minSdk, la branche est MORTE.
            else -> {
                val boundMorte = if (operator == org.eclipse.jdt.internal.compiler.ast.OperatorIds.LESS_EQUAL) nombre else nombre - 1
                if (boundMorte < minSdk) {
                    reporter.signal(
                        TextRange(condition.sourceStart, condition.sourceEnd + 1),
                        "Comparaison SDK_INT $boundMorte obsolète : le minSdk du module est déjà $minSdk (branche morte)",
                    )
                }
                emptyList()
            }
        }
    }

    /** Vrai ssi l'expression lit `Build.VERSION.SDK_INT` (référence qualifiée de ce nom). */
    private fun isFieldSdkInt(expression: Expression): Boolean = runCatching {
        val text = expression.toString()
        expression is QualifiedNameReference && text.endsWith("SDK_INT")
    }.getOrDefault(false)

    /** Examine un appel de méthode contre la base. */
    private fun examiner(sending: MessageSend, minSdk: Int, requirements: Map<TextRange, Int>, guards: List<Pair<TextRange, Int>>, reporter: ReporterInspection) {
        val link = runCatching { sending.binding }.getOrNull() ?: return
        val declaring = runCatching { link.declaringClass }.getOrNull() ?: return
        val nameInternal = nameInternalOf(runCatching { String(declaring.readableName()) }.getOrNull() ?: return)
        val parameters = runCatching {
            link.parameters?.map { parameter -> String(parameter.readableName()).substringAfterLast('.') } ?: emptyList()
        }.getOrDefault(emptyList())
        val since = sinceMethod(nameInternal, String(link.selector), parameters)
        if (since != null && since > minSdk) {
            val range = TextRange(sending.sourceStart, sending.sourceEnd + 1)
            if (!isEchappee(range, since, requirements, guards)) {
                reporter.signal(
                    range,
                    "« ${String(link.selector)} » requiert le niveau d'API $since (minSdk du module : $minSdk) — entourer d'une garde SDK_INT ou annoter @RequiresApi($since)",
                )
            }
        }
    }

    /** Examine un accès de champ (constante SDK, champ d'une classe du SDK). */
    private fun examinerField(reference: QualifiedNameReference, minSdk: Int, requirements: Map<TextRange, Int>, guards: List<Pair<TextRange, Int>>, reporter: ReporterInspection) {
        val field = runCatching { reference.binding }.getOrNull() as? org.eclipse.jdt.internal.compiler.lookup.FieldBinding ?: return
        val declaring = runCatching { field.declaringClass }.getOrNull() ?: return
        val nameDeclaring = runCatching { String(declaring.readableName()) }.getOrNull() ?: return
        if (!nameDeclaring.startsWith("android.")) return
        val nameInternal = nameInternalOf(nameDeclaring)
        val nameField = String(field.name)
        val level = levelField(nameInternal, nameField)
        val range = TextRange(reference.sourceStart, reference.sourceEnd + 1)
        if (level != null && level.since > minSdk && !isEchappee(range, level.since, requirements, guards)) {
            reporter.signal(
                range,
                "Le champ « $nameField » requiert le niveau d'API ${level.since} (minSdk du module : $minSdk)",
            )
        } else if (level?.inlined != null && level.inlined > minSdk && !isEchappee(range, level.inlined, requirements, guards)) {
            // InlinedApi : constante inlinée à la construction — signal FAIBLE
            // (le code fonctionne, la valeur est figée au build).
            reporter.signal(
                range,
                "Constante inlinée depuis le niveau d'API ${level.inlined} (minSdk du module : $minSdk) — la valeur est figée au build",
            )
        }
    }

    /** Vrai ssi une annotation @RequiresApi/@TargetApi ou une garde couvre le niveau requis. */
    private fun isEchappee(range: TextRange, since: Int, requirements: Map<TextRange, Int>, guards: List<Pair<TextRange, Int>>): Boolean {
        for ((portee, level) in requirements) {
            if (portee.startOffset <= range.startOffset && range.endOffset <= portee.endOffset && level >= since) return true
        }
        for ((portee, level) in guards) {
            if (portee.startOffset <= range.startOffset && range.endOffset <= portee.endOffset && level >= since) return true
        }
        return false
    }

    /** Le niveau requis par les annotations @RequiresApi/@TargetApi d'une déclaration. */
    private fun levelRequisOf(annotations: Array<org.eclipse.jdt.internal.compiler.ast.Annotation>?): Int? {
        var level: Int? = null
        for (annotation in annotations ?: emptyArray()) {
            val name = String(annotation.type.getLastToken())
            if (name != "RequiresApi" && name != "TargetApi") continue
            val value = when (annotation) {
                is org.eclipse.jdt.internal.compiler.ast.SingleMemberAnnotation ->
                    valueNumerique(annotation.memberValue)
                is org.eclipse.jdt.internal.compiler.ast.NormalAnnotation ->
                    annotation.memberValuePairs?.firstOrNull { String(it.name) == "value" }?.let { valueNumerique(it.value) }
                else -> null
            }
            if (value != null) {
                level = maxOf(level ?: 0, value)
            }
        }
        return level
    }

    /** La valeur numérique d'une expression d'annotation (littéral ou champ constant). */
    private fun valueNumerique(expression: Expression?): Int? {
        if (expression == null) return null
        (expression as? org.eclipse.jdt.internal.compiler.ast.IntLiteral)?.let {
            return runCatching { String(it.source()).toInt() }.getOrNull()
        }
        (expression as? org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference)?.let {
            return runCatching { it.constant?.intValue() }.getOrNull()
        }
        (expression as? SingleNameReference)?.let {
            return runCatching { it.constant?.intValue() }.getOrNull()
        }
        return null
    }
}

// ------------------------------------------------------------------ //
// MissingSuperCall — méthode outrepassée annotée @CallSuper sans super.x()
// ------------------------------------------------------------------ //

/** Une méthode qui outrepasse un `@CallSuper` sans appeler `super.x()` (perte d'initialisation). */
public object ControlSuperMissing : InspectionEngine {
    override val id: String = "MissingSuperCall"
    override val label: String = "Appel super.manquant pour @CallSuper"
    override val groupe: String = "Correctitude Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING
    override val provenance: String get() = SOURCE_LINT

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        if (context.errorsEcj.isNotEmpty()) return
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                val link = runCatching { node.binding }.getOrNull() ?: return true
                if (!runCatching { !link.isStatic() && !link.isConstructor() && link.isOverriding() }.getOrDefault(false)) return true
                if (appelleSuper(node.statements, String(node.selector))) return true
                // L'annotation @CallSuper vit sur la méthode OUTREPASSÉE du
                // supertype — résolue par la liaison exacte du supertype.
                val superMethod = runCatching {
                    val superClass = link.declaringClass?.superclass() ?: return@runCatching null
                    superClass.getExactMethod(link.selector, link.parameters, scope?.compilationUnitScope())
                }.getOrNull() ?: return true
                val annote = runCatching {
                    superMethod.getAnnotations().any {
                        String((it.getAnnotationType()?.readableName()) ?: return@any false).substringAfterLast('.') == "CallSuper"
                    }
                }.getOrDefault(false)
                if (annote) {
                    reporter.signal(
                        TextRange(node.sourceStart, node.sourceEnd + 1),
                        "« ${String(node.selector)} » outrepasse une méthode @CallSuper sans l'appeler — ajouter « super.${String(node.selector)}(); »",
                    )
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }

    /** Vrai ssi un appel super.selecteur(...) vit dans les instructions (premier niveau des blocs). */
    private fun appelleSuper(instructions: Array<Statement>?, selector: String): Boolean {
        for (instruction in instructions ?: emptyArray()) {
            if (findSuper(instruction, selector)) return true
        }
        return false
    }

    private fun findSuper(instruction: Statement?, selector: String): Boolean {
        if (instruction == null) return false
        if (instruction is MessageSend && instruction.receiver is org.eclipse.jdt.internal.compiler.ast.SuperReference) {
            if (runCatching { String(instruction.selector) }.getOrDefault("") == selector) return true
        }
        if (instruction is Block) return instruction.statements?.any { findSuper(it, selector) } == true
        if (instruction is IfStatement) {
            return findSuper(instruction.thenStatement, selector) || findSuper(instruction.elseStatement, selector)
        }
        if (instruction is org.eclipse.jdt.internal.compiler.ast.TryStatement) {
            val trial = instruction
            if (trial.tryBlock?.statements?.any { findSuper(it, selector) } == true) return true
            if (trial.finallyBlock?.statements?.any { findSuper(it, selector) } == true) return true
            for (bloc in trial.catchBlocks ?: emptyArray()) {
                if (bloc.statements?.any { findSuper(it, selector) } == true) return true
            }
        }
        return false
    }
}

// ------------------------------------------------------------------ //
// SetTextI18n — setText(littéral) hors getString
// ------------------------------------------------------------------ //

/** `textView.setText("littéral")` (ou append) — texte brut sans ressources : signal faible de localisation. */
public object ControlTextRaw : InspectionEngine {
    override val id: String = "SetTextI18n"
    override val label: String = "Texte brut dur (setText littéral)"
    override val groupe: String = "Internationalisation Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WEAK
    override val provenance: String get() = SOURCE_LINT

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val selector = String(node.selector)
                if (selector != "setText" && selector != "append" && selector != "setHint") return true
                val first = node.arguments?.firstOrNull() ?: return true
                if (first !is org.eclipse.jdt.internal.compiler.ast.StringLiteral &&
                    first !is org.eclipse.jdt.internal.compiler.ast.BinaryExpression
                ) {
                    return true
                }
                val receiver = node.receiver?.resolvedType ?: return true
                val name = runCatching { String(receiver.readableName()) }.getOrNull() ?: return true
                if (name != "android.widget.TextView" && !name.startsWith("android.widget.") && name != "android.widget.EditText") {
                    return true
                }
                reporter.signal(
                    TextRange(first.sourceStart, first.sourceEnd + 1),
                    "Texte brut dur — extraire dans les ressources (getString(R.string.…)) pour la localisation",
                )
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }
}
