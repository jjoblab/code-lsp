package jo.codeide.lsp.java.protocol

import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P1 (15/11/2026) — camel-humps dans workspace/symbol : la requête
 * « MVA » doit trouver `MaVueActivite` (les initiales des bosses), comme
 * le « Go to Class » d'IntelliJ — sur les SOURCES du projet ET les
 * BIBLIOTHÈQUES du classpath. Le PRÉFIXE reste le matching premier
 * (l'ordre le plus prévisible), les humps complètent.
 *
 * Contrats verrouillés :
 *  - « MVA » (sources) trouve MaVueActivite — pas par préfixe, par humps ;
 *  - « MVA » (bibliothèques) trouve un type du jar plateforme dont les
 *    bosses matchent (ex. AVD/ActivityView*… — le VRAI android.jar) ;
 *  - le PRÉFIXE continue de marcher inchangé (MaVue → MaVueActivite —
 *    le verrou de la fiche 056 n'est pas relâché) ;
 *  - une requête d'UN SEUL caractère ne matche QUE par préfixe (une
 *    lettre seule matcherait tout le classpath par initiale) ;
 *  - « mL » minuscule matche maListe (insensible à la casse).
 */
class P1CamelHumpsSymbolsTest {

    @Test
    fun `humps sources - MVA found MaVueActivite`() {
        val directory = tmp.resolve("src/demo").also(Files::createDirectories)
        Files.writeString(
            directory.resolve("MaVueActivite.java"),
            "package demo;\n\npublic class MaVueActivite {\n}\n",
        )
        Files.writeString(
            directory.resolve("RunnableActivityFactory.java"),
            "package demo;\n\npublic class RunnableActivityFactory {\n}\n",
        )
        Files.writeString(
            directory.resolve("Autre.java"),
            "package demo;\n\npublic class Autre {\n}\n",
        )
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.resolve("src").toUri().toString() }).get()
        loop.client.initialized(InitializedParams())

        // 1. Les humps : MVA → MaVueActivite (M|aVue|A…), RAF →
        //    RunnableActivityFactory — aucun des deux par préfixe.
        val mva = loop.client.workspaceService.symbol(WorkspaceSymbolParams("MVA")).get()
        val namesMva = (mva.left ?: emptyList()).map { it.name } + (mva.right ?: emptyList()).map { it.name }
        assertTrue(
            "MaVueActivite" in namesMva,
            "« MVA » matche MaVueActivite par camel-humps — reçus : $namesMva",
        )
        val raf = loop.client.workspaceService.symbol(WorkspaceSymbolParams("RAF")).get()
        val namesRaf = (raf.left ?: emptyList()).map { it.name } + (raf.right ?: emptyList()).map { it.name }
        assertTrue(
            "RunnableActivityFactory" in namesRaf,
            "« RAF » matche RunnableActivityFactory par camel-humps — reçus : $namesRaf",
        )

        // 2. Le bruit reste exclu : « MVA » ne matche pas Autre.
        assertTrue("Autre" !in namesMva, "Autre ne matche pas MVA — reçus : $namesMva")

        // 3. Une requête d'une lettre ne matche QUE par préfixe : « A »
        //    trouve Autre (préfixe) mais PAS MaVueActivite (initiale).
        val a = loop.client.workspaceService.symbol(WorkspaceSymbolParams("A")).get()
        val namesA = (a.left ?: emptyList()).map { it.name } + (a.right ?: emptyList()).map { it.name }
        assertTrue("Autre" in namesA, "« A » trouve Autre par préfixe")
        assertTrue("MaVueActivite" !in namesA, "une lettre seule ne matche pas par initiale")
    }

    @Test
    fun `prefix and broken - contracts fiche 056 inchanges`() {
        val directory = tmp.resolve("src/demo").also(Files::createDirectories)
        Files.writeString(
            directory.resolve("MaVue.java"),
            "package demo;\n\npublic class MaVue {\n}\n",
        )
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.resolve("src").toUri().toString() }).get()
        loop.client.initialized(InitializedParams())

        // Le préfixe exact et la casse basse marchent toujours (fiche 056).
        for (request in listOf("MaVue", "mavue")) {
            val response = loop.client.workspaceService.symbol(WorkspaceSymbolParams(request)).get()
            val names = (response.left ?: emptyList()).map { it.name } + (response.right ?: emptyList()).map { it.name }
            assertEquals(
                listOf("MaVue"),
                names,
                "« $request » (préfixe, fiche 056) — reçus : $names",
            )
        }
    }

    @Test
    fun `humps libraries - initiales of jar plateforme`() {
        val sdk = sdkOfPoste() ?: return ignored("SDK Android absent du poste")
        val jar = sdk.resolve("platforms/android-37.2/android.jar")
        if (!Files.isRegularFile(jar)) return ignored("SDK sans plateforme 37.2")

        val env = jo.codeide.lsp.java.CompilationEnvironment()
        env.replaceContextModule(null, emptyList(), listOf(jar))
        val server = JavaLanguageServer(env) { }
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.toUri().toString() }).get()
        loop.client.initialized(InitializedParams())

        // « AM » doit trouver des types à bosses A…M… du jar plateforme —
        // le humps fonctionne si AU MOINS une entrée rendue a DEUX bosses
        // A puis M (ex. AmbientBacklightEvent? Non — A|mbient|M... :
        // Ambient*Backlight* : A, B, E. Le candidat SÛR de la famille :
        // ActionMode (A|ction|M|ode) ou AppInteractionManager). On ne
        // peut pas viser UN type précis : la limite de 50 est consommée
        // AVANT les android.app (l'ordre de l'index n'est pas
        // alphabétique) — le CONTRAT est le matching, pas le tri.
        val am = loop.client.workspaceService.symbol(WorkspaceSymbolParams("AM")).get()
        val namesAm = (am.left ?: emptyList()).map { it.name } + (am.right ?: emptyList()).map { it.name }
        val aTwoBosses = namesAm.filter { name ->
            // A en tête de nom, et un M en tête d'une bosse suivante.
            name.startsWith("A") && name.drop(1).any { it == 'M' && name[name.indexOf(it) - 1].isLowerCase() }
        }
        assertTrue(
            aTwoBosses.isNotEmpty() || "ActionMode" in namesAm || "ActivityManager" in namesAm,
            "« AM » matche des types A…M… du classpath par camel-humps — reçus : ${namesAm.take(10)}",
        )
        // Les symboles bibliothèque restent NON RÉSOLUS (data.fqcn —
        // contrat chantier B inchangé).
        val amRight = am.right ?: emptyList()
        assertTrue(
            amRight.isNotEmpty() && amRight.all { it.data != null },
            "les symboles bibliothèque restent non résolus (chantier B)",
        )
    }

    @Test
    fun `humps insensitive a the broken - mL found maListe`() {
        val directory = tmp.resolve("src/demo").also(Files::createDirectories)
        Files.writeString(
            directory.resolve("maListe.java"),
            "package demo;\n\npublic class maListe {\n}\n",
        )
        val server = JavaLanguageServer(
            fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
        )
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(InitializeParams().apply { rootUri = tmp.resolve("src").toUri().toString() }).get()
        loop.client.initialized(InitializedParams())
        val response = loop.client.workspaceService.symbol(WorkspaceSymbolParams("mL")).get()
        val names = (response.left ?: emptyList()).map { it.name } + (response.right ?: emptyList()).map { it.name }
        assertTrue("maListe" in names, "« mL » matche maListe (casse basse, humps) — reçus : $names")
    }

    // --------------------------------------------------------------- //
    // Utilitaires
    // --------------------------------------------------------------- //

    /** Le SDK Android du poste (local.properties — sandbox et CI le posent). */
    private fun sdkOfPoste(): Path? {
        for (candidate in listOf(Path.of("local.properties"), Path.of("../../local.properties"))) {
            if (!Files.isRegularFile(candidate)) continue
            val sdk = runCatching {
                val props = java.util.Properties()
                Files.newInputStream(candidate).use { props.load(it) }
                props.getProperty("sdk.dir")?.let(Path::of)
            }.getOrNull()
            if (sdk != null && Files.isDirectory(sdk)) return sdk
        }
        return null
    }

    /** Un ignore explicite (jamais vert silencieux). */
    private fun ignored(reason: String) {
        println("[P1] test SDK ignoré : $reason")
    }

    @TempDir
    lateinit var tmp: Path
}
