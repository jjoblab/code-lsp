package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.concurrency.EpochRemoved
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Assignment
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.CompoundAssignment
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.PostfixExpression
import org.eclipse.jdt.internal.compiler.ast.PrefixExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedAllocationExpression
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.ReferenceExpression
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Exécuteur de requêtes d'usages (étage N4 — ADR 0014 : le QueryExecutor
 * par-dessus l'index de mots, remplacement du balayage `Files.walk` du
 * chemin chaud).
 *
 * La requête d'usages se joue en DEUX temps (le protocole de
 * `MethodUsagesSearcher` de l'étude D10, traduit clean-room) :
 *
 *  1. **CANDIDATS par l'index de mots** : les fichiers du projet qui
 *     contiennent le sélecteur / le nom du champ / le nom simple du type
 *     ([IndexMotsSources] — construction froide unique) ;
 *  2. **correspondance EXACTE par clé de binding** : chaque candidat est
 *     résolu (l'arbre bindé de l'unité) et seuls les nœuds dont la clé
 *     (propriétaire top-niveau + sélecteur + arité ; propriétaire + nom ;
 *     FQN du type) ÉGALE la clé du symbole interrogé sont retenus — les
 *     HOMONYMES sont départagés par le propriétaire et l'arité, jamais par
 *     le texte seul.
 *
 * L'overlay tampons-ouverts est porté par l'appelant : le document
 * interrogé est analysé sur la source DONNÉE (jamais relue au disque) ;
 * les autres fichiers sur leur texte disque (fraîcheur de l'index).
 *
 * Exhaustivité : [references] est EXHAUSTIF sur les racines — le banc
 * [referencesParBalayageComplet] (l'oracle « toutes les sources résolues,
 * même correspondance ») vérifie le rappel = 100 %.
 *
 * @param racines les racines sources du projet.
 * @param indexMots l'index de mots des sources (construction froide partagée).
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param estCoupe point de contrôle d'annulation fine (V-F1 — ADR 0029
 *   phase 1) : consulté à CHAQUE FICHIER du balayage multi-fichiers ; vrai
 *   ⇒ le balayage est coupé par [EpoqueRetiree] — le moteur vient d'être
 *   retiré par un swap de double-tampon, le résultat serait rejoué sur
 *   l'époque courante par l'appelant. Défaut `{ false }` : jamais coupé
 *   (services construits hors moteur).
 */
