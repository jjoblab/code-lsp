// CodeIDE — clôture des SUPERTYPES et PILE DES THIS (module :kotlin, étage
// 2 vague 2c — fiches 044/028/040 du cahier : la voie 2-ter « membres
// HÉRITÉS » d'ADR 0216, la clôture MIXTE projet/classpath du plan de
// migration ADR 0106, la chaîne profondeur 7 du monde Views ADR 0219 et la
// pile des this des objets anonymes). Code NEUF jjoblab (clean-room —
// l'ancien `resolve/` est en lecture interdite R9.1 ; cette clôture est
// écrite cahier en main).
package jo.codeide.lsp.kotlin.resolve

import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtDirectiveImport
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Le genre d'un membre de la CLÔTURE (hérité ou déclaré).
 */
internal enum class KindMemberInherited {

    /** `fun` membre (méthode JVM comprise). */
    FUNCTION,

    /** Propriété `val`/`var` (champ JVM et dérivée ADR 0219 comprises). */
    PROPERTY,

    /** Un type IMBRIQUÉ du conteneur ou d'un supertype (fiche 029/028). */
    TYPE_NESTED,
}

/**
 * Un membre de la CLÔTURE d'un type : déclaré par le type lui-même ou par
 * un maillon de sa chaîne de supertypes (PROJET ou CLASSPATH — la clôture
 * mixte, vague 2c).
 *
 * @property nom le nom appelé ;
 * @property genre le genre du membre ;
 * @property typeEcrit le nom ÉCRIT du type (membre PROJET — résolu à la
 * consultation par l'univers) ;
 * @property lienJvm le FQCN du maillon JVM qui porte le membre (le typage
 * et le survol consultent la vue JVM PAR CE LIEN — les descripteurs n'entrent
 * pas dans la clôture, ils se lisent à la demande) ;
 * @property typeImbrique l'imbriquée TYPÉE quand le membre est un type
 * imbriqué (PROJET du modèle, ou JVM `Conteneur$Nom`) ;
 * @property proprietaireFqcn le FQCN du DÉCLARANT (le survol l'accompagne,
 * fiche 040 : `val layoutInflater: LayoutInflater` sur `android.app.Activity`).
 */
internal class MemberInherited(
    internal val name: String,
    internal val kind: KindMemberInherited,
    internal val typeEcrit: String?,
    internal val linkJvm: String?,
    internal val typeNested: TypeValue?,
    internal val ownerFqcn: String,
)

/**
 * La CLÔTURE D'HÉRITAGE d'un type du projet (vague 2c — ADR 0216/0106) :
 * le jeu de membres COMPLET du type et de toute sa chaîne de supertypes,
 * clôture MIXTE — les maillons PROJET se relisent récursivement (le frère
 * fermé du scan ou le frère OUVERT VIVANT, ses membres déclarés compris),
 * les maillons CLASSPATH se lisent par la vue JVM (jeu complet de la
 * chaîne binaire + IMBRIQUÉES `$` — `Resultats` nu hérité de `Base`).
 *
 * La clôture est NULLE quand la chaîne ne SE FERME PAS (un supertype écrit
 * introuvable du projet, des imports et du catalogue KP8 ; un enum ; un
 * maillon JVM illisible dans les entrées) : l'univers des membres est
 * OUVERT, les preuves d'absence s'y taisent (D3 — jamais un faux positif).
 *
 * @property membres les membres par nom (le DÉCLARÉ/le plus dérivé gagne).
 */
internal class ClotureInheritance internal constructor(
    internal val members: Map<String, MemberInherited>,
) {

    /** Le nom est-il porté par la clôture (déclaré ou hérité) ? */
    internal fun contains(name: String): Boolean = name in members

    /** Le membre de la clôture portant ce nom (`null` sinon). */
    internal fun member(name: String): MemberInherited? = members[name]
}

/**
 * Une COUCHE de la pile des this (vague 2c — fiche 028 : l'objet anonyme
 * d'abord, puis les classes englobantes ; fiche 040 : le récepteur implicite
 * d'un `apply`).
 *
 * @property typeInterne le type de la couche (projet ou bibliothèque) —
 * c'est lui qui type `this` ;
 * @property cloture la clôture de la couche (`null` = OUVERTE : les noms nus
 * y sont muets, D3) ;
 * @property opaque la couche est ILLISIBLE (déclaration introuvable du
 * modèle — en-tête brisée) : elle BLOQUE la preuve des noms nus des couches
 * profondes (jamais un faux positif sur des membres inconnus).
 */
