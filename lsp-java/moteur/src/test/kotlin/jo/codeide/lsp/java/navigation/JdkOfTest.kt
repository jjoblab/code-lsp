package jo.codeide.lsp.java.navigation

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Fixture du JDK de test (étage N4 — fiches 005/009) : le pattern de
 * détection du cahier (`JO_TEST_JDK_HOME`, sinon les candidats outils,
 * sinon `java.home` — préférence à un home portant `lib/src.zip`, à
 * défaut `lib/modules`).
 */
internal object JdkOfTest {

    /** Les candidats du cahier, dans l'ordre. */
    private fun candidates(): List<Path> {
        val list = ArrayList<Path>()
        System.getenv("JO_TEST_JDK_HOME")?.let { list.add(Paths.get(it)) }
        list.add(Paths.get("/home/z/tools/jdk-17.0.20.1+1"))
        list.add(Paths.get("/home/z/my-project/tools/jdk-17.0.20.1+1"))
        list.add(Paths.get("/usr/lib/jvm/java-17-openjdk-amd64"))
        list.add(Paths.get("/usr/lib/jvm/java-21-openjdk-amd64"))
        runCatching { list.add(Paths.get(System.getProperty("java.home"))) }
        return list
    }

    /**
     * Le home JDK de test (préférence `lib/src.zip`, sinon `lib/modules`),
     * ou null (la classe appelante IGNORE ses tests par `assumeTrue`).
     */
    fun home(): Path? {
        val withSrcZip = candidates().firstOrNull { isHomeWithSrcZip(it) }
        if (withSrcZip != null) return withSrcZip
        return candidates().firstOrNull { isHomeWithModules(it) }
    }

    /** Vrai ssi le home porte `lib/src.zip` (source attachée). */
    fun aSrcZip(home: Path): Boolean = Files.isRegularFile(home.resolve("lib").resolve("src.zip"))

    private fun isHomeWithSrcZip(home: Path): Boolean = runCatching { aSrcZip(home) }.getOrDefault(false)

    private fun isHomeWithModules(home: Path): Boolean =
        runCatching { Files.isRegularFile(home.resolve("lib").resolve("modules")) }.getOrDefault(false)
}
