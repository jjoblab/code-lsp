package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.internal.PontEcj
import jo.codeide.lsp.java.internal.UnitsSource
import org.eclipse.jdt.internal.compiler.ASTVisitor
import org.eclipse.jdt.internal.compiler.ast.ASTNode
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.Argument
import org.eclipse.jdt.internal.compiler.ast.CaseStatement
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldDeclaration
import org.eclipse.jdt.internal.compiler.ast.FieldReference
import org.eclipse.jdt.internal.compiler.ast.ImportReference
import org.eclipse.jdt.internal.compiler.ast.LocalDeclaration
import org.eclipse.jdt.internal.compiler.ast.MarkerAnnotation
import org.eclipse.jdt.internal.compiler.ast.MemberValuePair
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
import org.eclipse.jdt.internal.compiler.ast.NormalAnnotation
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference
import org.eclipse.jdt.internal.compiler.ast.SingleMemberAnnotation
import org.eclipse.jdt.internal.compiler.ast.SingleNameReference
import org.eclipse.jdt.internal.compiler.ast.SingleTypeReference
import org.eclipse.jdt.internal.compiler.ast.SwitchStatement
import org.eclipse.jdt.internal.compiler.ast.TryStatement
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration
import org.eclipse.jdt.internal.compiler.ast.TypeReference
import org.eclipse.jdt.internal.compiler.lookup.BlockScope
import org.eclipse.jdt.internal.compiler.lookup.ClassScope
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope
import org.eclipse.jdt.internal.compiler.lookup.MethodScope
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding
import org.eclipse.jdt.internal.compiler.lookup.VariableBinding

/**
 * Analyseur de contexte de complétion (étage N2 — fiches 007/008/035/044).
 *
 * Le principe (même invention que le pipeline de collecte du domaine —
 * ADR 0012 : « splice/marqueur », miroir de `insertDummyIdentifier`
 * d'IntelliJ) : le PRÉFIXE tapé est REMPLACÉ dans la source par un
 * identifiant-marqueur, la source marquée est RÉSOLUE (bindings vivants),
 * et la position du marqueur dans l'arbre DONNE le contexte grammatical —
 * la clause `extends`, la position de nom de déclaration, l'import en
 * cours, le récepteur d'accès membre… Le filtrage grammatical s'appuie
 * ainsi sur la position dans l'AST de résolution (pas d'heuristique
 * lexicale — note du cahier fiche 007) ; le comportement observable
 * (présence/absence d'items selon la position) est ce que les fiches
 * verrouillent.
 *
 * Deux étages :
 *  - **sonde à chaud** ([sonde]) sur l'arbre ORIGINAL du cache — les
 *    contextes les plus fréquents (membre, référence de paquet) se lisent
 *    sans nouvelle résolution : le récepteur est extrait TEXTUELLEMENT puis
 *    son nœud est retrouvé dans l'arbre par plage exacte (le récepteur est
 *    une expression SAINE de l'arbre — la frappe incomplète est APRÈS le
 *    point) ;
 *  - **classification marquée** ([analyser]) — la source marquée est
 *    résolue et le CHEMIN d'ancêtres du marqueur est classé.
 */
