// CodeIDE — banc de PARITÉ CROISÉE (étage T, cœur historique — PLAN-REECRITURE
// §4 : « le même corpus rejoué contre le vendored (oracle en boîte noire,
// exécuté dans codeide-lsp) et le moteur neuf ; baselines JSON signées, CI
// bloquante ; corpus fixe versionné » ; ADR 0016 option 1 ; critère de
// bascule §8.5 : « 0 comportement perdu contre l'oracle »).
//
// Usage : ./gradlew :java:benchParite            (comparaison vs baseline)
//         ./gradlew :java:benchParite -Presigner (re-signature, PR dédiée)
//
// Prérequis (gate, motif ANDROID_JAR) : l'oracle vendored construit au
// commit épinglé par lsp-java/scripts/preparer-oracle.sh → .oracle/ (jamais committé,
// R6.4). Oracle absent = banc IGNORÉ avec message (exit 0) — la CI le
// construit d'abord, le banc y est donc BLOQUANT.
//
// MÉTHODE : le MÊME corpus (completion-n2 v1 — 18 positions + 4 frappes,
// [CorpusQualiteCompletion], unique source de vérité) est rejoué par :
//  - l'ORACLE : sous-processus JVM distinct (le vendored embarque son ecj
//    patché, jamais dans le classpath du moteur neuf — pilote
//    [DriverOracle], résultats JSON) ;
//  - le MOTEUR NEUF : in-process ([MoteurJava], chaîne D8 standard).
//
// PARITÉ MESURÉE (l'ORDRE n'est pas le contrat du croisé — le classement
// relève du banc de qualité N2 et du design D8 ; ici : les COMPORTEMENTS
// rendus, i.e. les libellés présents/absents) :
//  - couverture du CAHIER (attendus ⊆ rendu) pour chaque moteur ;
//  - PERTES : libellés rendus par l'oracle et absents du neuf — la métrique
//    de bascule (§8.5 : elle doit atteindre 0) ;
//  - GAINS : libellés rendus par le neuf et absents de l'oracle —
//    informationnels (améliorations D8/Gabarits, re-signées à la prochaine
//    PR de re-baseline).
//
// RÉGRESSION = ÉCHEC CI (ADR 0016) :
//  1. couverture cahier du neuf en baisse vs baseline ;
//  2. pertes vs oracle en hausse vs baseline (approche du mur de bascule) ;
//  3. libellé PERDU par le neuf sur une position signée en baseline ;
//  4. DÉRIVE DE L'ORACLE : toute différence de listes oracle vs baseline
//     (le commit épinglé a changé de comportement → re-pin + re-signature).
//
// ARBITRAGES (ADR 0030 : « toute divergence oracle↔neuf arbitrée : FP corrigé,
// FN documenté, ou quirk consigné ») : les libellés d'[ARBITRAGES_G004] sont
// retirés DÉLIBÉRÉMENT par la vague V-A (écart G-004/P6 — types NON PUBLICS
// du JDK que l'oracle propose aussi, avec référence insoluble depuis un autre
// paquet). Ils ne comptent NI comme pertes (2) NI comme libellés perdus (3) ;
// la re-baseline suivante les absorbe dans les listes signées.
package jo.codeide.lsp.java.bench

import jo.codeide.lsp.java.JavaEngine
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Marqueur de caret du corpus (convention du cahier). */
private const val MARKER = '¦'

/** Le nombre d'items de la succession enregistrés par frappe (cap documenté). */
private const val CAP_SUCCESSION = 12

/** Délai du sous-processus oracle (garde anti-blocage, en secondes). */
private const val DELAY_ORACLE_S = 600L

