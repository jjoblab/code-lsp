// CodeIDE — index des appelables Kotlin (module :kotlin, étage 1 vague
// 1d). Code NEUF jjoblab écrit pour code-lsp (contrat : fiches 008/034 du
// cahier lsp-kotlin/docs/cahier-specifications-kotlin/ ; ADR 0108/0211/0214 anciens
// dont les CONTRATS sont repris : segments par empreinte, persistance
// sans jar d'origine, auto-guérison, cache mémoire, garde de couverture,
// annulation coopérative). INTERNE au module (D6).
package jo.codeide.lsp.kotlin.index

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.classpath.DecodeurMetadonnees

/**
 * L'index des APPELABLES Kotlin du classpath (K3) — partagé par toutes les
 * sessions d'un moteur.
 *
 * ## Segments par empreinte (contrat disque)
 *
 * Chaque entrée de classpath décode UNE fois, puis persiste en SEGMENT
 * `<dossierIndex>/kotlin-appelables/<sha256>.kidx` : le nom dérive de
 * l'EMPREINTE posée par l'hôte (préfixe d'espace de clés propre au module
 * — les segments d'une autre ère du moteur, sous un autre préfixe, ne
 * sont jamais atteints). Le format porte MAGIE + VERSION + empreinte
 * recoupée : un segment corrompu, renommé ou d'une autre version du
 * format est REJETÉ puis re-décodé depuis le jar (auto-guérison —
 * l'index est un CACHE, jamais une autorité). Un segment écrit est relu
 * SANS le jar d'origine : la persistance est le cœur du contrat.
 *
 * ## Trois leviers de coût (ADR 0211 ancien, repris)
 *
 * 1. **Garde d'empreintes** : `definir` aux MÊMES empreintes dans le MÊME
 *    ordre est un NO-OP CHAUD (la liste ordonnée qui a construit le
 *    snapshot courant est retenue — l'ordre fait la préséance des
 *    candidats, il fait partie de l'identité).
 * 2. **Cache mémoire par empreinte** : un segment lu une fois ne retourne
 *    JAMAIS au disque ; un ÉCHEC n'y entre JAMAIS (une reprise ciblée le
 *    retente toujours) ; BORNÉ (vidange au plafond — une sync qui enchaîne
 *    des classpaths massivement différents paie au plus une relecture).
 * 3. **Garde de couverture** : [couvre] dit si le snapshot courant couvre
 *    une liste d'entrées (liste EXACTE ordonnée) — le guichet des
 *    requêtes qui prouvent par l'absence s'en sert pour se taire.
 *
 * ## Écart et vide ne sont pas la même chose
 *
 * Une entrée ABSENTE du disque est ÉCARTÉE (elle n'entre pas dans le
 * snapshot — écart honnête) ; un jar JAVA PUR sans module Kotlin rend au
 * contraire une liste VIDE légitime (la porte Kotlin absente, zéro classe
 * décodée). Tolérance D3 partout : jamais d'exception vers l'appelant.
 *
 * ## Concurrence
 *
 * Snapshot IMMUBLE publié volatil : les requêtes ([VueAppelables]) lisent
 * l'état cohérent d'une définition, les redéfinitions remplacent TOUT ;
 * le cache mémoire est une ConcurrentHashMap (lectures sans verrou).
 */
@Suppress("TooManyFunctions")
internal class IndexCallablesKotlin : ViewCallables {

    /** Le snapshot courant (vide avant la première définition). */
    @Volatile
    private var snapshot: Snapshot = Snapshot.VIDE

    /**
     * Empreintes (ORDONNÉES) qui ont construit le snapshot courant — la
     * garde du no-op chaud et la clé de [couvre].
     */
    @Volatile
    private var fingerprintsSnapshot: List<String> = emptyList()

    /**
     * Cache MÉMOIRE par empreinte — un segment lu une fois ne retourne
     * plus au disque ; les échecs n'y entrent JAMAIS.
     */
    private val cacheSegments = ConcurrentHashMap<String, List<CallableKotlin>>()

    /** L'issue d'une entrée du passage — miroir de l'état public du travail. */
    internal enum class IssueSegment {

