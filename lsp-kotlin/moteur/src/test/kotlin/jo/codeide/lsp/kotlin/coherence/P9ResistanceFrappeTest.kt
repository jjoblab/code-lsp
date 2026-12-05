// CodeIDE — banc de cohérence P9 : résistance à la frappe (module :kotlin,
// vague 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P9 — Résistance à la frappe (banc de cohérence, vague 0 — miroir de la
 * P1 Java : rejeu d'historiques de frappe réels — ici troncatures hostiles
 * du banc de la grammaire, étendues aux requêtes du moteur).
 *
 * ## Ce que la propriété mesure
 *
 * Le code en cours de frappe est CASSÉ par construction : un document
 * tronqué à un offset arbitraire (miroir du banc de tolérance, 100
 * troncatures hostiles) doit pouvoir être (1) diagnostiqué et (2)
 * complété SANS LEVER — et la complétion mesure son taux d'échec de
 * classification (positions membres devenues INCONNU).
 *
 * ## Assertions vs mesures (R5)
 *
 * - **ASSERTÉ** (toujours) : zéro exception sur toutes les troncatures
 *   (le contrat « l'éditeur appelle le parseur à CHAQUE frappe » de la
 *   fiche 049, étendu au moteur entier) ;
 * - **mesuré** (rapport) : taux de classification INCONNU sur les
 *   positions membres des documents tronqués.
 */
class P9ResistanceFrappeTest {

    @Test
    fun `some-documents-tronqués-ne-cassent-never-diagnostic-ni-complétion`() {
        val root = Files.createTempDirectory("p9-frappe")
        val source = SocleConsistency.rootDepot.resolve("lsp-kotlin/moteur/src/test/resources/fidelite")
        assertTrue(Files.isDirectory(source), "le répertoire des mondes doit exister")
        val documents = Files.list(source).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".kt") }
                .sorted()
                .map { it.fileName.toString() to Files.readString(it) }
                .toList()
        }
        assertTrue(documents.isNotEmpty(), "les mondes doivent exister")
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        val session = SocleConsistency.monterSession(listOf(root), jars)
        try {
            session.refreshSources()
            var troncatures = 0
            var exceptions = 0
            var positionsMembers = 0
            var membersSorted = 0
            var unknown = 0
            for ((name, text) in documents) {
                val uri = root.resolve("frappe-$name").toUri().toString()
                for (pas in listOf(3, 7, 11, 17, 29, 43, 71, 113)) {
                    val offset = (text.length * pas) / 120
                    if (offset <= 0 || offset >= text.length) continue
                    val truncated = text.substring(0, offset)
                    troncatures++
                    try {
                        session.open(uri, truncated)
                        session.diagnostics(uri)
                        // Dernière position membre du texte tronqué (recepteur.|).
                        val lastPoint = truncated.lastIndexOf('.')
                        if (lastPoint > 0 && lastPoint + 1 < truncated.length) {
                            positionsMembers++
                            val response = session.completionArrangee(uri, lastPoint + 1)
                            when (response.kind) {
                                KindContextKotlin.UNKNOWN -> unknown++
                                else -> membersSorted++
                            }
                        }
                        session.close(uri)
                    } catch (e: Exception) {
                        exceptions++
                        println("P9 EXCEPTION $name@$offset : ${e::class.simpleName} : ${e.message}")
                    }
                }
            }
            val rateUnknown = if (positionsMembers == 0) 0.0 else unknown * 100.0 / positionsMembers
            println(
                "P9 BILAN: documents=${documents.size}, troncatures=$troncatures, exceptions=$exceptions, " +
                    "positionsMembres=$positionsMembers, sorted=$membersSorted, INCONNU=$unknown " +
                    "(taux d'échec de classification=${String.format("%.1f", rateUnknown)} %)",
            )
            assertTrue(
                exceptions == 0,
                "P9 : $exceptions exception(s) sur $troncatures troncatures — le moteur ne lève JAMAIS sur du texte hostile",
            )
        } finally {
            session.close()
        }
    }
}
