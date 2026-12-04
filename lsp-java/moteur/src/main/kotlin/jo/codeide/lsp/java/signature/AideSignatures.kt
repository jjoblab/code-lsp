package jo.codeide.lsp.java.signature

import jo.codeide.lsp.java.internal.AideSignature
import jo.codeide.lsp.java.internal.CandidateSignature
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.internal.ReadAst.VisitorResilient
import org.eclipse.jdt.internal.compiler.ast.AllocationExpression
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.ast.MessageSend
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding

/**
 * Aide de signatures étendue (étage N3 — cahier fiche 023) : l'énumération
 * des surcharges d'un appel — binaires comprises —, le comptage du
 * paramètre actif, et le « niveau 4 » : le texte vivant CASSÉ (parenthèse
 * ouverte, virgule traînante, argument à moitié tapé, chaîne non refermée,
 * constructeur ouvert, paramètre booléen) est quand même servi via des
 * variantes réparées ; hors appel, la réponse reste NULL (garde absolue).
 *
 * Extension du service N1 (fiche 015) : le résolu arrive en tête
 * (signature active 0), puis les autres surcharges du sélecteur dans
 * l'ordre de déclaration — labels `retour selecteur(T1 n1, T2 n2)` quand
 * les noms de paramètres sont disponibles (source, ou binaire documentée),
 * `retour selecteur(T1, T2)` sinon.
 *
 * Le niveau 4 est une famille de variantes de RÉPARATION générées depuis
 * l'état lexical au caret (famille A/B/D/F du cahier) :
 *  - A — littéral ouvert : refermé au caret ;
 *  - B — virgule traînante : littéral de secours apposé ;
 *  - D — identifiant à moitié tapé : substitué par un littéral ;
 *  - F — position d'argument vide : littéral candidat inséré (`0`, puis
 *    `true`, `null`, `"x"` — le premier qui résout gagne) ;
 * puis la queue équilibrée referme les délimiteurs ouverts. La garde est
 * structurelle : une variante ne sert QUE si un appel RÉSOLU couvre le
 * caret dans l'arbre réparé — hors appel, rien n'est inventé.
 */
public object AideSignatures {

    /** Littéraux de secours du niveau 4, du plus large au plus typé. */
    private val LITERALS_FALLBACK = listOf("0", "true", "null", "\"x\"")

    /**
     * Aide de signature au caret sur un arbre RÉSOLU : l'appel (envoi ou
     * allocation) le plus profond dont la plage couvre le caret, ses
     * surcharges, et le paramètre actif.
     *
     * @param arbre l'arbre résolu (bindings vivants).
     * @param source le texte source dans le système de l'arbre.
     * @param offset la position du caret.
     * @return l'aide, ou null si aucun appel ne couvre l'offset.
     */
    public fun aide(tree: CompilationUnitDeclaration?, source: String, offset: Int): AideSignature? {
        if (tree == null) return null
        val collector = CollectorCalls()
        ReadAst.traverseResilient(tree, collector)
        val enveloppant = collector.calls
            .filter { it.contains(offset) }
            .minByOrNull { it.end - it.start } ?: return null
        return enveloppant.aide(source, offset)
    }