/**
 * Les libellés retirés DÉLIBÉRÉMENT par la vague V-A (arbitrage ADR 0030,
 * écart G-004/P6, consigné noir sur blanc) : des types NON PUBLICS du JDK
 * que l'ANNEXE du classpath énumérait dans les paquets de surface et que le
 * filtre d'accessibilité `estProposablePourAutoImport` ne propose plus — la
 * référence étant INSOLUBLE depuis un autre paquet (mesuré P6 : 4 insertions
 * sur 12 non résolubles avant correctif ; l'ORACLE vendored porte le même
 * défaut et propose ces libellés, d'où l'écart de listes).
 *
 * Établie par diff exhaustif du corpus rejoué contre la baseline signée le
 * 31/10/2026 (30 libellés, 3 positions : nom-locale-domine, type-Integer,
 * type-String) — java.lang/java.util.stream/javax.swing.plaf.metal internes
 * (`StringUTF16`, `StringLatin1`, `AbstractPipeline`, `Striped64`,
 * `InternalFrameTitlePane*`…). La re-baseline suivante (PR dédiée) absorbe
 * cette liste dans les listes signées et la retire d'ici.
 */
private val ARBITRAGES_G004: Set<String> = setOf(
    // nom-locale-domine (java.util.stream + java.lang internes)
    "AbstractConstantGroup", "AbstractFilter", "AbstractPipeline",
    "AbstractShortCircuitTask", "AbstractSpinedBuffer", "AbstractStringBuilder",
    "AbstractTask", "AbstractValidatingLambdaMetafactory",
    // type-Integer (javax.swing.plaf.metal + java.lang internes)
    "InternalFramePainter",
    "InternalFrameTitlePaneCloseButtonPainter",
    "InternalFrameTitlePaneCloseButtonWindowNotFocusedState",
    "InternalFrameTitlePaneIconifyButtonPainter",
    "InternalFrameTitlePaneIconifyButtonWindowNotFocusedState",
    "InternalFrameTitlePaneMaximizeButtonPainter",
    "InternalFrameTitlePaneMaximizeButtonWindowMaximizedState",
    "InternalFrameTitlePaneMaximizeButtonWindowNotFocusedState",
    "InternalFrameTitlePaneMenuButtonPainter",
    "InternalFrameTitlePaneMenuButtonWindowNotFocusedState",
    "InternalFrameTitlePaneWindowFocusedState",
    "InternalFrameWindowFocusedState",
    "PinnedThreadPrinter",
    // type-String (java.lang/java.nio internes + Striped64)
    "StringCharBuffer", "StringCoding", "StringConcatHelper",
    "StringLatin1", "StringTemplateImpl", "StringTemplateImplFactory",
    "StringUTF16", "Striped64",
)

/** Les mesures agrégées du banc croisé (comparées à la baseline signée). */
private class MeasuresParite(
    val couvertureCahierOracle: Double,
    val couvertureCahierNeuf: Double,
    val pertesVsOracle: Int,
    val positionsWithoutPerte: Double,
)

/** Une ligne de diagnostic par position (le rapport imprimé). */
private data class LineParite(
    val name: String,
    val nbOracle: Int,
    val nbNeuf: Int,
    val manquantsCahierOracle: List<String>,
    val manquantsCahierNeuf: List<String>,
    val pertes: List<String>,
    val arbitrages: List<String>,
    val gains: List<String>,
)

