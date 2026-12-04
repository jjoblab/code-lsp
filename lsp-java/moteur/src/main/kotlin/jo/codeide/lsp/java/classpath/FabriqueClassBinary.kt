package jo.codeide.lsp.java.classpath

import java.io.ByteArrayOutputStream

/**
 * Fabrique de fichiers de classe binaires minimaux, émise octet par octet
 * (étage N1, cahier fiche 042).
 *
 * Le moteur embarque des **stubs des intrinsèques du compilateur**
 * (`java.lang.invoke.StringConcatFactory`, `java.lang.runtime.ObjectMethods`,
 * `java.lang.runtime.SwitchBootstraps`) pour refermer les hiérarchies
 * binaires des builds Gradle relus sans image jrt. Ces octets alimentent le
 * lecteur de classes d'ecj (`ClassFileReader.read(byte[], String)`) : ils ne
 * sont **jamais chargés dans la JVM**, seule la validité du format importe.
 *
 * Le format émis est le format de classe minimal documenté (JVM Spec §4) :
 * `CA FE BA BE`, version **52** (Java 8 — conforme au contrat de la fiche :
 * versions mineure et majeure haute à 0, majeure 52), une classe `public`
 * étendant `java.lang.Object` ou un super explicite, sans champs, avec un
 * constructeur public sans argument optionnel (`aload_0 ; invokespecial
 * java/lang/Object.<init>()V ; return`).
 *
 * La fabrique sert aussi de **fabricant de fixtures** côté tests (jar
 * `batisse.Biblio` étendant un intrinsèque, fiche 042) : un compilateur
 * système (javac) n'est pas requis — les octets sont produits par le code,
 * déterministes et reproductibles sur toute machine.
 */
public object FabriqueClassBinary {

    private const val CONSTANT_UTF8: Int = 1
    private const val CONSTANT_CLASS: Int = 7
    private const val CONSTANT_METHODREF: Int = 10
    private const val CONSTANT_NAME_AND_TYPE: Int = 12

    private const val ACC_PUBLIC: Int = 0x0001
    private const val ACC_SUPER: Int = 0x0020

    /**
     * Émet les octets d'une classe publique vide.
     *
     * @param fqcn nom entièrement qualifié de la classe (points) ; le
     *   descripteur interne est converti en slashes.
     * @param superFqcn super-classe déclarée (défaut `java.lang.Object`).
     * @param constructeurPublic si vrai, émet un constructeur public sans
     *   argument déléguant au super (nécessaire pour éviter le diagnostic
     *   « Implicit super constructor is undefined » quand la fixture est
     *   étendue par une source, cf. fiche 042).
     * @return les octets du fichier de classe, version 52.
     */
    @JvmStatic
    public fun bytes(fqcn: String, superFqcn: String = "java.lang.Object", constructorPublic: Boolean = true): ByteArray {
        val output = ByteArrayOutputStream(160)
        val buffer = DataOutputStreamFrancais(output)

        // --- en-tête ---
        buffer.u4(0xCAFEBABE)
        buffer.u2(0) // version mineure
        buffer.u2(52) // version majeure = Java 8 (contrat fiche 042)

        // --- table de constantes ---
        val utf8s = ArrayList<String>()
        fun indexUtf8(value: String): Int {
            utf8s.add(value)
            return utf8s.size // indices commencent à 1
        }
        val nameInternal = fqcn.replace('.', '/')
        val superInternal = superFqcn.replace('.', '/')

        val idxClass = indexUtf8(nameInternal) // → CONSTANT_Class
        val idxSuper = indexUtf8(superInternal) // → CONSTANT_Class
        val idxInit = indexUtf8("<init>")
        val idxDescVide = indexUtf8("()V")
        val idxObject = indexUtf8("java/lang/Object")
        val idxCode = indexUtf8("Code")

        // La table est écrite en une passe : UTF8 (dans l'ordre d'enregistrement,
        // indices 1..utf8s.size), puis Class×2, Methodref, NameAndType.
        val nbConstantes = utf8s.size + 4
        buffer.u2(nbConstantes + 1)
        for (value in utf8s) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            buffer.u1(CONSTANT_UTF8)
            buffer.u2(bytes.size)
            buffer.bytes(bytes)
        }
        val base = utf8s.size
        val idxClassCetteClass = base + 1
        val idxClassSuper = base + 2
        val idxMethodref = base + 3
        val idxNameAndType = base + 4
        buffer.u1(CONSTANT_CLASS)
        buffer.u2(idxClass)
        buffer.u1(CONSTANT_CLASS)
        buffer.u2(idxSuper)
        buffer.u1(CONSTANT_METHODREF)
        buffer.u2(idxObject)
        buffer.u2(idxNameAndType)
        buffer.u1(CONSTANT_NAME_AND_TYPE)
        buffer.u2(idxInit)
        buffer.u2(idxDescVide)

        // --- corps de la classe ---
        buffer.u2(ACC_PUBLIC or ACC_SUPER)
        buffer.u2(idxClassCetteClass)
        buffer.u2(idxClassSuper)
        buffer.u2(0) // interfaces
        buffer.u2(0) // champs
        if (constructorPublic) {
            buffer.u2(1) // une méthode
            buffer.u2(ACC_PUBLIC)
            buffer.u2(idxInit)
            buffer.u2(idxDescVide)
            // attribut Code : max_stack 1, max_locals 1, aload_0, invokespecial, return
            val lengthCode = 2 + 2 + 4 + 5 + 2 + 2 // 17
            buffer.u2(1) // un attribut
            buffer.u2(idxCode)
            buffer.u4(lengthCode.toLong())
            buffer.u2(1) // max_stack
            buffer.u2(1) // max_locals
            buffer.u4(5) // longueur du code
            buffer.u1(0x2a) // aload_0
            buffer.u1(0xb7) // invokespecial
            buffer.u2(idxMethodref)
            buffer.u1(0xb1) // return
            buffer.u2(0) // table d'exceptions
            buffer.u2(0) // attributs de Code
        } else {
            buffer.u2(0) // aucune méthode
        }
        buffer.u2(0) // attributs de classe
        return output.toByteArray()
    }

    /** Petit écrivain gros-boutiste sans dépendance (DataOutputStream a une API throwing). */
    private class DataOutputStreamFrancais(private val output: ByteArrayOutputStream) {
        fun u1(value: Int) {
            output.write(value and 0xff)
        }

        fun u2(value: Int) {
            output.write((value ushr 8) and 0xff)
            output.write(value and 0xff)
        }

        fun u4(value: Long) {
            output.write(((value ushr 24) and 0xff).toInt())
            output.write(((value ushr 16) and 0xff).toInt())
            output.write(((value ushr 8) and 0xff).toInt())
            output.write((value and 0xff).toInt())
        }

        fun bytes(bytes: ByteArray) {
            output.write(bytes, 0, bytes.size)
        }
    }
}
