package jo.lspxml.launcher

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Tests de l'analyse de la ligne de commande du lanceur `lspxml`
 * ([parseArguments]) — l'étape « autonomie des serveurs »
 * (refonte/autonomie-serveurs), miroir des suites de lspjava/lspkotlin.
 *
 * Le contrat testé : l'analyse est PURE (aucune E/S, aucune exception),
 * chaque option admet les deux formes (`--option valeur` et
 * `--option=valeur`), `--source` et `--aar` sont cumulatives, et toute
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
        assertNull(launch.options.platformDir, "aucune plateforme")
        assertTrue(launch.options.dependencyAars.isEmpty(), "aucun AAR")
        assertNull(launch.options.logFile, "journal par défaut (stderr)")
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

    /** Le NOURRISSAGE : --racine, --source (cumulatif), --platform (unique), --aar (cumulatif). */
    @Test
    fun feedingOptionsParsed() {
        val launch = assertIs<CliOutcome.Launch>(
            parseArguments(
                listOf(
                    "--racine", "/projets/app/src/main",
                    "--source", "/projets/app/src/debug",
                    "--source=/gen",
                    "--platform", "/sdk/platforms/android-37.2",
                    "--aar", "/caches/appcompat.aar",
                    "--aar=/caches/material.aar",
                ),
            ),
        )
        assertEquals("/projets/app/src/main", launch.options.projectRoot?.toString())
        assertEquals(
            listOf("/projets/app/src/debug", "/gen"),
            launch.options.sourceRoots.map { it.toString() },
        )
        assertEquals("/sdk/platforms/android-37.2", launch.options.platformDir?.toString())
        assertEquals(
            listOf("/caches/appcompat.aar", "/caches/material.aar"),
            launch.options.dependencyAars.map { it.toString() },
        )
    }

    /** --platform est unique : un doublon est refusé. */
    @Test
    fun duplicatePlatformRejected() {
        val error = assertIs<CliOutcome.UsageError>(
            parseArguments(listOf("--platform", "/p1", "--platform", "/p2")),
        )
        assertTrue("unique" in error.message, "--platform dupliqué refusé : ${error.message}")
    }

    /** Un argument inconnu est refusé, message qui le cite. */
    @Test
    fun unknownArgumentRejected() {
        val error = assertIs<CliOutcome.UsageError>(parseArguments(listOf("--port=9", "--jdk-home")))
        assertTrue(
            "--jdk-home" in error.message,
            "l'argument Java-only est cité comme inconnu : ${error.message}",
        )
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
        val outcome = parseArguments(listOf("--port", "4444", "--aide", "--aar", "/a.aar"))
        assertIs<CliOutcome.HelpRequested>(outcome, "--aide prime sur le reste")
    }

    /** Une option à valeur en DERNIER argument (valeur absente) est refusée. */
    @Test
    fun missingValueRejected() {
        for (option in listOf("--racine", "--source", "--platform", "--aar", "--journal")) {
            assertIs<CliOutcome.UsageError>(parseArguments(listOf(option)), "« $option » sans valeur")
        }
    }

// ---- Lot 3-ter (refonte fournisseur) : l'option --forge ----

/** --forge <projet> est acceptée et portée par les options. */
@Test
fun forgeRootAccepted() {
    val outcome = parseArguments(listOf("--forge", "/workspaces/monapp"))
    val launch = outcome as? CliOutcome.Launch
        ?: return kotlin.test.fail("--forge attendu : $outcome")
    kotlin.test.assertEquals(java.nio.file.Path.of("/workspaces/monapp"), launch.options.forgeRoot)
}

/** --forge est EXCLUSIVE avec le nourrissage figé (--source/--platform/--aar). */
@Test
fun forgeExclusiveWithFrozenFeeding() {
    for (mixed in listOf(
        listOf("--forge", "/p", "--source", "/s"),
        listOf("--forge", "/p", "--platform", "/sdk/platforms/android-36"),
        listOf("--forge", "/p", "--aar", "un.aar"),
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
}
