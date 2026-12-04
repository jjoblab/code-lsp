package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.hierarchy.TargetTypeHierarchy
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Routeur de navigation (étage N4 — cahier fiches 049/060/062/005) : le
 * panneau GO TO du moteur.
 *
 * Discipline des TROIS CHEMINS (fiche 049) — l'ordre est verrouillé et
 * chaque requête rend SON régime, sans fuite :
 *
 *  1. **intra-fichier** : la déclaration visée vit dans l'unité courante
 *     (registre des déclarations de l'arbre — la locale par lien direct
 *     de binding, le champ/la méthode/le type par registre) ;
 *  2. **projet** : le type DÉCLARANT se localise par l'annuaire de noms
 *     (sonde disque des racines), le fichier est lu et résolu, la cible
 *     est la plage du JETON nom dans SA source — le document interrogé
 *     peut ne pas être ouvert : la cible vit sur le DISQUE (l'overlay
 *     tampons-ouverts est porté par l'appelant : l'unité courante est
 *     résolue sur la source DONNÉE, jamais relue au disque) ;
 *  3. **binaire** : le type déclarant vit hors des sources (jar, jrt,
 *     stub intrinsèque) — l'URI `jdt://decompiled/<chemin>.java` et une
 *     plage VIDE `0:0–0:0` : le câble GO TO binaire (fiche 062 : le
 *     client appelle ensuite `decompiledSource(fqcn)`).
 *
 * Une cible PROJET n'atterrit JAMAIS dans le stub décompilé ; une cible
 * BINAIRE n'atterrit jamais dans les sources (fiche 049).
 *
 * Les plages rendues pour l'unité COURANTE sont en coordonnées de la
 * source de l'arbre interrogé — l'appelant (moteur) les remappe vers la
 * source ORIGINALE quand la résolution passait par une source RÉDUITE
 * (SourceFocuser, fiche 062).
 *
 * @param resoudre résout une unité (chemin logique, texte) en arbre
 *   bindé — la même résolution que le reste du moteur.
 * @param localiser localise un FQN (annuaire de noms du moteur).
 * @param sousTypesDeFqn les sous-types DIRECTS d'un FQN (balayage des
 *   racines — le service de hiérarchies N7).
 * @param cibleChampSynthetique résout la cible XML d'un champ d'une classe
 *   light (V-B2 — `R.layout.x` → le fichier déclarant + la plage du jeton) ;
 *   null = aucun champ synthétique sur ce moteur.
 */
