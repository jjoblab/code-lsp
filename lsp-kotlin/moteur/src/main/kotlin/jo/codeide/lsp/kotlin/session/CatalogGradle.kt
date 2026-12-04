// CodeIDE — catalogue de versions Gradle (module :kotlin, vague V-G —
// ADR 0130 : le DISQUE est la source de vérité, jamais la sync) : un
// parseur TOML TOLÉRANT du fichier `libs.versions.toml` (sections
// [versions]/[libraries]/[bundles]/[plugins], alias EXACTS, imbrication
// par groupe avec normalisation tirets/points) et les accès `libs.…`
// qu'il sert en complétion/navigation/diagnostics bornés. Code NEUF
// jjoblab (clean-room — tolérant par construction : une erreur de
// syntaxe se replie en SILENCE, jamais une cascade ; catalogue absent
// ou invalide → `libs.` non complété, G4 bornes).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.parse.kt.RangeText

/**
 * Une ENTRÉE du catalogue de versions : l'alias EXACT (tel qu'écrit dans
 * le TOML), la section qui le porte, sa LIGNE (navigation G5) et le
 * chemin d'accès normalisé (`libs.` + groupes + alias, tirets et points
 * équivalents).
 *
 * @property alias l'alias exact (`androidx-core-ktx`) ;
 * @property section la section TOML (`libraries`, `versions`, `bundles`,
 * `plugins`) ;
 * @property ligne la ligne (0-based) de l'entrée dans le TOML ;
 * @property chemin le chemin d'accès normalisé complet
 * (`libs.androidx.core.ktx` — les tirets deviennent des points de
 * groupe, le dernier segment porte l'alias ORIGINAL) ;
 * @property versionRef la référence `version.ref` (`null` sinon — la
 * navigation G5 saute à l'entrée `[versions]` pointée).
 */
internal class EntryCatalog internal constructor(
    internal val alias: String,
    internal val section: String,
    internal val line: Int,
    internal val path: String,
    internal val versionRef: String?,
    /** Les SEGMENTS DE CLÉ (groupe imbriqué par points, alias EXACT en dernier) : la segmentation de la complétion G4. */
    internal val segmentsKey: List<String> = emptyList(),
)

/**
 * Le catalogue de versions Gradle lu du disque (ADR 0130 — Option 1 :
 * lecture disque SANS sync, parseur TOML tolérant dédié, PAS les
 * accesseurs générés par Gradle).
 *
 * Le parseur lit les sections `[versions]`, `[libraries]`, `[bundles]`,
 * `[plugins]` : chaque entrée `alias = "…"`, `alias = { … }` ou
 * `alias.ref = "…"` porte son ALIAS EXACT et sa LIGNE. Tout ce qui ne
 * se parse pas est IGNORÉ silencieusement (une entrée hostile ne casse
 * jamais le catalogue — D3).
 */
internal object CatalogGradle {

    /** Le nom canonique du catalogue (convention Gradle). */
    private const val NAME_CATALOG: String = "libs.versions.toml"

    /** Les sections servies par le catalogue. */
    private val SECTIONS = setOf("versions", "libraries", "bundles", "plugins")

    /**
     * Lit le catalogue du répertoire donné : `gradle/libs.versions.toml`
     * (convention Gradle), sinon `libs.versions.toml` à la racine.
     *
     * @param repertoire le répertoire du document `.kts` (le module ou
     * la racine) ;
     * @return les entrées ; VIDE si le catalogue est absent (le silence
     * est la borne honnête, G4).
     */
    internal fun lire(directory: Path): List<EntryCatalog> {
        val gradle = directory.resolve("gradle").resolve(NAME_CATALOG)
        val root = directory.resolve(NAME_CATALOG)
        val file = when {
            Files.isRegularFile(gradle) -> gradle
            Files.isRegularFile(root) -> root
            else -> return emptyList()
        }
        return lireFile(file)
    }

    /**
     * Parse les entrées d'un fichier TOML (tolérant : les lignes
     * hostiles sont ignorées).
     *
     * @param fichier le fichier catalogue ;
     * @return les entrées des sections connues, en ordre du fichier.
     */
    private fun lireFile(file: Path): List<EntryCatalog> {
        val lines = try {
            Files.readAllLines(file)
        } catch (_: Exception) {
            return emptyList()
        }
        val entries = mutableListOf<EntryCatalog>()
        var section = ""
        for (index in lines.indices) {
            val line = lines[index].trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            // La section : `[libraries]` (les tables imbriquées
            // `[libraries.androidx]` portent le préfixe de groupe) ; une
            // section inconnue devient la section courante (les entrées
            // suivantes n'y comptent pas — le parseur reprend à la
            // section connue suivante).
            if (line.startsWith("[")) {
                section = line.trim('[', ']').trim().lowercase()
                continue
            }
            if (section !in SECTIONS && section.substringBefore('.') !in SECTIONS) continue
            // L'entrée : `alias = …` — l'alias est le premier identifiant
            // avant `=` (un point dans la clé est un groupe imbriqué).
            val egale = line.indexOf('=')
            if (egale <= 0) continue
            val key = line.substring(0, egale).trim()
            if (key.isEmpty()) continue
            val groupe = if (key.contains('.')) key.substringBeforeLast('.') else ""
            val alias = key.substringAfterLast('.')
            if (alias.isEmpty()) continue
            val value = line.substring(egale + 1).trim()
            // La référence de version : `version.ref = "…"` dans une
            // entrée de bibliothèque (navigation G5 vers [versions]).
            val versionRef = extractVersionRef(value)
            val path = buildPath(groupe, alias, section)
            val segmentsKey = mutableListOf<String>()
            if (groupe.isNotEmpty()) segmentsKey.addAll(groupe.split('.'))
            if (section == "plugins") segmentsKey.add("plugins")
            segmentsKey.add(alias)
            entries.add(EntryCatalog(alias, section, index, path, versionRef, segmentsKey))
        }
        return entries
    }

