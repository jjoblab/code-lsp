package jo.codeide.lsp.java.inspections

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.Annotation
import org.eclipse.jdt.internal.compiler.ast.ArrayAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.ArrayInitializer
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.IntLiteral
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.NormalAnnotation
import org.eclipse.jdt.internal.compiler.ast.SingleMemberAnnotation
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.StringLiteral
import org.eclipse.jdt.internal.compiler.ast.TryStatement
import org.eclipse.jdt.internal.compiler.impl.Constant
import org.eclipse.jdt.internal.compiler.lookup.AnnotationBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import java.util.IdentityHashMap

/**
 * Les contrôles Android LINT du COMPLÉMENT DE CATALOGUE (suite de la vague
 * V-C2 — ADR 0024, reste consigné du PV 1.7.0) : **Range**
 * (@IntRange/@FloatRange/@Size), **ResourceType** (@…Res contre la famille
 * réelle `R.<famille>.x`), **CommitPrefEdits**, **Recycle**.
 *
 * Règles communes (ADR 0023/0024) : mono-fichier, sévérité LSP Warning
 * (JAMAIS Error — un contrôle lint ne remplace pas ecj), suppression
 * `@SuppressLint` par le suppresseur commun, garde « erreur de résolution
 * = silence » du circuit annotator de la référence, repli honnête muet sur
 * liaison illisible. Les annotations se lisent DEUX fois : sur les
 * déclarations du MÊME fichier (AST résolu — clés par IDENTITÉ de binding)
 * et sur les bindings BINAIRES des .class du SDK/androidx
 * ([MethodBinding.getAnnotations]/[getParameterAnnotations] — muets si le
 * .class n'expose rien : jamais un signal fabriqué).
 */
public object ControlRange : InspectionEngine {
    override val id: String = "Range"
    override val label: String = "Valeur hors bornes @IntRange/@FloatRange/@Size"
    override val groupe: String = "Correctitude Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING
    override val provenance: String get() = SOURCE_LINT

    /** La nature d'une annotation de plage. */
    internal enum class Nature { INTEGER, DECIMAL, TAILLE }

    /** Les bornes d'une annotation de plage. */
    internal data class Bounds(val nature: Nature, val minimum: Double?, val maximum: Double?, val exact: Long?) {
        internal companion object {
            internal fun whole(minimum: Double?, maximum: Double?): Bounds = Bounds(Nature.INTEGER, minimum, maximum, null)
            internal fun decimale(minimum: Double?, maximum: Double?): Bounds = Bounds(Nature.DECIMAL, minimum, maximum, null)
            internal fun taille(minimum: Double?, maximum: Double?, exact: Long?): Bounds = Bounds(Nature.TAILLE, minimum, maximum, exact)
        }
    }

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        if (context.errorsEcj.isNotEmpty()) return
        val tree = context.tree ?: return

