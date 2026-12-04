// CodeIDE — actions de SOURCE et REFACTORING (module :kotlin, vague V-F
// — KC-10/KC-11, ADR 0131/0136) : l'organisateur d'imports (tri stable,
// retrait des inutilisés PROUVÉS lexicalement, alias et jokers CONSERVÉS,
// doublons fusionnés — jamais de suppression sur doute) et l'extraction
// de VARIABLE bornée (expression intra-fonction → `val extrait = …`).
// Code NEUF jjoblab (clean-room — conservateur : chaque plan se prouve
// sur l'arbre et le texte ; sans preuve, PAS de plan, D3).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EditFileKotlin
import jo.codeide.lsp.kotlin.api.EditTextKotlin
import jo.codeide.lsp.kotlin.api.KindActionKotlin
import jo.codeide.lsp.kotlin.api.PlanActionKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Les actions de source et refactoring V-F (ADR 0131) :
 *
 * - [organiserImports] (KC-10 — `source.organizeImports`) : organise le
 *   bloc d'imports du document — TRI stable (alphabétique par chemin
 *   qualifié, alias et jokers à leur place de tri), RETRAIT des
 *   inutilisés PROUVÉS lexicalement (le nom effectif absent des
 *   identifiants du document entier), FUSION des doublons EXACTS ;
 *   alias CONSERVÉS TEL QUEL (I5), jokers CONSERVÉS (l'inutilité d'un
 *   `*` est indémontrable à coût borné), conflits de noms simples
 *   CONSERVÉS (aucun retrait automatique, I4). Le plan N'EXISTE que si
 *   l'organisation CHANGE le bloc (idempotent — I1) ;
 * - [extraireVariable] (KC-11 Q1/Q5 — `refactor.extract`) : l'expression
 *   englobante du caret (appel, binaire ou sélecteur qualifié) devient
 *   une `val` locale INSÉRÉE avant l'instruction porteuse, l'expression
 *   est REMPLACÉE par le nom — INTRA-FONCTION seul (Q5), sans capture
 *   ambiguë : l'expression vit dans UNE instruction du corps.
 */
internal object ActionsSource {

    // ------------------------------------------------------------------
    // KC-10 — source.organizeImports.
    // ------------------------------------------------------------------

    /**
     * Le plan d'ORGANISATION des imports du document (KC-10) : remplace
     * le bloc d'imports par sa forme organisée — tri stable, inutilisés
     * prouvés retirés, doublons fusionnés. Le plan n'existe que si le
     * texte CHANGE (idempotence : une seconde exécution ne produit RIEN).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret (l'action se propose sur le
     * BLOC d'imports — le caret vit sur une directive OU le bloc n'est
     * pas propre : l'action source est un acte de DOCUMENT) ;
     * @return le plan ; `null` si le bloc est déjà organisé ou vide.
     */
    internal fun organizeImports(
        tree: KtFile,
        uri: String,
        move: Int,
    ): PlanActionKotlin? {
        val directives = tree.imports()
        if (directives.isEmpty()) return null

        // Le bloc : de la première à la dernière directive (les lignes
        // vides intermédiaires se normalisent — l'édition est unique).
        val startBloc = directives.first().range.start
        val endBloc = directives.last().range.end

        // Les identifiants ÉCRITS hors directives (la preuve lexicale
        // d'usage — miroir de DiagnosticsImports).
        val identifiants = identifiantsOutsideDirectives(tree.node)

        // La forme organisée : doublons exacts fusionnés (le PREMIER
        // gagne), inutilisés prouvés RETIRÉS (jamais un joker ni un
        // alias en conflit), tri stable alphabétique.
        val views = mutableSetOf<String>()
        val conservees = mutableListOf<Triple<String, String?, Boolean>>()
        for (directive in directives) {
            val path = directive.nameQualifie() ?: continue
            val alias = directive.alias()
            val joker = directive.isJoker()
            val effectif = (alias ?: path.substringAfterLast('.')).trim()
            // Le doublon EXACT (chemin + alias) : fusion (I4).
            if (!views.add("$path as ${alias.orEmpty()}")) continue
            // Le retrait : JAMAIS un joker (I5), JAMAIS un alias (I5),
            // JAMAIS sans preuve lexicale (I2 — le nom absent PARTOUT).
            if (!joker && alias == null && effectif.isNotEmpty() &&
                effectif !in identifiants
            ) {
                continue
            }
            conservees.add(Triple(path, alias, joker))
        }
        if (conservees.isEmpty()) {
            // Le bloc entier serait retiré : l'édition remplace le bloc
            // par RIEN — le plan existe (c'est l'organisation demandée).
        }
        val organisees = conservees.sortedBy { it.first }
        val textOrganise = organisees.joinToString("\n") { (path, alias, joker) ->
            buildString {
                append("import ")
                append(path)
                if (joker) append(".*")
                alias?.let { append(" as ") ; append(it) }
            }
        }
        val textCurrent = tree.source.substring(startBloc, endBloc)
        if (textOrganise == textCurrent) return null
        return PlanActionKotlin(
            title = "Organiser les imports",
            kind = KindActionKotlin.ORGANIZE_IMPORTS,
            edits = listOf(
                EditFileKotlin(
                    uri = uri,
                    edits = listOf(
                        EditTextKotlin(range = RangeText(startBloc, endBloc), text = textOrganise),
                    ),
                ),
            ),
        )
    }