public class ServiceNavigation(
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val locate: (String) -> EnvironmentNames.Location?,
    private val subTypesOfFqn: (String) -> List<TargetTypeHierarchy>,
    private val targetFieldSynthetic: ((fqcnDeclaring: String, field: String) -> jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic?)? = null,
) {

    // ------------------------------------------------------------------ //
    // GO TO definition
    // ------------------------------------------------------------------ //

    /**
     * Définition de la référence au caret (fiche 049) : la cible de GO TO
     * — exactement UNE cible par requête (1 cible exactement — le binding
     * départage les homonymes par l'arité).
     *
     * @param chemin le chemin logique du document interrogé.
     * @param arbre l'arbre RÉSOLU du document (source de l'arbre : [sourceArbre]).
     * @param sourceArbre le texte dans le système de l'arbre.
     * @param position la position interrogée (dans le système de l'arbre).
     * @return la liste des cibles (vide honnête — jamais d'exception, la
     *   fiche 049 exige « résultat NON NULL avec une liste VIDE »).
     */
    public fun definition(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        position: Int,
    ): List<TargetNavigation> {
        val symbol = symbolEn(tree, sourceTree, position) ?: return emptyList()
        return when (symbol.nature) {
            NatureSymbol.LOCALE -> {
                val locale = symbol.bindingEcj as? LocalVariableBinding ?: return emptyList()
                targetLocale(path, locale)
            }
            NatureSymbol.METHOD -> targetMethod(path, tree, sourceTree, symbol)
            NatureSymbol.FIELD -> targetField(path, tree, sourceTree, symbol)
            NatureSymbol.TYPE -> targetType(path, tree, sourceTree, symbol.fqnTypeOfSymbol ?: return emptyList())
        }
    }

    // ------------------------------------------------------------------ //
    // GO TO typeDefinition
    // ------------------------------------------------------------------ //

    /**
     * Définition du TYPE du symbole au caret (fiche 062) : la variable
     * locale vise la déclaration de SON type ; la référence de type se
     * vise elle-même ; le type BINAIRE rend l'URI synthétique
     * `jdt://decompiled/<chemin>.java` à plage VIDE ; le type de base
     * (`int`) rend une liste VIDE — « un type de base n'a pas de
     * déclaration ».
     *
     * @param chemin le chemin logique du document interrogé.
     * @param arbre l'arbre résolu du document.
     * @param sourceArbre le texte dans le système de l'arbre.
     * @param position la position interrogée.
     * @return les cibles (0 ou 1 — exactement 1 pour un type résolvable).
     */
    public fun typeDefinition(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        position: Int,
    ): List<TargetNavigation> {
        val symbol = symbolEn(tree, sourceTree, position) ?: return emptyList()
        val fqnType = symbol.fqnTypeOfSymbol ?: return emptyList()
        return targetType(path, tree, sourceTree, fqnType)
    }

    // ------------------------------------------------------------------ //
    // GO TO implementation
    // ------------------------------------------------------------------ //

    /**
     * Implémentations du type au caret (fiche 060) : les héritiers et
     * implémenteurs DIRECTS du type en contexte — balayage inter-fichiers
     * des racines sources (délégué au service de hiérarchies N7), y
     * compris une sous-classe IMBRIQUÉE du même fichier.
     *
     * Convention de contexte (fiche 060) : un caret SANS référence de type
     * (champ, corps vide) retombe sur la classe ENGLOBANTE.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param arbre l'arbre résolu du document.
     * @param sourceArbre le texte dans le système de l'arbre.
     * @param position la position interrogée.
     * @return les cibles (une par héritier direct, sur le NOM de classe).
     */
    public fun implementation(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        position: Int,
    ): List<TargetNavigation> {
        if (tree == null) return emptyList()
        val typeEnContext = typeAuCaretOrEnglobant(tree, sourceTree, position) ?: return emptyList()
        val fqn = fqnCompletOf(typeEnContext) ?: return emptyList()
        return subTypesOfFqn(fqn).map { subType ->
            TargetNavigation(
                kind = KindTarget.SOURCE_PROJECT,
                path = subType.path,
                uri = "file://${subType.path}",
                range = subType.rangeName,
                nameSimple = subType.nameSimple,
            )
        }
    }

    // ------------------------------------------------------------------ //
    // GO TO superDefinition
    // ------------------------------------------------------------------ //

    /**
     * Super au caret (fiches 049/060) : le membre OUTREPASSÉ dans le
     * supertype (libellé « nom  ·  ClasseDéclarante »), sinon les
     * supertypes DIRECTS du type en contexte (libellé « Nom  ·  paquet »)
     * — un supertype BINAIRE ne rend AUCUNE cible source (règle D3).
     *
     * @param chemin le chemin logique du document interrogé.
     * @param arbre l'arbre résolu du document.
     * @param sourceArbre le texte dans le système de l'arbre.
     * @param position la position interrogée.
     * @return les cibles internes (chemin + plage + libellé picker).
     */
    public fun superDefinition(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        position: Int,
    ): List<TargetSuper> {
        if (tree == null) return emptyList()
        // 1. Une méthode au caret (déclaration englobante ou envoi) : la
        //    méthode OUTREPASSÉE au-dessus du déclarant.
        val method = methodAuCaret(tree, position)
        if (method != null) {
            val target = superMethodOf(method)
            if (target != null) return listOf(target)
        }
        // 2. Retombée : les supertypes DIRECTS du type en contexte.
        val typeEnContext = typeAuCaretOrEnglobant(tree, sourceTree, position) ?: return emptyList()
        return supertypesDirectsOf(typeEnContext)
    }

    // ------------------------------------------------------------------ //
    // Sonde fqcnAt (fiche 005 — câble du repli binaire)
    // ------------------------------------------------------------------ //

    /**
     * FQN au caret (fiche 005 : `fqcnAt`) : la sonde du fallback « GO TO
     * definition / typeDefinition sur cible binaire » côté serveur LSP.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param arbre l'arbre résolu du document.
     * @param sourceArbre le texte dans le système de l'arbre.
     * @param position la position interrogée.
     * @param cibleType `targetType` du cahier : faux → la classe
     *   DÉCLARANTE du symbole (definition — pour une référence de type,
     *   la classe déclarante EST le type lui-même) ; vrai → le TYPE du
     *   symbole (typeDefinition — le type déclaré d'une variable).
     * @return le FQN, ou null (caret sans binding, type de base).
     */
    public fun fqcnAt(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        position: Int,
        targetType: Boolean,
    ): String? {
        val symbol = symbolEn(tree, sourceTree, position) ?: return null
        return if (targetType) {
            symbol.fqnTypeOfSymbol
        } else {
            symbol.fqnOwner ?: symbol.fqnTypeOfSymbol
        }
    }

    // ------------------------------------------------------------------ //
    // Routage des cibles — les trois chemins
    // ------------------------------------------------------------------ //

    /** Cible d'une LOCALE : lien direct du binding vers sa déclaration. */
    private fun targetLocale(path: String, locale: LocalVariableBinding): List<TargetNavigation> {
        val declaration = try { locale.declaration } catch (_: Exception) { null } ?: return emptyList()
        val name = try { String(declaration.name) } catch (_: Exception) { null } ?: return emptyList()
        return listOf(
            TargetNavigation(
                kind = KindTarget.SOURCE_CURRENT,
                path = Path.of(path),
                uri = "file://$path",
                range = TextRange(declaration.sourceStart, declaration.sourceStart + name.length),
                nameSimple = name,
            ),
        )
    }

    /** Cible d'une MÉTHODE : registre intra-unité, puis projet, puis binaire. */
    private fun targetMethod(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        symbol: SymbolAuCaret,
    ): List<TargetNavigation> {
        val binding = symbol.bindingEcj as? MethodBinding ?: return emptyList()
        val selector = try { String(binding.selector) } catch (_: Exception) { null } ?: return emptyList()
        val arity = try { binding.parameters?.size ?: 0 } catch (_: Exception) { 0 }

        // 1. Intra-unité : la déclaration vit dans l'arbre courant.
        if (tree != null) {
            val registry = RegistryUnit()
            ReadAst.traverseResilient(tree, registry)
            val declaration = registry.methods[binding]
                ?: binding.original()?.let { registry.methods[it] }
            if (declaration != null) {
                val range = rangeNameMethod(declaration, sourceTree) ?: return emptyList()
                return listOf(
                    TargetNavigation(KindTarget.SOURCE_CURRENT, Path.of(path), "file://$path", range, selector),
                )
            }
        }

        // 2. Projet / 3. binaire : par le type déclarant TOP-NIVEAU.
        val key = symbol.keyUsages as? KeyUsages.Method ?: return emptyList()
        return targetSinceFqnOwner(path, key.fqnOwner, selector) { file, text, treeFile ->
            val declaration = findMethod(treeFile, selector, arity) ?: return@targetSinceFqnOwner null
            rangeNameMethod(declaration, text)
        }
    }

    /** Cible d'un CHAMP : registre intra-unité, puis projet, puis binaire. */
    private fun targetField(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        symbol: SymbolAuCaret,
    ): List<TargetNavigation> {
        val binding = symbol.bindingEcj as? FieldBinding ?: return emptyList()
        val name = try { String(binding.name) } catch (_: Exception) { null } ?: return emptyList()

        // 1. Intra-unité.
        if (tree != null) {
            val registry = RegistryUnit()
            ReadAst.traverseResilient(tree, registry)
            val declaration = registry.fields[binding]
            if (declaration != null) {
                return listOf(
                    TargetNavigation(
                        KindTarget.SOURCE_CURRENT, Path.of(path), "file://$path",
                        TextRange(declaration.sourceStart, declaration.sourceStart + name.length), name,
                    ),
                )
            }
        }

        // 1b. Champ d'une classe LIGHT (V-B2) : `R.layout.x` vise le XML
        // déclarant — la cible EXACTE du référentiel, avant tout repli
        // projet/binaire (le déclarant synthétique n'a pas de source).
        // Le FQCN déclarant est pris en forme BINAIRE (constantPoolName —
        // `ns.R$layout`) : la clé d'usages remonte au type TOP (l'imbriquée
        // y serait perdue).
        val key = symbol.keyUsages as? KeyUsages.Field
        targetFieldSynthetic?.let { resolve ->
            val fqnDeclaring = runCatching {
                binding.declaringClass?.constantPoolName()?.let { name -> String(name).replace('/', '.') }
            }.getOrNull() ?: key?.fqnOwner
            if (fqnDeclaring != null) {
                val target = runCatching { resolve(fqnDeclaring, name) }.getOrNull()
                if (target != null) {
                    return listOf(
                        TargetNavigation(
                            kind = KindTarget.SOURCE_PROJECT,
                            path = target.file,
                            uri = "file://${target.file}",
                            range = TextRange(target.offset, target.offset + target.length),
                            nameSimple = name,
                        ),
                    )
                }
            }
        }

        // 2. Projet / 3. binaire.
        if (key == null) return emptyList()
        return targetSinceFqnOwner(path, key.fqnOwner, name) { file, text, treeFile ->
            val declaration = findField(treeFile, name) ?: return@targetSinceFqnOwner null
            TextRange(declaration.sourceStart, declaration.sourceStart + name.length)
        }
    }

    /** Cible d'un TYPE (definition sur référence, typeDefinition) : registre, projet, binaire. */
    private fun targetType(
        path: String,
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        fqnType: String,
    ): List<TargetNavigation> {
        // Le nom composé d'un type membre porte un « $ » (forme binaire
        // ecj) : le nom SIMPLE est le dernier segment APRÈS le « $ ».
        val nameSimple = fqnType.substringAfterLast('.').substringAfterLast('$')
        val fqnTop = fqnTypeBeforeNested(fqnType)

        // 1. Intra-unité : le type (même IMBRIQUÉ) est déclaré dans l'arbre.
        if (tree != null) {
            val registry = RegistryUnit()
            ReadAst.traverseResilient(tree, registry)
            for ((binding, declaration) in registry.types) {
                if (fqnCompletOf(binding) == fqnType) {
                    val range = rangeNameType(declaration, sourceTree) ?: return emptyList()
                    return listOf(
                        TargetNavigation(KindTarget.SOURCE_CURRENT, Path.of(path), "file://$path", range, nameSimple),
                    )
                }
            }
        }

        // 2. Projet : fichier du type TOP-NIVEAU, déclaration cherchée au
        //    nom simple (la traversée couvre les types imbriqués).
        return targetSinceFqnOwner(path, fqnTop, nameSimple) { file, text, treeFile ->
            val declaration = findType(treeFile, nameSimple) ?: return@targetSinceFqnOwner null
            rangeNameType(declaration, text)
        }
    }

    /**
     * Chemins 2 et 3 du routeur : localise le FQN du type porteur — une
     * SOURCE rend la cible projet (plage fournie par le chercheur), un
     * BINAIRE rend l'URI `jdt://decompiled/` à plage VIDE.
     */
    private inline fun targetSinceFqnOwner(
        path: String,
        fqnOwner: String,
        nameSimple: String,
        findRange: (file: Path, text: String, tree: CompilationUnitDeclaration?) -> TextRange?,
    ): List<TargetNavigation> {
        val location = runCatching { locate(fqnOwner) }.getOrNull()
        return when (location) {
            is EnvironmentNames.Location.Source -> {
                val file = location.file
                val text = try {
                    file.readText()
                } catch (_: Exception) {
                    return emptyList()
                }
                val tree = runCatching { resolve(file.toString(), text) }.getOrNull()
                val range = findRange(file, text, tree) ?: return emptyList()
                listOf(
                    TargetNavigation(KindTarget.SOURCE_PROJECT, file, "file://$file", range, nameSimple),
                )
            }
            EnvironmentNames.Location.Jar,
            EnvironmentNames.Location.Jrt,
            EnvironmentNames.Location.Stub,
            -> listOf(
                TargetNavigation(
                    kind = KindTarget.BINARY_DECOMPILE,
                    path = null,
                    uri = uriDecompilee(fqnOwner),
                    range = TextRange(0, 0),
                    nameSimple = nameSimple,
                ),
            )
            else -> emptyList()
        }
    }

    /** L'URI synthétique d'un binaire décompilé (fiche 062 : forme exacte). */
    private fun uriDecompilee(fqcn: String): String = "jdt://decompiled/${fqcn.replace('.', '/')}.java"

    // ------------------------------------------------------------------ //
    // Super — méthode outrépassée et supertypes directs
    // ------------------------------------------------------------------ //

    /** La méthode au caret : l'envoi le plus profond, ou la déclaration englobante (bornes COMPLÈTES). */
    private fun methodAuCaret(tree: CompilationUnitDeclaration, position: Int): MethodBinding? {
        val collector = object : ReadAst.VisitorResilient() {
            var sending: MethodBinding? = null
            private var tailleSending = Int.MAX_VALUE
            var declaration: MethodBinding? = null
            private var tailleDeclaration = Int.MAX_VALUE

            override fun visitSending(node: org.eclipse.jdt.internal.compiler.ast.MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                if (position in node.sourceStart..node.sourceEnd && node.sourceEnd - node.sourceStart < tailleSending) {
                    sending = try { node.binding } catch (_: Exception) { null }
                    tailleSending = node.sourceEnd - node.sourceStart
                }
                return true
            }

            override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                // Bornes COMPLÈTES : les « sourceStart/End » d'une déclaration
                // ne couvrent que la tête sans modificateurs (convention ecj) —
                // le caret « dans la méthode » (fiche 049) doit la trouver.
                val start = try { node.declarationSourceStart } catch (_: Exception) { node.sourceStart }
                val end = try { node.declarationSourceEnd } catch (_: Exception) { node.sourceEnd }
                if (position in start..end && end - start < tailleDeclaration) {
                    declaration = try { node.binding } catch (_: Exception) { null }
                    tailleDeclaration = end - start
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.sending ?: collector.declaration
    }

    /**
     * La méthode OUTREPASSÉE au-dessus du déclarant de [methode] : remonte
     * la chaîne des supertypes (superclasse d'abord, interfaces ensuite),
     * la première DÉCLARATION SOURCE du même sélecteur et de la même arité
     * gagne — un maillon BINAIRE est franchi sans cible (règle D3).
     */
    private fun superMethodOf(method: MethodBinding): TargetSuper? {
        val selector = try { String(method.selector) } catch (_: Exception) { null } ?: return null
        val arity = try { method.parameters?.size ?: 0 } catch (_: Exception) { 0 }
        val declaring = try { method.declaringClass } catch (_: Exception) { null } ?: return null
        var current: ReferenceBinding? = declaring
        val dejaVus = HashSet<String>()
        while (current != null) {
            val fqnCurrent = fqnCompletOf(current) ?: break
            if (!dejaVus.add(fqnCurrent)) break
            val supertypes = ArrayList<ReferenceBinding>()
            runCatching {
                current.superclass()?.let { supertypes.add(it) }
                (current.superInterfaces() ?: emptyArray()).forEach { supertypes.add(it) }
            }
            for (superType in supertypes) {
                val fqnSuper = fqnCompletOf(superType) ?: continue
                val location = runCatching { locate(fqnTypeBeforeNested(fqnSuper)) }.getOrNull()
                val file = (location as? EnvironmentNames.Location.Source)?.file ?: continue
                val text = try {
                    file.readText()
                } catch (_: Exception) {
                    continue
                }
                val tree = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
                val declaration = findMethod(tree, selector, arity) ?: continue
                val range = rangeNameMethod(declaration, text) ?: continue
                val container = fqnSuper.substringAfterLast('.').substringAfterLast('$')
                return TargetSuper(selector, container, file, range)
            }
            current = supertypes.firstOrNull()
        }
        return null
    }

    /** Les supertypes DIRECTS SOURCE du type en contexte (binaire écarté). */
    private fun supertypesDirectsOf(type: ReferenceBinding): List<TargetSuper> {
        val result = ArrayList<TargetSuper>()
        val supertypes = ArrayList<ReferenceBinding>()
        runCatching {
            type.superclass()?.let { supertypes.add(it) }
            (type.superInterfaces() ?: emptyArray()).forEach { supertypes.add(it) }
        }
        for (superType in supertypes) {
            val fqnSuper = fqnCompletOf(superType) ?: continue
            val location = runCatching { locate(fqnTypeBeforeNested(fqnSuper)) }.getOrNull()
            val file = (location as? EnvironmentNames.Location.Source)?.file ?: continue
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val tree = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
            val nameSimple = fqnSuper.substringAfterLast('.').substringAfterLast('$')
            val declaration = findType(tree, nameSimple) ?: continue
            val range = rangeNameType(declaration, text) ?: continue
            val pkg = fqnSuper.replace('$', '.').substringBeforeLast('.', "")
            result.add(TargetSuper(nameSimple, pkg, file, range))
        }
        return result
    }

    // ------------------------------------------------------------------ //
    // Type en contexte (fiche 060 : référence au caret, sinon englobant)
    // ------------------------------------------------------------------ //

    /** Le type au caret : la référence visée, sinon la classe ENGLOBANTE. */
    private fun typeAuCaretOrEnglobant(
        tree: CompilationUnitDeclaration,
        sourceTree: String,
        position: Int,
    ): ReferenceBinding? {
        val symbol = symbolEn(tree, sourceTree, position)
        if (symbol?.nature == NatureSymbol.TYPE) {
            (symbol.bindingEcj as? ReferenceBinding)?.let { return it }
        }
        // Retombée : la déclaration de type la plus PROFONDE contenant le
        // caret — sur ses bornes COMPLÈTES (les « sourceStart/End » d'une
        // déclaration de type ne couvrent que le NOM, convention ecj).
        val collector = object : ReadAst.VisitorResilient() {
            var englobante: TypeDeclaration? = null
            private var taille = Int.MAX_VALUE

            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                val start = try { node.declarationSourceStart } catch (_: Exception) { node.sourceStart }
                val end = try { node.declarationSourceEnd } catch (_: Exception) { node.sourceEnd }
                if (position in start..end && end - start < taille) {
                    englobante = node
                    taille = end - start
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return try {
            collector.englobante?.binding as? ReferenceBinding
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ //
    // Recherches de déclarations dans une unité résolue
    // ------------------------------------------------------------------ //

    /** Le symbole au caret (collecteur segment-précis). */
    private fun symbolEn(
        tree: CompilationUnitDeclaration?,
        sourceTree: String,
        position: Int,
    ): SymbolAuCaret? {
        if (tree == null) return null
        val collector = CollectorSymbol(sourceTree, position)
        ReadAst.traverseResilient(tree, collector)
        return collector.symbol()
    }

    /** Déclaration de méthode par sélecteur + arité (traversée imbriqués comprise). */
    private fun findMethod(
        tree: CompilationUnitDeclaration?,
        selector: String,
        arity: Int,
    ): MethodDeclaration? {
        if (tree == null) return null
        val collector = object : ReadAst.VisitorResilient() {
            var found: MethodDeclaration? = null
            override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                // NB : ecj rend « arguments » NULL pour une méthode sans
                // paramètre (jamais un tableau vide) — l'arité 0 doit passer.
                if (found == null && String(node.selector) == selector && (node.arguments?.size ?: 0) == arity) {
                    found = node
                }
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.found
    }

    /** Déclaration de champ par nom (traversée imbriqués comprise). */
    private fun findField(tree: CompilationUnitDeclaration?, name: String): FieldDeclaration? {
        if (tree == null) return null
        val collector = object : ReadAst.VisitorResilient() {
            var found: FieldDeclaration? = null
            override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
                if (found == null && String(node.name) == name) found = node
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.found
    }

    /** Déclaration de type par nom simple (traversée imbriqués comprise). */
    private fun findType(tree: CompilationUnitDeclaration?, nameSimple: String): TypeDeclaration? {
        if (tree == null) return null
        val collector = object : ReadAst.VisitorResilient() {
            var found: TypeDeclaration? = null
            override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                if (found == null && String(node.name) == nameSimple) found = node
                return true
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return collector.found
    }

    // ------------------------------------------------------------------ //
    // Plages des JETONS déclarés (balayage de tête — convention N3/N7)
    // ------------------------------------------------------------------ //

    /** Plage du sélecteur d'une déclaration de méthode. */
    private fun rangeNameMethod(declaration: MethodDeclaration, text: String): TextRange? {
        val selector = String(declaration.selector)
        return rangeToken(declaration.sourceStart, declaration.sourceStart + 120, text, selector)
    }

    /** Plage du nom déclaré d'un type (les modificateurs précèdent le nom). */
    private fun rangeNameType(declaration: TypeDeclaration, text: String): TextRange? {
        val name = String(declaration.name)
        return rangeToken(declaration.sourceStart, declaration.sourceStart + 200, text, name)
    }

    /** Cherche [mot] aux bornes de mots dans la tête [debut, limite) du texte. */
    private fun rangeToken(start: Int, limit: Int, text: String, word: String): TextRange? {
        val bound = limit.coerceAtMost(text.length)
        if (start >= bound) return null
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

    // ------------------------------------------------------------------ //
    // Extraction de FQN (défensive)
    // ------------------------------------------------------------------ //

    /** FQN complet d'un binding de type (imbriqués compris). */
    private fun fqnCompletOf(type: ReferenceBinding?): String? = try {
        type?.compoundName?.joinToString(".") { String(it) }
    } catch (_: Exception) {
        null
    }

    /** Le FQN tronqué au type TOP-NIVEAU (`demo.Outer$Inner` → `demo.Outer`). */
    private fun fqnTypeBeforeNested(fqn: String): String {
        // Un segment n'est imbriqué que si le fichier du FQN tronqué existe
        // — on essaie depuis la droite (le paquet seul n'est jamais un type).
        // Le « $ » des types membres est normalisé en point au préalable.
        val segments = fqn.replace('$', '.').split('.')
        for (cut in segments.size - 1 downTo 2) {
            val candidate = segments.subList(0, cut).joinToString(".")
            val location = runCatching { locate(candidate) }.getOrNull()
            if (location is EnvironmentNames.Location.Source) return candidate
        }
        return fqn
    }
}
