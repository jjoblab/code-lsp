package jo.codeide.lsp.java.folding

import jo.codeide.lsp.java.tools.Token
import jo.codeide.lsp.java.tools.LexerJava
import jo.codeide.lsp.java.tools.NatureToken

/**
 * Genre d'une région de pliage (étage N7 — cahier fiches 011 et 052) :
 * les kinds contractuels du protocole LSP.
 *
 * @property libelleLsp la valeur `kind` du protocole (« imports »,
 *   « block », « comment »).
 */
public enum class KindPli(public val labelLsp: String) {
    /** Groupe d'imports — replié par défaut, texte replié « import ... ». */
    IMPORTS("imports"),

    /** Corps d'accolades (classe, méthode, contrôle, lambda). */
    BLOC("block"),

    /** Commentaire de bloc ou javadoc multi-lignes. */
    COMMENT("comment"),
}

/**
 * Une région de pliage, en OFFSETS caractères (fiche 011) : `Fold { kind,
 * placeholder, start, end, collapsedByDefault }`.
 *
 * Contrat de placement (fiche 011, notes) : les régions d'accolades
 * couvrent l'INTÉRIEUR — `start` = accolade ouvrante + 1, `end` = index de
 * la fermante (EXCLUE : les accolades restent visibles après repli) ; seuls
 * les commentaires s'étendent JUSQU'AU-DELÀ de leur marqueur de fin
 * (`end` = index du « étoile-slash » + 2, borne incluse).
 *
 * @property genre le genre (kind LSP).
 * @property texteReplie le texte replié (placeholder) — « import ... »,
 *   « slash-étoile … étoile-slash » ou « double-slash-étoile … étoile-slash » pour les commentaires ; null pour un bloc.
 * @property debut l'offset de début (inclus).
 * @property fin l'offset de fin (exclusive).
 * @property replieParDefaut vrai ssi la région est replée par défaut
 *   (seule la région d'imports l'est).
 */
public data class Pli(
    public val kind: KindPli,
    public val textReplie: String?,
    public val start: Int,
    public val end: Int,
    public val repliePerDefaut: Boolean,
)

/**
 * Une région de pliage en COORDONNÉES LSP (fiche 052) : la précision
 * CARACTÈRE du dépliage est contractuelle — le dépliage démarre juste
 * APRÈS l'accolade ouvrante et se termine SUR la fermante.
 *
 * @property genre le genre (kind LSP).
 * @property texteReplie le texte replié (null pour un bloc).
 * @property ligneDebut la ligne de début (0-based).
 * @property colonneDebut la colonne de début.
 * @property ligneFin la ligne de fin.
 * @property colonneFin la colonne de fin.
 * @property replieParDefaut vrai ssi repli par défaut.
 */
public data class PliLsp(
    public val kind: KindPli,
    public val textReplie: String?,
    public val lineStart: Int,
    public val columnStart: Int,
    public val lineEnd: Int,
    public val columnEnd: Int,
    public val repliePerDefaut: Boolean,
)

/**
 * Service du pliage (étage N7 — cahier fiches 011 et 052) : calcul des
 * régions de pliage d'une unité, FONCTION PURE du texte — le pliage ne
 * dépend d'aucune résolution de type (fiche 011 : « Moteur construit
 * vide (aucune racine, aucun classpath) »).
 *
 * Règles verrouillées par le cahier :
 *  - groupe d'imports replié PAR DÉFAUT, du « import » du PREMIER au
 *    « ; » du DERNIER (juste après) ;
 *  - paires d'accolades : INTÉRIEUR seulement, aucune paire monoligne,
 *    aucune paquet née d'une accolade de chaîne/commentaire/bloc-texte ;
 *  - commentaires de bloc et javadoc MULTI-LIGNES pliables (bornes
 *    incluses), commentaires de ligne JAMAIS ;
 *  - blocs de contrôle et corps de lambda pliables comme tout bloc.
 */
public object ServiceFolding {

