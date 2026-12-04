package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader
import org.junit.jupiter.api.Test
import jo.codeide.lsp.java.JavaEngine

/**
 * Classes light R + BuildConfig (vague V-B1 — ADR 0021, décision D2) : le
 * moteur résout `R.*` et `BuildConfig.*` SANS build, par octets de classe
 * synthétiques servis entre sources et jars.
 *
 * Vérifications (critères de sortie de la vague) :
 *  - les OCTETS sont des fichiers de classe valides pour le lecteur ecj
 *    (champs, drapeaux, ConstantValue) ;
 *  - la RÉSOLUTION moteur rend zéro « cannot be resolved » sur `R.*` avant
 *    build — et reste HONNÊTE (une ressource inconnue reste une erreur) ;
 *  - l'ANTI-DOUBLON : la source générée réelle PRIME sur le synthétique ;
 *  - le contrat `:model` v2 se convertit (miroir moteur) sans perte.
 */
class ClassesLegereAndroidTest {

    private companion object {
        val MINI: Path = Path.of("src/test/resources/projetandroid/mini/app/src/main/java")
        val RESSOURCES: Path = Path.of("src/test/resources/projetandroid/mini/app/src/main/res")
    }

    /** Le contrat mini dérivé + référentiel + fabrique. */
    private fun fabriqueMini(): ClassesLegereAndroid {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!
        return ClassesLegereAndroid(contract, RepositoryRessources(contract.directoriesRes))
    }

    // ------------------------------------------------------------------ //
    // Octets : validité du format pour le lecteur ecj
    // ------------------------------------------------------------------ //

    @Test
    fun `all bytes of R are some files of class valides - fields flags constantes`() {
        val fabrique = fabriqueMini()

        val bytesR = fabrique.bytesFor("com.exemple.mini.R")!!
        val readerR = ClassFileReader.read(bytesR, "com/exemple/mini/R.class")
        assertTrue((readerR.modifiers and ClassFileConstants.AccFinal) != 0, "R est final")
        assertTrue((readerR.modifiers and ClassFileConstants.AccPublic) != 0, "R est public")
        assertEquals(0, readerR.fields?.size ?: 0, "R porte les types dans ses imbriquées, pas de champs propres")

        val bytesLayout = fabrique.bytesFor("com.exemple.mini.R\$layout")!!
        val readerLayout = ClassFileReader.read(bytesLayout, "com/exemple/mini/R\$layout.class")
        val fields = readerLayout.fields!!.map { String(it.name) to it.modifiers }
        assertEquals(listOf("ecran_donnees", "ecran_principal"), fields.map { it.first }, "champ par ressource layout (tri stable)")
        val (name, flags) = fields.single { it.first == "ecran_principal" }
        assertEquals("ecran_principal", name)
        assertTrue((flags and ClassFileConstants.AccPublic) != 0)
        assertTrue((flags and ClassFileConstants.AccStatic) != 0)
        assertTrue((flags and ClassFileConstants.AccFinal) != 0, "final par défaut (nonFinalResIds = faux)")

        // ConstantValue lisible : la valeur est un int stable.
        val constante = readerLayout.fields!!.single { String(it.name) == "ecran_principal" }.constant
        assertNotNull(constante, "ConstantValue émis pour le switch sur R.layout.x")

        // Les styleables portent leurs trois familles.
        val bytesStyleable = fabrique.bytesFor("com.exemple.mini.R\$styleable")!!
        val namesStyleable = ClassFileReader.read(bytesStyleable, "x.class").fields!!.map { field -> String(field.name) }
        assertEquals(setOf("Exemple", "Exemple_libelle", "Exemple_poidsMax"), namesStyleable.toSet())
    }

    @Test
    fun `buildconfig n existe que si active - and gate all fields agp`() {
        val fabrique = fabriqueMini()
        assertNull(fabrique.bytesFor("com.exemple.mini.BuildConfigAA"), "FQCN inconnu : null")

        val bytes = fabrique.bytesFor("com.exemple.mini.BuildConfig")!!
        val fields = ClassFileReader.read(bytes, "x.class").fields!!.associate { field -> String(field.name) to field.constant }
        assertEquals(setOf("DEBUG", "APPLICATION_ID", "BUILD_TYPE", "FLAVOR", "VERSION_CODE", "VERSION_NAME"), fields.keys)
        assertTrue(fields.getValue("DEBUG").booleanValue(), "DEBUG = true")
        assertEquals("com.exemple.mini", fields.getValue("APPLICATION_ID").stringValue())
        assertEquals(1, fields.getValue("VERSION_CODE").intValue())
        assertEquals("debug", fields.getValue("BUILD_TYPE").stringValue())
    }

    // ------------------------------------------------------------------ //
    // Résolution moteur : zéro « cannot be resolved » avant build
    // ------------------------------------------------------------------ //