public class AnalyzerContext(
    private val pont: PontEcj,
    private val environment: EnvironmentNames,
) {

    /** Position du marqueur de l'analyse en cours (portée par [analyser]). */
    private var markerCurrent: Int = -1

    /**
     * Analyse le contexte au caret par la source marquée.
     *
     * L'ÉCHELLE DE VARIANTES (la réponse au phénomène découvert par la sonde
     * de développement : ecj ABANDONNE les membres incomplets — champ sans
     * nom `private M`, paramètre sans nom `m(M`, sélecteur sans corps `M`,
     * initialiseur non terminé `new M` — et le marqueur disparaît de
     * l'arbre avec le membre entier). Le pipeline du domaine payait le
     * même phénomène par ses « 5 variantes de splice » (ADR 0012) ; ici
     * chaque variante n'est construite que dans SA grammaire (analyse
     * textuelle de la tête) et la CASCADE s'arrête à la première capture
     * (genre ≠ INCONNU) — en frappe courante UNE seule résolution suffit.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet.
     * @param offset la position du caret.
     * @return le contexte classé (genre INCONNU = liste vide honnête, la
     *   « non capture par conception » de la fiche 035).
     */
    public fun analyze(path: String, source: String, offset: Int): ContextCompletion {
        // v1.1.6 (latence) : la résolution marquée porte sur la source
        // RÉDUITE — [jo.codeide.lsp.java.tools.SourceFocuser] efface le
        // corps de toute méthode qui ne contient pas le caret (signatures
        // intactes : héritage et surcharges restent résolus). Le coût de
        // frappe cesse d'être linéaire à la taille du FICHIER — sur les
        // classes réelles (plusieurs milliers de caractères), chaque
        // frappe résolvait l'intégralité du texte. Identité sous le seuil
        // de 2 000 caractères : les petits fichiers (et la quasi-totalité
        // des fixtures du cahier) prennent le chemin inchangé. La zone de
        // top level et les initialiseurs de champs ne sont JAMAIS coupés —
        // la classification textuelle locale reste exacte.
        val focused = jo.codeide.lsp.java.tools.SourceFocus.focusAndMap(source, offset)
        val sourceReduced = focused.source()

        // V-C3 (ADR 0026 (f), B11/G-017) : le caret vit DANS un littéral de
        // chaîne — le marqueur d'identifiant ne peut pas y vivre (il se
        // fondrait au contenu) : une VARIANTE DÉDIÉE remplace le littéral
        // ENTIER par le marqueur et classifie l'ARGUMENT — l'annotation
        // `@…Res` du paramètre visé décide du contexte LITTÉRAL_RESSOURCE.
        // Sans annotation (ou hors appel) : INCONNU honnête — le comportement
        // d'avant V-C3 (liste vide dans un littéral).
        littoralChain(sourceReduced, focused.offset())?.let { littoral ->
            val verdictLiteral = analyzeLiteral(path, sourceReduced, focused.offset(), littoral)
            if (verdictLiteral != null) return verdictLiteral
            return ContextCompletion(
                KindContext.UNKNOWN,
                prefixInLiteral(sourceReduced, littoral, focused.offset()),
            )
        }

        val verdict = analyzeCascade(path, sourceReduced, focused.offset())

        // Repli TOP_NIVEAU (v1.1.6 — l'écart consigné INTEGRATION-CODEIDE
        // §13.4) : la cascade n'a rien capturé ET le caret vit à profondeur
        // d'accolades ZÉRO (hors de tout corps de type, hors
        // littéral/commentaire) — la frappe du MOT-CLÉ lui-même (`i|`,
        // `im|` avant l'espace) propose les mots-clés de déclaration, le
        // popup Android Studio. Les positions spécialisées (clause
        // `extends`, annotation, import APRÈS l'espace, nom de type après
        // `class`) sont capturées par la classification marquée — elles
        // n'atteignent JAMAIS ce repli ; les gardes textuelles
        // (profondeur zéro, tête de déclaration) verrouillent le reste.
        if (verdict.kind == KindContext.UNKNOWN) {
            val prefix = prefixIdentifiant(sourceReduced, focused.offset())
            val startMarker = (focused.offset() - prefix.length).coerceAtLeast(0)
            if (isPositionTopLevel(sourceReduced, startMarker)) {
                return ContextCompletion(
                    KindContext.TOP_LEVEL,
                    prefix,
                    importsFqcn = verdict.importsFqcn, importsStaticFqcn = verdict.importsStaticFqcn,
                    pkgCurrent = verdict.pkgCurrent,
                )
            }
        }
        return verdict
    }

    /**
     * Cascade des variantes de splice sur une source donnée (l'originale
     * ou sa réduite — le début public [analyser] applique la réduction).
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java (réduit ou non).
     * @param offset la position du caret dans ce texte.
     * @return le contexte classé (genre INCONNU = non capture).
     */
    private fun analyzeCascade(path: String, source: String, offset: Int): ContextCompletion {
        val prefix = prefixIdentifiant(source, offset)
        val startMarker = (offset - prefix.length).coerceAtLeast(0)
        // Le suffixe identifiant APRÈS le caret est AUSSI consommé :
        // compléter au milieu d'un mot (« activity_m|ain ») collerait le
        // résiduel au marqueur → identifiant fusionné dont aucun segment
        // n'égalerait le marqueur → capture impossible (cas le plus
        // courant en frappe live).
        var endReplacement = offset.coerceAtMost(source.length)
        while (endReplacement < source.length && source[endReplacement].isJavaIdentifierPart()) {
            endReplacement++
        }
        val reste = source.substring(endReplacement)
        var fallback: ContextCompletion? = null
        for (suffix in scaleOfVariants(source, startMarker)) {
            markerCurrent = startMarker
            val marked = source.substring(0, startMarker) + MARKER + suffix + reste
            val response = pont.resolve(UnitsSource.EnMemory(path, marked), generateCode = false)
            val tree = response.tree
            val commun = dataCommunes(tree)
            if (tree == null) {
                // repli : le premier INCONNU garde au moins imports/paquet
                if (fallback == null) {
                    fallback = ContextCompletion(
                        KindContext.UNKNOWN,
                        prefix,
                        importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                        pkgCurrent = commun.pkg,
                    )
                }
                continue
            }
            val collector = PathMarker(startMarker)
            try {
                tree.traverse(collector, tree.scope, false)
            } catch (_: Exception) {
                // arbre très cassé : le chemin partiel déjà collecté est conservé
            }
            val classification = enrich(
                classer(collector.path, prefix, marked, startMarker, commun, tree),
                collector.path,
                startMarker,
                tree,
            )
            if (classification.kind != KindContext.UNKNOWN) {
                // La capture est DÉFINITIVE (un genre est un verdict, pas une
                // liste : le classement du domaine « rank supérieur vide ne
                // masque jamais un non-vide inférieur » n'a pas d'équivalent
                // à ce niveau — le gating textuel a déjà écarté les variantes
                // hors de leur grammaire).
                return classification
            }
            if (fallback == null) fallback = classification
        }
        return fallback ?: ContextCompletion(KindContext.UNKNOWN, prefix)
    }

    // ------------------------------------------------------------------ //
    // V-C3 — littéral de chaîne en position de RESSOURCE (B11/G-017)
    // ------------------------------------------------------------------ //

    /** Le littoral d'une chaîne : [debut, fin] INCLUSIFS des guillemets. */
    private class LittoralChain(val start: Int, val end: Int)

    /**
     * Le littéral de CHAÎNE englobant le caret (null si le caret n'y vit
     * pas — un littéral de CARACTÈRE n'est pas éligible, les noms de
     * ressources n'y vivent pas).
     *
     * Un littéral NON refermé (frappe en cours) s'étend jusqu'au premier
     * guillemet fermant OU à la fin de ligne — le remplacement par le
     * marqueur reste une source bien formée.
     */
    private fun littoralChain(source: String, offset: Int): LittoralChain? {
        var inChain = false
        var escaped = false
        var start = -1
        val bound = offset.coerceIn(0, source.length)
        var i = 0
        while (i < bound) {
            val c = source[i]
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (inChain) {
                if (c == '"') inChain = false
            } else if (c == '"') {
                inChain = true
                start = i
            } else if (c == '\'') {
                // littéral de caractère : le franchir (un " y serait)
                i++
                while (i < source.length && source[i] != '\'' && source[i] != '\n') i++
            }
            i++
        }
        if (!inChain || start < 0) return null
        var end = bound
        while (end < source.length) {
            val c = source[end]
            if (c == '\\') {
                end += 2
                continue
            }
            if (c == '"' || c == '\n') break
            end++
        }
        if (end >= source.length || source[end] == '\n') end = (end - 1).coerceAtLeast(bound - 1)
        return LittoralChain(start, end)
    }

    /**
     * Le préfixe tapé DANS le littéral : la suite identifiant qui précède le
     * caret (les noms de ressources sont des identifiants Java).
     */
    private fun prefixInLiteral(source: String, littoral: LittoralChain, offset: Int): String {
        val bound = (offset - 1).coerceIn(littoral.start, littoral.end)
        var start = bound + 1
        while (start > littoral.start + 1 && source[start - 1].isJavaIdentifierPart()) start--
        return source.substring(start, (offset).coerceAtMost(littoral.end + 1))
    }

    /**
     * Analyse du littéral remplacé par le marqueur : la variante dédiée de
     * V-C3 — le littéral ENTIER devient l'argument-marqueur, la
     * classification relit l'annotation `@…Res` du paramètre visé.
     *
     * @return le contexte LITTÉRAL_RESSOURCE, ou null (honnête : INCONNU).
     */
    private fun analyzeLiteral(path: String, source: String, offset: Int, littoral: LittoralChain): ContextCompletion? {
        val marked = source.substring(0, littoral.start) + MARKER + source.substring((littoral.end + 1).coerceAtMost(source.length))
        val response = try {
            pont.resolve(UnitsSource.EnMemory(path, marked), generateCode = false)
        } catch (_: Exception) {
            return null
        }
        val tree = response.tree ?: return null
        val collector = PathMarker(littoral.start)
        try {
            tree.traverse(collector, tree.scope, false)
        } catch (_: Exception) {
            return null
        }
        val pathNodes = collector.path
        val markerNode = pathNodes.lastOrNull() ?: return null
        for (node in pathNodes.reversed()) {
            if (node !is MessageSend) continue
            val arguments = try {
                node.arguments
            } catch (_: Exception) {
                null
            } ?: continue
            val index = arguments.indexOfFirst { it === markerNode }
            if (index < 0) continue
            val ressource = TypeAttendu.ressourceOfParameter(pont, environment, node.binding, index, tree)
            if (ressource != null) {
                return ContextCompletion(
                    kind = KindContext.LITERAL_RESSOURCE,
                    prefix = prefixInLiteral(source, littoral, offset),
                    typeRessource = ressource,
                    importsFqcn = dataCommunes(tree).imports,
                    pkgCurrent = dataCommunes(tree).pkg,
                )
            }
            return null
        }
        return null
    }

    /**
     * Sonde à chaud sur l'arbre ORIGINAL (cache de parse) : détecte les
     * contextes MEMBRE / MEMBRE_STATIQUE / REFERENCE_PAQUET sans résolution
     * nouvelle. Depuis V-C3, la capture MEMBRE porte AUSSI le TYPE ATTENDU
     * du contexte (fiche C-03 : `String s = o.|` — membres retournant String
     * en tête) et le type ENGLOBANT (épreuve d'accessibilité des membres,
     * fiche C-08 D1) — lus sur l'arbre vivant par plages couvrantes.
     *
     * @param arbre l'arbre original résolu.
     * @param source la source originale.
     * @param offset la position du caret.
     * @return le contexte sondé, ou null si la sonde est inconclusive (la
     *   classification marquée prend le relais).
     */
    public fun probe(tree: CompilationUnitDeclaration?, source: String, offset: Int): ContextCompletion? {
        if (tree == null) return null
        val prefix = prefixIdentifiant(source, offset)
        val receiver = receiverTextual(source, offset - prefix.length) ?: return null
        // Référence de paquet : le récepteur EST un paquet (fiche 044 rule 9).
        if (isPrefixPkg(receiver)) {
            return ContextCompletion(
                kind = KindContext.REFERENCE_PKG,
                prefix = prefix,
                pkgTape = receiver,
            )
        }
        // Qualifier DE TYPE : membres STATIQUES seuls (fiche 020).
        val fqcnType = fqcnOfNameType(receiver, tree)
        if (fqcnType != null) {
            return ContextCompletion(
                kind = KindContext.MEMBER_STATIC,
                prefix = prefix,
                receiver = receiver,
                receiverFqcn = fqcnType,
                unionAttendus = attenduOfReceiver(tree, offset, prefix),
                typeEnglobant = typeEnglobant(tree, offset),
            )
        }
        // Récepteur d'instance : le nœud de plage exacte porte le type résolu.
        val typeInstance = typeOfReceiver(tree, receiver, offset - prefix.length)
        if (typeInstance != null) {
            return ContextCompletion(
                kind = KindContext.MEMBER,
                prefix = prefix,
                receiver = receiver,
                typeReceiver = typeInstance,
                unionAttendus = attenduOfReceiver(tree, offset, prefix),
                typeEnglobant = typeEnglobant(tree, offset),
            )
        }
        return null
    }

    /**
     * Le type attendu du contexte d'un accès MEMBRE à chaud : l'ancêtre
     * porteur (affectation, `return`, appel) couvre la FIN du récepteur — la
     * sonde sonde la position du POINT puis celle du caret (tolérance aux
     * plages de recovery).
     */
    private fun attenduOfReceiver(tree: CompilationUnitDeclaration, offset: Int, prefix: String): List<TypeBinding> {
        val endPrefix = offset - prefix.length
        val candidates = listOf(endPrefix - 1, offset)
        for (position in candidates) {
            if (position < 0) continue
            val attendu = TypeAttendu.sinceTree(tree, position)
            if (attendu.types.isNotEmpty()) return attendu.types
        }
        return emptyList()
    }

    /**
     * Le type ENGLOBANT du caret sur l'arbre original (sonde) : le
     * TypeDeclaration le plus profond couvrant la position.
     */
    private fun typeEnglobant(tree: CompilationUnitDeclaration, offset: Int): ReferenceBinding? {
        var found: ReferenceBinding? = null
        val collector = object : ReadAst.VisitorResilient() {
            override fun visitType(node: TypeDeclaration, scope: ClassScope?): Boolean {
                considerer(node)
                return true
            }

            private fun considerer(node: TypeDeclaration) {
                val covers = try {
                    node.sourceStart in 0..offset && node.declarationSourceEnd + 1 >= offset
                } catch (_: Exception) {
                    false
                }
                if (covers) found = try {
                    node.binding
                } catch (_: Exception) {
                    null
                } ?: found
            }
        }
        ReadAst.traverseResilient(tree, collector)
        return found
    }

    // ------------------------------------------------------------------ //
    // Classification du chemin du marqueur
    // ------------------------------------------------------------------ //

    /** Données communes extraites de l'unité (imports, imports statiques, paquet courant). */
    private class Communs(val imports: List<String>, val importsStatic: List<String>, val pkg: String?)

    /** Extraction des imports (types ET statiques — V-C3, fiche C-08 D2) et du paquet de l'unité. */
    private fun dataCommunes(tree: CompilationUnitDeclaration?): Communs {
        val imports = mutableListOf<String>()
        val importsStatic = mutableListOf<String>()
        var pkg: String? = null
        if (tree != null) {
            tree.currentPackage?.let { ref ->
                pkg = ref.tokens.joinToString(".") { String(it) }
            }
            for (import in tree.imports ?: emptyArray()) {
                val fqn = import.tokens.joinToString(".") { String(it) }
                if (import.isStatic) importsStatic.add(fqn) else imports.add(fqn)
            }
        }
        return Communs(imports, importsStatic, pkg)
    }

    /**
     * ENRICHISSEMENT V-C3 (ADR 0026 (a)/(e), fiches C-03/C-04/C-08) : le
     * verdict de la cascade gagne son type attendu (filtrage smart — calculé
     * par les bindings du chemin marqué), son TYPEDEF (`@IntDef`/`@StringDef`
     * du paramètre ou du champ visé) et son type ENGLOBANT (épreuve
     * d'accessibilité des membres).
     *
     * Les genres de DÉCLARATION (TYPE, IMPORT, CORPS_CLASSE…) n'ont pas de
     * type attendu d'EXPRESSION : seuls NOM, MEMBRE et MEMBRE_STATIQUE sont
     * enrichis de l'union (les autres ne portent que le type englobant).
     */
    private fun enrich(
        verdict: ContextCompletion,
        path: List<ASTNode>,
        startMarker: Int,
        tree: CompilationUnitDeclaration,
    ): ContextCompletion {
        val englobant = verdict.typeEnglobant ?: typeEnglobantOf(path)
        val kindsSmart = listOf(KindContext.NAME, KindContext.MEMBER, KindContext.MEMBER_STATIC)
        if (verdict.kind !in kindsSmart && verdict.kind != KindContext.CASE_LABEL) {
            return if (englobant != null && verdict.typeEnglobant == null) verdict.copy(typeEnglobant = englobant) else verdict
        }
        val attendu = TypeAttendu.sincePath(path, startMarker)
        val typedef = typedefOfPath(path, startMarker, tree)
            ?: typedefOfSwitch(path, tree)
        return verdict.copy(
            unionAttendus = attendu.types,
            typedef = typedef,
            typeEnglobant = englobant,
        )
    }

    /**
     * Le TYPEDEF porté par le chemin marqué : l'argument d'appel annoté
     * (fiche C-04 T1) ou l'affectation à un champ annoté (T2).
     */
    private fun typedefOfPath(path: List<ASTNode>, startMarker: Int, tree: CompilationUnitDeclaration): TypeAttendu.TypedefAttendu? {
        val markerNode = path.lastOrNull() ?: return null
        for (index in path.indices.reversed()) {
            val node = path[index]
            if (node is MessageSend) {
                val arguments = try {
                    node.arguments
                } catch (_: Exception) {
                    null
                } ?: continue
                val index = arguments.indexOfFirst { it === markerNode }
                if (index >= 0) {
                    return TypeAttendu.typedefOfParameter(pont, environment, node.binding, index, tree)
                }
            }
            if (node is org.eclipse.jdt.internal.compiler.ast.Assignment) {
                val covers = try {
                    node.expression != null && node.expression.sourceStart <= startMarker && node.expression.sourceEnd + 1 >= startMarker
                } catch (_: Exception) {
                    false
                }
                if (!covers) continue
                val field = try {
                    fieldOfExpression(node.lhs)
                } catch (_: Exception) {
                    null
                } ?: continue
                return TypeAttendu.typedefOfField(pont, environment, field, tree)
            }
        }
        return null
    }

    /** Le TYPEDEF du sélecteur du switch englobant (fiche C-04 T3). */
    private fun typedefOfSwitch(path: List<ASTNode>, tree: CompilationUnitDeclaration): TypeAttendu.TypedefAttendu? {
        val toggle = path.reversed().filterIsInstance<SwitchStatement>().firstOrNull() ?: return null
        return TypeAttendu.typedefOfSwitch(toggle, tree)
    }

    /**
     * Le CHAMP visé par le membre GAUCHE d'une affectation (T2) : nom simple,
     * accès champ (`autre.key`) ou référence qualifiée — par son binding.
     */
    private fun fieldOfExpression(expression: org.eclipse.jdt.internal.compiler.ast.Expression?): org.eclipse.jdt.internal.compiler.lookup.FieldBinding? {
        return when (expression) {
            is SingleNameReference -> expression.binding as? org.eclipse.jdt.internal.compiler.lookup.FieldBinding
            is org.eclipse.jdt.internal.compiler.ast.FieldReference -> try {
                expression.binding
            } catch (_: Exception) {
                null
            }
            is QualifiedNameReference -> try {
                val others = expression.otherBindings
                if (others != null && others.isNotEmpty()) others.last() else expression.binding as? org.eclipse.jdt.internal.compiler.lookup.FieldBinding
            } catch (_: Exception) {
                null
            }
            else -> null
        }
    }

    /** Classification : chemin d'ancêtres (extérieur → intérieur) → contexte. */
    private fun classer(
        path: List<ASTNode>,
        prefix: String,
        source: String,
        startMarker: Int,
        commun: Communs,
        tree: CompilationUnitDeclaration,
    ): ContextCompletion {
        val base = ContextCompletion(
            kind = KindContext.UNKNOWN,
            prefix = prefix,
            importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
            pkgCurrent = commun.pkg,
        )
        if (path.isEmpty()) return base
        val plusInside = path.last()

        // --- import : le marqueur est un token d'ImportReference ---
        if (plusInside is ImportReference) {
            val indexMarker = plusInside.tokens.indexOfFirst { String(it) == MARKER }
            val pkgTape = if (indexMarker > 0) {
                (0 until indexMarker).joinToString(".") { String(plusInside.tokens[it]) }
            } else {
                ""
            }
            return ContextCompletion(
                kind = KindContext.IMPORT,
                prefix = prefix,
                pkgTape = pkgTape,
                importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                pkgCurrent = commun.pkg,
            )
        }

        // --- référence qualifiée finissant par le marqueur ---
        if (plusInside is QualifiedNameReference) {
            val receiver = receiverOf(plusInside, source, startMarker)
            if (receiver != null) {
                if (isPrefixPkg(receiver)) {
                    return ContextCompletion(KindContext.REFERENCE_PKG, prefix, pkgTape = receiver)
                }
                val fqcnType = fqcnOfNameType(receiver, tree)
                if (fqcnType != null) {
                    return ContextCompletion(
                        KindContext.MEMBER_STATIC,
                        prefix,
                        receiver = receiver,
                        receiverFqcn = fqcnType,
                        importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                        pkgCurrent = commun.pkg,
                    )
                }
                return ContextCompletion(
                    kind = KindContext.MEMBER,
                    prefix = prefix,
                    receiver = receiver,
                    typeReceiver = typeReceiverOf(plusInside),
                    importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                    pkgCurrent = commun.pkg,
                )
            }
        }

        // --- accès champ finissant par le marqueur (après un appel : `a.b().|`) ---
        if (plusInside is FieldReference && String(plusInside.token) == MARKER) {
            val type = try {
                plusInside.actualReceiverType
            } catch (_: Exception) {
                null
            }
            return ContextCompletion(
                kind = KindContext.MEMBER,
                prefix = prefix,
                receiver = "expression",
                typeReceiver = type,
                importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                pkgCurrent = commun.pkg,
            )
        }

        // --- appel de méthode au sélecteur-marqueur (`recepteur.m|(...)`) ---
        // Un récepteur TEXTUEL est EXIGÉ : une complétion de méthode a
        // toujours un récepteur avant le point — les appels sans récepteur
        // ne surgissent que des formes de recovery parasites (variante
        // METHODE en contexte d'instruction) et ne doivent pas capturer.
        if (plusInside is MessageSend && String(plusInside.selector) == MARKER) {
            val receiver = receiverTextual(source, startMarker)
            if (receiver != null) {
                // qualifier DE TYPE : membres STATIQUES seuls (fiche 020)
                val fqcnType = fqcnOfNameType(receiver, tree)
                if (fqcnType != null) {
                    return ContextCompletion(
                        kind = KindContext.MEMBER_STATIC,
                        prefix = prefix,
                        receiver = receiver,
                        receiverFqcn = fqcnType,
                        importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                        pkgCurrent = commun.pkg,
                    )
                }
                val type = try {
                    plusInside.actualReceiverType
                } catch (_: Exception) {
                    null
                } ?: try {
                    plusInside.receiver?.resolvedType
                } catch (_: Exception) {
                    null
                }
                return ContextCompletion(
                    kind = KindContext.MEMBER,
                    prefix = prefix,
                    receiver = receiver,
                    typeReceiver = type,
                    importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                    pkgCurrent = commun.pkg,
                )
            }
        }

        // --- le marqueur est une position de NOM de déclaration ---
        classerPositionName(path, prefix, commun, source, startMarker)?.let { return it }

        // --- le marqueur est une position de TYPE (TypeReference) ---
        if (plusInside is TypeReference) {
            return classerPositionType(path, prefix, commun, source, startMarker)
        }

        // --- le marqueur est une expression simple ---
        if (plusInside is SingleNameReference) {
            return classerExpressionSimple(path, prefix, commun)
        }

        return base
    }

    /**
     * Classification d'une position de TYPE : la clause grammaticale se lit
     * dans les ancêtres.
     *
     * La branche LocalDeclaration porte l'heuristique MULTI-LIGNE (retours
     * appareil du 31/10/2026, banc S11) : un marqueur avalé comme TYPE d'une
     * déclaration recovery (`MARQUEUR titre` né de `ti` seul sur sa ligne
     * suivi d'une autre instruction) n'est une vraie position de TYPE que
     * si le NOM déclaré suit SUR LA MÊME LIGNE — sinon l'utilisateur tape
     * une EXPRESSION sur sa propre ligne et le contexte est NOM (locales +
     * membres + mots-clés + types, exactement le popup Android Studio).
     */
    private fun classerPositionType(
        path: List<ASTNode>,
        prefix: String,
        commun: Communs,
        source: String,
        startMarker: Int,
    ): ContextCompletion {
        val typeRef = path.last()
        for (i in path.indices.reversed()) {
            val ancestor = path[i]
            if (ancestor === typeRef) continue
            if (ancestor is LocalDeclaration && ancestor.type === typeRef) {
                // La fin du marqueur vers le NOM déclaré : seuls des blancs
                // peuvent séparer les deux (l'ordre Java est TYPE NOM = …) ;
                // un SAUT DE LIGNE avant le premier jeton = le marqueur
                // n'est pas le type d'une vraie déclaration en cours.
                var index = (startMarker + MARKER.length).coerceAtMost(source.length)
                while (index < source.length && (source[index] == ' ' || source[index] == '\t')) index++
                val sameLine = index >= source.length || source[index] != '\n'
                return if (sameLine) {
                    ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                } else {
                    ContextCompletion(KindContext.NAME, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                }
            }
            if (ancestor is TypeDeclaration) {
                if (ancestor.superclass === typeRef) {
                    return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.CLASSES_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                }
                if (ancestor.superInterfaces?.contains(typeRef) == true) {
                    return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.INTERFACES_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                }
            }
            if (ancestor is MethodDeclaration && ancestor.thrownExceptions?.contains(typeRef) == true) {
                return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.THROWABLES_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
            }
            if (ancestor is Argument && ancestor.type === typeRef) {
                val isCatch = path.any { it is TryStatement }
                return ContextCompletion(
                    KindContext.TYPE,
                    prefix,
                    if (isCatch) FilterGrammatical.THROWABLES_ONLY else null,
                    importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                    pkgCurrent = commun.pkg,
                )
            }
            if (ancestor is AllocationExpression && ancestor.type === typeRef) {
                return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.INSTANCIABLES_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
            }
            if (ancestor is MarkerAnnotation && ancestor.type === typeRef) {
                return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.ANNOTATIONS_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
            }
            if (ancestor is NormalAnnotation && ancestor.type === typeRef) {
                return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.ANNOTATIONS_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
            }
            if (ancestor is SingleMemberAnnotation && ancestor.type === typeRef) {
                return ContextCompletion(KindContext.TYPE, prefix, FilterGrammatical.ANNOTATIONS_ONLY, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
            }
            if (ancestor is MethodDeclaration && ancestor.returnType === typeRef) {
                return ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
            }
        }
        // Repli (retours appareil du 31/10/2026, banc S11) : une référence
        // de type NUE au niveau INSTRUCTION (ECJ parse l'identifiant isolé
        // d'une frappe en cours comme SingleTypeReference de recovery) —
        // toute vraie position de type porte une ANCRE de déclaration ci-
        // dessus (superclass, implements, throws, argument, allocation,
        // annotation, type de retour, type de locale/champ). Dans le CORPS
        // d'une méthode CONCRÈTE, le popup est donc NOM : locales +
        // membres + mots-clés + types, exactement Android Studio.
        if (path.any { it is MethodDeclaration && it.statements != null }) {
            return ContextCompletion(KindContext.NAME, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
        }
        return ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
    }

    /**
     * Classification d'une position de NOM de déclaration : le marqueur est
     * le nom (ou la forme recovery) d'un champ/locale/paramètre/méthode.
     *
     * Règles (les pièges du cahier, fiches 007/008/035) :
     *  - déclaration AVEC type → [GenreContexte.NOM_DECLARATION] (noms
     *    dérivés du type — l'espace final est le discriminant : la source
     *    marquée `Type MARQUEUR` ne se parse ainsi QUE si l'espace était
     *    là) ;
     *  - champ SANS type AVEC modificateurs (`private MARQUEUR`) →
     *    [GenreContexte.TYPE] (l'utilisateur tape le type du champ) ;
     *  - champ SANS type SANS modificateur, ou sélecteur de méthode sans
     *    corps (`toStr|`, `ru|`) → [GenreContexte.CORPS_CLASSE] (stubs
     *    d'override) ;
     *  - argument SANS type → [GenreContexte.TYPE] (le token unique d'un
     *    paramètre incomplet se lit comme type — fiche 035).
     */
    private fun classerPositionName(
        path: List<ASTNode>,
        prefix: String,
        commun: Communs,
        source: String,
        startMarker: Int,
    ): ContextCompletion? {
        val node = path.last()
        when (node) {
            is LocalDeclaration -> {
                if (isTheMarker(node.name)) {
                    val attendu = try {
                        node.type?.resolvedType ?: node.binding?.type
                    } catch (_: Exception) {
                        null
                    }
                    return ContextCompletion(
                        KindContext.NAME_DECLARATION,
                        prefix,
                        typeAttendu = attendu,
                        importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                        pkgCurrent = commun.pkg,
                    )
                }
                if (node.type != null && coversMarker(node.type)) {
                    return ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                }
            }

            is FieldDeclaration -> {
                if (isTheMarker(node.name)) {
                    if (node.type != null) {
                        val attendu = try {
                            node.type?.resolvedType ?: node.binding?.type
                        } catch (_: Exception) {
                            null
                        }
                        return ContextCompletion(
                            KindContext.NAME_DECLARATION,
                            prefix,
                            typeAttendu = attendu,
                            importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                            pkgCurrent = commun.pkg,
                        )
                    }
                    return if (node.modifiers != 0) {
                        ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                    } else {
                        // Identifiant nu dans le corps de classe : méthode en
                        // cours de frappe — stubs d'override (fiche 007).
                        ContextCompletion(
                            KindContext.BODY_CLASS,
                            prefix,
                            typeEnglobant = typeEnglobantOf(path),
                            importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                            pkgCurrent = commun.pkg,
                        )
                    }
                }
                if (node.type != null && coversMarker(node.type)) {
                    return ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                }
            }

            is Argument -> {
                if (isTheMarker(node.name)) {
                    if (node.type != null) {
                        val attendu = try {
                            node.type?.resolvedType ?: node.binding?.type
                        } catch (_: Exception) {
                            null
                        }
                        return ContextCompletion(
                            KindContext.NAME_DECLARATION,
                            prefix,
                            typeAttendu = attendu,
                            importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                            pkgCurrent = commun.pkg,
                        )
                    }
                    return ContextCompletion(KindContext.TYPE, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
                }
                if (node.type != null && coversMarker(node.type)) {
                    val isCatch = path.any { it is TryStatement }
                    return ContextCompletion(
                        KindContext.TYPE,
                        prefix,
                        if (isCatch) FilterGrammatical.THROWABLES_ONLY else null,
                        importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                        pkgCurrent = commun.pkg,
                    )
                }
            }

            is MethodDeclaration -> {
                if (isTheMarker(node.selector) && node.statements == null) {
                    val englobant = typeEnglobantOf(path)
                    // V-C3 (décision D7 — M1/G-024) : TÊTE de déclaration — le
                    // marqueur y est un artefact de recovery de la CLAUSE, pas
                    // un membre : les MOTS-CLÉS (extends/implements/permits)
                    // sont proposés PENDANT leur frappe, FUSIONNÉS aux stubs
                    // de la hiérarchie du type en cours de déclaration (le
                    // verrou « muets » de la fiche 007 est LEVÉ par
                    // l'amendement D7 — comportement livré = attendu).
                    if (isHeadDeclaration(source, startMarker, path)) {
                        return ContextCompletion(
                            KindContext.TOP_LEVEL,
                            prefix,
                            typeEnglobant = englobant,
                            importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                            pkgCurrent = commun.pkg,
                        )
                    }
                    // Frappe d'un nom de méthode dans le corps de classe.
                    return ContextCompletion(
                        KindContext.BODY_CLASS,
                        prefix,
                        typeEnglobant = englobant,
                        importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                        pkgCurrent = commun.pkg,
                    )
                }
            }

            else -> return null
        }
        return null
    }

    /** Classification d'une expression simple (le marqueur est un nom isolé). */
    private fun classerExpressionSimple(path: List<ASTNode>, prefix: String, commun: Communs): ContextCompletion {
        // Label de switch sur enum (fiche 007) : le sélecteur donne l'enum.
        for (ancestor in path.reversed()) {
            if (ancestor is CaseStatement) {
                val toggle = path.firstOrNull { it is SwitchStatement } as? SwitchStatement
                val typeEnum = try {
                    toggle?.expression?.resolvedType
                } catch (_: Exception) {
                    null
                }
                return ContextCompletion(
                    KindContext.CASE_LABEL,
                    prefix,
                    typeAttendu = typeEnum,
                    importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                    pkgCurrent = commun.pkg,
                )
            }
        }
        // Valeur d'attribut d'annotation (fiche 007) : le type de l'attribut.
        for (ancestor in path.reversed()) {
            if (ancestor is MemberValuePair) {
                val typeEnum = try {
                    ancestor.binding?.returnType ?: typeAttribute(path, ancestor.name)
                } catch (_: Exception) {
                    null
                }
                return ContextCompletion(
                    KindContext.VALUE_ANNOTATION,
                    prefix,
                    typeAttendu = typeEnum,
                    importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                    pkgCurrent = commun.pkg,
                )
            }
            if (ancestor is SingleMemberAnnotation) {
                val typeEnum = try {
                    typeAttribute(path, null)
                } catch (_: Exception) {
                    null
                }
                return ContextCompletion(
                    KindContext.VALUE_ANNOTATION,
                    prefix,
                    typeAttendu = typeEnum,
                    importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic,
                    pkgCurrent = commun.pkg,
                )
            }
        }
        return ContextCompletion(KindContext.NAME, prefix, importsFqcn = commun.imports, importsStaticFqcn = commun.importsStatic, pkgCurrent = commun.pkg)
    }

    /** Type de l'attribut d'une annotation (par son nom, ou `value` en mono-valeur). */
    private fun typeAttribute(path: List<ASTNode>, nameAttribute: CharArray?): TypeBinding? {
        val annotation = path.firstOrNull {
            it is NormalAnnotation || it is SingleMemberAnnotation || it is MarkerAnnotation
        } as? org.eclipse.jdt.internal.compiler.ast.Annotation ?: return null
        val typeAnnotation = try {
            annotation.resolvedType as? ReferenceBinding
        } catch (_: Exception) {
            null
        } ?: return null
        val name = nameAttribute?.let { String(it) } ?: "value"
        val methods = try {
            typeAnnotation.availableMethods() ?: emptyArray()
        } catch (_: Exception) {
            emptyArray()
        }
        return methods.firstOrNull { String(it.selector) == name }?.returnType
    }

    /** Type englobant du chemin (le TypeDeclaration le plus profond). */
    private fun typeEnglobantOf(path: List<ASTNode>): ReferenceBinding? =
        path.filterIsInstance<TypeDeclaration>().lastOrNull()?.binding

    /**
     * Vrai ssi la position vit dans la TÊTE du type englobant (D7/M1 :
     * entre le nom du type et sa première accolade — `class Foo e|`). La
     * profondeur d'accolades (littéraux et commentaires franchis) y est
     * IDENTIQUE à celle du DÉBUT du type : aucun bloc n'a été ouvert depuis.
     */
    private fun isHeadDeclaration(source: String, startMarker: Int, path: List<ASTNode>): Boolean {
        val type = path.filterIsInstance<TypeDeclaration>().lastOrNull() ?: return false
        val startType = try {
            type.sourceStart
        } catch (_: Exception) {
            -1
        }
        if (startType < 0 || startType > startMarker) return false
        return depthBraces(source, startType) == depthBraces(source, startMarker)
    }

    /** Profondeur d'accolades à une position (littéraux/commentaires franchis). */
    private fun depthBraces(source: String, bound: Int): Int {
        var depth = 0
        var inChain = false
        var inCaractere = false
        var inLine = false
        var inBloc = false
        var i = 0
        val limit = bound.coerceIn(0, source.length)
        while (i < limit) {
            val c = source[i]
            if (inChain) {
                if (c == '"' && source[i - 1] != '\\') inChain = false
            } else if (inCaractere) {
                if (c == '\'' && source[i - 1] != '\\') inCaractere = false
            } else if (inLine) {
                if (c == '\n') inLine = false
            } else if (inBloc) {
                if (c == '*' && i + 1 < limit && source[i + 1] == '/') {
                    inBloc = false
                    i++
                }
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    '/' -> if (i + 1 < limit) {
                        when (source[i + 1]) {
                            '/' -> { inLine = true; i++ }
                            '*' -> { inBloc = true; i++ }
                        }
                    }
                    '{' -> depth++
                    '}' -> if (depth > 0) depth--
                }
            }
            i++
        }
        return depth
    }

    /** Récepteur textuel d'une référence qualifiée marquée (texte avant le marqueur). */
    private fun receiverOf(node: QualifiedNameReference, source: String, startMarker: Int): String? {
        val fragments = node.tokens?.size ?: 0
        if (fragments < 2) return null
        val end = startMarker - 1
        if (end < 0) return null
        val text = try {
            source.substring(node.sourceStart, end)
        } catch (_: Exception) {
            return null
        }
        return text.trimEnd('.').ifEmpty { null }
    }

    /**
     * Type d'instance d'un récepteur marqué (QNR) : le DERNIER binding sain
     * de la chaîne, en partant du premier segment. Le premier token (`s`
     * dans `s.marq|`) porte un binding de variable — c'est le récepteur du
     * cas 2 tokens ; les tokens suivants (`binding.titre.marq|`) ajoutent
     * des bindings de champs — le dernier SAIN avant le marqueur est le
     * récepteur réel (l'échec du marqueur lui-même ne doit pas masquer la
     * chaîne résolue en amont).
     */
    private fun typeReceiverOf(node: QualifiedNameReference): TypeBinding? = try {
        var sain: TypeBinding? = null
        val first = node.binding
        if (first is org.eclipse.jdt.internal.compiler.lookup.VariableBinding) {
            sain = first.type
        }
        for (binding in node.otherBindings ?: emptyArray()) {
            if (binding == null || binding is org.eclipse.jdt.internal.compiler.lookup.ProblemFieldBinding) break
            sain = binding.type
        }
        sain ?: node.actualReceiverType
    } catch (_: Exception) {
        try {
            node.actualReceiverType
        } catch (_2: Exception) {
            null
        }
    }

    /** Vrai si le tableau de nom EST le marqueur. */
    private fun isTheMarker(name: CharArray?): Boolean = name != null && String(name) == MARKER

    /** Vrai si un TypeReference couvre la position du marqueur courant. */
    private fun coversMarker(type: TypeReference?): Boolean {
        if (type == null) return false
        return try {
            type.sourceStart in 0..markerCurrent && type.sourceEnd + 1 >= markerCurrent
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------------ //
    // Helpers textuels et résolution de noms
    // ------------------------------------------------------------------ //

    /**
     * Construit l'ÉCHELLE DE VARIANTES de splice : les suffixes insérés
     * après le marqueur, du plus fidèle au plus synthétique. Chaque
     * variante (hors remplacement et queue) n'existe que dans SA
     * grammaire — c'est le gating textuel qui écarte les formes hors de
     * leur contexte, la cascade qui ordonne les tentatives.
     *
     *  1. REMPLACEMENT («») — le marqueur nu : capture toute syntaxe déjà
     *     complète (clauses, expressions terminées, accès membres) ;
     *  2. APPEL_NEW («()») — si `new` précède : `new M()` est une
     *     allocation valide, l'initialiseur incomplet est sinon jeté ;
     *  3. CHAMP (« x;») — si des modificateurs précèdent : `private M x;`
     *     est une déclaration valide, le champ sans nom est sinon jeté ;
     *  4. PARAM (« x») — si la position ouvre une liste (`(` ou `,`) :
     *     `m(M x)` est un paramètre valide, le paramètre sans nom est
     *     sinon jeté (le token unique se lit comme type — fiche 035) ;
     *  5. METHODE («() {}») — si AUCUN modificateur ne précède : `M() {}`
     *     est une méthode valide, l'identifiant nu en corps de classe est
     *     sinon jeté — la position de membre, stubs d'override (fiche 007) ;
     *  6. QUEUE ÉQUILIBRÉE — dernier recours : referme les délimiteurs
     *     ouverts de la tête et termine par «;» — sauve les instructions
     *     non terminées qu'ecj jette autrement (chaîne autour d'une
     *     lambda, accès membre en fin de frappe).
     */
    private fun scaleOfVariants(source: String, startMarker: Int): List<String> {
        val variants = mutableListOf("")
        val modifiers = afterModifiers(source, startMarker)
        if (wordPrevious(source, startMarker) == "new") {
            variants.add("()")
        }
        if (modifiers) {
            variants.add(" x;")
        }
        if (opensList(source, startMarker)) {
            variants.add(" x")
        }
        // Jamais après un point : une position d'accès membre n'est jamais
        // une déclaration fraîche (sinon le recovery d'ecj synthétise un
        // MethodDeclaration parasite en contexte d'instruction non terminée).
        if (!modifiers && !afterPoint(source, startMarker)) {
            variants.add("() {}")
        }
        variants.add(queueEquilibree(source.substring(0, startMarker)))
        return variants
    }

    /**
     * Mot-clé/identifiant qui précède la position (espaces franchis) ;
     * null si aucun (ponctuation, début de source).
     */
    private fun wordPrevious(source: String, position: Int): String? {
        var end = position
        while (end > 0 && source[end - 1].isWhitespace()) end--
        var start = end
        while (start > 0 && source[start - 1].isJavaIdentifierPart()) start--
        if (start == end) return null
        return source.substring(start, end)
    }

    /**
     * Vrai si des MODIFICATEURS de déclaration précèdent la position
     * (``private``, ``public``, ``static``, ``final``…) : la chaîne
     * complète est remontée (`private final |`). Vrai aussi pour les
     * locales `final` — la variante CHAMP y produit une déclaration locale
     * valide, classification identique.
     */
    private fun afterModifiers(source: String, position: Int): Boolean {
        var end = position
        var vuModifier = false
        while (true) {
            while (end > 0 && source[end - 1].isWhitespace()) end--
            var start = end
            while (start > 0 && source[start - 1].isJavaIdentifierPart()) start--
            if (start == end) return vuModifier
            if (source.substring(start, end) !in MODIFIERS_DECLARATION) return vuModifier
            vuModifier = true
            end = start
        }
    }

    /** Vrai si la position ouvre une liste d'arguments/paramètres (`(` ou `,`). */
    private fun opensList(source: String, position: Int): Boolean {
        var i = position
        while (i > 0 && source[i - 1].isWhitespace()) i--
        if (i == 0) return false
        val c = source[i - 1]
        return c == '(' || c == ','
    }

    /** Vrai si la position suit immédiatement un point d'accès membre. */
    private fun afterPoint(source: String, position: Int): Boolean {
        var i = position
        while (i > 0 && source[i - 1].isWhitespace()) i--
        return i > 0 && source[i - 1] == '.'
    }

    /**
     * Vrai si la position est en zone de TOP LEVEL (v1.1.6) : profondeur
     * d'accolades ZÉRO du début du texte jusqu'à la position (chaînes,
     * caractères et commentaires franchis — le caret lui-même hors
     * littéral/commentaire), ET hors d'une TÊTE de déclaration (le nom ou
     * la clause d'une déclaration en cours — `class Fo|`, `extends B|`,
     * `import an|` — n'est pas une position de mot-clé : la cascade y a
     * déjà dû capturer TYPE/IMPORT, la garde verrouille le recovery), ET
     * pas après un point (un accès membre d'initialiseur de champ vit
     * aussi à profondeur zéro).
     *
     * @param source le texte (réduit ou non — la zone de top level n'est
     *   jamais coupée par la réduction).
     * @param debutMarqueur le début de l'identifiant tapé.
     * @return vrai ssi le repli TOP_NIVEAU s'applique.
     */
    private fun isPositionTopLevel(source: String, startMarker: Int): Boolean {
        var depth = 0
        var inChain = false
        var inCaractere = false
        var inLine = false
        var inBloc = false
        val bound = startMarker.coerceIn(0, source.length)
        var i = 0
        while (i < bound) {
            val c = source[i]
            if (inChain) {
                if (c == '"' && source[i - 1] != '\\') inChain = false
            } else if (inCaractere) {
                if (c == '\'' && source[i - 1] != '\\') inCaractere = false
            } else if (inLine) {
                if (c == '\n') inLine = false
            } else if (inBloc) {
                if (c == '*' && i + 1 < bound && source[i + 1] == '/') {
                    inBloc = false
                    i++ // consomme le '/' fermant
                }
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    '/' -> if (i + 1 < bound) {
                        when (source[i + 1]) {
                            '/' -> { inLine = true; i++ }
                            '*' -> { inBloc = true; i++ }
                        }
                    }
                    '{' -> depth++
                    '}' -> if (depth > 0) depth--
                }
            }
            i++
        }
        if (inChain || inCaractere || inLine || inBloc) return false
        if (depth != 0) return false
        // Tête de déclaration en cours : le mot précédent est un mot-clé
        // structural — la position porte un NOM ou une clause, pas un
        // mot-clé de déclaration.
        if (wordPrevious(source, startMarker) in TETES_DECLARATION) return false
        // Accès membre (initialiseur de champ à profondeur zéro).
        if (afterPoint(source, startMarker)) return false
        return true
    }

    /**
     * Queue équilibrée (la 5e forme du domaine, portée ici sans le `()`
     * après point : la branche FieldReference du classificateur capture
     * l'accès membre non appelé, là où le domaine devait matérialiser un
     * MessageSend). Referme les parenthèses/accolades/crochets OUVERTS
     * dans la tête (du plus interne au plus externe) et termine par «;».
     */
    private fun queueEquilibree(head: String): String {
        val stack = ArrayDeque<Char>()
        var inChain = false
        var inCaractere = false
        var escaped = false
        for (c in head) {
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\') {
                escaped = true
                continue
            }
            if (inChain) {
                if (c == '"') inChain = false
                continue
            }
            if (inCaractere) {
                if (c == '\'') inCaractere = false
                continue
            }
            when (c) {
                '"' -> inChain = true
                '\'' -> inCaractere = true
                '(', '[', '{' -> stack.addLast(c)
                ')', ']', '}' -> if (stack.isNotEmpty()) stack.removeLast()
            }
        }
        val fermetures = stack.reversed().joinToString("") { opening ->
            when (opening) {
                '(' -> ")"
                '[' -> "]"
                else -> "}"
            }
        }
        return ";$fermetures"
    }

    /**
     * Préfixe identifiant juste avant le caret.
     *
     * @param source le texte source.
     * @param offset la position du caret.
     * @return le préfixe (éventuellement vide).
     */
    public fun prefixIdentifiant(source: String, offset: Int): String {
        var start = offset.coerceAtMost(source.length)
        while (start > 0 && source[start - 1].isJavaIdentifierPart()) {
            start--
        }
        return source.substring(start, offset.coerceAtMost(source.length))
    }

    /**
     * Récepteur TEXTUEL d'une complétion membre : remonte depuis la fin du
     * préfixe — espace(s), puis `.` attendu, puis l'expression qualifiée
     * (identifiants, points, crochets/parenthèses fermants).
     *
     * @param source le texte source.
     * @param finPrefixe l'offset de FIN du préfixe (début de la zone à sonder).
     * @return le texte du récepteur (`s`, `binding.titre`, `String`), ou null
     *   si aucun point ne précède (complétion de nom, pas de membre).
     */
    public fun receiverTextual(source: String, endPrefix: Int): String? {
        var i = endPrefix
        while (i > 0 && source[i - 1].isWhitespace()) i--
        if (i == 0 || source[i - 1] != '.') return null
        i-- // le point
        val end = i
        var depth = 0
        while (i > 0) {
            val c = source[i - 1]
            if (c == ')' || c == ']' || c == '}') {
                depth++
                i--
            } else if (c == '(' || c == '[' || c == '{') {
                if (depth == 0) break
                depth--
                i--
            } else if (depth == 0 && (c.isJavaIdentifierPart() || c == '.')) {
                i--
            } else if (depth > 0) {
                i--
            } else {
                break
            }
        }
        val receiver = source.substring(i, end).trim('.')
        return receiver.ifEmpty { null }
    }

    /** Vrai si le texte est un préfixe de PAQUET du classpath (sources → jars → jrt). */
    private fun isPrefixPkg(text: String): Boolean {
        if (text.isEmpty()) return false
        if (environment.cachePresence.isPkg(text)) return true
        if (environment.cacheLocation.isPkg(text)) return true
        if (environment.accesJrt?.isPkg(text) == true) return true
        return false
    }

    /**
     * FQCN d'un NOM DE TYPE résolu comme TYPE VISIBLE (imports, paquet
     * courant, java.lang) — l'épreuve du qualifier DE TYPE (fiche 020) ;
     * résolution par l'environnement (caches négatifs), SANS index complet.
     *
     * Les qualifiers IMBRIQUÉS (`R.layout`, `Build.VERSION`) sont portés par
     * le premier segment (résolu comme nom simple) puis chaînés en
     * imbriqués `$` (`com.example.monip.R$layout`) — la forme attendue par
     * [ServiceCompletion.membresStatiques] et [EnvironnementNoms.trouverFqcn]
     * (retombe sur le fichier de l'englobant en sources, entrée exacte en
     * jars). Sans CE chemin, la complétion statique imbriquée rendait une
     * liste vide — `R.layout.a|` ne proposait rien (retours appareil du
     * 31/10/2026, banc S09).
     *
     * @param nom le nom candidat (simple `TextView` ou imbriqué `R.layout`).
     * @param arbre l'arbre original (imports de l'unité).
     * @return le FQCN du type (forme `$` pour les imbriqués), ou null si le
     *   nom n'est pas un type visible.
     */
    private fun fqcnOfNameType(name: String, tree: CompilationUnitDeclaration?): String? {
        if (name.isEmpty()) return null
        if (!name.contains('.')) return fqcnOfNameSimple(name, tree)
        val segments = name.split('.')
        var current = fqcnOfNameSimple(segments.first(), tree) ?: return null
        for (segment in segments.drop(1)) {
            current = "$current\$$segment"
            if (!typeResolvable(current)) return null
        }
        return current
    }

    /**
     * Épreuve d'existence d'un type (imbriqué compris) : l'entrée EXACTE
     * d'abord (jars — `R$layout` y vit en entrée propre), puis le FICHIER
     * ENGLOBANT en sources (un imbriqué source vit dans le `.java` de son
     * englobant — miroir du repli interne de [EnvironnementNoms.trouver]).
     *
     * @param fqcn le FQCN candidat (forme `$` pour les imbriqués).
     * @return vrai ssi le type est résolvable dans l'environnement.
     */
    private fun typeResolvable(fqcn: String): Boolean {
        if (environment.findFqcn(fqcn) != null) return true
        val positionDollar = fqcn.lastIndexOf('$')
        if (positionDollar > 0) {
            val englobant = fqcn.substring(0, positionDollar)
            if (englobant.contains('.') && environment.findFqcn(englobant) != null) return true
        }
        return false
    }

    /**
     * FQCN d'un nom SIMPLE résolu comme type visible — le cœur historique
     * de [fqcnDuNomType] (paquet courant, java.lang, imports).
     *
     * @param nom le nom simple candidat (jamais qualifié).
     * @param arbre l'arbre original (imports de l'unité).
     * @return le FQCN du type, ou null si le nom n'est pas un type visible.
     */
    private fun fqcnOfNameSimple(name: String, tree: CompilationUnitDeclaration?): String? {
        val candidates = mutableListOf<String>()
        tree?.currentPackage?.let { ref ->
            val pkg = ref.tokens.joinToString(".") { String(it) }
            if (pkg.isNotEmpty()) candidates.add("$pkg.$name")
        }
        candidates.add("java.lang.$name")
        if (tree != null) {
            for (import in tree.imports ?: emptyArray()) {
                if (import.isStatic) continue
                val fqn = import.tokens.joinToString(".") { String(it) }
                if (fqn.endsWith(".*")) {
                    candidates.add("${fqn.removeSuffix(".*")}.$name")
                } else if (fqn.endsWith(".$name")) {
                    candidates.add(fqn)
                }
            }
        }
        return candidates.firstOrNull { fqcn -> environment.findFqcn(fqcn) != null }
    }

    /**
     * Type RÉSOLU d'un récepteur d'instance : retrouve dans l'arbre original
     * le nœud dont la plage correspond au texte du récepteur et lit son type
     * résolu.
     */
    private fun typeOfReceiver(tree: CompilationUnitDeclaration, receiver: String, endReceiver: Int): TypeBinding? {
        val start = endReceiver - receiver.length
        if (start < 0) return null
        val collector = object : ReadAst.VisitorResilient() {
            var type: TypeBinding? = null
            override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: BlockScope?): Boolean {
                if (node.sourceStart == start && node.sourceEnd + 1 == endReceiver) {
                    type = try {
                        node.resolvedType
                    } catch (_: Exception) {
                        null
                    }
                }
                return true
            }

            override fun visitReferenceSimple(node: SingleNameReference, scope: BlockScope?): Boolean {
                if (node.sourceStart == start && node.sourceEnd + 1 == endReceiver) {
                    type = try {
                        node.resolvedType
                    } catch (_: Exception) {
                        null
                    }
                }
                return true
            }

            override fun visitSending(node: MessageSend, scope: BlockScope?): Boolean {
                if (node.sourceStart == start && node.sourceEnd + 1 == endReceiver) {
                    type = try {
                        node.resolvedType
                    } catch (_: Exception) {
                        null
                    }
                }
                return true
            }

            override fun visitReferenceField(node: FieldReference, scope: BlockScope?): Boolean {
                if (node.sourceStart == start && node.sourceEnd + 1 == endReceiver) {
                    type = try {
                        node.resolvedType
                    } catch (_: Exception) {
                        null
                    }
                }
                return true
            }
        }
        try {
            tree.traverse(collector, tree.scope)
        } catch (_: Exception) {
            // arbre cassé : pas de type
        }
        return collector.type
    }

    // ------------------------------------------------------------------ //
    // Visiteur de chemin
    // ------------------------------------------------------------------ //

    /**
     * Collecteur du CHEMIN d'ancêtres du marqueur : chaque nœud STRUCTUREL
     * couvrant la position du marqueur est empilé (extérieur → intérieur).
     * La descente n'est jamais élaguée : les plages de l'AST en recovery
     * peuvent mentir, le coût est borné par la taille de l'unité.
     */
    private inner class PathMarker(private val marker: Int) : ASTVisitor() {

        val path = mutableListOf<ASTNode>()

        private fun considerer(node: ASTNode, endDecl: Int = node.sourceEnd): Boolean {
            val ok = try {
                node.sourceStart in 0..marker && endDecl + 1 >= marker
            } catch (_: Exception) {
                false
            }
            if (ok && node !is CompilationUnitDeclaration) path.add(node)
            return true
        }

        override fun visit(importReference: ImportReference, scope: CompilationUnitScope?): Boolean = considerer(importReference)
        override fun visit(typeDeclaration: TypeDeclaration, scope: CompilationUnitScope?): Boolean = considerer(typeDeclaration, typeDeclaration.declarationSourceEnd)
        override fun visit(typeDeclaration: TypeDeclaration, scope: ClassScope?): Boolean = considerer(typeDeclaration, typeDeclaration.declarationSourceEnd)
        override fun visit(methodDeclaration: MethodDeclaration, scope: ClassScope?): Boolean = considerer(methodDeclaration, methodDeclaration.declarationSourceEnd)
        override fun visit(fieldDeclaration: FieldDeclaration, scope: MethodScope?): Boolean = considerer(fieldDeclaration, fieldDeclaration.declarationSourceEnd)
        override fun visit(localDeclaration: LocalDeclaration, scope: BlockScope?): Boolean = considerer(localDeclaration, localDeclaration.declarationSourceEnd)
        override fun visit(argument: Argument, scope: BlockScope?): Boolean = considerer(argument, argument.declarationSourceEnd)
        override fun visit(allocation: AllocationExpression, scope: BlockScope?): Boolean = considerer(allocation)
        override fun visit(qualifiedNameReference: QualifiedNameReference, scope: BlockScope?): Boolean = considerer(qualifiedNameReference)
        override fun visit(singleNameReference: SingleNameReference, scope: BlockScope?): Boolean = considerer(singleNameReference)
        override fun visit(fieldReference: FieldReference, scope: BlockScope?): Boolean = considerer(fieldReference)
        override fun visit(messageSend: MessageSend, scope: BlockScope?): Boolean = considerer(messageSend)
        override fun visit(tryStatement: TryStatement, scope: BlockScope?): Boolean = considerer(tryStatement)
        override fun visit(switchStatement: SwitchStatement, scope: BlockScope?): Boolean = considerer(switchStatement)
        override fun visit(caseStatement: CaseStatement, scope: BlockScope?): Boolean = considerer(caseStatement)
        // V-C3 (ADR 0026 (a)) : les ancêtres PORTEURS DE TYPE ATTENDU —
        // affectation, retour, ternaire, cast, lambda — rejoignent le chemin.
        override fun visit(assignment: org.eclipse.jdt.internal.compiler.ast.Assignment, scope: BlockScope?): Boolean = considerer(assignment)
        override fun visit(returnStatement: org.eclipse.jdt.internal.compiler.ast.ReturnStatement, scope: BlockScope?): Boolean = considerer(returnStatement)
        override fun visit(conditionalExpression: org.eclipse.jdt.internal.compiler.ast.ConditionalExpression, scope: BlockScope?): Boolean = considerer(conditionalExpression)
        override fun visit(castExpression: org.eclipse.jdt.internal.compiler.ast.CastExpression, scope: BlockScope?): Boolean = considerer(castExpression)
        override fun visit(lambda: org.eclipse.jdt.internal.compiler.ast.LambdaExpression, scope: BlockScope?): Boolean = considerer(lambda)
        override fun visit(markerAnnotation: MarkerAnnotation, scope: BlockScope?): Boolean = considerer(markerAnnotation)
        override fun visit(normalAnnotation: NormalAnnotation, scope: BlockScope?): Boolean = considerer(normalAnnotation)
        override fun visit(singleMemberAnnotation: SingleMemberAnnotation, scope: BlockScope?): Boolean = considerer(singleMemberAnnotation)
        override fun visit(memberValuePair: MemberValuePair, scope: BlockScope?): Boolean = considerer(memberValuePair)
        override fun visit(singleTypeReference: SingleTypeReference, scope: BlockScope?): Boolean = considerer(singleTypeReference)
        override fun visit(singleTypeReference: SingleTypeReference, scope: ClassScope?): Boolean = considerer(singleTypeReference)
        override fun visit(qualifiedTypeReference: QualifiedTypeReference, scope: BlockScope?): Boolean = considerer(qualifiedTypeReference)
        override fun visit(qualifiedTypeReference: QualifiedTypeReference, scope: ClassScope?): Boolean = considerer(qualifiedTypeReference)
    }

    public companion object {
        /**
         * Identifiant-marqueur du splice (même invention que le pipeline du
         * domaine — ADR 0012 cite le marqueur `__codeide_completion__`) :
         * remplacé par le préfixe, il occupe la position grammaticale que
         * le token complété occupera.
         */
        public const val MARKER: String = "__codeide_completion__"

        /**
         * Modificateurs de déclaration (gating de la variante CHAMP) :
         * précédés d'au moins un d'eux, le marqueur est la position de
         * TYPE d'une déclaration champ/locale en cours de frappe.
         */
        private val MODIFIERS_DECLARATION: Set<String> = setOf(
            "public", "private", "protected", "static", "final", "transient",
            "volatile", "abstract", "default", "native", "synchronized", "strictfp",
        )

        /**
         * Têtes de déclaration (garde du repli TOP_NIVEAU, v1.1.6) : quand
         * l'un de ces mots précède immédiatement la position, le token tapé
         * porte un NOM, une CLAUSE ou un CHEMIN DE PAQUET — jamais un
         * mot-clé de déclaration. `new` y figure aussi (allocation en
         * initialiseur de champ à profondeur zéro — capturée par la cascade
         * TYPE, la garde verrouille le recovery).
         */
        private val TETES_DECLARATION: Set<String> = setOf(
            "package", "import", "class", "interface", "enum", "record",
            "extends", "implements", "permits", "new",
        )
    }
}