        /** Servie SANS reconstruction (cache mémoire ou segment disque). */
        REPRIS,

        /** Décodage à froid + écriture du segment. */
        TERMINE,

        /** Illisible ou absente : écartée honnêtement (jamais d'exception). */
        ECARTE,
    }

    /**
     * L'observation d'un passage — UNE méthode pour toute la vie d'une
     * entrée : `issue == null` = l'entrée devient ACTIVE (avant traitement
     * — un décodage à froid peut durer des secondes, l'écran montre
     * l'entrée en cours), sinon l'entrée aboutit à [issue] ; le retour
     * `false` ANNULE le passage (l'entrée courante reste ACQUISE, les
     * suivantes pendent).
     */
    internal fun interface ObservationPassage {

        /**
         * Le tick d'une entrée.
         *
         * @param entree l'entrée traitée ;
         * @param issue l'issue (`null` = l'entrée devient active) ;
         * @return `true` pour continuer le passage ; `false` pour
         * l'ANNULER après cette entrée (coopératif).
         */
        fun onUnit(
            entry: EntryClasspathKotlin,
            issue: IssueSegment?,
        ): Boolean
    }

    /** Le résultat d'une définition. */
    internal enum class ResultDefin {

        /** Snapshot reconstruit (au moins une empreinte lue). */
        RECONSTRUIT,

        /** No-op chaud : le snapshot couvrait déjà ces empreintes. */
        DEJA_COUVERT,

        /** Passage PARTIEL : annulation coopérative en cours de route. */
        PARTIAL_CANCELLED,
    }

    /**
     * (Re)définit l'index depuis les entrées de classpath — chaque
     * empreinte est servie depuis le CACHE MÉMOIRE, sinon son segment
     * disque, sinon décodée à froid puis persistée. Les entrées absentes
     * du disque sont ÉCARTÉES (jamais d'exception — la vue hôte a déjà
     * filtré l'existence). Un retour d'observation `false` annule : les
     * entrées suivantes pendent, le snapshot partiel est la vérité.
     *
     * @param entrees les entrées (jars/AAR) dans l'ordre du classpath ;
     * @param dossierIndex répertoire de l'index partagé, `null` pour la
     *        mémoire seule ;
     * @param observation observateur du passage (`null` = silence) ;
     * @return le résultat du passage.
     */
    @Suppress("LoopWithTooManyJumpStatements", "CyclomaticComplexMethod")
    internal fun definir(
        entries: List<EntryClasspathKotlin>,
        directoryIndex: File?,
        observation: ObservationPassage? = null,
    ): ResultDefin {
        val fingerprints = entries.map { it.fingerprint }
        if (fingerprints == fingerprintsSnapshot) return ResultDefin.DEJA_COUVERT
        var cancelled = false
        val perName = HashMap<String, MutableList<CallableKotlin>>()
        val extensions = HashMap<String, MutableList<CallableKotlin>>()
        val aliasPerName = HashMap<String, MutableList<CallableKotlin>>()
        val pkgs = HashSet<String>()
        val chargees = mutableListOf<String>()
        for (entry in entries) {
            if (cancelled) break // l'entrée reste PENDANTE (non traitée)
            observation?.onUnit(entry, null)
            val read = load(entry, directoryIndex)
            val issue =
                when {
                    read.callables == null -> IssueSegment.ECARTE
                    read.resume -> IssueSegment.REPRIS
                    else -> IssueSegment.TERMINE
                }
            if (observation?.onUnit(entry, issue) == false) {
                cancelled = true
            }
            val callables = read.callables ?: continue
            for (callable in callables) {
                // Les TYPEALIAS vivent dans une carte DÉDIÉE : parNom et
                // extensions (complétion, survol, signatures) restent des
                // APPELABLES purs.
                pkgs.add(callable.pkg)
                if (callable.kind == KindCallable.ALIAS) {
                    aliasPerName.getOrPut(callable.name) { mutableListOf() }.add(callable)
                    continue
                }
                perName.getOrPut(callable.name) { mutableListOf() }.add(callable)
                callable.receiver?.let { receiver ->
                    extensions.getOrPut(receiver) { mutableListOf() }.add(callable)
                }
            }
            chargees.add(entry.fingerprint)
        }
        snapshot =
            Snapshot(
                perName = perName,
                namesSorted = perName.keys.sorted(),
                extensions = extensions,
                aliasPerName = aliasPerName,
                pkgs = pkgs,
            )
        fingerprintsSnapshot = chargees
        return if (cancelled) ResultDefin.PARTIAL_CANCELLED else ResultDefin.RECONSTRUIT
    }

