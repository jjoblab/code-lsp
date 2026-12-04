package jo.codeide.lsp.host

import jo.codeide.lsp.kotlin.api.AreteCallKotlinApi
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CouleurDocumentKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.ItemCallKotlinApi
import jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi
import jo.codeide.lsp.kotlin.api.TokenSemanticKotlin
import jo.codeide.lsp.kotlin.api.LensDocumentKotlin
import jo.codeide.lsp.kotlin.api.LevelMemoryKotlin
import jo.codeide.lsp.kotlin.api.RangesLieesKotlin
import jo.codeide.lsp.kotlin.api.PreviewKotlin
import jo.codeide.lsp.kotlin.api.ResponseCompletionKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import jo.codeide.lsp.model.ClasspathInstantane
import jo.codeide.lsp.model.EnsemblesSources
import jo.codeide.lsp.model.ModuleLsp
import jo.codeide.lsp.model.ProjetLsp
import jo.codeide.lsp.model.TypeModuleLsp
import jo.codeide.tooling.protocol.ClasspathEntry
import jo.codeide.tooling.protocol.ClasspathKind
import jo.codeide.tooling.protocol.ClasspathModule
import jo.codeide.tooling.protocol.ClasspathResult
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.services.LanguageServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Tests de la FAÇADE de session LSP Kotlin ([SessionLspKotlin], K3 —
 * bascule ADR 0136) : cycle de vie des sessions du PACK NEUF (créées à
 * `initialize` par la fabrique, refermées par `exit`, rattrapées par
 * [SessionLspKotlin.close]), CONVERSION du classpath tooling en entrées
 * neutres du pack (jars/AAR d'existence vérifiée, racines sources,
 * plateforme android.jar), nourrissage moteur ADR 0211 (guichet unique
 * par sync, tolérance au pack non nourricier) et tolérance aux sessions
 * défaillantes — le moteur est TOUJOURS factice ici (la traduction LSP4J
 * vit dans la suite du pack côté code-lsp : protocole + harnais
 * BoucleLocale + 7 cas dorés ; la chaîne complète côté hôte vit dans les
 * suites E2E du harnais).
 */
class SessionLspKotlinTest {
    /** Dossier temporaire des racines de projet (Jupiter). */
    @field:TempDir
    public lateinit var dossierTemp: File

    // ── Cycle de vie ───────────────────────────────────────────────────

    @Test
    fun `shutdown-exit - la session moteur est refermee et decomptee`() {
        // Moteur FACTICE (cycle de vie isolé) : la façade ne retient QUE
        // les sessions des connexions vivantes — la session naît à
        // `initialize` (fabrique du serveur du pack) et meurt à `exit`.
        val engine = MoteurFactice()
        val facade = SessionLspKotlin(dossierTemp.resolve("vie"), engine, directoryIndex = null)
        val serveur = facade.serveurInitialise()
        serveur.shutdown().get(10, TimeUnit.SECONDS)
        serveur.exit()
        assertEquals(1, engine.sessionsFermees)
        // La façade ne referme PAS deux fois une session déjà arrêtée.
        facade.close()
        assertEquals(1, engine.sessionsFermees)
    }

    @Test
    fun `close rattrape les connexions jamais arretees`() {
        val engine = MoteurFactice()
        val facade = SessionLspKotlin(dossierTemp.resolve("rattrapage"), engine, directoryIndex = null)
        facade.serveurInitialise()
        facade.serveurInitialise()
        facade.close()
        assertEquals(2, engine.sessionsFermees)
        // Idempotente : un second close ne referme rien de plus.
        facade.close()
        assertEquals(2, engine.sessionsFermees)
    }

    @Test
    fun `serveur apres close - erreur explicite`() {
        val facade = SessionLspKotlin(dossierTemp.resolve("apres-close"), MoteurFactice(), directoryIndex = null)
        facade.close()
        org.junit.jupiter.api.Assertions
            .assertThrows(IllegalStateException::class.java) { facade.serveur() }
    }

