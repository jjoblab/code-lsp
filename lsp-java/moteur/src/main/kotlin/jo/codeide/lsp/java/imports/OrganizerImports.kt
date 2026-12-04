package jo.codeide.lsp.java.imports

import jo.codeide.lsp.java.templates.AncreImport
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.LexerJava
import jo.codeide.lsp.java.tools.NatureToken
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference
import org.eclipse.jdt.internal.compiler.lookup.ArrayBinding
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ProblemReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding

/**
 * Proposition d'organisation des imports (étage N7 — cahier fiche 022) :
 * la liste des FQN à importer, le bloc formaté et la plage de
 * remplacement dans la source originale.
 *
 * @property fqcn les imports retenus, TRIÉS alphabétiquement (l'on-demand
 *   « x.* » n'est jamais décomposé — il couvre son paquet et reste dans
 *   la liste).
 * @property bloc le bloc d'imports formaté — une ligne « import <fqn>; »
 *   par entrée, chacune terminée par un saut de ligne.
 * @property debutRemplacement le début de la plage de remplacement dans
 *   la source originale (point d'insertion zéro-largeur quand il n'y a
 *   pas d'imports existants).
 * @property finRemplacement la fin (exclusive) de la plage de
 *   remplacement — égale au début en insertion pure.
 */
public data class ProposalImports(
    public val fqcn: List<String>,
    public val bloc: String,
    public val startReplacement: Int,
    public val endReplacement: Int,
)

/**
 * Organisateur d'imports (étage N7 — cahier fiche 022) : identification
 * des FQN à importer depuis les BINDINGS (types qualifiés utilisés,
 * superclasse, déclarants des références résolues), règles d'exemption
 * (java.lang, même paquet, paquet couvert par un on-demand existant) et
 * remplacement du bloc d'imports existant par un bloc trié.
 *
 * Tolérance au code cassé : les bindings non résolus (problèmes) sont
 * ignorés — aucun faux import, aucune levée.
 */
public object OrganizerImports {

    /** Un import existant, scanné textuellement. */
    private data class ImportExisting(
        val text: String,
        val onDemand: Boolean,
        val static: Boolean,
        val start: Int,
        val endSemi: Int,
        val endLine: Int,
    )

    /**
     * Organise les imports d'une unité RÉSOLUE.
     *
     * @param arbre l'arbre résolu (bindings vivants) — null → null.
     * @param source la source originale (positions du bloc existant).
     * @return la proposition (liste vide si rien à importer — jamais un
     *   faux import), ou null sans arbre.
     */
    public fun organize(tree: CompilationUnitDeclaration?, source: String): ProposalImports? {
        if (tree == null) return null
        val collector = CollectorTypes()
        ReadAst.traverseResilient(tree, collector)

        val pkg = tree.currentPackage?.tokens?.joinToString(".") { String(it) }
        val importsExisting = scannerImports(source)
        val onDemand = importsExisting.filter { it.onDemand && !it.static }
        val static = importsExisting.filter { it.static }
        val pkgsCouverts = onDemand.map { it.text.removeSuffix(".*") }.toSet()

        // Exemptions : java.lang, même paquet, paquet couvert par un on-demand.
        val retenus = collector.fqcn.filter { fqn ->
            val pkgFqn = fqn.substringBeforeLast('.')
            !pkgFqn.startsWith("java.lang") &&
                pkgFqn != pkg &&
                pkgFqn !in pkgsCouverts
        }.toSortedSet()

        // L'on-demand et les imports statiques sont préservés tels quels.
        val list = (retenus + static.map { it.text } + onDemand.map { it.text }).sorted()

        val bloc = list.joinToString("") { "import $it;\n" }
        return if (importsExisting.isEmpty()) {
            // Insertion juste après le package (zéro-largeur).
            val ancre = AncreImport.ancre(source)
            ProposalImports(list, bloc, ancre, ancre)
        } else {
            val first = importsExisting.first()
            val last = importsExisting.last()
            ProposalImports(list, bloc, first.start, last.endLine)
        }
    }

    // ------------------------------------------------------------------ //
    // Balayage textuel du bloc existant
    // ------------------------------------------------------------------ //

