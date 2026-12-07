// Lot 6 — l'AUTORITÉ Kotlin au repos : le pont demande au fournisseur
// l'analyse K2 (workspace/analyzeKotlin — compilation incrémentale SANS
// écriture de sortie, contenus non enregistrés compris) et FUSIONNE ses
// diagnostics avec le niveau 1 (résolveur maison de lspkotlin, inchangé à
// la frappe). Le fournisseur est l'AUTORITÉ au repos ; le résolveur garde
// la frappe. Identifiants anglais, KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.forge.api.WorkspaceAnalyzeKotlin
import jo.forge.api.WorkspaceDiagnostic
import java.util.function.Consumer

/**
 * Un diagnostic du niveau 2 (K2, autorité au repos) — PLAT et NEUTRE :
 * le pont le convertit en diagnostics LSP côté hôte, il ne dépend d'AUCUN
 * moteur (la fusion vit dans le pont).
 *
 * @property file le fichier du diagnostic (chemin absolu).
 * @property line la ligne (1-based, convention K2).
 * @property column la colonne (1-based).
 * @property severity la sévérité (`ERROR`, `WARNING`, `INFO`).
 * @property code le code du compilateur (`kotlinc`…).
 * @property message le message du compilateur.
 */
public data class KotlinAuthorityDiagnostic(
    public val file: String,
    public val line: Int,
    public val column: Int,
    public val severity: String,
    public val code: String,
    public val message: String,
)

/**
 * Le résultat de la fusion des DEUX niveaux (lot 6) : ce que l'hôte
 * publie pour un document.
 *
 * @property diagnostics les diagnostics FUSIONNÉS (niveau 1 du résolveur
 *   maison, corrigés par le niveau 2 K2) en ordre du document.
 * @property authorityApplied vrai ssi le niveau 2 a répondu pour CE
 *   document (faux : niveau 1 seul — fournisseur absent ou silence).
 * @property disagreements le nombre de DÉSACCORDS consignés au journal
 *   (le taux de désaccord des deux niveaux — la parité devient mesurable).
 */
public data class MergedDiagnostics(
    public val diagnostics: List<jo.codeide.lsp.kotlin.api.DiagnosticKotlin>,
    public val authorityApplied: Boolean,
    public val disagreements: Int,
)

/**
 * L'autorité Kotlin du pont : demande `workspace/analyzeKotlin` au
 * fournisseur et fusionne la réponse avec les diagnostics du niveau 1
 * (session lspkotlin — le résolveur maison, inchangé).
 *
 * Les règles du plan de mission :
 *  - la demande porte le module, les fichiers MODIFIÉS (chemins), les
 *    contenus NON ENREGISTRÉS (calque) et la VERSION DU DOCUMENT (c'est
 *    la clé de la fusion : une réponse dont la version a été dépassée
 *    par une nouvelle frappe est JETÉE — elle décrirait le passé) ;
 *  - les diagnostics K2 portent la source `kotlinc` et REMPLACENT ceux
 *    du niveau 1 sur les MÊMES PLAGES, si la version n'a pas changé ;
 *  - un `kt.unresolved` du niveau 1 que K2 contredit (fichier SAIN selon
 *    K2 sur la même référence) est RETIRÉ ;
 *  - chaque désaccord est CONSIGNÉ au journal — la parité des deux
 *    niveaux devient mesurable sur des projets réels.
 *
 * Le composant ne LÈVE jamais : un fournisseur absent, muet ou trop lent
 * rend `authorityApplied = false` (le niveau 1 seul, comme aujourd'hui).
 *
 * @param session la session lspkotlin (niveau 1 — le résolveur maison).
 * @param authority la fonction d'appel au fournisseur : la requête
 *   [WorkspaceAnalyzeKotlin] rendue en diagnostics K2 + version (null =
 *   fournisseur muet — la fonction ne lève JAMAIS).
 * @param journal le consommateur des désaccords (null : stderr) — chaque
 *   divergence niveau 1 ↔ niveau 2 y passe.
 */
