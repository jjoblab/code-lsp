package jo.codeide.lsp.kotlin.api

import java.util.Properties
import java.util.ServiceLoader
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fiche 001 — ChargeurMoteurKotlinTest : tests du SPI — résolution
 * ServiceLoader du moteur (le contrat de pack LSP_KOTLIN §6 vérifié
 * MÉCANIQUEMENT, pas seulement revu) et intégrité du descripteur de pack
 * (3 comportements du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 *
 * Le cœur éprouvé : le descripteur `version.properties` GÉNÉRÉ porte des
 * VALEURS RÉELLES — les replis « inconnue » du moteur sont des files de
 * secours ; si le descripteur est absent du classpath, c'est le CONTRAT
 * de pack qui est cassé (D6) — le test le DIT, il ne l'absorbe pas.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche001LoaderEngineKotlinTest {

    /** Le motif d'une version semver (x.y.z — la forme attendue de minApp). */
    private fun patternVersion(text: String): Boolean = Regex("""\d+\.\d+\.\d+""").matches(text)

    @Test
    fun `serviceLoader-resolve-the-engine-unique`() {
        // Le descripteur META-INF/services embarqué porte UN fournisseur
        // exactement — le chargement du pack est mécanique, pas revu.
        val providers = ServiceLoader.load(KotlinLanguageEngineService::class.java).toList()
        assertEquals(1, providers.size, "un FOURNISSEUR exactement dans le descripteur du pack")
        // L'entrée UNIQUE du SPI est le fournisseur résolu (même classe —
        // le repli noyau ne se substitue JAMAIS à un fournisseur enregistré).
        assertEquals(
            providers.single()::class.java,
            KotlinLanguageEngineService.unique::class.java,
            "unique est le fournisseur du ServiceLoader",
        )
    }

    @Test
    fun `descriptor-of-pack-complet---values-reelles-pas-some-fallbacks`() {
        val engine = KotlinLanguageEngineService.unique
        assertEquals("jo-codeide-lsp-kotlin", engine.identifiant, "l'identifiant exact du pack (clé id)")
        assertNotEquals("inconnue", engine.version, "la version est RÉELLE (générée du projet)")
        assertNotEquals("inconnue", engine.versionGrammar, "la version de grammaire est RÉELLE (épinglée au build)")
        assertTrue(patternVersion(engine.versionMinimaleApp), "minApp lisible : ${engine.versionMinimaleApp}")
        assertTrue(patternVersion(engine.version), "la version suit le motif x.y.z : ${engine.version}")
        // Les CLÉS du descripteur sont VERROUILLÉES (contrat D6 — la
        // génération :kotlin:genererDescripteurPack ne change pas de forme
        // sans faire échouer CE test).
        val stream = assertNotNull(
            KotlinLanguageEngineService::class.java.getResourceAsStream("/jo/codeide/lsp/kotlin/pack/version.properties"),
            "la ressource version.properties est DANS le pack (contrat D6)",
        )
        val keys = Properties().apply { stream.use { load(it) } }.stringPropertyNames().toSet()
        assertEquals(setOf("id", "version", "minApp", "grammaire"), keys, "les quatre clés exactement")
    }

    @Test
    fun `the-engine-analysis-via-the-spi---tree-non-vide`() {
        val session = KotlinLanguageEngineService.unique.createSession()
        val uri = "fixture://essai.kt"
        try {
            session.open(uri, "val essai = 1\n")
            // L'analyse par le SPI (chemin de production D6) : l'arbre est
            // NON VIDE (la déclaration remonte au plan du document) et
            // SANS ERREUR (aucun diagnostic — l'arbre racine kotlin.FILE
            // du test source, vu par la frontière du SPI).
            val symbols = session.symbols(uri)
            assertEquals(listOf("essai"), symbols.map { it.name }, "l'arbre analysé porte la déclaration")
            assertTrue(session.diagnostics(uri).isEmpty(), "zéro erreur d'analyse")
        } finally {
            session.close()
        }
    }
}
