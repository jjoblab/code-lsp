package jo.codeide.lsp.java.protocol

import jo.codeide.lsp.java.codeactions.ActionCode
import jo.codeide.lsp.java.codeactions.FamilleProbleme
import jo.codeide.lsp.java.codeactions.ModCommande
import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.navigation.TargetNavigation
import jo.codeide.lsp.java.navigation.KindTarget
import jo.codeide.lsp.java.navigation.KindHighlight
import jo.codeide.lsp.java.navigation.Highlight
import jo.codeide.lsp.java.navigation.Usage
import jo.codeide.lsp.java.tools.EditText
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DiagnosticTag
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit

/**
 * La passerelle moteur → protocole LSP (étage N8) : toutes les
 * conversions de types du moteur ([jo.codeide.lsp.java]) vers les
 * liaisons lsp4j. Les paquets moteur restent LIBRES de lsp4j — la
 * convention de l'étage N1 (« la conversion vers le protocole LSP est
 * le travail de la couche hôte, pas du moteur », TypesDiagnostics) est
 * tenue : CE fichier est la couche hôte.
 *
 * **Positions** : le moteur raisonne en OFFSETS ABSOLUS de caractères ;
 * le protocole LSP raisonne en (ligne, caractère) d'UNITÉS UTF-16 —
 * l'encodage annoncé par la capability `positionEncoding` (UTF-16,
 * fiche 055). Un `String` Kotlin/JVM EST déjà une suite d'unités UTF-16 :
 * l'offset du `String` et le « caractère » LSP coïncident NUMÉRIQUEMENT,
 * y compris au-delà du BMP (un caractère supplémentaire compte pour
 * DEUX — 3.17 §textDocument/positionEncoding). La conversion est donc
 * une INDEXATION de lignes : les débuts de ligne sont précalculés une
 * fois par instantané de document, la recherche est dichotomique.
 *
 * **Codes de diagnostic** : le cahier (fiche 056) verrouille la forme
 * préfixée `ecj:<IProblem.ID>` — le moteur transporte l'ID nu
 * (`getID().toString()`), la couche protocole préfixe. Les TAGS ne sont
 * posés QUE sur les familles connues (fiche 056 : « pas de tag inventé
 * hors famille » — Unnecessary sur les déclarables inutilisés).
 *
 * **URI** : le moteur rend des `file://` et des `jdt://decompiled/…`
 * (cibles binaires, fiches 049/060) ; le protocole les transporte telles
 * quelles — la résolution `file://` ↔ chemin disque est symétrique et
 * sans perte.
 */
public object LspConverter {

    /** Le préfixe des codes de diagnostic côté protocole (fiche 056). */
    public const val PREFIX_CODE_ECJ: String = "ecj:"

    // ----------------------------------------------------------------- //
    // Repère de document : offsets absolus ↔ positions LSP
    // ----------------------------------------------------------------- //

    /**
     * Le repère d'un document : les débuts de ligne d'un texte figé.
     *
     * Construit UNE fois par instantané (le copy-on-write rend le repère
     * cohérent avec le texte qu'il indexe pour toute la vie de
     * l'instantané). Recherche de ligne par dichotomie — le repère d'un
     * fichier de 10^5 lignes se sonde en ~17 comparaisons.
     *
     * @property texte le texte indexé (l'unité UTF-16 de comptage).
     * @property debutsLignes l'offset de début de CHAQUE ligne (la
     *   ligne 0 commence à 0 ; chaque « \n » ouvre la ligne suivante).
     */
    public class Map(public val text: String, public val startsLines: IntArray) {

        /**
         * La position LSP d'un offset absolu.
         *
         * @param offset l'offset (borné au texte par sécurité).
         * @return la position (ligne, caractère UTF-16).
         */
        public fun position(offset: Int): Position {
            val bound = offset.coerceIn(0, text.length)
            val line = searchLine(bound)
            return Position(line, bound - startsLines[line])
        }

        /**
         * La plage LSP d'une plage moteur.
         *
         * @param plage la plage moteur (offsets absolus).
         * @return la plage LSP correspondante.
         */
        public fun range(range: TextRange): Range = Range(position(range.startOffset), position(range.endOffset))

        /**
         * L'offset absolu d'une position LSP (le chemin inverse —
         * didChange n'en a pas besoin en sync pleine, mais le gardien de
         * cohérence des requêtes l'utilise pour borner les positions
         * client).
         *
         * @param position la position LSP (ligne, caractère).
         * @return l'offset absuel, borné au texte (jamais de hors-bornes).
         */
        public fun offset(position: Position): Int {
            val line = position.line.coerceIn(0, startsLines.size - 1)
            val startLine = startsLines[line]
            val endLine = if (line + 1 < startsLines.size) startsLines[line + 1] else text.length
            return (startLine + position.character).coerceIn(startLine, endLine)
        }

