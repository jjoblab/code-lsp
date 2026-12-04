package jo.codeide.lsp.kotlin.parity

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import jo.codeide.lsp.kotlin.parse.ParseurKotlin
import org.junit.jupiter.api.Test

/**
 * Fiche 010 — PariteCorpusDepotTest : suite de parité « dépôt » (D2 amont).
 *
 * TOUT fichier `.kt` du dépôt code-lsp est analysé par la grammaire
 * vendorée du compilateur — chaque fichier doit produire un arbre SANS
 * marqueur d'erreur (le dépôt compile en CI, la grammaire du compilateur
 * doit l'accepter telle quelle), et la FORME globale des arbres est épinglée
 * par un digeste de base : toute dérive de grammaire — re-sync amont
 * (`lsp-kotlin/scripts/vendor-grammaire-kotlin.sh`, ADR 0121) ou régression locale —
 * déplace les digests et se voit immédiatement.
 *
 * Le digeste porte la FORME de l'arbre (productions + genres de jetons, pas
 * les offsets) : un renommage ou un reformatage sans changement de forme ne
 * déplace PAS la baseline ; un changement de grammaire la déplace. La
 * baseline (`src/test/resources/parite/digeste-corpus.txt`) se met à jour
 * DÉLIBÉRÉMENT :
 *
 * `./gradlew :kotlin:test --tests '*Fiche010PariteCorpusDepotTest*' -Dparite.majBase=true --rerun-tasks`
 *
 * **`--rerun-tasks` OBLIGATOIRE** (leçon de l'incident v1.22.0 de l'ancien
 * dépôt, reprise du cahier) : la régénération est un EFFET DE BORD d'une
 * tâche de test — sans `--rerun-tasks`, Gradle peut déclarer la tâche
 * UP-TO-DATE et NE PAS l'exécuter : la baseline resterait alors PÉRIMÉE en
 * silence, la CI suivante échouerait sur un digeste qui ne correspond plus
 * à rien. TOUJOURS vérifier que le fichier a bien changé — le diff fait
 * partie de la revue du re-sync.
 *
 * Racine du corpus : le dépôt (remontée depuis le répertoire de travail du
 * test jusqu'à `settings.gradle.kts`) ; `-Dparite.racineCorpus=<chemin>` la
 * force (utile pour un sweep externe, ex. un checkout du compilateur).
 * Répertoires exclus : `.git`, `build`, `.gradle`, `.kotlin`, `.oracle`,
 * artefacts de bancs (`jarres`, `bascule`, `kit-bascule`) et le corpus réel
 * Android Kotlin (`corpus-android-kotlin` : le corpus téléchargé de vrais
 * projets `.kt` ne fait pas partie du dépôt — il arrive par le script du banc).
 */
class Fiche010ParityCorpusDepotTest {

