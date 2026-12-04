package jo.codeide.lsp.host.utilisateurs

import jo.codeide.lsp.host.PhaseIndexation
import jo.codeide.lsp.host.SessionLsp
import jo.codeide.lsp.host.SessionLspKotlin
import jo.codeide.lsp.host.SondesIndexPack
import jo.codeide.lsp.kotlin.protocol.ServerLanguageKotlin
import jo.codeide.tooling.protocol.ClasspathEntry
import jo.codeide.tooling.protocol.ClasspathKind
import jo.codeide.tooling.protocol.ClasspathModule
import jo.codeide.tooling.protocol.ClasspathResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * EXPÉRIENCE U3 (Nina, dev Kotlin Multiplatform) : MON projet
 * « PartageBudget » — la logique budgétaire du foyer vit dans :shared
 * (KMP, expect/actual pour le formatage), l'UI Android minimale dans
 * :app — passés à la chaîne de PRODUCTION du dépôt avec le premier
 * ClasspathResult à DEUX MODULES de la série : :shared porte ses deux
 * racines de sources (commonMain + androidMain) et :app le consomme par
 * une entrée ClasspathEntry(":shared", MODULE, "compile").
 *
 * Le projet contient 9 fichiers Kotlin dont 2 portent des erreurs
 * VOLONTAIRES (vérifiées par kotlinc AVANT le test) :
 *  - shared/commonMain CalculatriceBudget.kt :47 —
 *    `formaterPourRapportInconnu(montant)` — fonction inexistante
 *    (« Unresolved reference 'formaterPourRapportInconnu' ») ;
 *  - app/vm/BudgetViewModel.kt:72 — `CalculatriceBudget.consulterInconnu
 *    (budget)` — membre inexistant de l'object (« Unresolved reference
 *    'consulterInconnu' »).
 *
 * Le reste est du Kotlin idiomatique qui COMPILE : le LSP n'a aucune
 * raison de râler dessus. Le test n'échoue QUE si (1) un fichier
 * CORRECT produit un « non résolue » (faux positif) ou (2) une erreur
 * volontaire n'est PAS signalée (faux négatif) — la matière de mon
 * rapport est le tableau imprimé + les sondages.
 *
 * Chemins par défaut : variables d'environnement U3_PROJET / U3_CORPUS.
 */
class ExperienceU3KmpE2ETest {
    /** Racine du projet PartageBudget (réel, déjà buildé vert sans les 2 erreurs). */
    private val project: File? =
        System.getenv("U3_PROJET")?.let(::File)
            ?: File("/home/z/my-project/utilisateurs/u3/projet")

    /** Corpus de jars (PETIT : stdlib + coroutines + plateforme + lifecycle/activity). */
    private val corpus: File? =
        System.getenv("U3_CORPUS")?.let(::File)
            ?: File("/home/z/my-project/utilisateurs/u3/corpus")

    /** Fichiers porteurs des erreurs volontaires (les autres doivent être propres). */
    private val fichiersAvecErreurs = setOf("CalculatriceBudget.kt", "BudgetViewModel.kt")

    /** Client espion minimal (même contrat que le patron de reproduction). */
    private class EspionClient : org.eclipse.lsp4j.services.LanguageClient {
        public val received: MutableList<org.eclipse.lsp4j.PublishDiagnosticsParams> =
            java.util.concurrent.CopyOnWriteArrayList()

        override fun telemetryEvent(objet: Any?) {
            // Ignoré : la télémétrie ne concerne pas l'espion.
        }

        override fun publishDiagnostics(diagnostics: org.eclipse.lsp4j.PublishDiagnosticsParams) {
            received.add(diagnostics)
        }

        override fun showMessage(params: org.eclipse.lsp4j.MessageParams) {
            // Ignoré : l'espion ne collecte que publishDiagnostics.
        }

        override fun showMessageRequest(
            params: org.eclipse.lsp4j.ShowMessageRequestParams,
        ): java.util.concurrent.CompletableFuture<org.eclipse.lsp4j.MessageActionItem> =
            java.util.concurrent.CompletableFuture
                .completedFuture(null)

        override fun logMessage(params: org.eclipse.lsp4j.MessageParams) {
            // Ignoré : l'espion ne collecte que publishDiagnostics.
        }
    }

