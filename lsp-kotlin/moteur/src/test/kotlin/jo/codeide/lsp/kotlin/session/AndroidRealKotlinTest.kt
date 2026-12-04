// CodeIDE — tests de la vague ANDROID RÉEL (module :kotlin, vague V-E —
// ADR 0127 Option 1 : consommer le socle partagé + lever H2 ; ADR 0128
// palier 1 : Compose prouvé par annotation ÉCRITE). Code NEUF jjoblab
// (clean-room — comportements : le scan DÉDIÉ lit `build/generated`
// post-build (priorité généré réel > light, miroir Java 0021 R1), la
// convention muette `estNomGenere` est BORNÉE PAR PREUVE, le supertype
// `Parcelable` est INJECTÉ pour `@Parcelize`, le namespace du build
// PRIME le paquet du manifest).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * La vague V-E — Android réel (ADR 0127/0128/0129) : le scan des racines
 * GÉNÉRÉES, la coupure des synthétiques, les plugins déclaratifs
 * (Compose palier 1, Parcelize) et le namespace du build.
 */
class AndroidRealKotlinTest {

    /** La racine temporaire du projet Android factice. */
    @org.junit.jupiter.api.io.TempDir
    lateinit var rootProject: Path

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une session branchée sur le stdlib, racines = le module factice. */
    private fun session(vararg roots: Path): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val listRoots = roots.map { it.toString() }
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "ve:stdlib"),
            ),
            rootsSources = listRoots,
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        session.refreshSources()
        val limit = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return session
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Un module Android factice : src/main/{kotlin,res} + manifest + build.gradle.kts. */
    private fun moduleFake(namespace: String? = "com.exemple.app", manifestPkg: String? = "com.exemple.app"): Path {
        val module = rootProject.resolve("app")
        val srcMain = module.resolve("src/main")
        Files.createDirectories(srcMain.resolve("kotlin"))
        Files.createDirectories(srcMain.resolve("res/layout"))
        if (manifestPkg != null) {
            Files.writeString(
                srcMain.resolve("AndroidManifest.xml"),
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$manifestPkg\" />",
            )
        }
        Files.writeString(srcMain.resolve("res/layout/activity_main.xml"), "<LinearLayout />")
        if (namespace != null) {
            Files.writeString(module.resolve("build.gradle.kts"), "android { namespace = \"$namespace\" }\n")
        }
        return module.resolve("src/main/kotlin")
    }

    // ── V-E2 : le scan dédié des racines générées ────────────────────

    @Test
    fun `ve2---the-name-généré-lu-of-disk-résout-(-room-impl-,-hilt-)`() {
        val module = moduleFake()
        // Le code GÉNÉRÉ post-build : Room `MonDao_Impl` dans build/generated.
        val generated = rootProject.resolve("app/build/generated/ksp/debug/java")
        Files.createDirectories(generated)
        Files.writeString(
            generated.resolve("MonDao_Impl.kt"),
            "package com.exemple.app\n" +
                "\n" +
                "class MonDao_Impl : MonDao {\n" +
                "    override fun lire(): Int = 1\n" +
                "}\n",
        )
        // Le code SOURCE : un usage du nom généré.
        val source =
            "import com.exemple.app.MonDao\n" +
                "\n" +
                "fun demo(dao: MonDao): Int {\n" +
                "    val impl = MonDao_Impl(dao)\n" +
                "    return impl.lire()\n" +
                "}\n"
        val uri = module.resolve("Demo.kt").toUri().toString()
        Files.writeString(module.resolve("Demo.kt"), source)
        val session = session(module)
        session.open(uri, source)
        // Le nom `MonDao_Impl` RÉSOUT (sa source générée est LUE par le
        // scan dédié) : AUCUN diagnostic d'introuvable sur ce nom.
        val errors = session.diagnostics(uri)
            .filter { it.severity == SeverityKotlin.ERROR }
            .filter { "MonDao_Impl" in it.message || "impl" in it.message }
        assertTrue(
            errors.none { "MonDao_Impl" in it.message },
            "le nom généré MonDao_Impl (source LUE post-build) résout : $errors",
        )
        session.close()
    }

    @Test
    fun `ve2---priorité-généré-réel---the-groupe-synthétique-homonyme-effacé`() {
        val module = moduleFake(namespace = "com.exemple.app")
        // Une classe R GÉNÉRÉE réelle (post-build) efface le groupe
        // synthétique R homonyme (coupure 0021 R1).
        val generated = rootProject.resolve("app/build/generated/debug/java")
        Files.createDirectories(generated)
        Files.writeString(
            generated.resolve("R.kt"),
            "package com.exemple.app\n" +
                "\n" +
                "class R {\n" +
                "    class layout\n" +
                "}\n",
        )
        val session = session(module)
        // Le groupe synthétique R est EFFACÉ : la contribution générée
        // porte le FQCN com.exemple.app.R (la coupure s'applique).
        val contributions = session.contributionsAuConsult("file:///aucun.kt")
        val fqcnR = contributions.flatMap { it.types }.filter { it.fqcn == "com.exemple.app.R" }
        assertEquals(1, fqcnR.size, "UNE seule classe R : la générée réelle (le synthétique est effacé)")
        // Le membre `layout` de la générée EST servi (pas les familles
        // synthétiques éventuelles du même nom).
        assertTrue(fqcnR.single().members.any { it.name == "layout" }, "le membre de la classe GÉNÉRÉE est servi")
        session.close()
    }

    @Test
    fun `ve2---without-build---the-synthétique-survit-(-atout-before-build-)`() {
        val module = moduleFake()
        // AUCUN build : le groupe synthétique R survit (l'atout « avant
        // build » — la coupure ne s'applique JAMAIS sans preuve réelle).
        val session = session(module)
        val contributions = session.contributionsAuConsult("file:///aucun.kt")
        val fqcnR = contributions.flatMap { it.types }.filter { it.fqcn == "com.exemple.app.R" }
        assertTrue(fqcnR.isNotEmpty(), "sans build, le synthétique R survit (avant-build préservé)")
        session.close()
    }

    // ── V-E3 : les plugins de compilateur DÉCLARATIFS ────────────────

    @Test
    fun `ve3---parcelize---the-supertype-parcelable-is-injecté`() {
        val session = session()
        // DEUX documents OUVERTS : l'interface au paquet canonique
        // `android.os` (la cible de l'injection) et la classe @Parcelize
        // au paquet `com.exemple` (les documents ouverts nourrissent le
        // modèle de preuves — miroir des contributions du scan).
        val sourceInterface =
            "package android.os\n" +
                "\n" +
                "interface Parcelable\n"
        session.open("file:///parcelable.kt", sourceInterface)
        val source =
            "package com.exemple\n" +
                "\n" +
                "@Parcelize\n" +
                "class Donnee(val nom: String)\n"
        val uri = "file:///donnee.kt"
        session.open(uri, source)
        // La preuve : la hiérarchie de Donnee porte le supertype INJECTÉ
        // (résolu vers l'interface du document frère).
        val hierarchy = session.prepareHierarchyTypes(uri, source.indexOf("Donnee") + 1)
        assertNotNull(hierarchy, "la préparation sur Donnee devait rendre l'item")
        val supertypes = session.supertypesHierarchy(uri, hierarchy!!)
        assertTrue(
            supertypes.any { it.name == "Parcelable" },
            "le supertype Parcelable est INJECTÉ pour @Parcelize (modélisation déclarative) : ${supertypes.map { it.name }}",
        )
        session.close()
    }

    @Test
    fun `ve3---composable-and-suspend-in-the-hover-(-annotation-écrite-)`() {
        val session = session()
        val source =
            "import androidx.compose.runtime.Composable\n" +
                "\n" +
                "@Composable\n" +
                "fun Ecran() { }\n" +
                "\n" +
                "suspend fun charger() { }\n"
        val uri = "file:///compose.kt"
        session.open(uri, source)
        // Le survol d'Ecran porte @Composable (l'annotation ÉCRITE).
        val hoverEcran = session.hover(uri, source.indexOf("Ecran") + 1)
        assertNotNull(hoverEcran, "le survol d'Ecran devait exister")
        assertTrue(
            "@Composable" in hoverEcran!!.signature,
            "la signature porte @Composable (contexte du plugin prouvé) : ${hoverEcran.signature}",
        )
        // Le survol de charger porte suspend.
        val hoverLoad = session.hover(uri, source.indexOf("charger") + 1)
        assertNotNull(hoverLoad, "le survol de charger devait exister")
        assertTrue(
            "suspend" in hoverLoad!!.signature,
            "la signature porte suspend : ${hoverLoad.signature}",
        )
        session.close()
    }

    // ── V-E1 : le namespace du build PRIME le paquet du manifest ────

    @Test
    fun `ve1---the-namespace-of-build-prime-the-pkg-of-manifest`() {
        // Le manifest porte l'ANCIEN paquet, le build porte le namespace
        // NOUVEAU (AGP ≥ 8) : le groupe synthétique vit au namespace.
        val module = moduleFake(namespace = "com.exemple.nouveau", manifestPkg = "com.exemple.ancien")
        val session = session(module)
        val contributions = session.contributionsAuConsult("file:///aucun.kt")
        val fqcnR = contributions.flatMap { it.types }.filter { it.fqcn.endsWith(".R") }
        assertTrue(
            fqcnR.any { it.fqcn == "com.exemple.nouveau.R" },
            "le groupe R vit au NAMESPACE du build (AGP ≥ 8) : ${fqcnR.map { it.fqcn }}",
        )
        assertTrue(
            fqcnR.none { it.fqcn == "com.exemple.ancien.R" },
            "le paquet du manifest NE PRIME PAS le namespace",
        )
        session.close()
    }

    @Test
    fun `ve1---without-namespace---the-pkg-of-manifest-reprend`() {
        val module = moduleFake(namespace = null, manifestPkg = "com.exemple.manifest")
        val session = session(module)
        val contributions = session.contributionsAuConsult("file:///aucun.kt")
        val fqcnR = contributions.flatMap { it.types }.filter { it.fqcn.endsWith(".R") }
        assertTrue(
            fqcnR.any { it.fqcn == "com.exemple.manifest.R" },
            "sans namespace écrit, le paquet du MANIFEST reprend (AGP < 8) : ${fqcnR.map { it.fqcn }}",
        )
        session.close()
    }
}
