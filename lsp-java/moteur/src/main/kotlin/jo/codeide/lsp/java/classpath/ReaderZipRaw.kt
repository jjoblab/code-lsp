package jo.codeide.lsp.java.classpath

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.Inflater

/**
 * Lecteur ZIP minimaliste « brut » pour les jars du classpath (étage N1,
 * cahier fiche 038).
 *
 * Le moteur ne dépend PAS de `java.util.zip.ZipFile` pour son chemin chaud :
 * ce lecteur sait inventorier un zip depuis sa **table centrale** (fin du
 * fichier, remontée depuis l'EOCD) et lire une entrée unique en un seul coup,
 * sans instancier un `ZipFile` complet ni verrouiller le fichier. La vérité
 * terrain reste `ZipFile` : chaque propriété du contrat est vérifiée par le
 * test du cahier **par rapport au JDK**, octet pour octet (noms et contenus).
 *
 * Cas couverts par le contrat : entrées DEFLATED et STORED, noms UTF-8
 * accentués, entrées imbriquées `$` (AndroidX), grandes entrées multi-tampons
 * (inflation traversant plusieurs tampons), handle persistant réutilisable,
 * et rejet propre (`IOException`) des fichiers absents ou tronqués.
 *
 * Empreinte : le [Handle] ne retient en mémoire que la **table centrale**
 * (métadonnées, petite devant les données) ; les contenus d'entrées sont lus
 * depuis le disque à la demande, en flux, à l'offset calculé.
 *
 * Méthodes de classe :
 *  - [scanNames] : inventaire exact des noms d'entrées (table centrale) ;
 *  - [readSingle] : lecture d'une entrée en un coup ;
 *  - [open] : handle persistant ([Handle]) — `contains` + lectures répétées.
 */
public object ReaderZipRaw {

    /** Taille du tampon de lecture/inflation (le contrat éprouve le franchissement multi-tampons). */
    private const val TAILLE_BUFFER: Int = 8 * 1024

    /** Nombre maximal d'entrées acceptées dans la table centrale (garde anti-corruption). */
    private const val MAX_ENTRIES: Int = 1 shl 20

    /** Taille maximale de la queue explorée pour trouver l'EOCD (22 + commentaire 65 535). */
    private const val QUEUE_MAX: Int = 22 + 65_536

    /** Amorce de la signature d'un enregistrement de table centrale. */
    private val PRIMER_CENTRALE = intArrayOf(0x50, 0x4b, 0x01, 0x02)

    /** Signature EOCD (fin de table centrale). */
    private val PRIMER_EOCD = intArrayOf(0x50, 0x4b, 0x05, 0x06)

    /**
     * Inventorie les noms d'entrées d'un zip depuis sa table centrale.
     *
     * La table centrale est l'autorité de l'inventaire (c'est ce qu'énumère
     * `ZipFile.entries()`) : les entrées locales non référencées sont ignorées.
     *
     * @param chemin chemin du fichier zip ; doit exister et être un zip complet.
     * @return l'ensemble exact des noms d'entrées décodés en UTF-8.
     * @throws IOException si le fichier est absent, tronqué (EOCD introuvable)
     *   ou si la table centrale est incohérente (compteur invalide).
     */
    @JvmStatic
    public fun scanNames(path: Path): Set<String> = open(path).use { it.names() }

    /**
     * Lit une entrée unique d'un zip, en un coup.
     *
     * @param chemin chemin du fichier zip.
     * @param nom nom exact de l'entrée (séparateurs `/`, décodage UTF-8).
     * @return les octets décompressés de l'entrée.
     * @throws IOException si le zip est invalide, si l'entrée est absente ou
     *   si les données ne se décompressent pas à la taille déclarée.
     */
    @JvmStatic
    public fun readSingle(path: Path, name: String): ByteArray = open(path).use { it.lire(name) }

