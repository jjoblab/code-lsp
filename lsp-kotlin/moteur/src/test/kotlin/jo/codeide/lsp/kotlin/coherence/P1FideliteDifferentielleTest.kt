// CodeIDE — banc de cohérence P1 : fidélité différentielle (module :kotlin,
// vague 0). Code NEUF jjoblab (banc de MESURE — ADR 0119 pour l'oracle K2).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * P1 — Fidélité différentielle moteur vs oracle K2 à GRANDE ÉCHELLE (banc de
 * cohérence, vague 0 — miroir de la P3 Java « zéro faux positif », étendue à
 * la comparaison DIFFÉRENTIELLE avec le compilateur véritable).
 *
 * ## Ce que la propriété mesure
 *
 * Sur du code Kotlin RÉEL (l'auto-corpus = le module `:kotlin` lui-même, et
 * le corpus Android externe quand ses manifestes existent), chaque diagnostic
 * d'ERREUR du moteur est confronté à l'oracle K2 en sous-processus, **par
 * fichier et par LIGNE** :
 *
 * - **FAUX POSITIF (FP)** : un diagnostic moteur ERREUR sur une ligne où
 *   l'oracle n'a AUCUNE erreur — le symptôme n°1 des retours appareil (le
 *   moteur rend FAUX là où le code compile) ;
 * - **FAUX NÉGATIF (FN)** : une erreur de l'oracle sur une ligne sans
 *   diagnostic moteur ERREUR — la couverture se mesure, elle ne se déclare
 *   pas.
 *
 * ## R5 — les chiffres sont IMPRIMÉS, jamais inventés
 *
 * Chaque gate imprime ses nombres (fichiers, lignes, diagnostics moteur par
 * code `kt.*`, erreurs oracle, FP, FN, FP/1 000 lignes, détail de chaque FP,
 * temps). **Mode RAPPORT par défaut** : les écarts sont des RÉSULTATS à
 * rapporter. **Mode STRICT** (`banc.coherence.strict=true` ou
 * `BANC_COHERENCE_STRICT`) : la cible FP = 0 devient une assertion — mode
 * d'escalade des vagues de correctifs à venir.
 *
 * ## Gates corpus (jamais un vert silencieux)
 *
 * Les gates corpus externe exigent les manifestes `*.manifeste` du
 * répertoire `prepares` du corpus (variable `CORPUS_KOTLIN` ou propriété
 * `corpus.kotlin`) — sans eux elles s'ignorent
 * AVEC LA RAISON AFFICHÉE (`assumeTrue`). La gate P1(c) sans classpath
 * (propriété `corpus.kotlin.sansClasspath=true`) mesure la DIVERGENCE de
 * comportement D3 moteur/oracle sur univers vide : rapport uniquement.
 *
 * ## Sanités TOUJOURS actives (quel que soit le mode)
 *
 * L'oracle ne lève pas (timeout, crash compilateur et chemins imprimés hors
 * corpus = échec explicite) et le moteur ne lève AUCUNE exception sur le
 * corpus — une mesure muette n'est pas une mesure.
 */
class P1FideliteDifferentielleTest {

    /** Un diagnostic moteur ramené à sa LIGNE (la granularité de P1). */
    private data class DiagLine(val line: Int, val code: String, val message: String)

    /** La passe moteur d'un corpus : ERREURS par fichier + sanité + volume. */
    private class PasseEngine(
        val diags: Map<Path, List<DiagLine>>,
        val exceptions: List<String>,
        val lines: Int,
    ) {
        /** Le total de diagnostics ERREUR. */
        val total: Int get() = diags.values.sumOf { it.size }

        /** La répartition par code `kt.*` (chiffres imprimés, jamais inventés). */
        val perCode: Map<String, Int> get() = diags.values.flatten().groupingBy { it.code }.eachCount()
    }

    /** Les fichiers `.kt` des racines, tri stable (ordre de mesure stable). */
    private fun filesKotlin(roots: List<Path>): List<Path> =
        roots.flatMap { root ->
            Files.walk(root).use { stream ->
                stream.filter { path -> Files.isRegularFile(path) && path.fileName.toString().endsWith(".kt") }
                    .map { path -> path.toAbsolutePath().normalize() }
                    .toList()
            }
        }.sorted()