    @Test
    fun `definitions - deux extensions routees et transport in-process`() {
        val facade = SessionLspKotlin(dossierTemp.resolve("definitions"), MoteurFactice(), directoryIndex = null)
        try {
            val definitions = facade.definitions()
            assertEquals(2, definitions.size)
            val extensions = definitions.map { it.ext }
            assertTrue(extensions.contains("kt"))
            assertTrue(extensions.contains("kts"))
            // Chaque définition déroge un transport in-process (cel-lsp
            // approvisionne par le supplier de la définition).
            definitions.forEach { definition ->
                val transport = definition.createConnectionProvider("file:///x.${definition.ext}")
                assertNotNull(transport, "transport in-process par extension")
                transport.stop()
            }
        } finally {
            facade.close()
        }
    }

    // ── Previews Compose (C1 — passe-plat vers les sessions vivantes) ─

    @Test
    fun `previews - la session detenant le document repond, vide sinon`() {
        val engine =
            MoteurFactice().apply {
                previewsDesSessions =
                    mapOf(
                        "file:///ecran.kt" to
                            listOf(
                                PreviewKotlin(
                                    nom = "ApercuEcran",
                                    pkg = "com.ex.app",
                                    rangeName =
                                        jo.codeide.lsp.kotlin.parse.kt
                                            .RangeText(0, 0),
                                    parameters = emptyList(),
                                    body = emptyList(),
                                    cutBudget = false,
                                    lineAnnotation = 0,
                                ),
                            ),
                    )
            }
        val facade = SessionLspKotlin(dossierTemp.resolve("previews"), engine, directoryIndex = null)
        // Aucune session vivante : VIDE, jamais d'exception.
        assertTrue(facade.previews("file:///ecran.kt").isEmpty())
        facade.serveurInitialise() // session vivante née avec les previews factices
        assertEquals(
            listOf("ApercuEcran"),
            facade.previews("file:///ecran.kt").map { it.nom },
        )
        // URI détenue par AUCUNE session : VIDE.
        assertTrue(facade.previews("file:///autre.kt").isEmpty())
        facade.close()
    }

    // ── Nourrissage moteur (K3 — ADR 0211) ────────────────────────────

    @Test
    fun `appliquerModele - confie le classpath au moteur, les sessions futures naissent nourries`() {
        val engine = MoteurFactice() // nourricier : definirClasspath rend vrai
        val facade = SessionLspKotlin(dossierTemp.resolve("push"), engine, directoryIndex = null)
        facade.serveurInitialise() // session vivante, non refermée
        val root = dossierTemp.resolve("src").apply { mkdirs() }
        facade.appliquerModele(ProjetLsp(dossierTemp.resolve("push").path, listOf(moduleSimple(root)), "projet"))
        // Le MOTEUR a reçu LE classpath (guichet ADR 0211, une fois par
        // sync) — racines en FORME NEUTRE du pack (chemins absolus).
        assertEquals(1, engine.classpathsRecus.size)
        assertEquals(
            listOf(root.absolutePath),
            engine.classpathsRecus.single().rootsSources,
        )
        // Session VIVANTE : PAS de poussée par session (le pack est
        // nourricier — la définition y est un BRANCHEMENT, la requête
        // consulte l'état publié par le moteur ; la session n'a reçu que
        // le classpath de SA naissance).
        assertEquals(
            1,
            engine.sessions
                .single()
                .classpathsRecus.size,
        )
        // Session FUTURE née nourrie du classpath COURANT.
        facade.serveurInitialise()
        assertEquals(2, engine.sessions.size)
        assertEquals(
            listOf(root.absolutePath),
            engine.sessions[1]
                .classpathsRecus
                .single()
                .rootsSources,
        )
        facade.close()
    }

    @Test
    fun `appliquerClasspath - convertit le resultat tooling et le confie au moteur`() {
        val engine = MoteurFactice()
        val facade = SessionLspKotlin(dossierTemp.resolve("appliquer"), engine, directoryIndex = null)
        val jar = dossierTemp.resolve("vrai.jar")
        jar.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        val root = dossierTemp.resolve("src").apply { mkdirs() }
        val result = resultatSimple(jar, root)
        facade.appliquerClasspath(result)
        val classpath = engine.classpathsRecus.single()
        assertEquals(listOf(root.absolutePath), classpath.rootsSources)
        assertEquals(1, classpath.entrees.size)
        assertEquals(jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR, classpath.entrees.single().kind)
        assertEquals(jar.path, classpath.entrees.single().chemin)
        facade.close()
    }

