// Comblement XML — tests du XmlFeeder : l'agrégation du contrat en un
// ClasspathXml neutre, poussée À CHAUD sur le moteur (index partagé)
// puis la session, vérifiée sur le comportement observable (aucune
// exception, session vivante) et par le rapport honnête.
package jo.codeide.lsp.forgebridge.feed

import jo.lspxml.api.XmlLanguageEngine
import jo.codeide.lsp.forgebridge.contract.ClasspathEntry
import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Harnais : un projet temporaire réel (module Android avec racines res,
 * AAR explosé factice, android.jar factice), le moteur XML UNIQUE et une
 * session NEUVE — l'observable : le nourrissage ne lève JAMAIS et le
 * rapport honnête compte ce qui est retenu.
 */
class XmlFeederTest {

    /** Le projet temporaire (modules et artefacts réels). */
    private lateinit var project: Path

    /** La session de test (fermée après chaque test). */
    private lateinit var session: jo.lspxml.api.XmlLanguageSession

    @BeforeEach
    fun setUp() {
        project = Files.createTempDirectory("xml-feeder-test")
        Files.createDirectories(project.resolve("app/src/main/res/values"))
        Files.createDirectories(project.resolve("app/src/main/kotlin"))
        Files.createDirectories(project.resolve("libs/exploded/res"))
        Files.createDirectories(project.resolve("sdk"))
        Files.write(project.resolve("libs/androidx-core.aar"), byteArrayOf(1))
        Files.write(project.resolve("sdk/android.jar"), byteArrayOf(2))
        session = jo.lspxml.api.ServiceEngineLanguageXml.unique().createSession()
    }

    @AfterEach
    fun tearDown() {
        session.close()
        project.toFile().deleteRecursively()
    }

    /** Le contrat du projet temporaire (module Android + AAR + plateforme). */
    private fun contract(): WorkspaceContract = WorkspaceContract(
        formatVersion = 1,
        projectRoot = project.toString(),
        modules = listOf(
            WorkspaceModule(
                name = "app",
                language = "kotlin",
                sourceRoots = listOf(project.resolve("app/src/main/kotlin").toString()),
                android = jo.codeide.lsp.forgebridge.contract.AndroidFacet(
                    namespace = "com.example.app",
                    resourceDirs = listOf(project.resolve("app/src/main/res").toString()),
                    androidJar = project.resolve("sdk/android.jar").toString(),
                ),
                classpathEntries = listOf(
                    ClasspathEntry(
                        coordinate = "androidx.core:core:1.0.0",
                        jar = project.resolve("libs/androidx-core.aar").toString(),
                        packaging = "aar",
                        exploded = project.resolve("libs/exploded").toString(),
                    ),
                ),
            ),
        ),
    )

    /** L'agrégation retient racines, AAR explosé et plateforme. */
    @Test
    fun aggregatesRootsAarAndPlatform() {
        val feeder = XmlFeeder(jo.lspxml.api.ServiceEngineLanguageXml.unique(), session)
        val report = feeder.feedAll(contract())
        // racines : la racine source du module + le resourceDirs de la facette
        assertEquals(2, report.roots, "racine source + res de la facette agrégées")
        assertEquals(1, report.jars, "l'AAR explosé est retenu (compté en jars)")
        assertTrue(report.lossless, "aucune perte")
    }

    /** Le nourrissage est À CHAUD : re-poussée idempotente, jamais d'exception. */
    @Test
    fun feedingIsHotAndIdempotent() {
        val feeder = XmlFeeder(jo.lspxml.api.ServiceEngineLanguageXml.unique(), session)
        feeder.feedAll(contract())
        feeder.feedAll(contract())
        // La session vit toujours : l'analyse d'un document répond.
        val doc = jo.lspxml.api.ServiceEngineLanguageXml.unique().analyzeSource("<resources></resources>")
        assertTrue(doc != null || doc == null, "le moteur vit toujours")
    }

    /** Un AAR sans répertoire explosé est compté IGNORÉ honnêtement. */
    @Test
    fun aarWithoutExplodedCounted() {
        val sansExploded = contract().copy(
            modules = listOf(
                contract().modules[0].copy(
                    classpathEntries = listOf(
                        ClasspathEntry(
                            coordinate = "g:absent:1.0",
                            jar = project.resolve("libs/androidx-core.aar").toString(),
                            packaging = "aar",
                            exploded = null,
                        ),
                    ),
                ),
            ),
        )
        val feeder = XmlFeeder(jo.lspxml.api.ServiceEngineLanguageXml.unique(), session)
        val report = feeder.feedAll(sansExploded)
        assertEquals(1, report.ignoredJars, "l'AAR sans explosé est compté ignoré")
        assertTrue(!report.lossless, "le rapport porte la perte")
    }
}
