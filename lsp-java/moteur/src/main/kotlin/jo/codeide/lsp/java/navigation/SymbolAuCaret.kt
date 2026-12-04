package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding

/**
 * Nature du symbole identifié au caret (étage N4) : la famille de binding
 * retenue par le [CollecteurSymbole] — elle détermine la clé de
 * correspondance des usages et le routage des définitions.
 */
public enum class NatureSymbol {
    /** Un envoi de message (ou une déclaration de méthode) au caret. */
    METHOD,

    /** Un champ (référence qualifiée, référence simple ou déclaration). */
    FIELD,

    /** Une variable LOCALE ou un paramètre (périmètre de l'unité courante). */
    LOCALE,

    /** Une référence ou une déclaration de TYPE. */
    TYPE,
}

/**
 * Clé de correspondance d'un symbole pour la recherche d'usages croix
 * fichiers (étage N4 — ADR 0014 : identification par clé de BINDING, les
 * homonymes sont départagés par le propriétaire et l'arité).
 *
 * Les LOCALES n'ont pas de clé croix-fichiers (périmètre de leur méthode)
 * — elles vivent dans l'arbre courant, par identité de binding.
 */
public sealed interface KeyUsages {
    /** Une méthode : propriétaire top-niveau + sélecteur + arité. */
    public data class Method(
        public val fqnOwner: String,
        public val selector: String,
        public val nbParameters: Int,
    ) : KeyUsages

    /** Un champ : propriétaire top-niveau + nom. */
    public data class Field(
        public val fqnOwner: String,
        public val name: String,
    ) : KeyUsages

    /** Un type : FQN source complet (formes imbriquées comprises). */
    public data class Type(public val fqn: String) : KeyUsages
}

/**
 * Le symbole identifié au caret (étage N4) : la référence la plus
 * PROFONDE couvrant la position, avec la précision de SEGMENT exigée par
 * la fiche 049 — « la position EXACTE du caret est contractuelle : sur le
 * récepteur → le paramètre ; sur le point → le dernier chaînon ; sur le
 * segment → le membre visé ».
 *
 * @property nature la famille du symbole.
 * @property cleUsages la clé de correspondance croix-fichiers (null pour
 *   une locale — périmètre unité courante, et pour tout binding non sain).
 * @property fqnProprietaire le FQN du type DÉCLARANT (classe qui porte la
 *   déclaration — la cible d'un GO TO definition) ; null pour une locale
 *   (aucune classe déclarante) et pour un type (le propriétaire EST le
 *   type — voir [fqnTypeDuSymbole]).
 * @property fqnTypeDuSymbole le FQN du TYPE du symbole (variable → son
 *   type déclaré ; référence de type → elle-même ; méthode → son type de
 *   RETOUR) — la cible d'un GO TO typeDefinition. Null pour un type de
 *   base (`int`) : « un type de base n'a pas de déclaration à visiter ».
 * @property jeton la plage du JETON visé dans la source de l'arbre.
 * @property bindingEcj le binding ecj sous-jacent (méthode, champ,
 *   locale ou type) — usage MOTEUR interne uniquement (les types ecj ne
 *   traversent pas l'API publique du dépôt).
 */
public class SymbolAuCaret(
    public val nature: NatureSymbol,
    public val keyUsages: KeyUsages?,
    public val fqnOwner: String?,
    public val fqnTypeOfSymbol: String?,
    public val token: TextRange,
    internal val bindingEcj: org.eclipse.jdt.internal.compiler.lookup.Binding? = null,
)

/**
 * Registre des déclarations d'une unité (étage N4) : les maps
 * binding → nœud de déclaration pour les champs, méthodes et types — le
 * socle des définitions INTRA-fichier (la déclaration vit dans l'unité
 * courante) et du marquage « est-ce la déclaration ? » des usages.
 */
internal class RegistryUnit : ReadAst.VisitorResilient() {
    val fields = HashMap<FieldBinding, FieldDeclaration>()
    val methods = HashMap<MethodBinding, MethodDeclaration>()
    val types = HashMap<ReferenceBinding, TypeDeclaration>()

