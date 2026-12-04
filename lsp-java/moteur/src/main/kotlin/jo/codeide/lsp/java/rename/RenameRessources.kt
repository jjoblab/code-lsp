package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.androidproject.ReaderXmlTolerant
import jo.codeide.lsp.java.androidproject.RepositoryRessources
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.QualifiedNameReference
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * RENOMMAGE DE RESSOURCE (vague V-D TRANCHE 3 — écart G-028 : « pas de
 * rename de ressource (propagation code + XML) ») : `R.<type>.<nom>` au
 * caret renomme la ressource PARTOUT —
 *
 *  - dans le CODE Java : chaque référence `R.<type>.<nom>` (par BINDINGS —
 *    le champ light de la classe `ns.R$<type>`, candidats de l'index de
 *    mots, homonymes d'un autre type R jamais retouchés) ;
 *  - dans les XML du module : la DÉCLARATION (`name="<nom>"` des values,
 *    `<item type="…">`), les RÉFÉRENCES `@<type>/<nom>`, `@+<type>/<nom>`
 *    (déclaration-inline des ids), `?<type>/<nom>` (attributs de thème) et
 *    les expressions `R.<type>.<nom>` du data binding (balayage TEXTE des
 *    valeurs d'attributs — le nom y vit littéralement).
 *
 * **Refus honnêtes (R1)** :
 *  - les ressources FICHIER (`layout`, `drawable`, `raw`…) : le nom VIT
 *    dans le nom du fichier — le renommage de fichier appartient au
 *    client (LSP `RenameFile`), pas au moteur de renommage Java ;
 *  - les champs de `declare-styleable` (`R.styleable.X_a`) : l'attribut
 *    appartient à la structure du styleable, sa restructuration suit ;
 *  - les ressources d'un autre paquet (`android.R.…`) : hors module.
 *
 * Les collisions (identifiant invalide, nom déjà pris du même type) se
 * servent par [conflits] (ADR 0014 : le moteur signale, le client décide).
 *
 * @param racines les racines sources du module.
 * @param indexMots l'index de mots des sources (candidats Java).
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param referentiel le référentiel de ressources (V-B — source de vérité).
 * @param namespace le namespace du module (`ns.R$<type>`).
 * @param dossiersRes les dossiers `res/` (balayage XML complet).
 */
public class RenameRessources(
    private val roots: List<Path>,
    private val indexWords: jo.codeide.lsp.java.navigation.IndexWordsSources,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val repository: RepositoryRessources,
    private val namespace: String,
    private val directoriesRes: List<Path>,
) {

    /**
     * La cible de renommage de ressource au caret : le type R, le nom, le
     * jeton et le motif de refus honnête le cas échéant.
     *
     * @property type le type R (`string`, `id`, `layout`…).
     * @property nom le nom de la ressource.
     * @property jeton la plage du JETON `nom` dans la source Java.
     * @property refus null = renommable ; « fichier » (ressource-fichier —
     *   le nom vit dans le nom du fichier) ; « styleable » (champ X_a) ;
     *   « inconnu » (le référentiel ne connaît pas la ressource).
     */
    public data class TargetRessource(
        public val type: String,
        public val name: String,
        public val token: TextRange,
        public val refusal: String?,
    )

    // ------------------------------------------------------------------ //
    // Cible au caret
    // ------------------------------------------------------------------ //

    /**
     * La ressource au caret (un champ de classe light `R$<type>` — la
     * référence la plus profonde couvrant l'offset, par bindings).
     *
     * @param chemin le chemin logique du document Java.
     * @param source la source Java complète (tampon ouvert).
     * @param offset le caret (sur le segment `<nom>` de `R.<type>.<nom>`).
     * @return la cible, ou null (caret hors référence de ressource).
     */
    public fun target(path: String, source: String, offset: Int): TargetRessource? {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return null
        val collector = CollectorTargetRessource(source, offset, namespace)
        ReadAst.traverseResilient(tree, collector)
        val (type, name, token) = collector.target ?: return null
        val refusal = when {
            type == "styleable" -> "styleable"
            repository.ressource(type, name) == null -> "inconnu"
            isRessourceFile(type, name) -> "fichier"
            else -> null
        }
        return TargetRessource(type, name, token, refusal)
    }

    // ------------------------------------------------------------------ //
    // Éditions
    // ------------------------------------------------------------------ //

    /**
     * Les éditions du renommage de ressource, par fichier (Java et XML) :
     * chaque occurrence du nom (code et XML) remplacée par le nouveau.
     *
     * @param chemin le chemin logique du document Java interrogé.
     * @param source la source Java complète (tampon ouvert — overlay).
     * @param offset le caret (sur le nom de la ressource).
     * @param nouveauNom le nouveau nom de la ressource.
     * @return les éditions par fichier DISQUE (vide si refus/inconnu).
     */
    public fun edits(
        path: String,
        source: String,
        offset: Int,
        newName: String,
    ): Map<String, List<EditText>> {
        val target = target(path, source, offset)
        if (target == null || target.refusal != null || newName == target.name) return emptyMap()
        val result = LinkedHashMap<String, MutableList<EditText>>()

        // Le CODE Java : document courant (overlay) puis candidats de
        // l'index (texte disque).
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyMap()
        val pathCurrent = fileCurrent(path)?.toString() ?: path
        run {
            val collector = CollectorOccurrencesR(source, namespace, target.type, target.name)
            ReadAst.traverseResilient(tree, collector)
            for (range in collector.ranges) {
                result.getOrPut(pathCurrent) { mutableListOf() }
                    .add(EditText(range.startOffset, range.endOffset - range.startOffset, newName))
            }
        }
        val diskCurrent = fileCurrent(path)
        accumuler(result, propagerJavaDisk(target, newName, diskCurrent))

        // Les XML du module : déclarations, références @type/, @+type/,
        // ?type/ et expressions R.type.nom (data binding).
        accumuler(result, propagerXml(target, newName, null, null))
        val sorted = LinkedHashMap<String, List<EditText>>()
        for ((file, list) in result) sorted[file] = list.sortedBy { it.offset }
        return sorted
    }

    /**
     * La ressource au caret DANS UN DOCUMENT XML (complément de catalogue
     * — ADR 0032, « rename depuis un XML ») : la DÉCLARATION
     * (`name="&lt;nom&gt;"` d’un élément typé des values) ou le SEGMENT
     * `&lt;nom&gt;` d’une RÉFÉRENCE (`@&lt;type&gt;/&lt;nom&gt;`,
     * `@+&lt;type&gt;/&lt;nom&gt;`, `?&lt;type&gt;/&lt;nom&gt;`, expression
     * `R.&lt;type&gt;.&lt;nom&gt;` du data binding) — les MÊMES refus honnêtes
     * que le renommage depuis le code Java.
     *
     * @param fichier le fichier XML DU MODULE (path disque).
     * @param texte le texte XML complet (tampon OUVERT — fait foi).
     * @param offset le caret.
     * @return la cible, ou null (caret hors ressource / fichier hors
     *   dossiers res du module).
     */
    public fun targetXml(file: Path, text: String, offset: Int): TargetRessource? {
        if (!directoriesRes.any { directory -> file.startsWith(directory) }) return null
        val found = ressourceAuCaretXml(file, text, offset) ?: return null
        val refusal = when {
            found.type == "styleable" -> "styleable"
            repository.ressource(found.type, found.name) == null -> "inconnu"
            isRessourceFile(found.type, found.name) -> "fichier"
            else -> null
        }
        return TargetRessource(found.type, found.name, found.token, refusal)
    }

    /** Une ressource localisée dans un document XML (interne). */
    private data class RessourceXml(
        val type: String,
        val name: String,
        val token: TextRange,
    )

    /** La ressource couvrant le caret dans UN fichier XML (déclaration ou référence). */
    private fun ressourceAuCaretXml(file: Path, text: String, offset: Int): RessourceXml? {
        val directoryParent = file.parent ?: return null
        val typeDirectory = directoryParent.fileName.toString().substringBefore('-')
        val isValues = typeDirectory == "values"
        val reader = ReaderXmlTolerant(text)
        while (true) {
            val event = reader.following() ?: break
            if (event !is ReaderXmlTolerant.EventXml.Start) continue

            // La DÉCLARATION : le caret porte la VALEUR de name="…" d’un
            // élément typé des values.
            if (isValues) {
                val typeDeclare = typeDeclareOf(event.name, event.attributes)
                if (typeDeclare != null) {
                    val name = event.attributes["name"]
                    val position = event.positionsValues["name"]
                    if (name != null && position != null && name.isNotEmpty() &&
                        offset >= position && offset < position + name.length &&
                        position + name.length <= text.length
                    ) {
                        return RessourceXml(typeDeclare, name, TextRange(position, position + name.length))
                    }
                }
            }

            // Les RÉFÉRENCEs dans chaque valeur d’attribut : le segment
            // `&lt;nom&gt;` couvrant le caret.
            for ((key, position) in event.positionsValues) {
                if (key == "xmlns") continue
                val end = endValueBrute(text, position) ?: continue
                if (end <= position) continue
                for (reference in referencesInValue(text, position, end)) {
                    if (offset >= reference.range.startOffset && offset <= reference.range.endOffset) {
                        return RessourceXml(reference.type, reference.name, reference.range)
                    }
                }
            }
        }
        return null
    }

    /**
     * Les éditions du renommage de ressource DEPUIS UN DOCUMENT XML
     * (complément de catalogue — ADR 0032) : la MÊME propagation que
     * depuis le code Java (code Java par bindings + XML du module), le
     * document XML COURANT servi depuis son TAMPON OUVERT (fait foi —
     * les autres fichiers depuis le disque).
     *
     * @param fichier le fichier XML du module (path disque).
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset le caret (sur le nom de la ressource).
     * @param nouveauNom le nouveau nom.
     * @return les éditions par fichier DISQUE (vide si refus/inconnu).
     */
    public fun editsXml(
        file: Path,
        text: String,
        offset: Int,
        newName: String,
    ): Map<String, List<EditText>> {
        val target = targetXml(file, text, offset)
        if (target == null || target.refusal != null || newName == target.name) return emptyMap()
        val result = LinkedHashMap<String, MutableList<EditText>>()
        accumuler(result, propagerJavaDisk(target, newName, null))
        accumuler(result, propagerXml(target, newName, file, text))
        val sorted = LinkedHashMap<String, List<EditText>>()
        for ((path, list) in result) sorted[path] = list.sortedBy { it.offset }
        return sorted
    }

    /**
     * Les COLLISIONS typées du renommage DEPUIS UN DOCUMENT XML (le
     * référentiel reste la source de vérité).
     *
     * @param fichier le fichier XML du module.
     * @param texte le texte XML complet (tampon ouvert).
     * @param offset le caret.
     * @param nouveauNom le nouveau nom proposé.
     * @return les collisions (vide = renommage sûr).
     */
    public fun conflictsXml(
        file: Path,
        text: String,
        offset: Int,
        newName: String,
    ): List<ConflictRename> {
        val target = targetXml(file, text, offset) ?: return emptyList()
        if (target.refusal != null) return emptyList() // le refus n’est pas une collision
        return conflictsOfTarget(target, newName)
    }

    /** Les collisions typées d’une cible de ressource (commun Java/XML). */
    private fun conflictsOfTarget(target: TargetRessource, newName: String): List<ConflictRename> {
        val collisions = ArrayList<ConflictRename>()
        if (!isIdentifiantValid(newName)) {
            collisions.add(
                ConflictRename(
                    KindConflict.IDENTIFIANT_INVALID,
                    "« $newName » n’est pas un identifiant Java valide (un nom de ressource devient un champ R).",
                ),
            )
        }
        if (newName != target.name && repository.ressource(target.type, newName) != null) {
            collisions.add(
                ConflictRename(
                    KindConflict.NAME_PRIS,
                    "Une ressource ${target.type} porte déjà le nom « $newName ».",
                ),
            )
        }
        return collisions
    }

    /** La propagation COMMUNE — le CODE JAVA disque (candidats de l'index de mots, l'exclu déjà servi en overlay). */
    private fun propagerJavaDisk(
        target: TargetRessource,
        newName: String,
        exclu: Path?,
    ): Map<String, List<EditText>> {
        val result = LinkedHashMap<String, MutableList<EditText>>()
        for (file in indexWords.filesFor(target.name)) {
            if (exclu != null && file == exclu) continue // déjà servi (overlay)
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
            val collector = CollectorOccurrencesR(text, namespace, target.type, target.name)
            ReadAst.traverseResilient(treeFile, collector)
            for (range in collector.ranges) {
                result.getOrPut(file.toString()) { mutableListOf() }
                    .add(EditText(range.startOffset, range.endOffset - range.startOffset, newName))
            }
        }
        return result
    }

    /** La propagation COMMUNE — les XML du module (le document courant en tampon ouvert, fait foi). */
    private fun propagerXml(
        target: TargetRessource,
        newName: String,
        pathXmlCurrent: Path?,
        textXmlCurrent: String?,
    ): Map<String, List<EditText>> {
        val result = LinkedHashMap<String, MutableList<EditText>>()
        for (file in filesXml()) {
            val isCurrent = pathXmlCurrent != null && file == pathXmlCurrent
            val text = if (isCurrent && textXmlCurrent != null) {
                textXmlCurrent
            } else {
                try {
                    file.readText()
                } catch (_: Exception) {
                    continue
                }
            }
            for (range in occurrencesXml(file, text, target.type, target.name)) {
                result.getOrPut(file.toString()) { mutableListOf() }
                    .add(EditText(range.startOffset, range.endOffset - range.startOffset, newName))
            }
        }
        return result
    }

    /** Accumule une map d'éditions dans une autre (éditions par fichier concaténées). */
    private fun accumuler(target: LinkedHashMap<String, MutableList<EditText>>, source: Map<String, List<EditText>>) {
        for ((path, list) in source) {
            target.getOrPut(path) { mutableListOf() }.addAll(list)
        }
    }

    // ------------------------------------------------------------------ //
    // Conflits
    // ------------------------------------------------------------------ //

    /**
     * Les COLLISIONS typées du renommage de ressource proposé :
     * identifiant invalide (le nom devient un champ Java), nom déjà pris
     * du MÊME type (le référentiel est la source de vérité).
     *
     * @param chemin le chemin logique du document Java.
     * @param source la source Java complète.
     * @param offset le caret.
     * @param nouveauNom le nouveau nom proposé.
     * @return les collisions (vide = renommage sûr).
     */
    public fun conflicts(
        path: String,
        source: String,
        offset: Int,
        newName: String,
    ): List<ConflictRename> {
        val target = target(path, source, offset) ?: return emptyList()
        if (target.refusal != null) return emptyList() // le refus n'est pas une collision
        return conflictsOfTarget(target, newName)
    }

    // ------------------------------------------------------------------ //
    // Outils
    // ------------------------------------------------------------------ //

    /** Vrai ssi le type R désigne une ressource FICHIER (le nom vit dans le nom de fichier). */
    private fun isRessourceFile(type: String, name: String): Boolean {
        // Les ids et attrs vivent DANS les XML (`@+id/…`, `<attr>`) — jamais
        // un fichier ; les types values non plus (dossier `values*`).
        if (type == "id" || type == "attr" || type in TYPES_VALUES) return false
        val ressource = repository.ressource(type, name) ?: return true
        val directory = ressource.filePrincipal.parent?.fileName?.toString() ?: return true
        return !directory.startsWith("values")
    }

    /** Les types R de VALEUR (déclarés dans un XML values, pas dans un nom de fichier). */
    private companion object {
        private val TYPES_VALUES: Set<String> = setOf(
            "string", "color", "dimen", "bool", "integer", "array", "plurals", "fraction", "style",
        )
        private val WORDS_KEYS: Set<String> = setOf(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "true", "false", "null",
        )
    }

    /** Vrai ssi le nom est un identifiant Java valide (mot-clé exclu). */
    private fun isIdentifiantValid(name: String): Boolean =
        name.isNotEmpty() && name[0].isJavaIdentifierStart() && name.all { it.isJavaIdentifierPart() } && name !in WORDS_KEYS

    /** Le fichier disque d'un chemin logique (null si purement en mémoire). */
    private fun fileCurrent(path: String): Path? {
        runCatching {
            val direct = Path.of(path)
            if (Files.isRegularFile(direct)) return direct
        }
        for (root in roots) {
            val candidate = root.resolve(path)
            if (Files.isRegularFile(candidate)) return candidate
        }
        return null
    }

    /** Tous les XML des dossiers res/ (triés). */
    private fun filesXml(): List<Path> {
        val files = ArrayList<Path>()
        for (directory in directoriesRes) {
            if (!Files.isDirectory(directory)) continue
            try {
                Files.walk(directory).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".xml") }
                        .forEach { files.add(it) }
                }
            } catch (_: Exception) {
                // Dossier illisible : écarté (tolérance).
            }
        }
        return files.sorted()
    }

    /**
     * Les occurrences du nom dans UN fichier XML : la DÉCLARATION
     * (`name="<nom>"` des values, `<item type>`), les RÉFÉRENCES
     * `@<type>/<nom>`, `@+<type>/<nom>`, `?<type>/<nom>` et les
     * expressions `R.<type>.<nom>` du data binding — sur le texte BRUT
     * des valeurs (les entités décodées décaleraient les plages).
     */
    private fun occurrencesXml(file: Path, text: String, type: String, name: String): List<TextRange> {
        val ranges = ArrayList<TextRange>()
        val directoryParent = file.parent ?: return ranges
        val typeDirectory = directoryParent.fileName.toString().substringBefore('-')
        val isValues = typeDirectory == "values"
        val reader = ReaderXmlTolerant(text)
        while (true) {
            val event = reader.following() ?: break
            if (event !is ReaderXmlTolerant.EventXml.Start) continue

            // La DÉCLARATION : l'élément typé des values porte name="<nom>".
            if (isValues) {
                val typeDeclare = typeDeclareOf(event.name, event.attributes)
                if (typeDeclare == type && event.attributes["name"] == name) {
                    val position = event.positionsValues["name"]
                    if (position != null && position + name.length <= text.length) {
                        ranges.add(TextRange(position, position + name.length))
                    }
                }
            }

            // Les RÉFÉRENCES dans chaque valeur d'attribut (texte brut —
            // de l'ouverture à la fermeture du guillemet, miroir du lecteur).
            for ((key, position) in event.positionsValues) {
                if (key == "xmlns") continue
                val end = endValueBrute(text, position) ?: continue
                if (end <= position) continue
                ranges.addAll(occurrencesInValue(text, position, end, type, name))
            }
        }
        return ranges.sortedBy { it.startOffset }
    }

    /**
     * Le type R DÉCLARÉ par un élément des values (`<string>` → `string`,
     * `<item type="id">` → `id`…) — null si l'élément ne déclare pas
     * une ressource values (commun au balayage et au caret XML).
     */
    private fun typeDeclareOf(nameElement: String, attributes: Map<String, String>): String? = when (nameElement) {
        "string-array", "integer-array" -> "array"
        "string", "color", "dimen", "bool", "integer", "array", "plurals", "fraction", "style" -> nameElement
        "item" -> if (attributes["type"] in setOf("id", "string", "color", "dimen", "bool", "integer")) {
            attributes["type"]
        } else {
            null
        }
        else -> null
    }

    /** La fin (exclusive) de la valeur BRUTE ouverte en [position] (le guillemet fermant — miroir du lecteur). */
    private fun endValueBrute(text: String, position: Int): Int? {
        val quote = text.getOrNull(position - 1) ?: return null
        if (quote != '"' && quote != '\'') return null
        val end = text.indexOf(quote, position)
        return if (end < 0) null else end
    }

    /**
     * Une référence de ressource localisée dans une valeur BRUTE (interne).
     *
     * @property plage la plage du SEGMENT `<nom>` (offsets absolus).
     * @property type le type R lu (`string`, `id`…).
     * @property nom le nom lu.
     */
    private data class ReferenceValue(
        val range: TextRange,
        val type: String,
        val name: String,
    )

    /**
     * Les occurrences du nom dans la valeur BRUTE [debut, fin) : les
     * références `@+?(pkg:)?type/nom`, `?type/nom` (thème) et les
     * expressions `R.type.nom` (data binding). Le paquet explicite doit
     * être CELUI du module (`@ns:string/foo`) ; sans paquet, le module.
     */
    private fun occurrencesInValue(
        text: String,
        start: Int,
        end: Int,
        type: String,
        name: String,
    ): List<TextRange> = referencesInValue(text, start, end)
        .filter { it.type == type && it.name == name }
        .map { it.range }

    /**
     * TOUTES les références de la valeur BRUTE [debut, fin) — le scan
     * GÉNÉRAL (le caret XML s'y localise, le renommage y filtre) :
     * références `@+?(pkg:)?type/nom`, `?type/nom` (thème) et expressions
     * `R.type.nom` (data binding).
     */
    private fun referencesInValue(text: String, start: Int, end: Int): List<ReferenceValue> {
        val references = ArrayList<ReferenceValue>()
        var i = start
        while (i < end) {
            val c = text[i]
            if (c == '@' || c == '?') {
                var j = i + 1
                if (c == '@' && text.getOrNull(j) == '+') j++
                // Le PAQUET explicite se termine par ':' AVANT le '/' du
                // type (`@ns:string/foo`) ; un '/' d'abord (`@string/foo`)
                // signifie SANS paquet — le scan qui précède a déjà traversé
                // le type.
                var startType = j
                var pkg = ""
                var k = j
                while (k < end && text[k] != ':' && text[k] != '/') k++
                if (k < end && text[k] == ':') {
                    pkg = text.substring(j, k)
                    startType = k + 1
                }
                // Le TYPE se termine au '/', le NOM suit.
                var m = startType
                while (m < end && text[m] != '/') m++
                if (m < end && text[m] == '/') {
                    val typeLu = text.substring(startType, m)
                    val startName = m + 1
                    var endName = startName
                    while (endName < end && text[endName].isJavaIdentifierPart()) endName++
                    val nameLu = text.substring(startName, endName)
                    if (nameLu.isNotEmpty() && (pkg.isEmpty() || pkg == namespace)) {
                        references.add(ReferenceValue(TextRange(startName, startName + nameLu.length), typeLu, nameLu))
                    }
                }
                // AVANCE D'UN SEUL caractère : un '@' de data binding
                // (`@{…R.id.x…}`) n'est PAS une référence — le scan doit
                // continuer DEDANS (mesuré : le saut à la fin de la valeur
                // volait l'expression R.* qui suit).
                i++
                continue
            }
            // Les expressions R.<type>.<nom> (data binding `@{…}`) — le
            // préfixe EXACT `R.<ident>.<ident>` (les courses
            // d'identifiants sont MAXIMALES : les bornes sont celles de
            // l'ancien balayage V-D3, miroir du comportement mesuré).
            if (c == 'R' && isBoundIdentifier(text, i - 1) && text.getOrNull(i + 1) == '.') {
                var k = i + 2
                while (k < end && text[k].isJavaIdentifierPart()) k++
                val typeLu = text.substring(i + 2, k)
                if (typeLu.isNotEmpty() && k < end && text[k] == '.') {
                    var m = k + 1
                    while (m < end && text[m].isJavaIdentifierPart()) m++
                    val nameLu = text.substring(k + 1, m)
                    if (nameLu.isNotEmpty()) {
                        references.add(ReferenceValue(TextRange(k + 1, k + 1 + nameLu.length), typeLu, nameLu))
                        i = m
                        continue
                    }
                }
            }
            i++
        }
        return references
    }

    /** Vrai ssi l'offset est une BORNE d'identifiant (début/fin de fichier ou non-ident). */
    private fun isBoundIdentifier(text: String, offset: Int): Boolean {
        if (offset < 0 || offset >= text.length) return true
        val c = text[offset]
        return !c.isJavaIdentifierPart()
    }

    // ------------------------------------------------------------------ //
    // Collecteurs Java
    // ------------------------------------------------------------------ //

    /** Le type R d'un FQN déclarant (`ns.R$string` binaire, `ns.R.string` source). */
    private fun typeROf(fqcn: String): String? {
        val prefix = "$namespace.R"
        return when {
            fqcn.startsWith("$prefix$") && fqcn.length > prefix.length + 1 -> fqcn.substringAfterLast('$')
            fqcn.startsWith("$prefix.") && fqcn.length > prefix.length + 1 -> fqcn.removePrefix("$prefix.")
            else -> null
        }
    }

    /** Le FQN (joint) du type déclarant d'un binding de champ — forme BINAIRE d'abord (constantPoolName — `ns.R$string`), forme source en repli. */
    private fun fqnOf(b: FieldBinding): String? = runCatching {
        b.declaringClass?.constantPoolName()?.let { name -> String(name).replace('/', '.') }
            ?: b.declaringClass?.compoundName?.joinToString(".") { String(it) }
    }.getOrNull()

    /**
     * Le collecteur de la cible : le segment de référence qualifiée qui
     * porte le caret ET un binding de champ d'une classe `R$<type>`.
     */
    private inner class CollectorTargetRessource(
        private val source: String,
        private val offset: Int,
        private val namespace: String,
    ) : ReadAst.VisitorResilient() {
        var target: Triple<String, String, TextRange>? = null

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            if (target != null) return true
            val positions = runCatching { node.sourcePositions }.getOrNull() ?: return true
            val others = runCatching { node.otherBindings }.getOrNull()
            for (index in positions.indices) {
                // Liaison unique : `binding` porte le DERNIER segment — le
                // segment 0 (`R`) n'est PAS le champ.
                if (index == 0 && others == null && positions.size > 1) continue
                val b = if (index == 0) {
                    runCatching { node.binding }.getOrNull()
                } else {
                    others?.getOrNull(index - 1)
                }
                if (b !is FieldBinding) continue
                val type = typeROf(fqnOf(b) ?: continue) ?: continue
                val p = positions[index]
                val start = (p ushr 32).toInt()
                val end = p.toInt()
                if (offset < start || offset > end) continue
                target = Triple(type, String(b.name), TextRange(start, end + 1))
                return true
            }
            // Forme « liaison unique » (mesuré V-B2) : pour
            // `R.<type>.<nom>`, ecj lie le DERNIER segment dans `binding`
            // et laisse `otherBindings` NULL — le caret sur le dernier
            // jeton désigne quand même le champ.
            if (others == null && positions.size > 1) {
                val b = runCatching { node.binding }.getOrNull()
                if (b is FieldBinding) {
                    val type = typeROf(fqnOf(b) ?: return true)
                    if (type != null) {
                        val p = positions.last()
                        val start = (p ushr 32).toInt()
                        val end = p.toInt()
                        if (offset in start..end) {
                            target = Triple(type, String(b.name), TextRange(start, end + 1))
                        }
                    }
                }
            }
            return true
        }
    }

    /**
     * Le collecteur des occurrences Java : chaque segment de référence
     * qualifiée dont le binding est le champ `R$<type>.<nom>` (le type R
     * départage les homonymes — jamais `R.string.x` confondu avec
     * `R.layout.x`).
     */
    private inner class CollectorOccurrencesR(
        private val source: String,
        private val namespace: String,
        private val type: String,
        private val name: String,
    ) : ReadAst.VisitorResilient() {
        val ranges = ArrayList<TextRange>()

        override fun visitReferenceQualifiee(node: QualifiedNameReference, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val positions = runCatching { node.sourcePositions }.getOrNull() ?: return true
            val others = runCatching { node.otherBindings }.getOrNull()
            for (index in positions.indices) {
                // Liaison unique : `binding` porte le DERNIER segment — le
                // segment 0 (`R`) n'est PAS le champ.
                if (index == 0 && others == null && positions.size > 1) continue
                val b = if (index == 0) {
                    runCatching { node.binding }.getOrNull()
                } else {
                    others?.getOrNull(index - 1)
                }
                if (b !is FieldBinding) continue
                val fqn = fqnOf(b) ?: continue
                if (typeROf(fqn) != type || String(b.name) != name) continue
                val p = positions[index]
                val start = (p ushr 32).toInt()
                val end = p.toInt()
                if (start in 0..end && end < source.length) {
                    ranges.add(TextRange(start, end + 1))
                }
            }
            // Forme « liaison unique » (mesuré V-B2) : le DERNIER segment
            // porte le champ dans `binding`, `otherBindings` est NULL.
            if (others == null && positions.size > 1) {
                val b = runCatching { node.binding }.getOrNull()
                if (b is FieldBinding) {
                    val fqn = fqnOf(b)
                    if (fqn != null && typeROf(fqn) == type && String(b.name) == name) {
                        val p = positions.last()
                        val start = (p ushr 32).toInt()
                        val end = p.toInt()
                        if (start in 0..end && end < source.length) {
                            ranges.add(TextRange(start, end + 1))
                        }
                    }
                }
            }
            return true
        }
    }
}
