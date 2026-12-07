// Lot 1 — codec JSON du contrat « espace de travail ». Aucune dépendance
// externe (le pont doit rester un petit artefact — voir ADR racine) : un
// lecteur JSON minimal et un écrivain déterministe (ordre des champs FIXE
// pour que les fichiers d'exemple soient comparables octet à octet).
package jo.codeide.lsp.forgebridge.contract

/**
 * L'exception du contrat : un fichier JSON qui ne respecte pas le
 * schéma, une version inconnue, une structure invalide.
 *
 * Le lecteur du contrat refuse FRANCHEMENT (message précis) — jamais de
 * devinette sur un fichier ambigu : c'est la convention d'honnêteté du
 * dépôt appliquée à la frontière du pont.
 */
public class ContractException(message: String) : RuntimeException(message)

/**
 * Le codec du contrat : lecture d'un texte JSON en [WorkspaceContract],
 * écriture d'un contrat en JSON déterministe.
 *
 * Périmètre volontairement MINIMAL (les échanges du contrat ne portent
 * que objets plats, chaînes, entiers, booléens, listes et cartes
 * chaîne → chaîne) : pas de nombres flottants, pas d'échappement exotique
 * au-delà de la spécification JSON (guillemet, barre oblique inversée,
 * contrôles). Les clés sont STABLES (contrat binaire de fait) : renommer
 * une clé est une RUPTURE de version majeure.
 *
 * L'écriture est DÉTERMINISTE : champs dans l'ordre de déclaration,
 * listes dans l'ordre des données, cartes triées par clé — deux contrats
 * égaux produisent le MÊME texte (testé par le lot 1 : aller-retour
 * identique sur les fichiers d'exemple versionnés).
 */
public object ContractCodec {

    // ---- Clés du format (contrat binaire — rupture si renommées) ----

    private const val KEY_FORMAT: String = "formatVersion"
    private const val KEY_ROOT: String = "projectRoot"
    private const val KEY_MODULES: String = "modules"
    private const val KEY_GAPS: String = "importGaps"
    private const val KEY_FINGERPRINT: String = "fingerprint"
    private const val KEY_NAME: String = "name"
    private const val KEY_LANGUAGE: String = "language"
    private const val KEY_SOURCES: String = "sourceRoots"
    private const val KEY_JAVA_RELEASE: String = "javaRelease"
    private const val KEY_ANDROID: String = "android"
    private const val KEY_CLASSPATH: String = "classpathEntries"
    private const val KEY_KOTLIN: String = "kotlin"
    private const val KEY_NAMESPACE: String = "namespace"
    private const val KEY_APPLICATION_ID: String = "applicationId"
    private const val KEY_MIN_SDK: String = "minSdk"
    private const val KEY_TARGET_SDK: String = "targetSdk"
    private const val KEY_COMPILE_SDK: String = "compileSdk"
    private const val KEY_RES_DIRS: String = "resourceDirs"
    private const val KEY_ASSET_DIRS: String = "assetDirs"
    private const val KEY_MANIFEST: String = "manifest"
    private const val KEY_VIEW_BINDING: String = "viewBinding"
    private const val KEY_DATA_BINDING: String = "dataBinding"
    private const val KEY_BUILD_CONFIG: String = "buildConfig"
    private const val KEY_NON_TRANSITIVE_R: String = "nonTransitiveRClass"
    private const val KEY_NON_FINAL_RES: String = "nonFinalResIds"
    private const val KEY_RES_VALUES: String = "resValues"
    private const val KEY_BUILD_CONFIG_FIELDS: String = "buildConfigFields"
    private const val KEY_ANDROID_JAR: String = "androidJar"
    private const val KEY_EXPLODED_AARS: String = "explodedAars"
    private const val KEY_DIRECTORY: String = "directory"
    private const val KEY_RES_DIRECTORY: String = "resDirectory"
    private const val KEY_R_TXT: String = "rTxt"
    private const val KEY_COORDINATE: String = "coordinate"
    private const val KEY_JAR: String = "jar"
    private const val KEY_SHA: String = "sha256"
    private const val KEY_PACKAGING: String = "packaging"
    private const val KEY_EXPLODED: String = "exploded"
    private const val KEY_COMPOSE: String = "compose"
    private const val KEY_COMPILER_PLUGINS: String = "compilerPlugins"
    private const val KEY_FILE: String = "file"
    private const val KEY_MESSAGE: String = "message"
    private const val KEY_SEVERITY: String = "severity"

