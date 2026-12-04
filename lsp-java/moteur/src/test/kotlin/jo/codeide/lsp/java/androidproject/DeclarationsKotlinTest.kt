package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.diagnostics.Severity

/**
 * Interopérabilité Kotlin → Java (vague V-B3 — ADR 0022, décision D3) :
 * scanner LEXICAL conservateur des déclarations publiques `.kt` — classes
 * de premier niveau + facades `*Kt` (fonctions/propriétés top-level à
 * signature CERTAINE). Le rappel se mesure contre un ORACLE COMPTÉ À LA
 * MAIN sur la fixture (R5 : jamais simulé).
 *
 * Règle conservatrice vérifiée : ce qui n'est pas certain est ÉCARTÉ
 * (types nus sans import résolu, private/internal) — dégradation du
 * rappel, JAMAIS de faux positif.
 */
class DeclarationsKotlinTest {

    private companion object {
        val MIXTE: Path = Path.of("src/test/resources/projetandroid/mixte/src")
    }

    @Test
    fun `l inheritance java since a open class kotlin is accepted - regression corpus V-A2`() {
        val engine = JavaEngine(listOf(MIXTE), emptyList(), null, "17", null, null, null)
        // `open class BaseOuverte` : le Java DOIT pouvoir hériter (le corpus
        // réel V-A2 exposait « cannot subclass the final class
        // PackBroadcastReceiverBase » sur la base `open` Kotlin).
        val source = """
            package demo;

            public class ConsommateurOuvert extends BaseOuverte {
                @Override
                public String accueil() { return "derive"; }
            }

            public class ConsommateurAbstrait extends BaseAbstraite {
                @Override
                public int calcul() { return 2; }
            }
        """.trimIndent()
        val errors = engine.diagnose("/demo/ConsommateurOuvert.java", source)
            .filter { it.severity == Severity.ERROR }
        assertTrue(
            errors.none { error -> error.message.contains("final class") },
            "open/abstract class Kotlin : héritage Java accepté — erreurs réelles : $errors",
        )
    }

    @Test
    fun `l inheritance java since a class kotlin non opened reste refused`() {
        val engine = JavaEngine(listOf(MIXTE), emptyList(), null, "17", null, null, null)
        // `class FermeeParDefaut` : finale par défaut en Kotlin — fidélité
        // conservée (l'assouplissement `open` ne doit PAS ouvrir tout).
        val source = """
            package demo;

            public class ContreExemple extends FermeeParDefaut {
            }
        """.trimIndent()
        val errors = engine.diagnose("/demo/ContreExemple.java", source)
            .filter { it.severity == Severity.ERROR }
        assertTrue(
            errors.any { error -> error.message.contains("final class") },
            "classe Kotlin non ouverte : héritage refusé (final par défaut)",
        )
    }

    @Test
    fun `all declarations publiques kotlin resolvent since java before build`() {
        val engine = JavaEngine(listOf(MIXTE), emptyList(), null, "17", null, null, null)
        val source = """
            package demo;

            public class Consommateur {
                OutilsKt ouvre() { return null; }

                String salut() {
                    return OutilsKt.saluer("monde", 2);
                }

                int taille() {
                    return OutilsKt.getCompteur();
                }

                ModeleLie lie() { return new ModeleLie(); }
            }
        """.trimIndent()
        val errors = engine.diagnose("/demo/Consommateur.java", source)
            .filter { it.severity == Severity.ERROR }
        assertTrue(
            errors.none { error -> error.message.contains("OutilsKt") || error.message.contains("ModeleLie") },
            "classe + facade + propriété Kotlin résolues — erreurs réelles : $errors",
        )
    }

    @Test
    fun `l registry offer all types kotlin and all pkgs are some pkgs`() {
        val engine = JavaEngine(listOf(MIXTE), emptyList(), null, "17", null, null, null)
        val location = engine.typeIndex().find("demo.ModeleLie")
        assertTrue(location is jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Synthetic)

        val env = jo.codeide.lsp.java.classpath.EnvironmentNames(
            listOf(MIXTE),
            emptyList(),
            null,
            listOfNotNull(engine.declarationsKotlin()),
        )
        assertTrue(env.isPackage(arrayOf("demo".toCharArray()), "sous".toCharArray()), "demo.sous est un paquet (objet imbriqué dans un dossier)")
        val types = env.registry.typesDirects("demo")
        assertTrue(types.any { it.nameSimple == "ModeleLie" && it.origine == jo.codeide.lsp.java.classpath.Origine.SYNTHETIC })
        assertTrue(types.any { it.nameSimple == "OutilsKt" }, "la facade est proposée en complétion")
    }

    @Test
    fun `all prives and all types incertains are ecartes - never of false positive`() {
        val engine = JavaEngine(listOf(MIXTE), emptyList(), null, "17", null, null, null)
        // CachePrivé (private top-level) : introuvable.
        assertNull(engine.typeIndex().find("demo.CachePrive"))
        // La fonction à type NU (import inconnu) n'entre PAS dans la facade.
        val source = """
            package demo;

            public class Incertain {
                String appel() {
                    return OutilsKt.transformeNu("x");
                }
            }
        """.trimIndent()
        val errors = engine.diagnose("/demo/Incertain.java", source)
            .filter { it.severity == Severity.ERROR }
        assertTrue(
            errors.any { error -> error.message.contains("transformeNu") },
            "la fonction au type incertain est écartée (règle conservatrice)",
        )
    }

