package jo.codeide.lsp.java

import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.completion.ServiceCompletion
import jo.codeide.lsp.java.concurrency.EpochRemoved
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.internal.PontEcj
import jo.codeide.lsp.java.navigation.IndexWordsSources
import jo.codeide.lsp.java.navigation.ServiceUsages
import jo.codeide.lsp.java.protocol.ClientEspion
import jo.codeide.lsp.java.protocol.JavaLanguageServer
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.TextDocumentItem
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Vague V-F1 — DOUBLE-TAMPON et ÉPOQUES de l'environnement de compilation
 * (ADR 0029 phase 1, écarts G-030/H2) : l'extension aux ENVIRONNEMENTS du
 * design copy-on-write des documents (N8).
 *
 * Invariants éprouvés (critères de sortie de la vague, plan 04) :
 *  - **0 figage** : pendant la reconstruction du moteur neuf (réchauffement
 *    ARTIFICIELLEMENT BLOQUÉ — le banc tient le fil de reconstruction), les
 *    requêtes continuent d'être servies par l'ancien moteur SANS attendre —
 *    la rafale ENTIÈRE se solde avant la libération du réchauffeur ;
 *  - **0 réponse périmée** : une requête COUPÉE par le swap (départ sur
 *    l'ancienne époque, retour après le swap) est REJOUÉE sur l'époque
 *    courante — le résultat livré vient du moteur NEUF ; après le swap,
 *    chaque réponse reflète le classpath de l'époque vivante ;
 *  - **annulation fine de base** : les points de contrôle coupent la
 *    collecte de complétion (l'exception TRAVERSE la frontière « jamais
 *    null » du service) et le balayage d'usages (coupe ENTRE deux fichiers,
 *    déterministe par résolveur intercepté) ;
 *  - **syncs rapides successives** : seules les reconstructions NON
 *    dépassées swappent (une notification d'époque par swap effectif) ;
 *  - **repli documenté** : la surcharge par instance rétablit le
 *    comportement d'avant V-F1 (dispose immédiat, zéro reconstruction) ;
 *  - **serveur** : au swap d'époque, les documents OUVERTS sont republiés
 *    sur l'époque neuve (les faux « cannot be resolved » s'effacent SANS
 *    attendre la frappe suivante).
 */
class DoubleBufferTest {

    /** Le source du banc : une classe Y du NOUVEAU classpath (invisible à l'ancienne époque). */
    private val sourceWithY = """
        package demo;
        public class Main {
            public void go() {
                Y y = new Y();
            }
        }
    """.trimIndent()

    private fun directory(name: String): Path = Files.createTempDirectory("vf1-$name")

    /** Racine ne contenant QUE X (l'époque ancienne). */
    private fun srcBefore(): Path = directory("avant").also {
        val demo = Files.createDirectories(it.resolve("demo"))
        demo.resolve("X.java").writeText("package demo;\npublic class X { }\n")
    }

    /** Racine contenant X ET Y (l'époque neuve). */
    private fun srcAfter(): Path = directory("apres").also {
        val demo = Files.createDirectories(it.resolve("demo"))
        demo.resolve("X.java").writeText("package demo;\npublic class X { }\n")
        demo.resolve("Y.java").writeText("package demo;\npublic class Y { }\n")
    }

    /** Le nombre d'erreurs « cannot be resolved » d'un diagnose (via le moteur donné). */
    private fun errorsOf(engine: JavaEngine, path: String): Int =
        engine.diagnose(path, sourceWithY).count { it.severity == Severity.ERROR }

    // ------------------------------------------------------------------ //
    // 0 figage — la rafale se solde PENDANT la reconstruction bloquée
    // ------------------------------------------------------------------ //