public class ServiceUsages(
    private val roots: List<Path>,
    private val indexWords: IndexWordsSources,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val isCut: () -> Boolean = { false },
) {

    // ------------------------------------------------------------------ //
    // textDocument/references
    // ------------------------------------------------------------------ //

    /**
     * Les usages du symbole au caret (miroir moteur de
     * `textDocument/references`) : EXHAUSTIF sur les racines du projet,
     * par clé de binding — l'index de mots sert les candidats, le chemin
     * chaud ne traverse JAMAIS l'arborescence.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte Java complet du document (tampon ouvert).
     * @param offset la position du caret.
     * @param inclureDeclaration inclure la DÉCLARATION du symbole dans les
     *   usages rendus (paramètre `includeDeclaration` du protocole LSP).
     * @return les usages triés (chemin, offset) — vide honnête.
     */
    public fun references(
        path: String,
        source: String,
        offset: Int,
        includeDeclaration: Boolean = true,
    ): List<Usage> {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyList()
        val symbol = CollectorSymbol(source, offset)
        ReadAst.traverseResilient(tree, symbol)
        val target = symbol.symbol() ?: return emptyList()
        val all = ArrayList<Usage>()
        val pathCurrent = fileCurrent(path)?.toString() ?: path

        // LOCALE : périmètre de l'unité courante (identité de binding).
        if (target.nature == NatureSymbol.LOCALE) {
            val locale = target.bindingEcj as? LocalVariableBinding ?: return emptyList()
            val collector = CollectorUsages(source, null, locale)
            ReadAst.traverseResilient(tree, collector)
            all.addAll(collector.occurrences.map { Usage(pathCurrent, it.range, it.isDeclaration) })
            return filterDeclaration(all, includeDeclaration)
        }

        val key = target.keyUsages ?: return emptyList()
        val word = wordOf(key)

        // Document courant : la source DONNÉE (overlay tampon ouvert).
        val collectorCurrent = CollectorUsages(source, key, null)
        ReadAst.traverseResilient(tree, collectorCurrent)
        all.addAll(collectorCurrent.occurrences.map { Usage(pathCurrent, it.range, it.isDeclaration) })

        // Autres fichiers : candidats de l'index de mots, texte disque.
        val diskCurrent = fileCurrent(path)
        for (file in indexWords.filesFor(word)) {
            pointOfControl() // V-F1 : coupure fine par fichier balayé
            if (diskCurrent != null && file == diskCurrent) continue // déjà servi (overlay)
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
            val collector = CollectorUsages(text, key, null)
            ReadAst.traverseResilient(treeFile, collector)
            all.addAll(collector.occurrences.map { Usage(file.toString(), it.range, it.isDeclaration) })
        }
        return filterDeclaration(all, includeDeclaration)
    }

    /**
     * Les usages par BALAYAGE COMPLET des racines (l'ORACLE du banc et des
     * tests : toutes les sources résolues, même correspondance par clé) —
     * le rappel de [references] est mesuré CONTRE cette liste. Ce chemin
     * traverse exprès l'arborescence (il n'est JAMAIS sur le chemin chaud).
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert).
     * @param offset la position du caret.
     * @return les usages exhaustifs (même forme que [references]).
     */
    public fun referencesPerScanComplet(path: String, source: String, offset: Int): List<Usage> {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyList()
        val symbol = CollectorSymbol(source, offset)
        ReadAst.traverseResilient(tree, symbol)
        val target = symbol.symbol() ?: return emptyList()
        val diskCurrent = fileCurrent(path)
        val pathCurrent = diskCurrent?.toString() ?: path
        val all = ArrayList<Usage>()

        if (target.nature == NatureSymbol.LOCALE) {
            val locale = target.bindingEcj as? LocalVariableBinding ?: return emptyList()
            val collector = CollectorUsages(source, null, locale)
            ReadAst.traverseResilient(tree, collector)
            all.addAll(collector.occurrences.map { Usage(pathCurrent, it.range, it.isDeclaration) })
            return all
        }
        val key = target.keyUsages ?: return emptyList()

        // Le document courant d'abord (source DONNÉE — overlay).
        run {
            val collector = CollectorUsages(source, key, null)
            ReadAst.traverseResilient(tree, collector)
            all.addAll(collector.occurrences.map { Usage(pathCurrent, it.range, it.isDeclaration) })
        }
        // Puis TOUTES les sources des racines.
        for (file in scanSources()) {
            pointOfControl() // V-F1 : coupure fine par fichier balayé
            if (diskCurrent != null && file == diskCurrent) continue
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
            val collector = CollectorUsages(text, key, null)
            ReadAst.traverseResilient(treeFile, collector)
            all.addAll(collector.occurrences.map { Usage(file.toString(), it.range, it.isDeclaration) })
        }
        return all
    }

    // ------------------------------------------------------------------ //
    // textDocument/documentHighlight
    // ------------------------------------------------------------------ //

    /**
     * Point de contrôle d'annulation fine (V-F1 — ADR 0029 phase 1) : coupe
     * le balayage si l'époque du moteur a été retirée (coût : une lecture
     * volatile par FICHIER — le balayage paie lecture disque + résolution
     * par itération, le contrôle est négligeable).
     */
    private fun pointOfControl() {
        if (isCut()) throw EpochRemoved()
    }

    /**
     * Les surbrillances du document courant (miroir moteur de
     * `textDocument/documentHighlight`) : TOUTES les occurrences du
     * symbole au caret dans le document SEUL — la même correspondance par
     * clé que [references], confinée à l'unité courante.
     *
     * Genres (contrat moteur, traduit en `DocumentHighlightKind` par la
     * couche LSP de N8) : méthode et type → TEXTE ; variable → ECRITURE
     * (déclaration et cible d'affectation) ou LECTURE (le reste).
     *
     * @param chemin le chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return les surbrillances (vide honnête).
     */
    public fun highlights(path: String, source: String, offset: Int): List<Highlight> {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyList()
        // identification du symbole d'abord (le collecteur d'usages a
        // besoin de la clé ou du binding local).
        val identifier = CollectorSymbol(source, offset)
        ReadAst.traverseResilient(tree, identifier)
        val target = identifier.symbol() ?: return emptyList()
        val collector = if (target.nature == NatureSymbol.LOCALE) {
            val locale = target.bindingEcj as? LocalVariableBinding ?: return emptyList()
            CollectorUsages(source, null, locale)
        } else {
            CollectorUsages(source, target.keyUsages ?: return emptyList(), null)
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.occurrences.map { Highlight(it.range, it.kind) }
    }

    // ------------------------------------------------------------------ //
    // Outils internes
    // ------------------------------------------------------------------ //

    /** Le mot-indexable d'une clé (sélecteur, nom de champ, nom simple). */
    private fun wordOf(key: KeyUsages): String = when (key) {
        is KeyUsages.Method -> key.selector
        is KeyUsages.Field -> key.name
        // Le nom composé d'un type membre porte un « $ » (forme binaire
        // ecj) : le mot indexé est le nom SIMPLE, après le « $ ».
        is KeyUsages.Type -> key.fqn.substringAfterLast('.').substringAfterLast('$')
    }

    /** Filtre (ou pas) les déclarations selon le paramètre LSP. */
    private fun filterDeclaration(usages: List<Usage>, include: Boolean): List<Usage> =
        if (include) usages.sortedWith(compareBy({ it.path }, { it.range.startOffset })) else
            usages.filterNot { it.isDeclaration }.sortedWith(compareBy({ it.path }, { it.range.startOffset }))

    /** Le fichier disque d'un chemin logique (null si purement en mémoire). */
    internal fun fileCurrent(path: String): Path? {
        runCatching {
            val direct = Path.of(path)
            if (Files.isRegularFile(direct)) return direct
        }
        for (root in roots) {
            val candidate = root.resolve(path)
            if (Files.isRegularFile(candidate)) return candidate
        }
        return null
    }

    /** L'énumération complète des sources (balayage de l'ORACLE seulement). */
    private fun scanSources(): List<Path> {
        val files = ArrayList<Path>()
        for (root in roots) {
            if (!Files.isDirectory(root)) continue
            try {
                Files.walk(root).use { stream ->
                    stream.filter { it.fileName?.toString()?.endsWith(".java") == true }.forEach { files.add(it) }
                }
            } catch (_: Exception) {
                // Racine illisible écartée.
            }
        }
        return files.sorted()
    }

    /**
     * Collecteur des occurrences d'une clé (ou d'une locale par identité)
     * dans UNE unité résolue : références ET déclarations, avec le genre
     * de surbrillance (écriture = cible d'affectation ou déclaration
     * d'une variable ; lecture = le reste des variables ; texte sinon).
     */
    private class CollectorUsages(
        private val source: String,
        private val key: KeyUsages?,
        private val localeTarget: LocalVariableBinding?,
    ) : ReadAst.VisitorResilient() {

        val occurrences = ArrayList<Occurrence>()

        /** Une occurrence : plage du JETON, drapeau déclaration, genre. */
        data class Occurrence(val range: TextRange, val isDeclaration: Boolean, val kind: KindHighlight)

        /** Les plages des CIBLES d'affectation vues jusqu'ici (écritures). */
        private val targetsAssignment = ArrayList<IntRange>()

        /** Le sélecteur LISIBLE d'un binding : le nom du type pour un CONSTRUCTEUR (le sélecteur brut est `<init>` — mesuré V-D2). */
        private fun selectorOf(b: MethodBinding): String = runCatching {
            if (b.isConstructor()) String(b.declaringClass.compoundName.last()) else String(b.selector)
        }.getOrDefault(String(b.selector))

        /** Vrai ssi la méthode binding correspond à la clé méthode. */
        private fun matches(b: MethodBinding): Boolean {
            val m = key as? KeyUsages.Method ?: return false
            val owner = fqnTopOf(b.declaringClass) ?: return false
            return owner == m.fqnOwner &&
                selectorOf(b) == m.selector &&
                (b.parameters?.size ?: 0) == m.nbParameters
        }

        /** Vrai ssi le champ binding correspond à la clé champ. */
        private fun matches(b: FieldBinding): Boolean {
            val c = key as? KeyUsages.Field ?: return false
            return fqnTopOf(b.declaringClass) == c.fqnOwner && String(b.name) == c.name
        }

        /** Vrai ssi le type binding correspond à la clé type. */
        private fun matches(b: ReferenceBinding): Boolean {
            val t = key as? KeyUsages.Type ?: return false
            return fqnCompletOf(b) == t.fqn
        }

        /** Vrai ssi la locale binding EST la locale cible (identité). */
        private fun matches(b: LocalVariableBinding): Boolean = b === localeTarget

        /** Retient une occurrence de variable (lecture/écriture selon l'affectation). */
        private fun retainVariable(start: Int, end: Int, isDeclaration: Boolean) {
            val token = TextRange(start, end + 1)
            val kind = if (isDeclaration || isTargetAssignment(start, end)) {
                KindHighlight.WRITE
            } else {
                KindHighlight.READ
            }
            occurrences.add(Occurrence(token, isDeclaration, kind))
        }

        /** Retient une occurrence textuelle (méthode ou type). */
        private fun retainText(start: Int, end: Int, isDeclaration: Boolean) {
            occurrences.add(Occurrence(TextRange(start, end + 1), isDeclaration, KindHighlight.TEXT))
        }

        /** Vrai ssi la plage est la cible (membre gauche) d'une affectation. */
        private fun isTargetAssignment(start: Int, end: Int): Boolean =
            targetsAssignment.any { start >= it.first && end <= it.last }

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null }
            if (b is MethodBinding && matches(b)) {
                // La position EXACTE du sélecteur (piège des envois chaînés —
                // un sourceStart d'envoi couvre TOUT le chaînage, voir
                // [ReadAst.rangeSelector]).
                val range = ReadAst.rangeSelector(node, source)
                if (range != null) retainText(range.startOffset, range.endOffset - 1, false)
            }
            return true
        }

        // V-D2 (ADR 0027 (e) — safe delete) : les sites `new X(…)` comptent
        // pour la MÉTHODE constructeur (le binding d'une AllocationExpression
        // EST le MethodBinding du constructeur — son sélecteur est le nom
        // simple du type). Sans ce pont, supprimer un constructeur utilisé
        // passerait la garde des usages.
        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considererInvocation(node.binding, node.type?.sourceStart ?: node.sourceStart, node.type?.sourceEnd ?: node.sourceEnd)
            return true
        }

        // V-D2 : idem pour les allocations QUALIFIÉES (`a.new I()`, classes
        // anonymes `new X() {…}`) — le répartiteur d'ecj route chaque nœud
        // vers SA signature (visiteAllocation ne les voit jamais).
        override fun visit(node: QualifiedAllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considererInvocation(node.binding, node.type?.sourceStart ?: node.sourceStart, node.type?.sourceEnd ?: node.sourceEnd)
            return true
        }

        // V-D2 : les références de méthode `X::m` comptent pour la MÉTHODE
        // visée (getExactMethod — les références NON exactes, surchargées
        // par le type attendu, restent hors correspondance : silence honnête
        // côté usages, la garde safe-delete refuse alors via l'oracle).
        override fun visit(node: ReferenceExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.getExactMethod() } catch (_: Exception) { null }
            val name = try { String(node.selector) } catch (_: Exception) { null }
            if (b is MethodBinding && matches(b) && name != null) {
                val start = node.nameSourceStart
                retainText(start, start + name.length - 1, false)
            }
            return true
        }

        /** Le binding d'un site d'invocation (constructeur ou méthode) contre la clé MÉTHODE. */
        private fun considererInvocation(b: org.eclipse.jdt.internal.compiler.lookup.Binding?, startType: Int, endType: Int) {
            if (b !is MethodBinding || !matches(b)) return
            // Le JETON cherché est le sélecteur LISIBLE (le nom du type pour
            // un constructeur — `<init>` n'existe pas dans le texte source).
            // La LIMITE de plageJeton est EXCLUE (mesuré) : sourceEnd du type
            // est INCLUSIF — +1 pour ne pas couper la dernière lettre du nom.
            val name = selectorOf(b)
            val range = rangeToken(startType, endType + 1, name) ?: return
            retainText(range.startOffset, range.endOffset - 1, false)
        }

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null }
            if (b is MethodBinding && matches(b)) {
                val range = rangeToken(node.sourceStart, node.sourceStart + 120, String(node.selector))
                if (range != null) retainText(range.startOffset, range.endOffset - 1, true)
            }
            return true
        }

        override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null }
            when {
                b is LocalVariableBinding && matches(b) -> retainVariable(node.sourceStart, node.sourceEnd, false)
                b is FieldBinding && matches(b) -> retainVariable(node.sourceStart, node.sourceEnd, false)
                b is ReferenceBinding && matches(b) -> retainText(node.sourceStart, node.sourceEnd, false)
            }
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val positions = try { node.sourcePositions } catch (_: Exception) { null } ?: return true
            val others = try { node.otherBindings } catch (_: Exception) { null }
            // Segment 0 : le récepteur.
            runCatching {
                val b = node.binding
                val p0 = positions.getOrNull(0) ?: return@runCatching
                val start = (p0 ushr 32).toInt()
                val end = p0.toInt()
                when {
                    b is LocalVariableBinding && matches(b) -> retainVariable(start, end, false)
                    b is FieldBinding && matches(b) -> retainVariable(start, end, false)
                    b is ReferenceBinding && matches(b) -> retainText(start, end, false)
                }
            }
            // Segments suivants.
            for (i in 1 until positions.size) {
                val b = others?.getOrNull(i - 1) ?: continue
                runCatching {
                    val p = positions[i]
                    val start = (p ushr 32).toInt()
                    val end = p.toInt()
                    if (b is FieldBinding && matches(b)) retainVariable(start, end, false)
                }
            }
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } as? FieldBinding ?: return true
            if (matches(b)) {
                val name = try { String(node.token) } catch (_: Exception) { null }
                if (name != null) {
                    val range = rangeToken(node.sourceStart, node.sourceEnd, name)
                    if (range != null) retainVariable(range.startOffset, range.endOffset - 1, false)
                }
            }
            return true
        }

        override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } ?: return true
            if (b is LocalVariableBinding && matches(b)) {
                retainVariable(node.sourceStart, node.sourceStart + node.name.size - 1, true)
            }
            return true
        }

        override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } ?: return true
            if (b is FieldBinding && matches(b)) {
                retainVariable(node.sourceStart, node.sourceStart + node.name.size - 1, true)
            }
            return true
        }

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val b = try { node.binding } catch (_: Exception) { null } as? ReferenceBinding ?: return true
            if (matches(b)) retainText(node.sourceStart, node.sourceStart + node.name.size - 1, true)
            return true
        }

        // --- références de type : toutes les variantes ---

        override fun visit(node: org.eclipse.jdt.internal.compiler.ast.SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: org.eclipse.jdt.internal.compiler.ast.SingleTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considererType(node.sourceStart, node.sourceEnd, node.resolvedType)
            return true
        }

        override fun visit(node: org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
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

        /** Enregistre les cibles d'affectation AVANT de visiter leurs références. */
        override fun visit(node: Assignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            try {
                val target = node.lhs
                if (target != null) targetsAssignment.add(target.sourceStart..target.sourceEnd)
            } catch (_: Exception) {
                // Affectation malade : ignorée.
            }
            return true
        }

        // --- écritures composées et incréments (V-E, G-026 — ADR 0028 (b)) ---
        // `x += y`, `x++` et `++x` ÉCRIVENT x : la cible (membre gauche)
        // est enregistrée comme zone d'écriture AVANT la visite de la
        // référence (même contrat que l'affectation simple). Le genre LSP
        // est UNIQUE par plage : l'ÉCRITURE domine (la lecture implicite
        // d'une composée est portée par le data flow, pas par le surlignage).

        /** Cible d'une affectation composée (`+=`, `-=`, …) : une écriture. */
        override fun visitAssignmentComposee(node: CompoundAssignment, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            recordTargetWrite(node.lhs)
            return true
        }

        /** Cible d'un postfixe (`x++`) : une écriture. */
        override fun visitPostfixe(node: PostfixExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            recordTargetWrite(node.lhs)
            return true
        }

        /** Cible d'un préfixe (`++x`) : une écriture. */
        override fun visitPrefix(node: PrefixExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            recordTargetWrite(node.lhs)
            return true
        }

        /** Enregistre la plage du membre gauche d'une écriture (résiliente). */
        private fun recordTargetWrite(target: org.eclipse.jdt.internal.compiler.ast.Expression?) {
            try {
                if (target != null) targetsAssignment.add(target.sourceStart..target.sourceEnd)
            } catch (_: Exception) {
                // Membre gauche malade : ignoré.
            }
        }

        /** Considère une référence de type. */
        private fun considererType(start: Int, end: Int, type: org.eclipse.jdt.internal.compiler.lookup.TypeBinding?) {
            val reference = type as? ReferenceBinding ?: return
            if (matches(reference)) retainText(start, end, false)
        }

        /** Cherche [mot] aux bornes de mots dans `[debut, fin]` du texte. */
        private fun rangeToken(start: Int, limit: Int, word: String): TextRange? {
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

        /** FQN complet d'un type (imbriqués compris). */
        private fun fqnCompletOf(type: ReferenceBinding?): String? = try {
            type?.compoundName?.joinToString(".") { String(it) }
        } catch (_: Exception) {
            null
        }

        /** FQN du type TOP-NIVEAU porteur. */
        private fun fqnTopOf(type: ReferenceBinding?): String? = try {
            var current = type ?: return null
            while (current.enclosingType() != null) current = current.enclosingType()
            current.compoundName?.joinToString(".") { String(it) }
        } catch (_: Exception) {
            null
        }
    }
}