fun main(args: Array<String>) {
    val resigner = "--resigner" in args
    val pathBaseline = Path.of(
        System.getProperty("banc.baseline") ?: "lsp-java/bancs/baselines/parite-completion.json",
    )
    val directoryOracle = Path.of(System.getProperty("banc.oracle") ?: ".oracle")
    val classesPilote = System.getProperty("banc.piloteClasses")
        ?: error("propriété système banc.piloteClasses absente (câblée par la tâche :java:benchParite)")
    val failures = mutableListOf<String>()

    // --- Gate : l'oracle épinglé doit être construit (jamais committé) ---
    val jarOracle = directoryOracle.resolve("java-1.16.0.jar")
    val jarLsp4j = directoryOracle.resolve("lsp4j-0.21.2.jar")
    val jarGson = directoryOracle.resolve("gson-2.10.1.jar")
    if (!jarOracle.isRegularFile() || !jarLsp4j.isRegularFile() || !jarGson.isRegularFile()) {
        println(
            "== BANC CROISÉ IGNORÉ — oracle vendored absent de $directoryOracle " +
                "(construire : bash lsp-java/scripts/preparer-oracle.sh — jamais committé, R6.4).",
        )
        return
    }

    // --- Espace de travail : corpus versionné + sources de base posées ---
    val directory = Files.createTempDirectory("banc-parite")
    val root = Files.createDirectories(directory.resolve("src/demo"))
    root.resolve("Main.java").writeText(CorpusQualiteCompletion.SOURCE_MAIN, StandardCharsets.UTF_8)
    root.resolve("Widget.java").writeText(CorpusQualiteCompletion.SOURCE_WIDGET, StandardCharsets.UTF_8)
    val corpus = CorpusRaw(
        CorpusQualiteCompletion.positions.map { PositionBrute(it.name, it.source) },
        CorpusQualiteCompletion.successionFrappe.mapIndexed { i, s -> PositionBrute("frappe-$i", s) },
    )
    val pathCorpus = directory.resolve("corpus.json")
    pathCorpus.writeText(FormatExchange.writeCorpus(corpus), StandardCharsets.UTF_8)

    // --- L'ORACLE (vendored, boîte noire, sous-processus isolé) ---
    val pathResultsOracle = directory.resolve("resultats-oracle.json")
    launchOracle(jarOracle, jarLsp4j, jarGson, classesPilote, pathCorpus, pathResultsOracle, root.parent)
        ?.let { failures.add(it) }
    val resultsOracle: Map<String, List<String>> =
        if (pathResultsOracle.isRegularFile()) {
            FormatExchange.lireResults(pathResultsOracle.readText(StandardCharsets.UTF_8))
                .associate { it.name to it.labels }
        } else {
            emptyMap()
        }

    // --- Le MOTEUR NEUF (in-process, chaîne D8 standard) ---
    val engine = JavaEngine(roots = listOf(root.parent))
    fun rejouerNeuf(position: PositionBrute): ResultPosition {
        val marked = position.source.indexOf(MARKER)
        val text = position.source.replace(MARKER.toString(), "")
        val response = engine.completer("/demo/Main.java", text, marked)
        return ResultPosition(position.name, response.items.map { it.label })
    }
    val resultsNeuf: Map<String, List<String>> =
        (corpus.positions.map(::rejouerNeuf) + corpus.succession.map(::rejouerNeuf))
            .associate { it.name to it.labels }

    if (failures.isNotEmpty()) {
        println("== ÉCHEC DU BANC CROISÉ (${failures.size}) :")
        failures.forEach { println("  ✗ $it") }
        kotlin.system.exitProcess(1)
    }

    // --- Parité position par position (le cahier reste le contrat) ---
    // Pertes/gains comptent les LIBELLÉS DISTINCTS (l'oracle rend des
    // doublons d'overloads ; un doublon n'est pas un comportement de plus).
    val lines = mutableListOf<LineParite>()
    for (position in CorpusQualiteCompletion.positions) {
        val oracle = resultsOracle[position.name] ?: emptyList()
        val neuf = resultsNeuf[position.name] ?: emptyList()
        lines.add(
            LineParite(
                name = position.name,
                nbOracle = oracle.size,
                nbNeuf = neuf.size,
                manquantsCahierOracle = position.attendus.filter { it !in oracle },
                manquantsCahierNeuf = position.attendus.filter { it !in neuf },
                pertes = oracle.distinct().filter { it !in neuf && it !in ARBITRAGES_G004 },
                arbitrages = oracle.distinct().filter { it in ARBITRAGES_G004 && it !in neuf },
                gains = neuf.distinct().filter { it !in oracle },
            ),
        )
    }
    val total = CorpusQualiteCompletion.positions.size
    val measures = MeasuresParite(
        couvertureCahierOracle = lines.count { it.manquantsCahierOracle.isEmpty() }.toDouble() / total,
        couvertureCahierNeuf = lines.count { it.manquantsCahierNeuf.isEmpty() }.toDouble() / total,
        pertesVsOracle = lines.sumOf { it.pertes.size },
        positionsWithoutPerte = lines.count { it.pertes.isEmpty() }.toDouble() / total,
    )

    println(
        "== parité : couverture cahier oracle=%.3f neuf=%.3f — pertes vs oracle=%d (%.0f%% positions sans perte)".format(
            measures.couvertureCahierOracle,
            measures.couvertureCahierNeuf,
            measures.pertesVsOracle,
            100.0 * measures.positionsWithoutPerte,
        ),
    )
    for (line in lines) {
        val alerte = if (line.manquantsCahierNeuf.isNotEmpty() || line.pertes.isNotEmpty()) " ←" else ""
        println(
            "  %-24s oracle=%-3d neuf=%-3d cahier=%s pertes=%d%s".format(
                line.name,
                line.nbOracle,
                line.nbNeuf,
                if (line.manquantsCahierNeuf.isEmpty()) "✓" else "✗" + line.manquantsCahierNeuf.joinToString("/"),
                line.pertes.size,
                alerte,
            ),
        )
        if (line.pertes.isNotEmpty()) println("      pertes : ${line.pertes.joinToString(", ")}")
        if (line.arbitrages.isNotEmpty()) {
            println("      arbitrés (G-004, V-A — retirés délibérément) : ${line.arbitrages.joinToString(", ")}")
        }
        if (line.gains.isNotEmpty()) println("      gains  : ${line.gains.joinToString(", ")}")
    }

    // --- Baseline signée : comparaison (régression = échec CI) ---
    val baseline = lireBaseline(pathBaseline)
    if (baseline == null) {
        println("== baseline absente ($pathBaseline) : première signature")
        if (!resigner) failures.add("baseline absente — signer par PR dédiée : ./gradlew :java:benchParite -Presigner")
    } else {
        val metricsBase = baseline.metrics
        val plancherNeuf = metricsBase["couverture_cahier_neuf"] ?: 1.0
        if (measures.couvertureCahierNeuf < plancherNeuf) {
            failures.add(
                "couverture cahier du neuf régressée : %.3f < baseline %.3f".format(
                    measures.couvertureCahierNeuf,
                    plancherNeuf,
                ),
            )
        }
        val pertesBase = metricsBase["pertes_vs_oracle"]?.toInt() ?: 0
        if (measures.pertesVsOracle > pertesBase) {
            failures.add("pertes vs oracle en hausse : ${measures.pertesVsOracle} > baseline $pertesBase — critère de bascule §8.5 qui s'éloigne")
        }
        // Dérive de l'ORACLE : listes immuables par construction (commit épinglé).
        for ((name, attendues) in baseline.positions) {
            val actuelles = resultsOracle[name] ?: emptyList()
            if (attendues != actuelles) {
                failures.add("DÉRIVE ORACLE sur « $name » : listes ≠ baseline (commit épinglé à re-vérifier, re-signature par PR)")
            }
        }
        // Libellés PERDUS par le neuf sur une position signée (le plancher de
        // parité) — hors arbitrages V-A (G-004 : retirés délibérément, la
        // re-baseline suivante les absorbe).
        for ((name, signees) in baseline.neuf) {
            val actuelles = resultsNeuf[name] ?: emptyList()
            val perdues = signees.filter { it !in actuelles && it !in ARBITRAGES_G004 }
            if (perdues.isNotEmpty()) {
                failures.add("libellé(s) perdu(s) par le neuf sur « $name » : ${perdues.joinToString(", ")}")
            }
        }
        // Dérive de l'ORACLE sur la succession (listes plafonnées au CAP).
        for ((name, frappe) in baseline.succession) {
            val attendues = frappe["oracle"] ?: emptyList()
            val actuelles = (resultsOracle[name] ?: emptyList()).take(CAP_SUCCESSION)
            if (attendues != actuelles) {
                failures.add("DÉRIVE ORACLE sur la frappe « $name » : listes ≠ baseline")
            }
        }
    }

    if (resigner) {
        writeBaseline(
            pathBaseline,
            measures,
            resultsOracle,
            resultsNeuf,
            corpus,
        )
        println("== baseline SIGNÉE : $pathBaseline (commit = signature, re-baseline par PR dédiée)")
    }

    if (failures.isNotEmpty()) {
        println("== ÉCHEC DU BANC DE PARITÉ (${failures.size}) :")
        failures.forEach { println("  ✗ $it") }
        kotlin.system.exitProcess(1)
    }
    println(
        "== BANC DE PARITÉ CROISÉE VERT (corpus ${CorpusQualiteCompletion.positions.size} positions + " +
            "${corpus.succession.size} frappes, oracle ${jarOracle.fileName})",
    )
}