        // Pré-passe : annotations de PARAMÈTRES des méthodes du fichier, par
        // IDENTITÉ de binding (les appels intra-fichier retombent dessus).
        val parameters = IdentityHashMap<MethodBinding, Array<List<Annotation>>>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                runCatching {
                    val link = node.binding ?: return@runCatching
                    parameters[link] = node.arguments?.map { it.annotations?.toList() ?: emptyList() }?.toTypedArray() ?: emptyArray()
                }
                return true
            }

            override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                runCatching {
                    val link = node.binding ?: return@runCatching
                    parameters[link] = node.arguments?.map { it.annotations?.toList() ?: emptyList() }?.toTypedArray() ?: emptyArray()
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)

        // Passe de contrôle : appels (arguments constants) + retours (méthode
        // annotée). La pile de méthodes donne l'englobante de chaque retour.
        val stackMethods = ArrayDeque<org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration>()
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                stackMethods.addLast(node)
                return true
            }

            override fun endMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?) {
                stackMethods.removeLastOrNull()
            }

            override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                stackMethods.addLast(node)
                return true
            }

            override fun endConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?) {
                stackMethods.removeLastOrNull()
            }

            override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val arguments = node.arguments ?: return true
                val links = runCatching { node.binding }.getOrNull()
                for (index in arguments.indices) {
                    val bounds = boundsParameter(links, index, parameters) ?: continue
                    eprouver(arguments[index], bounds, "paramètre ${index + 1} de « ${String(node.selector)} »", reporter)
                }
                return true
            }

            override fun visitResult(node: org.eclipse.jdt.internal.compiler.ast.ReturnStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val expression = node.expression ?: return true
                val method = stackMethods.lastOrNull() ?: return true
                val bounds = method.annotations?.mapNotNull(::boundsAst)?.firstOrNull() ?: return true
                eprouver(expression, bounds, "retour de « ${String(method.selector)} »", reporter)
                return true
            }
        }
        ReadAst.traverseResilient(tree, visitor)
    }

    /** Éprouve une expression contre des bornes (rien à éprouver : silence). */
    private fun eprouver(expression: Expression, bounds: Bounds, target: String, reporter: ReporterInspection) {
        if (bounds.nature == Nature.TAILLE) {
            // @Size : la LONGUEUR d'un littéral de chaîne ou le CARDINAL d'un
            // initialisateur de tableau — rien d'autre n'est prouvable.
            (expression as? StringLiteral)?.let { literal ->
                val taille = String(literal.source()).length.toLong()
                if (outsideTaille(taille, bounds)) {
                    reporter.signal(
                        TextRange(literal.sourceStart, literal.sourceEnd + 1),
                        "La chaîne de longueur $taille ne respecte pas @Size du $target (${textBounds(bounds)})",
                    )
                }
                return
            }
            (expression as? ArrayAllocationExpression)?.initializer?.let { initial ->
                val taille = (initial.expressions?.size ?: 0).toLong()
                if (outsideTaille(taille, bounds)) {
                    reporter.signal(
                        TextRange(initial.sourceStart, initial.sourceEnd + 1),
                        "Le tableau de $taille élément(s) ne respecte pas @Size du $target (${textBounds(bounds)})",
                    )
                }
                return
            }
            (expression as? ArrayInitializer)?.let { initial ->
                val taille = (initial.expressions?.size ?: 0).toLong()
                if (outsideTaille(taille, bounds)) {
                    reporter.signal(
                        TextRange(initial.sourceStart, initial.sourceEnd + 1),
                        "Le tableau de $taille élément(s) ne respecte pas @Size du $target (${textBounds(bounds)})",
                    )
                }
                return
            }
            return
        }
        // @IntRange/@FloatRange : la valeur CONSTANTE de l'expression.
        val constante = runCatching { expression.constant }.getOrNull() ?: return
        val value = runCatching { constante.doubleValue() }.getOrNull() ?: return
        if (outsideValue(value, bounds)) {
            reporter.signal(
                TextRange(expression.sourceStart, expression.sourceEnd + 1),
                "La valeur ${formatted(value)} est hors bornes du $target (${textBounds(bounds)})",
            )
        }
    }

    /** Les bornes du paramètre i d'un appel (AST local par identité, puis binaire). */
    private fun boundsParameter(link: MethodBinding?, index: Int, parameters: IdentityHashMap<MethodBinding, Array<List<Annotation>>>): Bounds? {
        if (link != null) {
            for (annotation in parameters[link]?.getOrNull(index) ?: emptyList()) {
                boundsAst(annotation)?.let { return it }
            }
        }
        val binaries = runCatching {
            link?.getParameterAnnotations()?.getOrNull(index)?.toList() ?: emptyList()
        }.getOrDefault(emptyList())
        for (annotation in binaries) {
            boundsBinding(annotation)?.let { return it }
        }
        return null
    }

    /** Les bornes d'une annotation AST (@IntRange/@FloatRange/@Size). */
    internal fun boundsAst(annotation: Annotation): Bounds? {
        val name = runCatching { String(annotation.type.getLastToken()) }.getOrNull() ?: return null
        return when (name) {
            "IntRange" -> when (annotation) {
                is NormalAnnotation -> Bounds.whole(
                    valueDouble(annotation, "from"),
                    valueDouble(annotation, "to"),
                )
                else -> null
            }
            "FloatRange" -> when (annotation) {
                is NormalAnnotation -> Bounds.decimale(
                    valueDouble(annotation, "from"),
                    valueDouble(annotation, "to"),
                )
                else -> null
            }
            "Size" -> when (annotation) {
                is SingleMemberAnnotation -> Bounds.taille(null, null, valueLongue(annotation.memberValue))
                is NormalAnnotation -> Bounds.taille(
                    valueDouble(annotation, "min"),
                    valueDouble(annotation, "max"),
                    valueLongueOf(annotation, "value"),
                )
                else -> null
            }
            else -> null
        }
    }

    /** Les bornes d'une annotation BINAIRE (binding du .class). */
    internal fun boundsBinding(annotation: AnnotationBinding): Bounds? {
        val name = runCatching { String(annotation.getAnnotationType()?.readableName() ?: return null) }.getOrNull() ?: return null
        val simple = name.substringAfterLast('.')
        val pairs = runCatching {
            annotation.getElementValuePairs()?.map { String(it.name) to it.value } ?: emptyList<Pair<String, Any?>>()
        }.getOrDefault(emptyList())
        fun numerique(key: String): Double? = pairs.firstOrNull { it.first == key }?.second?.let(::nombreOf)?.toDouble()
        fun whole(key: String): Long? = pairs.firstOrNull { it.first == key }?.second?.let(::nombreOf)?.toLong()
        return when (simple) {
            "IntRange" -> Bounds.whole(numerique("from"), numerique("to"))
            "FloatRange" -> Bounds.decimale(numerique("from"), numerique("to"))
            "Size" -> Bounds.taille(numerique("min"), numerique("max"), whole("value"))
            else -> null
        }
    }

    /** La valeur numérique d'une valeur d'annotation binaire (résolue). */
    private fun nombreOf(value: Any?): Number? = when (value) {
        is Number -> value
        is Constant -> runCatching { value.longValue() }.getOrNull()
        is IntLiteral -> runCatching { String(value.source()).toLong() }.getOrNull()
        else -> null
    }

    /** La valeur d'une paire nommée d'une annotation AST (constante pliée). */
    private fun valueDouble(annotation: NormalAnnotation, key: String): Double? {
        val pair = annotation.memberValuePairs?.firstOrNull { String(it.name) == key } ?: return null
        runCatching { pair.value.constant?.doubleValue() }.getOrNull()?.let { return it }
        return runCatching { pair.value.constant?.longValue()?.toDouble() }.getOrNull()
    }

    /** La valeur LONGUE d'une paire nommée d'une annotation AST. */
    private fun valueLongueOf(annotation: NormalAnnotation, key: String): Long? {
        val pair = annotation.memberValuePairs?.firstOrNull { String(it.name) == key } ?: return null
        runCatching { pair.value.constant?.longValue() }.getOrNull()?.let { return it }
        (pair.value as? IntLiteral)?.let { return runCatching { String(it.source()).toLong() }.getOrNull() }
        return null
    }

    /** La valeur LONGUE d'une valeur d'annotation AST (constante pliée). */
    private fun valueLongue(expression: Expression?): Long? {
        if (expression == null) return null
        runCatching { expression.constant?.longValue() }.getOrNull()?.let { return it }
        (expression as? IntLiteral)?.let { return runCatching { String(it.source()).toLong() }.getOrNull() }
        return null
    }

    private fun outsideValue(value: Double, bounds: Bounds): Boolean {
        if (bounds.minimum != null && value < bounds.minimum!!) return true
        if (bounds.maximum != null && value > bounds.maximum!!) return true
        return false
    }

    private fun outsideTaille(taille: Long, bounds: Bounds): Boolean {
        bounds.exact?.let { return taille != it }
        if (bounds.minimum != null && taille < bounds.minimum!!.toLong()) return true
        if (bounds.maximum != null && taille > bounds.maximum!!.toLong()) return true
        return false
    }

    private fun formatted(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

    private fun textBounds(bounds: Bounds): String = buildString {
        if (bounds.nature == Nature.TAILLE && bounds.exact != null) append("valeur ${bounds.exact}")
        if (bounds.minimum != null) {
            if (isNotEmpty()) append(", ")
            append("min ${formatted(bounds.minimum!!)}")
        }
        if (bounds.maximum != null) {
            if (isNotEmpty()) append(", ")
            append("max ${formatted(bounds.maximum!!)}")
        }
        if (isEmpty()) append("bornes par défaut")
    }
}