    /**
     * Ouvre un handle persistant sur un zip.
     *
     * Le handle met en cache la table centrale (une seule lecture des
     * métadonnées) et permet des lectures répétées par entrée — c'est la
     * forme utilisée par le cache de localisation du moteur (fiche 024) :
     * ouvrir chaque jar du classpath une fois, interroger des centaines de
     * FQCN sans re-balayer la table centrale.
     *
     * @param chemin chemin du fichier zip.
     * @return un handle ouvert (auto-fermable — [Handle.close] invalide l'état).
     * @throws IOException si le fichier est absent ou tronqué.
     */
    @JvmStatic
    public fun open(path: Path): Handle {
        val taille = Files.size(path)
        if (taille < 22L) throw IOException("zip trop court (${taille} octets) : $path")
        // Seule la queue est chargée pour l'EOCD : le jar reste sur le disque.
        // Chaque plage est lue depuis un flux NEUF (un InputStream ne revient
        // pas en arrière ; la table centrale est AVANT la queue).
        val queue = Files.newInputStream(path).use { stream ->
            lireBytes(stream, (taille - QUEUE_MAX).coerceAtLeast(0L), taille)
        }
        val indexEocd = findEocd(queue)
        val nbEntries = le16(queue, indexEocd + 10)
        if (nbEntries <= 0 || nbEntries > MAX_ENTRIES) {
            throw IOException("compteur d'entrées suspect : $nbEntries")
        }
        val startTable = le32(queue, indexEocd + 16)
        val endTable = taille - (queue.size - indexEocd.toLong())
        if (startTable < 0 || endTable < startTable) {
            throw IOException("bornes de table centrale incohérentes : $startTable..$endTable")
        }
        val tableBytes = Files.newInputStream(path).use { stream ->
            lireBytes(stream, startTable, endTable)
        }
        return Handle(path, taille, lireTableCentrale(tableBytes, nbEntries))
    }

    /** Charge exactement la plage [debut, fin) depuis un flux positionné au début du fichier. */
    private fun lireBytes(stream: InputStream, start: Long, end: Long): ByteArray {
        ignorer(stream, start)
        val result = ByteArray((end - start).toInt())
        var lu = 0
        while (lu < result.size) {
            val n = stream.read(result, lu, result.size - lu)
            if (n < 0) throw EOFException("lecture tronquée (${lu}/${result.size} octets)")
            lu += n
        }
        return result
    }

    /** Avance un flux de [nb] octets (skip par petits paquets — contrat InputStream). */
    private fun ignorer(stream: InputStream, nb: Long) {
        var reste = nb
        while (reste > 0) {
            val n = stream.skip(reste)
            if (n <= 0) {
                if (stream.read() < 0) throw EOFException("skip tronqué")
                reste -= 1
            } else {
                reste -= n
            }
        }
    }

    /** Localise l'enregistrement EOCD en remontant depuis la fin (commentaire terminal possible). */
    private fun findEocd(queue: ByteArray): Int {
        var i = queue.size - 22
        while (i >= 0) {
            if (primerPresented(queue, i, PRIMER_EOCD)) return i
            i--
        }
        throw EOFException("EOCD introuvable (zip tronqué ou non-zip)")
    }

    /** Vérifie une amorce de 4 octets à l'offset donné. */
    private fun primerPresented(bytes: ByteArray, offset: Int, primer: IntArray): Boolean =
        (0..3).all { k -> (bytes[offset + k].toInt() and 0xff) == primer[k] }

    /** Parse la table centrale ; rend les métadonnées par nom d'entrée. */
    private fun lireTableCentrale(bytes: ByteArray, nbEntries: Int): Map<String, EntryZip> {
        val table = HashMap<String, EntryZip>(nbEntries * 2)
        var p = 0
        repeat(nbEntries) {
            if (p + 46 > bytes.size || !primerPresented(bytes, p, PRIMER_CENTRALE)) {
                throw IOException("enregistrement de table centrale invalide à $p")
            }
            val method = le16(bytes, p + 10)
            val tailleCompressed = le32(bytes, p + 20)
            val tailleOfCompressed = le32(bytes, p + 24)
            val lengthName = le16(bytes, p + 28)
            val lengthExtra = le16(bytes, p + 30)
            val lengthComment = le16(bytes, p + 32)
            val offsetLocal = le32(bytes, p + 42)
            if (p + 46 + lengthName > bytes.size) {
                throw IOException("nom d'entrée hors bornes à $p")
            }
            val name = String(bytes, p + 46, lengthName, Charsets.UTF_8)
            table[name] = EntryZip(method, tailleCompressed, tailleOfCompressed, offsetLocal)
            p += 46 + lengthName + lengthExtra + lengthComment
        }
        return table
    }