/**
 * Lance le pilote oracle en sous-processus JVM ISOLÉ (classpath : jar
 * vendored en tête, puis lsp4j/gson du vendored, classes du pilote,
 * kotlin-stdlib de l'orchestrateur).
 *
 * @return null si le pilote a rendu ses résultats, sinon le message
 *   d'échec (code de sortie, stdout/stderr conservés pour le diagnostic).
 */
private fun launchOracle(
    jarOracle: Path,
    jarLsp4j: Path,
    jarGson: Path,
    classesPilote: String,
    pathCorpus: Path,
    pathResults: Path,
    rootSources: Path,
): String? {
    val stdlib = findKotlinStdlib()
        ?: return "kotlin-stdlib introuvable sur le classpath de l'orchestrateur (assemblage du sous-processus impossible)"
    val classpath = listOf(jarOracle.toString(), jarLsp4j.toString(), jarGson.toString()) +
        classesPilote.split(File.pathSeparator).filter { it.isNotBlank() } +
        listOf(stdlib)
    val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    val processus = ProcessBuilder(
        javaBin,
        "-Xmx2g",
        "-cp",
        classpath.joinToString(File.pathSeparator),
        "jo.codeide.lsp.java.banc.DriverOracleKt",
        pathCorpus.toString(),
        pathResults.toString(),
        rootSources.toString(),
    ).start()
    // Flux lus sur des threads distincts (garde anti-interblocage : un stderr
    // plein pendant la lecture du stdout bloquerait le pilote autrement).
    val output = StringBuilder()
    val readers = listOf(processus.inputStream, processus.errorStream).map { stream ->
        Thread {
            val text = stream.readBytes().toString(StandardCharsets.UTF_8)
            synchronized(output) { output.append(text) }
        }.apply { isDaemon = true; start() }
    }
    val termine = processus.waitFor(DELAY_ORACLE_S, java.util.concurrent.TimeUnit.SECONDS)
    readers.forEach { it.join(5_000) }
    if (!termine) {
        processus.destroyForcibly()
        return "pilote oracle : délai dépassé (${DELAY_ORACLE_S} s)"
    }
    if (processus.exitValue() != 0) {
        return "pilote oracle : exit ${processus.exitValue()}\n$output".trim()
    }
    print(output)
    return null
}

