// CodeIDE — banc de QUALITÉ de complétion (étage N2, critère de sortie —
// PLAN-REECRITURE §4 : « banc qualité : recall ≥ baseline, top-1/MRR +5 pts
// vs baseline, p95 ≤ baseline, zéro saut de liste » ; ADR 0016 option 1 :
// corpus fixe versionné + baseline JSON signée + CI qui ÉCHOUE en régression).
//
// Usage : ./gradlew :java:benchQualite          (comparaison vs baseline)
//         ./gradlew :java:benchQualite -Presigner   (re-signature, PR dédiée)
//
// Deux arrangements sur le MÊME corpus :
//  - « d8 »    : la chaîne standard de l'étage (Correspondance → Nature →
//                Longueur → Alphabetique) — le moteur livré ;
//  - « naïf »  : la chaîne alphabétique SEULE — le statu quo sans design
//                (la baseline de première signature : le design D8 doit la
//                battre de ≥ 5 points top-1/MRR pour valider ADR 0012).
//
// Métriques (corpus [CorpusQualiteCompletion] — 24 positions étiquetées v2,
// dont 6 V-C3 et un split train/éval ADR 0030) :
//  - recall  : fraction des positions dont TOUS les libellés attendus
//              figurent dans la liste rendue ;
//  - top-1   : fraction des positions dont le PREMIER item est le gagnant
//              désigné ;
//  - MRR     : moyenne de l'inverse du rang du gagnant désigné ;
//  - p95     : latence de complétion d8 (5 passes mesurées après 2 passes
//              d'échauffement — R2 bruit de mesure : la borne comparative
//              intègre l'incertitude) ;
//  - sauts   : contrat « zéro saut de liste » — sur la succession de
//              frappe (même clé de gel, préfixe s'affinant), une tête
//              gelée qui survit doit garder SON rang exact.
//
// Le corpus est DÉTERMINISTE (jrt seul, pas d'android.jar) : recall/top-1/
// MRR sont reproductibles au bit près — tolérance de comparaison NULLE ;
// seule la latence porte une tolérance documentée.
package jo.codeide.lsp.java.bench

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.completion.ChainRanking
import jo.codeide.lsp.java.completion.KindContext
import jo.codeide.lsp.java.completion.ScorerAlphabetique
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.exitProcess

/** Les métriques d'un arrangement sur le corpus. */
class Measures(
    val recall: Double,
    val top1: Double,
    val mrr: Double,
)

/** Entrée de diagnostic d'une position (imprimée pour chaque run). */
private data class LinePosition(
    val name: String,
    val kind: KindContext,
    val kindAttendu: KindContext,
    val manquants: List<String>,
    val rankGagnant: Int,
    val first: String,
)

