package jo.codeide.lsp.java.classpath

import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Sources ATTACHÉES du classpath (chantier A — javadoc du classpath au
 * survol, TOP 10 de l'audit java du 14/11/2026) : la javadoc ne vit NI
 * dans les `.class` NI dans l'image jrt — il faut des SOURCES. Le service
 * découvre deux canaux standards et y lit la javadoc d'un symbole :
 *
 *  1. le dossier `sources/android-<api>` du SDK Android — DÉDUIT du jar
 *     plateforme du classpath (`…/platforms/android-37.2/android.jar` →
 *     `…/sources/android-37.2/`), le chemin que `sdkmanager "sources;…"`
 *     installe (miroir du dossier « Sources for Android XX » d'Android
 *     Studio) ;
 *  2. le `src.zip` du JDK (`$JAVA_HOME/lib/src.zip`) — sources des
 *     modules java.* / javax.* (miroir IntelliJ « Choose Sources »).
 *
 * Contrats (miroir du périmètre « honnête » R5 du moteur) :
 *  - une source ABSENTE ne fabrique JAMAIS de documentation (null, pas
 *    d'exception, pas de signal inventé) ;
 *  - la lecture est un scan TEXTE BORNÉ (le fichier du FQCN une seule
 *    fois, cache LRU par FQCN) — jamais un parse ecj complet des sources
 *    du SDK (latence) ;
 *  - la déclaration visée est retrouvée par son NOM (classe, ou méthode
 *    par sélecteur) avec la javadoc ADJACENTE qui la précède ;
 *  - thread-safe : cache concurrent, ouvertures paresseuses.
 *
 * Le service ne CONNAÎT pas la sémantique : il rend le texte javadoc
 * BRUT (le nettoyage markdown reste à l'appelant — [NettoyeurJavadocMarkdown]).
 */
public class SourcesAttachees(
    jarsClasspath: List<Path> = emptyList(),
    jdkHome: Path? = null,
) {

    /** Un canal de sources résolu (dossier plat ou zip). */
    private sealed interface Channel {
        /** Dossier racine des sources (`sources/android-37.2`). */
        data class Directory(val root: Path) : Channel

        /** Archive zip de sources (`lib/src.zip` du JDK). */
        data class Zip(val path: Path, val fs: FileSystem) : Channel
    }

    /** Les canaux découverts (ordre : android d'abord, jdk ensuite). */
    private val channels: List<Channel> = buildChannels(jarsClasspath, jdkHome)

    /**
     * Cache des sources lues par FQCN — les NÉGATIFS sont mémorisés par
     * SENTINELLE (ConcurrentHashMap interdit les valeurs null) : un FQCN
     * absent des sources n'est pas re-sondé à chaque survol.
     */
    private object Absente

    private val cacheSources = ConcurrentHashMap<String, Any>()

    /** Plafond du cache texte (FQCN) — le SDK android-37 dépasse 30 Mo. */
    private companion object {
        const val CAP_CACHE = 512
    }

    init {
        // Le fs des zips ouverts vit avec le service — fermeture au
        // disposal du moteur via [close].
    }

    /**
     * La javadoc BRUTE du TYPE (FQCN) dans les sources attachées.
     *
     * @param fqcn le nom entièrement qualifié (`android.app.Activity`).
     * @return le texte du commentaire javadoc brut, ou null (sources
     *   absentes, type introuvable, pas de javadoc).
     */
    public fun javadocType(fqcn: String): String? {
        val text = textType(fqcn) ?: return null
        return javadocBeforeDeclaration(text) { zone ->
            findDeclarationType(text, zone, nameSimpleOf(fqcn))
        }
    }

    /**
     * La javadoc BRUTE d'une MÉTHODE du type dans les sources attachées.
     *
     * La recherche est par SÉLECTEUR (surcharge : la première déclaration
     * de ce nom gagne — les sources Android documentent chacune des
     * surcharges, la première est le meilleur repli honnête).
     *
     * @param fqcn le nom entièrement qualifié du type déclarant.
     * @param selecteur le nom de la méthode (`onCreate`).
     * @return le texte javadoc brut, ou null.
     */
    public fun javadocMethod(fqcn: String, selector: String): String? {
        val text = textType(fqcn) ?: return null
        return javadocBeforeDeclaration(text) { zone ->
            findDeclarationMethod(text, zone, selector)
        }
    }

    /**
     * La javadoc BRUTE d'un CHAMP du type dans les sources attachées.
     *
     * @param fqcn le nom entièrement qualifié du type déclarant.
     * @param nom le nom du champ.
     * @return le texte javadoc brut, ou null.
     */
    public fun javadocField(fqcn: String, name: String): String? {
        val text = textType(fqcn) ?: return null
        return javadocBeforeDeclaration(text) { zone ->
            findDeclarationField(text, zone, name)
        }
    }

    /** Vrai si au moins un canal de sources a été découvert. */
    public val active: Boolean get() = channels.isNotEmpty()

    /**
     * Le NOM DE FICHIER lisible du type dans les sources attachées
     * (chantier D — origine « Défini dans … » du hover) : `Activity.java`
     * pour `android.app.Activity`.
     *
     * @param fqcn le nom entièrement qualifié.
     * @return le nom du fichier source, ou null (absent des canaux).
     */
    public fun fileType(fqcn: String): String? {
        val relative = fqcn.replace('.', '/') + ".java"
        for (channel in channels) {
            when (channel) {
                is Channel.Directory -> if (Files.isRegularFile(channel.root.resolve(relative))) {
                    return relative.substringAfterLast('/')
                }
                is Channel.Zip -> if (Files.isRegularFile(channel.fs.getPath("/$relative"))) {
                    return relative.substringAfterLast('/')
                }
            }
        }
        return null
    }

    /** Ferme les systèmes de fichiers zip ouverts. */
    public fun close() {
        for (channel in channels) {
            if (channel is Channel.Zip) runCatching { channel.fs.close() }
        }
    }

    // --------------------------------------------------------------- //
    // Découverte des canaux
    // --------------------------------------------------------------- //

    /** Construit les canaux : sources android du SDK (déduites du jar), puis src.zip du JDK. */
    private fun buildChannels(jars: List<Path>, jdkHome: Path?): List<Channel> {
        val results = ArrayList<Channel>()
        // 1. SDK android : le premier jar plateforme (`platforms/android-X/…`)
        //    donne la version API → `sources/android-X` à côté.
        for (jar in jars) {
            val parent = jar.parent ?: continue
            if (parent.fileName?.toString() == "platforms" || parent.parent?.fileName?.toString() == "platforms") continue
            val sdk = parent.parent ?: continue
            val directory = sdk.resolve("sources").resolve(parent.fileName ?: continue)
            if (Files.isDirectory(directory)) {
                results.add(Channel.Directory(directory))
                break
            }
        }
        // Forme repli : jar posé directement SOUS `platforms/android-37.2/`.
        if (results.isEmpty()) {
            for (jar in jars) {
                val parent = jar.parent ?: continue
                if (parent.fileName?.toString()?.startsWith("android-") == true &&
                    parent.parent?.fileName?.toString() == "platforms"
                ) {
                    val directory = parent.parent.parent?.resolve("sources")?.resolve(parent.fileName) ?: continue
                    if (Files.isDirectory(directory)) {
                        results.add(Channel.Directory(directory))
                        break
                    }
                }
            }
        }
        // 2. JDK : `lib/src.zip` (JAVA_HOME explicite, puis déduction
        //    depuis le java courant — miroir des sondes jdkHome moteur).
        val home = jdkHome ?: homeOfJavaCurrent()
        val srcZip = home?.resolve("lib")?.resolve("src.zip")
        if (srcZip != null && Files.isRegularFile(srcZip)) {
            runCatching {
                val fs = FileSystems.newFileSystem(srcZip, mapOf("java.util.zip.ZipFile" to "true"))
                results.add(Channel.Zip(srcZip, fs))
            }
        }
        return results
    }

    /** Le JAVA_HOME déduit du java qui exécute (`…/lib/…` du chemin binaire). */
    private fun homeOfJavaCurrent(): Path? {
        val key = "java.home"
        val home = System.getProperty(key) ?: return null
        return runCatching { Path.of(home) }.getOrNull()
    }

    // --------------------------------------------------------------- //
    // Lecture des sources d'un FQCN
    // --------------------------------------------------------------- //

    /** Le texte source du type (cache par FQCN, canaux dans l'ordre). */
    private fun textType(fqcn: String): String? {
        val enCache = cacheSources[fqcn]
        if (enCache != null) return enCache as? String
        val relative = fqcn.replace('.', '/') + ".java"
        var text: String? = null
        for (channel in channels) {
            text = when (channel) {
                is Channel.Directory -> lireFile(channel.root.resolve(relative))
                is Channel.Zip -> {
                    // Le src.zip du JDK range les sources sous <module>/
                    // (java.base/java/lang/String.java) — le chemin nu ET
                    // le chemin préfixé par le module déduit du paquet
                    // (java.lang → java.base, javax.crypto → java.base)
                    // sont sondés.
                    var lu: String? = null
                    val direct = channel.fs.getPath("/$relative")
                    if (Files.isRegularFile(direct)) lu = lireFile(direct)
                    if (lu == null) {
                        val module = moduleOfPkg(fqcn.substringBeforeLast('.', ""))
                        if (module != null) {
                            val prefix = channel.fs.getPath("/$module/$relative")
                            if (Files.isRegularFile(prefix)) lu = lireFile(prefix)
                        }
                    }
                    // Repli : balayer les entrées du zip par SUFFIXE (un
                    // src.zip à plat, ou un module inattendu).
                    if (lu == null) {
                        val target = relative.substringAfterLast('/')
                        val pkg = relative.substringBeforeLast('/')
                        val prefixModule = moduleOfPkg(fqcn.substringBeforeLast('.', ""))
                        for (channelPath in channel.fs.rootDirectories) {
                            val candidates = ArrayList<String>()
                            if (prefixModule != null) candidates.add("$prefixModule/$relative")
                            candidates.add(relative)
                            for (candidate in candidates) {
                                val path = channelPath.resolve(candidate)
                                if (Files.isRegularFile(path)) {
                                    lu = lireFile(path)
                                    break
                                }
                            }
                            if (lu != null) break
                        }
                    }
                    lu
                }
            }
            if (text != null) break
        }
        if (cacheSources.size >= CAP_CACHE) cacheSources.clear()
        cacheSources[fqcn] = text ?: Absente
        return text
    }

    /** Lecture d'un fichier texte UTF-8 (null silencieux — contrat honnête). */
    private fun lireFile(path: Path): String? = runCatching {
        Files.readString(path, Charsets.UTF_8)
    }.getOrNull()

    // --------------------------------------------------------------- //
    // Scan borné : javadoc adjacente à une déclaration
    // --------------------------------------------------------------- //

    /**
     * Cherche la déclaration dans la zone de tête du fichier (le type est
     * presque toujours dans les premiers ~300 Ko) et rend la javadoc qui
     * la précède immédiatement.
     *
     * La position de déclaration rendue par les chercheurs pointe le MOT-CLÉ
     * (`class`, sélecteur, nom de champ) — mais la javadoc précède les
     * MODIFICATEURS (`public final class …`) : le recul arrière remonte au
     * DÉBUT DE LIGNE de la déclaration, puis franchit les lignes de
     * modificateurs/annotations (une déclaration éclatée sur plusieurs
     * lignes est couverte : on remonte tant que la ligne précédente
     * ressemble à un prologue de déclaration).
     */
    private fun javadocBeforeDeclaration(
        text: String,
        findDeclaration: (Int) -> Int,
    ): String? {
        val bound = minOf(text.length, BOUND_SCAN)
        val positionDeclaration = findDeclaration(bound)
        if (positionDeclaration < 0) return null
        // 1. Début de la LIGNE portant le mot-clé de la déclaration.
        var startLine = text.lastIndexOf('\n', positionDeclaration) + 1
        // 2. Remonter les lignes de PROLOGUE : modificateurs, annotations,
        //    types génériques éclatés — une ligne est un prologue si elle
        //    n'est ni vide, ni un commentaire, ni une accolade fermante.
        while (startLine > 0) {
            val endLinePrevious = startLine - 1
            val startLinePrevious = text.lastIndexOf('\n', endLinePrevious - 1) + 1
            val linePrevious = text.substring(startLinePrevious, endLinePrevious).trim()
            if (linePrevious.isEmpty()) break
            if (linePrevious.endsWith("*/")) {
                // La javadoc : extraire du "/**" le plus proche en amont.
                val opening = text.lastIndexOf("/**", startLinePrevious)
                if (opening >= 0) return text.substring(opening, endLinePrevious)
                break
            }
            if (linePrevious.startsWith("//")) {
                // Commentaire de ligne du PROLOGUE (cas réel du SDK :
                // « // Strictly speaking this should be marked as @Nullable… »
                // entre la javadoc et la déclaration findViewById) : le
                // franchir et continuer à remonter.
                startLine = startLinePrevious
                continue
            }
            if (linePrevious.startsWith("*") || linePrevious.startsWith("/*") ||
                linePrevious.startsWith("}") || linePrevious.startsWith("{")
            ) {
                break
            }
            // Ligne de prologue (modificateur/annotation/générique) :
            // continuer à remonter.
            startLine = startLinePrevious
        }
        return null
    }

    /** La position de la déclaration du TYPE public/package (mot-clé + nom). */
    private fun findDeclarationType(text: String, bound: Int, nameSimple: String): Int {
        for (wordKey in listOf("class ", "interface ", "enum ", "record ", "@interface ")) {
            var since = 0
            while (true) {
                val i = text.indexOf(wordKey, since)
                if (i < 0 || i >= bound) break
                val after = i + wordKey.length
                if (text.regionMatches(after, nameSimple, 0, nameSimple.length) &&
                    !afterIsIdent(text, after + nameSimple.length) &&
                    !inUnComment(text, i)
                ) {
                    return i
                }
                since = i + 1
            }
        }
        return -1
    }

    /** La position de la déclaration d'une MÉTHODE (sélecteur + `(`). */
    private fun findDeclarationMethod(text: String, bound: Int, selector: String): Int {
        var since = 0
        while (true) {
            val i = text.indexOf(selector, since)
            if (i < 0 || i >= bound) break
            val after = i + selector.length
            if (!beforeIsIdent(text, i) && !afterIsIdent(text, after) && text.startsWith("(", after) &&
                !inUnComment(text, i)
            ) {
                return i
            }
            since = i + 1
        }
        return -1
    }

    /** La position de la déclaration d'un CHAMP (nom + ` =` / `;`). */
    private fun findDeclarationField(text: String, bound: Int, name: String): Int {
        var since = 0
        while (true) {
            val i = text.indexOf(name, since)
            if (i < 0 || i >= bound) break
            val after = i + name.length
            if (!beforeIsIdent(text, i) && !afterIsIdent(text, after) && !inUnComment(text, i)) {
                val c = text.getOrNull(after)
                if (c == '=' || c == ';' || (c != null && c.isWhitespace())) return i
            }
            since = i + 1
        }
        return -1
    }

    /**
     * Vrai si la position vit dans un COMMENTAIRE du texte — les javadoc
     * du SDK réel contiennent des EXEMPLES de code (`<pre> public class
     * Activity …`) qui font échouer un scan naïf : l'occurrence dans le
     * commentaire est écartée, la vraie déclaration (après la fermeture)
     * gagne. Balayage des marqueurs en amont de la position : le dernier
     * ouvrant non fermé décide.
     */
    internal fun inUnComment(text: String, position: Int): Boolean {
        var opening = -1
        var findSince = 0
        while (true) {
            val bloc = text.indexOf("/*", findSince)
            if (bloc < 0 || bloc >= position) break
            val closing = text.indexOf("*/", bloc + 2)
            if (closing < 0 || closing >= position) {
                opening = bloc
                break
            }
            findSince = closing + 2
        }
        if (opening >= 0) return true
        // Commentaire de ligne : le « // » le plus proche sur la MÊME ligne.
        var lineStart = text.lastIndexOf('\n', position - 1) + 1
        while (true) {
            val l = text.indexOf("//", lineStart)
            if (l < 0 || l >= position) return false
            return true
        }
    }

    /** Vrai si le caractère AVANT la position étend un identifiant. */
    private fun beforeIsIdent(text: String, position: Int): Boolean =
        position > 0 && (text[position - 1].isJavaIdentifierPart())

    /** Vrai si le caractère À la position étend un identifiant. */
    private fun afterIsIdent(text: String, position: Int): Boolean =
        position < text.length && text[position].isJavaIdentifierPart()

    /** Le nom simple d'un FQCN (dernier segment). */
    private fun nameSimpleOf(fqcn: String): String = fqcn.substringAfterLast('.')

    /**
     * Le module JPMS le plus probable d'un paquet (src.zip du JDK range
     * les sources par module) : table des modules courants de java.* —
     * null si le paquet n'est pas un paquet JDK connu (le repli par
     * chemin direct a déjà été tenté).
     */
    internal fun moduleOfPkg(pkg: String): String? = when {
        pkg.startsWith("java.lang") && pkg != "java.lang.annotation" && pkg != "java.lang.instrument" -> "java.base"
        pkg.startsWith("java.util") && !pkg.startsWith("java.util.jar") && !pkg.startsWith("java.util.zip") -> "java.base"
        pkg.startsWith("java.io") || pkg.startsWith("java.nio") || pkg.startsWith("java.net") ||
            pkg.startsWith("java.security") || pkg.startsWith("java.text") || pkg.startsWith("java.time") ||
            pkg.startsWith("java.math") || pkg.startsWith("java.rmi") == false && pkg == "java.lang.ref" -> "java.base"
        pkg.startsWith("javax.crypto") || pkg.startsWith("javax.net") || pkg.startsWith("javax.security") -> "java.base"
        pkg.startsWith("javax.swing") || pkg.startsWith("javax.accessibility") -> "java.desktop"
        pkg.startsWith("javax.xml") -> "java.xml"
        pkg.startsWith("java.sql") || pkg.startsWith("javax.sql") -> "java.sql"
        pkg.startsWith("java.rmi") || pkg.startsWith("java.rmi.") -> "java.rmi"
        pkg.startsWith("jdk.") -> "jdk.unsupported"
        pkg.startsWith("com.sun.") -> null
        else -> "java.base"
    }

    /** La zone de tête scannée pour chercher une déclaration. */
    private val BOUND_SCAN = 300_000
}
