package jo.codeide.lsp.java.inspections

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.internal.DiagnoseFast
import jo.codeide.lsp.java.internal.ReadAst
import org.eclipse.jdt.internal.compiler.ast.ASTNode
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration

/**
 * CONTRAT d'inspection moteur (vague V-C1 — ADR 0023, écart G-010) : la
 * couche « IDE au-dessus du compilateur ».
 *
 * Règle d'ADR 0013 conservée MOT POUR MOT : **le rouge n'a qu'une source
 * (ecj)** — une inspection ne pose JAMAIS de sévérité Erreur. Elle ajoute
 * des Warning ([SeveriteInspection.AVERTISSEMENT]) ou des Weak
 * Warning/Hint ([SeveriteInspection.FAIBLE]), marqués `source =
 * "inspection"` dans le pipeline ADR 0025. Le publicateur les sert comme
 * les diagnostics ecj (même notification, sévérité LSP Warning /
 * Information).
 *
 * Le contrat (miroir de la référence §A4) : une inspection est un VISITOR
 * SANS ÉTAT (dumb-aware par défaut — elle ne consulte JAMAIS l'index :
 * l'index simulé en cours ne change pas son verdict), pilotée par la
 * traversée de l'arbre résolu ([LectureAst.VisiteurResilient] protège
 * chaque visite). Elle reçoit un [ContexteInspection] (arbre + source +
 * chemin logique + rouge ecj déjà calculé — pour l'anti-duplication) et
 * signale via un [RapporteurInspection] qui applique le PROFIL de
 * sévérités et les SUPPRESSIONS (`@SuppressWarnings` / `//noinspection`).
 */
public interface InspectionEngine {

    /** L'identifiant stable de l'inspection (token de suppression). */
    public val id: String

    /** Le libellé humain (vocabulaire français du dépôt). */
    public val label: String

    /** Le groupe d'affichage (profils côté hôte). */
    public val groupe: String

    /** La sévérité PAR DÉFAUT (le profil peut la modifier ou couper l'inspection). */
    public val severityPerDefaut: SeverityInspection

    /**
     * Vrai ssi l'inspection est dumb-aware : elle ne dépend d'aucun index —
     * son verdict est identique pendant la construction de l'index (toutes
     * les inspections pilotes V-C1 le sont par construction : AST pur).
     */
    public val dumbAware: Boolean get() = true

    /**
     * La PROVENANCE des signalements (V-C2 — ADR 0024) : "inspection" pour
     * la couche IDE générique, "lint" pour les contrôles Android à valeur
     * Java (filtrage et rendu distincts côté hôte, G-023).
     */
    public val provenance: String get() = SOURCE_INSPECTION

    /**
     * Inspecte l'unité résolue.
     *
     * @param contexte l'unité (arbre vivant, source, chemin, rouge ecj).
     * @param rapporteur le récepteur des signalements (profil + suppressions
     *   déjà appliqués par l'appelant).
     */
    public fun visit(context: ContextInspection, reporter: ReporterInspection)
}

/** Sévérité d'inspection (le profil ne peut JAMAIS monter une inspection en Erreur). */
public enum class SeverityInspection {
    /** Weak Warning / Hint — LSP Information. */
    WEAK,

    /** Warning — LSP Warning. */
    WARNING;

    /** La sévérité moteur correspondante (jamais ERREUR — règle ADR 0013). */
    public fun severityEngine(): Severity = when (this) {
        WEAK -> Severity.INFO
        WARNING -> Severity.WARNING
    }
}

/**
 * Le contexte d'une passe d'inspection : l'arbre RÉSOLU de l'unité (les
 * bindings sont lisibles), la source exacte, le chemin logique (paquet
 * attendu) et le ROUGE ecj déjà calculé (anti-duplication : un signalement
 * à cheval sur une erreur ecj est tu — le compilateur parle déjà).
 *
 * @property arbre l'arbre résolu (peut être partiel sur source fautive —
 *   chaque inspection garde ses liaisons nulles).
 * @property source la source Java complète ayant produit l'arbre.
 * @property chemin le chemin logique du document (chemin ABSOLU en
 *   production — le paquet attendu s'y calcule RELATIF à [racines]).
 * @property erreursEcj les diagnostics ecj de sévérité ERREUR de la passe.
 * @property minSdk le niveau d'API minimal du module Android (V-C2 —
 *   ADR 0024 ; null = module sans contrat Android : les contrôles de
 *   niveau d'API restent muets, repli honnête).
 * @property racines les racines sources du moteur (WrongPackageStatement —
 *   le paquet attendu est le chemin RELATIF à la racine porteuse ; sans
 *   racine porteuse, le contrôle se tait : jamais de paquet « deviné »
 *   depuis le chemin absolu).
 */