        /** Recherche dichotomique de la ligne portant l'offset. */
        private fun searchLine(offset: Int): Int {
            var low = 0
            var high = startsLines.size - 1
            while (low < high) {
                val milieu = (low + high + 1) / 2
                if (startsLines[milieu] <= offset) low = milieu else high = milieu - 1
            }
            return low
        }
    }

    /**
     * Construit le repère d'un texte.
     *
     * @param texte le texte Java complet.
     * @return le repère indexé (débuts de ligne précalculés).
     */
    public fun map(text: String): Map {
        val starts = ArrayList<Int>()
        starts.add(0)
        var index = 0
        while (true) {
            val following = text.indexOf('\n', index)
            if (following < 0) break
            starts.add(following + 1)
            index = following + 1
        }
        return Map(text, starts.toIntArray())
    }

    // ----------------------------------------------------------------- //
    // Diagnostics : moteur → LSP (+ tags, + code préfixé)
    // ----------------------------------------------------------------- //

    /**
     * Un diagnostic moteur converti, avec son repère : la publication a
     * besoin du [Diagnostic] LSP ET de la version du document — cette
     * forme évite un second passage.
     *
     * @property lsp le diagnostic LSP prêt à publier.
     * @property moteur le diagnostic moteur source (traçabilité).
     */
    public data class DiagnosticLsp(
        public val lsp: org.eclipse.lsp4j.Diagnostic,
        public val engine: Diagnostic,
    )

    /**
     * Convertit un diagnostic moteur (fiche 056 : tags, code préfixé ;
     * V-G — ADR 0031 (e) : champ `data` typé + relatedInformation).
     *
     * Les TAGS suivent les familles du cahier : `Unnecessary` sur les
     * déclarables inutilisés (import inutilisé, déclaration inutilisée —
     * le rendu estompé côté éditeur) ; TOUTE autre famille reste SANS
     * tag (liste vide — jamais un tag inventé).
     *
     * Le champ **data** (machine-readable, LSP 3.17) porte la
     * PROVENANCE (`ecj`/`inspection`/`lint` — le miroir du champ source
     * moteur, ADR 0025) et le CODE nu : un client peut filtrer ou
     * regrouper SANS parser le code préfixé humain.
     *
     * La **relatedInformation** (V-G) rend les LIENS moteur comme
     * localisations du document porteur — l'URI est celle du document
     * publié (le paramètre [uri]) ; sans URI (conversions internes sans
     * document), les liens sont omis honnêtement.
     *
     * @param diagnostic le diagnostic moteur.
     * @param repere le repère du document porteur.
     * @param uri l'URI du document porteur (V-G — null : pas de
     *   relatedInformation).
     * @return le diagnostic LSP + traçabilité moteur.
     */
    public fun diagnostic(diagnostic: Diagnostic, map: Map, uri: String? = null): DiagnosticLsp {
        val lsp = org.eclipse.lsp4j.Diagnostic()
        lsp.range = map.range(diagnostic.range)
        lsp.severity = severity(diagnostic.severity)
        lsp.message = diagnostic.message
        lsp.code = diagnostic.code?.let { Either.forLeft(PREFIX_CODE_ECJ + it) }
        lsp.tags = tagsOf(diagnostic)
        // V-G (ADR 0031 (e)) : la provenance TYPÉE, machine-readable.
        lsp.data = mapOf(
            "provenance" to (diagnostic.source ?: PROVENANCE_ECJ),
            "code" to diagnostic.code,
        )
        // Complément de catalogue (ADR 0032 — G-023, reste « href ») :
        // le LIEN DE DOCUMENTATION d'un contrôle LINT — la page officielle
        // « Improve your code with lint checks » de developer.android.com
        // (VÉRIFIÉE : elle n'expose AUCUNE ancre par ID d'issue — aucun URL
        // par contrôle n'est fabriqué, l'ID reste dans data.code/source
        // pour un client qui veut naviguer par identifiant). Les
        // diagnostics ecj/inspection n'ont PAS de page officielle stable
        // par inspection : pas de href (honnête, documenté).
        if (diagnostic.source == SOURCE_LINT) {
            lsp.codeDescription = org.eclipse.lsp4j.DiagnosticCodeDescription(HREF_DOC_LINT)
        }
        // V-G (ADR 0031 (e)) : relatedInformation — les liens moteur,
        // localisés dans le document porteur.
        if (uri != null && diagnostic.links.isNotEmpty()) {
            lsp.relatedInformation = diagnostic.links.map { link ->
                org.eclipse.lsp4j.DiagnosticRelatedInformation(
                    Location(uri, map.range(link.range)),
                    link.message,
                )
            }
        }
        return DiagnosticLsp(lsp, diagnostic)
    }