/**
 * **ResourceType** : une ressource `R.<famille>.x` (ou un nom annoté
 * `@<famille>Res` du fichier) passée à un paramètre annoté
 * `@<autre>Res`. Seul le MISMATCH PROUVABLE est signalé — un entier
 * ordinaire n'est jamais signalé (règle de silence honnête : mieux vaut
 * un faux négatif qu'un faux positif au fil de l'eau).
 */
public object ControlResourceType : InspectionEngine {
    override val id: String = "ResourceType"
    override val label: String = "Famille de ressource inattendue pour @…Res"
    override val groupe: String = "Correctitude Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING
    override val provenance: String get() = SOURCE_LINT

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        if (context.errorsEcj.isNotEmpty()) return
        val tree = context.tree ?: return

        // Pré-passe : familles annotées des CHAMPS et des paramètres du
        // fichier + annotations des paramètres par identité de binding.
        val famillesFields = mutableMapOf<String, String>()
        val famillesParameters = mutableMapOf<String, String>()
        val parameters = IdentityHashMap<MethodBinding, Array<List<Annotation>>>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitField(node: org.eclipse.jdt.internal.compiler.ast.FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
                familleResOf(node.annotations)?.let { famillesFields[String(node.name)] = it }
                return true
            }

            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                runCatching {
                    val link = node.binding
                    if (link != null) {
                        parameters[link] = node.arguments?.map { it.annotations?.toList() ?: emptyList() }?.toTypedArray() ?: emptyArray()
                    }
                    for (argument in node.arguments ?: emptyArray()) {
                        familleResOf(argument.annotations)?.let { famillesParameters.putIfAbsent(String(argument.name), it) }
                    }
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)

        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val arguments = node.arguments ?: return true
                val link = runCatching { node.binding }.getOrNull()
                for (index in arguments.indices) {
                    val attendue = familleAttendue(link, index, parameters) ?: continue
                    val real = familleReal(arguments[index], famillesFields, famillesParameters) ?: continue
                    if (real != "any" && real != attendue) {
                        reporter.signal(
                            TextRange(arguments[index].sourceStart, arguments[index].sourceEnd + 1),
                            "La ressource est de type $real mais le paramètre ${index + 1} de « ${String(node.selector)} » attend @${attendue.replaceFirstChar { it.uppercase() }}Res",
                        )
                    }
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, visitor)
    }

    /** La famille attendue d'un paramètre (binding local par identité, puis binaire). */
    private fun familleAttendue(link: MethodBinding?, index: Int, parameters: IdentityHashMap<MethodBinding, Array<List<Annotation>>>): String? {
        if (link != null) {
            for (annotation in parameters[link]?.getOrNull(index) ?: emptyList()) {
                familleResOf(annotation)?.let { return it }
            }
        }
        val binaries = runCatching {
            link?.getParameterAnnotations()?.getOrNull(index)?.toList() ?: emptyList()
        }.getOrDefault(emptyList())
        for (annotation in binaries) {
            familleResOf(annotation)?.let { return it }
        }
        return null
    }

    /** La famille PROUVÉE d'un argument (sinon null : silence honnête). */
    private fun familleReal(expression: Expression, fields: Map<String, String>, parameters: Map<String, String>): String? {
        // R.<famille>.x : le DÉCLARANT du champ est la classe imbriquée
        // « …R.<famille> » — l'avant-dernier segment doit être « R ».
        if (expression is org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference) {
            val field = runCatching { expression.binding }.getOrNull() as? org.eclipse.jdt.internal.compiler.lookup.FieldBinding ?: return null
            val declaring = runCatching { String(field.declaringClass.readableName()) }.getOrNull() ?: return null
            val segments = declaring.split('.')
            if (segments.size >= 2 && segments[segments.size - 2] == "R") {
                return segments.last().lowercase()
            }
            return null
        }
        // Un nom simple : champ ou paramètre ANNOTÉ du fichier.
        if (expression is SingleNameReference) {
            val name = String(expression.token)
            return parameters[name] ?: fields[name]
        }
        return null
    }

    /** La famille d'une annotation @…Res (AST) — null si aucune. */
    internal fun familleResOf(annotations: Array<Annotation>?): String? {
        for (annotation in annotations ?: emptyArray()) {
            familleResOf(annotation)?.let { return it }
        }
        return null
    }

    /** La famille d'UNE annotation @…Res (AST) — null si aucune. */
    internal fun familleResOf(annotation: Annotation): String? {
        val name = runCatching { String(annotation.type.getLastToken()) }.getOrNull() ?: return null
        return familleSimpleOf(name)
    }

    /** La famille d'une annotation @…Res BINAIRE (binding du .class). */
    internal fun familleResOf(annotation: AnnotationBinding): String? {
        val name = runCatching { String(annotation.getAnnotationType()?.readableName() ?: return null) }.getOrNull() ?: return null
        return familleSimpleOf(name.substringAfterLast('.'))
    }

    private fun familleSimpleOf(simple: String): String? = when {
        simple == "AnyRes" -> "any"
        simple.length > 3 && simple.endsWith("Res") -> simple.removeSuffix("Res").lowercase()
        else -> null
    }
}

