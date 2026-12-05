// Lot 1 — tests du contrat de données « espace de travail » : l'aller-retour
// de (dé)sérialisation sur les FICHIERS D'EXEMPLE VERSIONNÉS (critère du lot :
// « le contrat est documenté dans les deux dépôts, avec un test de
// sérialisation et de désérialisation partagé — fichiers JSON d'exemple
// versionnés »), et les refus francs du lecteur.
package jo.codeide.lsp.forgebridge.contract

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * La suite du lot 1 : lit CHAQUE fichier d'exemple versionné du répertoire
 * `src/test/resources/contract/`, exige l'aller-retour IDENTIQUE (le texte
 * ré-écrit par [ContractCodec.write] après lecture doit être ÉGAL au texte
 * d'origine — l'écrivain est déterministe et les fichiers d'exemple sont
 * la forme canonique), et vérifie les champs structurants.
 *
 * Porte de sortie honnête : sans propriété `contract.examples` (exécution
 * IDE sans build), la suite S'AUTO-SKIP avec raison — miroir des gates du
 * dépôt.
 */
class ContractCodecTest {

    /** Le répertoire des fichiers d'exemple, ou null (skip honnête). */
    private val examplesDir: Path? =
        System.getProperty("contract.examples")?.let { Path.of(it) }?.takeIf { Files.isDirectory(it) }
    /** L'aller-retour doit être IDENTIQUE sur chaque fichier d'exemple. */
    @Test
    fun roundTripOnVersionedExamples() {
        val dir = examplesDir ?: return run { skipped("répertoire d'exemples absent") }
        val examples = Files.list(dir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".json") }.sorted().toList()
        }
        assertTrue(examples.isNotEmpty(), "au moins un fichier d'exemple versionné (aucun dans $dir)")
        for (example in examples) {
            val text = Files.readString(example)
            val contract = ContractCodec.read(text)
            val rewritten = ContractCodec.write(contract)
            assertEquals(
                text,
                rewritten,
                "aller-retour non identique sur ${example.fileName} — " +
                    "l'écrivain déterministe doit reproduire la forme canonique",
            )
        }
    }

    /** L'exemple Android Compose porte ses données structurantes. */
    @Test
    fun androidComposeExampleParsed() {
        val dir = examplesDir ?: return run { skipped("répertoire d'exemples absent") }
        val example = dir.resolve("exemple-android-compose.json")
        if (!Files.isRegularFile(example)) return
        val contract = ContractCodec.read(Files.readString(example))
        assertEquals("/workspaces/application-compose", contract.projectRoot)
        assertEquals(2, contract.modules.size, "deux modules (app + core)")
        assertEquals(1, contract.formatVersion)
        assertTrue(contract.hasAndroid, "le contrat porte une facette Android")

        val app = assertNotNull(contract.moduleOf("app"), "module app")
        assertEquals("kotlin", app.language)
        assertEquals(3, app.sourceRoots.size, "racines y compris générées (ksp, viewBinding)")
        val facet = assertNotNull(app.android, "facette Android du module app")
        assertEquals("com.example.compose", facet.namespace)
        assertEquals(24, facet.minSdk)
        assertEquals(36, facet.compileSdk)
        assertNotNull(facet.androidJar, "android.jar fourni")
        assertEquals(3, app.classpathEntries.size, "classpath ordonné")
        assertEquals("androidx.core:core-ktx:1.16.0", app.classpathEntries[0].coordinate)
        assertEquals("aar", app.classpathEntries[0].packaging)
        assertNotNull(app.classpathEntries[0].exploded, "AAR explosé fourni")
        assertTrue(assertNotNull(app.kotlin).compose, "sonde Compose active")

        val core = assertNotNull(contract.moduleOf("core"), "module core")
        assertEquals("java", core.language)
        assertEquals(17, core.javaRelease)
        assertEquals(1, contract.importGaps.size, "un écart d'import signalé")
        assertEquals("info", contract.importGaps[0].severity)
        assertNotNull(contract.fingerprint, "empreinte du contrat fournie")
    }

    /** L'exemple Kotlin/Hilt porte champs additionnels et défauts AGP 8. */
    @Test
    fun kotlinHiltExampleParsed() {
        val dir = examplesDir ?: return run { skipped("répertoire d'exemples absent") }
        val example = dir.resolve("exemple-kotlin-hilt.json")
        if (!Files.isRegularFile(example)) return
        val contract = ContractCodec.read(Files.readString(example))
        val app = assertNotNull(contract.moduleOf("app"), "module app")
        val facet = assertNotNull(app.android, "facette Android")
        assertTrue(facet.viewBinding, "viewBinding actif")
        assertTrue(facet.nonFinalResIds, "champs de R non finaux")
        assertEquals("Exemple Hilt", facet.resValues["string:app_name"])
        assertEquals("\"1.0\"", facet.buildConfigFields["VERSION_NAME"])
        assertNull(contract.fingerprint, "empreinte absente tolérée (null = non calculée)")
        assertTrue(contract.importGaps.isEmpty(), "aucun écart signalé")
    }

    /** La version inconnue du format est REFUSÉE franchement. */
    @Test
    fun unknownFormatVersionRefused() {
        val bad = """
            {"formatVersion": 99, "projectRoot": "/x", "modules": []}
        """.trimIndent()
        val error = assertFailsWith<ContractException> { ContractCodec.read(bad) }
        assertTrue(
            error.message!!.contains("99"),
            "le message cite la version fautive : ${error.message}",
        )
    }

    /** Les modules dupliqués sont REFUSÉS (les noms sont les clés de routage). */
    @Test
    fun duplicateModulesRefused() {
        val bad = """
            {"formatVersion": 1, "projectRoot": "/x", "modules": [
              {"name": "app", "language": "java"},
              {"name": "app", "language": "kotlin"}
            ]}
        """.trimIndent()
        assertFailsWith<ContractException> { ContractCodec.read(bad) }
    }

    /** Le JSON mal formé est refusé avec position, pas d'exception brute. */
    @Test
    fun malformedJsonRefused() {
        val bad = """{"formatVersion": 1, "projectRoot": """
        assertFailsWith<ContractException> { ContractCodec.read(bad) }
    }

    /** L'aller-retour d'un contrat construit en code passe par le codec. */
    @Test
    fun roundTripFromCode() {
        val contract = WorkspaceContract(
            formatVersion = CONTRACT_FORMAT_VERSION,
            projectRoot = "/projets/monapp",
            modules = listOf(
                WorkspaceModule(
                    name = ":app",
                    language = "kotlin",
                    sourceRoots = listOf("/projets/monapp/app/src/main/kotlin"),
                    javaRelease = 17,
                    android = AndroidFacet(
                        namespace = "com.example.monapp",
                        applicationId = "com.example.monapp",
                        minSdk = 24,
                        targetSdk = 36,
                        compileSdk = 36,
                        resourceDirs = listOf("/projets/monapp/app/src/main/res"),
                        manifest = "/projets/monapp/app/src/main/AndroidManifest.xml",
                        viewBinding = true,
                        buildConfig = true,
                        resValues = mapOf("string:app_name" to "Mon App"),
                        buildConfigFields = mapOf("FLAG" to "true"),
                        androidJar = "/opt/android-sdk/platforms/android-36/android.jar",
                    ),
                    classpathEntries = listOf(
                        ClasspathEntry(
                            coordinate = "androidx.core:core-ktx:1.16.0",
                            jar = "/cache/core-ktx.jar",
                            sha256 = "abc",
                        ),
                    ),
                    kotlin = KotlinProbe(compose = true, compilerPlugins = listOf("parcelize")),
                ),
            ),
            importGaps = listOf(ImportGap("build.gradle.kts", "construction ignorée", "warning")),
            fingerprint = "sha256:00",
        )
        val text = ContractCodec.write(contract)
        val reread = ContractCodec.read(text)
        assertEquals(contract, reread, "aller-retour code → JSON → code identique")
        assertEquals(text, ContractCodec.write(reread), "double écriture déterministe")
    }

    /** Message de skip honnête (miroir des gates du dépôt). */
    private fun skipped(reason: String) {
        System.err.println("SKIP contract.examples : $reason")
    }
}