    @Test
    fun `appliquerModele - AAR garde, entree absente filtree, plateforme ajoutee, ignore ecarte`() {
        val engine = MoteurFactice()
        val facade = SessionLspKotlin(dossierTemp.resolve("filtres"), engine, directoryIndex = null)
        val jarExistant = dossierTemp.resolve("vrai.jar").apply { writeBytes(byteArrayOf(1)) }
        val aarExistant = dossierTemp.resolve("vrai.aar").apply { writeBytes(byteArrayOf(2)) }
        val jarAbsent = dossierTemp.resolve("absent.jar")
        val plateforme = dossierTemp.resolve("android.jar").apply { writeBytes(byteArrayOf(3)) }
        val racineApp = dossierTemp.resolve("app").apply { mkdirs() }
        val racineIgnoree = dossierTemp.resolve("brouillard").apply { mkdirs() }
        val entrees =
            listOf(
                entreeNeutre(jo.codeide.lsp.model.KindEntree.JAR, jarExistant.path, "e-jar"),
                entreeNeutre(jo.codeide.lsp.model.KindEntree.AAR, aarExistant.path, "e-aar"),
                entreeNeutre(jo.codeide.lsp.model.KindEntree.JAR, jarAbsent.path, "e-absent"),
            )
        val projet =
            ProjetLsp(
                dossierTemp.path,
                listOf(
                    module(entrees, plateforme.path, ignore = false, root = racineApp),
                    module(emptyList(), null, ignore = true, root = racineIgnoree),
                ),
                "projet",
            )
        facade.appliquerModele(projet)
        val classpath = engine.classpathsRecus.single()
        // Le jar ABSENT est filtré (existence vérifiée), l'AAR est gardé,
        // la plateforme rejoint l'union, le module ignoré n'y contribue pas.
        val chemins = classpath.entrees.map { it.chemin }
        assertEquals(listOf(jarExistant.path, aarExistant.path, plateforme.path), chemins)
        assertEquals(
            listOf(
                jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR,
                jo.codeide.lsp.kotlin.api.KindEntryKotlin.AAR,
                jo.codeide.lsp.kotlin.api.KindEntryKotlin.JAR,
            ),
            classpath.entrees.map { it.kind },
        )
        assertEquals(listOf(racineApp.absolutePath), classpath.rootsSources)
        facade.close()
    }

    @Test
    fun `pack non nourricier - la poussee synchrone aux sessions reste LE nourrissage`() {
        // Tolérance de version du contrat D6 : un pack exotique dont le
        // guichet rend `false` retombe sur la poussée SYNCHRONE par
        // session (le monde d'avant).
        val engine = MoteurFactice().apply { nourricier = false }
        val facade = SessionLspKotlin(dossierTemp.resolve("exotique"), engine, directoryIndex = null)
        facade.serveurInitialise()
        val root = dossierTemp.resolve("src").apply { mkdirs() }
        facade.appliquerModele(ProjetLsp(dossierTemp.path, listOf(moduleSimple(root)), "projet"))
        assertEquals(1, engine.classpathsRecus.size)
        // La session VIVANTE a reçu la poussée synchrone (naissance + sync).
        assertEquals(
            2,
            engine.sessions
                .single()
                .classpathsRecus.size,
        )
        assertEquals(
            listOf(root.absolutePath),
            engine.sessions
                .single()
                .classpathsRecus
                .last()
                .rootsSources,
        )
        facade.close()
    }

    @Test
    fun `poussee et fermeture defaillantes - la facade absorbe (journal honnete)`() {
        val engine = MoteurFautif()
        val facade = SessionLspKotlin(dossierTemp.resolve("fautif"), engine, directoryIndex = null)
        facade.serveurInitialise()
        val root = dossierTemp.resolve("src").apply { mkdirs() }
        // La poussée lève : la façade journalise et POURSUIT (jamais
        // d'exception vers l'appelant, le régime dégradé est contractuel).
        facade.appliquerModele(ProjetLsp(dossierTemp.path, listOf(moduleSimple(root)), "projet"))
        assertEquals(1, engine.sessionsCrees)
        // La fermeture de session lève aussi : absorbée de la même façon.
        facade.close()
        assertEquals(1, engine.sessionsCrees, "la session reste décomptée une seule fois")
    }

