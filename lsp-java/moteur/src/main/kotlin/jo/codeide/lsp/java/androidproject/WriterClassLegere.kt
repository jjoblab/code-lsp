package jo.codeide.lsp.java.androidproject

import java.io.ByteArrayOutputStream

/**
 * Écrivain de fichiers de classe BINAIRES « light » (vague V-B — ADR 0021
 * option 1 : « fabrique de déclarations synthétiques », API-SEULE, pas de
 * corps). Généralisation de la fabrique d'intrinsèques (fiche 042) aux
 * champs et méthodes : R et ses imbriquées, BuildConfig, les classes
 * `*Binding`, les facades Kotlin.
 *
 * Les octets alimentent UNIQUEMENT le lecteur de classes d'ecj
 * (`ClassFileReader.read(byte[], String)`) — jamais la JVM : seule la
 * validité du FORMAT importe (JVM Spec §4), version 52 (Java 8, miroir de
 * la fiche 042). Les corps émis sont des REPLI honnêtes (renvoi de
 * défauts) : l'API suffit à la résolution, aux diagnostics et à la
 * complétion — un appel à `inflate(...)` d'une classe light est un
 * comportement d'exécution que seul le build réel sait produire.
 *
 * Ce que l'écrivain sait émettre :
 *  - drapeaux `public`, `final`, `abstract` ;
 *  - super-classe et interfaces explicites ;
 *  - champs statiques (finaux ou non) avec `ConstantValue` (int, boolean,
 *    String) ou descripteur de référence ;
 *  - méthodes statiques ou d'instance, avec ou sans corps de repli ;
 *  - constructeurs (déléguant au super sans argument).
 *
 * Chaque classe imbriquée est un FICHIER SÉPARÉ (`R$layout`) — la
 * convention du format de classe, pas un choix.
 *
 * La table de constantes est allouée SÉQUENTIELLEMENT (chaque entrée
 * réserve son index à l'ajout, les dépendances d'abord) et dédupliquée par
 * clé — l'écriture finale est une simple itération dans l'ordre des index.
 */
