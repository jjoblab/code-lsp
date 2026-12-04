package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.completion.KindContext
import jo.codeide.lsp.java.internal.NatureItem
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

/**
 * P6 — Complétion « résoluble » (prompt §4.3, écart G-004/H9).
 *
 * **Propriété** : toute suggestion insérée à une position (via son texte
 * d'insertion + ses éditions additionnelles, comme un client LSP standard)
 * produit un code **sans erreur de résolution nouvelle** — une suggestion
 * inexistante ou inaccessible dans le contexte est une violation.
 *
 * **Périmètre d'honnêteté** : la propriété porte sur la **résolvabilité
 * sémantique** des suggestions ; la PONCTUATION (parenthèses des méthodes,
 * point-virgule) est une politique client hors contrat moteur (fiche 020 :
 * libellé = nom simple). Les positions testées terminent donc par un `;`
 * déjà présent (l'insertion complète l'instruction), et :
 *  - les natures sémantiques sans ponctuation (CHAMP, VARIABLE, PARAMETRE,
 *    CONSTANTE_ENUM, CLASSE, INTERFACE) sont insérées **telles quelles** —
 *    asserté dur ;
 *  - les méthodes sont insérées avec la convention standard `label()` et les
 *    erreurs résultantes sont **classées** (résolution = violation ; type/
 *    syntaxe = information) — mesuré ;
 *  - MOT_CLE/PAQUET/EXTRAIT sont hors périmètre (syntaxe/structure).
 */
class P6CompletionResolubleTest {

    /** Position NOM : locals, champ et paramètre en portée, `;` présent. */
    private val sourceName = """
        package app;

        public class Salle {
            private String prenom = "Ada";

            void saluer(String titre) {
                int age = 36;
                var x = ;
            }
        }
    """.trimIndent()

    /** Position MEMBRE : champ public de String en réception, `;` présent. */
    private val sourceMember = """
        package app;

        public class SalleMembre {
            private String prenom = "Ada";

            void saluer() {
                var y = prenom.;
            }
        }
    """.trimIndent()

    /** Position TYPE : déclaration de champ en cours (préfixe tapé). */
    private val sourceType = """
        package app;

        public class SalleType {
            private Str reserve;
        }
    """.trimIndent()

    private fun classification(engine: JavaEngine, path: String, source: String, caret: Int) =
        engine.completer(path, source, caret)

    @Test
    fun `suggestions semantic inserables without error of resolution (position name)`() {
        val report = SocleConsistency.Report("P6", "suggestions résolubles — position NOM (`var x = |;`)")
        val engine = JavaEngine()
        val caret = sourceName.indexOf("var x = ") + "var x = ".length
        val response = classification(engine, "/app/Salle.java", sourceName, caret)
        assertTrue(
            response.items.isNotEmpty(),
            "la position NOM doit classer et proposer des items (genre ${response.kind})",
        )
        println("[P6] position NOM : genre=${response.kind}, ${response.items.size} items, total=${response.totalAvailable}")

        val examinables = response.items.filter {
            it.nature in setOf(NatureItem.FIELD, NatureItem.VARIABLE, NatureItem.PARAMETER, NatureItem.CONSTANTE_ENUM)
        }
        for (item in examinables) {
            val text = item.textInsertion ?: item.label
            val afterSource = SocleConsistency.insertSuggestion(
                sourceName,
                caret,
                SocleConsistency.lengthPrefixAuCaret(sourceName, caret),
                text,
                item.editsAdditional,
            )
            val errors = SocleConsistency.errors(SocleConsistency.witnessNeuf().diagnose("/app/Salle.java", afterSource))
            val ofResolution = errors.filter(SocleConsistency::isErrorOfResolution)
            if (ofResolution.isEmpty()) {
                report.measure()
            } else {
                ofResolution.forEach {
                    report.violate(
                        "item « ${item.label} » (${item.nature}) : erreur de résolution après insertion — ${it.message}",
                        "suggestion inaccessible/inexistante dans le contexte (G-004)",
                    )
                }
            }
        }
        assertTrue(examinables.isNotEmpty(), "la position NOM doit proposer au moins une variable/champ/paramètre")
        report.close("${examinables.size} items sémantiques examinés")
    }

