// CodeIDE — passerelle moteur → protocole LSP du serveur Kotlin (module
// :kotlin, étage 6 vague 6e — miroir :java N8). Code NEUF jjoblab : toutes
// les conversions de types du moteur ([jo.codeide.lsp.kotlin.api]) vers les
// liaisons lsp4j. Les paquets moteur restent LIBRES de lsp4j — la
// convention de l'étage 1 (« la conversion vers le protocole LSP est le
// travail de la couche hôte, pas du moteur ») est tenue : CE fichier est la
// couche hôte.
package jo.codeide.lsp.kotlin.protocol

import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EditTextKotlin
import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.api.KindSymbolKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.api.TagDiagnosticKotlin
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticRelatedInformation
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DiagnosticTag
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextEdit

/**
 * La passerelle moteur → protocole LSP : les conversions de types et le
 * REPÈRE de document (offsets absolus ↔ positions UTF-16).
 *
 * **Positions** : le moteur raisonne en OFFSETS ABSOLUS de caractères ; le
 * protocole LSP raisonne en (ligne, caractère) d'UNITÉS UTF-16 —
 * l'encodage annoncé par la capability `positionEncoding` (UTF-16). Un
 * `String` Kotlin/JVM EST déjà une suite d'unités UTF-16 : l'offset du
 * `String` et le « caractère » LSP coïncident NUMÉRIQUEMENT, y compris
 * au-delà du BMP (un caractère supplémentaire compte pour DEUX — 3.17
 * §textDocument/positionEncoding). La conversion est donc une INDEXATION
 * de lignes : les débuts de ligne sont précalculés une fois par
 * instantané, la recherche est dichotomique.
 */
public object LspConverter {

    // ----------------------------------------------------------------- //
    // Repère de document : offsets absolus ↔ positions LSP
    // ----------------------------------------------------------------- //

    /**
     * Le repère d'un document : les débuts de ligne d'un texte figé.
     *
     * Construit UNE fois par instantané (le copy-on-write rend le repère
     * cohérent avec le texte qu'il indexe pour toute la vie de
     * l'instantané). Recherche de ligne par dichotomie.
     *
     * @property texte le texte indexé (l'unité UTF-16 de comptage).
     * @property debutsLignes l'offset de début de CHAQUE ligne (la ligne 0
     *   commence à 0 ; chaque « \n » ouvre la ligne suivante).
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
        public fun range(range: RangeText): Range =
            Range(position(range.start), position(range.end))

        /**
         * L'offset absolu d'une position LSP (le chemin inverse — les
         * positions client y sont BORNÉES au texte, jamais d'exception).
         *
         * @param position la position LSP (ligne, caractère).
         * @return l'offset absolu borné.
         */
        public fun offset(position: Position): Int {
            val line = position.line.coerceIn(0, startsLines.size - 1)
            val startLine = startsLines[line]
            val bound = position.character.coerceAtLeast(0)
            val endLine = if (line + 1 < startsLines.size) {
                startsLines[line + 1] - 1
            } else {
                text.length
            }
            return (startLine + bound).coerceAtMost(endLine)
        }

