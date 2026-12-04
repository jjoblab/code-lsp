package jo.codeide.lsp.java.coloring

import org.eclipse.jdt.internal.compiler.ast.Argument
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import jo.codeide.lsp.java.internal.ReadAst

/**
 * Le genre d'un jeton sémantique (vague V-G — ADR 0031 (a),
 * `textDocument/semanticTokens`) : les CATÉGORIES de la légende du
 * serveur — types (classe/interface/énumération), annotation, méthode,
 * champ, paramètre, locale. Les noms suivent les types STANDARD de la
 * légende LSP (voir la légende côté protocole : `class`, `interface`,
 * `enum`, `decorator`, `method`, `property`, `parameter`, `variable`).
 */
public enum class KindToken {
    /** Déclaration ou référence d'une CLASSE. */
    CLASSE,

    /** Déclaration ou référence d'une INTERFACE. */
    INTERFACE,

    /** Déclaration ou référence d'une ÉNUMÉRATION. */
    ENUM,

    /** Usage d'une ANNOTATION (`@Override`, `@Foo(…)`) — `decorator` LSP. */
    ANNOTATION,

    /** Déclaration ou référence d'une MÉTHODE (invocation, constructeur). */
    METHOD,

    /** Déclaration ou référence d'un CHAMP (`property` LSP). */
    PROPERTY,

    /** Déclaration ou référence d'un PARAMÈTRE de méthode. */
    PARAMETER,

    /** Déclaration ou référence d'une VARIABLE LOCALE. */
    VARIABLE,
}

/**
 * Un jeton sémantique rendu par le moteur (V-G — ADR 0031 (a)) : le
 * couple (position, nature) que le protocole encode en deltas relatifs.
 *
 * La position est en OFFSETS ABSOLUS du texte source (convention maison
 * moteur — la conversion ligne/colonne UTF-16 est le travail du repère
 * côté serveur).
 *
 * @property offset le début du jeton (inclusif).
 * @property longueur la longueur du jeton (le NOM seul, jamais le `.` ni
 *   les arguments — la coloration sémantique colore des IDENTIFIANTS).
 * @property genre la catégorie (voir [GenreJeton]).
 * @property declaration vrai ssi ce jeton EST la déclaration (le nom
 *   introduit) — modificateur standard `declaration` de la légende.
 * @property statique le modificateur `static` (membre ou méthode).
 * @property final le modificateur `final` (membre, méthode ou type).
 * @property abstrait le modificateur `abstract` (méthode ou type).
 */
public class TokenSemantic(
    public val offset: Int,
    public val length: Int,
    public val kind: KindToken,
    public val declaration: Boolean,
    public val static: Boolean,
    public val final: Boolean,
    public val abstrait: Boolean,
)

/**
 * Le calcul des JETONS SÉMANTIQUES sur l'arbre RÉSOLU (V-G — ADR 0031
 * (a) : « calcul sur bindings ») : la traversée résiliente de l'arbre
 * (`VisiteurResilient` — un AST en recovery ne fait jamais échouer la
 * coloration) classe chaque identifiant PORTANT par son BINDING :
 *
 *  - une référence dont le binding est un [ReferenceBinding] est un
 *    TYPE (classe/interface/énumération — annotation si le binding est
 *    un type d'annotation) ;
 *  - un envoi/allocation dont le binding est un [MethodBinding] est
 *    une MÉTHODE (constructeur compris — le jeton couvre le nom du
 *    type, sélecteur lisible, miroir V-D2) ;
 *  - une référence dont le binding est un [FieldBinding] est un CHAMP ;
 *  - une référence locale est PARAMÈTRE (sa déclaration est un
 *    [Argument]) ou VARIABLE (sinon) — la hiérarchie ecj route les
 *    déclarations vers `visiteArgument`/`visiteLocale` (même discipline
 *    que Assignment/CompoundAssignment, V-E).
 *
 * **Honnêtetés** :
 *  - les IMPORTS ne sont pas jetonisés (la coloration d'import relève
 *    du langage, pas de la sémantique) ;
 *  - les MOTS-CLÉS, littéraux et commentaires ne le sont pas (la
 *    coloration syntaxique du client les couvre — la valeur ajoutée
 *    ici est la SÉMANTIQUE : membre vs type vs variable) ;
 *  - un nœud sans binding exploitable est IGNORÉ (silence honnête —
 *    une tokenisation partielle vaut mieux qu'une couleur fausse) ;
 *  - le genre d'une référence de TYPE vient du BINDING résolu
 *    (`resolvedType`) quand il est lisible, CLASSE sinon (référence en
 *    recovery).
 */