/** Localise kotlin-stdlib sur le classpath de l'orchestrateur (JVM Gradle). */
private fun findKotlinStdlib(): String? =
    System.getProperty("java.class.path")
        ?.split(File.pathSeparator)
        ?.firstOrNull { File(it).name.startsWith("kotlin-stdlib") }

/** La baseline signée du banc croisé (métriques + listes de parité). */
private class BaselineParite(
    val metrics: Map<String, Double>,
    /** Position → listes ORACLE signées (contrat anti-dérive du commit épinglé). */
    val positions: Map<String, List<String>>,
    /** Position → listes NEUF signées (le plancher de parité du moteur neuf). */
    val neuf: Map<String, List<String>>,
    /** Frappe → listes plafonnées (oracle et neuf) de la succession. */
    val succession: Map<String, Map<String, List<String>>>,
)

/**
 * Lit la baseline JSON signée (schéma plat documenté — analyseur JSON
 * minimal dédié, sans dépendance).
 */
private fun lireBaseline(path: Path): BaselineParite? {
    if (!path.isRegularFile()) return null
    val root = ReaderJsonMinimal.lire(path.readText(StandardCharsets.UTF_8)) as? Map<*, *> ?: return null
    val metrics = (root["metriques"] as? Map<*, *>)?.mapKeys { it.key.toString() }
        ?.mapValues { (it.value as Number).toDouble() } ?: emptyMap()

    /** Une section « { oracle: [...], neuf: [...] } » d'une position/frappe. */
    fun listsSection(value: Any?): Map<String, List<String>> =
        (value as? Map<*, *>)?.entries?.associate { (key, list) ->
            key.toString() to (list as? List<*> ?: emptyList<Any>()).map { it.toString() }
        } ?: emptyMap()

    /** Le bloc positions : rend les map « nom → oracle » et « nom → neuf ». */
    fun blocPositions(section: Any?): Pair<Map<String, List<String>>, Map<String, List<String>>> {
        val oracle = mutableMapOf<String, List<String>>()
        val neuf = mutableMapOf<String, List<String>>()
        for ((name, value) in (section as? Map<*, *> ?: emptyMap<Any, Any>())) {
            val lists = listsSection(value)
            oracle[name.toString()] = lists["oracle"] ?: emptyList()
            neuf[name.toString()] = lists["neuf"] ?: emptyList()
        }
        return oracle to neuf
    }

    val (positionsOracle, positionsNeuf) = blocPositions(root["positions"])
    val succession = (root["succession"] as? Map<*, *> ?: emptyMap<Any, Any>())
        .entries.associate { (name, value) -> name.toString() to listsSection(value) }
    return BaselineParite(
        metrics = metrics,
        positions = positionsOracle,
        neuf = positionsNeuf,
        succession = succession,
    )
}