    /** Le snapshot courant couvre-t-il EXACTEMENT ces entrées (ordre compris) ? */
    internal fun covers(entries: List<EntryClasspathKotlin>): Boolean =
        entries.map { it.fingerprint } == fingerprintsSnapshot

    // ------------------------------------------------------------------
    // Requêtes (VueAppelables — lectures sans verrou sur l'immuable).
    // ------------------------------------------------------------------

    /** Appelables de premier niveau portant EXACTEMENT ce nom. */
    override fun topPerName(name: String): List<CallableKotlin> = snapshot.perName[name] ?: emptyList()

    /**
     * Noms de premier niveau portant un PRÉFIXE — recherche binaire
     * (premier nom >= prefixe) puis marche bornée par le préfixe ET la limite.
     */
    override fun namesTopPerPrefix(
        prefix: String,
        limit: Int,
    ): List<String> {
        val names = snapshot.namesSorted
        var low = 0
        var high = names.size
        while (low < high) {
            val milieu = (low + high) ushr 1
            if (names[milieu] < prefix) low = milieu + 1 else high = milieu
        }
        val rendered = mutableListOf<String>()
        while (low < names.size && rendered.size < limit) {
            if (!names[low].startsWith(prefix)) break
            rendered.add(names[low])
            low++
        }
        return rendered
    }

    /** Extensions dont le récepteur EST ce FQCN. */
    override fun extensionsOn(receiver: String): List<CallableKotlin> =
        snapshot.extensions[receiver] ?: emptyList()

    /** TYPEALIAS publics de premier niveau portant EXACTEMENT ce nom. */
    override fun aliasTopPerName(name: String): List<CallableKotlin> =
        snapshot.aliasPerName[name] ?: emptyList()

    /** Le package est-il CONNU de l'index (au moins un appelable/alias public) ? */
    override fun topInPkg(prefix: String, pkg: String, limit: Int): List<CallableKotlin> {
        val rendered = mutableListOf<CallableKotlin>()
        for (name in namesTopPerPrefix(prefix, Int.MAX_VALUE)) {
            if (rendered.size >= limit) break
            for (callable in snapshot.perName[name].orEmpty()) {
                if (callable.pkg == pkg) {
                    rendered.add(callable)
                    break
                }
            }
        }
        return rendered
    }

    override fun pkgKnown(pkg: String): Boolean = pkg in snapshot.pkgs

    /** Le FQCN complet désigne-t-il un TYPEALIAS public du classpath ? */
    override fun isTypeAliasKnown(fqcn: String): Boolean {
        val name = fqcn.substringAfterLast('.')
        if (name.isEmpty() || name == fqcn) return false
        return aliasTopPerName(name).any { "${it.pkg}.${it.name}" == fqcn }
    }

    /**
     * Le nom de segment d'une empreinte (inspection/test — le fichier vit
     * sous `<dossierIndex>/kotlin-appelables/`).
     *
     * @param empreinte l'empreinte d'identité posée par l'hôte ;
     * @return le nom de fichier du segment.
     */
    internal fun nameSegment(fingerprint: String): String = sha256Hex(PREFIX_KEY + fingerprint) + SUFFIX_SEGMENT

    // ------------------------------------------------------------------
    // Segments (cache mémoire → disque → décodage à froid).
    // ------------------------------------------------------------------

    /** Une lecture d'entrée : les appelables (null = écart) + la provenance. */
    private class Read(
        val callables: List<CallableKotlin>?,
        val resume: Boolean,
    )

