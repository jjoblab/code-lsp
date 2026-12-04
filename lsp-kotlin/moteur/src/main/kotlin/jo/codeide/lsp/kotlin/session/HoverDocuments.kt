// CodeIDE — survol S2 d'un document Kotlin (module :kotlin, étage 1 vague
// 1b). Code NEUF jjoblab (clean-room — contrat : fiche 049 du cahier : « la
// KDoc du document courant accompagne la signature (S2) », « survol sans
// KDoc : documentation absente, signature seule », « rafraichirSources : une
// déclaration externe devient resolvable (L1) »). Chaîne conservatrice :
// document courant → documents ouverts → scan des racines.
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.HoverKotlin
import jo.codeide.lsp.kotlin.documentation.DocumentationKotlin
import jo.codeide.lsp.kotlin.parse.TokenRaw
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.FabriqueKt
import jo.codeide.lsp.kotlin.parse.kt.KtClass
import jo.codeide.lsp.kotlin.parse.kt.KtDeclaration
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.KtFunction
import jo.codeide.lsp.kotlin.parse.kt.KtProperty
import jo.codeide.lsp.kotlin.resolve.Couches
import jo.codeide.lsp.kotlin.resolve.MarcheTypee
import jo.codeide.lsp.kotlin.resolve.MemberChainJvm
import jo.codeide.lsp.kotlin.resolve.TypeValue
import jo.codeide.lsp.kotlin.resolve.TypingBound
import jo.codeide.lsp.kotlin.resolve.UniversPreuves
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Calcul du survol d'un point du document (pur — aucun état, appelé sous
 * verrou de lecture).
 *
 * ## Chaîne conservatrice (fiche 049)
 *
 * Le caret désigne un IDENTIFIANT (site de déclaration ou référence) ; la
 * déclaration visée se cherche par :
 * 1. le document COURANT — la déclaration dont le jeton nom est désigné,
 *    puis la première déclaration portant ce nom (ord re du document) ;
 * 2. les AUTRES documents ouverts de la session (ordre d'ouverture) ;
 * 3. les déclarations EXTERNES du scan des racines (après
 *    [SessionLangageKotlin.rafraichirSources]).
 *
 * Introuvable ⇒ `null` (silence honnête D3). La signature rendue est la
 * forme écrite conservatrice de la déclaration ; la documentation est le
 * KDoc qui la précède IMMÉDIATEMENT (un commentaire simple ne compte pas).
 */
internal object HoverDocuments {

    /**
     * Rend le survol au point demandé.
     *
     * @param cible le document ouvert visé par la requête ;
     * @param autres les autres documents ouverts de la session (ordre
     * d'ouverture — les documents ouverts dominent le scan) ;
     * @param scan le scan des racines publié (L1) — `null` tant qu'aucun
     * rafraichirSources n'a abouti ;
     * @param deplacement l'offset du caret dans le texte du document ;
     * @return le survol (signature + KDoc éventuelle) ; `null` si le caret
     * ne désigne aucun identifiant résolvable.
     */
    internal fun hover(
        target: DocumentOpened,
        others: List<Pair<String, DocumentOpened>>,
        scan: ScanSources?,
        move: Int,
        univers: UniversPreuves? = null,
    ): HoverKotlin? {
        val identifiant = tokenIdentifierA(target.tree.node, move) ?: return null
        val name = identifiant.text

        // 1. Document courant : site de déclaration, puis première
        // déclaration du même nom (ordre du document, récursif) — une
        // déclaration tronquée ne se rend pas, la chaîne CONTINUE.
        val declarationsCourantes = declarationsRecursives(target.tree)
        val auSite = declarationsCourantes.firstOrNull { declaration ->
            tokenName(declaration)?.let { it.start == identifiant.start && it.end == identifiant.end } == true
        }
        rendered(auSite, target.tree.node.comments)?.let { return it }
        val current = declarationsCourantes.firstOrNull { it.name() == name }
        rendered(current, target.tree.node.comments)?.let { return it }

        // 2. Autres documents ouverts (ordre d'ouverture) — CHANTIER L :
        // l'ORIGINE voyage (le hover rend « Défini dans … » — le saut à
        // la source reste textDocument/definition, le lien INFORMATIF).
        for ((uriOther, document) in others) {
            val declaration = declarationsRecursives(document.tree).firstOrNull { it.name() == name }
            rendered(declaration, document.tree.node.comments, origineReadable(uriOther))?.let { return it }
        }

        // 3. Déclarations externes du scan (L1).
        val externe = scan?.declaration(name)
        if (externe != null) {
            // Garde D3 (ADR 0208, fiche 045) : la KDoc tierce voyage avec
            // le SNAPSHOT du scan — un fichier déclarant DISPARU depuis ne
            // la sert plus (signature seule, jamais d'exception) ; une URI
            // non-fichier (fixture) ne se vérifie pas : la KDoc reste.
            val documentation = externe.documentation?.takeIf { fileDeclaringReadable(externe.uri) }
            // CHANTIER L — l'origine du scan (chemin déclarant lisible).
            return HoverKotlin(
                signature = externe.signature,
                documentation = documentation,
                origine = origineReadable(externe.uri),
            )
        }

        // 3-bis. Les APPELABLES de premier niveau du CLASSPATH (vague 2e —
        // fiche 025 : « survol d'un appelable top-level du classpath
        // (println) ») : l'index porte nom, paramètres et retour — la
        // signature dépouillée + le package déclarant entre parenthèses
        // (miroir du rendu des membres JVM, propriétaire déclarant).
        // La visibilité suit la PORTÉE Kotlin : paquet du document, paquets
        // IMPORTÉS (l'import écrit rend l'appelable visible, miroir du
        // correctif signature) et paquets par défaut.
        univers?.index?.let { index ->
            val visiblePkgs = HashSet<String>(UniversPreuves.PKGS_DEFAUT)
            visiblePkgs.add(univers.pkg)
            for (directive in target.tree.imports()) {
                val path = directive.nameQualifie() ?: continue
                visiblePkgs.add(
                    if (directive.isJoker()) path else path.substringBeforeLast('.', ""),
                )
            }
            val visibleSameName = index.topPerName(name).filter { it.pkg in visiblePkgs }
            // CHANTIER B : la candidate dont le RÉCEPTEUR d'extension
            // correspond au type du récepteur au caret PRIME (miroir
            // quick-doc — `nombres.map` rend List.map, pas la première
            // candidate alphabétique Result.map) ; sans démonstration, la
            // première candidate reste (comportement d'avant).
            val typeAuCaret = typeReceiverAuCaret(target, univers, identifiant.start)
            val visible = visibleSameName.firstOrNull { candidate ->
                typeAuCaret != null &&
                    candidate.receiver != null &&
                    receiverCompatible(candidate.receiver, typeAuCaret)
            } ?: visibleSameName.firstOrNull()
            if (visible != null) {
                val parameters = visible.parameters.joinToString(", ") { parameter ->
                    if (parameter.type == null) {
                        parameter.name.orEmpty()
                    } else {
                        "${parameter.name.orEmpty()}: ${parameter.type}"
                    }
                }
                val kind = if (visible.kind == jo.codeide.lsp.kotlin.index.KindCallable.PROPERTY) "val" else "fun"
                val result = visible.typeResult?.let { ": $it" }.orEmpty()
                // CHANTIER B (parité quick-doc Android Studio) : le
                // récepteur d'EXTENSION s'écrit avant le nom (`fun
                // Modifier.padding(…)`) et les SURCHARGES se comptent —
                // le quick-doc rend la famille, pas seulement la première
                // candidate.
                val receiver = visible.receiver?.let { "${it.substringAfterLast('.')}." } ?: ""
                val overloads = if (visibleSameName.size > 1) {
                    " — ${visibleSameName.size} surcharges"
                } else {
                    ""
                }
                return HoverKotlin(
                    signature = "$kind ${receiver}${visible.name}($parameters)$result",
                    documentation = "(${visible.pkg})$overloads",
                )
            }
        }

        // 3-ter. La FICHE STRUCTURELLE d'un type du CLASSPATH (étage 6 —
        // fiche 018 : genre, héritage direct, interfaces, constantes,
        // champs publics, plafonds) : le nom désigné résout en TYPE ÉCRIT
        // de bibliothèque (import ou défaut) et la vue JVM le sert —
        // l'en-tête voyage en signature, les sections en documentation.
        val typeClasspath = univers?.resolveTypeEcrit(name)
        if (typeClasspath is TypeValue.Jvm) {
            univers.viewJvm?.let { view -> CarteTypeClasspath.carte(view, typeClasspath.fqcn) }?.let { return it }
        }

        // 4. Résolution des membres HÉRITÉS de bibliothèque (vague 2c —
        // fiche 040 : le survol IMPLICITE `layoutInflater` rend `val
        // layoutInflater: LayoutInflater` avec son propriétaire déclarant,
        // le survol QUALIFIÉ `this.layoutInflater` rend le même — miroir
        // Android Studio).
        return univers?.let { hoverMemberInherited(target, it, identifiant, name) }
    }

    /**
     * Le survol d'un membre HÉRITÉ de bibliothèque (vague 2c — fiche 040)
     * : l'identifiant désigné est un SÉLECTEUR sur récepteur typé
     * (`this.layoutInflater`, `layoutInflater.inflate`) ou un NOM NU de
     * membre implicite (`layoutInflater` dans une Activity) — la vue JVM
     * rend la signature dépouillée du descripteur et le PROPRIÉTAIRE
     * déclarant.
     *
     * @param cible le document ouvert visé ;
     * @param univers l'univers des preuves (modèle + vue JVM) ;
     * @param identifiant le jeton désigné ;
     * @param nom le nom du membre.
     * @return le survol ; `null` si la référence ne résout pas à un membre
     * de bibliothèque (silence honnête D3).
     */
    /**
     * Le TYPE du récepteur d'un sélecteur qualifié au caret (chantier B) :
     * `nombres.map` rend le type de `nombres` — la matière du choix de la
     * candidate d'extension ; `null` hors sélecteur qualifié ou récepteur
     * non typable (silence, la première candidate reste).
     */
    private fun typeReceiverAuCaret(
        target: DocumentOpened,
        univers: UniversPreuves,
        move: Int,
    ): TypeValue? {
        val qualifiee = qualifieeCouvrante(target.tree.node, move) ?: return null
        val receiver = qualifiee.children.firstOrNull() ?: return null
        if (receiver.end > move) return null
        val region = regionContenant(target.tree.node, move)
        val link = MarcheTypee.Link(tree = target.tree, univers = univers, region = region)
        val stack = Couches.aPosition(target.tree, univers, link, move)
        return TypingBound.typeOfLexpression(receiver, univers, link, stack)
    }

    /**
     * Le récepteur d'extension candidat est-il COMPATIBLE avec le type au
     * caret (chantier B) : égalité du FQCN/nom simple OU hiérarchie des
     * BUILTINS (`List` reçoit les extensions de `Iterable` — le récepteur
     * décodé de map est kotlin.collections.Iterable) ; la sur-tolérance
     * n'engage que le CHOIX d'une candidate, jamais une preuve.
     */
    private fun receiverCompatible(receiverCandidate: String, type: TypeValue): Boolean {
        val fqcn = when (type) {
            is TypeValue.Jvm -> type.fqcn
            is TypeValue.Project -> type.type.fqcn
        }
        if (receiverCandidate == fqcn ||
            receiverCandidate.substringAfterLast('.') == fqcn.substringAfterLast('.')
        ) {
            return true
        }
        // La hiérarchie des builtins : le type au caret REÇOIT les
        // extensions portées par ses ancêtres (List → Iterable).
        return UniversPreuves.HIERARCHY_BUILTINS[fqcn].orEmpty().any { ancestor ->
            ancestor == receiverCandidate ||
                ancestor.substringAfterLast('.') == receiverCandidate.substringAfterLast('.')
        }
    }

    private fun hoverMemberInherited(
        target: DocumentOpened,
        univers: UniversPreuves,
        identifiant: TokenRaw,
        name: String,
    ): HoverKotlin? {
        val view = univers.viewJvm ?: return null
        val region = regionContenant(target.tree.node, identifiant.start)
        val link = MarcheTypee.Link(tree = target.tree, univers = univers, region = region)
        val stack = Couches.aPosition(target.tree, univers, link, identifiant.start)

        // La référence désignée : SÉLECTEUR d'une expression qualifiée (le
        // récepteur AVANT elle) ou NOM NU implicite.
        val qualifiee = qualifieeCouvrante(target.tree.node, identifiant.start)
        val receiver: NodeTree? = qualifiee?.children?.firstOrNull()
        val typeReceiver: TypeValue? = if (
            receiver != null && receiver.end <= identifiant.start
        ) {
            TypingBound.typeOfLexpression(receiver, univers, link, stack)
        } else {
            // Nom NU : le récepteur implicite — la pile rend le membre.
            val member = stack.member(name) ?: return null
            val link = member.linkJvm ?: return null
            val chain = view.memberChain(univers.mapeJvm(link), name) ?: return null
            return renderedMemberJvm(chain.owner, chain, name)
        }

        val fqcn = when (typeReceiver) {
            is TypeValue.Jvm -> typeReceiver.fqcn
            is TypeValue.Project -> {
                // Récepteur PROJET : le membre peut vivre sur un maillon JVM
                // de la clôture (`this.layoutInflater` dans une Activity
                // projet — le lien porte le propriétaire déclarant).
                val member = univers.clotureOf(typeReceiver.type)?.member(name) ?: return null
                val link = member.linkJvm ?: return null
                val chain = view.memberChain(univers.mapeJvm(link), name) ?: return null
                return renderedMemberJvm(chain.owner, chain, name)
            }
            null -> return null
        }
        val chain = view.memberChain(univers.mapeJvm(fqcn), name)
            // Le COMPAGNON du classpath (vague 2d — fiche 024 : le survol
            // de `UInt.MAX_VALUE` lit le champ STATIQUE du compagnon —
            // `fqcn$Companion`, la classe manquante rend `null` d'elle-même).
            ?: view.memberChain(univers.mapeJvm(fqcn) + "\$Companion", name)
            ?: return null
        return renderedMemberJvm(chain.owner, chain, name)
    }

    /**
     * Le rendu d'un membre JVM (vague 2c — fiche 040) : `val x: T`,
     * `var x: T` (getter+setter/setter seul) ou `fun x(A, B): R`, suivi du
     * PROPRIÉTAIRE déclarant entre parenthèses.
     */
    private fun renderedMemberJvm(owner: String, chain: MemberChainJvm, name: String): HoverKotlin? {
        val signature = chain.propertyDerivee?.let { derivee ->
            val kind = if (derivee.isVar) "var" else "val"
            "$kind $name: ${typeSimple(derivee.typeFqcn)}"
        } ?: chain.signatures.firstOrNull()?.let { signature ->
            if (signature.isField) {
                "var $name: ${typeSimple(signature.result)}"
            } else {
                val parameters = signature.parameters?.joinToString(", ") { typeSimple(it) }.orEmpty()
                val result = signature.result?.let { typeSimple(it) } ?: "Unit"
                "fun $name($parameters): $result"
            }
        } ?: return null
        return HoverKotlin(signature = "$signature ($owner)", documentation = null)
    }

    /** Le nom SIMPLE d'affichage d'un FQCN (`android.view.LayoutInflater` → `LayoutInflater`). */
    private fun typeSimple(fqcn: String?): String =
        fqcn?.substringAfterLast('.')?.substringAfterLast('$')?.ifEmpty { fqcn } ?: "?"

    /** La plus profonde expression qualifiée couvrant la position (ou `null`). */
    private fun qualifieeCouvrante(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION ||
                node.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** La plus profonde déclaration FUN/PROPERTY couvrant la position (ou `null`). */
    private fun regionContenant(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.FUN || node.kind == KtNodeTypes.PROPERTY) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    // ------------------------------------------------------------------
    // Rendu : signature et documentation.
    // ------------------------------------------------------------------

    /**
     * Le fichier déclarant d'une déclaration du scan est-il encore LISIBLE
     * (garde D3 — ADR 0208) : une URI `file:` se vérifie par existence ;
     * toute autre forme (fixture, schéma inconnu) ne se vérifie PAS — la
     * documentation reste servie (conservateur honnête).
     *
     * @param uri l'URI de la déclaration externe ;
     * @return `true` si le fichier existe (ou si l'URI n'est pas vérifiable).
     */
    private fun fileDeclaringReadable(uri: String): Boolean {
        if (!uri.startsWith("file:")) return true
        return try {
            java.io.File(java.net.URI(uri)).isFile
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Rend le survol d'une déclaration IN-VIVO (document ouvert) : signature
     * + KDoc qui précède.
     *
     * La documentation passe par le MOTEUR DE KDOC repris R8 (étage 5
     * vague 5b — fiche 007 : lex + parse KDocParser vendorés, rendu
     * texte neutre, sections libres et tags) ; le KDoc d'une déclaration
     * du SCAN externe voyage avec le SNAPSHOT (rendu au scan, inchangé).
     *
     * @param declaration la déclaration visée (`null` admis — rend `null`) ;
     * @param commentaires les jetons de commentaire du document la portant ;
     * @return le survol ; `null` si la déclaration est absente ou tronquée
     * sans nom (conservateur — elle ne se rend pas).
     */
    private fun rendered(
        declaration: KtDeclaration?,
        comments: List<TokenRaw>,
        origine: String? = null,
    ): HoverKotlin? {
        val signature = renderedSignature(declaration ?: return null) ?: return null
        val documentation = DocumentationKotlin.kdocOf(declaration, comments)
        return HoverKotlin(signature = signature, documentation = documentation, origine = origine)
    }

    /**
     * Rend la SIGNATURE écrite conservatrice d'une déclaration : la forme
     * lisible de son en-tête (corps et initialiseurs exclus).
     *
     * @param declaration la déclaration à rendre ;
     * @return la signature (par ex. `fun saluer(destinataire: String):
     * String`, `class Serviteur`, `val nom: String`) ; `null` si la
     * déclaration est tronquée sans nom.
     */
    internal fun renderedSignature(declaration: KtDeclaration): String? {
        val name = declaration.name() ?: return null
        return when (declaration) {
            is KtFunction -> renderedFunction(declaration, name)
            is KtProperty -> renderedProperty(declaration, name)
            is KtClass -> renderedClass(declaration, name)
            else -> name
        }
    }

    /**
     * Rend la signature d'une fonction : récepteur éventuel, paramètres et
     * type de retour écrits.
     *
     * @param fonction la fonction à rendre ;
     * @param nom le nom déjà lu de la fonction ;
     * @return par ex. `fun Int.double(): Int`.
     */
    private fun renderedFunction(function: KtFunction, name: String): String {
        val children = function.node.children
        val listParameters = children.firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
        val receiver = children
            .takeWhile { it.kind != KtNodeTypes.VALUE_PARAMETER_LIST }
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
        val result = children
            .dropWhile { it.kind != KtNodeTypes.VALUE_PARAMETER_LIST }
            .drop(1)
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }

        val parameters = listParameters?.children
            ?.filter { it.kind == KtNodeTypes.VALUE_PARAMETER }
            ?.joinToString(", ") { parameter ->
                val nameParameter = parameter.tokensPropres
                    .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text.orEmpty()
                val type = parameter.children
                    .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }?.textCanonique
                if (type == null) nameParameter else "$nameParameter: $type"
            }.orEmpty()

        // V-E3 (ADR 0128/0129) — le CONTEXTE du plugin prouvé par écrit :
        // `suspend` (modificateur écrit) et `@Composable` (annotation
        // ÉCRITE résolue par import — la signature du survol les porte,
        // miroir Android Studio qui les montre en tête).
        val prefixes = mutableListOf<String>()
        val suspended = function.node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .any { list -> list.children.any { it.kind == KtTokens.SUSPEND_MODIFIER } }
        if (suspended) prefixes.add("suspend ")
        val composable = function.node.children
            .filter { it.kind == KtNodeTypes.MODIFIER_LIST }
            .flatMap { list -> list.children }
            .any { it.kind == KtNodeTypes.ANNOTATION_ENTRY && it.textCanonique.contains("Composable") }
        if (composable) prefixes.add("@Composable ")
        val construction = StringBuilder(prefixes.joinToString("")).append("fun ")
        if (receiver != null) construction.append(receiver.textCanonique).append('.')
        construction.append(name).append('(').append(parameters).append(')')
        if (result != null) construction.append(": ").append(result.textCanonique)
        return construction.toString()
    }

    /**
     * Rend la signature d'une propriété : mot-clé, nom et type écrit.
     *
     * @param propriete la propriété à rendre ;
     * @param nom le nom déjà lu de la propriété ;
     * @return par ex. `val nom: String` (type absent si non écrit).
     */
    private fun renderedProperty(property: KtProperty, name: String): String {
        val wordKey = property.node.tokensPropres
            .firstOrNull { it.kind == KtTokens.VAL_KEYWORD || it.kind == KtTokens.VAR_KEYWORD }
            ?.text ?: "val"
        val type = property.node.children
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }?.textCanonique
        return if (type == null) "$wordKey $name" else "$wordKey $name: $type"
    }

    /**
     * Rend la signature d'une déclaration de type : genre fin, nom et
     * supertypes écrits.
     *
     * @param classe la déclaration de type à rendre ;
     * @param nom le nom déjà lu de la déclaration ;
     * @return par ex. `class A : B`, `interface Service`, `object Unique`.
     */
    private fun renderedClass(classe: KtClass, name: String): String {
        val kind = when (classe.kindClass) {
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.CLASSE -> "class"
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.INTERFACE -> "interface"
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.ENUM -> "enum class"
            jo.codeide.lsp.kotlin.parse.kt.KtKindClass.OBJET -> "object"
        }
        val supertypes = classe.node.children
            .firstOrNull { it.kind == KtNodeTypes.SUPER_TYPE_LIST }?.textCanonique
        return if (supertypes == null || supertypes.isEmpty()) "$kind $name" else "$kind $name : $supertypes"
    }

    // ------------------------------------------------------------------
    // Navigation : identifiant visé et déclarations.
    // ------------------------------------------------------------------

    /**
     * Rend le jeton IDENTIFIER qui contient l'offset du caret.
     *
     * @param racine la racine de l'arbre du document ;
     * @param deplacement l'offset du caret ;
     * @return le jeton identifiant visé ; `null` si le caret ne désigne pas
     * un identifiant.
     */
    private fun tokenIdentifierA(root: NodeTree, move: Int): TokenRaw? {
        var found: TokenRaw? = null
        fun walk(n: NodeTree) {
            for (token in n.tokensPropres) {
                if (token.kind == KtTokens.IDENTIFIER && token.start <= move && move < token.end) {
                    found = token
                }
            }
            n.children.forEach { walk(it) }
        }
        walk(root)
        return found
    }

    /**
     * Rend le jeton NOM d'une déclaration (premier identifiant propre).
     *
     * @param declaration la déclaration ;
     * @return son jeton nom ; `null` si tronquée sans identifiant.
     */
    private fun tokenName(declaration: KtDeclaration): TokenRaw? {
        return declaration.node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
    }

    /**
     * La PLAGE du nom d'une déclaration (vague 2e — fiche 031 : le
     * go-to-definition externe rend l'URI de fichier ET la plage du nom).
     *
     * @param declaration la déclaration ;
     * @return la plage du nom ; `null` si tronquée sans identifiant.
     */
    internal fun rangeNameOf(declaration: KtDeclaration): jo.codeide.lsp.kotlin.parse.kt.RangeText? {
        val token = tokenName(declaration) ?: return null
        return jo.codeide.lsp.kotlin.parse.kt.RangeText(token.start, token.end)
    }

    /**
     * Rend TOUTES les déclarations nommées d'un document, en ordre du
     * document, récursivement (premier niveau + membres des corps de types).
     *
     * Vague 2e (fiche 027) : les instructions d'un SCRIPT (`.kts`) sont
     * des déclarations pour la navigation — le premier niveau d'un script
     * vit dans le BLOC de son nœud SCRIPT (le survol, les symboles et la
     * définition du Kotlin standard d'un `.kts` les desservent).
     *
     * @param fichier la racine de la façade du document ;
     * @return les déclarations (typées) en ordre du document.
     */
    internal fun declarationsRecursives(file: KtFile): List<KtDeclaration> {
        val result = mutableListOf<KtDeclaration>()
        fun collect(children: List<NodeTree>) {
            for (child in children) {
                val declaration = FabriqueKt.declaration(child, file.source) ?: continue
                result.add(declaration)
                // Les corps porteurs de déclarations : le CORPS DE CLASSE
                // (membres) et le BLOC d'une fonction (LOCALES — étage 3
                // vague 3a, fiche 045 : « survol : locale avec type écrit »,
                // « définition : locale du document courant » — une locale
                // se survole et se définit comme toute déclaration).
                for (body in child.children) {
                    if (body.kind == KtNodeTypes.CLASS_BODY || body.kind == KtNodeTypes.BLOCK) {
                        collect(body.children)
                    }
                }
            }
        }
        val children = file.node.children
        val blocScript = children
            .firstOrNull { it.kind == KtNodeTypes.SCRIPT }
            ?.children?.firstOrNull { it.kind == KtNodeTypes.BLOCK }
        val holders = blocScript?.children ?: children
        collect(holders)
        return result
    }
}

    /**
     * Le CHEMIN LISIBLE d'une URI (chantier L — la ligne « Défini dans »
     * du hover) : le SEGMENT FINAL d'une URI fichier (`src/Autre.kt`),
     * TEL QUEL pour une URI non-fichier. `null` si vide.
     */
    private fun origineReadable(uri: String): String? {
        val segment = uri.substringAfterLast('/')
        return segment.ifEmpty { null }
    }
