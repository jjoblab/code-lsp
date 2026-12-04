// CodeIDE — banc de cohérence P5 : cycle quick-fix (module :kotlin, vague
// 0). Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import jo.codeide.lsp.kotlin.api.KindActionKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P5 — Cycle quick-fix (banc de cohérence, vague 0 — miroir de la P5 Java).
 *
 * ## Ce que la propriété mesure
 *
 * Pour chaque action rapide proposée SUR un diagnostic : appliquer le plan
 * (les éditions textuelles du plan, en ordre inverse du document) doit
 * (1) FAIRE DISPARAÎTRE le diagnostic cible et (2) n'introduire AUCUNE
 * nouvelle erreur — le document corrigé reste sain. C'est le contrat des
 * familles livrées (fiches 016/020 du cahier : chaque famille re-dérive
 * SES diagnostics avec les MÊMES prédicats que la passe).
 *
 * ## Documents sonde
 *
 * - **accès non sûr** : `val t: String? = "x"` puis `t.length` →
 *   `kt.unsafeNullable` + les trois correctifs (`?.`, `!!`, `if != null`) ;
 * - **membres manquants** : une classe qui n'implémente pas l'interface
 *   → le correctif de stubs (rapport seul : le périmètre des membres
 *   attendus dépend de la clôture d'héritage).
 *
 * ## R5 — rapport détaillé, assertion sur la famille certaine
 *
 * La famille « accès non sûr » est certaine (3 correctifs documentés) :
 * l'assertion exige qu'AU MOINS UN plan appliqué élimine l'erreur sans en
 * introduire. Le reste est imprimé (chaque plan, son effet).
 */
class P5CycleQuickFixTest {

    /** Applique des éditions (offsets du texte courant) et rend le texte résultat. */
    private fun apply(text: String, edits: List<Triple<Int, Int, String>>): String {
        val builder = StringBuilder(text)
        for ((start, end, replacement) in edits.sortedByDescending { it.first }) {
            builder.replace(start, end, replacement)
        }
        return builder.toString()
    }

    /** Compte les ERREURS d'un document ouvert dans la session. */
    private fun errors(session: jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments, uri: String, text: String): List<String> =
        session.diagnostics(uri).filter { it.severity == SeverityKotlin.ERROR }.map { "${it.code.code}:${it.message}" }

    @Test
    fun `apply-each-quick-fix-fait-disparaître-the-diagnostic-without-new-error`() {
        val root = Files.createTempDirectory("p5-quickfix")
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        val session = SocleConsistency.monterSession(listOf(root), jars)

        // Document sonde 1 — accès non sûr (famille CERTAINE, assertion).
        val docOn = root.resolve("acces-non-sur.kt")
        val textOn = "package p5\n\nfun zzMain() {\n    val t: String? = \"x\"\n    t.length\n}\n"
        Files.writeString(docOn, textOn)
        val uriOn = docOn.toUri().toString()
        session.refreshSources()
        session.open(uriOn, textOn)
        val target = session.diagnostics(uriOn).firstOrNull { it.code.code == "kt.unsafeNullable" }
        assertTrue(target != null, "le document sonde doit porter un kt.unsafeNullable (t.length sur String?)")
        val before = errors(session, uriOn, textOn)
        assertTrue(before.isNotEmpty(), "l'état initial porte l'erreur cible")
        var auLessUnCycleVert = false
        for (plan in session.actions(uriOn, target.range.start).filter { it.kind == KindActionKotlin.FAST }) {
            val edits = plan.edits.flatMap { file -> file.edits.map { Triple(it.range.start, it.range.end, it.text) } }
            if (edits.isEmpty()) {
                println("P5 [${plan.title}] : plan sans édition (ignoré)")
                continue
            }
            val fixed = apply(textOn, edits)
            session.modifier(uriOn, fixed)
            val after = errors(session, uriOn, fixed)
            session.modifier(uriOn, textOn)
            val targetDisparue = after.none { it.startsWith("kt.unsafeNullable") }
            println("P5 [${plan.title}]: cibleDisparue=$targetDisparue, erreursAvant=${before.size}, erreursApres=${after.size} $after")
            if (targetDisparue && after.isEmpty()) auLessUnCycleVert = true
        }
        session.close(uriOn)
        assertTrue(
            auLessUnCycleVert,
            "P5 : au moins un correctif rapide appliqué doit éliminer kt.unsafeNullable sans aucune nouvelle erreur",
        )

        // Document sonde 2 — membres manquants (RAPPORT SEUL).
        val docMembers = root.resolve("membres-manquants.kt")
        val textMembers = "package p5\n\ninterface ZzService {\n    fun zzCalculer(): Int\n}\n\nclass ZzImpl : ZzService\n"
        Files.writeString(docMembers, textMembers)
        val uriMembers = docMembers.toUri().toString()
        session.refreshSources()
        session.open(uriMembers, textMembers)
        val plansMembers = session.actions(uriMembers, textMembers.indexOf("ZzImpl") + 2)
        println("P5 membres-manquants: ${plansMembers.size} plan(s) — ${plansMembers.joinToString { it.title }}")
        for (plan in plansMembers.filter { it.kind == KindActionKotlin.FAST }) {
            val edits = plan.edits.flatMap { f -> f.edits.map { Triple(it.range.start, it.range.end, it.text) } }
            if (edits.isEmpty()) continue
            val fixed = apply(textMembers, edits)
            session.modifier(uriMembers, fixed)
            println("P5 membres [${plan.title}]: erreursApres=${errors(session, uriMembers, fixed).size}")
            session.modifier(uriMembers, textMembers)
        }
        session.close(uriMembers)
        session.close()
    }
}