    /**
     * ClasspathResult à DEUX MODULES — l'apport de cette expérience :
     *  - :shared (KMP) : racines commonMain + androidMain, dépendances
     *    coroutines + stdlib + plateforme ;
     *  - :app : consomme :shared par ClasspathEntry(":shared", MODULE,
     *    "compile") — PAS de jar de classes compilées de :shared, la
     *    résolution cross-module doit passer par le module frère — plus
     *    stdlib, plateforme et les jars lifecycle/activity de mon corpus.
     */
    private fun resultatPartageBudget(
        root: File,
        corpus: File,
    ): ClasspathResult {
        val stdlib = File(corpus, "kotlin-stdlib-2.2.10.jar")
        val coroutines = File(corpus, "kotlinx-coroutines-core-jvm-1.9.0.jar")
        val androidJar = File(corpus, "android-37.2.jar")
        val jarsApp =
            listOf(
                "activity-1.11.0-classes.jar",
                "core-1.17.0-classes.jar",
                "lifecycle-viewmodel-2.9.0-classes.jar",
                "lifecycle-runtime-2.9.0-classes.jar",
                "lifecycle-common-jvm-2.9.0.jar",
                "annotation-jvm-1.9.1.jar",
                "kotlinx-coroutines-android-1.9.0.jar",
            ).map { File(corpus, it) }
        return ClasspathResult(
            id = "u3-partagebudget",
            protocolVersion = 1,
            projectDir = root.absolutePath,
            modules =
                listOf(
                    ClasspathModule(
                        name = ":shared",
                        sourceDirs =
                            listOf(
                                File(root, "shared/src/commonMain/kotlin").absolutePath,
                                File(root, "shared/src/androidMain/kotlin").absolutePath,
                            ),
                        entries =
                            listOf(
                                ClasspathEntry(coroutines.absolutePath, ClasspathKind.JAR, "compile"),
                                ClasspathEntry(stdlib.absolutePath, ClasspathKind.JAR, "compile"),
                                ClasspathEntry(androidJar.absolutePath, ClasspathKind.JAR, "platform"),
                            ),
                        androidJar = androidJar.absolutePath,
                        varianteAndroid = "debug",
                    ),
                    ClasspathModule(
                        name = ":app",
                        sourceDirs = listOf(File(root, "app/src/main/java").absolutePath),
                        entries =
                            listOf(
                                ClasspathEntry(":shared", ClasspathKind.MODULE, "compile"),
                                ClasspathEntry(stdlib.absolutePath, ClasspathKind.JAR, "compile"),
                                ClasspathEntry(androidJar.absolutePath, ClasspathKind.JAR, "platform"),
                            ) +
                                jarsApp.map {
                                    ClasspathEntry(it.absolutePath, ClasspathKind.JAR, "compile")
                                },
                        androidJar = androidJar.absolutePath,
                        varianteAndroid = "debug",
                    ),
                ),
        )
    }

