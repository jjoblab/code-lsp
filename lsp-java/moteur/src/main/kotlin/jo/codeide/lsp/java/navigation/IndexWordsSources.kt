package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.tools.LexerJava
import jo.codeide.lsp.java.tools.NatureToken
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import java.util.regex.Pattern
import kotlin.concurrent.withLock

/**
 * Index de MOTS des sources du projet (étage N4 — ADR 0014/0008) : le
 * socle du [ServiceUsages] (QueryExecutor). L'index de mots est la
 * traduction clean-room du `searchWord` de l'étude D10 : les candidats
 * d'une recherche d'usages sont les fichiers qui CONTIENNENT le mot (le
 * sélecteur, le nom du champ ou le nom simple du type) — la
 * correspondance EXACTE se fait ensuite par clé de binding sur l'arbre
 * résolu de chaque candidat.
 *
 * Critère de sortie de la vague « usages indexés » (ADR 0014) :
 * **`Files.walk` retiré du chemin chaud** — l'énumération et le lexage
 * des racines se produisent UNE fois (construction FROIDE à la première
 * requête), jamais par requête ; les requêtes suivantes ne touchent le
 * disque que pour la FRAÎCHEUR des seuls candidats rendus (stat mtime +
 * taille, re-lexage d'un fichier changé).
 *
 * Invalidation : [invalider] reconstruit à la prochaine requête (le
 * branchement didSave/watcher arrive avec la couche LSP de l'étage N8) ;
 * un fichier supprimé ou modifié est rattrapé paresseusement au fil des
 * requêtes qui le rendent candidat.
 *
 * @param racines les racines sources du projet (l'ordre n'est jamais
 *   signifiant — l'énumération est triée pour la reproductibilité).
 */