    /**
     * Lit un contrat depuis son texte JSON.
     *
     * @param text le texte JSON du contrat (fichier d'exemple versionné,
     *   ou charge utile rendue par un fournisseur).
     * @return le contrat décodé et VALIDÉ (version connue, noms uniques).
     * @throws ContractException si le JSON est mal formé, si la version du
     *   format est inconnue, ou si les modules ont des noms dupliqués.
     */
    public fun read(text: String): WorkspaceContract {
        val parser = Parser(text)
        val root = parser.parseDocument()
        val format = root.intOf(KEY_FORMAT, KEY_FORMAT)
        if (format != CONTRACT_FORMAT_VERSION) {
            throw ContractException(
                "version du format $format inconnue (attendue : $CONTRACT_FORMAT_VERSION) — " +
                    "refus franc, jamais de devinette"
            )
        }
        val rootPath = root.stringOf(KEY_ROOT, KEY_ROOT)
        val modules = root.listOf(KEY_MODULES) { it.toModule() }
        val names = modules.map { it.name }
        if (names.size != names.toSet().size) {
            throw ContractException("modules dupliqués dans le contrat : ${names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys}")
        }
        return WorkspaceContract(
            formatVersion = format,
            projectRoot = rootPath,
            modules = modules,
            importGaps = root.listOf(KEY_GAPS) { it.toImportGap() },
            fingerprint = root.optionalString(KEY_FINGERPRINT),
        )
    }

    /**
     * Écrit un contrat en JSON déterministe (ordre des champs fixe,
     * cartes triées par clé, indentation stable — deux contrats égaux
     * produisent le MÊME texte).
     *
     * La forme canonique est celle des fichiers d'exemple versionnés :
     * lisible par un humain (listes multi-lignes, facettes multi-lignes),
     * comparable octet à octet par une machine.
     *
     * @param contract le contrat à écrire.
     * @return le texte JSON.
     */
    public fun write(contract: WorkspaceContract): String {
        val out = StringBuilder()
        out.append("{\n")
        out.append("  \"$KEY_FORMAT\": ${contract.formatVersion},\n")
        out.append("  \"$KEY_ROOT\": ${quote(contract.projectRoot)}")
        if (contract.modules.isEmpty()) {
            out.append(",\n  \"$KEY_MODULES\": []")
        } else {
            out.append(",\n  \"$KEY_MODULES\": [")
            for ((index, module) in contract.modules.withIndex()) {
                if (index > 0) out.append(",")
                out.append("\n")
                writeModule(out, module)
            }
            out.append("\n  ]")
        }
        if (contract.importGaps.isNotEmpty()) {
            out.append(",\n  \"$KEY_GAPS\": [")
            for ((index, gap) in contract.importGaps.withIndex()) {
                if (index > 0) out.append(",")
                out.append(
                    "\n    {\"$KEY_FILE\": ${quote(gap.file)}, " +
                        "\"$KEY_MESSAGE\": ${quote(gap.message)}, " +
                        "\"$KEY_SEVERITY\": ${quote(gap.severity)}}"
                )
            }
            out.append("\n  ]")
        }
        contract.fingerprint?.let {
            out.append(",\n  \"$KEY_FINGERPRINT\": ${quote(it)}")
        }
        out.append("\n}\n")
        return out.toString()
    }

    // ---- Écriture des modules ------------------------------------------

