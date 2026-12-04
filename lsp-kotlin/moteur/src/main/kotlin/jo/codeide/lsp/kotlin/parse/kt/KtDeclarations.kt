// CodeIDE — façade `Kt*` : déclarations typées (module :kotlin, étage 1
// vague 1a). Code NEUF jjoblab (clean-room — contrat : fiche 013 du cahier,
// comportements `declarations-de-premier-niveau---noms-et-genres`,
// `classe---membres,-interface,-enum`, `fonction---parametres-nommes`,
// `propriete-avec-objet-anonyme---nom-de-propriete-conservateur`,
// `declaration-tronquee-sans-identifiant---nom-null-sans-lever`).
package jo.codeide.lsp.kotlin.parse.kt

import com.intellij.platform.syntax.SyntaxElementType
import jo.codeide.lsp.kotlin.parse.NodeTree
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Hiérarchie fermée des déclarations typées de la façade `Kt*`.
 *
 * Les genres reconnus (vocabulaire du compilateur) : `CLASS` ([KtClasse],
 * interfaces et enums compris — le genre fin se lit sur
 * [KtClasse.genreClasse]), `OBJECT_DECLARATION` ([KtObjet]), `FUN`
 * ([KtFonction]), `PROPERTY` ([KtPropriete]), `TYPEALIAS` ([KtTypealias]),
 * `ENUM_ENTRY` ([KtEntreeEnum]).
 *
 * Les autres formes de membres (`SECONDARY_CONSTRUCTOR`, `CLASS_INITIALIZER`)
 * ne sont PAS typées à cet étage : elles restent joignables par la navigation
 * générique [KtNoeud.enfants] (sous-rapport D3 honnête — jamais de typage
 * approximatif), et seront typées quand leur fiche le demandera.
 */
public sealed class KtDeclaration protected constructor(
    node: NodeTree,
    source: CharSequence,
) : KtNode(node, source) {

    /**
     * Rend le NOM de la déclaration.
     *
     * Le nom est le premier jeton `IDENTIFIER` directement rattaché à la
     * déclaration (hors productions enfants et hors trivia) : les
     * modificateurs et annotations sont des productions ou des mots-clés, ils
     * n'entrent pas en concurrence.
     *
     * @return le nom écrit (par ex. `"Exemple"`, `"calculer"`) ; `null`
     * (conservateur, fiche 013 — comportement
     * `declaration-tronquee-sans-identifiant---nom-null-sans-lever`) si la
     * déclaration est tronquée avant son identifiant — AUCUNE exception
     * n'est levée, quelle que soit la forme du texte.
     */
    public fun name(): String? {
        return node.tokensPropres
            .firstOrNull { it.kind == KtTokens.IDENTIFIER }
            ?.text
    }

    /**
     * Rend les ANNOTATIONS de la déclaration, en ordre du document.
     *
     * Les annotations se portent par la liste de modificateurs
     * (`MODIFIER_LIST` → `ANNOTATION_ENTRY`) ; une déclaration sans
     * annotations rend une liste VIDE (fiche 013, comportement
     * `annotations---fonction-sans-annotations-et-fonction-avec-corps`),
     * jamais `null` ni une exception.
     *
     * @return les entrées d'annotation dans l'ordre où elles sont écrites.
     */
    public fun annotations(): List<KtAnnotationEntry> {
        val modifiers = firstChildOfKind(KtNodeTypes.MODIFIER_LIST) ?: return emptyList()
        return modifiers.children
            .filter { it.kind == KtNodeTypes.ANNOTATION_ENTRY }
            .map { KtAnnotationEntry(it, source) }
    }
}

/**
 * Genre fin d'une déclaration de type : classe (`class`), interface
 * (`interface`), enum (`enum class`) ou objet nommé (`object`).
 */
public enum class KtKindClass {
    /** Une classe écrite `class` (les classes d'annotation comprises). */
    CLASSE,

    /** Une interface écrite `interface` (les interfaces `fun interface` comprises). */
    INTERFACE,

    /** Un enum écrit `enum class`. */
    ENUM,

    /** Un objet nommé écrit `object` (les `companion object` compris). */
    OBJET,
}

/**
 * Une déclaration de type : classe, interface, enum ou objet nommé.
 *
 * Le genre fin se lit sur [genreClasse] (les quatre formes partagent le
 * vocabulaire `CLASS`/`OBJECT_DECLARATION` de la grammaire) ; les membres se
 * lisent sur [membres] (fiche 013, comportement
 * `classe---membres,-interface,-enum`).
 */
public class KtClass internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtDeclaration(node, source) {

    /**
     * Le genre fin de la déclaration de type (CLASSE, INTERFACE, ENUM,
     * OBJET).
     *
     * Dénombrement conservateur : `OBJECT_DECLARATION` rend OBJET ; `CLASS`
     * portant le modificateur doux `enum` rend ENUM ; `CLASS` portant le
     * mot-clé `interface` rend INTERFACE ; tout autre `CLASS` rend CLASSE.
     */
    public val kindClass: KtKindClass
        get() {
            if (node.kind == KtNodeTypes.OBJECT_DECLARATION) return KtKindClass.OBJET
            val modifiers = firstChildOfKind(KtNodeTypes.MODIFIER_LIST)
            val isEnum = modifiers?.children?.any { it.kind == KtTokens.ENUM_MODIFIER } == true
            if (isEnum) return KtKindClass.ENUM
            if (node.tokensPropres.any { it.kind == KtTokens.INTERFACE_KEYWORD }) {
                return KtKindClass.INTERFACE
            }
            return KtKindClass.CLASSE
        }

