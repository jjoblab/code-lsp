package jo.codeide.lsp.java.lanceur

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests de l'analyse de la ligne de commande du lanceur `lspjava`
 * ([analyserArguments]) — l'étape « autonomie des serveurs »
 * (refonte/autonomie-serveurs).
 *
 * Le contrat testé : l'analyse est PURE (aucune E/S, aucune exception),
 * chaque option admet les deux formes (`--option valeur` et
 * `--option=valeur`), `--jar` est cumulative, et toute entrée incorrecte
 * rend une [ResultatAnalyse.Erreur] dont le message nomme l'argument
 * fautif — jamais de correction silencieuse.
 */
class OptionsLanceurTest {

    /** L'aide se demande par --aide, --help ou -h (portabilité des habitudes). */
    @Test
    fun aideParLesTroisFormes() {
        for (forme in listOf("--aide", "--help", "-h")) {
            val resultat = analyserArguments(listOf(forme))
            assertIs<ResultatAnalyse.Aide>(resultat, "« $forme » doit demander l'aide")
        }
    }

    /** La version se demande par --version ou -V. */
    @Test
    fun versionParLesDeuxFormes() {
        for (forme in listOf("--version", "-V")) {
            val resultat = analyserArguments(listOf(forme))
            assertIs<ResultatAnalyse.Version>(resultat, "« $forme » doit demander la version")
        }
    }

    /** Sans argument : démarrage sur stdio, aucune option remplie. */
    @Test
    fun demarrageNuSurStdio() {
        val resultat = analyserArguments(emptyList())
        val demarrage = assertIs<ResultatAnalyse.Demarrage>(resultat, "sans argument, on démarre")
        assertNull(demarrage.options.port, "port null = stdio par défaut")
        assertNull(demarrage.options.racine, "aucune racine imposée")
        assertTrue(demarrage.options.jars.isEmpty(), "aucun jar")
        assertNull(demarrage.options.jdkHome, "aucun jdk-home")
        assertNull(demarrage.options.journal, "journal par défaut (stderr)")
    }

    /** stdio explicite : l'option existe pour auto-documenter les scripts. */
    @Test
    fun stdioExplicite() {
        val resultat = analyserArguments(listOf("--stdio"))
        val demarrage = assertIs<ResultatAnalyse.Demarrage>(resultat)
        assertTrue(demarrage.options.stdio, "--stdio rend le transport explicite")
    }

    /** --port accepte les deux formes et la borne 0 (port libre). */
    @Test
    fun portParEspaceEtParEgal() {
        for (args in listOf(listOf("--port", "4444"), listOf("--port=4444"))) {
            val demarrage = assertIs<ResultatAnalyse.Demarrage>(analyserArguments(args))
            assertEquals(4444, demarrage.options.port, "args=$args")
        }
        val zero = assertIs<ResultatAnalyse.Demarrage>(analyserArguments(listOf("--port", "0")))
        assertEquals(0, zero.options.port, "0 = port libre choisi par le système")
    }

    /** --port refuse le non-numérique et le hors-plage, avec message. */
    @Test
    fun portInvalideRefuse() {
        val texte = assertIs<ResultatAnalyse.Erreur>(analyserArguments(listOf("--port", "abc")))
        assertTrue("abc" in texte.message, "le message cite la valeur fautive : ${texte.message}")
        val horsPlage = assertIs<ResultatAnalyse.Erreur>(analyserArguments(listOf("--port", "70000")))
        assertTrue("70000" in horsPlage.message, "le message cite le port hors plage")
        assertIs<ResultatAnalyse.Erreur>(analyserArguments(listOf("--port")))
    }

    /** --jar est cumulative et conserve l'ordre annoncé. */
    @Test
    fun jarCumulatifOrdreConservé() {
        val demarrage = assertIs<ResultatAnalyse.Demarrage>(
            analyserArguments(listOf("--jar", "/a.jar", "--jar=/b.jar", "--jar", "/c.jar")),
        )
        assertEquals(
            listOf("/a.jar", "/b.jar", "/c.jar"),
            demarrage.options.jars.map { it.toString() },
            "les trois jars dans l'ordre",
        )
    }

    /** --racine, --jdk-home et --journal acceptent les deux formes. */
    @Test
    fun cheminsParEspaceEtParEgal() {
        val demarrage = assertIs<ResultatAnalyse.Demarrage>(
            analyserArguments(listOf("--racine", "/projets/demo", "--jdk-home=/opt/jdk21", "--journal", "/tmp/l.log")),
        )
        assertEquals("/projets/demo", demarrage.options.racine?.toString())
        assertEquals("/opt/jdk21", demarrage.options.jdkHome?.toString())
        assertEquals("/tmp/l.log", demarrage.options.journal?.toString())
    }

    /** Un argument inconnu est refusé, message qui le cite. */
    @Test
    fun argumentInconnuRefuse() {
        val erreur = assertIs<ResultatAnalyse.Erreur>(analyserArguments(listOf("--port=9", "--verbose")))
        assertTrue("--verbose" in erreur.message, "le message cite l'argument inconnu : ${erreur.message}")
    }

    /** --stdio et --port ensemble : contradiction refusée. */
    @Test
    fun transportsContradictoiresRefuses() {
        val erreur = assertIs<ResultatAnalyse.Erreur>(analyserArguments(listOf("--stdio", "--port", "4444")))
        assertTrue("stdio" in erreur.message && "port" in erreur.message, "le message nomme les deux transports")
    }

    /** L'aide court-circuite : un --aide au milieu d'autres options gagne. */
    @Test
    fun aideCourtCircuiteTout() {
        val resultat = analyserArguments(listOf("--port", "4444", "--aide", "--jar", "/a.jar"))
        assertIs<ResultatAnalyse.Aide>(resultat, "--aide prime sur le reste")
    }

    /** Une option à valeur en DERNIER argument (valeur absente) est refusée. */
    @Test
    fun valeurManquanteRefusee() {
        for (option in listOf("--racine", "--jar", "--jdk-home", "--journal")) {
            assertIs<ResultatAnalyse.Erreur>(analyserArguments(listOf(option)), "« $option » sans valeur")
        }
    }
}