    /** Lit un petit entier non signé 16 bits petit-boutiste. */
    internal fun le16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    /** Lit un entier non signé 32 bits petit-boutiste (rendu en Long pour éviter le signe). */
    internal fun le32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)

    /**
     * Handle persistant sur un zip ouvert (fiche 038 : cycle de vie
     * `contains`/lectures répétées/fermeture).
     *
     * Ne retient que la table centrale en mémoire ; [contains] est un O(1)
     * après l'ouverture — c'est le gain que consomme le cache de
     * localisation (fiche 024).
     */
    public class Handle internal constructor(
        private val path: Path,
        private val tailleFile: Long,
        private val table: Map<String, EntryZip>,
    ) : AutoCloseable {

        private var closed: Boolean = false

        /** Inventaire des noms d'entrées du handle (même ensemble que [scanNames]). */
        public fun names(): Set<String> {
            verifyOpened()
            return table.keys
        }

        /**
         * Indique si le zip contient une entrée du nom exact donné.
         *
         * @param nom nom d'entrée (avec séparateurs `/`).
         * @return vrai ssi l'entrée existe dans la table centrale.
         */
        public fun contains(name: String): Boolean {
            verifyOpened()
            return table.containsKey(name)
        }

        /**
         * Lit et décompresse une entrée par son nom exact.
         *
         * @param nom nom d'entrée (avec séparateurs `/`).
         * @return les octets décompressés ; identiques à [readSingle] pour la
         *   même entrée (contrat de parité avec `ZipFile`).
         * @throws IOException si l'entrée est absente, la méthode inconnue ou
         *   la taille décompressée ne concorde pas avec la table centrale.
         */
        public fun lire(name: String): ByteArray {
            verifyOpened()
            val entry = table[name] ?: throw IOException("entrée absente du zip $path : $name")
            Files.newInputStream(path).use { stream ->
                // En-tête local : signature (4) + champs fixes (26) incluant
                // namelen (26) et extralen (28), PUIS nom + extra, PUIS données.
                // L'extra LOCAL peut différer de l'extra central : sa longueur
                // doit être relue depuis l'en-tête local, jamais réutilisée.
                ignorer(stream, entry.offsetLocal)
                val entete = lireN(stream, 30)
                val lengthNameLocale = le16(entete, 26)
                val lengthExtraLocale = le16(entete, 28)
                ignorer(stream, (lengthNameLocale + lengthExtraLocale).toLong())
                val compressees = lireN(stream, entry.tailleCompressed.toInt())
                val data = when (entry.method) {
                    0 -> compressees
                    8 -> inflater(compressees)
                    else -> throw IOException("méthode de compression non supportée : ${entry.method}")
                }
                if (data.size.toLong() != entry.tailleOfCompressed) {
                    throw IOException(
                        "taille décompressée incohérente pour $name : ${data.size} != ${entry.tailleOfCompressed}",
                    )
                }
                return data
            }
        }

        /** Décompresse un flux DEFLATE brut jusqu'à épuisement (multi-tampons). */
        private fun inflater(compressees: ByteArray): ByteArray {
            val inflater = Inflater(true)
            // Inflater « nowrap » (DEFLATE brut) : la bibliothèque native
            // exige un octet supplémentaire DERRIÈRE le flux — un octet nul
            // d'amorce est ajouté à l'entrée (jamais consommé par les données).
            val entry = compressees.copyOf(compressees.size + 1)
            inflater.setInput(entry)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(TAILLE_BUFFER)
            try {
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                        throw IOException("flux DEFLATE incomplet")
                    }
                    if (n > 0) output.write(buffer, 0, n)
                }
                return output.toByteArray()
            } finally {
                inflater.end()
            }
        }

        /** Lit exactement [n] octets du flux. */
        private fun lireN(stream: InputStream, n: Int): ByteArray {
            val result = ByteArray(n)
            var lu = 0
            while (lu < n) {
                val k = stream.read(result, lu, n - lu)
                if (k < 0) throw EOFException("lecture tronquée (${lu}/${n} octets) : $path")
                lu += k
            }
            return result
        }

        /** Rejette tout usage après [close] (rejet propre, pas d'état silencieux). */
        private fun verifyOpened() {
            check(!closed) { "handle zip fermé : $path" }
        }

        override fun close() {
            closed = true
        }
    }

    /** Métadonnées d'une entrée de la table centrale (offsets 32 bits sans signe). */
    internal class EntryZip(
        val method: Int,
        val tailleCompressed: Long,
        val tailleOfCompressed: Long,
        val offsetLocal: Long,
    )
}