        /** La ligne d'un offset (dichotomie sur les débuts). */
        private fun searchLine(offset: Int): Int {
            var low = 0
            var high = startsLines.size - 1
            while (low < high) {
                val milieu = (low + high + 1) ushr 1
                if (startsLines[milieu] <= offset) low = milieu else high = milieu - 1
            }
            return low
        }
    }

    /**
     * Le repère d'un texte (les débuts de ligne précalculés).
     *
     * @param texte le texte à indexer.
     * @return le repère du texte.
     */
    public fun map(text: String): Map {
        val starts = mutableListOf(0)
        for (index in text.indices) {
            if (text[index] == '\n') starts.add(index + 1)
        }
        return Map(text, starts.toIntArray())
    }

    // ----------------------------------------------------------------- //
    // Les conversions de types
    // ----------------------------------------------------------------- //

    /**
     * Le chemin de fichier d'une URI `file://` (null si ce n'en est pas
     * une — la forme est préservée telle quelle pour les URI de fixture).
     */
    public fun pathOfUri(uri: String): String? {
        if (!uri.startsWith("file://")) return null
        return try {
            java.net.URI(uri).path
        } catch (_: Exception) {
            null
        }
    }

    /** La sévérité LSP d'une sévérité moteur. */
    public fun severity(severity: SeverityKotlin): DiagnosticSeverity = when (severity) {
        SeverityKotlin.ERROR -> DiagnosticSeverity.Error
        SeverityKotlin.WARNING -> DiagnosticSeverity.Warning
        SeverityKotlin.INFORMATION -> DiagnosticSeverity.Information
    }

    /** Le tag LSP d'un tag moteur (`null` : aucun tag inventé hors famille). */
    public fun tag(tag: TagDiagnosticKotlin): DiagnosticTag = when (tag) {
        TagDiagnosticKotlin.USELESS -> DiagnosticTag.Unnecessary
    }

    /**
     * Le diagnostic LSP d'un diagnostic moteur : le code `kt.*` voyage TEL
     * QUEL (le catalogue conservateur du cahier), les informations liées
     * comprises (KP15).
     */
    public fun diagnostic(source: DiagnosticKotlin, uri: String, map: Map): Diagnostic {
        val rendered = Diagnostic()
        rendered.severity = severity(source.severity)
        rendered.setCode(org.eclipse.lsp4j.jsonrpc.messages.Either.forLeft(source.code.code))
        rendered.message = source.message
        rendered.range = map.range(source.range)
        if (source.tags.isNotEmpty()) {
            rendered.tags = source.tags.map(::tag)
        }
        if (source.informationsLiees.isNotEmpty()) {
            rendered.relatedInformation = source.informationsLiees.map { liee ->
                DiagnosticRelatedInformation(
                    Location(uri, map.range(liee.range)),
                    liee.message,
                )
            }
        }
        return rendered
    }

    /** La localisation LSP d'un emplacement moteur. */
    public fun location(location: LocationKotlin, map: Map): Location =
        Location(location.uri, map.range(location.range))

    /** Le kind de complétion LSP d'une nature de proposition moteur. */
    public fun kindCompletion(nature: NatureProposalKotlin): CompletionItemKind =
        when (nature) {
            NatureProposalKotlin.VARIABLE -> CompletionItemKind.Variable
            NatureProposalKotlin.PARAMETER -> CompletionItemKind.Variable
            NatureProposalKotlin.PROPERTY -> CompletionItemKind.Property
            NatureProposalKotlin.FUNCTION -> CompletionItemKind.Function
            NatureProposalKotlin.ENUM -> CompletionItemKind.EnumMember
            NatureProposalKotlin.CLASSE -> CompletionItemKind.Class
            NatureProposalKotlin.INTERFACE -> CompletionItemKind.Interface
            NatureProposalKotlin.ANNOTATION -> CompletionItemKind.Class
            NatureProposalKotlin.PKG -> CompletionItemKind.Module
            NatureProposalKotlin.WORD_KEY -> CompletionItemKind.Keyword
        }

    /** Le kind de symbole LSP d'un genre de symbole moteur. */
    public fun kindSymbol(kind: KindSymbolKotlin): SymbolKind = when (kind) {
        KindSymbolKotlin.CLASSE -> SymbolKind.Class
        KindSymbolKotlin.INTERFACE -> SymbolKind.Interface
        KindSymbolKotlin.ENUM -> SymbolKind.Enum
        KindSymbolKotlin.OBJET -> SymbolKind.Object
        KindSymbolKotlin.FUNCTION -> SymbolKind.Function
        KindSymbolKotlin.PROPERTY -> SymbolKind.Field
        KindSymbolKotlin.TYPEALIAS -> SymbolKind.TypeParameter
    }

    /** L'édition de texte LSP d'une édition moteur (plage + texte). */
    public fun edit(edit: EditTextKotlin, map: Map): TextEdit =
        TextEdit(map.range(edit.range), edit.text)

    /** Les éditions de texte LSP d'une liste moteur. */
    public fun edits(edits: List<EditTextKotlin>, map: Map): List<TextEdit> =
        edits.map { edit(it, map) }
}
