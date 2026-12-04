package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.ConstructorDeclaration
import org.eclipse.jdt.internal.compiler.ast.ExplicitConstructorCall
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * SUPPRESSION HIÉRARCHIQUE (vague V-D TRANCHE 3, ADR 0027 (e)) : le safe
 * delete d'une méthode qui participe à une chaîne d'OVERRIDES — la
 * référence (§A5 : safe delete = usages + conflits) demande la suppression
 * de la hiérarchie ENTIÈRE (la méthode, ses outrépassantes et sa
 * outrépassée), jamais un maillon seul (un `@Override` orphelin ne
 * compile pas).
 *
 * La chaîne se collecte dans les DEUX sens :
 *  - vers le HAUT par les BINDINGS (superclasse et interfaces du
 *    déclarant — déjà résolus dans l'arbre courant) ;
 *  - vers le BAS par BALAYAGE des sources (chaque type déclaré dont la
 *    hiérarchie DIRECTE referme un maillon — fermeture transitive). Ce
 *    balayage vit au RESOLVE (ADR 0027 (f) : rien d'eager — la liste ne
 *    montre jamais la chaîne).
 *
 * La garde des USAGES reste celle du safe delete (socle ADR 0028,
 * multi-fichiers par clé de binding — chaque maillon porte SA clé) : un
 * site d'appel BLOQUE s'il vit HORS des maillons supprimés (les appels
 * INTERNES à la chaîne disparaissent avec elle ; un appel depuis une
 * autre méthode du sous-type reste bloquant, MESURÉ au banc).
 *
 * Le constructeur PAR DÉFAUT synthétique ne compte jamais (mesuré V-D2 :
 * positionné sur le nom du type, hors corps).
 *
 * @param arbre l'arbre RÉSOLU de l'unité courante.
 * @param source la source Java complète de l'unité courante.
 * @param cheminCourant le chemin DISQUE de l'unité courante.
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param fichiersPourMot les candidats de l'index de mots (chemin chaud).
 * @param toutesSources l'énumération des sources (balayage de la chaîne
 *   descendante — chemin RESOLVE, jamais la liste).
 * @param localiser localise le fichier source d'un FQN (annuaire de noms).
 */
