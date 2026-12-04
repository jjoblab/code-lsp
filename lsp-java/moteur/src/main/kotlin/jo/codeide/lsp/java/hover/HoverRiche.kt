package jo.codeide.lsp.java.hover

import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.internal.ReadAst.VisitorResilient
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.LambdaExpression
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
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding

/**
 * Le survol RICHE servi au caret (étage N3 — cahier fiche 021, lot S2-a) :
 * la signature du symbole PLUS la documentation de sa déclaration, en deux
 * champs STRUCTURÉS (le client rend le markdown comme il l'entend).
 *
 * La documentation NULL (aucune javadoc) est distincte d'une documentation
 * vide — contrat explicite de la fiche : un symbole binaire (classpath, jrt)
 * ou une déclaration sans javadoc sert `documentation = null`, signature
 * seule.
 *
 * @property signature la signature lisible du symbole au caret (p. ex.
 *   `int somme(int, int)`, `int total`, `demo.Main`), jamais vide quand le
 *   survol est servi.
 * @property documentation la javadoc de la déclaration convertie en
 *   markdown ([NettoyeurJavadocMarkdown]), ou null — périmètre « honnête » :
 *   seules les déclarations de la MÊME unité de compilation apportent leur
 *   javadoc.
 */
public data class HoverRiche(
    public val signature: String,
    public val documentation: String?,
    /**
     * L'origine lisible de la déclaration (chantier D — 14/11/2026) :
     * le segment final du chemin du fichier DÉCLARANT quand il diffère
     * du document courant (`Main.java` pour un symbole d'un autre
     * fichier source, `Activity.java` pour une source attachée du SDK).
     * Null pour le document courant ou une classe sans fichier (le
     * hover n'invente jamais d'origine — miroir du chantier L Kotlin).
     */
    public val origine: String? = null,
    /**
     * Le FQCN du type BINAIRE survolé (chantier H — 14/11/2026) : le
     * hover d'un symbole du classpath porte le Command « Afficher la
     * source décompilée » (executeCommand codeide.decompiledSource — la
     * MÊME source que l'extension decompiledSource, fiche 054). Null
     * pour un symbole du projet (la définition LSP suffit — pas de
     * source à décompiler).
     */
    public val fqcnBinary: String? = null,
    /**
     * Le MODULE du document survolé (P3 — 15/11/2026) : quand le même
     * FQCN vit dans plusieurs classpaths (une plateforme par module),
     * la source décompilée doit venir du moteur DU module — pas du
     * moteur défaut. Le serveur remplit ce champ (il connaît le chemin
     * du document, le survol ne le connaît pas) ; le lien hover et la
     * commande l'emportent. Null pour le module défaut.
     */
    public val module: String? = null,
)

/**
 * Service du survol riche (étage N3 — cahier fiches 021 et 020 partie
 * hover) : trouve le nœud le plus profond couvrant le caret, construit sa
 * signature, et retrouve la javadoc de sa DÉCLARATION via le registre des
 * déclarations de l'unité.
 *
 * Le registre rend l'ordre du fichier INDIFFÉRENT (fiche 021) : une
 * référence vue AVANT ou APRÈS sa déclaration la retrouve également — le
 * balayage de l'arbre est complet, pas séquentiel au texte.
 *
 * Le périmètre HISTORIQUE de la documentation était la MÊME unité (les
 * symboles binaires ne portaient jamais de javadoc — périmètre « honnête »,
 * R5). Chantier A (14/11/2026) : le périmètre s'ÉTEND aux SOURCES
 * ATTACHÉES du classpath (dossier `sources/android-<api>` du SDK, `src.zip`
 * du JDK) — la javadoc d'`android.app.Activity` ou de `java.lang.String`
 * est lue dans les sources réelles, JAMAIS fabriquée (R5 tenu : pas de
 * sources posées ⇒ documentation null, exactement comme avant).
 */
public object ServiceHoverRiche {

    /**
     * Sert le survol riche au caret.
     *
     * @param arbre l'arbre RÉSOLU (bindings vivants).
     * @param source le texte source dans le système de l'arbre.
     * @param offset la position interrogée.
     * @param sourcesAttachees les sources attachées du classpath (null =
     *   périmètre historique unité-seule, miroir du contrat d'avant le
     *   chantier A).
     * @return le survol (signature + documentation), ou null si aucun nœud
     *   résolu ne couvre l'offset.
     */
    public fun hover(
        tree: CompilationUnitDeclaration?,
        source: String,
        offset: Int,
        sourcesAttachees: jo.codeide.lsp.java.classpath.SourcesAttachees? = null,
    ): HoverRiche? {
        if (tree == null) return null
        val registry = RegistryDeclarations()
        ReadAst.traverseResilient(tree, registry)
        val collector = CollectorHover(source, offset, registry, sourcesAttachees)
        ReadAst.traverseResilient(tree, collector)
        return collector.best
    }