public class ContextInspection(
    public val tree: CompilationUnitDeclaration?,
    public val source: String,
    public val path: String,
    public val errorsEcj: List<Diagnostic>,
    public val minSdk: Int? = null,
    public val roots: List<String> = emptyList(),
)

/**
 * Le rapporteur d'inspection : applique le PROFIL (sévérités, coupures) et
 * les SUPPRESSIONS, puis convertit en diagnostics moteur standard.
 *
 * Anti-duplication : un signalement dont la plage chevauche une ERREUR ecj
 * est tu (le compilateur a déjà parlé — paquet fautif, méthode fautive…).
 */
public class ReporterInspection internal constructor(
    private val inspection: InspectionEngine,
    private val profil: ProfilInspections,
    private val suppressions: SuppressorInspections,
    private val errorsEcj: List<Diagnostic>,
) {

    private val reports = mutableListOf<Diagnostic>()

    /**
     * Signale un problème d'inspection.
     *
     * @param plage la plage EXACTE du code en cause (fin EXCLUSIVE —
     *   convention TypesDiagnostics : fin ecj + 1).
     * @param message le message humain (vocabulaire français du dépôt).
     * @return vrai ssi le signalement a été RETENU (non supprimé, profil
     *   actif) — les bancs y vérifient la rétention.
     */
    public fun signal(range: TextRange, message: String): Boolean {
        val severity = profil.severityOf(inspection.id, inspection.severityPerDefaut) ?: return false
        if (suppressions.isRemoved(inspection.id, range)) return false
        if (errorsEcj.any { it.range.startOffset < range.endOffset && range.startOffset < it.range.endOffset }) return false
        reports.add(
            Diagnostic(
                severity = severity.severityEngine(),
                message = message,
                range = range,
                code = inspection.id,
                source = inspection.provenance,
            ),
        )
        return true
    }

    /** Les signalements retenus (ordre de signalement). */
    public fun retenus(): List<Diagnostic> = reports.toList()
}

/**
 * Le PROFIL d'inspections (ADR 0023 (b)) : sévérités par défaut
 * modifiables par identifiant, inspections coupables coupées franchement.
 * Le profil PAR DÉFAUT sert les sévérités déclarées par chaque
 * inspection ; un profil explicite ne peut JAMAIS monter une inspection
 * au-dessus d'AVERTISSEMENT (règle « jamais Error »).
 *
 * @param severites les sévérités posées par identifiant (absent = défaut).
 * @param coupees les identifiants coupés (aucun signalement).
 */
public class ProfilInspections(
    private val severities: Map<String, SeverityInspection> = emptyMap(),
    private val coupees: Set<String> = emptySet(),
) {
    /** La sévérité effective d'une inspection (null = coupée). */
    internal fun severityOf(id: String, defaut: SeverityInspection): SeverityInspection? {
        if (id in coupees) return null
        return severities[id] ?: defaut
    }

    public companion object {
        /** Le profil par défaut : sévérités déclarées par les inspections. */
        public val DEFAUT: ProfilInspections = ProfilInspections()
    }
}

/**
 * Les SUPPRESSIONS d'inspections (ADR 0023 (b)) : `@SuppressWarnings("id")`
 * posée sur une déclaration englobante, ou `//noinspection id` en commentaire
 * sur la ligne du signalement OU la ligne précédente. Les tokens acceptés :
 * NOS identifiants d'inspection + les tokens javac alignés quand ils
 * existent (`unchecked`, `deprecation`, `unused`, `rawtypes`, `serial`) —
 * une inspection dont un token javac existe répond AUSSI à ce token.
 */