internal class LayerThis(
    internal val typeInternal: TypeValue?,
    internal val cloture: ClotureInheritance?,
    internal val opaque: Boolean,
)

/**
 * La PILE DES THIS d'une position (vague 2c — ADR 0106 : « récepteurs
 * implicites, pile des this des objets anonymes ») : les couches de la plus
 * PROFONDE à la plus EXTERNE — la consultation va de la profonde vers
 * l'externe (l'objet anonyme d'abord, puis les classes englobantes).
 */
internal class StackThis private constructor(private val couches: List<LayerThis>) {

    /** Empile une couche (la pile est IMMUAble — une nouvelle instance). */
    internal fun empiler(layer: LayerThis): StackThis = StackThis(couches + layer)

    /**
     * Une couche bloque-t-elle la preuve des NOMS NUS (ouvert ou opaque) ?
     * La pile est consultée de la profonde vers l'externe : dès qu'une
     * couche englobante est ouverte, l'univers des membres ne se clôt pas —
     * l'absence d'un nom nu ne se prouve plus (D3).
     */
    internal val bloqueNamesNus: Boolean
        get() = couches.any { it.opaque || it.cloture == null }

    /** Le nom est-il un MEMBRE d'une couche (la profonde gagne) ? */
    internal fun containsMember(name: String): Boolean =
        couches.any { it.cloture?.contains(name) == true }

    /** Le membre d'une couche (la couche la plus PROFONDE qui le porte). */
    internal fun member(name: String): MemberInherited? =
        couches.firstNotNullOfOrNull { it.cloture?.member(name) }

    /**
     * Les MEMBRES de toutes les couches (vague 2f — fiche 047 : dans un
     * `with(récepteur) { … }` les membres du récepteur implicite se
     * proposent SANS sélecteur — la complétion de nom les collecte de la
     * pile entière, la profonde d'abord).
     */
    internal val membersSomeCouches: Set<String>
        get() = couches.flatMapTo(LinkedHashSet()) { it.cloture?.members?.keys.orEmpty() }

    /**
     * Les membres DÉTAILLÉS de toutes les couches (étage 3 vague 3a —
     * fiche 045 : la complétion de nom propose les membres du récepteur
     * IMPLICITE avec leur nature et leur type écrit).
     */
    internal val membersDetaillesSomeCouches: List<MemberInherited>
        get() = couches.flatMap { it.cloture?.members?.values.orEmpty() }

    /**
     * Les TYPES des couches, de la profonde vers l'externe (étage 3 vague
     * 3d — fiche 038 : la règle des MEMBER-EXTENSIONS du scope consulte
     * les couches PROJET — un membre déclaré dans une couche dont le
     * RÉCEPTEUR ÉCRIT est le type du sélecteur résout dans la portée).
     */
    internal val typesSomeCouches: List<TypeValue>
        get() = couches.mapNotNull { it.typeInternal }

    /**
     * Le TYPE d'un membre de la pile (vague 2c — le typage des récepteurs
     * implicites : `layoutInflater` type `LayoutInflater`, `compte` type
     * `Int`, l'imbriquée `Resultats` type `Base$Resultats`).
     *
     * @param nom le nom du membre ;
     * @param univers l'univers des preuves (résolution des types écrits) ;
     * @return le type du membre ; `null` si absent ou non typable.
     */
    internal fun typeOfMember(name: String, univers: UniversPreuves): TypeValue? {
        val member = member(name) ?: return null
        member.typeNested?.let { return it }
        val ecrit = member.typeEcrit ?: return null
        return univers.resolveTypeEcrit(ecrit)
    }

    /** Le type de la couche la plus PROFONDE (celui de `this`). */
    internal val typeInternal: TypeValue?
        get() = couches.lastOrNull()?.typeInternal

    /** Le companion de la pile vide (le niveau du document). */
    internal companion object {
        internal val VIDE: StackThis = StackThis(emptyList())
    }
}

/**
 * Le bâtisseur des CLÔTURES (vague 2c) : la fermeture transitive des
 * supertypes d'un type du projet — clauses ÉCRITES relues maillon par
 * maillon, les maillons projet RECURSIFS (garde de cycle, borne de
 * profondeur), les maillons classpath par la VUE JVM (chaîne binaire
 * complète + IMBRIQUÉES `$`), les implicites de Any/Object en socle.
 */
