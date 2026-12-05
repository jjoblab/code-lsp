package jo.codeide.lsp.java.inspections

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.ASTNode
import org.eclipse.jdt.internal.compiler.ast.BinaryExpression
import org.eclipse.jdt.internal.compiler.ast.Block
import org.eclipse.jdt.internal.compiler.ast.EqualExpression
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.IntLiteral
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.NullLiteral
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.Statement
import org.eclipse.jdt.internal.compiler.ast.StringLiteral
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding
import org.eclipse.jdt.internal.compiler.parser.ScannerHelper

/**
 * Les HUIT inspections pilotes V-C1 (ADR 0023 — catalogue B/L : « ecj
 * fournit déjà la matière »). Toutes dumb-aware (AST pur, zéro index),
 * sans état, à liaisons gardées nulles : une source fautive ne produit
 * JAMAIS de signalement fallacieux (silence honnête).
 */
// ------------------------------------------------------------------ //
// 1. StringEquality — comparaison de chaînes par référence
// ------------------------------------------------------------------ //

/** `==`/`!=` entre deux opérandes de type String (null exclu). */
public object InspectionEqualityChains : InspectionEngine {
    override val id: String = "StringEquality"
    override val label: String = "Comparaison de chaînes par référence"
    override val groupe: String = "Bogues probables"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitEquality(node: EqualExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val left = node.left.resolvedType
                val right = node.right.resolvedType
                if (isChains(left, node.left) && isChains(right, node.right)) {
                    reporter.signal(
                        TextRange(node.sourceStart, node.sourceEnd + 1),
                        "Comparaison de chaînes par référence (« == » compare les identités) — utiliser equals()",
                    )
                }
                return true
            }

            private fun isChains(type: TypeBinding?, expression: Expression): Boolean {
                if (expression is NullLiteral) return false
                if (type == null || type.isBaseType()) return false
                return runCatching { String(type.readableName()) == "java.lang.String" }.getOrDefault(false)
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }
}

// ------------------------------------------------------------------ //
// 2. IgnoreResultOfCall — résultat d'un appel annoté @CheckResult ignoré
// ------------------------------------------------------------------ //

/** Appel d'une méthode annotée `@CheckResult` dont le résultat est jeté (instruction nue). */
public object InspectionResultIgnore : InspectionEngine {
    override val id: String = "IgnoreResultOfCall"
    override val label: String = "Résultat d'appel annoté @CheckResult ignoré"
    override val groupe: String = "Bogues probables"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitMethod(
                node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration,
                scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?,
            ): Boolean {
                for (instruction in node.statements ?: emptyArray()) {
                    visitInstruction(instruction, reporter)
                }
                return true
            }

