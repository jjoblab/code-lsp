// CodeIDE — typage BORNÉ étendu (module :kotlin, étage 2 vague 2b — fiche
// 046 : familles sémantiques K4). Code NEUF jjoblab (clean-room — l'ancien
// `resolve/` est en lecture interdite R9.1 ; contrat : ADR 0107 « périmètre
// assumé, preuve ou silence » + ADR 0223 « sélection par types complets » +
// fiche 046 : smart casts POSITIONNELS, lambdas par ATTENTE, littéraux).
package jo.codeide.lsp.kotlin.resolve

import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le type d'une VALEUR du document borné à ce qui se DÉCIDE (ADR 0107) : un
 * type du PROJET (modèle de symboles) ou un type de BIBLIOTHÈQUE connu par
 * son FQCN (classpath, mappé Kotlin) — le reste n'est pas typé (`null`,
 * sélecteur muet, D3).
 *
 * V-B (ADR 0123) — le type de bibliothèque porte les ARGUMENTS DE TYPE
 * ÉCRITS (`List<Client>` → `Jvm("kotlin.collections.List", ["Client"])`)
 * : la matière de la substitution des paramètres de type (l'attente des
 * lambdas d'extension — `clients.map { it.nom }` type `it` par
 * l'ÉLÉMENT). Les arguments restent des TEXTES ÉCRITS (jamais une
 * inférence) — frontière versionnée [SPECIFICATION-TYPES.md](../SPECIFICATION-TYPES.md).
 */
internal sealed class TypeValue {

    /** Un type du PROJET (classe, interface, enum, objet — modèle 2a). */
    internal class Project(internal val type: TypeProject) : TypeValue()

    /**
     * Un type de BIBLIOTHÈQUE (`kotlin.String`, `android.widget.TextView`)
     * — avec ses ARGUMENTS DE TYPE écrits le cas échéant (V-B).
     */
    internal class Jvm(
        internal val fqcn: String,
        internal val arguments: List<String> = emptyList(),
    ) : TypeValue()
}

/**
 * Le typage borné ÉTENDU de la vague 2b : l'expression typée par ses LIENS
 * (types écrits, initialiseurs — miroir de [MarcheTypee]), par ses
 * LITTÉRAUX, par les SMART CASTS positionnels (branche THEN d'un `if`,
 * garde `!is` à sortie précoce, opérande droit d'un `&&`, entrée d'un `when`
 * sans sujet — l'ombrage par une locale coupe, `||` annule) et par
 * l'ATTENTE des lambdas (paramètre explicite, `it`, SAM projet, type de
 * fonction écrit).
 *
 * Conservateur par construction (D3) : ce qui ne se décide pas rend `null`.
 */
internal object TypingBound {

    /**
     * Les FQCN JVM/Kotlin des Map (le socle des propriétés builtins
     * `values`/`keys` — le récepteur doit être un Map pour les typer).
     */
    private val TYPES_MAP_BUILTINS: Set<String> = setOf(
        "kotlin.collections.Map",
        "kotlin.collections.MutableMap",
        "java.util.Map",
        "java.util.HashMap",
        "java.util.SortedMap",
        "java.util.NavigableMap",
        "java.util.TreeMap",
        "java.util.LinkedHashMap",
    )


    // ------------------------------------------------------------------
    // Le typage d'une expression.
    // ------------------------------------------------------------------