    @Test
    fun `fenetre d'indexation - CONSTRUCTION a la pose, PRET au retour du guichet`() {
        // Bascule ADR 0136 : le pack neuf n'expose pas la progression
        // fine — l'état public est une FENÊTRE (CONSTRUCTION → PRET au
        // verdict du guichet moteur).
        val engine = MoteurFactice()
        val facade = SessionLspKotlin(dossierTemp.resolve("fenetre"), engine, directoryIndex = null)
        assertEquals(PhaseIndexation.INITIAL, facade.etatIndexation.value.phase)
        val root = dossierTemp.resolve("src").apply { mkdirs() }
        facade.appliquerModele(ProjetLsp(dossierTemp.path, listOf(moduleSimple(root)), "projet"))
        assertEquals(PhaseIndexation.PRET, facade.etatIndexation.value.phase)
        facade.close()
    }

    // ── Aides de montage ───────────────────────────────────────────────

    /** Serveur du pack INITIALISÉ : la session naît (fabrique) et devient vivante. */
    private fun SessionLspKotlin.serveurInitialise(): LanguageServer {
        val serveur = serveur()
        serveur.initialize(InitializeParams()).get(10, TimeUnit.SECONDS)
        serveur.initialized(InitializedParams())
        return serveur
    }

    /** Module JVM simple sans classpath (une racine source suffit). */
    private fun moduleSimple(root: File): ModuleLsp = module(emptyList(), null, ignore = false, root = root)

    /** Module JVM paramétrable (entrées, plateforme, ignorance, racine). */
    private fun module(
        entrees: List<jo.codeide.lsp.model.EntreeClasspathInstantane>,
        androidJar: String?,
        ignore: Boolean,
        root: File,
    ): ModuleLsp =
        ModuleLsp(
            nom = ":${root.name}",
            type = TypeModuleLsp.JVM,
            variante = null,
            sources = EnsemblesSources(principal = listOf(root.path), test = emptyList(), generes = emptyList()),
            classpath = ClasspathInstantane(entrees, "instantane"),
            dependancesModules = emptyList(),
            androidJar = androidJar,
            ignore = ignore,
            raisonIgnore = if (ignore) "variante non résolue" else null,
            avertissements = emptyList(),
            empreinte = "module-${root.name}",
        )

    /** Entrée du modèle (empreinte et existence contrôlées par l'appelant). */
    private fun entreeNeutre(
        kind: jo.codeide.lsp.model.KindEntree,
        chemin: String,
        empreinte: String,
    ): jo.codeide.lsp.model.EntreeClasspathInstantane =
        jo.codeide.lsp.model.EntreeClasspathInstantane(
            kind = kind,
            chemin = chemin,
            portee = "compile",
            sources = null,
            aar = null,
            empreinte = empreinte,
            existe = true,
            taille = 1,
            mtime = 0,
        )

    /** Résultat tooling minimal : un module, un jar, une racine. */
    private fun resultatSimple(
        jar: File,
        root: File,
    ): ClasspathResult =
        ClasspathResult(
            id = "k3",
            protocolVersion = 1,
            projectDir = dossierTemp.path,
            modules =
                listOf(
                    ClasspathModule(
                        name = ":lib",
                        sourceDirs = listOf(root.toString()),
                        entries = listOf(ClasspathEntry(jar.toString(), ClasspathKind.JAR, "compile")),
                    ),
                ),
        )

    /** Moteur factice (SPI du pack) : sessions factices + guichet compté. */
    private class MoteurFactice : KotlinLanguageEngineService {
        public val sessionsFermees: Int
            get() = sessions.count { it.fermee }

        public val sessions: CopyOnWriteArrayList<SessionFactice> = CopyOnWriteArrayList()

        /** À poser AVANT serveur() : les sessions futures naîtront avec. */
        public var previewsDesSessions: Map<String, List<PreviewKotlin>> = emptyMap()

        /** Verdict du guichet definirClasspath (nourricier par défaut). */
        public var nourricier: Boolean = true

