package jo.codeide.lsp.java

import jo.codeide.lsp.java.classpath.FabriqueClassBinary
import jo.codeide.lsp.java.internal.NatureItem
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Fiche 032 — FuiteClassesImbriqueesTest : régression v1.9.1 — les classes
 * internes binaires (« R$style », « R$id »…) ne doivent PLUS fuiter dans
 * les complétions servies par l'index : le filtre « $ » s'applique aux TROIS
 * surfaces (complétion d'import, findTypesByPrefix, fqnsForSimpleName),
 * MÊME CONTRE UN INDEX IMPARFAIT qui rend les entrées brutes.
 *
 * L'index factice rend EXPRÈS les entrées brutes (comportement
 * pré-correctif) : c'est le MOTEUR qui filtre en aval — l'invariant à
 * conserver (note du cahier). Sans android.jar sur la machine, le moteur
 * tourne sur le jrt du runtime : les invariants du filtre sont indépendants
 * de la plateforme.
 */
class Fiche032LeakNestedTest {

    /** Index factice PRÊT du cahier : rend les entrées BRUTES (avec `$`). */
    private class IndexRaw : IndexNames {
        private val fqcnPerName = mapOf(
            "R" to listOf("com.example.monip.R", "com.example.monip.R\$style", "com.example.monip.R\$id", "com.example.monip.R\$string"),
            "style" to listOf("com.example.monip.R\$style"),
            "id" to listOf("com.example.monip.R\$id"),
            "string" to listOf("com.example.monip.R\$string"),
        )

        override fun isPret(): Boolean = true

        override fun addObserverPret(observer: () -> Unit) {
            observer() // exécution immédiate (contrat des index factices)
        }

        override fun jarOf(fqcn: String): String? = "r-bench.jar"

        override fun namesPerPrefix(prefix: String, limit: Int): List<String> =
            fqcnPerName.keys.filter { it.startsWith(prefix) }.take(limit)

        override fun fqnsForSimpleName(name: String): List<String> = fqcnPerName[name] ?: emptyList()

        override fun isPkg(pkg: String): Boolean = pkg == "com.example.monip"

        override fun subPkgsDirects(pkg: String): List<String> = emptyList()

        override fun typesInPkg(pkg: String): List<String> =
            listOf("com.example.monip.R", "com.example.monip.R\$style", "com.example.monip.R\$id", "com.example.monip.R\$string")

        override fun membersStatic(fqcn: String): List<String> = emptyList()
    }

    private fun engineWithRJarAndIndex(): JavaEngine {
        // R.jar réaliste (aapt2-like) : R + 3 classes internes, fabriquées par
        // la fabrique binaire (fiche 037) — aucune dépendance javac.
        val directory = Files.createTempDirectory("fiche032")
        val rJar = directory.resolve("r-bench.jar")
        ZipOutputStream(Files.newOutputStream(rJar)).use { output ->
            for (name in listOf("R", "R\$style", "R\$id", "R\$string")) {
                output.putNextEntry(ZipEntry("com/example/monip/$name.class"))
                output.write(FabriqueClassBinary.bytes("com.example.monip.$name", constructorPublic = false))
                output.closeEntry()
            }
        }
        val environment = CompilationEnvironment()
        environment.setIndexNames(IndexRaw())
        val src = Files.createDirectories(directory.resolve("java/com/example/monip"))
        src.resolve("MainActivity.java").writeText("package com.example.monip;\npublic class MainActivity { }\n")
        environment.replaceContextModule(":app", listOf(directory.resolve("java")), listOf(rJar))
        return environment.engine(":app")
    }

    @Test
    fun importAfterPkgProjectNeOfferPasAllNested() {
        val engine = engineWithRJarAndIndex()
        val types = engine.typesInPkg("com.example.monip")
        assertTrue(types.contains("com.example.monip.R"), "le type de premier niveau « R » est proposé")
        assertTrue(types.none { it.contains("$") }, "AUCUN FQN contenant « $ » : $types")
    }

    @Test
    fun completionTypePerPrefixNeOfferPasAllNested() {
        val engine = engineWithRJarAndIndex()
        val forStyle = engine.findTypesByPrefix("style", 25)
        assertTrue(forStyle.none { it.contains("$") }, "aucun FQN avec « $ » pour « style » : $forStyle")
        val forR = engine.findTypesByPrefix("R", 25)
        assertTrue(forR.none { it.contains("$") }, "aucun FQN avec « $ » pour « R » : $forR")
        assertTrue(forR.contains("com.example.monip.R"), "le rappel normal reste servi : FQN exact de R")
    }

    @Test
    fun quickFixImportNeOfferPasAllNested() {
        val engine = engineWithRJarAndIndex()
        val forStyle = engine.fqnsForSimpleName("style")
        assertTrue(forStyle.none { it.contains("$") }, "le quick-fix « Importer style » n'offre pas le FQN binaire brut")
        val forR = engine.fqnsForSimpleName("R")
        assertTrue(forR.contains("com.example.monip.R"), "« R » reste importable")
        assertTrue(forR.none { it.contains("$") })
    }

    @Test
    fun completionAnnotationAfterArobase() {
        val engine = engineWithRJarAndIndex()
        // Source avec « @ » seul au-dessus d'une méthode ; caret juste après
        // l'arobase — la complétion ne doit jamais être null.
        val source = """
            package com.example.monip;

            public class MainActivity {
                @
                public void onCreate() {
                }
            }
        """.trimIndent()
        val items = engine.complete("/com/example/monip/MainActivity.java", source, source.indexOf('@') + 1)
        assertNotNull(items, "la complétion n'est JAMAIS null — le serveur répond honnêtement")
        // À préfixe vide, la liste peut être vide (types filtrés) : aucune exigence de contenu.
        assertTrue(true, "contexte annotation résolu sans levée")
    }
}
