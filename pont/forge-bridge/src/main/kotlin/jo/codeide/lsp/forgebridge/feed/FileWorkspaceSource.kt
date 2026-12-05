// Lot 2 — la source FICHIER du contrat : le fournisseur a préparé le
// projet et écrit le contrat JSON sous sa racine ; le pont le lit (et le
// relit sur notification, par digest — jamais plus que nécessaire).
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.ContractCodec
import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import java.nio.file.Files
import java.nio.file.Path

/** Le nom du fichier de contrat écrit par le fournisseur sous la racine. */
public const val CONTRACT_FILE_NAME: String = "workspace-contract.json"

/** Le sous-répertoire technique du fournisseur sous la racine du projet. */
public const val PROVIDER_DIR_NAME: String = ".forge"

/**
 * La source FICHIER : lit le contrat JSON écrit par un fournisseur sous
 * `<racine>/.forge/workspace-contract.json`.
 *
 * Toutes les lectures sont ATOMIQUES côté pont : le fichier est lu
 * d'un bloc et l'échec (absent, mal formé, version inconnue) est rendu
 * comme [ReadingIssue] — le fournisseur écrit de façon atomique de son
 * côté (`.part` puis renommage, miroir du pattern du fichier
 * `classpath.json` du fournisseur Forge), le pont relit proprement.
 *
 * @param projectRoot la racine du projet servie par le fournisseur.
 */
public class FileWorkspaceSource(
    private val projectRoot: Path,
) : WorkspaceSource {

    /** Le chemin du fichier de contrat sous la racine. */
    public val contractFile: Path =
        projectRoot.resolve(PROVIDER_DIR_NAME).resolve(CONTRACT_FILE_NAME)

    /** La lecture courante du contrat (ou l'échec, jamais une exception). */
    public fun readDetailed(): ContractOutcome {
        if (!Files.isRegularFile(contractFile)) {
            return ContractOutcome.Issue(
                ReadingIssue(
                    message = "aucun contrat d'espace de travail à $contractFile — " +
                        "repli tolérant (dérivation disque du moteur)",
                    fatal = true,
                )
            )
        }
        return try {
            val text = Files.readString(contractFile)
            val contract = ContractCodec.read(text)
            if (!java.nio.file.Paths.get(contract.projectRoot).isAbsolute) {
                ContractOutcome.Issue(
                    ReadingIssue(
                        "projectRoot du contrat non absolu : « ${contract.projectRoot} »",
                        fatal = true,
                    )
                )
            } else {
                ContractOutcome.Read(ContractReading(contract, contractFile))
            }
        } catch (e: jo.codeide.lsp.forgebridge.contract.ContractException) {
            // Contrat présent mais inutilisable : transitoire ou fatal ?
            // Le fournisseur réécrit atomiquement : un fichier MAL FORMÉ est
            // une vraie anomalie (pas une fenêtre d'écriture) — fatal, le
            // message précis accompagne le repli.
            ContractOutcome.Issue(ReadingIssue("contrat illisible : ${e.message}", fatal = true))
        } catch (e: java.io.IOException) {
            ContractOutcome.Issue(ReadingIssue("contrat illisible (E/S) : ${e.message}", fatal = false))
        }
    }

    /** @see WorkspaceSource.read */
    override fun read(): ContractReading? = when (val outcome = readDetailed()) {
        is ContractOutcome.Read -> outcome.reading
        is ContractOutcome.Issue -> null
    }

    /**
     * L'empreinte de la source : le digest du FICHIER (taille +
     * instant de modification) — suffisant pour « ne rien refaire si
     * rien n'a bougé » ; le contrat porte aussi sa PROPRE empreinte
     * (`fingerprint` du fournisseur) que l'alimentation compare en
     * second ressort.
     */
    override fun fingerprint(): String? {
        return try {
            val attrs = Files.readAttributes(
                contractFile,
                java.nio.file.attribute.BasicFileAttributes::class.java,
            )
            "${attrs.size()}:${attrs.lastModifiedTime().toMillis()}"
        } catch (_: Exception) {
            null
        }
    }

    /** L'issue de lecture : lecture réussie ou échec valorisé. */
    public sealed interface ContractOutcome {
        /** Le contrat lu. */
        public data class Read(val reading: ContractReading) : ContractOutcome

        /** L'échec valorisé (jamais une exception). */
        public data class Issue(val issue: ReadingIssue) : ContractOutcome
    }
}

/**
 * Petit utilitaire de comparaison des empreintes du pont : la valeur
 * `null` (source incapable de calculer) est traitée comme « toujours
 * différent » (relire, repousser — la sémantique replaceAll du moteur
 * rend l'opération inoffensive si rien n'a changé).
 */
public fun sameFingerprint(a: String?, b: String?): Boolean =
    a != null && b != null && a == b
