package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.applyEdits
import java.nio.file.Files
import java.nio.file.Path

/**
 * Socle du banc d'incohérences P1–P8 (mission « niveau Android Studio », vague 0 —
 * prompt §4.3, ADR 0030).
 *
 * **Rôle** : outiller la mesure des PROPRIÉTÉS du moteur (pas seulement des cas
 * dorés) : chaque propriété P1–P8 est jouée sur des sources réelles et historiques
 * de frappe, et ses violations sont **collectées et classées par cause racine** —
 * la matière première des ADR (0025 notamment).
 *
 * **Mode de fonctionnement (convention d'honnêteté)** :
 *  - les invariants DÉJÀ garantis par le cahier (fiches 013/014…) sont **assertés
 *    durs** (CI rouge si rompus) ;
 *  - les propriétés NON encore garanties (écarts G-002/G-003/G-004…) sont
 *    **mesurées et rapportées** : les violations s'impriment dans les logs de test
 *    avec leur cause racine et servent de **baseline d'écart** ;
 *  - la propriété système `banc.coherence.strict` (ou la variable d'environnement
 *    `BANC_COHERENCE_STRICT`) **escalade toutes les violations en échecs** — c'est
 *    le mode qui sera activé par la vague V-A (plan 04) au fil des correctifs.
 *
 * **Corpus réel** : la variable d'environnement `CORPUS_ANDROID` (ou la propriété
 * `corpus.android`) désigne le répertoire du corpus des 5 projets (téléchargé par
 * `lsp-java/scripts/telecharger-corpus-android.sh`) ; les propriétés P3/P4/P7 sur corpus
 * ne se jouent que si des manifestes de préparation existent
 * (`<repertoire>/prepares/<projet>.manifeste` — voir
 * `lsp-java/bancs/corpus-android/LISEZMOI.md`). Sans corpus, les tests de corpus sont
 * **ignorés avec la raison affichée** (jamais un vert silencieux).
 */
internal object SocleConsistency {

    /** Le mode strict (escalade des violations en échecs). */
    internal val STRICT: Boolean =
        System.getProperty("banc.coherence.strict")?.toBoolean()
            ?: System.getenv("BANC_COHERENCE_STRICT")?.toBoolean()
            ?: false

    /** Le répertoire du corpus réel (null = absent). */
    internal val corpusAndroid: Path? =
        System.getProperty("corpus.android")?.let(Path::of)
            ?: System.getenv("CORPUS_ANDROID")?.let(Path::of)

    /**
     * Une violation de propriété : la description factuelle + la cause racine
     * pressentie (renvoi aux hypothèses H# de l'audit et aux écarts G-###).
     */
    internal data class Violation(
        val property: String,
        val description: String,
        val causeRoot: String,
    )

    /** Le rapport d'une propriété : violations + compteurs. */
    internal class Report(
        val property: String,
        val resume: String,
    ) {
        private val violations = mutableListOf<Violation>()
        private var measures = 0

        /** Le nombre de violations enregistrées (pour les métriques FP/1 000 lignes). */
        val nbViolations: Int
            get() = violations.size

        /** Enregistre une mesure réussie (sans violation). */
        fun measure() {
            measures++
        }

        /** Enregistre une violation avec sa cause racine. */
        fun violate(description: String, causeRoot: String) {
            violations.add(Violation(property, description, causeRoot))
        }

        /** Clôture le rapport : imprime le bilan ; en mode strict, échoue. */
        fun close(context: String) {
            if (violations.isEmpty()) {
                println("[$property] $context — $resume : 0 violation sur $measures mesures (baseline tenue)")
                return
            }
            println(
                "[$property] $context — $resume : ${violations.size} violation(s) sur $measures mesures " +
                    "(BASELINE D'ÉCART — à corriger, cf. cause racine) :",
            )
            violations.forEachIndexed { index, violation ->
                println("[$property]   ${index + 1}. ${violation.description} — cause racine : ${violation.causeRoot}")
            }
            if (STRICT) {
                val first = violations.first()
                throw AssertionError(
                    "[$property] mode STRICT : ${violations.size} violation(s). Première : " +
                        "${first.description} (cause racine : ${first.causeRoot})",
                )
            }
        }
    }

    /** Les erreurs d'une liste de diagnostics. */
    internal fun errors(diagnostics: List<Diagnostic>): List<Diagnostic> =
        diagnostics.filter { it.severity == Severity.ERROR }

    /** L'empreinte comparable d'un diagnostic (sévérité, code, message, plage). */
    internal fun fingerprint(d: Diagnostic): String =
        "${d.severity}|${d.code}|${d.message}|${d.range.startOffset}-${d.range.endOffset}"