    /**
     * Charge une entrée — cache mémoire D'ABORD, sinon segment disque
     * valide, sinon DÉCODAGE à froid. Un échec n'est jamais mis en cache.
     */
    private fun load(
        entry: EntryClasspathKotlin,
        directoryIndex: File?,
    ): Read {
        cacheSegments[entry.fingerprint]?.let { enCache ->
            return Read(enCache, resume = true)
        }
        val (callables, resumeDisk) = loadSegment(entry, directoryIndex)
        if (callables == null) return Read(null, resume = false)
        retainEnCache(entry.fingerprint, callables)
        return Read(callables, resume = resumeDisk)
    }

    /** Retient une lecture en cache mémoire — borné (vidange au plafond). */
    private fun retainEnCache(
        fingerprint: String,
        callables: List<CallableKotlin>,
    ) {
        if (cacheSegments.size >= CAP_CACHE_MEMORY) cacheSegments.clear()
        cacheSegments[fingerprint] = callables
    }

    /**
     * Segment valide si présent (REPRISE — jamais redécodé) ; sinon
     * l'entrée doit EXISTER pour être décodée — un jar ABSENT est un écart
     * honnête, un jar JAVA PUR sans métadonnées Kotlin est une liste VIDE
     * légitime. Le décodage à froid écrit son segment ATOMIC
     * (tmp + rename — jamais de demi-segment visible).
     */
    @Suppress("ReturnCount")
    private fun loadSegment(
        entry: EntryClasspathKotlin,
        directoryIndex: File?,
    ): Pair<List<CallableKotlin>?, Boolean> {
        if (directoryIndex == null) {
            return decoderSiPresent(entry) to false
        }
        val file = File(File(directoryIndex, DIRECTORY_SEGMENTS), nameSegment(entry.fingerprint))
        // Le SEGMENT d'abord : il survit au jar DISPARU (l'index est un
        // CACHE, jamais une autorité — le contrat de persistance).
        if (file.isFile) {
            lireSegment(file, entry.fingerprint)?.let { return it to true }
        }
        val callables = decoderSiPresent(entry) ?: return null to false
        writeSegment(file, entry.fingerprint, callables)
        return callables to false
    }