    private fun writeModule(out: StringBuilder, module: WorkspaceModule) {
        out.append("    {\n")
        out.append("      \"$KEY_NAME\": ${quote(module.name)},\n")
        out.append("      \"$KEY_LANGUAGE\": ${quote(module.language)}")
        if (module.sourceRoots.isNotEmpty()) {
            out.append(",\n      \"$KEY_SOURCES\": [\n")
            module.sourceRoots.forEachIndexed { index, root ->
                out.append("        ${quote(root)}")
                if (index < module.sourceRoots.size - 1) out.append(",")
                out.append("\n")
            }
            out.append("      ]")
        }
        if (module.javaRelease != 17) {
            out.append(",\n      \"$KEY_JAVA_RELEASE\": ${module.javaRelease}")
        }
        module.android?.let { facet -> writeFacet(out, facet) }
        if (module.classpathEntries.isNotEmpty()) {
            out.append(",\n      \"$KEY_CLASSPATH\": [")
            module.classpathEntries.forEachIndexed { index, entry ->
                out.append(if (index == 0) "\n" else ",\n")
                out.append("        {\n")
                out.append("          \"$KEY_COORDINATE\": ${quote(entry.coordinate)},\n")
                out.append("          \"$KEY_JAR\": ${quote(entry.jar)}")
                entry.sha256?.let { sha ->
                    out.append(",\n          \"$KEY_SHA\": ${quote(sha)}")
                }
                if (entry.packaging != "jar") {
                    out.append(",\n          \"$KEY_PACKAGING\": ${quote(entry.packaging)}")
                }
                entry.exploded?.let { exploded ->
                    out.append(",\n          \"$KEY_EXPLODED\": ${quote(exploded)}")
                }
                out.append("\n        }")
            }
            out.append("\n      ]")
        }
        module.kotlin?.let { probe ->
            out.append(",\n      \"$KEY_KOTLIN\": {\n")
            out.append("        \"$KEY_COMPOSE\": ${probe.compose}")
            if (probe.compilerPlugins.isNotEmpty()) {
                out.append(",\n        \"$KEY_COMPILER_PLUGINS\": [\n")
                probe.compilerPlugins.forEachIndexed { index, plugin ->
                    out.append("          ${quote(plugin)}")
                    if (index < probe.compilerPlugins.size - 1) out.append(",")
                    out.append("\n")
                }
                out.append("        ]")
            }
            out.append("\n      }")
        }
        out.append("\n    }")
    }

    private fun writeFacet(out: StringBuilder, facet: AndroidFacet) {
        out.append(",\n      \"$KEY_ANDROID\": {\n")
        out.append("        \"$KEY_NAMESPACE\": ${quote(facet.namespace)}")
        facet.applicationId?.let {
            out.append(",\n        \"$KEY_APPLICATION_ID\": ${quote(it)}")
        }
        facet.minSdk?.let { out.append(",\n        \"$KEY_MIN_SDK\": $it") }
        facet.targetSdk?.let { out.append(",\n        \"$KEY_TARGET_SDK\": $it") }
        facet.compileSdk?.let { out.append(",\n        \"$KEY_COMPILE_SDK\": $it") }
        if (facet.resourceDirs.isNotEmpty()) {
            out.append(",\n        \"$KEY_RES_DIRS\": [\n")
            facet.resourceDirs.forEachIndexed { index, dir ->
                out.append("          ${quote(dir)}")
                if (index < facet.resourceDirs.size - 1) out.append(",")
                out.append("\n")
            }
            out.append("        ]")
        }
        if (facet.assetDirs.isNotEmpty()) {
            out.append(",\n        \"$KEY_ASSET_DIRS\": [\n")
            facet.assetDirs.forEachIndexed { index, dir ->
                out.append("          ${quote(dir)}")
                if (index < facet.assetDirs.size - 1) out.append(",")
                out.append("\n")
            }
            out.append("        ]")
        }
        facet.manifest?.let { out.append(",\n        \"$KEY_MANIFEST\": ${quote(it)}") }
        if (facet.viewBinding) out.append(",\n        \"$KEY_VIEW_BINDING\": true")
        if (facet.dataBinding) out.append(",\n        \"$KEY_DATA_BINDING\": true")
        if (facet.buildConfig) out.append(",\n        \"$KEY_BUILD_CONFIG\": true")
        if (!facet.nonTransitiveRClass) {
            out.append(",\n        \"$KEY_NON_TRANSITIVE_R\": false")
        }
        if (facet.nonFinalResIds) out.append(",\n        \"$KEY_NON_FINAL_RES\": true")
        if (facet.resValues.isNotEmpty()) {
            out.append(",\n        \"$KEY_RES_VALUES\": ")
            out.append(pairsSorted(facet.resValues))
        }
        if (facet.buildConfigFields.isNotEmpty()) {
            out.append(",\n        \"$KEY_BUILD_CONFIG_FIELDS\": ")
            out.append(pairsSorted(facet.buildConfigFields))
        }
        facet.androidJar?.let {
            out.append(",\n        \"$KEY_ANDROID_JAR\": ${quote(it)}")
        }
        if (facet.explodedAars.isNotEmpty()) {
            out.append(",\n        \"$KEY_EXPLODED_AARS\": [")
            out.append(
                facet.explodedAars.joinToString(",\n        ") { aar ->
                    "{\n            \"${KEY_COORDINATE}\": ${quote(aar.coordinate)}" +
                        ",\n            \"${KEY_DIRECTORY}\": ${quote(aar.directory)}" +
                        ",\n            \"${KEY_MANIFEST}\": ${quote(aar.manifest)}" +
                        ",\n            \"${KEY_RES_DIRECTORY}\": ${quote(aar.resDirectory)}" +
                        ",\n            \"${KEY_R_TXT}\": ${quote(aar.rTxt)}" +
                        "\n        }"
                },
            )
            out.append("]")
        }
        out.append("\n      }")
    }

