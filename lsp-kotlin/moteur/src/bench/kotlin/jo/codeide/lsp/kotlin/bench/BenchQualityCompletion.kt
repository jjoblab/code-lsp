// CodeIDE — banc de QUALITÉ de complétion Kotlin (étage 3, critère de
// sortie — synthèse §4 : « banc : recall ≥ baseline, top-1/MRR +5 pts,
// p95 ≤ baseline » ; ADR 0119 option 1, ADR 0113 : miroir du banc Java
// :java:benchQualite — corpus fixe versionné + baseline JSON signée + CI
// qui ÉCHOUE en régression).
//
// Usage : ./gradlew :kotlin:benchQualite          (comparaison vs baseline)
//         ./gradlew :kotlin:benchQualite -Presigner   (re-signature, PR dédiée)
//
// Deux arrangements sur le MÊME corpus :
//  - « livree » : la chaîne standard de l'étage (Correspondance → Nature
//                 par contexte → Longueur → Alphabetique) — le moteur livré ;
//  - « naïf »   : la chaîne alphabétique SEULE — le statu quo sans design
//                 (la baseline de première signature : le design 3c doit la
//                 battre de ≥ 5 points top-1/MRR pour valider ADR 0113).
//
// Métriques (corpus [CorpusQualiteCompletion], positions étiquetées) :
//  - recall  : fraction des positions dont TOUS les libellés attendus
//              figurent dans la liste rendue ;
//  - top-1   : fraction des positions dont le PREMIER item est le gagnant
//              désigné ;
//  - MRR     : moyenne de l'inverse du rang du gagnant désigné ;
//  - p95     : latence de complétion livrée (ouverture + arrangement, 5
//              passes mesurées après 2 passes d'échauffement — R2 bruit de
//              mesure : la borne comparative intègre l'incertitude) ;
//  - sauts   : contrat « zéro saut de liste » — sur la succession de
//              frappe (même clé de gel, préfixe s'affinant), une tête
//              gelée qui survit doit garder SON rang exact.
//
// Le corpus est DÉTERMINISTE (stdlib du runtime seule, projet corpus sur
// disque) : recall/top-1/MRR sont reproductibles au bit près — tolérance
// de comparaison NULLE ; seule la latence porte une tolérance documentée.
// La Passe de STABILITÉ SOUS GEL re-mesure la chaîne livrée une deuxième
// fois sur la MÊME session (gels constitués) : un rang qui bouge entre les
// deux passes dénonce une CONTAMINATION de gel entre positions (clés
// d'ancre partagées) — c'est un bug de corpus ou de moteur, jamais une
// mesure.
package jo.codeide.lsp.kotlin.bench

import java.nio.file.Files
import java.time.LocalDate
import jo.codeide.lsp.kotlin.api.ChainRankingKotlin
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.ScorerAlphabetiqueKotlin
import jo.codeide.lsp.kotlin.session.KotlinLanguageEngineCore
import jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments
import kotlin.io.path.writeText

/** Les métriques d'un arrangement sur le corpus. */
class Measures(
    val recall: Double,
    val top1: Double,
    val mrr: Double,
)

/** Entrée de diagnostic d'une position (imprimée pour chaque run). */
private data class LinePosition(
    val name: String,
    val kind: KindContextKotlin,
    val kindAttendu: KindContextKotlin,
    val manquants: List<String>,
    val rankGagnant: Int,
    val first: String,
)