    /**
     * Comptage du paramètre actif : le nombre de VIRGULES de séparation
     * avant le caret, à profondeur zéro de la liste, HORS littéraux — la
     * virgule d'une chaîne n'est jamais un séparateur (fiche 023).
     *
     * @param source le texte source.
     * @param debutListe l'offset du premier caractère de la liste
     *   d'arguments (juste après la parenthèse ouvrante).
     * @param caret la position du caret.
     * @return l'index d'argument en cours de saisie.
     */
    public fun compterParameterActive(source: String, startList: Int, caret: Int): Int {
        var compte = 0
        var depth = 0
        var inChain = false
        var inCaractere = false
        var escaped = false
        val bound = caret.coerceAtMost(source.length)
        var i = startList.coerceAtLeast(0)
        while (i < bound) {
            val c = source[i]
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (inChain) {
                if (c == '"') inChain = false
            } else if (inCaractere) {
                if (c == '\'') inCaractere = false
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> if (depth > 0) depth--
                    ',' -> if (depth == 0) compte++
                }
            }
            i++
        }
        return compte
    }

    /**
     * Variantes réparées du niveau 4 (fiche 023) : depuis l'état lexical au
     * caret — littéral ouvert, identifiant partiel en position
     * d'argument, ou position d'argument vide après «(» ou «,» —, rend les
     * textes candidats (l'original n'en fait PAS partie : le chemin normal
     * l'a déjà tenté).
     *
     * v1.1.6 (retours appareil) : la fermeture de la LISTE D'ARGUMENTS
     * s'insère désormais AVANT la première accolade fermante d'un bloc
     * ouvert avant le caret — l'ancienne queue concaténée à la FIN du
     * texte plaçait le «)» APRÈS les «}» englobants (`f(a, 0\n})` —
     * syntaxe cassée, appel perdu) : la virgule traînante
     * `repeter("monip", ` ne rendait RIEN.
     *
     * @param source le texte vivant.
     * @param caret la position du caret.
     * @return les variantes réparées, dans l'ordre d'essai.
     */
    public fun variantsReparees(source: String, caret: Int): List<String> {
        if (caret < 0 || caret > source.length) return emptyList()
        val state = StateLexical(source, caret)
        if (!state.parenthesisOpened) return emptyList()
        val variants = mutableListOf<String>()
        when {
            state.inLiteral -> {
                // Famille A : refermer le littéral OUVERT au caret.
                val closing = if (state.inChain) "\"" else "'"
                val base = StringBuilder(source).insert(caret, closing).toString()
                variants.add(refermer(base, caret))
            }

            state.identifiantPartial != null -> {
                // Famille D : substituer l'identifiant à moitié tapé.
                val start = state.identifiantPartial ?: 0
                for (literal in LITERALS_FALLBACK) {
                    val base = source.substring(0, start) + literal + source.substring(caret)
                    variants.add(refermer(base, start + literal.length))
                }
            }

            state.positionArgument -> {
                // Familles B/F : apposer un littéral de secours au caret.
                for (literal in LITERALS_FALLBACK) {
                    val base = StringBuilder(source).insert(caret, literal).toString()
                    variants.add(refermer(base, caret + literal.length))
                }
            }
        }
        return variants.distinct()
    }

    /**
     * Referme un texte réparé autour du point d'insertion (v1.1.6 —
     * restructuration de l'ancienne queue équilibrée concaténée à la fin).
     *
     * Règle : les listes (`(`, `[`) ouvertes AVANT le caret se referment
     * À L'INTÉRIEUR du bloc englobant — l'insertion se fait juste AVANT la
     * première accolade fermante qui referme un bloc ouvert avant le caret
     * (`f(a, 0);` puis le `}` du corps — l'appel devient une instruction
     * COMPLÈTE du bloc). Le `;` termine l'instruction ; les accolades
     * restent ouvertes pour que la suite du texte les referme à leur
     * place. Sans telle accolade dans la suite (caret en fin de fichier,
     * queue classique), la fermeture complète est concaténée à la fin —
     * l'ancien comportement : listes refermées, `;` avant la première
     * accolade fermante, accolades refermées du plus interne au plus
     * externe.
     *
     * @param texte le texte candidat (littéral déjà inséré).
     * @param insertion la position juste APRÈS le littéral inséré (le
     *   « caret » du texte candidat).
     * @return le texte refermé.
     */
    private fun refermer(text: String, insertion: Int): String {
        // Phase 1 — pile des ouvrants AVANT l'insertion (littéraux franchis).
        // Chaque élément porte son ORIGINE : ouvert avant le caret (true) ou
        // dans la suite (false) — seules les listes d'AVANT le caret exigent
        // la fermeture avant l'accolade du bloc englobant.
        val stackBefore = ArrayDeque<Pair<Char, Boolean>>()
        var inChain = false
        var inCaractere = false
        var escaped = false
        val boundBefore = insertion.coerceIn(0, text.length)
        var i = 0
        while (i < boundBefore) {
            val c = text[i]
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (inChain) {
                if (c == '"') inChain = false
            } else if (inCaractere) {
                if (c == '\'') inCaractere = false
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    '(', '[', '{' -> stackBefore.addLast(c to true)
                    ')' -> if (stackBefore.isNotEmpty() && stackBefore.last().first == '(') stackBefore.removeLast()
                    ']' -> if (stackBefore.isNotEmpty() && stackBefore.last().first == '[') stackBefore.removeLast()
                    '}' -> if (stackBefore.isNotEmpty() && stackBefore.last().first == '{') stackBefore.removeLast()
                }
            }
            i++
        }
        // Listes ouvertes avant le caret encore non refermées.
        var listsOuvertes = stackBefore.count { it.second && (it.first == '(' || it.first == '[') }

        // Phase 2 — recherche du point de COUPE : la première accolade
        // fermante rencontrée alors que des listes ouvertes avant le caret
        // restent non refermées. C'est l'accolade qui referme le bloc
        // englobant (ouvrante d'avant le caret) : la fermeture de l'appel
        // doit précéder — sinon le «)» atterrirait après le «}» (v1.1.6).
        val stack = ArrayDeque(stackBefore)
        var cut = -1
        while (i < text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
            } else if (inChain) {
                if (c == '"') inChain = false
            } else if (inCaractere) {
                if (c == '\'') inCaractere = false
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    '(', '[', '{' -> stack.addLast(c to false)
                    ')' -> if (stack.isNotEmpty() && stack.last().first == '(') {
                        if (stack.removeLast().second) listsOuvertes--
                    }
                    ']' -> if (stack.isNotEmpty() && stack.last().first == '[') {
                        if (stack.removeLast().second) listsOuvertes--
                    }
                    '}' -> {
                        if (listsOuvertes > 0) {
                            cut = i
                            break
                        }
                        if (stack.isNotEmpty() && stack.last().first == '{') stack.removeLast()
                    }
                }
            }
            i++
        }

        // Pas de coupe : fermeture complète concaténée à la fin (l'ancienne
        // queue — caret en fin de texte, toutes les listes refermées d'un
        // coup, `;` avant la première accolade fermante).
        if (cut < 0) {
            val fermetures = buildString {
                var instructionCompleted = stack.isEmpty() || stack.last().first != '{'
                while (stack.isNotEmpty()) {
                    when (val opening = stack.removeLast().first) {
                        '{' -> {
                            if (!instructionCompleted) {
                                append(';')
                                instructionCompleted = true
                            }
                            append('}')
                        }
                        '(' -> append(')')
                        else -> append(']')
                    }
                }
                if (!instructionCompleted) append(';')
            }
            return text + fermetures
        }

        // Coupe trouvée : refermer les listes restantes JUSTE AVANT
        // l'accolade du bloc englobant, l'instruction terminée par «;» —
        // les accolades ouvertes restent à la charge du texte suivant.
        val closing = buildString {
            while (stack.isNotEmpty()) {
                when (val opening = stack.removeLast().first) {
                    '{' -> break // le bloc englobant : refermé par le texte
                    '(' -> append(')')
                    else -> append(']')
                }
            }
            append(';')
        }
        return text.substring(0, cut) + closing + text.substring(cut)
    }

    /**
     * État lexical au caret : littéral ouvert, parenthèse d'appel ouverte,
     * identifiant partiel, position d'argument vide.
     */
    private class StateLexical(private val source: String, private val caret: Int) {
        var inChain = false
        var inCaractere = false
        var parenthesisOpened = false
        var positionArgument = false
        var identifiantPartial: Int? = null

        init {
            var escaped = false
            var depth = 0
            var lastOpening = -1
            var i = 0
            while (i < caret) {
                val c = source[i]
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (inChain) {
                    if (c == '"') inChain = false
                } else if (inCaractere) {
                    if (c == '\'') inCaractere = false
                } else {
                    when (c) {
                        '"' -> inChain = true
                        '\'' -> inCaractere = true
                        '(', '[', '{' -> {
                            depth++
                            lastOpening = i
                        }
                        ')', ']', '}' -> if (depth > 0) depth--
                    }
                }
                i++
            }
            // Parenthèse d'APPEL encore ouverte : le dernier ouvrant non
            // fermé est une parenthèse (pas un crochet ni une accolade)
            // précédée d'un identifiant, d'une fermeture ou d'un crochet —
            // la position d'un appel, pas d'un bloc de contrôle nu.
            parenthesisOpened = depth > 0 && lastOpening >= 0 &&
                source[lastOpening] == '(' && isPositionCall(lastOpening)
            // Identification de la famille de réparation quand une
            // parenthèse d'appel est ouverte : identifiant partiel en
            // position d'argument, sinon position d'argument vide.
            if (parenthesisOpened && !inLiteral) {
                var start = caret
                while (start > 0 && source[start - 1].isJavaIdentifierPart()) start--
                if (start < caret && opensList(source, start)) {
                    identifiantPartial = start
                } else if (opensList(source, caret)) {
                    positionArgument = true
                }
            }
        }

        /** Vrai si le caractère non blanc précédant la position ouvre une liste. */
        private fun opensList(text: String, position: Int): Boolean {
            var i = position
            while (i > 0 && text[i - 1].isWhitespace()) i--
            if (i == 0) return false
            return text[i - 1] == '(' || text[i - 1] == ','
        }

        /** Vrai si la parenthèse ouvrante est en position d'appel. */
        private fun isPositionCall(opening: Int): Boolean {
            var i = opening
            while (i > 0 && source[i - 1].isWhitespace()) i--
            if (i == 0) return false
            val c = source[i - 1]
            return c.isJavaIdentifierPart() || c == ')' || c == ']'
        }

        /** Littéral (chaîne ou caractère) ouvert au caret. */
        val inLiteral: Boolean
            get() = inChain || inCaractere
    }

    /** Un appel (envoi ou allocation) repéré, avec sa plage et ses arguments. */
    private class CallEnveloppant(
        val start: Int,
        val end: Int,
        val arguments: List<Pair<Int, Int>>,
        val binding: MethodBinding?,
        val allocation: Boolean,
    ) {
        fun contains(offset: Int): Boolean = offset in start..end

        /**
         * Construit l'aide au caret : le résolu en tête, puis les
         * surcharges (getMethods pour un envoi, constructeurs pour une
         * allocation) ; le paramètre actif compte les virgules de
         * séparation hors littéraux, borné au nombre de paramètres.
         */
        fun aide(source: String, caret: Int): AideSignature {
            val candidates = mutableListOf<CandidateSignature>()
            val vus = mutableSetOf<String>()
            if (binding != null && binding.isValidBinding) {
                candidate(binding)?.let {
                    candidates.add(it)
                    vus.add(key(binding))
                }
            }
            val overloads = overloads()
            for (overload in overloads) {
                if (!overload.isValidBinding) continue
                val key = key(overload)
                if (key in vus) continue
                candidate(overload)?.let {
                    candidates.add(it)
                    vus.add(key)
                }
            }
            val startList = startOfList(source, caret)
            val nbParameters = binding?.parameters?.size ?: candidates.maxOfOrNull { it.parameters.size } ?: 0
            val active = compterParameterActive(source, startList, caret).coerceAtMost(nbParameters)
            return AideSignature(
                signatures = candidates,
                signatureActive = 0,
                parameterActive = active,
            )
        }

        /** Le candidat d'affichage d'un binding : label et noms de paramètres. */
        private fun candidate(binding: MethodBinding): CandidateSignature? {
            val selector = if (allocation) {
                court(binding.declaringClass) ?: ReadAst.readable(binding.declaringClass) ?: return null
            } else {
                String(binding.selector)
            }
            val parameters = binding.parameters ?: emptyArray()
            val names = binding.parameterNames
            val label = buildString {
                if (!allocation && !binding.isConstructor()) {
                    append(ReadAst.readable(binding.returnType) ?: "?")
                    append(' ')
                }
                append(selector)
                append('(')
                append(
                    parameters.withIndex().joinToString(", ") { (i, type) ->
                        val name = names?.getOrNull(i)?.let(::String)
                        ReadAst.readable(type)?.let { readable ->
                            if (name != null) "$readable $name" else readable
                        } ?: name ?: "?"
                    },
                )
                append(')')
            }
            val listNames = parameters.withIndex().map { (i, _) ->
                names?.getOrNull(i)?.let(::String) ?: ReadAst.readable(parameters[i]) ?: "?"
            }
            return CandidateSignature(label, listNames)
        }

        /** Clé de dédoublonnage d'un binding (sélecteur + types de paramètres). */
        private fun key(binding: MethodBinding): String = buildString {
            append(String(binding.selector))
            append('(')
            append((binding.parameters ?: emptyArray()).joinToString(",") { ReadAst.readable(it) ?: "?" })
            append(')')
        }

        /** Surcharges du sélecteur sur la classe déclarante (binaires comprises). */
        private fun overloads(): List<MethodBinding> {
            val b = binding ?: return emptyList()
            val classe = b.declaringClass as? ReferenceBinding ?: return emptyList()
            return try {
                if (allocation) {
                    (classe.availableMethods() ?: emptyArray()).filter { it.isConstructor() }
                } else {
                    classe.getMethods(b.selector).toList()
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        /** Nom court d'un type pour les libellés de constructeurs. */
        private fun court(type: org.eclipse.jdt.internal.compiler.lookup.TypeBinding?): String? = try {
            type?.shortReadableName()?.let(::String)
        } catch (_: Exception) {
            null
        }

        /**
         * Début de la liste d'arguments : balayage avant depuis le début de
         * l'appel avec une PILE de parenthèses (littéraux franchis) — au
         * caret, le sommet ouvre la liste de l'appel le plus PROFOND, pas
         * la première parenthèse du chaînage. Pile vide (caret avant la
         * liste) : le caret lui-même — zéro séparateur compté.
         */
        private fun startOfList(source: String, caret: Int): Int {
            val stack = mutableListOf<Int>()
            var inChain = false
            var inCaractere = false
            var escaped = false
            val bound = caret.coerceAtMost(source.length)
            var i = start.coerceAtLeast(0)
            while (i < bound) {
                val c = source[i]
                if (escaped) {
                    escaped = false
                } else if (inChain) {
                    if (c == '"') inChain = false
                } else if (inCaractere) {
                    if (c == '\'') inCaractere = false
                } else {
                    when (c) {
                        '"' -> inChain = true
                        '\'' -> inCaractere = true
                        '(' -> stack.add(i)
                        ')' -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                    }
                }
                i++
            }
            return if (stack.isEmpty()) caret else stack.last() + 1
        }
    }

    /** Collecteur des appels (envois ET allocations — fiche 023). */
    private class CollectorCalls : VisitorResilient() {
        val calls = mutableListOf<CallEnveloppant>()

        override fun visitSending(node: MessageSend, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val arguments = node.arguments ?: emptyArray()
            calls.add(
                CallEnveloppant(
                    start = node.sourceStart,
                    end = node.sourceEnd,
                    arguments = arguments.map { it.sourceStart to it.sourceEnd },
                    binding = node.binding as? MethodBinding,
                    allocation = false,
                ),
            )
            return true
        }

        override fun visitAllocation(node: AllocationExpression, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
            val arguments = node.arguments ?: emptyArray()
            calls.add(
                CallEnveloppant(
                    start = node.sourceStart,
                    end = node.sourceEnd,
                    arguments = arguments.map { it.sourceStart to it.sourceEnd },
                    binding = node.binding as? MethodBinding,
                    allocation = true,
                ),
            )
            return true
        }
    }


    /**
     * La COMPLÉTION D'INSTRUCTION au caret (V-C3 — ADR 0026 (c), le geste
     * Ctrl+Shift+Enter de la référence) : réutilise la RÉFÉRENCE D'ÉQUILIBRAGE
     * du niveau 4 (v1.1.6 C2 — [refermer]) pour terminer l'instruction en
     * cours :
     *
     *  - littéral de chaîne/caractère OUVERT au caret → refermé ;
     *  - listes `(`/`[` ouvertes depuis le début de l'instruction → refermées
     *    (du plus interne au plus externe) ;
     *  - instruction SIMPLE → terminée par `;` ;
     *  - tête de CONTRÔLE (`if`, `while`, `for`, `switch`, `do`, `try`, `else`,
     *    `catch`, `finally`, `synchronized`) → suivie de ` {` (l'accolade
     *    fermante reste à la charge de la frappe — v1 documentée, USAGE §7.21).
     *
     * Le calcul est PUREMENT LEXICAL (aucun arbre, aucun verrou — servie dans
     * tous les régimes). L'édition s'insère AU CARET : le texte déjà tapé APRÈS
     * le caret sur la même instruction reste à sa charge (borne honnête).
     *
     * @param source le texte vivant.
     * @param caret la position du caret.
     * @return l'édition + le caret d'arrivée, ou null si l'instruction est déjà
     *   complète (rien à équilibrer — jamais d'édition vide).
     */
    public fun completerInstruction(source: String, caret: Int): EditInstruction? {
        if (caret < 0 || caret > source.length) return null
        // Début de l'instruction : le précédent `;`, `{` ou `}` (hors littéraux).
        var start = 0
        var inChain = false
        var inCaractere = false
        var escaped = false
        for (i in 0 until caret) {
            val c = source[i]
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (inChain) {
                if (c == '"') inChain = false
            } else if (inCaractere) {
                if (c == '\'') inCaractere = false
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    ';', '{', '}' -> start = i + 1
                }
            }
        }
        val head = source.substring(start, caret)
        if (head.isBlank()) return null
        // Tête de CONTRÔLE ? (premier jeton de l'instruction)
        val firstToken = head.trim().substringBefore(' ').substringBefore('(').substringBefore('{')
        val control = firstToken in TETES_OF_CONTROL
        // Pile des ouvrants depuis le début de l'instruction (littéraux franchis) —
        // état lexical RÉINITIALIÉ : le second balayage repart du début de
        // l'instruction, son état FINAL est celui du caret.
        inChain = false
        inCaractere = false
        escaped = false
        val stack = ArrayDeque<Char>()
        var i = start
        while (i < caret) {
            val c = source[i]
            if (escaped) {
                escaped = false
            } else if (c == '\\') {
                escaped = true
            } else if (inChain) {
                if (c == '"') inChain = false
            } else if (inCaractere) {
                if (c == '\'') inCaractere = false
            } else {
                when (c) {
                    '"' -> inChain = true
                    '\'' -> inCaractere = true
                    '(', '[' -> stack.addLast(c)
                    ')' -> if (stack.isNotEmpty() && stack.last() == '(') stack.removeLast()
                    ']' -> if (stack.isNotEmpty() && stack.last() == '[') stack.removeLast()
                }
            }
            i++
        }
        // Rien à équilibrer : honnête, null (instruction déjà complète).
        if (!inChain && !inCaractere && stack.isEmpty()) {
            if (head.trimEnd().endsWith(";") || head.trimEnd().endsWith("{")) return null
            // une instruction nue sans rien à refermer : un `;` la termine
            val pointVirgule = ";"
            return EditInstruction(caret, 0, pointVirgule, caret + pointVirgule.length)
        }
        val virguleTrainante = head.trimEnd().endsWith(",")
        val insertion = buildString {
            if (inChain) append('"')
            if (inCaractere) append('\'')
            if (virguleTrainante) append("0") // argument de secours (famille B du niveau 4)
            while (stack.isNotEmpty()) {
                when (stack.removeLast()) {
                    '(' -> append(')')
                    '[' -> append(']')
                }
            }
            if (control) {
                append(" {")
            } else {
                append(';')
            }
        }
        return EditInstruction(caret, 0, insertion, caret + insertion.length)
    }

    /** Têtes d'instruction de CONTRÔLE (la complétion ouvre le bloc). */
    private val TETES_OF_CONTROL: Set<String> = setOf(
        "if", "while", "for", "switch", "do", "try", "else", "catch", "finally", "synchronized",
    )
}

/**
 * L'édition de COMPLÉTION D'INSTRUCTION (V-C3 — ADR 0026 (c)) : le texte à
 * insérer au caret pour équilibrer l'instruction en cours, avec la position
 * du caret APRÈS édition (le client applique puis déplace le caret).
 *
 * @property offset l'offset d'insertion (le caret courant).
 * @property longueur la longueur remplacée (0 : pure insertion).
 * @property texte le texte inséré (refermetures + terminateur).
 * @property caret la position du caret APRÈS application de l'édition.
 */
public class EditInstruction(
    public val offset: Int,
    public val length: Int,
    public val text: String,
    public val caret: Int,
)
