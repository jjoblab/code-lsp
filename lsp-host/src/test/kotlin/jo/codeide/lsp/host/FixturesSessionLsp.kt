package jo.codeide.lsp.host

import jo.codeide.tooling.protocol.ClasspathEntry
import jo.codeide.tooling.protocol.ClasspathKind
import jo.codeide.tooling.protocol.ClasspathModule
import jo.codeide.tooling.protocol.ClasspathResult
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import javax.tools.ToolProvider

// Fixture partagée des tests de :lsp:host (pas une classe de test).

/** Source de la classe `alpha.Alpha` compilée dans le jar fixture. */
internal val SOURCE_ALPHA: String =
    """
package alpha;

public class Alpha {
    public static int COMPTEUR = 3;
    public int instance = 0;
    public void bouger() {}
}
    """.trimIndent()

/** Source de `app.Main` — UTILISE alpha.Alpha (résolution frère/jar). */
internal val SOURCE_MAIN: String =
    """
package app;

import alpha.Alpha;

public class Main {
    void m() {
        Alpha a = new Alpha();
        a.bouger();
    }
}
    """.trimIndent()

/** Source de complétion — curseur juste après « Alp » (position NOM). */
internal val SOURCE_COMPLETION: String =
    """
package app;

public class Compl {
    void m() {
        Alp
    }
}
    """.trimIndent()

/** Source de `app.AndroidMain` — UTILISE android.util.Log (plateforme ADR 0112). */
internal val SOURCE_ANDROID_MAIN: String =
    """
package app;

import android.util.Log;

public class AndroidMain {
    void m() {
        Log.i("CodeIDE", "plateforme");
    }
}
    """.trimIndent()

/** Stub de plateforme : `android.util.Log` compilé au vol (lot h4 écart 1). */
internal val SOURCE_LOG_STUB: String =
    """
package android.util;

public class Log {
    public static int i(String tag, String msg) { return 0; }
}
    """.trimIndent()

/**
 * Traduit l'offset D'UN marqueur en position LSP (ligne, caractère —
 * tous deux 0-based) : la position du curseur juste APRÈS le marqueur.
 */
internal fun positionAfter(
    source: String,
    marker: String,
): Pair<Int, Int> {
    val offset = source.indexOf(marker)
    check(offset >= 0) { "marqueur absent de la source : $marker" }
    val line = source.substring(0, offset).count { it == '\n' }
    val startLine = source.lastIndexOf('\n', offset - 1) + 1
    return Pair(line, offset - startLine + marker.length)
}