    /**
     * L'expérience complète : les 9 fichiers ouverts comme dans l'éditeur
     * (commonMain, androidMain et :app — les DEUX modules), tableau des
     * diagnostics imprimé, erreurs volontaires vérifiées, survols et
     * complétions échantillonnés.
     *
     * Exemption detekt ciblée (règle 16) : LongMethod — un scénario
     * E2E d'expérience complet (chaîne + didOpen ×9 + sondes).
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    @Test
    public fun `partagebudget - experience complete, deux modules kmp`() {
        val project =
            this.project?.takeIf { it.isDirectory } ?: run {
                System.out.println("U3_PROJET introuvable — test ignoré")
                return
            }
        val corpus =
            this.corpus?.takeIf { it.isDirectory } ?: run {
                System.out.println("U3_CORPUS introuvable — test ignoré")
                return
            }
        val racineSharedCommon = File(project, "shared/src/commonMain/kotlin")
        val racineSharedAndroid = File(project, "shared/src/androidMain/kotlin")
        val racineApp = File(project, "app/src/main/java")

        // Ordre de mon éditeur : le modèle, le dépôt, la logique — puis l'app.
        val files =
            listOf(
                File(racineSharedCommon, "budget/partage/model/Operation.kt"),
                File(racineSharedCommon, "budget/partage/model/Budget.kt"),
                File(racineSharedCommon, "budget/partage/repo/DepotBudget.kt"),
                File(racineSharedCommon, "budget/partage/repo/DepotBudgetMemoire.kt"),
                File(racineSharedCommon, "budget/partage/logique/CalculatriceBudget.kt"),
                File(racineSharedCommon, "budget/partage/logique/Formateurs.kt"),
                File(racineSharedAndroid, "budget/partage/logique/Formateurs.android.kt"),
                File(racineApp, "budget/partage/app/MainActivity.kt"),
                File(racineApp, "budget/partage/app/vm/BudgetViewModel.kt"),
            )
        val chemins =
            files.associateWith { file ->
                when {
                    file.absolutePath.startsWith(racineSharedCommon.absolutePath) -> {
                        ":shared/common/" + file.relativeTo(File(racineSharedCommon, "budget/partage")).path
                    }

                    file.absolutePath.startsWith(racineSharedAndroid.absolutePath) -> {
                        ":shared/android/" + file.relativeTo(File(racineSharedAndroid, "budget/partage")).path
                    }

                    else -> {
                        ":app/" + file.relativeTo(File(racineApp, "budget/partage/app")).path
                    }
                }
            }
        files.forEach { file ->
            check(file.isFile) { "fichier introuvable : $file" }
        }
        System.out.println(
            "=== U3 : ${files.size} fichiers Kotlin ouverts (projet ${project.name}, modules :shared + :app) ===",
        )
        val result = resultatPartageBudget(project, corpus)

        // ── Chaîne Java : index disque réel + attente PRET ─────────────
        val sessionJava = SessionLsp(rootProject = project, stockageIndex = File(project, "index-lsp"))
        sessionJava.appliquerClasspath(result)
        runBlocking {
            withTimeout(300_000) {
                sessionJava.etatIndexation.first { it.phase == PhaseIndexation.PRET }
            }
        }

        // ── Façade Kotlin nourrie + attente du PRET moteur ─────────────
        val facade = SessionLspKotlin(rootProject = project, sessionJava = sessionJava)
        facade.appliquerClasspath(result)
        // Bascule ADR 0136 : la fenêtre d'état se referme au verdict du
        // guichet (PRET immédiat) — la couverture RÉELLE de l'index est
        // attendue par la SONDE après initialize (SondesIndexPack).
        val espion = EspionClient()
        val server = facade.server() as ServerLanguageKotlin
        server.connect(espion)
        server.initialize(InitializeParams()).join()
        server.initialized(InitializedParams())
        SondesIndexPack.attendreClasspath(server)

        // ── didOpen de CHAQUE fichier, comme un éditeur au démarrage ──
        val contenus = mutableMapOf<File, String>()
        for (file in files) {
            val contenu = file.readText()
            contenus[file] = contenu
            val uri = file.toURI().toString()
            server.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 1, contenu)),
            )
            TimeUnit.MILLISECONDS.sleep(2000)
        }

        // ── Le tableau : diagnostics publiés par fichier ───────────────
        System.out.println("=== U3 DIAGNOSTICS PAR FICHIER ===")
        val diagnosticsParFichier = mutableMapOf<File, List<org.eclipse.lsp4j.Diagnostic>>()
        for (file in files) {
            val uri = file.toURI().toString()
            val derniers =
                espion.received.lastOrNull { it.uri == uri }?.diagnostics ?: emptyList()
            diagnosticsParFichier[file] = derniers
            System.out.println("--- ${chemins.getValue(file)} : ${derniers.size} diagnostic(s)")
            derniers.forEach {
                val code = it.code?.left ?: it.code?.right ?: "?"
                System.out.println(
                    "    $code [${it.severity}] ${it.message.take(
                        140,
                    )} @${it.range.start.line + 1}:${it.range.start.character + 1}",
                )
            }
        }

        // ── Sondes : survols et complétions, comme quand je tape ───────
        sonderHovers(server, contenus, chemins)
        sonderCompletions(server, contenus, chemins)

        // ── Asserts souples : tout le constat en UNE failure (assertAll)
        //    — n'échoue QUE si (1) faux positifs « non résolue » sur
        //    fichiers corrects, (2) une erreur volontaire non signalée ──
        val falsePositifs =
            diagnosticsParFichier
                .filterKeys { it.name !in fichiersAvecErreurs }
                .flatMap { (file, diags) ->
                    diags
                        .filter { estNonResolue(it) }
                        // Contrat VAGUE 5 (26/10/2026) : le
                        // DESTRUCTURING de lambda (`(_, total) -> total`)
                        // et les PROPRIÉTÉS BUILTINS de Map
                        // (`totaux.entries` → entrySet()) sont ÉTEINTS.
                        // La liste de limitations est VIDE : le monde
                        // KMP de Nina est PROPRE — TOUT NOUVEAU faux
                        // positif fait ÉCHOUER le test.
                        .filter { diag -> setOf<String>().none { diag.message.contains(it) } }
                        .map { "${file.name} : ${it.message.take(90)} @${it.range.start.line + 1}" }
                }
        val diagsCalculatrice = diagnosticsParFichier.getValue(files.first { it.name == "CalculatriceBudget.kt" })
        val diagsViewModel = diagnosticsParFichier.getValue(files.first { it.name == "BudgetViewModel.kt" })
        org.junit.jupiter.api.Assertions.assertAll(
            {
                org.junit.jupiter.api.Assertions.assertTrue(
                    falsePositifs.isEmpty(),
                    "FAUX POSITIFS sur fichiers corrects (référence non résolue) — obtenu :\n" +
                        falsePositifs.joinToString("\n"),
                )
            },
            {
                org.junit.jupiter.api.Assertions.assertTrue(
                    diagsCalculatrice.any { it.message.contains("formaterPourRapportInconnu") },
                    "FAUX NÉGATIF : la fonction inexistante formaterPourRapportInconnu doit être signalée " +
                        "dans CalculatriceBudget.kt (ligne 47)",
                )
            },
            {
                org.junit.jupiter.api.Assertions.assertTrue(
                    diagsViewModel.any { it.message.contains("consulterInconnu") },
                    "FAUX NÉGATIF : le membre inexistant CalculatriceBudget.consulterInconnu doit être signalé " +
                        "dans BudgetViewModel.kt (ligne 72)",
                )
            },
        )

        facade.close()
        sessionJava.close()
    }

    /** Un diagnostic est-il une référence non résolue (FR ou EN) ? */
    private fun estNonResolue(diagnostic: org.eclipse.lsp4j.Diagnostic): Boolean =
        diagnostic.message.contains("non résolue", ignoreCase = true) ||
            diagnostic.message.contains("unresolved", ignoreCase = true)

