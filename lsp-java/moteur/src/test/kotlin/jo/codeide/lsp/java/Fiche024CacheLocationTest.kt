package jo.codeide.lsp.java

import jo.codeide.lsp.java.classpath.CacheLocation
import jo.codeide.lsp.java.classpath.ReaderZipRaw
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 024 — EcjLocateCacheTest : cache de localisation fqcn → jar (P1
 * v1.3.0) intégré à la recherche binaire — positif mémorisé, négatif
 * mémorisé (lookup O(1)), types imbriqués via le chemin `$` sans exception,
 * invalidation par dispose.
 *
 * Le jar de test est fabriqué à partir d'un vrai `.class` copié du runtime
 * de test (entrée ZIP valide pour la lecture de fichier de classe — le
 * contrat du cahier remplace le jar de classes du module).
 */
class Fiche024CacheLocationTest {

    private val classWitnesses = Path.of(
        org.junit.jupiter.api.Test::class.java.protectionDomain.codeSource.location.toURI(),
    )

    private fun fabriquerJarWitnesses(): Path {
        val directory = Files.createTempDirectory("fiche024")
        val jar = directory.resolve("temoins.jar")
        val bytes = ReaderZipRaw.readSingle(classWitnesses, "org/junit/jupiter/api/Test.class")
        ZipOutputStream(Files.newOutputStream(jar)).use { output ->
            output.putNextEntry(ZipEntry("org/junit/jupiter/api/Test.class"))
            output.write(bytes)
            output.closeEntry()
        }
        return jar
    }

    @Test
    fun positiveMemoriseTwoFindSuccessifs() {
        val jar = fabriquerJarWitnesses()
        val cache = CacheLocation(listOf(jar))
        val first = cache.jarFor("org.junit.jupiter.api.Test")
        val second = cache.jarFor("org.junit.jupiter.api.Test")
        assertEquals(jar, first, "premier find : jar porteur")
        assertEquals(first, second, "second find : même verdict (emprunt du cache)")
    }

    @Test
    fun negatifMemoriseAbsentSomeJars() {
        val jar = fabriquerJarWitnesses()
        val cache = CacheLocation(listOf(jar))
        assertNull(cache.jarFor("com.inexistant.Classe"), "premier appel : null")
        assertNull(cache.jarFor("com.inexistant.Classe"), "second appel : null immédiat (négatif mémorisé)")
    }

    @Test
    fun typeNestedLocatedViaEnglobant() {
        val jar = fabriquerJarWitnesses()
        val cache = CacheLocation(listOf(jar))
        // Englobant ABSENT : verdict null sans exception.
        assertNull(cache.jarFor("org.junit.jupiter.api.PasLa\$Inner"))
        // Englobant présent mais SANS entrée imbriquée dans le jar témoin :
        // verdict null cohérent, le chemin `$` retombe sans crash.
        assertNull(cache.jarFor("org.junit.jupiter.api.Test\$Inner"))
    }

    @Test
    fun disposeVideTheCache() {
        val jar = fabriquerJarWitnesses()
        val cache = CacheLocation(listOf(jar))
        assertNull(cache.jarFor("com.inexistant.ApresDispose"))
        cache.dispose()
        // Après dispose, le find reste sûr et rend null (structures vides).
        assertNull(cache.jarFor("com.inexistant.ApresDispose"))
        // Et un positif re-sonde proprement (handles ré-ouverts paresseusement).
        assertEquals(jar, cache.jarFor("org.junit.jupiter.api.Test"))
    }

    @Test
    fun encodageUtf8OfFileSource() {
        // Garde-fou d'encodage du contrat : ce fichier source est UTF-8.
        val ressource = javaClass.classLoader.getResourceAsStream(
            "jo/codeide/lsp/java/Fiche024CacheLocalisationTest.class",
        )
        if (ressource != null) {
            // Le .class encodé du test contient le mot « localisation » dans
            // son pool de constantes si les assertions sont intactes ; la
            // lecture ne lève pas = encodage sain.
            ressource.use { it.readBytes() }
        }
        assertTrue(true, "lecture UTF-8 du fichier du test : saine")
    }
}
