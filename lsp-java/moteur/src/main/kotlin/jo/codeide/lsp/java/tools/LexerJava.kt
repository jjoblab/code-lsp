package jo.codeide.lsp.java.tools

/**
 * Nature d'un jeton lexical Java (étage N7 — fiches 016/017/011/052) :
 * le formateur et le pliage partagent CE lexeur — jamais les accolades
 * d'une chaîne, d'un commentaire ou d'un bloc-texte ne doivent être vues
 * comme des accolades de code (fiche 011 : « bracesInStringsAndCommentsIgnored »).
 */
public enum class NatureToken {
    /** Identifiant (y compris les mots contextuels : record, sealed, yield). */
    IDENTIFIANT,

    /** Littéral numérique (décimal, hexa, binaire, exposant, suffixe). */
    NOMBRE,

    /** Chaîne de caractères classique. */
    CHAIN,

    /** Bloc-texte `"""..."""` (contenu verbatim, multi-lignes). */
    BLOC_TEXT,

    /** Littéral caractère. */
    CARACTERE,

    /** Commentaire de ligne `//...` (sans le saut de ligne final). */
    COMMENT_LINE,

    /** Commentaire de bloc (bornes « slash-étoile » … « étoile-slash » incluses). */
    COMMENT_BLOC,

    /** Javadoc (commentaire documentaire, bornes incluses). */
    JAVADOC,

    /** Mot-clé réservé du langage. */
    WORD_KEY,

    /** Ponctuation ou opérateur. */
    OPERATOR,
}

/**
 * Un jeton lexical : texte verbatim + position dans la source originale.
 *
 * @property nature la nature du jeton.
 * @property texte le texte EXACT du jeton (jamais réécrit par le lexeur —
 *   les chaînes, blocs-texte et commentaires sont sacrés).
 * @property debut l'offset de début (inclus) dans la source.
 * @property fin l'offset de fin (exclusif) dans la source.
 * @property blancAvant les blancs (espaces, tabulations, sauts de ligne)
 *   qui précèdent le jeton depuis le jeton précédent — le formateur s'en
 *   sert pour distinguer les lignes de continuation des lignes fraîches,
 *   et pour préserver les lignes vides.
 */
public class Token(
    public val nature: NatureToken,
    public val text: String,
    public val start: Int,
    public val end: Int,
    public val blancBefore: String,
)

/**
 * Lexeur Java clean-room (étage N7) : découpe une source en jetons en
 * respectant les littéraux — chaînes (échappements), blocs-texte,
 * caractères — et les commentaires. Aucune dépendance à ecj : le formateur
 * et le pliage sont des fonctions PURES du texte (fiche 011 : « le folding
 * ne dépend d'aucune résolution de type » — même discipline pour le
 * formateur, exécutable tel quel sur Android/ART).
 *
 * La fusion des opérateurs est ASYMÉTRIQUE sur les chevrons : `>=`, `>>=`,
 * `>>>=` et `<<=` sont fusionnés (un signe `=` ne peut pas vivre dans des
 * arguments de type), mais `>>` et `>>>` de décalage binaire ne le sont
 * JAMAIS — deux `>` adjacents restent deux jetons, ce qui permet au
 * formateur de refermer `Map<K, List<V>>` angle par angle.
 */
public object LexerJava {