internal object Clotures {

    /** La borne de profondeur de la fermeture transitive. */
    private const val DEPTH_MAX: Int = 24

    /**
     * La clôture d'un TYPE DU PROJET : ses membres déclarés (les imbriquées
     * TYPE_IMBRIQUE liées au modèle) puis la fermeture transitive de ses
     * clauses écrites.
     *
     * @param univers l'univers des preuves ;
     * @param type le type du projet à clore ;
     * @return la clôture ; `null` si la chaîne ne se ferme pas (ouverte).
     */
    internal fun clotureOfType(univers: UniversPreuves, type: TypeProject): ClotureInheritance? {
        // Un enum porte des membres IMPLICITES invérifiables : ouvert. Les
        // MARQUEURS du lecteur Java (`Enum`/`Record` — leurs membres
        // implicites values/valueOf/name/ordinal/accesseurs de composants
        // ne vivent dans AUCUNE source) ouvrent pareillement (fiche 029 :
        // `CouleurJava.ROUGE` muet, jamais un faux positif).
        if (type.kind == KindTypeProject.ENUM) return null
        if (type.kind == KindTypeProject.JAVA &&
            type.supertypesEcrits.any { it == "Enum" || it == "Record" }
        ) {
            return null
        }
        val members = LinkedHashMap<String, MemberInherited>()
        val visites = HashSet<String>()
        if (!closeType(univers, type, members, visites, 0)) return null
        return ClotureInheritance(members)
    }

    /**
     * La clôture d'un OBJET ANONYME (vague 2c — fiche 028 : la pile des
     * this) : les membres DÉCLARÉS du corps de l'objet anonyme puis la
     * fermeture de ses supertypes RÉSOLUS.
     *
     * @param univers l'univers des preuves ;
     * @param supertypes les supertypes résolus de l'objet anonyme ;
     * @param membresDeclares les membres déclarés du corps de l'objet ;
     * @return la clôture ; `null` si la chaîne ne se ferme pas.
     */
    internal fun clotureOfSupertypes(
        univers: UniversPreuves,
        supertypes: List<TypeValue>,
        membersDeclares: List<MemberProject>,
    ): ClotureInheritance? {
        val members = LinkedHashMap<String, MemberInherited>()
        for (member in membersDeclares) {
            members[member.name] = MemberInherited(
                name = member.name,
                kind = if (member.kind == KindMemberProject.FUNCTION) KindMemberInherited.FUNCTION else KindMemberInherited.PROPERTY,
                typeEcrit = member.typeResultNomme,
                linkJvm = null,
                typeNested = null,
                ownerFqcn = "(objet anonyme)",
            )
        }
        val visites = HashSet<String>()
        for (supertype in supertypes) {
            when (supertype) {
                is TypeValue.Project -> {
                    if (supertype.type.kind == KindTypeProject.ENUM) return null
                    if (!closeType(univers, supertype.type, members, visites, 0)) return null
                }
                is TypeValue.Jvm -> {
                    if (!closeLinkJvm(univers, supertype.fqcn, members, visites, 0)) return null
                }
            }
        }
        return ClotureInheritance(members)
    }