    /**
     * La passe moteur : pour chaque fichier, OUVRIR → diagnostics (ERREURS
     * seules) → FERMER ; les exceptions sont COLLECTÉES (la sanité
     * « jamais d'exception » s'assertée après, avec le détail).
     */
    private fun passerEngine(session: SessionLanguageKotlinDocuments, files: List<Path>): PasseEngine {
        val diags = LinkedHashMap<Path, List<DiagLine>>()
        val exceptions = mutableListOf<String>()
        var lines = 0
        for (file in files) {
            try {
                val text = Files.readString(file)
                lines += text.lines().size
                val uri = file.toUri().toString()
                session.open(uri, text)
                val errors = session.diagnostics(uri)
                    .filter { it.severity == SeverityKotlin.ERROR }
                    .map { diagnostic ->
                        DiagLine(
                            line = 1 + text
                                .substring(0, diagnostic.range.start.coerceAtMost(text.length))
                                .count { it == '\n' },
                            code = diagnostic.code.code,
                            message = diagnostic.message,
                        )
                    }
                session.close(uri)
                diags[file] = errors
            } catch (e: Exception) {
                exceptions += "${file.fileName} : ${e::class.simpleName} : ${e.message}"
            }
        }
        return PasseEngine(diags, exceptions, lines)
    }

    /**
     * Le verdict différentiel : le DÉTAIL de chaque faux positif (fichier,
     * ligne, code, message) et le compte des faux négatifs (erreurs oracle
     * sur des lignes sans diagnostic moteur ERREUR).
     */
    private fun comparer(
        files: List<Path>,
        passe: PasseEngine,
        oracle: Map<Path, List<SocleConsistency.ErrorOracle>>,
    ): Pair<List<String>, Int> {
        val falsePositifs = mutableListOf<String>()
        var falseNegative = 0
        for (file in files) {
            val linesEngine = passe.diags[file].orEmpty()
            val errorsOracle = oracle[file].orEmpty()
            val linesOracle = errorsOracle.map { it.line }.toSet()
            for (diagnostic in linesEngine) {
                if (diagnostic.line !in linesOracle) {
                    falsePositifs += "${file.fileName}:${diagnostic.line} [${diagnostic.code}] ${diagnostic.message}"
                }
            }
            val linesEngineSet = linesEngine.map { it.line }.toSet()
            for (error in errorsOracle) {
                if (error.line !in linesEngineSet) falseNegative++
            }
        }
        return falsePositifs to falseNegative
    }

    /** La sanité oracle : les chemins imprimés par K2 sont ceux du corpus. */
    private fun saniteOracle(oracle: Map<Path, List<SocleConsistency.ErrorOracle>>, corpus: List<Path>, context: String) {
        val attendus = corpus.toHashSet()
        val inattendus = oracle.keys.filter { it !in attendus }
        assertTrue(inattendus.isEmpty(), "l'oracle a imprimé des chemins hors corpus ($context) : $inattendus")
    }

    // ── P1 : auto-corpus (TOUJOURS actif) ───────────────────────────────

