package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import jo.codeide.lsp.java.classpath.TypesSynthetic
import kotlin.concurrent.withLock

/**
 * Déclarations Kotlin publiques exposées au Java (vague V-B3 — ADR 0022,
 * décision D3) : un scanner LEXICAL TOLÉRANT des `.kt` des racines du
 * module — PAS un front-end Kotlin (instruction du 30/10/2026 : le moteur
 * Kotlin ne migre pas ; seul l'index partagé est dans le champ).
 *
 * **Règle conservatrice** (R1 de l'ADR — « ne déclarer que ce qui est
 * certain ») : un scanner trompé serait un FAUX POSITIF (pire que
 * l'absence de déclaration). Ne sont donc exposés que :
 *  - les types de PREMIER NIVEAU (`class`/`interface`/`object`/`enum
 *    class`/`data class`, colonne 0) non `private`/`internal` — coquilles
 *    vides publiques (l'API suffit : hover/complétion/navigation) ;
 *  - les fonctions top-level dont TOUS les types (paramètres + retour)
 *    sont CERTAINS : primitifs Kotlin, `String`/`Any`/collections
 *    standards, ou FQCN CONTENANT UN POINT — sinon la fonction est
 *    ÉCARTÉE (sous-estimation honnête, jamais un type inventé) ;
 *  - les propriétés top-level (`val`/`var`) au même tarif — accesseurs
 *    statiques sur la facade.
 *
 * Les fonctions/propriétés vivent sur la FACADE du fichier
 * (`Utils.kt` → `paquet.UtilsKt` ; `@file:JvmName("Nom")` prime).
 *
 * **Honnêteté** : la décompilation d'une classe/facade Kotlin rend l'API
 * seule (aperçu), jamais de corps ; la NAVIGATION mène au `.kt` (texte,
 * offset exact de la déclaration).
 *
 * @param racines racines sources du module (les `.kt` y sont scannés).
 */