    @Test
    fun `suggestions of members inserables (position member, measure)`() {
        val report = SocleConsistency.Report("P6", "suggestions résolubles — position MEMBRE (`prenom.|;`)")
        val engine = JavaEngine()
        val caret = sourceMember.indexOf("prenom.") + "prenom.".length
        val response = classification(engine, "/app/SalleMembre.java", sourceMember, caret)
        if (response.items.isEmpty()) {
            // Mesure (pas un échec dur) : la position membre à préfixe VIDE peut
            // encore manquer de couverture — c'est une donnée de baseline, pas un
            // crash.
            report.violate(
                "la position MEMBRE à préfixe vide ne rend aucun item (genre ${response.kind})",
                "classification de contexte à préfixe vide (H9/G-004 — échelle de splice)",
            )
            report.close("position MEMBRE — aucun item (baseline)")
            return
        }
        println("[P6] position MEMBRE : genre=${response.kind}, ${response.items.size} items")

        val fieldValue = response.items.filter { it.nature == NatureItem.FIELD }
        for (item in fieldValue) {
            val afterSource = SocleConsistency.insertSuggestion(
                sourceMember,
                caret,
                SocleConsistency.lengthPrefixAuCaret(sourceMember, caret),
                item.textInsertion ?: item.label,
                item.editsAdditional,
            )
            val errors = SocleConsistency.errors(SocleConsistency.witnessNeuf().diagnose("/app/SalleMembre.java", afterSource))
            val ofResolution = errors.filter(SocleConsistency::isErrorOfResolution)
            if (ofResolution.isEmpty()) report.measure() else {
                ofResolution.forEach {
                    report.violate("champ « ${item.label} » : ${it.message}", "suggestion inaccessible (G-004)")
                }
            }
        }

        // Les méthodes : convention client standard `label()` — classification
        // des erreurs (résolution = violation ; type/syntaxe = information).
        val methods = response.items.filter { it.nature == NatureItem.METHOD }.take(12)
        for (item in methods) {
            val afterSource = SocleConsistency.insertSuggestion(
                sourceMember,
                caret,
                SocleConsistency.lengthPrefixAuCaret(sourceMember, caret),
                (item.textInsertion ?: item.label) + "()",
                item.editsAdditional,
            )
            val errors = SocleConsistency.errors(SocleConsistency.witnessNeuf().diagnose("/app/SalleMembre.java", afterSource))
            val ofResolution = errors.filter(SocleConsistency::isErrorOfResolution)
            if (ofResolution.isEmpty()) {
                report.measure()
            } else {
                ofResolution.forEach {
                    report.violate("méthode « ${item.label} » : ${it.message}", "suggestion inaccessible (G-004)")
                }
            }
        }
        report.close("${fieldValue.size} champs + ${methods.size} méthodes examinés")
    }

    @Test
    fun `types inserables with auto-import (position TYPE, measure)`() {
        val report = SocleConsistency.Report("P6", "types résolubles — position TYPE (`private Str| reserve;`)")
        val engine = JavaEngine()
        val caret = sourceType.indexOf("Str") + "Str".length
        val response = classification(engine, "/app/SalleType.java", sourceType, caret)
        assertTrue(response.items.isNotEmpty(), "la position TYPE doit proposer des types")
        println("[P6] position TYPE : genre=${response.kind}, ${response.items.size} items")

        val types = response.items.filter { it.nature in setOf(NatureItem.CLASSE, NatureItem.INTERFACE) }.take(12)
        for (item in types) {
            val afterSource = SocleConsistency.insertSuggestion(
                sourceType,
                caret,
                SocleConsistency.lengthPrefixAuCaret(sourceType, caret),
                item.textInsertion ?: item.label,
                item.editsAdditional,
            )
            val errors = SocleConsistency.errors(SocleConsistency.witnessNeuf().diagnose("/app/SalleType.java", afterSource))
            val ofResolution = errors.filter(SocleConsistency::isErrorOfResolution)
            if (ofResolution.isEmpty()) {
                report.measure()
            } else {
                ofResolution.forEach {
                    report.violate(
                        "type « ${item.label} » : ${it.message} (auto-import=${item.autoImportFqn})",
                        "suggestion de type non résoluble malgré l'auto-import (G-004)",
                    )
                }
            }
        }
        assertTrue(types.isNotEmpty(), "la position TYPE doit proposer au moins un type simple")
        report.close("${types.size} types examinés")
    }

    /** Garde de compilation : le genre INCONNU existe (référence de l'énum). */
    @Test
    fun `kinds of context referables`() {
        assertTrue(KindContext.UNKNOWN.name.isNotEmpty())
    }
}