    /**
     * Ferme un maillon PROJET : membres déclarés (+ data synthétisés déjà
     * membres, + imbriquées liées), puis récursion sur ses clauses écrites.
     *
     * @return `false` si la chaîne ne se ferme pas (ouverte).
     */
    private fun closeType(
        univers: UniversPreuves,
        type: TypeProject,
        members: LinkedHashMap<String, MemberInherited>,
        visites: HashSet<String>,
        depth: Int,
    ): Boolean {
        if (depth > DEPTH_MAX) return false
        if (!visites.add(type.fqcn)) return true
        val imbriques = univers.model.imbriquesOf(type.fqcn)
        for (member in type.members) {
            if (member.name in members) continue // le plus dérivé gagne.
            members[member.name] = when (member.kind) {
                KindMemberProject.TYPE_NESTED -> {
                    val nested = imbriques.firstOrNull { it.nameSimple == member.name }
                    MemberInherited(
                        name = member.name,
                        kind = KindMemberInherited.TYPE_NESTED,
                        typeEcrit = null,
                        linkJvm = null,
                        typeNested = nested?.let { TypeValue.Project(it) },
                        ownerFqcn = type.fqcn,
                    )
                }
                KindMemberProject.FUNCTION -> MemberInherited(
                    name = member.name,
                    kind = KindMemberInherited.FUNCTION,
                    typeEcrit = member.typeResultNomme,
                    linkJvm = null,
                    typeNested = null,
                    ownerFqcn = type.fqcn,
                )
                KindMemberProject.PROPERTY -> MemberInherited(
                    name = member.name,
                    kind = KindMemberInherited.PROPERTY,
                    typeEcrit = member.typeResultNomme,
                    linkJvm = null,
                    typeNested = null,
                    ownerFqcn = type.fqcn,
                )
            }
        }
        // V-A — les membres du COMPAGNON du maillon : la portée IMPLICITE
        // d'une sous-classe voit les compagnons de ses SUPERTYPES (comme
        // les siens propres) — `errorIf(…)` nu dans une classe qui étend
        // `AbstractKotlinParsing` vit au compagnon du maillon. Le compagnon
        // NOMMÉ reste AUSSI un type imbriqué (la collecte récursive le
        // porte) ; ses membres ne se prouvent jamais ABSENTS.
        for (member in type.membersCompagnon) {
            if (member.name in members) continue
            members[member.name] = MemberInherited(
                name = member.name,
                kind = if (member.kind == KindMemberProject.FUNCTION) {
                    KindMemberInherited.FUNCTION
                } else {
                    KindMemberInherited.PROPERTY
                },
                typeEcrit = member.typeResultNomme,
                linkJvm = null,
                typeNested = null,
                ownerFqcn = type.fqcn,
            )
        }
        // Une classe SANS clause écrite est close par construction (le jeu
        // déclaré + les implicites Any/Object) ; une clause se ferme
        // maillon par maillon.
        if (type.supertypesEcrits.isEmpty()) return true
        for (nameEcrit in type.supertypesEcrits) {
            val maillon = univers.supertypeResolved(nameEcrit) ?: return false
            when (maillon) {
                is TypeValue.Project -> {
                    if (maillon.type.kind == KindTypeProject.ENUM) return false
                    if (!closeType(univers, maillon.type, members, visites, depth + 1)) return false
                }
                is TypeValue.Jvm -> {
                    if (!closeLinkJvm(univers, maillon.fqcn, members, visites, depth + 1)) return false
                }
            }
        }
        return true
    }

    /**
     * Ferme un maillon CLASSPATH : le jeu COMPLET de la chaîne binaire (vue
     * JVM — un maillon illisible des entrées ouvre la clôture) et les
     * IMBRIQUÉES `$` du maillon (fiche 028 : `Resultats` nu hérité de
     * `Base$Resultats`).
     *
     * @return `false` si la chaîne ne se ferme pas (ouverte).
     */
    private fun closeLinkJvm(
        univers: UniversPreuves,
        fqcn: String,
        members: LinkedHashMap<String, MemberInherited>,
        visites: HashSet<String>,
        depth: Int,
    ): Boolean {
        if (depth > DEPTH_MAX) return false
        if (!visites.add("jvm:$fqcn")) return true
        val view = univers.viewJvm ?: return false
        val set = view.setComplet(univers.mapeJvm(fqcn)) ?: return false
        for (name in set.names) {
            if (name in members) continue
            members[name] = MemberInherited(
                name = name,
                kind = KindMemberInherited.FUNCTION,
                typeEcrit = null,
                linkJvm = fqcn,
                typeNested = null,
                ownerFqcn = fqcn,
            )
        }
        for (simple in view.imbriquesOf(fqcn)) {
            if (simple in members) continue
            members[simple] = MemberInherited(
                name = simple,
                kind = KindMemberInherited.TYPE_NESTED,
                typeEcrit = null,
                linkJvm = null,
                typeNested = TypeValue.Jvm("$fqcn\$$simple"),
                ownerFqcn = fqcn,
            )
        }
        return true
    }
}

/** Le nom EFFECTIF d'une directive d'import (alias, sinon dernier segment). */
internal fun KtDirectiveImport.nameEffectifImport(): String? {
    alias()?.let { return it }
    val path = nameQualifie() ?: return null
    return path.substringAfterLast('.').ifEmpty { null }
}

/**
 * Les COUCHES de la pile des this (vague 2c) : construction par la marche
 * sémantique (déclarations) et PAR POSITION (complétion, survol, quick-fix
 * d'import — le caret désigne la couche profonde).
 */
internal object Couches {

    /** Les fonctions d'application dont la lambda traînante porte le récepteur. */
    internal val FUNCTIONS_APPLIQUANTES: Set<String> = setOf("apply", "also", "run")

