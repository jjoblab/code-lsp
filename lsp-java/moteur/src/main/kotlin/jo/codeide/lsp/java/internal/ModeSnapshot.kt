package jo.codeide.lsp.java.internal

import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.diagnostics.Severity
import org.eclipse.jdt.core.compiler.IProblem
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit

/**
 * Régime instantané (étage N1, cahier fiche 028 — lot h4 « LSP instantané »).
 *
 * Le régime de repli quand la plateforme manque (classpath vide AVANT la
 * première sync, jdkHome sans `lib/modules` NI jar porteur de la
 * plateforme — v1.1.4) : l'état de l'appareil entre
 * le didOpen et la première synchronisation utile. Deux garanties
 * fondamentales verrouillées par le cahier :
 *
 * ① **la syntaxe cassée rend SES erreurs de syntaxe** — le parse SANS
 *    résolution publie les problèmes de parse (le silence d'avant h4 était
 *    le défaut) ;
 * ② **une source saine mais pleine de types non résolus rend une liste
 *    VIDE** — le repli ne fabrique JAMAIS de « cannot be resolved » (aucune
 *    résolution n'est tentée, donc aucun faux positif n'existe).
 *
 * La complétion instantanée propose champs, locales, paramètres et méthodes
 * du FICHIER COURANT + mots-clés du langage — sans jamais deviner de types
 * du JDK (le régime plein les apportera). Elle ne rend jamais null.
 */
public object ModeSnapshot {

    /**
     * Diagnostics de SYNTAXE seuls : parse complet sans résolution.
     *
     * @param pont le pont ecj (le parse pur ne consulte pas la plateforme).
     * @param unite l'unité à parser.
     * @return les diagnostics de syntaxe, TRIÉS par offset croissant
     *   (contrat de sortie du cahier).
     */
    public fun diagnosticsSyntax(pont: PontEcj, unit: ICompilationUnit): List<Diagnostic> {
        val response = pont.parserComplet(unit)
        return response.problemes()
            .map { convert(it) }
            .sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }))
    }

    /**
     * Complétion instantanée du fichier courant.
     *
     * @param pont le pont ecj (parse sans résolution).
     * @param unite l'unité à parser.
     * @param source le texte source (peut être null ou vide — jamais de
     *   levée : une liste, éventuellement vide, est toujours rendue).
     * @param offset la position du caret.
     * @return les items du fichier (champ/méthode/type/locales et paramètre
     *   de la méthode englobante) + mots-clés, filtrés par le préfixe
     *   identifiant précédant le caret.
     */
    public fun completionSnapshot(
        pont: PontEcj,
        unit: ICompilationUnit,
        source: String?,
        offset: Int,
    ): List<ItemCompletion> {
        if (source.isNullOrEmpty()) return emptyList()
        val prefix = prefixIdentifiant(source, offset)
        val response = pont.parserComplet(unit)
        val items = ReadAst.inventoryFile(response.tree, offset).toMutableList()
        for (word in ReadAst.WORDS_KEYS) {
            items.add(ItemCompletion(word, NatureItem.WORD_KEY))
        }
        return items
            .filter { it.label.startsWith(prefix) }
            .distinctBy { it.label to it.nature }
            .sortedWith(compareBy({ it.nature }, { it.label }))
    }

    /**
     * Extrait le préfixe identifiant juste avant le caret (vide si le
     * caractère précédent n'est pas un caractère d'identifiant).
     *
     * @param source le texte source.
     * @param offset la position du caret.
     * @return le préfixe (éventuellement vide).
     */
    public fun prefixIdentifiant(source: String, offset: Int): String {
        var start = offset.coerceAtMost(source.length)
        while (start > 0 && source[start - 1].isJavaIdentifierPart()) {
            start--
        }
        return source.substring(start, offset.coerceAtMost(source.length))
    }

    /** Conversion d'un problème ecj en diagnostic du moteur. */
    internal fun convert(probleme: IProblem): Diagnostic {
        val severity = when {
            probleme.isError -> Severity.ERROR
            probleme.isWarning -> Severity.WARNING
            else -> Severity.INFO
        }
        // Plage NORMALISÉE (contrat fiche 013 : jamais plus dégénérée que
        // 1 caractère). Découverte figée N6 (sonde sur le jar ecj 3.40) :
        // IProblem.getSourceEnd() est une borne INCLUSIVE — la plage du
        // moteur étant EXCLUSIVE (TypesDiagnostics), la fin publiée vaut
        // sourceEnd + 1. N1 posait sourceEnd TEL QUEL : toute plage
        // multi-caractères était raccourcie d'un jeton (invisible aux
        // contrats faibles des fiches 001/013 — listes auto-cohérentes de
        // la fiche 014 — mais létale pour les correcteurs N6, qui insèrent
        // au bord EXACT du jeton). Les bornes inconnues d'ecj (-1) et les
        // plages vides restent une plage d'un caractère.
        val start = probleme.getSourceStart().coerceAtLeast(0)
        val endRaw = probleme.getSourceEnd().coerceAtLeast(start)
        val end = endRaw + 1
        return Diagnostic(
            severity = severity,
            message = probleme.getMessage(),
            range = TextRange(start, end),
            code = probleme.getID().toString(),
            // Arguments STRUCTURÉS (étage N6) : les pièces {0}/{1}… AVANT
            // interpolation — stables entre locales, contrat du dispatch
            // ID-FIRST des correcteurs (fiches 063/064/065/051 : jamais de
            // parsing du message localisé).
            arguments = probleme.getArguments()?.toList() ?: emptyList(),
        )
    }
}
