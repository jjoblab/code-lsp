package jo.lspxml.parse

/**
 * Parseur XML TOLÉRANT écrit main (XE1, décision X1 : un parseur
 * strict, XmlPullParser compris, est inutilisable pour l'ÉDITION ;
 * un parseur d'éditeur doit reprendre sur un buffer à moitié tapé).
 *
 * **Ne lève JAMAIS** sur un buffer à moitié tapé : les balises non
 * fermées se rétablissent par une PILE DE NOMS OUVERTS avec diagnostics
 * de récupération (cadrage §4.2) :
 * - une balise ouvrante jamais refermée à la fin du texte → diagnostic
 *   `xml.tagNonFermee` SUR SON NOM (sauf balise EN ÉDITION — le `>`
 *   n'est pas encore tapé, aucun marqueur à chaud) ;
 * - une balise fermante sans ouvrante correspondante → `xml.tagOrpheline`
 *   sur le nom de la fermante, la fermante est IGNORÉE (l'arbre vit) ;
 * - une fermante qui referme des éléments intermédiaires ouverts
 *   (`<a><b></a>` — b implicitement refermé par `</a>`) → UN diagnostic
 *   `xml.tagFermanteIncoherente` sur la fermante, les intermédiaires
 *   sont refermés IMPLICITEMENT (reprise par pile, jamais de rejet) ;
 * - un guillemet de valeur non refermé → `xml.guillemetNonFerme`, la
 *   valeur s'arrête au prochain `<` (ou à la fin : frappe en cours) et
 *   la balise devient EN ÉDITION (pas de second marqueur en cascade) ;
 * - les esperluettes non échappées du TEXTE sont notées par section
 *   (la règle `xml.entiteInvalide` les transforme en diagnostics).
 *
 * Ce que le parseur IGNORE volontairement (conservatoire, X4) : les
 * `<` isolés dans le texte (rejetés par aapt, hors périmètre initial),
 * les valeurs non quotées (tolérées silencieusement), le DOCTYPE
 * (consommé, jamais validé — les ressources n'en portent pas).
 *
 * Construction en DEUX phases : le parcours empile/dépile des nœuds EN
 * CONSTRUCTION (mutables, enfants par référence) ; [construire]
 * matérialise ensuite l'arbre immuable TOUJOURS DESCENDANT (le parent
 * existe avant ses enfants — la référence [XmlElement.parent] est
 * résolue d'office, jamais différée).
 *
 * Le parseur est SANS ÉTAT entre deux appels (le partage par le moteur
 * est sûr) ; l'analyse est un seul passage, mémoire proportionnelle à
 * l'arbre — budget < 10 ms pour 1 500 lignes (cadrage §6).
 */
public class ParseurXml {
    /**
     * Analyse [texte] en un DOM tolérant — ne lève jamais.
     */
    public fun analyze(text: CharSequence): DocumentXml {
        val state = State(text)
        state.executer()
        return state.build()
    }

    // ── Machine interne ─────────────────────────────────────────────