public object ColoringSemantic {

    /**
     * Calcule les jetons sémantiques d'un arbre résolu.
     *
     * @param arbre l'arbre RÉSOLU (bindings vivants — `resolveUnit`).
     * @param source le texte Java complet.
     * @return les jetons TRIÉS par offset croissant, DÉDOU BLONNÉS (un
     *   même identifiant ne produit qu'un jeton — la déclaration, plus
     *   riche, gagne la fusion).
     */
    public fun tokens(tree: CompilationUnitDeclaration?, source: String): List<TokenSemantic> {
        if (tree == null) return emptyList()
        val collector = Collector(source)
        ReadAst.traverseResilient(tree, collector)
        return collector.rassembler()
    }

    /** Le collecteur : accumule, fusionne et trie les jetons. */
    private class Collector(private val source: String) : ReadAst.VisitorResilient() {

        /** Les jetons par offset — fusion des visites concurrentes d'un même identifiant. */
        private val perRange = HashMap<Int, TokenSemantic>()

        /** Cherche le MOT aux bornes de mots dans [debut, limite] du texte. */
        private fun rangeToken(start: Int, limit: Int, word: String): Int? {
            val bound = limit.coerceAtMost(source.length)
            if (start >= bound || start < 0) return null
            val head = source.substring(start, bound)
            var i = 0
            while (i < head.length) {
                if (head[i].isJavaIdentifierStart() && head.regionMatches(i, word, 0, word.length)) {
                    val after = i + word.length
                    val boundBefore = i == 0 || !head[i - 1].isJavaIdentifierPart()
                    val boundAfter = after >= head.length || !head[after].isJavaIdentifierPart()
                    if (boundBefore && boundAfter) return start + i
                }
                i++
            }
            return null
        }

        /** Le début du DERNIER identifiant de [debut, limite) (segment final d'un nom qualifié). */
        private fun lastIdentifiant(start: Int, limit: Int): Int? {
            val bound = limit.coerceAtMost(source.length)
            var end = bound - 1
            while (end >= start && !source[end].isJavaIdentifierPart()) end--
            if (end < start) return null
            var startWord = end
            while (startWord > start && source[startWord - 1].isJavaIdentifierPart()) startWord--
            return startWord
        }

        /** Retient un jeton (fusion : une DÉCLARATION remplace une référence du même offset). */
        private fun retain(
            offset: Int,
            length: Int,
            kind: KindToken,
            declaration: Boolean,
            static: Boolean = false,
            final: Boolean = false,
            abstrait: Boolean = false,
        ) {
            if (length <= 0 || offset < 0) return
            val existing = perRange[offset]
            if (existing == null || (declaration && !existing.declaration)) {
                perRange[offset] = TokenSemantic(offset, length, kind, declaration, static, final, abstrait)
            }
        }

        /** Le genre d'un type binding (annotation d'abord — c'est aussi un type). */
        private fun kindOf(type: ReferenceBinding?): KindToken? = try {
            when {
                type == null -> null
                type.isAnnotationType() -> KindToken.ANNOTATION
                type.isEnum() -> KindToken.ENUM
                type.isInterface() -> KindToken.INTERFACE
                else -> KindToken.CLASSE
            }
        } catch (_: Exception) {
            null
        }