            override fun visitConstructor(
                node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration,
                scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?,
            ): Boolean {
                for (instruction in node.statements ?: emptyArray()) {
                    visitInstruction(instruction, reporter)
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }

    /** Marche les instructions en profondeur (blocs, ifs, boucles, try…). */
    private fun visitInstruction(instruction: Statement, reporter: ReporterInspection) {
        when (instruction) {
            is MessageSend -> {
                val binding = runCatching { instruction.binding }.getOrNull() ?: return
                if (gateCheckResult(binding)) {
                    reporter.signal(
                        TextRange(instruction.sourceStart, instruction.sourceEnd + 1),
                        "Le résultat de « ${String(binding.selector)}() » (annoté @CheckResult) est ignoré",
                    )
                }
            }
            is Block -> for (s in instruction.statements ?: emptyArray()) visitInstruction(s, reporter)
            is org.eclipse.jdt.internal.compiler.ast.IfStatement -> {
                instruction.thenStatement?.let { visitInstruction(it, reporter) }
                instruction.elseStatement?.let { visitInstruction(it, reporter) }
            }
            is org.eclipse.jdt.internal.compiler.ast.ForStatement -> instruction.action?.let { visitInstruction(it, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.WhileStatement -> statementOfBody(instruction.action)?.let { visitInstruction(it, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.DoStatement -> instruction.action?.let { visitInstruction(it, reporter) }
            is org.eclipse.jdt.internal.compiler.ast.TryStatement -> {
                val trial = instruction
                for (b in trial.tryBlock?.statements ?: emptyArray()) visitInstruction(b, reporter)
                for (b in trial.finallyBlock?.statements ?: emptyArray()) visitInstruction(b, reporter)
            }
            is org.eclipse.jdt.internal.compiler.ast.SynchronizedStatement -> {
                for (s in instruction.block?.statements ?: emptyArray()) visitInstruction(s, reporter)
            }
            is org.eclipse.jdt.internal.compiler.ast.LabeledStatement -> instruction.statement?.let { visitInstruction(it, reporter) }
            else -> {}
        }
    }

    private fun statementOfBody(node: ASTNode?): Statement? = node as? Statement

    private fun finallyBlock(trial: org.eclipse.jdt.internal.compiler.ast.TryStatement): Block? = trial.finallyBlock

    /** Vrai ssi la méthode porte une annotation de nom simple « CheckResult ». */
    private fun gateCheckResult(binding: org.eclipse.jdt.internal.compiler.lookup.MethodBinding): Boolean = runCatching {
        binding.getAnnotations().any { annotation ->
            val type = annotation.getAnnotationType() ?: return@any false
            String(type.readableName()).substringAfterLast('.') == "CheckResult"
        }
    }.getOrDefault(false)
}

// ------------------------------------------------------------------ //
// 3. RedundantCast — cast vers le type déjà statique de l'expression
// ------------------------------------------------------------------ //

/** `(T) x` où le type de `x` est déjà exactement `T` (références uniquement). */
public object InspectionCastRedondant : InspectionEngine {
    override val id: String = "RedundantCast"
    override val label: String = "Conversion (cast) redondante"
    override val groupe: String = "Verbosité du code"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WEAK

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitCast(node: org.eclipse.jdt.internal.compiler.ast.CastExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val target = node.resolvedType
                val source = node.expression.resolvedType
                if (target != null && source != null && !target.isBaseType() && !source.isBaseType() &&
                    runCatching { String(target.readableName()) == String(source.readableName()) }.getOrDefault(false)
                ) {
                    reporter.signal(
                        TextRange(node.sourceStart, node.sourceEnd + 1),
                        "Conversion redondante : l'expression est déjà du type demandé",
                    )
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }
}

// ------------------------------------------------------------------ //
// 4. EqualsHashCode — equals sans hashCode (et réciproquement)
// ------------------------------------------------------------------ //

/** Une classe définit equals sans hashCode (ou l'inverse) — contrat rompu des tables de hachage. */
public object InspectionEqualsHashCode : InspectionEngine {
    override val id: String = "EqualsHashCode"
    override val label: String = "equals() et hashCode() appareillés"
    override val groupe: String = "Bogues probables"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                val aEquals = node.methods?.any { it.isEquals() } == true
                val aHashCode = node.methods?.any { it.isHashCode() } == true
                if (aEquals != aHashCode && !isInterface(node)) {
                    reporter.signal(
                        TextRange(node.sourceStart, (node.sourceEnd ?: node.sourceStart) + 1),
                        if (aEquals) {
                            "« equals(Object) » est défini sans « hashCode() » — le contrat des tables de hachage est rompu"
                        } else {
                            "« hashCode() » est défini sans « equals(Object) » — le contrat des tables de hachage est rompu"
                        },
                    )
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }

    private fun isInterface(node: TypeDeclaration): Boolean =
        (node.modifiers and org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants.AccInterface) != 0

    private fun org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration.isEquals(): Boolean =
        !isConstructor() && String(selector) == "equals" && arguments?.size == 1

    private fun org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration.isHashCode(): Boolean =
        !isConstructor() && String(selector) == "hashCode" && (arguments?.size ?: 0) == 0
}

// ------------------------------------------------------------------ //
// 5. SizeReplaceableByIsEmpty — taille().zéro → isEmpty()
// ------------------------------------------------------------------ //

/** `c.size() == 0` (ou `< 1`, `<= 0`) sur une collection/cartographie → `c.isEmpty()`. */
public object InspectionTailleToIsEmpty : InspectionEngine {
    override val id: String = "SizeReplaceableByIsEmpty"
    override val label: String = "size() remplaçable par isEmpty()"
    override val groupe: String = "Verbosité du code"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WEAK

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitEquality(node: EqualExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                if (isTailleNulle(node.left, node.right) || isTailleNulle(node.right, node.left)) {
                    reporter.signal(
                        TextRange(node.sourceStart, node.sourceEnd + 1),
                        "« size() == 0 » se lit mieux « isEmpty() »",
                    )
                }
                return true
            }

            override fun visitBinary(node: BinaryExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                // L'opérateur d'un BinaryExpression vit dans « bits » (encodé
                // `operator << 8` par le constructeur ecj — masque 5 bits).
                val operator = (node.bits and 0x1F00) ushr 8
                if (operator == org.eclipse.jdt.internal.compiler.ast.OperatorIds.LESS ||
                    operator == org.eclipse.jdt.internal.compiler.ast.OperatorIds.LESS_EQUAL
                ) {
                    if (isTailleNulle(node.left, node.right)) {
                        reporter.signal(
                            TextRange(node.sourceStart, node.sourceEnd + 1),
                            "La comparaison de taille se lit mieux « isEmpty() »",
                        )
                    }
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }

    /** Vrai ssi (taille, constante nulle) : `size() == 0`, `size() < 1`, `size() <= 0`. */
    private fun isTailleNulle(left: Expression, right: Expression): Boolean {
        if (left !is MessageSend || String(left.selector) != "size") return false
        val receiver = left.receiver ?: return false
        val type = receiver.resolvedType ?: return false
        if (!isCollectionOrCarte(type)) return false
        if (right !is IntLiteral) return false
        // IntLiteral : la valeur portée par le JETON (« 0 » ou « 1 »).
        val text = runCatching { String(right.source()) }.getOrNull() ?: return false
        return text == "0" || text == "1"
    }

    /** Vrai ssi le type implémente java.util.Collection ou java.util.Map (hiérarchie complète, en largeur). */
    private fun isCollectionOrCarte(type: TypeBinding): Boolean {
        val root = type as? ReferenceBinding ?: return false
        val aVoir = ArrayDeque<ReferenceBinding>()
        aVoir.add(root)
        val vus = HashSet<ReferenceBinding>()
        while (aVoir.isNotEmpty()) {
            val current = aVoir.removeFirst()
            if (!current.isValidBinding() || !vus.add(current)) continue
            // Le nom EFFACÉ : « List<String> » se lit « java.util.List » —
            // la paramétrisation ne masque jamais l'interface implémentée.
            val name = runCatching { String(current.readableName()) }.getOrNull()?.substringBefore('<') ?: continue
            if (name == "java.util.Collection" || name == "java.util.Map") return true
            runCatching { current.superclass() }.getOrNull()?.let { aVoir.add(it) }
            runCatching { current.superInterfaces() }.getOrNull()?.forEach { aVoir.add(it) }
            // La forme GÉNÉRIQUE (paramétrée) peut porter des interfaces vides :
            // l'original (l'effacement) les connaît.
            runCatching { current.original() as? ReferenceBinding }.getOrNull()?.let { aVoir.add(it) }
        }
        return false
    }
}

// ------------------------------------------------------------------ //
// 6. StaticFieldReferenceOnSubclass — champ statique via une sous-classe
// ------------------------------------------------------------------ //

/** `Sous.CONSTANT` où CONSTANT est déclaré dans une SUPERCLASSE de Sous. */
public object InspectionFieldStaticViaSubClass : InspectionEngine {
    override val id: String = "StaticFieldReferenceOnSubclass"
    override val label: String = "Champ statique accédé par la sous-classe"
    override val groupe: String = "Verbosité du code"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WEAK

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val binding = runCatching { node.binding }.getOrNull()
                val field = binding as? org.eclipse.jdt.internal.compiler.lookup.FieldBinding ?: return true
                if (!field.isStatic()) return true
                val receiver = runCatching { node.actualReceiverType }.getOrNull() as? ReferenceBinding ?: return true
                val declaring = field.declaringClass ?: return true
                val nameReceiver = runCatching { String(receiver.readableName()) }.getOrNull() ?: return true
                val nameDeclaring = runCatching { String(declaring.readableName()) }.getOrNull() ?: return true
                if (nameReceiver != nameDeclaring) {
                    reporter.signal(
                        TextRange(node.sourceStart, node.sourceEnd + 1),
                        "Champ statique déclaré dans « $nameDeclaring » — y accéder par « $nameReceiver » masque son origine",
                    )
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }
}

// ------------------------------------------------------------------ //
// 7. WrongPackageStatement — paquet déclaré ≠ paquet du dossier
// ------------------------------------------------------------------ //

/** Le paquet déclaré ne correspond pas au dossier du chemin logique du document. */
public object InspectionPkgDeclare : InspectionEngine {
    override val id: String = "WrongPackageStatement"
    override val label: String = "Paquet déclaré incohérent avec le dossier"
    override val groupe: String = "Bogues probables"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WEAK

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val pkg = context.tree?.currentPackage ?: return
        val declare = runCatching { pkg.tokens.joinToString(".") { String(it) } }.getOrNull() ?: return
        if (declare.isEmpty()) return
        val attendu = pkgAttendu(context) ?: return
        if (declare != attendu) {
            reporter.signal(
                TextRange(pkg.sourceStart, pkg.sourceEnd + 1),
                "Le paquet déclaré « $declare » ne correspond pas au dossier « $attendu »",
            )
        }
    }

    /**
     * Le paquet impliqué par les dossiers du chemin RELATIF à la racine
     * source porteuse (plus long préfixe), ou null si AUCUNE racine ne
     * porte le chemin.
     *
     * Mesuré sur le banc projet réel (04/12/2026) : le chemin logique est
     * ABSOLU en production (`/tmp/…/src/main/java/biblio/App.java`) — le
     * paquet attendu calculé depuis le chemin COMPLET fabrique
     * « tmp.…java.biblio » et signale CHAQUE fichier d'un vrai projet.
     * Sans racine porteuse, le contrôle se tait : le paquet attendu ne se
     * devine jamais.
     */
    private fun pkgAttendu(context: ContextInspection): String? {
        val chemin = context.path.replace('\\', '/')
        for (racine in context.roots.sortedByDescending { it.length }) {
            val base = racine.replace('\\', '/').trimEnd('/')
            if (!chemin.startsWith("$base/")) continue
            val relatif = chemin.removePrefix("$base/")
            val lastSlash = relatif.lastIndexOf('/')
            return if (lastSlash <= 0) "" else relatif.substring(0, lastSlash).replace('/', '.')
        }
        return null
    }
}

// ------------------------------------------------------------------ //
// 8. FormatString — spécificateurs vs arguments de String.format/printf
// ------------------------------------------------------------------ //

/** Le nombre de spécificateurs de format ne matche pas le nombre d'arguments. */
public object InspectionChainFormat : InspectionEngine {
    override val id: String = "FormatString"
    override val label: String = "Chaîne de format incohérente"
    override val groupe: String = "Bogues probables"
    override val severityPerDefaut: SeverityInspection = SeverityInspection.WARNING

    override fun visit(context: ContextInspection, reporter: ReporterInspection) {
        val visitor = object : ReadAst.VisitorResilient() {
            override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                val selector = String(node.selector)
                if (selector != "format" && selector != "printf") return true
                val arguments = node.arguments ?: return true
                if (arguments.isEmpty()) return true
                // Le gabarit : PREMIER argument chaîne littérale — la
                // surcharge (Locale, gabarit, …) le place en seconde place.
                var indexTemplate = -1
                for ((index, argument) in arguments.withIndex()) {
                    if (argument is StringLiteral) {
                        indexTemplate = index
                        break
                    }
                }
                if (indexTemplate != 0 && indexTemplate != 1) return true
                val template = arguments[indexTemplate] as StringLiteral
                val text = runCatching { String(template.source()) }.getOrNull() ?: return true
                val specifiers = compterSpecifiers(text)
                if (specifiers < 0) return true // positionnels : silence honnête
                val consommes = arguments.size - 1 - indexTemplate
                if (consommes != specifiers) {
                    reporter.signal(
                        TextRange(node.sourceStart, node.sourceEnd + 1),
                        "La chaîne de format attend $specifiers argument(s), l'appel en fournit $consommes",
                    )
                }
                return true
            }
        }
        ReadAst.traverseResilient(context.tree, visitor)
    }

    /**
     * Le nombre de spécificateurs CONSOMMATEURS de la chaîne ; -1 si la
     * chaîne utilise des index positionnels (`%1$s` — comptage non fiable,
     * silence honnête).
     */
    private fun compterSpecifiers(text: String): Int {
        var total = 0
        var i = 0
        while (i < text.length) {
            if (text[i] != '%') {
                i++
                continue
            }
            i++
            if (i >= text.length) break
            if (text[i] == '%' || text[i] == 'n') {
                i++ // %% et %n ne consomment pas
                continue
            }
            // index positionnel éventuel
            var j = i
            while (j < text.length && text[j].isDigit()) j++
            if (j < text.length && text[j] == '$') return -1
            // flags / largeur / précision
            while (j < text.length && text[j] in "-#+ 0,(<.123456789") j++
            if (j >= text.length) break
            total++
            i = j + 1
        }
        return total
    }
}