    override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
        try {
            node.binding?.let { fields[it] = node }
        } catch (_: Exception) {
            // Binding malade : déclaration écartée.
        }
        return true
    }

    override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        try {
            node.binding?.let { methods[it] = node }
        } catch (_: Exception) {
            // idem
        }
        return true
    }

    override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        try {
            (node.binding as? ReferenceBinding)?.let { types[it] = node }
        } catch (_: Exception) {
            // idem
        }
        return true
    }
}

/**
 * Collecteur du symbole au caret (étage N4) : la référence la plus
 * profonde couvrant l'offset, AVEC la précision de segment des références
 * qualifiées (fiche 049). Les nœuds sont retenus par TAILLE CROISSANTE :
 * le plus serré gagne — sur le récepteur d'un envoi, la référence simple
 * du récepteur (plus courte) départage l'envoi entier.
 *
 * La couverture des segments d'une référence qualifiée `a.tag` passe par
 * `sourcePositions` (positions empilées start/end de chaque jeton) : le
 * binding du segment 0 vit dans `binding`, celui du segment i vit dans
 * `otherBindings[i - 1]` (convention ecj — le récepteur d'abord, les
 * chaînons ensuite).
 */
internal open class CollectorSymbol(
    private val source: String,
    private val offset: Int,
) : ReadAst.VisitorResilient() {

    /** Le meilleur candidat courant : le plus serré couvrant le caret. */
    private var tailleBest = Int.MAX_VALUE
    private var token: TextRange? = null
    private var nature: NatureSymbol? = null
    private var key: KeyUsages? = null
    private var fqnOwner: String? = null
    private var fqnType: String? = null
    private var binding: org.eclipse.jdt.internal.compiler.lookup.Binding? = null

    /**
     * Retient un candidat couvrant le caret s'il est plus serré que le
     * courant — CHAMP PAR CHAMP (un candidat sans clé écrase la clé du
     * candidat précédent : la locale du récepteur ne porte pas la clé du
     * champ du dernier chaînon).
     *
     * V-D2 (mesuré au banc) : l'égalité d'étendue LASSE PASSER le dernier
     * candidat — la fenêtre « +120 » de la TÊTE d'une méthode déborde sur
     * la méthode SUIVANTE quand elles sont proches, et le candidat vu en
     * PREMIER volait alors le caret posé sur le nom de la suivante : la
     * tête de la DERNIÈRE (la plus profonde, la plus proche) gagne l'égalité.
     */
    fun considerer(
        start: Int,
        end: Int,
        nature: NatureSymbol,
        key: KeyUsages?,
        owner: String?,
        typeFqn: String?,
        bindingEcj: org.eclipse.jdt.internal.compiler.lookup.Binding?,
    ) {
        if (offset < start || offset > end) return
        if (end - start > tailleBest) return
        tailleBest = end - start
        token = TextRange(start, end + 1)
        this.nature = nature
        this.key = key
        fqnOwner = owner
        fqnType = typeFqn
        binding = bindingEcj
    }

    override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        when (b) {
            is LocalVariableBinding -> considerer(
                node.sourceStart, node.sourceEnd, NatureSymbol.LOCALE,
                key = null,
                owner = null,
                typeFqn = fqnOfType(b.type),
                bindingEcj = b,
            )
            is FieldBinding -> {
                val owner = fqnTopOf(b.declaringClass)
                if (owner != null) {
                    considerer(
                        node.sourceStart, node.sourceEnd, NatureSymbol.FIELD,
                        key = KeyUsages.Field(owner, String(b.name)),
                        owner = owner,
                        typeFqn = fqnOfType(b.type),
                        bindingEcj = b,
                    )
                }
            }
            else -> (b as? ReferenceBinding)?.let { rb ->
                val fqn = fqnCompletOf(rb)
                if (fqn != null) {
                    considerer(
                        node.sourceStart, node.sourceEnd, NatureSymbol.TYPE,
                        key = KeyUsages.Type(fqn),
                        owner = null,
                        typeFqn = fqn,
                        bindingEcj = rb,
                    )
                }
            }
        }
        return true
    }

    override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return true
        val others = try { node.otherBindings } catch (_: Exception) { null }
        // Segment 0 : le récepteur (binding du PREMIER jeton).
        runCatching {
            val p0 = positions.getOrNull(0) ?: return@runCatching
            val start = (p0 ushr 32).toInt()
            val end = p0.toInt()
            if (offset in start..end) {
                when (val b = node.binding) {
                    is LocalVariableBinding -> considerer(start, end, NatureSymbol.LOCALE, null, null, fqnOfType(b.type), b)
                    is FieldBinding -> {
                        val owner = fqnTopOf(b.declaringClass)
                        if (owner != null) {
                            considerer(
                                start, end, NatureSymbol.FIELD,
                                KeyUsages.Field(owner, String(b.name)),
                                owner, fqnOfType(b.type), b,
                            )
                        }
                    }
                    else -> (b as? ReferenceBinding)?.let { rb ->
                        val fqn = fqnCompletOf(rb)
                        if (fqn != null) {
                            considerer(start, end, NatureSymbol.TYPE, KeyUsages.Type(fqn), null, fqn, rb)
                        }
                    }
                }
            }
        }
        // Segments suivants : les chaînons (otherBindings[i - 1]).
        for (i in 1 until positions.size) {
            val b = others?.getOrNull(i - 1) ?: continue
            if (b !is FieldBinding) continue
            runCatching {
                val p = positions[i]
                val start = (p ushr 32).toInt()
                val end = p.toInt()
                if (offset in start..end) {
                    val owner = fqnTopOf(b.declaringClass)
                    if (owner != null) {
                        considerer(
                            start, end, NatureSymbol.FIELD,
                            KeyUsages.Field(owner, String(b.name)),
                            owner,
                            fqnOfType(b.type),
                            b,
                        )
                    }
                }
            }
        }
        // Forme « liaison unique » (V-B2) : pour `Type.Nested.champ`, ecj
        // lie le DERNIER segment dans `binding` et laisse `otherBindings`
        // NULL — le caret sur le dernier jeton désigne quand même le champ
        // (latence de navigation comblée pour TOUTE référence qualifiée
        // statique, `R.layout.x` compris).
        if (others == null && positions.isNotEmpty()) {
            runCatching {
                val b = node.binding
                if (b is FieldBinding) {
                    val p = positions[positions.size - 1]
                    val start = (p ushr 32).toInt()
                    val end = p.toInt()
                    if (offset in start..end) {
                        val owner = fqnTopOf(b.declaringClass)
                        if (owner != null) {
                            considerer(
                                start, end, NatureSymbol.FIELD,
                                KeyUsages.Field(owner, String(b.name)),
                                owner,
                                fqnOfType(b.type),
                                b,
                            )
                        }
                    }
                }
            }
        }
        return true
    }

    override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? FieldBinding ?: return true
        val owner = fqnTopOf(b.declaringClass) ?: return true
        val tokenName = try {
            val name = String(node.token)
            TextRange(node.sourceStart, node.sourceStart + name.length)
        } catch (_: Exception) {
            null
        } ?: return true
        considerer(
            tokenName.startOffset, tokenName.endOffset - 1, NatureSymbol.FIELD,
            KeyUsages.Field(owner, String(b.name)),
            owner,
            fqnOfType(b.type),
            b,
        )
        return true
    }

    override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? MethodBinding ?: return true
        val owner = fqnTopOf(b.declaringClass) ?: return true
        considerer(
            node.sourceStart, node.sourceEnd, NatureSymbol.METHOD,
            KeyUsages.Method(owner, String(b.selector), b.parameters?.size ?: 0),
            owner,
            fqnOfType(b.returnType),
            b,
        )
        return true
    }

    override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        val t = try { node.resolvedType } catch (_: Exception) { null } as? ReferenceBinding ?: return true
        val fqn = fqnCompletOf(t) ?: return true
        considerer(
            node.sourceStart, node.sourceEnd, NatureSymbol.TYPE,
            KeyUsages.Type(fqn),
            null,
            fqn,
            t,
        )
        return true
    }

    override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        considerer(
            node.sourceStart, node.sourceStart + node.name.size - 1, NatureSymbol.LOCALE,
            null, null, fqnOfType(b.type),
            b,
        )
        return true
    }

    override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val owner = fqnTopOf(b.declaringClass) ?: return true
        considerer(
            node.sourceStart, node.sourceStart + node.name.size - 1, NatureSymbol.FIELD,
            KeyUsages.Field(owner, String(b.name)),
            owner,
            fqnOfType(b.type),
            b,
        )
        return true
    }

    override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val owner = fqnTopOf(b.declaringClass) ?: return true
        // Le nom déclaré est plus serré que la méthode entière — la plage
        // couvre la TÊTE (modificateurs + type de retour compris) et le
        // sélecteur est retrouvé par balayage (convention N3).
        considerer(
            node.sourceStart, node.sourceStart + 120, NatureSymbol.METHOD,
            KeyUsages.Method(owner, String(b.selector), b.parameters?.size ?: 0),
            owner,
            fqnOfType(b.returnType),
            b,
        )
        return true
    }

    // V-D2 (mesuré) : le CONSTRUCTEUR porte la clé MÉTHODE au NOM SIMPLE
    // DU TYPE — le sélecteur du BINDING est `<init>` (mesuré), le nœud AST
    // porte le nom de la classe. Le constructeur PAR DÉFAUT synthétique
    // (posé sur le nom du type) ne compte JAMAIS : le caret là-bas vise le
    // TYPE. Sans ce pont, `references` au caret d'un constructeur ne voyait
    // RIEN et le safe delete passait la garde.
    override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        if (runCatching { node.isDefaultConstructor() }.getOrDefault(false)) return true
        val b = try { node.binding } catch (_: Exception) { null } ?: return true
        val owner = fqnTopOf(b.declaringClass) ?: return true
        considerer(
            node.sourceStart, node.sourceStart + 120, NatureSymbol.METHOD,
            KeyUsages.Method(owner, String(node.selector), b.parameters?.size ?: 0),
            owner,
            null,
            b,
        )
        return true
    }

    override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        val b = try { node.binding } catch (_: Exception) { null } as? ReferenceBinding ?: return true
        val fqn = fqnCompletOf(b) ?: return true
        considerer(
            node.sourceStart, node.sourceStart + node.name.size - 1, NatureSymbol.TYPE,
            KeyUsages.Type(fqn),
            null,
            fqn,
            b,
        )
        return true
    }

    // --- références de type : toutes les variantes (héritage direct d'ASTVisitor) ---

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    override fun visit(node: org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
        considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
        return true
    }

    /** Considère une référence de type : le type EST à la fois propriété et type du symbole. */
    private fun considererType(start: Int, end: Int, type: TypeBinding?) {
        val reference = type as? ReferenceBinding ?: return
        val fqn = fqnCompletOf(reference) ?: return
        considerer(start, end, NatureSymbol.TYPE, KeyUsages.Type(fqn), null, fqn, reference)
    }

    /** Le symbole identifié, ou null (caret sans binding — blanc, commentaire). */
    fun symbol(): SymbolAuCaret? {
        val nature = nature ?: return null
        val token = token ?: return null
        return SymbolAuCaret(nature, key, fqnOwner, fqnType, token, binding)
    }

    // --- extraction de FQN (défensif : tout binding ecj peut être malade) ---

    /** FQN complet d'un type (formes imbriquées comprises : `demo.Outer.Inner`). */
    private fun fqnCompletOf(type: ReferenceBinding?): String? = try {
        type?.compoundName?.joinToString(".") { String(it) }
    } catch (_: Exception) {
        null
    }

    /** FQN du type TOP-NIVEAU porteur (les imbriqués retombent sur l'englobant). */
    private fun fqnTopOf(type: ReferenceBinding?): String? = try {
        var current = type ?: return null
        while (current.enclosingType() != null) current = current.enclosingType()
        current.compoundName?.joinToString(".") { String(it) }
    } catch (_: Exception) {
        null
    }

    /** FQN d'un type quelconque (null pour un type de base — `int` n'a pas de déclaration). */
    private fun fqnOfType(type: TypeBinding?): String? = try {
        when (type) {
            null -> null
            is ReferenceBinding -> fqnCompletOf(type)
            else -> null // type de base ou tableau : pas de déclaration à visiter
        }
    } catch (_: Exception) {
        null
    }
}