    /** Mots-clés réservés qui portent une règle d'espacement propre. */
    private val WORDS_KEYS: Set<String> = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
        "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
        "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
        "interface", "long", "native", "new", "package", "private", "protected", "public",
        "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
        "null",
    )

    /** Vrai ssi [texte] est un mot-clé réservé du langage. */
    public fun isWordKey(text: String): Boolean = text in WORDS_KEYS

    /**
     * Lexe la source complète.
     *
     * @param source le texte Java.
     * @return les jetons (le premier porte un [Jeton.blancAvant] réduit aux
     *   blancs de tête), ou null si un littéral est inachevé (chaîne,
     *   caractère ou commentaire de bloc non refermé) — cahier fiche 017 :
     *   « imparsable → null », jamais un texte mutilé.
     */
    public fun lexe(source: String): List<Token>? {
        val tokens = ArrayList<Token>()
        var i = 0
        var startBlanc = 0
        while (i < source.length) {
            val c = source[i]
            when {
                c.isWhitespace() -> i++

                c == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    val end = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                    add(tokens, source, NatureToken.COMMENT_LINE, i, end, startBlanc)
                    i = end
                    startBlanc = end
                }

                c == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    val end = source.indexOf("*/", i + 2)
                    if (end < 0) return null
                    val nature = if (source.startsWith("/**", i) && end > i + 3) NatureToken.JAVADOC else NatureToken.COMMENT_BLOC
                    add(tokens, source, nature, i, end + 2, startBlanc)
                    i = end + 2
                    startBlanc = end + 2
                }

                c == '"' -> {
                    val end = endOfChain(source, i) ?: return null
                    val nature = if (source.startsWith("\"\"\"", i)) NatureToken.BLOC_TEXT else NatureToken.CHAIN
                    add(tokens, source, nature, i, end, startBlanc)
                    i = end
                    startBlanc = end
                }

                c == '\'' -> {
                    val end = endOfCaractere(source, i) ?: return null
                    add(tokens, source, NatureToken.CARACTERE, i, end, startBlanc)
                    i = end
                    startBlanc = end
                }

                c.isJavaIdentifierStart() -> {
                    var j = i + 1
                    while (j < source.length && source[j].isJavaIdentifierPart()) j++
                    add(tokens, source, NatureToken.IDENTIFIANT, i, j, startBlanc)
                    i = j
                    startBlanc = j
                }

                c.isDigit() -> {
                    var j = endOfNombre(source, i)
                    add(tokens, source, NatureToken.NOMBRE, i, j, startBlanc)
                    i = j
                    startBlanc = j
                }

                else -> {
                    val j = endDOperator(source, i)
                    add(tokens, source, NatureToken.OPERATOR, i, j, startBlanc)
                    i = j
                    startBlanc = j
                }
            }
        }
        // Promotion IDENTIFIANT → MOT_CLE (le lexeur ne le fait pas à la
        // volée pour garder une seule passe de classification).
        return tokens.map { token ->
            if (token.nature == NatureToken.IDENTIFIANT && isWordKey(token.text)) {
                Token(NatureToken.WORD_KEY, token.text, token.start, token.end, token.blancBefore)
            } else {
                token
            }
        }
    }

    /** Enregistre un jeton avec les blancs qui le précèdent. */
    private fun add(
        tokens: MutableList<Token>,
        source: String,
        nature: NatureToken,
        start: Int,
        end: Int,
        startBlanc: Int,
    ) {
        tokens.add(Token(nature, source.substring(start, end), start, end, source.substring(startBlanc, start)))
    }

    /** Fin (exclue) d'une chaîne ou d'un bloc-texte ouverts en [debut]. */
    private fun endOfChain(source: String, start: Int): Int? {
        // Bloc-texte : triple guillemet ouvrant et fermant hors échappement.
        if (source.startsWith("\"\"\"", start)) {
            var i = start + 3
            while (i < source.length) {
                if (source[i] == '\\') {
                    i += 2
                    continue
                }
                if (source.startsWith("\"\"\"", i)) return i + 3
                i++
            }
            return null
        }
        var i = start + 1
        while (i < source.length) {
            when (source[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                '\n' -> return null
                else -> i++
            }
        }
        return null
    }

    /** Fin (exclue) d'un littéral caractère ouvert en [debut]. */
    private fun endOfCaractere(source: String, start: Int): Int? {
        var i = start + 1
        while (i < source.length) {
            when (source[i]) {
                '\\' -> i += 2
                '\'' -> return i + 1
                '\n' -> return null
                else -> i++
            }
        }
        return null
    }

    /** Fin (exclue) d'un littéral numérique commencé en [debut]. */
    private fun endOfNombre(source: String, start: Int): Int {
        var i = start
        val hexa = source.startsWith("0x", start, ignoreCase = true) || source.startsWith("0b", start, ignoreCase = true)
        while (i < source.length) {
            val c = source[i]
            if (c.isDigit() || c == '_' || c.isLetterOrDigit() && hexa) {
                i++
                continue
            }
            // Fraction : le point n'est retenu que suivi d'un chiffre.
            if (c == '.' && i + 1 < source.length && source[i + 1].isDigit()) {
                i++
                continue
            }
            // Exposant décimal : le signe qui suit e/E appartient au nombre.
            if (!hexa && (c == 'e' || c == 'E') && i + 1 < source.length &&
                (source[i + 1].isDigit() || source[i + 1] == '+' || source[i + 1] == '-')
            ) {
                i += 2
                continue
            }
            break
        }
        return i
    }

    /**
     * Fin (exclue) de l'opérateur commencé en [debut] — fusion maximale
     * SAUF sur `>>`/`>>>` de décalage (voir l'en-tête de l'objet).
     */
    private fun endDOperator(source: String, start: Int): Int {
        val a = source[start]
        val two = start + 1 < source.length
        val three = start + 2 < source.length
        return when (a) {
            '>' -> when {
                three && source.startsWith(">>>=", start) -> start + 4
                three && source.startsWith(">>=", start) -> start + 3
                two && source[start + 1] == '=' -> start + 2
                else -> start + 1
            }

            '<' -> when {
                three && source.startsWith("<<=", start) -> start + 3
                two && source[start + 1] == '=' -> start + 2
                else -> start + 1
            }

            '.' -> if (three && source.startsWith("...", start)) start + 3 else start + 1

            else -> {
                val pairs = setOf("->", "--", "++", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "==", "!=", "&&", "||", "::")
                if (two && "${a}${source[start + 1]}" in pairs) start + 2 else start + 1
            }
        }
    }
}