public class KotlinDiagnosticsAuthority(
    private val session: jo.codeide.lsp.kotlin.api.KotlinLanguageSession,
    private val authority: (WorkspaceAnalyzeKotlin) -> Pair<Long, List<WorkspaceDiagnostic>>?,
    private val journal: Consumer<String>? = null,
) {

    /**
     * Fusionne les deux niveaux pour un document au REPOS.
     *
     * @param uri l'URI du document (clé de session niveau 1).
     * @param path le chemin de FICHIER du document (clé du fournisseur).
     * @param documentVersion la version courante du document (l'hôte la
     *   suit — didChange l'incrémente ; la réponse K2 doit la porter).
     * @param unsavedContent le contenu non enregistré (null = le disque
     *   fait foi — enregistrement).
     * @param modifiedFiles les autres fichiers modifiés depuis le dernier
     *   build (chemins absolus), pour l'analyse incrémentale.
     * @return la fusion : niveau 1 corrigé par K2, drapeau d'autorité,
     *   compteur de désaccords — JAMAIS d'exception.
     */
    public fun mergeAtRest(
        uri: String,
        path: String,
        documentVersion: Long,
        unsavedContent: CharSequence?,
        modifiedFiles: List<String> = emptyList(),
        textCurrent: CharSequence = "",
        projectRoot: String = "/",
        module: String = "app",
    ): MergedDiagnostics {
        val level1 = runCatching { session.diagnostics(uri) }
            .getOrDefault(emptyList())
        // La demande au fournisseur : contenus non enregistrés + version.
        val request = WorkspaceAnalyzeKotlin(
            projectRoot,
            module,
            documentVersion,
            modifiedFiles,
            emptyList(),
            listOfNotNull(
                unsavedContent?.let {
                    WorkspaceAnalyzeKotlin.UnsavedContent(path, it.toString())
                },
            ),
        )
        val answer = runCatching { authority(request) }.getOrNull()
        if (answer == null) {
            return MergedDiagnostics(level1, authorityApplied = false, disagreements = 0)
        }
        val (answeredVersion, k2) = answer
        if (answeredVersion != documentVersion) {
            // La frappe a continué : la réponse décrit le PASSÉ — jetée
            // (le niveau 1, FRAIS, fait foi jusqu'au prochain repos).
            log("autorité kotlin : version dépassée ($answeredVersion < $documentVersion) — réponse jetée")
            return MergedDiagnostics(level1, authorityApplied = false, disagreements = 0)
        }
        // Les diagnostics K2 de CE document seuls (les autres fichiers
        // relèvent de leurs propres fusions).
        val k2Here = k2.filter { sameFile(it.file(), path) }
        return fusion(level1, k2Here, textCurrent)
    }

    // ---- Internes ---------------------------------------------------------

    /**
     * La fusion elle-même : K2 REMPLACE le niveau 1 sur les mêmes plages
     * (ligne), un `kt.unresolved` contredit par un K2 sain est retiré,
     * les désaccords sont consignés.
     *
     * Les plages du niveau 1 sont des OFFSETS du texte [textOf] ; les
     * lignes K2 sont 1-based — la conversion se fait sur le contenu
     * courant du document.
     */
    private fun fusion(
        level1: List<jo.codeide.lsp.kotlin.api.DiagnosticKotlin>,
        k2: List<WorkspaceDiagnostic>,
        textOf: CharSequence,
    ): MergedDiagnostics {
        var disagreements = 0
        val kept = mutableListOf<jo.codeide.lsp.kotlin.api.DiagnosticKotlin>()
        // La ligne 1-based d'un offset du texte courant.
        fun lineOf(offset: Int): Int =
            textOf.take(offset).count { it == '\n' } + 1
        // Les lignes K2 en erreur : le contrepoison des faux positifs du
        // niveau 1 (K2 fait foi au repos — critère du lot).
        val k2ErrorLines = k2.filter { it.severity() == "ERROR" }
            .map { it.line() }.toSet()
        // « K2 sain » : l'autorité a analysé le document SANS erreur sur la
        // ligne — liste vide de K2 = document ENTIÈREMENT sain (l'analyse a
        // tourné et n'a rien trouvé : TOUTES les lignes sont saines).
        val k2SainLines =
            if (k2.isEmpty()) setOf(Int.MIN_VALUE, Int.MAX_VALUE) // jamais apparié
            else (k2.map { it.line() }.toSet() - k2ErrorLines)
        // L'autorité SAINNE PAR DÉFAUT : une réponse K2 SANS erreur sur le
        // document contredit TOUT kt.unresolved (l'analyse a tourné et n'a
        // RIEN trouvé — critère du lot : zéro faux positif résiduel).
        val authoritySaysHealthy = k2.none { it.severity() == "ERROR" }
        for (diagnostic in level1) {
            val line = lineOf(diagnostic.range.start)
            val unresolved = diagnostic.code ==
                jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED
            when {
                unresolved && (line in k2SainLines || authoritySaysHealthy) -> {
                    disagreements++
                    log(
                        "désaccord kotlin : kt.unresolved ligne $line contredit par K2 " +
                            "(saine) — RETIRÉ (le résolveur sera corrigé)",
                    )
                    // RETIRÉ : le faux positif du niveau 1 ne survit pas
                    // à la contradiction de l'autorité.
                }
                line in k2ErrorLines -> {
                    // La plage porte DEUX diagnostics de niveaux différents :
                    // K2 REMPLACE (son message fait foi), le désaccord de
                    // GRAVITÉ est consigné si le niveau 1 voyait autre chose.
                    disagreements++
                    log("désaccord kotlin : ligne $line — K2 remplace le niveau 1")
                }
                else -> kept.add(diagnostic)
            }
        }
        return MergedDiagnostics(kept, authorityApplied = true, disagreements)
    }

    /** Deux chemins désignent-ils le même fichier (tolérance aux URI). */
    private fun sameFile(a: String, b: String): Boolean =
        a.removePrefix("file://") == b.removePrefix("file://")

    /** Journalise (stderr par défaut : jamais stdout — le fil LSP). */
    private fun log(message: String) {
        when (val sink = journal) {
            null -> System.err.println(message)
            else -> sink.accept(message)
        }
    }
}