/**
 * Le socle commun de [ControleCommitPrefEdits] et [ControleRecycle] :
 * pistage des LOCALES par méthode, sur UNE traversée à piles vivantes
 * (méthodes, envois, déclarations) — ecj ne pose pas de lien parent sur
 * ses nœuds, la traversée le fournit.
 *
 * La direction conservatrice est la règle : toute ÉVASION du nom (argument
 * d'appel, retour, opérande, réaffectation) rend le verdict SILENCIEUX ;
 * un geste terminal (`commit`/`apply`/`recycle`) sur le nom, où qu'il vive
 * dans la méthode, acquitte. Les occurrences d'un nom hors de la méthode
 * porteuse ne comptent jamais (pistage par plage).
 */
private class PisteurLocales(
    /** Vrai ssi l'envoi OBTIENT la ressource pistée (edit()/obtain…()). */
    private val isOrigine: (MessageSend) -> Boolean,
    /** Les sélecteurs qui acquittent la piste. */
    private val terminaux: Set<String>,
) {

    /** Une piste : nom, plage de la méthode porteuse, appel d'origine, exemptions. */
    private data class Track(
        val name: String,
        val rangeMethod: IntRange,
        val origine: MessageSend,
        val declaration: LocalDeclaration?,
        var acquittee: Boolean = false,
        var evasive: Boolean = false,
    )

    /** Les pistes ouvertes. */
    private val pistes = mutableListOf<Track>()

    /** Les références simples du fichier + les récepteurs d'envois. */
    private val references = mutableListOf<SingleNameReference>()
    private val receivers = IdentityHashMap<SingleNameReference, MessageSend>()

    /** Les déclarations ressources des try-with-resources (exemptées au verdict). */
    private val exemptes = mutableListOf<LocalDeclaration>()

    /** Les piles vivantes de la traversée. */
    private val stackMethods = ArrayDeque<org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration>()
    private val stackEnvois = ArrayDeque<MessageSend>()
    private val stackLocales = ArrayDeque<LocalDeclaration>()

    /** Examine l'unité et signale les pistes jamais acquittées. */
    fun examiner(tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration?, signal: (MessageSend) -> Unit) {
        if (tree == null) return
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                stackMethods.addLast(node)
                return true
            }

            override fun endMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?) {
                stackMethods.removeLastOrNull()
            }

            override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                stackMethods.addLast(node)
                return true
            }

            override fun endConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?) {
                stackMethods.removeLastOrNull()
            }

            override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                stackLocales.addLast(node)
                return true
            }

            override fun endVisit(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?) {
                runCatching { stackLocales.removeLastOrNull() }
            }

            override fun visitAssignment(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                // Une affectation `x = …` sur un nom PISTÉ rend le flot trop
                // riche (l'éditeur/la ressource peut être remplacée) : évasion.
                val target = node.lhs as? SingleNameReference
                if (target != null) {
                    pistes.filter {
                        it.name == String(target.token) && node.sourceStart in it.rangeMethod
                    }.forEach { it.evasive = true }
                }
                return true
            }

            override fun visitResult(node: org.eclipse.jdt.internal.compiler.ast.ReturnStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                // Un retour sur un nom PISTÉ : la ressource s'évade.
                (node.expression as? SingleNameReference)?.let { target ->
                    pistes.filter {
                        it.name == String(target.token) && node.sourceStart in it.rangeMethod
                    }.forEach { it.evasive = true }
                }
                return true
            }

            override fun visit(node: TryStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching {
                    // Exemption try-with-resources (ADR 0024) : les
                    // déclarations ressources sont EXEMPTÉES au verdict — la
                    // visite du try précède celle des ressources.
                    for (ressource in node.resources ?: emptyArray()) {
                        (ressource as? LocalDeclaration)?.let { exemptes.add(it) }
                    }
                }
                return true
            }

            override fun visit(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching { references.add(node) }
                return true
            }

            override fun visit(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching {
                    (node.receiver as? SingleNameReference)?.let { receivers[it] = node }
                    stackEnvois.addLast(node)
                    examinerOrigine(node)
                }
                return true
            }

            override fun endVisit(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?) {
                runCatching { stackEnvois.removeLastOrNull() }
            }
        }
        ReadAst.traverseResilient(tree, visitor)

        // Verdicts (après la traversée complète : tous les gestes sont connus).
        for (track in pistes) {
            if (track.acquittee || track.evasive) continue
            if (track.declaration != null && exemptes.any { it === track.declaration }) continue
            val terminal = receivers.values.any { sending ->
                sending.sourceStart in track.rangeMethod &&
                    (sending.receiver as? SingleNameReference)?.let { String(it.token) } == track.name &&
                    String(sending.selector) in terminaux
            }
            if (terminal) continue
            // Évasion : le nom apparaît dans la méthode hors position de
            // récepteur (argument, retour, opérande, affectation).
            val evasion = references.any { reference ->
                reference.sourceStart in track.rangeMethod &&
                    String(reference.token) == track.name && reference !in receivers
            }
            if (evasion) continue
            signal(track.origine)
        }
    }

    /** Ouvre une piste : l'initialisateur d'une locale est un appel d'origine. */
    private fun examinerOrigine(sending: MessageSend) {
        if (!isOrigine(sending)) return
        val locale = stackLocales.lastOrNull() ?: return
        if (locale.initialization !== sending) return
        val method = stackMethods.lastOrNull() ?: return
        pistes.add(Track(String(locale.name), method.declarationSourceStart..method.declarationSourceEnd, sending, locale))
    }
}

