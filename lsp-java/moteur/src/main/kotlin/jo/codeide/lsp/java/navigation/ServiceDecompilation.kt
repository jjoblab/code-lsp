package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.classpath.EnvironmentNames
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Service de décompilation (étage N4 — cahier fiches 005/009) : le câble
 * « GO TO Definition sur cible binaire » côté SOURCE.
 *
 * Deux représentations acceptées pour un même FQCN (fiche 009) :
 *  1. la **source attachée** du JDK (`lib/src.zip`) — lue par le lecteur
 *     zip brut du classpath (aucune dépendance à `java.util.zip.ZipFile`) ;
 *  2. un **stub décompilé** minimal, dérivé des OCTETS de la classe (jar
 *     du classpath, image jrt, stub intrinsèque) par le lecteur de
 *     fichiers de classe d'ecj : en-tête « Decompiled from … », clause
 *     package, en-tête de type, et les méthodes publiques avec leurs
 *     paramètres désérialisés du descripteur JVM — le critère de qualité
 *     du cahier (« le stub doit au moins mentionner les méthodes
 *     publiques — put/get/size pour HashMap »).
 *
 * La sonde [estTypeBinaire] (fiche 005 : `isBinaryType`) identifie les
 * types BINAIRES : tout FQCN résolu par l'annuaire hors des SOURCES du
 * projet (jar, jrt, stub intrinsèque, classe LIGHT synthétique — V-B :
 * `R`/`BuildConfig`/`Binding` fabriqués) ; null, vide, inconnu ou source
 * projet → faux.
 *
 * Sortie honnête : null pour un FQCN null/vide (sortie anticipée, AUCUN
 * JDK requis — fiche 009) ou inconnu de l'environnement.
 *
 * @param environnement fournisseur de l'environnement de noms du moteur
 *   (localisation + octets des classes).
 * @param jdkHomeExplicite home JDK explicite du moteur (null = runtime
 *   courant — la recherche de `lib/src.zip` remonte alors `java.home`).
 */
