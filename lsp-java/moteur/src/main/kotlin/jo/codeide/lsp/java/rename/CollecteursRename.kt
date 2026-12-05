package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.navigation.KeyUsages
import jo.codeide.lsp.java.navigation.CollectorSymbol
import jo.codeide.lsp.java.navigation.NatureSymbol
import jo.codeide.lsp.java.navigation.SymbolAuCaret
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Argument
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.ImportReference
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.ClassScope
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.ImportBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.BlockScope

// --------------------------------------------------------------------- //
// Outils FQN et jetons partagés par les collecteurs du renommage (N5)
// --------------------------------------------------------------------- //

/** FQN complet d'un type (imbriqués compris : `demo.Externe.Interne`). */
internal fun fqnCompletOfType(type: ReferenceBinding?): String? = try {
    type?.compoundName?.joinToString(".") { String(it) }
} catch (_: Exception) {
    null
}

/** FQN d'un type QUELCONQUE (null pour un type de base — `int` n'a pas de FQN). */
internal fun fqnOfType(type: org.eclipse.jdt.internal.compiler.lookup.TypeBinding?): String? = try {
    when (type) {
        null -> null
        is ReferenceBinding -> fqnCompletOfType(type)
        else -> null
    }
} catch (_: Exception) {
    null
}

/** FQN du type TOP-NIVEAU porteur (les imbriqués retombent sur l'englobant). */
internal fun fqnTopOfType(type: ReferenceBinding?): String? = try {
    var current = type ?: return null
    while (current.enclosingType() != null) current = current.enclosingType()
    current.compoundName?.joinToString(".") { String(it) }
} catch (_: Exception) {
    null
}

/** La superclasse d'un type résolu (null si malade ou racine). */
private fun superclassOf(type: ReferenceBinding?): ReferenceBinding? = try {
    type?.superclass()
} catch (_: Exception) {
    null
}

/** Les interfaces directes d'un type résolu (vide si malades). */
private fun interfacesOf(type: ReferenceBinding?): Array<ReferenceBinding> = try {
    type?.superInterfaces() ?: emptyArray()
} catch (_: Exception) {
    emptyArray()
}

/**
 * Vrai ssi le type candidat est un SOUS-TYPE strict du type portant le
 * FQN de base (chaîne des superclasses et interfaces, garde de
 * profondeur anti-cycle) — le départage des overrides non suivis.
 */
internal fun isSubTypeFqn(candidate: ReferenceBinding?, fqnBase: String, depth: Int = 0): Boolean {
    if (candidate == null || depth > 32) return false
    var current: ReferenceBinding? = candidate
    var guard = 0
    while (current != null && guard <= 32) {
        val fqn = fqnCompletOfType(current)
        if (fqn == fqnBase) return true
        if (fqn == "java.lang.Object") break
        for (parente in interfacesOf(current)) {
            if (isSubTypeFqn(parente, fqnBase, depth + guard + 1)) return true
        }
        current = superclassOf(current)
        guard++
    }
    return false
}

/** Cherche [mot] aux bornes de mots dans `[debut, limite]` du texte. */
internal fun rangeToken(source: String, start: Int, limit: Int, word: String): TextRange? {
    val bound = limit.coerceAtMost(source.length)
    if (start >= bound) return null
    val head = source.substring(start, bound)
    var i = 0
    while (i < head.length) {
        if (head[i].isJavaIdentifierStart() && head.regionMatches(i, word, 0, word.length)) {
            val after = i + word.length
            val boundBefore = i == 0 || !head[i - 1].isJavaIdentifierPart()
            val boundAfter = after >= head.length || !head[after].isJavaIdentifierPart()
            if (boundBefore && boundAfter) return TextRange(start + i, start + after)
        }
        i++
    }
    return null
}

// --------------------------------------------------------------------- //
// Phase PREPARE — le collecteur de cible (fiche 026)
// --------------------------------------------------------------------- //

/**
 * Collecteur de la cible de renommage (étage N5 — fiche 026) : le
 * [CollecteurSymbole] de l'étage N4 EXTENDU aux deux cas particuliers
 * du renommage :
 *
 *  - le nom d'un CONSTRUCTEUR vise le TYPE (« la cible est le TYPE
 *    (isType = true) ») ;
 *  - un SEGMENT d'import est une cible comme une autre : le nom simple
 *    d'un type importé vise le type, le membre d'un import statique
 *    vise le champ ou la méthode.
 *
 * L'identification reste par BINDINGS (la clé structurelle isole les
 * homonymes) — le texte seul ne décide jamais.
 */
