package jo.codeide.lsp.java.formatting

import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.Token
import jo.codeide.lsp.java.tools.LexerJava
import jo.codeide.lsp.java.tools.NatureToken
import jo.codeide.lsp.java.tools.applyEdits

/**
 * Formateur Java clean-room (étage N7 — cahier fiches 016 et 017).
 *
 * Le formateur Eclipse historique (`DefaultCodeFormatter` de JDT) n'existe
 * pas dans le jar ecj patché (l'artefact `org.eclipse.jdt:ecj` n'embarque
 * PAS `org.eclipse.jdt.core.formatter.*`) : cette réécriture Kotlin est
 * donc une fonction PURE du texte — lexage maison, ré-émission par règles
 * d'espacement et d'indentation, repli de ligne aux virgules — exécutable
 * tel quel sur Android/ART (fiche 017, note de réécriture : « la
 * réécriture Kotlin devra offrir un équivalent exécutable sur Android/ART »).
 *
 * Le cahier ne fixe PAS le texte intégral de sortie (assertions par
 * sous-chaînes) ; les invariants verrouillés ici sont :
 *  - espacement : opérateurs binaires et `=` cernés d'espaces, signature
 *    `type nom(params)` espacée, `{` précédée d'un espace ;
 *  - indentation : profondeur d'accolades de BLOC × unité du style
 *    (4 Eclipse, 2 Google) — les initialiseurs de tableau ne comptent pas ;
 *  - repli : une ligne dépassant la largeur se replie aux virgules de la
 *    profondeur la moins imbriquée, continuation indentée ;
 *  - commentaires : un commentaire/javadoc MONOLIGNE est ré-espacé
 *    (comportement « F_INCLUDE_COMMENTS » — les espaces internes sont
 *    resserrés) ; les multi-lignes restent verbatim (contenu sacré) ;
 *  - sûreté : source imparsable (littéral inachevé, accolades/parenthèses
 *    déséquilibrées) → null, JAMAIS un texte mutilé ; source vide → vide ;
 *  - idempotence : formater deux fois égale formater une fois (les règles
 *    sont des fonctions déterministes de l'adjacence des jetons).
 *
 * Éditions de plage (fiche 016) : l'unité d'émission est le GROUPE — une
 * instruction, un fragment de ligne, une ligne de continuation préservée
 * ou une ligne vide. Chaque groupe connaît sa plage dans la source
 * ORIGINALE ; les éditions naissent des groupes modifiés ENTIÈREMENT
 * contenus dans la plage demandée, en ordre croissant, disjoints — le
 * protocole sûr du cahier (le client applique en ordre DÉCROISSANT).
 *
 * @param niveau le niveau Java déclaré (contractuel — « 17 » dans le
 *   cahier ; le lexage reconnaît toujours les blocs-texte et les records).
 * @param style le style d'espacement et de repli.
 */