fun main(args: Array<String>) {
    val resigner = "--resigner" in args
    val pathBaseline = System.getProperty("banc.baseline")
        ?: "/home/z/my-project/lsp-java/bancs/baselines/completion.json"
    val failures = mutableListOf<String>()

    // --- Montage du projet corpus (racines sources réelles — Widget est
    // résolu depuis la racine, comme une vraie frappe) ---
    val directory = Files.createTempDirectory("banc-qualite")
    val root = Files.createDirectories(directory.resolve("src/demo"))
    root.resolve("Main.java").writeText(CorpusQualiteCompletion.SOURCE_MAIN)
    root.resolve("Widget.java").writeText(CorpusQualiteCompletion.SOURCE_WIDGET)

    val engineD8 = JavaEngine(roots = listOf(directory.resolve("src")))
    val engineNaif = JavaEngine(
        roots = listOf(directory.resolve("src")),
        chainCompletion = ChainRanking(listOf(ScorerAlphabetique())),
    )

    // --- Passage de mesure (les deux moteurs partagent le corpus) ---
    // V-C3 (fiche C-08) : une position peut exiger plusieurs INVOCATIONS —
    // la mesure porte la DERNIÈRE (second appel : les inaccessibles s'y
    // ajoutent, marqués, derrière les accessibles). Le GEL se réinitialise
    // par position : chaque position est un scénario INDÉPENDANT (pas la
    // frappe successive d'une même ancre) — la stabilité du gel se mesure
    // sur la SUCCESSION dédiée (contrat « zéro saut » ci-dessous).
    fun mesurer(engine: JavaEngine, label: String): Triple<Measures, Measures?, List<LinePosition>> {
        val lines = mutableListOf<LinePosition>()
        var callbacks = 0
        var premiers = 0
        var sumMrr = 0.0
        var callbacksEval = 0
        var premiersEval = 0
        var sumMrrEval = 0.0
        var totalEval = 0
        for (position in CorpusQualiteCompletion.positions) {
            val marked = position.source.indexOf('¦')
            val text = position.source.replace("¦", "")
            engine.resetFrozenCompletion()
            repeat(position.invocations - 1) { engine.completer("/demo/Main.java", text, marked) }
            val response = engine.completer("/demo/Main.java", text, marked)
            val labels = response.items.map { it.label }
            val manquants = position.attendus.filter { it !in labels }
            if (manquants.isEmpty()) callbacks++
            val rank = labels.indexOf(position.gagnant)
            if (rank == 0) premiers++
            if (rank >= 0) sumMrr += 1.0 / (rank + 1)
            if (position.subset == CorpusQualiteCompletion.Subset.EVAL) {
                totalEval++
                if (manquants.isEmpty()) callbacksEval++
                if (rank == 0) premiersEval++
                if (rank >= 0) sumMrrEval += 1.0 / (rank + 1)
            }
            lines.add(LinePosition(position.name, response.kind, position.kindAttendu, manquants, rank, labels.firstOrNull() ?: "∅"))
        }
        val total = CorpusQualiteCompletion.positions.size
        val measures = Measures(callbacks.toDouble() / total, premiers.toDouble() / total, sumMrr / total)
        println("== arrangement « $label » : recall=%.3f top1=%.3f mrr=%.3f".format(measures.recall, measures.top1, measures.mrr))
        for (line in lines) {
            val alerte = if (line.manquants.isNotEmpty() || line.rankGagnant != 0 || line.kind != line.kindAttendu) " ←" else ""
            println(
                "  %-22s genre=%-14s (attendu %-14s) gagnant rang=%-3d premier=%s%s".format(
                    line.name, line.kind, line.kindAttendu, line.rankGagnant, line.first, alerte,
                ),
            )
        }
        // V-C3 (ADR 0026/0030) : les cibles de vague se mesurent sur le
        // sous-ensemble ÉVAL — rappel ≥ 0,95, top-1 ≥ 0,80.
        val eval = if (totalEval > 0) {
            Measures(callbacksEval.toDouble() / totalEval, premiersEval.toDouble() / totalEval, sumMrrEval / totalEval)
        } else {
            null
        }
        eval?.let {
            println(
                "== sous-ensemble ÉVAL (%d positions, split ADR 0030) : recall=%.3f top1=%.3f mrr=%.3f".format(
                    totalEval, it.recall, it.top1, it.mrr,
                ),
            )
        }
        return Triple(measures, eval, lines)
    }

    val (d8, evalD8, linesD8) = mesurer(engineD8, "d8")
    val (naif, _, _) = mesurer(engineNaif, "naïf")

    // --- Contrôle de santé : le verdict de genre est DÉTERMINISTE ---
    for (line in linesD8) {
        if (line.kind != line.kindAttendu) {
            failures.add("verdict non déterministe sur ${line.name} : ${line.kind} ≠ ${line.kindAttendu} attendu")
        }
    }

    // --- Latence p95 (d8, 2 passes d'échauffement + 5 passes mesurées) ---
    repeat(2) { chauffe ->
        for (position in CorpusQualiteCompletion.positions) {
            val marked = position.source.indexOf('¦')
            engineD8.completer("/demo/Main.java", position.source.replace("¦", ""), marked)
        }
        if (chauffe == 1) {
            // la succession de frappe est JOUÉE pendant l'échauffement : le
            // gel se constitue, l'état est celui d'une vraie session.
            for (source in CorpusQualiteCompletion.successionFrappe) {
                val marked = source.indexOf('¦')
                engineD8.completer("/demo/Main.java", source.replace("¦", ""), marked)
            }
        }
    }
    val echantillons = mutableListOf<Long>()
    repeat(5) {
        for (position in CorpusQualiteCompletion.positions) {
            val marked = position.source.indexOf('¦')
            val text = position.source.replace("¦", "")
            val start = System.nanoTime()
            engineD8.completer("/demo/Main.java", text, marked)
            echantillons.add((System.nanoTime() - start) / 1_000)
        }
    }
    val sorted = echantillons.sorted()
    val p95Us = sorted[((0.95 * sorted.size).toInt()).coerceAtMost(sorted.size - 1)]
    val p95Ms = p95Us / 1000.0
    println("== latence d8 : p95=%.2f ms (min=%.2f, max=%.2f, %d échantillons)".format(p95Ms, sorted.first() / 1000.0, sorted.last() / 1000.0, sorted.size))

    // --- Contrat « zéro saut de liste » : une tête gelée qui SURVIT à
    // l'affinement du préfixe ne peut ni être DÉPASSÉE par un nouveau venu,
    // ni descendre — elle peut seulement MONTER par disparition des items
    // au-dessus d'elle (le propre filtre de l'utilisateur les retire). Un
    // saut = un rang qui AUGMENTE.
    var jumps = 0
    var headPrevious: List<String> = emptyList()
    for (source in CorpusQualiteCompletion.successionFrappe) {
        val marked = source.indexOf('¦')
        val response = engineD8.completer("/demo/Main.java", source.replace("¦", ""), marked)
        val labels = response.items.map { it.label }
        val head = labels.take(8)
        for ((rank, label) in headPrevious.withIndex()) {
            if (label !in head) continue // ne survit pas au filtre : légal
            val newRank = head.indexOf(label)
            if (newRank > rank) {
                jumps++
                println("  SAUT : « $label » rang $rank → $newRank (dépassée)")
            }
        }
        headPrevious = head
    }
    println("== sauts de liste : $jumps (contrat gel : 0 exigé)")

    // --- Preuve de valeur du design D8 (vs la baseline naïve) ---
    // V-C3 — critères de sortie de la vague (ADR 0026/0030) sur l'ÉVAL :
    // rappel ≥ 0,95 / top-1 ≥ 0,80 (mesurés sur le moteur d8).
    if (evalD8 != null) {
        if (evalD8.recall < 0.95) failures.add("cible V-C3 ÉVAL : rappel %.3f < 0,95".format(evalD8.recall))
        if (evalD8.top1 < 0.80) failures.add("cible V-C3 ÉVAL : top-1 %.3f < 0,80".format(evalD8.top1))
    }
    if (d8.recall < naif.recall) failures.add("recall d8 (%.3f) < naïf (%.3f)".format(d8.recall, naif.recall))
    if (d8.top1 < naif.top1 + 0.05) {
        failures.add("top-1 d8 (%.3f) < naïf + 5 pts (%.3f) — ADR 0012 non validé".format(d8.top1, naif.top1 + 0.05))
    }
    if (d8.mrr < naif.mrr + 0.05) {
        failures.add("MRR d8 (%.3f) < naïf + 5 pts (%.3f) — ADR 0012 non validé".format(d8.mrr, naif.mrr + 0.05))
    }
    if (jumps != 0) failures.add("$jumps saut(s) de liste — contrat gel cassé")
    if (p95Ms > THRESHOLD_P95_MS_ABSOLU) failures.add("p95 %.2f ms > borne absolue %.2f ms".format(p95Ms, THRESHOLD_P95_MS_ABSOLU))

    // --- Comparaison à la baseline signée (régression = échec CI) ---
    val baseline = lireBaseline(pathBaseline)
    if (baseline == null) {
        println("== baseline absente ($pathBaseline) : première signature")
        if (!resigner) failures.add("baseline absente — signer par PR dédiée : ./gradlew :java:benchQualite -Presigner")
    } else {
        val d8Base = baseline.getValue("d8")
        if (d8.recall < d8Base.getValue("recall")) failures.add("recall régressé : %.3f < baseline %.3f".format(d8.recall, d8Base.getValue("recall")))
        if (d8.top1 < d8Base.getValue("top1")) failures.add("top-1 régressé : %.3f < baseline %.3f".format(d8.top1, d8Base.getValue("top1")))
        if (d8.mrr < d8Base.getValue("mrr")) failures.add("MRR régressé : %.3f < baseline %.3f".format(d8.mrr, d8Base.getValue("mrr")))
        val p95Base = d8Base.getValue("p95_ms")
        val bound = maxOf(THRESHOLD_P95_MS_ABSOLU, p95Base * 1.5)
        if (p95Ms > bound) failures.add("p95 régressé : %.2f ms > borne %.2f ms (baseline %.2f × 1,5)".format(p95Ms, bound, p95Base))
    }

    if (resigner) {
        writeBaseline(pathBaseline, d8, naif, p95Ms)
        println("== baseline SIGNÉE : $pathBaseline (commit = signature, re-baseline par PR dédiée)")
    }

    if (failures.isNotEmpty()) {
        println("== ÉCHEC DU BANC DE QUALITÉ (${failures.size}) :")
        failures.forEach { println("  ✗ $it") }
        exitProcess(1)
    }
    println("== BANC DE QUALITÉ VERT (corpus ${CorpusQualiteCompletion.positions.size} positions, cibles V-C3 ÉVAL tenues)")
}

