package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.AND_AND_Expression
import org.eclipse.jdt.internal.compiler.ast.ASTNode
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Argument
import org.eclipse.jdt.internal.compiler.ast.ArrayAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.ArrayInitializer
import org.eclipse.jdt.internal.compiler.ast.ArrayReference
import org.eclipse.jdt.internal.compiler.ast.AssertStatement
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.BinaryExpression
import org.eclipse.jdt.internal.compiler.ast.Block
import org.eclipse.jdt.internal.compiler.ast.BreakStatement
import org.eclipse.jdt.internal.compiler.ast.CaseStatement
import org.eclipse.jdt.internal.compiler.ast.CastExpression
import org.eclipse.jdt.internal.compiler.ast.CharLiteral
import org.eclipse.jdt.internal.compiler.ast.ClassLiteralAccess
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.CompoundAssignment
import org.eclipse.jdt.internal.compiler.ast.ConditionalExpression
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration
import org.eclipse.jdt.internal.compiler.ast.ContinueStatement
import org.eclipse.jdt.internal.compiler.ast.DoStatement
import org.eclipse.jdt.internal.compiler.ast.DoubleLiteral
import org.eclipse.jdt.internal.compiler.ast.EmptyStatement
import org.eclipse.jdt.internal.compiler.ast.EqualExpression
import org.eclipse.jdt.internal.compiler.ast.ExplicitConstructorCall
import org.eclipse.jdt.internal.compiler.ast.Expression
import org.eclipse.jdt.internal.compiler.ast.ExtendedStringLiteral
import org.eclipse.jdt.internal.compiler.ast.FalseLiteral
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.FloatLiteral
import org.eclipse.jdt.internal.compiler.ast.ForStatement
import org.eclipse.jdt.internal.compiler.ast.ForeachStatement
import org.eclipse.jdt.internal.compiler.ast.IfStatement
import org.eclipse.jdt.internal.compiler.ast.InstanceOfExpression
import org.eclipse.jdt.internal.compiler.ast.IntLiteral
import org.eclipse.jdt.internal.compiler.ast.LabeledStatement
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.LongLiteral
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.NullLiteral
import org.eclipse.jdt.internal.compiler.ast.OR_OR_Expression
import org.eclipse.jdt.internal.compiler.ast.PostfixExpression
import org.eclipse.jdt.internal.compiler.ast.PrefixExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedSuperReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedThisReference
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.Statement
import org.eclipse.jdt.internal.compiler.ast.StringLiteral
import org.eclipse.jdt.internal.compiler.ast.StringLiteralConcatenation
import org.eclipse.jdt.internal.compiler.ast.SuperReference
import org.eclipse.jdt.internal.compiler.ast.SwitchStatement
import org.eclipse.jdt.internal.compiler.ast.SynchronizedStatement
import org.eclipse.jdt.internal.compiler.ast.ThisReference
import org.eclipse.jdt.internal.compiler.ast.ThrowStatement
import org.eclipse.jdt.internal.compiler.ast.TrueLiteral
import org.eclipse.jdt.internal.compiler.ast.TryStatement
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.ast.UnaryExpression
import org.eclipse.jdt.internal.compiler.ast.WhileStatement
import org.eclipse.jdt.internal.compiler.ast.YieldStatement
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding

/**
 * Les REFACTORINGS LOURDS de la vague V-D tranche 2 (ADR 0027 (e) —
 * « extract variable/constant puis method, inline, safe delete ») :
 * calculés en LECTURE sur l'arbre RÉSOLU comme des plans déclaratifs
 * [ActionCode] (jamais d'écriture disque), voyagent DIFFÉRÉS
 * ([ModCommande.Differee] : clé + positions, éditions au
 * `codeAction/resolve` — recalcul DÉTERMINISTE depuis la source).
 *
 * Heuristiques de la référence (ADR 0027, `02-reference…` §A5) :
 *  - **extract method** : une SORTIE au plus, ENTRÉES bornées (les locales
 *    lues avant toute écriture deviennent des paramètres, ordre de première
 *    lecture), JAMAIS de contrôle de flux non local (`return`,
 *    `break`/`continue`) dans la sélection ;
 *  - **safe delete** : les USAGES ferment la porte (socle ADR 0028) — la
 *    DÉTECTION est multi-fichiers, la SUPPRESSION est mono-fichier (la
 *    déclaration vit toujours dans le fichier courant) ; la garde vit au
 *    niveau moteur ([MoteurJava.suppressionSure]) ;
 *  - **refus honnête** (R1) : plutôt qu'une transformation fausse,
 *    l'action n'est pas servie — extraction d'une expression en position
 *    paresseuse (opérande de `&&`/`||`, branche de ternaire, condition de
 *    boucle, `assert`), inline multi-usage d'un initialisateur à effets,
 *    deux sorties, méthode qui outrepasse…
 *
 * Les kinds sont les formes hiérarchiques LSP 3.17 :
 * `refactor.extract.variable`, `refactor.extract.constant`,
 * `refactor.extract.function`, `refactor.inline.variable`,
 * `refactor.inline.constant`, `refactor.rewrite.delete`.
 *
 * Pièges ecj MESURÉS au banc (sonde V-D2) : `declarationSourceEnd` d'une
 * locale/méthode AVALE le `;`/`}` final ; un instruction-expression
 * (envoi, affectation, incrément) ne porte PAS son `;` dans ses bornes ;
 * le CORPS d'une méthode n'est PAS un nœud Block (les instructions de haut
 * niveau ont la méthode pour conteneur) ; ecj ne pose pas de lien parent —
 * les relations se calculent par plage.
 *
 * @param arbre l'arbre RÉSOLU de l'unité (bindings vivants).
 * @param source la source Java complète.
 */