internal class WriterClassLegere private constructor(
    private val fqcn: String,
) {

    /** Une entrée de la table de constantes. */
    private sealed interface Entry {
        val key: String

        data class Utf8(override val key: String, val value: String) : Entry

        data class Integer(override val key: String, val value: Int) : Entry

        data class Chain(override val key: String, val idxUtf8: Int) : Entry

        data class Classe(override val key: String, val idxUtf8: Int) : Entry

        data class NameAndType(
            override val key: String,
            val idxName: Int,
            val idxDesc: Int,
        ) : Entry

        data class Methodref(
            override val key: String,
            val idxClass: Int,
            val idxNat: Int,
        ) : Entry
    }

    /** Constantes du format de classe utilisées ici. */
    private object Cst {
        const val UTF8 = 1
        const val INTEGER = 3
        const val STRING = 8
        const val CLASS = 7
        const val METHODREF = 10
        const val NAME_AND_TYPE = 12
        const val ACC_PUBLIC = 0x0001
        const val ACC_PRIVATE = 0x0002
        const val ACC_FINAL = 0x0010
        const val ACC_SUPER = 0x0020
        const val ACC_STATIC = 0x0008
        const val ACC_ABSTRACT = 0x0400
        const val ACC_SYNTHETIC = 0x1000
    }

    /** Un champ à émettre. */
    internal data class Field(
        val name: String,
        val descriptor: String,
        val static: Boolean,
        val final: Boolean,
        val visibility: Int,
        /** Valeur de constante (Int/Boolean/String) — null : pas d'attribut. */
        val constante: Any?,
    )

    /** Une méthode à émettre. */
    internal data class Method(
        val name: String,
        val descriptor: String,
        val static: Boolean,
        val abstract: Boolean,
        val visibility: Int,
        /** Constructeur déléguant au super () — émet un vrai code. */
        val constructor: Boolean,
    )

    /** La table de constantes ordonnée par index. */
    private val entries = ArrayList<Entry>()

    /** Déduplication par clé. */
    private val perKey = HashMap<String, Int>()

    private val fields = mutableListOf<Field>()
    private val methods = mutableListOf<Method>()
    private val interfaces = mutableListOf<String>()

    /** Entrées InnerClasses à émettre (l'imbriquée ET l'englobante portent
     *  l'attribut — convention javac, lue par le ClassFileReader d'ecj). */
    private val nested = mutableListOf<Nested>()

    /** Une classe interne déclarée par l'attribut InnerClasses. */
    private class Nested(
        val fqcnInternal: String,
        val fqcnExterne: String,
        val nameSimple: String,
        val flags: Int,
    )

    private var superFqcn: String = "java.lang.Object"
    private var final = false
    private var abstract = false

    /** Fabrique un écrivain pour un FQCN (points). */
    internal companion object {
        fun pour(fqcn: String): WriterClassLegere = WriterClassLegere(fqcn)

        /** Descripteur d'un type par FQCN/notation (`int` → `I`). */
        fun descriptorOf(fqcn: String): String = when (fqcn) {
            "int", "I" -> "I"
            "boolean", "Z" -> "Z"
            "long", "J" -> "J"
            "double", "D" -> "D"
            "float", "F" -> "F"
            "short", "S" -> "S"
            "byte", "B" -> "B"
            "char", "C" -> "C"
            "void", "V" -> "V"
            "java.lang.String", "String" -> "Ljava/lang/String;"
            else -> "L" + fqcn.replace('.', '/') + ";"
        }
    }

    /** Pose la super-classe (FQCN en points). */
    fun superClass(fqcn: String) {
        superFqcn = fqcn
    }

    /** Ajoute une interface implémentée (FQCN en points). */
    fun interfaceImplantee(fqcn: String) {
        interfaces += fqcn
    }

    /** Marque la classe finale. */
    fun final() {
        final = true
    }

    /** Marque la classe abstraite (les DataBinding le sont). */
    fun abstract() {
        abstract = true
    }

    /** Ajoute un champ (les constantes int/String/boolean sont émises). */
    fun field(
        name: String,
        descriptor: String,
        static: Boolean = true,
        finalField: Boolean = true,
        visibility: Int = Cst.ACC_PUBLIC,
        constante: Any? = null,
    ) {
        fields += Field(name, descriptor, static, finalField, visibility, constante)
    }

    /** Ajoute une méthode. */
    fun method(
        name: String,
        descriptor: String,
        static: Boolean = true,
        abstractMethod: Boolean = false,
        visibility: Int = Cst.ACC_PUBLIC,
        constructor: Boolean = false,
    ) {
        methods += Method(name, descriptor, static, abstractMethod, visibility, constructor)
    }

    /** Constructeur privé sans argument (R, R$layout, *Binding). */
    fun constructorPrivate() {
        methods += Method("<init>", "()V", static = false, abstract = false, visibility = Cst.ACC_PRIVATE, constructor = true)
    }

    /**
     * Déclare une classe INTERNE (attribut `InnerClasses` — JVM Spec §4.7.6)
     * : SANS lui, ecj ignore que `R$layout` est un membre de `R` et refuse
     * `R.layout` (« cannot be resolved or is not a field »). L'entrée se
     * pose sur l'ENGLOBANTE et sur l'IMBRIQUÉE elle-même (convention javac).
     *
     * @param nomSimple le nom de l'imbriquée (`layout`).
     * @param fqcnExterne le FQCN de l'englobante (`ns.R`).
     * @param drapeaux les drapeaux de l'imbriquée (public static final…).
     */
    fun nested(
        nameSimple: String,
        fqcnExterne: String,
        flags: Int = Cst.ACC_PUBLIC or Cst.ACC_STATIC or Cst.ACC_FINAL,
    ) {
        nested +=
            Nested(
                fqcnInternal = "$fqcnExterne\$$nameSimple",
                fqcnExterne = fqcnExterne,
                nameSimple = nameSimple,
                flags = flags,
            )
    }

    // ------------------------------------------------------------------ //
    // Table de constantes (allocation séquentielle dédupliquée)
    // ------------------------------------------------------------------ //

    private fun reserver(entry: Entry): Int {
        perKey[entry.key]?.let { return it }
        entries += entry
        val index = entries.size // la table commence à 1
        perKey[entry.key] = index
        return index
    }

    private fun indexUtf8(value: String): Int =
        reserver(Entry.Utf8("u:$value", value))

    private fun indexClass(fqcn: String): Int {
        val internal = fqcn.replace('.', '/')
        val idxName = indexUtf8(internal)
        return reserver(Entry.Classe("c:$internal", idxName))
    }

    private fun indexNameAndType(name: String, descriptor: String): Int {
        val idxName = indexUtf8(name)
        val idxDesc = indexUtf8(descriptor)
        return reserver(Entry.NameAndType("n:$name:$descriptor", idxName, idxDesc))
    }

    private fun indexMethodref(classe: String, name: String, descriptor: String): Int {
        val idxClass = indexClass(classe)
        val idxNat = indexNameAndType(name, descriptor)
        return reserver(Entry.Methodref("m:$classe:$name:$descriptor", idxClass, idxNat))
    }

    private fun indexInteger(value: Int): Int =
        reserver(Entry.Integer("i:$value", value))

    private fun indexChain(value: String): Int {
        val idxUtf8 = indexUtf8(value)
        return reserver(Entry.Chain("s:$value", idxUtf8))
    }

    // ------------------------------------------------------------------ //
    // Émission
    // ------------------------------------------------------------------ //

    /** Émet les octets du fichier de classe. */
    fun bytes(): ByteArray {
        // Résolution de TOUTE la table AVANT l'écriture : les indices
        // référencés par les attributs ConstantValue doivent exister au
        // moment où le compteur de pool est écrit (aucune allocation
        // pendant l'émission).
        val idxThis = indexClass(fqcn)
        val idxSuper = indexClass(superFqcn)
        val idxInterfaces = interfaces.map { indexClass(it) }
        for (field in fields) {
            indexUtf8(field.name)
            indexUtf8(field.descriptor)
            if (field.constante != null) indexConstante(field.constante)
        }
        for (method in methods) {
            indexUtf8(method.name)
            indexUtf8(method.descriptor)
        }
        val codes = methods.filter { !it.abstract }.associateWith { bodyOfFallback(it) }
        val idxCode = indexUtf8("Code")
        val idxConstantValue = indexUtf8("ConstantValue")
        val idxInnerClasses = indexUtf8("InnerClasses")
        val entriesNested =
            nested.map { nested ->
                Quad(
                    indexClass(nested.fqcnInternal),
                    indexClass(nested.fqcnExterne),
                    indexUtf8(nested.nameSimple),
                    nested.flags,
                )
            }

        val output = ByteArrayOutputStream(512)
        val w = OutputBigEndian(output)

        // En-tête.
        w.u4(0xCAFEBABE)
        w.u2(0)
        w.u2(52)
        w.u2(entries.size + 1)

        // Table de constantes, dans l'ordre des index.
        for (entry in entries) {
            when (entry) {
                is Entry.Utf8 -> {
                    w.u1(Cst.UTF8)
                    val bytes = entry.value.toByteArray(Charsets.UTF_8)
                    w.u2(bytes.size)
                    w.bytes(bytes)
                }
                is Entry.Integer -> {
                    w.u1(Cst.INTEGER)
                    w.u4(entry.value.toLong())
                }
                is Entry.Chain -> {
                    w.u1(Cst.STRING)
                    w.u2(entry.idxUtf8)
                }
                is Entry.Classe -> {
                    w.u1(Cst.CLASS)
                    w.u2(entry.idxUtf8)
                }
                is Entry.NameAndType -> {
                    w.u1(Cst.NAME_AND_TYPE)
                    w.u2(entry.idxName)
                    w.u2(entry.idxDesc)
                }
                is Entry.Methodref -> {
                    w.u1(Cst.METHODREF)
                    w.u2(entry.idxClass)
                    w.u2(entry.idxNat)
                }
            }
        }

        // Corps de la classe.
        var flags = Cst.ACC_PUBLIC or Cst.ACC_SUPER or Cst.ACC_SYNTHETIC
        if (final) flags = flags or Cst.ACC_FINAL
        if (abstract) flags = flags or Cst.ACC_ABSTRACT
        w.u2(flags)
        w.u2(idxThis)
        w.u2(idxSuper)
        w.u2(interfaces.size)
        for (index in idxInterfaces) w.u2(index)

        // Champs.
        w.u2(fields.size)
        for (field in fields) {
            var acces = field.visibility
            if (field.static) acces = acces or Cst.ACC_STATIC
            if (field.final) acces = acces or Cst.ACC_FINAL
            w.u2(acces)
            w.u2(indexUtf8(field.name))
            w.u2(indexUtf8(field.descriptor))
            if (field.constante != null) {
                val idxConstante = indexConstante(field.constante)
                w.u2(1)
                w.u2(idxConstantValue)
                w.u4(2L)
                w.u2(idxConstante)
            } else {
                w.u2(0)
            }
        }

        // Méthodes.
        w.u2(methods.size)
        for (method in methods) {
            var acces = method.visibility
            if (method.static) acces = acces or Cst.ACC_STATIC
            if (method.abstract) acces = acces or Cst.ACC_ABSTRACT
            w.u2(acces)
            w.u2(indexUtf8(method.name))
            w.u2(indexUtf8(method.descriptor))
            if (method.abstract) {
                w.u2(0)
                continue
            }
            val code = codes[method] ?: bytesOf(0xb1)
            w.u2(1)
            w.u2(idxCode)
            w.u4((2 + 2 + 4 + code.size + 2 + 2).toLong())
            w.u2(1) // max_stack (aload_0/invokespecial ou aconst_null/areturn)
            w.u2(1) // max_locals
            w.u4(code.size.toLong())
            w.bytes(code)
            w.u2(0) // exceptions
            w.u2(0) // attributs de Code
        }

        // Attributs de classe : InnerClasses quand des imbriquées sont posées.
        if (entriesNested.isEmpty()) {
            w.u2(0)
        } else {
            w.u2(1)
            w.u2(idxInnerClasses)
            w.u4((2 + 8L * entriesNested.size))
            w.u2(entriesNested.size)
            for (entry in entriesNested) {
                w.u2(entry.first)
                w.u2(entry.second)
                w.u2(entry.third)
                w.u2(entry.quatrieme)
            }
        }
        return output.toByteArray()
    }

    /** Quadruplet d'index (InnerClasses). */
    private class Quad(
        val first: Int,
        val second: Int,
        val third: Int,
        val quatrieme: Int,
    )

    /** L'index de constante d'une valeur de champ. */
    private fun indexConstante(value: Any): Int = when (value) {
        is Int -> indexInteger(value)
        is Boolean -> indexInteger(if (value) 1 else 0)
        is String -> indexChain(value)
        else -> throw IllegalArgumentException("constante non émissible : $value")
    }

    /** Corps de repli d'une méthode (JVM valide, valeur par défaut). */
    private fun bodyOfFallback(method: Method): ByteArray {
        if (method.constructor) {
            // aload_0 ; invokespecial super.<init>()V ; return
            val idxMethodref = indexMethodref(superFqcn, "<init>", "()V")
            return bytesOf(0x2a, 0xb7, (idxMethodref ushr 8) and 0xff, idxMethodref and 0xff, 0xb1)
        }
        val result = method.descriptor.substringAfterLast(')')
        return when (result) {
            "V" -> bytesOf(0xb1) // return
            "I", "Z", "B", "S", "C" -> bytesOf(0x03, 0xac) // iconst_0 ; ireturn
            "J" -> bytesOf(0x0a, 0xad) // lconst_0 ; lreturn
            "F" -> bytesOf(0x0a, 0xae) // fconst_0 ; freturn
            "D" -> bytesOf(0x0a, 0xaf) // dconst_0 ; dreturn
            else -> bytesOf(0x01, 0xb0) // aconst_null ; areturn
        }
    }

    /** [ByteArray] depuis des octets donnés en Int (littéraux 0x… lisibles). */
    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** Petit écrivain gros-boutiste (miroir de la fiche 042). */
    private class OutputBigEndian(private val output: ByteArrayOutputStream) {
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