/** Borne absolue de latence p95 par complétion (R2 : large, documentée). */
private const val THRESHOLD_P95_MS_ABSOLU = 50.0

/** Écrit la baseline JSON (une métrique par ligne — diff lisible en PR). */
private fun writeBaseline(path: String, d8: Measures, naif: Measures, p95Ms: Double) {
    val file = Path.of(path)
    Files.createDirectories(file.parent)
    val contenu = """
        {
          "note": "Baseline du banc de qualité de complétion (ADR 0016 — signée par le commit qui la porte ; re-baseline par PR dédiée uniquement). 'naif' = chaîne alphabétique seule (statu quo sans design D8) ; 'd8' = chaîne livrée. Tolérance latence : p95 ≤ max(50 ms, baseline × 1,5).",
          "corpus": "completion-n2 v2 (24 positions, 6 V-C3, split train/éval ADR 0030)",
          "signee": "${LocalDate.now()}",
          "d8": {
            "recall": ${"%.3f".format(d8.recall)},
            "top1": ${"%.3f".format(d8.top1)},
            "mrr": ${"%.3f".format(d8.mrr)},
            "p95_ms": ${"%.2f".format(p95Ms)}
          },
          "naif": {
            "recall": ${"%.3f".format(naif.recall)},
            "top1": ${"%.3f".format(naif.top1)},
            "mrr": ${"%.3f".format(naif.mrr)}
          }
        }
    """.trimIndent()
    file.writeText(contenu + "\n")
}

/**
 * Lit la baseline JSON (schéma plat à deux niveaux — analyseur minimal
 * dédié, sans dépendance).
 *
 * @return la map « section → (métrique → valeur) », ou null si absente.
 */
private fun lireBaseline(path: String): Map<String, Map<String, Double>>? {
    val file = Path.of(path)
    if (!Files.isRegularFile(file)) return null
    val text = file.readText()
    val results = mutableMapOf<String, MutableMap<String, Double>>()
    var section: String? = null
    for (lineBrute in text.lines()) {
        val line = lineBrute.trim()
        when {
            line.startsWith("\"d8\"") || line.startsWith("\"naif\"") ->
                section = line.substringBefore(':').trim('"')
            line.contains("\":") && section != null -> {
                val key = line.substringBefore(':').trim().trim('"')
                val value = line.substringAfter(':').substringBefore(',').substringBefore('}').trim()
                value.toDoubleOrNull()?.let { valueD ->
                    results.getOrPut(section!!) { mutableMapOf() }[key] = valueD
                }
            }
        }
    }
    return if (results.isEmpty()) null else results
}