    /** Compare deux listes (équivalence stricte fiche 014) et rend les différences. */
    internal fun differences(subTest: List<Diagnostic>, witness: List<Diagnostic>): List<String> {
        val differences = mutableListOf<String>()
        if (subTest.size != witness.size) {
            differences.add(
                "tailles différentes : sous-test ${subTest.size} contre témoin ${witness.size} " +
                    "(sous-test : ${subTest.joinToString { fingerprint(it) }} ; témoin : ${witness.joinToString { fingerprint(it) }})",
            )
            return differences
        }
        val a = subTest.map(::fingerprint)
        val b = witness.map(::fingerprint)
        for (i in a.indices) {
            if (a[i] != b[i]) {
                differences.add("diagnostic #$i divergent : « ${a[i]} » contre « ${b[i]} »")
            }
        }
        return differences
    }

    /** Un diagnostic « de résolution » (cannot be resolved…) — le vrai faux positif. */
    internal fun isErrorOfResolution(d: Diagnostic): Boolean {
        val message = d.message.lowercase()
        return message.contains("cannot be resolved") ||
            message.contains("does not exist") ||
            message.contains("cannot find")
    }

    /**
     * Insère une suggestion de complétion comme le ferait un client LSP standard :
     * remplace le préfixe tapé par le texte d'insertion, applique les éditions
     * additionnelles (imports — fiche 029) en une seule passe d'éditions
     * disjointes.
     *
     * @param source la source originale.
     * @param caret l'offset du caret (fin du préfixe).
     * @param longueurPrefixe la longueur du mot tapé (0 = insertion pure).
     * @param texteInsertion le texte inséré (label ou snippet).
     * @param editionsAdditionnelles les éditions additionnelles de l'item.
     * @return la source résultat.
     */
    internal fun insertSuggestion(
        source: String,
        caret: Int,
        lengthPrefix: Int,
        textInsertion: String,
        editsAdditional: List<EditText> = emptyList(),
    ): String {
        val edits = buildList {
            add(EditText(caret - lengthPrefix, lengthPrefix, textInsertion))
            addAll(editsAdditional)
        }
        return applyEdits(source, edits)
    }

    /** La longueur du préfixe tapé avant un offset (identifiants Java). */
    internal fun lengthPrefixAuCaret(source: String, caret: Int): Int {
        var start = caret
        while (start > 0 && source[start - 1].isJavaIdentifierPart()) start--
        return caret - start
    }

