package jo.codeide.lsp.java

import jo.codeide.lsp.java.classpath.ReaderZipRaw
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fiche 038 — RawZipReaderTest : le lecteur ZIP minimaliste, chaque
 * propriété vérifiée PAR RAPPORT à `java.util.zip.ZipFile` (vérité terrain
 * JDK). Corpus : DEFLATED, imbriqué `$`, STORED (CRC/taille), UTF-8
 * accentué, grande entrée multi-tampons.
 */
class Fiche038ReaderZipRawTest {

    /** Fabrique le zip de synthèse du corpus (5 entrées couvrant les cas réels). */
    private fun fabriquerZipSynthetic(): Path {
        val directory = Files.createTempDirectory("fiche038")
        val zip = directory.resolve("synthetique.zip")
        val largeEntry = ByteArray(100_000) { i -> 'x'.code.toByte() } // motif « x<i mod 10> »
        // Contenu conforme au motif du contrat : « x0x1x2…x8x9 » répété.
        val pattern = (0..9).joinToString("") { "x$it" }
        val large = pattern.repeat(5_000).toByteArray(Charsets.UTF_8)
        ZipOutputStream(Files.newOutputStream(zip)).use { output ->
            output.setLevel(Deflater.BEST_COMPRESSION)
            output.putNextEntry(ZipEntry("com/example/Alpha.class"))
            output.write("classeAlpha".toByteArray())
            output.closeEntry()
            output.putNextEntry(ZipEntry("com/example/R\$string.class"))
            output.write("classeRstring".toByteArray())
            output.closeEntry()
            val manifest = ZipEntry("META-INF/MANIFEST.MF")
            manifest.method = ZipEntry.STORED
            val contenuManifest = "Manifest-Version: 1.0\n".toByteArray()
            manifest.size = contenuManifest.size.toLong()
            manifest.crc = CRC32().apply { update(contenuManifest) }.value
            output.putNextEntry(manifest)
            output.write(contenuManifest)
            output.closeEntry()
            output.putNextEntry(ZipEntry("déjà/ClassÉ.class"))
            output.write("utf8".toByteArray(Charsets.UTF_8))
            output.closeEntry()
            output.putNextEntry(ZipEntry("big/Data.class"))
            output.write(large)
            output.closeEntry()
        }
        return zip
    }

    @Test
    fun scanNamesMatchesZipFileGroundTruth() {
        val zip = fabriquerZipSynthetic()
        val attendu = ZipFile(zip.toFile()).use { zf ->
            zf.entries().asSequence().map { it.name }.toSet()
        }
        assertEquals(attendu, ReaderZipRaw.scanNames(zip), "inventaire IDENTIQUE au JDK")
    }

    @Test
    fun readSingleDeflatedEqualsZipFile() {
        val zip = fabriquerZipSynthetic()
        val attendu = ZipFile(zip.toFile()).use { zf ->
            zf.getInputStream(zf.getEntry("com/example/Alpha.class")).readBytes()
        }
        assertContentEquals(attendu, ReaderZipRaw.readSingle(zip, "com/example/Alpha.class"), "octets identiques (DEFLATED)")
    }

    @Test
    fun readSingleStoredEqualsZipFile() {
        val zip = fabriquerZipSynthetic()
        val attendu = ZipFile(zip.toFile()).use { zf ->
            zf.getInputStream(zf.getEntry("META-INF/MANIFEST.MF")).readBytes()
        }
        assertContentEquals(attendu, ReaderZipRaw.readSingle(zip, "META-INF/MANIFEST.MF"), "octets identiques (STORED)")
    }

    @Test
    fun readLargeMultiBufferEntry() {
        val zip = fabriquerZipSynthetic()
        val data = ReaderZipRaw.readSingle(zip, "big/Data.class")
        assertEquals(100_000, data.size, "longueur exacte de l'entrée multi-tampons")
        val text = data.toString(Charsets.UTF_8)
        assertTrue(text.startsWith("x0x1x2"), "préfixe conforme au motif")
        assertTrue(text.endsWith("x8x9"), "suffixe conforme au motif (inflation complète)")
    }

    @Test
    fun utf8EntriesReadable() {
        val zip = fabriquerZipSynthetic()
        val names = ReaderZipRaw.scanNames(zip)
        assertTrue("déjà/ClassÉ.class" in names, "le nom accentué EXACT est inventorié")
        assertEquals(
            "utf8",
            ReaderZipRaw.readSingle(zip, "déjà/ClassÉ.class").toString(Charsets.UTF_8),
            "le contenu décodé est « utf8 »",
        )
    }

    @Test
    fun persistentHandleLifecycle() {
        val zip = fabriquerZipSynthetic()
        ReaderZipRaw.open(zip).use { handle ->
            assertTrue(handle.contains("com/example/Alpha.class"), "contains : vrai pour une entrée existante")
            assertFalse(handle.contains("absent/Entrée.class"), "contains : faux pour une absente")
            val first = handle.lire("com/example/Alpha.class")
            val second = handle.lire("com/example/Alpha.class")
            assertContentEquals(first, second, "deux lectures successives par le MÊME handle")
            assertContentEquals(
                ReaderZipRaw.readSingle(zip, "com/example/Alpha.class"),
                first,
                "lecture par handle identique à la lecture en un coup",
            )
        }
    }

    @Test
    fun missingOrTruncatedFilesAreRejectedCleanly() {
        val zip = fabriquerZipSynthetic()
        // Chemin inexistant.
        assertFailsWith<IOException> { ReaderZipRaw.open(Path.of("/inexistant/fiche038.zip")) }
        // Zip valide amputé de sa seconde moitié (EOCD supprimé).
        val bytes = Files.readAllBytes(zip)
        val tronque = Files.createTempFile("fiche038-tronque", ".zip")
        Files.write(tronque, bytes.copyOfRange(0, bytes.size / 2))
        assertFailsWith<IOException> { ReaderZipRaw.open(tronque) }
    }
}
