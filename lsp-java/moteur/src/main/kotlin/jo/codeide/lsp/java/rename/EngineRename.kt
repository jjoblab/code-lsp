package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.navigation.KeyUsages
import jo.codeide.lsp.java.navigation.CollectorSymbol
import jo.codeide.lsp.java.navigation.IndexWordsSources
import jo.codeide.lsp.java.navigation.NatureSymbol
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.applyEdits
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.ImportReference
import org.eclipse.jdt.internal.compiler.lookup.Binding
import org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope
import org.eclipse.jdt.internal.compiler.lookup.ImportBinding
import org.eclipse.jdt.internal.compiler.lookup.LocalVariableBinding
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Le moteur de renommage par PHASES (étage N5 — cahier fiches 026 et
 * 061, design intégré ADR 0014 : « protocole de phases du rename —
 * prepare / usage / conflicts / exec »).
 *
 * Les phases, chacune observable et testable isolément :
 *
 *  1. **PREPARE** — [cibleA] : identification du symbole au caret par
 *     BINDINGS (la clé structurelle « method:paquet.Classe.nom( » /
 *     « field:paquet.Classe.nom » / « type:paquet.Nom » isole les
 *     homonymes) ; le constructeur vise le TYPE ; un segment d'import
 *     est une cible comme une autre.
 *  2. **USAGES** — [renommageProjet] : la collecte EXHAUSTIVE des
 *     occurrences à retoucher (déclaration + usages simples et
 *     qualifiés + IMPORTS + constructeurs pour un type), multi-fichiers
 *     par l'index de mots (le chemin chaud ne traverse JAMAIS
 *     l'arborescence — l'oracle [renommageProjetParBalayageComplet]
 *     vérifie le rappel = 100 %) ; les LOCALES court-circuitent le
 *     balayage (file-local).
 *  3. **CONFLITS** — [conflits] : la liste TYPÉE de collisions
 *     (identifiant invalide, nom pris, masquage, override non suivi,
 *     référence brisée par re-résolution de l'aperçu) — le renommage
 *     « sûr » de l'ADR 0014 : détecter AVANT écriture, décider côté
 *     client (le moteur ne décide JAMAIS à la place de l'utilisateur).
 *  4. **EXÉCUTION** — [editions] puis [apercu] : les éditions exactes
 *     (une par occurrence, le jeton remplacé par le nouveau nom) et
 *     l'APERÇU — preview = résultat (le modèle serveur-calcule /
 *     client-applique est conservé : le moteur n'écrit JAMAIS sur le
 *     disque, l'undo appartient au client).
 *
 * Le renommage des OVERRIDES est opt-in explicite ([suivreOverrides]
 * = false par défaut — comportement volontaire documenté ADR 0014) :
 * par défaut, les déclarations outrépassées dans les sous-types
 * gardent l'ancien nom et sont SIGNALÉES comme collisions typées.
 *
 * @param racines les racines sources du projet.
 * @param indexMots l'index de mots des sources (candidats, fraîcheur).
 * @param resoudre résout une unité (chemin logique, texte) en arbre bindé.
 * @param diagnostiquer diagnostique une unité (chemin logique, texte) —
 *   l'oracle de re-résolution de la phase conflits.
 * @param localiser localise le fichier source d'un FQN (annuaire de
 *   noms) — sert la phase conflits à analyser le type DÉCLARANT même
 *   quand il vit dans un autre fichier.
 */
public class EngineRename(
    private val roots: List<Path>,
    private val indexWords: IndexWordsSources,
    private val resolve: (String, String) -> CompilationUnitDeclaration?,
    private val diagnose: (String, String) -> List<Diagnostic>,
    private val locate: (String) -> Path?,
) {

    // ------------------------------------------------------------------ //
    // Phase 1 — PREPARE : la cible au caret
    // ------------------------------------------------------------------ //

    /**
     * La cible de renommage au caret (fiche 026) : le symbole identifié
     * par bindings — nom actuel, genre, clé structurelle, périmètre.
     *
     * Cas particuliers (fiche 026) : le nom d'un CONSTRUCTEUR vise le
     * TYPE ; un segment d'IMPORT vise le type (ou le membre importé
     * statiquement) ; une LOCALE est file-local.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte Java complet (tampon ouvert).
     * @param offset la position du caret.
     * @return la cible, ou null (caret hors identifiant renommable).
     */
    public fun targetA(path: String, source: String, offset: Int): TargetRename? {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return null
        val collector = CollectorTargetRename(source, offset, linksDImports(tree))
        ReadAst.traverseResilient(tree, collector)
        val symbol = collector.symbol() ?: return null
        return describeTarget(symbol, source)
    }

    /** Traduit le symbole interne en cible publique (clé structurelle fiche 026). */
    private fun describeTarget(symbol: jo.codeide.lsp.java.navigation.SymbolAuCaret, source: String): TargetRename? {
        val name = textRange(source, symbol.token) ?: return null
        val (kind, key) = when (symbol.nature) {
            NatureSymbol.LOCALE -> KindTargetRename.LOCALE to null
            NatureSymbol.FIELD -> {
                val c = symbol.keyUsages as? KeyUsages.Field ?: return null
                KindTargetRename.FIELD to "field:${c.fqnOwner}.${c.name}"
            }
            NatureSymbol.METHOD -> {
                val m = symbol.keyUsages as? KeyUsages.Method ?: return null
                KindTargetRename.METHOD to "method:${m.fqnOwner}.${m.selector}("
            }
            NatureSymbol.TYPE -> {
                val t = symbol.keyUsages as? KeyUsages.Type ?: return null
                KindTargetRename.TYPE to "type:${t.fqn}"
            }
        }
        return TargetRename(
            nameCurrent = name,
            kind = kind,
            keyStructural = key,
            fileLocal = kind == KindTargetRename.LOCALE,
            token = symbol.token,
        )
    }

    // ------------------------------------------------------------------ //
    // Phase 2 — USAGES : les occurrences à retoucher
    // ------------------------------------------------------------------ //

    /**
     * Les occurrences du renommage, par fichier (fiche 026 :
     * `renameProject`) — EXHAUSTIF sur les racines : la déclaration, les
     * usages simples et qualifiés, et pour un TYPE les imports et
     * constructeurs compris. Les fichiers sans occurrence sont ABSENTS
     * de la sortie ; les homonymes d'une autre classe ne sont jamais
     * retouchés (clé de binding).
     *
     * Une LOCALE court-circuite le balayage projet : la map contient
     * alors UNE seule entrée (le fichier courant).
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert — prime sur le disque).
     * @param offset la position du caret.
     * @param suivreOverrides suivre les déclarations outrépassées dans
     *   les sous-types (opt-in explicite, faux par défaut — ADR 0014).
     * @return la map triée fichier → occurrences (triées par offset).
     */
    public fun renameProject(
        path: String,
        source: String,
        offset: Int,
        followOverrides: Boolean = false,
    ): Map<String, List<OccurrenceRename>> {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyMap()
        val symbol = symbolA(tree, source, offset) ?: return emptyMap()
        return occurrences(path, source, tree, symbol, followOverrides, scanIndexe = true)
    }

    /**
     * L'ORACLE du banc : les occurrences par BALAYAGE COMPLET des
     * racines (toutes les sources résolues, même correspondance par
     * clé) — le rappel de [renommageProjet] est mesuré CONTRE cette
     * map. Ce chemin traverse exprès l'arborescence : il n'est JAMAIS
     * sur le chemin chaud.
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert).
     * @param offset la position du caret.
     * @return la map exhaustive (même forme que [renommageProjet]).
     */
    public fun renameProjectPerScanComplet(
        path: String,
        source: String,
        offset: Int,
    ): Map<String, List<OccurrenceRename>> {
        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyMap()
        val symbol = symbolA(tree, source, offset) ?: return emptyMap()
        return occurrences(path, source, tree, symbol, followOverrides = false, scanIndexe = false)
    }

    /** Le symbole au caret d'un arbre déjà résolu. */
    private fun symbolA(
        tree: CompilationUnitDeclaration,
        source: String,
        offset: Int,
    ): jo.codeide.lsp.java.navigation.SymbolAuCaret? {
        val collector = CollectorTargetRename(source, offset, linksDImports(tree))
        ReadAst.traverseResilient(tree, collector)
        return collector.symbol()
    }

    /**
     * La collecte commune des occurrences : le document courant (source
     * DONNÉE — l'overlay tampons-ouverts prime sur le disque) puis les
     * autres fichiers — candidats de l'index de mots (chemin chaud) ou
     * toutes les sources (oracle).
     */
    private fun occurrences(
        path: String,
        source: String,
        tree: CompilationUnitDeclaration,
        symbol: jo.codeide.lsp.java.navigation.SymbolAuCaret,
        followOverrides: Boolean,
        scanIndexe: Boolean,
    ): Map<String, List<OccurrenceRename>> {
        val pathCurrent = fileCurrent(path)?.toString() ?: path
        val result = HashMap<String, MutableList<OccurrenceRename>>()

        // LOCALE : périmètre de l'unité courante (identité de binding),
        // court-circuit du balayage projet (fiche 026).
        if (symbol.nature == NatureSymbol.LOCALE) {
            val locale = symbol.bindingEcj as? LocalVariableBinding ?: return emptyMap()
            val collector = CollectorOccurrencesRename(source, null, locale)
            ReadAst.traverseResilient(tree, collector)
            val list = collector.occurrences.map { OccurrenceRename(it.range, it.isDeclaration) }
            if (list.isNotEmpty()) result[pathCurrent] = list.toMutableList()
            return trier(result)
        }

        val key = symbol.keyUsages ?: return emptyMap()
        val word = wordOf(key)

        // Document courant : la source DONNÉE (overlay).
        run {
            val collector = CollectorOccurrencesRename(source, key, null, followOverrides, linksDImports(tree))
            ReadAst.traverseResilient(tree, collector)
            val list = collector.occurrences.map { OccurrenceRename(it.range, it.isDeclaration) }
            if (list.isNotEmpty()) result[pathCurrent] = list.toMutableList()
        }

        // Autres fichiers : candidats de l'index (chemin chaud) ou
        // toutes les sources (oracle), texte disque.
        val diskCurrent = fileCurrent(path)
        val files = if (scanIndexe) indexWords.filesFor(word) else scanSources()
        for (file in files) {
            if (diskCurrent != null && file == diskCurrent) continue // déjà servi (overlay)
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            val treeFile = runCatching { resolve(file.toString(), text) }.getOrNull() ?: continue
            val collector = CollectorOccurrencesRename(text, key, null, followOverrides, linksDImports(treeFile))
            ReadAst.traverseResilient(treeFile, collector)
            val list = collector.occurrences.map { OccurrenceRename(it.range, it.isDeclaration) }
            if (list.isNotEmpty()) result[file.toString()] = list.toMutableList()
        }
        return trier(result)
    }

    /** Trie la sortie : fichiers croissants, occurrences par offset croissant. */
    private fun trier(raw: Map<String, List<OccurrenceRename>>): Map<String, List<OccurrenceRename>> {
        val triee = java.util.TreeMap<String, List<OccurrenceRename>>()
        for ((file, list) in raw) {
            triee[file] = list.sortedBy { it.range.startOffset }
        }
        return triee
    }

    // ------------------------------------------------------------------ //
    // Phase 3 — CONFLITS : les collisions typées
    // ------------------------------------------------------------------ //

    /**
     * Les collisions typées du renommage proposé (ADR 0014 : « liste
     * typée de collisions ») — détectées AVANT écriture :
     *
     *  - [GenreConflit.IDENTIFIANT_INVALIDE] : mot-clé ou identifiant
     *    Java illégal (garde statique) ;
     *  - [GenreConflit.NOM_PRIS] : le nouveau nom est déjà porté par un
     *    membre du type déclarant (tout genre confondu), par une locale
     *    du périmètre (locale) ou par un type de la même unité (type) ;
     *  - [GenreConflit.MASQUAGE] : le renommé masquerait (ou serait
     *    masqué par) une entité visible du périmètre — Java l'autorise,
     *    le moteur le signale ;
     *  - [GenreConflit.OVERRIDE_NON_SUIVI] : une méthode outrépassée
     *    dans un sous-type garde l'ancien nom (opt-in non armé) — son
     *    `@Override` devient faux ;
     *  - [GenreConflit.REFERENCE_BRISE] / [GenreConflit.CASSURE] :
     *    diagnostics NOUVEAUX sur l'aperçu du fichier courant (re-
     *    résolution) quand le renommage est confiné à ce fichier.
     *
     * La re-résolution multi-fichiers complète attend l'overlay
     * tampons-ouverts de la couche LSP (étage N8) : les conflits
     * croix-fichiers sont couverts par l'analyse statique ci-dessus
     * (noms du déclarant, overrides) et l'exhaustivité des occurrences
     * (l'oracle du banc).
     *
     * @param chemin le chemin logique du document interrogé.
     * @param source le texte du document (tampon ouvert).
     * @param offset la position du caret.
     * @param nouveauNom le nom proposé.
     * @param suivreOverrides suivre les overrides (opt-in — supprime la
     *   collision OVERRIDE_NON_SUIVI en retouchant les déclarations).
     * @return les collisions typées (vide = renommage sûr).
     */
    public fun conflicts(
        path: String,
        source: String,
        offset: Int,
        newName: String,
        followOverrides: Boolean = false,
    ): List<ConflictRename> {
        // Garde statique : identifiant Java valide, hors mot-clé.
        if (!isIdentifiantValid(newName)) {
            return listOf(
                ConflictRename(
                    KindConflict.IDENTIFIANT_INVALID,
                    "« $newName » n'est pas un identifiant Java valide (mot-clé compris)",
                ),
            )
        }

        val tree = runCatching { resolve(path, source) }.getOrNull() ?: return emptyList()
        val collectorTarget = CollectorTargetRename(source, offset, linksDImports(tree))
        ReadAst.traverseResilient(tree, collectorTarget)
        val symbol = collectorTarget.symbol() ?: return emptyList()
        val target = describeTarget(symbol, source) ?: return emptyList()

        // Renommer au même nom : aucune collision (éditions identités).
        if (target.nameCurrent == newName) return emptyList()

        // Phase USAGES réutilisée : les occurrences à retoucher.
        val perFile = occurrences(path, source, tree, symbol, followOverrides, scanIndexe = true)
        val pathCurrent = fileCurrent(path)?.toString() ?: path
        val conflicts = ArrayList<ConflictRename>()

        // --- périmètre déclarant : noms pris, masquages, overrides ---
        conflicts.addAll(conflictsOfPerimetre(path, source, tree, symbol, target, newName, pathCurrent, perFile, followOverrides))

        // --- re-résolution de l'aperçu (renommage confiné au fichier courant) ---
        val confine = perFile.keys.all { it == pathCurrent }
        if (confine && perFile.isNotEmpty()) {
            conflicts.addAll(conflictsOfReResolution(path, source, target.nameCurrent, newName, perFile[pathCurrent] ?: emptyList(), conflicts))
        }
        return conflicts
    }

    /**
     * Les collisions du périmètre déclarant (analyse statique par
     * bindings) : noms déjà pris, masquages légaux mais surprenants,
     * overrides non suivis — le corpus doré « 0 conflit manqué ».
     */
    private fun conflictsOfPerimetre(
        path: String,
        source: String,
        tree: CompilationUnitDeclaration,
        symbol: jo.codeide.lsp.java.navigation.SymbolAuCaret,
        target: TargetRename,
        newName: String,
        pathCurrent: String,
        perFile: Map<String, List<OccurrenceRename>>,
        followOverrides: Boolean,
    ): List<ConflictRename> {
        val conflicts = ArrayList<ConflictRename>()

        // L'unité déclarante : l'arbre courant s'il porte la déclaration
        // du type déclarant, sinon le fichier localisé par l'annuaire.
        val fqnDeclaring = symbol.fqnOwner
        var unitDeclaring = tree
        var pathDeclaring = pathCurrent
        var sourceDeclaring = source
        if (symbol.nature != NatureSymbol.LOCALE && fqnDeclaring != null && !declareType(tree, fqnDeclaring)) {
            val file = runCatching { locate(fqnDeclaring) }.getOrNull()
            if (file != null) {
                val text = try {
                    file.readText()
                } catch (_: Exception) {
                    null
                }
                if (text != null) {
                    val treeDecl = runCatching { resolve(file.toString(), text) }.getOrNull()
                    if (treeDecl != null) {
                        unitDeclaring = treeDecl
                        pathDeclaring = file.toString()
                        sourceDeclaring = text
                    }
                }
            }
        }

        val analysis = AnalyzerPerimetres(sourceDeclaring, symbol)
        ReadAst.traverseResilient(unitDeclaring, analysis)

        when (symbol.nature) {
            NatureSymbol.LOCALE -> {
                // Noms pris dans la méthode hôte ; champs masqués.
                val host = analysis.methodHost ?: return conflicts
                for ((name, range) in analysis.localesOfTheMethod(host)) {
                    if (name == newName) {
                        conflicts += ConflictRename(
                            KindConflict.NAME_PRIS,
                            "« $newName » est déjà une locale du périmètre",
                            pathDeclaring, range,
                        )
                    }
                }
                for ((name, range) in analysis.membersOfTypeEnglobant(host)) {
                    if (name == newName) {
                        conflicts += ConflictRename(
                            KindConflict.MASKING,
                            "la locale renommée « $newName » masquerait le champ du type englobant",
                            pathDeclaring, range,
                        )
                    }
                }
            }
            NatureSymbol.FIELD -> {
                val field = symbol.keyUsages as? KeyUsages.Field
                if (field != null) {
                    for ((name, range) in analysis.membersOfTheClass(field.fqnOwner)) {
                        if (name == newName) {
                            conflicts += ConflictRename(
                                KindConflict.NAME_PRIS,
                                "« $newName » est déjà porté par un membre de ${field.fqnOwner}",
                                pathDeclaring, range,
                            )
                        }
                    }
                    for ((name, range) in analysis.localesSomeMethodsOf(field.fqnOwner)) {
                        if (name == newName) {
                            conflicts += ConflictRename(
                                KindConflict.MASKING,
                                "le champ renommé « $newName » serait masqué par une locale",
                                pathDeclaring, range,
                            )
                        }
                    }
                }
            }
            NatureSymbol.METHOD -> {
                val method = symbol.keyUsages as? KeyUsages.Method
                if (method != null) {
                    for ((name, range) in analysis.membersOfTheClass(method.fqnOwner)) {
                        if (name == newName) {
                            conflicts += ConflictRename(
                                KindConflict.NAME_PRIS,
                                "« $newName » est déjà porté par un membre de ${method.fqnOwner}",
                                pathDeclaring, range,
                            )
                        }
                    }
                }
            }
            NatureSymbol.TYPE -> {
                for ((name, range) in analysis.typesOfLUnit()) {
                    if (name == newName) {
                        conflicts += ConflictRename(
                            KindConflict.NAME_PRIS,
                            "« $newName » est déjà un type de l'unité",
                            pathDeclaring, range,
                        )
                    }
                }
            }
        }

        // Overrides non suivis (opt-in désarmé) : les déclarations
        // outrépassées des sous-types gardent l'ancien nom.
        if (symbol.nature == NatureSymbol.METHOD && !followOverrides) {
            val method = symbol.keyUsages as? KeyUsages.Method
            if (method != null) {
                conflicts += conflictsOverridesNonSuivis(path, source, pathCurrent, method)
            }
        }
        return conflicts
    }

    /**
     * Les déclarations outrépassées dans les sous-types (même sélecteur,
     * même arité, type déclarant sous-type de la base) : elles gardent
     * l'ancien nom quand l'opt-in n'est pas armé.
     */
    private fun conflictsOverridesNonSuivis(
        path: String,
        source: String,
        pathCurrent: String,
        method: KeyUsages.Method,
    ): List<ConflictRename> {
        val conflicts = ArrayList<ConflictRename>()
        val diskCurrent = fileCurrent(path)

        fun visit(pathFile: String, textFile: String) {
            val treeFile = runCatching { resolve(pathFile, textFile) }.getOrNull() ?: return
            val hunter = HunterOverrides(method.selector, method.nbParameters, method.fqnOwner, textFile)
            ReadAst.traverseResilient(treeFile, hunter)
            for (trouveau in hunter.trouvailles) {
                conflicts += ConflictRename(
                    KindConflict.OVERRIDE_NON_SUIVI,
                    "« ${method.selector} » est outrépassée dans un sous-type et ne sera PAS suivie — son @Override devient faux (opt-in explicite requis)",
                    pathFile, trouveau,
                )
            }
        }

        visit(pathCurrent, source)
        for (file in indexWords.filesFor(method.selector)) {
            if (diskCurrent != null && file == diskCurrent) continue
            val text = try {
                file.readText()
            } catch (_: Exception) {
                continue
            }
            visit(file.toString(), text)
        }
        return conflicts
    }

    /**
     * La re-résolution de l'APERÇU (famille « prototype re-résolu » de
     * l'étude D10) : les diagnostics NOUVEAUX après renommage du fichier
     * courant — référence brisée, cassure résiduelle.
     */
    private fun conflictsOfReResolution(
        path: String,
        source: String,
        oldName: String,
        newName: String,
        occurrences: List<OccurrenceRename>,
        dejaKnown: List<ConflictRename>,
    ): List<ConflictRename> {
        val editsCurrent = edits(newName, occurrences)
        val previewCurrent = preview(source, editsCurrent)
        val before = runCatching { diagnose(path, source) }.getOrDefault(emptyList())
        val after = runCatching { diagnose(path, previewCurrent) }.getOrDefault(emptyList())
        val fingerprintsBefore = before.map { fingerprint(it) }.toSet()
        val conflicts = ArrayList<ConflictRename>()
        for (diagnostic in after) {
            if (diagnostic.severity != jo.codeide.lsp.java.diagnostics.Severity.ERROR) continue
            if (fingerprint(diagnostic) in fingerprintsBefore) continue
            val range = diagnostic.range
            // Doublon d'un conflit statique déjà rendu (même plage) : le
            // genre statique, plus précis, prime.
            if (dejaKnown.any { it.range == range }) continue
            val message = diagnostic.message.lowercase()
            val kind = when {
                "duplicate" in message -> KindConflict.NAME_PRIS
                "cannot be resolved" in message || "ambiguous" in message -> KindConflict.REFERENCE_BRISE
                else -> KindConflict.CASSURE
            }
            val label = when (kind) {
                KindConflict.NAME_PRIS -> "« $newName » duplique une déclaration après renommage de « $oldName »"
                KindConflict.REFERENCE_BRISE -> "une référence ne résout plus après renommage de « $oldName » en « $newName »"
                else -> "cassure après renommage de « $oldName » en « $newName » : ${diagnostic.message}"
            }
            conflicts += ConflictRename(kind, label, path, range)
        }
        return conflicts
    }

    /** L'empreinte d'un diagnostic (parité avant/après). */
    private fun fingerprint(diagnostic: Diagnostic): Triple<String, String, Int> =
        Triple(diagnostic.message, diagnostic.code ?: "", diagnostic.range.startOffset)

    /** Vrai ssi l'unité déclare le type portant ce FQN complet. */
    private fun declareType(tree: CompilationUnitDeclaration, fqn: String): Boolean {
        val verificateur = object : ReadAst.VisitorResilient() {
            var found = false
            override fun visitType(node: org.eclipse.jdt.internal.compiler.ast.TypeDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?): Boolean {
                val b = try { node.binding } catch (_: Exception) { null }
                if (b is org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding && fqnCompletOfType(b) == fqn) found = true
                return true
            }
        }
        ReadAst.traverseResilient(tree, verificateur)
        return verificateur.found
    }

    /** Vrai ssi le nom est un identifiant Java valide, hors mot-clé. */
    private fun isIdentifiantValid(name: String): Boolean =
        name.isNotEmpty() &&
            Character.isJavaIdentifierStart(name[0]) &&
            name.drop(1).all { Character.isJavaIdentifierPart(it) } &&
            name !in WORDS_KEYS

    /** Les mots-clés de la grammaire Java (garde IDENTIFIANT_INVALIDE). */
    private companion object {
        val WORDS_KEYS: Set<String> = java.util.Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while",
            "true", "false", "null",
        )
    }

    // ------------------------------------------------------------------ //
    // Phase 4 — EXÉCUTION : éditions et aperçu
    // ------------------------------------------------------------------ //

    /**
     * Les éditions d'un renommage (une par occurrence) : le JETON est
     * remplacé EXACTEMENT par le nouveau nom — plages disjointes en
     * offsets croissants (contrat [appliquerEditions]).
     *
     * @param nouveauNom le nouveau nom.
     * @param occurrences les occurrences retouchées (un seul fichier).
     * @return les éditions triées par offset croissant.
     */
    public fun edits(newName: String, occurrences: List<OccurrenceRename>): List<EditText> =
        occurrences
            .map { EditText(it.range.startOffset, it.range.endOffset - it.range.startOffset, newName) }
            .sortedBy { it.offset }

    /**
     * L'APERÇU du renommage (preview = résultat, ADR 0014) : la source
     * APRÈS application des éditions — le moteur n'écrit jamais sur le
     * disque, l'aperçu est la preuve que la prévisualisation et le
     * résultat coïncident.
     *
     * @param source la source originale du fichier.
     * @param editions les éditions du renommage pour CE fichier.
     * @return la source previewée.
     */
    public fun preview(source: String, edits: List<EditText>): String = applyEdits(source, edits)

    // ------------------------------------------------------------------ //
    // Outils internes
    // ------------------------------------------------------------------ //

    /** Le mot-indexable d'une clé (sélecteur, nom de champ, nom simple). */
    private fun wordOf(key: KeyUsages): String = when (key) {
        is KeyUsages.Method -> key.selector
        is KeyUsages.Field -> key.name
        is KeyUsages.Type -> key.fqn.substringAfterLast('.').substringAfterLast('$')
    }

    /** Le texte exact d'une plage (null si hors bornes). */
    private fun textRange(source: String, range: TextRange): String? = try {
        if (range.startOffset >= 0 && range.endOffset <= source.length && range.startOffset < range.endOffset) {
            source.substring(range.startOffset, range.endOffset)
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

    /** Le fichier disque d'un chemin logique (null si purement en mémoire). */
    internal fun fileCurrent(path: String): Path? {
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

    /** L'énumération complète des sources (balayage de l'ORACLE seulement). */
    private fun scanSources(): List<Path> {
        val files = ArrayList<Path>()
        for (root in roots) {
            if (!Files.isDirectory(root)) continue
            try {
                Files.walk(root).use { stream ->
                    stream.filter { it.fileName?.toString()?.endsWith(".java") == true }.forEach { files.add(it) }
                }
            } catch (_: Exception) {
                // Racine illisible écartée.
            }
        }
        return files.sorted()
    }

    /**
     * Les liaisons import ↔ ImportBinding d'une unité résolue : la
     * fenêtre des segments d'import sur leurs bindings (type importé,
     * membre importé statiquement) — null si le scope est muet.
     */
    internal fun linksDImports(tree: CompilationUnitDeclaration): Map<ImportReference, ImportBinding> {
        val links = HashMap<ImportReference, ImportBinding>()
        runCatching {
            val scope: CompilationUnitScope? = tree.scope
            val imports: Array<ImportBinding>? = scope?.imports
            if (imports != null) {
                for (link in imports) {
                    if (link != null && link.reference != null) {
                        links[link.reference] = link
                    }
                }
            }
        }
        return links
    }
}
