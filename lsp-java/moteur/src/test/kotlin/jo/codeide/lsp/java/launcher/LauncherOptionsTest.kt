package jo.codeide.lsp.java.launcher

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests de l'analyse de la ligne de commande du lanceur `lspjava`
 * ([parseArguments]) — l'étape « autonomie des serveurs »
 * (refonte/autonomie-serveurs).
 *
 * Le contrat testé : l'analyse est PURE (aucune E/S, aucune exception),
 * chaque option admet les deux formes (`--option valeur` et
 * `--option=valeur`), `--jar` et `--source` sont cumulatives, et toute
 * entrée incorrecte rend une [CliOutcome.UsageError] dont le message nomme
 * l'argument fautif — jamais de correction silencieuse.
 */
class LauncherOptionsTest {

    /** L'aide se demande par --aide, --help ou -h (portabilité des habitudes). */
    @Test
    fun helpByAllThreeForms() {
        for (form in listOf("--aide", "--help", "-h")) {
            val outcome = parseArguments(listOf(form))
            assertIs<CliOutcome.HelpRequested>(outcome, "« $form » doit demander l'aide")
        }
    }

    /** La version se demande par --version ou -V. */
    @Test
    fun versionByBothForms() {
        for (form in listOf("--version", "-V")) {
            val outcome = parseArguments(listOf(form))
            assertIs<CliOutcome.VersionRequested>(outcome, "« $form » doit demander la version")
        }
    }

    /** Sans argument : démarrage sur stdio, aucune option remplie. */
    @Test
    fun bareStartOnStdio() {
        val outcome = parseArguments(emptyList())
        val launch = assertIs<CliOutcome.Launch>(outcome, "sans argument, on démarre")
        assertNull(launch.options.port, "port null = stdio par défaut")
        assertNull(launch.options.projectRoot, "aucune racine imposée")
        assertTrue(launch.options.sourceRoots.isEmpty(), "aucune source additionnelle")
        assertTrue(launch.options.classpathJars.isEmpty(), "aucun jar")
        assertNull(launch.options.androidJar, "aucun android.jar")
        assertNull(launch.options.jdkHome, "aucun jdk-home")
        assertNull(launch.options.compliance, "compliance moteur par défaut")
        assertNull(launch.options.logFile, "journal par défaut (stderr)")
    }

    /** stdio explicite : l'option existe pour auto-documenter les scripts. */
    @Test
    fun explicitStdio() {
        val outcome = parseArguments(listOf("--stdio"))
        val launch = assertIs<CliOutcome.Launch>(outcome)
        assertTrue(launch.options.stdio, "--stdio rend le transport explicite")
    }

    /** --port accepte les deux formes et la borne 0 (port libre). */
    @Test
    fun portBySpaceAndByEquals() {
        for (args in listOf(listOf("--port", "4444"), listOf("--port=4444"))) {
            val launch = assertIs<CliOutcome.Launch>(parseArguments(args))
            assertEquals(4444, launch.options.port, "args=$args")
        }
        val zero = assertIs<CliOutcome.Launch>(parseArguments(listOf("--port", "0")))
        assertEquals(0, zero.options.port, "0 = port libre choisi par le système")
    }

    /** --port refuse le non-numérique et le hors-plage, avec message. */
    @Test
    fun invalidPortRejected() {
        val textual = assertIs<CliOutcome.UsageError>(parseArguments(listOf("--port", "abc")))
        assertTrue("abc" in textual.message, "le message cite la valeur fautive : ${textual.message}")
        val outOfRange = assertIs<CliOutcome.UsageError>(parseArguments(listOf("--port", "70000")))
        assertTrue("70000" in outOfRange.message, "le message cite le port hors plage")
        assertIs<CliOutcome.UsageError>(parseArguments(listOf("--port")))
    }

    /** --jar est cumulative et conserve l'ordre annoncé. */
    @Test
    fun jarAccumulatesInOrder() {
        val launch = assertIs<CliOutcome.Launch>(
            parseArguments(listOf("--jar", "/a.jar", "--jar=/b.jar", "--jar", "/c.jar")),
        )
        assertEquals(
            listOf("/a.jar", "/b.jar", "/c.jar"),
            launch.options.classpathJars.map { it.toString() },
            "les trois jars dans l'ordre",
        )
    }

    /** --source est cumulative : racines sources additionnelles du projet. */
    @Test
    fun sourceRootsAccumulate() {
        val launch = assertIs<CliOutcome.Launch>(
            parseArguments(listOf("--source", "/app/src/main/java", "--source=/gen")),
        )
        assertEquals(
            listOf("/app/src/main/java", "/gen"),
            launch.options.sourceRoots.map { it.toString() },
        )
    }