/**
 * Écrit la baseline JSON signée (une métrique par ligne, une position par
 * bloc — diff lisible en PR, ADR 0016).
 */
private fun writeBaseline(
    path: Path,
    measures: MeasuresParite,
    oracle: Map<String, List<String>>,
    neuf: Map<String, List<String>>,
    corpus: CorpusRaw,
) {
    Files.createDirectories(path.parent)
    val sb = StringBuilder()
    sb.append("{\n")
    sb.append("  \"note\": \"Baseline du banc de PARITÉ CROISÉE (étage T — ADR 0016) : même corpus rejoué contre l'oracle vendored (boîte noire, sous-processus) et le moteur neuf. Signée par le commit qui la porte ; re-baseline par PR dédiée uniquement. L'ORDRE des libellés n'est PAS le contrat du croisé (classement = banc de qualité N2 / design D8) : seules les PRÉSENCES comptent, comptées en libellés DISTINCTS. Les GAINS du neuf sont informationnels — re-signés à la PR de re-baseline suivante. La succession est plafonnée aux $CAP_SUCCESSION premiers items par frappe. Lecture de la bascule (§8.5) : pertes_vs_oracle est le DELTA BRUT de surface (bruit de l'oracle inclus — mots-clés hors cahier, types environnants) ; le CONTRAT est couverture_cahier_neuf ; l'arbitrage de chaque classe de delta appartient à la décision de bascule.\\n\",\n")
    sb.append("  \"corpus\": \"completion-n2 v1 (18 positions + 4 frappes)\",\n")
    sb.append("  \"oracle\": \"codeide-lsp@cb809e1412fec429c9672da087244b3bd3176545 (java-1.16.0.jar)\",\n")
    sb.append("  \"signee\": \"${java.time.LocalDate.now()}\",\n")
    sb.append("  \"metriques\": {\n")
    sb.append("    \"couverture_cahier_oracle\": %.3f,\n".format(measures.couvertureCahierOracle))
    sb.append("    \"couverture_cahier_neuf\": %.3f,\n".format(measures.couvertureCahierNeuf))
    sb.append("    \"pertes_vs_oracle\": ${measures.pertesVsOracle},\n")
    sb.append("    \"positions_sans_perte\": %.3f\n".format(measures.positionsWithoutPerte))
    sb.append("  },\n")
    sb.append("  \"positions\": {\n")
    corpus.positions.forEachIndexed { i, position ->
        sb.append("    ${JsonMini.chain(position.name)}: {\n")
        sb.append("      \"oracle\": ${JsonMini.list(oracle[position.name] ?: emptyList())},\n")
        sb.append("      \"neuf\": ${JsonMini.list(neuf[position.name] ?: emptyList())}\n")
        sb.append("    }%s\n".format(if (i < corpus.positions.size - 1) "," else ""))
    }
    sb.append("  },\n")
    sb.append("  \"succession\": {\n")
    corpus.succession.forEachIndexed { i, frappe ->
        sb.append("    ${JsonMini.chain(frappe.name)}: {\n")
        sb.append("      \"oracle\": ${JsonMini.list((oracle[frappe.name] ?: emptyList()).take(CAP_SUCCESSION))},\n")
        sb.append("      \"neuf\": ${JsonMini.list((neuf[frappe.name] ?: emptyList()).take(CAP_SUCCESSION))}\n")
        sb.append("    }%s\n".format(if (i < corpus.succession.size - 1) "," else ""))
    }
    sb.append("  }\n")
    sb.append("}\n")
    path.writeText(sb.toString(), StandardCharsets.UTF_8)
}