internal class ServiceRemovalHierarchical(
    private val tree: CompilationUnitDeclaration?,
    private val source: String,
    private val pathCurrent: String,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val filesForWord: (String) -> List<Path>,
    private val allSources: () -> List<Path>,
    private val locate: (String) -> Path?,
) {

    /** Un maillon de la chaîne d'overrides : la déclaration localisée. */
    internal data class MemberHierarchy(
        /** Le fichier du maillon (chemin disque). */
        val path: String,
        /** Le début de la déclaration (bornes complètes, `;`/`}` avalés). */
        val start: Int,
        /** La fin de la déclaration (inclusive). */
        val end: Int,
        /** Le sélecteur lisible (nom du type pour un constructeur). */
        val selector: String,
        /** Vrai ssi le maillon EST la cible au caret. */
        val isTarget: Boolean,
        /** La clé d'usages du maillon (garde multi-fichiers). */
        val key: jo.codeide.lsp.java.navigation.KeyUsages.Method,
    )

    /** Un site d'appel bloquant (hors chaîne supprimée). */
    internal data class UsageBlocking(
        val path: String,
        val range: TextRange,
    )

    /** Le verdict : la chaîne, les blocages éventuels, les éditions. */
    internal class VerdictHierarchical(
        /** Le sélecteur de la cible. */
        val name: String,
        /** La chaîne COMPLÈTE (la cible comprise). */
        val members: List<MemberHierarchy>,
        /** Les sites d'appel bloquants (vide = suppression servie). */
        val blocking: List<UsageBlocking>,
        /** Les éditions par fichier (vides si blocage). */
        val edits: Map<String, List<EditText>>,
    )

    // ------------------------------------------------------------------ //
    // La chaîne
    // ------------------------------------------------------------------ //

    /**
     * La chaîne d'overrides de la méthode au caret : la cible, sa
     * outrépassée (bindings) et ses outrépassantes (balayage descendant).
     *
     * @param offset le caret (sur le nom de la méthode).
     * @return la chaîne (vide si le caret ne porte pas de méthode).
     */
    internal fun hierarchyOf(offset: Int): List<MemberHierarchy> {
        val method = methodAuCaret(offset) ?: return emptyList()
        val members = LinkedHashMap<String, MemberHierarchy>()

        fun add(path: String, text: String, declaration: AbstractMethodDeclaration, fqnDeclaring: String, isTarget: Boolean) {
            val key = keyOf(declaration, fqnDeclaring) ?: return
            val identity = "$path#${declaration.declarationSourceStart}"
            if (members.containsKey(identity)) return
            members[identity] = MemberHierarchy(
                path,
                declaration.declarationSourceStart,
                declaration.declarationSourceEnd,
                key.selector,
                isTarget,
                key,
            )
        }

        // La CIBLE (fichier courant, source donnée — l'overlay tampon).
        val fqnTarget = fqnDeclaringOf(method) ?: return emptyList()
        add(pathCurrent, source, method, fqnTarget, isTarget = true)

        // VERS LE HAUT : bindings du déclarant (superclasse + interfaces).
        val aMonter = ArrayDeque<String>()
        aMonter.add(fqnTarget)
        val vusHigh = HashSet<String>()
        while (aMonter.isNotEmpty()) {
            val fqn = aMonter.removeFirst()
            if (!vusHigh.add(fqn)) continue
            for (superFqn in supersOf(fqn)) {
                if (superFqn in vusHigh) continue
                val (file, text) = fileOf(superFqn) ?: continue
                val declaration = findMethod(file, text, superFqn, String(method.selector), arityOf(method)) ?: continue
                add(file, text, declaration, superFqn, isTarget = false)
                aMonter.add(superFqn)
            }
        }

        // VERS LE BAS : fermeture transitive des sous-types (balayage des
        // sources — chemin RESOLVE, jamais la liste).
        val closing = HashSet<String>()
        closing.add(fqnTarget)
        var grandit = true
        while (grandit) {
            grandit = false
            for (file in allSources()) {
                val text = try {
                    file.readText()
                } catch (_: Exception) {
                    continue
                }
                val treeFile = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
                val collector = SubTypesDirects(closing)
                ReadAst.traverseResilient(treeFile, collector)
                for (type in collector.found) {
                    val fqn = type.second
                    if (closing.add(fqn)) {
                        grandit = true
                        val declaration = findMethod(file.toString(), text, fqn, String(method.selector), arityOf(method))
                        if (declaration != null) {
                            add(file.toString(), text, declaration, fqn, isTarget = false)
                        }
                    }
                }
            }
        }
        return members.values.toList()
    }

    /**
     * Le verdict de la suppression hiérarchique : la chaîne, les usages
     * BLOQUANTS (hors chaîne) et — sans blocage — les éditions par fichier.
     *
     * @param offset le caret (sur le nom de la méthode).
     * @return le verdict, ou null (caret sans méthode).
     */
    internal fun removal(offset: Int): VerdictHierarchical? {
        val members = hierarchyOf(offset)
        if (members.isEmpty()) return null
        val target = members.first { it.isTarget }

        // Les sites d'appel de CHAQUE maillon (clé propre), multi-fichiers
        // — un site BLOQUE s'il vit hors des maillons supprimés.
        val blocking = ArrayList<UsageBlocking>()
        val filesASonder = HashSet<String>()
        filesASonder.add(pathCurrent)
        for (word in members.map { it.key.selector }.toSet()) {
            for (file in filesForWord(word)) filesASonder.add(file.toString())
        }
        for (file in filesASonder) {
            val isCurrent = file == pathCurrent
            val text = if (isCurrent) source else try {
                runCatching { Path.of(file).readText() }.getOrNull()
            } catch (_: Exception) {
                null
            } ?: continue
            val treeFile = if (isCurrent) tree else runCatching { resolve(file, text) }.getOrNull()
            if (treeFile == null) continue
            for (member in members) {
                val collector = ServiceChangeSignature.CollectorSitesCall(member.key, file, text)
                ReadAst.traverseResilient(treeFile, collector)
                for (site in collector.sites) {
                    // Un site VIT dans un maillon supprimé : il disparaît
                    // avec lui (les appels internes à la chaîne, y compris
                    // les envois à ZÉRO argument — la plage porte le
                    // sélecteur, pas un argument).
                    val inUnMaillon = members.any { m ->
                        m.path == file && site.range.startOffset >= m.start && site.range.endOffset <= m.end + 1
                    }
                    if (!inUnMaillon) {
                        blocking.add(UsageBlocking(file, site.range))
                    }
                }
            }
        }
        if (blocking.isNotEmpty()) {
            return VerdictHierarchical(target.selector, members, blocking.distinctBy { it.path to it.range.startOffset }.sortedBy { it.path }, emptyMap())
        }

        // Les éditions : chaque maillon supprimé (bornes de ligne avalées,
        // miroir du safe delete simple).
        val edits = LinkedHashMap<String, MutableList<EditText>>()
        for (member in members) {
            val text = if (member.path == pathCurrent) source else try {
                runCatching { Path.of(member.path).readText() }.getOrNull()
            } catch (_: Exception) {
                null
            } ?: continue
            val range = rangeLineDeletable(member.start, member.end, text) ?: continue
            edits.getOrPut(member.path) { mutableListOf() }
                .add(EditText(range.first, range.last + 1 - range.first, ""))
        }
        for (list in edits.values) list.sortBy { it.offset }
        return VerdictHierarchical(target.selector, members, emptyList(), edits)
    }

    // ------------------------------------------------------------------ //
    // Outils de chaîne
    // ------------------------------------------------------------------ //

    /** La méthode (déclaration) au caret — le constructeur par défaut saute. */
    private fun methodAuCaret(offset: Int): AbstractMethodDeclaration? {
        val collector = MethodsAuCaret(source, offset)
        ReadAst.traverseResilient(tree ?: return null, collector)
        return collector.found
    }

    /** Le FQN du type déclarant de la méthode (bindings). */
    private fun fqnDeclaringOf(method: AbstractMethodDeclaration): String? {
        val b = runCatching { (method as? MethodDeclaration)?.binding ?: (method as? ConstructorDeclaration)?.binding }.getOrNull()
        val declaring = runCatching { b?.declaringClass }.getOrNull() ?: return null
        return runCatching { declaring.compoundName?.joinToString(".") { String(it) } }.getOrNull()
    }

    /** Les FQN des supertypes DIRECTS d'un type source localisé. */
    private fun supersOf(fqn: String): List<String> {
        val (file, text) = fileOf(fqn) ?: return emptyList()
        val treeFile = runCatching { resolve(file, text) }.getOrNull() ?: return emptyList()
        val collector = SupersDirects(fqn)
        ReadAst.traverseResilient(treeFile, collector)
        return collector.supers
    }

    /** Le fichier source d'un FQN (annuaire — résolu par le moteur). */
    private val cacheLocation = HashMap<String, Pair<String, String>?>()

    private fun fileOf(fqn: String): Pair<String, String>? {
        if (cacheLocation.containsKey(fqn)) return cacheLocation[fqn]
        val path = locate(fqn)?.toString()
        val result = path?.let {
            try {
                it to Path.of(it).readText()
            } catch (_: Exception) {
                null
            }
        }
        cacheLocation[fqn] = result
        return result
    }

    /** La méthode de sélecteur/arité donnés dans le type FQN d'un fichier. */
    private fun findMethod(
        path: String,
        text: String,
        fqn: String,
        selector: String,
        arity: Int,
    ): AbstractMethodDeclaration? {
        val treeFile = runCatching { resolve(path, text) }.getOrNull() ?: return null
        val collector = MethodOfType(fqn, selector, arity)
        ReadAst.traverseResilient(treeFile, collector)
        return collector.found
    }

    /** L'arité d'une déclaration (paramètres déclarés). */
    private fun arityOf(method: AbstractMethodDeclaration): Int =
        runCatching { method.arguments?.size ?: 0 }.getOrDefault(0)

    /** La clé d'usages d'un maillon (propriétaire top-niveau + sélecteur + arité). */
    private fun keyOf(declaration: AbstractMethodDeclaration, fqnDeclaring: String): jo.codeide.lsp.java.navigation.KeyUsages.Method? {
        val b = runCatching { (declaration as? MethodDeclaration)?.binding ?: (declaration as? ConstructorDeclaration)?.binding }.getOrNull() ?: return null
        val selector = if (runCatching { b.isConstructor() }.getOrDefault(false)) {
            runCatching { String(b.declaringClass.compoundName.last()) }.getOrDefault(String(declaration.selector))
        } else {
            String(declaration.selector)
        }
        var current: ReferenceBinding? = runCatching { b.declaringClass }.getOrNull() ?: return null
        runCatching {
            while (current?.enclosingType() != null) current = current.enclosingType()
        }
        val owner = runCatching { current?.compoundName?.joinToString(".") { String(it) } }.getOrNull() ?: fqnDeclaring
        return jo.codeide.lsp.java.navigation.KeyUsages.Method(owner, selector, arityOf(declaration))
    }

    /**
     * La plage de suppression ÉTENDUE d'une déclaration : blancs de tête
     * de ligne et retour de ligne avalés (miroir du safe delete simple —
     * une déclaration par ligne).
     */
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

    // ------------------------------------------------------------------ //
    // Collecteurs
    // ------------------------------------------------------------------ //

    /** La méthode au caret (le caret porte le jeton du sélecteur). */
    private class MethodsAuCaret(private val source: String, private val offset: Int) : ReadAst.VisitorResilient() {
        var found: AbstractMethodDeclaration? = null

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node)
            return true
        }

        override fun visitConstructor(node: ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node)
            return true
        }

        private fun considerer(node: AbstractMethodDeclaration) {
            if (found != null) return
            if (node is ConstructorDeclaration && runCatching { node.isDefaultConstructor() }.getOrDefault(false)) return
            val name = String(node.selector)
            val range = jo.codeide.lsp.java.rename.rangeToken(
                source,
                node.sourceStart,
                node.sourceStart + 120,
                name,
            ) ?: return
            if (offset >= range.startOffset && offset < range.endOffset) found = node
        }
    }

    /** Les supertypes DIRECTS (FQN) d'un type déclaré dans l'unité. */
    private class SupersDirects(private val fqn: String) : ReadAst.VisitorResilient() {
        val supers = ArrayList<String>()

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val b = runCatching { node.binding as? ReferenceBinding }.getOrNull()
            val fqnLocal = runCatching { b?.compoundName?.joinToString(".") { String(it) } }.getOrNull()
            if (fqnLocal != fqn) return true
            val superClass = runCatching { node.superclass?.resolvedType as? ReferenceBinding }.getOrNull()
            if (superClass != null) {
                runCatching { superClass.compoundName?.joinToString(".") { String(it) } }.getOrNull()?.let { supers.add(it) }
            }
            for (interface_ in runCatching { node.superInterfaces ?: emptyArray() }.getOrDefault(emptyArray())) {
                val bInterface = runCatching { interface_.resolvedType as? ReferenceBinding }.getOrNull() ?: continue
                runCatching { bInterface.compoundName?.joinToString(".") { String(it) } }.getOrNull()?.let { supers.add(it) }
            }
            return true
        }
    }

    /** Les types DÉCLARÉS dont la hiérarchie directe referme la fermeture. */
    private class SubTypesDirects(private val closing: Set<String>) : ReadAst.VisitorResilient() {
        val found = ArrayList<Pair<TypeDeclaration, String>>()

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val b = runCatching { node.binding as? ReferenceBinding }.getOrNull()
            val fqnLocal = runCatching { b?.compoundName?.joinToString(".") { String(it) } }.getOrNull() ?: return true
            val superClass = runCatching { node.superclass?.resolvedType as? ReferenceBinding }.getOrNull()
            val superFqn = runCatching { superClass?.compoundName?.joinToString(".") { String(it) } }.getOrNull()
            if (superFqn != null && superFqn in closing) {
                found.add(node to fqnLocal)
                return true
            }
            for (interface_ in runCatching { node.superInterfaces ?: emptyArray() }.getOrDefault(emptyArray())) {
                val bInterface = runCatching { interface_.resolvedType as? ReferenceBinding }.getOrNull() ?: continue
                val fqnInterface = runCatching { bInterface.compoundName?.joinToString(".") { String(it) } }.getOrNull()
                if (fqnInterface != null && fqnInterface in closing) {
                    found.add(node to fqnLocal)
                    return true
                }
            }
            return true
        }
    }

    /** La méthode de sélecteur/arité donnés dans un type FQN de l'unité. */
    private class MethodOfType(
        private val fqn: String,
        private val selector: String,
        private val arity: Int,
    ) : ReadAst.VisitorResilient() {
        var found: AbstractMethodDeclaration? = null

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node)
            return true
        }

        override fun visitConstructor(node: ConstructorDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(node)
            return true
        }

        private fun considerer(node: AbstractMethodDeclaration) {
            if (found != null) return
            if (node is ConstructorDeclaration && runCatching { node.isDefaultConstructor() }.getOrDefault(false)) return
            if (String(node.selector) != selector) return
            if ((runCatching { node.arguments?.size ?: 0 }.getOrDefault(0)) != arity) return
            val b = runCatching { node.binding }.getOrNull() ?: return
            var current: ReferenceBinding? = runCatching { b.declaringClass }.getOrNull() ?: return
            runCatching {
                while (current?.enclosingType() != null) current = current.enclosingType()
            }
            val owner = runCatching { current?.compoundName?.joinToString(".") { String(it) } }.getOrNull()
            if (owner == fqn) found = node
        }
    }
}