public class FormatterSource(
    private val level: String,
    private val style: StyleFormatting,
) {

    /** Genre d'une accolade ouvrante (seuls les BLOCs portent l'indentation). */
    private enum class KindBrace { BLOC, TABLEAU }

    /** Écart à émettre entre deux jetons d'une même ligne. */
    private enum class Deviation { NONE, SPACE }

    /** Nature de coupure de ligne décidée avant un jeton. */
    private enum class Cut { AFTER, CLOSING, CONTINUATION }

    /**
     * Formate la source entière.
     *
     * @param source le texte Java.
     * @return le texte formaté, ou null si la source est imparsable
     *   (littéral inachevé ou accolades/parenthèses/crochets déséquilibrés).
     */
    public fun format(source: String): String? {
        val emission = emission(source) ?: return null
        return emission.textFormatted()
    }

    /**
     * Formate la PLAGE demandée (fiche 016) : l'unité entière est parsée
     * pour le contexte, mais seules les lignes contenues dans la plage sont
     * réécrites — le résultat est, par construction, l'application des
     * éditions de [editionsRange] (fiche 016 : « formatRange ≡ éditions
     * appliquées »).
     *
     * @param source le texte Java complet.
     * @param debut le début de la plage (offset).
     * @param longueur la longueur de la plage (0 → aucune édition, source
     *   rendue telle quelle).
     * @return le texte résultat, ou null si imparsable.
     */
    public fun formatRange(source: String, start: Int, length: Int): String? {
        val edits = editsRange(source, start, length) ?: return null
        return applyEdits(source, edits)
    }

    /**
     * Éditions de formatage de la PLAGE (fiche 016) : chaque édition est
     * ENTIÈREMENT contenue dans [debut, debut + longueur], la liste voyage
     * en ordre CROISSANT d'offset et les plages sont disjointes.
     *
     * Distinction d'API (invariant du cahier) : liste VIDE (jamais null)
     * pour une plage vide — no-op explicite ; null pour une source
     * imparsable — signal d'échec.
     *
     * @param source le texte Java complet.
     * @param debut le début de la plage.
     * @param longueur la longueur de la plage.
     * @return les éditions ordonnées, une liste vide pour une plage vide,
     *   ou null si imparsable.
     */
    public fun editsRange(source: String, start: Int, length: Int): List<EditText>? {
        val emission = emission(source) ?: return null
        if (length <= 0) return emptyList()
        val end = start + length
        return emission.groupes
            .asSequence()
            .filter { groupe ->
                groupe.startSpan >= start && groupe.endSpan <= end &&
                    groupe.textRendered() != source.substring(groupe.startSpan, groupe.endSpan)
            }
            .map { groupe ->
                EditText(groupe.startSpan, groupe.endSpan - groupe.startSpan, groupe.textRendered())
            }
            .toList()
    }

    // ------------------------------------------------------------------ //
    // Émission : jetons → groupes
    // ------------------------------------------------------------------ //

    /**
     * Lexe puis émet la source. Retourne null si un littéral est inachevé
     * ou si les accolades/parenthèses/crochets sont déséquilibrés (garde
     * imparsable du cahier — `class {{{` ne produit jamais de texte).
     */
    private fun emission(source: String): Emission? {
        val tokens = LexerJava.lexe(source) ?: return null
        var braces = 0
        var parenthesis = 0
        var crochets = 0
        for (token in tokens) {
            when (token.text) {
                "{" -> braces++
                "}" -> braces--
                "(" -> parenthesis++
                ")" -> parenthesis--
                "[" -> crochets++
                "]" -> crochets--
            }
            if (braces < 0 || parenthesis < 0 || crochets < 0) return null
        }
        if (braces != 0 || parenthesis != 0 || crochets != 0) return null
        val emission = Emission(source, style, tokens)
        for ((index, token) in tokens.withIndex()) emission.token(token, index)
        emission.terminer()
        return emission
    }

    /**
     * Machine d'émission : transforme le flux de jetons en GROUPES — une
     * instruction, un fragment de ligne, une ligne de continuation préservée
     * ou une ligne vide. Chaque groupe porte sa plage dans la source
     * originale et son texte rendu (repli compris).
     */
    private class Emission(
        private val source: String,
        private val style: StyleFormatting,
        private val tokens: List<Token> = emptyList(),
    ) {

        /** Débuts de lignes (offset du premier caractère de chaque ligne). */
        private val startsLines: IntArray = run {
            val list = ArrayList<Int>()
            list.add(0)
            for (i in source.indices) if (source[i] == '\n') list.add(i + 1)
            list.toIntArray()
        }

        /** Groupes émis, dans l'ordre du document. */
        val groupes = ArrayList<Groupe>()

        /** Groupe en cours de construction. */
        private var current: Groupe? = null

        /** Dernier jeton émis. */
        private var previous: Token? = null

        /** Pile des genres d'accolades ouvertes. */
        private val stackBraces = ArrayDeque<KindBrace>()

        /** Profondeur de parenthèses. */
        private var depthParen = 0

        /** Profondeur de crochets. */
        private var depthCrochets = 0

        /** Arguments de type actifs (`List<String>` — profondeur de chevrons). */
        private var argsType = 0

        /** Drapeau « étiquette case/default en cours » (jusqu'au deux-points). */
        private var labelCase = false

        /** Le dernier jeton émis était-il un opérateur unaire préfixe ? */
        private var lastUnary = false

        /** Le jeton précédent a-t-il fermé une accolade de BLOC ? */
        private var closingBlocPrevious = false

        /** État de l'annotation en cours (coupure après `@X`/`@X(...)`). */
        private var stateAnnotation = 0

        /** Profondeur de parenthèses à l'ouverture des arguments d'annotation. */
        private var depthAnnotation = 0

        /** Blocs ouverts DANS des parenthèses (corps de lambda en arguments). */
        private var blocsSubParen = 0

        /** Un groupe émis : plage source + texte rendu. */
        inner class Groupe(
            /** Vrai ssi le groupe débute une ligne fraîche (le saut amont est préservé dans la source). */
            val lineFresh: Boolean,
            /** Indentation (calculée, ou préservée pour une continuation). */
            val indentation: String,
        ) {
            /** Contenu rendu (sans l'indentation). */
            val contenu = StringBuilder()

            /** Début de la plage dans la source originale. */
            var startSpan = 0

            /** Fin (exclusive) de la plage dans la source originale. */
            var endSpan = 0

            /** Premier jeton du groupe (null pour une ligne vide). */
            var firstToken: Token? = null

            /** Dernier jeton du groupe (null pour une ligne vide). */
            var lastToken: Token? = null

            /** Points de repli : position dans contenu (après la virgule) × profondeur. */
            val pointsOfFallback = ArrayList<Pair<Int, Int>>()

            /** Texte rendu complet : saut éventuel + indentation + contenu (repli appliqué). */
            fun textRendered(): String {
                val base = if (lineFresh) "" else "\n"
                return base + indentation + replier()
            }

            /** Applique le repli de ligne si le contenu dépasse la largeur du style. */
            private fun replier(): String {
                val text = contenu.toString()
                if (text.length + indentation.length <= style.widthLine || pointsOfFallback.isEmpty()) {
                    return text
                }
                val depthMin = pointsOfFallback.minOf { it.second }
                val cuts = pointsOfFallback.asSequence()
                    .filter { it.second == depthMin }
                    .map { it.first }
                    .toList()
                val continuation = " ".repeat(style.indentationContinuation)
                val lines = ArrayList<String>()
                var start = 0
                var prefix = ""
                var marge = indentation.length
                while (true) {
                    // Coupure la plus lointaine depuis « debut » qui tient dans la largeur.
                    var retained = -1
                    for (cut in cuts) {
                        if (cut <= start) continue
                        if (marge + (cut - start) <= style.widthLine) retained = cut else break
                    }
                    val endLine = if (retained > start) retained else text.length
                    lines.add(prefix + text.substring(start, endLine))
                    if (endLine >= text.length) break
                    start = if (text[endLine] == ' ') endLine + 1 else endLine
                    prefix = continuation
                    marge = continuation.length
                }
                return lines.joinToString("\n")
            }
        }

        // ---------------------------------------------------------------- //
        // Point d'entrée
        // ---------------------------------------------------------------- //

        /** Traite le jeton d'indice [indice] : coupure, écart, contenu, état. */
        fun token(token: Token, index: Int) {
            val previous = this.previous
            val blancs = token.blancBefore
            val aJump = '\n' in blancs

            if (previous == null) {
                startGroupe(token, fresh = true, deindent = false)
            } else {
                when (cutForcee(previous, token, aJump, index)) {
                    Cut.CLOSING -> {
                        clearCurrent()
                        pousserLinesVides(blancs, token)
                        startGroupe(token, fresh = aJump, deindent = true)
                    }

                    Cut.AFTER -> {
                        clearCurrent()
                        pousserLinesVides(blancs, token)
                        startGroupe(token, fresh = aJump, deindent = false)
                    }

                    Cut.CONTINUATION -> {
                        clearCurrent()
                        val indentationPreservee = blancs.substringAfterLast('\n')
                        startGroupe(token, fresh = true, deindent = false, indentation = indentationPreservee)
                    }

                    null -> {
                        if (deviationBetween(previous, token, index) == Deviation.SPACE) current!!.contenu.append(' ')
                    }
                }
            }

            val groupe = current!!
            if (groupe.firstToken == null) {
                groupe.firstToken = token
                groupe.startSpan = if (groupe.lineFresh) startLine(token.start) else previous?.end ?: token.start
            }
            groupe.contenu.append(textNormalise(token))
            groupe.lastToken = token
            if (token.text == ",") {
                groupe.pointsOfFallback.add(
                    groupe.contenu.length to (depthParen + depthCrochets + depthTables()),
                )
            }
            this.previous = token
            mettreADayState(token, previous, index)
        }

        /** Mise à jour de l'état structurel APRÈS l'émission du jeton. */
        private fun mettreADayState(token: Token, previous: Token?, index: Int) {
            val text = token.text
            closingBlocPrevious = false
            when {
                text == "(" -> {
                    if (stateAnnotation == ANNON_IDENT) {
                        stateAnnotation = ANNON_PARENS
                        depthAnnotation = depthParen
                    }
                    depthParen++
                    lastUnary = false
                }

                text == ")" -> {
                    depthParen--
                    if (stateAnnotation == ANNON_PARENS && depthParen == depthAnnotation) {
                        stateAnnotation = ANNON_COMPLETED
                    }
                    lastUnary = false
                }

                text == "[" -> {
                    depthCrochets++
                    lastUnary = false
                }

                text == "]" -> {
                    depthCrochets--
                    lastUnary = false
                }

                text == "{" -> {
                    val kind = kindBrace(previous)
                    stackBraces.addLast(kind)
                    if (kind == KindBrace.BLOC && depthParen > 0) blocsSubParen++
                    lastUnary = false
                }

                text == "}" -> {
                    val kind = stackBraces.removeLastOrNull() ?: KindBrace.BLOC
                    if (kind == KindBrace.BLOC) {
                        closingBlocPrevious = true
                        if (blocsSubParen > 0 && depthParen > 0) blocsSubParen--
                    }
                    lastUnary = false
                }

                text == "<" -> {
                    if (argsType == 0 && previous != null && previous.nature == NatureToken.IDENTIFIANT &&
                        argumentsType(index)
                    ) {
                        argsType = 1
                    } else if (argsType > 0) {
                        argsType++
                    }
                    lastUnary = false
                }

                text == ">" -> {
                    if (argsType > 0) argsType--
                    lastUnary = false
                }

                token.nature == NatureToken.WORD_KEY && (text == "case" || text == "default") -> {
                    labelCase = true
                    lastUnary = false
                }

                text == ":" -> {
                    labelCase = false
                    lastUnary = false
                }

                text == "@" -> {
                    stateAnnotation = ANNON_AROBASE
                    lastUnary = false
                }

                stateAnnotation == ANNON_AROBASE -> {
                    stateAnnotation = if (token.nature == NatureToken.IDENTIFIANT) ANNON_IDENT else ANNON_NONE
                    lastUnary = false
                }

                text == "!" || text == "~" -> lastUnary = true

                text == "-" || text == "+" || text == "++" || text == "--" -> {
                    lastUnary = isUnary(previous)
                }

                else -> lastUnary = false
            }

            // L'état d'annotation est consommé par la décision de coupure du
            // jeton suivant (une annotation sans arguments se termine sur son
            // identifiant ; une avec arguments, sur sa fermeture).
            if (stateAnnotation == ANNON_COMPLETED) {
                stateAnnotation = ANNON_NONE
            } else if (stateAnnotation == ANNON_IDENT && text != "(" && text != "@") {
                stateAnnotation = ANNON_NONE
            }
        }

        /** Genre d'une accolade ouvrante selon le jeton précédent. */
        private fun kindBrace(previous: Token?): KindBrace {
            val text = previous?.text ?: return KindBrace.BLOC
            if (text == "=" || text == "," || text == "[" || text == "]") return KindBrace.TABLEAU
            if (text == "{" && stackBraces.lastOrNull() == KindBrace.TABLEAU) return KindBrace.TABLEAU
            return KindBrace.BLOC
        }

        /** Nombre d'accolades d'initialiseur de tableau ouvertes. */
        private fun depthTables(): Int = stackBraces.count { it == KindBrace.TABLEAU }

        /** Décision de coupure de ligne AVANT le jeton courant. */
        private fun cutForcee(previous: Token, token: Token, aJump: Boolean, index: Int): Cut? {
            val text = token.text
            val textPrevious = previous.text

            // Un commentaire qui reste sur la ligne de son énoncé n'y coupe pas.
            val commentCollant = !aJump && (
                token.nature == NatureToken.COMMENT_LINE ||
                    token.nature == NatureToken.COMMENT_BLOC ||
                    token.nature == NatureToken.JAVADOC
                )

            // Accolade fermante de BLOC : sa ligne dé-décalle AVANT l'énoncé.
            if (!commentCollant && text == "}" && stackBraces.lastOrNull() == KindBrace.BLOC &&
                textPrevious != "{"
            ) {
                return Cut.CLOSING
            }

            // Corps de bloc : coupure après `{` de BLOC (sauf bloc vide).
            if (!commentCollant && textPrevious == "{" && stackBraces.lastOrNull() == KindBrace.BLOC &&
                text != "}"
            ) {
                return Cut.AFTER
            }

            // Fin d'instruction : coupure après `;` hors en-tête de for,
            // sauf mots qui restent collés à l'énoncé (else/catch/…).
            if (textPrevious == ";" && (depthParen == 0 || blocsSubParen > 0) &&
                text != "}" && text !in AFTER_BRACE_CLOSING
            ) {
                return Cut.AFTER
            }

            // Un bloc fermé suivi d'un nouvel énoncé ouvre une ligne.
            if (closingBlocPrevious &&
                text != ";" && text != ")" && text != "," && text != "]" && text != "}" &&
                text != "." && text != "::" && text !in AFTER_BRACE_CLOSING &&
                token.nature != NatureToken.OPERATOR
            ) {
                return Cut.AFTER
            }

            // Un commentaire de ligne consomme le reste de sa ligne.
            if (previous.nature == NatureToken.COMMENT_LINE) return Cut.AFTER

            // Un commentaire de bloc maître de sa ligne reste seul sur elle.
            if ((previous.nature == NatureToken.COMMENT_BLOC || previous.nature == NatureToken.JAVADOC) && aJump) {
                return Cut.AFTER
            }

            // Annotation suivie d'un modificateur / mot-clé de déclaration.
            if ((stateAnnotation == ANNON_COMPLETED || stateAnnotation == ANNON_IDENT) &&
                (token.nature == NatureToken.WORD_KEY && text in WORDS_HEAD_DECLARATION ||
                    token.nature == NatureToken.IDENTIFIANT && text == "record")
            ) {
                return Cut.AFTER
            }

            // Ligne de continuation préservée : saut au cœur d'un groupement
            // ouvert (arguments, dimensions, initialiseur) hors bloc sous
            // parenthèses (les corps de lambda gardent leurs coupures d'énoncé).
            if (aJump && blocsSubParen == 0 &&
                (depthParen > 0 || depthCrochets > 0 || depthTables() > 0)
            ) {
                return Cut.CONTINUATION
            }

            return null
        }

        /** Ouvre un groupe pour [jeton]. */
        private fun startGroupe(
            token: Token,
            fresh: Boolean,
            deindent: Boolean,
            indentation: String? = null,
        ) {
            val level = if (deindent) stackBraces.size - 1 else stackBraces.size
            val computation = " ".repeat(level.coerceAtLeast(0) * style.indentation)
            current = Groupe(fresh, indentation ?: computation)
        }

        /** Émet les lignes vides du blanc, avant le groupe du jeton courant. */
        private fun pousserLinesVides(blancs: String, token: Token) {
            val jumps = blancs.count { it == '\n' }
            if (jumps <= 1) return
            val startGap = token.start - blancs.length
            val indices = ArrayList<Int>(jumps)
            for (i in blancs.indices) if (blancs[i] == '\n') indices.add(i)
            // Les lignes vides vivent entre deux sauts consécutifs du blanc :
            // leur contenu (espaces compris) est restitué VERBATIM.
            for (j in 0 until indices.size - 1) {
                val vide = Groupe(true, "")
                vide.startSpan = startGap + indices[j] + 1
                vide.endSpan = startGap + indices[j + 1]
                vide.contenu.append(blancs.substring(indices[j] + 1, indices[j + 1]))
                groupes.add(vide)
            }
        }

        /** Termine l'émission : ferme le groupe courant et calcule les bornes aval. */
        fun terminer() {
            clearCurrent()
            for (i in groupes.indices) {
                val groupe = groupes[i]
                groupe.endSpan = when {
                    groupe.lastToken == null -> groupe.endSpan
                    i + 1 < groupes.size && !groupes[i + 1].lineFresh -> groupe.lastToken!!.end
                    else -> endLine(groupe.lastToken!!.end)
                }
            }
        }

        /** Ferme le groupe courant dans la liste. */
        private fun clearCurrent() {
            val groupe = current ?: return
            groupes.add(groupe)
            current = null
        }

        /** Début de la ligne contenant [offset]. */
        private fun startLine(offset: Int): Int {
            var low = 0
            var high = startsLines.size - 1
            while (low < high) {
                val milieu = (low + high + 1) / 2
                if (startsLines[milieu] <= offset) low = milieu else high = milieu - 1
            }
            return startsLines[low]
        }

        /** Fin (hors saut de ligne) de la ligne contenant [offset]. */
        private fun endLine(offset: Int): Int {
            val index = source.indexOf('\n', offset)
            return if (index < 0) source.length else index
        }

        /** Texte rendu d'un jeton : commentaires MONOLIGNES ré-espacés. */
        private fun textNormalise(token: Token): String {
            if (token.nature != NatureToken.COMMENT_BLOC && token.nature != NatureToken.JAVADOC) return token.text
            if ('\n' in token.text) return token.text
            val opening = if (token.nature == NatureToken.JAVADOC) "/**" else "/*"
            val inside = token.text.substring(opening.length, token.text.length - 2)
            if (inside.isBlank()) return token.text
            val resserre = inside.replace(Regex("[ \t]+"), " ").trim()
            return opening + " " + resserre + " */"
        }

        /** Regard en avant : le `<` d'indice [indice] ouvre-t-il des arguments de type ? */
        private fun argumentsType(index: Int): Boolean {
            var depth = 1
            var i = index + 1
            while (i < tokens.size) {
                val j = tokens[i]
                when (j.nature) {
                    NatureToken.OPERATOR -> when (j.text) {
                        "<" -> depth++
                        ">" -> {
                            depth--
                            if (depth == 0) {
                                val following = tokens.getOrNull(i + 1) ?: return false
                                return when {
                                    following.nature == NatureToken.IDENTIFIANT -> true
                                    following.text == "(" || following.text == "::" ||
                                        following.text == "." || following.text == "[" -> true
                                    else -> false
                                }
                            }
                        }

                        ".", ",", "[", "]", "::", "?", "..." -> {}

                        else -> return false
                    }

                    NatureToken.IDENTIFIANT -> {}

                    NatureToken.WORD_KEY -> if (j.text != "extends" && j.text != "super") return false

                    else -> return false
                }
                i++
            }
            return false
        }

        /** Espacement entre deux jetons d'une même ligne. */
        private fun deviationBetween(previous: Token, token: Token, index: Int): Deviation {
            val a = previous.text
            val b = token.text
            val natureA = previous.nature
            val natureB = token.nature

            // Colleurs systématiques.
            if (b == "." || a == "." || b == "::" || a == "::" || b == "...") return Deviation.NONE
            if (b == ";" || b == "," || b == ")" || b == "]") return Deviation.NONE
            if (b == "[") return Deviation.NONE
            if (a == "[") return Deviation.NONE
            if (a == "(") return Deviation.NONE
            if (a == ",") return Deviation.SPACE
            if (a == ";") return Deviation.SPACE
            if (b == "}") return Deviation.NONE
            if (a == "{") return Deviation.NONE
            if (a == "." && b == "*") return Deviation.NONE
            if (a == "->" || b == "->") return Deviation.SPACE
            if (a == "@") return Deviation.NONE
            if (b == "@") return if (a == "(" || a == "[") Deviation.NONE else Deviation.SPACE
            if (a == "!") return Deviation.NONE
            if (b == "!" || b == "~") return Deviation.SPACE

            // Deux-points : resserré devant une étiquette case/default.
            if (b == ":" && labelCase) return Deviation.NONE

            // Accolade ouvrante : espace devant (bloc ou initialiseur en tête de ligne).
            if (b == "{") return when (a) {
                "(", "[", "{" -> Deviation.NONE
                else -> Deviation.SPACE
            }

            // Ouvrante de parenthèse : collée aux identifiants et fermetures.
            if (b == "(") {
                return when {
                    natureA == NatureToken.IDENTIFIANT -> Deviation.NONE
                    natureA == NatureToken.WORD_KEY && (a == "this" || a == "super") -> Deviation.NONE
                    natureA == NatureToken.WORD_KEY -> Deviation.SPACE
                    a == ")" || a == "]" -> Deviation.NONE
                    natureA == NatureToken.OPERATOR && lastUnary -> Deviation.NONE
                    natureA == NatureToken.OPERATOR && a == ">" -> Deviation.NONE
                    else -> Deviation.SPACE
                }
            }

            // Arguments de type : chevrons resserrés.
            if (argsType > 0) {
                if (b == "<") return Deviation.NONE
                if (b == ">") return Deviation.NONE
                if (a == "<" || a == ">") return Deviation.NONE
            }
            if (b == "<" && natureA == NatureToken.IDENTIFIANT && argumentsType(index)) {
                return Deviation.NONE
            }

            // Mots-clés : un espace suit, sauf devant les colleurs.
            if (natureA == NatureToken.WORD_KEY) {
                return if (b == "." || b == "::" || b == ";" || b == "," || b == ")" || b == "]" || b == "[") {
                    Deviation.NONE
                } else {
                    Deviation.SPACE
                }
            }
            if (natureB == NatureToken.WORD_KEY) {
                return if (a == "(" || a == "[" || (natureA == NatureToken.OPERATOR && lastUnary)) {
                    Deviation.NONE
                } else {
                    Deviation.SPACE
                }
            }

            // Identifiants et littéraux.
            if (natureA == NatureToken.IDENTIFIANT && natureB == NatureToken.IDENTIFIANT) return Deviation.SPACE

            // Opérateurs.
            if (natureA == NatureToken.OPERATOR || natureB == NatureToken.OPERATOR) {
                if (natureA == NatureToken.OPERATOR && natureB == NatureToken.OPERATOR) {
                    if (a == ">" && b == ">") return Deviation.NONE
                    if (a == "<" && b == "<") return Deviation.NONE
                }
                if (natureA == NatureToken.OPERATOR && lastUnary) return Deviation.NONE
                if (natureB == NatureToken.OPERATOR && (b == "++" || b == "--" || b == "~")) return Deviation.NONE
                return Deviation.SPACE
            }

            return Deviation.SPACE
        }

        /** Un opérateur unaire se reconnaît à son prédécesseur. */
        private fun isUnary(previous: Token?): Boolean {
            if (previous == null) return true
            return when (previous.nature) {
                NatureToken.OPERATOR -> previous.text != ")" && previous.text != "]"
                NatureToken.WORD_KEY -> previous.text != "true" && previous.text != "false" && previous.text != "null"
                NatureToken.IDENTIFIANT, NatureToken.NOMBRE, NatureToken.CHAIN,
                NatureToken.BLOC_TEXT, NatureToken.CARACTERE,
                -> false

                else -> true
            }
        }

        /** Texte formaté complet : tête verbatim + groupes + queue verbatim. */
        fun textFormatted(): String {
            val first = groupes.firstOrNull() ?: return source
            val sb = StringBuilder()
            sb.append(source.substring(0, first.startSpan))
            for ((index, groupe) in groupes.withIndex()) {
                if (index > 0 && groupe.lineFresh) sb.append('\n')
                sb.append(groupe.textRendered())
            }
            val last = groupes.last()
            sb.append(source.substring(last.endSpan.coerceAtMost(source.length)))
            return sb.toString()
        }

        private companion object {
            /** Modificateurs et mots-clés de tête de déclaration (coupure après annotation). */
            private val WORDS_HEAD_DECLARATION: Set<String> = setOf(
                "public", "private", "protected", "static", "final", "abstract", "synchronized",
                "native", "strictfp", "transient", "volatile", "class", "interface", "enum",
            )

            /** Mots-clés qui restent sur la ligne d'une accolade fermante. */
            private val AFTER_BRACE_CLOSING: Set<String> = setOf("else", "catch", "finally", "while")

            const val ANNON_NONE = 0
            const val ANNON_AROBASE = 1
            const val ANNON_IDENT = 2
            const val ANNON_PARENS = 3
            const val ANNON_COMPLETED = 4
        }
    }
}