internal class CollectorTargetRename(
    private val text: String,
    private val position: Int,
    private val links: Map<ImportReference, ImportBinding>,
) : CollectorSymbol(text, position) {

    /**
     * Une déclaration de méthode : le JETON EXACT du sélecteur (le
     * collecteur N4 considère la TÊTE entière — le renommage exige la
     * plage du nom, fiche 061).
     */
    override fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val owner = fqnTopOfType(b.declaringClass) ?: return true
        val name = try { String(node.selector) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(text, node.sourceStart, node.sourceStart + 120, name) ?: return true
        considerer(
            range.startOffset, range.endOffset - 1, NatureSymbol.METHOD,
            KeyUsages.Method(owner, name, b.parameters?.size ?: 0),
            owner, fqnOfType(b.returnType), b,
        )
        return true
    }

    /**
     * Une déclaration de CONSTRUCTEUR : la cible est le TYPE (fiche 026 —
     * « la cible est le TYPE (isType = true) ») — ecj dispatche les
     * constructeurs vers leur propre point de visite.
     */
    override fun visitConstructor(node: ConstructorDeclaration, scope: ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val fqnType = fqnCompletOfType(b.declaringClass) ?: return true
        val name = try { String(node.selector) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(text, node.sourceStart, node.sourceStart + 120, name) ?: return true
        considerer(
            range.startOffset, range.endOffset - 1,
            NatureSymbol.TYPE,
            KeyUsages.Type(fqnType),
            null, fqnType, b,
        )
        return true
    }

    /** Une déclaration de champ : le JETON EXACT du nom. */
    override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val owner = fqnTopOfType(b.declaringClass) ?: return true
        val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(text, node.sourceStart, node.sourceStart + 200, name) ?: return true
        considerer(
            range.startOffset, range.endOffset - 1, NatureSymbol.FIELD,
            KeyUsages.Field(owner, name),
            owner, fqnOfType(b.type), b,
        )
        return true
    }

    /** Une déclaration de type : le JETON EXACT du nom (recherche en tête). */
    override fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? ReferenceBinding ?: return true
        val fqn = fqnCompletOfType(b) ?: return true
        val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(text, node.sourceStart, node.sourceStart + 200, name) ?: return true
        considerer(range.startOffset, range.endOffset - 1, NatureSymbol.TYPE, KeyUsages.Type(fqn), null, fqn, b)
        return true
    }

    /** Une déclaration de locale : le JETON EXACT du nom (recherche en tête). */
    override fun visitLocale(node: LocalDeclaration, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(text, node.sourceStart, node.sourceStart + 200, name) ?: return true
        considerer(range.startOffset, range.endOffset - 1, NatureSymbol.LOCALE, null, null, fqnOfType(b.type), b)
        return true
    }

    /** Un paramètre : le JETON EXACT du nom (recherche en tête). */
    override fun visitArgument(node: Argument, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(text, node.sourceStart, node.sourceStart + 200, name) ?: return true
        considerer(range.startOffset, range.endOffset - 1, NatureSymbol.LOCALE, null, null, fqnOfType(b.type), b)
        return true
    }

    /** Un envoi de message : le JETON EXACT du sélecteur. */
    override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? MethodBinding ?: return true
        val owner = fqnTopOfType(b.declaringClass) ?: return true
        val name = try { String(b.selector) } catch (_: Exception) { null } ?: return true
        // La position EXACTE du sélecteur (piège des envois chaînés — un
        // sourceStart d'envoi couvre TOUT le chaînage, voir ReadAst.rangeSelector).
        val range = ReadAst.rangeSelector(node, text) ?: return true
        considerer(
            range.startOffset, range.endOffset - 1, NatureSymbol.METHOD,
            KeyUsages.Method(owner, name, b.parameters?.size ?: 0),
            owner, fqnOfType(b.returnType), b,
        )
        return true
    }

    /** Une référence de champ explicite : le JETON EXACT du nom (recherche). */
    override fun visitReferenceField(node: FieldReference, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? FieldBinding ?: return true
        val owner = fqnTopOfType(b.declaringClass) ?: return true
        val name = try { String(node.token) } catch (_: Exception) { null } ?: return true
        // +1 sur sourceEnd : plageJeton traite limite comme EXCLUE, or ecj
        // pose sourceEnd sur le DERNIER caractère (inclus) — sans lui, la
        // fenêtre ampute le jeton final (« this.x » → « this. » sans le x)
        // et l'occurrence est perdue silencieusement (V-A2, mesuré corpus
        // basicsample : le this.mDiskIO du constructeur manquait → rename
        // cassé, G-005).
        val range = rangeToken(text, node.sourceStart, node.sourceEnd + 1, name) ?: return true
        considerer(
            range.startOffset, range.endOffset - 1, NatureSymbol.FIELD,
            KeyUsages.Field(owner, String(b.name)),
            owner, fqnOfType(b.type), b,
        )
        return true
    }

    /** Une référence de type QUALIFIÉE : le SEGMENT du nom simple (jeton exact). */
    override fun visit(node: QualifiedTypeReference, scope: BlockScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    /** Une référence de type QUALIFIÉE : le SEGMENT du nom simple (jeton exact). */
    override fun visit(node: QualifiedTypeReference, scope: ClassScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    /** Une référence de type qualifiée paramétrée : le SEGMENT du nom simple. */
    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference, scope: BlockScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    /** Une référence de type qualifiée paramétrée : le SEGMENT du nom simple. */
    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference, scope: ClassScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    /** Considère le dernier SEGMENT d'une référence de type qualifiée. */
    private fun considererTypeQualifie(node: QualifiedTypeReference) {
        val reference = try { node.resolvedType } catch (_: Exception) { null } as? ReferenceBinding ?: return
        val fqn = fqnCompletOfType(reference) ?: return
        val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return
        val last = positions.lastOrNull() ?: return
        val start = (last ushr 32).toInt()
        val end = last.toInt()
        if (position in start..end) {
            considerer(start, end, NatureSymbol.TYPE, KeyUsages.Type(fqn), null, fqn, reference)
        }
    }

    /** Les segments d'import : le type importé, le membre statique importé. */
    override fun visitImport(node: ImportReference, scope: CompilationUnitScope?): Boolean {
        val link = links[node]
        val resolved = try { link?.resolvedImport } catch (_: Exception) { null }
        val isStatic = try { node.isStatic() } catch (_: Exception) { false }
        val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return true
        val tokens = try { node.tokens?.map { String(it) } } catch (_: Exception) { null } ?: return true

        // Dernier segment : le type (import simple, à la demande, statique
        // à la demande) ou le membre (import statique nominatif).
        run {
            val i = tokens.lastIndex
            val p = positions.getOrNull(i) ?: return@run
            val start = (p ushr 32).toInt()
            val end = p.toInt()
            if (position in start..end) {
                when (val b = resolved) {
                    is ReferenceBinding -> {
                        val fqn = fqnCompletOfType(b)
                        if (fqn != null) {
                            considerer(start, end, NatureSymbol.TYPE, KeyUsages.Type(fqn), null, fqn, b)
                        }
                    }
                    is FieldBinding -> {
                        val owner = fqnTopOfType(b.declaringClass)
                        if (owner != null) {
                            considerer(
                                start, end, NatureSymbol.FIELD,
                                KeyUsages.Field(owner, String(b.name)),
                                owner, fqnOfType(b.type), b,
                            )
                        }
                    }
                    is MethodBinding -> {
                        val owner = fqnTopOfType(b.declaringClass)
                        if (owner != null) {
                            considerer(
                                start, end, NatureSymbol.METHOD,
                                KeyUsages.Method(owner, String(b.selector), b.parameters?.size ?: 0),
                                owner, fqnOfType(b.returnType), b,
                            )
                        }
                    }
                    else -> {}
                }
            }
        }

        // Avant-dernier segment d'un import statique nominatif : le nom
        // simple du type porteur du membre importé.
        if (isStatic && tokens.size >= 2) {
            val i = tokens.size - 2
            val p = positions.getOrNull(i) ?: return true
            val start = (p ushr 32).toInt()
            val end = p.toInt()
            if (position in start..end) {
                val declaring = when (val b = resolved) {
                    is FieldBinding -> b.declaringClass
                    is MethodBinding -> b.declaringClass
                    else -> null
                }
                val fqn = fqnCompletOfType(declaring)
                if (fqn != null && tokens[i] == fqn.substringAfterLast('.')) {
                    considerer(start, end, NatureSymbol.TYPE, KeyUsages.Type(fqn), null, fqn, declaring)
                }
            }
        }
        return true
    }
}

// --------------------------------------------------------------------- //
// Phase USAGES — le collecteur d'occurrences (fiche 026)
// --------------------------------------------------------------------- //

/**
 * Collecteur des occurrences d'un renommage dans UNE unité résolue
 * (étage N5 — fiche 026) : la même correspondance EXACTE par clé de
 * binding que le collecteur d'usages de l'étage N4, ÉTENDUE aux cas
 * du renommage :
 *
 *  - TYPE : les CONSTRUCTEURS (déclaration + le sélecteur compte pour
 *    le type) et les IMPORTS (segment du nom simple) sont des
 *    occurrences comme les autres ;
 *  - CHAMP/MÉTHODE : un IMPORT STATIQUE nominatif portant le membre
 *    est retouché ;
 *  - références de type QUALIFIÉES : l'occurrence couvre le segment du
 *    nom SIMPLE (le jeton exact), jamais la référence entière ;
 *  - OVERRIDES (opt-in) : les déclarations outrépassées des sous-types
 *    suivent le renommage quand l'utilisateur l'arme explicitement.
 */
internal class CollectorOccurrencesRename(
    private val source: String,
    private val key: KeyUsages?,
    private val localeTarget: LocalVariableBinding?,
    private val followOverrides: Boolean = false,
    private val links: Map<ImportReference, ImportBinding> = emptyMap(),
) : ReadAst.VisitorResilient() {

    /** Une occurrence : plage du JETON exact + drapeau déclaration. */
    data class Occurrence(val range: TextRange, val isDeclaration: Boolean)

    val occurrences = ArrayList<Occurrence>()

    /** Le sélecteur LISIBLE d'un binding : le nom du type pour un CONSTRUCTEUR (le sélecteur brut est `<init>` — mesuré V-D2). */
    private fun selectorOf(b: MethodBinding): String = runCatching {
        if (b.isConstructor()) String(b.declaringClass.compoundName.last()) else String(b.selector)
    }.getOrDefault(String(b.selector))

    /** Vrai sss la méthode binding correspond à la clé méthode (ou à un override suivi). */
    private fun matches(b: MethodBinding): Boolean {
        val m = key as? KeyUsages.Method ?: return false
        val owner = fqnTopOfType(b.declaringClass) ?: return false
        if (owner != m.fqnOwner) {
            // Opt-in overrides : la déclaration d'un sous-type (même
            // sélecteur, même arité) suit le renommage de la base.
            return followOverrides &&
                selectorOf(b) == m.selector &&
                (b.parameters?.size ?: 0) == m.nbParameters &&
                isSubTypeFqn(b.declaringClass, m.fqnOwner)
        }
        return selectorOf(b) == m.selector && (b.parameters?.size ?: 0) == m.nbParameters
    }

    /** Vrai ssi le champ binding correspond à la clé champ. */
    private fun matches(b: FieldBinding): Boolean {
        val c = key as? KeyUsages.Field ?: return false
        return fqnTopOfType(b.declaringClass) == c.fqnOwner && String(b.name) == c.name
    }

    /** Vrai ssi le type binding correspond à la clé type. */
    private fun matches(b: ReferenceBinding): Boolean {
        val t = key as? KeyUsages.Type ?: return false
        return fqnCompletOfType(b) == t.fqn
    }

    /** Vrai ssi la locale binding EST la locale cible (identité). */
    private fun matches(b: LocalVariableBinding): Boolean = b === localeTarget

    /** Retient une occurrence (plage du jeton exact). */
    private fun retain(start: Int, end: Int, isDeclaration: Boolean) {
        occurrences.add(Occurrence(TextRange(start, end + 1), isDeclaration))
    }

    override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null }
        if (b is MethodBinding && matches(b)) {
            // La position EXACTE du sélecteur (piège des envois chaînés —
            // un sourceStart d'envoi couvre TOUT le chaînage, voir
            // ReadAst.rangeSelector).
            val range = ReadAst.rangeSelector(node, source)
            if (range != null) retain(range.startOffset, range.endOffset - 1, false)
        }
        return true
    }

    // V-D2 (socle safe-delete, ADR 0027 (e)) : les sites `new X(…)` comptent
    // pour la MÉTHODE constructeur — le binding d'une AllocationExpression
    // est le MethodBinding du constructeur (sélecteur = nom simple du type).
    override fun visitAllocation(node: AllocationExpression, scope: BlockScope?): Boolean {
        considererInvocation(node.binding, node.type?.sourceStart ?: node.sourceStart, node.type?.sourceEnd ?: node.sourceEnd)
        return true
    }

    // V-D2 : allocations QUALIFIÉES (le répartiteur d'ecj route chaque nœud
    // vers SA signature — visiteAllocation ne les voit jamais).
    override fun visit(node: QualifiedAllocationExpression, scope: BlockScope?): Boolean {
        considererInvocation(node.binding, node.type?.sourceStart ?: node.sourceStart, node.type?.sourceEnd ?: node.sourceEnd)
        return true
    }

    // V-D2 : les références de méthode `X::m` comptent pour la MÉTHODE
    // visée (getExactMethod — les non exactes restent hors correspondance).
    override fun visit(node: ReferenceExpression, scope: BlockScope?): Boolean {
        val b = try { node.getExactMethod() } catch (_: Exception) { null }
        val name = try { String(node.selector) } catch (_: Exception) { null }
        if (b is MethodBinding && matches(b) && name != null) {
            retain(node.nameSourceStart, node.nameSourceStart + name.length - 1, false)
        }
        return true
    }

    /** Le binding d'un site d'invocation (constructeur ou méthode) contre la clé MÉTHODE. */
    private fun considererInvocation(b: org.eclipse.jdt.internal.compiler.lookup.Binding?, startType: Int, endType: Int) {
        if (b !is MethodBinding || !matches(b)) return
        // Le JETON cherché est le sélecteur LISIBLE (le nom du type pour un
        // constructeur — `<init>` n'existe pas dans le texte source). La
        // LIMITE de plageJeton est EXCLUE (mesuré) : sourceEnd du type est
        // INCLUSIF — +1 pour ne pas couper la dernière lettre du nom.
        val name = selectorOf(b)
        val range = rangeToken(source, startType, endType + 1, name) ?: return
        retain(range.startOffset, range.endOffset - 1, false)
    }

    override fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null }
        if (b is MethodBinding && matches(b)) {
            val name = try { String(node.selector) } catch (_: Exception) { null } ?: return true
            val range = rangeToken(source, node.sourceStart, node.sourceStart + 120, name)
            if (range != null) retain(range.startOffset, range.endOffset - 1, true)
        }
        return true
    }

    /** Le CONSTRUCTEUR compte pour le type (fiche 026) — jeton exact du sélecteur. */
    override fun visitConstructor(node: ConstructorDeclaration, scope: ClassScope?): Boolean {
        val t = key as? KeyUsages.Type ?: return true
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        if (fqnCompletOfType(b.declaringClass) != t.fqn) return true
        val name = try { String(node.selector) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(source, node.sourceStart, node.sourceStart + 120, name)
        if (range != null) retain(range.startOffset, range.endOffset - 1, true)
        return true
    }

    override fun visitReferenceSimple(node: SingleNameReference, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null }
        when {
            b is LocalVariableBinding && matches(b) -> retain(node.sourceStart, node.sourceEnd, false)
            b is FieldBinding && matches(b) -> retain(node.sourceStart, node.sourceEnd, false)
            b is ReferenceBinding && matches(b) -> retain(node.sourceStart, node.sourceEnd, false)
        }
        return true
    }

    override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: BlockScope?): Boolean {
        val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return true
        val others = try { node.otherBindings } catch (_: Exception) { null }
        runCatching {
            val b = node.binding
            val p0 = positions.getOrNull(0) ?: return@runCatching
            val start = (p0 ushr 32).toInt()
            val end = p0.toInt()
            when {
                b is LocalVariableBinding && matches(b) -> retain(start, end, false)
                b is FieldBinding && matches(b) -> retain(start, end, false)
                b is ReferenceBinding && matches(b) -> retain(start, end, false)
            }
        }
        for (i in 1 until positions.size) {
            val b = others?.getOrNull(i - 1) ?: continue
            runCatching {
                val p = positions[i]
                val start = (p ushr 32).toInt()
                val end = p.toInt()
                if (b is FieldBinding && matches(b)) retain(start, end, false)
            }
        }
        return true
    }

    override fun visitReferenceField(node: FieldReference, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? FieldBinding ?: return true
        if (matches(b)) {
            val name = try { String(node.token) } catch (_: Exception) { null }
            if (name != null) {
                // +1 sur sourceEnd : plageJeton traite limite comme EXCLUE, or
                // ecj pose sourceEnd sur le DERNIER caractère (inclus) — le
                // jeton d'un FieldReference (`this.x`) est en FIN de plage : la
                // fenêtre amputée du dernier caractère ne le trouve pas et
                // l'occurrence est perdue (V-A2, G-005 — this.mDiskIO).
                val range = rangeToken(source, node.sourceStart, node.sourceEnd + 1, name)
                if (range != null) retain(range.startOffset, range.endOffset - 1, false)
            }
        }
        return true
    }

    override fun visitLocale(node: LocalDeclaration, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        if (b is LocalVariableBinding && matches(b)) {
            val name = String(node.name)
            val range = rangeToken(source, node.sourceStart, node.sourceStart + 200, name) ?: return true
            retain(range.startOffset, range.endOffset - 1, true)
        }
        return true
    }

    override fun visitArgument(node: Argument, scope: BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        if (b is LocalVariableBinding && matches(b)) {
            val name = String(node.name)
            val range = rangeToken(source, node.sourceStart, node.sourceStart + 200, name) ?: return true
            retain(range.startOffset, range.endOffset - 1, true)
        }
        return true
    }

    override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        if (b is FieldBinding && matches(b)) {
            val name = String(node.name)
            val range = rangeToken(source, node.sourceStart, node.sourceStart + 200, name) ?: return true
            retain(range.startOffset, range.endOffset - 1, true)
        }
        return true
    }

    override fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? ReferenceBinding ?: return true
        if (matches(b)) {
            val name = String(node.name)
            val range = rangeToken(source, node.sourceStart, node.sourceStart + 200, name) ?: return true
            retain(range.startOffset, range.endOffset - 1, true)
        }
        return true
    }

    // --- références de type : toutes variantes, SEGMENT simple pour les qualifiées ---

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.SingleTypeReference, scope: BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.SingleTypeReference, scope: ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: QualifiedTypeReference, scope: BlockScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    override fun visit(node: QualifiedTypeReference, scope: ClassScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference, scope: BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference, scope: ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference, scope: BlockScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference, scope: ClassScope?): Boolean {
        considererTypeQualifie(node)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference, scope: BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference, scope: ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    /** Une référence de type SIMPLE : le jeton exact. */
    private fun considererType(start: Int, end: Int, type: org.eclipse.jdt.internal.compiler.lookup.TypeBinding?) {
        val reference = type as? ReferenceBinding ?: return
        if (matches(reference)) retain(start, end, false)
    }

    /** Une référence de type QUALIFIÉE : le SEGMENT du nom simple (jeton exact). */
    private fun considererTypeQualifie(node: QualifiedTypeReference) {
        val reference = try { node.resolvedType } catch (_: Exception) { null } as? ReferenceBinding ?: return
        if (!matches(reference)) return
        val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return
        val last = positions.lastOrNull() ?: return
        val start = (last ushr 32).toInt()
        val end = last.toInt()
        if (end >= start) retain(start, end, false)
    }

    // --- imports : le segment du nom importé est une occurrence ---

    override fun visitImport(node: ImportReference, scope: CompilationUnitScope?): Boolean {
        val key = key ?: return true
        val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return true
        val tokens = try { node.tokens?.map { String(it) } } catch (_: Exception) { null } ?: return true
        val link = links[node]
        val resolved = try { link?.resolvedImport } catch (_: Exception) { null }
        val isStatic = try { node.isStatic() } catch (_: Exception) { false }

        fun retainSegment(i: Int) {
            val p = positions.getOrNull(i) ?: return
            val start = (p ushr 32).toInt()
            val end = p.toInt()
            if (end >= start) retain(start, end, false)
        }

        when (key) {
            is KeyUsages.Type -> {
                when {
                    resolved is ReferenceBinding && fqnCompletOfType(resolved) == key.fqn ->
                        retainSegment(tokens.lastIndex)
                    (resolved is FieldBinding || resolved is MethodBinding) -> {
                        val declaring = when (val b = resolved) {
                            is FieldBinding -> b.declaringClass
                            is MethodBinding -> b.declaringClass
                            else -> null
                        }
                        if (declaring != null && fqnCompletOfType(declaring) == key.fqn && tokens.size >= 2) {
                            retainSegment(tokens.size - 2)
                        }
                    }
                    // Repli textuel (import non résolu) : un import est
                    // PLEINEMENT qualifié — le texte ne peut pas mentir.
                    resolved == null && !isStatic && tokens.joinToString(".") == key.fqn ->
                        retainSegment(tokens.lastIndex)
                    else -> {}
                }
            }
            is KeyUsages.Field -> {
                when {
                    resolved is FieldBinding &&
                        fqnCompletOfType(resolved.declaringClass) == key.fqnOwner &&
                        String(resolved.name) == key.name -> retainSegment(tokens.lastIndex)
                    resolved == null && isStatic &&
                        tokens.joinToString(".") == "${key.fqnOwner}.${key.name}" ->
                        retainSegment(tokens.lastIndex)
                    else -> {}
                }
            }
            is KeyUsages.Method -> {
                when {
                    resolved is MethodBinding &&
                        fqnCompletOfType(resolved.declaringClass) == key.fqnOwner &&
                        String(resolved.selector) == key.selector -> retainSegment(tokens.lastIndex)
                    resolved == null && isStatic &&
                        tokens.joinToString(".") == "${key.fqnOwner}.${key.selector}" ->
                        retainSegment(tokens.lastIndex)
                    else -> {}
                }
            }
        }
        return true
    }
}

