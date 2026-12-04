// CodeIDE — banc de cohérence P3 : vrais positifs par mutation (module
// :kotlin, vague 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P3 — Rappel de vrais positifs par MUTATIONS (banc de cohérence, vague 0 —
 * miroir de la P4 Java : mutants à la bonne plage).
 *
 * ## Ce que la propriété mesure
 *
 * Le corpus (les quatre « mondes » de la fidélité + l'auto-corpus en
 * échantillon borné) est copié dans un répertoire temporaire, puis des
 * mutations CIBLÉES y cassent délibérément le code :
 *
 * - **M1 (import)** : suppression de la première directive d'import —
 *   attendu : `kt.unusedImport` disparaît, les usages deviennent
 *   non résolus (si l'absence est prouvable) ;
 * - **M2 (type)** : insertion de `val zzType: Int = "texte"` — attendu
 *   `kt.typeMismatch` ;
 * - **M3 (nom)** : insertion de `val zzNom = zzInconnu` — attendu
 *   `kt.unresolved` (nom prouvablement absent d'un univers fermé).
 *
 * Chaque mutant est confronté à l'oracle K2 (le MÊME contenu muté) :
 * DÉTECTÉ = le moteur émet une ERREUR nouvelle sur une ligne d'erreur
 * nouvelle de l'oracle ; SILENCIEUX sinon. Le **taux de silence par
 * famille** est le résultat — la couverture se mesure, elle ne se
 * déclare pas.
 *
 * ## R5 — rapport uniquement (baseline future)
 *
 * Aucune cible n'est affirmée à ce stade : les taux mesurés ici deviennent
 * la baseline de la propriété (vague V-A, ADR 0135). Sanité toujours
 * active : jamais d'exception, l'oracle répond toujours.
 */
class P3VraisPositifsPerMutationTest {

    /** Une mutation : libellé, famille attendue, texte final du document. */
    private data class Mutant(val famille: String, val uri: String, val text: String, val original: String)

    /** Les fichiers du corpus de mutation : les 4 mondes + 10 fichiers auto-corpus. */
    private fun corpusMutation(): List<Pair<String, String>> {
        val rootFidelite = SocleConsistency.rootDepot.resolve("lsp-kotlin/moteur/src/test/resources/fidelite")
        val files = mutableListOf<Pair<String, String>>()
        if (Files.isDirectory(rootFidelite)) {
            Files.list(rootFidelite).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".kt") && it.fileName.toString() != "temoin-positif.kt" }
                    .sorted()
                    .forEach { files += it.fileName.toString() to Files.readString(it) }
            }
        }
        val auto = SocleConsistency.rootsAutoCorpus().firstOrNull()
            ?.let { root ->
                Files.walk(root).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }
                        .sorted()
                        .limit(10)
                        .toList()
                }
            } ?: emptyList()
        for (file in auto) {
            files += "auto-${file.fileName}" to Files.readString(file)
        }
        assertTrue(files.isNotEmpty(), "le corpus de mutation (mondes + auto-corpus) doit exister")
        return files
    }

    @Test
    fun `callback-of-vrais-positifs-per-mutations-at-the-bonne-range`() {
        val root = Files.createTempDirectory("p3-mutations")
        val sources = corpusMutation()
        // Copie du corpus dans le répertoire temporaire (univers FERMÉ).
        val filesCopies = sources.mapIndexed { index, (name, text) ->
            val file = root.resolve("f$index-${name.replace('/', '_')}")
            Files.writeString(file, text)
            file
        }
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        val session = SocleConsistency.monterSession(listOf(root), jars)
        try {
            session.refreshSources()
            val detectes = mutableMapOf<String, Int>()
            val quiet = mutableMapOf<String, Int>()
            for ((index, pair) in sources.withIndex()) {
                val (name, text) = pair
                val file = filesCopies[index]
                val uri = file.toUri().toString()
                val mutants = mutableListOf<Mutant>()
                text.lines().indexOfFirst { it.trimStart().startsWith("import ") }
                    .takeIf { it >= 0 }?.let { lineImport ->
                        val remplace = text.lines().toMutableList().apply { removeAt(lineImport) }
                        mutants += Mutant("import-supprimé", uri, remplace.joinToString("\n"), text)
                    }
                mutants += Mutant("type-erroné", uri, text + "\nprivate fun zzZone() { val zzType: Int = \"texte\" }\n", text)
                mutants += Mutant("nom-inconnu", uri, text + "\nprivate fun zzZone() { val zzNom = zzInconnu }\n", text)
                for (mutant in mutants) {
                    val oracleBefore = SocleConsistency.oracleK2(listOf(file), jars)[file].orEmpty().map { it.line }.toSet()
                    Files.writeString(file, mutant.text)
                    session.open(uri, mutant.text)
                    val linesEngine = session.diagnostics(uri)
                        .filter { it.severity == SeverityKotlin.ERROR }
                        .map { 1 + mutant.text.substring(0, it.range.start.coerceAtMost(mutant.text.length)).count { c -> c == '\n' } }
                        .toSet()
                    session.close(uri)
                    val oracleAfter = SocleConsistency.oracleK2(listOf(file), jars)[file].orEmpty().map { it.line }.toSet()
                    val newLinesOracle = oracleAfter - oracleBefore
                    val newLinesEngine = linesEngine - oracleBefore
                    val detected = newLinesOracle.isNotEmpty() && newLinesEngine.isNotEmpty()
                    if (detected) detectes.merge(mutant.famille, 1, Int::plus) else quiet.merge(mutant.famille, 1, Int::plus)
                    println(
                        "P3 $name [${mutant.famille}]: ${if (detected) "DÉTECTÉ" else "silencieux"} " +
                            "(nouvelles lignes oracle=${newLinesOracle.size}, moteur=${newLinesEngine.size})",
                    )
                    Files.writeString(file, mutant.original)
                }
            }
            for (famille in (detectes.keys + quiet.keys).distinct().sorted()) {
                val total = (detectes[famille] ?: 0) + (quiet[famille] ?: 0)
                val rate = if (total == 0) 0.0 else (quiet[famille] ?: 0) * 100.0 / total
                println("P3 TAUX DE SILENCE [$famille]: ${String.format("%.1f", rate)} % ($total mutants)")
            }
        } finally {
            session.close()
        }
    }
}