    @Test
    fun `the engine resout R and BuildConfig without build - and reste honest on l unknown`() {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!
        val engine = JavaEngine(listOf(MINI), emptyList(), null, "17", null, null, contract)
        assertTrue(engine.aClassesLegereAndroid())

        // Références valides : AUCUNE erreur (la plateforme jrt du JDK de
        // test suffit — R et BuildConfig ne consultent pas android.jar).
        val source = """
            package com.exemple.mini;

            public class Ecran {
                static final int LAYOUT = R.layout.ecran_principal;
                static final int TITRE = R.id.text_titre;
                static final int NOM = R.string.app_nom;
                static final int STYLABELE = R.styleable.Exemple_libelle;
                static final int MENU = R.menu.menu_principal;
                static final boolean DEBUG = BuildConfig.DEBUG;
                private int champ = R.id.vue_anonyme;

                int switchSurLayout(int code) {
                    switch (code) {
                        case R.layout.ecran_principal: return 1;
                        default: return 0;
                    }
                }
            }
        """.trimIndent()
        val diagnostics = engine.diagnose("/com/exemple/mini/Ecran.java", source)
        assertTrue(
            diagnostics.none { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR },
            "aucune erreur sur R.*/BuildConfig.* avant build — erreurs réelles : ${diagnostics.filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }}",
        )

        // Honnêteté : une ressource INCONNUE reste une erreur (règle
        // conservatrice — la fabrique n'invente rien).
        val fautif = """
            package com.exemple.mini;

            public class EcranFautif {
                static final int X = R.layout.inexistant;
            }
        """.trimIndent()
        val diagnosticsFautif = engine.diagnose("/com/exemple/mini/EcranFautif.java", fautif)
        assertTrue(
            diagnosticsFautif.any { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR },
            "R.layout.inexistant reste une erreur (honnêteté)",
        )
    }

    @Test
    fun `anti-duplicate - the source generee real prime on the synthetic`() {
        val directory = Files.createTempDirectory("light-anti-doublon")
        try {
            // Un VRAI R.java dans les sources du projet (build passé).
            val root = Files.createDirectories(directory.resolve("com/exemple/mini"))
            Files.writeString(
                root.resolve("R.java"),
                """
                package com.exemple.mini;
                public final class R {
                    public static final class layout {
                        public static final int ecran_principal = 0x7f0e0000;
                        private layout() {}
                    }
                }
                """.trimIndent(),
            )
            val contract = ContractAndroidEngine(
                namespace = "com.exemple.mini",
                directoriesRes = listOf(RESSOURCES),
                buildConfig = true,
            )
            val engine = JavaEngine(listOf(directory), emptyList(), null, "17", null, null, contract)
            val location = engine.typeIndex().find("com.exemple.mini.R")
            assertTrue(location is jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Source, "le R du build passé gagne")

            // Sans la source : le synthétique répond.
            val engineVide = JavaEngine(listOf(directory.resolve("vide-inexistante")), emptyList(), null, "17", null, null, contract)
            val locationSynthetic = engineVide.typeIndex().find("com.exemple.mini.R")
            assertTrue(locationSynthetic is jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Synthetic)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `l registry offer R en completion and the pkg namespace is un pkg`() {
        val contract = ContractAndroidEngine(namespace = "com.exemple.mini", directoriesRes = listOf(RESSOURCES), buildConfig = true)
        val fabrique = ClassesLegereAndroid(contract, RepositoryRessources(listOf(RESSOURCES)))
        val engine = JavaEngine(listOf(MINI), emptyList(), null, "17", null, null, contract)

        val env = jo.codeide.lsp.java.classpath.EnvironmentNames(listOf(MINI), emptyList(), null, listOf(fabrique))
        assertTrue(env.isPackage(arrayOf("com".toCharArray(), "exemple".toCharArray()), "mini".toCharArray()), "le namespace est un paquet")
        val types = env.registry.typesDirects("com.exemple.mini")
        val names = types.map { it.nameSimple }.toSet()
        assertTrue("R" in names, "R proposé en complétion")
        assertTrue("BuildConfig" in names, "BuildConfig proposé")
        val origineR = types.single { it.nameSimple == "R" }.origine
        assertEquals(jo.codeide.lsp.java.classpath.Origine.SYNTHETIC, origineR)
        assertTrue(env.registry.isProposableForAutoImport(types.single { it.nameSimple == "R" }, "autre.paquet"))
        assertEquals(0, engine.diagnose("/x/A.java", "package x; class A { int i = com.exemple.mini.R.layout.ecran_principal; }").count { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR })
    }

    @Test
    fun `the maj xml invalid all bytes light and the memo - generated croissante`() {
        val directory = Files.createTempDirectory("light-maj")
        try {
            val res = Files.createDirectories(directory.resolve("res/layout"))
            val layout = res.resolve("ecran.xml")
            Files.writeString(layout, "<LinearLayout><TextView android:id=\"@+id/a\"/></LinearLayout>")
            val contract = ContractAndroidEngine(namespace = "com.exemple.mini", directoriesRes = listOf(res))
            val fabrique = ClassesLegereAndroid(contract, RepositoryRessources(listOf(res)))
            val engine = JavaEngine(listOf(MINI), emptyList(), null, "17", null, null, contract)
            assertTrue(engine.aClassesLegereAndroid())

            val before = engine.generatedRessources()
            Files.writeString(layout, "<LinearLayout><TextView android:id=\"@+id/b\"/></LinearLayout>")
            engine.refreshFileXml(layout)
            assertTrue(engine.generatedRessources() > before, "la génération a crû")

            // Le NOUVEAU champ est là, l'ancien a disparu — via la fabrique
            // VIVANTE DU MOTEUR (la même que la résolution).
            val fabriqueOfEngine = engine.classesLegereAndroid()!!
            val bytes = fabriqueOfEngine.bytesFor("com.exemple.mini.R\$id")!!
            val names = ClassFileReader.read(bytes, "x.class").fields!!.map { String(it.name) }
            assertEquals(listOf("b"), names)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
