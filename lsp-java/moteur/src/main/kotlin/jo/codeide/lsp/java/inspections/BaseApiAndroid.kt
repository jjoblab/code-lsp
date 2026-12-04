package jo.codeide.lsp.java.inspections

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import javax.xml.stream.XMLInputFactory

/**
 * La BASE API Android (vague V-C2 — ADR 0024, écart G-011) : les niveaux
 * `since`/`inlined` des classes, méthodes et champs du SDK, lus du
 * `api-versions.xml` du SDK (5,5 Mo — JAMAIS committé, R6.4).
 *
 * **Chargement** : en TÂCHE DE FOND au premier usage (cible ADR : < 2 s
 * JVM, une fois) depuis le chemin posé par la propriété système
 * `jo.codeide.lsp.java.lint.baseapi` (le script
 * `lsp-java/scripts/preparer-base-api.sh` la construit depuis un SDK local ou
 * l'artefact officiel). **Repli honnête (R1)** : base absente ou illisible
 * → [disponible] faux — les contrôles de niveau d'API restent MUETS
 * (jamais un faux silence : la présence de la base est observable par
 * l'hôte via [disponible]).
 *
 * **Format de clé** (miroir du xml : `name="setText(CharSequence)"`) :
 * classe en nom INTERNE (`android/widget/TextView`), méthodes par
 * `nom(paramètres simples)` — la correspondance se fait par nom + arité +
 * noms simples de paramètres ; une collision d'homonymes non résolue rend
 * `null` (silence honnête, jamais un since inventé).
 */
public object BaseApiAndroid {

    /** Une entrée de niveau : `since`, et `inlined` éventuel (champs). */
    public class Level(public val since: Int, public val inlined: Int?)

    /** Les membres d'une classe du SDK. */
    private class ClassApi(
        val since: Int,
        val methods: MutableMap<String, Int> = HashMap(),
        val fields: MutableMap<String, Level> = HashMap(),
    )

    /** La base chargée (null tant que non chargée / introuvable). */
    private val loaded = AtomicReference<Map<String, ClassApi>?>(null)

    /** Le fil unique de chargement (démarré au premier besoin). */
    private val fil = AtomicReference<Thread?>(null)

    /**
     * Le chemin de la base : propriété système
     * `jo.codeide.lsp.java.lint.baseapi` (fichier `api-versions.xml` ou
     * sa forme gzippée `api-versions.xml.gz`), OU le **segment compact**
     * `.seg` — posé à côté du xml (chemin `<xml>.seg`, le chemin rapide)
     * ou désigné directement par la propriété (ADR 0024 : compilation
     * binaire de la base, cible ~1,7 Mo, re-compilable bit-à-bit).
     */
    private fun path(): Path? {
        val raw = System.getProperty("jo.codeide.lsp.java.lint.baseapi") ?: return null
        return runCatching { Path.of(raw) }.getOrNull()
    }

    /** Le chemin du SEGMENT COMPACT associé à un chemin de base (null sinon). */
    private fun segmentOf(path: Path): Path? {
        if (path.fileName.toString().endsWith("." + EXTENSION_SEGMENT)) return path
        val neighbor = path.resolveSibling(path.fileName.toString() + "." + EXTENSION_SEGMENT)
        return if (Files.isRegularFile(neighbor)) neighbor else null
    }

    /**
     * Vrai ssi la base est chargée et disponible — la sonde de l'hôte
     * (le repli honnête s'annonce, il ne se tait pas).
     */
    public fun available(): Boolean = loaded.get() != null

    /**
     * Lance le chargement en tâche de fond si nécessaire et ATTEND sa fin
     * (bornée) — appelé par les contrôles de niveau d'API : le premier
     * appel paie le parse (< 2 s cible), les suivants lisent la carte.
     *
     * @return la base, ou null (absente/illisible — contrôles muets).
     */
    private fun base(): Map<String, ClassApi>? {
        loaded.get()?.let { return it }
        val starter = fil.get() ?: run {
            val new = Thread({ load() }, "lspjava-base-api").apply {
                isDaemon = true
                start()
            }
            fil.compareAndSet(null, new)
            fil.get() ?: new
        }
        starter.join(30_000)
        return loaded.get()
    }

