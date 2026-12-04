// CodeIDE — SPI du moteur Kotlin LSP : complétion (module :kotlin, étage 3
// vague 3a — le PIPELINE complet d'ADR 0113 : le germe membre de la vague
// 2a (libellé nu, fiche 022) s'étend en modèle RICHE — nature, détail,
// texte d'insertion, FQCN d'import auto — sans régression des contrats
// déjà verts : les libellés restent NUS, `completion()` rend la liste
// arrangée). Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.api

import jo.codeide.lsp.kotlin.parse.kt.RangeText

/**
 * La NATURE d'une proposition de complétion (étage 3 — ADR 0113) : la
 * classification de l'ENTITÉ proposée — présentation côté hôte (icône,
 * genre LSP `CompletionItemKind`) ET classement (le peseur de nature en
 * dépend, priorité par contexte).
 */
public enum class NatureProposalKotlin {

    /** Une LOCALE du document (`val compte = 1`). */
    VARIABLE,

    /** Un PARAMÈTRE en attente (argument nommé `nom =` compris). */
    PARAMETER,

    /** Une PROPRIÉTÉ membre (`val nom`, champ JVM, dérivée de getter). */
    PROPERTY,

    /** Une FONCTION (`fun afficher`, méthode JVM, extension comprise). */
    FUNCTION,

    /** Une CONSTANTE d'enum (`ROUGE`). */
    ENUM,

    /** Une CLASSE ou un OBJET. */
    CLASSE,

    /** Une INTERFACE. */
    INTERFACE,

    /** Une classe d'ANNOTATION. */
    ANNOTATION,

    /** Un PAQUET (`android.widget`). */
    PKG,

    /** Un MOT-CLÉ du langage (`class`, `return`). */
    WORD_KEY,
}

/**
 * Une proposition de complétion Kotlin (modèle neutre — l'hôte la traduit
 * en `CompletionItem` LSP).
 *
 * Le LIBELLÉ est le nom NU de l'entité proposée (`copy`, `somme`,
 * `requestLayout`) — convention du moteur depuis le germe vague 2a ; les
 * propositions à INSERTION ÉDITABLE (arguments nommés, attributs
 * d'annotation — fiche 043) portent le libellé AVEC sélecteur (`nom =`)
 * et le [texteInsertion] correspondant (`nom = `) : ces contextes sont
 * EXCLUSIFS, le mélange n'existe pas.
 *
 * @property libelle le libellé rendu (`copy`, `nom =`) ;
 * @property nature la nature de l'entité proposée ;
 * @property detail le détail de présentation (FQCN d'un type du classpath
 * `android.widget.TextView`, signature `creer(nom: String, age: Int)`,
 * propriétaire d'un membre hérité) — `null` sans détail démontrable ;
 * @property texteInsertion le texte À INSÉRER au caret quand il diffère
 * du libellé (arguments nommés, attributs d'annotation — insertion AVEC
 * séparateur ` = `) ; `null` = le libellé s'insère tel quel ;
 * @property plageRemplacement la plage REMPLACÉE par l'insertion quand
 * elle déborde du préfixe tapé (chantier I — postfixes de contrôle :
 * `valeur.if|` réécrit TOUTE l'expression en `if (valeur) …`) ;
 * `null` = l'insertion remplace le préfixe seul ;
 * @property fqcnImport le FQCN à IMPORTER côté hôte quand la proposition
 * exige un import auto-éditable (`android.widget.TextView`) ; `null`
 * sinon.
 */
public class ProposalKotlin(
    public val label: String,
    public val nature: NatureProposalKotlin,
    public val detail: String? = null,
    public val textInsertion: String? = null,
    public val rangeReplacement: RangeText? = null,
    public val fqcnImport: String? = null,
)

/**
 * Le GENRE DE CONTEXTE de complétion au caret (étage 3 — ADR 0113) : la
 * classification produite par le moteur AVANT la collecte ; chaque genre
 * ouvre SON régime de collecte (et ses bornes conservatrices D3 — un
 * contexte non prouvable retombe sur [NOM] ou rend une liste vide,
 * jamais une invention).
 */
public enum class KindContextKotlin {

    /** Complétion de MEMBRES : `recepteur.prefixe|` (récepteur typé). */
    MEMBER,

    /** Complétion de NOM : identifiant en position d'expression/corps. */
    NAME,

    /** Contexte d'IMPORT : `import paquet.tape.prefixe|`. */
    IMPORT,

    /**
     * Arguments NOMMÉS d'un appel résolu : `appel(|` — les paramètres non
     * encore fournis, à insertion avec séparateur (fiche 043).
     */
    ARGUMENTS_NOMMES,

    /**
     * Constantes d'ENUM : condition d'une branche d'un `when` à sujet enum
     * typé — contexte EXCLUSIF (fiche 043).
     */
    CONSTANTES_ENUM,

    /**
     * Attributs d'ANNOTATION : arguments d'une entrée d'annotation résolue
     * — contexte EXCLUSIF (fiche 043).
     */
    ATTRIBUTES_ANNOTATION,

    /**
     * Membres OUVRABLES des supertypes (V-D — KC-05, ADR 0126) : le caret
     * vit juste après `override fun `/`override val `/`override var ` dans
     * le corps d'une classe qui déclare des supertypes — les membres
     * ouvrables (abstraits ou `open`) non déjà surchargés, les ABSTRAITS
     * devant les OUVERTS (déclassement par le contexte de classement).
     */
    OVERRIDE,

    /** Contexte non classé (repli honnête : liste vide). */
    UNKNOWN,
}

/**
 * La réponse ARRANGÉE de complétion (étage 3 — ADR 0113 : l'arrangement
 * honnête d'IntelliJ transposé) : la liste ordonnée, plafonnée à
 * l'affichage, AVEC le total réel de l'espace de candidats — le plafond
 * ne ment JAMAIS sur la taille de l'espace.
 *
 * @property genre le genre du contexte au caret ;
 * @property propositions les propositions ordonnées (≤ limite
 * d'affichage) ;
 * @property totalDisponible le nombre RÉEL de candidats correspondants
 * AVANT plafond (l'honnêteté du trim).
 */
public class ResponseCompletionKotlin(
    public val kind: KindContextKotlin,
    public val proposals: List<ProposalKotlin>,
    public val totalAvailable: Int,
) {

    /** Vrai ssi la liste a été raccourcie par le plafond d'affichage. */
    public val tronquee: Boolean
        get() = totalAvailable > proposals.size
}