// --------------------------------------------------------------------- //
// Phase CONFLITS — l'analyseur des périmètres et le chasseur d'overrides
// --------------------------------------------------------------------- //

/**
 * Analyseur des périmètres d'une unité déclarante (phase CONFLITS) :
 * les noms des MEMBRES par classe déclarante, les LOCALES par méthode
 * hôte, les TYPES de l'unité — la matière première des collisions
 * NOM_PRIS et MASQUAGE.
 *
 * @param source le texte de l'unité déclarante.
 * @param symbole la cible du renommage (l'identité de binding de la
 *   locale sert à retrouver sa méthode hôte).
 */
internal class AnalyzerPerimetres(
    private val source: String,
    symbol: SymbolAuCaret?,
) : ReadAst.VisitorResilient() {

    /** Un membre : nom, plage du jeton, FQN de la classe déclarante. */
    private val members = ArrayList<Triple<String, TextRange, String>>()

    /** Une locale : nom, plage du jeton, méthode hôte. */
    private val locales = ArrayList<Triple<String, TextRange, AbstractMethodDeclaration>>()

    /** Les types déclarés dans l'unité : nom simple + plage du jeton. */
    private val types = ArrayList<Pair<String, TextRange>>()

    /** La méthode hôte de la locale cible (périmètre d'une locale). */
    internal var methodHost: AbstractMethodDeclaration? = null
        private set

    /** La pile des méthodes et constructeurs en cours de traversée. */
    private val stack = ArrayDeque<AbstractMethodDeclaration>()

    private val localeTarget = symbol?.bindingEcj as? LocalVariableBinding

    override fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean {
        stack.addLast(node)
        val b = try { node.binding } catch (_: Exception) { null }
        if (b is MethodBinding) {
            val fqn = fqnCompletOfType(b.declaringClass)
            val name = try { String(node.selector) } catch (_: Exception) { null }
            if (fqn != null && name != null) {
                val range = rangeToken(source, node.sourceStart, node.sourceStart + 120, name)
                if (range != null) members.add(Triple(name, range, fqn))
            }
        }
        return true
    }

    override fun endMethod(node: MethodDeclaration, scope: ClassScope?) {
        if (stack.isNotEmpty() && stack.last() === node) stack.removeLast()
    }

    /**
     * Un constructeur entre dans la pile (les locales de son corps ont
     * une méthode hôte) mais PAS dans les membres — un constructeur
     * n'occupe pas l'espace des noms de champs/méthodes.
     */
    override fun visitConstructor(node: ConstructorDeclaration, scope: ClassScope?): Boolean {
        stack.addLast(node)
        return true
    }

    override fun endConstructor(node: ConstructorDeclaration, scope: ClassScope?) {
        if (stack.isNotEmpty() && stack.last() === node) stack.removeLast()
    }

    override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null }
        if (b is FieldBinding) {
            val fqn = fqnCompletOfType(b.declaringClass)
            val name = try { String(node.name) } catch (_: Exception) { null }
            if (fqn != null && name != null) {
                val range = rangeToken(source, node.sourceStart, node.sourceStart + 200, name)
                if (range != null) members.add(Triple(name, range, fqn))
            }
        }
        return true
    }

    override fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean {
        val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
        val range = rangeToken(source, node.sourceStart, node.sourceStart + 200, name) ?: return true
        types.add(Pair(name, range))
        return true
    }

    override fun visitLocale(node: LocalDeclaration, scope: BlockScope?): Boolean {
        recordLocale(node.binding, node.sourceStart, node.name)
        return true
    }

    override fun visitArgument(node: Argument, scope: BlockScope?): Boolean {
        recordLocale(node.binding, node.sourceStart, node.name)
        return true
    }

    /** Enregistre une locale (et sa méthode hôte si c'est la cible). */
    private fun recordLocale(binding: org.eclipse.jdt.internal.compiler.lookup.Binding?, start: Int, name: CharArray) {
        val b = try { binding } catch (_: Exception) { null } as? LocalVariableBinding ?: return
        val text = String(name)
        val range = rangeToken(source, start, start + 200, text) ?: return
        val host = stack.lastOrNull()
        locales.add(Triple(text, range, host ?: return))
        if (localeTarget != null && b === localeTarget && methodHost == null) {
            methodHost = host
        }
    }

    /** Les membres (nom, plage) d'une classe déclarante (FQN complet). */
    fun membersOfTheClass(fqn: String): List<Pair<String, TextRange>> =
        members.filter { it.third == fqn }.map { Pair(it.first, it.second) }

    /** Les locales (nom, plage) des méthodes d'une classe (FQN complet). */
    fun localesSomeMethodsOf(fqn: String): List<Pair<String, TextRange>> {
        val results = ArrayList<Pair<String, TextRange>>()
        for ((name, range, method) in locales) {
            val b = try { method.binding } catch (_: Exception) { null } as? MethodBinding ?: continue
            val declaring = fqnCompletOfType(b.declaringClass)
            if (declaring == fqn) results.add(Pair(name, range))
        }
        return results
    }

    /** Les locales (nom, plage) d'UNE méthode hôte. */
    fun localesOfTheMethod(host: AbstractMethodDeclaration): List<Pair<String, TextRange>> =
        locales.filter { it.third === host }.map { Pair(it.first, it.second) }

    /** Les membres (nom, plage) du type englobant d'une méthode hôte. */
    fun membersOfTypeEnglobant(host: AbstractMethodDeclaration): List<Pair<String, TextRange>> {
        val b = try { host.binding } catch (_: Exception) { null } as? MethodBinding ?: return emptyList()
        val fqn = fqnCompletOfType(b.declaringClass) ?: return emptyList()
        return membersOfTheClass(fqn)
    }

    /** Les types (nom, plage) déclarés dans l'unité. */
    fun typesOfLUnit(): List<Pair<String, TextRange>> = types
}