    /** Scanne les instructions d'import existantes (positions comprises). */
    private fun scannerImports(source: String): List<ImportExisting> {
        val tokens = LexerJava.lexe(source) ?: return emptyList()
        val result = ArrayList<ImportExisting>()
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            if (token.text != "import" || token.nature != NatureToken.WORD_KEY) {
                i++
                continue
            }
            // `import [static] a.b.C[. *] ;`
            var j = i + 1
            var static = false
            if (j < tokens.size && tokens[j].text == "static" && tokens[j].nature == NatureToken.WORD_KEY) {
                static = true
                j++
            }
            val startName = tokens[j].start
            var endSemi = -1
            while (j < tokens.size && tokens[j].text != ";") {
                if (tokens[j].nature == NatureToken.CHAIN || tokens[j].text == "{") break
                j++
            }
            if (j < tokens.size && tokens[j].text == ";") endSemi = tokens[j].end
            if (endSemi < 0) break
            val text = source.substring(startName, endSemi - 1).trim()
            val endLine = source.indexOf('\n', endSemi - 1).let { if (it < 0) source.length else it + 1 }
            result.add(ImportExisting(text, text.endsWith(".*"), static, token.start, endSemi, endLine))
            i = j + 1
        }
        return result
    }

    // ------------------------------------------------------------------ //
    // Collecte des types par bindings
    // ------------------------------------------------------------------ //

    /**
     * Collecteur résilient : les références de TYPE (toutes variantes —
     * simples, qualifiées, paramétrées, tableaux), les déclarants des
     * champs et méthodes référencés — chaque binding résolu contribue son
     * FQN ; les PROBLÈMES sont ignorés (code cassé : aucun faux import).
     */
    private class CollectorTypes : ReadAst.VisitorResilient() {

        /** Les FQN collectés (dédupliqués). */
        val fqcn = LinkedHashSet<String>()

        override fun visitReferenceSimple(
            node: org.eclipse.jdt.internal.compiler.ast.SingleNameReference,
            scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?,
        ): Boolean {
            collectName(node.binding)
            return true
        }

        override fun visitReferenceQualifiee(
            node: org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference,
            scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?,
        ): Boolean {
            collectName(node.binding)
            return true
        }

        override fun visitReferenceField(
            node: org.eclipse.jdt.internal.compiler.ast.FieldReference,
            scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?,
        ): Boolean {
            collectName(node.binding)
            return true
        }

        override fun visitSending(
            node: org.eclipse.jdt.internal.compiler.ast.MessageSend,
            scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?,
        ): Boolean {
            collectName(node.binding)
            return true
        }

        // ---- Références de type : les douze surcharges ASTVisitor ---- //

        override fun visit(node: SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ArrayTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ArrayTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ArrayQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean =
            protected { collect(node.resolvedType) }

        override fun visit(node: ArrayQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean =
            protected { collect(node.resolvedType) }

        /** Protege n'est pas visible depuis l'extérieur : repli local. */
        private fun protected(body: () -> Unit): Boolean = try {
            body()
            true
        } catch (_: Exception) {
            false
        }

        // ---- Contribution des bindings ---- //

        /** Nom porté par un binding de référence (type, champ, méthode). */
        private fun collectName(binding: org.eclipse.jdt.internal.compiler.lookup.Binding?) {
            try {
                when (binding) {
                    is TypeBinding -> collect(binding)
                    is FieldBinding -> collect(binding.declaringClass)
                    is MethodBinding -> collect(binding.declaringClass)
                    else -> {}
                }
            } catch (_: Exception) {
                // Un binding fautif n'contribue rien — résilience.
            }
        }

        /** FQN d'un type résolu — les problèmes et les nus de paquet sont écartés. */
        private fun collect(binding: TypeBinding?) {
            if (binding == null) return
            var feuille = binding
            while (feuille is ArrayBinding) {
                feuille = feuille.leafComponentType() ?: return
            }
            if (feuille is ProblemReferenceBinding) return
            if (feuille !is ReferenceBinding) return
            val name = try {
                feuille.compoundName?.joinToString(".") { String(it) }
            } catch (_: Exception) {
                null
            } ?: return
            if ('.' in name) fqcn.add(name)
        }
    }
}