/**
 * **CommitPrefEdits** : `SharedPreferences.edit()` dont l'éditeur n'est
 * JAMAIS scellé par `commit()`/`apply()` — les écritures préparées ne
 * seront pas persistées. Pistage des locales (`Editor e = prefs.edit();`)
 * ET des chaînes nues (`prefs.edit().putX(…);` sans terminaison) ;
 * l'éditeur capturé hors locale marquée, passé en argument ou retourné
 * rend le verdict silencieux.
 */
public object ControlCommitPrefEdits : InspectionEngine {
    override val id: String = "CommitPrefEdits"
    override val label: String = "SharedPreferences.edit() sans commit()/apply()"
    override val groupe: String = "Correctitude Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING
    override val provenance: String get() = SOURCE_LINT

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        if (context.errorsEcj.isNotEmpty()) return
        val tree = context.tree ?: return
        val pisteur = PisteurLocales(
            isOrigine = ::isEdit,
            terminaux = setOf("commit", "apply"),
        )
        pisteur.examiner(tree) { origine ->
            reporter.signal(
                TextRange(origine.sourceStart, origine.sourceEnd + 1),
                "« edit() » sans commit()/apply() — les modifications ne seront jamais écrites",
            )
        }
        // Les chaînes NUES : prefs.edit().putX(…) ; — l'appel externe de la
        // chaîne de récepteurs n'est pas un terminal. Passe dédiée (les
        // piles du pisteur ne traversent pas les deux contrôles à la fois).
        val nus = object : ReadAst.VisitorResilient() {
            private val stackEnvois = ArrayDeque<MessageSend>()
            private val stackLocales = ArrayDeque<LocalDeclaration>()
            private val stackAssignments = ArrayDeque<Assignment>()
            private val stackResults = ArrayDeque<org.eclipse.jdt.internal.compiler.ast.ReturnStatement>()

            override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                stackLocales.addLast(node)
                return true
            }

