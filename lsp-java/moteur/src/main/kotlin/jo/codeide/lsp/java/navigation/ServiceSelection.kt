package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.tools.LexerJava
import org.eclipse.jdt.internal.compiler.ASTVisitor
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.BinaryExpression
import org.eclipse.jdt.internal.compiler.ast.Block
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.ForStatement
import org.eclipse.jdt.internal.compiler.ast.IfStatement
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.ReturnStatement
import org.eclipse.jdt.internal.compiler.ast.SwitchStatement
import org.eclipse.jdt.internal.compiler.ast.TryStatement
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.ast.WhileStatement
import org.eclipse.jdt.internal.compiler.lookup.BlockScope
import org.eclipse.jdt.internal.compiler.lookup.ClassScope
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope
import org.eclipse.jdt.internal.compiler.lookup.MethodScope

/**
 * Service des chaînes de sélection et de la cible de formatage à la
 * frappe (étage N4 — cahier fiche 027, lot S2-b) : le miroir moteur de
 * `textDocument/selectionRange` et `textDocument/onTypeFormatting`.
 *
 * La chaîne de sélection est STRICTEMENT croissante (contrat LSP 3.17 :
 * chaque niveau parent CONTIENT STRICTEMENT le précédent — croissance
 * stricte de la longueur ET inclusion) et couvre l'escalade complète
 * jeton → expression → instruction → bloc → déclaration → type → unité ;
 * le SOMMET démarre à 0 et couvre toute la source.
 *
 * Tolérances verrouillées par la fiche :
 *  - offsets hors bornes ou source vide → chaîne ABSENTE (jamais une
 *    plage bidon, jamais d'exception) ;
 *  - source IMPARSABLE → chaîne PARTIELLE mais BORNÉE : toutes les plages
 *    restent dans `[0, longueur]` avec `début < fin`.
 *
 * La cible de formatage à la frappe tombe sur la construction qui SE
 * TERMINE au caractère tapé : `}` → la déclaration de méthode entière
 * (l'en-tête et le corps — le nom reste visible dans la cible) ; `;` →
 * l'instruction. Le caractère à l'offset DOIT être le déclencheur, et le
 * déclencheur doit appartenir à la liste supportée — sinon null.
 *
 * @param resoudre résout une unité (chemin logique, texte) en arbre —
 *   sur la source COMPLÈTE (jamais focalisée : la chaîne doit escalader
 *   jusqu'à l'unité entière).
 */