        /** Le genre d'une DÉCLARATION par ses modificateurs (style maison — InspectionsPilotes). */
        private fun kindDeclaration(modifiers: Int): KindToken = when {
            modifiers and ClassFileConstants.AccAnnotation != 0 -> KindToken.ANNOTATION
            modifiers and ClassFileConstants.AccEnum != 0 -> KindToken.ENUM
            modifiers and ClassFileConstants.AccInterface != 0 -> KindToken.INTERFACE
            else -> KindToken.CLASSE
        }

        // --- déclarations ------------------------------------------------ //

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
            val modifiers = try { node.modifiers } catch (_: Exception) { 0 }
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name)
            if (start != null) {
                retain(
                    start, name.length, kindDeclaration(modifiers), declaration = true,
                    static = modifiers and ClassFileConstants.AccStatic != 0,
                    final = modifiers and ClassFileConstants.AccFinal != 0,
                    abstrait = modifiers and ClassFileConstants.AccAbstract != 0,
                )
            }
            return true
        }

        override fun visitMethod(node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val name = try { String(node.selector) } catch (_: Exception) { null } ?: return true
            val modifiers = try { node.binding?.modifiers ?: node.modifiers } catch (_: Exception) { node.modifiers }
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name)
            if (start != null) {
                retain(
                    start, name.length, KindToken.METHOD, declaration = true,
                    static = modifiers and ClassFileConstants.AccStatic != 0,
                    final = modifiers and ClassFileConstants.AccFinal != 0,
                    abstrait = modifiers and ClassFileConstants.AccAbstract != 0,
                )
            }
            return true
        }

        override fun visitConstructor(node: org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val name = try { String(node.selector) } catch (_: Exception) { null } ?: return true
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name)
            if (start != null) retain(start, name.length, KindToken.METHOD, declaration = true)
            return true
        }

        override fun visitField(node: org.eclipse.jdt.internal.compiler.ast.FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
            val modifiers = try { node.binding?.modifiers ?: node.modifiers } catch (_: Exception) { node.modifiers }
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name)
            if (start != null) {
                retain(
                    start, name.length, KindToken.PROPERTY, declaration = true,
                    static = modifiers and ClassFileConstants.AccStatic != 0,
                    final = modifiers and ClassFileConstants.AccFinal != 0,
                )
            }
            return true
        }

        override fun visitArgument(node: Argument, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name)
            if (start != null) retain(start, name.length, KindToken.PARAMETER, declaration = true)
            return true
        }

        override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val name = try { String(node.name) } catch (_: Exception) { null } ?: return true
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name)
            if (start != null) retain(start, name.length, KindToken.VARIABLE, declaration = true)
            return true
        }

        // --- références -------------------------------------------------- //

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } as? MethodBinding ?: return true
            val name = try { String(b.selector) } catch (_: Exception) { null } ?: return true
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name) ?: return true
            retain(
                start, name.length, KindToken.METHOD, declaration = false,
                static = try { b.modifiers and ClassFileConstants.AccStatic != 0 } catch (_: Exception) { false },
            )
            return true
        }

        override fun visitAllocation(node: org.eclipse.jdt.internal.compiler.ast.AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } as? MethodBinding ?: return true
            // Le sélecteur LISIBLE d'un constructeur : le NOM DU TYPE
            // (le sélecteur brut est `<init>` — mesuré V-D2).
            val name = try {
                if (b.isConstructor()) String(b.declaringClass.compoundName.last()) else String(b.selector)
            } catch (_: Exception) {
                null
            } ?: return true
            val startType = try { node.type?.sourceStart } catch (_: Exception) { null } ?: node.sourceStart
            val endType = try { node.type?.sourceEnd } catch (_: Exception) { null } ?: node.sourceEnd
            val start = rangeToken(startType, endType + 1, name) ?: return true
            retain(start, name.length, KindToken.METHOD, declaration = false)
            return true
        }

        override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null }
            when (b) {
                is LocalVariableBinding -> retainLocale(b, node.sourceStart, node.sourceEnd)
                is FieldBinding -> retain(node.sourceStart, node.sourceEnd - node.sourceStart + 1, KindToken.PROPERTY, declaration = false)
                is ReferenceBinding -> retain(node.sourceStart, node.sourceEnd - node.sourceStart + 1, kindOf(b) ?: return true, declaration = false)
            }
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return true
            val others = try { node.otherBindings } catch (_: Exception) { null }
            runCatching {
                val b = node.binding
                val p0 = positions.getOrNull(0) ?: return@runCatching
                val start = (p0 ushr 32).toInt()
                val end = p0.toInt()
                when (b) {
                    is LocalVariableBinding -> retainLocale(b, start, end)
                    is FieldBinding -> retain(start, end - start + 1, KindToken.PROPERTY, declaration = false)
                    is ReferenceBinding -> kindOf(b)?.let { retain(start, end - start + 1, it, declaration = false) }
                }
            }
            for (i in 1 until positions.size) {
                val b = others?.getOrNull(i - 1) as? FieldBinding ?: continue
                runCatching {
                    val p = positions[i]
                    val start = (p ushr 32).toInt()
                    retain(start, p.toInt() - start + 1, KindToken.PROPERTY, declaration = false)
                }
            }
            return true
        }

        override fun visitReferenceField(node: org.eclipse.jdt.internal.compiler.ast.FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } as? FieldBinding ?: return true
            val name = try { String(node.token) } catch (_: Exception) { null } ?: return true
            val start = rangeToken(node.sourceStart, node.sourceEnd + 1, name) ?: return true
            retain(
                start, name.length, KindToken.PROPERTY, declaration = false,
                static = try { b.modifiers and ClassFileConstants.AccStatic != 0 } catch (_: Exception) { false },
            )
            return true
        }

        /** La référence de méthode `X::m` — surcharge DIRECTE (pas de pont résilient dédié). */
        override fun visit(node: ReferenceExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean = try {
            val name = String(node.selector)
            retain(node.nameSourceStart, name.length, KindToken.METHOD, declaration = false)
            true
        } catch (_: Exception) {
            true
        }

        // --- références de TYPES : surcharges directes, protégées à la main --- //

        override fun visit(node: SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        override fun visit(node: ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protectedType { retainType(node.resolvedType, node.sourceStart, node.sourceEnd) }

        /** Protection maison des visites de types (miroir du cadre résilient). */
        private inline fun protectedType(body: () -> Unit): Boolean = try {
            body()
            true
        } catch (_: Exception) {
            true // nœud fautif : continuer sans descendre davantage
        }

        /**
         * Retient une référence de TYPE : le jeton couvre le DERNIER
         * segment (le nom simple — `java.util.List` ne colore que `List`)
         * et le genre vient du BINDING résolu quand il est lisible.
         */
        private fun retainType(type: org.eclipse.jdt.internal.compiler.lookup.TypeBinding?, start: Int, end: Int) {
            val startWord = lastIdentifiant(start, end + 1) ?: return
            var endWord = startWord
            while (endWord < source.length && source[endWord].isJavaIdentifierPart()) endWord++
            val kind = kindOf(type as? ReferenceBinding) ?: KindToken.CLASSE
            retain(startWord, endWord - startWord, kind, declaration = false)
        }

        /** Retient une référence LOCALE ou PARAMÈTRE par son binding. */
        private fun retainLocale(b: LocalVariableBinding, start: Int, end: Int) {
            val isParameter = try { b.declaration is Argument } catch (_: Exception) { false }
            retain(start, end - start + 1, if (isParameter) KindToken.PARAMETER else KindToken.VARIABLE, declaration = false)
        }

        /** Le tri final : offset croissant, dédoublonné par la fusion. */
        fun rassembler(): List<TokenSemantic> =
            perRange.values.sortedBy { it.offset }
    }
}