        /** Classpaths confiés au MOTEUR (guichet ADR 0211). */
        public val classpathsRecus: CopyOnWriteArrayList<ClasspathKotlin> = CopyOnWriteArrayList()

        override val identifiant: String = "pack-factice"

        override val version: String = "0.0.0-test"

        override val versionGrammar: String = "test"

        override val versionMinimaleApp: String = "0.0.0"

        override fun createSession(): KotlinLanguageSession =
            SessionFactice().also {
                it.previewsRendues = previewsDesSessions
                sessions.add(it)
            }

        override fun definirClasspath(classpath: ClasspathKotlin): Boolean {
            classpathsRecus.add(classpath)
            return nourricier
        }
    }

    /**
     * Session factice (SPI du pack) : journalise classpaths/previews,
     * ne lève jamais — les méthodes d'analyse rendent les réponses VIDES
     * honnêtes du contrat (listes vides, optionnelles nulles) : la façade
     * et le serveur du pack n'en consomment que le cycle de vie, la
     * fabrique et le guichet ici (l'inférence de type des corps
     * d'expression évite d'énumérer les types de retour inutilisés).
     */
    private open class SessionFactice : KotlinLanguageSession {
        public var fermee: Boolean = false

        /** Classpaths reçus via definirClasspath (naissance + syncs). */
        public val classpathsRecus: CopyOnWriteArrayList<ClasspathKotlin> = CopyOnWriteArrayList()

        /** Previews rendues par previews(uri) (test de passe-plat C1). */
        public var previewsRendues: Map<String, List<PreviewKotlin>> = emptyMap()

        override fun ouvrir(
            uri: String,
            text: CharSequence,
        ) {
            // Non journalisé : seuls les classpaths comptent ici.
        }

        override fun modifier(
            uri: String,
            text: CharSequence,
        ) {
            // Non journalisé : seuls les classpaths comptent ici.
        }

        override fun close(uri: String) {
            // Non journalisé : seuls les classpaths comptent ici.
        }

        override fun refreshSources() {
            // No-op factice (l'amorce du scan du serveur l'appelle).
        }

        override fun definirClasspath(classpath: ClasspathKotlin) {
            classpathsRecus.add(classpath)
        }

        override fun previews(uri: String): List<PreviewKotlin> = previewsRendues[uri] ?: emptyList()

        override fun diagnostics(uri: String): List<jo.codeide.lsp.kotlin.api.DiagnosticKotlin> = emptyList()

        override fun rangesPliables(uri: String): List<jo.codeide.lsp.kotlin.api.RangePliableKotlin> = emptyList()

        override fun formatting(
            uri: String,
            tailleIndentation: Int,
        ): List<jo.codeide.lsp.kotlin.api.EditTextKotlin> = emptyList()

        override fun formattingRange(
            uri: String,
            startRange: Int,
            endRange: Int,
            tailleIndentation: Int,
        ): List<jo.codeide.lsp.kotlin.api.EditTextKotlin> = emptyList()

        override fun hover(
            uri: String,
            deplacement: Int,
        ) = null

        override fun documentationSymbol(
            uri: String,
            nom: String,
        ): String? = null