    /**
     * Signature lisible d'une méthode : `retour selecteur(T1, T2)` — les
     * types au nom long (lisible), la signature du cahier 020 se contente
     * d'y retrouver le nom et les types.
     */
    internal fun signatureMethod(binding: MethodBinding): String? {
        val result = ReadAst.readable(binding.returnType) ?: return null
        val params = (binding.parameters ?: emptyArray()).joinToString(", ") { ReadAst.readable(it) ?: "?" }
        return "$result ${String(binding.selector)}($params)"
    }

    /**
     * Javadoc d'une déclaration : le texte brut du commentaire qui précède
     * ou commence la déclaration, nettoyé en markdown.
     *
     * Convention ecj vérifiée : `declarationSourceStart` INCLUT la javadoc
     * quand il y en a une (le marqueur d'ouverture commence exactement à
     * cet offset). Le repli balaye vers l'arrière — un espace blanc puis la
     * fermeture du commentaire signalent une javadoc adjacente.
     *
     * @param source le texte source de l'unité.
     * @param declarationSourceStart le début de plage de la déclaration.
     * @return la documentation markdown, ou null (pas de javadoc).
     */
    internal fun javadocOf(source: String, declarationSourceStart: Int): String? {
        if (declarationSourceStart < 0 || declarationSourceStart >= source.length) return null
        // Convention ecj vérifiée : declarationSourceStart INCLUT la javadoc
        // quand il y en a une — le marqueur d'ouverture (slash + deux
        // étoiles) commence exactement à cet offset.
        if (declarationSourceStart + 3 <= source.length &&
            source[declarationSourceStart] == '/' &&
            source[declarationSourceStart + 1] == '*' &&
            source[declarationSourceStart + 2] == '*'
        ) {
            var i = declarationSourceStart + 3
            while (i < source.length - 1) {
                if (source[i] == '*' && source[i + 1] == '/') {
                    return CleanerJavadocMarkdown.nettoyer(source.substring(declarationSourceStart, i + 2))
                }
                i++
            }
            return null
        }
        // Repli : la javadoc précède immédiatement la déclaration (plage
        // écj ne l'incluant pas) — blancs franchis vers l'arrière.
        var i = declarationSourceStart
        while (i > 0 && source[i - 1].isWhitespace()) i--
        if (i >= 2 && source[i - 2] == '*' && source[i - 1] == '/') {
            val opening = source.lastIndexOf("/*", i - 2)
            if (opening >= 0 && source.regionMatches(opening + 1, "**", 0, 2)) {
                return CleanerJavadocMarkdown.nettoyer(source.substring(opening, i))
            }
        }
        return null
    }

    /** Priorités de profondeur : le nœud le plus « serré » gagne le caret. */
    private const val PRIORITY_TYPE = 1
    private const val PRIORITY_DECLARATION = 2
    private const val PRIORITY_CALL = 3
    private const val PRIORITY_REFERENCE = 4

    /**
     * Registre des déclarations de l'unité : binding → déclaration — la
     * javadoc d'une RÉFÉRENCE vit sur sa déclaration, où qu'elle soit dans
     * le fichier (fiche 021 : référence avant ou après déclaration).
     */
    private class RegistryDeclarations : VisitorResilient() {
        val fields = HashMap<org.eclipse.jdt.internal.compiler.lookup.FieldBinding, FieldDeclaration>()
        val methods = HashMap<org.eclipse.jdt.internal.compiler.lookup.MethodBinding, MethodDeclaration>()
        val types = HashMap<org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding, TypeDeclaration>()

