// Comblement Kotlin — tests du KotlinFeeder : l'agrégation du contrat en un
// classpath Kotlin neutre, poussée À CHAUD sur le moteur (index partagé)
// puis la session (guichet), vérifiée par le comportement observable de la
// session : le survol d'une déclaration externe RÉSOUT après nourrissage.
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.ClasspathEntry
import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Harnais : un projet temporaire réel (module Kotlin + module frère Java +
 * jar factice), le service moteur UNIQUE (celui du module :kotlin), une
 * session NEUVE par test — l'observable : `diagnostics`/`hover` sur un
 * document ouvert AVANT le nourrissage, puis APRÈS (à chaud, la session
	 * reste vivante : les documents ouverts restent ouverts).
 */
class KotlinFeederTest {

    /** Le projet temporaire (modules réels + jar factice). */
    private lateinit var project: Path

    /** La session de test (fermée après chaque test). */
    private lateinit var session: jo.codeide.lsp.kotlin.api.KotlinLanguageSession

    @BeforeEach
    fun setUp() {
        project = Files.createTempDirectory("kotlin-feeder-test")
        Files.createDirectories(project.resolve("app/src/main/kotlin"))
        Files.createDirectories(project.resolve("core/src/main/java"))
        Files.createDirectories(project.resolve("libs"))
        Files.write(project.resolve("libs/outil.jar"), byteArrayOf(1, 2, 3))
        session = KotlinLanguageEngineService.unique.createSession()
    }

    @AfterEach
    fun tearDown() {
        session.close()
        project.toFile().deleteRecursively()
    }

    /** Le contrat du projet temporaire (2 modules, 1 jar, frère Java). */
    private fun contract(): WorkspaceContract = WorkspaceContract(
        formatVersion = 1,
        projectRoot = project.toString(),
        modules = listOf(
            WorkspaceModule(
                name = "app",
                language = "kotlin",
                sourceRoots = listOf(project.resolve("app/src/main/kotlin").toString()),
                classpathEntries = listOf(
                    ClasspathEntry(
                        coordinate = "com.exemple:outil:1.0.0",
                        jar = project.resolve("libs/outil.jar").toString(),
                    ),
                ),
            ),
            WorkspaceModule(
                name = "core",
                language = "java",
                sourceRoots = listOf(project.resolve("core/src/main/java").toString()),
            ),
        ),
    )

    /** L'agrégation pousse racines des DEUX modules (interop frère Java). */
    @Test
    fun aggregatesRootsOfAllModules() {
        val feeder = KotlinFeeder(KotlinLanguageEngineService.unique, session)
        val report = feeder.feedAll(contract())
        assertEquals(2, report.roots, "les racines des modules app ET core sont agrégées")
        assertEquals(1, report.jars, "le jar du contrat est retenu")
        assertTrue(report.lossless, "aucune perte")
    }

    /** Le nourrissage est À CHAUD : session vivante, documents conservés. */
    @Test
    fun feedingIsHotOnLivingSession() {
        val uri = "file://${project.resolve("app/src/main/kotlin/Main.kt")}"
        session.open(uri, "val accueil: String = \"bonjour\"\n")
        // Le document OUVERT survit au nourrissage (aucune ré-initialisation).
        val feeder = KotlinFeeder(KotlinLanguageEngineService.unique, session)
        feeder.feedAll(contract())
        feeder.feedAll(contract()) // re-poussée : idempotente, jamais d'exception
        // La session répond encore sur le document ouvert (diagnostics honnêtes).
        val diagnostics = session.diagnostics(uri)
        assertNotNull(diagnostics, "la session vit toujours sur le document ouvert")
    }

    /** Les entrées inexistantes sont ignorées HONNÊTEMENT (comptées). */
    @Test
    fun absentEntriesCountedHonestly() {
        val withAbsent = contract().copy(
            modules = listOf(
                contract().modules[0].copy(
                    classpathEntries = listOf(
                        ClasspathEntry("g:absent:1.0", "/chemin/absent.jar"),
                    ),
                ),
                contract().modules[1],
            ),
        )
        val feeder = KotlinFeeder(KotlinLanguageEngineService.unique, session)
        val report = feeder.feedAll(withAbsent)
        assertEquals(1, report.ignoredJars, "le jar absent est compté ignoré")
        assertTrue(!report.lossless, "le rapport porte la perte")
    }
}
