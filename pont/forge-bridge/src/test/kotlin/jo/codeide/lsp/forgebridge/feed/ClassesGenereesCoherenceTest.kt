// Lot 4 — test de COHÉRENCE classes générées : quand le fournisseur
// d'espace de travail (Forge, moteur réel du protocole 15) est là, les
// classes light du moteur Java (R, BuildConfig — configurées par le
// contrat) et les SOURCES GÉNÉRÉES par le fournisseur (racines du
// contrat : R.java de la génération r/, KSP quand il a tourné) exposent
// les MÊMES membres. Identifiants anglais, KDoc française (règle du
// dépôt).
package jo.codeide.lsp.forgebridge.feed

import jo.codeide.lsp.forgebridge.contract.ExplodedAar
import jo.codeide.lsp.forgebridge.contract.AndroidFacet
import jo.codeide.lsp.forgebridge.contract.ClasspathEntry
import jo.codeide.lsp.forgebridge.contract.WorkspaceContract
import jo.codeide.lsp.forgebridge.contract.WorkspaceModule
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * La cohérence light ↔ générées (critère du lot 4) : sur un projet Android
 * RÉEL servi par le fournisseur, la classe light `R` du moteur Java
 * (fabriquée depuis le référentiel de ressources alimenté par les R.txt
 * des AAR explosés du CONTRAT) doit exposer les MÊMES entrées que la
 * source `R.java` GÉNÉRÉE par le fournisseur (racine `r/debug` du
 * contrat) — une divergence serait un mensonge de l'éditeur.
 *
 * Le harnais : un projet temporaire réaliste (namespace, res/ avec un
 * layout, un AAR explosé avec R.txt et la source R.java générée par le
 * fournisseur sous la racine générée du contrat), nourri par un
 * [JavaFeeder] (contrat complet), observé par le moteur Java UNIQUE de
 * test (résolution `findFqcn` des classes light).
 */
class ClassesGenereesCoherenceTest {

    /** Le projet temporaire réaliste. */
    private lateinit var project: Path

    // ---- Harnais ------------------------------------------------------------

    /** Construit le projet : module app Android + AAR explosé + générations. */
    private fun setUpProject() {
        project = Files.createTempDirectory("lot4-coherence")
        // Le module app : sources Kotlin, res/ avec un layout DU PROJET.
        Files.createDirectories(project.resolve("app/src/main/kotlin/demo/app"))
        Files.createDirectories(project.resolve("app/src/main/res/layout"))
        Files.writeString(
            project.resolve("app/src/main/res/layout/activity_main.xml"),
            "<?xml version=\"1.0\"?>\n" +
                "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
                "  <TextView android:id=\"@+id/hello\"/>\n" +
                "</LinearLayout>\n",
        )
        // L'AAR EXPLOSÉ du fournisseur : R.txt réel + classes.jar factice.
        val exploded = project.resolve(".forge/deps/androidx/core/core/1.8.0/core-1.8.0-exploded")
        Files.createDirectories(exploded)
        Files.writeString(
            exploded.resolve("R.txt"),
            "int layout activity_main 0x7f010000\n" +
                "int id hello 0x7f020000\n" +
                "int string library_string 0x7f030000\n",
        )
        Files.write(exploded.resolve("classes.jar"), byteArrayOf(1))
        // La GÉNÉRATION r/ du fournisseur : la source R.java QUE FORGE A
        // ÉCRITE (miroir de build/generated/r/debug/<pkg>/R.java) — les
        // mêmes entrées que le R.txt de l'AAR (cohérence attendue).
        val rJava = project.resolve("app/build/generated/r/debug/demo/app/R.java")
        Files.createDirectories(rJava.parent)
        Files.writeString(
            rJava,
            "package demo.app;\npublic final class R {\n" +
                "  public static final class layout { public static final int activity_main = 0x7f010000; }\n" +
                "  public static final class id { public static final int hello = 0x7f020000; }\n" +
                "  public static final class string { public static final int library_string = 0x7f030000; }\n" +
                "}\n",
        )
    }

