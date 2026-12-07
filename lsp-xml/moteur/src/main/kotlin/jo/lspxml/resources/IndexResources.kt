package jo.lspxml.resources

import jo.lspxml.parse.ParseurXml
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * INDEX des ressources du PROJET (XE3, LSP_XML.md §3 X5 et §4.1
 * « resources ») — construit depuis les racines sources du classpath
 * (convention AGP : `src/main/res/…`), utilisé par la complétion de
 * VALEURS (`@type/nom`), la résolution de références (hover,
 * définition) et la règle `xml.referenceNonResolue`.
 *
 * P3 (racine de XP1) : le volet BIBLIOTHÈQUES complète le volet projet
 * — les `res/` des ARCHIVES AAR des dépendances (Material, AppCompat,
 * AndroidX, AAR maison) sont indexés depuis les conteneurs ZIP mêmes
 * (listage + parse à la volée, budget mtime : un AAR inchangé n'est
 * JAMAIS re-décodé). Les deux volets restent CARTES SÉPARÉES : le
 * projet prime (résolution, survol, complétion), la bibliothèque
 * comble l'existence (une référence Material n'est plus jamais un
 * faux positif) et porte son détail (nom de l'AAR déclarant).
 *
 * Structure : type → nom → déclarants (le `res/values` porteur pour
 * les entrées nommées, le FICHIER pour les ressources de dossier —
 * layouts, drawables…).
 *
 * INCREMENTAL par fichier (empreinte = mtime — l'esprit ADR 0111
 * « un jar inchangé n'est jamais redécodé » adapté aux ressources :
 * un fichier inchangé n'est jamais re-parsé ; une re-définition des
 * MÊMES racines ne re-scanne que ce qui a changé). Les dossiers sont
 * re-listés à chaque définition (un nouveau fichier apparaît — coût
 * d'un listage, pas d'un re-parse). Les AAR suivent la MÊME loi
 * (chemin + mtime).
 *
 * Tolérant (X4/D3) : fichier illisible → IGNORÉ (sous-rapport, jamais
 * d'exception) ; racines sans `res/` → ignorées (bibliothèque JVM) ;
 * AAR illisible → IGNORÉ et MARQUÉ douteux (la règle de références
 * redescend en AVERTISSEMENT tant que le doute dure — un ERROR serait
 * peut-être un faux positif).
 *
 * Exemption detekt ciblée (règle 16) : TooManyFunctions — cycle de vie
 * (définir/vider), requêtes (résoudre/noms/types) et scan (familles,
 * fichiers, values, purge) — UNE classe d'index cohérente, pas un
 * regroupement de convenance.
 */
@Suppress("TooManyFunctions")
internal class IndexResources {
    /** Entrée déclarante : fichier + plage du nom DÉCLARANT. */
    internal class Declaration(
        val file: File,
        val range: TextRange,
    )

    /** Type → nom → déclarants (premier porteur en tête, ORDRE DU
     *  DOCUMENT — LinkedHashMap par carte interne, l'ordre des noms
     *  fait la complétion). */
    private val entries =
        ConcurrentHashMap<String, MutableMap<String, MutableList<Declaration>>>()

    /** Empreinte des fichiers déjà scannés (chemin → mtime). */
    private val fingerprints = ConcurrentHashMap<String, Long>()

    /** Racines courantes (une redéfinition des MÊMES racines = delta). */
    @Volatile
    private var roots: List<File> = emptyList()

    // ── Volet BIBLIOTHÈQUES (P3, racine de XP1) ────────────────────

    /** Entrée de BIBLIOTHÈQUE : type → nom → chemin de l'AAR DÉCLARANT
     *  (ordre d'insertion = complétion ; le PREMIER AAR trié gagne —
     *  déterministe). */
    private val entriesLib =
        ConcurrentHashMap<String, MutableMap<String, String>>()

    /** Empreinte des AAR déjà scannés (chemin → mtime). */
    private val fingerprintsAar = ConcurrentHashMap<String, Long>()

    /** AAR dont la lecture a ÉCHOUÉ (le doute dure tant que l'AAR ne
     *  change pas — X4 : pas d'ERROR sous doute). */
    private val doutesAar: MutableSet<String> =
        ConcurrentHashMap.newKeySet()

    /** Le volet lib a-t-il été ALIMENTÉ au moins une fois ? */
    @Volatile
    private var aarsAlimentes = false

    /**
     * Le moteur a-t-il PRIS EN MAIN le nourrissage (ADR 0211, annexe
     * D1-d) ? Posé au premier `definirClasspath` moteur, jamais retiré :
     * les sessions se branchent alors SANS jamais re-balayer.
     */
    @Volatile
    private var feedingEngine = false

    /** Le moteur possède-t-il le nourrissage (branchement de session). */
    internal val feedingPerEngine: Boolean
        get() = feedingEngine

    /** Sonne le nourrissage moteur (ADR 0211) — posé par la passe moteur. */
    internal fun sonnerFeedingEngine() {
        feedingEngine = true
    }

    /** Issue d'une unité du passage (miroir de l'état public du travail). */
    internal enum class IssueUnit {
        /** Reprise sans re-travail (mtime inchangé — cache incrémental). */
        REPRIS,

        /** Scannée pour la première fois (décodage/parse effectif). */
        TERMINE,

        /** Écartée honnêtement (illisible — doute X4). */
        ECARTE,
    }

    /**
     * Observation du passage (ADR 0213/0214) — chaque unité (racine
     * `res/`, AAR) notifiée à son issue ; le retour `false` ANNULE le
     * passage (l'unité courante reste ACQUISE, les suivantes pendent,
     * la purge ne s'exécute PAS — le dernier-connu-bon reste vrai
     * jusqu'à la reprise).
     */
    internal fun interface ObservationPassage {
        fun onUnit(
            name: String,
            issue: IssueUnit,
        ): Boolean
    }

    /**
     * (Re)définit les racines sources — scan incrémental (mtime par
     * fichier), idempotent : les mêmes racines ne re-parsent que les
     * fichiers changés.
     *
     * CORRECTIF 0.134.32 (rapport « après @color/ ça ne propose plus de
     * complétion, ne voit pas les fichiers res ») : les racines livrées
     * par le tooling sont des racines de CODE (`src/main/java`,
     * `src/main/kotlin`) — chercher `res/` DANS la racine donnait
     * `src/main/java/res`, un dossier qui n'existe JAMAIS : l'index
     * projet restait vide (aucune complétion `@type/nom`, chaque
     * référence projet diagnostiquée non résolue). Le `res/` de la
     * convention AGP vit sur le SOURCE SET parent (`src/main/res`) —
     * chaque racine teste donc SES deux candidats, dédoublonnés.
     */
    internal fun definir(newRoots: List<File>) {
        definir(newRoots, null)
    }

    /**
     * Racines `res/` vivantes du DERNIER passage (identité de reprise —
     * ADR 0213 : une racine déjà connue qui n'a pas changé est REPRISE).
     */
    @Volatile
    private var rootsResConnues: Set<String> = emptySet()

    /**
     * (Re)définit les racines sources AVEC observation du passage
     * (ADR 0213/0214 — usage moteur) : chaque racine `res/` vivante
     * est une unité (REPRISE si déjà connue du dernier passage) ; le
     * retour `false` de l'observateur ANNULE en route (l'acquis reste,
     * la purge ne s'exécute PAS — le dernier-connu-bon survit à
     * l'annulation, la reprise rafraîchit).
     */
    internal fun definir(
        newRoots: List<File>,
        observation: ObservationPassage?,
    ) {
        roots = newRoots
        val views = mutableListOf<File>()
        for (root in newRoots) {
            directoryResOf(root)?.let { views.add(it) }
        }
        val distinctes = views.distinctBy { it.path }
        val live = mutableSetOf<String>()
        var cancelled = false
        for (res in distinctes) {
            val resume = res.path in rootsResConnues
            scannerDirectoryRes(res, live)
            val issue = if (resume) IssueUnit.REPRIS else IssueUnit.TERMINE
            if (observation?.onUnit(res.path, issue) == false) {
                cancelled = true
                break
            }
        }
        // Les déclarants d'un fichier DISPARU partent (l'index ne ment
        // jamais) — SAUF si le passage a été ANNULÉ : le dernier-connu-bon
        // des racines non parcourues reste vrai (ADR 0214, la reprise
        // rafraîchit).
        if (!cancelled) {
            purger(live)
            rootsResConnues = distinctes.map { it.path }.toSet()
        }
    }

    /**
     * Le dossier `res/` alimenté par une racine livrée : le candidat
     * DIRECT (`racine/res` — le contrat historique, un client qui livre
     * `src/main` tout entier) puis le candidat SOURCE SET (`parent/res`
     * — `src/main/java` → `src/main/res`, la convention AGP réelle).
     * `null` = aucun des deux n'existe (racine JVM, build générés…) —
     * la racine est ignorée, sous-rapport honnête X4.
     */
    private fun directoryResOf(root: File): File? =
        root.resolve("res").takeIf { it.isDirectory }
            ?: root.parentFile?.resolve("res")?.takeIf { it.isDirectory }

    /**
     * (Re)définit les ARCHIVES AAR des dépendances — scan incrémental
     * (chemin + mtime), idempotent : un AAR inchangé n'est JAMAIS
     * re-décodé. Les AAR DISPARUS de la liste purgent leurs entrées
     * (l'index ne ment jamais).
     */
    internal fun definirAar(newAars: List<File>) {
        definirAar(newAars, null)
    }

    /**
     * (Re)définit les ARCHIVES AAR AVEC observation du passage
     * (ADR 0213/0214) : chaque AAR est une unité ; le retour `false`
     * ANNULE en route (l'acquis reste, la purge ne s'exécute PAS).
     */
    internal fun definirAar(
        newAars: List<File>,
        observation: ObservationPassage?,
    ) {
        aarsAlimentes = true
        val live = mutableSetOf<String>()
        var cancelled = false
        for (aar in newAars.sortedBy { it.path }) {
            val resume = aar.isFile && fingerprintsAar[aar.path] == aar.lastModified()
            scannerAar(aar, live)
            val issue =
                when {
                    !aar.isFile || doutesAar.contains(aar.path) -> IssueUnit.ECARTE
                    resume -> IssueUnit.REPRIS
                    else -> IssueUnit.TERMINE
                }
            if (observation?.onUnit(aar.path, issue) == false) {
                cancelled = true
                break
            }
        }
        if (!cancelled) purgerAar(live)
    }

    /** Résout une entrée PROJET (premier déclarant du type+nom). */
    internal fun resolve(
        type: String,
        name: String,
    ): Declaration? = entries[type]?.get(name)?.firstOrNull()

    /** TOUS les déclarants PROJET d'une entrée (premier porteur en
     *  tête — un nom peut vivre dans values ET values-night : le
     *  renommage borné (S3) met chaque fichier déclarant à jour). */
    internal fun declarantsOf(type: String, name: String): List<Declaration> =
        entries[type]?.get(name)?.toList() ?: emptyList()

    /** Noms du TYPE (ordre d'insertion — le document décide). */
    internal fun namesPerType(type: String): List<String> {
        val perName = entries[type] ?: return emptyList()
        return synchronized(perName) { perName.keys.toList() }
    }

    /** Résout une entrée BIBLIOTHÈQUE (chemin de l'AAR déclarant). */
    internal fun resolveLib(type: String, name: String): String? =
        entriesLib[type]?.get(name)

    /** Noms de BIBLIOTHÈQUE du TYPE (ordre d'insertion). */
    internal fun namesLibPerType(type: String): List<String> {
        val perName = entriesLib[type] ?: return emptyList()
        return synchronized(perName) { perName.keys.toList() }
    }

    /** Types présents dans le volet BIBLIOTHÈQUE. */
    internal fun typesLib(): Set<String> = entriesLib.keys.toSet()

    /** Le volet lib a-t-il été ALIMENTÉ (même vide) ? */
    internal val isHotLib: Boolean
        get() = aarsAlimentes

    /** Au moins un AAR courant est illisible (X4 : doute). */
    internal val douteux: Boolean
        get() = doutesAar.isNotEmpty()

    /** Types présents dans l'index (pour la complétion `@type/`). */
    internal fun types(): Set<String> = entries.keys.toSet()

    /** L'index est-il CHAUD (des racines ont été scannées) ? */
    internal val isHot: Boolean
        get() = roots.isNotEmpty()

    /** Vide tout (fermeture de session). */
    internal fun clear() {
        entries.clear()
        fingerprints.clear()
        roots = emptyList()
        entriesLib.clear()
        fingerprintsAar.clear()
        doutesAar.clear()
        aarsAlimentes = false
        rootsResConnues = emptySet()
    }

    /**
     * (Re)définit les `R.txt` des AAR EXPLOSÉS du fournisseur d'espace de
     * travail (lot 4 — le pont `:forge-bridge` les sert) : les R
     * TRANSITIFS des bibliothèques, SANS re-dézipper l'AAR (le
     * fournisseur a déjà explosé, le R.txt y est extrait — format
     * d'explosion v4 de Forge).
     *
     * Idempotent par empreinte (chemin + mtime — miroir de
     * [definirAar]) : un R.txt inchangé n'est JAMAIS relu ; un R.txt
     * DISPARU de la liste purge ses entrées. Un R.txt illisible est
     * IGNORÉ silencieusement (X4 : jamais d'ERROR sous doute — la
     * complétion de bibliothèque dégrade, la session vit).
     */
    internal fun definirRTxt(newRTxt: List<File>) {
        aarsAlimentes = true
        // Garde du lot 4 : une liste VIDE de R.txt n'est PAS une demande de
        // purge — c'est le régime SANS fournisseur (les AAR déjà indexés
        // restent : les DEUX volets vivent leurs vies, seuls les R.txt
        // listés sont gérés ici).
        if (newRTxt.isEmpty()) return
        val live = mutableSetOf<String>()
        for (rTxt in newRTxt.sortedBy { it.path }) {
            live.add(rTxt.path)
            if (!rTxt.isFile) {
                // Le R.txt a DISPARU du disque alors qu'il est encore
                // listé : ses entrées partent (l'index ne ment jamais —
                // miroir de l'AAR disparu de definirAar).
                removeAar(rTxt.path)
                fingerprintsAar.remove(rTxt.path)
                continue
            }
            val mtime = rTxt.lastModified()
            if (fingerprintsAar[rTxt.path] == mtime) continue
            removeAar(rTxt.path)
            fingerprintsAar[rTxt.path] = mtime
            lireRTxt(rTxt)
        }
        purgerAar(live)
    }

    /**
     * Lit un `R.txt` (une ENTRÉE par ligne : `int <type> <Nom> 0x…`) —
     * le format du générateur de ressources Android : type en MINUSCULES,
     * nom TEL QUEL, les champs internes (`int[] styleable …` et leurs
     * indices `int styleable Nom_index N`) sont ignorés (l'éditeur ne
     * complète pas les tableaux d'attributs).
     */
    @Suppress("SwallowedException")
    private fun lireRTxt(rTxt: File) {
        try {
            for (ligne in rTxt.readLines()) {
                val parts = ligne.trim().split(' ', '\t')
                if (parts.size < 3) continue
                val type = parts[1].lowercase()
                val name = parts[2]
                if (type.isEmpty() || name.isEmpty()) continue
                if (type == "styleable") continue
                recordLib(type, name, rTxt)
            }
            doutesAar.remove(rTxt.path)
        } catch (t: Throwable) {
            // R.txt illisible : sans empreinte (la reprise le retentera),
            // le doute marqué reste le signalement X4.
            fingerprintsAar.remove(rTxt.path)
            doutesAar.add(rTxt.path)
        }
    }

    // ── Scan ───────────────────────────────────────────────────────

    /** Parcourt `res/` : chaque sous-dossier est une FAMILLE. */
    private fun scannerDirectoryRes(
        res: File,
        live: MutableSet<String>,
    ) {
        val familles = res.listFiles() ?: return
        for (famille in familles.sortedBy { it.name }) {
            val familleValues = famille.name.startsWith("values")
            val known =
                famille.isDirectory && (familleValues || typeOfDirectory(famille.name) != null)
            when {
                !known -> Unit
                familleValues -> scannerDirectoryValues(famille, live)
                else -> scannerDirectoryFiles(famille, live)
            }
        }
    }

    /** Famille de FICHIERS (layout, drawable…) : nom = base SANS extension. */
    private fun scannerDirectoryFiles(
        famille: File,
        live: MutableSet<String>,
    ) {
        val type = typeOfDirectory(famille.name) ?: return
        val files = famille.listFiles() ?: return
        for (file in files.sortedBy { it.name }) {
            val name = file.name.substringBeforeLast('.')
            if (file.isFile && name.isNotEmpty()) {
                record(type, name, Declaration(file, TextRange(0, 0)), live)
            }
        }
    }

    /**
     * Famille `values*` : entrées NOMMÉES (le `name` fait la ressource,
     *  le TAG décide le type — le dossier ne porte PAS de type unique).
     *
     * Exemption detekt ciblée (règle 16) : SwallowedException — un
     * values.xml illisible est IGNORÉ (X4 : sous-rapport, l'exception
     * est le signal) ; LoopWithTooManyJumpStatements — les gardes du
     * scan (non-XML, mtime identique, racine non-resources) sont des
     * états DISTINCTS du protocole de scan.
     */
    @Suppress("SwallowedException", "LoopWithTooManyJumpStatements")
    private fun scannerDirectoryValues(
        famille: File,
        live: MutableSet<String>,
    ) {
        val files = famille.listFiles() ?: return
        for (file in files.sortedBy { it.name }) {
            if (!file.isFile || !file.name.endsWith(".xml", ignoreCase = true)) continue
            val path = file.path
            val mtime = file.lastModified()
            live.add(path)
            if (fingerprints[path] == mtime) continue // inchangé : déjà indexé
            // Le fichier a CHANGÉ : ses ANCIENNES entrées partent avant
            // le re-scan (l'index ne garde jamais des entrées périmées).
            removeFile(path)
            val document =
                try {
                    ParseurXml().analyze(file.readText())
                } catch (t: Throwable) {
                    // Illisible : IGNORÉ SANS empreinte (ADR 0214 — un
                    // échec n'est JAMAIS mis en cache, la reprise ciblée
                    // le retente) ; l'ancien état du fichier reste parti.
                    continue
                }
            // L'empreinte ne marque que le SUCCÈS : un fichier échoué
            // reste « à retenter » au prochain passage (ADR 0214).
            fingerprints[path] = mtime
            for (resources in document.roots) {
                if (resources.name != "resources") continue
                for (child in resources.children) {
                    recordEntryValues(child, file, live)
                }
            }
        }
    }

    /** Une entrée de values : le TAG décide le TYPE, `name` le nom. */
    private fun recordEntryValues(
        child: XmlElement,
        file: File,
        live: MutableSet<String>,
    ) {
        val name = child.attribute("name")?.value ?: return
        val type = typeDEntry(child.name) ?: return
        record(type, name, Declaration(file, child.rangeName), live)
    }

    /** Enregistre une entrée (une carte ORDONNÉE par type, un seul
     *  écrivain à la fois — synchronized avec [nomsParType]). */
    private fun record(
        type: String,
        name: String,
        declaration: Declaration,
        live: MutableSet<String>,
    ) {
        live.add(declaration.file.path)
        fingerprints[declaration.file.path] = declaration.file.lastModified()
        val perName =
            entries.computeIfAbsent(type) { LinkedHashMap() }
        synchronized(perName) {
            val declarants =
                perName.getOrPut(name) { java.util.concurrent.CopyOnWriteArrayList() }
            if (declarants.none { it.file == declaration.file }) {
                declarants.add(declaration)
            }
        }
    }

    /** Retire les déclarants d'un fichier DISPARU ou CHANGÉ (index
     *  honnête — un type VIDÉ disparaît aussi). */
    private fun removeFile(path: String) {
        for ((type, perName) in entries) {
            synchronized(perName) {
                val iterator = perName.entries.iterator()
                while (iterator.hasNext()) {
                    val declarants = iterator.next().value
                    // Reconstruction explicite (removeAll(prédicat) n'est pas
                    // garanti sur CopyOnWriteArrayList — clear+addAll le sont).
                    val restants = declarants.filter { it.file.path != path }
                    declarants.clear()
                    declarants.addAll(restants)
                    if (declarants.isEmpty()) iterator.remove()
                }
                if (perName.isEmpty()) entries.remove(type, perName)
            }
        }
    }

    /** Purge les fichiers DISPARUS de la passe (l'index ne ment jamais). */
    private fun purger(live: Set<String>) {
        val disparus = fingerprints.keys.filter { it !in live }
        for (path in disparus) {
            removeFile(path)
        }
        fingerprints.keys.retainAll(live)
    }

    /** Type de ressource d'un DOSSIER de res/ (`layout-land` → layout) —
     *  les dossiers `values*` sont traités À PART (entrées nommées). */
    private fun typeOfDirectory(nameDirectory: String): String? {
        val base = nameDirectory.substringBefore('-')
        return if (base in FAMILLES) base else null
    }

    // ── Scan AAR (P3, racine de XP1) ───────────────────────────────

    /**
     * Scanne UNE archive AAR (conteneur ZIP) — budget mtime : inchangé
     * = déjà indexé. X4 : AAR illisible → IGNORÉ (sous-rapport) et
     * MARQUÉ douteux (la règle de références redescend en AVERTISSEMENT
     * tant que le doute dure — jamais d'exception vers la session).
     *
     * Exemption detekt ciblée (règle 16) : SwallowedException — un AAR
     * illisible est IGNORÉ (X4), le doute marqué EST le signalement.
     */
    @Suppress("SwallowedException")
    private fun scannerAar(
        aar: File,
        live: MutableSet<String>,
    ) {
        val path = aar.path
        live.add(path)
        if (!aar.isFile) return
        val mtime = aar.lastModified()
        if (fingerprintsAar[path] == mtime) return
        removeAar(path)
        fingerprintsAar[path] = mtime
        try {
            ZipFile(aar).use { archive ->
                val entriesZip = archive.entries()
                while (entriesZip.hasMoreElements()) {
                    lireEntryAar(archive, entriesZip.nextElement(), aar)
                }
            }
            doutesAar.remove(path)
        } catch (t: Throwable) {
            // AAR illisible : SANS empreinte (ADR 0214 — un échec n'est
            // JAMAIS mis en cache, la reprise ciblée le retente) ; le
            // doute marqué reste le signalement X4.
            fingerprintsAar.remove(path)
            doutesAar.add(path)
        }
    }

    /**
     * Une entrée du conteneur : `res/values*.xml` → entrées NOMMÉES
     * (parse tolérant du texte), `res/<famille>/<fichier>` → ressource
     * de DOSSIER (le fichier est le déclarant). Le reste (manifeste,
     * jars, assets, binaires hors famille) est ignoré.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les ÉTATS distincts du protocole de lecture (dossier, non-
     * res, entrée illisible, famille inconnue) ; SwallowedException —
     * une entrée illisible est ignorée (X4).
     */
    @Suppress("ReturnCount", "SwallowedException")
    private fun lireEntryAar(
        archive: ZipFile,
        entry: ZipEntry,
        aar: File,
    ) {
        if (entry.isDirectory) return
        val path = entry.name
        if (path.startsWith("res/values") && path.endsWith(".xml")) {
            val document =
                try {
                    ParseurXml().analyze(archive.getInputStream(entry).reader().readText())
                } catch (t: Throwable) {
                    return // entrée illisible : ignorée (X4)
                }
            for (resources in document.roots) {
                if (resources.name != "resources") continue
                for (child in resources.children) {
                    recordEntryLib(child, aar)
                }
            }
            return
        }
        if (!path.startsWith("res/")) return
        val famille = path.removePrefix("res/").substringBefore('/')
        val type = typeOfDirectory(famille) ?: return
        val name = path.substringAfterLast('/').substringBeforeLast('.')
        if (name.isNotEmpty()) recordLib(type, name, aar)
    }

    /**
     * Une entrée de values de BIBLIOTHÈQUE — fidélité aapt : le TAG
     * décide le type, `name` le nom ; un `<attr>` porté par un
     * `declare-styleable` est une ressource attr RÉELLE ; un `<item
     * type="…" name="…">` au niveau resources crée la ressource du type
     * nommé.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les branches
     * sont les FORMES distinctes du values Android (styleable, item
     * typé, entrée nommée) ; LoopWithTooManyJumpStatements — les gardes
     * du scan des attr de styleable sont des états DISTINCTS.
     */
    @Suppress("ReturnCount", "LoopWithTooManyJumpStatements")
    private fun recordEntryLib(
        child: XmlElement,
        aar: File,
    ) {
        when (child.name) {
            "declare-styleable" ->
                for (sub in child.children) {
                    if (sub.name != "attr") continue
                    val name = sub.attribute("name")?.value ?: continue
                    recordLib("attr", name, aar)
                }

            "item" -> {
                val name = child.attribute("name")?.value ?: return
                val type = child.attribute("type")?.value ?: return
                recordLib(type, name, aar)
            }

            else -> {
                val name = child.attribute("name")?.value ?: return
                val type = typeDEntry(child.name) ?: return
                recordLib(type, name, aar)
            }
        }
    }

    /** Enregistre une entrée de BIBLIOTHÈQUE (premier AAR trié gagne). */
    private fun recordLib(
        type: String,
        name: String,
        aar: File,
    ) {
        if (name.isEmpty()) return
        val perName = entriesLib.computeIfAbsent(type) { LinkedHashMap() }
        synchronized(perName) {
            perName.putIfAbsent(name, aar.path)
        }
    }

    /** Retire les entrées déclarées par un AAR DISPARU ou CHANGÉ — un
     *  type VIDÉ disparaît (l'index ne ment jamais : typesLib ne
     *  propose jamais un type sans ressource). */
    private fun removeAar(path: String) {
        for ((type, perName) in entriesLib) {
            synchronized(perName) {
                val iterator = perName.entries.iterator()
                while (iterator.hasNext()) {
                    if (iterator.next().value == path) iterator.remove()
                }
                if (perName.isEmpty()) entriesLib.remove(type, perName)
            }
        }
    }

    /** Purge les AAR DISPARUS de la passe (l'index ne ment jamais). */
    private fun purgerAar(live: Set<String>) {
        val disparus = fingerprintsAar.keys.filter { it !in live }
        for (path in disparus) {
            removeAar(path)
            doutesAar.remove(path)
        }
        fingerprintsAar.keys.retainAll(live)
    }

    /** Type de ressource d'une ENTRÉE de values (`string-array` → array).
     *  INTERNAL : partagé avec le renommage borné (S3) — la cible
     *  déclarante du curseur se qualifie par le MÊME mappage que
     *  l'indexation (une seule source de vérité des types d'entrée). */
    internal fun typeDEntry(tag: String): String? =
        when (tag) {
            "string-array", "integer-array" -> "array"
            "plurals" -> "plurals"
            "declare-styleable" -> null // les attrs vivent par <attr name>
            "item" -> null // vit sous style/plurals
            else -> if (tag in FAMILLES) tag else null
        }

    private companion object {
        /** Familles de ressources reconnues (convention aapt). */
        private val FAMILLES: Set<String> =
            setOf(
                "anim", "animator", "array", "attr", "bool", "color", "dimen",
                "drawable", "font", "fraction", "id", "integer", "interpolator",
                "layout", "menu", "mipmap", "plurals", "raw", "string",
                "style", "transition", "xml",
            )
    }
}