    /** Le parse réel (fil de fond) : segment compact d'abord, xml ensuite. */
    private fun load() {
        val path = path() ?: return
        val carte = runCatching {
            val segment = segmentOf(path)
            when {
                segment == null -> lire(path)
                // Un segment illisible/corrompu ne tue JAMAIS la base :
                // repli honnête sur le xml (jamais un silence fabriqué).
                else -> runCatching { lireSegment(segment) }.getOrNull() ?: lire(path)
            }
        }.getOrNull() ?: return
        loaded.set(carte)
    }

    /** Ouvre le flux (gzip transparent). */
    private fun open(path: Path): InputStream {
        val raw = Files.newInputStream(path)
        return if (path.fileName.toString().endsWith(".gz")) {
            java.util.zip.GZIPInputStream(raw)
        } else {
            raw
        }
    }

    /** Parse l'api-versions.xml en carte interne. */
    private fun lire(path: Path): Map<String, ClassApi> {
        val carte = HashMap<String, ClassApi>()
        val fabrique = XMLInputFactory.newFactory()
        fabrique.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        fabrique.setProperty(XMLInputFactory.SUPPORT_DTD, false)
        open(path).use { stream ->
            val reader = fabrique.createXMLStreamReader(stream)
            var classCurrent: ClassApi? = null
            while (reader.hasNext()) {
                when (reader.next()) {
                    javax.xml.stream.XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "class" -> {
                            val name = reader.getAttributeValue(null, "name") ?: continue
                            val since = reader.getAttributeValue(null, "since")?.toIntOrNull() ?: 1
                            val new = carte.getOrPut(name) { ClassApi(since) }
                            classCurrent = new
                        }
                        "method" -> {
                            val name = reader.getAttributeValue(null, "name") ?: continue
                            val since = reader.getAttributeValue(null, "since")?.toIntOrNull() ?: continue
                            classCurrent?.methods?.putIfAbsent(name, since)
                        }
                        "field" -> {
                            val name = reader.getAttributeValue(null, "name") ?: continue
                            val since = reader.getAttributeValue(null, "since")?.toIntOrNull() ?: continue
                            val inlined = reader.getAttributeValue(null, "inlined")?.toIntOrNull()
                            classCurrent?.fields?.putIfAbsent(name, Level(since, inlined))
                        }
                        else -> {}
                    }
                    else -> {}
                }
            }
        }
        return carte
    }

    /**
     * Le niveau d'une MÉTHODE du SDK.
     *
     * @param classe le nom interne du propriétaire (« android/widget/TextView »).
     * @param selecteur le nom de la méthode.
     * @param parametres les noms SIMPLES des types de paramètres (« CharSequence »).
     * @return le niveau since, ou null (inconnu ou collision non résolue).
     */
    public fun sinceMethod(classe: String, selector: String, parameters: List<String>): Int? {
        val c = base()?.get(classe) ?: return null
        val keys = c.methods.keys.filter { key ->
            val parenthesis = key.indexOf('(')
            parenthesis > 0 && key.substring(0, parenthesis) == selector &&
                key.substring(parenthesis + 1, key.length - 1)
                    .split(',').map { it.trim().substringAfterLast('.') } == parameters
        }
        return keys.singleOrNull()?.let { c.methods[it] }
    }

    /** Le niveau d'une CLASSE du SDK (nom interne). */
    public fun sinceClass(classe: String): Int? = base()?.get(classe)?.since

    /**
     * Le niveau d'un CHAMP du SDK (with son `inlined` éventuel).
     *
     * @param classe le nom interne du propriétaire.
     * @param champ le nom du champ.
     */
    public fun levelField(classe: String, field: String): Level? = base()?.get(classe)?.fields?.get(field)

    /** Le nom interne d'un binding (« android.widget.TextView » → « android/widget/TextView »). */
    public fun nameInternalOf(readable: String): String = readable.replace('.', '/')

    /**
     * Réinitialise l'état chargé (usage BANC documenté : recharger une
     * autre base sous la même propriété — la production ne la touche
     * jamais, la base vit pour toute la session).
     */
    public fun reset() {
        loaded.set(null)
        fil.set(null)
    }

    // ------------------------------------------------------------------ //
    // Segment compact CIDX (ADR 0024 : compilation binaire de la base) //
    // ------------------------------------------------------------------ //

    /**
     * Compile la base `api-versions.xml` (ou `.xml.gz`) en SEGMENT
     * COMPACT binaire : classes par ordre lexicographique, méthodes et
     * champs triés — le résultat est RE-COMPILABLE BIT-À-BIT (même xml →
     * mêmes octets, empreinte versionnée par [empreinte]).
     *
     * Format (`CLBA`, v1) : magic 4 octets, version 1 octet, puis par
     * classe (UTF nom interne, Int since) ses méthodes (UTF clé, Int
     * since) et ses champs (UTF nom, Int since, Int inlined ; -1 =
     * absent) — lecture [DataInputStream], écriture [DataOutputStream].
     *
     * @param source le xml de la base (gzip transparent).
     * @param cible le fichier segment à écrire (créé/écrasé).
     * @return le nombre d'octets écrits.
     */
    public fun compilerSegment(source: Path, target: Path): Long {
        val carte = lire(source)
        Files.createDirectories(target.toAbsolutePath().parent)
        DataOutputStream(
            java.util.zip.GZIPOutputStream(
                java.io.BufferedOutputStream(Files.newOutputStream(target)),
            ),
        ).use { stream ->
            stream.write(MAGIE_SEGMENT.toByteArray(Charsets.US_ASCII))
            stream.writeByte(VERSION_SEGMENT)
            stream.writeInt(carte.size)
            for (nameClass in carte.keys.sorted()) {
                val classe = carte.getValue(nameClass)
                stream.writeUTF(nameClass)
                stream.writeInt(classe.since)
                val methods = classe.methods.entries.sortedBy { it.key }
                stream.writeInt(methods.size)
                for ((key, since) in methods) {
                    stream.writeUTF(key)
                    stream.writeInt(since)
                }
                val fields = classe.fields.entries.sortedBy { it.key }
                stream.writeInt(fields.size)
                for ((name, level) in fields) {
                    stream.writeUTF(name)
                    stream.writeInt(level.since)
                    stream.writeInt(level.inlined ?: -1)
                }
            }
        }
        return Files.size(target)
    }

    /** La lecture d'un segment compact (v1) — muette sur format inconnu. */
    private fun lireSegment(path: Path): Map<String, ClassApi>? {
        DataInputStream(
            java.util.zip.GZIPInputStream(
                java.io.BufferedInputStream(Files.newInputStream(path)),
            ),
        ).use { stream ->
            val magie = ByteArray(MAGIE_SEGMENT.length)
            stream.readFully(magie)
            if (String(magie, Charsets.US_ASCII) != MAGIE_SEGMENT) return null
            if (stream.readByte().toInt() != VERSION_SEGMENT) return null
            val nombreClasses = stream.readInt()
            val carte = HashMap<String, ClassApi>(nombreClasses * 2)
            repeat(nombreClasses) {
                val nameClass = stream.readUTF()
                val classe = ClassApi(stream.readInt())
                repeat(stream.readInt()) {
                    classe.methods[stream.readUTF()] = stream.readInt()
                }
                repeat(stream.readInt()) {
                    val name = stream.readUTF()
                    val since = stream.readInt()
                    val inlined = stream.readInt()
                    classe.fields[name] = Level(since, if (inlined < 0) null else inlined)
                }
                carte[nameClass] = classe
            }
            return carte
        }
    }

    /**
     * L'empreinte SHA-256 d'un fichier de base (xml OU segment) — la
     * signature versionnée du déploiement (ADR 0024 : la base
     * re-compilable bit-à-bit se PRÉUVE par son empreinte).
     *
     * @param chemin le fichier à signer.
     * @return l'empreinte hexadécimale minuscule, ou null (illisible).
     */
    public fun fingerprint(path: Path): String? = runCatching {
        val condensat = MessageDigest.getInstance("SHA-256")
        java.io.BufferedInputStream(Files.newInputStream(path)).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val lus = stream.read(buffer)
                if (lus < 0) break
                condensat.update(buffer, 0, lus)
            }
        }
        condensat.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** L'extension du segment compact. */
    public const val EXTENSION_SEGMENT: String = "seg"

    /** La magie du format segment. */
    private const val MAGIE_SEGMENT: String = "CLBA"

    /** La version courante du format segment. */
    private const val VERSION_SEGMENT: Int = 1
}