    /**
     * Le type borné d'une EXPRESSION du document (fiche 046 ; vague 2c —
     * la PILE DES THIS type `this`, les membres IMPLICITES hérités
     * `layoutInflater`/`compte`, les références de classe IMPORTÉES
     * `Peinture`, les RETOURS de membres de bibliothèque et les objets
     * ANONYMES).
     *
     * @param noeud l'expression à typer ;
     * @param univers l'univers des preuves (modèle + imports + index) ;
     * @param liaison la liaison nom → type écrit des portées ;
     * @param pile la pile des this de la position (vague 2c — vide au
     * niveau du document) ;
     * @return le type ; `null` si l'expression n'est pas typable à cet
     * étage (le sélecteur reste muet, D3).
     */
    internal fun typeOfLexpression(
        node: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis = StackThis.VIDE,
    ): TypeValue? {
        return when (node.kind) {
            KtNodeTypes.REFERENCE_EXPRESSION -> {
                val name = node.textCanonique
                if (name.isEmpty()) return null
                // `it` implicite : l'attente à paramètre unique le type
                // (une locale nommée `it` prime — garde documentaire).
                if (name == "it" && !univers.possedeNameDeclare("it")) {
                    waitLambdaAuPoint(univers.tree, node.start, univers, link, stack)
                        ?.takeIf { it.size == 1 }
                        ?.let { return univers.resolveTypeEcrit(it.single()) }
                }
                // Un PARAMÈTRE DE LAMBDA explicite : l'attente de la lambda
                // le type à son INDEX (fiche 046 — `repeter(2) { s -> … }`).
                waitLambdaAuPoint(univers.tree, node.start, univers, link, stack)?.let { wait ->
                    indexParameterLambda(univers.tree, node.start, name)?.let { index ->
                        wait.getOrNull(index)?.let { return univers.resolveTypeEcrit(it) }
                    }
                }
                // Le SMART CAST positionnel prime sur le type écrit (fiche
                // 046 : le cast raffine le sujet en position).
                raffinementAuPoint(univers.tree, node.start, name)?.let { raffinement ->
                    raffinement.typeName?.let { ecrit ->
                        univers.resolveTypeEcrit(ecrit)?.let { return it }
                    }
                    if (raffinement.nonNul) {
                        // Non-nullifié : le type écrit DÉBALLÉ (sans `?`).
                        link(name)?.let { ecrit ->
                            univers.resolveTypeEcrit(ecrit)?.let { return it }
                        }
                    }
                }
                // Le type ÉCRIT de la liaison (paramètre, locale, membre) —
                // la consultation POSITIONNELLE rend l'OMBRE interne (la
                // locale postérieure gagne, fiche 046).
                link(name, node.start)?.let { ecrit ->
                    univers.resolveTypeEcrit(ecrit)?.let { return it }
                }
                // Un type IMBRIQUÉ d'un SUPERTYPE en nom simple (vague 2c
                // — fiche 028 : `Resultats` nu type `Base$Resultats`).
                stack.member(name)?.takeIf { it.kind == KindMemberInherited.TYPE_NESTED }
                    ?.typeNested?.let { return it }
                // Un MEMBRE HÉRITÉ du récepteur implicite (vague 2c —
                // fiches 028/040 : `compte` type `Int`, `layoutInflater`
                // type `LayoutInflater` par le descripteur du lien).
                stack.member(name)?.let { member ->
                    member.typeNested?.let { return it }
                    member.typeEcrit?.let { ecrit ->
                        univers.resolveTypeEcrit(ecrit)?.let { return it }
                    }
                    member.linkJvm?.let { link ->
                        univers.viewJvm?.typeOfMember(link, name)?.let { return TypeValue.Jvm(it) }
                    }
                }
                // Un type du PROJET en position d'expression (objet,
                // accès statique : `Calculatrice.somme(…)`).
                univers.typeProjectEcrit(name)?.let { return TypeValue.Project(it) }
                // Une classe IMPORTÉE ou par DÉFAUT (vague 2c — fiche 028 :
                // `Peinture` type `exo.peint.Peinture`, le récepteur de
                // `Peinture.Capitaine.ROND` et de `Peinture().apply { }`).
                univers.typeImportedOrDefaut(name)?.let { return it }
                null
            }
            // `this` : le type de la couche la plus PROFONDE de la pile
            // (vague 2c — fiche 040 : `this.` dans une Activity propose
            // les membres hérités de la chaîne).
            KtNodeTypes.THIS_EXPRESSION -> stack.typeInternal
            // Un OBJET ANONYME : le type de son premier supertype RÉSOLU
            // (vague 2c — fiche 028 : `object : Autre() { … }` type Autre).
            KtNodeTypes.OBJECT_LITERAL -> {
                val declaration = node.children.firstOrNull { it.kind == KtNodeTypes.OBJECT_DECLARATION }
                val supertype = ModelProject.supertypesEcrits(declaration ?: node).firstOrNull()
                supertype?.let { univers.supertypeResolved(it) }
            }
            KtNodeTypes.CALL_EXPRESSION -> {
                // V-A — une callee QUALIFIÉE (`ModeleProjet.Batisseur()`) :
                // le CHEMIN résout l'imbriquée — les enfants RÉFÉRENCE du
                // CALL sont ceux des ARGUMENTS (la callee vit dans un DOT
                // parent).
                val calleeQualifiee = node.children.firstOrNull {
                    it.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION
                }
                if (calleeQualifiee != null) {
                    univers.resolveTypeEcrit(calleeQualifiee.textCanonique)?.let { return it }
                }
                val name = node.children
                    .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                    ?.textCanonique.orEmpty()
                if (name.isEmpty()) return null
                // Un constructeur du projet : le type construit.
                univers.typeProjectEcrit(name)?.let { return TypeValue.Project(it) }
                // Un constructeur d'une classe IMPORTÉE ou par DÉFAUT
                // (vague 2c — `Peinture()` type la bibliothèque).
                univers.typeImportedOrDefaut(name)?.let { return it }
                // Le RETOUR écrit d'une fonction du projet.
                univers.model.callables(name, univers.pkg)
                    .firstNotNullOfOrNull { it.typeResultNomme }
                    ?.let { return univers.resolveTypeEcrit(it) }
                // Le RETOUR d'un APPELABLE du classpath (chantier typage
                // inféré — parité IDE) : une fabrique stdlib visible
                // (`mutableMapOf<Long, Note>()`) rend son retour générique
                // SUBSTITUÉ par les arguments de type ÉCRITS de l'appel
                // (`MutableMap<K, V>` → `MutableMap<Long, Note>`) ; sans
                // arguments écrits, le retour NU (paramètres de type
                // tels quels) ne se substitue pas — conservateur.
                univers.index?.topPerName(name)
                    ?.firstOrNull { it.pkg in pkgsVisibleFor(univers) }
                    ?.let { callable ->
                        val result = callable.typeResult ?: return@let
                        val ecrits = argumentsTypeEcrits(node)
                        if (ecrits.isEmpty()) return@let
                        substituerTypeResult(result, ecrits)?.let { resultSubstitue ->
                            return TypeValue.Jvm("kotlin.collections.${resultSubstitue.substringBefore('<')}", extractArguments(resultSubstitue))
                        }
                    }
                // Session 5 — l'INFÉRENCE des FABRIQUES stdlib depuis les
                // ARGUMENTS DE VALEUR (la limite connue du rapport test :
                // `= mutableMapOf("cle" to Note())` sans type écrit ne
                // typait pas `values`). Borné aux fabriques simples :
                // listOf/mutableListOf/setOf/mutableSetOf prennent le type
                // de leur PREMIER argument ; mapOf/mutableMapOf prennent
                // K du premier `to` et V de sa droite. Le premier argument
                // MUET (vide ou non typé) rend null — conservateur, jamais
                // de type inventé.
                infirerFabriqueStdlib(name, node, univers, link, stack)?.let { return it }
                null
            }
            KtNodeTypes.DOT_QUALIFIED_EXPRESSION, KtNodeTypes.SAFE_ACCESS_EXPRESSION -> {
                val receiver = node.children.firstOrNull() ?: return null
                val selector = node.children.lastOrNull() ?: return null
                val typeReceiver = typeOfLexpression(receiver, univers, link, stack) ?: return null
                val nameMember = when (selector.kind) {
                    KtNodeTypes.REFERENCE_EXPRESSION -> selector.textCanonique
                    KtNodeTypes.CALL_EXPRESSION ->
                        selector.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                            ?.textCanonique.orEmpty()
                    else -> ""
                }
                if (nameMember.isEmpty()) return null
                when (typeReceiver) {
                    is TypeValue.Project -> {
                        // Une IMBRIQUÉE du modèle d'abord (vague 2c —
                        // `Aquarium.Bac` type l'imbriquée).
                        univers.model.imbriquesOf(typeReceiver.type.fqcn)
                            .firstOrNull { it.nameSimple == nameMember }
                            ?.let { return TypeValue.Project(it) }
                        // V-C — une ENTRÉE D'ENUM qualifiée (`Couleur.ROUGE`)
                        // type l'ENUM lui-même (le sujet des `when` sur
                        // valeur d'entrée).
                        if (typeReceiver.type.kind == KindTypeProject.ENUM &&
                            nameMember in typeReceiver.type.entriesEnum
                        ) {
                            return TypeValue.Project(typeReceiver.type)
                        }
                        // Un membre DÉCLARÉ (le socle 2a), puis un membre
                        // HÉRITÉ de la clôture (vague 2c — `this.layoutInflater`
                        // type LayoutInflater par le descripteur du lien).
                        univers.resolveTypeEcrit(typeReceiver.type.member(nameMember)?.typeResultNomme)
                            ?: univers.clotureOf(typeReceiver.type)?.member(nameMember)?.let { member ->
                                member.typeNested
                                    ?: member.typeEcrit?.let { ecrit -> univers.resolveTypeEcrit(ecrit) }
                                    ?: member.linkJvm?.let { link ->
                                        univers.viewJvm?.typeOfMember(link, nameMember)
                                            ?.let { TypeValue.Jvm(it) }
                                    }
                            }
                    }
                    is TypeValue.Jvm -> {
                        // Les PROPRIÉTÉS BUILTINS des Map (fiche 038 :
                        // `values`/`keys`) : la vue JVM ne rend que le type
                        // BRUT — le type KOTLIN générique se déduit des
                        // ARGUMENTS écrits du récepteur (Map<K, V>.values →
                        // MutableSet<V>, .keys → MutableSet<K>).
                        val mape = univers.mapeJvm(typeReceiver.fqcn)
                        if (nameMember == "values" && mape in TYPES_MAP_BUILTINS && typeReceiver.arguments.size >= 2) {
                            return TypeValue.Jvm(
                                "kotlin.collections.MutableSet",
                                listOf(typeReceiver.arguments[1]),
                            )
                        }
                        if (nameMember == "keys" && mape in TYPES_MAP_BUILTINS && typeReceiver.arguments.size >= 2) {
                            return TypeValue.Jvm(
                                "kotlin.collections.MutableSet",
                                listOf(typeReceiver.arguments[0]),
                            )
                        }
                        // Le RETOUR/CHAMP d'un membre de bibliothèque (vague
                        // 2c — `layoutInflater.inflate(…)` : le getter type
                        // LayoutInflater, sa méthode type View) puis
                        // l'IMBRIQUÉE `$` (`Peinture.Capitaine` type
                        // `Peinture$Capitaine`).
                        univers.viewJvm?.typeOfMember(mape, nameMember)?.let { return TypeValue.Jvm(it) }
                        univers.viewJvm?.possedeNested(mape, nameMember)
                            ?.takeIf { it }
                            ?.let { return TypeValue.Jvm("${typeReceiver.fqcn}\$$nameMember") }
                        null
                    }
                }
            }
            // Les LITTÉRAUX : la famille décide (chaîne, entier, flottant,
            // booléen, caractère — fiche 046 : le littréla type son récepteur).
            KtNodeTypes.STRING_TEMPLATE -> univers.resolveTypeEcrit("String")
            KtNodeTypes.INTEGER_CONSTANT -> {
                val text = node.textCanonique
                univers.resolveTypeEcrit(if (text.endsWith("L") || text.endsWith("l")) "Long" else "Int")
            }
            KtNodeTypes.FLOAT_CONSTANT -> {
                val text = node.textCanonique
                univers.resolveTypeEcrit(if (text.endsWith("f") || text.endsWith("F")) "Float" else "Double")
            }
            KtNodeTypes.BOOLEAN_CONSTANT -> univers.resolveTypeEcrit("Boolean")
            KtNodeTypes.CHARACTER_CONSTANT -> univers.resolveTypeEcrit("Char")
            else -> null
        }
    }

    /**
     * La FAMILLE d'un littéral (`String`, `Int`, `Long`, `Double`, `Float`,
     * `Boolean`, `Char`) — la matière de `kt.typeMismatch` (fiche 046) et
     * du typage des initialiseurs littéraux.
     *
     * @param noeud le nœud candidat ;
     * @return la famille ; `null` si le nœud n'est pas un littéral connu.
     */
    internal fun familleLiteral(node: NodeTree): String? {
        return when (node.kind) {
            KtNodeTypes.STRING_TEMPLATE -> "String"
            KtNodeTypes.INTEGER_CONSTANT -> {
                val text = node.textCanonique
                if (text.endsWith("L") || text.endsWith("l")) "Long" else "Int"
            }
            KtNodeTypes.FLOAT_CONSTANT -> {
                val text = node.textCanonique
                if (text.endsWith("f") || text.endsWith("F")) "Float" else "Double"
            }
            KtNodeTypes.BOOLEAN_CONSTANT -> "Boolean"
            KtNodeTypes.CHARACTER_CONSTANT -> "Char"
            else -> null
        }
    }

    // ------------------------------------------------------------------
    // Les smart casts positionnels (fiche 046).
    // ------------------------------------------------------------------

    /**
     * Un raffinement positionnel : un SMART CAST (le nom est vu comme le
     * type casté) ou une NON-NULLITÉ (le nom est vu non nul).
     *
     * @property typeNom le nom ÉCRIT du type de cast (`TextView`), `null`
     * pour une pure non-nullité ;
     * @property nonNul le nom est-il raffiné NON NULL (garde `!= null`).
     */
    internal class Raffinement(internal val typeName: String?, internal val nonNul: Boolean)

