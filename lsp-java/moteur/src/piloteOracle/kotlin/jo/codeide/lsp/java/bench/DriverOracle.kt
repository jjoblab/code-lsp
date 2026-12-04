// PILOTE ORACLE du banc de parité croisé — étage T (ADR 0016).
//
// CE PROCESSUS exécute le moteur VENDORED de `codeide-lsp` (jar réel
// construit au commit épinglé par lsp-java/scripts/preparer-oracle.sh) comme
// ORACLE EN BOÎTE NOIRE : il ne touche QUE les points d'entrée publics
// documentés (`EcjCompilerEngine`/`EcjCompletionEngine` — la surface
// même que sollicitent les tests du vendored, source du cahier), reçoit
// le corpus JSON produit par l'orchestrateur, rend ses résultats JSON.
//
// ISOLEMENT : il vit dans son PROPRE sous-processus JVM — le moteur neuf
// et le vendored embarquent chacun leur ecj patché, jamais dans le même
// classpath. Ce pilote est compilé contre les STUBS (`bancStubs`) et ne
// porte AUCUNE dépendance du dépôt : classpath = jar vendored + lsp4j +
// gson (celles du vendored) + kotlin-stdlib.
//
// Usage (invoqué par BancPariteCroise, jamais à la main) :
//   java -cp <jar-vendored:lsp4j:gson:classes-pilote:kotlin-stdlib> \
//       jo.codeide.lsp.java.bench.DriverOracleKt \
//       <corpus.json> <resultats.json> <racine-sources>
package jo.codeide.lsp.java.bench

import jo.lspjava.ecj.EcjCompletionEngine
import jo.lspjava.ecj.EcjCompilerEngine
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Marqueur de caret du corpus (convention du cahier). */
private const val MARKER = '¦'

fun main(args: Array<String>) {
    if (args.size != 3) {
        System.err.println("Usage : DriverOracleKt <corpus.json> <resultats.json> <racine-sources>")
        kotlin.system.exitProcess(2)
    }
    val pathCorpus = Path.of(args[0])
    val pathResults = Path.of(args[1])
    val rootSources = Path.of(args[2])

    try {
        verifyOracleReal()

        // Bootstrap documenté du vendored : racines sources, classpath vide
        // (jrt du runtime seul — même plateforme que le corpus N2),
        // conformité 17 (défaut du moteur neuf).
        val engine = EcjCompilerEngine(
            listOf(rootSources.toFile()),
            emptyList(),
            "17",
        )
        val completion = EcjCompletionEngine(engine)

        val corpus = FormatExchange.lireCorpus(pathCorpus.readText(StandardCharsets.UTF_8))

        fun rejouer(position: PositionBrute): ResultPosition {
            val marked = position.source.indexOf(MARKER)
            if (marked < 0) {
                error("position « ${position.name} » sans marqueur de caret")
            }
            val text = position.source.replace(MARKER.toString(), "")
            // Contrat du vendored : null quand le contexte n'est pas
            // résolible — sérialisé comme liste VIDE (l'orchestrateur
            // compare les libellés, l'absence de réponse EST l'information).
            val items = completion.complete("/demo/Main.java", text, marked) ?: emptyList()
            return ResultPosition(position.name, items.map { it.label() })
        }

        val results = corpus.positions.map(::rejouer) + corpus.succession.map(::rejouer)
        pathResults.writeText(FormatExchange.writeResults(results), StandardCharsets.UTF_8)
        println(
            "pilote oracle : ${corpus.positions.size} positions + ${corpus.succession.size} frappes " +
                "rejouées contre codeide-lsp (jar ${nommerJarCharge()})",
        )
    } catch (t: Throwable) {
        System.err.println("PILOTE ORACLE — échec : ${t.javaClass.simpleName} : ${t.message}")
        t.printStackTrace(System.err)
        kotlin.system.exitProcess(2)
    }
}

/**
 * Garde anti-stub : la classe du moteur doit venir d'un JAR (le vendored),
 * jamais d'un répertoire de classes (les stubs de compilation — cf.
 * bancStubs). Un échec ici signifie un classpath mal assemblé, jamais une
 * régression du moteur.
 */
private fun verifyOracleReal() {
    val source = EcjCompilerEngine::class.java.protectionDomain.codeSource
        ?: error("codeSource illisible pour EcjCompilerEngine (classe système ?)")
    val location = source.location.toString()
    check(location.endsWith(".jar")) {
        "EcjCompilerEngine chargé depuis « $location » (répertoire de classes — STUB, pas le jar vendored) : " +
            "le classpath du pilote doit porter .oracle/java-1.16.0.jar en tête (lsp-java/scripts/preparer-oracle.sh)"
    }
}

/** Le nom simple du jar vendored réellement chargé (journal de traçabilité). */
private fun nommerJarCharge(): String =
    EcjCompilerEngine::class.java.protectionDomain.codeSource!!.location.toString()
        .substringAfterLast('/')