/** Écriture JSON minimale (chaînes/entiers échappés, listes sur une ligne). */
private object JsonMini {
    fun chain(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20 || c.code > 0x7E) sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    fun list(values: List<String>): String =
        "[" + values.joinToString(", ") { chain(it) } + "]"
}

/** Analyseur JSON minimal (objets, tableaux, chaînes, nombres) — baseline only. */
private object ReaderJsonMinimal {
    fun lire(text: String): Any? {
        val l = Cursor(text)
        val value = l.value()
        l.end()
        return value
    }

    private class Cursor(val text: String) {
        var i = 0

        fun value(): Any? = when (current()) {
            '{' -> objet()
            '[' -> tableau()
            '"' -> chain()
            else -> nombreOrWord()
        }

        fun objet(): Map<String, Any?> {
            i++
            val result = mutableMapOf<String, Any?>()
            sauter()
            if (current() == '}') {
                i++
                return result
            }
            while (true) {
                sauter()
                val key = chain()
                sauter()
                if (current() != ':') error("« : » attendu")
                i++
                sauter()
                result[key] = value()
                sauter()
                when (current()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return result
                    }
                    else -> error("« , » ou « } » attendu")
                }
            }
        }

        fun tableau(): List<Any?> {
            i++
            sauter()
            val result = mutableListOf<Any?>()
            if (current() == ']') {
                i++
                return result
            }
            while (true) {
                sauter()
                result.add(value())
                sauter()
                when (current()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return result
                    }
                    else -> error("« , » ou « ] » attendu")
                }
            }
        }

        fun chain(): String {
            if (current() != '"') error("chaîne attendue")
            i++
            val sb = StringBuilder()
            while (true) {
                val c = text[i]
                when {
                    c == '"' -> {
                        i++
                        return sb.toString()
                    }
                    c == '\\' -> {
                        i++
                        when (val e = text[i]) {
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                sb.append(text.substring(i + 1, i + 5).toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                        i++
                    }
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            }
        }

        fun nombreOrWord(): Any? {
            val start = i
            while (i < text.length && text[i] !in ",}] \n\r\t") i++
            val raw = text.substring(start, i)
            return when (raw) {
                "true" -> true
                "false" -> false
                "null" -> null
                else -> raw.toDoubleOrNull() ?: raw
            }
        }

        fun current(): Char {
            if (i >= text.length) error("fin inattendue")
            return text[i]
        }

        fun end() {
            sauter()
            if (i != text.length) error("contenu résiduel après la racine")
        }

        fun sauter() {
            while (i < text.length && text[i] in " \n\r\t") i++
        }

        fun error(message: String): Nothing =
            throw IllegalArgumentException("baseline JSON invalide — $message (position ~$i)")
    }
}
