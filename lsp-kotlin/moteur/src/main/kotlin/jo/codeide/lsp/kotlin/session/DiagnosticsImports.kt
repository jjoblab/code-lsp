// CodeIDE — diagnostics d'imports et de syntaxe d'un document (module
// :kotlin, étage 1 vague 1b). Code NEUF jjoblab (clean-room — contrat :
// fiche 049 du cahier + LSP_KOTLIN.md §5 K2 : `kt.syntax` marqueurs du
// parseur message amont repris, `kt.unusedImport` nom effectif absent des
// identifiants du fichier — joker et directives en édition jamais signalés,
// `kt.conflictingImport` même nom effectif chemins distincts — signalé sur
// le plus tardif ; tags/informations liées KP15).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.InformationLieeKotlin
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.api.TagDiagnosticKotlin
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtDirectiveImport
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Calcul des diagnostics d'un document ouvert (pur — aucun état, appelé sous
 * verrou de lecture) : erreurs de syntaxe, imports inutilisés et imports
 * conflictuels, en ordre du document.
 *
 * ## Règles (fiche 049)
 *
 * - **`kt.syntax`** : chaque nœud `ERROR_ELEMENT` de l'arbre (les DEUX formes
 *   de la grammaire : appariée et mono-entrée) rend un diagnostic portant la
 *   plage et le MESSAGE AMONT du parseur — une plage vide reste fidèle au
 *   marqueur (l'élargissement est un soin d'hôte).
 * - **`kt.unusedImport`** : le NOM EFFECTIF de la directive (l'alias s'il est
 *   écrit, sinon le dernier segment du chemin) est cherché parmi les
 *   IDENTIFIANTS du fichier HORS directives — un nom présent en COMMENTAIRE
 *   ou en CHAÎNE ne compte pas (les identifiants sont des jetons de code).
 *   Le JOKER n'est jamais signalé ; une directive EN ÉDITION (chemin absent,
 *   alias tronqué, segment effectif vide) n'est jamais signalée.
 * - **`kt.conflictingImport`** : deux directives de même nom effectif mais de
 *   chemins qualifiés DISTINCTS se signalent sur la PLUS TARDIVE — le message
 *   porte les DEUX chemins (KP15 : « avec les deux noms »), l'information
 *   liée pointe la PREMIÈRE directive (KP15).
 */
internal object DiagnosticsImports {

    /**
     * Calcule tous les diagnostics du document.
     *
     * @param document le document ouvert (texte + arbre) ;
     * @return les diagnostics en ordre du document (syntaxe, puis imports
     * inutilisés, puis conflits) ; liste vide pour un document sain sans
     * import superflu.
     */
    internal fun compute(document: DocumentOpened): List<DiagnosticKotlin> {
        val result = mutableListOf<DiagnosticKotlin>()
        result.addAll(errorsSyntax(document.tree.node))
        val directives = directivesSaines(document.tree)
        val identifiants = identifiantsOutsideDirectives(document.tree.node)
        result.addAll(importsInutilises(directives, identifiants))
        result.addAll(importsConflictuels(directives))
        return result
    }

    /**
     * Collecte les erreurs de syntaxe : tout nœud porteur d'un message
     * d'erreur, en ordre du document (parcours préfixe de l'arbre
     * reconstruit).
     *
     * @param racine la racine de l'arbre du document ;
     * @return un diagnostic `kt.syntax` par nœud d'erreur (plage et message
     * amont repris tels quels).
     */
    private fun errorsSyntax(root: NodeTree): List<DiagnosticKotlin> {
        val errors = mutableListOf<DiagnosticKotlin>()
        fun walk(n: NodeTree) {
            val message = n.messageError
            if (message != null) {
                errors.add(
                    DiagnosticKotlin(
                        code = CodeDiagnosticKotlin.SYNTAX,
                        severity = SeverityKotlin.ERROR,
                        range = RangeText(start = n.start, end = n.end),
                        message = message,
                        tags = emptyList(),
                        informationsLiees = emptyList(),
                    ),
                )
            }
            n.children.forEach { walk(it) }
        }
        walk(root)
        return errors
    }

    /**
     * Rend les directives d'import SIGNIFIABLES du document : chemins
     * présents, non joker, alias ni absent ni tronqué, segment effectif non
     * vide (les directives EN ÉDITION sont exclues — jamais signalées).
     *
     * @param fichier la racine de la façade du document ;
     * @return les directives retenues, en ordre d'écriture.
     */
    private fun directivesSaines(file: KtFile): List<KtDirectiveImport> {
        return file.imports().filter { directive ->
            if (directive.isJoker()) return@filter false
            val path = directive.nameQualifie() ?: return@filter false
            val holderAlias = directive.firstChildOfKind(KtNodeTypes.IMPORT_ALIAS) != null
            val alias = directive.alias()
            if (holderAlias && alias == null) return@filter false
            nameEffectif(path, alias).isNotEmpty()
        }
    }

    /**
     * Rend le NOM EFFECTIF d'une directive : l'alias s'il est écrit, sinon le
     * dernier segment du chemin qualifié.
     *
     * @param chemin le chemin qualifié importé (jamais nul) ;
     * @param alias l'alias écrit (`null` si aucun) ;
     * @return le nom effectif (vide si le chemin se termine par un point —
     * directive tronquée).
     */
    private fun nameEffectif(path: String, alias: String?): String {
        return (alias ?: path.substringAfterLast('.')).trim()
    }

