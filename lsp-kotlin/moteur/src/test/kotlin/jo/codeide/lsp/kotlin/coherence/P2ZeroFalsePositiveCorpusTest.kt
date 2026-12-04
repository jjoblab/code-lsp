// CodeIDE — banc de cohérence P2 : zéro faux positif sur corpus Android
// réel (module :kotlin, vague 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * P2 — Zéro faux positif sur code qui COMPILE (banc de cohérence, vague 0 —
 * miroir de la P3 Java).
 *
 * ## Ce que la propriété mesure
 *
 * Chaque projet du corpus externe (`lsp-kotlin/bancs/corpus-android-kotlin`) est
 * réputé COMPILER à son commit épinglé (ce sont des applications livrées) :
 * TOUT diagnostic `kt.*` de gravité ERREUR émis par le moteur sur leurs
 * sources est donc un FAUX POSITIF POTENTIEL — à la nuance près, tracée
 * au LISEZMOI du corpus, que la propriété exige les MANIFESTES (racines +
 * classpath compilé) : sans classpath réel, les `kt.unresolved` sur
 * `androidx.*` seraient des artefacts de montage, pas des faux positifs
 * du moteur.
 *
 * ## Gates (jamais un vert silencieux)
 *
 * La gate s'ignore AVEC LA RAISON AFFICHÉE tant que `CORPUS_KOTLIN` (ou
 * la propriété `corpus.kotlin`) ne pointe pas un corpus portant des
 * manifestes `*.manifeste` dans son sous-répertoire `prepares`.
 *
 * ## R5 — rapport par défaut, strict à la demande
 *
 * Mode RAPPORT (défaut) : violations, FP/1 000 lignes et répartition par
 * code IMPRIMÉS. Mode STRICT (`BANC_COHERENCE_STRICT`) : 0 violation
 * attendu — c'est la cible de la vague V-A (seuil D5 de la mission Java :
 * FP/1 000 < 0,5).
 */
class P2ZeroFalsePositiveCorpusTest {

    @Test
    fun `zéro-false-positive-on-corpus-Android-réel-(manifestes-requis)`() {
        val projects = SocleConsistency.projectsCorpus()
        assumeTrue(
            projects.isNotEmpty(),
            "CORPUS_KOTLIN non posé ou manifestes absents — gate ignorée, jamais un vert silencieux",
        )
        for (project in projects) {
            val files = Files.walk(project.roots.first()).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }
                    .map { it.toAbsolutePath().normalize() }
                    .toList()
                    .sorted()
            }
            assertTrue(files.isNotEmpty(), "le projet ${project.name} doit porter des fichiers .kt")
            val session = SocleConsistency.monterSession(project.roots, SocleConsistency.assurerPlancherStdlib(project.jars))
            try {
                session.refreshSources()
                var lines = 0
                var violations = 0
                val perCode = mutableMapOf<String, Int>()
                val detail = mutableListOf<String>()
                for (file in files) {
                    val text = Files.readString(file)
                    lines += text.lines().size
                    val uri = file.toUri().toString()
                    session.open(uri, text)
                    for (d in session.diagnostics(uri).filter { it.severity == SeverityKotlin.ERROR }) {
                        violations++
                        perCode.merge(d.code.code, 1, Int::plus)
                        if (detail.size < 50) {
                            detail += "${file.fileName}:${1 + text.substring(0, d.range.start.coerceAtMost(text.length)).count { it == '\n' }} [${d.code.code}] ${d.message}"
                        }
                    }
                    session.close(uri)
                }
                val forMille = if (lines == 0) 0.0 else violations * 1000.0 / lines
                println(
                    "P2 ${project.name}: fichiers=${files.size}, lignes=$lines, " +
                        "violations=$violations (par code: $perCode), " +
                        "FP/1000l=${String.format(Locale.ROOT, "%.3f", forMille)}",
                )
                detail.forEach { println("P2 ${project.name}: $it") }
                if (SocleConsistency.STRICT) {
                    assertTrue(
                        violations == 0,
                        "P2 strict ${project.name} : $violations violation(s) (cible 0) :\n${detail.joinToString("\n")}",
                    )
                }
            } finally {
                session.close()
            }
        }
    }
}