    /**
     * Le raffinement du nom à la POSITION donnée (smart cast positionnel —
     * fiche 046 ; étendu en vague V-A) : la marche des ANCÊTRES couvrant la
     * position applique — de l'extérieur vers l'intérieur, le raffinement
     * le plus PROFOND gagne :
     *
     * - la branche THEN d'un `if (nom is T)` voit `nom` comme `T` ;
     * - l'opérande DROIT d'un `nom is T && …` voit `nom` comme `T` ;
     * - le CORPS d'une entrée `nom is T ->` d'un `when` sans sujet voit
     *   `nom` comme `T` ;
     * - le CORPS d'une entrée `is T ->` d'un `when` À SUJET `nom` caste le
     *   sujet (V-A — le sujet implicite du motif) ; un sujet `nom?.x`
     *   rend `nom` non nul dans les corps d'entrées ;
     * - le CORPS d'un `while (nom != null && …)` voit `nom` non nul
     *   (V-A — la condition domine chaque itération ; une réaffectation
     *   intermédiaire à `null` reste un sous-rapport assumé) ;
     * - l'opérande DROIT d'un `nom == null || …` voit `nom` NON NUL (V-A —
     *   la disjonction ne s'exécute à droite que si le nom n'est pas
     *   nul) ;
     * - un `X?.f(…) ?: return/throw/break/continue` précédent rend `X` non
     *   nul pour la suite du bloc, et `val v = … ?: terminal` rend `v`
     *   non nul (V-A — l'elvis à sortie précoce) ; une AFFECTATION
     *   précédente `nom = …` rend l'accès muet (affectation certaine
     *   avant usage — V-A) ;
     * - la LAMBDA d'un `X?.f { … }` voit `X` non nul (V-A — l'accès sûr
     *   ne traverse pas : la lambda ne s'exécute que récepteur non nul) ;
     * - après un `if (nom !is T) return/throw` (garde à sortie précoce),
     *   `nom` est vu comme `T` — de même après `if (nom == null) …` ;
     * - la branche THEN d'un `if (nom != null)` voit `nom` non nul ; un
     *   `if (t is T)` où `val t = nom?.f(…)` précède rend `nom` non nul
     *   dans le THEN (V-A — la non-nullité du résultat d'un accès sûr
     *   entraîne celle de sa base) ;
     * - une LOCALE du même nom déclarée APRÈS la condition et AVANT la
     *   position OMBRE le sujet (le cast ne fuit pas — fiche 046) ;
     * - un `||` dans une conjonction de garde ANNULE tout raffinement
     *   (bornologie conservatrice, ADR 0107 : jamais un cast hors
     *   preuve).
     *
     * @param arbre la racine du document ;
     * @param position l'offset de la référence raffinée ;
     * @param nom le nom du sujet ;
     * @return le raffinement applicable ; `null` si aucun.
     */
    internal fun raffinementAuPoint(tree: KtFile, position: Int, name: String): Raffinement? {
        // V-A — deux CANAUX de raffinement : `courant` (les raffinements de
        // CONDITION — then/when/&&/droite-de-|| — ANNULABLES par un `||`
        // englobant, bornologie fiche 046) et `garde` (les raffinements
        // STICKY — gardes à sortie précoce, elvis terminaux, affectations,
        // accès sûr, corps de while — qui TIENNENT quoi qu'il arrive dans
        // la suite de l'expression : un `||` dans une lambda n'invalide
        // jamais une garde déjà franchie).
        var current: Raffinement? = null
        var guard: Raffinement? = null
        // Les propriétés `val t = X?.f(…)` déjà traversées (V-A) : la
        // non-nullité de `t` (garde ou cast) entraîne celle de `X`.
        val baseSurePerProperty = mutableMapOf<String, String>()
        for (ancestor in chainAncestors(tree.node, position)) {
            when (ancestor.kind) {
                KtNodeTypes.IF -> {
                    val alors = ancestor.children.firstOrNull { it.kind == KtNodeTypes.THEN }
                    if (alors != null && covers(alors, position)) {
                        val carte = analyzeConjonctions(
                            ancestor.children.firstOrNull { it.kind == KtNodeTypes.CONDITION },
                        )
                        applySiNonOmbre(carte, name, alors, position)?.let { current = it }
                        // V-A : un cast/garde sur `t` où `val t = nom?.f(…)`
                        // précède rend la BASE `nom` non nulle dans le THEN.
                        if (current == null) {
                            for ((property, base) in baseSurePerProperty) {
                                if (base != name) continue
                                if (carte == null || carte[property] == null) continue
                                applySiNonOmbre(carte, property, alors, position) ?: continue
                                guard = Raffinement(typeName = null, nonNul = true)
                            }
                        }
                    }
                    // V-B — la branche ELSE d'une IF-EXPRESSION `if (nom ==
                    // null) a else …nom…` voit le nom NON NUL (la
                    // négation de la condition) : garde STICKY.
                    val sinon = ancestor.children.firstOrNull { it.kind == KtNodeTypes.ELSE }
                    if (sinon != null && covers(sinon, position) && guard == null) {
                        val condition = ancestor.children
                            .firstOrNull { it.kind == KtNodeTypes.CONDITION }
                            ?.children?.firstOrNull()
                        if (condition != null && condition.kind == KtNodeTypes.BINARY_EXPRESSION &&
                            gateOperation(condition, KtTokens.EQEQ)
                        ) {
                            val sujets = condition.children.filter { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                            val nuls = condition.children.filter { it.kind == KtNodeTypes.NULL }
                            if (sujets.size == 1 && nuls.isNotEmpty() &&
                                sujets.single().textCanonique == name
                            ) {
                                guard = Raffinement(typeName = null, nonNul = true)
                            }
                        }
                    }
                }
                KtNodeTypes.BINARY_EXPRESSION -> {
                    // L'opérande DROIT d'un && voit les casts de la chaîne
                    // GAUCHE (fiche 046) ; l'opérande DROIT d'un || dont la
                    // GAUCHE est `nom == null` voit `nom` NON NUL (V-A) ;
                    // tout autre || ANNULE les raffinements de condition.
                    if (gateOperation(ancestor, KtTokens.ANDAND)) {
                        val children = ancestor.children
                        val right = children.lastOrNull()
                        if (right != null && covers(right, position)) {
                            analyzeConjonctions(children.firstOrNull())?.get(name)?.let { current = it }
                        }
                    } else if (gateOperation(ancestor, KtTokens.OROR)) {
                        val children = ancestor.children
                        val right = children.lastOrNull()
                        if (right != null && covers(right, position)) {
                            nulliteLeftOfDisjonction(children.firstOrNull(), name)?.let { current = it }
                        } else {
                            current = null
                        }
                    }
                }
                KtNodeTypes.WHILE -> {
                    // V-A : la CONDITION d'un while (gardes `!= null` et
                    // casts) domine le CORPS — chaque itération la revérifie
                    // (raffinement STICKY : un `||` dans le corps ne
                    // l'invalide pas).
                    val condition = ancestor.children.firstOrNull { it.kind == KtNodeTypes.CONDITION }
                        ?: continue
                    val holder = ancestor.children.firstOrNull { covers(it, position) } ?: continue
                    if (holder.start <= condition.start) continue
                    analyzeConjonctions(condition)?.get(name)?.let { guard = it }
                }
                KtNodeTypes.WHEN -> {
                    val entry = ancestor.children.firstOrNull {
                        it.kind == KtNodeTypes.WHEN_ENTRY && covers(it, position)
                    } ?: continue
                    // Le CORPS de l'entrée (après les conditions) : les
                    // conditions `nom is T` castent le corps.
                    val body = entry.children.lastOrNull { !isConditionQuand(it) } ?: continue
                    if (!covers(body, position)) continue
                    val sujet = sujetOfQuand(ancestor)
                    for (condition in entry.children) {
                        if (!isConditionQuand(condition) || condition.start > body.start) continue
                        analyzeConjonctions(condition)?.get(name)?.let { current = it }
                        // V-A — `when` À SUJET : le motif `is T` caste le
                        // SUJET implicite dans le corps de l'entrée.
                        if (sujet?.kind == KtNodeTypes.REFERENCE_EXPRESSION &&
                            sujet.textCanonique == name
                        ) {
                            raffinementPatternSujet(condition)?.let { current = it }
                        }
                    }
                    // V-A — sujet `nom?.x` : la comparaison d'entrée ne
                    // s'exécute que sujet NON NUL, donc `nom` non nul dans
                    // les corps.
                    val base = sujet?.let(::baseReferenceSure)
                    if (base == name) {
                        guard = Raffinement(typeName = null, nonNul = true)
                    }
                }
                KtNodeTypes.SAFE_ACCESS_EXPRESSION -> {
                    // V-A — la LAMBDA (ou le sélecteur) d'un accès sûr ne
                    // s'exécute que si la BASE est non nulle (STICKY : un
                    // `||` dans la lambda ne ramène pas la base à nulle).
                    val children = ancestor.children
                    val selector = children.getOrNull(1)
                    if (selector != null && position >= selector.start) {
                        if (baseReferenceSure(children.firstOrNull()) == name) {
                            guard = Raffinement(typeName = null, nonNul = true)
                        }
                    }
                }
                KtNodeTypes.BLOCK -> {
                    // Les instructions PRÉCÉDENTES du bloc : les gardes à
                    // sortie précoce castent la suite, une locale du même
                    // nom OMBRE (le raffinement ne fuit pas).
                    val holder = ancestor.children.firstOrNull { covers(it, position) } ?: continue
                    for (frere in ancestor.children) {
                        if (frere === holder) break
                        if (frere.kind == KtNodeTypes.PROPERTY) {
                            val init = initializerOfProperty(frere)
                            // V-A — `val t = X?.f(…)…` : la base d'un accès
                            // sûr devient la base SÛRE de la propriété.
                            baseReferenceSure(init)?.let { base ->
                                nameOfDeclaration(frere)?.let { property ->
                                    baseSurePerProperty[property] = base
                                    // V-A — elvis TERMINAL : la base de
                                    // l'accès sûr est NON NULLE pour la
                                    // suite (`X?.f() ?: return`).
                                    if (elvisTerminal(init) && base == name) {
                                        guard = Raffinement(typeName = null, nonNul = true)
                                    }
                                }
                            }
                            if (nameOfDeclaration(frere) != name) continue
                            // V-A — `val v = … ?: terminal` : `v` NON NUL
                            // pour la suite (l'elvis à sortie précoce).
                            if (elvisTerminal(init)) {
                                guard = Raffinement(typeName = null, nonNul = true)
                            } else {
                                current = null
                                guard = null
                            }
                            continue
                        }
                        // V-A — une AFFECTATION précédente au nom : la
                        // valeur est certainement assignée avant l'accès
                        // (le flot d'assignation est hors preuve — muet).
                        if (frere.kind == KtNodeTypes.BINARY_EXPRESSION &&
                            targetAssignment(frere) == name
                        ) {
                            guard = Raffinement(typeName = null, nonNul = true)
                            continue
                        }
                        // V-A — `requireNotNull(nom)`/`checkNotNull(nom)` en
                        // instruction : la suite voit le nom NON NUL.
                        if (frere.kind == KtNodeTypes.CALL_EXPRESSION &&
                            guardRequireNotNull(frere, name)
                        ) {
                            guard = Raffinement(typeName = null, nonNul = true)
                            continue
                        }
                        if (frere.kind != KtNodeTypes.IF) continue
                        val carte = analyzeGuard(frere) ?: continue
                        carte[name]?.let { guard = it }
                    }
                }
                else -> Unit
            }
        }
        return current ?: guard
    }

    /** Le SUJET d'un `when` (premier enfant hors entrées) ; `null` sans sujet. */
    private fun sujetOfQuand(quand: NodeTree): NodeTree? =
        quand.children.firstOrNull { it.kind != KtNodeTypes.WHEN_ENTRY }

    /**
     * Le raffinement d'un MOTIF d'entrée de `when` À SUJET (V-A) : `is T`
     * caste le sujet implicite — le motif ne porte PAS la référence du
     * sujet (elle est implicite dans la grammaire).
     */
    private fun raffinementPatternSujet(condition: NodeTree): Raffinement? {
        val pattern = when (condition.kind) {
            KtNodeTypes.WHEN_CONDITION_IS_PATTERN,
            KtNodeTypes.WHEN_CONDITION_EXPRESSION,
            -> condition.children.firstOrNull() ?: return null
            else -> condition
        }
        if (pattern.kind != KtNodeTypes.IS_EXPRESSION) return null
        val negatif = pattern.children.any {
            it.kind == KtNodeTypes.OPERATION_REFERENCE && it.tokensPropres.any { j ->
                j.kind == KtTokens.NOT_IS
            }
        }
        if (negatif) return null
        val type = pattern.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.let(::nameTypeEcrit) ?: return null
        return Raffinement(typeName = type, nonNul = false)
    }

    /**
     * La BASE REFERENCE d'une chaîne d'accès sûr (V-A) : le récepteur le
     * plus profond d'une chaîne `a?.b?.c` — `null` si la base n'est pas un
     * nom simple. L'opérande GAUCHE d'un elvis (`a?.f() ?: …`) se déroule
     * d'abord (la base sûre vit à gauche de l'elvis).
     */
    private fun baseReferenceSure(node: NodeTree?): String? {
        var current = node ?: return null
        if (current.kind == KtNodeTypes.BINARY_EXPRESSION && gateOperation(current, KtTokens.ELVIS)) {
            current = current.children.firstOrNull() ?: return null
        }
        while (current.kind == KtNodeTypes.SAFE_ACCESS_EXPRESSION) {
            current = current.children.firstOrNull() ?: return null
        }
        if (current.kind != KtNodeTypes.REFERENCE_EXPRESSION) return null
        return current.textCanonique.ifEmpty { null }
    }

    /**
     * L'opérande DROIT d'un `||` voit la NON-NULLITÉ du nom si la GAUCHE
     * (ou un DISJONCT de sa chaîne `a == null || b || c`) est `nom == null`
     * (V-A — la disjonction ne s'exécute à droite que si le nom n'est pas
     * nul) ; sinon la disjonction n'apporte rien (conservateur).
     */
    private fun nulliteLeftOfDisjonction(left: NodeTree?, name: String): Raffinement? {
        if (left == null) return null
        // V-A — la chaîne de disjonction se déroule en FEUILLES (un `||`
        // imbriqué à gauche ou la comparaison DIRECTE `nom == null`).
        val disjoncts = if (left.kind == KtNodeTypes.BINARY_EXPRESSION &&
            gateOperation(left, KtTokens.OROR)
        ) {
            disjonctsOfDisjonction(left) ?: return null
        } else {
            listOf(left)
        }
        for (disjonct in disjoncts) {
            if (disjonct.kind != KtNodeTypes.BINARY_EXPRESSION) continue
            if (!gateOperation(disjonct, KtTokens.EQEQ)) continue
            val sujets = disjonct.children.filter { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            val nuls = disjonct.children.filter { it.kind == KtNodeTypes.NULL }
            if (sujets.size != 1 || nuls.isEmpty()) continue
            if (sujets.single().textCanonique == name) return Raffinement(typeName = null, nonNul = true)
        }
        return null
    }

    /** Les DISJONCTS d'une chaîne `||` (V-A) ; `null` si ce n'en est pas une. */
    private fun disjonctsOfDisjonction(node: NodeTree?): List<NodeTree>? {
        if (node == null) return null
        if (node.kind != KtNodeTypes.BINARY_EXPRESSION) return null
        if (!gateOperation(node, KtTokens.OROR)) return null
        val disjoncts = mutableListOf<NodeTree>()
        fun etendre(current: NodeTree) {
            if (current.kind == KtNodeTypes.BINARY_EXPRESSION && gateOperation(current, KtTokens.OROR)) {
                current.children.firstOrNull()?.let(::etendre)
                current.children.lastOrNull()?.let(::etendre)
            } else {
                disjoncts.add(current)
            }
        }
        etendre(node)
        return disjoncts
    }

    /** L'INITIALISATEUR d'une PROPERTY (dernier enfant hors type/modificateurs). */
    private fun initializerOfProperty(property: NodeTree): NodeTree? {
        return property.children.lastOrNull {
            it.kind != KtNodeTypes.TYPE_REFERENCE &&
                it.kind != KtNodeTypes.MODIFIER_LIST &&
                it.kind != KtNodeTypes.PROPERTY_DELEGATE &&
                it.kind != KtNodeTypes.PROPERTY_ACCESSOR
        }
    }

    /**
     * L'expression porte-t-elle un ELVIS à sortie précoce au SOMMET (V-A :
     * `… ?: return/throw/break/continue`) — la valeur en est NON NULLE
     * pour la suite du bloc.
     */
    private fun elvisTerminal(expression: NodeTree?): Boolean {
        if (expression == null || expression.kind != KtNodeTypes.BINARY_EXPRESSION) return false
        if (!gateOperation(expression, KtTokens.ELVIS)) return false
        val right = expression.children.lastOrNull() ?: return false
        return when (right.kind) {
            KtNodeTypes.RETURN, KtNodeTypes.THROW -> true
            KtNodeTypes.CONTINUE, KtNodeTypes.BREAK -> true
            else -> false
        }
    }

    /** La CIBLE d'une affectation `=` (V-A) ; `null` si ce n'en est pas une. */
    private fun targetAssignment(binary: NodeTree): String? {
        val operation = binary.children.indexOfFirst { it.kind == KtNodeTypes.OPERATION_REFERENCE }
        if (operation <= 0) return null
        if (!gateTokenOperation(binary.children[operation], KtTokens.EQ)) return null
        val target = binary.children[operation - 1]
        if (target.kind != KtNodeTypes.REFERENCE_EXPRESSION) return null
        return target.textCanonique.ifEmpty { null }
    }

    /**
     * Applique la carte d'un THEN en vérifiant l'OMBAGE : une locale du
     * même nom déclarée dans la branche APRÈS la condition et AVANT la
     * position coupe le cast (fiche 046 : le cast ne fuit pas).
     */
    private fun applySiNonOmbre(
        carte: Map<String, Raffinement>?,
        name: String,
        alors: NodeTree,
        position: Int,
    ): Raffinement? {
        val raffinement = carte?.get(name) ?: return null
        if (localeOmbre(alors, name, position)) return null
        return raffinement
    }

    /** Une locale du nom déclarée dans le sous-arbre AVANT la position ? */
    private fun localeOmbre(root: NodeTree, name: String, position: Int): Boolean {
        if (root.kind == KtNodeTypes.PROPERTY) {
            return nameOfDeclaration(root) == name && root.end <= position
        }
        return root.children.any { localeOmbre(it, name, position) }
    }

    /**
     * La carte des raffinements des CONJONCTIONS d'une condition (`&&`
     * uniquement — un `||` ANNULE tout, bornologie ADR 0107) : les feuilles
     * `nom is T` castent, `nom != null` non-nullifie.
     *
     * @param condition le nœud condition (ou conjoint gauche) ;
     * @return la carte nom → raffinement ; `null` si un `||` s'y trouve.
     */
    private fun analyzeConjonctions(condition: NodeTree?): Map<String, Raffinement>? {
        if (condition == null) return null
        // Une condition ENVELOPPE son expression (CONDITION autour de
        // l'IS_EXPRESSION ou du binaire) : le déballage rend l'analyse
        // uniforme — de même pour une condition d'entrée de `when`.
        val node = when (condition.kind) {
            KtNodeTypes.CONDITION,
            KtNodeTypes.WHEN_CONDITION_EXPRESSION,
            KtNodeTypes.WHEN_CONDITION_IS_PATTERN,
            -> condition.children.firstOrNull() ?: return emptyMap()
            else -> condition
        }
        if (node.kind == KtNodeTypes.BINARY_EXPRESSION) {
            if (gateOperation(node, KtTokens.OROR)) return null
            if (gateOperation(node, KtTokens.ANDAND)) {
                val left = analyzeConjonctions(node.children.firstOrNull()) ?: return null
                val right = analyzeConjonctions(node.children.lastOrNull()) ?: return null
                return left + right
            }
            // `nom != null` : non-nullification en conjonction.
            if (gateOperation(node, KtTokens.EXCLEQ)) {
                raffinementNullite(node)?.let { return mapOf(it) }
            }
            return emptyMap()
        }
        if (node.kind == KtNodeTypes.IS_EXPRESSION) {
            val cast = raffinementCast(node, positive = true) ?: return emptyMap()
            return mapOf(cast)
        }
        return emptyMap()
    }

    /**
     * La carte d'une GARDE à sortie précoce (`if (nom !is T) return`) : le
     * négatif caste la SUITE du bloc — la brèche doit être TERMINALE
     * (`return`/`throw` en dernière instruction). V-A : la garde à
     * DISJONCTION (`if (nom == null || autre) return`) caste AUSSI la
     * suite — chaque disjonction franchie implique sa négation.
     *
     * @param si le nœud IF candidat ;
     * @return la carte ; `null` si la forme n'est pas une garde terminale.
     */
    private fun analyzeGuard(si: NodeTree): Map<String, Raffinement>? {
        val alors = si.children.firstOrNull { it.kind == KtNodeTypes.THEN } ?: return null
        if (!isTerminal(alors)) return null
        val enveloppe = si.children.firstOrNull { it.kind == KtNodeTypes.CONDITION } ?: return null
        val condition = enveloppe.children.firstOrNull() ?: return null
        // V-A — une DISJONCTION de gardes : chaque disjonct `nom == null`
        // (ou `nom !is T`) caste la SUITE (la garde n'a passé que si TOUTES
        // les disjonctions étaient FAUSSES).
        if (condition.kind == KtNodeTypes.BINARY_EXPRESSION &&
            gateOperation(condition, KtTokens.OROR)
        ) {
            val carte = mutableMapOf<String, Raffinement>()
            if (!collectGuardsDisjonction(condition, carte)) return null
            if (carte.isEmpty()) return null
            return carte
        }
        if (condition.kind == KtNodeTypes.IS_EXPRESSION) {
            val cast = raffinementCast(condition, positive = false) ?: return null
            return mapOf(cast)
        }
        if (condition.kind == KtNodeTypes.BINARY_EXPRESSION &&
            gateOperation(condition, KtTokens.EQEQ)
        ) {
            raffinementNullite(condition)?.let { return mapOf(it) }
        }
        return null
    }

    /**
     * V-A — collecte les gardes d'une DISJONCTION terminale : chaque
     * disjonct analysable (`nom == null`, `nom !is T`) caste la suite ; un
     * disjonct non analysable n'apporte RIEN (conservateur : aucune
     * contre-preuve).
     *
     * @return `false` si un disjonct casse la forme (l'analyse s'arrête).
     */
    private fun collectGuardsDisjonction(disjonction: NodeTree, carte: MutableMap<String, Raffinement>): Boolean {
        if (disjonction.kind == KtNodeTypes.BINARY_EXPRESSION &&
            gateOperation(disjonction, KtTokens.OROR)
        ) {
            val left = disjonction.children.firstOrNull() ?: return false
            val right = disjonction.children.lastOrNull() ?: return false
            return collectGuardsDisjonction(left, carte) &&
                collectGuardsDisjonction(right, carte)
        }
        if (disjonction.kind == KtNodeTypes.IS_EXPRESSION) {
            raffinementCast(disjonction, positive = false)?.let { carte.putIfAbsent(it.first, it.second) }
            return true
        }
        if (disjonction.kind == KtNodeTypes.BINARY_EXPRESSION &&
            gateOperation(disjonction, KtTokens.EQEQ)
        ) {
            raffinementNullite(disjonction)?.let { carte.putIfAbsent(it.first, it.second) }
            return true
        }
        // Un disjonct sans intérêt (autre comparaison, appel…) : la garde
        // reste VALIDE pour les autres disjoncts (aucune contre-preuve).
        return true
    }

    /**
     * V-A — l'instruction est-elle un `requireNotNull(nom)`/
     * `checkNotNull(nom)` (garde d'invariant : la suite voit le nom NON
     * NUL) ?
     */
    private fun guardRequireNotNull(call: NodeTree, name: String): Boolean {
        val callee = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique ?: return false
        if (callee != "requireNotNull" && callee != "checkNotNull") return false
        val arguments = call.children
            .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
            ?.children?.filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }.orEmpty()
        if (arguments.size != 1) return false
        return arguments.single().children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique == name
    }

    /** La branche est-elle TERMINALE (return/throw en dernière position) ? */
    private fun isTerminal(alors: NodeTree): Boolean {
        return when (alors.kind) {
            KtNodeTypes.RETURN, KtNodeTypes.THROW -> true
            KtNodeTypes.THEN -> alors.children.singleOrNull()?.let { isTerminal(it) } ?: false
            KtNodeTypes.BLOCK -> {
                val last = alors.children.lastOrNull() ?: return false
                last.kind == KtNodeTypes.RETURN || last.kind == KtNodeTypes.THROW
            }
            else -> false
        }
    }

    /**
     * Le raffinement d'un IS_EXPRESSION : `nom is T` (positif) caste en
     * position de conjonction ; `nom !is T` (négatif) caste en position de
     * GARDE (la suite du bloc).
     *
     * @return la paire nom → raffinement ; `null` si la forme ne s'y prête
     * pas (sujet non nominal, type illisible, polarité inadaptée).
     */
    private fun raffinementCast(est: NodeTree, positive: Boolean): Pair<String, Raffinement>? {
        val sujet = est.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?: return null
        val negatif = est.children.any {
            it.kind == KtNodeTypes.OPERATION_REFERENCE && it.tokensPropres.any { j ->
                j.kind == KtTokens.NOT_IS
            }
        }
        if (negatif == positive) return null
        val name = sujet.textCanonique
        if (name.isEmpty()) return null
        val type = est.children.firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.let(::nameTypeEcrit) ?: return null
        return name to Raffinement(typeName = type, nonNul = false)
    }

    /** Le raffinement `nom != null` (paire nom → non-nul) ou `nom == null` en garde. */
    private fun raffinementNullite(binary: NodeTree): Pair<String, Raffinement>? {
        val left = binary.children.firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?: return null
        if (binary.children.none { it.kind == KtNodeTypes.NULL }) return null
        val name = left.textCanonique
        if (name.isEmpty()) return null
        return name to Raffinement(typeName = null, nonNul = true)
    }

    // ------------------------------------------------------------------
    // L'attente des lambdas (fiche 046).
    // ------------------------------------------------------------------

    /**
     * Les types ATTENDUS des paramètres de la lambda contenant la position
     * (fiche 046) : le paramètre explicite et `it` s'y typent.
     *
     * Les attentes DÉMONTRABLES : le paramètre correspondant d'une fonction
     * DU PROJET appelée avec la lambda en position (`repeter(2) { s -> … }`
     * — la fonction déclare `action: (String) -> Unit`), la MÉTHODE UNIQUE
     * d'une interface du projet en conversion SAM (`Ecrivain { l -> … }`)
     * et le TYPE DE FONCTION ÉCRIT d'une propriété initialisée par la
     * lambda (`val cb: (String) -> Unit = { s -> … }`). Sans attente
     * démontrable : `null` (aucun membre — sous-rapport D3).
     *
     * @param arbre la racine du document ;
     * @param position l'offset DANS le corps de la lambda ;
     * @param univers l'univers des preuves ;
     * @return les types écrits attendus, PAR INDEX de paramètre ; `null`
     * sans attente démontrable.
     */
    internal fun waitLambdaAuPoint(
        tree: KtFile,
        position: Int,
        univers: UniversPreuves,
        link: MarcheTypee.Link? = null,
        stack: StackThis = StackThis.VIDE,
    ): List<String>? {
        // La lambda englobante la plus profonde.
        val literal = chainAncestors(tree.node, position)
            .lastOrNull { it.kind == KtNodeTypes.FUNCTION_LITERAL } ?: return null

        // La chaîne lambda ← LAMBDA_EXPRESSION ← (LAMBDA_ARGUMENT | PROPERTY…).
        val expression = chainAncestors(tree.node, literal.start)
            .lastOrNull { it.kind == KtNodeTypes.LAMBDA_EXPRESSION } ?: return null
        val chain = chainAncestors(tree.node, expression.start)
        val parent = chain.getOrNull(chain.indexOf(expression) - 1) ?: return null
        return when (parent.kind) {
            KtNodeTypes.LAMBDA_ARGUMENT -> {
                // Le parent du LAMBDA_ARGUMENT est le CALL porteur.
                val call = chainAncestors(tree.node, parent.start)
                    .getOrNull(chainAncestors(tree.node, parent.start).indexOf(parent) - 1)
                if (call?.kind == KtNodeTypes.CALL_EXPRESSION) {
                    waitOfLappel(call, univers)
                        ?: waitSelectorClasspath(call, univers, link, stack)
                        ?: waitExtensionClasspath(call, univers, link, stack)
                } else {
                    null
                }
            }
            KtNodeTypes.VALUE_ARGUMENT ->
                waitOfLargument(parent, univers) ?: waitExtensionClasspathArgument(parent, univers, link, stack)
            KtNodeTypes.PROPERTY -> waitOfProperty(parent)
            else -> null
        }
    }

    /**
     * L'attente d'une lambda passée à un SÉLECTEUR sur récepteur CLASSPATH
     * typé (vague 2f — fiche 047 : `vue.setOnClickListener { v -> … }` —
     * le paramètre du membre est une interface SAM de bibliothèque, sa
     * méthode UNIQUE type la lambda). La chaîne remonte au DOT porteur,
     * le récepteur se type, le membre se lit dans la vue JVM.
     */
    private fun waitSelectorClasspath(
        call: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link?,
        stack: StackThis,
    ): List<String>? {
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return null
        val chain = chainAncestors(univers.tree.node, call.start)
        val holder = chain.getOrNull(chain.indexOf(call) - 1) ?: return null
        if (holder.kind != KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
            holder.kind != KtNodeTypes.SAFE_ACCESS_EXPRESSION
        ) {
            return null
        }
        val receiver = holder.children.firstOrNull() ?: return null
        val linkEffective = link
            ?: MarcheTypee.Link(tree = univers.tree, univers = univers, region = null)
        val typeReceiver = typeOfLexpression(receiver, univers, linkEffective, stack) ?: return null
        if (typeReceiver !is TypeValue.Jvm) return null
        val view = univers.viewJvm ?: return null
        val member = view.memberChain(univers.mapeJvm(typeReceiver.fqcn), name) ?: return null
        // Le paramètre d'index de la lambda : l'argument ORDINAIRE compte
        // (le trailing lambda est le DERNIER paramètre du membre).
        val signatures = member.signatures.filter { !it.isField }
        for (signature in signatures) {
            val parameters = signature.parameters ?: continue
            val sam = parameters.lastOrNull() ?: continue
            // L'interface SAM de bibliothèque : sa méthode UNIQUE type la
            // lambda (les paramètres de CETTE méthode).
            val declares = view.membersDeclares(sam) ?: continue
            val methods = declares.members.filter { !it.isField }
            if (methods.size != 1) continue
            val wait = methods.single().parameters() ?: continue
            return wait.map { it.substringAfterLast('.') }
        }
        return null
    }

    /**
     * V-B — l'attente d'une lambda passée à une EXTENSION du CLASSPATH
     * (ADR 0123 : la substitution des paramètres de type) : le récepteur
     * TYPAÉ portant des ARGUMENTS DE TYPE écrits (`List<Client>`) prête
     * ses arguments au paramètre FONCTIONNEL de l'extension
     * (`Iterable<T>.map(transform: (T) -> R)` — T ← Client) : `it` se
     * type par l'ÉLÉMENT, ses sélecteurs se prouvent.
     *
     * La substitution est POSITIONNELLE et BORNÉE : seuls les paramètres
     * de type à UNE lettre majuscule du type fonctionnel se substituent
     * (le N-ième ← le N-ième argument du récepteur — `Map<K, V>.forEach
     * {(K, V) -> …}` substitue K et V) ; tout autre texte reste tel quel
     * (jamais une inférence — SPECIFICATION-TYPES.md).
     *
     * @param appel le CALL porteur (callee sans récepteur propre) ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région ;
     * @param pile la pile des this ;
     * @return les types écrits attendus des paramètres de la lambda ;
     * `null` sans extension candidate démontrable.
     */
    private fun waitExtensionClasspath(
        call: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link?,
        stack: StackThis,
    ): List<String>? {
        val typeReceiver = receiverTypeOfLappel(call, univers, link, stack) ?: return null
        if (typeReceiver !is TypeValue.Jvm) return null
        if (typeReceiver.arguments.isEmpty()) return null
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return null
        val extensions = univers.extensionsApplicables(typeReceiver.fqcn, name)
        for (extension in extensions) {
            waitOfParameterFunctional(extension.parameters.lastOrNull())?.let { parameters ->
                val substitues = substituerParametersOfType(parameters, typeReceiver.arguments)
                if (substitues != parameters) return substitues
            }
        }
        return null
    }

    /**
     * V-B — l'attente d'une lambda en ARGUMENT PARENTHÉSÉ d'une extension
     * du classpath (`clients.map({ it.nom })`) : le porteur qualifié se
     * remonte depuis l'argument, miroir de [attenteExtensionClasspath].
     */
    private fun waitExtensionClasspathArgument(
        argument: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link?,
        stack: StackThis,
    ): List<String>? {
        val list = chainAncestors(univers.tree.node, argument.start)
            .lastOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST } ?: return null
        val call = chainAncestors(univers.tree.node, list.start)
            .lastOrNull { it.kind == KtNodeTypes.CALL_EXPRESSION } ?: return null
        return waitExtensionClasspath(call, univers, link, stack)
    }