/**
 * Le chasseur de déclarations OVERRIDES (phase CONFLITS) : les
 * méthodes d'un sous-type portant le sélecteur et l'arité de la cible —
 * celles qui gardent l'ancien nom quand l'opt-in n'est pas armé.
 *
 * @param selecteur le sélecteur de la méthode renommée.
 * @param nbParametres l'arité de la méthode renommée.
 * @param fqnProprietaire le FQN du type déclarant de la méthode renommée.
 * @param source le texte du fichier chassé.
 */
internal class HunterOverrides(
    private val selector: String,
    private val nbParameters: Int,
    private val fqnOwner: String,
    private val source: String,
) : ReadAst.VisitorResilient() {

    /** Les plages des sélecteurs des déclarations outrépassées. */
    val trouvailles = ArrayList<TextRange>()

    override fun visitMethod(node: MethodDeclaration, scope: ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? MethodBinding ?: return true
        val name = try { String(b.selector) } catch (_: Exception) { null } ?: return true
        if (name != selector) return true
        if ((b.parameters?.size ?: 0) != nbParameters) return true
        val declaring = b.declaringClass ?: return true
        val fqn = fqnCompletOfType(declaring) ?: return true
        if (fqn == fqnOwner) return true
        if (!isSubTypeFqn(declaring, fqnOwner)) return true
        val range = rangeToken(source, node.sourceStart, node.sourceStart + 120, name)
        if (range != null) trouvailles.add(range)
        return true
    }
}