    private fun strings(values: List<String>): String =
        values.joinToString(", ", "[", "]") { quote(it) }

    /** Carte chaîne → chaîne en objet JSON TRIÉ PAR CLÉ (déterminisme). */
    private fun pairsSorted(map: Map<String, String>): String =
        map.toSortedMap().entries.joinToString(", ", "{", "}") { (key, value) ->
            "${quote(key)}: ${quote(value)}"
        }

    // ---- Lecture ---------------------------------------------------------

    /** Un nœud JSON du petit lecteur (objet, liste ou scalaire). */
    private sealed interface Node {
        fun stringOf(key: String, what: String): String
        fun optionalString(key: String): String?
        fun intOf(key: String, what: String): Int
        fun boolOf(key: String, default: Boolean): Boolean
        fun <T> listOf(key: String, decode: (Node) -> T): List<T>
    }

    private class Scalar(val value: Any?) : Node {
        override fun stringOf(key: String, what: String): String = fail(what)
        override fun optionalString(key: String): String? = null
        override fun intOf(key: String, what: String): Int = fail(what)
        override fun boolOf(key: String, default: Boolean): Boolean = default
        override fun <T> listOf(key: String, decode: (Node) -> T): List<T> = emptyList()
        private fun fail(what: String): Nothing =
            throw ContractException("valeur scalaire inattendue là où un objet est attendu ($what)")
    }

    private class ObjectNode(val members: Map<String, Node>) : Node {
        override fun stringOf(key: String, what: String): String {
            val node = members[key]
                ?: throw ContractException("champ « $key » absent ($what) — le contrat est incomplet")
            return when (node) {
                is Scalar -> node.value as? String
                    ?: throw ContractException("champ « $key » n'est pas une chaîne ($what)")
                else -> throw ContractException("champ « $key » n'est pas une chaîne ($what)")
            }
        }
        override fun optionalString(key: String): String? =
            (members[key] as? Scalar)?.value as? String
        override fun intOf(key: String, what: String): Int {
            val node = members[key]
                ?: throw ContractException("champ « $key » absent ($what)")
            return when (node) {
                is Scalar -> (node.value as? Long)?.toInt()
                    ?: throw ContractException("champ « $key » n'est pas un entier ($what)")
                else -> throw ContractException("champ « $key » n'est pas un entier ($what)")
            }
        }
        override fun boolOf(key: String, default: Boolean): Boolean {
            val node = members[key] ?: return default
            return when (node) {
                is Scalar -> node.value as? Boolean ?: default
                else -> default
            }
        }
        override fun <T> listOf(key: String, decode: (Node) -> T): List<T> {
            val node = members[key] ?: return emptyList()
            return when (node) {
                is ArrayNode -> node.items.map(decode)
                else -> throw ContractException("champ « $key » n'est pas une liste")
            }
        }
        fun optionalObject(key: String): ObjectNode? = members[key] as? ObjectNode
        fun optionalArray(key: String): ArrayNode? = members[key] as? ArrayNode
        fun stringMap(key: String): Map<String, String> {
            val node = members[key] as? ObjectNode
                ?: return emptyMap()
            val result = LinkedHashMap<String, String>()
            for ((memberKey, value) in node.members) {
                val scalar = value as? Scalar
                val text = scalar?.value as? String
                    ?: throw ContractException("carte « $key » : valeur de « $memberKey » n'est pas une chaîne")
                result[memberKey] = text
            }
            return result
        }
    }

    private class ArrayNode(val items: List<Node>) : Node {
        override fun stringOf(key: String, what: String): String = throw ContractException("liste inattendue ($what)")
        override fun optionalString(key: String): String? = null
        override fun intOf(key: String, what: String): Int = throw ContractException("liste inattendue ($what)")
        override fun boolOf(key: String, default: Boolean): Boolean = default
        override fun <T> listOf(key: String, decode: (Node) -> T): List<T> = emptyList()
    }

