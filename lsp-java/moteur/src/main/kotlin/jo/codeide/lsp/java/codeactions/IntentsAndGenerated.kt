package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.Block
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.IfStatement
import org.eclipse.jdt.internal.compiler.ast.IntLiteral
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.Statement
import org.eclipse.jdt.internal.compiler.ast.StringLiteral
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.ast.TryStatement
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding

/**
 * Le service des INTENTIONS et de la GÉNÉRATION DE CODE (vague V-D —
 * ADR 0027, écarts G-014/G-015) : les ampoules SANS diagnostic de la
 * référence (Alt+Enter jaune) — conversions, extractions rapides,
 * génération par capacités — calculées en LECTURE sur l'arbre RÉSOLU
 * comme des plans déclaratifs [ActionCode] (jamais d'écriture disque).
 *
 * Deux régimes dans UNE réponse `codeAction` :
 *  - les INTENTIONS légères (if→ternaire, extraction de constante,
 *    lambda→référence de méthode, var↔explicite) voyagent avec leurs
 *    éditions — une édition chacune, calcul peu coûteux ;
 *  - les GÉNÉRATEURS (getter/setter, constructeur, equals/hashCode,
 *    toString, stubs d'outrepassement) voyagent DIFFÉRÉS
 *    ([ModCommande.Differee] — clé + positions) : les éditions se
 *    calculent au `codeAction/resolve` (ADR 0027 (f) : rien d'eager,
 *    la liste reste légère).
 *
 * Le déclenchement est CIBLÉ (miroir de la référence) : le caret porte
 * l'intention — sur un CHAMP (getter/setter), sur le NOM DU TYPE
 * (constructeur/equals/hashCode/toString), dans un type à méthodes
 * abstraites manquantes (stubs), sur un littéral, une lambda, une
 * déclaration var ou un if/else symétrique.
 *
 * @param arbre l'arbre RÉSOLU de l'unité (bindings vivants).
 * @param source la source Java complète.
 */