public class ServiceSelection(
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
) {

    // ------------------------------------------------------------------ //
    // Chaîne de sélection
    // ------------------------------------------------------------------ //

    /**
     * Les chaînes de sélection aux positions demandées (fiche 027 : le
     * miroir de `selectionRange` — une chaîne par position, null pour une
     * position invalide).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java COMPLET.
     * @param offsets les positions interrogées.
     * @return une chaîne par offset (null = offset invalide / source vide).
     */
    public fun chainsSelection(path: String, source: String, offsets: List<Int>): List<ChainSelection?> =
        offsets.map { chainSelection(path, source, it) }

    /**
     * La chaîne de sélection à une position (fiche 027).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @return la chaîne strictement croissante (sommet = toute la source),
     *   ou null (offset hors bornes, source vide).
     */
    public fun chainSelection(path: String, source: String, offset: Int): ChainSelection? {
        if (source.isEmpty()) return null
        if (offset < 0 || offset >= source.length) return null

        // 1. Le JETON lexical couvrant l'offset (premier niveau).
        val tokens = LexerJava.lexe(source)
        val token = tokens?.firstOrNull { offset >= it.start && offset < it.end }

        // 2. Les plages structurelles saines couvrant l'offset (AST).
        val structural = ArrayList<TextRange>()
        val tree = runCatching { resolve(path, source) }.getOrNull()
        if (tree != null) {
            val collector = VisitorLevels(source, offset)
            runCatching { tree.traverse(collector, tree.scope) }
            structural.addAll(collector.levels)
        }

        // 3. Assemblage STRICTEMENT croissant : le jeton d'abord, puis
        //    chaque plage structurelle qui CONTIENT STRICTEMENT le sommet
        //    courant, l'unité `[0, longueur]` en dernier.
        val maillons = ArrayList<MaillonSelection>()
        var top: TextRange? = null
        if (token != null) {
            maillons.add(MaillonSelection(TextRange(token.start, token.end)))
            top = TextRange(token.start, token.end)
        }
        for (range in structural.sortedBy { it.endOffset - it.startOffset }) {
            if (top == null) {
                maillons.add(MaillonSelection(range))
                top = range
                continue
            }
            if (containsStrictly(range, top)) {
                maillons.add(MaillonSelection(range))
                top = range
            }
        }
        val unit = TextRange(0, source.length)
        if (top == null || containsStrictly(unit, top)) {
            maillons.add(MaillonSelection(unit))
        }
        return ChainSelection(maillons)
    }

    /** Vrai ssi [grande] contient STRICTEMENT [petite] (longueur croissante + inclusion). */
    private fun containsStrictly(large: TextRange, petite: TextRange): Boolean =
        large.startOffset <= petite.startOffset &&
            large.endOffset >= petite.endOffset &&
            (large.endOffset - large.startOffset) > (petite.endOffset - petite.startOffset)

    // ------------------------------------------------------------------ //
    // Cible de formatage à la frappe
    // ------------------------------------------------------------------ //

    /**
     * La cible de formatage à la frappe (fiche 027 : le miroir de
     * `onTypeFormatting`) : la construction qui SE TERMINE au caractère
     * tapé.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caractère tapé.
     * @param declencheur le déclencheur demandé (`}` ou `;` — tout autre
     *   caractère n'est pas supporté).
     * @return la plage de la construction cible, ou null (déclencheur hors
     *   liste, caractère à l'offset différent du déclencheur, source
     *   hors bornes).
     */
    public fun rangeFormattable(path: String, source: String, offset: Int, trigger: Char): TextRange? {
        if (trigger != '}' && trigger != ';') return null
        if (offset < 0 || offset >= source.length) return null
        if (source[offset] != trigger) return null

        val tree = runCatching { resolve(path, source) }.getOrNull()
        if (tree != null) {
            // Le nœud le PLUS EXTERIEUR qui se TERMINE sur le caractère
            // tapé : pour `}`, la déclaration de méthode (l'en-tête porte
            // le nom, le corps porte les instructions) ; pour `;`,
            // l'instruction.
            val collector = VisitorFins(offset)
            runCatching { tree.traverse(collector, tree.scope) }
            val outer = collector.outer
            if (outer != null) {
                return TextRange(outer.startOffset, outer.endOffset)
            }
        }

        // Repli TEXTUEL pour `;` (instruction d'expression — le nœud AST
        // porteur n'est pas visitable) : l'instruction s'étend du premier
        // caractère significatif après la frontière précédente jusqu'au
        // point-virgule INCLUS.
        if (trigger == ';') {
            var boundary = 0
            for (i in offset - 1 downTo 0) {
                val c = source[i]
                if (c == ';' || c == '{' || c == '}' || c == '\n') {
                    boundary = i + 1
                    break
                }
            }
            var start = boundary
            while (start < offset && source[start].isWhitespace()) start++
            if (start < offset) return TextRange(start, offset + 1)
        }
        return null
    }

    // ------------------------------------------------------------------ //
    // Visiteurs des niveaux structurels
    // ------------------------------------------------------------------ //

    /**
     * Collecteur des plages structurelles SAINES couvrant l'offset : les
     * expressions, instructions, blocs et déclarations de la fiche 027 —
     * chaque visite est protégée (source imparsable : les nœuds déjà vus
     * restent, les plages dégénerées sont écartées).
     */
    private inner class VisitorLevels(
        private val source: String,
        private val offset: Int,
    ) : ASTVisitor() {

        val levels = ArrayList<TextRange>()

        private fun retain(node: org.eclipse.jdt.internal.compiler.ast.ASTNode) {
            val start = try { node.sourceStart } catch (_: Exception) { return }
            val end = try { node.sourceEnd } catch (_: Exception) { return }
            retainRange(start, end)
        }

        /** Retient une DÉCLARATION sur ses bornes COMPLÈTES (modificateurs et « ; »/« } » compris). */
        private fun retainDeclaration(start: Int, end: Int, fallback: org.eclipse.jdt.internal.compiler.ast.ASTNode) {
            if (start >= 0 && end >= start) {
                retainRange(start, end)
            } else {
                retain(fallback)
            }
        }

        private fun retainRange(start: Int, end: Int) {
            if (start < 0 || end < start) return
            if (end + 1 > source.length) return
            if (offset < start || offset > end) return
            levels.add(TextRange(start, end + 1))
        }

        override fun visit(node: BinaryExpression, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: Assignment, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: MessageSend, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: AllocationExpression, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: ReturnStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: LocalDeclaration, scope: BlockScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd, node) }
        override fun visit(node: Block, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: IfStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: ForStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: WhileStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: TryStatement, scope: BlockScope?):Boolean = protected { retain(node) }
        override fun visit(node: SwitchStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: FieldDeclaration, scope: MethodScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd, node) }
        override fun visit(node: MethodDeclaration, scope: ClassScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd, node) }
        override fun visit(node: TypeDeclaration, scope: ClassScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd, node) }
        override fun visit(node: TypeDeclaration, scope: CompilationUnitScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd, node) }

        private fun protected(body: () -> Unit): Boolean = try {
            body()
            true
        } catch (_: Exception) {
            true // nœud fautif : descendre quand même
        }
    }

    /** Collecteur du nœud le plus EXTERIEUR se terminant sur l'offset. */
    private inner class VisitorFins(private val offset: Int) : ASTVisitor() {

        var outer: TextRange? = null
            private set

        private fun retain(node: org.eclipse.jdt.internal.compiler.ast.ASTNode) {
            val start = try { node.sourceStart } catch (_: Exception) { return }
            val end = try { node.sourceEnd } catch (_: Exception) { return }
            retainRange(start, end)
        }

        /** Retient une DÉCLARATION se terminant sur l'offset (bornes complètes : « ; »/« } » compris). */
        private fun retainDeclaration(start: Int, end: Int) {
            if (start >= 0 && end >= start) {
                retainRange(start, end)
            }
        }

        private fun retainRange(start: Int, end: Int) {
            if (end != offset || start < 0 || end < start) return
            val current = outer
            if (current == null || start < current.startOffset) {
                outer = TextRange(start, end + 1)
            }
        }

        override fun visit(node: BinaryExpression, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: Assignment, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: MessageSend, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: AllocationExpression, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: ReturnStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: LocalDeclaration, scope: BlockScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd) }
        override fun visit(node: Block, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: IfStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: ForStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: WhileStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: TryStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: SwitchStatement, scope: BlockScope?): Boolean = protected { retain(node) }
        override fun visit(node: FieldDeclaration, scope: MethodScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd) }
        override fun visit(node: MethodDeclaration, scope: ClassScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd) }
        override fun visit(node: TypeDeclaration, scope: ClassScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd) }
        override fun visit(node: TypeDeclaration, scope: CompilationUnitScope?): Boolean = protected { retainDeclaration(node.declarationSourceStart, node.declarationSourceEnd) }

        private fun protected(body: () -> Unit): Boolean = try {
            body()
            true
        } catch (_: Exception) {
            true
        }
    }
}