    /**
     * V-B — le RÉCEPTEUR typé d'un appel qualifié (le porteur DOT/SAFE de
     * l'appel) ; `null` pour un appel nu ou un récepteur non typable.
     */
    private fun receiverTypeOfLappel(
        call: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link?,
        stack: StackThis,
    ): TypeValue? {
        val chain = chainAncestors(univers.tree.node, call.start)
        val holder = chain.getOrNull(chain.indexOf(call) - 1) ?: return null
        if (holder.kind != KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
            holder.kind != KtNodeTypes.SAFE_ACCESS_EXPRESSION
        ) {
            return null
        }
        val receiver = holder.children.firstOrNull() ?: return null
        val linkEffective = link
            ?: MarcheTypee.Link(tree = univers.tree, univers = univers, region = null)
        return typeOfLexpression(receiver, univers, linkEffective, stack)
    }

    /**
     * V-B — les paramètres du TYPE FONCTIONNEL écrit d'un paramètre
     * d'appelable. Deux formes rendues :
     *
     * - la forme DÉCODEE du classpath — `Function1<T, R>` (le miroir JVM
     *   du type fonctionnel : les N premiers arguments sont les
     *   PARAMÈTRES, le dernier est le RETOUR — `Function2<K, V, Unit>`
     *   rend `["K", "V"]`) ;
     * - la forme ÉCRITE du projet — `(T) -> R`, `(K, V) -> Unit`.
     *
     * `null` si le type n'est pas fonctionnel ou illisible.
     */
    private fun waitOfParameterFunctional(parameter: jo.codeide.lsp.kotlin.index.ParameterCallable?): List<String>? {
        val type = parameter?.type ?: return null
        if (type.startsWith("Function") && type.contains('<') && type.endsWith('>')) {
            val arguments = type.substringAfter('<').removeSuffix(">").split(',').map { it.trim() }
            if (arguments.size < 2) return null
            return arguments.dropLast(1).filter { it.isNotEmpty() }.ifEmpty { null }
        }
        if (!type.contains("->")) return null
        val parameters = type.substringBefore("->")
            .removePrefix("(")
            .removeSuffix(")")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parameters.isEmpty()) return null
        return parameters
    }

    /**
     * V-B — la SUBSTITUTION positionnelle : chaque paramètre de type à
     * UNE lettre majuscule (le N-ième en ordre) ← le N-ième argument
     * écrit du récepteur (`(T) -> R` + `List<Client>` → `["Client"]`).
     * Les autres textes restent tels quels.
     */
    /**
     * Les paquets VISIBLES pour un appelable top-level du classpath au
     * point courant (chantier typage inféré) : paquet du document, paquets
     * IMPORTÉS (miroir signature/survol/définition) et paquets par défaut.
     */
    private fun pkgsVisibleFor(univers: UniversPreuves): Set<String> {
        val visible = HashSet<String>(UniversPreuves.PKGS_DEFAUT)
        visible.add(univers.pkg)
        for (directive in univers.tree.imports()) {
            val path = directive.nameQualifie() ?: continue
            visible.add(
                if (directive.isJoker()) path else path.substringBeforeLast('.', ""),
            )
        }
        return visible
    }

    /**
     * Les arguments de type ÉCRITS d'un appel (`mutableMapOf<Long, Note>`)
     * — la liste TYPE_ARGUMENT_LIST du CALL, rendue en noms simples ; vide
     * si l'appel n'écrit pas ses arguments de type.
     */
    private fun argumentsTypeEcrits(call: NodeTree): List<String> {
        // L'appel nu porte la liste ENFANT ; l'appel qualifié la porte sur
        // son sélecteur CALL enfant.
        val holders = listOf(call) + call.children.filter {
            it.kind == KtNodeTypes.CALL_EXPRESSION || it.kind == KtNodeTypes.REFERENCE_EXPRESSION
        }
        for (holder in holders) {
            val list = holder.children.firstOrNull { it.kind == KtNodeTypes.TYPE_ARGUMENT_LIST }
                ?: holder.children.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
                    ?.children?.firstOrNull { it.kind == KtNodeTypes.TYPE_ARGUMENT_LIST }
                ?: continue
            val arguments = list.children
                .filter { it.kind == KtNodeTypes.TYPE_PROJECTION }
                .mapNotNull { it.textCanonique.trim().removePrefix("*").ifEmpty { null } }
            if (arguments.isNotEmpty()) return arguments
        }
        return emptyList()
    }

    /**
     * Session 5 — l'INFÉRENCE des FABRIQUES stdlib depuis les ARGUMENTS
     * DE VALEUR (la limite connue du rapport test : `val notes =
     * mutableMapOf("cle" to Note())` sans type écrit ne typait pas
     * `notes.values`). Borné aux fabriques SIMPLES :
     *  - listOf/mutableListOf/setOf/mutableSetOf : le type du PREMIER
     *    argument de valeur ;
     *  - mapOf/mutableMapOf : K du PREMIER `a to b` (sa gauche), V de sa
     *    droite.
     * Le premier argument MUET (appel vide, argument non typé) rend null
     * — conservateur, jamais de type inventé (ADR 0107).
     */
    private fun infirerFabriqueStdlib(
        name: String,
        call: NodeTree,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        stack: StackThis,
    ): TypeValue? {
        val list = call.children.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
            ?: call.children.firstOrNull { it.kind == KtNodeTypes.CALL_EXPRESSION }
                ?.children?.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
            ?: return null
        val values = list.children.filter { it.kind == KtNodeTypes.VALUE_ARGUMENT }
        val first = values.firstOrNull()?.children?.firstOrNull() ?: return null
        // Le nom SIMPLE d'un type (Jvm ou Projet — `Note` du projet type
        // `MutableMap<String, Note>` aussi bien que `String` stdlib).
        fun nameSimpleOf(expression: NodeTree): String? {
            val type = typeOfLexpression(expression, univers, link, stack) ?: return null
            return when (type) {
                is TypeValue.Jvm -> type.fqcn.substringAfterLast('.')
                is TypeValue.Project -> type.type.nameSimple
            }
        }
        return when (name) {
            "listOf", "mutableListOf", "setOf", "mutableSetOf" -> {
                val element = nameSimpleOf(first) ?: return null
                val fqcn = if (name.startsWith("mutable")) {
                    if (name.endsWith("ListOf")) "kotlin.collections.MutableList" else "kotlin.collections.MutableSet"
                } else {
                    if (name.endsWith("ListOf")) "kotlin.collections.List" else "kotlin.collections.Set"
                }
                TypeValue.Jvm(fqcn, listOf(element))
            }
            "mapOf", "mutableMapOf" -> {
                // Le premier argument doit être un `a to b` — le `to` est
                // un IDENTIFIER (pas un opérateur) : lu par le TEXTE du
                // jeton de l'OPERATION_REFERENCE.
                val binary = first.takeIf { it.kind == KtNodeTypes.BINARY_EXPRESSION } ?: return null
                val operation = binary.children.firstOrNull { it.kind == KtNodeTypes.OPERATION_REFERENCE }
                    ?: return null
                if (operation.tokensPropres.none { it.text == "to" }) return null
                val left = binary.children.firstOrNull { it.kind != KtNodeTypes.OPERATION_REFERENCE }
                    ?: return null
                val right = binary.children.lastOrNull { it.kind != KtNodeTypes.OPERATION_REFERENCE }
                    ?: return null
                val k = nameSimpleOf(left) ?: return null
                val v = nameSimpleOf(right) ?: return null
                val fqcn = if (name == "mutableMapOf") "kotlin.collections.MutableMap" else "kotlin.collections.Map"
                TypeValue.Jvm(fqcn, listOf(k, v))
            }
            else -> null
        }
    }

    /**
     * La SUBSTITUTION des paramètres de type d'un retour générique par les
     * arguments écrits (`MutableMap<K, V>` + [Long, Note] →
     * `MutableMap<Long, Note>`) ; `null` si le retour n'est pas générique
     * ou si l'arité ne correspond pas (conservateur).
     */
    private fun substituerTypeResult(result: String, arguments: List<String>): String? {
        if (!result.contains('<')) return null
        val parameters = result.substringAfter('<').removeSuffix(">").split(',').map { it.trim() }
        if (parameters.size != arguments.size) return null
        val substitues = parameters.mapIndexed { index, parameter ->
            if (parameter.length == 1 && parameter[0] in 'A'..'Z') arguments[index] else parameter
        }
        return result.substringBefore('<') + "<" + substitues.joinToString(", ") + ">"
    }

    /**
     * Les ARGUMENTS de type d'un FQCN générique rendu (`MutableMap<Long,
     * Note>` → [Long, Note]) — la forme interne de [TypeValeur.Jvm].
     */
    private fun extractArguments(typeRendered: String): List<String> {
        if (!typeRendered.contains('<')) return emptyList()
        return typeRendered.substringAfter('<').removeSuffix(">").split(',').map { it.trim() }
    }

    private fun substituerParametersOfType(parameters: List<String>, arguments: List<String>): List<String> {
        var rank = 0
        return parameters.map { parameter ->
            if (parameter.length == 1 && parameter[0] in 'A'..'Z') {
                val substitue = arguments.getOrNull(rank)
                rank++
                substitue ?: parameter
            } else {
                parameter
            }
        }
    }

    /**
     * L'INDEX du paramètre NOMMÉ de la lambda englobante (`s` dans
     * `{ s -> … }`) — l'attente type le paramètre à son index ; `null` si
     * la position n'est pas dans une lambda paramétrée par ce nom.
     */
    private fun indexParameterLambda(tree: KtFile, position: Int, name: String): Int? {
        val literal = chainAncestors(tree.node, position)
            .lastOrNull { it.kind == KtNodeTypes.FUNCTION_LITERAL } ?: return null
        val list = literal.children
            .firstOrNull { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST } ?: return null
        val indices = list.children
            .filter { it.kind == KtNodeTypes.VALUE_PARAMETER }
            .mapIndexed { index, parameter -> index to nameOfDeclaration(parameter) }
        return indices.firstOrNull { it.second == name }?.first
    }

    /** L'attente d'une lambda en ARGUMENT PARENTHÉSÉ (`f(2, { s -> … })`). */
    private fun waitOfLargument(
        argument: NodeTree,
        univers: UniversPreuves,
    ): List<String>? {
        val list = chainAncestors(univers.tree.node, argument.start)
            .lastOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST } ?: return null
        val call = chainAncestors(univers.tree.node, list.start)
            .lastOrNull { it.kind == KtNodeTypes.CALL_EXPRESSION } ?: return null
        val index = list.children.indexOf(argument)
        return waitOfLappel(call, univers, index)
    }

    /**
     * Le RÉCEPTEUR ATTENDU de la lambda englobante (étage 3 vague 3d —
     * fiche 038 : le paramètre `content: RowScope.() -> Unit` de Compose
     * `Row { … }` prête RowScope comme this IMPLICITE du corps — le
     * candidat PROJET porte le récepteur ÉCRIT du type fonctionnel, le
     * candidat CLASSPATH le porte par la forme RENDUE `Function1<R, U>`
     * du descripteur amont — `buildList { add(…) }` prête MutableList).
     *
     * @param arbre la racine du document ;
     * @param position l'offset DANS le corps de la lambda ;
     * @param univers l'univers des preuves ;
     * @return le type du récepteur attendu ; `null` sans attente
     * démontrable (lambda orpheline, appel inconnu, type sans récepteur).
     */
    internal fun receiverAttenduOfLambda(
        tree: KtFile,
        position: Int,
        univers: UniversPreuves,
    ): TypeValue? {
        val literal = chainAncestors(tree.node, position)
            .lastOrNull { it.kind == KtNodeTypes.FUNCTION_LITERAL } ?: return null
        val expression = chainAncestors(tree.node, literal.start)
            .lastOrNull { it.kind == KtNodeTypes.LAMBDA_EXPRESSION } ?: return null
        val chain = chainAncestors(tree.node, expression.start)
        val parent = chain.getOrNull(chain.indexOf(expression) - 1) ?: return null
        return when (parent.kind) {
            KtNodeTypes.LAMBDA_ARGUMENT -> {
                val chainParent = chainAncestors(tree.node, parent.start)
                val call = chainParent.getOrNull(chainParent.indexOf(parent) - 1)
                if (call?.kind == KtNodeTypes.CALL_EXPRESSION) {
                    receiverOfLappel(call, univers)
                } else {
                    null
                }
            }
            KtNodeTypes.VALUE_ARGUMENT -> {
                val list = chainAncestors(tree.node, parent.start)
                    .lastOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST } ?: return null
                val call = chainAncestors(tree.node, list.start)
                    .lastOrNull { it.kind == KtNodeTypes.CALL_EXPRESSION } ?: return null
                receiverOfLappel(call, univers, list.children.indexOf(parent))
            }
            else -> null
        }
    }

    /**
     * Le récepteur attendu du PARAMÈTRE de lambda d'un appel (l'index du
     * paramètre compte les arguments ORDINAIRES — miroir de
     * [attenteDeLappel]) : le candidat PROJET d'abord (récepteur ÉCRIT du
     * type fonctionnel), puis le candidat CLASSPATH visible (forme RENDUE
     * `Function1<R, U>`).
     */
    private fun receiverOfLappel(
        call: NodeTree,
        univers: UniversPreuves,
        indexLambda: Int = -1,
    ): TypeValue? {
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return null
        val index = if (indexLambda >= 0) {
            indexLambda
        } else {
            call.children
                .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
                ?.children?.size ?: 0
        }
        // Le candidat PROJET : le récepteur ÉCRIT du type fonctionnel du
        // paramètre du même index. Le nom écrit vit dans le FICHIER
        // DÉCLARANT : sa résolution tente le document courant (types du
        // projet, imports, défauts) PUIS le nom simple UNIQUE des entrées
        // du classpath (le récepteur d'un scope classpath — `Ecran(bloc:
        // PorteeEtrangere.() -> Unit)` déclaré dans un autre fichier,
        // dont l'import n'est PAS dans le document en édition).
        for (candidate in univers.model.callables(name, univers.pkg)) {
            val parameter = candidate.parameters.getOrNull(index) ?: continue
            val receiver = parameter.typeFunction?.receiver ?: continue
            resolveReceiverEcrit(univers, receiver)?.let { return it }
        }
        // Le candidat CLASSPATH visible : la forme RENDUE Function1<R, U>
        // du paramètre du même index (package courant et paquets par
        // défaut — la preuve de visibilité, miroir de la voie 6).
        if (univers.index != null) {
            for (callable in univers.index.topPerName(name)) {
                if (callable.pkg != univers.pkg &&
                    callable.pkg !in UniversPreuves.PKGS_DEFAUT
                ) {
                    continue
                }
                val parameter = callable.parameters.getOrNull(index) ?: continue
                val rendered = parameter.type ?: continue
                val receiver = firstArgumentFunction1(rendered) ?: continue
                return univers.resolveTypeEcrit(receiver)
            }
        }
        return null
    }

    /**
     * Le PREMIER argument de type d'une forme RENDUE `Function1<R, U>` (le
     * récepteur d'un type fonctionnel à récepteur, encodé Function1 par le
     * compilateur) : les génériques imbriqués sont dépouillés
     * (`MutableList<E>` → `MutableList`).
     */
    private fun firstArgumentFunction1(rendered: String): String? {
        if (!rendered.startsWith("Function1<") || !rendered.endsWith(">")) return null
        val body = rendered.removePrefix("Function1<").removeSuffix(">")
        var depth = 0
        for ((index, caractere) in body.withIndex()) {
            when (caractere) {
                '<' -> depth++
                '>' -> depth--
                ',' -> if (depth == 0) {
                    return body.substring(0, index).substringBefore('<').trim().ifEmpty { null }
                }
            }
        }
        return body.substringBefore('<').trim().ifEmpty { null }
    }

    /**
     * Résout le nom ÉCRIT du récepteur d'un type fonctionnel déclaré dans
     * un AUTRE fichier (étage 3 vague 3d) : le document courant d'abord
     * (types du projet, imports, défauts), puis le nom simple UNIQUE des
     * ENTRÉES du classpath — le récepteur d'un scope classpath (`Ecran(bloc:
     * PorteeEtrangere.() -> Unit)`) s'y désigne sans équivoque.
     */
    private fun resolveReceiverEcrit(univers: UniversPreuves, receiver: String): TypeValue? {
        univers.resolveTypeEcrit(receiver)?.let { return it }
        val fqcns = univers.viewJvm?.fqcnPerNameSimple(receiver) ?: return null
        return fqcns.singleOrNull()?.let { TypeValue.Jvm(it) }
    }

    /**
     * L'attente d'une lambda EN POSITION D'APPEL : le paramètre du même
     * INDEX d'une fonction du PROJET, ou la méthode unique d'une interface
     * du projet (conversion SAM).
     *
     * @param appel le CALL_EXPRESSION porteur ;
     * @param univers l'univers des preuves ;
     * @param indiceLambda l'index de la lambda parmi les arguments (défaut
     * `-1` : trailing lambda — l'index suit les arguments parenthésés).
     */
    private fun waitOfLappel(
        call: NodeTree,
        univers: UniversPreuves,
        indexLambda: Int = -1,
    ): List<String>? {
        val name = call.children
            .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
            ?.textCanonique.orEmpty()
        if (name.isEmpty()) return null
        val index = if (indexLambda >= 0) {
            indexLambda
        } else {
            call.children
                .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
                ?.children?.size ?: 0
        }

        // Une FONCTION du projet : le paramètre du même index porte
        // l'attente (son type fonctionnel écrit).
        for (candidate in univers.model.callables(name, univers.pkg)) {
            val parameter = candidate.parameters.getOrNull(index) ?: continue
            parameter.typeFunction?.let { return it.parameters }
        }

        // Une INTERFACE (ou classe) du projet à méthode unique : la
        // conversion SAM type la lambda par les paramètres de la méthode.
        val type = univers.typeProjectEcrit(name) ?: return null
        if (type.kind != KindTypeProject.INTERFACE && type.kind != KindTypeProject.CLASSE) return null
        val functions = type.members.filter { it.kind == KindMemberProject.FUNCTION }
        if (functions.size != 1) return null
        return functions.single().parameters.mapNotNull { it.typeEcrit }
    }

    /** L'attente d'une propriété au TYPE DE FONCTION ÉCRIT. */
    private fun waitOfProperty(property: NodeTree): List<String>? {
        return property.children
            .firstOrNull { it.kind == KtNodeTypes.TYPE_REFERENCE }
            ?.let(::typeFunctionEcritOf)
            ?.parameters
    }

    // ------------------------------------------------------------------
    // Aides structurelles.
    // ------------------------------------------------------------------

    /** Le nœud porte-t-il cette opération (OPERATION_REFERENCE) ? */
    private fun gateOperation(
        node: NodeTree,
        operation: com.intellij.platform.syntax.SyntaxElementType,
    ): Boolean {
        return node.children.any {
            it.kind == KtNodeTypes.OPERATION_REFERENCE && gateTokenOperation(it, operation)
        }
    }

    /**
     * V-A — une OPERATION_REFERENCE porte-t-elle ce jeton ? Le jeton peut
     * être PROPRE (jetonsPropres — `||`, `==`) ou EMBOÎTÉ dans un nœud
     * enfant (l'elvis `?:` de la grammaire vendorée enveloppe son jeton).
     */
    private fun gateTokenOperation(
        operation: NodeTree,
        token: com.intellij.platform.syntax.SyntaxElementType,
    ): Boolean {
        if (operation.tokensPropres.any { it.kind == token }) return true
        return operation.children.any { it.kind == token }
    }

    /** La plage du nœud couvre-t-elle la position ? */
    private fun covers(node: NodeTree, position: Int): Boolean =
        position >= node.start && position <= node.end

    /** Le nœud est-il une condition d'entrée de `when` ? */
    private fun isConditionQuand(node: NodeTree): Boolean =
        node.kind == KtNodeTypes.WHEN_CONDITION_EXPRESSION ||
            node.kind == KtNodeTypes.WHEN_CONDITION_IS_PATTERN

    /** Le nom d'un nœud déclaration (premier IDENTIFIER propre). */
    private fun nameOfDeclaration(node: NodeTree): String? =
        node.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text

    /** Le nom simple ÉCRIT d'une référence de type (nullable déballée). */
    private fun nameTypeEcrit(reference: NodeTree): String? {
        var holder: NodeTree =
            reference.children.filter { it.kind == KtNodeTypes.NULLABLE_TYPE }.firstOrNull() ?: reference
        if (holder.kind == KtNodeTypes.NULLABLE_TYPE) {
            holder = holder.children.filter { it.kind == KtNodeTypes.USER_TYPE }.firstOrNull() ?: return null
        }
        val user = holder.children.filter { it.kind == KtNodeTypes.USER_TYPE }.firstOrNull()
            ?: holder.takeIf { it.kind == KtNodeTypes.USER_TYPE }
            ?: return null
        return user.textCanonique.substringBefore('<').ifEmpty { null }
    }

    /**
     * La chaîne des ANCÊTRES couvrant la position (de la racine vers le
     * plus profond — chaque nœud CONTIENT la position).
     */
    private fun chainAncestors(root: NodeTree, position: Int): List<NodeTree> {
        val chain = mutableListOf<NodeTree>()
        var current: NodeTree? = root
        while (current != null && covers(current, position)) {
            chain.add(current)
            current = current.children.firstOrNull { covers(it, position) }
        }
        return chain
    }
}
