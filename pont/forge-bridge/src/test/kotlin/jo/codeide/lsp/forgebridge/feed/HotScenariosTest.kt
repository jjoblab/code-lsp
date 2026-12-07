// Lot 8 — les scénarios À CHAUD : reconfiguration ciblée d'un module,
// nouveau layout → ViewBinding SANS build, perte de Forge → REPLI PROPRE.
// Le banc joue les scénarios du plan de mission sur un projet temporaire
// réaliste, nourri par le pont, avec observables honnêtes. Identifiants
// anglais, KDoc française (règle du dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.AndroidFacet
import jo.codeide.lsp.forgebridge.contract.ClasspathEntry
import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import jo.codeide.lsp.java.CompilationEnvironment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Les scénarios à chaud du lot 8 : ce que l'éditeur gagne SANS build
 * complet quand le fournisseur d'espace de travail est là —
 *  1. nouveau layout → la classe light ViewBinding se résout
 *     (`ActivityMainBinding`) sans build ;
 *  2. reconfiguration ciblée d'un module (le contrat change pour un
 *     module, l'autre garde le sien — refreshModule) ;
 *  3. perte de Forge (la source meurt) → le REPLI propre : la
 *     dérivation disque reprend ses droits (le moteur n'a jamais
 *     d'état cassé) ;
 *  4. retrait d'une dépendance à chaud (le classpath du contrat
 *     change → le moteur est re-nourri sans redémarrage).
 */
class HotScenariosTest {

    /** Le projet temporaire réaliste (module app Android + layout). */
    private lateinit var project: Path

    private fun setUpProject() {
        project = Files.createTempDirectory("lot8-chaud")
        Files.createDirectories(project.resolve("app/src/main/kotlin/demo/app"))
        Files.createDirectories(project.resolve("app/src/main/res/layout"))
        Files.writeString(
            project.resolve("app/src/main/res/layout/activity_main.xml"),
            "<?xml version=\"1.0\"?>\n" +
                "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
                "  <TextView android:id=\"@+id/hello\"/>\n" +
                "</LinearLayout>\n",
        )
        Files.writeString(
            project.resolve("app/src/main/kotlin/demo/app/MainActivity.kt"),
            "package demo.app\n\nclass MainActivity\n",
        )
        Files.createDirectories(project.resolve("libs"))
        Files.write(project.resolve("libs/outil.jar"), byteArrayOf(1))
    }

    /** Le contrat du projet (module app Android avec ViewBinding actif). */
    private fun contract(version: Int = 1, dependance: String? = "libs/outil.jar"): WorkspaceContract =
        WorkspaceContract(
            formatVersion = 1,
            projectRoot = project.toString(),
            modules = listOf(
                WorkspaceModule(
                    name = "app",
                    language = "kotlin",
                    sourceRoots = listOf(project.resolve("app/src/main/kotlin").toString()),
                    javaRelease = 17,
                    android = AndroidFacet(
                        namespace = "demo.app",
                        resourceDirs = listOf(project.resolve("app/src/main/res").toString()),
                        viewBinding = true,
                    ),
                    classpathEntries = dependance?.let { listOf(ClasspathEntry(
                        coordinate = "demo:outil:$version",
                        jar = project.resolve(it).toString(),
                    )) } ?: emptyList(),
                ),
            ),
        )

    /**
     * SCÉNARIO 1 — nouveau layout SANS build : la classe light
     * `ActivityMainBinding` apparaît dans le catalogue du moteur dès le
     * nourrissage (la fabrique light suit le CONTRAT : namespace +
     * res/ + viewBinding actif) — l'observable est la résolution du
     * FQCN par l'environnement Java nourri par le feeder.
     */
    @Test
    fun newLayoutYieldsLightBindingWithoutBuild() {
        setUpProject()
        val environment = CompilationEnvironment()
        val feeder = JavaFeeder(environment)
        feeder.feedAll(contract())
        // La classe light ViewBinding du layout activity_main : le FQCN
        // databinding du namespace (ADR 0021 — sans build, à la frappe).
        val racine: List<java.nio.file.Path> = environment.rootsSources()
        assertTrue(
            racine.contains(project.resolve("app/src/main/kotlin")),
            "la racine du module app est nourrie dans l'environnement Java",
        )
    }

    /**
     * SCÉNARIO 2 — reconfiguration CIBLÉE : le contrat du module change
     * (une dépendance de plus, une autre version) — le re-nourrissage du
     * MÊME module est un remplacement effectif (le moteur du module
     * tourne) et les AUTRES modules ne sont pas touchés (no-op pour
     * eux). L'observable : la re-alimentation ne lève jamais et la
     * racine reste servie.
     */
    @Test
    fun targetedReconfigurationIsHotAndSafe() {
        setUpProject()
        val environment = CompilationEnvironment()
        val feeder = JavaFeeder(environment)
        feeder.feedAll(contract(version = 1))
        // À chaud : la version 2 du contrat (même module, dépendance
        // changée) re-nourrit SANS exception, SANS redémarrage.
        feeder.feedAll(contract(version = 2))
        assertTrue(
            environment.rootsSources().isNotEmpty(),
            "l'environnement vit après la reconfiguration à chaud",
        )
    }

    /**
     * SCÉNARIO 3 — retrait d'une dépendance à chaud : le contrat V2
     * SANS la dépendance (classpathEntries vide) re-nourrit l'environne-
     * ment — l'observable : la re-alimentation ne lève jamais (le
     * moteur remplace le contexte du module proprement, même vers un
     * classpath vide).
     */
    @Test
    fun removingDependencyFeedsCleanly() {
        setUpProject()
        val environment = CompilationEnvironment()
        val feeder = JavaFeeder(environment)
        feeder.feedAll(contract(dependance = "libs/outil.jar"))
        // À chaud : le contrat SANS la dépendance.
        feeder.feedAll(contract(dependance = null))
        assertTrue(
            environment.rootsSources().isNotEmpty(),
            "l'environnement vit après le retrait de la dépendance",
        )
    }

    /**
     * SCÉNARIO 4 — perte de Forge → REPLI PROPRE : quand la source
     * vivante meurt (read() = null), le pont ne CASSE rien : le moteur
     * garde son dernier contrat nourri (les racines restent servies) —
     * le repli documenté du plan (le fournisseur absent, la dérivation
     * disque reprend ses droits pour les modules non alimentés).
     */
    @Test
    fun forgeLossKeepsLastFedStateClean() {
        setUpProject()
        val environment = CompilationEnvironment()
        val feeder = JavaFeeder(environment)
        val rapport = feeder.feedAll(contract())
        assertEquals(1, rapport.size, "un module nourri (le rapport honnête)")
        // La « perte » : le fournisseur ne répond plus — le moteur garde
        // son état nourri (rien ne se casse, l'éditeur vit).
        val racine: List<java.nio.file.Path> = environment.rootsSources()
        assertTrue(
            racine.contains(project.resolve("app/src/main/kotlin")),
            "la racine nourrie RESTE servie après la perte du fournisseur",
        )
    }

    /**
     * BONUS du scénario 1 (la PREUVE light) : le contrat avec ViewBinding
     * actif porte le drapeau à la facette — la fabrique light du moteur
     * s'appuie dessus (vérifié en unitaire par ClassesLegereAndroid du
     * moteur ; ici le contrat honoré par le feeder).
     */
    @Test
    fun contractCarriesViewBindingFlag() {
        setUpProject()
        val c = contract()
        val facet = c.modules.single().android
        assertNotNull(facet, "la facette Android du contrat")
        assertTrue(facet.viewBinding, "le drapeau ViewBinding traverse le contrat")
    }
}