    /**
     * P1 auto-corpus : zéro faux positif du moteur sur SON PROPRE code
     * compilable (les 99 fichiers `.kt` de `lsp-kotlin/moteur/src/main/kotlin` + la
     * grammaire vendorée — du vrai Kotlin, K2-compilable, TOUJOURS en CI).
     *
     * L'oracle compile le corpus ENTIERS en UNE invocation (mesuré en bac à
     * sable : des passes séparées de 40 fichiers fabriquent 462 « unresolved
     * reference » CROISÉS — le module de compilation est l'univers de la
     * mesure) ; le moteur voit les mêmes racines et les jars du classpath de
     * test.
     */
    @Test
    fun `auto-corpus---zéro-false-positive-of-engine-on-son-propre-code-compilable`() {
        val start = System.nanoTime()
        val roots = SocleConsistency.rootsAutoCorpus()
        assertTrue(roots.isNotEmpty(), "l'auto-corpus (lsp-kotlin/moteur/src/main/kotlin + vendor) doit exister")
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        assertTrue(jars.isNotEmpty(), "le classpath de test doit porter des jars")
        val files = filesKotlin(roots)
        assertTrue(files.isNotEmpty(), "l'auto-corpus doit porter des fichiers .kt")
        val session = SocleConsistency.monterSession(roots, jars, waitSeconds = 600)
        val endAssembly = System.nanoTime()
        try {
            // Déterminisme de mesure : le scan des racines rejoint la passe
            // moteur AVANT la mesure (miroir du cycle hôte — un hôte appelle
            // rafraichirSources après le branchement des racines).
            session.refreshSources()
            val passe = passerEngine(session, files)
            val endEngine = System.nanoTime()
            val oracle = SocleConsistency.oracleK2(files, jars)
            val endOracle = System.nanoTime()

            // SANITÉS toujours actives : l'oracle a répondu pour le corpus
            // et le moteur n'a levé AUCUNE exception.
            saniteOracle(oracle, files, "auto-corpus")
            assertTrue(
                passe.exceptions.isEmpty(),
                "le moteur a levé sur ${passe.exceptions.size} fichier(s) : ${passe.exceptions.joinToString(" ; ")}",
            )

            val (detailFp, fn) = comparer(files, passe, oracle)
            val fp = detailFp.size
            val fpForMille = if (passe.lines == 0) 0.0 else fp * 1000.0 / passe.lines
            println(
                "P1 auto-corpus: fichiers=${files.size}, lignes=${passe.lines}, " +
                    "diags_moteur=${passe.total} (par code: ${passe.perCode}), " +
                    "erreurs_oracle=${oracle.values.sumOf { it.size }}, FP=$fp, FN=$fn, " +
                    "FP/1000l=${String.format(Locale.ROOT, "%.3f", fpForMille)}",
            )
            println(
                "P1 auto-corpus: montage=${(endAssembly - start) / 1_000_000} ms, " +
                    "moteur=${(endEngine - endAssembly) / 1_000_000} ms, " +
                    "oracle=${(endOracle - endEngine) / 1_000_000} ms, " +
                    "total=${(endOracle - start) / 1_000_000} ms",
            )
            detailFp.forEach { println("P1 auto-corpus: FP $it") }

            // Mode strict : la CIBLE est FP = 0 (l'écart mesuré est imprimé
            // en mode rapport — jamais un silence, jamais un inventé).
            if (SocleConsistency.STRICT) {
                assertTrue(fp == 0, "P1 strict : FP=$fp (cible 0) :\n${detailFp.joinToString("\n")}")
            }
        } finally {
            session.close()
        }
    }

    // ── P1(b) : corpus externe (manifestes requis) ──────────────────────

    /**
     * P1(b) corpus externe : fidélité sur code Android RÉEL (les projets du
     * corpus `lsp-kotlin/bancs/corpus-android-kotlin`, racines et jars de leurs
     * manifestes). Le montage REMONTE la session par projet (le moteur
     * singleton accepte les redéfinitions de classpath — voir
     * [SocleCoherence.monterSession]) ; impression par projet (FP, FN,
     * FP/1 000 lignes, par code). Mode strict : FP = 0 PAR PROJET.
     */
    @Test
    fun `corpus-externe---fidélité-on-code-Android-réel-(manifestes-requis)`() {
        val projects = SocleConsistency.projectsCorpus()
        assumeTrue(
            projects.isNotEmpty(),
            "CORPUS_KOTLIN non posé ou manifestes absents — gate ignorée, jamais un vert silencieux",
        )
        for (project in projects) {
            val files = filesKotlin(project.roots)
            assertTrue(files.isNotEmpty(), "le projet ${project.name} doit porter des fichiers .kt")
            val jars = SocleConsistency.assurerPlancherStdlib(project.jars)
            val session = SocleConsistency.monterSession(project.roots, jars, waitSeconds = 600)
            try {
                session.refreshSources()
                val passe = passerEngine(session, files)
                val oracle = SocleConsistency.oracleK2(files, jars)

                saniteOracle(oracle, files, "projet ${project.name}")
                assertTrue(
                    passe.exceptions.isEmpty(),
                    "le moteur a levé sur ${project.name} : ${passe.exceptions.joinToString(" ; ")}",
                )

                val (detailFp, fn) = comparer(files, passe, oracle)
                val fp = detailFp.size
                val fpForMille = if (passe.lines == 0) 0.0 else fp * 1000.0 / passe.lines
                println(
                    "P1(b) ${project.name}: fichiers=${files.size}, lignes=${passe.lines}, " +
                        "diags_moteur=${passe.total} (par code: ${passe.perCode}), " +
                        "erreurs_oracle=${oracle.values.sumOf { it.size }}, FP=$fp, FN=$fn, " +
                        "FP/1000l=${String.format(Locale.ROOT, "%.3f", fpForMille)}",
                )
                detailFp.forEach { println("P1(b) ${project.name}: FP $it") }
                if (SocleConsistency.STRICT) {
                    assertTrue(
                        fp == 0,
                        "P1(b) strict ${project.name} : FP=$fp (cible 0) :\n${detailFp.joinToString("\n")}",
                    )
                }
            } finally {
                session.close()
            }
        }
    }