    /**
     * La référence `version.ref` d'une valeur d'entrée TOML
     * (`{ module = "…", version.ref = "core" }` → `core`).
     */
    private fun extractVersionRef(value: String): String? {
        val ref = "version.ref"
        val index = value.indexOf(ref)
        if (index < 0) return null
        val reste = value.substring(index + ref.length)
        val egale = reste.indexOf('=')
        if (egale < 0) return null
        val after = reste.substring(egale + 1).trim()
        if (!after.startsWith("\"")) return null
        val end = after.indexOf('"', 1)
        if (end <= 1) return null
        return after.substring(1, end)
    }

    /**
     * Le chemin d'accès NORMALISÉ d'une entrée (la convention des
     * accesseurs Gradle) : `libs.` + TOUS les tirets de la clé deviennent
     * des points (`androidx-core-ktx` → `libs.androidx.core.ktx`), la
     * clé imbriquée par points (`androidx.core-ktx` sous
     * `[libraries.androidx]` → `libs.androidx.core.ktx`), et la section
     * `plugins` porte son préfixe (`android-application` →
     * `libs.plugins.android.application`).
     */
    private fun buildPath(groupe: String, alias: String, section: String): String {
        val segments = mutableListOf<String>()
        if (groupe.isNotEmpty()) segments.addAll(groupe.split('.'))
        if (section == "plugins") segments.add("plugins")
        segments.add(alias)
        var path = "libs"
        for (segment in segments) {
            path += "." + segment.replace('-', '.')
        }
        return path
    }

    /**
     * Les entrées CANDIDATES d'un accès `libs.…` au préfixe donné : les
     * chemins normalisés qui CONTINUENT le préfixe frappé (chaque
     * segment s'offre : `libs.androidx.|` propose `core`, `appcompat`…
     * ET les groupes plus profonds) — la complétion propose les SEGMENTS
     * suivants, pas les chemins entiers (miroir de la complétion par
     * groupes de la référence).
     *
     * @param entrees les entrées du catalogue ;
     * @param prefixe le préfixe frappé après `libs.` (`androidx.`) ;
     * @return les segments suivants distincts, triés.
     */
    internal fun segmentsFollowing(entries: List<EntryCatalog>, prefix: String): List<String> {
        if (prefix.contains(' ')) return emptyList()
        val prefixNorme = prefix.replace('-', '.')
        val complets = prefixNorme.removeSuffix(".").split('.').filter { it.isNotEmpty() }
        val attendu = complets.joinToString(".")
        val segments = mutableSetOf<String>()
        for (entry in entries) {
            // L'appariement se fait sur le CHEMIN NORMALISÉ (les tirets
            // y valent des points — la convention des accesseurs Gradle :
            // l'alias `androidx-core-ktx` se frappe `libs.androidx.core.ktx`).
            val path = entry.path.removePrefix("libs.")
            if (attendu.isNotEmpty()) {
                if (!path.startsWith("$attendu.")) continue
            }
            val reste = if (attendu.isEmpty()) path else path.removePrefix("$attendu.")
            // Le SEGMENT SUIVANT du chemin normalisé (`libs.|` propose
            // `androidx`, `libs.androidx.|` propose `core` — miroir des
            // accesseurs Gradle, un segment par point).
            reste.substringBefore('.').takeIf { it.isNotEmpty() }?.let { segments.add(it) }
        }
        return segments.sorted()
    }

    /**
     * L'entrée EXACTE d'un accès complet `libs.…` : le chemin normalisé
     * égal (les tirets équivalents aux points — normalisation des deux
     * bords).
     *
     * @param entrees les entrées du catalogue ;
     * @param acces l'accès écrit (`libs.androidx.core.ktx`) ;
     * @return l'entrée exacte ; `null` si l'accès ne désigne AUCUNE
     * entrée (la preuve d'absence sert le diagnostic G6).
     */
    internal fun entryExact(entries: List<EntryCatalog>, acces: String): EntryCatalog? {
        val normalise = acces.removePrefix("libs.")
        return entries.firstOrNull { it.path.removePrefix("libs.") == normalise }
    }

    /**
     * La ligne (0-based) de l'entrée `[versions]` référencée par une
     * entrée (`version.ref`) — la navigation G5 vers la version.
     *
     * @param entrees les entrées du catalogue ;
     * @param reference le nom référencé (`core`) ;
     * @return la ligne de l'entrée `versions` ; `null` si absente.
     */
    internal fun lineVersion(entries: List<EntryCatalog>, reference: String): Int? =
        entries.firstOrNull { it.section == "versions" && it.alias == reference }?.line
}
