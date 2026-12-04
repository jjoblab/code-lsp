package jo.codeide.lsp.java.hierarchy

import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Cible de hiérarchie de TYPES (étage N7 — cahier fiche 018) : un type
 * localisé dans les SOURCES du projet — jamais d'URI factice pour un
 * élément binaire (règle D3 : soit la source projet, soit null).
 *
 * @property nomSimple le nom simple du type.
 * @property chemin le fichier source du type (SA source).
 * @property plageNom la plage du JETON nom dans sa source.
 * @property plageDeclaration la plage de la construction entière.
 */
public data class TargetTypeHierarchy(
    public val nameSimple: String,
    public val path: Path,
    public val rangeName: TextRange,
    public val rangeDeclaration: TextRange,
)

/**
 * Cible de hiérarchie de MÉTHODE (fiche 018) : une méthode localisée dans
 * les sources du projet.
 *
 * @property nom le sélecteur de la méthode.
 * @property chemin le fichier source de la DÉCLARATION.
 * @property plageNom la plage du jeton sélecteur dans sa source.
 * @property classeProprietaire le FQN de la classe déclarante.
 */
public data class TargetMethodHierarchy(
    public val name: String,
    public val path: Path,
    public val rangeName: TextRange,
    public val classOwner: String,
)

/**
 * Un appelant ENTRANT (fiche 018) : une méthode appelante et ses sites
 * d'appel — le groupement « par méthode appelante » (une entrée par
 * appelant, sites multiples) est la forme attendue par le client
 * hiérarchie d'appels.
 *
 * @property nomMethode le nom de la méthode appelante.
 * @property chemin le fichier source de l'appelant.
 * @property sites les extraits de source des sites d'appel.
 */
public data class CallerIncoming(
    public val nameMethod: String,
    public val path: Path,
    public val sites: List<String>,
)

/**
 * Une cible OUTANTE (fiche 018) : une méthode du projet appelée depuis la
 * méthode interrogée, avec ses sites — les cibles BINAIRES sont écartées
 * (règle D3).
 *
 * @property nom le sélecteur de la méthode appelée.
 * @property classeProprietaire le FQN de la classe propriétaire.
 * @property sites les extraits de source des sites d'appel.
 */
public data class TargetOutgoing(
    public val name: String,
    public val classOwner: String,
    public val sites: List<String>,
)

/**
 * Moteur de navigation hiérarchique (étage N7 — cahier fiche 018) :
 * hiérarchies de TYPES (supertypes directs, sous-types par balayage des
 * racines) et hiérarchies d'APPELS (entrants groupés par appelant,
 * sortants résolus vers des déclarations source).
 *
 * Le service se construit AU-DESSUS du moteur de compilation : la
 * hiérarchie exige le projet multi-fichiers, pas l'unité isolée — les
 * sources se résolvent entre elles par l'environnement de noms (sonde
 * disque sur les racines), et la localisation FQN → fichier passe par ce
 * même annuaire. Depuis l'étage N4, le balayage des racines partage
 * l'ÉNUMÉRATION de l'index de mots des sources (construction froide
 * unique — plus aucun `Files.walk` par requête) ; le QueryExecutor des
 * usages (`references`/`documentHighlight`) vit dans
 * [jo.codeide.lsp.java.navigation.ServiceUsages].
 *
 * Règle D3 : ne JAMAIS fabriquer d'URI pour un élément binaire — soit la
 * source projet, soit null / liste vide.
 *
 * @param racines les racines sources du projet.
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param localiser localise un FQN (annuaire de noms du moteur).
 * @param enumererFichiers l'énumération PARTAGÉE des sources (étage N4 :
 *   l'index de mots des sources — construction froide unique, plus
 *   AUCUN `Files.walk` par requête) ; null = balayage propre (repli).
 */
