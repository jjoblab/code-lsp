// CodeIDE — banc de cohérence P4 : équivalence des chemins (module :kotlin,
// vague 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P4 — Équivalence des chemins : froid/chaud, index disque/mémoire,
 * ouvert/fermé-rouvert, neutralité des blancs et commentaires (banc de
 * cohérence, vague 0 — miroir de la P2 Java).
 *
 * ## Ce que la propriété mesure
 *
 * Le MÊME corpus (les mondes de la fidélité, copiés dans un répertoire
 * temporaire) est diagnostiqué par des chemins DIFFÉRENTS et les
 * résultats doivent être IDENTIQUES (ensemble des couples code+message
 * par fichier) :
 *
 * - **C1 froid** : session neuve, `dossierIndex = null` (mémoire seule) ;
 * - **C2 chaud** : mêmes documents FERMÉS puis ROUVERTS dans la session ;
 * - **C3 index disque** : session neuve, `dossierIndex` = répertoire
 *   temporaire dédié (segments persistés) ;
 * - **C4 blancs** : insertion de lignes vides et d'un commentaire en tête
 *   — mêmes diagnostics, décalés du nombre de lignes insérées.
 *
 * ## R5 — rapport par défaut, strict à la demande
 *
 * Mode RAPPORT : les différences éventuelles sont IMPRIMÉES (chaque
 * différence est un résultat — la fraîcheur des chemins est une
 * propriété à mesurer, pas à présupposer). Mode STRICT
 * (`BANC_COHERENCE_STRICT`) : identité exigée sur C1–C3 et neutralité
 * des blancs exigée sur C4. Sanité toujours active : jamais d'exception.
 */
class P4EquivalencePathsTest {

    /** L'empreinte d'un diagnostic : code + message (indépendante des offsets). */
    private data class Fingerprint(val code: String, val message: String)

    /** Les fichiers du corpus de P4 (les mondes, sans le témoin positif). */
    private fun copierMondes(root: Path): List<Path> {
        val source = SocleConsistency.rootDepot.resolve("lsp-kotlin/moteur/src/test/resources/fidelite")
        assertTrue(Files.isDirectory(source), "le répertoire des mondes doit exister")
        val copies = Files.list(source).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".kt") && it.fileName.toString() != "temoin-positif.kt" }
                .sorted()
                .map { original ->
                    val copie = root.resolve(original.fileName.toString())
                    Files.writeString(copie, Files.readString(original))
                    copie
                }
                .toList()
        }
        assertTrue(copies.isNotEmpty(), "les mondes doivent être copiés")
        return copies
    }

    /** L'ensemble des empreintes d'ERREURS par fichier, pour une session donnée. */
    private fun fingerprints(
        session: jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments,
        files: List<Path>,
    ): Map<Path, List<Fingerprint>> {
        val result = LinkedHashMap<Path, List<Fingerprint>>()
        for (file in files) {
            val uri = file.toUri().toString()
            val text = Files.readString(file)
            session.open(uri, text)
            result[file] = session.diagnostics(uri)
                .filter { it.severity == SeverityKotlin.ERROR }
                .map { Fingerprint(it.code.code, it.message) }
            session.close(uri)
        }
        return result
    }

    @Test
    fun `cold-hot-index-disk-and-blancs-rendent-all-mêmes-diagnostics`() {
        val root = Files.createTempDirectory("p4-chemins")
        val files = copierMondes(root)
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())

        // C1 — froid, mémoire seule.
        val sessionFroide = SocleConsistency.monterSession(listOf(root), jars, directoryIndex = null)
        val c1: Map<Path, List<Fingerprint>>
        val c2: Map<Path, List<Fingerprint>>
        try {
            sessionFroide.refreshSources()
            c1 = fingerprints(sessionFroide, files)
            // C2 — chaud : documents fermés puis rouverts dans la MÊME session.
            c2 = fingerprints(sessionFroide, files)
        } finally {
            sessionFroide.close()
        }

        // C3 — index disque : session NEUVE avec segments persistés.
        val directoryIndex = Files.createTempDirectory("p4-index")
        val sessionIndex = SocleConsistency.monterSession(listOf(root), jars, directoryIndex = directoryIndex)
        val c3: Map<Path, List<Fingerprint>>
        try {
            sessionIndex.refreshSources()
            c3 = fingerprints(sessionIndex, files)
        } finally {
            sessionIndex.close()
        }

        var differences = mutableListOf<String>()
        for (file in files) {
            val name = file.fileName.toString()
            if (c1[file] != c2[file]) differences += "C1≠C2 sur $name : ${c1[file]} vs ${c2[file]}"
            if (c1[file] != c3[file]) differences += "C1≠C3 sur $name : ${c1[file]} vs ${c3[file]}"
        }
        println("P4 C1-C3: fichiers=${files.size}, diagnostics_par_fichier=${c1.values.sumOf { it.size }}, différences=${differences.size}")
        differences.forEach { println("P4 ÉCART $it") }

        // C4 — neutralité des blancs et commentaires : mêmes empreintes,
        // lignes décalées du nombre de lignes insérées.
        val linesInserees = 3
        for (file in files) {
            val text = Files.readString(file)
            Files.writeString(file, "\n\n// sonde P4 — commentaire neutre\n" + text)
        }
        val sessionBlancs = SocleConsistency.monterSession(listOf(root), jars, directoryIndex = null)
        try {
            sessionBlancs.refreshSources()
            val c4 = fingerprints(sessionBlancs, files)
            for (file in files) {
                if (c1[file] != c4[file]) {
                    differences += "C1≠C4 (blancs) sur ${file.fileName} : ${c1[file]} vs ${c4[file]}"
                }
            }
            println("P4 C4 (blancs/commentaires, +$linesInserees lignes): différences cumulées=${differences.size}")
        } finally {
            sessionBlancs.close()
        }
        differences.forEach { println("P4 ÉCART $it") }
        if (SocleConsistency.STRICT) {
            assertTrue(differences.isEmpty(), "P4 strict : ${differences.size} différence(s) de chemin :\n${differences.joinToString("\n")}")
        }
    }
}