public class DeclarationsKotlin(
    private val roots: List<Path>,
) : TypesSynthetic {

    /**
     * CÈDE aux jars (V-A2, G-005) : l'API lexicale est un REPLI pour les
     * projets Kotlin SANS sortie compilée au classpath — quand le montage
     * fournit les classes `built_in_kotlinc` (le cas javac), la vraie
     * classe (membres compris) doit primer la light sans corps.
     */
    override val primeOnJars: Boolean get() = false

    /** Une déclaration exposée (type, fonction ou propriété). */
    private class Declaration(
        val pkg: String,
        val nameSimple: String,
        val kind: Kind,
        val file: Path,
        val offsetName: Int,
        /** Mot-clé de déclaration : class, interface, object, enum class. */
        val wordsKeys: String = "class",
        /** Modificateurs captés (abstract, sealed, open, data, value…). */
        val modifiers: List<String> = emptyList(),
        /** Pour les fonctions : (nom, descripteur). */
        val methods: MutableList<Pair<String, String>> = mutableListOf(),
    )

    private enum class Kind { TYPE, FACADE }

    /** Les déclarations par FQCN (scan paresseux, une fois). */
    @Volatile
    private var scanne: Map<String, Declaration>? = null

    /** Les octets fabriqués par FQCN. */
    private val bytesPerFqcn = ConcurrentHashMap<String, ByteArray>()

    /**
     * Verrou du scan lexical (V-F2 — périmètre FEUILLE : construction
     * paresseuse une fois, jamais imbriquée vers un verrou de module).
     */
    private val lockScan = ReentrantLock()

    // ------------------------------------------------------------------ //
    // Contract TypesSynthetiques
    // ------------------------------------------------------------------ //

    override fun bytesFor(fqcn: String): ByteArray? {
        bytesPerFqcn[fqcn]?.let { return it }
        val declaration = scanner()[fqcn] ?: return null
        val writer = WriterClassLegere.pour(fqcn)
        // Finale par défaut en Kotlin — SAUF `open`/`abstract`/`sealed`
        // (divergence exposée par le corpus réel V-A2 : une classe Java
        // héritant d'une `open class` Kotlin était refusée comme « cannot
        // subclass the final class » — G-001/G-005). Les `object`/`enum
        // class` et les facades restent finales ; une `interface` n'est
        // jamais marquée (ACC_FINAL y est sans objet).
        val final = when {
            declaration.kind == Kind.FACADE -> true
            declaration.wordsKeys == "interface" -> false
            "open" in declaration.modifiers ||
                "abstract" in declaration.modifiers ||
                "sealed" in declaration.modifiers -> false
            else -> true // class, object, enum class : finale par défaut en Kotlin
        }
        if (final) writer.final()
        if (declaration.kind == Kind.FACADE) {
            // Facade : jamais instanciable (constructeur privé).
            writer.constructorPrivate()
            for ((name, descriptor) in declaration.methods) {
                writer.method(name, descriptor, static = true)
            }
        } else {
            // TYPE : constructeur public SANS ARGUMENT — un binaire sans
            // constructeur déclaré n'en expose AUCUN pour ecj (les vraies
            // signatures Kotlin ne sont pas extraites, ADR 0022).
            writer.method("<init>", "()V", static = false, constructor = true)
        }
        // TYPE : constructeur public SANS ARGUMENT explicite — un type
        // binaire SANS constructeur déclaré n'en expose AUCUN pour ecj
        // (les signatures réelles des constructeurs Kotlin ne sont pas
        // extraites par le scanner lexical — documenté ADR 0022 : repli
        // honnête, jamais un ctor inventé avec de faux paramètres).
        val bytes = writer.bytes()
        bytesPerFqcn[fqcn] = bytes
        return bytes
    }

    override fun typesPerPkg(): Map<String, List<String>> {
        val result = HashMap<String, MutableList<String>>()
        for (declaration in scanner().values) {
            result.getOrPut(declaration.pkg) { mutableListOf() }.add(declaration.nameSimple)
        }
        return result
    }

    override fun isPkg(namePkg: String): Boolean =
        scanner().keys.any { fqcn -> fqcn == namePkg || fqcn.startsWith("$namePkg.") }

    override fun targetField(
        fqcnDeclaring: String,
        field: String,
    ): TypesSynthetic.TargetFieldSynthetic? {
        // Une fonction top-level n'est pas un champ — la navigation des
        // méthodes passe par la facade (binaire) ; les PROPRIÉTÉS top-level
        // exposent un accesseur get*() : le GO TO vise le `.kt`.
        val declaration = scanner()[fqcnDeclaring] ?: return null
        val method = declaration.methods.firstOrNull { it.first == field || it.first == "get${field.replaceFirstChar { c -> c.uppercase() }}" }
            ?: return null
        return TypesSynthetic.TargetFieldSynthetic(declaration.file, declaration.offsetName, field.length)
    }

    // ------------------------------------------------------------------ //
    // Scan lexical
    // ------------------------------------------------------------------ //

    /** Le scan complet (une fois, sous verrou de scan). */
    private fun scanner(): Map<String, Declaration> {
        scanne?.let { return it }
        lockScan.withLock {
            scanne?.let { return it }
            val result = HashMap<String, Declaration>()
            for (root in roots) {
                if (!Files.isDirectory(root)) continue
                try {
                    Files.walk(root).use { stream ->
                        stream.filter { file -> file.fileName.toString().endsWith(".kt") }
                            .sorted()
                            .forEach { file -> scannerFile(file, result) }
                    }
                } catch (_: Exception) {
                    // racine illisible : écartée (tolérance)
                }
            }
            scanne = result
            return result
        }
    }

    /** Le scan d'UN fichier .kt. */
    private fun scannerFile(
        file: Path,
        result: MutableMap<String, Declaration>,
    ) {
        val text =
            try {
                Files.readString(file, Charsets.UTF_8)
            } catch (_: Exception) {
                return
            }
        val lines = text.split('\n')
        val pkg = lines.firstNotNullOfOrNull { line ->
            PATTERN_PACKAGE.find(line)?.groupValues?.get(1)
        } ?: ""

        // @file:JvmName("Nom") — la facade porte CE nom.
        val nameFacade = lines.firstNotNullOfOrNull { line ->
            PATTERN_JVM_NAME.find(line)?.groupValues?.get(1)
        } ?: (file.fileName.toString().removeSuffix(".kt") + "Kt")

        var declarationFacade: Declaration? = null
        for (line in lines) {
            // Seules les déclarations de PREMIER NIVEAU (colonne 0)
            // intéressent le Java — le contenu des classes est vu par le
            // bytecode (post-build) ou rien (règle conservatrice).
            if (line.isEmpty() || line[0] != 'f' && line[0] != 'c' && line[0] != 'i' &&
                line[0] != 'o' && line[0] != 'e' && line[0] != 'd' && line[0] != 'a' &&
                line[0] != 's' && line[0] != 'v' && line[0] != '@' && line[0] != 'p'
            ) {
                continue
            }
            if (line.startsWith("package") || line.startsWith("import") || line.startsWith("@file:")) continue
            if (line.startsWith("private ") || line.startsWith("internal ")) continue

            // Types de premier niveau.
            PATTERN_TYPE.find(line)?.let { mapping ->
                val nameType = mapping.groupValues[3]
                if (nameType.isValidJavaIdentifier()) {
                    val offset = text.indexOfSegment(lines, line, nameType)
                    result["$pkg.$nameType"] = Declaration(
                        pkg,
                        nameType,
                        Kind.TYPE,
                        file,
                        offset,
                        wordsKeys = mapping.groupValues[2],
                        modifiers = mapping.groupValues[1]
                            .trim().split(Regex("\\s+")).filter { it.isNotEmpty() },
                    )
                }
                continue
            }

            // Fonction top-level : facade + méthode statique.
            PATTERN_FUNCTION.find(line)?.let { mapping ->
                val nameFunction = mapping.groupValues[1]
                if (!nameFunction.isValidJavaIdentifier()) return@let
                val signature = signatureOf(line) ?: return@let
                if (declarationFacade == null) {
                    declarationFacade = Declaration(pkg, nameFacade, Kind.FACADE, file, text.indexOfSegment(lines, line, nameFunction))
                }
                declarationFacade!!.methods.add(nameFunction to signature)
            }

            // Propriété top-level : accesseur statique (get, et set pour var).
            PATTERN_PROPERTY.find(line)?.let { mapping ->
                val modifiable = mapping.groupValues[1] == "var"
                val nameProperty = mapping.groupValues[2]
                if (!nameProperty.isValidJavaIdentifier()) return@let
                val type = typeCertainOf(mapping.groupValues[3]) ?: return@let
                if (declarationFacade == null) {
                    declarationFacade = Declaration(pkg, nameFacade, Kind.FACADE, file, text.indexOfSegment(lines, line, nameProperty))
                }
                val accessor = nameProperty.replaceFirstChar { it.uppercase() }
                declarationFacade!!.methods.add("get$accessor" to "()$type")
                if (modifiable) {
                    declarationFacade!!.methods.add("set$accessor" to "($type)V")
                }
            }
        }
        declarationFacade?.let { facade ->
            if (facade.methods.isNotEmpty()) {
                result["${facade.pkg}.${facade.nameSimple}"] = facade
            }
        }
    }

    /**
     * Le descripteur JVM d'une déclaration `fun nom(params): Ret` — null si
     * un seul type est INCERTAIN (règle conservatrice : la fonction est
     * écartée, jamais un type inventé).
     */
    private fun signatureOf(line: String): String? {
        val opening = line.indexOf('(')
        if (opening < 0) return null
        val closing = line.indexOf(')', opening)
        if (closing < 0) return null
        val parameters = line.substring(opening + 1, closing).trim()
        val descriptors = mutableListOf<String>()
        if (parameters.isNotEmpty()) {
            for (parameter in split(parameters)) {
                // `nom: Type = défaut` → garder `nom: Type`.
                val declaration = parameter.substringBefore('=').trim()
                val twoPoints = declaration.lastIndexOf(':')
                if (twoPoints < 0) return null
                descriptors.add(typeCertainOf(declaration.substring(twoPoints + 1).trim()) ?: return null)
            }
        }
        val after = line.substring(closing + 1).trim()
        val result =
            if (after.startsWith(":")) {
                typeCertainOf(after.removePrefix(":").substringBefore('{').trim()) ?: return null
            } else {
                "V" // Unit implicite
            }
        return "(" + descriptors.joinToString("") + ")" + result
    }

    /** Découpe les paramètres au NIVEAU SUPÉRIEUR (parenthèses/<> imbriquées). */
    private fun split(parameters: String): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (c in parameters) {
            when (c) {
                '(', '<', '[' -> {
                    depth++
                    current.append(c)
                }
                ')', '>' -> {
                    depth--
                    current.append(c)
                }
                ',' -> if (depth == 0) {
                    chunks.add(current.toString())
                    current.setLength(0)
                } else {
                    current.append(c)
                }
                else -> current.append(c)
            }
        }
        if (current.isNotEmpty()) chunks.add(current.toString())
        return chunks
    }

    /**
     * Le descripteur d'un type CERTAIN — null si le type ne peut pas être
     * déduit sans contexte (identifiant nu sans point : import inconnu).
     */
    private fun typeCertainOf(type: String?): String? {
        if (type.isNullOrEmpty()) return null
        val nu = type.substringBefore('<').removeSuffix("?").trim()
        return when (nu) {
            "Int" -> "I"
            "Long" -> "J"
            "Short" -> "S"
            "Byte" -> "B"
            "Char" -> "C"
            "Boolean" -> "Z"
            "Float" -> "F"
            "Double" -> "D"
            "Unit" -> "V"
            "String", "CharSequence" -> "Ljava/lang/String;"
            "Any" -> "Ljava/lang/Object;"
            "List", "MutableList", "Collection", "Iterable" -> "Ljava/util/List;"
            "Set", "MutableSet" -> "Ljava/util/Set;"
            "Map", "MutableMap" -> "Ljava/util/Map;"
            "IntArray" -> "[I"
            "LongArray" -> "[J"
            "ByteArray" -> "[B"
            "BooleanArray" -> "[Z"
            else -> if (nu.contains('.') && nu.split('.').all { it.isValidJavaIdentifier() }) {
                "L" + nu + ";"
            } else {
                null // identifiant nu : import inconnu — ÉCARTÉ (conservateur)
            }
        }
    }

    private companion object {
        private val PATTERN_PACKAGE = Regex("""^\s*package\s+([\w.]+)""")
        private val PATTERN_JVM_NAME = Regex("""@file:JvmName\("([^"]+)"""")
        private val PATTERN_TYPE = Regex(
            """^(?:public\s+)?((?:(?:abstract|sealed|open|data|value)\s+)*)(class|interface|object|enum class)\s+([A-Za-z_]\w*)""",
        )
        private val PATTERN_FUNCTION = Regex("""^(?:@\w+(?:\([^)]*\))?\s*)*(?:public\s+|inline\s+|suspend\s+)*fun\s+(?:<[^>]+>\s*)?([A-Za-z_]\w*)\s*\(""")
        private val PATTERN_PROPERTY = Regex("""^(?:@\w+\s*)*(?:public\s+)*(val|var)\s+([A-Za-z_]\w*)\s*(?::\s*([^.=\s][^={]*))?""")

        /** Un identifiant Java/Kotlin valide. */
        private fun String.isValidJavaIdentifier(): Boolean =
            isNotEmpty() && get(0).isJavaIdentifierStart() && all { it.isJavaIdentifierPart() }
    }
}

/** L'offset d'un segment de ligne dans le TEXTE complet (première occurrence). */
private fun String.indexOfSegment(
    lines: List<String>,
    line: String,
    segment: String,
): Int {
    var cumulative = 0
    for (l in lines) {
        if (l === line || l == line) {
            val position = l.indexOf(segment)
            if (position >= 0) return cumulative + position
        }
        cumulative += l.length + 1
    }
    return 0
}
