package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind

/**
 * Les symboles de l'espace de travail (étage N8 — cahier fiche 056 :
 * `workspace/symbol`, lot S1-c) : recherche de types par PRÉFIXE sur les
 * sources du PROJET (les fichiers `.java` des racines déclarées à
 * l'initialisation — l'overlay des documents ouverts fait foi pour les
 * fichiers vivants, le disque pour les autres).
 *
 * **Contrats verrouillés par la fiche** :
 *  - requête VIDE → liste VIDE (convention I9 : jamais d'exception, la
 *    requête vide n'est pas une erreur, elle ne matche rien) ;
 *  - moteur NON PRÊT (aucune racine) → liste VIDE sans exception ;
 *  - l'entrée trouvée porte `containerName` = le PAQUET de déclaration,
 *    une URI en forme `Path.toUri()`, et une plage de début SUR LE NOM
 *    DÉCLARANT (fiche : « ligne 2, caractère 13 » pour « public class
 *    MaVue { » — jamais la déclaration entière) ;
 *  - `didChangeWatchedFiles` invalide le cache (la notification à liste
 *    VIDE force la reconstruction — le test S1-c s'en sert comme signal
 *    d'indexation après écriture des fichiers).
 *
 * Le balayage est LEXICAL (paquet + déclarations de types par jetons) :
 * la recherche de symboles ne requiert AUCUNE résolution de type — un
 * lecteur résilient par fichier suffit, et les fichiers non compilables
 * (syntaxe cassée) contribuent leurs types quand même. Le cache tient un
 * instantané par racine ; toute notification de fichiers surveillés le
 * RÉVOQUE intégralement (invalidation conservatrice : un balayage de
 * quelques dizaines de fichiers coûte quelques millisecondes, une
 * publication fausse coûterait la confiance).
 *
 * @param racines les racines sources du projet (vides = moteur non prêt).
 */