    /**
     * Convertit une liste de diagnostics moteur.
     *
     * @param diagnostics les diagnostics moteur.
     * @param repere le repère du document porteur.
     * @param uri l'URI du document porteur (V-G — null : pas de
     *   relatedInformation).
     * @return les diagnostics LSP (même ordre — l'ordre moteur est déjà
     *   le contrat de tri stable de la publication).
     */
    public fun diagnostics(diagnostics: List<Diagnostic>, map: Map, uri: String? = null): List<org.eclipse.lsp4j.Diagnostic> =
        diagnostics.map { diagnostic(it, map, uri).lsp }

    /** La sévérité LSP d'une sévérité moteur. */
    private fun severity(severity: Severity): DiagnosticSeverity = when (severity) {
        Severity.INFO -> DiagnosticSeverity.Information
        Severity.WARNING -> DiagnosticSeverity.Warning
        Severity.ERROR -> DiagnosticSeverity.Error
    }

    /** Les tags d'un diagnostic moteur — famille connue uniquement. */
    private fun tagsOf(diagnostic: Diagnostic): List<DiagnosticTag> =
        when (FamilleProbleme.fromCode(diagnostic.code)) {
            FamilleProbleme.UNUSED_IMPORT, FamilleProbleme.UNUSED_DECLARATION ->
                listOf(DiagnosticTag.Unnecessary)
            else -> emptyList()
        }

    /** La provenance du compilateur dans le champ data (V-G — ADR 0031 (e)). */
    private const val PROVENANCE_ECJ: String = "ecj"

    /** La provenance LINT des contrôles Android (miroir ContratInspection). */
    private const val SOURCE_LINT: String = "lint"

    /**
     * La page officielle des contrôles lint (codeDescription.href, ADR
     * 0032) — VÉRIFIÉE le 01/11/2026 : `https://developer.android.com/
     * studio/write/lint` répond 200 et n'expose PAS d'ancre par ID.
     */
    private const val HREF_DOC_LINT: String = "https://developer.android.com/studio/write/lint"

    // ----------------------------------------------------------------- //
    // Navigation : cibles, usages, surbrillances
    // ----------------------------------------------------------------- //

    /**
     * La `Location` LSP d'une cible moteur (fiches 049/060/062) : URI
     * transportée telle quelle (`file://` ou `jdt://decompiled/`), plage
     * convertie par LE REPÈRE DU FICHIER PORTeur — le repère du document
     * interrogé ne convient QUE pour [GenreCible.SOURCE_COURANTE].
     *
     * @param cible la cible moteur.
     * @param reperePorteur le repère du fichier PORTANT la cible.
     * @return la localisation LSP.
     */
    public fun location(target: TargetNavigation, mapHolder: Map): Location =
        Location(target.uri, mapHolder.range(target.range))

    /**
     * Les `Location` LSP des usages d'un symbole (fiche 054 :
     * `references` — chaque usage est un fichier du projet, le repère de
     * CHAQUE fichier sert la conversion).
     *
     * @param usages les usages moteur (chemin logique + plage).
     * @param reperes les repères par chemin logique (le serveur tient le
     *   cache des textes de projet — fichiers sur disque + overlay).
     * @return les localisations LSP, URI `file://` du fichier porteur.
     */
    public fun locations(usages: List<Usage>, reperes: (String) -> Map?): List<Location> =
        usages.mapNotNull { usage ->
            reperes(usage.path)?.let { Location(uriOfFile(usage.path), it.range(usage.range)) }
        }

    /**
     * L'URI `file://` d'un chemin logique moteur (la forme exacte que le
     * moteur rend dans [CibleNavigation.uri] pour les sources).
     *
     * @param chemin le chemin (logique ou absolu — moteur).
     * @return l'URI `file://` correspondante.
     */
    public fun uriOfFile(path: String): String = "file://$path"

    /**
     * Le chemin moteur d'une URI `file://` (le miroir de [uriDeFichier] ;
     * les URI non `file` rendent null — le serveur ignore le document).
     *
     * Les DEUX formes canoniques du protocole sont admises (contrat du
     * vendord `uriToPath`, repris pour l'intégration CodeIDE) : `file:///`
     * (trois barres — la forme LSP usuelle) ET `file:/` (UNE barre — la
     * forme de `File.toUri()` de Java, celle du client cel-lsp et du
     * harnais d'audit) ; sans cette seconde forme, le ROUTAGE fichier →
     * module recevrait l'URI BRUTE et rien ne routerait (définitions
     * vides, moteur défaut au lieu du module — écart mesuré par le
     * harnais `ScenariosJavaAndroidTest` D1–D5).
     *
     * @param uri l'URI du document.
     * @return le chemin moteur, ou null.
     */
    public fun pathOfUri(uri: String): String? =
        when {
            uri.startsWith("file://") -> uri.removePrefix("file://")
            uri.startsWith("file:/") -> uri.removePrefix("file:")
            else -> null
        }