    private companion object {
        private val EXCLUSIONS = setOf(
            ".git", "build", ".gradle", ".kotlin", ".oracle",
            "jarres", "bascule", "kit-bascule", "corpus-android-kotlin",
        )

        /** Le parseur est sans état : une instance partagée suffit. */
        private val PARSEUR = ParseurKotlin()

        /** Racine du corpus : le dépôt (ou la racine forcée par propriété). */
        private val ROOT: Path = run {
            val forcee = System.getProperty("parite.racineCorpus", "").trim()
            if (forcee.isNotEmpty()) {
                return@run Path.of(forcee).toAbsolutePath().normalize()
            }
            var dir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
            while (dir != null && !Files.isRegularFile(dir.resolve("settings.gradle.kts"))) {
                dir = dir.parent
            }
            checkNotNull(dir) {
                "settings.gradle.kts introuvable en remontant depuis " +
                    Path.of(System.getProperty("user.dir")).toAbsolutePath() +
                    " — forcer la racine avec -Dparite.racineCorpus=<chemin>"
            }
        }

        /** Les fichiers du corpus, triés (ordre stable → baseline stable). */
        private val FILES: List<Path> =
            Files.walk(ROOT).use { stream ->
                stream.filter { path -> Files.isRegularFile(path) }
                    .filter { path -> path.toString().endsWith(".kt") }
                    .filter { path -> path.none { part -> EXCLUSIONS.contains(part.toString()) } }
                    .sorted()
                    .toList()
            }

        /** Chaque fichier du corpus analysé UNE fois (partagé par les deux tests) :
         * chemin, nombre de marqueurs d'erreur, digeste structurel. */
        private val ANALYSES: List<Triple<Path, Int, String>> = FILES.map { file ->
            val result = PARSEUR.analysis(Files.readString(file))
            Triple(file, result.nombreMarkersError, result.digesteStructurel)
        }

        /** La baseline digeste, une ligne par fichier : `<sha256>  <chemin relatif>`. */
        private val LINES_BASELINE: List<String> = ANALYSES
            .map { (file, _, digeste) -> "$digeste  ${ROOT.relativize(file)}" }
            .sorted()

        /** Emplacement de la baseline dans les sources du module. */
        private val FILE_BASELINE: Path = run {
            var dir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
            while (dir != null && !Files.isDirectory(dir.resolve("src/test/resources/parite"))) {
                dir = dir.parent
            }
            checkNotNull(dir) { "src/test/resources/parite introuvable en remontant depuis l'emplacement de test" }
                .resolve("src/test/resources/parite/digeste-corpus.txt")
        }
    }

    @Test
    fun `all-the-depôt-se-parse-without-marker-d'error`() {
        val fautifs = ANALYSES.mapNotNull { (file, errors, _) ->
            if (errors > 0) "${ROOT.relativize(file)} : $errors marqueur(s) d'erreur" else null
        }
        assertTrue(
            fautifs.isEmpty(),
            "le dépôt compile en CI : la grammaire du compilateur doit l'accepter tel quel — " +
                "${fautifs.size} fichier(s) avec marqueurs d'erreur :\n${fautifs.joinToString("\n")}",
        )
    }

    @Test
    fun `the-digeste-structurel-of-corpus-matches-a-the-baseline`() {
        val majBase = System.getProperty("parite.majBase", "false").toBoolean()
        if (majBase) {
            FILE_BASELINE.writeText(LINES_BASELINE.joinToString("\n") + "\n")
            println("Baseline digeste RÉGÉNÉRÉE (${LINES_BASELINE.size} fichiers) : $FILE_BASELINE")
            println("  → le diff de baseline fait partie de la revue (re-sync amont ?) — cf. KDoc.")
            return
        }
        assertTrue(
            Files.isRegularFile(FILE_BASELINE),
            "baseline absente ($FILE_BASELINE) — première signature : " +
                "./gradlew :kotlin:test --tests '*Fiche010PariteCorpusDepotTest*' " +
                "-Dparite.majBase=true --rerun-tasks",
        )
        val attendue = Files.readAllLines(FILE_BASELINE).filter { it.isNotBlank() }
        assertEquals(
            attendue.size,
            LINES_BASELINE.size,
            "nombre de fichiers du corpus ≠ baseline (corpus : ${LINES_BASELINE.size}, " +
                "baseline : ${attendue.size}) — fichiers nouveaux/supprimés ? " +
                "Re-signer : -Dparite.majBase=true --rerun-tasks",
        )
        val attendueMap = attendue.associateBy(
            { it.substringAfter("  ") },
            { it.substringBefore("  ") },
        )
        val divergences = LINES_BASELINE.mapNotNull { line ->
            val path = line.substringAfter("  ")
            val digeste = line.substringBefore("  ")
            when (val attendu = attendueMap[path]) {
                null -> "$path : absent de la baseline (nouveau fichier)"
                digeste -> null
                else -> "$path : forme d'arbre divergente (re-sync amont ? régression locale ?)"
            }
        }
        assertEquals(
            emptyList(),
            divergences,
            "digeste structurel du corpus ≠ baseline — toute divergence doit être EXPLIQUÉE " +
                "(changement de grammaire amont vérifié, ou régression) avant re-signature " +
                "(-Dparite.majBase=true --rerun-tasks) :\n${divergences.joinToString("\n")}",
        )
    }
}