public class IndexWordsSources(
    private val roots: List<Path>,
) {

    /**
     * Verrou de construction (une seule construction à la fois) — périmètre
     * FEUILLE (V-F2 — ADR 0029 phase 2) : verrou nommé, jamais imbriqué
     * vers un verrou de module ou d'orchestration.
     */
    private val lock = ReentrantLock()

    /** Vrai ssi l'index est construit (lecture sans verrou — indicatif). */
    @Volatile
    private var built: Boolean = false

    /** Mot → fichiers porteurs (identifiants lexicaux uniquement). */
    private var wordsToFiles: Map<String, Set<Path>> = emptyMap()

    /** Fichier → mots (pour le re-lexage différentiel d'un fichier changé). */
    private var wordsPerFile: Map<Path, Set<String>> = emptyMap()

    /** Fichier → empreinte (mtime, taille) au moment du lexage. */
    private var fingerprints: Map<Path, Pair<Long, Long>> = emptyMap()

    /** L'énumération triée des sources (partagée avec les hiérarchies N7). */
    private var filesKnown: List<Path> = emptyList()

    /** Compteur observable des constructions (le test du retrait de `Files.walk`). */
    private var nbConstructions: Int = 0

    /**
     * Le nombre de CONSTRUCTIONS de l'index (énumération + lexage des
     * racines) — l'observable du critère « `Files.walk` retiré du chemin
     * chaud » : il vaut 1 après N requêtes si aucune invalidation.
     *
     * @return le nombre de constructions froides effectuées.
     */
    public fun constructions(): Int = lock.withLock { nbConstructions }

    /**
     * Les fichiers sources des racines (énumération de la construction
     * froide) — partagée avec le service de hiérarchies (N7) pour que le
     * balayage froid ne traverse JAMAIS deux fois l'arborescence.
     *
     * @return les fichiers `.java` triés (vide si aucune racine lisible).
     */
    public fun files(): List<Path> {
        assurerBuilt()
        return lock.withLock { filesKnown }
    }

    /**
     * Les fichiers CANDIDATS contenant le mot (fraîcheur vérifiée : un
     * candidat changé est re-lexé, un candidat disparu est écarté).
     *
     * @param mot l'identifiant cherché (sélecteur, nom de champ, nom simple).
     * @return les fichiers porteurs du mot, triés.
     */
    public fun filesFor(word: String): List<Path> {
        assurerBuilt()
        lock.withLock {
            val candidates = wordsToFiles[word]?.toList() ?: return emptyList()
            val result = ArrayList<Path>(candidates.size)
            for (file in candidates) {
                when (freshnessOf(file)) {
                    Freshness.INCHANGE -> result.add(file)
                    Freshness.CHANGE -> {
                        relexer(file)
                        if (word in (wordsPerFile[file] ?: emptySet())) result.add(file)
                    }
                    Freshness.DISPARU -> remove(file)
                }
            }
            return result.sorted()
        }
    }

    /**
     * Invalide l'index : la prochaine requête reconstruit (fichiers créés
     * découverts, fichiers disparus oubliés).
     */
    public fun invalidate() {
        lock.withLock {
            built = false
            wordsToFiles = emptyMap()
            wordsPerFile = emptyMap()
            fingerprints = emptyMap()
            filesKnown = emptyList()
        }
    }

    /**
     * Préchauffe l'index (V-G — ADR 0031 (c)) : force la construction
     * froide MAINTENANT avec l'auditeur de progression, et rend le
     * nombre de fichiers indexés — le serveur y branche son
     * `workDoneProgress` (« Indexation des sources… n/m »).
     *
     * Sur un index DÉJÀ construit : aucune reconstruction (le compteur
     * de constructions ne bouge pas) — le signalement reçoit le compte
     * courant COMPLET (n = m), la progression est celle du chemin réel.
     *
     * @param signalement l'auditeur (construits, total) après chaque
     *   fichier lexé ; null = aucun signalement.
     * @return le nombre de fichiers sources indexés.
     */
    public fun prewarm(report: ((built: Int, total: Int) -> Unit)? = null): Int {
        assurerBuilt(report)
        return lock.withLock { filesKnown.size }
    }

    /** Construit l'index si nécessaire (l'appelant NE détient PAS le verrou). */
    private fun assurerBuilt(report: ((built: Int, total: Int) -> Unit)? = null) {
        if (built) {
            report?.let { listener ->
                val (built, total) = lock.withLock { filesKnown.size to filesKnown.size }
                listener(built, total)
            }
            return
        }
        lock.withLock {
            if (built) {
                report?.let { listener ->
                    listener(filesKnown.size, filesKnown.size)
                }
                return
            }
            val files = ArrayList<Path>()
            for (root in roots) {
                if (!Files.isDirectory(root)) continue
                try {
                    Files.walk(root).use { stream ->
                        stream.filter { it.fileName?.toString()?.endsWith(".java") == true }.forEach { files.add(it) }
                    }
                } catch (_: Exception) {
                    // Une racine illisible est écartée — résilience.
                }
            }
            files.sort()
            val wordsTo = HashMap<String, MutableSet<Path>>()
            val wordsPer = HashMap<Path, Set<String>>()
            val fingerprintsLocales = HashMap<Path, Pair<Long, Long>>()
            for ((index, file) in files.withIndex()) {
                val words = lexWordsOf(file)
                wordsPer[file] = words
                for (word in words) {
                    wordsTo.getOrPut(word) { LinkedHashSet() }.add(file)
                }
                fingerprintsLocales[file] = fingerprintOf(file) ?: Pair(0L, 0L)
                // V-G : la progression du chemin froid (jamais mensongère —
                // chaque appel suit un fichier RÉELLEMENT lexé).
                report?.invoke(index + 1, files.size)
            }
            wordsToFiles = wordsTo
            wordsPerFile = wordsPer
            fingerprints = fingerprintsLocales
            filesKnown = files.toList()
            nbConstructions++
            built = true
        }
    }

    /** L'empreinte (mtime, taille) d'un fichier, ou null si illisible. */
    private fun fingerprintOf(file: Path): Pair<Long, Long>? = try {
        val attributes = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java)
        Pair(attributes.lastModifiedTime().toMillis(), attributes.size())
    } catch (_: Exception) {
        null
    }

    /** La fraîcheur d'un fichier indexé (stat disque — candidats seulement). */
    private fun freshnessOf(file: Path): Freshness {
        if (!Files.isRegularFile(file)) return Freshness.DISPARU
        val current = fingerprintOf(file) ?: return Freshness.DISPARU
        val indexed = fingerprints[file] ?: return Freshness.CHANGE
        return if (current == indexed) Freshness.INCHANGE else Freshness.CHANGE
    }

    /** Re-lexe un fichier changé : l'ancien lexique est retiré, le nouveau posé. */
    private fun relexer(file: Path) {
        remove(file)
        val words = lexWordsOf(file)
        wordsPerFile = wordsPerFile + (file to words)
        fingerprints = fingerprints + (file to (fingerprintOf(file) ?: Pair(0L, 0L)))
        val wordsTo = HashMap<String, MutableSet<Path>>()
        for ((word, set) in wordsToFiles) wordsTo[word] = LinkedHashSet(set)
        for (word in words) {
            wordsTo.getOrPut(word) { LinkedHashSet() }.add(file)
        }
        wordsToFiles = wordsTo
    }

    /** Retire un fichier de toutes les structures (disparu ou changé). */
    private fun remove(file: Path) {
        val old = wordsPerFile[file] ?: emptySet()
        val wordsTo = HashMap(wordsToFiles)
        for (word in old) {
            val set = wordsTo[word] ?: continue
            val reste = set - file
            if (reste.isEmpty()) wordsTo.remove(word) else wordsTo[word] = reste
        }
        wordsToFiles = wordsTo
        wordsPerFile = wordsPerFile - file
        fingerprints = fingerprints - file
        filesKnown = filesKnown - file
    }

    /** Les identifiants lexicaux d'un fichier (repli regex si le lexeur échoue). */
    private fun lexWordsOf(file: Path): Set<String> {
        val text = try {
            String(Files.readAllBytes(file), Charsets.UTF_8)
        } catch (_: Exception) {
            return emptySet()
        }
        val tokens = LexerJava.lexe(text)
        if (tokens != null) {
            return tokens.asSequence()
                .filter { it.nature == NatureToken.IDENTIFIANT }
                .map { it.text }
                .toSet()
        }
        // Repli total (littéral inachevé — fichier en cours d'édition) : le
        // scan brut des identifiants garde le fichier candidat.
        val result = LinkedHashSet<String>()
        val scanner = WORDS.matcher(text)
        while (scanner.find()) result.add(scanner.group())
        return result
    }

    /** Motif brut de repli (identifiants Java). */
    private companion object {
        val WORDS: Pattern = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*")
    }

    /** Fraîcheur d'un fichier indexé par rapport au disque. */
    private enum class Freshness {
        /** Le fichier est inchangé depuis le lexage. */
        INCHANGE,

        /** Le fichier a changé (mtime/taille) — re-lexage. */
        CHANGE,

        /** Le fichier a disparu — retrait. */
        DISPARU,
    }
}