        override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            node.binding?.let { fields[it] = node }
            return true
        }

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            node.binding?.let { methods[it] = node }
            return true
        }

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            node.binding?.let { types[it] = node }
            return true
        }
    }

    /** Collecteur du meilleur candidat de survol riche au caret. */
    private class CollectorHover(
        private val source: String,
        private val offset: Int,
        private val registry: RegistryDeclarations,
        private val sourcesAttachees: jo.codeide.lsp.java.classpath.SourcesAttachees? = null,
    ) : VisitorResilient() {
        var best: HoverRiche? = null
        private var priorityBest = -1

        override fun visitReferenceSimple(node: SingleNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, candidateReference(String(node.token), node.binding), PRIORITY_REFERENCE)
            return true
        }

        override fun visitReferenceType(node: org.eclipse.jdt.internal.compiler.ast.TypeReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            // Chantier A : la référence de TYPE (extends, implements, types
            // des déclarations) — le binding résolu rend la signature du
            // type ET sa javadoc de sources attachées. Chantier D : la
            // signature est le FQCN (le nom long du binding — une
            // référence `Activity` survolée rend `android.app.Activity`,
            // miroir IntelliJ).
            val name = node.getLastToken()?.let(::String) ?: return true
            val binding = try { node.resolvedType } catch (_: Throwable) { null }
            val candidate = (binding as? org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding)?.let {
                HoverRiche(
                    nameLongOf(it) ?: ReadAst.readable(it) ?: return true,
                    javadocSourcesAttachees(it),
                    origineSourcesAttachees(it),
                    fqcnOf(it),
                )
            }
            considerer(node.sourceStart, node.sourceEnd, candidate, PRIORITY_REFERENCE)
            return true
        }

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val lastFragment = node.tokens?.lastOrNull()?.let(::String) ?: ""
            considerer(node.sourceStart, node.sourceEnd, candidateReference(lastFragment, node.binding), PRIORITY_REFERENCE)
            return true
        }

        override fun visitReferenceField(node: FieldReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            considerer(node.sourceStart, node.sourceEnd, candidateReference(String(node.token), node.binding), PRIORITY_REFERENCE)
            return true
        }

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val binding = node.binding as? MethodBinding
            val signature = binding?.let { signatureMethod(it) } ?: ReadAst.readable(node.resolvedType)
            val documentation = binding?.let { documentationOfMethod(it) }
            val origine = binding?.let { origineMethodBinary(it) }
            // Chantier H : le FQCN du déclarant binaire (le hover porte
            // le Command « source décompilée »).
            val fqcnBinary = binding?.declaringClass?.let { fqcnOf(it) }
            considerer(
                node.sourceStart,
                node.sourceEnd,
                signature?.let { HoverRiche(it, documentation, origine, fqcnBinary) },
                PRIORITY_CALL,
            )
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val binding = node.binding as? MethodBinding
            val signature = if (binding != null && binding.isConstructor()) {
                val params = (binding.parameters ?: emptyArray()).joinToString(", ") { ReadAst.readable(it) ?: "?" }
                "${ReadAst.readable(binding.declaringClass) ?: "?"}($params)"
            } else {
                ReadAst.readable(node.resolvedType)
            }
            val documentation = binding?.let { documentationOfMethod(it) }
            considerer(node.sourceStart, node.sourceEnd, signature?.let { HoverRiche(it, documentation) }, PRIORITY_CALL)
            return true
        }

        override fun visitMethod(node: MethodDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            val signature = node.binding?.let { signatureMethod(it) } ?: run {
                val params = (node.arguments ?: emptyArray()).joinToString(", ") { ReadAst.readable(it.type?.resolvedType) ?: "?" }
                "${ReadAst.readable(node.returnType?.resolvedType) ?: "?"} ${String(node.selector)}($params)"
            }
            considerer(
                node.sourceStart,
                node.declarationSourceEnd,
                HoverRiche(signature, javadocOf(source, node.declarationSourceStart)),
                PRIORITY_DECLARATION,
            )
            return true
        }

        override fun visitField(node: FieldDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?): Boolean {
            val type = ReadAst.readable(node.binding?.type) ?: ReadAst.readable(node.type?.resolvedType) ?: "?"
            considerer(
                node.sourceStart,
                node.declarationSourceEnd,
                HoverRiche("$type ${String(node.name)}", javadocOf(source, node.declarationSourceStart)),
                PRIORITY_DECLARATION,
            )
            return true
        }

        override fun visitType(node: TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
            considerer(
                node.sourceStart,
                node.declarationSourceEnd,
                HoverRiche(ReadAst.readable(node.binding) ?: String(node.name), javadocOf(source, node.declarationSourceStart)),
                PRIORITY_TYPE,
            )
            return true
        }

        override fun visitLocale(node: LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val type = ReadAst.readable(node.binding?.type) ?: ReadAst.readable(node.type?.resolvedType) ?: return true
            considerer(node.sourceStart, node.declarationSourceEnd, HoverRiche("$type ${String(node.name)}", null), PRIORITY_DECLARATION)
            return true
        }

        override fun visitLambda(node: LambdaExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val type = ReadAst.readable(node.resolvedType)
            if (type != null) {
                considerer(node.sourceStart, node.sourceEnd, HoverRiche(type, null), PRIORITY_CALL)
            }
            return true
        }

        /** Signature + documentation d'une référence nommée (locale, champ, méthode). */
        private fun candidateReference(name: String, binding: org.eclipse.jdt.internal.compiler.lookup.Binding?): HoverRiche? {
            return when (binding) {
                is LocalVariableBinding -> {
                    val type = ReadAst.readable(binding.type) ?: return null
                    HoverRiche("$type $name", null)
                }

                is FieldBinding -> {
                    val type = ReadAst.readable(binding.type) ?: return null
                    HoverRiche(
                        "$type $name",
                        registry.fields[binding]?.let { javadocOf(source, it.declarationSourceStart) }
                            ?: javadocSourcesAttachees(binding),
                    )
                }

                is MethodBinding -> HoverRiche(
                    signatureMethod(binding) ?: return null,
                    documentationOfMethod(binding),
                    origineMethodBinary(binding),
                )

                is VariableBinding -> {
                    val type = ReadAst.readable(binding.type) ?: return null
                    HoverRiche("$type $name", null)
                }

                is ReferenceBinding -> HoverRiche(
                    ReadAst.readable(binding) ?: return null,
                    javadocSourcesAttachees(binding),
                )

                else -> null
            }
        }

        /**
         * Documentation d'une méthode par son binding (registre, puis
         * original), puis sources attachées (chantier A).
         */
        private fun documentationOfMethod(binding: MethodBinding): String? {
            val declaration = registry.methods[binding]
                ?: binding.original()?.let { registry.methods[it] }
            if (declaration != null) return javadocOf(source, declaration.declarationSourceStart)
            return javadocSourcesAttachees(binding)
        }

        /**
         * Javadoc d'un TYPE binaire dans les sources attachées (chantier A) :
         * le FQCN du binding déclarant, lu dans le canal découverte — null
         * si les sources ne sont pas posées (contrat honnête R5 tenu).
         */
        private fun javadocSourcesAttachees(binding: ReferenceBinding): String? {
            val channel = sourcesAttachees ?: return null
            val fqcn = fqcnOf(binding) ?: return null
            return channel.javadocType(fqcn)?.let { CleanerJavadocMarkdown.nettoyer(it) }
        }

        /**
         * L'ORIGINE lisible d'un type binaire (chantier D — « Défini
         * dans … ») : le fichier des sources attachées (`Activity.java`).
         * Null sans canal ou type absent — jamais inventée.
         */
        private fun origineSourcesAttachees(binding: ReferenceBinding): String? {
            val channel = sourcesAttachees ?: return null
            val fqcn = fqcnOf(binding) ?: return null
            return channel.fileType(fqcn)
        }

        /**
         * Javadoc d'une MÉTHODE binaire dans les sources attachées
         * (chantier A) : sélecteur + FQCN du déclarant.
         */
        private fun javadocSourcesAttachees(binding: MethodBinding): String? {
            val channel = sourcesAttachees ?: return null
            val declaring = binding.declaringClass ?: return null
            val fqcn = fqcnOf(declaring) ?: return null
            return channel.javadocMethod(fqcn, String(binding.selector))?.let { CleanerJavadocMarkdown.nettoyer(it) }
        }

        /**
         * L'ORIGINE d'une MÉTHODE binaire (chantier D) : le fichier des
         * sources attachées du type déclarant.
         */
        private fun origineMethodBinary(binding: MethodBinding): String? {
            val channel = sourcesAttachees ?: return null
            val declaring = binding.declaringClass ?: return null
            val fqcn = fqcnOf(declaring) ?: return null
            return channel.fileType(fqcn)
        }

        /**
         * Javadoc d'un CHAMP binaire dans les sources attachées
         * (chantier A) : nom + FQCN du déclarant.
         */
        private fun javadocSourcesAttachees(binding: FieldBinding): String? {
            val channel = sourcesAttachees ?: return null
            val declaring = binding.declaringClass ?: return null
            val fqcn = fqcnOf(declaring) ?: return null
            return channel.javadocField(fqcn, String(binding.name))?.let { CleanerJavadocMarkdown.nettoyer(it) }
        }

        /** Le FQCN d'un binding de type (lecture défensive des noms longs). */
        private fun fqcnOf(binding: ReferenceBinding): String? {
            // Le nom long du binding : java.lang.String → "java.lang.String"
            // (miroir de LectureAst.lisible mais en QUALIFIÉ — la clé des
            // canaux de sources attachées).
            return try {
                val constantPool = binding.constantPoolName()
                if (constantPool != null) String(constantPool).replace('/', '.') else null
            } catch (_: Throwable) {
                null
            } ?: runCatching {
                binding.compoundName?.joinToString(".") { String(it) }
            }.getOrNull()
        }

        /** Le nom LONG lisible d'un binding de type (`android.app.Activity`). */
        private fun nameLongOf(binding: ReferenceBinding): String? {
            val fqcn = fqcnOf(binding) ?: return null
            // Les types génériques bruts rendent leur erasure : le nom
            // simple est le dernier segment, les crochets de tableaux sont
            // déjà dans le nom constant-pool.
            return fqcn.removeSuffix("[]")
        }

        /** Retient le candidat s'il couvre le caret et bat la priorité courante. */
        private fun considerer(start: Int, end: Int, candidate: HoverRiche?, priority: Int) {
            if (candidate == null) return
            if (offset < start || offset > end) return
            if (priority < priorityBest) return
            best = candidate
            priorityBest = priority
        }
    }
}