    /**
     * La couche d'une classe NOMMÉE : le type du MODÈLE portant le FQCN
     * pointé (package + chemin + nom — le document courant PRIME son
     * doublon du scan) et sa clôture. Une classe introuvable du modèle rend
     * une couche OPAQUE (elle bloque la preuve des noms nus de ses membres).
     */
    internal fun nommee(univers: UniversPreuves, path: List<String>, name: String): LayerThis {
        val fqcn = (listOf(univers.pkg) + path + name)
            .filter { it.isNotEmpty() }
            .joinToString(".")
        val type = univers.model.type(fqcn)
            ?: return LayerThis(typeInternal = null, cloture = null, opaque = true)
        return LayerThis(
            typeInternal = TypeValue.Project(type),
            cloture = univers.clotureOf(type),
            opaque = false,
        )
    }

    /**
     * La couche d'un OBJET ANONYME : ses supertypes ÉCRITS résolus (le
     * premier type `this`) et sa clôture — membres DÉCLARÉS du corps puis
     * fermeture des supertypes.
     */
    internal fun anonyme(univers: UniversPreuves, node: NodeTree): LayerThis {
        val supertypes = ModelProject.supertypesEcrits(node)
            .mapNotNull { univers.supertypeResolved(it) }
        val membersDeclares = membersOfBody(node)
        return LayerThis(
            typeInternal = supertypes.firstOrNull(),
            cloture = Clotures.clotureOfSupertypes(univers, supertypes, membersDeclares),
            opaque = false,
        )
    }

    /**
     * La couche d'un récepteur TYPAÉ (le this implicite d'un `apply`/
     * `also`/`run` — fiche 028) : projet → sa clôture ; bibliothèque → le
     * jeu JVM de la chaîne en clôture (`null` = chaîne illisible, couche
     * ouverte).
     */
    internal fun ofType(univers: UniversPreuves, type: TypeValue): LayerThis {
        return when (type) {
            is TypeValue.Project -> LayerThis(
                typeInternal = type,
                cloture = univers.clotureOf(type.type),
                opaque = false,
            )
            is TypeValue.Jvm -> {
                val set = univers.viewJvm?.setComplet(univers.mapeJvm(type.fqcn))
                val cloture = set?.let {
                    ClotureInheritance(
                        it.names.associateWith { name ->
                            MemberInherited(name, KindMemberInherited.FUNCTION, null, type.fqcn, null, type.fqcn)
                        },
                    )
                }
                LayerThis(typeInternal = type, cloture = cloture, opaque = false)
            }
        }
    }