    /**
     * Décodage à froid — `null` si l'entrée est ABSENTE ou illisible
     * (écart honnête) ; une liste ÉVENTUELLEMENT VIDE sinon.
     *
     * SwallowedException ciblé : `null` EST le contrat pour une entrée
     * illisible — l'index est partiel honnête (D3).
     */
    @Suppress("SwallowedException")
    private fun decoderSiPresent(entry: EntryClasspathKotlin): List<CallableKotlin>? {
        if (!File(entry.path).isFile) return null
        return try {
            DecodeurMetadonnees.decoder(File(entry.path), entry.kind)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Lit et VALIDE un segment (magie, version, empreinte recoupée — un
     * fichier renommé ou réécrit sous un mauvais nom est détecté, pas
     * cru). Toute incohérence rend `null` (re-décodage — auto-guérison).
     *
     * SwallowedException ciblé : corrompu → null — l'exception EST la
     * détection, le rejet du segment est le contrat (D3).
     */
    @Suppress("SwallowedException", "ReturnCount")
    private fun lireSegment(
        file: File,
        fingerprint: String,
    ): List<CallableKotlin>? =
        try {
            DataInputStream(file.inputStream().buffered()).use { stream ->
                if (stream.readInt() != MAGIE) return null
                if (stream.readInt() != VERSION_FORMAT) return null
                if (stream.readUTF() != fingerprint) return null
                val nombre = stream.readInt()
                if (nombre < 0) return null
                List(nombre) { lireCallable(stream) }
            }
        } catch (_: Throwable) {
            null
        }

    /**
     * Écriture atomique (tmp + rename) — un échec d'écriture dégrade en
     * mémoire seule : le disque est un CACHE, jamais une autorité.
     *
     * SwallowedException ciblé : la dégradation silencieuse EST le contrat.
     */
    @Suppress("SwallowedException")
    private fun writeSegment(
        file: File,
        fingerprint: String,
        callables: List<CallableKotlin>,
    ) {
        try {
            file.parentFile.mkdirs()
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { stream ->
                stream.writeInt(MAGIE)
                stream.writeInt(VERSION_FORMAT)
                stream.writeUTF(fingerprint)
                stream.writeInt(callables.size)
                callables.forEach { writeCallable(stream, it) }
            }
            val temporary = File(file.parentFile, file.name + SUFFIX_TEMPORARY)
            java.io.FileOutputStream(temporary).use { output ->
                output.write(buffer.toByteArray())
            }
            if (!temporary.renameTo(file)) {
                temporary.delete()
            }
        } catch (_: Throwable) {
            // Mémoire seule : honnête, jamais d'exception vers l'appelant.
        }
    }

    /** Un appelable en binaire compact (les booléens portent les présences). */
    private fun writeCallable(
        stream: DataOutputStream,
        callable: CallableKotlin,
    ) {
        stream.writeByte(callable.kind.ordinal)
        stream.writeUTF(callable.name)
        stream.writeUTF(callable.pkg)
        if (callable.receiver != null) {
            stream.writeBoolean(true)
            stream.writeUTF(callable.receiver)
        } else {
            stream.writeBoolean(false)
        }
        if (callable.typeResult != null) {
            stream.writeBoolean(true)
            stream.writeUTF(callable.typeResult)
        } else {
            stream.writeBoolean(false)
        }
        stream.writeInt(callable.parameters.size)
        callable.parameters.forEach { parameter ->
            if (parameter.name != null) {
                stream.writeBoolean(true)
                stream.writeUTF(parameter.name)
            } else {
                stream.writeBoolean(false)
            }
            if (parameter.type != null) {
                stream.writeBoolean(true)
                stream.writeUTF(parameter.type)
            } else {
                stream.writeBoolean(false)
            }
        }
        stream.writeUTF(callable.container)
    }

    /** Relecture symétrique (toute incohérence lève → segment rejeté). */
    private fun lireCallable(stream: DataInputStream): CallableKotlin {
        val kind = KindCallable.entries[stream.readByte().toInt()]
        val name = stream.readUTF()
        val pkg = stream.readUTF()
        val receiver = if (stream.readBoolean()) stream.readUTF() else null
        val typeResult = if (stream.readBoolean()) stream.readUTF() else null
        val parameters =
            List(stream.readInt()) {
                ParameterCallable(
                    name = if (stream.readBoolean()) stream.readUTF() else null,
                    type = if (stream.readBoolean()) stream.readUTF() else null,
                )
            }
        val container = stream.readUTF()
        return CallableKotlin(kind, name, pkg, receiver, typeResult, parameters, container)
    }

    /** Le snapshot immuable publié par [definir] (vide avant définition). */
    private class Snapshot(
        val perName: Map<String, List<CallableKotlin>>,
        val namesSorted: List<String>,
        val extensions: Map<String, List<CallableKotlin>>,
        val aliasPerName: Map<String, List<CallableKotlin>>,
        val pkgs: Set<String> = emptySet(),
    ) {
        companion object {
            val VIDE = Snapshot(emptyMap(), emptyList(), emptyMap(), emptyMap(), emptySet())
        }
    }

    private companion object {
        /** Magie des segments (0x4B434944 = « KCID »). */
        internal const val MAGIE: Int = 0x4B434944

        /**
         * Version du format — v1 du module (alias portés d'origine).
         * Toute incompatibilité de lecture incrémente : les segments
         * périmés sont rejetés puis re-décodés (auto-guérison). L'espace
         * de clés ([PREFIXE_CLE]) isole les noms de segment de toute
         * autre ère du moteur.
         */
        internal const val VERSION_FORMAT: Int = 1

        /** Sous-répertoire dédié de l'index partagé. */
        internal const val DIRECTORY_SEGMENTS: String = "kotlin-appelables"

        /** Suffixe des segments. */
        internal const val SUFFIX_SEGMENT: String = ".kidx"

        /** Suffixe d'écriture atomique. */
        internal const val SUFFIX_TEMPORARY: String = ".tmp"

        /** Préfixe de dérivation (espace de clés propre au module). */
        internal const val PREFIX_KEY: String = "codeide-lsp-kotlin|appelables|"

        /** Plafond du cache mémoire par empreinte (vidange au-delà). */
        internal const val CAP_CACHE_MEMORY: Int = 256

        /** sha256 hexadécimal (autonome — entité indépendante D6). */
        internal fun sha256Hex(value: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