        override fun completion(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.ProposalKotlin> = emptyList()

        override fun completionArrangee(
            uri: String,
            deplacement: Int,
        ): ResponseCompletionKotlin = ResponseCompletionKotlin(KindContextKotlin.NAME, emptyList(), 0)

        override fun importsCandidates(
            uri: String,
            deplacement: Int,
        ) = emptyList<String>()

        override fun quickfixesText(uri: String): List<jo.codeide.lsp.kotlin.api.QuickfixTextKotlin> = emptyList()

        override fun membersManquants(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.QuickfixTextKotlin> = emptyList()

        override fun definition(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.LocationKotlin> = emptyList()

        override fun symbols(uri: String): List<jo.codeide.lsp.kotlin.api.SymbolDocumentKotlin> = emptyList()

        override fun occurrences(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.LocationKotlin> = emptyList()

        override fun references(
            uri: String,
            deplacement: Int,
            inclureDeclaration: Boolean,
        ): List<jo.codeide.lsp.kotlin.api.LocationKotlin> = emptyList()

        override fun highlightsDocument(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.HighlightingDocumentKotlin> = emptyList()

        override fun rangeRenamable(
            uri: String,
            deplacement: Int,
        ) = null

        override fun rename(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.LocationKotlin> = emptyList()

        override fun typeDefinition(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.LocationKotlin> = emptyList()

        override fun implementations(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.LocationKotlin> = emptyList()

        override fun superDefinition(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.TargetSuperKotlin> = emptyList()

        override fun actions(
            uri: String,
            deplacement: Int,
        ): List<jo.codeide.lsp.kotlin.api.PlanActionKotlin> = emptyList()

        override fun indices(
            uri: String,
            startRange: Int,
            endRange: Int,
        ): List<jo.codeide.lsp.kotlin.api.IndexKotlin> = emptyList()

        override fun symbolsSpace(request: String): List<jo.codeide.lsp.kotlin.api.SymbolSpaceKotlin> = emptyList()

        override fun selections(
            uri: String,
            deplacements: List<Int>,
        ): List<jo.codeide.lsp.kotlin.api.ChainSelectionKotlin> = emptyList()

        override fun signature(
            uri: String,
            deplacement: Int,
        ) = null

        // --- Membres du pack 1.14.x (V-I1/V-I2 — ADR 0136 étape B.2/B.3) :
        // réponses VIDES honnêtes du contrat, miroir des fakes existants.

        override fun rangesLiees(
            uri: String,
            deplacement: Int,
        ): RangesLieesKotlin? = null

        override fun couleursDocument(uri: String): List<CouleurDocumentKotlin> = emptyList()

        override fun formatageFrappé(
            uri: String,
            deplacement: Int,
            caractere: Char,
            tailleIndentation: Int,
        ): List<jo.codeide.lsp.kotlin.api.EditTextKotlin> = emptyList()

        override fun reduireMemory(level: LevelMemoryKotlin) {
            // No-op factice (le protocole n'en consomme que le cycle de vie).
        }

        override fun tokensSemantic(uri: String): List<TokenSemanticKotlin> = emptyList()

        override fun prepareHierarchyTypes(
            uri: String,
            deplacement: Int,
        ): ItemHierarchyKotlinApi? = null

        override fun supertypesHierarchy(
            uri: String,
            item: ItemHierarchyKotlinApi,
        ): List<ItemHierarchyKotlinApi> = emptyList()

        override fun subTypesHierarchy(
            uri: String,
            item: ItemHierarchyKotlinApi,
        ): List<ItemHierarchyKotlinApi> = emptyList()

        override fun prepareHierarchyCalls(
            uri: String,
            deplacement: Int,
        ): ItemCallKotlinApi? = null

        override fun callsIncoming(
            uri: String,
            item: ItemCallKotlinApi,
        ): List<AreteCallKotlinApi> = emptyList()

        override fun callsOutgoing(
            uri: String,
            item: ItemCallKotlinApi,
        ): List<AreteCallKotlinApi> = emptyList()

        override fun lenses(uri: String): List<LensDocumentKotlin> = emptyList()

        override fun close() {
            fermee = true
        }
    }

    /**
     * Moteur FAUTIF : chaque session lève à la poussée de classpath ET à
     * la fermeture — la façade doit absorber les deux (journal honnête,
     * jamais d'exception vers l'appelant).
     */
    private class MoteurFautif : KotlinLanguageEngineService {
        public val sessionsCrees: Int
            get() = sessions.size

        public val sessions: CopyOnWriteArrayList<SessionFautive> = CopyOnWriteArrayList()

        override val identifiant: String = "pack-fautif"

        override val version: String = "0.0.0-test"

        override val versionGrammar: String = "test"

        override val versionMinimaleApp: String = "0.0.0"

        override fun createSession(): KotlinLanguageSession = SessionFautive().also { sessions.add(it) }

        override fun definirClasspath(classpath: ClasspathKotlin): Boolean =
            throw java.io.IOException("guichet impossible (test)")
    }

    /** Session qui lève sur definirClasspath et sur close. */
    private class SessionFautive : SessionFactice() {
        override fun definirClasspath(classpath: ClasspathKotlin): Unit =
            throw java.io.IOException("poussée impossible (test)")

        override fun close(): Unit = throw java.io.IOException("fermeture impossible (test)")
    }
}