            override fun endVisit(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?) {
                runCatching { stackLocales.removeLastOrNull() }
            }

            override fun visitAssignment(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                stackAssignments.addLast(node)
                return true
            }

            override fun endVisit(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?) {
                runCatching { stackAssignments.removeLastOrNull() }
            }

            override fun visitResult(node: org.eclipse.jdt.internal.compiler.ast.ReturnStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                stackResults.addLast(node)
                return true
            }

            override fun endVisit(node: org.eclipse.jdt.internal.compiler.ast.ReturnStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?) {
                runCatching { stackResults.removeLastOrNull() }
            }

            override fun visit(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching {
                    if (isEdit(node)) jugerChainNue(node)
                    stackEnvois.addLast(node)
                }
                return true
            }

            override fun endVisit(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?) {
                runCatching { stackEnvois.removeLastOrNull() }
            }

            /** Juge une édition : chaîne nue non scellée → signalement. */
            private fun jugerChainNue(edit: MessageSend) {
                // Captée par une locale ? → pisteur.
                val locale = stackLocales.lastOrNull()
                if (locale != null && locale.initialization === edit) return
                // Dans une affectation (membre droit, même imbriqué) ? → le
                // résultat s'évade vers la cible : silence.
                if (stackAssignments.isNotEmpty()) return
                // Retournée (même imbriquée) ? → évasion.
                if (stackResults.isNotEmpty()) return
                // La chaîne de récepteurs : l'APPEL EXTERNE décide. En pile,
                // les ancêtres sont [externe, …, parent].
                var externe = edit
                for (index in stackEnvois.indices.reversed()) {
                    val ancestor = stackEnvois[index]
                    if (ancestor.receiver === externe) {
                        externe = ancestor
                    } else {
                        break
                    }
                }
                // La chaîne s'évade dans un argument d'appel ? → silence.
                if (stackEnvois.any { it.arguments?.contains(externe) == true }) return
                if (String(externe.selector) == "commit" || String(externe.selector) == "apply") return
                reporter.signal(
                    TextRange(edit.sourceStart, edit.sourceEnd + 1),
                    "« edit() » sans commit()/apply() — les modifications ne seront jamais écrites",
                )
            }
        }
        ReadAst.traverseResilient(tree, nus)
    }

    /** Vrai ssi l'envoi est `X.edit()` sur un SharedPreferences (type du déclarant). */
    private fun isEdit(sending: MessageSend): Boolean {
        if (String(sending.selector) != "edit") return false
        val declaring = runCatching { String(sending.binding.declaringClass.readableName()) }.getOrNull() ?: return false
        val simple = declaring.substringAfterLast('.')
        return simple == "SharedPreferences" || simple == "SharedPreferencesEditor" || declaring.endsWith("SharedPreferences")
    }
}