    /**
     * Le `DocumentHighlight` LSP d'une surbrillance moteur (fiche 054 :
     * kind numérique — TEXTE 1 / LECTURE 2 / ECRITURE 3, valeurs posées
     * par [GenreSurbrillance.codeLsp]).
     *
     * @param surbrillance la surbrillance moteur.
     * @param repere le repère du document courant.
     * @return le surlignage LSP.
     */
    public fun highlighting(highlight: Highlight, map: Map): DocumentHighlight =
        DocumentHighlight(map.range(highlight.range), DocumentHighlightKind.forValue(highlight.kind.codeLsp))

    // ----------------------------------------------------------------- //
    // Éditions : moteur → TextEdit LSP
    // ----------------------------------------------------------------- //

    /**
     * Le `TextEdit` LSP d'une édition moteur (offset + longueur + texte).
     *
     * @param edition l'édition moteur.
     * @param repere le repère du document édité.
     * @return l'édition LSP.
     */
    public fun edit(edit: EditText, map: Map): TextEdit {
        val range = TextRange(edit.offset, edit.offset + edit.length)
        return TextEdit(map.range(range), edit.text)
    }

    /**
     * Les `TextEdit` LSP d'un plan d'éditions moteur (fiche 016 : le
     * client applique en ordre DÉCROISSANT — les plages LSP étant
     * disjointes, l'ordre du plan est conservé tel quel).
     *
     * @param editions les éditions moteur.
     * @param repere le repère du document édité.
     * @return les éditions LSP.
     */
    public fun edits(edits: List<EditText>, map: Map): List<TextEdit> =
        edits.map { edit(it, map) }

    /**
     * Le titre de commande d'une action (fiche 058 : les titres
     * exacts en français — singulier/pluriel).
     *
     * @param nombre le nombre de références comptées.
     * @return le titre contractuel (« 0 référence » / « 1 référence » /
     *   « N références »).
     */
    public fun titleCounterReferences(nombre: Int): String =
        if (nombre > 1) "$nombre références" else "$nombre référence"

    // ----------------------------------------------------------------- //
    // Actions de code : moteur → CodeAction LSP
    // ----------------------------------------------------------------- //

    /**
     * Le `CodeAction` LSP d'une action moteur (étage N6 → protocole N8,
     * fiche 063) : titre humain, kind hiérarchique (le kind moteur
     * `quickfix.<famille>` EST déjà une forme hiérarchique LSP 3.17 —
     * « quickfix » annoncé dans les capabilities, fiche 055), diagnostic
     * source converti, et l'édition de l'espace de travail en forme
     * HÉRITÉE `changes` (URI → éditions — le client cel-lsp n'annonce
     * pas `documentChanges`, convention N5).
     *
     * V-D (ADR 0027 (f)) : une commande DIFFÉRÉE ([ModCommande.Differee])
     * ne porte PAS d'édition — elle voyage avec son `data`
     * (cle + arguments + uri) que `codeAction/resolve` relit pour
     * recalculer les éditions côté serveur.
     *
     * @param action l'action moteur (editions JAMAIS vides — fiche 063 ;
     *   ou commande différée V-D sans éditions).
     * @param uri l'URI du document interrogé (les correcteurs N6 sont
     *   mono-fichier : les éditions vivent dans CE document).
     * @param repere le repère du document interrogé.
     * @return l'action LSP prête à la réponse `codeAction`.
     */
    public fun actionCode(action: ActionCode, uri: String, map: Map): org.eclipse.lsp4j.CodeAction {
        val lsp = org.eclipse.lsp4j.CodeAction()
        lsp.title = action.title
        lsp.kind = action.kind
        action.diagnostic?.let { source -> lsp.diagnostics = listOf(diagnostic(source, map).lsp) }
        if (action.edits.isNotEmpty()) {
            val space = org.eclipse.lsp4j.WorkspaceEdit()
            space.changes = java.util.Collections.singletonMap(uri, edits(action.edits, map))
            lsp.edit = space
        }
        (action.commande as? ModCommande.Differee)?.let { differee ->
            val arguments = com.google.gson.JsonArray()
            differee.arguments.forEach { arguments.add(it) }
            val data = com.google.gson.JsonObject()
            data.addProperty("cle", differee.key)
            data.add("arguments", arguments)
            data.addProperty("uri", uri)
            lsp.data = data
        }
        return lsp
    }
}