    /**
     * État de l'analyse : curseur + pile de noms ouverts + diagnostics
     * de récupération trouvés au passage (les règles de STRUCTURE vivent
     * dans rules/, ici : la SYNTAXE et la reprise).
     *
     * Exemption detekt ciblée (règle 16) : TooManyFunctions — machine
     * à états du parseur, une fonction PAR construction lexicale
     * (commence, consommer, fermer…) — la découper en fichiers casserait
     * la lecture UNITAIRE du parcours.
     */
    @Suppress("TooManyFunctions")
    private class State(
        private val text: CharSequence,
    ) {
        private val length = text.length

        /** Curseur de lecture. */
        private var position = 0

        /** Pile des éléments OUVERTS (le dernier = le plus profond). */
        private val opened = ArrayDeque<ElementEnConstruction>()

        /** Racines en construction (tous les éléments de premier niveau). */
        private val rootsConstruites = mutableListOf<ElementEnConstruction>()

        /** Sections de texte + esperluettes non échappées. */
        private val sections = mutableListOf<DocumentXml.SectionText>()

        /** Diagnostics de récupération produits au passage. */
        private val diagnostics = mutableListOf<DiagnosticRecuperation>()

        /**
         * Élément en construction — mutable pendant le parcours, la
         * liste [enfants] porte des NŒUDS de construction (la
         * matérialisation immuable est faite par [construire]).
         */
        private class ElementEnConstruction(
            val name: String,
            val rangeName: TextRange,
            val startBalise: Int,
            val parent: ElementEnConstruction?,
        ) {
            val attributes = mutableListOf<XmlAttribute>()

            val children = mutableListOf<ElementEnConstruction>()

            var autoClosing = false

            var enEdit = false

            var rangeClosing: TextRange? = null

            var endBalise = -1
        }

        /** Diagnostic de récupération syntaxique (offsets + code). */
        internal data class DiagnosticRecuperation(
            val code: String,
            val message: String,
            val range: TextRange,
        )

        // ── Parcours ───────────────────────────────────────────────

        fun executer() {
            while (position < length) {
                if (text[position] != '<') {
                    consumeText()
                } else {
                    when {
                        commence("<![CDATA[") -> consumeJusqua("]]>")

                        commence("<!--") -> consumeJusqua("-->")

                        commence("<?") -> consumeJusqua("?>")

                        commence("<!") -> consumeJusqua(">")

                        commence("</") -> consumeClosing()

                        else -> consumeOpening()
                    }
                }
            }
            closeAllATheEnd()
        }

        /**
         * Construit le DOM immuable depuis l'état — matérialisation
         * DESCENDANTE : le [XmlElement] du parent précède ceux de ses
         * enfants (sa liste est peupliée APRÈS sa création, jamais
         * fuit avant la fin de [construire]).
         */
        fun build(): DocumentXml {
            fun materialiser(
                node: ElementEnConstruction,
                parent: XmlElement?,
            ): XmlElement =
                XmlElement(
                    name = node.name,
                    attributes = node.attributes.toList(),
                    children = mutableListOf(),
                    parent = parent,
                    autoClosing = node.autoClosing,
                    enEdit = node.enEdit,
                    rangeName = node.rangeName,
                    rangeOpening = TextRange(node.startBalise, maxOf(node.endBalise, node.startBalise)),
                    rangeClosing = node.rangeClosing,
                ).also { built ->
                    val childrenBuilt = built.children as MutableList<XmlElement>
                    node.children.forEach { child ->
                        childrenBuilt.add(materialiser(child, built))
                    }
                }

            val roots = rootsConstruites.map { materialiser(it, null) }
            return DocumentXml(
                root = roots.firstOrNull(),
                roots = roots,
                sectionsText = sections.toList(),
                recuperations = diagnostics.map { RecuperationParseur(it.code, it.message, it.range) },
                length = length,
            )
        }

        /** [motif] commence-t-il à la position courante ? */
        private fun commence(pattern: String): Boolean = text.regionMatches(position, pattern, 0, pattern.length)

        /**
         * Consomme une section de TEXTE jusqu'au prochain `<` : les
         * esperluettes non échappées y sont notées (plages — la règle
         * `xml.entiteInvalide` les transforme).
         */
        private fun consumeText() {
            val start = position
            val esperluettes = mutableListOf<TextRange>()
            while (position < length && text[position] != '<') {
                if (text[position] == '&' && lengthEntityLegale(text, position) == 0) {
                    esperluettes.add(TextRange(position, position + 1))
                    // Une entité valide saute d'un bloc (les `;` y sont).
                }
                position += 1
            }
            sections.add(DocumentXml.SectionText(TextRange(start, position), esperluettes))
        }

        /**
         * Consomme jusqu'au [motif] fermant (CDATA, commentaire, PI,
         * DOCTYPE best-effort) ; motif introuvable : jusqu'à la fin
         * (frappe en cours — tolérant, SANS diagnostic : le bloc est
         * en train d'être tapé).
         */
        private fun consumeJusqua(pattern: String) {
            val end = find(pattern, since = position)
            position = if (end < 0) length else end + pattern.length
        }

        /** Prochaine occurrence de [motif] depuis [depuis], -1 si absente. */
        private fun find(pattern: String, since: Int): Int {
            var cursor = since
            while (cursor + pattern.length <= length) {
                var pareil = true
                for (index in pattern.indices) {
                    if (text[cursor + index] != pattern[index]) {
                        pareil = false
                        break
                    }
                }
                if (pareil) return cursor
                cursor += 1
            }
            return -1
        }

        // ── Balise fermante ────────────────────────────────────────

        /**
         * Consomme `</nom …>` : reprise par PILE (cadrage §4.2) —
         * correspondance exacte au sommet, sinon RECHERCHE dans la pile
         * (les intermédiaires sont refermés implicitement avec UN
         * diagnostic d'incohérence), sinon orpheline ignorée.
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount — chaque
         * sortie porte une DÉCISION de reprise DISTINCTE (nom
         * illisible, pile vide, orpheline, sommet exact, incohérence)
         * — un return unique noierait la machine de reprise.
         */
        @Suppress("ReturnCount")
        private fun consumeClosing() {
            val start = position
            position += 2 // `</`
            val rangeName = lireNameOfBalise()
            if (rangeName == null) {
                // `</>` ou `</` isolé : consommé jusqu'au `>` (tolérant).
                consumeJusqua(">")
                return
            }
            val name = text.substring(rangeName.start, rangeName.end)
            // Jusqu'au `>` (les fermantes ne portent pas d'attributs —
            // du texte parasite est consommé silencieusement).
            val end = find(">", since = position)
            val endBalise = if (end < 0) length else end + 1
            position = endBalise

            if (opened.isEmpty()) {
                diagnostics.add(
                    DiagnosticRecuperation(
                        code = CODE_TAG_ORPHELINE,
                        message = "balise fermante « /$name » sans balise ouvrante",
                        range = TextRange(start, endBalise),
                    ),
                )
                return
            }
            val top = opened.last()
            if (top.name == name) {
                top.rangeClosing = TextRange(start, endBalise)
                close(top)
                return
            }
            // Recherche du nom dans la pile (reprise tolérante) :
            val depth = opened.indexOfLast { it.name == name }
            if (depth < 0) {
                diagnostics.add(
                    DiagnosticRecuperation(
                        code = CODE_TAG_ORPHELINE,
                        message = "balise fermante « /$name » sans balise ouvrante",
                        range = TextRange(start, endBalise),
                    ),
                )
                return
            }
            val implicites = opened.size - 1 - depth
            diagnostics.add(
                DiagnosticRecuperation(
                    code = CODE_TAG_CLOSING_INCOHERENTE,
                    message =
                        "« /$name » referme $implicites élément(s) non fermé(s) " +
                            "« ${opened.last().name} »",
                    range = TextRange(start, endBalise),
                ),
            )
            // v0.134.1 — XP14 : Refermeture implicite. Les éléments
            // intermédiaires reçoivent une plageFermante (la position de
            // la fermante qui les referme implicitement) pour que
            // estFermee retourne true et que le DOM ne mente pas.
            while (opened.size - 1 > depth) {
                opened.last().rangeClosing = TextRange(start, endBalise)
                close(opened.last())
            }
            opened.last().rangeClosing = TextRange(start, endBalise)
            close(opened.last())
        }

        // ── Balise ouvrante ────────────────────────────────────────

        /**
         * Consomme `<nom attr="v" …>` ou `<nom … />` : l'élément entre
         * dans la pile ; les attributs se lisent jusqu'au `>` (ou à la
         * fin du texte : balise EN ÉDITION — frappe en cours, l'élément
         * reste pour la complétion, sans diagnostic).
         */
        private fun consumeOpening() {
            val startBalise = position
            position += 1 // `<`
            val rangeName = lireNameOfBalise()
            if (rangeName == null) {
                // `<` isolé (texte parasite) : un caractère de texte —
                // conservatoire X4, aucun diagnostic (hors périmètre).
                position = startBalise + 1
                return
            }
            val element =
                ElementEnConstruction(
                    name = text.substring(rangeName.start, rangeName.end),
                    rangeName = rangeName,
                    startBalise = startBalise,
                    parent = opened.lastOrNull(),
                )
            opened.addLast(element)
            lireAttributes(element)
        }

        /**
         * Lit les attributs de [element] jusqu'au `>`/`/>`/fin : noms,
         * `=`, valeurs quotées ou tolérées. Le [finBalise] de l'élément
         * est posé ici (`>` vu) ou laissé en ÉDITION (fin de texte).
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount — chaque
         * sortie est un ÉTAT de fin DISTINCT (fin de texte, `>` vu,
         * auto-fermante, `<` de reprise) — le when du protocole de
         * fin de balise.
         */
        @Suppress("ReturnCount")
        private fun lireAttributes(element: ElementEnConstruction) {
            while (true) {
                sauterBlancs()
                if (position >= length) {
                    element.enEdit = true
                    element.endBalise = length
                    return
                }
                val current = text[position]
                when {
                    current == '>' -> {
                        position += 1
                        element.endBalise = position
                        return
                    }

                    current == '<' -> {
                        // `<` dans une balise ouverte (guillemet non
                        // refermé, frappe en cours) : la balise devient
                        // EN ÉDITION, le `<` appartient à la suite du
                        // texte (le parseur y revient — pile vivante).
                        element.enEdit = true
                        element.endBalise = position
                        return
                    }

                    current == '/' -> {
                        position += 1
                        if (position < length && text[position] == '>') {
                            position += 1
                            element.autoClosing = true
                            element.endBalise = position
                            close(element)
                            return
                        }
                        // `/` parasite : consommé, la lecture continue.
                    }

                    current == '?' -> {
                        // `<?xml …?>` résiduel en corps : consommé.
                        position += 1
                    }

                    else -> lireUnAttribute(element)
                }
            }
        }

        /**
         * Lit UN attribut (nom [= valeur]) et l'attache à [element] —
         * nom, puis [lireValeurAttribut] si un `=` suit.
         */
        private fun lireUnAttribute(element: ElementEnConstruction) {
            val startName = position
            while (position < length && !text[position].isSeparateurAttribute()) {
                position += 1
            }
            if (position == startName) {
                // Caractère parasite dans la balise : consommé pour
                // progresser (jamais de boucle infinie).
                position += 1
                return
            }
            val rangeName = TextRange(startName, position)
            val name = text.substring(startName, position)
            sauterBlancs()
            if (position >= length || text[position] != '=') {
                // Attribut SANS valeur (outils `tools:`… ou fin de
                // frappe) : légal, toléré.
                element.attributes.add(XmlAttribute.ofNameRaw(name, null, null, rangeName, null))
                if (position >= length) {
                    element.enEdit = true
                    element.endBalise = length
                }
                return
            }
            position += 1
            sauterBlancs()
            lireValueAttribute(element, name, rangeName)
        }

        /**
         * Lit la VALEUR de l'attribut [nom] ([plageNom] son nom) :
         * quotée (`"…"`/`'…'`, reprise au `<` ou fin), ou NUE tolérée.
         *
         * Exemption detekt ciblée (règle 16) : ReturnCount/Complexity —
         * les branches sont les ÉTATS de reprise du guillemet (fermé,
         * fin de texte = frappe en cours SANS marqueur, cassé par un
         * `<` = diagnostic) — le contrat de tolérance X1 lui-même.
         */
        @Suppress("ReturnCount", "CyclomaticComplexMethod")
        private fun lireValueAttribute(
            element: ElementEnConstruction,
            name: String,
            rangeName: TextRange,
        ) {
            if (position >= length) {
                // `=` en fin de frappe : la valeur va venir.
                element.attributes.add(XmlAttribute.ofNameRaw(name, null, null, rangeName, null))
                element.enEdit = true
                element.endBalise = length
                return
            }
            val quote = text[position]
            if (quote != '"' && quote != '\'') {
                lireValueNue(element, name, rangeName)
                return
            }
            position += 1
            val startValue = position
            var end = position
            while (end < length && text[end] != quote) {
                if (text[end] == '<') break
                end += 1
            }
            val brute = text.substring(startValue, end)
            element.attributes.add(
                XmlAttribute.ofNameRaw(
                    name = name,
                    value = decoderEntities(brute),
                    valueBrute = brute,
                    rangeName = rangeName,
                    rangeValue = TextRange(startValue, end),
                ),
            )
            when {
                end < length && text[end] == quote -> position = end + 1

                end >= length -> {
                    // Guillemet courant jusqu'à la FIN du texte : frappe
                    // en cours — le guillemet va se refermer, AUCUN
                    // marqueur à chaud (X1) ; la balise passera EN
                    // ÉDITION par lireAttributs.
                    position = end
                }

                else -> {
                    // Guillemet non refermé CASSÉ par un `<` : reprise
                    // au chevron — diagnostic de récupération, la
                    // balise passera EN ÉDITION (pas de cascade).
                    diagnostics.add(
                        DiagnosticRecuperation(
                            code = CODE_QUOTE_NON_CLOSED,
                            message = "guillemet non fermé de la valeur de « $name »",
                            range = TextRange(startValue, end),
                        ),
                    )
                    position = end
                }
            }
        }

        /**
         * Valeur NON quotée : tolérée silencieusement (X4 — aapt la
         * rejette, notre périmètre initial la garde).
         */
        private fun lireValueNue(
            element: ElementEnConstruction,
            name: String,
            rangeName: TextRange,
        ) {
            val startValue = position
            while (position < length && !text[position].isSeparateurValueNue()) {
                position += 1
            }
            val brute = text.substring(startValue, position)
            element.attributes.add(
                XmlAttribute.ofNameRaw(
                    name = name,
                    value = decoderEntities(brute),
                    valueBrute = brute,
                    rangeName = rangeName,
                    rangeValue = TextRange(startValue, position),
                ),
            )
        }

        /** Nom de balise : tout sauf séparateurs de structure/espaces. */
        private fun lireNameOfBalise(): TextRange? {
            val start = position
            while (position < length && !text[position].isSeparateurName()) {
                position += 1
            }
            if (position == start) return null
            return TextRange(start, position)
        }

        private fun sauterBlancs() {
            while (position < length && text[position].isWhitespace()) position += 1
        }

        /**
         * Fin de texte : refermeture de toute la pile (avec diagnostics
         * sauf éléments en édition — frappe en cours, X1).
         */
        private fun closeAllATheEnd() {
            while (opened.isNotEmpty()) {
                val element = opened.last()
                if (element.endBalise < 0) {
                    element.endBalise = length
                    element.enEdit = true
                }
                if (!element.enEdit) {
                    diagnostics.add(
                        DiagnosticRecuperation(
                            code = CODE_TAG_NON_CLOSED,
                            message = "balise « ${element.name} » non fermée",
                            range = element.rangeName,
                        ),
                    )
                }
                close(element)
            }
        }

        /**
         * Dépile [element] (sommet de la pile par construction) et
         * l'attache aux enfants de son parent — ou aux racines. La
         * matérialisation immuable est DEFÉRÉE à [construire].
         */
        private fun close(element: ElementEnConstruction) {
            opened.removeLast()
            val parent = element.parent
            if (parent != null) {
                parent.children.add(element)
            } else {
                rootsConstruites.add(element)
            }
        }

        private fun CharSequence.substring(start: Int, end: Int): String {
            val sb = StringBuilder(end - start)
            for (index in start until end) sb.append(this[index])
            return sb.toString()
        }

        /** Séparateur de nom de balise (espace, `/`, `>`, `?`). */
        private fun Char.isSeparateurName(): Boolean =
            isWhitespace() || this == '/' || this == '>' || this == '?'

        /** Séparateur de nom d'attribut (espace, `=`, `/`, `>`, `<`). */
        private fun Char.isSeparateurAttribute(): Boolean =
            isWhitespace() || this == '=' || this == '/' || this == '>' || this == '<'

        /** Fin d'une valeur non quotée (espace, `>`, `/`, `<`). */
        private fun Char.isSeparateurValueNue(): Boolean =
            isWhitespace() || this == '>' || this == '/' || this == '<'
    }

    private companion object {
        private const val CODE_TAG_NON_CLOSED: String = "xml.tagNonFermee"
        private const val CODE_TAG_ORPHELINE: String = "xml.tagOrpheline"
        private const val CODE_TAG_CLOSING_INCOHERENTE: String = "xml.tagFermanteIncoherente"
        private const val CODE_QUOTE_NON_CLOSED: String = "xml.guillemetNonFerme"
    }
}