fun main(args: Array<String>) {
    val resigner = "--resigner" in args
    val pathBaseline = System.getProperty("banc.baseline")
        ?: "../bancs/baselines/completion-kotlin.json"
    val failures = mutableListOf<String>()

    // --- Montage du projet corpus : Widget/Outil sur DISQUE (racines
    // sources réelles — résolus par le scan, comme une vraie frappe), la
    // stdlib du runtime comme UNIQUE entrée de bibliothèque (ancre de
    // classe : la chaîne d'outils épingle la version). ---
    val directory = Files.createTempDirectory("banc-qualite-kotlin")
    val root = Files.createDirectories(directory.resolve("src"))
    root.resolve("Widget.kt").writeText(CorpusQualityCompletion.SOURCE_WIDGET)
    val jarStdlib = java.io.File(
        kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
            .codeSource.location.toURI(),
    )
    val classpath = ClasspathKotlin(
        entries = listOf(
            EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib.path, "banc:0:${jarStdlib.name}"),
        ),
        rootsSources = listOf(root.toAbsolutePath().toString()),
    )

    /** Monte une session chaude : moteur nourricier (passe + publication), session branchée, guichet attendu par sondage borné, scan des racines RAFRAÎCHI (miroir du monteur de la fiche 045 — le chemin de production D6). */
    fun sessionPrete(chain: ChainRankingKotlin?): SessionLanguageKotlinDocuments {
        val engine = if (chain == null) {
            KotlinLanguageEngineCore()
        } else {
            KotlinLanguageEngineCore(chainCompletion = chain)
        }
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        val limit = System.currentTimeMillis() + 120_000
        while (session.indexSiPret() == null) {
            if (System.currentTimeMillis() > limit) {
                println("== ÉCHEC : la passe du moteur n'a pas publié (guichet toujours muet après 120 s)")
                kotlin.system.exitProcess(2)
            }
            Thread.sleep(10)
        }
        session.refreshSources()
        return session
    }

    // --- Passage de mesure (chaque moteur sur le MÊME corpus ; UNE session
    // par arrangement — les gels y vivent, comme une vraie séance) ---
    fun mesurer(session: SessionLanguageKotlinDocuments, label: String): Pair<Measures, List<LinePosition>> {
        val lines = mutableListOf<LinePosition>()
        var callbacks = 0
        var premiers = 0
        var sumMrr = 0.0
        for (position in CorpusQualityCompletion.positions) {
            val marked = position.source.indexOf('¦')
            val text = position.source.replace("¦", "")
            session.open(position.uri, text)
            val response = session.completionArrangee(position.uri, marked)
            val labels = response.proposals.map { it.label }
            val manquants = position.attendus.filter { it !in labels }
            if (manquants.isEmpty()) callbacks++
            val rank = labels.indexOf(position.gagnant)
            if (rank == 0) premiers++
            if (rank >= 0) sumMrr += 1.0 / (rank + 1)
            lines.add(
                LinePosition(
                    position.name,
                    response.kind,
                    position.kindAttendu,
                    manquants,
                    rank,
                    labels.firstOrNull() ?: "∅",
                ),
            )
        }
        val total = CorpusQualityCompletion.positions.size
        val measures = Measures(callbacks.toDouble() / total, premiers.toDouble() / total, sumMrr / total)
        println(
            "== arrangement « $label » : recall=%.3f top1=%.3f mrr=%.3f".format(
                measures.recall,
                measures.top1,
                measures.mrr,
            ),
        )
        for (line in lines) {
            val alerte = if (line.manquants.isNotEmpty() || line.rankGagnant != 0 || line.kind != line.kindAttendu) " ←" else ""
            println(
                "  %-26s genre=%-20s (attendu %-20s) gagnant rang=%-3d premier=%s%s".format(
                    line.name,
                    line.kind,
                    line.kindAttendu,
                    line.rankGagnant,
                    line.first,
                    alerte,
                ),
            )
        }
        return measures to lines
    }

    val sessionLivree = sessionPrete(null)
    val (livree, linesLivree) = mesurer(sessionLivree, "livree")
    val sessionNaive = sessionPrete(ChainRankingKotlin(listOf(ScorerAlphabetiqueKotlin())))
    val (naif, _) = mesurer(sessionNaive, "naïf")

    // --- Contrôle de santé 1 : le verdict de genre est DÉTERMINISTE ---
    for (line in linesLivree) {
        if (line.kind != line.kindAttendu) {
            failures.add("verdict non déterministe sur ${line.name} : ${line.kind} ≠ ${line.kindAttendu} attendu")
        }
    }

    // --- Contrôle de santé 2 : STABILITÉ SOUS GEL — la chaîne livrée
    // re-mesurée sur la MÊME session (gels constitués par la première
    // passe) doit rendre des rangs IDENTIQUES : un rang qui bouge dénonce
    // une contamination de gel entre positions (clés d'ancre partagées —
    // le corpus les tient distinctes par construction). ---
    val (_, linesSecond) = mesurer(sessionLivree, "livree (stabilité sous gel)")
    for ((first, second) in linesLivree.zip(linesSecond)) {
        if (first.rankGagnant != second.rankGagnant || first.kind != second.kind) {
            failures.add(
                "contamination de gel sur ${first.name} : rang ${first.rankGagnant} → ${second.rankGagnant} " +
                    "entre la passe à froid et la passe sous gel",
            )
        }
    }

    // --- Latence p95 (livrée, 2 passes d'échauffement + 5 passes mesurées ;
    // la MESURE couvre l'ouverture du document ET l'arrangement — le coût
    // d'une frappe complète) ---
    repeat(2) { chauffe ->
        for (position in CorpusQualityCompletion.positions) {
            val marked = position.source.indexOf('¦')
            sessionLivree.open(position.uri, position.source.replace("¦", ""))
            sessionLivree.completionArrangee(position.uri, marked)
        }
        if (chauffe == 1) {
            // la succession de frappe est JOUÉE pendant l'échauffement : le
            // gel se constitue, l'état est celui d'une vraie session.
            for (source in CorpusQualityCompletion.successionFrappe) {
                val marked = source.indexOf('¦')
                sessionLivree.open(CorpusQualityCompletion.URI_SUCCESSION, source.replace("¦", ""))
                sessionLivree.completionArrangee(CorpusQualityCompletion.URI_SUCCESSION, marked)
            }
        }
    }
    val echantillons = mutableListOf<Long>()
    repeat(5) {
        for (position in CorpusQualityCompletion.positions) {
            val marked = position.source.indexOf('¦')
            val text = position.source.replace("¦", "")
            val start = System.nanoTime()
            sessionLivree.open(position.uri, text)
            sessionLivree.completionArrangee(position.uri, marked)
            echantillons.add((System.nanoTime() - start) / 1_000)
        }
    }
    val sorted = echantillons.sorted()
    val p95Us = sorted[((0.95 * sorted.size).toInt()).coerceAtMost(sorted.size - 1)]
    val p95Ms = p95Us / 1000.0
    println(
        "== latence livrée : p95=%.2f ms (min=%.2f, max=%.2f, %d échantillons)".format(
            p95Ms,
            sorted.first() / 1000.0,
            sorted.last() / 1000.0,
            sorted.size,
        ),
    )

    // --- Contrat « zéro saut de liste » : une tête gelée qui SURVIT à
    // l'affinement du préfixe ne peut ni être DÉPASSÉE par un nouveau venu,
    // ni descendre — elle peut seulement MONTER par disparition des items
    // au-dessus d'elle. Un saut = un rang qui AUGMENTE. ---
    var jumps = 0
    var headPrevious: List<String> = emptyList()
    for (source in CorpusQualityCompletion.successionFrappe) {
        val marked = source.indexOf('¦')
        sessionLivree.open(CorpusQualityCompletion.URI_SUCCESSION, source.replace("¦", ""))
        val response = sessionLivree.completionArrangee(CorpusQualityCompletion.URI_SUCCESSION, marked)
        val labels = response.proposals.map { it.label }
        val head = labels.take(jo.codeide.lsp.kotlin.api.ArrangementListKotlin.FROZEN_MAX)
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

    // --- Preuve de valeur du design 3c (vs la baseline naïve) ---
    if (livree.recall < naif.recall) {
        failures.add("recall livrée (%.3f) < naïf (%.3f)".format(livree.recall, naif.recall))
    }
    if (livree.top1 < naif.top1 + 0.05) {
        failures.add(
            "top-1 livrée (%.3f) < naïf + 5 pts (%.3f) — ADR 0113 non validé".format(livree.top1, naif.top1 + 0.05),
        )
    }
    if (livree.mrr < naif.mrr + 0.05) {
        failures.add(
            "MRR livrée (%.3f) < naïf + 5 pts (%.3f) — ADR 0113 non validé".format(livree.mrr, naif.mrr + 0.05),
        )
    }
    if (jumps != 0) failures.add("$jumps saut(s) de liste — contrat gel cassé")
    if (p95Ms > THRESHOLD_P95_MS_ABSOLU) {
        failures.add("p95 %.2f ms > borne absolue %.2f ms".format(p95Ms, THRESHOLD_P95_MS_ABSOLU))
    }

    // --- Comparaison à la baseline signée (régression = échec CI) ---
    val baseline = lireBaseline(pathBaseline)
    if (baseline == null) {
        println("== baseline absente ($pathBaseline) : première signature")
        if (!resigner) failures.add("baseline absente — signer par PR dédiée : ./gradlew :kotlin:benchQualite -Presigner")
    } else {
        val baseLivree = baseline.getValue("livree")
        // La baseline écrite est ARRONDIE à 3 décimales (« %.3f ») : la
        // métrique EXACTE ne « régresse » jamais contre son propre arrondi —
        // la tolérance d'un demi-arrondi (5e-4) garde la comparaison honnête
        // (une vraie régression — au moins une position perdue = 6,3 pts —
        // la dépasse toujours de loin).
        val toleranceArrondi = 5e-4
        if (livree.recall < baseLivree.getValue("recall") - toleranceArrondi) {
            failures.add("recall régressé : %.3f < baseline %.3f".format(livree.recall, baseLivree.getValue("recall")))
        }
        if (livree.top1 < baseLivree.getValue("top1") - toleranceArrondi) {
            failures.add("top-1 régressé : %.3f < baseline %.3f".format(livree.top1, baseLivree.getValue("top1")))
        }
        if (livree.mrr < baseLivree.getValue("mrr") - toleranceArrondi) {
            failures.add("MRR régressé : %.3f < baseline %.3f".format(livree.mrr, baseLivree.getValue("mrr")))
        }
        val p95Base = baseLivree.getValue("p95_ms")
        val bound = maxOf(THRESHOLD_P95_MS_ABSOLU, p95Base * 1.5)
        if (p95Ms > bound) {
            failures.add(
                "p95 régressé : %.2f ms > borne %.2f ms (baseline %.2f × 1,5)".format(p95Ms, bound, p95Base),
            )
        }
    }

    if (resigner) {
        writeBaseline(pathBaseline, livree, naif, p95Ms)
        println("== baseline SIGNÉE : $pathBaseline (commit = signature, re-baseline par PR dédiée)")
    }

    sessionLivree.close()
    sessionNaive.close()

    if (failures.isNotEmpty()) {
        println("== ÉCHEC DU BANC DE QUALITÉ (${failures.size}) :")
        failures.forEach { println("  ✗ $it") }
        kotlin.system.exitProcess(1)
    }
    println("== BANC DE QUALITÉ KOTLIN VERT (corpus ${CorpusQualityCompletion.positions.size} positions)")
}

