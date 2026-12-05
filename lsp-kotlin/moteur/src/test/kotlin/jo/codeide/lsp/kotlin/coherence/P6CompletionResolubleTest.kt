// CodeIDE — banc de cohérence P6 : complétion résoluble et couverture
// typée (module :kotlin, vague 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P6 — Complétion « résoluble » et couverture typée (banc de cohérence,
 * vague 0 — miroir de la P6 Java + mesure KH1-proxy du prompt).
 *
 * ## Ce que la propriété mesure
 *
 * Sur des positions RÉELLES d'un document sonde :
 *
 * - **taux de classification** : la position reçoit un genre de contexte
 *   déterminé (≠ INCONNU) — la classification import→membre→nom est un
 *   contrat du cahier (fiches 043/045) ;
 * - **résolubilité (proxy)** : la PREMIÈRE proposition insérée au caret ne
 *   crée AUCUNE nouvelle erreur sur sa ligne — une suggestion insérable
 *   qui casse le document n'est pas une suggestion ;
 * - **couverture typée (KH1-proxy)** : part des positions MEMBRE dont la
 *   liste est NON VIDE — proxy honnête de « le récepteur est typé ».
 *
 * ## R5 — rapport par défaut, classification certaine assertée
 *
 * Le genre MEMBRE sur une position `recepteur.` est un invariant
 * syntaxique (cahier) : il est ASSERTÉ. La résolubilité et la couverture
 * sont des MESURES (le niveau dépend du palier de typage — ADR 0123) :
 * imprimées, affirmées nulle part à ce stade.
 */
class P6CompletionResolubleTest {

    @Test
    fun `all-suggestions-insérées-ne-cassent-pas-the-document-and-the-classification-tient`() {
        val root = Files.createTempDirectory("p6-completion")
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        val document = root.resolve("positions.kt")
        val text = listOf(
            "package p6",
            "",
            "import java.util.ArrayList",
            "",
            "val nombres = listOf(1, 2, 3)",
            "",
            "class ZzMoteur {",
            "    val etiquettes = ArrayList<String>()",
            "",
            "    fun zzTotal(): Int {",
            "        etiquettes.add(\"x\")",
            "        return nombres.size",
            "    }",
            "}",
        ).joinToString("\n") + "\n"
        Files.writeString(document, text)
        val uri = document.toUri().toString()

        val session = SocleConsistency.monterSession(listOf(root), jars)
        try {
            session.refreshSources()
            session.open(uri, text)

            // Position MEMBRE certaine : après « nombres. » (miroir du
            // cahier : recepteur.prefixe| → MEMBRE, classification
            // syntaxique).
            val pointMember = text.indexOf("nombres.") + "nombres.".length
            val responseMember = session.completionArrangee(uri, pointMember)
            assertTrue(
                responseMember.kind == jo.codeide.lsp.kotlin.api.KindContextKotlin.MEMBER,
                "la position recepteur.| doit se classifier MEMBRE (contrat du cahier) — reçu : ${responseMember.kind}",
            )
            println(
                "P6 position membre: genre=${responseMember.kind}, propositions=${responseMember.proposals.size}, " +
                    "totalDisponible=${responseMember.totalAvailable}, tronquee=${responseMember.tronquee}",
            )

            // Positions de mesure : membre (nombres.), membre (etiquettes.),
            // nom (après « val s: String = »), import (après java.util.).
            val positions = listOf(
                "membre-nombres" to pointMember,
                "membre-etiquettes" to text.indexOf("etiquettes.add") + "etiquettes.".length,
                "nom-attendu" to text.indexOf("return nombres.size"),
                "import-java-util" to text.indexOf("java.util.ArrayList") + "java.util.".length,
            )
            var classees = 0
            var nonVides = 0
            var membersNonVides = 0
            var members = 0
            var insertionsPropres = 0
            var insertions = 0
            for ((name, point) in positions) {
                val response = session.completionArrangee(uri, point)
                if (response.kind != jo.codeide.lsp.kotlin.api.KindContextKotlin.UNKNOWN) classees++
                if (response.proposals.isNotEmpty()) nonVides++
                if (response.kind == jo.codeide.lsp.kotlin.api.KindContextKotlin.MEMBER) {
                    members++
                    if (response.proposals.isNotEmpty()) membersNonVides++
                }
                println(
                    "P6 [$name]: genre=${response.kind}, propositions=${response.proposals.size}, " +
                        "total=${response.totalAvailable}",
                )
                // Résolubilité : insertion de la première proposition au caret,
                // le document ne doit pas gagner d'ERREUR sur la ligne du caret.
                val first = response.proposals.firstOrNull() ?: continue
                insertions++
                val insertion = first.textInsertion ?: first.label
                val mutated = text.substring(0, point) + insertion + text.substring(point)
                session.modifier(uri, mutated)
                val lineCaret = 1 + mutated.substring(0, point).count { it == '\n' }
                val newErrors = session.diagnostics(uri)
                    .filter { it.severity == SeverityKotlin.ERROR }
                    .filter {
                        1 + mutated.substring(0, it.range.start.coerceAtMost(mutated.length)).count { c -> c == '\n' } == lineCaret
                    }
                if (newErrors.isEmpty()) insertionsPropres++
                else println("P6 [$name]: insertion « $insertion » → ${newErrors.size} erreur(s) sur la ligne")
                session.modifier(uri, text)
            }
            val rateClassification = classees * 100.0 / positions.size
            val typedCoverage = if (members == 0) 0.0 else membersNonVides * 100.0 / members
            val rateResoluble = if (insertions == 0) 0.0 else insertionsPropres * 100.0 / insertions
            println(
                "P6 BILAN: classification=${String.format("%.0f", rateClassification)} %, " +
                    "couvertureTypéeMembre(H1-proxy)=${String.format("%.0f", typedCoverage)} % ($membersNonVides/$members), " +
                    "résoluble=${String.format("%.0f", rateResoluble)} % ($insertionsPropres/$insertions)",
            )
            if (SocleConsistency.STRICT) {
                assertTrue(classees == positions.size, "P6 strict : classification ${classees}/${positions.size}")
                assertTrue(insertionsPropres == insertions, "P6 strict : résolubilité ${insertionsPropres}/${insertions}")
            }
        } finally {
            session.close()
        }
    }
}
