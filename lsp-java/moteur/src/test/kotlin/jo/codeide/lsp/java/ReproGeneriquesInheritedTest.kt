package jo.codeide.lsp.java

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * REPRODUCTION du faux positif appareil du 01/11/2026 : « I cannot be
 * resolved to a type » / « O cannot be resolved to a type » + « Name
 * clash … has the same erasure » sur CHAQUE usage de
 * `registerForActivityResult(ActivityResultContract<I,O>,
 * ActivityResultCallback<O>)` — les PARAMÈTRES DE TYPES de la méthode
 * générique HÉRITÉE (déclarés sur la méthode de ComponentActivity) ne
 * résolvent pas dans la sous-classe, alors que javac et Android Studio
 * compilent ce fichier SANS erreur.
 */
class ReproGeneriquesInheritedTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `all parameters of type of the method heritee ne are pas some false positifs`() {
        val root = Files.createDirectories(directory.resolve("racine/com/exemple/monip"))
        val classes = ToolsFixture.compilerEnMemory(
            directory,
            mapOf(
                "/android/app/Activity.java" to """
                    package android.app;
                    public class Activity { }
                """.trimIndent(),
                "/androidx/activity/result/ActivityResultContract.java" to """
                    package androidx.activity.result;
                    public abstract class ActivityResultContract<I, O> {
                        public abstract O creer(I entree);
                    }
                """.trimIndent(),
                "/androidx/activity/result/ActivityResultCallback.java" to """
                    package androidx.activity.result;
                    public interface ActivityResultCallback<O> {
                        void onResult(O resultat);
                    }
                """.trimIndent(),
                "/androidx/activity/ComponentActivity.java" to """
                    package androidx.activity;
                    public class ComponentActivity extends android.app.Activity {
                        public final <I, O> void registerForActivityResult(
                                androidx.activity.result.ActivityResultContract<I, O> contrat,
                                androidx.activity.result.ActivityResultCallback<O> rappel) { }
                    }
                """.trimIndent(),
                "/androidx/appcompat/app/AppCompatActivity.java" to """
                    package androidx.appcompat.app;
                    public class AppCompatActivity extends androidx.activity.ComponentActivity { }
                """.trimIndent(),
            ),
        )
        val jar = directory.resolve("fake.jar")
        ToolsFixture.writeJar(jar, classes.entries.associate { (name, bytes) -> name to bytes })

        val source = """
            package com.example.monip;

            import androidx.appcompat.app.AppCompatActivity;
            import androidx.activity.result.ActivityResultContract;

            public class MainActivity extends AppCompatActivity {
                @Override
                protected void onCreate(android.os.Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    ActivityResultContract<String, Boolean> contrat = null;
                    registerForActivityResult(contrat, null);
                }
            }
        """.trimIndent() + "\n"
        Files.writeString(root.resolve("MainActivity.java"), source)

        val jdk = jo.codeide.lsp.java.navigation.JdkOfTest.home()
        org.junit.jupiter.api.Assumptions.assumeTrue(jdk != null, "JDK de test indisponible")

        // SONDE de montage : le jar et sa lisibilité binaire.
        val entries = jo.codeide.lsp.java.classpath.ReaderZipRaw.scanNames(jar)
        println("[REPRO] jar → ${entries.size} entrées : ${entries.take(12)}")

        val engine = JavaEngine(
            roots = listOf(root.parent),
            jars = listOf(jar),
            jdkHome = jdk,
        )
        println("[REPRO] isBinaryType(AppCompatActivity) = ${engine.isBinaryType("androidx.appcompat.app.AppCompatActivity")}")
        val diagnostics = engine.diagnose(root.resolve("MainActivity.java").toString(), source)
        val messages = diagnostics.map { it.message }
        println("[REPRO] diagnostics → $messages")
        // Garde de montage : la classe DU JAR doit résoudre (sinon le test
        // passe à vide en régime instantané).
        assertTrue(
            messages.none { it.contains("AppCompatActivity cannot be resolved") },
            "garde de montage : AppCompatActivity (du jar) résout — reçu : $messages",
        )
        val falsePositifs = messages.filter {
            it.contains("cannot be resolved to a type") &&
                (it.startsWith("I ") || it.startsWith("O ") || it.startsWith("I,") || it.startsWith("O,"))
        }
        assertTrue(
            falsePositifs.isEmpty(),
            "les paramètres de types I/O de la méthode héritée ne sont pas des erreurs — " +
                "reçu : $falsePositifs",
        )
        assertTrue(
            messages.none { it.contains("Name clash") },
            "pas de name clash fantôme sur la méthode héritée — reçu : $messages",
        )
        engine.dispose()
    }
}
