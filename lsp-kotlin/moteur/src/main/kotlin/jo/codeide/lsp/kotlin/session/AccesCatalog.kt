// CodeIDE — accès au CATALOGUE Gradle depuis le document .kts (module
// :kotlin, vague V-G — ADR 0130 : lecture disque SANS sync) : la
// complétion des SEGMENTS suivants d'un accès `libs.|`, la navigation
// vers l'entrée du catalogue (G5) et le diagnostic de clé inconnue
// (G6, preuve d'absence par parse). Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Les accès `libs.…` du document `.kts` servis par le catalogue de
 * versions lu du DISQUE (ADR 0130) :
 *
 * - [segmentsAuPoint] (G4) : les SEGMENTS suivants d'un accès
 *   `libs.<préfixe>|` — complétion par groupes, alias exacts du TOML ;
 * - [definitionCatalogue] (G5) : la navigation vers la LIGNE de l'entrée
 *   (`version.ref` → l'entrée `[versions]` pointée) ;
 * - [diagnostics] (G6) : la clé INCONNUE du catalogue — preuve
 *   d'absence par parse (chaque segment d'un accès RESOLU n'existe pas
 *   comme ENTRÉE : seul l'ACCÈS COMPLET se prouve absent), jamais un
 *   diagnostic de version ou de conflit (indémontrables sans sync, G7).
 *
 * Le répertoire du catalogue : le PARENT du document `.kts` (module)
 * puis SA racine (`gradle/libs.versions.toml` de la racine du projet) ;
 * un catalogue absent rend TOUT muet (silence honnête, G4 bornes).
 */
internal object AccesCatalog {

    /**
     * Les SEGMENTS suivants d'un accès `libs.<préfixe>` au point (G4).
     *
     * @param arbre l'arbre du document `.kts` ;
     * @param repertoireModule le répertoire du document (le catalogue s'y
     * cherche, puis à la racine remontée) ;
     * @param deplacement l'offset du caret (dans le préfixe après `libs.`) ;
     * @return les segments suivants (propositions de complétion) ; VIDE
     * sans catalogue ou hors d'un accès `libs.`.
     */
    internal fun segmentsAuPoint(
        tree: KtFile,
        directoryModule: Path?,
        move: Int,
    ): List<String> {
        val prefix = prefixAuPoint(tree, move) ?: return emptyList()
        val entries = catalogOf(directoryModule)
        if (entries.isEmpty()) return emptyList()
        return CatalogGradle.segmentsFollowing(entries, prefix)
    }

    /**
     * La navigation vers l'entrée du catalogue (G5) : la définition d'un
     * accès `libs.…` complet saute à la LIGNE de l'entrée dans le TOML ;
     * une entrée de bibliothèque avec `version.ref` saute à l'entrée
     * `[versions]` pointée.
     *
     * @param arbre l'arbre du document `.kts` ;
     * @param repertoireModule le répertoire du document ;
     * @param cheminCatalogue le chemin du catalogue trouvé (rendu) ;
     * @param deplacement l'offset du caret (dans l'accès) ;
     * @return l'emplacement (uri + plage de la ligne d'entrée) ; `null`
     * sans accès complet résolu.
     */
    internal fun definitionCatalog(
        tree: KtFile,
        directoryModule: Path?,
        pathCatalog: java.util.concurrent.atomic.AtomicReference<String>?,
        move: Int,
    ): LocationKotlin? {
        val acces = accesCouvrant(tree, move) ?: return null
        val entries = catalogOf(directoryModule)
        val entry = CatalogGradle.entryExact(entries, acces) ?: return null
        val file = fileCatalog(directoryModule) ?: return null
        // La ligne : l'entrée, OU l'entrée [versions] référencée (G5).
        val line = entry.versionRef?.let { CatalogGradle.lineVersion(entries, it) }
            ?: entry.line
        pathCatalog?.set(file.toUri().toString())
        return LocationKotlin(
            uri = file.toUri().toString(),
            range = RangeText(line, line),
        )
    }

    /**
     * Les diagnostics de clés INCONNUES du catalogue (G6) : chaque accès
     * `libs.…` COMPLET (au moins deux segments, le dernier frappé) qui ne
     * désigne AUCUNE entrée du catalogue — la preuve d'absence exige le
     * catalogue PARSÉ et l'accès hors préfixe en cours de frappe (un
     * accès PARTIEL n'est jamais signalé — le caret y vit).
     *
     * @param arbre l'arbre du document `.kts` ;
     * @param repertoireModule le répertoire du document ;
     * @param deplacement l'offset du caret (les accès COUVRANT le caret
     * sont en frappe : muets) ;
     * @return les diagnostics `kt.cleCatalogueInconnue` ; VIDE sans
     * catalogue (le silence n'est jamais une preuve, G4).
     */
    internal fun diagnostics(
        tree: KtFile,
        directoryModule: Path?,
        move: Int,
    ): List<DiagnosticKotlin> {
        val entries = catalogOf(directoryModule)
        if (entries.isEmpty()) return emptyList()
        val result = mutableListOf<DiagnosticKotlin>()
        for (acces in accesComplets(tree)) {
            // L'accès en FRAPPE (le caret dedans) reste muet.
            if (move >= acces.second.start && move <= acces.second.end) continue
            if (CatalogGradle.entryExact(entries, acces.first) != null) continue
            result.add(
                DiagnosticKotlin(
                    code = CodeDiagnosticKotlin.KEY_CATALOG_UNKNOWN,
                    severity = SeverityKotlin.WARNING,
                    range = acces.second,
                    message = "La clé « ${acces.first.removePrefix("libs.")} » est inconnue du catalogue de versions",
                    tags = emptyList(),
                    informationsLiees = emptyList(),
                ),
            )
        }
        return result
    }

    // ------------------------------------------------------------------
    // Aides de preuve.
    // ------------------------------------------------------------------

    /** Le préfixe frappé au point : `androidx.` dans `libs.androidx.|`. */
    private fun prefixAuPoint(tree: KtFile, move: Int): String? {
        val (text, _) = accesAuPoint(tree, move) ?: return null
        return text
    }

    /**
     * L'accès `libs.…` au point : le préfixe frappé après `libs.` et la
     * plage de l'accès COMPLET (le texte canonique du sélecteur
     * qualifié débutant par `libs.`).
     */
    private fun accesAuPoint(tree: KtFile, move: Int): Pair<String, RangeText>? {
        var found: Pair<String, RangeText>? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
                node.textCanonique.startsWith("libs.")
            ) {
                // Le PRÉFIXE : le texte après `libs.` jusqu'au caret (la
                // frappe en cours se coupe au caret).
                val text = tree.source
                val cut = text.substring(node.start + "libs.".length, move.coerceAtMost(node.end))
                if (cut.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }) {
                    found = Pair(cut, RangeText(node.start, node.end))
                }
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return found
    }

    /** L'accès `libs.…` COMPLET couvrant le point (le plus EXTÉRIEUR du nid). */
    private fun accesCouvrant(tree: KtFile, move: Int): String? {
        var found: String? = null
        fun walk(node: NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
                node.textCanonique.startsWith("libs.") &&
                node.textCanonique.removePrefix("libs.").contains('.')
            ) {
                // Le PLUS EXTÉRIEUR gagne (le premier trouvé en descente).
                if (found == null) found = node.textCanonique
            }
            node.children.forEach(::walk)
        }
        walk(tree.node)
        return found
    }

    /**
     * Les accès `libs.…` COMPLETS du document (texte + plage) : l'accès
     * le plus EXTÉRIEUR d'un nid (l'expression `libs.a.b.c` se parse en
     * DOT_QUALIFIED imbriqués — `libs.a.b` vit DANS `libs.a.b.c` : seul
     * le PORTANT EXTERNE est l'accès ; les PARTIELS internes ne sont pas
     * des accès du document).
     */
    private fun accesComplets(tree: KtFile): List<Pair<String, RangeText>> {
        val acces = mutableListOf<Pair<String, RangeText>>()
        fun walk(node: NodeTree, inAcces: Boolean) {
            if (node.kind == KtNodeTypes.DOT_QUALIFIED_EXPRESSION &&
                node.textCanonique.startsWith("libs.") &&
                !inAcces
            ) {
                val suffix = node.textCanonique.removePrefix("libs.")
                if (suffix.isNotEmpty()) {
                    acces.add(Pair(node.textCanonique, RangeText(node.start, node.end)))
                    node.children.forEach { walk(it, true) }
                    return
                }
            }
            node.children.forEach { walk(it, inAcces) }
        }
        walk(tree.node, false)
        return acces
    }

    /** Les entrées du catalogue du répertoire (module puis racine remontée). */
    private fun catalogOf(directoryModule: Path?): List<EntryCatalog> {
        if (directoryModule == null) return emptyList()
        // Le catalogue du module d'abord, puis la racine du PROJET Gradle
        // (le parent qui porte `settings.gradle.kts` — la convention).
        val direct = CatalogGradle.lire(directoryModule)
        if (direct.isNotEmpty()) return direct
        var dir: Path? = directoryModule
        var counter = 0
        while (dir != null && counter < 8) {
            dir = dir.parent
            counter++
            if (dir == null) break
            val trial = CatalogGradle.lire(dir)
            if (trial.isNotEmpty()) return trial
        }
        return emptyList()
    }

    /** Le fichier catalogue du répertoire (module puis racine remontée). */
    private fun fileCatalog(directoryModule: Path?): Path? {
        if (directoryModule == null) return null
        val gradle = directoryModule.resolve("gradle").resolve("libs.versions.toml")
        val root = directoryModule.resolve("libs.versions.toml")
        if (java.nio.file.Files.isRegularFile(gradle)) return gradle
        if (java.nio.file.Files.isRegularFile(root)) return root
        var dir: Path? = directoryModule
        var counter = 0
        while (dir != null && counter < 8) {
            dir = dir.parent
            counter++
            if (dir == null) break
            val g = dir.resolve("gradle").resolve("libs.versions.toml")
            if (java.nio.file.Files.isRegularFile(g)) return g
        }
        return null
    }
}
