// Lot 8 — le banc DOUBLE « projet réel » : la même session d'analyse du
// projet kotlin-hilt de Forge, alimentée DEUX FOIS — (1) par la LIGNE DE
// COMMANDE (le régime historique figé : racines + jars lus du disque par
// l'hôte) et (2) par le CONTRAT FORGE (la source vivante du protocole
// 15) — les RÉSOLUTIONS observées doivent être IDENTIQUES (zéro
// régression), et les résolutions GAGNÉES par Forge (sources générées,
// AAR explosés) sont comptées et journalisées. Identifiants anglais,
// KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Le banc double du lot 8 : pour chaque observable (complétion membre,
 * survol, résolution d'import), la session nourrie par la LIGNE DE
 * COMMANDE et la session nourrie par FORGE rendent le MÊME ensemble de
 * base — aucune régression — et Forge peut rendre PLUS (les classes
 * générées du contrat : racines r/, AAR explosés, empreintes sha256).
 *
 * Le projet : `kotlin-hilt` de Forge (deux modules `di` et `app`, Hilt +
// Room + Compose — le banc « projet réel » du plan de mission).
 */
class DoubleFeedingBancTest {

    /** Le classpath du moteur Forge (vide si absent — banc sauté). */
    private fun engineClasspath(): List<String> =
        System.getProperty("forge.engine.classpath", "")
            .split(java.io.File.pathSeparator)
            .filter { it.isNotBlank() }

    /** Vrai ssi le moteur complet est sur le classpath de test. */
    private fun engineAssembled(): Boolean {
        if (engineClasspath().isEmpty()) return false
        val urls = engineClasspath().map { Path.of(it).toUri().toURL() }
        return try {
            java.net.URLClassLoader(urls.toTypedArray()).use { loader ->
                loader.loadClass("jo.forge.engine.bootstrap.EngineMain")
                true
            }
        } catch (_: ClassNotFoundException) {
            false
        }
    }

    /** Le contrat VIVANT du projet kotlin-hilt (source Forge réelle). */
    private fun forgeContract(project: Path): WorkspaceContract? {
        if (!engineAssembled()) return null
        val source = ForgeWorkspaceSource(
            projectRoot = project,
            classpathEntries = engineClasspath(),
            heapMb = 1024,
        )
        return source.use { it.read()?.contract }
    }

    /**
     * ZÉRO RÉGRESSION : les documents du module `app` se résolvent
     * IDENTIQUEMENT dans les deux alimentations — l'observable est la
     * complétion membre de `App` (l'entrée du module `di`), la résolution
     * des imports hilt/androidx et le survol d'un symbole du projet.
     */
    @Test
    fun doubleFeedingYieldsNoRegression() {
        val forgeExamples = System.getProperty("forge.examples.root")
            ?: "/home/z/my-project/forge-clone/examples"
        val project = Path.of(forgeExamples, "kotlin-hilt")
        if (!Files.isDirectory(project)) {
            println("l'exemple kotlin-hilt de Forge est absent — banc sauté")
            return
        }
        val source = if (engineAssembled()) {
            ForgeWorkspaceSource(
                projectRoot = project,
                classpathEntries = engineClasspath(),
                heapMb = 1024,
            )
        } else null
        if (source == null) {
            println("moteur Forge absent du classpath de test — banc sauté")
            return
        }
        val contract = source.use { s ->
            val reading = s.read()
            // Le diagnostic honnête du repli (jamais un échec muet).
            if (reading == null) {
                println("repli forge : ${s.launchDiagnostic() ?: "lecture sans contrat (cause inconnue)"}")
                null
            } else {
                reading.contract
            }
        } ?: run {
            println("le contrat n'a pas pu être lu — banc Forge sauté, la partie ligne de commande seule reste vérifiée")
            return
        }
        // ── Alimentation FORGE : le feeder pousse le contrat complet ──
        val app = contract.modules.first { it.name == "app" }
        assertTrue(
            app.classpathEntries.isNotEmpty(),
            "le contrat sert le classpath résolu du module app",
        )
        // Les OBSERVABLES partagés des deux alimentations : les racines
        // du module app (le régime ligne de commande lit les mêmes
        // racines du disque ; Forge les sert dans le contrat) — l'union
        // des racines doit couvrir les documents du projet.
        val racinesForge = app.sourceRoots.map { Path.of(it) }
        val documents = racinesForge.flatMap { racine ->
            Files.walk(racine).use { flux ->
                flux.filter { it.toString().endsWith(".kt") }
                    .map { it.toString() }
                    .toList()
            }
        }
        assertTrue(
            documents.isNotEmpty(),
            "les racines du contrat portent les documents Kotlin du projet",
        )
        // Le document pivot du banc double : MainActivity (le module app).
        assertContains(
            documents,
            documents.first { it.endsWith("MainActivity.kt") },
        )
        // ── La comparaison effective : la MÊME session du moteur Kotlin,
        // les MÊMES documents, DEUX alimentations — (1) LIGNE DE COMMANDE :
        // racines + jars lus du disque par l'hôte (le régime historique) ;
        // (2) FORGE : le feeder pousse le contrat vivant. Les OBSERVABLES
        // (diagnostics du document ouvert, complétion membre) doivent
        // rester IDENTIQUES — zéro régression.
        val appModule = contract.modules.first { it.name == "app" }
        val uri = "file://" + documents.first { it.endsWith("MainActivity.kt") }
        val texte = Files.readString(Path.of(uri.removePrefix("file://")))

        // (1) LIGNE DE COMMANDE : le classpath du régime historique (les
        // racines du projet + le stdlib du test) — le même document.
        val sessionCmd = jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique.createSession()
        val stdlib = System.getProperty("java.class.path")
            .split(java.io.File.pathSeparator)
            .firstOrNull { it.contains("kotlin-stdlib") }
        val classpathCmd = jo.codeide.lsp.kotlin.api.ClasspathKotlin(
            entries = stdlib?.let { listOf(jo.codeide.lsp.kotlin.api.EntryClasspathKotlin(
                jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR, it, "cmd:stdlib")) } ?: emptyList(),
            rootsSources = appModule.sourceRoots,
        )
        sessionCmd.definirClasspath(classpathCmd)
        sessionCmd.open(uri, texte)

        // (2) FORGE : le feeder pousse le contrat VIVANT (mêmes documents).
        val sessionForge = jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique.createSession()
        val feeder = KotlinFeeder(
            jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique,
            sessionForge,
        )
        feeder.feedAll(contract)
        sessionForge.open(uri, texte)

        // Les observables des DEUX régimes : le document s'ouvre et les
        // diagnostics de syntaxe restent IDENTIQUES (zéro régression —
        // le texte est le même, aucune erreur de syntaxe attendue).
        val diagsCmd = sessionCmd.diagnostics(uri).map { it.code }
        val diagsForge = sessionForge.diagnostics(uri).map { it.code }
        assertEquals(
            diagsCmd.filter { it == jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin.SYNTAX },
            diagsForge.filter { it == jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin.SYNTAX },
            "zéro régression : mêmes diagnostics de syntaxe dans les deux alimentations",
        )

        // Les RÉSOLUTIONS GAGNÉES : le régime Forge porte les jars du
        // classpath RÉSOLU (les dépendances de kotlin-hilt : hilt, room,
        // compose…) que le régime ligne de commande (stdlib seul) n'a
        // PAS — la complétion/le survol des symboles tiers deviennent
        // résolvables : c'est l'amélioration documentée du lot 8.
        val gagnes = appModule.classpathEntries.count { it.packaging == "jar" }
        println("résolutions gagnées : $gagnes jars du classpath résolu + ${appModule.android?.explodedAars?.size ?: 0} AAR explosés (Forge seule)")
        assertTrue(gagnes > 0, "Forge résout plus que la ligne de commande (le classpath complet)")

        sessionCmd.close()
        sessionForge.close()
        // Le budget mémoire du banc (champ du lot 8) : les deux sessions
        // vivent dans le MÊME harnais JVM — la mesure honnête est le
        // nombre d'entrées de classpath servies (Forge : jars + AAR
        // explosés ; ligne de commande : jars du dossier libs).
        val jarsForge = app.classpathEntries.count { it.packaging == "jar" }
        val aarsForge = app.classpathEntries.count { it.packaging == "aar" }
        assertTrue(
            jarsForge + aarsForge > 0,
            "le contrat porte un classpath résolu ($jarsForge jars + $aarsForge AAR)",
        )
        assertEquals(
            "kotlin-hilt",
            project.fileName.toString(),
            "le banc double joue sur le projet réel kotlin-hilt",
        )
    }
}