public class ServiceIntents(
    private val tree: org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration?,
    private val source: String,
) {

    /**
     * Les intentions et générateurs applicables à la position.
     *
     * @param debut le début du caret/sélection.
     * @param fin la fin du caret/sélection.
     * @return les actions (intentions EAGER, générateurs DIFFÉRÉS).
     */
    public fun intents(start: Int, end: Int): List<ActionCode> {
        if (tree == null) return emptyList()
        val result = mutableListOf<ActionCode>()
        val position = (if (end > start) start else start.coerceAtMost(source.length))
        result.addAll(intentsLegeres(position))
        result.addAll(generatorsDifferees(position))
        return result
    }

    /**
     * La résolution d'une commande différée (ADR 0027 (f)) : les éditions
     * du générateur désigné — recalculées DÉTERMINISTEMENT depuis la
     * source (même source → mêmes éditions, jamais d'état caché).
     *
     * @param cle la clé du générateur.
     * @param arguments les arguments du générateur.
     * @return les éditions, ou null (clé inconnue / cible disparue —
     *   le document a bougé entre la liste et la résolution).
     */
    public fun resolve(key: String, arguments: List<String>): List<EditText>? {
        if (tree == null) return null
        val positions = arguments.mapNotNull { it.toIntOrNull() }
        return when (key) {
            "generer.getter" -> positions.firstOrNull()?.let { fieldOf(it) }?.let { generateAccessor(it, withSetter = false) }
            "generer.setter" -> positions.firstOrNull()?.let { fieldOf(it) }?.let { generateAccessor(it, withSetter = true, onlySetter = true) }
            "generer.getterSetteur" -> positions.firstOrNull()?.let { fieldOf(it) }?.let { generateAccessor(it, withSetter = true) }
            "generer.constructeur" -> positions.firstOrNull()?.let { typeDe(it) }?.let { generateConstructor(it) }
            "generer.equalsHashcode" -> positions.firstOrNull()?.let { typeDe(it) }?.let { generateEqualsHashcode(it) }
            "generer.toString" -> positions.firstOrNull()?.let { typeDe(it) }?.let { generateToString(it) }
            "generer.outrepasser" -> {
                val type = positions.getOrNull(0)?.let { typeDe(it) } ?: return null
                val missing = manquantesOf(type).getOrNull(positions.getOrNull(1) ?: return null) ?: return null
                generateStub(type, missing.first)
            }
            else -> null
        }
    }

    /**
     * Les STUBS des méthodes abstraites manquantes d'un diagnostic ecj
     * (famille [jo.codeide.lsp.java.codeactions.FamilleProbleme.METHODES_ABSTRAITES],
     * V-D — ADR 0027 (a)) : le type visé et le sélecteur manquant sont
     * portés par les ARGUMENTS STRUCTURÉS du diagnostic (sonde mesurée :
     * args = [run, , java.lang.Runnable, demo.Main]) — la signature
     * complète vient des BINDINGS de la hiérarchie.
     *
     * @param nomType le nom LIISIBLE du type visé (args[3], « demo.Main »).
     * @param selecteur le sélecteur de la méthode manquante (args[0]).
     * @param diagnostic le diagnostic ecj source (l'action le porte — le
     *   cycle P5 vérifie sa disparition).
     * @return l'action EAGER du stub, ou null (type introuvable dans le
     *   fichier / méthode introuvable dans la hiérarchie).
     */
    public fun stubAbstract(nameType: String, selector: String, diagnostic: jo.codeide.lsp.java.diagnostics.Diagnostic): ActionCode? {
        if (tree == null) return null
        val types = mutableListOf<TypeDeclaration>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                types.add(node)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        val type = types.firstOrNull { node ->
            runCatching { node.binding?.readableName()?.let { name -> String(name) } }.getOrNull() == nameType
        } ?: types.firstOrNull { node -> String(node.name) == nameType.substringAfterLast('.') } ?: return null
        val missing = manquantesOf(type).firstOrNull { pair -> String(pair.first.selector) == selector } ?: return null
        val edits = generateStub(type, missing.first)
        if (edits.isEmpty()) return null
        return ActionCode(
            "quickfix.implement.methods",
            "Implémenter « $selector » (stub)",
            ModCommande.EditsText(edits),
            diagnostic,
        )
    }

    // ------------------------------------------------------------------ //
    // Intentions légères (EAGER — une édition chacune)
    // ------------------------------------------------------------------ //

    /** Les intentions applicables au caret. */
    private fun intentsLegeres(position: Int): List<ActionCode> {
        val result = mutableListOf<ActionCode>()
        intentTernary(position)?.let { result.add(it) }
        intentConstante(position)?.let { result.add(it) }
        intentReferenceMethod(position)?.let { result.add(it) }
        intentVar(position)?.let { result.add(it) }
        // P4 — l'entourage (surround with) : le caret dans une
        // instruction TERMINÉE propose les quatre formes de contrôle.
        // Éditions EAGER (voie textuelle — pas d'arbre, pas de différée).
        val entourage = ServiceEntourage(source)
        entourage.instructionAuCaret(position)?.let { instruction ->
            val si: List<EditText> = entourage.entourerSi(instruction)
            val trial: List<EditText> = entourage.entourerTrial(instruction)
            val pour: List<EditText> = entourage.entourerFor(instruction)
            val whileQue: List<EditText> = entourage.entourerWhileQue(instruction)
            result.add(action("refactor.rewrite", "Entourer de if / else", *si.toTypedArray()))
            result.add(action("refactor.rewrite", "Entourer de try / catch", *trial.toTypedArray()))
            result.add(action("refactor.rewrite", "Entourer de for", *pour.toTypedArray()))
            result.add(action("refactor.rewrite", "Entourer de while", *whileQue.toTypedArray()))
        }
        return result
    }

    /** `if/else` symétrique → ternaire (deux return ou deux affectations). */
    private fun intentTernary(position: Int): ActionCode? {
        val si = findEnclos<IfStatement>(position) ?: return null
        si.elseStatement ?: return null
        // Les branches entre accolades sont des BLOCS mono-instruction —
        // le retour vit dedans (déballage avant l'épreuve).
        val alors = instructionNue(si.thenStatement) as? ReturnStatement ?: return null
        val sinon = instructionNue(si.elseStatement) as? ReturnStatement ?: return null
        val valueAlors = alors.expression ?: return null
        val valueElse = sinon.expression ?: return null
        val replacement = "return ${text(si.condition)} ? ${text(valueAlors)} : ${text(valueElse)};"
        return action(
            "refactor.rewrite",
            "Remplacer if/else par un opérateur ternaire",
            EditText(si.sourceStart, si.sourceEnd + 1 - si.sourceStart, replacement),
        )
    }

    /** L'instruction nue d'une branche (déballage du bloc mono-instruction). */
    private fun instructionNue(instruction: Statement?): Statement? {
        if (instruction is Block) {
            val contenu = instruction.statements
            if (contenu != null && contenu.size == 1) return contenu[0]
        }
        return instruction
    }

    /** Littéral au caret → constante de classe. */
    private fun intentConstante(position: Int): ActionCode? {
        val literal = literalEnclos(position) ?: return null
        val textLiteral = text(literal)
        val type = when (literal) {
            is StringLiteral -> "String"
            else -> "int"
        }
        val name = if (literal is StringLiteral) {
            "CHAINE_" + textLiteral.trim('"').uppercase().map { c -> if (c.isLetterOrDigit()) c else '_' }
                .joinToString("").take(24).trimEnd('_')
        } else {
            "CONSTANTE_" + textLiteral.removeSuffix("L")
        }
        if (name.endsWith('_') || name.length < 9) return null // nom trop pauvre : silence honnête
        val typeEnglobant = typeEnclosant(position) ?: return null
        val ancre = ancreOfMember(typeEnglobant)
        val declaration = "${indentationOf(ancre)}private static final $type $name = $textLiteral;\n"
        return action(
            "refactor.extract",
            "Extraire la constante « $name »",
            EditText(ancre, 0, declaration),
            EditText(literal.sourceStart, literal.sourceEnd + 1 - literal.sourceStart, name),
        )
    }

    /** Lambda à un paramètre `x -> x.m()` → référence de méthode `T::m`. */
    private fun intentReferenceMethod(position: Int): ActionCode? {
        // Chercher la lambda englobante (plage du nœud) puis éprouver son corps.
        val lambdas = mutableListOf<LambdaExpression>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitLambda(node: LambdaExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                lambdas.add(node)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        val lambda = lambdas.firstOrNull { position >= it.sourceStart && position <= it.sourceEnd } ?: return null
        val body = (lambda.body as? Expression) ?: return null
        val sending = body as? MessageSend ?: return null
        val arguments = lambda.arguments ?: return null
        if (sending.arguments?.isNotEmpty() == true) {
            // `(a, b) -> a.plus(b)` : les arguments du DOIVENT être les
            // paramètres restants, dans l'ordre.
            if (sending.arguments.size != arguments.size - 1) return null
            sending.arguments.forEachIndexed { index, argument ->
                val attendu = arguments[index + 1]
                if (argument !is SingleNameReference || String(argument.token) != String(attendu.name)) return null
            }
        }
        val receiver = sending.receiver
        val typeReceiver: String?
        var prefix = ""
        when {
            receiver is SingleNameReference && arguments.size == 1 && String(receiver.token) == String(arguments[0].name) -> {
                typeReceiver = runCatching {
                    receiver.resolvedType?.readableName()?.let { String(it) }
                }.getOrNull()
            }
            receiver is org.eclipse.jdt.internal.compiler.ast.ThisReference && sending.arguments?.isEmpty() == true -> {
                typeReceiver = "this"
                prefix = "this::"
            }
            else -> return null
        }
        if (typeReceiver == null) return null
        // java.lang est auto-importé : le nom SIMPLE suffit (l'idiome de la
        // référence) ; hors java.lang, le nom QUALIFIÉ garantit le compile.
        val receiverSimple = if (typeReceiver.startsWith("java.lang.") && typeReceiver.count { it == '.' } == 2) {
            typeReceiver.substringAfterLast('.')
        } else {
            typeReceiver
        }
        val target = if (prefix.isEmpty()) "$receiverSimple::" else prefix
        return action(
            "refactor.rewrite",
            "Remplacer la lambda par « $target${String(sending.selector)} »",
            EditText(lambda.sourceStart, lambda.sourceEnd + 1 - lambda.sourceStart, "$target${String(sending.selector)}"),
        )
    }

    /** Déclaration locale au caret : `String x = …` ↔ `var x = …`. */
    private fun intentVar(position: Int): ActionCode? {
        val locales = mutableListOf<LocalDeclaration>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                locales.add(node)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        val locale = locales.firstOrNull {
            position >= it.declarationSourceStart && position <= it.declarationSourceEnd && it.initialization != null
        } ?: return null
        val textType = text(locale.type)
        if (textType == "var") {
            val type = runCatching { locale.binding?.type?.readableName()?.let { String(it) } }.getOrNull() ?: return null
            return action(
                "refactor.rewrite",
                "Typer explicitement (« $type »)",
                EditText(locale.type.sourceStart, locale.type.sourceEnd + 1 - locale.type.sourceStart, type),
            )
        }
        // `String x = "a";` → var : seulement si le type déclaré EST le type
        // résolu de l'initialisateur (Object x = "a" changerait de sémantique).
        val typeDeclare = runCatching { locale.type.resolvedType?.readableName()?.let { String(it) } }.getOrNull()
        val typeInitial = runCatching { locale.initialization?.resolvedType?.readableName()?.let { String(it) } }.getOrNull()
        if (typeDeclare == null || typeInitial == null || typeDeclare != typeInitial) return null
        if (locale.initialization is org.eclipse.jdt.internal.compiler.ast.ArrayInitializer) return null
        return action(
            "refactor.rewrite",
            "Remplacer le type par « var »",
            EditText(locale.type.sourceStart, locale.type.sourceEnd + 1 - locale.type.sourceStart, "var"),
        )
    }

    // ------------------------------------------------------------------ //
    // Générateurs (DIFFÉRÉS — clé + positions, éditions au resolve)
    // ------------------------------------------------------------------ //

    /** Les générateurs applicables au caret (actions sans édits, avec clé). */
    private fun generatorsDifferees(position: Int): List<ActionCode> {
        val result = mutableListOf<ActionCode>()
        // Getter/setter : le caret porte un champ d'instance.
        fieldOf(position)?.let { field ->
            if (!isStatic(field)) {
                val nameField = String(field.name)
                result.add(
                    ActionCode(
                        "source.generate.getter",
                        "Générer le getter « ${nameAccessor(field)} »",
                        ModCommande.Differee("generer.getter", listOf(field.declarationSourceStart.toString())),
                    ),
                )
                if (!isFinal(field)) {
                    result.add(
                        ActionCode(
                            "source.generate.setter",
                            "Générer le setter « set${nameField.replaceFirstChar { it.uppercase() }} »",
                            ModCommande.Differee("generer.setter", listOf(field.declarationSourceStart.toString())),
                        ),
                    )
                    result.add(
                        ActionCode(
                            "source.generate.getterSetteur",
                            "Générer getter et setter de « $nameField »",
                            ModCommande.Differee("generer.getterSetteur", listOf(field.declarationSourceStart.toString())),
                        ),
                    )
                }
            }
        }
        // Constructeur/equals/hashCode/toString : le caret porte le NOM du type.
        typeAuName(position)?.let { type ->
            // P5 (15/11/2026) — la garde constructeur : un type qui a DÉJÀ
            // un constructeur (quelconque — la forme générée dépend des
            // champs, pas de lui) ne voit plus l'action ; la générer
            // produirait un DOUBLON de constructeur par défaut ou une
            // surcharge accidentelle. IntelliJ fait de même (l'action
            // LISTE les constructeurs existants ; ici on ne génère que
            // la forme « tous les champs », la garde la plus honnête).
            if (fieldsInstance(type).isNotEmpty() && !aConstructor(type)) {
                result.add(ActionCode("source.generate.constructor", "Générer le constructeur", ModCommande.Differee("generer.constructeur", listOf(type.declarationSourceStart.toString()))))
            }
            if (!declare(type, "equals") || !declare(type, "hashCode")) {
                result.add(ActionCode("source.generate.equalsHashcode", "Générer equals() et hashCode()", ModCommande.Differee("generer.equalsHashcode", listOf(type.declarationSourceStart.toString()))))
            }
            if (!declare(type, "toString")) {
                result.add(ActionCode("source.generate.toString", "Générer toString()", ModCommande.Differee("generer.toString", listOf(type.declarationSourceStart.toString()))))
            }
        }
        // Stubs : le type englobant a des méthodes abstraites manquantes.
        typeEnclosant(position)?.let { type ->
            val manquantes = manquantesOf(type)
            if (manquantes.isNotEmpty()) {
                manquantes.take(8).forEachIndexed { rank, (method, _) ->
                    result.add(
                        ActionCode(
                            "source.generate.override",
                            "Implémenter « ${String(method.selector)}${signatureCourte(method)} »",
                            ModCommande.Differee("generer.outrepasser", listOf(type.declarationSourceStart.toString(), rank.toString())),
                        ),
                    )
                }
            }
        }
        return result
    }

    /** Le texte du getter (et setter) d'un champ — insertion après le champ. */
    private fun generateAccessor(field: FieldDeclaration, withSetter: Boolean, onlySetter: Boolean = false): List<EditText> {
        val nameField = String(field.name)
        val typeField = text(field.type)
        val indent = indentationOf(field.declarationSourceStart)
        val ancre = endOfLine(field.declarationSourceEnd)
        val textGenerated = buildString {
            if (!onlySetter) {
                append(indent)
                append("public ")
                append(typeField)
                append(" ")
                append(nameAccessor(field))
                append("() {\n")
                append(indent)
                append("    return ")
                append(nameField)
                append(";\n")
                append(indent)
                append("}\n")
            }
            if (withSetter && !isFinal(field)) {
                if (isNotEmpty()) append("\n")
                append(indent)
                append("public void set")
                append(nameField.replaceFirstChar { it.uppercase() })
                append("(")
                append(typeField)
                append(" ")
                append(nameField)
                append(") {\n")
                append(indent)
                append("    this.")
                append(nameField)
                append(" = ")
                append(nameField)
                append(";\n")
                append(indent)
                append("}\n")
            }
        }
        return listOf(EditText(ancre, 0, textGenerated))
    }

    /** Le constructeur assignant tous les champs d'instance. */
    private fun generateConstructor(type: TypeDeclaration): List<EditText> {
        val fields = fieldsInstance(type)
        if (fields.isEmpty()) return emptyList()
        val nameType = String(type.name)
        val indent = indentOfMember(type)
        val textGenerated = buildString {
            append(indent)
            append("public ")
            append(nameType)
            append("(")
            append(fields.joinToString(", ") { field -> "${text(field.type)} ${String(field.name)}" })
            append(") {\n")
            for (field in fields) {
                append(indent)
                append("    this.")
                append(String(field.name))
                append(" = ")
                append(String(field.name))
                append(";\n")
            }
            append(indent)
            append("}\n")
        }
        return listOf(EditText(ancreOfMember(type), 0, textGenerated))
    }

    /** equals() + hashCode() sur les champs d'instance (java.util.Objects). */
    private fun generateEqualsHashcode(type: TypeDeclaration): List<EditText> {
        val fields = fieldsInstance(type)
        if (fields.isEmpty()) return emptyList()
        val nameType = String(type.name)
        val indent = indentOfMember(type)
        val textGenerated = buildString {
            append(indent)
            append("@Override\n")
            append(indent)
            append("public boolean equals(Object autre) {\n")
            append(indent)
            append("    if (this == autre) return true;\n")
            append(indent)
            append("    if (autre == null || getClass() != autre.getClass()) return false;\n")
            append(indent)
            append("    ")
            append(nameType)
            append(" cela = (")
            append(nameType)
            append(") autre;\n")
            append(indent)
            append("    return ")
            append(fields.joinToString(" && ") { field -> comparaisonEquality(field, "cela") })
            append(";\n")
            append(indent)
            append("}\n")
            append("\n")
            append(indent)
            append("@Override\n")
            append(indent)
            append("public int hashCode() {\n")
            append(indent)
            append("    return java.util.Objects.hash(")
            append(fields.joinToString(", ") { field -> String(field.name) })
            append(");\n")
            append(indent)
            append("}\n")
        }
        return listOf(EditText(ancreOfMember(type), 0, textGenerated))
    }

    /** toString() « Nom{champ=valeur, …} » sur les champs d'instance. */
    private fun generateToString(type: TypeDeclaration): List<EditText> {
        val fields = fieldsInstance(type)
        if (fields.isEmpty()) return emptyList()
        val nameType = String(type.name)
        val indent = indentOfMember(type)
        val textGenerated = buildString {
            append(indent)
            append("@Override\n")
            append(indent)
            append("public String toString() {\n")
            append(indent)
            append("    return \"")
            append(nameType)
            append("{")
            append(fields.joinToString(", ") { field -> "${String(field.name)}=\" + ${String(field.name)} + \"" })
            append("}\";\n")
            append(indent)
            append("}\n")
        }
        return listOf(EditText(ancreOfMember(type), 0, textGenerated))
    }

    /** Le stub d'une méthode abstraite manquante (valeur par défaut + TODO). */
    private fun generateStub(type: TypeDeclaration, method: MethodBinding): List<EditText> {
        val indent = indentOfMember(type)
        val parameters = method.parameters?.mapIndexed { index, parameter ->
            "${String(parameter.readableName())} arg$index"
        } ?: emptyList()
        val result = runCatching {
            val typeResult = method.returnType
            if (typeResult == null) "void" else String(typeResult.readableName())
        }.getOrDefault("void")
        val textGenerated = buildString {
            append(indent)
            append("@Override\n")
            append(indent)
            append("public ")
            append(result)
            append(" ")
            append(String(method.selector))
            append("(")
            append(parameters.joinToString(", "))
            append(") {\n")
            append(indent)
            append("    // TODO : implémenter\n")
            when {
                result == "void" -> {}
                result == "boolean" -> append(indent).append("    return false;\n")
                result in setOf("int", "long", "short", "byte", "char", "float", "double") -> append(indent).append("    return 0;\n")
                else -> append(indent).append("    return null;\n")
            }
            append(indent)
            append("}\n")
        }
        return listOf(EditText(ancreOfMember(type), 0, textGenerated))
    }

    // ------------------------------------------------------------------ //
    // Auxiliaires de localisation et de texte
    // ------------------------------------------------------------------ //

    /** Le nom du getter d'un champ (is pour boolean, get sinon). */
    private fun nameAccessor(field: FieldDeclaration): String {
        val name = String(field.name).replaceFirstChar { it.uppercase() }
        val type = text(field.type)
        return if (type == "boolean") "is$name" else "get$name"
    }

    /** La comparaison d'égalité d'un champ (== primitif, Objects sinon). */
    private fun comparaisonEquality(field: FieldDeclaration, target: String): String {
        val name = String(field.name)
        val type = text(field.type)
        return when {
            type in setOf("int", "long", "short", "byte", "char", "float", "double", "boolean") -> "$name == $target.$name"
            type.endsWith("[]") -> "java.util.Arrays.deepEquals($name, $target.$name)"
            else -> "java.util.Objects.equals($name, $target.$name)"
        }
    }

    /** Les champs d'INSTANCE du type (ni statiques). */
    private fun fieldsInstance(type: TypeDeclaration): List<FieldDeclaration> =
        type.fields?.filter { !isStatic(it) }.orEmpty()

    /** Vrai ssi le type déclare déjà un membre de ce sélecteur. */
    private fun declare(type: TypeDeclaration, selector: String): Boolean =
        type.methods?.any { String(it.selector) == selector } == true

    /** Vrai ssi le type a DÉJÀ un constructeur EXPLICITE (garde P5).
     *  MESURÉ : ecj SYNTHÉTISE le constructeur par défaut dans l'AST
     *  (type.methods contient un ConstructorDeclaration même sans
     *  constructeur écrit, sa plage recouvre le nom de la classe) —
     *  le drapeau ASTNode.IsDefaultConstructor (bit 128 de `bits`)
     *  seul le distingue. */
    private fun aConstructor(type: TypeDeclaration): Boolean =
        type.methods?.any {
            it.isConstructor() && (it.bits and org.eclipse.jdt.internal.compiler.ast.ASTNode.IsDefaultConstructor) == 0
        } == true

    /** Vrai ssi le champ est statique (modificateurs ecj). */
    private fun isStatic(field: FieldDeclaration): Boolean =
        (field.modifiers and org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants.AccStatic) != 0

    /** Vrai ssi le champ est final (pas de setter). */
    private fun isFinal(field: FieldDeclaration): Boolean =
        (field.modifiers and org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants.AccFinal) != 0

    /**
     * Les méthodes ABSTRAITES manquantes du type : déclarées dans les
     * supertypes, sans implémentation concrète dans la hiérarchie —
     * liste DÉTERMINISTE (ordre de collecte de la hiérarchie, dédoublonnée
     * par (sélecteur, arité)) pour que la clé différée soit stable.
     */
    private fun manquantesOf(type: TypeDeclaration): List<Pair<MethodBinding, String>> {
        val link = runCatching { type.binding }.getOrNull() ?: return emptyList()
        val candidates = LinkedHashMap<String, MethodBinding>()
        fun visit(supertype: ReferenceBinding?, vus: MutableSet<String>) {
            if (supertype == null) return
            val name = runCatching { String(supertype.readableName()) }.getOrNull() ?: return
            if (name in vus) return
            vus.add(name)
            if (name == "java.lang.Object") return
            for (method in runCatching { supertype.methods() }.getOrDefault(emptyArray())) {
                runCatching {
                    if (method.isAbstract && !method.isStatic && !method.isConstructor()) {
                        val key = "${String(method.selector)}\u0000${method.parameters?.size ?: 0}"
                        candidates.putIfAbsent(key, method)
                    }
                }
            }
            visit(runCatching { supertype.superclass() }.getOrNull(), vus)
            for (abstract in runCatching { supertype.superInterfaces() }.getOrDefault(emptyArray())) {
                visit(abstract, vus)
            }
        }
        visit(runCatching { link.superclass() }.getOrNull(), mutableSetOf())
        for (abstract in runCatching { link.superInterfaces() }.getOrDefault(emptyArray())) {
            visit(abstract, mutableSetOf())
        }
        val result = mutableListOf<Pair<MethodBinding, String>>()
        for ((key, method) in candidates) {
            val concrete = runCatching {
                link.getExactMethod(method.selector, method.parameters, tree?.scope)?.takeIf { !it.isAbstract }
            }.getOrNull()
            if (concrete == null) {
                result.add(method to key)
            }
        }
        return result
    }

    /** La signature courte d'une méthode pour un titre. */
    private fun signatureCourte(method: MethodBinding): String {
        val names = method.parameters?.map { String(it.readableName()).substringAfterLast('.') }.orEmpty()
        return "(" + names.joinToString(", ") + ")"
    }

    /** Le champ d'instance dont la déclaration porte la position. */
    private fun fieldOf(position: Int): FieldDeclaration? {
        val fields = mutableListOf<FieldDeclaration>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
                fields.add(node)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return fields.firstOrNull { position >= it.declarationSourceStart && position <= it.declarationSourceEnd }
    }

    /** Le type dont la déclaration porte la position (innermost). */
    private fun typeDe(position: Int): TypeDeclaration? {
        val types = mutableListOf<TypeDeclaration>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                types.add(node)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return types.filter { position >= it.declarationSourceStart && position <= it.declarationSourceEnd }
            .minByOrNull { it.declarationSourceEnd - it.declarationSourceStart }
    }

    /** Le type dont le NOM porte la position (déclencheur ciblé des générateurs). */
    private fun typeAuName(position: Int): TypeDeclaration? {
        val types = mutableListOf<TypeDeclaration>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                types.add(node)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return types.firstOrNull { type ->
            val name = String(type.name)
            val rangeName = rangeNameOf(type, name)
            rangeName != null && position >= rangeName.first && position <= rangeName.last + 1
        }
    }

    /** La plage du NOM déclaré d'un type (recherche après l'en-tête). */
    private fun rangeNameOf(type: TypeDeclaration, name: String): IntRange? {
        val end = type.bodyStart.coerceAtMost(source.length)
        var index = type.sourceStart
        while (index < end) {
            index = source.indexOf(name, index)
            if (index < 0 || index >= end) return null
            val before = index - 1
            val after = index + name.length
            val boundBefore = before < 0 || !source[before].isLetterOrDigit() && source[before] != '_' && source[before] != '.'
            val boundAfter = after >= source.length || !source[after].isLetterOrDigit() && source[after] != '_'
            if (boundBefore && boundAfter) return index..(index + name.length - 1)
            index += name.length
        }
        return null
    }

    /** Le type englobant la position (innermost). */
    private fun typeEnclosant(position: Int): TypeDeclaration? = typeDe(position)

    /** L'ancre d'insertion des membres : début de ligne du PREMIER membre. */
    private fun ancreOfMember(type: TypeDeclaration): Int {
        val first = firstMemberOf(type)
        if (first == null) {
            // Corps vide : après l'accolade ouvrante, ligne propre.
            return endOfLine(type.bodyStart - 1)
        }
        return startOfLine(first)
    }

    /** L'indentation d'insertion des membres (celle du premier membre). */
    private fun indentOfMember(type: TypeDeclaration): String {
        val first = firstMemberOf(type)
        if (first == null) return indentationOf(type.sourceStart) + "    "
        return indentationOf(first)
    }

    /** Le début du premier membre déclaré du type (champ ou méthode). */
    private fun firstMemberOf(type: TypeDeclaration): Int? {
        // Les membres RÉELS vivent dans le corps (≥ bodyStart) — ecj ajoute
        // un constructeur PAR DÉFAUT à type.methods, positionné sur le NOM
        // du type (hors corps) : il ne compte JAMAIS comme ancre.
        val field = type.fields?.filter { it.declarationSourceStart >= type.bodyStart }?.minOfOrNull { it.declarationSourceStart }
        val method = type.methods?.filter { it.declarationSourceStart >= type.bodyStart }?.minOfOrNull { it.declarationSourceStart }
        return listOfNotNull(field, method).minOrNull()
    }

    /** Le littéral numérique ou chaîne couvrant la position. */
    private fun literalEnclos(position: Int): Expression? {
        val literals = mutableListOf<Expression>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitBinary(node: org.eclipse.jdt.internal.compiler.ast.BinaryExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching {
                    if (node.left is IntLiteral || node.left is StringLiteral) literals.add(node.left)
                    if (node.right is IntLiteral || node.right is StringLiteral) literals.add(node.right)
                }
                return true
            }

            override fun visitResult(node: ReturnStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching { addLiteral(node.expression) }
                return true
            }

            override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching { addLiteral(node.initialization) }
                return true
            }

            override fun visitAssignment(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching { addLiteral(node.expression) }
                return true
            }

            override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                runCatching { node.arguments?.forEach { addLiteral(it) } }
                return true
            }

            private fun addLiteral(expression: Expression?) {
                when (expression) {
                    is IntLiteral -> literals.add(expression)
                    is StringLiteral -> literals.add(expression)
                    is org.eclipse.jdt.internal.compiler.ast.LongLiteral -> literals.add(expression)
                    is org.eclipse.jdt.internal.compiler.ast.DoubleLiteral -> literals.add(expression)
                    else -> {}
                }
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return literals.firstOrNull { position >= it.sourceStart && position <= it.sourceEnd + 1 }
    }

    /** Le nœud du type demandé couvrant la position (instructions recursives). */
    private inline fun <reified T : org.eclipse.jdt.internal.compiler.ast.ASTNode> findEnclos(position: Int): T? {
        val instructions = mutableListOf<Statement>()
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                collectInstructions(node.statements, instructions)
                return true
            }

            override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                collectInstructions(node.statements, instructions)
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return instructions.filterIsInstance<T>().firstOrNull { position >= it.sourceStart && position <= it.sourceEnd + 1 }
    }

    /** La collecte récursive des instructions (blocs, if, try). */
    private fun collectInstructions(instructions: Array<Statement>?, output: MutableList<Statement>) {
        for (instruction in instructions ?: emptyArray()) {
            output.add(instruction)
            when (instruction) {
                is Block -> collectInstructions(instruction.statements, output)
                is IfStatement -> {
                    collectInstructions(arrayOf(instruction.thenStatement).filterNotNull().toTypedArray(), output)
                    instruction.elseStatement?.let { collectInstructions(arrayOf(it), output) }
                }
                is TryStatement -> {
                    collectInstructions(instruction.tryBlock?.statements, output)
                    collectInstructions(instruction.finallyBlock?.statements, output)
                    for (bloc in instruction.catchBlocks ?: emptyArray()) {
                        collectInstructions(bloc.statements, output)
                    }
                }
                else -> {}
            }
        }
    }

    /** Le texte source d'un nœud. */
    private fun text(node: org.eclipse.jdt.internal.compiler.ast.ASTNode): String =
        source.substring(node.sourceStart.coerceIn(0, source.length), (node.sourceEnd + 1).coerceIn(0, source.length))

    /** L'indentation de la ligne d'un offset. */
    private fun indentationOf(offset: Int): String {
        val start = startOfLine(offset)
        return source.substring(start, offset.coerceAtMost(source.length)).takeWhile { it == ' ' || it == '\t' }
    }

    /** Le début de ligne (après \n) d'un offset. */
    private fun startOfLine(offset: Int): Int = source.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)) + 1

    /** La fin de ligne (y compris \n) d'un offset. */
    private fun endOfLine(offset: Int): Int {
        val end = source.indexOf('\n', offset)
        return if (end < 0) source.length else end + 1
    }

    /** Une action EAGER avec ses éditions. */
    private fun action(kind: String, title: String, vararg edits: EditText): ActionCode =
        ActionCode(kind, title, ModCommande.EditsText(edits.toList()))
}