    /** L'offset d'une occurrence de mot (0 = première). */
    internal fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
        var position = -1
        repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
        return position
    }

    /** Un moteur témoin NEUF (diagnose complet, aucun mémo). */
    internal fun witnessNeuf(): JavaEngine = JavaEngine()

    /**
     * Un répertoire temporaire de projet (racines sources) — utilisé par P7/P8 pour
     * les scénarios inter-fichiers. Supprimé à la fin du test par l'appelant.
     */
    internal fun projectTemporary(files: Map<String, String>): Path {
        val root = Files.createTempDirectory("banc-coherence")
        files.forEach { (pathRelative, contenu) ->
            val target = root.resolve(pathRelative)
            Files.createDirectories(target.parent)
            Files.writeString(target, contenu)
        }
        return root
    }

    // =====================================================================
    // V-A2 — Corpus réel : montage des manifestes de préparation (ADR 0030,
    // lsp-java/bancs/corpus-android/LISEZMOI.md §2). Format du manifeste (une entrée
    // par ligne, chemins ABSOLUS, `#` = commentaire ignoré) :
    //   racine:<répertoire de sources écrites à la main>       (noyau dur)
    //   racine-generee:<répertoire de sources générées>        (R, binding…)
    //   classpath:<jar de la plateforme ou artefact résolu>
    // =====================================================================

    /** Un projet du corpus réel monté depuis son manifeste. */
    internal data class ProjectCorpus(
        val key: String,
        val roots: List<Path>,
        val rootsGenerated: List<Path>,
        val jars: List<Path>,
    ) {
        /** Les fichiers du NOYAU DUR (sources écrites à la main), tri déterministe. */
        val filesNoyau: List<Path> by lazy { roots.flatMap { SocleConsistency.listerJava(it) } }

        /** Les fichiers GÉNÉRÉS par le build (R, BuildConfig, binding…), tri déterministe. */
        val filesGenerated: List<Path> by lazy { rootsGenerated.flatMap { SocleConsistency.listerJava(it) } }

        /** Toutes les racines sources (noyau dur + générées). */
        val allRoots: List<Path> get() = roots + rootsGenerated
    }

    /**
     * Les projets du corpus réel montés (manifestes du répertoire `prepares`,
     * produits par `lsp-java/scripts/preparer-manifestes-corpus.sh`). Vide (et la gate
     * s'ignore avec raison) si le corpus ou les manifestes sont absents.
     */
    internal fun projectsCorpus(): List<ProjectCorpus> {
        val corpus = corpusAndroid ?: return emptyList()
        val prepares = corpus.resolve("prepares")
        if (!Files.isDirectory(prepares)) return emptyList()
        return Files.list(prepares).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".manifeste") }
                .sorted()
                .map(::monterManifest)
                .filter { it.roots.isNotEmpty() }
                .toList()
        }
    }

    /** Monte UN manifeste (lignes racine:/racine-generee:/classpath:, le reste ignoré). */
    private fun monterManifest(manifest: Path): ProjectCorpus {
        val roots = mutableListOf<Path>()
        val generated = mutableListOf<Path>()
        val jars = mutableListOf<Path>()
        Files.readAllLines(manifest).forEach { line ->
            when {
                line.startsWith("racine-generee:") -> Path.of(line.removePrefix("racine-generee:").trim())
                    .let { if (Files.isDirectory(it)) generated.add(it) }

                line.startsWith("racine:") -> Path.of(line.removePrefix("racine:").trim())
                    .let { if (Files.isDirectory(it)) roots.add(it) }

                line.startsWith("classpath:") -> Path.of(line.removePrefix("classpath:").trim())
                    .let { if (Files.isRegularFile(it)) jars.add(it) }
            }
        }
        return ProjectCorpus(
            key = manifest.fileName.toString().removeSuffix(".manifeste"),
            roots = roots,
            rootsGenerated = generated,
            jars = jars,
        )
    }

    /** Les fichiers Java d'une racine (tri lexical déterministe). */
    private fun listerJava(root: Path): List<Path> =
        if (Files.isDirectory(root)) {
            Files.walk(root).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it) }
                    .sorted()
                    .toList()
            }
        } else {
            emptyList()
        }

    /**
     * L'offset d'insertion dans le PREMIER CORPS DE MEMBRE de la source :
     * juste après l'accolade ouvrante qui fait passer la profondeur 1 → 2 ET
     * qui est précédée (en ignorant les blancs) d'une parenthèse fermante
     * (corps de méthode/constructeur — écarte les initialiseurs de tableaux
     * `= {` et les blocs statiques `static {`). Chaînes, caractères et
     * commentaires sont ignorés ; -1 si introuvable.
     */
    internal fun insertionFirstBody(source: String): Int {
        var depth = 0
        var previousNonBlanc = ' '
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            when {
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    while (i < n && source[i] != '\n') i++
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(source[i] == '*' && source[i + 1] == '/')) i++
                    i++
                }
                c == '"' -> {
                    i++
                    while (i < n && source[i] != '"' && source[i] != '\n') {
                        if (source[i] == '\\') i++
                        i++
                    }
                }
                c == '\'' -> {
                    i++
                    while (i < n && source[i] != '\'' && source[i] != '\n') {
                        if (source[i] == '\\') i++
                        i++
                    }
                }
                c == '{' -> {
                    depth++
                    if (depth == 2 && previousNonBlanc == ')') return i + 1
                    previousNonBlanc = '{'
                    i++
                }
                c == '}' -> {
                    depth--
                    previousNonBlanc = '}'
                    i++
                }
                c.isWhitespace() -> i++ // les blancs ne changent pas le « précédent »
                else -> {
                    previousNonBlanc = c
                    i++
                }
            }
        }
        return -1
    }

    /**
     * La première occurrence de MOT (bords de mots) à partir de [depuis], en
     * ignorant chaînes, caractères et commentaires ; -1 si introuvable. Sert
     * à ancrer le mutant « import supprimé » sur la PREMIÈRE UTILISATION
     * réelle du nom simple (pas une mention javadoc `{@link}`).
     */
    internal fun firstOccurrenceOutsideComments(source: String, word: String, since: Int): Int {
        var i = since.coerceIn(0, source.length)
        val n = source.length
        while (i < n) {
            val c = source[i]
            when {
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    while (i < n && source[i] != '\n') i++
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(source[i] == '*' && source[i + 1] == '/')) i++
                    i++
                }
                c == '"' || c == '\'' -> {
                    val end = c
                    i++
                    while (i < n && source[i] != end && source[i] != '\n') {
                        if (source[i] == '\\') i++
                        i++
                    }
                }
                source.startsWith(word, i) -> {
                    val before = i == 0 || !source[i - 1].isJavaIdentifierPart()
                    val after = i + word.length >= n || !source[i + word.length].isJavaIdentifierPart()
                    if (before && after) return i
                    i++
                }
                else -> i++
            }
        }
        return -1
    }
}