public class ServiceHierarchies(
    private val roots: List<Path>,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val locate: (String) -> EnvironmentNames.Location?,
    private val enumererFiles: (() -> List<Path>)? = null,
) {

    // ------------------------------------------------------------------ //
    // Hiérarchie de types
    // ------------------------------------------------------------------ //

    /**
     * Type au caret (fiche 018) : la référence OU la déclaration visée,
     * localisée dans les sources du projet.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @return la cible, ou null (mot non-type, ou type binaire — jamais
     *   d'URI factice).
     */
    public fun typeAuCaret(path: String, source: String, offset: Int): TargetTypeHierarchy? {
        val tree = resolve(path, source) ?: return null
        val collector = TypeAuCaret(source, offset)
        ReadAst.traverseResilient(tree, collector)
        val target = collector.target ?: return null
        return targetToType(target)
    }

    /**
     * Supertypes DIRECTS du type au caret (fiche 018) : superclasse et
     * interfaces, localisées dans les sources du projet.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré du type).
     * @return les supertypes directs (binaire → écarté, règle D3).
     */
    public fun supertypesDirects(path: String, source: String, offset: Int): List<TargetTypeHierarchy> {
        val tree = resolve(path, source) ?: return emptyList()
        val declaration = declarationTypeAuCaret(tree, source, offset) ?: return emptyList()
        val supertypes = ArrayList<ReferenceBinding>()
        declaration.superclass?.resolvedType?.let { if (it is ReferenceBinding) supertypes.add(it) }
        for (interface_ in declaration.superInterfaces ?: emptyArray()) {
            (interface_.resolvedType as? ReferenceBinding)?.let { supertypes.add(it) }
        }
        return supertypes.mapNotNull { binding -> targetToType(binding) }
    }

    /**
     * Sous-types du type au caret (fiche 018) : balayage des racines
     * sources du projet — chaque type déclaré dont la hiérarchie DIRECTE
     * referme la cible.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré du type).
     * @return les sous-types localisés.
     */
    public fun subTypes(path: String, source: String, offset: Int): List<TargetTypeHierarchy> {
        val tree = resolve(path, source) ?: return emptyList()
        val declaration = declarationTypeAuCaret(tree, source, offset) ?: return emptyList()
        val binding = (declaration.binding as? ReferenceBinding) ?: return emptyList()
        val fqnTarget = binding.compoundName?.joinToString(".") { String(it) } ?: return emptyList()
        return subTypesOfFqn(fqnTarget)
    }

    /**
     * Sous-types DIRECTS d'un FQN (étage N4 — le point d'entrée du routeur
     * de navigation `implementation`, fiche 060) : balayage des racines
     * sources — chaque type déclaré dont la hiérarchie DIRECTE referme la
     * cible, imbriqués du même fichier compris.
     *
     * @param fqnCible le FQN du type dont les héritiers sont cherchés.
     * @return les sous-types localisés (vide si la cible n'est pas source).
     */
    public fun subTypesOfFqn(fqnTarget: String): List<TargetTypeHierarchy> {
        val result = ArrayList<TargetTypeHierarchy>()
        for (file in scanSources()) {
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = resolve(file.toString(), text) ?: continue
            val collector = SubTypesPotentiels(fqnTarget)
            ReadAst.traverseResilient(treeFile, collector)
            for (candidate in collector.found) {
                targetToType(candidate)?.let { result.add(it) }
            }
        }
        return result
    }

    // ------------------------------------------------------------------ //
    // Hiérarchie d'appels
    // ------------------------------------------------------------------ //

    /**
     * Méthode au caret (fiche 018) : l'appel résolu vers sa déclaration,
     * ou la déclaration elle-même quand le caret y vit.
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée.
     * @return la cible localisée, ou null.
     */
    public fun methodAuCaret(path: String, source: String, offset: Int): TargetMethodHierarchy? {
        val tree = resolve(path, source) ?: return null
        val collector = MethodAuCaret(source, offset)
        ReadAst.traverseResilient(tree, collector)
        val binding = collector.sending ?: collector.declaration ?: return null
        return targetToMethod(binding)
    }

    /**
     * Appels ENTRANTS de la méthode au caret (fiche 018) : balayage des
     * racines, groupés par méthode appelante (une entrée par appelant,
     * sites multiples).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré de la méthode).
     * @return les appelants entrants (vide si aucune méthode au caret).
     */
    public fun callsIncoming(path: String, source: String, offset: Int): List<CallerIncoming> {
        val tree = resolve(path, source) ?: return emptyList()
        val target = methodDeclareeAuCaret(tree, source, offset) ?: return emptyList()
        val fqnOwner = target.first
        val selector = target.second
        val result = ArrayList<CallerIncoming>()
        for (file in scanSources()) {
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = resolve(file.toString(), text) ?: continue
            val collector = CallsIncoming(fqnOwner, selector, text)
            ReadAst.traverseResilient(treeFile, collector)
            for ((nameMethod, sites) in collector.perCaller) {
                result.add(CallerIncoming(nameMethod, file, sites))
            }
        }
        return result
    }

    /**
     * Appels OUTANTS de la méthode au caret (fiche 018) : résolus vers des
     * déclarations SOURCE du projet — les cibles binaires sont écartées
     * (règle D3).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position interrogée (nom déclaré de la méthode).
     * @return les cibles sortantes avec leurs sites (vide sans méthode au caret).
     */
    public fun callsOutgoing(path: String, source: String, offset: Int): List<TargetOutgoing> {
        val tree = resolve(path, source) ?: return emptyList()
        val collector = MethodDeclarationAuCaret(source, offset)
        ReadAst.traverseResilient(tree, collector)
        val declaration = collector.declaration ?: return emptyList()
        val outgoing = CallsOutgoing(source, bodyOnly = true, declaration = declaration)
        ReadAst.traverseResilient(tree, outgoing)
        return outgoing.perTarget.entries
            .map { (key, sites) -> TargetOutgoing(key.second, key.first, sites) }
            .sortedBy { it.classOwner + it.name }
    }

    // ------------------------------------------------------------------ //
    // Localisation des cibles (règle D3)
    // ------------------------------------------------------------------ //

    /** Convertit un binding de type en cible localisée — binaire → null. */
    private fun targetToType(binding: ReferenceBinding): TargetTypeHierarchy? {
        val fqn = try {
            binding.compoundName?.joinToString(".") { String(it) }
        } catch (_: Exception) {
            null
        } ?: return null
        // Localisation par le type TOP-NIVEAU : un type IMBRIQUÉ vit dans le
        // fichier de son englobant (la sonde de présence ne connaît que les
        // fichiers `paquet/Top.java` — étage N4, fiche 060 : la sous-classe
        // imbriquée du même fichier doit être localisée).
        var top = binding
        val fqnTop = try {
            while (top.enclosingType() != null) top = top.enclosingType()
            top.compoundName?.joinToString(".") { String(it) } ?: fqn
        } catch (_: Exception) {
            fqn
        }
        val location = locate(fqnTop) as? EnvironmentNames.Location.Source ?: return null
        val text = try {
            location.file.readText()
        } catch (_: Exception) {
            return null
        }
        val tree = resolve(location.file.toString(), text) ?: return null
        // Le nom composé d'un type membre porte un « $ » (forme binaire
        // ecj) : le nom SIMPLE est le dernier segment APRÈS le « $ ».
        val nameSimple = fqn.substringAfterLast('.').substringAfterLast('$')
        val declaration = findDeclarationType(tree, text, nameSimple) ?: return null
        val rangeName = rangeNameType(declaration, text) ?: return null
        // La déclaration s'étend au DÉBUT DE LIGNE de son en-tête : les
        // modificateurs (« public class Base … ») en font partie (la plage
        // « déclaration » COUVRE la construction — contient « class Base »).
        val startLine = text.lastIndexOf('\n', declaration.sourceStart).let { if (it < 0) 0 else it + 1 }
        return TargetTypeHierarchy(
            nameSimple,
            location.file,
            rangeName,
            TextRange(startLine, declaration.sourceEnd + 1),
        )
    }

    /** Convertit un binding de méthode en cible localisée — binaire → null. */
    private fun targetToMethod(binding: MethodBinding): TargetMethodHierarchy? {
        val owner = binding.declaringClass ?: return null
        val fqn = try {
            owner.compoundName?.joinToString(".") { String(it) }
        } catch (_: Exception) {
            null
        } ?: return null
        val location = locate(fqn) as? EnvironmentNames.Location.Source ?: return null
        val text = try {
            location.file.readText()
        } catch (_: Exception) {
            return null
        }
        val tree = resolve(location.file.toString(), text) ?: return null
        val selector = String(binding.selector)
        val declaration = findDeclarationMethod(tree, text, selector, binding.parameters?.size ?: -1)
            ?: findDeclarationMethod(tree, text, selector, -1)
            ?: return null
        val rangeName = rangeNameMethod(declaration, text) ?: return null
        return TargetMethodHierarchy(selector, location.file, rangeName, fqn)
    }

    /** Déclaration de type portant [nom] dans l'unité (balayage résilient). */
    private fun findDeclarationType(tree: CompilationUnitDeclaration, text: String, name: String): TypeDeclaration? {
        val collector = object : ReadAst.VisitorResilient() {
            var found: TypeDeclaration? = null
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                if (found == null && String(node.name) == name) found = node
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.found
    }

    /** Déclaration de méthode portant [selecteur] (et [nbParametres] si ≥ 0). */
    private fun findDeclarationMethod(
        tree: CompilationUnitDeclaration,
        text: String,
        selector: String,
        nbParameters: Int,
    ): MethodDeclaration? {
        val collector = object : ReadAst.VisitorResilient() {
            var found: MethodDeclaration? = null
            override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                if (found == null && String(node.selector) == selector &&
                    (nbParameters < 0 || node.arguments?.size == nbParameters)
                ) {
                    found = node
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.found
    }

    /** Plage du JETON nom d'une déclaration de type (balayage de tête). */
    private fun rangeNameType(declaration: TypeDeclaration, text: String): TextRange? {
        val name = String(declaration.name)
        return rangeToken(declaration.sourceStart, declaration.sourceStart + 200, text, name)
    }

    /** Plage du JETON sélecteur d'une déclaration de méthode (balayage de tête). */
    private fun rangeNameMethod(declaration: MethodDeclaration, text: String): TextRange? {
        val selector = String(declaration.selector)
        return rangeToken(declaration.sourceStart, declaration.sourceStart + 160, text, selector)
    }

    /** Cherche [mot] aux bornes de mots dans la tête [debut, limite) de la source. */
    private fun rangeToken(start: Int, limit: Int, text: String, word: String): TextRange? {
        val bound = limit.coerceAtMost(text.length)
        val head = text.substring(start, bound)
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

    /** Déclaration de type dont le NOM déclaré couvre le caret. */
    private fun declarationTypeAuCaret(
        tree: CompilationUnitDeclaration,
        source: String,
        offset: Int,
    ): TypeDeclaration? {
        val collector = object : ReadAst.VisitorResilient() {
            var found: TypeDeclaration? = null
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                if (offset in node.sourceStart..node.sourceEnd) {
                    // Le caret doit viser le NOM déclaré, pas le corps entier.
                    val range = rangeToken(node.sourceStart, node.sourceStart + 200, source, String(node.name))
                    if (range != null && offset >= range.startOffset && offset < range.endOffset) found = node
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.found
    }

    /** (FQN propriétaire, sélecteur) de la méthode DÉCLARÉE au caret, ou null. */
    private fun methodDeclareeAuCaret(
        tree: CompilationUnitDeclaration,
        source: String,
        offset: Int,
    ): Pair<String, String>? {
        val collector = MethodDeclarationAuCaret(source, offset)
        ReadAst.traverseResilient(tree, collector)
        val declaration = collector.declaration ?: return null
        val binding = declaration.binding ?: return null
        val owner = binding.declaringClass ?: return null
        val fqn = try {
            owner.compoundName?.joinToString(".") { String(it) }
        } catch (_: Exception) {
            null
        } ?: return null
        return fqn to String(binding.selector)
    }

    /**
     * Les fichiers source des racines — l'énumération PARTAGÉE de l'index
     * de mots quand elle est branchée (étage N4 : plus aucun `Files.walk`
     * par requête), sinon le balayage propre.
     */
    private fun scanSources(): List<Path> {
        enumererFiles?.let { return it() }
        val files = ArrayList<Path>()
        for (root in roots) {
            if (!Files.isDirectory(root)) continue
            try {
                Files.walk(root).use { stream ->
                    stream.filter { it.fileName?.toString()?.endsWith(".java") == true }.forEach { files.add(it) }
                }
            } catch (_: Exception) {
                // Une racine illisible est écartée — résilience.
            }
        }
        return files.sorted()
    }

    // ------------------------------------------------------------------ //
    // Collecteurs privés
    // ------------------------------------------------------------------ //

    /** Type (binding) au caret — référence de type, déclaration ou référence nommée. */
    private inner class TypeAuCaret(private val source: String, private val offset: Int) :
        ReadAst.VisitorResilient() {

        var target: ReferenceBinding? = null
        private var taille = Int.MAX_VALUE

        private fun considerer(start: Int, end: Int, binding: TypeBinding?) {
            if (binding == null || offset < start || offset > end) return
            if (end - start >= taille) return
            val reference = binding as? ReferenceBinding ?: return
            target = reference
            taille = end - start
        }

        override fun visitReferenceSimple(
            node: org.eclipse.jdt.internal.compiler.ast.SingleNameReference,
            scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?,
        ): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.binding as? TypeBinding)
            return true
        }

        override fun visitReferenceQualifiee(
            node: org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference,
            scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?,
        ): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.binding as? TypeBinding)
            return true
        }

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.binding?.declaringClass)
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.binding as? TypeBinding)
            return true
        }

        override fun visit(node: SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ParameterizedSingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ParameterizedQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ArrayTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ArrayTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ArrayQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: ArrayQualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }
    }

    /** Types dont la hiérarchie DIRECTE referme le FQN cible. */
    private class SubTypesPotentiels(private val fqnTarget: String) : ReadAst.VisitorResilient() {

        val found = ArrayList<ReferenceBinding>()

        private fun isTarget(superType: TypeBinding?): Boolean {
            val reference = superType as? ReferenceBinding ?: return false
            val fqn = try {
                reference.compoundName?.joinToString(".") { String(it) }
            } catch (_: Exception) {
                null
            } ?: return false
            return fqn == fqnTarget
        }

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val superIsTarget = isTarget(node.superclass?.resolvedType) ||
                (node.superInterfaces ?: emptyArray()).any { isTarget(it.resolvedType) }
            if (superIsTarget) {
                (node.binding as? ReferenceBinding)?.let { found.add(it) }
            }
            return true
        }
    }

    /** Méthode au caret : l'envoi le plus profond, ou la déclaration nommée. */
    private class MethodAuCaret(private val source: String, private val offset: Int) : ReadAst.VisitorResilient() {

        /** Le binding de l'ENVOI couvrant le caret (le plus profond). */
        var sending: MethodBinding? = null
        private var tailleSending = Int.MAX_VALUE

        /** Le binding de la DÉCLARATION dont le nom couvre le caret. */
        var declaration: MethodBinding? = null

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            if (offset in node.sourceStart..node.sourceEnd && node.sourceEnd - node.sourceStart < tailleSending) {
                sending = node.binding
                tailleSending = node.sourceEnd - node.sourceStart
            }
            return true
        }

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (offset in node.sourceStart..node.sourceEnd) {
                val selector = String(node.selector)
                var i = node.sourceStart
                val bound = (node.sourceStart + 160).coerceAtMost(source.length)
                while (i < bound) {
                    if (source[i].isJavaIdentifierStart() && source.regionMatches(i, selector, 0, selector.length)) {
                        val after = i + selector.length
                        val boundBefore = i == 0 || !source[i - 1].isJavaIdentifierPart()
                        val boundAfter = after >= source.length || !source[after].isJavaIdentifierPart()
                        if (boundBefore && boundAfter && offset >= i && offset < after) {
                            declaration = node.binding
                        }
                        break
                    }
                    i++
                }
            }
            return true
        }
    }

    /** Déclaration de méthode dont le NOM déclaré couvre le caret. */
    private class MethodDeclarationAuCaret(private val source: String, private val offset: Int) : ReadAst.VisitorResilient() {

        var declaration: MethodDeclaration? = null

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            if (offset in node.sourceStart..node.sourceEnd) {
                val selector = String(node.selector)
                var i = node.sourceStart
                val bound = (node.sourceStart + 160).coerceAtMost(source.length)
                while (i < bound) {
                    if (source[i].isJavaIdentifierStart() && source.regionMatches(i, selector, 0, selector.length)) {
                        val after = i + selector.length
                        val boundBefore = i == 0 || !source[i - 1].isJavaIdentifierPart()
                        val boundAfter = after >= source.length || !source[after].isJavaIdentifierPart()
                        if (boundBefore && boundAfter && offset >= i && offset < after) {
                            declaration = node
                        }
                        break
                    }
                    i++
                }
            }
            return true
        }
    }

    /** Appels ENTRANTS vers (fqn propriétaire, sélecteur) — groupés par méthode appelante. */
    private class CallsIncoming(
        private val fqnOwner: String,
        private val selector: String,
        private val text: String,
    ) : ReadAst.VisitorResilient() {

        /** Méthode appelante courante (pile légère : une seule profondeur suffit à la fiche). */
        private var methodCurrent: MethodDeclaration? = null

        val perCaller = LinkedHashMap<String, MutableList<String>>()

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            methodCurrent = node
            return true
        }

        override fun endMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?) {
            methodCurrent = null
        }

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val binding = node.binding ?: return true
            val owner = binding.declaringClass ?: return true
            val fqn = try {
                owner.compoundName?.joinToString(".") { String(it) }
            } catch (_: Exception) {
                null
            } ?: return true
            if (fqn == fqnOwner && String(binding.selector) == selector) {
                val appelante = methodCurrent
                val nameCaller = appelante?.let { String(it.selector) } ?: "<init>"
                val site = try {
                    text.substring(node.sourceStart, node.sourceEnd + 1)
                } catch (_: Exception) {
                    ""
                }
                perCaller.getOrPut(nameCaller) { ArrayList() }.add(site)
            }
            return true
        }
    }

    /** Appels OUTANTS du corps d'une méthode — vers des sources projet uniquement. */
    private inner class CallsOutgoing(
        private val text: String,
        private val bodyOnly: Boolean,
        private val declaration: MethodDeclaration,
    ) : ReadAst.VisitorResilient() {

        val perTarget = LinkedHashMap<Pair<String, String>, MutableList<String>>()

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            if (bodyOnly && !inBody(node)) return true
            val binding = node.binding ?: return true
            val owner = binding.declaringClass ?: return true
            val fqn = try {
                owner.compoundName?.joinToString(".") { String(it) }
            } catch (_: Exception) {
                null
            } ?: return true
            // Règle D3 : cibles binaires écartées — sources du projet seules.
            if (locate(fqn) !is EnvironmentNames.Location.Source) return true
            val key = fqn to String(binding.selector)
            val site = try {
                text.substring(node.sourceStart, node.sourceEnd + 1)
            } catch (_: Exception) {
                ""
            }
            perTarget.getOrPut(key) { ArrayList() }.add(site)
            return true
        }

        private fun inBody(node: MessageSend): Boolean {
            // Le corps d'une déclaration ecj vit entre bodyStart et bodyEnd
            // (sourceStart..sourceEnd ne couvre que l'EN-TÊTE de la méthode).
            val startBody = declaration.bodyStart
            val endBody = declaration.bodyEnd
            return node.sourceStart >= startBody && node.sourceEnd <= endBody
        }
    }
}
