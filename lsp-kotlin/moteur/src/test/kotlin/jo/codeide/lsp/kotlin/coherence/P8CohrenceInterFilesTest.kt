// CodeIDE — banc de cohérence P8 : cohérence inter-fichiers (module :kotlin,
// vague 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P8 — Cohérence inter-fichiers (banc de cohérence, vague 0 — miroir de la
 * P8 Java : éditer l'API de A, les diagnostics de B doivent suivre).
 *
 * ## Ce que la propriété mesure
 *
 * Deux fichiers d'un univers FERMÉ (répertoire temporaire, stdlib seule) :
 * A déclare `saluer()`, B l'appelle. Séquence :
 *
 * 1. B est diagnostiqué SAIN (l'usage résout — A est présent) ;
 * 2. A est MODIFIÉ (la fonction disparaît), les sources sont rafraîchies,
 *    B est re-touché (re-diagnostic forcé) ;
 * 3. les diagnostics de B doivent ÊTRE RECALCULÉS : dans un univers fermé
 *    l'absence de `saluer` est PROUVÉE — l'usage doit devenir
 *    `kt.unresolved` (SIGNALABLE). S'il reste silencieux, c'est un faux
 *    négatif de fraîcheur inter-fichiers — mesuré, pas nié.
 *
 * ## Assertions vs mesures (R5)
 *
 * - **ASSERTÉ** (toujours) : jamais d'exception ; l'étape 1 rend B sain
 *   (sinon le montage est faux) ;
 * - **mesuré** (rapport ; strict à la demande) : l'étape 3 rapporte le
 *   verdict (recalculé SIGNALABLE vs silencieux périmé).
 */
class P8CohrenceInterFilesTest {

    @Test
    fun `edit-the-API-of-A-recalculates-all-diagnostics-of-B`() {
        val root = Files.createTempDirectory("p8-interfichiers")
        val fileA = root.resolve("Api.kt")
        val fileB = root.resolve("Client.kt")
        val textAInitial = "package p8\n\nfun saluer(): String = \"bonjour\"\n"
        val textMutated = "package p8\n\n// saluer a été retirée (sonde P8)\n"
        val textB = "package p8\n\nfun accueil(): String = saluer() + \" !\"\n"
        Files.writeString(fileA, textAInitial)
        Files.writeString(fileB, textB)
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        val session = SocleConsistency.monterSession(listOf(root), jars)
        try {
            session.refreshSources()
            val uriA = fileA.toUri().toString()
            val uriB = fileB.toUri().toString()

            // 1. B sain (A présent) — sanité du montage.
            session.open(uriB, textB)
            val initial = session.diagnostics(uriB).filter { it.severity == SeverityKotlin.ERROR }
            assertTrue(
                initial.none { it.message.contains("saluer") },
                "le montage doit résoudre saluer() tant que A la déclare (reçu : $initial)",
            )
            println("P8 étape 1 (A présent): erreurs de B=${initial.size}")

            // 2. A mute (fonction retirée) + rafraîchissement + re-touch de B.
            Files.writeString(fileA, textMutated)
            session.open(uriA, textMutated)
            session.refreshSources()
            session.modifier(uriB, textB + " ")

            // 3. Verdict : recalculé SIGNALABLE vs silencieux périmé.
            val recalculated = session.diagnostics(uriB).filter { it.severity == SeverityKotlin.ERROR }
            val onSaluer = recalculated.filter { it.message.contains("saluer") }
            println(
                "P8 étape 3 (A muté): erreurs de B=${recalculated.size}, sur saluer=${onSaluer.size} " +
                    "→ ${if (onSaluer.isNotEmpty()) "RECALCULÉ (SIGNALABLE)" else "SILENCIEUX (faux négatif de fraîcheur — mesuré)"}",
            )
            if (SocleConsistency.STRICT) {
                assertTrue(
                    onSaluer.isNotEmpty(),
                    "P8 strict : l'absence de saluer est PROUVÉE dans un univers fermé — l'usage doit devenir kt.unresolved",
                )
            }
            session.close(uriA)
            session.close(uriB)
        } finally {
            session.close()
        }
    }
}