/**
 * **Recycle** : ressource OBTENUE (`TypedArray` par
 * `obtainStyledAttributes`/`obtainTypedAttributes`, `VelocityTracker` par
 * `obtain`) jamais restituée par `recycle()`. Pistage intra-méthode des
 * locales ; try-with-resources et évasions exemptées (silence conservateur).
 */
public object ControlRecycle : InspectionEngine {
    override val id: String = "Recycle"
    override val label: String = "recycle() manquant sur la ressource obtenue"
    override val groupe: String = "Correctitude Android"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING
    override val provenance: String get() = SOURCE_LINT

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        if (context.errorsEcj.isNotEmpty()) return
        val tree = context.tree ?: return
        val pisteur = PisteurLocales(
            isOrigine = ::siActual,
            terminaux = setOf("recycle"),
        )
        pisteur.examiner(tree) { origine ->
            reporter.signal(
                TextRange(origine.sourceStart, origine.sourceEnd + 1),
                "Ressource obtenue sans recycle() — restituer le TypedArray/VelocityTracker (recycle())",
            )
        }
    }

    /** Vrai ssi l'appel OBTIENT une ressource à recycler (typage du RETOUR). */
    private fun siActual(sending: MessageSend): Boolean {
        val selector = String(sending.selector)
        if (selector != "obtainStyledAttributes" && selector != "obtainTypedAttributes" && selector != "obtain") return false
        val result = runCatching { String(sending.binding.returnType?.readableName() ?: return false) }.getOrNull() ?: return false
        val simple = result.substringAfterLast('.')
        return simple == "TypedArray" || simple == "VelocityTracker"
    }
}