/**
 * Borne absolue de latence p95 par frappe (R2 : large, documentée — la
 * cible appareil < 100 ms de la synthèse §4 garde la JVM comme LIMITE
 * BASSE ; 50 ms est le miroir exact de la borne du banc Java).
 */
private const val THRESHOLD_P95_MS_ABSOLU = 50.0

/** Écrit la baseline JSON (une métrique par ligne — diff lisible en PR). */
private fun writeBaseline(path: String, livree: Measures, naif: Measures, p95Ms: Double) {
    val file = java.nio.file.Path.of(path)
    Files.createDirectories(file.parent)
    val contenu = """
        {
          "note": "Baseline du banc de qualité de complétion KOTLIN (étage 3 — ADR 0119 option 1 / ADR 0113, miroir ADR 0016 Java — signée par le commit qui la porte ; re-baseline par PR dédiée uniquement). 'naif' = chaîne alphabétique seule (statu quo sans design 3c) ; 'livree' = chaîne standard (correspondance graduée → nature par contexte → liftShorter → alphabétique). Le régime membre ne filtre pas par préfixe côté serveur (frontière RPC ADR 0118) : la naïve y rend l'espace entier en ordre alphabétique. Tolérance latence : p95 ≤ max(50 ms, baseline × 1,5).",
          "corpus": "completion-kotlin v1 (${CorpusQualityCompletion.positions.size} positions)",
          "signee": "${LocalDate.now()}",
          "livree": {
            "recall": ${"%.3f".format(livree.recall)},
            "top1": ${"%.3f".format(livree.top1)},
            "mrr": ${"%.3f".format(livree.mrr)},
            "p95_ms": ${"%.2f".format(p95Ms)}
          },
          "naif": {
            "recall": ${"%.3f".format(naif.recall)},
            "top1": ${"%.3f".format(naif.top1)},
            "mrr": ${"%.3f".format(naif.mrr)}
          }
        }
    """.trimIndent()
    file.toFile().writeText(contenu + "\n")
}

/**
 * Lit la baseline JSON (schéma plat à deux niveaux — analyseur minimal
 * dédié, sans dépendance ; miroir du lecteur du banc Java).
 *
 * @return la map « section → (métrique → valeur) », ou null si absente.
 */
private fun lireBaseline(path: String): Map<String, Map<String, Double>>? {
    val file = java.nio.file.Path.of(path)
    if (!Files.isRegularFile(file)) return null
    val text = file.toFile().readText()
    val results = mutableMapOf<String, MutableMap<String, Double>>()
    var section: String? = null
    for (lineBrute in text.lines()) {
        val line = lineBrute.trim()
        when {
            line.startsWith("\"livree\"") || line.startsWith("\"naif\"") ->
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
