package jo.codeide.lsp.host

import jo.codeide.lsp.kotlin.protocol.ServerLanguageKotlin
import jo.codeide.lsp.model.ClasspathInstantane
import jo.codeide.lsp.model.EnsemblesSources
import jo.codeide.lsp.model.ModuleLsp
import jo.codeide.lsp.model.ProjetLsp
import jo.codeide.lsp.model.TypeModuleLsp
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.services.LanguageClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * CÂBLAGE du surveillant de fichiers aux TROIS langages (lot L1 du plan
 * 1.3.0 — correctif W1 : `pousserEvenementsFichiers` ne bouclait que sur
 * les serveurs Java, les gestionnaires didChangeWatchedFiles de Kotlin
 * (KP10) et XML (XP8) existaient mais n'étaient JAMAIS appelés par
 * l'hôte).
 *
 * Le chemin éprouvé est celui de la PRODUCTION : une session Java (qui
 * possède le surveillant) + les façades Kotlin/XML BRANCHÉES dessus, un
 * serveur réel par langue (moteur réel, transport in-process), un client
 * espion, et les événements d'UN TOUR RÉEL du [SurveillantFichiersHote]
 * (instantané avant/après modification externe) poussés par la session.
 */
@Timeout(120)
class SurveillanceFichiersLangagesTest {
    /** Dossier temporaire du projet (racine + sources). */
    @field:TempDir
    public lateinit var directoryTemp: File

    /** L'espace des trois langues : session Java + façades branchées. */
    private class Espace(
        public val session: SessionLsp,
        public val kotlin: SessionLspKotlin,
        public val xml: SessionLspXml,
    ) {
        public fun close() {
            kotlin.close()
            xml.close()
            session.close()
        }
    }

    /**
     * Ouvre l'espace complet : session Java (surveillant DÉSACTIVÉ pour
     * piloter les tours à la main — le test pousse lui-même les événements
     * d'un tour réel) + façades Kotlin/XML branchées sur son registre.
     */
    private fun espaceAvecSurveillanceManuelle(root: File): Espace {
        val session =
            SessionLsp(
                rootProject = root,
                stockageIndex = directoryTemp.resolve("index-${System.nanoTime()}"),
                config = ConfigurationLsp(surveillanceFichiersMs = ConfigurationLsp.SURVEILLANCE_DESACTIVEE_MS),
            )
        val kotlin = SessionLspKotlin(root, sessionJava = session)
        val xml = SessionLspXml(root, sessionJava = session)
        return Espace(session, kotlin, xml)
    }

    /** Modèle minimal : UN module actif portant [racine] comme source. */
    private fun modeleUneRacine(root: File): ProjetLsp =
        ProjetLsp(
            pathRoot = root.parentFile?.absolutePath ?: root.absolutePath,
            modules =
                listOf(
                    ModuleLsp(
                        name = ":app",
                        type = TypeModuleLsp.JVM,
                        variant = null,
                        sources =
                            EnsemblesSources(
                                principal = listOf(root.path),
                                test = emptyList(),
                                generes = emptyList(),
                            ),
                        classpath = ClasspathInstantane(emptyList(), "instantane"),
                        dependancesModules = emptyList(),
                        androidJar = null,
                        ignore = false,
                        raisonIgnore = null,
                        warnings = emptyList(),
                        fingerprint = "module-app",
                    ),
                ),
            fingerprint = "projet",
        )

    /** Client espion : collecte les publications de diagnostics. */
    private class EspionClient : LanguageClient {
        public val received: CopyOnWriteArrayList<PublishDiagnosticsParams> = CopyOnWriteArrayList()

        override fun telemetryEvent(obj: Any?) {
            // Non sollicité.
        }

        override fun publishDiagnostics(params: PublishDiagnosticsParams) {
            received.add(params)
        }

        override fun showMessage(params: MessageParams) {
            // Non sollicité.
        }

        override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(MessageActionItem())

        override fun logMessage(params: MessageParams) {
            // Non sollicité.
        }
    }

    /**
     * Attend la publication de diagnostics d'une URI (debounce 50 ms du
     * pack — la publication est ASYNCHRONE, jamais synchrone au didOpen ;
     * `depuis` ignore les publications antérieures à cet indice).
     */
    private fun attendrePublication(
        espion: EspionClient,
        uri: String,
        since: Int = 0,
        delayMs: Long = 10_000,
    ): org.eclipse.lsp4j.PublishDiagnosticsParams {
        val end = System.currentTimeMillis() + delayMs
        while (System.currentTimeMillis() < end) {
            val recue = espion.received.drop(since).lastOrNull { it.uri == uri }
            if (recue != null) return recue
            Thread.sleep(50)
        }
        throw AssertionError("aucune publication de $uri après $delayMs ms")
    }

    /** Serveur Kotlin du pack réel + espion branchés (initialize + initialized). */
    private fun serveurKotlin(space: Espace): Pair<ServerLanguageKotlin, EspionClient> {
        val server = space.kotlin.server() as ServerLanguageKotlin
        val espion = EspionClient()
        server.connect(espion)
        server.initialize(InitializeParams()).get(10, TimeUnit.SECONDS)
        server.initialized(InitializedParams())
        return server to espion
    }

    /** Serveur XML réel + espion branchés (initialize fait). */
    private fun serveurXml(space: Espace): Pair<XmlLanguageServer, EspionClient> {
        val server = space.xml.server() as XmlLanguageServer
        val espion = EspionClient()
        server.connect(espion)
        server.initialize(InitializeParams()).get(10, TimeUnit.SECONDS)
        return server to espion
    }

    @Test
    fun `kotlin - un fichier externe modifie rafraichit les diagnostics du document ouvert`() {
        val root = directoryTemp.resolve("projet-kt").apply { mkdirs() }
        val sources = root.resolve("src/main/java").apply { mkdirs() }
        val space = espaceAvecSurveillanceManuelle(root)
        try {
            // Le classpath Kotlin connaît la racine (scan des sources).
            space.kotlin.appliquerModele(modeleUneRacine(sources))
            val (server, espion) = serveurKotlin(space)
            try {
                // A.kt OUVERT référence util() — Autre.kt FERMÉ ne la déclare
                // pas encore : la publication initiale porte kt.unresolved
                // (débouncée 50 ms par le pack : attente bornée).
                val a = sources.resolve("A.kt")
                a.writeText("fun principal() {\n    util()\n}\n")
                server.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(a.toURI().toString(), "kotlin", 1, a.readText())),
                )
                val initiale = attendrePublication(espion, a.toURI().toString())
                assertTrue(
                    initiale.diagnostics.any { it.code?.left == "kt.unresolved" },
                    "util() non déclaré : la publication initiale porte kt.unresolved",
                )

                // Modification EXTERNE de Autre.kt (terminal, build Gradle) :
                // un tour RÉEL du surveillant produit l'événement, la façade
                // le diffuse (le chemin complet de production).
                val surveillant = SurveillantFichiersHote(root, periodeMs = 0L)
                val before = surveillant.snapshot()
                val other = sources.resolve("Autre.kt")
                other.writeText("fun util() {}\n")
                val events = surveillant.unTour(before, surveillant.snapshot())
                assertTrue(events.isNotEmpty(), "le .kt externe modifié produit un événement")
                space.session.pousserEvenementsFichiers(DidChangeWatchedFilesParams(events))

                // DELTA ASSUMÉ de la bascule ADR 0136 : le serveur du pack
                // RAFRAÎCHIT son scan sur l'événement (fil dédié) mais ne
                // REPUBLIE PAS spontanément les documents ouverts — la
                // republication part à la PROCHAINE ÉDITION (didChange).
                // La preuve du rafraîchissement : le même texte repoussé
                // (nudge) republie SANS kt.unresolved — util() est résolue.
                Thread.sleep(500) // le scan rafraîchi du pack (fil dédié)
                val compteAvant = espion.received.size
                server.textDocumentService.didChange(
                    org.eclipse.lsp4j.DidChangeTextDocumentParams(
                        org.eclipse.lsp4j.VersionedTextDocumentIdentifier(a.toURI().toString(), 2),
                        listOf(
                            org.eclipse.lsp4j.TextDocumentContentChangeEvent(a.readText()),
                        ),
                    ),
                )
                val after = attendrePublication(espion, a.toURI().toString(), since = compteAvant)
                assertEquals(a.toURI().toString(), after.uri)
                assertTrue(
                    after.diagnostics.none { it.code?.left == "kt.unresolved" },
                    "après l'événement externe et le nudged didChange, util() est résolue",
                )
            } finally {
                server.shutdown().get(10, TimeUnit.SECONDS)
                server.exit()
            }
        } finally {
            space.close()
        }
    }

    @Test
    fun `xml - une ressource externe creee rafraichit les diagnostics du document ouvert`() {
        val root = directoryTemp.resolve("projet-xml").apply { mkdirs() }
        val sources = root.resolve("src/main").apply { mkdirs() }
        val space = espaceAvecSurveillanceManuelle(root)
        try {
            // Le classpath XML connaît la racine (index des ressources).
            space.xml.appliquerModele(modeleUneRacine(sources), null)
            val (server, espion) = serveurXml(space)
            try {
                // activity.xml OUVERT référence @string/titre — le values
                // déclarant n'existe pas encore : référence non résolue.
                val layout = sources.resolve("res/layout").apply { mkdirs() }
                val activity = layout.resolve("activity.xml")
                activity.writeText(
                    "<TextView xmlns:android=\"http://schemas.android.com/apk/res/android\"\n" +
                        "    android:text=\"@string/titre\" />\n",
                )
                server.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(activity.toURI().toString(), "xml", 1, activity.readText()),
                    ),
                )
                val initiale = espion.received.last()
                assertTrue(
                    initiale.diagnostics.any { it.code?.left == "xml.referenceNonResolue" },
                    "@string/titre non déclarée : la publication initiale porte la référence non résolue",
                )

                // Création EXTERNE du values déclarant (build, terminal) :
                // un tour RÉEL du surveillant produit l'événement Created.
                val surveillant = SurveillantFichiersHote(root, periodeMs = 0L)
                val before = surveillant.snapshot()
                val values = sources.resolve("res/values").apply { mkdirs() }
                values
                    .resolve(
                        "strings.xml",
                    ).writeText("<resources>\n    <string name=\"titre\">Titre</string>\n</resources>\n")
                val events = surveillant.unTour(before, surveillant.snapshot())
                assertTrue(events.isNotEmpty(), "le .xml externe créé produit un événement")
                space.session.pousserEvenementsFichiers(DidChangeWatchedFilesParams(events))

                // Le serveur XML a RE-SCANNÉ l'index puis republié : la
                // référence est résolue — plus de xml.referenceNonResolue.
                val after = espion.received.last()
                assertEquals(activity.toURI().toString(), after.uri)
                assertTrue(
                    after.diagnostics.none { it.code?.left == "xml.referenceNonResolue" },
                    "après l'événement externe, @string/titre est résolue (index rafraîchi)",
                )
            } finally {
                server.shutdown().get(10, TimeUnit.SECONDS)
                server.exit()
            }
        } finally {
            space.close()
        }
    }

    @Test
    fun `serveur arrete - il ne recoit plus rien, les vivants si`() {
        val root = directoryTemp.resolve("projet-arret").apply { mkdirs() }
        val space = espaceAvecSurveillanceManuelle(root)
        try {
            // Le classpath Kotlin connaît la racine (scan des sources —
            // SANS lui, l'index est muet : aucune preuve, aucun diagnostic).
            space.kotlin.appliquerModele(modeleUneRacine(root))
            val first = serveurKotlin(space)
            val second = serveurKotlin(space)
            // Un document OUVERT sur le second, référençant une fonction
            // DÉCLARÉE NULLE PART au départ : publication initiale à
            // kt.unresolved (débouncée — attente bornée).
            val b = root.resolve("B.kt")
            b.writeText("fun principal() {\n    externe()\n}\n")
            second.first.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(b.toURI().toString(), "kotlin", 1, b.readText())),
            )
            val initiale = attendrePublication(second.second, b.toURI().toString())
            assertTrue(
                initiale.diagnostics.any { it.code?.left == "kt.unresolved" },
                "externe() non déclarée : publication initiale à kt.unresolved",
            )
            // Le PREMIER serveur est arrêté (shutdown) : il quitte la liste
            // des vivants de la façade — la poussée ne doit l'ATTEINDRE
            // QUE le second (et ne jamais lever côté arrêté).
            first.first.shutdown().get(10, TimeUnit.SECONDS)
            first.first.exit()
            // Événement EXTERNE : Externe.kt déclare désormais la fonction.
            // Le vivant RAFRAÎCHIT son scan (delta bascule ADR 0136 : pas
            // de republication spontanée) — la preuve vit au nudged
            // didChange SUIVANT.
            root.resolve("Externe.kt").writeText("fun externe() {}\n")
            space.session.pousserEvenementsFichiers(
                DidChangeWatchedFilesParams(
                    listOf(FileEvent(root.resolve("Externe.kt").toURI().toString(), FileChangeType.Created)),
                ),
            )
            Thread.sleep(500) // le scan rafraîchi du pack (fil dédié)
            val compteAvant = second.second.received.size
            second.first.textDocumentService.didChange(
                org.eclipse.lsp4j.DidChangeTextDocumentParams(
                    org.eclipse.lsp4j.VersionedTextDocumentIdentifier(b.toURI().toString(), 2),
                    listOf(
                        org.eclipse.lsp4j.TextDocumentContentChangeEvent(b.readText()),
                    ),
                ),
            )
            val after = attendrePublication(second.second, b.toURI().toString(), since = compteAvant)
            assertTrue(
                after.diagnostics.none { it.code?.left == "kt.unresolved" },
                "le serveur VIVANT a rafraîchi son scan (externe() résolue après le nudged didChange)",
            )
            second.first.shutdown().get(10, TimeUnit.SECONDS)
            second.first.exit()
        } finally {
            space.close()
        }
    }

    @Test
    fun `fermeture des facades - desinscription du surveillant, aucune fuite`() {
        val root = directoryTemp.resolve("projet-fermeture").apply { mkdirs() }
        val space = espaceAvecSurveillanceManuelle(root)
        // Fermeture des façades : elles se DÉSINSCRIVENT du registre de la
        // session Java — une poussée ultérieure ne doit ni lever ni
        // atteindre un serveur mort (les listes de la façade sont vidées).
        space.kotlin.close()
        space.xml.close()
        space.session.pousserEvenementsFichiers(
            DidChangeWatchedFilesParams(
                listOf(FileEvent(root.resolve("y.kt").toURI().toString(), FileChangeType.Changed)),
            ),
        )
        assertTrue(!space.session.surveillanceVivante, "surveillance manuelle : aucune boucle vivante")
        // Fermetures IDEMPOTENTES des façades déjà fermées.
        space.kotlin.close()
        space.xml.close()
        space.close()
    }

    @Test
    fun `interrupteur - surveillance desactivee, aucune boucle pour les trois langages`() {
        val root = directoryTemp.resolve("projet-interrupteur").apply { mkdirs() }
        val session =
            SessionLsp(
                rootProject = root,
                stockageIndex = directoryTemp.resolve("index-coupe"),
                config = ConfigurationLsp(surveillanceFichiersMs = ConfigurationLsp.SURVEILLANCE_DESACTIVEE_MS),
            )
        try {
            assertTrue(!session.surveillanceVivante, "période 0 : aucune boucle installée")
            // Réglage dynamique à une période positive : la boucle revient
            // (l'interrupteur est respecté dans les DEUX sens).
            session.apply(ConfigurationLsp())
            assertTrue(session.surveillanceVivante, "période 5000 : la boucle est installée")
            // Retour à 0 : coupée.
            session.apply(ConfigurationLsp(surveillanceFichiersMs = ConfigurationLsp.SURVEILLANCE_DESACTIVEE_MS))
            assertTrue(!session.surveillanceVivante, "retour à 0 : la boucle est coupée")
        } finally {
            session.close()
        }
    }
}
