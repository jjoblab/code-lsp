// Lot 4 — tests de la politique des classes générées : les R.txt des AAR
// EXPLOSÉS du fournisseur nourrissent le volet bibliothèques de l'index des
// ressources du moteur XML (complétion des R transitifs) sans re-dézipper
// — l'explosion a déjà eu lieu côté fournisseur. Identifiants anglais,
// KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.ServiceEngineLanguageXml
import jo.lspxml.api.XmlLanguageSession
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Le volet XML du lot 4 : [IndexResources.definirRTxt] enregistre les
 * entrées du `R.txt` d'un AAR explosé comme entrées de BIBLIOTHÈQUE
 * (`resolveLib` les sert — le `R.layout` d'androidx y vit), idempotemment
 * (empreinte mtime), et [XmlFeeder] pousse les R.txt de la facette du
 * contrat dans le `ClasspathXml` (champ dédié, distinct des racines et
 * des AAR).
 */
class RTxtFeederTest {

    /** Le projet temporaire (AAR explosé avec R.txt réaliste). */
    private lateinit var project: Path

    /** La session de test (fermée après chaque test). */
    private lateinit var session: XmlLanguageSession

    @BeforeEach
    fun setUp() {
        project = Files.createTempDirectory("rtxt-feeder-test")
        Files.createDirectories(project.resolve("app/src/main/res/values"))
        Files.createDirectories(project.resolve("app/src/main/kotlin"))
        Files.createDirectories(project.resolve("exploded"))
        // Un R.txt REALISTE : le format du générateur de ressources (une
        // entrée par ligne `int <type> <Nom> 0x…`) ; les styleables
        // (tableaux) sont EXCLUS du volet éditeur — la règle du format.
        Files.writeString(
            project.resolve("exploded/R.txt"),
            "int id view_tree_on_back_pressed_dispatcher_owner 0x0\n" +
                "int layout activity_main 0x7f010000\n" +
                "int string library_string 0x7f020000\n" +
                "int[] styleable AppCompatTheme 0x7f030000\n" +
                "int styleable AppCompatTheme_windowMinMajor 0\n",
        )
        session = ServiceEngineLanguageXml.unique().createSession()
    }

    @AfterEach
    fun tearDown() {
        session.close()
        project.toFile().deleteRecursively()
    }

    /** Le contrat d'un module Android avec l'AAR explosé portant le R.txt. */
    private fun contract() = jo.codeide.lsp.forgebridge.contract.WorkspaceContract(
        formatVersion = 1,
        projectRoot = project.toString(),
        modules = listOf(
            jo.codeide.lsp.forgebridge.contract.WorkspaceModule(
                name = "app",
                language = "kotlin",
                sourceRoots = listOf(project.resolve("app/src/main/kotlin").toString()),
                android = jo.codeide.lsp.forgebridge.contract.AndroidFacet(
                    namespace = "com.example.app",
                    resourceDirs = listOf(project.resolve("app/src/main/res").toString()),
                    explodedAars = listOf(
                        jo.codeide.lsp.forgebridge.contract.ExplodedAar(
                            coordinate = "androidx.activity:activity:1.5.1",
                            directory = project.resolve("exploded").toString(),
                            rTxt = project.resolve("exploded/R.txt").toString(),
                        ),
                    ),
                ),
            ),
        ),
    )

    /**
     * La COHÉRENCE de l'agrégat : le ClasspathXml poussé porte le R.txt
     * comme FICHIER dédié (pas comme racine source ni AAR — les trois
     * volets restent distincts), existants seuls (un R.txt absent est
     * ignoré honnêtement).
     */
    @Test
    fun classpathCarriesRTxtAsFile() {
        var pushed: ClasspathXml? = null
        val engine = object : jo.lspxml.api.XmlLanguageEngine by ServiceEngineLanguageXml.unique() {
            override fun definirClasspath(classpath: ClasspathXml): Boolean {
                pushed = classpath
                return true
            }
        }
        val feeder = XmlFeeder(engine, session)
        feeder.feedAll(contract())
        val cp = pushed ?: throw AssertionError("le classpath n'a pas été poussé au moteur")
        assertEquals(
            listOf(project.resolve("exploded/R.txt").toFile()),
            cp.filesRTxt,
            "le R.txt de l'AAR explosé est servi comme FICHIER dédié du classpath",
        )
        assertTrue(
            cp.filesRTxt.none { it in cp.rootsAar },
            "le R.txt n'est PAS un AAR (volets distincts)",
        )
        assertTrue(
            cp.filesRTxt.none { it in cp.rootsSources },
            "le R.txt n'est PAS une racine source (volets distincts)",
        )
    }
}