    /** Traduit un nœud objet en module du contrat. */
    private fun Node.toModule(): WorkspaceModule {
        val objectNode = this as? ObjectNode
            ?: throw ContractException("un module du contrat doit être un objet")
        return WorkspaceModule(
            name = objectNode.stringOf(KEY_NAME, "module"),
            language = objectNode.stringOf(KEY_LANGUAGE, "module").ifBlank { "java" },
            sourceRoots = objectNode.optionalArray(KEY_SOURCES)?.items
                ?.map { (it as Scalar).value as String } ?: emptyList(),
            javaRelease = runCatching { objectNode.intOf(KEY_JAVA_RELEASE, "module") }
                .getOrDefault(17),
            android = objectNode.optionalObject(KEY_ANDROID)?.toFacet(),
            classpathEntries = objectNode.optionalArray(KEY_CLASSPATH)?.items
                ?.map { it.toEntry() } ?: emptyList(),
            kotlin = objectNode.optionalObject(KEY_KOTLIN)?.toProbe(),
        )
    }

    /** Traduit un nœud objet en facette Android (miroir de l'écriture). */
    private fun ObjectNode.toFacet(): AndroidFacet = AndroidFacet(
        namespace = stringOf(KEY_NAMESPACE, "facette Android"),
        applicationId = optionalString(KEY_APPLICATION_ID),
        minSdk = optionalInt(KEY_MIN_SDK),
        targetSdk = optionalInt(KEY_TARGET_SDK),
        compileSdk = optionalInt(KEY_COMPILE_SDK),
        resourceDirs = optionalStrings(KEY_RES_DIRS),
        assetDirs = optionalStrings(KEY_ASSET_DIRS),
        manifest = optionalString(KEY_MANIFEST),
        viewBinding = boolOf(KEY_VIEW_BINDING, false),
        dataBinding = boolOf(KEY_DATA_BINDING, false),
        buildConfig = boolOf(KEY_BUILD_CONFIG, false),
        nonTransitiveRClass = boolOf(KEY_NON_TRANSITIVE_R, true),
        nonFinalResIds = boolOf(KEY_NON_FINAL_RES, false),
        resValues = stringMap(KEY_RES_VALUES),
        buildConfigFields = stringMap(KEY_BUILD_CONFIG_FIELDS),
        androidJar = optionalString(KEY_ANDROID_JAR),
        explodedAars = aarList(KEY_EXPLODED_AARS),
    )

    /** La liste des AAR explosés de la facette (vide par défaut). */
    private fun ObjectNode.aarList(key: String): List<ExplodedAar> {
        val node = optionalArray(key) ?: return emptyList()
        return node.items.filterIsInstance<ObjectNode>().map { aar ->
            ExplodedAar(
                coordinate = aar.stringOf(KEY_COORDINATE, "AAR explosé"),
                directory = aar.stringOf(KEY_DIRECTORY, "AAR explosé"),
                manifest = aar.optionalString(KEY_MANIFEST) ?: "",
                resDirectory = aar.optionalString(KEY_RES_DIRECTORY) ?: "",
                rTxt = aar.optionalString(KEY_R_TXT) ?: "",
            )
        }
    }

    /** Traduit un nœud objet en sonde Kotlin. */
    private fun ObjectNode.toProbe(): KotlinProbe = KotlinProbe(
        compose = boolOf(KEY_COMPOSE, false),
        compilerPlugins = optionalStrings(KEY_COMPILER_PLUGINS),
    )

    /** Traduit un nœud objet en entrée de classpath. */
    private fun Node.toEntry(): ClasspathEntry {
        val objectNode = this as? ObjectNode
            ?: throw ContractException("une entrée de classpath doit être un objet")
        return ClasspathEntry(
            coordinate = objectNode.stringOf(KEY_COORDINATE, "entrée de classpath"),
            jar = objectNode.stringOf(KEY_JAR, "entrée de classpath"),
            sha256 = objectNode.optionalString(KEY_SHA),
            packaging = objectNode.optionalString(KEY_PACKAGING) ?: "jar",
            exploded = objectNode.optionalString(KEY_EXPLODED),
        )
    }

    /** Traduit un nœud objet en écart d'import. */
    private fun Node.toImportGap(): ImportGap {
        val objectNode = this as? ObjectNode
            ?: throw ContractException("un écart d'import doit être un objet")
        return ImportGap(
            file = objectNode.stringOf(KEY_FILE, "écart d'import"),
            message = objectNode.stringOf(KEY_MESSAGE, "écart d'import"),
            severity = objectNode.optionalString(KEY_SEVERITY) ?: "info",
        )
    }

    private fun ObjectNode.optionalInt(key: String): Int? =
        ((members[key] as? Scalar)?.value as? Long)?.toInt()

