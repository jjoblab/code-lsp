// CodeIDE — banc des RESSOURCES de la vague V-B (ADR 0020/0021 — critères
// de sortie : « scan res/ p95 < 150 ms JVM », « MAJ ciblée < 5 ms »,
// « budget CIDX < 2 Mo/projet moyen »).
//
// Usage : ./gradlew :java:benchRessources
//
// Mesures (R5 : chiffres réels, médianes calculées par le banc, jamais
// simulés) :
//  - scan COMPLET d'un `res/` : p50/p95 sur 9 passes (1 échauffement) ;
//  - MAJ CIBLÉE d'un fichier (rafraichirFichier) : p50/p95 sur 50 passes ;
//  - PESON compact du référentiel (octetsCompacts — futur segment CIDX).
//
// Cibles mesurées, de la plus légère à la plus lourde :
//  1. la fixture mini (java/src/test/resources/projetandroid/mini) ;
//  2. le banc réel monip (lsp-java/bancs/projet-android — si présent) ;
//  3. les projets du corpus réel (lsp-java/bancs/corpus-android/<projet> — chaque
//     module :app trouvé par convention src/main/res, si le corpus est
//     téléchargé ; absent = mesuré sur ce qui existe, raison affichée).
//
// GATES (échec du banc) : p95 scan > 150 ms sur le res/ LE PLUS LOURD
// mesuré ; MAJ ciblée p95 > 5 ms ; peson > 2 Mo par projet. Les seuils
// JVM sont les seuils ADR (ART ≈ ×5 — budget appareil documenté gabarit 07).
package jo.codeide.lsp.java.bench

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.java.androidproject.ModelAndroidDerived
import jo.codeide.lsp.java.androidproject.RepositoryRessources
import kotlin.math.roundToInt
import kotlin.system.measureNanoTime

fun main() {
    val target = Path.of("../bancs").takeIf { Files.isDirectory(it) } ?: Path.of("../../bancs")
    val modules = mutableListOf<Pair<String, Path>>()

    // 1. Fixture mini.
    val mini = Path.of("src/test/resources/projetandroid/mini/app/src/main/java")
    if (Files.isDirectory(mini)) {
        ModelAndroidDerived.derive(listOf(mini))?.directoriesRes?.firstOrNull()?.let {
            modules += "mini (fixture)" to it
        }
    }

    // 2. Banc monip.
    val monip = target.resolve("projet-android/app/src/main/java")
    if (Files.isDirectory(monip)) {
        ModelAndroidDerived.derive(listOf(monip))?.directoriesRes?.firstOrNull()?.let {
            modules += "monip (banc)" to it
        }
    }

    // 3. Corpus réel — chaque module portant un res/.
    val corpus = target.resolve("corpus-android")
    if (Files.isDirectory(corpus)) {
        Files.walk(corpus).use { stream ->
            stream.filter { directory -> directory.fileName?.toString() == "res" && Files.isDirectory(directory) }
                .filter { res -> res.parent?.fileName?.toString() == "main" }
                .sorted()
                .forEach { res ->
                    val project = corpus.relativize(res).first().toString()
                    modules += "corpus/$project" to res
                }
        }
    }
    if (modules.isEmpty()) {
        println("BANC RESSOURCES : AUCUNE cible mesurable (fixtures absentes) — ignoré.")
        return
    }

    var failure = false
    var p95MaxGlobal = 0.0
    var pesonMaxGlobal = 0L
    val compactMaxPerProject = mutableMapOf<String, Long>()

    println("BANC RESSOURCES V-B — ${modules.size} res/ mesurés")
    println("%-28s %8s %9s %9s %10s %10s".format("cible", "fichiers", "scan p50", "scan p95", "MAJ p95", "peson"))
    for ((name, res) in modules) {
        val nbFiles = Files.walk(res).use { stream -> stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".xml") }.count() }
        if (nbFiles == 0L) continue

        // Scan complet : 1 échauffement + 9 passes mesurées.
        RepositoryRessources(listOf(res))
        val scans = (0 until 9).map {
            measureNanoTime { RepositoryRessources(listOf(res)) } / 1_000_000.0
        }
        val p50 = median(scans)
        val p95 = scans.sorted()[((scans.size - 1) * 0.95).roundToInt().coerceAtMost(scans.size - 1)]

        // MAJ ciblée : re-scan du PLUS GROS XML du res/.
        val plusBig = Files.walk(res).use { stream ->
            stream.filter { file: Path -> Files.isRegularFile(file) && file.toString().endsWith(".xml") }
                .max(java.util.Comparator.comparingLong { file: Path -> Files.size(file) })
                .orElse(null)
        }
        val repository = RepositoryRessources(listOf(res))
        // Échauffement JIT (5 passes non mesurées) — sinon la première MAJ
        // paie le chargement des classes et fausse le p95 (constaté : 5,003
        // ms mesurés à froid contre < 1 ms chaud).
        repeat(5) { repository.refreshFile(plusBig!!) }
        val majs = (0 until 50).map {
            measureNanoTime { repository.refreshFile(plusBig!!) } / 1_000_000.0
        }
        val majP95 = majs.sorted()[((majs.size - 1) * 0.95).roundToInt().coerceAtMost(majs.size - 1)]

        // Peson compact.
        val peson = repository.bytesCompacts().size.toLong()
        val project = name.removePrefix("corpus/").substringBefore('/')
        compactMaxPerProject[project] = maxOf(compactMaxPerProject[project] ?: 0L, peson)

        println(
            "%-28s %8d %8.1fms %8.1fms %9.2fms %8d o".format(name, nbFiles, p50, p95, majP95, peson),
        )
        p95MaxGlobal = maxOf(p95MaxGlobal, p95)
        pesonMaxGlobal = maxOf(pesonMaxGlobal, peson)
        if (p95 > 150.0) {
            println("  ÉCHEC : scan p95 ${p95}ms > 150 ms (ADR 0020)")
            failure = true
        }
        if (majP95 > 5.0) {
            println("  ÉCHEC : MAJ ciblée p95 ${majP95}ms > 5 ms (ADR 0020)")
            failure = true
        }
    }
    for ((project, peson) in compactMaxPerProject) {
        if (peson > 2L * 1024 * 1024) {
            println("ÉCHEC : peson $project = $peson o > 2 Mo (budget CIDX)")
            failure = true
        }
    }
    println(
        "— p95 scan max %.1f ms (budget 150) · peson max %d o (budget 2 Mo/projet) · %d projets".format(
            p95MaxGlobal,
            pesonMaxGlobal,
            compactMaxPerProject.size,
        ),
    )
    if (failure) {
        kotlin.system.exitProcess(1)
    }
    println("BANC RESSOURCES : OK (budgets ADR tenus).")
}

/** Médiane d'un échantillon (R5 : calculée, jamais estimée). */
private fun median(values: List<Double>): Double {
    val sorted = values.sorted()
    return sorted[sorted.size / 2]
}
