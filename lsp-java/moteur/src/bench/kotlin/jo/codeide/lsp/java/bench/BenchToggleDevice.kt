// CodeIDE — banc de passe BASCULE SUR APPAREIL (étage T — §8.5 du plan de
// réécriture : « bascule uniquement à parité : 0 comportement perdu contre
// l'oracle (banc croisé ADR 0016), latences §4 tenues sur appareil »).
//
// RÔLE : mesure PURE pour l'appareil (moto g06 / Termux — le protocole du
// gabarit `docs/GABARIT-BASCULE-APPAREIL.md`, R5 : jamais simulée). Ce banc
// ne compare AUCUNE baseline (les bornes de non-régression sont l'affaire
// de la CI JVM — benchQualite/benchParite) : il rejoue le corpus de parité
// sur l'appareil et rend (a) la COUVERTURE DU CAHIER position par position
// (la parité de comportement constatée sur l'appareil), (b) les latences
// p50/p95 par genre de contexte et globales, (c) le verdict zéro-saut de la
// succession de frappe.
//
// Usage (assemblé par lsp-java/scripts/kit-bascule.sh — jamais à la main) :
//   java -Xmx2g -cp <kit> jo.codeide.lsp.java.bench.BancBasculeAppareilKt
package jo.codeide.lsp.java.bench

import jo.codeide.lsp.java.JavaEngine
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/** Marqueur de caret du corpus (convention du cahier). */
private const val MARKER = '¦'

/** Échauffements avant mesure (R2 — le gel se constitue comme en session). */
private const val ECHAUFFEMENTS = 2

/** Passes mesurées (R2 — médiane et p95 sur un échantillon borné). */
private const val PASSES = 5

fun main() {
    val directory = Files.createTempDirectory("bascule-appareil")
    val root = Files.createDirectories(directory.resolve("src/demo"))
    root.resolve("Main.java").writeText(CorpusQualityCompletion.SOURCE_MAIN)
    root.resolve("Widget.java").writeText(CorpusQualityCompletion.SOURCE_WIDGET)
    val engine = JavaEngine(roots = listOf(root.parent))

    fun completer(source: String) = run {
        val marked = source.indexOf(MARKER)
        engine.completer("/demo/Main.java", source.replace(MARKER.toString(), ""), marked)
    }

    // --- Échauffement (caches, index, gel de la succession comme en session) ---
    repeat(ECHAUFFEMENTS) {
        CorpusQualityCompletion.positions.forEach { completer(it.source) }
        CorpusQualityCompletion.successionFrappe.forEach { completer(it) }
    }

    // --- Couverture du cahier sur l'appareil (la parité de comportement) ---
    println("== couverture du cahier (corpus ${CorpusQualityCompletion.positions.size} positions)")
    var couverts = 0
    for (position in CorpusQualityCompletion.positions) {
        val labels = completer(position.source).items.map { it.label }
        val manquants = position.attendus.filter { it !in labels }
        if (manquants.isEmpty()) couverts++
        println(
            "  %-24s %s%s".format(
                position.name,
                if (manquants.isEmpty()) "✓" else "✗ manquants=",
                manquants.joinToString(","),
            ),
        )
    }
    println("== couverture cahier : %d/%d".format(couverts, CorpusQualityCompletion.positions.size))

    // --- Latences par genre de contexte (p50/p95 sur PASSES passes mesurées) ---
    println("== latences de complétion par genre ($PASSES passes mesurées après $ECHAUFFEMENTS échauffements)")
    val echantillons = mutableMapOf<String, MutableList<Long>>()
    val all = mutableListOf<Long>()
    repeat(PASSES) {
        for (position in CorpusQualityCompletion.positions) {
            val start = System.nanoTime()
            completer(position.source)
            val micros = (System.nanoTime() - start) / 1_000
            echantillons.getOrPut(position.kindAttendu.toString()) { mutableListOf() }.add(micros)
            all.add(micros)
        }
    }
    for ((kind, values) in echantillons.toSortedMap()) {
        println("  %-16s p50=%7.2f ms  p95=%7.2f ms  max=%7.2f ms (n=%d)".format(kind, p50(values), p95(values), values.max() / 1000.0, values.size))
    }
    println("  %-16s p50=%7.2f ms  p95=%7.2f ms  max=%7.2f ms (n=%d)".format("GLOBAL", p50(all), p95(all), all.max() / 1000.0, all.size))

    // --- Verdict « zéro saut de liste » (contrat gel D8, cf. benchQualite) ---
    var jumps = 0
    var headPrevious: List<String> = emptyList()
    for (source in CorpusQualityCompletion.successionFrappe) {
        val head = completer(source).items.map { it.label }.take(8)
        for ((rank, label) in headPrevious.withIndex()) {
            if (label !in head) continue
            if (head.indexOf(label) > rank) jumps++
        }
        headPrevious = head
    }
    println("== sauts de liste : $jumps (contrat gel : 0 exigé)")
}

/** Percentile par interpolation discrète (même convention que benchQualite). */
private fun p50(values: List<Long>): Double {
    val t = values.sorted()
    return t[(t.size / 2).coerceAtMost(t.size - 1)] / 1000.0
}

private fun p95(values: List<Long>): Double {
    val t = values.sorted()
    return t[((0.95 * t.size).toInt()).coerceAtMost(t.size - 1)] / 1000.0
}