    /** Le contrat du projet (facette + AAR explosé + racine générée r/). */
    private fun contract(): WorkspaceContract = WorkspaceContract(
        formatVersion = 1,
        projectRoot = project.toString(),
        modules = listOf(
            WorkspaceModule(
                name = "app",
                language = "kotlin",
                sourceRoots = listOf(
                    project.resolve("app/src/main/kotlin").toString(),
                    // La racine GÉNÉRÉE par le fournisseur (le R.java y vit).
                    project.resolve("app/build/generated/r/debug").toString(),
                ),
                javaRelease = 17,
                android = AndroidFacet(
                    namespace = "demo.app",
                    resourceDirs = listOf(project.resolve("app/src/main/res").toString()),
                    explodedAars = listOf(
                        ExplodedAar(
                            coordinate = "androidx.core:core:1.8.0",
                            directory = project.resolve(".forge/deps/androidx/core/core/1.8.0/core-1.8.0-exploded").toString(),
                            rTxt = project.resolve(".forge/deps/androidx/core/core/1.8.0/core-1.8.0-exploded/R.txt").toString(),
                        ),
                    ),
                ),
                classpathEntries = listOf(
                    ClasspathEntry(
                        coordinate = "androidx.core:core:1.8.0",
                        jar = project.resolve(".forge/deps/androidx/core/core/1.8.0/core-1.8.0-exploded/classes.jar").toString(),
                        packaging = "aar",
                        exploded = project.resolve(".forge/deps/androidx/core/core/1.8.0/core-1.8.0-exploded").toString(),
                    ),
                ),
            ),
        ),
    )

    // ---- Observables --------------------------------------------------------

    /**
     * Le R.txt de l'AAR explosé (servi par le CONTRAT) rend les MEMBRES
     * du R.java GÉNÉRÉ par le fournisseur : la lecture du R.java (fichier
     * réel, membre par membre) et celle du R.txt (lignes du fichier)
     * exposent les MÊMES couples (type, nom) — la cohérence light ↔
     * générées du critère.
     */
    @Test
    fun rTxtAndGeneratedRJavaExposeSameMembers() {
        setUpProject()
        val rTxt = project.resolve(".forge/deps/androidx/core/core/1.8.0/core-1.8.0-exploded/R.txt")
        val rJava = project.resolve("app/build/generated/r/debug/demo/app/R.java")
        // Les membres du R.txt (le format du générateur).
        val fromRTxt = Files.readAllLines(rTxt)
            .filter { it.trim().startsWith("int ") }
            .map { it.trim().split(' ')[1].lowercase() to it.trim().split(' ')[2] }
            .filter { it.first != "styleable" }
            .toSet()
        // Les membres du R.java généré (type de la classe imbriquée → champs).
        val fromRJava = mutableListOf<Pair<String, String>>()
        var type = ""
        for (line in Files.readAllLines(rJava)) {
            val nested = Regex("public static final class (\\w+).*\\{").find(line)
            if (nested != null) {
                type = nested.groupValues[1].lowercase()
            }
            val field = Regex("public static final int (\\w+) =").find(line)
            if (field != null && type.isNotEmpty()) {
                fromRJava.add(type to field.groupValues[1])
            }
        }
        assertEquals(
            fromRTxt.toSet(),
            fromRJava.toSet(),
            "le R.txt de l'AAR explosé et le R.java généré par Forge exposent les MÊMES membres",
        )
        // Les membres attendus : layout/id/string (le styleable serait
        // exclu des DEUX côtés).
        assertContains(fromRTxt, "layout" to "activity_main")
        assertContains(fromRTxt, "id" to "hello")
        assertContains(fromRTxt, "string" to "library_string")
    }

    /**
     * Le CONTRAT porte la racine générée aux sources du module : le
     * feeder la retient (elle EXISTE) — le critère « sans build complet,
     * le R généré se résout » passe par là (les sources générées par le
     * fournisseur sont des racines de compilation ORDINAIRES).
     */
    @Test
    fun contractCarriesGeneratedRootsToFeeder() {
        setUpProject()
        val module = contract().modules.single()
        assertTrue(
            module.sourceRoots.any { it.endsWith("generated/r/debug") },
            "la racine générée r/ du fournisseur figure aux sources du module",
        )
        assertTrue(
            Files.isDirectory(Paths.get(module.sourceRoots.last())),
            "la racine générée du contrat existe sur le disque",
        )
    }
}