    /**
     * Collecte les textes des jetons IDENTIFIER du document HORS directives
     * package/import : les références de code seules comptent pour l'usage
     * d'un import (un nom en commentaire ou en chaîne ne compte pas — ce
     * sont des trivia ou des littéraux, jamais des identifiants).
     *
     * @param racine la racine de l'arbre du document ;
     * @return l'ensemble des noms écrits en code (hors préambule).
     */
    private fun identifiantsOutsideDirectives(root: NodeTree): Set<String> {
        val names = mutableSetOf<String>()
        fun walk(n: NodeTree) {
            if (n.kind == KtNodeTypes.PACKAGE_DIRECTIVE || n.kind == KtNodeTypes.IMPORT_LIST) return
            n.tokensPropres
                .filter { it.kind == KtTokens.IDENTIFIER }
                .forEach { names.add(it.text) }
            n.children.forEach { walk(it) }
        }
        walk(root)
        return names
    }

    /**
     * Rend la plage SIGNIFICATIVE d'une directive : la plage de l'écriture
     * SANS trivia de marge — la politique de liaison de la grammaire attache
     * les trivia (commentaires précédents, blancs et fins de ligne
     * traînantes — sonde : le `\n` d'une directive d'import se lie à son
     * dernier enfant) aux plages des productions, un diagnostic doit
     * désigner le CODE.
     *
     * Le début est le premier jeton propre ; la fin rogne les blancs
     * traînants du texte de la plage (le contenu des commentaires de fin de
     * ligne reste — périmètre exact des directives, sonde).
     *
     * @param directive la directive visée ;
     * @return la plage rognée (premier jeton propre → fin significative).
     */
    private fun rangeSignificative(directive: KtDirectiveImport): RangeText {
        val node = directive.node
        val start = node.tokensPropres.firstOrNull()?.start ?: node.start
        val end = if (node.end > start) {
            start + directive.source.subSequence(start, node.end).toString().trimEnd().length
        } else {
            node.end
        }
        return RangeText(start = start, end = maxOf(end, start))
    }

    /**
     * Signale les imports INUTILISÉS : nom effectif absent des identifiants
     * du fichier.
     *
     * @param directives les directives signifiables (en ordre d'écriture) ;
     * @param identifiants les noms écrits en code (hors préambule) ;
     * @return un diagnostic `kt.unusedImport` par directive inutilisée —
     * portant le tag `INUTILE` (KP15), SANS information liée (KP15).
     */
    private fun importsInutilises(
        directives: List<KtDirectiveImport>,
        identifiants: Set<String>,
    ): List<DiagnosticKotlin> {
        val result = mutableListOf<DiagnosticKotlin>()
        for (directive in directives) {
            val path = directive.nameQualifie() ?: continue
            val alias = directive.alias()
            val effectif = nameEffectif(path, alias)
            if (effectif.isEmpty() || identifiants.contains(effectif)) continue
            val mention = if (alias == null) {
                "L'import « $path » n'est pas utilisé"
            } else {
                "L'import « $path » (alias « $alias ») n'est pas utilisé"
            }
            result.add(
                DiagnosticKotlin(
                    code = CodeDiagnosticKotlin.IMPORT_INUTILISE,
                    severity = SeverityKotlin.WARNING,
                    range = rangeSignificative(directive),
                    message = mention,
                    tags = listOf(TagDiagnosticKotlin.USELESS),
                    informationsLiees = emptyList(),
                ),
            )
        }
        return result
    }

    /**
     * Signale les imports CONFLICTUELS : même nom effectif, chemins qualifiés
     * distincts — signalé sur la plus tardive, message portant les DEUX
     * chemins, information liée sur la PREMIÈRE directive du même nom.
     *
     * @param directives les directives signifiables (en ordre d'écriture) ;
     * @return un diagnostic `kt.conflictingImport` par directive tardive en
     * conflit avec une directive antérieure.
     */
    private fun importsConflictuels(directives: List<KtDirectiveImport>): List<DiagnosticKotlin> {
        val result = mutableListOf<DiagnosticKotlin>()
        // Première directive vue par nom effectif (l'information liée la désigne).
        val firstPerName = mutableMapOf<String, KtDirectiveImport>()
        for (directive in directives) {
            val path = directive.nameQualifie() ?: continue
            val effectif = nameEffectif(path, directive.alias())
            if (effectif.isEmpty()) continue
            val first = firstPerName[effectif]
            if (first != null) {
                val pathFirst = first.nameQualifie() ?: continue
                if (pathFirst == path) continue // même import répété : pas un conflit
                result.add(
                    DiagnosticKotlin(
                        code = CodeDiagnosticKotlin.IMPORT_CONFLICTUEL,
                        severity = SeverityKotlin.WARNING,
                        range = rangeSignificative(directive),
                        message = "L'import « $path » entre en conflit avec « $pathFirst » " +
                            "(même nom effectif « $effectif »)",
                        tags = emptyList(),
                        informationsLiees = listOf(
                            InformationLieeKotlin(
                                range = rangeSignificative(first),
                                message = "Premier import portant le nom « $effectif »",
                            ),
                        ),
                    ),
                )
            } else {
                firstPerName[effectif] = directive
            }
        }
        return result
    }
}