public class SymbolsSpace(
    private val roots: () -> List<Path>,
    /** L'annuaire du classpath (CHANTIER B — 14/11/2026) : quand le
     *  contexte défaut porte des bibliothèques, les types du CLASSPATH
     *  rejoignent la recherche (miroir du « Go to Class » IntelliJ qui
     *  traverse projet ET bibliothèques). Null = sources seules
     *  (comportement historique inchangé). */
    private val registryClasspath: (() -> jo.codeide.lsp.java.classpath.RegistryClasspath?)? = null,
) {

    /** Un type déclaré, extrait lexicalement d'un fichier source. */
    private data class TypeDeclare(
        val name: String,
        val kind: SymbolKind,
        val pkg: String?,
        val file: Path,
        val offsetName: Int,
    )

    /** Le cache d'index (null = à reconstruire). */
    @Volatile
    private var cache: List<TypeDeclare>? = null

    /**
     * Révoque le cache (didChangeWatchedFiles — fiche 056 : les
     * événements de fichiers « invalident le cache sans erreur » ; la
     * liste VIDE force la reconstruction).
     */
    public fun invalidate() {
        cache = null
    }

    /**
     * Récherche les types du projet par nom simple — P1 (15/11/2026) :
     * PRÉFIXE ou CAMEL-HUMPS. « MaVue » matche `MaVueActivite` par
     * préfixe ; « MVA » (les initiales des bosses) matche
     * `MaVueActivite` par camel-humps — le « Go to Class » d'IntelliJ
     * accepte les deux depuis toujours.
     *
     * @param requete la requête (vide → liste VIDE, convention I9 ;
     *   insensible à la casse). Un caractère non lettre/chiffre NE
     *   matche JAMAIS (la requête est prise au sérieux, pas nettoyée).
     * @param limite le plafond de réponses (garde-fou mémoire).
     * @return les symboles trouvés, par préfixe d'abord (l'ordre le plus
     *   prévisible pour un humain), puis camel-humps ORDONNÉS par
     *   pertinence (P7 : le nom le plus court d'abord — « AM » veut
     *   ActionMode avant ActivityManager ; miroir du rangement
     *   IntelliJ), jamais null, jamais d'exception.
     */
    public fun search(request: String, limit: Int = 200): List<SymbolInformation> {
        if (request.isEmpty()) return emptyList()
        val index = cache ?: scan().also { cache = it }
        val results = ArrayList<TypeDeclare>(limit.coerceAtMost(64))
        // 1. Le préfixe (ordre du balayage — stable).
        for (type in index) {
            if (results.size >= limit) break
            if (type.name.lowercase().startsWith(request.lowercase())) results.add(type)
        }
        // 2. Camel-humps pour le RESTE de la limite, ORDONNÉS par
        //    pertinence (P7) : le plus court d'abord — l'ordre du balayage
        //    est un artefact du système de fichiers, pas un choix.
        if (results.size < limit && request.length > 1) {
            val vus = results.toHashSet()
            index.asSequence()
                .filter { it !in vus && matchesHumps(it.name, request) }
                .sortedWith(compareBy({ it.name.length }, { it.name }))
                .take(limit - results.size)
                .forEach(results::add)
        }
        return results.map(::informationOf)
    }

    /** Le [SymbolInformation] LSP d'un type déclaré. */
    private fun informationOf(type: TypeDeclare): SymbolInformation {
        val text = lireWithoutFailure(type.file) ?: ""
        val map = LspConverter.map(text)
        val position = map.position(type.offsetName)
        val range = org.eclipse.lsp4j.Range(position, org.eclipse.lsp4j.Position(position.line, position.character + type.name.length))
        val symbol = SymbolInformation()
        symbol.name = type.name
        symbol.kind = type.kind
        symbol.location = Location(type.file.toUri().toString(), range)
        symbol.containerName = type.pkg ?: ""
        return symbol
    }

    /**
     * Le balayage des racines : chaque fichier `.java` est lu et analysé
     * lexicalement — paquet (`package x.y.z ;` en tête) puis déclarations
     * de types de PREMIER niveau (`class|interface|enum|record|@interface
     * Nom`). Les fichiers illisibles ou imparsables sont ignorés sans
     * bruit (l'honnêteté paie mieux que l'invention).
     *
     * @return l'index des types déclarés.
     */
    private fun scan(): List<TypeDeclare> {
        val types = ArrayList<TypeDeclare>()
        for (root in roots()) {
            val files = runCatching {
                Files.walk(root).use { stream ->
                    stream.filter { p -> p.toString().endsWith(".java") && Files.isRegularFile(p) }
                        .filter { p -> p.fileName?.toString()?.firstOrNull() != '.' }
                        .toList()
                }
            }.getOrDefault(emptyList())
            for (file in files) {
                extractTypes(file, types)
            }
        }
        return types
    }

    /**
     * Extrait les types déclarés d'un fichier (lexical, résilient).
     */
    private fun extractTypes(file: Path, output: MutableList<TypeDeclare>) {
        val text = lireWithoutFailure(file) ?: return
        val pkg = pkgOf(text)

        // Balayage des déclarations de types de premier niveau : le lecteur
        // suit les accolades pour ne pas entrer dans les corps ; les
        // chaînes et commentaires sont sautés (le même contrat que le
        // pliage N7 — jamais de type né d'une accolade de chaîne).
        var index = 0
        var depth = 0
        val n = text.length
        while (index < n) {
            val c = text[index]
            when {
                c == '/' && index + 1 < n && text[index + 1] == '/' -> {
                    val end = text.indexOf('\n', index)
                    index = if (end < 0) n else end + 1
                }
                c == '/' && index + 1 < n && text[index + 1] == '*' -> {
                    val end = text.indexOf("*/", index + 2)
                    index = if (end < 0) n else end + 2
                }
                c == '"' -> {
                    index = sauterChain(text, index)
                }
                c == '\'' -> {
                    index = sauterCaractere(text, index)
                }
                c == '{' -> {
                    depth++
                    index++
                }
                c == '}' -> {
                    depth = maxOf(0, depth - 1)
                    index++
                }
                c.isJavaIdentifierStart() && depth == 0 -> {
                    var j = index + 1
                    while (j < n && text[j].isJavaIdentifierPart()) j++
                    val word = text.substring(index, j)
                    if (word in WORDS_TYPES) {
                        // Le nom suit (blancs/annotations intercalés admis).
                        val name = nameAfter(text, j)
                        if (name != null) {
                            output.add(
                                TypeDeclare(
                                    name = name.first,
                                    kind = kindOfWord(word),
                                    pkg = pkg,
                                    file = file,
                                    offsetName = name.start,
                                ),
                            )
                        }
                        index = name?.end ?: j
                    } else {
                        index = j
                    }
                }
                else -> index++
            }
        }
    }

    /** Le paquet déclaré (`package com.ex ;` en tête), ou null. */
    private fun pkgOf(text: String): String? {
        val pattern = Regex("""(?m)^\s*package\s+([A-Za-z_][A-Za-z0-9_.]*)\s*;""")
        return pattern.find(text)?.groupValues?.get(1)
    }

    /** Saute une chaîne littérale (renvoie l'indice APRÈS la clôture). */
    private fun sauterChain(text: String, start: Int): Int {
        var i = start + 1
        while (i < text.length) {
            if (text[i] == '\\') {
                i += 2
            } else if (text[i] == '"') {
                return i + 1
            } else {
                i++
            }
        }
        return i
    }

    /** Saute un littéral de caractère. */
    private fun sauterCaractere(text: String, start: Int): Int {
        var i = start + 1
        while (i < text.length) {
            if (text[i] == '\\') {
                i += 2
            } else if (text[i] == '\'') {
                return i + 1
            } else {
                i++
            }
        }
        return i
    }

    /** Le nom déclarant trouvé après un mot-clé de type (annotations admises avant). */
    private fun nameAfter(text: String, after: Int): NameFound? {
        var i = after
        // Les annotations peuvent précéder le nom : `record @Deprecated Foo(...)`.
        while (i < text.length) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i < text.length && text[i] == '@') {
                var j = i + 1
                while (j < text.length && text[j].isJavaIdentifierPart()) j++
                // Arguments d'annotation éventuels.
                i = j
                while (i < text.length && text[i].isWhitespace()) i++
                if (i < text.length && text[i] == '(') {
                    var depth = 0
                    do {
                        if (text[i] == '(') depth++
                        if (text[i] == ')') depth--
                        i++
                    } while (i < text.length && depth > 0)
                }
            } else {
                break
            }
        }
        if (i >= text.length || !text[i].isJavaIdentifierStart()) return null
        var j = i + 1
        while (j < text.length && text[j].isJavaIdentifierPart()) j++
        return NameFound(text.substring(i, j), i, j)
    }

    /** Un nom déclarant trouvé dans le texte (avec ses bornes). */
    private data class NameFound(
        val first: String,
        val start: Int,
        val end: Int,
    )

    /** Le genre LSP du mot-clé déclarant (une annotation déclarante passe
     *  par « interface » — le « @ » est ignoré par le lecteur). */
    private fun kindOfWord(word: String): SymbolKind = when (word) {
        "interface" -> SymbolKind.Interface
        "enum" -> SymbolKind.Enum
        "record" -> SymbolKind.Struct
        else -> SymbolKind.Class
    }

    /** Lecture d'un fichier sans jamais lever (fichier absent/vérolé → null). */
    private fun lireWithoutFailure(file: Path): String? = runCatching {
        Files.readString(file)
    }.getOrNull()

    // ----------------------------------------------------------------- //
    // CHANTIER B (14/11/2026) — les bibliothèques du classpath rejoignent //
    // la recherche (« Go to Class » complet, miroir IntelliJ).            //
    // ----------------------------------------------------------------- //

    /**
     * Recherche les types des BIBLIOTHÈQUES du classpath par préfixe de
     * nom simple (chantier B) : l'annuaire du contexte défaut (jars +
     * image jrt) est interrogé, chaque entrée devient un
     * [org.eclipse.lsp4j.WorkspaceSymbol] non résolu — la `location`
     * n'est PAS calculée à la liste (coût) : elle voyage sous forme
     * `jdt://decompiled/<fqcn>` dans le champ data, matérialisée par
     * `workspaceSymbol/resolve` quand l'utilisateur CHOISIT l'entrée
     * (contrat LSP 3.17 : « servers should postpone computing location
     * to the resolve request »).
     *
     * @param requete la requête (vide → liste VIDE, I9 ; insensible à
     *   la casse) — PRÉFIXE ou CAMEL-HUMPS (P1 : « RAF » matche
     *   RunnableActivityFactory).
     * @param limite le plafond de réponses.
     * @return les symboles bibliothèque non résolus (jamais null).
     */
    public fun searchLibraries(
        request: String,
        limit: Int = 50,
    ): List<org.eclipse.lsp4j.WorkspaceSymbol> {
        if (request.isEmpty()) return emptyList()
        val registry = registryClasspath?.invoke() ?: return emptyList()
        val prefix = request.lowercase()
        val entries = ArrayList<jo.codeide.lsp.java.classpath.EntryType>(limit.coerceAtMost(64))
        // 1. Le préfixe (voie indexée — la moins chère).
        runCatching { registry.typesPerPrefix(request, limit) }
            .getOrDefault(emptyList())
            .filterTo(entries) { it.nameSimple.lowercase().startsWith(prefix) }
        // 2. Camel-humps pour le reste (P1), ORDONNÉS par pertinence
        //    (P7 : le plus court d'abord, miroir des sources) : parcours
        //    borné de l'index, tri, puis dédoublonnage.
        if (entries.size < limit && request.length > 1) {
            val vus = entries.mapTo(HashSet()) { it.fqcn }
            runCatching {
                registry.typesPerPredicate(
                    { name -> matchesHumps(name, request) },
                    CAP_HUMPS_LIBRARIES,
                )
            }.getOrDefault(emptyList())
                .filter { it.fqcn !in vus }
                .sortedWith(compareBy({ it.nameSimple.length }, { it.nameSimple }))
                .take(limit - entries.size)
                .forEach { entries.add(it); vus.add(it.fqcn) }
        }
        return entries.map(::symbolLibrary)
    }

    /**
     * Le [org.eclipse.lsp4j.WorkspaceSymbol] non résolu d'une entrée du
     * classpath : nom simple, kind dérivé du genre binaire, containerName
     * = le paquet, et le FQCN sous `data` — la cible du resolve.
     */
    private fun symbolLibrary(entry: jo.codeide.lsp.java.classpath.EntryType): org.eclipse.lsp4j.WorkspaceSymbol {
        val registry = registryClasspath?.invoke()
        val kind = runCatching { registry?.kindOf(entry.fqcn) }.getOrNull()
        val symbol = org.eclipse.lsp4j.WorkspaceSymbol()
        symbol.name = entry.nameSimple
        symbol.kind = when (kind) {
            jo.codeide.lsp.java.classpath.KindType.INTERFACE -> SymbolKind.Interface
            jo.codeide.lsp.java.classpath.KindType.ENUM -> SymbolKind.Enum
            jo.codeide.lsp.java.classpath.KindType.ANNOTATION -> SymbolKind.Interface
            else -> SymbolKind.Class
        }
        symbol.containerName = entry.fqcn.substringBeforeLast('.', "")
        // La payload du resolve : FQCN + URI decompiled — jamais une
        // location calculée à la liste.
        symbol.data = com.google.gson.JsonObject().apply {
            addProperty("fqcn", entry.fqcn)
        }
        return symbol
    }

    /**
     * La résolution d'un symbole bibliothèque (chantier B —
     * `workspaceSymbol/resolve`) : la location est matérialisée ICI, à
     * la demande — l'URI `jdt://decompiled/<fqcn>` du type, plage
     * VIDE (le client appelle ensuite l'extension `decompiledSource`
     * DÉJÀ LIVRÉE pour le contenu — miroir exact de la définition
     * binaire de la fiche 049).
     *
     * @param symbole le symbole non résolu rendu par [rechercherBibliotheques].
     * @return le symbole résolu (location posée), ou null (payload
     *   inconnue — jamais d'invention).
     */
    public fun resolveLibrary(symbol: org.eclipse.lsp4j.WorkspaceSymbol): org.eclipse.lsp4j.WorkspaceSymbol? {
        val data = symbol.data as? com.google.gson.JsonObject ?: return null
        val fqcn = data.get("fqcn")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        symbol.location = org.eclipse.lsp4j.jsonrpc.messages.Either.forLeft(
            org.eclipse.lsp4j.Location(
                "jdt://decompiled/${fqcn.replace('.', '/')}",
                org.eclipse.lsp4j.Range(org.eclipse.lsp4j.Position(0, 0), org.eclipse.lsp4j.Position(0, 0)),
            ),
        )
        return symbol
    }

    // ----------------------------------------------------------------- //
    // P1 (15/11/2026) — camel-humps : « MVA » matche MaVueActivite.      //
    // ----------------------------------------------------------------- //

    /**
     * Le matching camel-humps (P1) : la requête matche le nom si CHAQUE
     * caractère de la requête consomme, DANS L'ORDRE, un caractère du
     * nom qui débute un SEGMENT (une « bosse » : une majuscule, ou un
     * caractère suivant `_`/`$`, ou la première lettre). Une requête
     * d'un seul caractère ne matche QUE par préfixe (l'appelant ne
     * demande les humps que pour 2+ caractères : une seule lettre
     * matcherait trop de monde par initiale).
     *
     * Exemples : « MVA » → MaVueActivite (M|aVue|A… : M début, V bosse,
     * A bosse) ; « mL » → maListe ; « RAF » → RunnableActivityFactory.
     * Insensible à la casse ; les segments se terminent aussi sur un
     * CHIFFRE (« V2C » → Vue2Controleur : V, 2, C consommables).
     */
    private fun matchesHumps(name: String, request: String): Boolean {
        var iName = 0
        for (caractere in request) {
            val target = caractere.lowercaseChar()
            var consumed = false
            while (iName < name.length) {
                val current = name[iName]
                iName++
                if (current.lowercaseChar() == target && isStartSegment(name, iName - 1)) {
                    consumed = true
                    break
                }
            }
            if (!consumed) return false
        }
        return true
    }

    /** Le caractère à [indice] débute-t-il une bosse (segment) du nom ? */
    private fun isStartSegment(name: String, index: Int): Boolean {
        if (index == 0) return true
        val previous = name[index - 1]
        return previous == '_' || previous == '$' ||
            (previous.isLowerCase() && name[index].isUpperCase()) ||
            (previous.isDigit() && !name[index].isDigit())
    }

    private companion object {
        /** Les mots-clés déclarants de types de premier niveau. */
        private val WORDS_TYPES: Set<String> = setOf("class", "interface", "enum", "record")

        /** Le plafond d'entrees parcourues pour les humps bibliothèque
         *  (P1 — l'index complet peut compter des dizaines de milliers
         *  d'entrees ; le filtre fine boucle dessus, le plafond borne). */
        private const val CAP_HUMPS_LIBRARIES = 5000
    }
}