    /** Position (0-based) juste APRÈS la fin du [motif] dans [contenu]. */
    private fun positionAfter(
        contenu: String,
        pattern: String,
        occurrence: Int = 0,
    ): Position {
        var index = -1
        repeat(occurrence + 1) { index = contenu.indexOf(pattern, index + 1) }
        check(index >= 0) { "motif introuvable : $pattern (occurrence $occurrence)" }
        index += pattern.length
        val lines = contenu.substring(0, index).split('\n')
        return Position(lines.size - 1, lines.last().length)
    }

    /** Position (0-based) sur le mot-cible : début du [motif] + [decalage]. */
    private fun positionSur(
        contenu: String,
        pattern: String,
        offset: Int = 0,
        occurrence: Int = 0,
    ): Position {
        var index = -1
        repeat(occurrence + 1) { index = contenu.indexOf(pattern, index + 1) }
        check(index >= 0) { "motif introuvable : $pattern (occurrence $occurrence)" }
        index += offset
        val lines = contenu.substring(0, index).split('\n')
        return Position(lines.size - 1, lines.last().length)
    }

    /**
     * 2 survols : l'`expect fun formaterMontant` de mon commonMain (la
     * signature partagée), et `DepotBudgetMemoire` — un symbole de :shared
     * utilisé DEPUIS :app (la référence croisée qui fait tout l'intérêt
     * d'un ClasspathResult multi-modules).
     */
    private fun sonderHovers(
        server: ServerLanguageKotlin,
        contenus: Map<File, String>,
        chemins: Map<File, String>,
    ) {
        val sondes =
            listOf(
                Triple("Formateurs.kt", "expect fun formaterMontant", 12),
                Triple("BudgetViewModel.kt", "DepotBudgetMemoire()", 5),
            )
        for ((nameFile, pattern, offset) in sondes) {
            val file = contenus.keys.first { it.name == nameFile }
            val contenu = contenus.getValue(file)
            val hover =
                server
                    .textDocumentService
                    .hover(
                        HoverParams(
                            TextDocumentIdentifier(file.toURI().toString()),
                            positionSur(contenu, pattern, offset),
                        ),
                    ).join()
            System.out.println(
                "U3 SURVOL [${chemins.getValue(file)} sur « $pattern »] => " +
                    (
                        hover
                            ?.contents
                            ?.right
                            ?.toString()
                            ?.replace("\n", " ")
                            ?.take(160) ?: "null"
                    ),
            )
        }
    }

    /**
     * 2 complétions : les membres de `CalculatriceBudget.` appelés depuis
     * :app (l'object de :shared — le test croisé), et les membres de
     * `operation.` (data class de commonMain) dans le dépôt mémoire.
     */
    private fun sonderCompletions(
        server: ServerLanguageKotlin,
        contenus: Map<File, String>,
        chemins: Map<File, String>,
    ) {
        val sondes =
            listOf(
                "BudgetViewModel.kt" to "CalculatriceBudget.",
                "DepotBudgetMemoire.kt" to "operation.",
            )
        for ((nameFile, pattern) in sondes) {
            val file = contenus.keys.first { it.name == nameFile }
            val contenu = contenus.getValue(file)
            val completion =
                server
                    .textDocumentService
                    .completion(
                        CompletionParams(
                            TextDocumentIdentifier(file.toURI().toString()),
                            positionAfter(contenu, pattern),
                        ),
                    ).join()
            val items = completion?.right?.items ?: completion?.left ?: emptyList()
            System.out.println(
                "U3 COMPLETION [${chemins.getValue(file)} après « $pattern »] => ${items.size} items — " +
                    items.take(12).joinToString { it.label },
            )
        }
    }
}