/** Racine du projet fixture : racine/lib/src + racine/app/src. */
internal class ProjetFixture(
    root: Path,
) {
    val dossierLib: Path = Files.createDirectories(root.resolve("lib/src/alpha"))
    val dossierApp: Path = Files.createDirectories(root.resolve("app/src/app"))

    /** Jar fixture : alpha.Alpha compilé au vol (javac du JDK de test). */
    fun construireJarFixture(target: Path): Path {
        val compiler = ToolProvider.getSystemJavaCompiler()
        org.junit.jupiter.api.Assumptions.assumeTrue(
            compiler != null,
            "JDK sans compilateur (JRE)",
        )
        val source = dossierLib.resolve("Alpha.java").toFile()
        Files.writeString(source.toPath(), SOURCE_ALPHA)
        val classes = Files.createDirectories(target.resolve("classes"))
        compiler.getStandardFileManager(null, null, null).use { gestionnaire ->
            val ok =
                compiler
                    .getTask(
                        null,
                        gestionnaire,
                        null,
                        listOf("-d", classes.toString()),
                        null,
                        gestionnaire.getJavaFileObjectsFromFiles(listOf(source)),
                    ).call()
            check(ok) { "la fixture Alpha doit compiler" }
        }
        val jar = target.resolve("fixture-alpha.jar")
        JarOutputStream(java.io.FileOutputStream(jar.toFile())).use { stream ->
            Files.walk(classes).sorted().forEach { path ->
                if (path.toString().endsWith(".class")) {
                    stream.putNextEntry(
                        ZipEntry(
                            classes.relativize(path).toString().replace(File.separatorChar, '/'),
                        ),
                    )
                    stream.write(Files.readAllBytes(path))
                    stream.closeEntry()
                }
            }
        }
        return jar
    }

    /** Jar de plateforme STUB (lot h4 écart 1) : `android.util.Log`
     *  compilé au vol — joue le android.jar du toolchain pour les tests
     *  SANS SDK Android sur le poste (même garde javac que le jar fixture). */
    fun buildJarPlateforme(target: Path): Path {
        val compiler = ToolProvider.getSystemJavaCompiler()
        org.junit.jupiter.api.Assumptions.assumeTrue(
            compiler != null,
            "JDK sans compilateur (JRE)",
        )
        Files.createDirectories(target)
        val source = target.resolve("Log.java")
        Files.writeString(source, SOURCE_LOG_STUB)
        compiler.getStandardFileManager(null, null, null).use { gestionnaire ->
            val ok =
                compiler
                    .getTask(
                        null,
                        gestionnaire,
                        null,
                        listOf("-d", target.toString()),
                        null,
                        gestionnaire.getJavaFileObjectsFromFiles(listOf(source.toFile())),
                    ).call()
            check(ok) { "la fixture Log doit compiler" }
        }
        val jar = target.resolve("android-stub.jar")
        JarOutputStream(java.io.FileOutputStream(jar.toFile())).use { stream ->
            stream.putNextEntry(ZipEntry("android/util/Log.class"))
            stream.write(Files.readAllBytes(target.resolve("android/util/Log.class")))
            stream.closeEntry()
        }
        return jar
    }

    /** Résultat de classpath tooling : :lib (jar) + :app (MODULE :lib) ;
     *  v0.102.0 : :app peut porter la plateforme (androidJar, ADR 0112) ;
     *  v10 (S1-a) : niveaux Java optionnels PAR module
     *  ([compatibiliteSourceParNom] — clé = chemin Gradle). */
    fun resultatClasspath(
        jar: Path,
        avecIgnore: Boolean = false,
        androidJar: Path? = null,
        compatibiliteSourceParNom: Map<String, String> = emptyMap(),
    ): ClasspathResult {
        val modules =
            mutableListOf(
                ClasspathModule(
                    name = ":lib",
                    sourceDirs = listOf(dossierLib.parent.toString()),
                    entries =
                        listOf(
                            ClasspathEntry(
                                path = jar.toString(),
                                kind = ClasspathKind.JAR,
                                scope = "compile",
                            ),
                        ),
                    sourceCompatibility = compatibiliteSourceParNom[":lib"],
                    targetCompatibility = compatibiliteSourceParNom[":lib"],
                ),
                ClasspathModule(
                    name = ":app",
                    sourceDirs = listOf(dossierApp.parent.toString()),
                    entries =
                        listOf(
                            ClasspathEntry(
                                path = ":lib",
                                kind = ClasspathKind.MODULE,
                                scope = "compile",
                            ),
                        ),
                    androidJar = androidJar?.toString(),
                    sourceCompatibility = compatibiliteSourceParNom[":app"],
                    targetCompatibility = compatibiliteSourceParNom[":app"],
                ),
            )
        if (avecIgnore) {
            modules.add(
                ClasspathModule(
                    name = ":brouillard",
                    sourceDirs = emptyList(),
                    entries = emptyList(),
                    ignore = true,
                    raisonIgnore = "variante non résolue",
                ),
            )
        }
        return ClasspathResult(
            id = "fixture",
            protocolVersion = 1,
            projectDir =
                dossierApp.parent.parent.parent
                    .toString(),
            modules = modules,
        )
    }
}