    // ── P1(c) : corpus externe SANS classpath (D3, rapport seul) ────────

    /**
     * P1(c) corpus sans classpath : divergence de comportement D3 moteur vs
     * oracle sur code Android réel avec un univers VIDE (racines du projet,
     * AUCUN jar des deux côtés). Mesure : erreurs oracle, diagnostics
     * moteur, FN (lignes oracle sans diagnostic moteur), taux de silence
     * global — RAPPORT UNIQUEMENT (aucune cible FP : sans classpath le code
     * ne compile pas, la mesure est celle de la DIVERGENCE de silence).
     */
    @Test
    fun `corpus-externe-without-classpath---divergence-D3-on-code-Android-réel`() {
        val projects = SocleConsistency.projectsCorpus()
        assumeTrue(
            SocleConsistency.WITHOUT_CLASSPATH && projects.isNotEmpty(),
            "corpus.kotlin.sansClasspath=true ET corpus présent requis — gate ignorée, jamais un vert silencieux",
        )
        val project = projects.firstOrNull { it.name == "sunflower" } ?: projects.first()
        val files = filesKotlin(project.roots)
        assertTrue(files.isNotEmpty(), "le projet ${project.name} doit porter des fichiers .kt")
        val session = SocleConsistency.monterSession(project.roots, emptyList(), waitSeconds = 120)
        try {
            session.refreshSources()
            val passe = passerEngine(session, files)
            val oracle = SocleConsistency.oracleK2(files, emptyList())

            saniteOracle(oracle, files, "sans-classpath ${project.name}")
            var linesOracle = 0
            var linesSilencieuses = 0
            for (file in files) {
                val linesEngine = passe.diags[file].orEmpty().map { it.line }.toSet()
                val oracleFile = oracle[file].orEmpty().map { it.line }.toSet()
                linesOracle += oracleFile.size
                linesSilencieuses += oracleFile.count { it !in linesEngine }
            }
            val rateSilence = if (linesOracle == 0) 0.0 else linesSilencieuses * 100.0 / linesOracle
            println(
                "P1(c) sans-classpath ${project.name}: fichiers=${files.size}, lignes=${passe.lines}, " +
                    "erreurs_oracle=${oracle.values.sumOf { it.size }}, " +
                    "diags_moteur=${passe.total} (par code: ${passe.perCode}), FN=$linesSilencieuses, " +
                    "taux_silence=${String.format(Locale.ROOT, "%.1f", rateSilence)}%",
            )
            println(
                "P1(c) ATTENTION : mesure de divergence de comportement D3 (univers vide), " +
                    "PAS une mesure de FP sur code compilant — les classpath réels exigent les manifestes",
            )
            assertTrue(
                passe.exceptions.isEmpty(),
                "le moteur ne lève pas (le silence D3 est muet, jamais cassé) : " +
                    "${passe.exceptions.joinToString(" ; ")}",
            )
        } finally {
            session.close()
        }
    }
}