    /** Texte replié contractuel du groupe d'imports (littéral exact côté client). */
    public const val TEXT_IMPORTS: String = "import ..."

    /** Texte replié d'un commentaire de bloc. */
    public const val TEXT_COMMENT: String = "/*…*/"

    /** Texte replié d'une javadoc. */
    public const val TEXT_JAVADOC: String = "/**…*/"

    /**
     * Régions de pliage d'une source, en offsets (fiche 011).
     *
     * @param source le texte Java complet.
     * @return les régions (ordre du document), vide si le lexage échoue —
     *   une source imparsable ne plie rien, sans jamais lever.
     */
    public fun plis(source: String): List<Pli> {
        val tokens = LexerJava.lexe(source) ?: return emptyList()
        val result = ArrayList<Pli>()

        // 1. Groupe d'imports : du premier `import` au « ; » du dernier (inclus).
        var firstImport: Token? = null
        var endLastImport = -1
        for (token in tokens) {
            if (token.text == "import" && token.nature == NatureToken.WORD_KEY) {
                if (firstImport == null) firstImport = token
                // Une instruction d'import ne contient ni chaîne ni groupement :
                // son « ; » est le PREMIER qui suit le mot-clé.
                val pointVirgule = tokens.firstOrNull { it.start > token.start && it.text == ";" }
                if (pointVirgule != null) endLastImport = pointVirgule.end
            }
        }
        if (firstImport != null && endLastImport > 0) {
            result.add(Pli(KindPli.IMPORTS, TEXT_IMPORTS, firstImport.start, endLastImport, repliePerDefaut = true))
        }

        // 2. Accolades : intérieur seulement, hors chaînes/commentaires (lexeur).
        val stack = ArrayDeque<Token>()
        for (token in tokens) {
            when (token.text) {
                "{" -> stack.addLast(token)
                "}" -> {
                    val opening = stack.removeLastOrNull() ?: continue
                    if (pluriLine(source, opening.start, token.start)) {
                        result.add(Pli(KindPli.BLOC, null, opening.end, token.start, repliePerDefaut = false))
                    }
                }
            }
        }

        // 3. Commentaires de bloc / javadoc MULTI-LIGNES (bornes incluses).
        for (token in tokens) {
            if (token.nature != NatureToken.COMMENT_BLOC && token.nature != NatureToken.JAVADOC) continue
            if (!pluriLine(source, token.start, token.end)) continue
            val text = if (token.nature == NatureToken.JAVADOC) TEXT_JAVADOC else TEXT_COMMENT
            result.add(Pli(KindPli.COMMENT, text, token.start, token.end, repliePerDefaut = false))
        }

        return result.sortedBy { it.start }
    }

    /**
     * Régions de pliage en coordonnées LSP lignes/caractères (fiche 052) :
     * le dépliage démarre juste après l'accolade ouvrante et se termine SUR
     * la fermante — la précision caractère est contractuelle.
     *
     * @param source le texte Java complet.
     * @return les régions en coordonnées LSP (0-based).
     */
    public fun plisLsp(source: String): List<PliLsp> {
        val startsLines = ArrayList<Int>()
        startsLines.add(0)
        for (i in source.indices) if (source[i] == '\n') startsLines.add(i + 1)
        fun line(offset: Int): Int {
            var low = 0
            var high = startsLines.size - 1
            while (low < high) {
                val milieu = (low + high + 1) / 2
                if (startsLines[milieu] <= offset) low = milieu else high = milieu - 1
            }
            return low
        }
        fun column(offset: Int): Int = offset - startsLines[line(offset)]
        return plis(source).map { pli ->
            PliLsp(
                pli.kind,
                pli.textReplie,
                line(pli.start),
                column(pli.start),
                line(pli.end),
                column(pli.end),
                pli.repliePerDefaut,
            )
        }
    }

    /** Vrai ssi la plage [debut, fin) chevauche au moins deux lignes. */
    private fun pluriLine(source: String, start: Int, end: Int): Boolean =
        source.indexOf('\n', start) in start until end
}