    /**
     * Rend les déclarations typées du CORPS de la classe, en ordre du
     * document.
     *
     * Les entrées d'enum sont rendues comme membres (des [KtEntreeEnum]) ;
     * les formes non typées à cet étage (constructeurs secondaires,
     * initialisateurs) sont omises du résultat — elles restent joignables
     * par la navigation générique [KtNoeud.enfants] (sous-rapport D3).
     *
     * @return les membres typés (fonctions, propriétés, types imbriqués,
     * objets, alias, entrées d'enum) ; liste vide si le corps est vide ou
     * absent (jamais d'exception).
     */
    public fun members(): List<KtDeclaration> {
        val body = firstChildOfKind(KtNodeTypes.CLASS_BODY) ?: return emptyList()
        return body.children.mapNotNull { FabriqueKt.declaration(it, source) }
    }
}

/**
 * Une déclaration de fonction (`fun`).
 */
public class KtFunction internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtDeclaration(node, source) {

    /**
     * Rend les paramètres NOMMÉS de la fonction, en ordre d'écriture (fiche
     * 013, comportement `fonction---parametres-nommes`).
     *
     * @return les paramètres de valeur de la liste de paramètres ; liste
     * vide si la fonction n'a pas de liste (jamais d'exception).
     */
    public fun parameters(): List<KtParameterValue> {
        val list = firstChildOfKind(KtNodeTypes.VALUE_PARAMETER_LIST) ?: return emptyList()
        return list.children
            .filter { it.kind == KtNodeTypes.VALUE_PARAMETER }
            .map { KtParameterValue(it, source) }
    }

    /**
     * Interroge si la fonction porte un CORPS DE BLOC (`{ … }`).
     *
     * Les corps d'expression (`fun f() = 1`) ne portent pas de bloc — le
     * rendu reste `false`, distinction honnête (fiche 013, comportement
     * `annotations---fonction-sans-annotations-et-fonction-avec-corps`).
     *
     * @return `true` si la fonction a une production `BLOCK` enfant ;
     * `false` sinon (corps d'expression ou corps tronqué/absent).
     */
    public fun possedeBodyBloc(): Boolean {
        return firstChildOfKind(KtNodeTypes.BLOCK) != null
    }
}

/**
 * Une déclaration de propriété (`val`/`var`), initialiseur compris.
 *
 * Le nom reste celui de la PROPRIÉTÉ même si l'initialisateur est un objet
 * anonyme (fiche 013, comportement
 * `propriete-avec-objet-anonyme---nom-de-propriete-conservateur`) : le
 * littéral d'objet est une production enfant, il ne concurrence jamais le
 * nom.
 */
public class KtProperty internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtDeclaration(node, source)

/**
 * Une déclaration d'alias de type (`typealias`).
 */
public class KtTypealias internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtDeclaration(node, source)

/**
 * Une déclaration d'objet nommé (`object`, `companion object` compris).
 */
public class KtObject internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtDeclaration(node, source)

/**
 * Une entrée d'enum (`UN`, `DEU(1)`…).
 */
public class KtEntryEnum internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtDeclaration(node, source)

/**
 * Un paramètre de valeur d'une liste de paramètres.
 */
public class KtParameterValue internal constructor(
    node: NodeTree,
    source: CharSequence,
) : KtNode(node, source) {

    /**
     * Rend le NOM du paramètre.
     *
     * @return le premier jeton `IDENTIFIER` propre du paramètre (le type et
     * la valeur par défaut sont des productions enfants) ; `null`
     * (conservateur) si le paramètre est tronqué avant son identifiant.
     */
    public fun name(): String? {
        return node.tokensPropres
            .firstOrNull { it.kind == KtTokens.IDENTIFIER }
            ?.text
    }
}

/**
 * Fabrique interne des déclarations typées depuis les nœuds de l'arbre.
 */
internal object FabriqueKt {

    /**
     * Rend la déclaration typée correspondant à [noeud].
     *
     * @param noeud le nœud candidat ;
     * @param source le texte source complet ;
     * @return l'enveloppe typée, ou `null` (sous-rapport D3) si le genre du
     * nœud n'est pas une déclaration typée à cet étage.
     */
    internal fun declaration(node: NodeTree, source: CharSequence): KtDeclaration? {
        return when (node.kind) {
            KtNodeTypes.CLASS -> KtClass(node, source)
            KtNodeTypes.OBJECT_DECLARATION -> KtObject(node, source)
            KtNodeTypes.FUN -> KtFunction(node, source)
            KtNodeTypes.PROPERTY -> KtProperty(node, source)
            KtNodeTypes.TYPEALIAS -> KtTypealias(node, source)
            KtNodeTypes.ENUM_ENTRY -> KtEntryEnum(node, source)
            else -> null
        }
    }

    /**
     * Les genres de nœuds qui sont des déclarations de premier niveau (ou de
     * membres) typées à cet étage.
     */
    internal val kindsDeclaration: Set<SyntaxElementType> = setOf(
        KtNodeTypes.CLASS,
        KtNodeTypes.OBJECT_DECLARATION,
        KtNodeTypes.FUN,
        KtNodeTypes.PROPERTY,
        KtNodeTypes.TYPEALIAS,
        KtNodeTypes.ENUM_ENTRY,
    )
}