public class ServiceDecompilation(
    private val environment: () -> EnvironmentNames,
    private val jdkHomeExplicit: Path?,
) {

    /**
     * La source d'un type binaire (fiche 009 : `decompiledSource`) —
     * attachée si le JDK porte `lib/src.zip`, stub décompilé sinon.
     *
     * @param fqcn nom entièrement qualifié en points (null/vide → null,
     *   sans toucher à l'environnement).
     * @return le texte Java du type, ou null (FQCN inconnu).
     */
    public fun sourceDecompilee(fqcn: String?): String? {
        if (fqcn.isNullOrEmpty()) return null
        sourceAttachee(fqcn)?.let { return it }
        return stubDecompile(fqcn)
    }

    /**
     * Sonde de type binaire (fiche 005 : `isBinaryType`).
     *
     * @param fqcn le FQCN testé (null/vide → faux).
     * @return vrai ssi le type existe et vit hors des sources du projet.
     */
    public fun isTypeBinary(fqcn: String?): Boolean {
        if (fqcn.isNullOrEmpty()) return false
        return when (locate(fqcn)) {
            EnvironmentNames.Location.Jar,
            EnvironmentNames.Location.Jrt,
            EnvironmentNames.Location.Stub,
            EnvironmentNames.Location.Synthetic,
            -> true
            else -> false
        }
    }

    /** Localisation défensive d'un FQCN par l'annuaire du moteur. */
    private fun locate(fqcn: String): EnvironmentNames.Location? = try {
        environment().findFqcn(fqcn)
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------ //
    // Source attachée (lib/src.zip du JDK)
    // ------------------------------------------------------------------ //

    /** Le home JDK effectif (explicite, sinon `java.home`). */
    private fun homeEffectif(): Path? = jdkHomeExplicit ?: runCatching {
        Paths.get(System.getProperty("java.home"))
    }.getOrNull()

    /** Le chemin de `lib/src.zip` si présent (null sinon — pas d'exception). */
    private fun srcZip(): Path? {
        val home = homeEffectif() ?: return null
        val candidate = home.resolve("lib").resolve("src.zip")
        return if (Files.isRegularFile(candidate)) candidate else null
    }

    /** La source attachée d'un FQCN depuis `lib/src.zip` (null si absente). */
    private fun sourceAttachee(fqcn: String): String? {
        val zip = srcZip() ?: return null
        val entry = fqcn.replace('.', '/') + ".java"
        return try {
            String(jo.codeide.lsp.java.classpath.ReaderZipRaw.readSingle(zip, entry), Charsets.UTF_8)
        } catch (_: Exception) {
            null // zip absent/tronqué ou entrée inconnue : stub ensuite
        }
    }

    // ------------------------------------------------------------------ //
    // Stub décompilé (octets de la classe)
    // ------------------------------------------------------------------ //

    /** Les octets de la classe (jar, jrt, stub intrinsèque, light V-B — null sinon). */
    private fun bytesOf(fqcn: String): ByteArray? = try {
        val env = environment()
        env.cacheLocation.bytesFor(fqcn)
            ?: env.accesJrt?.bytes(fqcn)
            ?: env.synthetic.firstNotNullOfOrNull { provider ->
                runCatching { provider.bytesFor(fqcn) }.getOrNull()
            }
    } catch (_: Exception) {
        null
    }

    /** Le stub décompilé d'un FQCN (null si les octets sont introuvables). */
    private fun stubDecompile(fqcn: String): String? {
        val bytes = bytesOf(fqcn) ?: return null
        val reader = try {
            org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader.read(bytes, fqcn)
        } catch (_: Exception) {
            return null
        }
        return FormatterStub.formatter(fqcn, reader)
    }
}

/**
 * Formateur du stub décompilé (étage N4) : la mise en page MINIMALE du
 * cahier — en-tête « Decompiled from … », clause package, en-tête de
 * type (modificateurs + nom simple + super + interfaces), puis une
 * méthode publique par ligne avec les paramètres désérialisés du
 * descripteur JVM. Le corps de chaque méthode est un `throw` unique :
 * le stub sert la NAVIGATION (noms et signatures), jamais l'exécution.
 */
internal object FormatterStub {

    /** Drapeaux d'accès JVM retenus pour l'en-tête de type. */
    private const val ACC_PUBLIC: Int = 0x0001
    private const val ACC_FINAL: Int = 0x0010
    private const val ACC_INTERFACE: Int = 0x0200
    private const val ACC_ABSTRACT: Int = 0x0400

    /**
     * Met en page le stub d'un type lu dans son fichier de classe.
     *
     * @param fqcn le FQN du type (en points).
     * @param lecteur le lecteur de classe rempli.
     * @return le texte Java du stub.
     */
    fun formatter(fqcn: String, reader: org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader): String {
        val nameSimple = fqcn.substringAfterLast('.')
        val pkg = fqcn.substringBeforeLast('.', "")
        val sb = StringBuilder()
        sb.append("/*\n * Decompiled from ").append(fqcn).append("\n */\n")
        if (pkg.isNotEmpty()) sb.append("package ").append(pkg).append(";\n\n")

        // En-tête de type : modificateurs, nom, super, interfaces.
        val flags = runCatching { reader.getModifiers() }.getOrDefault(ACC_PUBLIC)
        val wordsKeys = ArrayList<String>()
        if (flags and ACC_PUBLIC != 0) wordsKeys.add("public")
        if (flags and ACC_ABSTRACT != 0 && flags and ACC_INTERFACE == 0) wordsKeys.add("abstract")
        if (flags and ACC_FINAL != 0) wordsKeys.add("final")
        val wordType = if (flags and ACC_INTERFACE != 0) "interface" else "class"
        sb.append(wordsKeys.joinToString(" ")).append(if (wordsKeys.isEmpty()) "" else " ")
        sb.append(wordType).append(' ').append(nameSimple)

        val superName = runCatching { reader.getSuperclassName() }.getOrNull()
        val interfaces = runCatching { reader.getInterfaceNames() }.getOrNull()
        if (superName != null && String(superName) != "java/lang/Object") {
            sb.append(" extends ").append(DescriptorJvm.readable(String(superName)))
        }
        if (!interfaces.isNullOrEmpty()) {
            sb.append(" implements ").append(interfaces.joinToString(", ") { DescriptorJvm.readable(String(it)) })
        }
        sb.append(" {\n")

        // Méthodes publiques (le critère du cahier : put/get/size cités).
        val methods = runCatching { reader.methods }.getOrNull() ?: emptyArray()
        var index = 0
        for (method in methods) {
            if (method == null) continue
            val flagsM = runCatching { method.getModifiers() }.getOrDefault(0)
            if (flagsM and ACC_PUBLIC == 0) continue
            if (runCatching { method.isClinit() }.getOrDefault(false)) continue
            val selector = runCatching { String(method.getSelector()) }.getOrNull() ?: continue
            val descriptor = runCatching { String(method.getMethodDescriptor()) }.getOrNull() ?: continue
            val isConstructor = runCatching { method.isConstructor() }.getOrDefault(false)
            val nameAffiche = if (isConstructor) nameSimple else selector
            val result = if (isConstructor) "" else DescriptorJvm.result(descriptor) + " "
            val parameters = DescriptorJvm.parameters(descriptor)
                .mapIndexed { i, type -> "$type p$i" }
                .joinToString(", ")
            val modifiers = buildString {
                append("    public")
                if (flagsM and 0x0008 != 0) append(" static")
                if (flagsM and 0x0400 != 0 && flags and ACC_INTERFACE == 0) append(" abstract")
            }
            if (flagsM and 0x0400 != 0) {
                sb.append(modifiers).append(' ').append(result).append(nameAffiche)
                    .append('(').append(parameters).append(");\n")
            } else {
                sb.append(modifiers).append(' ').append(result).append(nameAffiche)
                    .append('(').append(parameters).append(") {\n")
                    .append("        throw new UnsupportedOperationException(\"stub décompilé — navigation seulement\");\n")
                    .append("    }\n")
            }
            index++
        }
        if (index == 0) {
            sb.append("    // aucune méthode publique lue dans le fichier de classe\n")
        }
        sb.append("}\n")
        return sb.toString()
    }
}

/**
 * Désérialiseur minimal de descripteurs JVM (étage N4) : `(Ljava/lang/Object;I)V`
 * → paramètres `[java.lang.Object, int]`, retour `void`. Les tableaux
 * rendent leur forme Java (`int[]`) ; les classes leur FQN en points.
 */
internal object DescriptorJvm {

    /** Les types des paramètres d'un descripteur de méthode. */
    fun parameters(descriptor: String): List<String> {
        val opening = descriptor.indexOf('(')
        val closing = descriptor.indexOf(')')
        if (opening < 0 || closing < opening) return emptyList()
        var i = opening + 1
        val result = ArrayList<String>()
        while (i < closing) {
            val read = lireType(descriptor, i) ?: return emptyList()
            result.add(read.first)
            i = read.second
        }
        return result
    }

    /** Le type de retour d'un descripteur de méthode. */
    fun result(descriptor: String): String {
        val closing = descriptor.indexOf(')')
        if (closing < 0) return "void"
        return lireType(descriptor, closing + 1)?.first ?: "void"
    }

    /** Nom Java lisible d'un nom interne de classe (`java/lang/String` → `java.lang.String`). */
    fun readable(nameInternal: String): String = nameInternal.replace('/', '.')

    /** Lit un type à la position [debut] : (texte, position suivante) ou null. */
    private fun lireType(descriptor: String, start: Int): Pair<String, Int>? {
        var i = start
        val depth = StringBuilder()
        while (i < descriptor.length && descriptor[i] == '[') {
            depth.append("[]")
            i++
        }
        if (i >= descriptor.length) return null
        val base = when (descriptor[i]) {
            'B' -> "byte"
            'C' -> "char"
            'D' -> "double"
            'F' -> "float"
            'I' -> "int"
            'J' -> "long"
            'S' -> "short"
            'Z' -> "boolean"
            'V' -> "void"
            'L' -> {
                val end = descriptor.indexOf(';', i)
                if (end < 0) return null
                val fqn = descriptor.substring(i + 1, end).replace('/', '.')
                i = end
                fqn
            }
            else -> return null
        }
        return base + depth.toString() to i + 1
    }
}
