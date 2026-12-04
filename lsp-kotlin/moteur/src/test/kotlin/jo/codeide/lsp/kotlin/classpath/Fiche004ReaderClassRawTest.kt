package jo.codeide.lsp.kotlin.classpath

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fiche 004 — LecteurClassBrutTest : tests du lecteur de class-files BRUT
 * (K3) — deux vérités :
 *  - une classe SYNTHÉTIQUE fabriquée octet par octet (contrôle total du
 *    format : super, interfaces, absence de @Metadata) ;
 *  - une classe RÉELLE du kotlin-stdlib du classpath de test
 *    (`kotlin.text.StringsKt` — facade Kotlin avec @Metadata ;
 *    `kotlin.jvm.internal.Intrinsics` — classe Java, négatif honnête).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 */
class Fiche004ReaderClassRawTest {

    /** Les octets d'une ressource du classpath de test (jar stdlib réel). */
    private fun bytesResource(path: String): ByteArray =
        checkNotNull(
            java.lang.ClassLoader.getSystemResourceAsStream(path)?.use { stream -> stream.readBytes() },
        ) { "ressource introuvable : $path" }

    @Test
    fun `class-synthetic---identity,-super-and-interfaces-lues`() {
        val bytes = fabriqueClass("a.b.C", "x.y.Super", listOf("i.Iface", "j.Autre"))
        val infos = assertNotNull(ReaderClassRaw.lire(bytes), "classe synthétique lisible")
        assertEquals("a.b.C", infos.fqcn)
        assertEquals("x.y.Super", infos.superFqcn)
        assertEquals(listOf("i.Iface", "j.Autre"), infos.interfaces)
        assertNull(infos.metadonnees, "aucune @Metadata dans une classe synthétique")
    }

    @Test
    fun `class-synthetic-without-super---super-null-(java-lang-Object)`() {
        val infos = assertNotNull(ReaderClassRaw.lire(fabriqueClass("a.Racine", null, emptyList())))
        assertNull(infos.superFqcn, "super_class = 0 se lit null (java.lang.Object)")
        assertTrue(infos.interfaces.isEmpty())
    }

    @Test
    fun `bytes-invalides---null,-never-d'exception-(D3)`() {
        assertNull(ReaderClassRaw.lire(ByteArray(0)))
        assertNull(ReaderClassRaw.lire(byteArrayOf(1, 2, 3, 4)))
        assertNull(ReaderClassRaw.lire("du texte".toByteArray()))
    }

    @Test
    fun `class-Kotlin-real-of-stdlib---identity-and-metadata-reconstruite`() {
        // StringsKt : facade multi-fichiers RÉELLE (k=4, @Metadata avec
        // mv/k/xi/d1) — le PROPOS du lecteur : l'annotation est reconstruite
        // en instance kotlin.Metadata exploitable. La superclasse est
        // RÉELLE (la facade multi-fichiers étend sa dernière partie).
        val infos =
            assertNotNull(
                ReaderClassRaw.lire(bytesResource("kotlin/text/StringsKt.class")),
                "classe réelle lisible",
            )
        assertEquals("kotlin.text.StringsKt", infos.fqcn)
        assertNotNull(infos.metadonnees, "@Metadata reconstruite")
        assertEquals("kotlin.text.StringsKt___StringsKt", infos.superFqcn)
    }

    @Test
    fun `class-JAVA-real-of-stdlib---pas-of-metadata-(negatif-honest)`() {
        // Intrinsics est une classe JAVA du stdlib (« Compiled from
        // Intrinsics.java », aucun @Metadata) : le lecteur rend
        // metadonnees = null, sans erreur.
        val infos =
            assertNotNull(
                ReaderClassRaw.lire(bytesResource("kotlin/jvm/internal/Intrinsics.class")),
                "classe réelle lisible",
            )
        assertEquals("kotlin.jvm.internal.Intrinsics", infos.fqcn)
        assertNull(infos.metadonnees, "négatif honnête : une classe Java ne porte pas @Metadata")
    }

    /**
     * Fabrique une classe minimale VALIDE octet par octet (JLS §4.1) :
     * magie, versions, pool réduit aux paires {Utf8, Class} dans l'ordre
     * (this, super, interfaces), AUCUN champ/méthode/attribut — le
     * contrôle total du format sans compilateur.
     *
     * @param fqcn le nom pleinement qualifié de la classe ;
     * @param superFqcn la superclasse (`null` = super_class 0 =
     *        java.lang.Object) ;
     * @param interfaces les interfaces directes ;
     * @return les octets du fichier de classe.
     */
    private fun fabriqueClass(
        fqcn: String,
        superFqcn: String?,
        interfaces: List<String>,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            stream.writeInt(0xCAFEBABE.toInt())
            stream.writeShort(0) // minor_version
            stream.writeShort(52) // major_version (Java 8)
            val nbPairs = 1 + (if (superFqcn != null) 1 else 0) + interfaces.size
            stream.writeShort(nbPairs * 2 + 1) // constant_pool_count (+1 : index 0 inutilisé)

            /** Une entrée Utf8 (l'index de pool suit l'ordre d'écriture). */
            fun utf8(text: String) {
                stream.writeByte(1)
                val bytes = text.toByteArray(Charsets.UTF_8)
                stream.writeShort(bytes.size)
                stream.write(bytes)
            }
            fun classe(nameUtf8: Int) {
                stream.writeByte(7)
                stream.writeShort(nameUtf8)
            }

            // L'index de pool suit strictement l'ordre d'écriture : chaque
            // Utf8 occupe 1 index, chaque Class en occupe 1.
            var index = 1
            val thisUtf8 = index
            utf8(fqcn.replace('.', '/'))
            index++
            classe(thisUtf8)
            index++
            var superClass = 0
            if (superFqcn != null) {
                val superUtf8 = index
                utf8(superFqcn.replace('.', '/'))
                index++
                classe(superUtf8)
                index++
                superClass = superUtf8 + 1
            }
            val ifaceClasses = mutableListOf<Int>()
            for (iface in interfaces) {
                val ifaceUtf8 = index
                utf8(iface.replace('.', '/'))
                index++
                classe(ifaceUtf8)
                index++
                ifaceClasses.add(ifaceUtf8 + 1)
            }
            stream.writeShort(0x0021) // access_flags : public super
            stream.writeShort(thisUtf8 + 1) // this_class
            stream.writeShort(superClass) // super_class (0 = java.lang.Object)
            stream.writeShort(ifaceClasses.size)
            ifaceClasses.forEach { stream.writeShort(it) }
            stream.writeShort(0) // fields_count
            stream.writeShort(0) // methods_count
            stream.writeShort(0) // attributes_count
        }
        return output.toByteArray()
    }
}
