// CodeIDE — tests du câblage moteur des classes synthétiques (module
// :kotlin, étage 1 vague 1e). Tests NEUFS jjoblab : le moteur noyau pose
// les racines sources au synthétiseur AU MOMENT de la synchronisation du
// classpath (ADR 0211 — une sync par classement côté hôte), les groupes
// sont consultables en interne (la consommation par les requêtes — fusion
// avec coupure — est l'étage 2).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import jo.codeide.lsp.kotlin.api.ClasspathKotlin

/**
 * Tests du câblage [MoteurLangageKotlinNoyau] → [groupesSynthetiques] :
 * la définition du classpath moteur nourrit les classes synthétiques des
 * racines sources (invalidation immédiate au changement, calcul paresseux
 * au premier consult) ; sans racines Android conventionnelles, aucun
 * groupe (sous-rapport honnête D3).
 */
class EngineSyntheticTest {

    /** La racine temporaire (projets factices isolés). */
    @TempDir
    lateinit var directory: Path

    /** Écrit un fichier (parents créés). */
    private fun write(path: Path, contenu: String): Path {
        Files.createDirectories(path.parent)
        Files.writeString(path, contenu)
        return path
    }

    /** Pose un projet Android factice ; rend sa racine source. */
    private fun projectFake(): Path {
        write(directory.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        write(
            directory.resolve("src/main/res/layout/activity_main.xml"),
            """
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <TextView android:id="@+id/textView"/>
            </LinearLayout>
            """.trimIndent(),
        )
        write(
            directory.resolve("src/main/res/values/strings.xml"),
            """<resources><string name="app_nom">App</string></resources>""",
        )
        return Files.createDirectories(directory.resolve("src/main/java"))
    }

    /** La définition du classpath moteur nourrit les groupes synthétiques. */
    @Test
    fun engineNourritAllSyntheticATheDefinition() {
        val root = projectFake()
        val engine = KotlinLanguageEngineCore()
        engine.definirClasspath(
            ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.toString())),
        )
        val fqcns = engine.groupesSynthetic().map { it.fqcn }.toSet()
        assertEquals(
            setOf(
                "com.ex.app.R",
                "com.ex.app.BuildConfig",
                "com.ex.app.databinding.ActivityMainBinding",
            ),
            fqcns,
        )
    }

    /** Mêmes racines re-posées : le cache tient ; changement : re-calcul. */
    @Test
    fun redefinitionRootsCacheThenInvalidation() {
        val root = projectFake()
        val engine = KotlinLanguageEngineCore()
        val classpath = ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.toString()))
        engine.definirClasspath(classpath)
        val before = engine.groupesSynthetic().map { it.fqcn }.toSet()

        // Mutation disque SANS changement de racines : le cache tient.
        write(
            directory.resolve("src/main/res/layout/autre.xml"),
            """<FrameLayout/>""",
        )
        engine.definirClasspath(classpath)
        assertEquals(before, engine.groupesSynthetic().map { it.fqcn }.toSet())

        // Changement de racines : la pose suivante re-calculera.
        val auxiliaire = Files.createDirectories(directory.resolve("ailleurs"))
        engine.definirClasspath(
            ClasspathKotlin(
                entries = emptyList(),
                rootsSources = listOf(root.toString(), auxiliaire.toString()),
            ),
        )
        val after = engine.groupesSynthetic().map { it.fqcn }
        assertTrue("com.ex.app.databinding.AutreBinding" in after)
    }

    /** Sans racines (ou sans convention Android) : aucun groupe. */
    @Test
    fun withoutRootsNoneGroupe() {
        val engine = KotlinLanguageEngineCore()
        engine.definirClasspath(ClasspathKotlin(entries = emptyList(), rootsSources = emptyList()))
        assertEquals(emptyList(), engine.groupesSynthetic())
    }
}