public class ServiceRefactorings(
    private val tree: CompilationUnitDeclaration?,
    private val source: String,
) {

    /** La structure collectée en UNE traversée (lazy — payée au premier usage). */
    private val structure: Structure by lazy {
        val s = Structure()
        ReadAst.traverseResilient(tree, s)
        s
    }

    // ------------------------------------------------------------------ //
    // Liste des actions (clés + positions — éditions au resolve)
    // ------------------------------------------------------------------ //

    /**
     * Les refactorings applicables au caret/sélection.
     *
     * @param debut le début du caret/sélection.
     * @param fin la fin du caret/sélection (strictement supérieure à debut
     *   pour une SÉLECTION — les extractions ne se servent QUE sur sélection
     *   réelle, miroir de la référence : l'ampoule au caret simple porte les
     *   intentions légères de la tranche 1).
     * @return les actions (différées ; vide si rien ne s'applique).
     */
    public fun refactorings(start: Int, end: Int): List<ActionCode> {
        if (tree == null) return emptyList()
        val result = mutableListOf<ActionCode>()
        if (end > start) {
            val (d, f) = rogneBlanc(start, end)
            // Extract VARIABLE : expression couverte, en code DROIT (la
            // déclaration s'insère AVANT l'instruction de bloc porteuse).
            if (d < f && extractVariableEdits(d, f) != null) {
                result.add(ActionCode("refactor.extract.variable", "Extraire la variable", ModCommande.Differee(KEY_EXTRACT_VARIABLE, listOf(d.toString(), f.toString()))))
            }
            if (d < f && extractConstanteEdits(d, f) != null) {
                result.add(ActionCode("refactor.extract.constant", "Extraire la constante", ModCommande.Differee(KEY_EXTRACT_CONSTANTE, listOf(d.toString(), f.toString()))))
            }
            // Extract MÉTHODE : expression couverte (l'appel reste SUR PLACE,
            // l'ordre d'évaluation est préservé) ou plage d'instructions.
            if (d < f && extractMethodEdits(d, f) != null) {
                result.add(ActionCode("refactor.extract.function", "Extraire la méthode", ModCommande.Differee(KEY_EXTRACT_METHOD, listOf(d.toString(), f.toString()))))
            }
        } else {
            val position = start.coerceIn(0, source.length)
            // V-D3 — CHANGE SIGNATURE : le caret porte un PARAMÈTRE non
            // utilisé, non varargs, hors hiérarchie (les gardes locales
            // peu coûteuses ; le graphe des appelants se paie au resolve,
            // ADR 0027 (f)).
            if (ServiceChangeSignature(tree, source, "").servable(position) != null) {
                val nameParameter = nameParameterAu(position) ?: ""
                result.add(
                    ActionCode(
                        "refactor.rewrite.signature",
                        "Supprimer le paramètre « $nameParameter »",
                        ModCommande.Differee(KEY_REMOVE_PARAMETER, listOf(position.toString())),
                    ),
                )
            }
            // Complément de catalogue (ADR 0032) — RÉORDONNANCEMENT : le
            // caret porte un paramètre dont le VOISIN existe (le paramètre
            // PEUT être utilisé — il se déplace avec ses lectures).
            ServiceChangeSignature(tree, source, "").moveServable(position)?.let { possible ->
                val nameParameter = possible.target.name
                if (possible.left) {
                    result.add(
                        ActionCode(
                            "refactor.rewrite.signature",
                            "Déplacer le paramètre « $nameParameter » vers la gauche",
                            ModCommande.Differee(KEY_MOVE_PARAMETER, listOf(position.toString(), "-1")),
                        ),
                    )
                }
                if (possible.right) {
                    result.add(
                        ActionCode(
                            "refactor.rewrite.signature",
                            "Déplacer le paramètre « $nameParameter » vers la droite",
                            ModCommande.Differee(KEY_MOVE_PARAMETER, listOf(position.toString(), "1")),
                        ),
                    )
                }
            }
            // Inline VARIABLE : le caret porte une locale initialisée
            // (les RÉAFFECTATIONS ferment la porte — une variable écrite
            // ne se met pas en ligne).
            mettreEnLineEdits(position)?.let { edits ->
                val name = nameLocaleAu(position) ?: ""
                val title = if (edits.size == 1) "Supprimer la variable inutilisée « $name »" else "Mettre « $name » en ligne"
                result.add(ActionCode("refactor.inline.variable", title, ModCommande.Differee(KEY_METTRE_EN_LINE, listOf(position.toString()))))
            }
            // Inline CONSTANTE : le caret porte un champ static final à
            // initialisateur constant — la variante PROJET (multi-fichiers,
            // V-D3) : chaque usage du PROJET reçoit la valeur, la garde
            // mono-fichier de la tranche 2 est LEVÉE.
            if (mettreEnLineConstanteEdits(position) != null) {
                result.add(ActionCode("refactor.inline.constant", "Mettre la constante en ligne", ModCommande.Differee(KEY_METTRE_EN_LINE_CONSTANTE_PROJECT, listOf(position.toString()))))
            }
            // Safe DELETE : le caret porte une déclaration supprimable —
            // la garde des USAGES (multi-fichiers, exhaustive) vit au RESOLVE
            // (ADR 0027 (f) : rien d'eager).
            targetRemoval(position)?.let { target ->
                if (target.refusal == null) {
                    result.add(ActionCode("refactor.rewrite.delete", "Supprimer « ${target.name} » sans danger", ModCommande.Differee(KEY_REMOVE_SURE, listOf(position.toString()))))
                } else if (target.refusal == "override") {
                    // V-D3 — SUPPRESSION HIÉRARCHIQUE : la méthode
                    // OUTREPASSE (refus tranche 2) — la chaîne ENTIÈRE se
                    // supprime (la cible, sa outrépassée, ses
                    // outrépassantes), la garde des usages au resolve.
                    result.add(
                        ActionCode(
                            "refactor.rewrite.delete",
                            "Supprimer « ${target.name} » et sa hiérarchie",
                            ModCommande.Differee(KEY_REMOVE_HIERARCHICAL, listOf(position.toString())),
                        ),
                    )
                }
            }
        }
        return result
    }

    /**
     * La RÉSOLUTION d'une commande différée de refactoring : les éditions
     * recalculées DÉTERMINISTEMENT depuis la source. Les clés
     * [CLE_SUPPRIMER_SURE] et [CLE_METTRE_EN_LIGNE_CONSTANTE] exigent la
     * garde des usages MULTI-FICHIERS : elles vivent au niveau moteur
     * ([MoteurJava.resoudreAction]), pas ici.
     *
     * @param cle la clé du générateur.
     * @param arguments les arguments (positions dans la source).
     * @return les éditions, ou null (clé inconnue / cible disparue / refus
     *   honnête de l'heuristique).
     */
    public fun resolve(key: String, arguments: List<String>): List<EditText>? {
        if (tree == null) return null
        val positions = arguments.mapNotNull { it.toIntOrNull() }
        return when (key) {
            KEY_EXTRACT_VARIABLE -> positions.takeIf { it.size >= 2 }?.let { extractVariableEdits(it[0], it[1]) }
            KEY_EXTRACT_CONSTANTE -> positions.takeIf { it.size >= 2 }?.let { extractConstanteEdits(it[0], it[1]) }
            KEY_EXTRACT_METHOD -> positions.takeIf { it.size >= 2 }?.let { extractMethodEdits(it[0], it[1]) }
            KEY_METTRE_EN_LINE -> positions.firstOrNull()?.let { mettreEnLineEdits(it) }
            KEY_METTRE_EN_LINE_CONSTANTE -> positions.firstOrNull()?.let { mettreEnLineConstanteEdits(it) }
            else -> null
        }
    }

    /**
     * Les éditions de SUPPRESSION de la déclaration au caret (le bras
     * ÉDITIONS du safe delete ; la garde des usages est AMONT, au niveau
     * moteur [MoteurJava.suppressionSure]).
     *
     * @param offset le caret (sur le NOM de la déclaration).
     * @return l'édition unique de suppression, ou null (caret sans
     *   déclaration supprimable / refus honnête).
     */
    public fun removalEdits(offset: Int): List<EditText>? {
        val range = rangeDeletable(offset) ?: return null
        return listOf(EditText(range.first, range.last + 1 - range.first, ""))
    }

    /**
     * La cible de suppression au caret (l'oracle du banc safe-delete).
     *
     * @param offset le caret.
     * @return la cible, ou null (rien de supprimable au caret).
     */
    public fun targetRemoval(offset: Int): TargetRemoval? {
        // LOCALE : le caret porte le jeton du nom (mesuré : sourceStart
        // d'une LocalDeclaration EST le début du nom).
        structure.locales.firstOrNull { gateTheName(it.sourceStart, it.name, offset) }?.let {
            return TargetRemoval(String(it.name), "local", null, it)
        }
        // CHAMP : idem (le jeton du nom se CHERCHE — les modificateurs
        // précèdent, sourceStart n'est pas garanti être le nom).
        structure.fields.firstOrNull { gateNameToken(it.declarationSourceStart, it.declarationSourceEnd, String(it.name), offset) }?.let {
            return TargetRemoval(String(it.name), "field", null, it)
        }
        // MÉTHODE/CONSTRUCTEUR : refus honnête si la méthode OUTREPASSE un
        // supertype (la clé d'usages ne suit PAS les overrides : un appel
        // via le supertype ne compterait pas — suivre la hiérarchie
        // relève de la tranche 3, avec change signature). Le constructeur
        // PAR DÉFAUT synthétique (positionné sur le nom du type, mesuré)
        // ne compte JAMAIS — c'est le TYPE qui est visé.
        for (method in structure.methods) {
            if (method is ConstructorDeclaration && runCatching { method.isDefaultConstructor() }.getOrDefault(false)) continue
            if (!gateNameToken(method.declarationSourceStart, method.declarationSourceEnd, String(method.selector), offset)) continue
            val name = String(method.selector)
            if (method is ConstructorDeclaration) {
                return TargetRemoval(name, "method", null, method)
            }
            if (method is MethodDeclaration && outrepasse(method)) {
                return TargetRemoval(name, "method", "override", method)
            }
            return TargetRemoval(name, "method", null, method)
        }
        // TYPE : le caret porte le nom du type.
        structure.types.firstOrNull { gateNameToken(it.declarationSourceStart, it.declarationSourceEnd, String(it.name), offset) }?.let {
            return TargetRemoval(String(it.name), "type", null, it)
        }
        // PARAMÈTRE : refus honnête — supprimer un paramètre réécrit les
        // APPELANTS (périmètre change-signature, tranche 3).
        structure.arguments.firstOrNull { gateTheName(it.sourceStart, it.name, offset) }?.let {
            return TargetRemoval(String(it.name), "parameter", "parametre", it)
        }
        return null
    }

    // ------------------------------------------------------------------ //
    // Extract variable / constante
    // ------------------------------------------------------------------ //

    /** Extract VARIABLE : `Type nom = <expr>;` insérée avant l'instruction de bloc porteuse, sélection remplacée par le nom. */
    private fun extractVariableEdits(start: Int, end: Int): List<EditText>? {
        val expr = expressionCouverte(start, end) ?: return null
        val type = typeReadable(expr) ?: return null
        if (type == "void") return null
        // Une sélection qui couvre EXACTEMENT des instructions désigne des
        // INSTRUCTIONS (l'expression en serait un fragment trompeur).
        if (rangeInstructions(start, end) != null) return null
        // Code DROIT uniquement (R1) : la déclaration s'insère AVANT
        // l'instruction — une expression en position paresseuse changerait
        // de moment d'évaluation.
        if (!isEnCodeDroit(expr)) return null
        val ancre = instructionOfBloc(expr) ?: return null
        val method = methodEnglobante(expr) ?: return null
        val name = nameVariableAvailable(type, namesPrisIn(method))
        // MESURÉ : l'insertion se fait au DÉBUT DE LIGNE de l'instruction
        // porteuse (convention tranche 1) — jamais au début du nom.
        val offsetAncre = startOfLine(startComplet(ancre))
        val indent = indentationOf(offsetAncre)
        val declaration = "$indent$type $name = ${text(expr)};\n"
        return listOf(
            EditText(offsetAncre, 0, declaration),
            EditText(expr.sourceStart, expr.sourceEnd + 1 - expr.sourceStart, name),
        )
    }

    /** Extract CONSTANTE : `private static final Type NOM = <expr>;` en tête des membres du type englobant. */
    private fun extractConstanteEdits(start: Int, end: Int): List<EditText>? {
        val expr = expressionCouverte(start, end) ?: return null
        if (!isConstante(expr)) return null
        if (rangeInstructions(start, end) != null) return null
        val type = typeReadable(expr) ?: return null
        val typeEnglobant = typeEnglobantOf(expr) ?: return null
        val name = nameConstanteAvailable(expr, namesConstantesIn(typeEnglobant))
        val ancre = ancreMemberOf(typeEnglobant) ?: return null
        val indent = indentationOf(ancre)
        val declaration = "${indent}private static final $type $name = ${text(expr)};\n"
        return listOf(
            EditText(ancre, 0, declaration),
            EditText(expr.sourceStart, expr.sourceEnd + 1 - expr.sourceStart, name),
        )
    }

    // ------------------------------------------------------------------ //
    // Extract méthode
    // ------------------------------------------------------------------ //

    /** Extract MÉTHODE : expression couverte (appel sur place) ou plage d'instructions. */
    private fun extractMethodEdits(start: Int, end: Int): List<EditText>? {
        // Une sélection qui couvre EXACTEMENT des instructions désigne des
        // INSTRUCTIONS — l'expression en serait un fragment trompeur.
        return if (rangeInstructions(start, end) != null) {
            extractMethodInstructions(start, end)
        } else {
            extractMethodExpression(start, end)
        }
    }

    /** CAS EXPRESSION : la méthode rend le type de l'expression ; l'appel REMPLACE l'expression sur place (ordre d'évaluation préservé). */
    private fun extractMethodExpression(start: Int, end: Int): List<EditText>? {
        val expr = expressionCouverte(start, end) ?: return null
        if (inLambda(expr)) return null // la portée de la lambda ne suit pas
        val type = typeReadable(expr) ?: return null
        if (type == "void") return null
        val method = methodEnglobante(expr) ?: return null
        val typeEnglobant = typeEnglobantOf(expr) ?: return null
        // Une expression qui ÉCRIT (`x = (y = 5)`) ne s'extrait pas.
        if (structure.ecritures.any { it.offset >= expr.sourceStart && it.offset <= expr.sourceEnd }) return null
        val parameters = parametersOf(expr, method)
        val nameMethod = nameMethodAvailable(typeEnglobant, if (type == "boolean") "verifier" else "calculer")
        val indent = indentationOf(method.declarationSourceStart)
        val signature = signaturePrivate(nameMethod, parameters, type, isStatic(method))
        val body = "${indent}    return ${text(expr)};\n"
        val newMethod = "\n\n$indent$signature\n$body$indent}\n"
        val call = "$nameMethod(${parameters.joinToString(", ") { it.second }})"
        return listOf(
            EditText(expr.sourceStart, expr.sourceEnd + 1 - expr.sourceStart, call),
            EditText(method.declarationSourceEnd + 1, 0, newMethod),
        )
    }

    /** CAS INSTRUCTIONS : une plage CONTIGUË d'instructions d'un même bloc (heuristiques §A5 de la référence). */
    private fun extractMethodInstructions(start: Int, end: Int): List<EditText>? {
        val run = rangeInstructions(start, end) ?: return null
        val method = methodEnglobante(run.instructions.first()) ?: return null
        // Contrôle de flux NON LOCAL dans la sélection (return, break,
        // continue, label) : refus honnête (R1) — pas de transformation fausse.
        if (run.instructions.any { containsControlNonLocal(it) }) return null
        val locales = localesOf(method) // binding → (nom, offset de déclaration)
        val readsRun = structure.reads.filter { it.start >= start && it.start < end }
        val ecrituresRun = structure.ecritures.filter { it.offset >= start && it.offset < end }
        val readsAfter = structure.reads.filter { it.start >= end && it.start <= method.declarationSourceEnd }
        // Premières lectures / écritures par binding.
        val premieresReads = LinkedHashMap<LocalVariableBinding, Int>()
        for (l in readsRun) if (locales.containsKey(l.binding) && l.binding !in premieresReads) premieresReads[l.binding] = l.start
        val premieresEcritures = HashMap<LocalVariableBinding, Int>()
        for (e in ecrituresRun) if (locales.containsKey(e.binding) && e.binding !in premieresEcritures) premieresEcritures[e.binding] = e.offset
        // Les locales déclarées AVANT la sélection et RÉFÉRENCÉES dedans se
        // partagent en deux familles :
        //  - ENTRÉE : lue avant toute écriture (sa valeur d'entrée compte) ;
        //  - À DÉCLARER : écrite avant toute lecture (sa valeur d'entrée n'est
        //    jamais lue — la méthode extraite la déclare LOCALEMENT, miroir du
        //    comportement de la référence).
        val entries = ArrayList<Pair<LocalVariableBinding, String>>()
        val aDeclarer = ArrayList<Pair<LocalVariableBinding, String>>()
        for ((binding, info) in locales) {
            val (name, offsetDecl) = info
            if (offsetDecl >= start) continue
            val firstRead = premieresReads[binding]
            val firstWrite = premieresEcritures[binding]
            if (firstRead == null && firstWrite == null) continue
            if (firstWrite == null || (firstRead != null && firstRead < firstWrite)) {
                entries.add(binding to name)
            } else {
                aDeclarer.add(binding to name)
            }
        }
        // SORTIE (au plus UNE) : locale lue APRÈS la sélection et
        // (déclarée dedans OU écrite dedans) — les écritures INTERNES
        // multiples suivent l'extrait sans dommage (la méthode rend la
        // valeur FINALE, miroir de la référence). Le TROISIÈME champ dit
        // si la déclaration A DÉMÉNAGÉ dans la méthode (l'appel déclare)
        // ou RESTE au site (l'appel ASSIGNE).
        var output: Triple<LocalVariableBinding, String, Boolean>? = null
        for ((binding, info) in locales) {
            val (name, offsetDecl) = info
            if (!readsAfter.any { it.binding === binding }) continue
            val declareDedans = offsetDecl >= start
            val nbEcritures = ecrituresRun.count { it.binding === binding }
            if (declareDedans || nbEcritures > 0) {
                if (output != null) return null
                output = Triple(binding, name, declareDedans)
            }
        }
        val typeOutput = output?.let { readable(it.first) } ?: "void"
        val typeEnglobant = typeEnglobantOf(run.instructions.first()) ?: return null
        val nameMethod = nameMethodAvailable(
            typeEnglobant,
            if (typeOutput == "void") "executer" else if (typeOutput == "boolean") "verifier" else "calculer",
        )
        val indent = indentationOf(method.declarationSourceStart)
        val signature = signaturePrivate(nameMethod, entries, typeOutput, isStatic(method))
        val declarationsLocales = aDeclarer.joinToString("") { (b, n) -> "${indent}    ${readable(b) ?: "var"} $n;\n" }
        // RÉ-INDENTATION RELATIVE : l'indent de la ligne de la sélection est
        // la BASE — chaque ligne garde sa profondeur relative, translatée
        // au corps de la nouvelle méthode (la sélection peut démarrer en
        // MILIEU de ligne : sa première ligne n'a pas d'indent).
        val bodyRaw = textBetween(start, end)
        val baseIndent = indentationOf(start).length
        val targetIndent = indent.length + 4
        val body = reindente(bodyRaw, baseIndent, targetIndent).let { if (it.endsWith("\n")) it else it + "\n" }
        val result = if (output != null) "${indent}    return ${output.second};\n" else ""
        val newMethod = "\n\n$indent$signature\n$declarationsLocales$body$result$indent}\n"
        val arguments = entries.joinToString(", ") { it.second }
        val call = when {
            output == null -> "$nameMethod($arguments);"
            output.third -> "$typeOutput ${output.second} = $nameMethod($arguments);"
            else -> "${output.second} = $nameMethod($arguments);"
        }
        return listOf(
            EditText(start, end - start, call),
            EditText(method.declarationSourceEnd + 1, 0, newMethod),
        )
    }

    // ------------------------------------------------------------------ //
    // Inline variable / constante
    // ------------------------------------------------------------------ //

    /** Inline LOCALE : chaque LECTURE remplacée par l'initialisateur, déclaration supprimée ; les RÉAFFECTATIONS ferment la porte. */
    private fun mettreEnLineEdits(offset: Int): List<EditText>? {
        val locale = structure.locales.firstOrNull { gateTheName(it.sourceStart, it.name, offset) } ?: return null
        val init = locale.initialization ?: return null
        // Une locale RÉAFFECTÉE (affectation, composée, incrément) ne se
        // met pas en ligne — sa valeur n'est pas l'initialisateur.
        if (structure.ecritures.any { it.binding === locale.binding }) return null
        // Un initialisateur qui ÉCRIT (`int x = (y = 5);`) n'est jamais inlinable.
        if (structure.ecritures.any { it.offset >= init.sourceStart && it.offset <= init.sourceEnd }) return null
        val usages = structure.reads.filter { it.binding === locale.binding }.sortedBy { it.start }
        if (usages.size > 1 && !isPur(init)) return null // ré-évaluer un effet : non
        if (usages.size == 1 && !isPur(init) && inRangeLambda(usages[0].start, usages[0].end)) return null
        val textInit = text(init).replace(Regex("\\s*\n\\s*"), " ")
        val parenthesis = init is BinaryExpression || init is ConditionalExpression || init is UnaryExpression ||
            init is EqualExpression || init is AND_AND_Expression || init is OR_OR_Expression || init is LambdaExpression
        val replacement = if (parenthesis) "($textInit)" else textInit
        val edits = usages.map { EditText(it.start, it.end + 1 - it.start, replacement) }.toMutableList()
        val range = rangeLineDeletable(locale.declarationSourceStart, locale.declarationSourceEnd)
        edits.add(EditText(range.first, range.last + 1 - range.first, ""))
        return edits.sortedBy { it.offset }
    }

    /** Inline CONSTANTE (champ static final à initialisateur constant) — les usages du FICHIER COURANT seulement (garde moteur). */
    private fun mettreEnLineConstanteEdits(offset: Int): List<EditText>? {
        val field = structure.fields.firstOrNull { gateNameToken(it.declarationSourceStart, it.declarationSourceEnd, String(it.name), offset) } ?: return null
        if (!isStaticFinal(field)) return null
        val init = field.initialization ?: return null
        if (!isConstante(init)) return null
        val textInit = text(init)
        // Une valeur NÉGATIVE se met entre parenthèses (`X * 2` avec X = -42).
        val replacement = if (init is UnaryExpression) "($textInit)" else textInit
        val usages = usagesFileCurrentOfField(field)
        val edits = usages.map { EditText(it.sourceStart, it.sourceEnd + 1 - it.sourceStart, replacement) }.toMutableList()
        val range = rangeLineDeletable(field.declarationSourceStart, field.declarationSourceEnd)
        edits.add(EditText(range.first, range.last + 1 - range.first, ""))
        return edits.sortedBy { it.offset }
    }

    /** Les références du champ dans l'unité courante (la référence ENTIÈRE est remplacée par la valeur — `demo.Main.MAX` devient `42`). */
    private fun usagesFileCurrentOfField(field: FieldDeclaration): List<ASTNode> {
        val bindingField = runCatching { field.binding }.getOrNull()
        val targets = mutableListOf<ASTNode>()
        for (ref in structure.referencesSimples) {
            if (runCatching { ref.binding }.getOrNull() === bindingField) targets.add(ref)
        }
        for (ref in structure.referencesQualifiees) {
            val segments = runCatching { segmentsOf(ref) }.getOrNull() ?: continue
            if (segments.any { it === bindingField }) targets.add(ref)
        }
        for (ref in structure.referencesField) {
            if (runCatching { ref.binding }.getOrNull() === bindingField) targets.add(ref)
        }
        return targets.distinctBy { it.sourceStart to it.sourceEnd }.sortedBy { it.sourceStart }
    }

    // ------------------------------------------------------------------ //
    // Suppression (bras éditions — la garde des usages vit au moteur)
    // ------------------------------------------------------------------ //

    /** La plage supprimable de la déclaration au caret (bornes de ligne avalées quand la ligne ne porte qu'elle). */
    private fun rangeDeletable(offset: Int): IntRange? {
        val target = targetRemoval(offset) ?: return null
        if (target.refusal != null) return null
        val node = target.node
        val start = startComplet(node)
        val end = endComplet(node)
        if (start < 0 || end < start || end >= source.length) return null
        return rangeLineDeletable(start, end)
    }

    /** La plage de suppression ÉTENDUE : blancs de tête de ligne et retour de ligne avalés. */
    private fun rangeLineDeletable(start: Int, end: Int): IntRange {
        var d = start
        var f = end + 1
        while (d > 0 && source[d - 1] != '\n' && source[d - 1].isWhitespace()) d--
        if (f < source.length && source[f] == '\n') {
            f++
        } else if (f < source.length && source[f].isWhitespace()) {
            var i = f
            while (i < source.length && source[i] != '\n' && source[i].isWhitespace()) i++
            if (i < source.length && source[i] == '\n') f = i + 1
        }
        return d..f - 1
    }

    // ------------------------------------------------------------------ //
    // Structure collectée (UNE traversée résiliente, ordre source)
    // ------------------------------------------------------------------ //

    /** Une lecture de locale : plage du SEGMENT lu, binding, nom. */
    private data class Read(val start: Int, val end: Int, val binding: LocalVariableBinding, val name: String)

    /** Une écriture de locale : offset de la cible, binding. */
    private data class Write(val offset: Int, val binding: LocalVariableBinding)

    /** La cible de suppression au caret (l'oracle du banc safe-delete). */
    public data class TargetRemoval(
        /** Le nom lisible du symbole visé. */
        public val name: String,
        /** Le genre : local / field / method / type / parameter. */
        public val kind: String,
        /** Le motif de refus honnête (null = supprimable) : override, parametre. */
        public val refusal: String?,
        /** Le nœud de la déclaration. */
        public val node: ASTNode,
    )

    /** Le collecteur structurel : instructions, expressions, lectures, écritures. */
    private inner class Structure : ReadAst.VisitorResilient() {
        val methods = ArrayList<AbstractMethodDeclaration>()
        val types = ArrayList<TypeDeclaration>()
        val fields = ArrayList<FieldDeclaration>()
        val locales = ArrayList<LocalDeclaration>()
        val arguments = ArrayList<Argument>()
        val blocs = ArrayList<Block>()
        val lambdas = ArrayList<LambdaExpression>()
        val instructions = ArrayList<Statement>()
        val expressions = ArrayList<Expression>()
        val reads = ArrayList<Read>()
        val ecritures = ArrayList<Write>()
        val referencesSimples = ArrayList<SingleNameReference>()
        val referencesQualifiees = ArrayList<QualifiedNameReference>()
        val referencesField = ArrayList<FieldReference>()

        /** Les offsets des CIBLES d'affectation vus jusqu'ici (une cible N'EST PAS une lecture). */
        val targetsAssignment = ArrayList<Int>()

        private fun retainInstruction(s: Statement) {
            instructions.add(s)
        }

        private fun retainExpression(e: Expression) {
            expressions.add(e)
        }

        private fun readSimple(node: SingleNameReference) {
            val b = runCatching { node.binding }.getOrNull() as? LocalVariableBinding ?: return
            // La CIBLE d'une affectation (`x = …`, `x += …`, `x++`) n'est pas
            // une LECTURE — son binding arrive APRÈS le visit de l'instruction
            // porteuse (ordre parent-puis-enfants d'ecj, mesuré au banc).
            if (node.sourceStart in targetsAssignment) return
            reads.add(Read(node.sourceStart, node.sourceEnd, b, String(node.token)))
        }

        private fun writeOn(target: Expression?) {
            val name = target as? SingleNameReference ?: return
            targetsAssignment.add(name.sourceStart)
            val b = runCatching { name.binding }.getOrNull() as? LocalVariableBinding ?: return
            ecritures.add(Write(name.sourceStart, b))
        }

        // --- conteneurs et déclarations ---
        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            methods.add(node)
            return true
        }

        override fun visitConstructor(node: ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            methods.add(node)
            return true
        }

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            types.add(node)
            return true
        }

        override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            fields.add(node)
            return true
        }

        override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            locales.add(node)
            retainInstruction(node)
            return true
        }

        override fun visitArgument(node: Argument, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            arguments.add(node)
            return true
        }

        override fun visit(node: Block, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            blocs.add(node)
            retainInstruction(node)
            return true
        }

        override fun visitLambda(node: LambdaExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            lambdas.add(node)
            retainExpression(node)
            return true
        }

        // --- instructions ---
        override fun visitResult(node: ReturnStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: IfStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: ForStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: ForeachStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: WhileStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: DoStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: TryStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: SwitchStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: ThrowStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: BreakStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: ContinueStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: AssertStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: LabeledStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: SynchronizedStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: EmptyStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: CaseStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: YieldStatement, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        override fun visit(node: ExplicitConstructorCall, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            return true
        }

        // --- instructions-expressions (un envoi/affectation/incrément nu EST une instruction) ---
        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            return true
        }

        override fun visitAssignment(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            writeOn(node.lhs)
            return true
        }

        override fun visitAssignmentComposee(node: CompoundAssignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            writeOn(node.lhs)
            return true
        }

        override fun visitPostfixe(node: PostfixExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            writeOn(node.lhs)
            return true
        }

        override fun visitPrefix(node: PrefixExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            writeOn(node.lhs)
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            return true
        }

        override fun visit(node: QualifiedAllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainInstruction(node)
            retainExpression(node)
            return true
        }

        // --- expressions ---
        override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            referencesSimples.add(node)
            retainExpression(node)
            readSimple(node)
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            referencesQualifiees.add(node)
            retainExpression(node)
            runCatching {
                val positions = node.sourcePositions
                val b = node.binding
                val p0 = positions.getOrNull(0) ?: return@runCatching
                val start = (p0 ushr 32).toInt()
                val endSegment = p0.toInt()
                if (b is LocalVariableBinding) {
                    reads.add(Read(start, endSegment, b, String(node.tokens?.firstOrNull() ?: CharArray(0))))
                }
            }
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            referencesField.add(node)
            retainExpression(node)
            runCatching {
                val receiver = node.receiver as? SingleNameReference ?: return@runCatching
                val b = receiver.binding as? LocalVariableBinding ?: return@runCatching
                reads.add(Read(receiver.sourceStart, receiver.sourceEnd, b, String(receiver.token)))
            }
            return true
        }

        override fun visitBinary(node: BinaryExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visitEquality(node: EqualExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: AND_AND_Expression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: OR_OR_Expression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: UnaryExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: InstanceOfExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visitConditional(node: ConditionalExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visitCast(node: CastExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ArrayAllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ArrayInitializer, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ArrayReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ClassLiteralAccess, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ThisReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: QualifiedThisReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: SuperReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: QualifiedSuperReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ReferenceExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: IntLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: LongLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: FloatLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: DoubleLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: StringLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: ExtendedStringLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: StringLiteralConcatenation, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: CharLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: TrueLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: FalseLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }

        override fun visit(node: NullLiteral, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            retainExpression(node)
            return true
        }
    }

    // ------------------------------------------------------------------ //
    // Analyse structurelle (relations par plage — ecj n'a pas de parent)
    // ------------------------------------------------------------------ //

    /** Le début COMPLET d'un nœud (bornes de déclaration quand elles existent — le `;`/`}` est avalé). */
    private fun startComplet(n: ASTNode): Int = when (n) {
        is AbstractMethodDeclaration -> n.declarationSourceStart
        is FieldDeclaration -> n.declarationSourceStart
        is TypeDeclaration -> n.declarationSourceStart
        is LocalDeclaration -> n.declarationSourceStart
        is Argument -> n.declarationSourceStart
        else -> n.sourceStart
    }

    /** La fin COMPLÈTE d'un nœud (bornes de déclaration quand elles existent). */
    private fun endComplet(n: ASTNode): Int = when (n) {
        is AbstractMethodDeclaration -> n.declarationSourceEnd
        is FieldDeclaration -> n.declarationSourceEnd
        is TypeDeclaration -> n.declarationSourceEnd
        is LocalDeclaration -> n.declarationSourceEnd
        is Argument -> n.declarationSourceEnd
        else -> n.sourceEnd
    }

    /** Vrai sss [grand] couvre [petit] (bornes complètes comprises). */
    private fun covers(large: ASTNode, small: ASTNode): Boolean {
        if (large === small) return false
        val gd = startComplet(large)
        val gf = endComplet(large)
        return gd <= small.sourceStart && gf >= small.sourceEnd && gf >= gd
    }

    /** La sélection rognée des blancs de bord. */
    private fun rogneBlanc(start: Int, end: Int): Pair<Int, Int> {
        var d = start.coerceIn(0, source.length)
        var f = end.coerceIn(0, source.length)
        while (d < f && source[d].isWhitespace()) d++
        while (f > d && source[f - 1].isWhitespace()) f--
        return d to f
    }

    /** La plus grande EXPRESSION couverte par la sélection (la sélection doit couvrir une expression complète). */
    private fun expressionCouverte(start: Int, end: Int): Expression? =
        structure.expressions
            .filter { it.sourceStart >= start && it.sourceEnd < end && it.sourceEnd >= it.sourceStart }
            .maxWithOrNull(compareBy({ it.sourceEnd - it.sourceStart }, { it.sourceStart }))

    /** L'instruction DE BLOC porteuse : l'enfant DIRECT du bloc (ou de la méthode) le plus proche qui contient le nœud. */
    private fun instructionOfBloc(node: ASTNode): Statement? {
        // Le nœud EST lui-même une instruction enfant directe (un envoi/affectation
        // nu au niveau d'un bloc — mesuré : ces expressions SONT des instructions).
        if (node is Statement) {
            val conteneur = conteneurDirect(node)
            if (conteneur is Block || conteneur is AbstractMethodDeclaration) return node
        }
        // Le conteneur de PLUS BAS NIVEAU (bloc imbriqué le plus profond, ou
        // la méthode — mesuré : le corps d'une méthode n'est PAS un Block).
        val blocConteneur: ASTNode = structure.blocs
            .filter { covers(it, node) }
            .minByOrNull { it.sourceEnd - it.sourceStart }
            ?: structure.methods.filter { covers(it, node) }.minByOrNull { it.declarationSourceEnd - it.declarationSourceStart }
            ?: return null
        // L'enfant direct de ce conteneur qui contient le nœud (unique —
        // l'imbrication est un arbre) : l'instruction de HAUT NIVEAU.
        return structure.instructions
            .filter { covers(it, node) && conteneurDirect(it) === blocConteneur }
            .maxByOrNull { it.sourceEnd - it.sourceStart }
    }

    /** Le conteneur DIRECT d'une instruction : le plus petit nœud (instruction, bloc ou méthode) la contenant strictement. */
    private fun conteneurDirect(s: Statement): ASTNode? {
        val contendants = ArrayList<ASTNode>()
        for (other in structure.instructions) if (covers(other, s)) contendants.add(other)
        for (b in structure.blocs) if (covers(b, s)) contendants.add(b)
        for (m in structure.methods) if (covers(m, s)) contendants.add(m)
        return contendants.minByOrNull { endComplet(it) - startComplet(it) }
    }

    /** La méthode englobante du nœud. */
    private fun methodEnglobante(node: ASTNode): AbstractMethodDeclaration? =
        structure.methods.filter { covers(it, node) }.minByOrNull { it.declarationSourceEnd - it.declarationSourceStart }

    /** Le type englobant du nœud. */
    private fun typeEnglobantOf(node: ASTNode): TypeDeclaration? =
        structure.types.filter { covers(it, node) }.minByOrNull { it.declarationSourceEnd - it.declarationSourceStart }

    /** Vrai ssi le nœud vit dans le corps d'une lambda. */
    private fun inLambda(node: ASTNode): Boolean = inRangeLambda(node.sourceStart, node.sourceEnd)

    /** Vrai sss la plage vit dans le corps d'une lambda. */
    private fun inRangeLambda(start: Int, end: Int): Boolean =
        structure.lambdas.any { it.sourceStart <= start && it.sourceEnd >= end && !(it.sourceStart == start && it.sourceEnd == end) }

    /** Vrai ssi le caret porte le jeton du nom (bornes du nom, texte exact). */
    private fun gateTheName(startName: Int, name: CharArray, offset: Int): Boolean =
        offset >= startName && offset < startName + name.size

    /** Vrai ssi le caret porte le jeton du nom CHERCHÉ dans la déclaration (modificateurs compris dans les bornes). */
    private fun gateNameToken(declStart: Int, declEnd: Int, name: String, offset: Int): Boolean {
        val range = jo.codeide.lsp.java.rename.rangeToken(source, declStart, declEnd + 1, name) ?: return false
        return offset >= range.startOffset && offset < range.endOffset
    }

    /** Vrai sss l'expression vit en code DROIT — pas en position paresseuse (R1 : refus honnête, jamais de transformation fausse). */
    private fun isEnCodeDroit(expr: Expression): Boolean {
        val contendants = structure.expressions.filter { covers(it, expr) } +
            structure.instructions.filter { covers(it, expr) } +
            structure.lambdas.filter { covers(it, expr) }
        for (contenant in contendants) {
            if (contenant is AND_AND_Expression || contenant is OR_OR_Expression) return false
            if (contenant is ConditionalExpression) return false
            if (contenant is AssertStatement) return false
            if (contenant is LambdaExpression) return false
            if (contenant is ForeachStatement) {
                val collection = contenant.collection
                if (collection != null && recouvre(collection, expr)) return false
            }
            val condition = when (contenant) {
                is IfStatement -> contenant.condition
                is WhileStatement -> contenant.condition
                is DoStatement -> contenant.condition
                is ForStatement -> contenant.condition
                else -> null
            }
            // La condition COMPLÈTE d'une boucle est ré-évaluée : même
            // l'extraire ENTIÈRE changerait la sémantique (identité comprise).
            if (condition != null && recouvre(condition, expr)) return false
        }
        return true
    }

    /** Vrai sss [petit] vit dans les bornes de [grand] — IDENTITÉ COMPRISE (le cas « l'expression EST la condition »). */
    private fun recouvre(large: ASTNode, small: ASTNode): Boolean =
        large.sourceStart <= small.sourceStart && large.sourceEnd >= small.sourceEnd

    /** Vrai sss l'instruction (ou une instruction IMBRIQUÉE) porte un contrôle de flux non local. */
    private fun containsControlNonLocal(s: Statement): Boolean {
        if (s is ReturnStatement || s is BreakStatement || s is ContinueStatement || s is LabeledStatement) return true
        return structure.instructions.any {
            it !== s && covers(s, it) && (it is ReturnStatement || it is BreakStatement || it is ContinueStatement || it is LabeledStatement)
        }
    }

    /** Les locales (paramètres ET déclarations) d'une méthode : binding → (nom, offset de déclaration). */
    private fun localesOf(method: AbstractMethodDeclaration): LinkedHashMap<LocalVariableBinding, Pair<String, Int>> {
        val locales = LinkedHashMap<LocalVariableBinding, Pair<String, Int>>()
        for (argument in structure.arguments) {
            if (!covers(method, argument)) continue
            val b = runCatching { argument.binding }.getOrNull() as? LocalVariableBinding ?: continue
            locales[b] = String(argument.name) to argument.declarationSourceStart
        }
        for (locale in structure.locales) {
            if (!covers(method, locale)) continue
            val b = runCatching { locale.binding }.getOrNull() as? LocalVariableBinding ?: continue
            locales[b] = String(locale.name) to locale.declarationSourceStart
        }
        return locales
    }

    /** Les ENTRÉES d'une expression : locales lues, ordre de première lecture. */
    private fun parametersOf(expr: Expression, method: AbstractMethodDeclaration): List<Pair<LocalVariableBinding, String>> {
        val locales = localesOf(method)
        val premieres = LinkedHashMap<LocalVariableBinding, String>()
        for (read in structure.reads.filter { it.start >= expr.sourceStart && it.end <= expr.sourceEnd }.sortedBy { it.start }) {
            val name = locales[read.binding]?.first ?: continue
            if (read.binding !in premieres) premieres[read.binding] = name
        }
        return premieres.map { it.key to it.value }
    }

    /** Une plage d'instructions CONTIGUËS d'un même conteneur couverte EXACTEMENT par la sélection. */
    private data class RunInstructions(val instructions: List<Statement>, val conteneur: ASTNode)

    private fun rangeInstructions(start: Int, end: Int): RunInstructions? {
        for (method in structure.methods) {
            if (start < method.declarationSourceStart || end > method.declarationSourceEnd + 1) continue
            val candidates = structure.instructions
                .filter { covers(method, it) && conteneurDirect(it).let { c -> c is AbstractMethodDeclaration || c is Block } }
                .sortedBy { it.sourceStart }
            val couvertes = candidates.filter { startComplet(it) >= start && endWithPointVirgule(it) <= end }
            if (couvertes.isEmpty()) continue
            val first = couvertes.first()
            if (startComplet(first) != start) continue
            // La FAMILLE est celle du conteneur du PREMIER couvert : les
            // instructions IMBRIQUÉES (le corps d'un if couvert, p. ex.) ne
            // comptent JAMAIS dans la plage — seule la rangée CONTIGUË du
            // MÊME conteneur s'extrait (mesuré : sans ce filtre, le return
            // d'un bloc then volait la place de dernier couvert).
            val conteneur = conteneurDirect(first) ?: continue
            val famille = couvertes.filter { conteneurDirect(it) === conteneur }
            if (famille.isEmpty()) continue
            if (endWithPointVirgule(famille.last()) != end) continue
            val neighbors = candidates.filter { conteneurDirect(it) === conteneur }
            val between = neighbors.filter { it.sourceStart >= first.sourceStart && it.sourceStart <= famille.last().sourceStart }
            if (between.any { it !in famille }) continue
            return RunInstructions(famille, conteneur)
        }
        return null
    }

    /** La fin d'une instruction en avalant le point-virgule (une instruction-expression ne le porte PAS dans ses bornes — mesuré). */
    private fun endWithPointVirgule(s: Statement): Int {
        val end = endComplet(s)
        var i = end + 1
        while (i < source.length && (source[i] == ' ' || source[i] == '\t')) i++
        return if (i < source.length && source[i] == ';') i + 1 else end + 1
    }

    // ------------------------------------------------------------------ //
    // Noms et textes
    // ------------------------------------------------------------------ //

    /** Le texte source d'une EXPRESSION (bornes strictes — les parenthèses externes n'appartiennent à aucun nœud ecj). */
    private fun text(node: ASTNode): String {
        val start: Int
        val end: Int
        if (node is Expression) {
            start = node.sourceStart
            end = node.sourceEnd + 1
        } else {
            start = startComplet(node)
            end = endComplet(node) + 1
        }
        val boundStart = if (start < 0) 0 else start
        val boundEnd = if (end > source.length) source.length else end
        return source.substring(boundStart, boundEnd)
    }

    /** Le texte entre deux offsets. */
    private fun textBetween(start: Int, end: Int): String =
        source.substring(start.coerceIn(0, source.length), end.coerceIn(0, source.length))

    /** Le type lisible résolu d'une expression (null si non résolu). */
    private fun typeReadable(expr: Expression): String? = runCatching {
        expr.resolvedType?.readableName()?.let { String(it) }
    }.getOrNull()

    /** Le type lisible d'un binding de locale. */
    private fun readable(binding: LocalVariableBinding): String? = runCatching {
        binding.type?.readableName()?.let { String(it) }
    }.getOrNull()

    /** L'indentation de la ligne portant l'offset. */
    private fun indentationOf(offset: Int): String {
        var start = offset
        while (start > 0 && source[start - 1] != '\n') start--
        var end = start
        while (end < source.length && (source[end] == ' ' || source[end] == '\t')) end++
        return source.substring(start, end)
    }

    /** Le DÉBUT DE LIGNE (après \n) d'un offset — la convention d'insertion de la tranche 1. */
    private fun startOfLine(offset: Int): Int = source.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)) + 1

    /** L'ancre d'insertion des membres : DÉBUT DE LIGNE du premier membre RÉEL (convention tranche 1) — ecj ajoute un constructeur PAR DÉFAUT à type.methods, positionné sur le NOM du type (hors corps, mesuré) : il ne compte JAMAIS comme ancre. */
    private fun ancreMemberOf(type: TypeDeclaration): Int? {
        val real = { n: ASTNode -> startComplet(n) >= type.bodyStart }
        val members: List<ASTNode> = structure.fields.filter { covers(type, it) && real(it) } +
            structure.methods.filter { covers(type, it) && real(it) }
        val first = members.minByOrNull { startComplet(it) }
        if (first != null) return startOfLine(startComplet(first))
        // Corps vide : juste après l'accolade ouvrante, ligne propre.
        val endLine = source.indexOf('\n', runCatching { type.bodyStart }.getOrDefault(source.length))
        return if (endLine < 0) source.length else endLine + 1
    }

    /** Vrai sss la méthode est statique. */
    private fun isStatic(method: AbstractMethodDeclaration): Boolean = runCatching {
        (method.modifiers and org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants.AccStatic) != 0
    }.getOrDefault(false)

    /** Vrai sss le champ est static final. */
    private fun isStaticFinal(field: FieldDeclaration): Boolean = runCatching {
        (field.modifiers and org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants.AccStatic) != 0 &&
            (field.modifiers and org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants.AccFinal) != 0
    }.getOrDefault(false)

    /** Vrai sss la méthode OUTREPASSE un supertype (même sélecteur, même arité) — refus honnête du safe delete. */
    private fun outrepasse(method: MethodDeclaration): Boolean = runCatching {
        val b = method.binding ?: return false
        val declaring = b.declaringClass ?: return false
        val arity = b.parameters?.size ?: 0
        fun find(t: org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding?, depth: Int): Boolean {
            if (t == null || depth > 12) return false
            for (m in t.methods()) {
                if (String(m.selector) == String(b.selector) && (m.parameters?.size ?: 0) == arity) return true
            }
            return find(t.superclass(), depth + 1) || t.superInterfaces().any { find(it, depth + 1) }
        }
        find(declaring.superclass(), 0) || declaring.superInterfaces().any { find(it, 0) }
    }.getOrDefault(false)

    /** Vrai sss l'expression est CONSTANTE (littéral, concaténation ou binaire de constantes). */
    private fun isConstante(expr: Expression): Boolean = when (expr) {
        is IntLiteral, is LongLiteral, is FloatLiteral, is DoubleLiteral, is StringLiteral, is ExtendedStringLiteral,
        is StringLiteralConcatenation, is CharLiteral, is TrueLiteral, is FalseLiteral, is NullLiteral,
        -> true
        is UnaryExpression -> isConstante(expr.expression)
        is BinaryExpression -> isConstante(expr.left) && isConstante(expr.right)
        else -> false
    }

    /** Vrai sss l'expression est PURE (ré-évaluable sans changer de sens : littéral, référence, accès de champ, littéral de classe). */
    private fun isPur(expr: Expression): Boolean = when (expr) {
        is IntLiteral, is LongLiteral, is FloatLiteral, is DoubleLiteral, is StringLiteral, is ExtendedStringLiteral,
        is StringLiteralConcatenation, is CharLiteral, is TrueLiteral, is FalseLiteral, is NullLiteral,
        is SingleNameReference, is QualifiedNameReference, is FieldReference, is ClassLiteralAccess,
        is ThisReference, is QualifiedThisReference,
        -> true
        is UnaryExpression -> isPur(expr.expression)
        is CastExpression -> isPur(expr.expression)
        else -> false
    }

    /** Le nom SIMPLE d'un type lisible (java.lang.String → String ; demo.Main[] → Main). */
    private fun nameSimple(type: String): String = type.substringAfterLast('.').substringBefore('[').ifEmpty { "Objet" }

    /** Un nom de VARIABLE disponible (heuristique par type, suffixe anti-collision). */
    private fun nameVariableAvailable(type: String, pris: Set<String>): String {
        val base = when {
            type == "boolean" -> "drapeau"
            type in setOf("int", "long", "short", "byte") -> "nombre"
            type in setOf("double", "float") -> "valeur"
            type == "char" -> "caractere"
            type.endsWith("String") -> "texte"
            else -> nameSimple(type).replaceFirstChar { it.lowercaseChar() }
        }
        var name = base
        var rank = 2
        while (name in pris) {
            name = base + rank
            rank++
        }
        return name
    }

    /** Un nom de CONSTANTE disponible (miroir de l'intention tranche 1 : CONSTANTE_42 / CHAINE_prefixe). */
    private fun nameConstanteAvailable(expr: Expression, pris: Set<String>): String {
        val textLiteral = text(expr)
        val raw = when (expr) {
            is StringLiteral, is StringLiteralConcatenation, is ExtendedStringLiteral ->
                "CHAINE_" + textLiteral.trim('"').uppercase().map { c -> if (c.isLetterOrDigit()) c else '_' }.joinToString("").take(24).trimEnd('_')
            else ->
                "CONSTANTE_" + textLiteral.uppercase().map { c -> if (c.isLetterOrDigit()) c else '_' }.joinToString("").take(24).trimEnd('_')
        }
        var name = if (raw.length < 9 || raw.endsWith('_')) "CONSTANTE" else raw
        var rank = 2
        while (name in pris) {
            name = raw + rank
            rank++
        }
        return name
    }

    /** Un nom de MÉTHODE disponible (suffixe anti-collision sur les sélecteurs du type). */
    private fun nameMethodAvailable(type: TypeDeclaration, base: String): String {
        val selectors = runCatching {
            (type.methods ?: emptyArray()).map { String(it.selector) }.toSet()
        }.getOrDefault(emptySet())
        var name = base
        var rank = 2
        while (name in selectors) {
            name = base + rank
            rank++
        }
        return name
    }

    /** Les noms PRIS pour une nouvelle locale : locales et paramètres de la méthode, champs du type, et tout identifiant LU dans la méthode (le nommé masquerait). */
    private fun namesPrisIn(method: AbstractMethodDeclaration): Set<String> {
        val pris = HashSet<String>()
        for ((_, info) in localesOf(method)) pris.add(info.first)
        val type = typeEnglobantOf(method)
        if (type != null) for (field in structure.fields.filter { covers(type, it) }) pris.add(String(field.name))
        for (read in structure.reads) {
            if (read.start >= method.declarationSourceStart && read.end <= method.declarationSourceEnd) pris.add(read.name)
        }
        return pris
    }

    /** Les noms de membres du type (constantie comprise — anti-collision de la nouvelle constante). */
    private fun namesConstantesIn(type: TypeDeclaration): Set<String> =
        structure.fields.filter { covers(type, it) }.map { String(it.name) }.toSet() +
            structure.methods.filter { covers(type, it) }.map { String(it.selector) }

    /** Le nom de la locale au caret (titre de l'action inline). */
    private fun nameLocaleAu(position: Int): String? =
        structure.locales.firstOrNull { gateTheName(it.sourceStart, it.name, position) }?.let { String(it.name) }

    /** La signature privée d'une méthode extraite. */
    private fun signaturePrivate(name: String, parameters: List<Pair<LocalVariableBinding, String>>, typeResult: String, static: Boolean): String {
        val params = parameters.joinToString(", ") { (b, n) -> "${readable(b) ?: "Object"} $n" }
        val modifiers = if (static) "private static" else "private"
        return "$modifiers $typeResult $name($params) {"
    }

    /** RÉ-INDENTE un extrait : la profondeur RELATIVE des lignes (par rapport à la base) est translatée vers la cible. */
    private fun reindente(text: String, base: Int, target: Int): String =
        text.split("\n").joinToString("\n") { line ->
            if (line.isBlank()) {
                ""
            } else {
                val current = line.takeWhile { it == ' ' || it == '\t' }.length
                val relative = (current - base).coerceAtLeast(0)
                " ".repeat((target + relative).coerceAtMost(64)) + line.trimStart(' ', '\t')
            }
        }

    /** Les bindings de SEGMENTS d'une référence qualifiée. */
    private fun segmentsOf(ref: QualifiedNameReference): List<org.eclipse.jdt.internal.compiler.lookup.Binding> {
        val segments = ArrayList<org.eclipse.jdt.internal.compiler.lookup.Binding>()
        runCatching { segments.add(ref.binding) }
        runCatching {
            for (b in ref.otherBindings ?: emptyArray()) segments.add(b)
        }
        return segments
    }

    /** Le nom du paramètre au caret (titre de l'action change signature). */
    private fun nameParameterAu(position: Int): String? {
        for (argument in structure.arguments) {
            if (gateTheName(argument.sourceStart, argument.name, position)) return String(argument.name)
        }
        return null
    }

    private companion object {
        const val KEY_EXTRACT_VARIABLE = "refactor.extraireVariable"
        const val KEY_EXTRACT_CONSTANTE = "refactor.extraireConstante"
        const val KEY_EXTRACT_METHOD = "refactor.extraireMethode"
        const val KEY_METTRE_EN_LINE = "refactor.mettreEnLigne"
        const val KEY_METTRE_EN_LINE_CONSTANTE = "refactor.mettreEnLigneConstante"
        const val KEY_METTRE_EN_LINE_CONSTANTE_PROJECT = "refactor.mettreEnLigneConstanteProjet"
        const val KEY_REMOVE_SURE = "refactor.supprimerSure"
        const val KEY_REMOVE_HIERARCHICAL = "refactor.supprimerHierarchique"
        const val KEY_REMOVE_PARAMETER = "refactor.supprimerParametre"
        const val KEY_MOVE_PARAMETER = "refactor.deplacerParametre"
    }
}