    /**
     * La pile des this D'UNE POSITION (vague 2c — complétion, survol,
     * quick-fix) : les couches couvrant le caret en ordre d'imbrication —
     * classes nommées (chemin du modèle), objets anonymes, lambdas
     * traînantes d'application sur récepteur typé.
     *
     * @param arbre le document porteur ;
     * @param univers l'univers des preuves ;
     * @param liaison la liaison de la région contenant la position ;
     * @param position l'offset du caret ;
     * @return la pile (vide au niveau du document).
     */
    internal fun aPosition(
        tree: KtFile,
        univers: UniversPreuves,
        link: MarcheTypee.Link,
        position: Int,
    ): StackThis {
        var stack = StackThis.VIDE
        fun nameOf(node: NodeTree): String? =
            node.tokensPropres.firstOrNull {
                it.kind == KtTokens.IDENTIFIER
            }?.text

        fun walk(node: NodeTree, path: List<String>) {
            if (position < node.start || position > node.end) return
            when (node.kind) {
                KtNodeTypes.CLASS,
                KtNodeTypes.OBJECT_DECLARATION,
                -> {
                    val name = nameOf(node)
                    if (name != null) {
                        stack = stack.empiler(nommee(univers, path, name))
                        for (child in node.children) walk(child, path + name)
                    } else {
                        stack = stack.empiler(anonyme(univers, node))
                        for (child in node.children) walk(child, path)
                    }
                }
                KtNodeTypes.DOT_QUALIFIED_EXPRESSION,
                KtNodeTypes.SAFE_ACCESS_EXPRESSION,
                -> {
                    val receiver = node.children.firstOrNull()
                    val selector = node.children.lastOrNull()
                    if (receiver != null && selector != null && receiver !== selector) {
                        walk(receiver, path)
                        if (selector.kind == KtNodeTypes.CALL_EXPRESSION) {
                            val nameSel = selector.children
                                .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                                ?.textCanonique.orEmpty()
                            val layer = if (nameSel in FUNCTIONS_APPLIQUANTES) {
                                TypingBound.typeOfLexpression(receiver, univers, link, stack)
                                    ?.let { ofType(univers, it) }
                            } else {
                                null
                            }
                            for (child in selector.children) {
                                if (child.kind == KtNodeTypes.LAMBDA_ARGUMENT && layer != null) {
                                    stack = stack.empiler(layer)
                                }
                                walk(child, path)
                            }
                        } else {
                            walk(selector, path)
                        }
                    } else {
                        node.children.forEach { walk(it, path) }
                    }
                }
                KtNodeTypes.CALL_EXPRESSION -> {
                    // Vague 2f (fiche 047) : la lambda traînante d'un
                    // `with(récepteur) { … }` porte le PREMIER ARGUMENT en
                    // this implicite (miroir de la passe sémantique).
                    val name = node.children
                        .firstOrNull { it.kind == KtNodeTypes.REFERENCE_EXPRESSION }
                        ?.textCanonique
                    val layerWith = if (name == "with") {
                        val firstArgument = node.children
                            .firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT_LIST }
                            ?.children?.firstOrNull { it.kind == KtNodeTypes.VALUE_ARGUMENT }
                            ?.children?.firstOrNull()
                        firstArgument?.let {
                            TypingBound.typeOfLexpression(it, univers, link, stack)
                                ?.let { type -> ofType(univers, type) }
                        }
                    } else {
                        null
                    }
                    for (child in node.children) {
                        if (child.kind == KtNodeTypes.LAMBDA_ARGUMENT && layerWith != null) {
                            stack = stack.empiler(layerWith)
                        }
                        walk(child, path)
                    }
                }
                KtNodeTypes.LAMBDA_EXPRESSION -> {
                    // Étage 3 vague 3d (fiche 038) : une lambda EN POSITION
                    // dont l'ATTENTE porte un RÉCEPTEUR prête ce récepteur
                    // comme this implicite du corps — `Etage { compter() }`
                    // (PorteeMaison.() -> Unit, projet), `Ecran { bricoler()
                    // }` (classpath), `buildList { add(…) }` (la forme RENDUE
                    // Function1<MutableList<E>, Unit> de l'index). La branche
                    // couvre la lambda traînante ET la parenthésée (miroir
                    // de l'attente vague 2b).
                    TypingBound.receiverAttenduOfLambda(tree, node.start, univers)
                        ?.let { receiver -> stack = stack.empiler(ofType(univers, receiver)) }
                    node.children.forEach { walk(it, path) }
                }
                else -> node.children.forEach { walk(it, path) }
            }
        }
        walk(tree.node, emptyList())
        return stack
    }

    /** Les membres DÉCLARÉS du corps d'un objet anonyme (fun/propriétés). */
    private fun membersOfBody(node: NodeTree): List<MemberProject> {
        val body = node.children.firstOrNull {
            it.kind == KtNodeTypes.CLASS_BODY
        } ?: return emptyList()
        val members = mutableListOf<MemberProject>()
        for (member in body.children) {
            when (member.kind) {
                KtNodeTypes.FUN -> {
                    val n = member.tokensPropres.firstOrNull {
                        it.kind == KtTokens.IDENTIFIER
                    }?.text ?: continue
                    members.add(MemberProject(n, KindMemberProject.FUNCTION, typeResultEcrit(member)))
                }
                KtNodeTypes.PROPERTY -> {
                    val n = member.tokensPropres.firstOrNull {
                        it.kind == KtTokens.IDENTIFIER
                    }?.text ?: continue
                    members.add(MemberProject(n, KindMemberProject.PROPERTY, null))
                }
                else -> Unit
            }
        }
        return members
    }

    /** Le type de retour ÉCRIT d'une fonction (après la liste de paramètres). */
    private fun typeResultEcrit(node: NodeTree): String? {
        val children = node.children
        val listParams = children.indexOfFirst {
            it.kind == KtNodeTypes.VALUE_PARAMETER_LIST
        }
        if (listParams < 0) return null
        for (i in (listParams + 1) until children.size) {
            if (children[i].kind != KtNodeTypes.TYPE_REFERENCE) continue
            return children[i].textCanonique.substringBefore('<').ifEmpty { null }
        }
        return null
    }
}