    @Test
    fun zeroFreezingTheBurstServesPendantTheReconstructionBloquee() {
        val environment = CompilationEnvironment()
        // TOUT document de ce banc vit dans le module « :app » (le routage
        // du protocole frais passe par le routeur — fiche 047).
        environment.routerFileModule = { _: String -> ":app" }
        environment.replaceContextModule(":app", listOf(srcBefore()))
        val path = "/demo/Main.java"
        val moteur1 = environment.engine(":app")
        // Chauffe de l'ancien : mémo de diagnose rempli (frappe nominale).
        assertTrue(errorsOf(moteur1, path) >= 1, "l'ancienne époque ne connaît pas Y : ≥ 1 erreur")

        // Réchauffeur BLOQUÉ : le fil de reconstruction tient la fenêtre
        // ouverte (l'appareil y paie 11–12 s — ici un loquet, pas un sommeil).
        val release = CountDownLatch(1)
        environment.preheater = { release.await(10, TimeUnit.SECONDS) }

        val servies = AtomicInteger(0)
        val latencies = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val burst = Thread {
            repeat(8) {
                val start = System.nanoTime()
                val errors = environment.computeFresh(path) { it.diagnose(path, sourceWithY) }
                    .count { d -> d.severity == Severity.ERROR }
                latencies.add((System.nanoTime() - start) / 1_000_000)
                if (errors >= 1) servies.incrementAndGet() // ancienne époque : honnête
            }
        }
        burst.start()

        // La sync : remplacement effectif — la reconstruction démarre et BLOQUE.
        environment.replaceContextModule(":app", listOf(srcAfter()))
        assertTrue(environment.reconstructionsEnCours() >= 1, "une reconstruction est en cours (bloquée)")

        // LA PREUVE du « 0 figage » : la rafale ENTIERE se solde alors que
        // le réchauffeur tient encore le fil — aucune requête n'attend le neuf.
        burst.join(10_000)
        assertTrue(!burst.isAlive, "la rafale ne doit JAMAIS attendre la reconstruction")
        assertEquals(8, latencies.size, "les 8 requêtes ont toutes été servies")
        assertTrue(servies.get() >= 1, "les réponses de la fenêtre viennent de l'ancienne époque (légitime : ≥ 1 erreur)")
        // Bornes généreuses (CI partagée) : le figage d'avant V-F1 se
        // manifesterait par un join qui EXPIRE, pas par quelques ms.
        assertTrue(latencies.max() < 5_000, "aucune requête ne s'est figée (max ${latencies.max()} ms)")

        // Libération : le swap a lieu, l'époque neuve sert Y sans erreur.
        release.countDown()
        assertTrue(environment.attendreReconstructions(), "la reconstruction draine")
        val moteur2 = environment.engine(":app")
        assertNotSame(moteur1, moteur2, "le moteur neuf est en place")
        assertEquals(0, errorsOf(moteur2, path), "l'époque neuve connaît Y : 0 erreur")
    }

    // ------------------------------------------------------------------ //
    // 0 réponse périmée — le rejeu des requêtes coupées par le swap
    // ------------------------------------------------------------------ //

