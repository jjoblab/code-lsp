package jo.codeide.lsp.java

import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Fiche 047 — CompilationEnvironmentRouteurTest : le ROUTAGE fichier →
 * module (ADR 0215) — le serveur doit analyser un fichier avec le moteur de
 * SON module, pas avec le contexte défaut.
 */
class Fiche047RouterFileTest {

    private fun directory(name: String): Path =
        Files.createTempDirectory("fiche047-$name").also { it.resolve("X.java").writeText("class X { }\n") }

    @Test
    fun withoutRouterBehaviorHistory() {
        val environment = CompilationEnvironment()
        environment.routerFileModule = null
        assertSame(
            environment.engineForFile("/quelconque/App.java"),
            environment.engine(),
            "sans routeur : le moteur du contexte DÉFAUT",
        )
    }

    @Test
    fun routerAssocieTheEngineOfModule() {
        val environment = CompilationEnvironment()
        val srcApp = directory("src-app")
        environment.replaceContextModule(":app", listOf(srcApp))
        environment.routerFileModule = { path -> if (path.endsWith("App.java")) ":app" else null }
        val routedEngine = environment.engineForFile("/projet/src/App.java")
        assertSame(environment.engine(":app"), routedEngine, "routage nominal vers :app")
        assertNotSame(environment.engine(), routedEngine, "distinct du défaut")
        // Un chemin non associé (routeur rendant null) retombe sur le défaut.
        assertSame(environment.engine(), environment.engineForFile("/projet/src/Autre.java"), "repli défaut")
    }

    @Test
    fun routerVuAEachRequestWithoutRePose() {
        val environment = CompilationEnvironment()
        val srcApp = directory("src-app")
        environment.replaceContextModule(":app", listOf(srcApp))
        // Routeur lisant un état MUABLE — initialement null.
        var moduleCurrent: String? = null
        environment.routerFileModule = { moduleCurrent }
        val path = "/projet/src/App.java"
        assertSame(environment.engine(), environment.engineForFile(path), "première requête : défaut")
        // L'état change SANS re-pose du routeur.
        moduleCurrent = ":app"
        assertSame(environment.engine(":app"), environment.engineForFile(path), "le routage suit l'INSTANTANÉ COURANT du modèle")
    }

    @Test
    fun routerQuiThrowsFallbackOnDefaut() {
        val environment = CompilationEnvironment()
        environment.routerFileModule = { throw IllegalStateException("dépôt illisible") }
        assertSame(
            environment.engine(),
            environment.engineForFile("/projet/src/App.java"),
            "un routeur fautif ne casse JAMAIS une requête",
        )
    }

    @Test
    fun filesOfModulesDistinctsEnginesDistincts() {
        val environment = CompilationEnvironment()
        val srcApp = directory("src-app")
        val srcLib = directory("src-lib")
        environment.replaceContextModule(":app", listOf(srcApp))
        environment.replaceContextModule(":lib", listOf(srcLib))
        environment.routerFileModule = { path -> if (path.contains("/lib/")) ":lib" else ":app" }
        val engineApp = environment.engineForFile("/projet/app/src/App.java")
        val engineLib = environment.engineForFile("/projet/lib/src/Lib.java")
        assertNotSame(engineApp, engineLib, "isolation par module")
        assertSame(environment.engine(":app"), engineApp)
        assertSame(environment.engine(":lib"), engineLib)
    }

    @Test
    fun guardLazyPerModuleWithoutConstruction() {
        val environment = CompilationEnvironment()
        val srcApp = directory("src-app-garde")
        environment.replaceContextModule(":app", listOf(srcApp))
        environment.routerFileModule = { ":app" }
        val path = "/projet/src/App.java"
        assertFalse(environment.engineInitialise(":app"), "avant toute requête : pas de moteur")
        environment.engineForFile(path)
        assertTrue(environment.engineInitialise(":app"), "après UN jdtPourFichier : moteur construit")
        assertTrue(environment.engineInitialiseFor(path), "garde par chemin équivalente")
        assertFalse(environment.engineInitialise(null), "le contexte DÉFAUT reste NON construit")
    }

    @Test
    fun enginesLiveDefautThenModules() {
        val environment = CompilationEnvironment()
        val srcLib = directory("src-lib-vivants")
        environment.replaceContextModule(":lib", listOf(srcLib))
        environment.routerFileModule = { path -> if (path.endsWith("Lib.java")) ":lib" else null }
        assertTrue(environment.enginesLive().isEmpty(), "avant tout : vide")
        // Construction du défaut PUIS d'un fichier :lib.
        environment.engine()
        environment.engineForFile("/projet/lib/src/Lib.java")
        val live = environment.enginesLive()
        assertEquals(2, live.size, "exactement 2 moteurs vivants")
        assertSame(environment.engine(), live[0], "le DÉFAUT en PREMIÈRE position")
    }

    @Test
    fun replacementOfContextInvalidTheEngineOfSoleModule() {
        val environment = CompilationEnvironment()
        val srcAppBefore = directory("src-app-avant")
        val srcAppAfter = directory("src-app-apres")
        val srcLib = directory("src-lib-inval")
        environment.replaceContextModule(":app", listOf(srcAppBefore))
        environment.replaceContextModule(":lib", listOf(srcLib))
        environment.routerFileModule = { path -> if (path.contains("App")) ":app" else ":lib" }
        val pathApp = "/projet/src/App.java"
        val pathLib = "/projet/src/Lib.java"
        val engineApp1 = environment.engineForFile(pathApp)
        val engineLib1 = environment.engineForFile(pathLib)
        // Remplacement EFFECTIF du contexte de :app.
        environment.replaceContextModule(":app", listOf(srcAppAfter))
        // V-F1 (amendement) : la reconstruction est asynchrone (double-tampon)
        // — drainage avant d'observer le moteur reconstruit au prochain routage.
        assertTrue(environment.attendreReconstructions(), "la reconstruction de :app draine")
        assertNotSame(engineApp1, environment.engineForFile(pathApp), "le moteur de :app est reconstruit au prochain routage")
        assertSame(engineLib1, environment.engineForFile(pathLib), "le moteur de :lib VIT — jamais invalidé par la sync de :app")
    }
}