    /** --android-jar (unique) et --compliance nourrissent le moteur. */
    @Test
    fun androidJarAndCompliance() {
        val launch = assertIs<CliOutcome.Launch>(
            parseArguments(
                listOf("--android-jar", "/sdk/platforms/android-37.2/android.jar", "--compliance=11"),
            ),
        )
        assertEquals("/sdk/platforms/android-37.2/android.jar", launch.options.androidJar?.toString())
        assertEquals("11", launch.options.compliance, "compliance nourrie")
        val duplicate = assertIs<CliOutcome.UsageError>(
            parseArguments(listOf("--android-jar", "/a.jar", "--android-jar", "/b.jar")),
        )
        assertTrue("unique" in duplicate.message, "--android-jar dupliqué refusé : ${duplicate.message}")
        val badLevel = assertIs<CliOutcome.UsageError>(parseArguments(listOf("--compliance", "7")))
        assertTrue("compliance" in badLevel.message, "compliance hors plage refusée")
    }

    /** --racine, --jdk-home et --journal acceptent les deux formes. */
    @Test
    fun pathsBySpaceAndByEquals() {
        val launch = assertIs<CliOutcome.Launch>(
            parseArguments(
                listOf("--racine", "/projets/demo", "--jdk-home=/opt/jdk21", "--journal", "/tmp/l.log"),
            ),
        )
        assertEquals("/projets/demo", launch.options.projectRoot?.toString())
        assertEquals("/opt/jdk21", launch.options.jdkHome?.toString())
        assertEquals("/tmp/l.log", launch.options.logFile?.toString())
    }

    /** Un argument inconnu est refusé, message qui le cite. */
    @Test
    fun unknownArgumentRejected() {
        val error = assertIs<CliOutcome.UsageError>(parseArguments(listOf("--port=9", "--verbose")))
        assertTrue("--verbose" in error.message, "le message cite l'argument inconnu : ${error.message}")
    }

    /** --stdio et --port ensemble : contradiction refusée. */
    @Test
    fun contradictoryTransportsRejected() {
        val error = assertIs<CliOutcome.UsageError>(parseArguments(listOf("--stdio", "--port", "4444")))
        assertTrue("stdio" in error.message && "port" in error.message, "le message nomme les deux transports")
    }

    /** L'aide court-circuite : un --aide au milieu d'autres options gagne. */
    @Test
    fun helpOverridesEverything() {
        val outcome = parseArguments(listOf("--port", "4444", "--aide", "--jar", "/a.jar"))
        assertIs<CliOutcome.HelpRequested>(outcome, "--aide prime sur le reste")
    }

    /** Une option à valeur en DERNIER argument (valeur absente) est refusée. */
    @Test
    fun missingValueRejected() {
        for (option in listOf("--racine", "--source", "--jar", "--android-jar", "--jdk-home", "--compliance", "--journal")) {
            assertIs<CliOutcome.UsageError>(parseArguments(listOf(option)), "« $option » sans valeur")
        }
    }
}


// ---- Lot 3 (refonte fournisseur d'espace de travail) : l'option --forge ----

/** --forge <projet> est acceptée et portée par les options. */
@Test
fun forgeRootAccepted() {
    val outcome = parseArguments(listOf("--forge", "/workspaces/monapp"))
    val launch = outcome as? CliOutcome.Launch ?: return kotlin.test.fail("--forge attendu : $outcome")
    kotlin.test.assertEquals(java.nio.file.Path.of("/workspaces/monapp"), launch.options.forgeRoot)
}

/** --forge est EXCLUSIVE avec le nourrissage figé (--jar/--source/--android-jar), code refus. */
@Test
fun forgeExclusiveWithFrozenFeeding() {
    for (mixed in listOf(
        listOf("--forge", "/p", "--jar", "a.jar"),
        listOf("--forge", "/p", "--source", "/s"),
        listOf("--forge", "/p", "--android-jar", "android.jar"),
    )) {
        val outcome = parseArguments(mixed)
        kotlin.test.assertTrue(
            outcome is CliOutcome.UsageError,
            "mélange --forge + nourrissage figé attendu en erreur d'usage : $outcome",
        )
    }
}

/** --forge sans valeur est refusée. */
@Test
fun forgeWithoutValueRefused() {
    val outcome = parseArguments(listOf("--forge"))
    kotlin.test.assertTrue(outcome is CliOutcome.UsageError, "valeur manquante attendue : $outcome")
}
