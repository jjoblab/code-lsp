// Lot 2 — la source d'espace de travail : D'OU vient le contrat. Le pont ne
// parle qu'à cette interface ; l'implémentation de référence du lot 2 est
// le fichier (le contrat JSON écrit sur disque par un fournisseur) ; une
// implémentation « fournisseur vivant » (connexion au moteur, reprise)
// viendra quand le protocole du fournisseur existera côté Forge.
// Identifiants anglais, KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import java.nio.file.Path

/**
 * La lecture d'un contrat d'espace de travail, avec sa version et son
 * origine — ce que le pont consomme.
 *
 * @property contract le contrat lu et validé.
 * @property origin le chemin d'origine du contrat (journalisation,
 *   diagnostics d'information : l'éditeur doit savoir D'OU vient
 *   l'alimentation).
 */
public data class ContractReading(
    public val contract: WorkspaceContract,
    public val origin: Path,
)

/**
 * Une source de contrats « espace de travail » : D'OU le pont lit le
 * modèle du projet.
 *
 * Deux implémentations prévues par l'ADR racine :
 *  1. **[FileWorkspaceSource]** (lot 2) : le contrat est un FICHIER JSON
 *     écrit sous la racine du projet par un fournisseur (lanceur
 *     `--forge` : le pont y lit le modèle préparé) ;
 *  2. une source VIVANTE reliée au moteur du fournisseur (connexion,
 *     négociation de version, notifications de changement) — elle
 *     viendra avec le protocole « espace de travail » du fournisseur ;
 *     le pont ne changera PAS : il consomme [WorkspaceContract] par
 *     cette interface.
 *
 * Contrat d'usage : une source ne JAMAIS lever sur [read] — un échec de
 * lecture (fichier absent, illisible, version inconnue) se rend comme
 * [ReadingIssue] : le pont bascule sur le repli tolérant et le SIGNALE,
 * il ne casse jamais la session LSP pour un échec d'alimentation.
 */
public interface WorkspaceSource {

    /**
     * Lit le contrat d'espace de travail courant.
     *
     * @return la lecture (contrat + origine), ou null si aucune source
     *   n'est disponible (repli tolérant — le pont le signale).
     */
    public fun read(): ContractReading?

    /**
     * L'empreinte courante de la source (le digest du fichier, l'âge du
     * modèle chez le fournisseur…) — DEUX valeurs égales décrivent le MÊME
     * espace de travail.
     *
     * Le pont s'en sert pour ne pas RE-relire ni RE-pousser un contrat
     * inchangé (digest — miroir du pattern observé chez les serveurs de
     * référence : ne réimporter que ce qui a changé).
     *
     * @return l'empreinte (null = la source ne sait pas la calculer : le
     *   pont relit à chaque notification).
     */
    public fun fingerprint(): String?
}

/**
 * Un échec de lecture d'une source — rendu comme VALEUR (jamais une
 * exception qui traverserait la session LSP).
 *
 * @property message la cause lisible (journal + `window/logMessage`).
 * @property fatal vrai ssi la source est définitivement inutilisable
 *   (fichier absent du tout) — le pont ne retentera pas à chaque
 *   notification ; faux pour un échec transitoire (fichier en cours
 *   d'écriture atomique : la retente est le bon comportement).
 */
public data class ReadingIssue(
    public val message: String,
    public val fatal: Boolean = false,
)