internal class SuppressorInspections(
    /** Les (plage de déclaration, tokens) de chaque @SuppressWarnings trouvé. */
    private val portees: List<Pair<TextRange, Set<String>>>,
    /** Les (ligne, tokens) de chaque commentaire //noinspection trouvé. */
    private val comments: List<Pair<Int, Set<String>>>,
    private val source: String,
) {
    /** Vrai ssi le signalement de cette inspection à cette plage est supprimé. */
    fun isRemoved(id: String, range: TextRange): Boolean {
        val tokenAligned = tokenJavacOf(id)
        for ((portee, tokens) in portees) {
            if (portee.startOffset <= range.startOffset && range.endOffset <= portee.endOffset &&
                (id in tokens || (tokenAligned != null && tokenAligned in tokens))
            ) {
                return true
            }
        }
        val line = lineOf(range.startOffset)
        for ((lineComment, tokens) in comments) {
            if ((lineComment == line || lineComment == line - 1) &&
                (id in tokens || (tokenAligned != null && tokenAligned in tokens))
            ) {
                return true
            }
        }
        return false
    }

    /** Le numéro de ligne (0-based) d'un offset. */
    private fun lineOf(offset: Int): Int = source.substring(0, offset.coerceAtMost(source.length)).count { it == '\n' }

    public companion object {
        /** Le token javac aligné d'une inspection (null si aucun). */
        public fun tokenJavacOf(id: String): String? = when (id) {
            "RedundantCast" -> "cast"
            else -> null
        }

        /**
         * Construit le suppresseur d'une unité : collecte les
         * `@SuppressWarnings` des déclarations et les `//noinspection` du
         * texte. Tolérant par construction (arbre cassé → zéro portée).
         */
        public fun of(tree: CompilationUnitDeclaration?, source: String): SuppressorInspections {
            val portees = mutableListOf<Pair<TextRange, Set<String>>>()
            val visit = object : ReadAst.VisitorResilient() {
                override fun visitMethod(
                    node: org.eclipse.jdt.internal.compiler.ast.MethodDeclaration,
                    scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?,
                ): Boolean {
                    // PORTÉE = la déclaration ENTIÈRE (annotations + corps) :
                    // sourceStart/sourceEnd ne couvrent que l'EN-TÊTE d'une
                    // méthode — la suppression doit protéger le corps aussi.
                    porteeOf(node.annotations, node.declarationSourceStart, node.declarationSourceEnd)?.let { portees.add(it) }
                    return true
                }

                override fun visitType(
                    node: org.eclipse.jdt.internal.compiler.ast.TypeDeclaration,
                    scope: org.eclipse.jdt.internal.compiler.lookup.ClassScope?,
                ): Boolean {
                    porteeOf(node.annotations, node.declarationSourceStart, node.declarationSourceEnd)?.let { portees.add(it) }
                    return true
                }

                override fun visitField(
                    node: org.eclipse.jdt.internal.compiler.ast.FieldDeclaration,
                    scope: org.eclipse.jdt.internal.compiler.lookup.MethodScope?,
                ): Boolean {
                    porteeOf(node.annotations, node.declarationSourceStart, node.declarationSourceEnd)?.let { portees.add(it) }
                    return true
                }

                private fun porteeOf(
                    annotations: Array<org.eclipse.jdt.internal.compiler.ast.Annotation>?,
                    start: Int,
                    end: Int,
                ): Pair<TextRange, Set<String>>? {
                    val tokens = mutableSetOf<String>()
                    for (annotation in annotations ?: emptyArray()) {
                        val nameAnnotation = String(annotation.type.getLastToken())
                        // V-C1 : @SuppressWarnings ; V-C2 (ADR 0024) :
                        // @SuppressLint — mêmes portées, valeurs scalaires
                        // OU tableaux {"NewApi", "SetTextI18n"}.
                        if (nameAnnotation != "SuppressWarnings" && nameAnnotation != "SuppressLint") continue
                        when (annotation) {
                            is org.eclipse.jdt.internal.compiler.ast.SingleMemberAnnotation -> {
                                extractTokens(annotation.memberValue, tokens)
                            }
                            is org.eclipse.jdt.internal.compiler.ast.NormalAnnotation -> {
                                for (pair in annotation.memberValuePairs ?: emptyArray()) {
                                    extractTokens(pair.value, tokens)
                                }
                            }
                            else -> {}
                        }
                    }
                    if (tokens.isEmpty()) return null
                    return TextRange(start.coerceAtLeast(0), end + 1) to tokens
                }
            }
            ReadAst.traverseResilient(tree, visit)
            val comments = mutableListOf<Pair<Int, Set<String>>>()
            var cursor = 0
            while (cursor <= source.length) {
                // NOTE : indexOf rend -1 (PAS null) — l'elvis ne s'applique
                // pas, la borne doit être testée explicitement (le piège a
                // produit une boucle infinie — mesuré au banc).
                val index = source.indexOf("//noinspection", cursor)
                if (index < 0) break
                val reste = source.substring(index + "//noinspection".length)
                val tokens = reste.takeWhile { it != '\n' }
                    .split(',', ' ', '\t', '\r').filter { it.isNotBlank() }.toSet()
                if (tokens.isNotEmpty()) {
                    comments.add(source.substring(0, index).count { it == '\n' } to tokens)
                }
                cursor = index + 1
            }
            return SuppressorInspections(portees, comments, source)
        }

        /** Extrait les tokens d'une valeur d'annotation (scalaire ou tableau). */
        private fun extractTokens(value: org.eclipse.jdt.internal.compiler.ast.Expression, tokens: MutableSet<String>) {
            when (value) {
                is org.eclipse.jdt.internal.compiler.ast.StringLiteral -> tokens.add(String(value.source()))
                is org.eclipse.jdt.internal.compiler.ast.ArrayInitializer -> {
                    for (element in value.expressions ?: emptyArray()) {
                        (element as? org.eclipse.jdt.internal.compiler.ast.StringLiteral)?.let {
                            tokens.add(String(it.source()))
                        }
                    }
                }
                else -> {}
            }
        }
    }
}