    private fun ObjectNode.optionalStrings(key: String): List<String> =
        optionalArray(key)?.items?.map { (it as Scalar).value as String } ?: emptyList()

    // ---- Le petit lecteur JSON -------------------------------------------

    /**
     * Lecteur JSON minimal : analyse le texte en [Node] (objets, listes,
     * chaînes, entiers, booléens, null — périmètre du contrat, rien d'autre).
     */
    private class Parser(private val text: String) {
        private var position: Int = 0

        /** Analyse le document complet (blancs de tête tolérés). */
        fun parseDocument(): ObjectNode {
            skipWhitespace()
            val node = parseValue()
            skipWhitespace()
            if (position != text.length) {
                throw ContractException("contenu superflu après la fin du JSON (position $position)")
            }
            return node as? ObjectNode
                ?: throw ContractException("le contrat doit être un objet JSON à la racine")
        }

        private fun parseValue(): Node {
            if (position >= text.length) throw ContractException("JSON inattendu interrompu")
            return when (val c = text[position]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> Scalar(parseString())
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                else -> parseNumber()
            }
        }

        private fun parseObject(): ObjectNode {
            expect('{')
            val members = LinkedHashMap<String, Node>()
            skipWhitespace()
            if (peek() == '}') {
                position++
                return ObjectNode(members)
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                members[key] = parseValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> position++
                    '}' -> { position++; return ObjectNode(members) }
                    else -> throw ContractException("séparateur ou accolade attendu (position $position)")
                }
            }
        }

        private fun parseArray(): ArrayNode {
            expect('[')
            val items = mutableListOf<Node>()
            skipWhitespace()
            if (peek() == ']') {
                position++
                return ArrayNode(items)
            }
            while (true) {
                skipWhitespace()
                items.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> position++
                    ']' -> { position++; return ArrayNode(items) }
                    else -> throw ContractException("séparateur ou crochet attendu (position $position)")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                if (position >= text.length) throw ContractException("chaîne interrompue")
                when (val c = text[position]) {
                    '"' -> { position++; return out.toString() }
                    '\\' -> {
                        position++
                        if (position >= text.length) throw ContractException("échappement interrompu")
                        when (val escape = text[position]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (position + 4 >= text.length) throw ContractException("échappement \\u interrompu")
                                val hex = text.substring(position + 1, position + 5)
                                val code = hex.toIntOrNull(16)
                                    ?: throw ContractException("échappement \\u invalide : $hex")
                                out.append(code.toChar())
                                position += 4
                            }
                            else -> throw ContractException("échappement inconnu : \\$escape")
                        }
                        position++
                    }
                    else -> {
                        if (c.code < 0x20) throw ContractException("caractère de contrôle brut dans une chaîne")
                        out.append(c)
                        position++
                    }
                }
            }
        }

        private fun parseBoolean(): Node {
            val literal = text.substring(position, minOf(position + 5, text.length))
            return when {
                literal.startsWith("true") -> { position += 4; Scalar(true) }
                literal.startsWith("false") -> { position += 5; Scalar(false) }
                else -> throw ContractException("littéral inattendu (position $position)")
            }
        }

        private fun parseNull(): Node {
            if (text.startsWith("null", position)) {
                position += 4
                return Scalar(null)
            }
            throw ContractException("littéral inattendu (position $position)")
        }

        private fun parseNumber(): Node {
            val start = position
            while (position < text.length && text[position] in "-+0123456789.eE") position++
            val literal = text.substring(start, position)
            val asLong = literal.toLongOrNull()
                ?: throw ContractException(
                    "nombre non entier refusé par le contrat : « $literal » " +
                        "(position $start) — le contrat ne porte que des entiers"
                )
            return Scalar(asLong)
        }

        private fun skipWhitespace() {
            while (position < text.length && text[position].isWhitespace()) position++
        }

        private fun peek(): Char =
            if (position < text.length) text[position]
            else throw ContractException("JSON interrompu")

        private fun expect(c: Char) {
            if (peek() != c) throw ContractException("« $c » attendu (position $position)")
            position++
        }
    }

    // ---- Écriture des chaînes (échappement JSON standard) ---------------

    /** Échappe une chaîne en littéral JSON (guillemets compris). */
    private fun quote(value: String): String {
        val out = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c.code < 0x20) {
                    out.append("\\u%04x".format(c.code))
                } else {
                    out.append(c)
                }
            }
        }
        out.append("\"")
        return out.toString()
    }
}
