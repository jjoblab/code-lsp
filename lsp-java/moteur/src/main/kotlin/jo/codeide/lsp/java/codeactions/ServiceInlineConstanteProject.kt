package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.BinaryExpression
import org.eclipse.jdt.internal.compiler.ast.CharLiteral
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.DoubleLiteral
import org.eclipse.jdt.internal.compiler.ast.ExtendedStringLiteral
import org.eclipse.jdt.internal.compiler.ast.FalseLiteral
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.FloatLiteral
import org.eclipse.jdt.internal.compiler.ast.IntLiteral
import org.eclipse.jdt.internal.compiler.ast.LongLiteral
import org.eclipse.jdt.internal.compiler.ast.NullLiteral
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.StringLiteral
import org.eclipse.jdt.internal.compiler.ast.StringLiteralConcatenation
import org.eclipse.jdt.internal.compiler.ast.TrueLiteral
import org.eclipse.jdt.internal.compiler.ast.UnaryExpression
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * INLINE DE CONSTANTE MULTI-FICHIERS (vague V-D TRANCHE 3, ADR 0027 (e)) :
 * la garde mono-fichier de la tranche 2 (« un usage hors du fichier courant
 * ferme la porte honnêtement ») se lève — chaque LECTURE du champ
 * `static final` à initialisateur constant, dans TOUS les fichiers du
 * projet, reçoit la valeur ; la DÉCLARATION quitte son fichier.
 *
 * La correspondance multi-fichiers est par CLÉ DE CHAMP (propriétaire
 * top-niveau + nom — socle ADR 0028, candidats de l'index de mots) ; les
 * références QUALIFIÉES sont remplacées ENTIÈRES (`demo.Main.MAX` devient
 * `42`, miroir du mono-fichier), les références de champ (`this.MAX`)
 * pareil, les simples par leur jeton.
 *
 * Une valeur NÉGATIVE se met entre parenthèses (`X * 2` avec X = -42) ;
 * les lignes repliées de l'initialisateur se recollent (miroir tranche 2).
 *
 * Le calcul vit au RESOLVE (ADR 0027 (f)) : la liste ne paie jamais le
 * balayage.
 *
 * @param arbre l'arbre RÉSOLU de l'unité courante.
 * @param source la source Java complète de l'unité courante.
 * @param cheminCourant le chemin DISQUE de l'unité courante.
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param fichiersPourMot les candidats de l'index de mots.
 */
internal class ServiceInlineConstanteProject(
    private val tree: CompilationUnitDeclaration?,
    private val source: String,
    private val pathCurrent: String,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val filesForWord: (String) -> List<Path>,
) {

    /**
     * Les éditions de l'inline PROJET de la constante au caret : les
     * usages remplacés dans chaque fichier + la déclaration supprimée.
     *
     * @param offset le caret (sur le nom du champ).
     * @return les éditions par fichier (vide = rien à faire), ou null si
     *   le caret ne porte pas une constante inlinable (refus honnête).
     */
    internal fun edits(offset: Int): Map<String, List<EditText>>? {
        // Le champ au caret : static final à initialisateur constant.
        val collector = FieldsAuCaret(offset)
        ReadAst.traverseResilient(tree ?: return null, collector)
        val field = collector.found ?: return null
        if (!isStaticFinal(field)) return null
        val initializer = runCatching { field.initialization }.getOrNull() ?: return null
        if (!isConstante(initializer)) return null
        val key = keyOf(field) ?: return null

        // La valeur de remplacement : l'initialisateur REPLIÉ (les lignes
        // recollées), parenthésé s'il est unaire (négatif).
        val textValue = source.substring(initializer.sourceStart, initializer.sourceEnd + 1)
            .replace(Regex("\\s*\n\\s*"), " ")
        val replacement = if (initializer is UnaryExpression) "($textValue)" else textValue

        val edits = LinkedHashMap<String, MutableList<EditText>>()

        // Le FICHIER COURANT d'abord (source donnée — l'overlay tampon).
        run {
            val collectorUsages = CollectorUsagesField(source, key)
            ReadAst.traverseResilient(tree, collectorUsages)
            for (range in collectorUsages.ranges) {
                edits.getOrPut(pathCurrent) { mutableListOf() }
                    .add(EditText(range.startOffset, range.endOffset - range.startOffset, replacement))
            }
        }

        // Les AUTRES fichiers : candidats de l'index, texte disque.
        val diskCurrent = Path.of(pathCurrent)
        for (file in filesForWord(key.name)) {
            if (file == diskCurrent) continue // déjà servi (overlay)
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
            val collectorUsages = CollectorUsagesField(text, key)
            ReadAst.traverseResilient(treeFile, collectorUsages)
            for (range in collectorUsages.ranges) {
                edits.getOrPut(file.toString()) { mutableListOf() }
                    .add(EditText(range.startOffset, range.endOffset - range.startOffset, replacement))
            }
        }

        // La DÉCLARATION quitte son fichier (bornes de ligne avalées).
        val rangeDeclaration = rangeLineDeletable(field.declarationSourceStart, field.declarationSourceEnd, source)
        if (rangeDeclaration != null) {
            edits.getOrPut(pathCurrent) { mutableListOf() }
                .add(EditText(rangeDeclaration.first, rangeDeclaration.last + 1 - rangeDeclaration.first, ""))
        }
        val result = LinkedHashMap<String, List<EditText>>()
        for ((path, list) in edits) result[path] = list.sortedBy { it.offset }
        return result
    }

    // ------------------------------------------------------------------ //
    // Clef et usages
    // ------------------------------------------------------------------ //

    /** La clé de champ du champ (propriétaire top-niveau + nom). */
    private fun keyOf(field: FieldDeclaration): jo.codeide.lsp.java.navigation.KeyUsages.Field? {
        val b = runCatching { field.binding }.getOrNull() ?: return null
        var current: ReferenceBinding? = runCatching { b.declaringClass }.getOrNull() ?: return null
        runCatching {
            while (current?.enclosingType() != null) current = current.enclosingType()
        }
        val owner = runCatching { current?.compoundName?.joinToString(".") { String(it) } }.getOrNull()
            ?: return null
        return jo.codeide.lsp.java.navigation.KeyUsages.Field(owner, String(b.name))
    }

    /**
     * Le collecteur des usages d'une clé de champ dans UNE unité résolue :
     * références simples (jeton), QUALIFIÉES (le NŒUD ENTIER —
     * `demo.Main.MAX` devient `42`) et références de champ (`this.MAX`).
     */
    private class CollectorUsagesField(
        private val source: String,
        private val key: jo.codeide.lsp.java.navigation.KeyUsages.Field,
    ) : ReadAst.VisitorResilient() {

        val ranges = ArrayList<TextRange>()

        private fun matches(b: FieldBinding?): Boolean = runCatching {
            if (b == null) return false
            var current: ReferenceBinding? = b.declaringClass
            while (current?.enclosingType() != null) current = current.enclosingType()
            val owner = current?.compoundName?.joinToString(".") { String(it) } ?: return false
            owner == key.fqnOwner && String(b.name) == key.name
        }.getOrDefault(false)

        override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = runCatching { node.binding }.getOrNull()
            if (b is FieldBinding && matches(b)) {
                ranges.add(TextRange(node.sourceStart, node.sourceEnd + 1))
            }
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            // Le NŒUD ENTIER part (le récepteur compris — miroir du
            // mono-fichier : `demo.Main.MAX` devient `42`).
            val segments = ArrayList<org.eclipse.jdt.internal.compiler.lookup.Binding>()
            runCatching { segments.add(node.binding) }
            runCatching {
                for (b in node.otherBindings ?: emptyArray()) segments.add(b)
            }
            if (segments.any { it is FieldBinding && matches(it) }) {
                ranges.add(TextRange(node.sourceStart, node.sourceEnd + 1))
            }
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = runCatching { node.binding }.getOrNull()
            if (b is FieldBinding && matches(b)) {
                ranges.add(TextRange(node.sourceStart, node.sourceEnd + 1))
            }
            return true
        }
    }

    /** Le champ (déclaration) au caret — le jeton du nom CHERCHÉ dans les bornes. */
    private inner class FieldsAuCaret(private val offset: Int) : ReadAst.VisitorResilient() {
        var found: FieldDeclaration? = null

        override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            if (found != null) return true
            val name = String(node.name)
            val range = jo.codeide.lsp.java.rename.rangeToken(
                source,
                node.declarationSourceStart,
                node.declarationSourceEnd + 1,
                name,
            ) ?: return true
            if (offset >= range.startOffset && offset < range.endOffset) found = node
            return true
        }
    }

    // ------------------------------------------------------------------ //
    // Miroirs tranche 2
    // ------------------------------------------------------------------ //

    /** Vrai sss le champ est static final (miroir tranche 2). */
    private fun isStaticFinal(field: FieldDeclaration): Boolean = runCatching {
        (field.modifiers and ClassFileConstants.AccStatic) != 0 &&
            (field.modifiers and ClassFileConstants.AccFinal) != 0
    }.getOrDefault(false)

    /** Vrai sss l'expression est CONSTANTE (miroir tranche 2). */
    private fun isConstante(expr: org.eclipse.jdt.internal.compiler.ast.Expression): Boolean = when (expr) {
        is IntLiteral, is LongLiteral, is FloatLiteral, is DoubleLiteral, is StringLiteral, is ExtendedStringLiteral,
        is StringLiteralConcatenation, is CharLiteral, is TrueLiteral, is FalseLiteral, is NullLiteral,
        -> true
        is UnaryExpression -> isConstante(expr.expression)
        is BinaryExpression -> isConstante(expr.left) && isConstante(expr.right)
        else -> false
    }

    /** La plage de suppression ÉTENDUE (miroir tranche 2). */
    private fun rangeLineDeletable(start: Int, end: Int, text: String): IntRange? {
        if (start < 0 || end < start || end >= text.length) return null
        var d = start
        var f = end + 1
        while (d > 0 && text[d - 1] != '\n' && text[d - 1].isWhitespace()) d--
        if (f < text.length && text[f] == '\n') {
            f++
        } else if (f < text.length && text[f].isWhitespace()) {
            var i = f
            while (i < text.length && text[i] != '\n' && text[i].isWhitespace()) i++
            if (i < text.length && text[i] == '\n') f = i + 1
        }
        return d..f - 1
    }
}