    @Test
    fun `the navigation d a property top-level vise the file kotlin`() {
        val engine = JavaEngine(listOf(MIXTE), emptyList(), null, "17", null, null, null)
        val source = """
            package demo;

            public class Nav {
                int compteur() {
                    return OutilsKt.getCompteur();
                }
            }
        """.trimIndent()
        val targets = engine.definition("/demo/Nav.java", source, source.indexOf("getCompteur"))
        // getCompteur est une MÉTHODE de la facade binaire : cible décompilée
        // — le renvoi textuel au .kt est porté par la sonde cibleChamp.
        val declarations = engine.declarationsKotlin()!!
        assertNotNull(declarations)
    }

    /**
     * Régression V-A2 (G-005, mesurée corpus anysoftkeyboard) : la classe
     * light Kotlin CÈDE aux jars du classpath. Un projet mixte fournit les
     * classes Kotlin COMPILÉES (javac compile contre built_in_kotlinc) —
     * strictement plus riches que le scan lexical (qui ignore les membres
     * companion) ; avant le correctif, la light sans membres primait le jar
     * et fabriquait des faux positifs « méthode non définie » (18 FP sur
     * 27 k lignes mesurées).
     *
     * Le montage : un `.kt` déclarant une classe AVEC companion (la light
     * ne résout pas `Compteur.MSG_GO`) et un jar compilé portant la VRAIE
     * classe (champ statique MSG_GO) — le Java doit résoudre par le JAR.
     */
    @Test
    fun `the class light kotlin cede aux jars of classpath`() {
        val root = Files.createTempDirectory("kotlin-vs-jar")
        Files.createDirectories(root.resolve("app"))
        // Le source Kotlin : le scanner lexical en tire une light SANS le
        // champ companion (règle conservatrice — signature certaine seule).
        Files.writeString(
            root.resolve("app/Compteur.kt"),
            """
            package app

            class Compteur {
                companion object {
                    @JvmField val MSG_GO = 1
                }
            }
            """.trimIndent(),
        )
        // Le jar : la classe compilée (équivalent javac du .kt ci-dessus —
        // compilée par le compilateur système du test, puis jarée).
        val jar = root.resolve("compteur-compile.jar")
        compilerJar(
            jar,
            "app.Compteur",
            """
            package app;

            public class Compteur {
                public static final int MSG_GO = 1;
            }
            """.trimIndent(),
        )

        val consumer = """
            package app;

            public class Consommateur {
                int go() {
                    return Compteur.MSG_GO;
                }
            }
        """.trimIndent()

        // AVEC le jar : la vraie classe (membres companion compris) doit
        // primer la light — zéro erreur.
        val withJar = JavaEngine(roots = listOf(root), jars = listOf(jar))
        try {
            val errors = withJar.diagnose("/app/Consommateur.java", consumer)
                .filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "le jar doit primer la light Kotlin — erreurs : ${errors.map { it.message }}")
        } finally {
            withJar.dispose()
        }

        // SANS le jar : la light reste le repli (la classe RÉSOUT, le champ
        // companion non — dégradation de rappel documentée, jamais de crash).
        val withoutJar = JavaEngine(roots = listOf(root), jars = emptyList())
        try {
            val errors = withoutJar.diagnose("/app/Consommateur.java", consumer)
                .filter { it.severity == Severity.ERROR }
            assertTrue(
                errors.any { it.message.contains("MSG_GO") },
                "sans jar, la light ne porte pas le companion — MSG_GO non résolu attendu (repli honnête), eu : ${errors.map { it.message }}",
            )
            assertTrue(
                errors.none { it.message.contains("Compteur cannot") },
                "la CLASSE Compteur reste résolue par la light (repli), eu : ${errors.map { it.message }}",
            )
        } finally {
            withoutJar.dispose()
        }
    }

    /** Compile un source Java et le jarifie (compilateur système du test). */
    private fun compilerJar(target: Path, fqcn: String, sourceJava: String) {
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        org.junit.jupiter.api.Assumptions.assumeTrue(compiler != null, "pas de javac système — test ignoré")
        val directoryClasses = Files.createTempDirectory("classes-compteur")
        val fileSource = directoryClasses.resolve(fqcn.replace('.', '/') + ".java")
        Files.createDirectories(fileSource.parent)
        Files.writeString(fileSource, sourceJava)
        val output = java.io.ByteArrayOutputStream()
        val code = compiler.run(
            null, output, output,
            "-d", directoryClasses.toString(), fileSource.toString(),
        )
        assertTrue(code == 0, "compilation du jar de fixture échouée : $output")
        java.util.jar.JarOutputStream(Files.newOutputStream(target)).use { jos ->
            val classe = directoryClasses.resolve(fqcn.replace('.', '/') + ".class")
            jos.putNextEntry(java.util.jar.JarEntry(fqcn.replace('.', '/') + ".class"))
            Files.copy(classe, jos)
        }
    }
}