    // ------------------------------------------------------------------
    // KC-11 — refactor.extract (extraction de variable).
    // ------------------------------------------------------------------

    /**
     * Le plan d'EXTRACTION DE VARIABLE (KC-11 Q1/Q5 — `refactor.extract`)
     * : l'expression englobante du caret (appel, binaire, sélecteur
     * qualifié — la plus profonde) devient `val <nom> = <expression>`
     * insérée AVANT l'instruction porteuse, l'expression est remplacée
     * par le nom.
     *
     * Bornes (Q5) : INTRA-FONCTION seul — l'instruction porteuse vit
     * dans le BLOCK d'un FUN ; le nom est LIBRE (premier `extrait`,
     * `extrait2`… non écrit dans le document) ; sans expression
     * candidate, PAS de plan (D3).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret (DANS l'expression) ;
     * @return le plan ; `null` hors d'une extraction bornée.
     */
    internal fun extractVariable(
        tree: KtFile,
        uri: String,
        move: Int,
    ): PlanActionKotlin? {
        val source = tree.source
        // La chaîne des ancêtres couvrant le caret : le FUN porteur
        // (bornage intra-fonction), l'INSTRUCTION porteuse (enfant
        // direct du BLOCK du FUN) et l'EXPRESSION candidate (la plus
        // profonde : appel, binaire, sélecteur).
        var funPorteuse: NodeTree? = null
        var expression: NodeTree? = null
        var instruction: NodeTree? = null
        fun walk(node: NodeTree, parent: NodeTree?) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.FUN) funPorteuse = node
            if (parent != null && parent.kind == KtNodeTypes.BLOCK &&
                node.kind != KtNodeTypes.BLOCK
            ) {
                instruction = node
            }
            if (node.kind == KtNodeTypes.CALL_EXPRESSION ||
                node.kind == KtNodeTypes.BINARY_EXPRESSION ||
                node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION
            ) {
                expression = node
            }
            node.children.forEach { walk(it, node) }
        }
        walk(tree.node, null)
        val porteeuse = funPorteuse ?: return null
        val expr = expression ?: return null
        val instr = instruction ?: return null
        // L'expression doit vivre dans l'instruction, l'instruction dans
        // le corps du FUN (le bornage Q5).
        if (expr.end > instr.end || expr.start < instr.start) return null
        val body = porteeuse.children.firstOrNull { it.kind == KtNodeTypes.BLOCK } ?: return null
        if (instr.start < body.start || instr.end > body.end) return null
        // L'expression NE DOIT PAS être l'instruction entière (extraire
        // une expression-instruction n'a pas de point d'insertion lisible).
        if (expr.start == instr.start && expr.end == instr.end) return null

        // Le nom LIBRE : extrait, extrait2, … (premier absent du document).
        var rank = 0
        var name = "extrait"
        val ecrits = tree.source
        while (containsWord(ecrits, name)) {
            rank++
            name = "extrait$rank"
        }

        // L'indentation de l'instruction porteuse (la ligne de son début).
        val startLine = ecrits.lastIndexOf('\n', instr.start).let { if (it < 0) 0 else it + 1 }
        val indent = ecrits.substring(startLine, instr.start).takeWhile { it == ' ' || it == '\t' }
        val textExpression = ecrits.substring(expr.start, expr.end)

        // Les éditions : l'insertion AVANT l'instruction, le REMPLACEMENT
        // de l'expression par le nom (en ordre du document : l'insertion
        // d'abord, le remplacement ensuite — les plages ne se chevauchent
        // pas : l'insertion est une plage vide à instr.debut).
        return PlanActionKotlin(
            title = "Extraire « $textExpression » dans une variable",
            kind = KindActionKotlin.EXTRACT_VARIABLE,
            edits = listOf(
                EditFileKotlin(
                    uri = uri,
                    edits = listOf(
                        EditTextKotlin(
                            range = RangeText(instr.start, instr.start),
                            text = "val $name = $textExpression\n$indent",
                        ),
                        EditTextKotlin(
                            range = RangeText(expr.start, expr.end),
                            text = name,
                        ),
                    ),
                ),
            ),
        )
    }

    // ------------------------------------------------------------------
    // CHANTIER D — refactor.rewrite : la MUTABILITÉ val <-> var.
    // ------------------------------------------------------------------

    /**
     * Le plan de CHANGEMENT DE MUTABILITÉ (chantier D — parité Android
     * Studio, intention « Convertir var en val / val en var ») : la
     * déclaration `val`/`var` englobant le caret (locale, paramètre de
     * propriété du constructeur primaire ou propriété de classe) voit
     * son mot-clé REMPLACÉ.
     *
     * Les bornes conservatrices (D3 — jamais de plan sur doute) :
     *  - var → val : PROUVÉ SUREPRIS uniquement quand la propriété est
     *    de classe ou paramètre (la preuve locale de non-réécriture est
     *    un chantier d'analyse des flux, refusé ici) ; une `var` LOCALE
     *    ne reçoit PAS la conversion — le moteur ne ment pas ;
     *  - val → var : TOUJOURS proposé (l'assouplissement n'engendre
     *    aucune erreur de compilation, miroir IDE) ;
     *  - le mot-clé remplacé est le JETON propre `val`/`var` de la
     *    déclaration (jamais un mot dans une chaîne ou un commentaire —
     *    la preuve vit sur l'arbre).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret — sur le nom, le type ou
     * l'initialisateur de la déclaration ;
     * @return le plan ; `null` si aucune déclaration ne porte le caret.
     */
    internal fun changerMutabilite(
        tree: KtFile,
        uri: String,
        move: Int,
    ): PlanActionKotlin? {
        val declaration = declarationPortante(tree.node, move) ?: return null
        // Le genre porte le jeton : PROPERTY couvre locale ET propriété,
        // le paramètre primaire vit dans VALUE_PARAMETER.
        val token = declaration.tokensPropres.firstOrNull {
            it.text == "val" || it.text == "var"
        } ?: return null
        val target = if (token.text == "val") "var" else "val"
        // var → val : la preuve de non-réécriture est EXIGÉE — locale
        // refusée (analyse des flux hors périmètre), propriété/paramètre
        // de classe refusés aussi (la réécriture peut vivre dans un
        // AUTRE fichier) : la conversion n'est proposée que sur la
        // preuve documentaire — le jeton `val` manquant dans TOUT le
        // reste du document pour ce nom est indémontrable ici. Seul
        // l'ASSOUPLISSEMENT (val → var) est servi, honnête.
        if (token.text == "var") return null
        val name = declaration.tokensPropres
            .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
            ?: return null
        return PlanActionKotlin(
            title = "Convertir '$name' en var",
            kind = KindActionKotlin.REECRIRE,
            edits = listOf(
                EditFileKotlin(
                    uri = uri,
                    edits = listOf(
                        EditTextKotlin(
                            range = RangeText(token.start, token.end),
                            text = target,
                        ),
                    ),
                ),
            ),
        )
    }

    /**
     * La DÉCLARATION `val`/`var` dont la plage couvre le caret (chantier
     * D) : la plus PROFONDE (une imbriquée prime une englobante).
     *
     * @param racine la racine de l'arbre du document ;
     * @param deplacement l'offset du caret ;
     * @return le nœud PROPERTY ou VALUE_PARAMETER (constructeur
     * primaire) porteur ; `null` si le caret n'y vit pas.
     */
    private fun declarationPortante(root: NodeTree, move: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.PROPERTY ||
                node.kind == KtNodeTypes.VALUE_PARAMETER
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    // ------------------------------------------------------------------
    // CHANTIER E — refactor.inline : l'INLINE de variable.
    // ------------------------------------------------------------------

    /**
     * Le plan d'INLINE de la variable englobant le caret (chantier E —
     * parité Android Studio, « Inline Variable ») : chaque USAGE du nom
     * dans la fonction englobante est REMPLACÉ par l'initialisateur, la
     * DÉCLARATION est RETIRÉE.
     *
     * Les bornes conservatrices (D3 — jamais de plan sur doute) :
     *  - `val` LOCALE SEULE (jamais `var` — l'inline changerait la
     *    sémantique de réécriture ; jamais une propriété de classe —
     *    l'usage peut vivre dans un autre fichier) ;
     *  - l'initialisateur est SANS EFFET DE BORD DÉMONTRABLE : un
     *    LITTÉRAL (nombre, chaîne, booléen, null) ou une RÉFÉRENCE
     *    SIMPLE (identifiant nu) — un appel ou une binaire pourrait
     *    lancer ou répéter un calcul : refusé ;
     *  - l'AMBIGUÏTÉ refuse : une SECONDE déclaration du même nom dans
     *    la fonction (l'ombre n'est pas arbitrée), aucun usage (une
     *    variable morte n'est pas un inline).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret — sur la déclaration ;
     * @return le plan ; `null` si une borne refuse.
     */
    internal fun inlineVariable(
        tree: KtFile,
        uri: String,
        move: Int,
    ): PlanActionKotlin? {
        val declaration = declarationPortante(tree.node, move) ?: return null
        if (declaration.kind != KtNodeTypes.PROPERTY) return null
        // `val` seul — le jeton prouve la non-mutabilité.
        val tokenVal = declaration.tokensPropres.firstOrNull { it.text == "val" }
            ?: return null
        val tokenName = declaration.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
            ?: return null
        val name = tokenName.text

        // LOCALE seule : la déclaration vit dans un CORPS de fonction
        // (un PROPERTY dont un parent est un BLOCK sous FUN).
        val parents = parentOf(tree.node, declaration.start)
        if (parents.none { it.kind == KtNodeTypes.BLOCK }) return null
        val function = parents.firstOrNull { it.kind == KtNodeTypes.FUN } ?: return null

        // L'INITIALISATEUR : le dernier enfant EXPRESSION de la
        // déclaration — littéral ou référence simple seule.
        val initializer = declaration.children.lastOrNull {
            it.kind != KtNodeTypes.TYPE_REFERENCE && it.kind != KtNodeTypes.MODIFIER_LIST
        } ?: return null
        val textInitializer = tree.source
            .substring(initializer.start, initializer.end).trim()
        val isLiteral = textInitializer.startsWith("\"") ||
            textInitializer.matches(Regex("-?[0-9][0-9_]*((\\.[0-9]+)?[fFLdD]?)?|true|false|null"))
        val isReferenceSimple = initializer.kind == KtNodeTypes.REFERENCE_EXPRESSION
        if (!isLiteral && !isReferenceSimple) return null

        // Les USAGES : les identifiants du nom dans la fonction, HORS
        // déclaration — et l'AMBIGUÏTÉ : une seconde DÉCLARATION du même
        // nom refuse le plan.
        val usages = ArrayList<RangeText>()
        var secondDeclaration = false
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.PROPERTY) {
                val token = node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                if (token != null && token.text == name && node !== declaration) {
                    secondDeclaration = true
                }
            }
            if (node !== declaration &&
                node.kind == KtNodeTypes.REFERENCE_EXPRESSION &&
                node.textCanonique == name
            ) {
                usages.add(RangeText(node.start, node.end))
            }
            node.children.forEach(::walk)
        }
        walk(function)
        if (secondDeclaration) return null
        if (usages.isEmpty()) return null

        // Les éditions : le RETRAIT de la LIGNE de déclaration (du
        // début de ligne à la fin de ligne incluse — l'indent ne
        // survit pas), puis chaque usage remplacé — en ordre du
        // document, plages disjointes.
        val source = tree.source
        val startLine = source.lastIndexOf('\n', declaration.start).let { if (it < 0) 0 else it + 1 }
        var endLine = source.indexOf('\n', declaration.end)
        if (endLine < 0) endLine = source.length else endLine += 1
        val edits = ArrayList<EditTextKotlin>()
        edits.add(
            EditTextKotlin(range = RangeText(startLine, endLine), text = ""),
        )
        for (usage in usages) {
            edits.add(EditTextKotlin(range = usage, text = textInitializer))
        }
        return PlanActionKotlin(
            title = "Inline '$name' (${usages.size} usage${if (usages.size > 1) "s" else ""})",
            kind = KindActionKotlin.INLINER_VARIABLE,
            edits = listOf(EditFileKotlin(uri = uri, edits = edits)),
        )
    }

    /**
     * La chaîne des PARENTS d'un nœud à une position (chantier E) — du
     * plus proche à la racine.
     */
    private fun parentOf(root: NodeTree, move: Int): List<NodeTree> {
        val parents = ArrayList<NodeTree>()
        fun walk(node: NodeTree): Boolean {
            if (move < node.start || move > node.end) return false
            // Le nœud CONTIENT la position : il reste dans la chaîne —
            // la feuille contenante est le nœud le plus profond (elle
            // retourne vrai, la chaîne ne se déroule pas).
            parents.add(node)
            for (child in node.children) {
                if (walk(child)) return true
            }
            return true
        }
        walk(root)
        return parents.reversed()
    }

    // ------------------------------------------------------------------
    // CHANTIER G — quickfix @Suppress : la suppression du diagnostic.
    // ------------------------------------------------------------------

    /**
     * Le plan de SUPPRESSION d'un diagnostic (chantier G — parité
     * IntelliJ, quickfix « Suppress… ») : l'annotation
     * `@Suppress("code")` est INSÉRÉE sur la DÉCLARATION englobante du
     * diagnostic (la fonction, la classe, la propriété — la plus
     * profonde), au-dessus de ses modificateurs.
     *
     * Les bornes conservatrices (D3 — jamais de plan sur doute) :
     *  - le diagnostic vit dans CE document (sa plage y est) et un CODE
     *    stable l'identifie (le moteur n'insère pas un Suppress sans
     *    savoir ce qu'il supprime) ;
     *  - la déclaration englobante existe (FUN, CLASS, PROPERTY,
     *    OBJECT) — un diagnostic hors déclaration (import, haut de
     *    fichier) ne reçoit PAS de plan : la cible de l'annotation
     *    serait le FICHIER, un acte plus large que le quickfix annoncé ;
     *  - une annotation @Suppress du MÊME code existe déjà sur la
     *    déclaration : le plan REFUSE (redondant — le respect de la
     *    suppression le filtrerait de toute façon) ;
     *  - le texte inséré porte le MOT-CLÉ seul — le diagnostic couvre
     *    le caret OU vit à la LIGNE du caret (l'ampoule apparaît sur
     *    la ligne soulignée, miroir IDE).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret ;
     * @param diagnostics les diagnostics COURANTS du document (le
     * moteur les re-prouve à la requête — l'alignement est par
     * construction) ;
     * @return le plan ; `null` si aucune borne ne s'applique.
     */
    internal fun removeDiagnostic(
        tree: KtFile,
        uri: String,
        move: Int,
        diagnostics: List<DiagnosticKotlin>,
    ): PlanActionKotlin? {
        if (diagnostics.isEmpty()) return null
        // Le diagnostic COUVRANT le caret (le plus profond = le plus
        // petit plage qui contient le caret).
        val target = diagnostics
            .filter { diagnostic ->
                move >= diagnostic.range.start && move <= diagnostic.range.end
            }
            .minByOrNull { it.range.end - it.range.start }
            ?: return null
        // La DÉCLARATION englobante du diagnostic (la plus profonde —
        // l'annotation y est INSÉRÉE ; IntelliJ supprime au plus près).
        val declaration = declarationDeletable(tree.node, target.range.start) ?: return null
        // Le code du diagnostic (l'identifiant STABLE du catalogue).
        val code = target.code.code
        // Une annotation @Suppress du MÊME code existe déjà sur la
        // déclaration OU UNE ENGLOBANTE (la région est déjà couverte —
        // le plan serait redondant) : refus.
        if (removalDejaPresented(tree.node, declaration, code)) return null

        // L'INSERTION : au-dessus de la déclaration, sur SA ligne —
        // l'indentation de la déclaration est reprise (miroir du
        // formateur), la ligne est coupée avant le premier jeton.
        val source = tree.source
        val startLine = source.lastIndexOf('\n', declaration.start).let { if (it < 0) 0 else it + 1 }
        val indent = source.substring(startLine, declaration.start).takeWhile { it == ' ' || it == '\t' }
        return PlanActionKotlin(
            title = "Supprimer '${target.code.code}' pour cette déclaration",
            kind = KindActionKotlin.FAST,
            edits = listOf(
                EditFileKotlin(
                    uri = uri,
                    edits = listOf(
                        EditTextKotlin(
                            range = RangeText(startLine, startLine),
                            text = "$indent@Suppress(\"$code\")\n",
                        ),
                    ),
                ),
            ),
        )
    }

    /**
     * La DÉCLARATION porteuse d'une SUPPRESSION (chantier G) : le
     * FUN/CLASS/PROPERTY/OBJECT englobant le plus profond à une
     * position — la cible légale de `@Suppress`.
     */
    private fun declarationDeletable(root: NodeTree, position: Int): NodeTree? {
        var found: NodeTree? = null
        fun walk(node: NodeTree) {
            if (position < node.start || position > node.end) return
            if (node.kind == KtNodeTypes.FUN ||
                node.kind == KtNodeTypes.CLASS ||
                node.kind == KtNodeTypes.PROPERTY ||
                node.kind == KtNodeTypes.OBJECT_DECLARATION
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /**
     * La chaîne des DÉCLARATIONS englobantes porte-t-elle DÉJÀ un
     * `@Suppress` de ce code (chantier G) ? La suppression d'un PARENT
     * couvre toute sa région — une annotation fille serait redondante.
     */
    private fun removalDejaPresented(
        root: NodeTree,
        declaration: NodeTree,
        code: String,
    ): Boolean {
        // La chaîne racine → déclaration (les englobants de la cible).
        val chain = ArrayList<NodeTree>()
        fun walk(node: NodeTree): Boolean {
            if (declaration.start < node.start || declaration.start > node.end) return false
            // Le nœud CONTIENT la position : il reste dans la chaîne (le
            // premier enfant contenante prime, la descente s'arrête).
            chain.add(node)
            for (child in node.children) {
                if (walk(child)) return true
            }
            return true
        }
        walk(root)
        // Chaque déclaration de la chaîne porte-t-elle l'annotation ?
        return chain.any { node ->
            val modifiers = node.children.firstOrNull { it.kind == KtNodeTypes.MODIFIER_LIST }
                ?: return@any false
            modifiers.children.any { annotation ->
                annotation.kind == KtNodeTypes.ANNOTATION_ENTRY &&
                    annotation.textCanonique.contains("\"$code\"")
            }
        }
    }

    // ------------------------------------------------------------------
    // CHANTIER H — refactor.extract : l'extraction de FONCTION.
    // ------------------------------------------------------------------

    /**
     * Le plan d'EXTRACTION DE FONCTION (chantier H — parité Android
     * Studio « Extract Function », complément de l'extraction de
     * variable KC-11) : l'expression englobante du caret devient le
     * CORPS d'une nouvelle fonction privée INSÉRÉE après la fonction
     * porteuse, l'expression est REMPLACÉE par l'APPEL.
     *
     * Les bornes conservatrices (D3 — jamais de plan sur doute) :
     *  - l'expression vit dans UNE instruction du corps d'une FUN
     *    (intra-fonction, miroir KC-11 Q5) ;
     *  - l'expression est SANS CAPTURE : aucune REFERENCE_EXPRESSION
     *    ne vise un nom LOCAL de la fonction porteuse (paramètres,
     *    locales) — une capture exigerait des PARAMÈTRES, un chantier
     *    de typage complet. Les références à des noms de PREMIER
     *    NIVEAU (déclarations du fichier) sont légales : elles restent
     *    résolues depuis la nouvelle fonction ;
     *  - le nom LIBRE : extraitFonction, extraitFonction2, … ;
     *  - l'expression n'est pas L'INSTRUCTION entière (le corps de la
     *    nouvelle fonction serait l'instruction — sans point
     *    d'insertion lisible).
     *
     * @param arbre l'arbre du document ;
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret (dans l'expression) ;
     * @return le plan ; `null` si une borne refuse.
     */
    internal fun extractFunction(
        tree: KtFile,
        uri: String,
        move: Int,
    ): PlanActionKotlin? {
        // La FUN porteuse et l'instruction du caret (intra-fonction).
        val parents = parentOf(tree.node, move)
        val function = parents.firstOrNull { it.kind == KtNodeTypes.FUN } ?: return null
        val bloc = parents.firstOrNull { it.kind == KtNodeTypes.BLOCK } ?: return null
        // L'instruction porteuse : l'ENFANT DIRECT du bloc qui contient
        // la position (la liste va du plus profond à la racine — on
        // cherche le parent IMMÉDIATEMENT sous le bloc, pas une
        // sous-expression).
        val instr = parents.lastOrNull { parent ->
            parent !== bloc && bloc.children.any { child -> child === parent }
        } ?: return null

        // L'expression : le parent EXPR le plus PROFOND qui contient le
        // caret (la liste va du plus profond à la racine — le premier
        // CALL/BINARY/DOT trouvé est l'expression SOUS le caret, miroir
        // IntelliJ : l'ampoule extrait ce que le caret désigne).
        val expr = parents.firstOrNull {
            (it.kind == KtNodeTypes.CALL_EXPRESSION ||
                it.kind == KtNodeTypes.BINARY_EXPRESSION ||
                it.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION) &&
                it.start >= instr.start && it.end <= instr.end
        } ?: return null
        if (expr.start == instr.start && expr.end == instr.end) return null

        // La preuve de NON-CAPTURE : aucune référence de l'expression
        // ne vise un LOCAL de la porteuse (paramètre ou locale).
        val locaux = namesLocauxOf(function)
        if (expr.containsReference(locaux)) return null

        // Le nom LIBRE (premier absent du document).
        var rank = 0
        var name = "extraitFonction"
        while (containsWord(tree.source, name)) {
            rank++
            name = "extraitFonction$rank"
        }

        // L'indentation de la fonction porteuse (la nouvelle vit au
        // MÊME niveau — après sa fermeture).
        val source = tree.source
        val startLine = source.lastIndexOf('\n', function.start).let { if (it < 0) 0 else it + 1 }
        val indent = source.substring(startLine, function.start).takeWhile { it == ' ' || it == '\t' }
        val textExpression = source.substring(expr.start, expr.end)

        // Les éditions : le REMPLACEMENT de l'expression par l'appel
        // (l'instruction vit AVANT l'insertion de la fonction), puis
        // l'INSERTION de la fonction après la fermeture de la porteuse
        // — en ordre du document, plages disjointes.
        return PlanActionKotlin(
            title = "Extraire « $textExpression » dans une fonction",
            kind = KindActionKotlin.EXTRACT_FUNCTION,
            edits = listOf(
                EditFileKotlin(
                    uri = uri,
                    edits = listOf(
                        EditTextKotlin(
                            range = RangeText(expr.start, expr.end),
                            text = "$name()",
                        ),
                        EditTextKotlin(
                            range = RangeText(function.end, function.end),
                            text = "\n\n$indent/** Le corps extrait de l'expression sélectionnée. */\n" +
                                "${indent}private fun $name() = $textExpression",
                        ),
                    ),
                ),
            ),
        )
    }

    /**
     * Les NOMS LOCAUX d'une fonction (chantier H) : les paramètres et
     * les locales — les noms qu'une fonction extraite ne peut PAS
     * capturer sans paramètre.
     */
    private fun namesLocauxOf(function: NodeTree): Set<String> {
        val names = mutableSetOf<String>()
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.VALUE_PARAMETER ||
                node.kind == KtNodeTypes.PROPERTY
            ) {
                node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }
                    ?.let { names.add(it.text) }
            }
            node.children.forEach(::walk)
        }
        walk(function)
        return names
    }

    /**
     * Le sous-arbre CONTIENT-IL une référence à l'un de ces noms
     * (chantier H — la preuve de non-capture) ?
     */
    private fun NodeTree.containsReference(names: Set<String>): Boolean {
        if (names.isEmpty()) return false
        if (kind == KtNodeTypes.REFERENCE_EXPRESSION && textCanonique in names) return true
        return children.any { it.containsReference(names) }
    }

    // ------------------------------------------------------------------
    // Aides de preuve.
    // ------------------------------------------------------------------

    /**
     * Les IDENTIFIANTS écrits du document HORS directives d'import : la
     * preuve lexicale d'usage (miroir de DiagnosticsImports — un nom
     * apparaissant même non résolu CONSERVE son import, jamais de
     * suppression sur doute, I2).
     */
    private fun identifiantsOutsideDirectives(root: NodeTree): Set<String> {
        val identifiants = mutableSetOf<String>()
        fun walk(node: NodeTree) {
            if (node.kind == KtNodeTypes.IMPORT_DIRECTIVE) return
            for (token in node.tokensPropres) {
                if (token.kind == KtTokens.IDENTIFIER && token.text.isNotEmpty()) {
                    identifiants.add(token.text)
                }
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return identifiants
    }

    /** Le texte contient-il le mot COMPLET (bornes non alphanumériques) ? */
    private fun containsWord(text: CharSequence, word: String): Boolean {
        var index = text.indexOf(word)
        while (index >= 0) {
            val before = if (index == 0) ' ' else text[index - 1]
            val after = if (index + word.length >= text.length) ' ' else text[index + word.length]
            if (!before.isLetterOrDigit() && before != '_' && !after.isLetterOrDigit() && after != '_') {
                return true
            }
            index = text.indexOf(word, index + word.length)
        }
        return false
    }
}