/** La constante de provenance des diagnostics d'inspection (ADR 0025). */
public const val SOURCE_INSPECTION: String = "inspection"

/**
 * Le moteur d'inspections (V-C1) : exécute les inspections ACTIVES sur une
 * unité résolue, dans l'ORDRE du catalogue, derrière le drapeau de repli
 * `jo.codeide.lsp.java.inspections.disabled` (coupe franche documentée —
 * retour au comportement d'avant V-C1 : le rouge ecj seul).
 *
 * Anti-bruit (R2 de l'ADR 0023) : sur une unité portant une erreur de
 * SYNTAXE, la passe est tuïe entière (les liaisons sont peu fiables et la
 * référence ne charge pas non plus ses passes sur du code syntaxiquement
 * cassé) — le signalement revient à la frappe suivante. La garde utilise
 * le masque Syntax mesuré d'ecj 3.40 ([DiagnoseRapide.estErreurSyntaxe]).
 */
public object EngineInspections {

    /**
     * Le catalogue (ordre stable du plan) : les 8 inspections pilotes V-C1
     * puis les contrôles LINT Android à valeur Java V-C2 (ADR 0024 —
     * provenance "lint", muets sans contrat/minSdk quand ils l'exigent) :
     * première vague (NewApi…SetTextI18n) puis complément de catalogue
     * (Range, ResourceType, CommitPrefEdits, Recycle).
     */
    public val catalog: List<InspectionEngine> = listOf(
        InspectionEqualityChains,
        InspectionResultIgnore,
        InspectionCastRedondant,
        InspectionEqualsHashCode,
        InspectionTailleToIsEmpty,
        InspectionFieldStaticViaSubClass,
        InspectionPkgDeclare,
        InspectionChainFormat,
        ControlNewApi,
        ControlSuperMissing,
        ControlTextRaw,
        ControlRange,
        ControlResourceType,
        ControlCommitPrefEdits,
        ControlRecycle,
    )

    /** Kill-switch du plan de gouvernance (drapeau + repli documentés). */
    private val DISABLED: Boolean =
        System.getProperty("jo.codeide.lsp.java.inspections.disabled") == "true"

    /**
     * Inspecte une unité résolue : rend les diagnostics d'inspection
     * (sévérité Warning/Info, source "inspection") — JAMAIS une erreur, et
     * JAMAIS un signalement sur une unité syntaxiquement fautive.
     *
     * @param arbre l'arbre résolu de l'unité (masquée ou complète).
     * @param source la source exacte ayant produit l'arbre.
     * @param chemin le chemin logique du document.
     * @param diagnosticsEcj les diagnostics ecj de la MÊME passe (toutes
     *   sévérités — la garde syntaxe lit les erreurs de syntaxe,
     *   l'anti-duplication lit les erreurs).
     * @param profil le profil de sévérités (défaut : [ProfilInspections.DEFAUT]).
     * @param racines les racines sources du moteur (le paquet attendu de
     *   WrongPackageStatement s'y calcule RELATIF — mesuré sur le banc
     *   projet réel : depuis le chemin ABSOLU, l'inspection fabriquait un
     *   faux positif sur chaque fichier d'un vrai projet).
     * @return les signalements retenus (vide en repli ou sur code fautif).
     */
    public fun inspecter(
        tree: CompilationUnitDeclaration?,
        source: String,
        path: String,
        diagnosticsEcj: List<Diagnostic>,
        profil: ProfilInspections = ProfilInspections.DEFAUT,
        minSdk: Int? = null,
        racines: List<String> = emptyList(),
    ): List<Diagnostic> {
        if (DISABLED || tree == null) return emptyList()
        if (diagnosticsEcj.any { it.severity == Severity.ERROR && DiagnoseFast.isErrorSyntax(it) }) {
            return emptyList()
        }
        val context = ContextInspection(
            tree,
            source,
            path,
            diagnosticsEcj.filter { it.severity == Severity.ERROR },
            minSdk,
            racines,
        )
        val suppressor = SuppressorInspections.of(tree, source)
        val result = mutableListOf<Diagnostic>()
        for (inspection in catalog) {
            val reporter = ReporterInspection(inspection, profil, suppressor, context.errorsEcj)
            runCatching { inspection.visit(context, reporter) }
            result.addAll(reporter.retenus())
        }
        return result.sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
    }
}