    @Test
    fun zeroResponsePerimeeTheRequestCoupeeIsRejoueeOnLEpochNeuve() {
        val environment = CompilationEnvironment()
        environment.routerFileModule = { _: String -> ":app" }
        environment.replaceContextModule(":app", listOf(srcBefore()))
        val path = "/demo/Main.java"
        val moteur1 = environment.engine(":app")
        assertTrue(errorsOf(moteur1, path) >= 1, "chauffe de l'ancienne époque")

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val enginesVus = java.util.Collections.synchronizedList(mutableListOf<JavaEngine>())

        val executeur = Executors.newSingleThreadExecutor()
        val future = executeur.submit<Int> {
            environment.computeFresh(path) { engine ->
                enginesVus.add(engine)
                if (enginesVus.size == 1) {
                    // La requête COUPÉE : partie sur l'époque ancienne, elle
                    // s'attarde PENDANT la sync (une vraie frappe en vol).
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                errorsOf(engine, path)
            }
        }

        started.await(10, TimeUnit.SECONDS)
        // La sync se joue PENDANT la requête : époque ancienne capturée,
        // swap effectif avant le retour du calcul.
        environment.replaceContextModule(":app", listOf(srcAfter()))
        assertTrue(environment.attendreReconstructions(), "le swap est effectif avant le retour")
        val moteur2 = environment.engine(":app")
        assertNotSame(moteur1, moteur2)

        release.countDown()
        val errorsLivrees = future.get(10, TimeUnit.SECONDS)
        executeur.shutdown()

        // Le calcul ancien s'est SOLDE (1 erreur sur l'époque révolue) mais
        // n'a PAS été livré : le protocole l'a REJOUÉ sur l'époque courante.
        assertEquals(0, errorsLivrees, "la réponse livrée vient de l'époque NEUVE (0 erreur)")
        assertEquals(listOf(moteur1, moteur2), enginesVus, "exactement deux passes : l'ancienne (coupée), la neuve (livrée)")
    }

    @Test
    fun afterTheSwapTouteRequestRefleteLEpochVivante() {
        val environment = CompilationEnvironment()
        environment.routerFileModule = { _: String -> ":app" }
        environment.replaceContextModule(":app", listOf(srcBefore()))
        val path = "/demo/Main.java"
        assertTrue(errorsOf(environment.engine(":app"), path) >= 1)

        environment.replaceContextModule(":app", listOf(srcAfter()))
        assertTrue(environment.attendreReconstructions(), "la reconstruction draine")

        // Trois requêtes CONSÉCUTIVES par le protocole frais : toutes neuves.
        repeat(3) {
            val errors = environment.computeFresh(path) { it.diagnose(path, sourceWithY) }
                .count { d -> d.severity == Severity.ERROR }
            assertEquals(0, errors, "chaque réponse d'après le swap reflète le classpath neuf")
        }
    }

    // ------------------------------------------------------------------ //
    // Annulation fine — complétion : la coupure TRAVERSE la frontière
    // ------------------------------------------------------------------ //

    @Test
    fun theCutFineTraverseTheBoundaryOfTheCompletion() {
        val environment = EnvironmentNames(emptyList(), emptyList(), null)
        val pont = PontEcj(environment, "17")
        val source = "package demo;\npublic class M {\n    void go() {\n        Str\n    }\n}\n"
        val offset = source.indexOf("Str") + 3

        // Moteur RETIRÉ (estCoupe toujours vrai) : la collecte est coupée au
        // premier point de contrôle (types visibles / java.lang) et
        // l'exception TRAVERSE le repli « liste vide honnête » de la fiche
        // 035 — l'avaler livrerait une complétion VIDE, pire qu'un rejeu.
        val serviceCut = ServiceCompletion(
            pontProvider = { pont },
            environmentProvider = { environment },
            treeOriginal = { _, _ -> null },
            isCut = { true },
        )
        assertFailsWith<EpochRemoved> { serviceCut.completer("/demo/M.java", source, offset) }

        // Moteur VIVANT (jamais coupé) : la même complétion sert normalement
        // — le point de contrôle est INVISIBLE sans retrait (non-régression).
        val serviceLive = ServiceCompletion(
            pontProvider = { pont },
            environmentProvider = { environment },
            treeOriginal = { _, _ -> null },
        )
        val response = serviceLive.completer("/demo/M.java", source, offset)
        assertTrue(
            response.items.any { it.label == "String" },
            "la complétion vivante propose String (java.lang) — reçu : ${response.items.map { it.label }.take(10)}",
        )
    }

    // ------------------------------------------------------------------ //
    // Annulation fine — balayage d'usages : coupe DÉTERMINISTE entre fichiers
    // ------------------------------------------------------------------ //

    @Test
    fun theCutFineCutTheScanDUsagesBetweenTwoFiles() {
        val corpus = directory("usages")
        val demoCorpus = Files.createDirectories(corpus.resolve("demo"))
        demoCorpus.resolve("T.java").writeText("package demo;\npublic class T { public int a; }\n")
        for (i in 1..3) {
            // Récepteur NOMMÉ (la forme canonique des fixtures d'usages :
            // `c.memoire` — le collecteur matche la référence qualifiée).
            demoCorpus.resolve("U$i.java").writeText("package demo;\npublic class U$i { T t = new T(); int b = t.a; }\n")
        }
        val pathT = demoCorpus.resolve("T.java").toString()
        val sourceT = demoCorpus.resolve("T.java").readText()
        val offsetA = sourceT.indexOf("a;")
        val intercepte = CountDownLatch(1)
        val release = CountDownLatch(1)
        val phaseCoupee = AtomicBoolean(false)
        val firstFileIntercepte = AtomicBoolean(false)
        val isCut = AtomicBoolean(false)

        // Le résolveur INTERCEPTÉ : la PREMIÈRE source balayée de la phase
        // COUPÉE tient le balayage (le temps de retirer le moteur), les
        // suivantes servent la preuve de la coupure. Le moteur réel
        // résout pour de vrai (le balayage vivant traverse le même chemin).
        val engine = JavaEngine(roots = listOf(corpus))
        val service = ServiceUsages(
            roots = listOf(corpus),
            indexWords = IndexWordsSources(listOf(corpus)),
            resolve = { path, text ->
                if (phaseCoupee.get() && path != pathT && firstFileIntercepte.compareAndSet(false, true)) {
                    intercepte.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                engine.resolveUnit(path, text, generateCode = false)?.tree
            },
            isCut = { isCut.get() },
        )

        // Moteur VIVANT : le balayage est EXHAUSTIF (4 usages de « a » :
        // la déclaration + 3 lectures — non-régression de l'annulation fine).
        val usagesLive = service.references(pathT, sourceT, offsetA)
        assertEquals(4, usagesLive.size, "le balayage vivant reste exhaustif (déclaration + 3 usages)")

        // Moteur RETIRÉ PENDANT le balayage : le point de contrôle du
        // FICHIER SUIVANT coupe — jamais un résultat partiel livré.
        val levée = AtomicReference<Throwable?>(null)
        val executeur = Executors.newSingleThreadExecutor()
        phaseCoupee.set(true)
        val future = executeur.submit {
            try {
                service.references(pathT, sourceT, offsetA)
            } catch (t: Throwable) {
                levée.set(t)
            }
        }
        assertTrue(intercepte.await(10, TimeUnit.SECONDS), "le balayage est entré dans la source interceptée")
        isCut.set(true) // le retrait : le jeton d'époque s'annule ICI
        release.countDown()
        future.get(10, TimeUnit.SECONDS)
        executeur.shutdown()
        assertTrue(levée.get() is EpochRemoved, "le balayage coupé lève EpoqueRetiree (reçu : ${levée.get()})")
    }

    // ------------------------------------------------------------------ //
    // Syncs rapides successives — seule la dernière reconstruction swappe
    // ------------------------------------------------------------------ //

    @Test
    fun syncsFastSuccessivesASoleEpochSwitchee() {
        val environment = CompilationEnvironment()
        val before = srcBefore()
        val after = srcAfter()
        val afterBis = directory("apres-bis").also {
            val demo = Files.createDirectories(it.resolve("demo"))
            demo.resolve("X.java").writeText("package demo;\npublic class X { }\n")
            demo.resolve("Y.java").writeText("package demo;\npublic class Y { }\n")
            demo.resolve("Z.java").writeText("package demo;\npublic class Z { }\n")
        }
        environment.replaceContextModule(":app", listOf(before))
        val path = "/demo/Main.java"
        val moteur1 = environment.engine(":app")
        assertTrue(errorsOf(moteur1, path) >= 1)

        // Les deux syncs tombent PENDANT la première reconstruction (le fil
        // unique les sérialise) : la première build sera dépassée, jetée.
        val release = CountDownLatch(1)
        environment.preheater = { release.await(10, TimeUnit.SECONDS) }
        val notificationsEpoch = AtomicInteger(0)
        environment.addListenerEpoch { notificationsEpoch.incrementAndGet() }

        environment.replaceContextModule(":app", listOf(after))
        environment.replaceContextModule(":app", listOf(afterBis))
        // Génération : 1 (pose initiale) + 2 remplacements effectifs.
        assertEquals(3L, environment.generatedOf(":app"), "pose initiale + deux remplacements effectifs : génération 3")

        release.countDown()
        assertTrue(environment.attendreReconstructions(), "les reconstructions drainent")

        assertEquals(1, notificationsEpoch.get(), "UNE seule notification d'époque : la build dépassée ne swappe pas")
        val moteur2 = environment.engine(":app")
        assertNotSame(moteur1, moteur2)
        assertEquals(0, errorsOf(moteur2, path), "l'époque vivante est la DERNIÈRE sync (Y et Z résolvent)")
    }

    // ------------------------------------------------------------------ //
    // Repli documenté — la surcharge par instance rétablit l'avant V-F1
    // ------------------------------------------------------------------ //

    @Test
    fun fallbackDocumenteDisposeImmediatementWithoutReconstruction() {
        val environment = CompilationEnvironment()
        environment.doubleBufferForceDisabled = true
        environment.replaceContextModule(":app", listOf(srcBefore()))
        val path = "/demo/Main.java"
        val moteur1 = environment.engine(":app")
        assertTrue(errorsOf(moteur1, path) >= 1)
        assertTrue(moteur1.parseCacheSize() >= 1, "chauffe : cache de parse rempli")

        val notificationsEpoch = AtomicInteger(0)
        environment.addListenerEpoch { notificationsEpoch.incrementAndGet() }

        environment.replaceContextModule(":app", listOf(srcAfter()))

        // Avant V-F1 exactement : dispose IMMÉDIAT et SYNCHRONE — l'ancien
        // cache est vidé, le prochain accès construit le neuf, aucun swap.
        assertEquals(0, moteur1.parseCacheSize(), "l'ancien moteur est disposé sur le champ")
        assertEquals(0, environment.reconstructionsEnCours(), "aucune reconstruction en vol")
        assertEquals(0, notificationsEpoch.get(), "aucune notification d'époque (pas de swap)")
        val moteur2 = environment.engine(":app")
        assertNotSame(moteur1, moteur2, "le prochain accès construit le moteur neuf")
        assertEquals(0, errorsOf(moteur2, path))
        // Pose initiale + replacement effectif : deux tours d'époque.
        assertEquals(2L, environment.generatedOf(":app"), "le protocole frais reste actif en repli (l'époque a tourné)")
    }

    // ------------------------------------------------------------------ //
    // Serveur — la republication au swap d'époque
    // ------------------------------------------------------------------ //

    @Test
    fun theServerRepublieAllDocumentsOpenedAuSwapDEpoch() {
        val root = directory("serveur")
        // Les racines des modules sont les répertoires SRC — le paquet
        // « demo » s'y projette en sous-répertoire (fiche 010).
        val srcBeforeServer = Files.createDirectories(root.resolve("avant/src/demo"))
        val srcAfterServer = Files.createDirectories(root.resolve("apres/src/demo"))
        srcBeforeServer.resolve("X.java").writeText("package demo;\npublic class X { }\n")
        srcAfterServer.resolve("X.java").writeText("package demo;\npublic class X { }\n")
        srcAfterServer.resolve("Y.java").writeText("package demo;\npublic class Y { }\n")

        val environment = CompilationEnvironment()
        val pathRoot = root.toString()
        environment.routerFileModule = { path -> if (path.startsWith(pathRoot)) ":app" else null }
        environment.replaceContextModule(":app", listOf(root.resolve("avant/src")))

        val server = JavaLanguageServer(environment) { }
        val espion = ClientEspion()
        server.connect(espion)
        server.initialize(
            InitializeParams().apply { rootUri = root.toUri().toString() },
        ).get(10, TimeUnit.SECONDS)
        // La transition finale (fiche 055) : sans elle, didOpen reste hors
        // fenêtre (requêtes permises à partir de INITIALIZED seulement).
        server.initialized(org.eclipse.lsp4j.InitializedParams())

        val uri = root.resolve("avant/Main.java").toUri().toString()
        server.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(uri, "java", 0, sourceWithY),
            ),
        )

        // Époque ancienne : la publication initiale porte le squiggle honnête.
        val first = attendrePublication(espion, uri) ?: kotlin.test.fail("aucune publication initiale")
        assertTrue(
            first.diagnostics.any { it.message.contains("cannot be resolved") },
            "l'ancienne époque publie « Y cannot be resolved » (honnête)",
        )

        // La sync : double-tampon — l'ancien sert pendant la construction,
        // puis le SWAP republie les documents ouverts sur l'époque neuve
        // SANS didChange ni re-didOpen (c'est le critère « les faux
        // squiggles s'effacent dès la sync »).
        environment.replaceContextModule(":app", listOf(root.resolve("apres/src")))
        assertTrue(environment.attendreReconstructions(), "le swap draine")

        val propre = attendrePublication(espion, uri) { publication ->
            publication.diagnostics.none { it.message.contains("cannot be resolved") }
        }
        assertTrue(propre != null, "après le swap, la republication est PROPRE (reçu : ${lastPublication(espion, uri)?.diagnostics?.map { it.message }}")
        server.shutdown().get(5, TimeUnit.SECONDS)
        server.exit()
    }

    /** Attend (polling 50 ms) une publication d'URI satisfaisant le prédicat. */
    private fun attendrePublication(
        espion: ClientEspion,
        uri: String,
        delayMs: Long = 15_000,
        predicate: (org.eclipse.lsp4j.PublishDiagnosticsParams) -> Boolean = { true },
    ): org.eclipse.lsp4j.PublishDiagnosticsParams? {
        val end = System.nanoTime() + delayMs * 1_000_000
        while (System.nanoTime() < end) {
            val found = espion.publications.lastOrNull { it.uri == uri && predicate(it) }
            if (found != null) return found
            Thread.sleep(50)
        }
        return espion.publications.lastOrNull { it.uri == uri && predicate(it) }
    }

    private fun lastPublication(espion: ClientEspion, uri: String): org.eclipse.lsp4j.PublishDiagnosticsParams? =
        espion.publications.lastOrNull { it.uri == uri }
}
