package jo.lspxml.context

import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement

/**
 * Scanner de POSITION du curseur (XE2, LSP_XML.md §4.1 « context » —
 * motif projet tiers de référence : UN scanner décide où est le caret, les
 * contributeurs de complétion n'ont plus qu'à consommer) : nom de
 * BALISE (juste après `<`), nom d'ATTRIBUT (dans une balise ouverte),
 * VALEUR (entre guillemets) ou MUET (texte, fermante, hors balise —
 * jamais de proposition inventée, X4).
 *
 * Le scan est LEXICAL depuis le dernier `<` avant le curseur (le DOM
 * tolérant ne garantit pas un élément pour un nom à moitié tapé) : il
 * RE-parcourt la balise en respectant les guillemets — un `>` DANS une
 * valeur ne clôt pas la balise, un `<` DANS une valeur borne le scan
 * conservativement (Muet — mieux vaut sous-compléter que mal
 * compléter).
 */
public object ContextCursor {
    /**
     * Où est le curseur dans [texte] à [decalage] ?
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — chaque sortie
     * est un ÉTAT du scanner (sans `<`, caractère de structure, zone
     * ouverte) — un return unique noierait la machine.
     *
     * @param texte source intégrale du document.
     * @param decalage position du curseur (décalage de caractères).
     * @param document DOM tolérant (parent/élément courants — le scan
     *        lexical donne la ZONE, le DOM donne les CONTEXTES).
     */
    @Suppress("ReturnCount")
    public fun analyze(
        text: CharSequence,
        offset: Int,
        document: DocumentXml,
    ): Context {
        val bound = offset.coerceIn(0, text.length)
        // Dernier `<` STRICTEMENT avant le curseur : `<|` (rien tapé)
        // relève du nom de balise, `a<|` aussi.
        var lt = -1
        for (index in (bound - 1) downTo 0) {
            if (text[index] == '<') {
                lt = index
                break
            }
        }
        if (lt < 0) return Context.Muet
        val after = text.getOrNull(lt + 1)
        if (after == null) return Context.NameOfBalise("", containerOf(document, lt))
        if (after == '/' || after == '!' || after == '?') {
            // Fermante, commentaire, PI : jamais de complétion.
            return Context.Muet
        }
        return scannerBalise(text, bound, lt, document)
    }

    /**
     * Scan du CONTENU de la balise ouverte à [lt] (respect des quotes).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount/Complexity — le
     * scan traverse les ÉTATS du protocole de balise (nom, blancs,
     * attributs, fermeture) — chaque branche est une position de
     * curseur DISTINCTE, pas un regroupement de convenance.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private fun scannerBalise(
        text: CharSequence,
        offset: Int,
        lt: Int,
        document: DocumentXml,
    ): Context {
        var cursor = lt + 1
        val length = text.length

        // ── Nom de balise ─────────────────────────────────────────
        val startName = cursor
        while (cursor < length && !isSeparateurName(text[cursor])) cursor += 1
        val endName = cursor
        if (offset <= endName) {
            val prefix = text.subSequence(startName, minOf(offset, endName)).toString()
            return Context.NameOfBalise(prefix, containerOf(document, lt))
        }
        // Sauter les blancs (le curseur vient de passer le nom).
        while (cursor < length && text[cursor].isWhitespace()) cursor += 1
        if (cursor >= length) {
            // `<Nom |` en fin de frappe : zone d'attribut ouverte.
            return Context.NameAttribute("", elementOf(document, lt))
        }

        // ── Attributs ─────────────────────────────────────────────
        while (cursor < length) {
            when (val current = text[cursor]) {
                '>' -> return Context.Muet // balise CLOSE après le curseur : zone texte

                '/' -> {
                    if (text.getOrNull(cursor + 1) == '>') return Context.Muet
                    cursor += 1
                }

                else -> {
                    if (current.isWhitespace()) {
                        cursor += 1
                        continue
                    }
                    val scan = scannerAttribute(text, offset, cursor, document, lt)
                    scan.context?.let { return it }
                    // La POSITION suivante voyage dans le résultat (un
                    // paramètre Kotlin est un val — la boucle avance).
                    cursor = scan.prochain
                }
            }
        }
        // Fin de texte sans `>` : zone d'attribut ouverte (frappe).
        return Context.NameAttribute("", elementOf(document, lt))
    }

    /** Résultat du scan d'un attribut : contexte éventuel + position SUIVANTE. */
    private class ResultScan(
        val context: Context?,
        val prochain: Int,
    )

    /**
     * Scan d'UN attribut depuis [debut] — nom, `=` optionnel, valeur
     * quotée optionnelle ; rend le contexte si le curseur y tombe,
     * `null` sinon AVEC la position suivant l'attribut (la boucle
     * appelante avance — garantie de progrès : au moins un caractère).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount/Complexity — les
     * branches sont les ÉTATS de reprise du guillemet (dans le nom,
     * après le `=`, dans la valeur, au-delà) — le même contrat que
     * lireValeurAttribut du parseur.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod")
    private fun scannerAttribute(
        text: CharSequence,
        offset: Int,
        start: Int,
        document: DocumentXml,
        lt: Int,
    ): ResultScan {
        val length = text.length
        var cursor = start
        while (cursor < length && !isSeparateurAttribute(text[cursor])) cursor += 1
        val endName = cursor
        // Nom de l'attribut (avec préfixe `android:` éventuel).
        if (offset <= endName) {
            val prefix = text.subSequence(start, minOf(offset, endName)).toString()
            return ResultScan(Context.NameAttribute(prefix, elementOf(document, lt)), endName)
        }
        // Chercher un `=` (en sautant les blancs) puis une valeur quotée.
        var probe = cursor
        while (probe < length && text[probe].isWhitespace()) probe += 1
        if (probe < length && text[probe] == '=') {
            probe += 1
            while (probe < length && text[probe].isWhitespace()) probe += 1
            val quote = text.getOrNull(probe)
            if (quote == '"' || quote == '\'') {
                var end = probe + 1
                while (end < length && text[end] != quote && text[end] != '<') end += 1
                if (offset > probe && offset <= end) {
                    // Curseur DANS la valeur (après l'ouverture, jusqu'à
                    // la fermeture incluse — frappe en cours).
                    val prefix = text.subSequence(probe + 1, minOf(offset, end)).toString()
                    return ResultScan(
                        Context.Value(
                            prefixTape = prefix,
                            element = elementOf(document, lt),
                            attribute = text.subSequence(start, endName).toString(),
                        ),
                        end,
                    )
                }
                // Curseur au-delà : continuer APRÈS la valeur.
                val afterValue = if (end < length && text[end] == quote) end + 1 else end
                return ResultScan(null, afterValue)
            }
        }
        // Attribut sans valeur : avancer d'un cran minimum (jamais de
        // boucle infinie) puis jusqu'au prochain non-blanc.
        return ResultScan(null, maxOf(endName, start + 1))
    }

    /**
     * Élément LE PLUS PROFOND dont la balise ouvrante COMMENCE à [lt]
     * (le tag en cours de frappe, nom encore incomplet — le parseur
     * l'a créé dès que le nom existe) ; `null` si aucun (nom vide).
     */
    private fun elementOf(
        document: DocumentXml,
        lt: Int,
    ): XmlElement? {
        var found: XmlElement? = null
        fun sonder(element: XmlElement) {
            if (element.rangeOpening.start == lt) found = element
            element.children.forEach { sonder(it) }
        }
        document.roots.forEach { sonder(it) }
        return found
    }

    /**
     * Conteneur LE PLUS PROFOND ouvert à [position] (le PARENT d'un
     * nom de balise en frappe) : ouvrante AVANT la position, fermante
     * (si elle existe) APRÈS — le document est le flux, la pile du
     * parseur est implicite dans les plages.
     */
    private fun containerOf(
        document: DocumentXml,
        position: Int,
    ): XmlElement? {
        var found: XmlElement? = null
        var depth = -1
        fun sonder(element: XmlElement, level: Int) {
            val opens = element.rangeOpening.start < position
            val referme =
                element.rangeClosing == null ||
                    (element.rangeClosing as TextRange).start > position
            if (opens && referme && level > depth) {
                found = element
                depth = level
            }
            element.children.forEach { sonder(it, level + 1) }
        }
        document.roots.forEach { sonder(it, 0) }
        return found
    }

    /** Séparateur de nom de balise (espace, `/`, `>`, `?`). */
    private fun isSeparateurName(c: Char): Boolean =
        c.isWhitespace() || c == '/' || c == '>' || c == '?'

    /** Séparateur de nom d'attribut (espace, `=`, `/`, `>`, `<`, quotes). */
    private fun isSeparateurAttribute(c: Char): Boolean =
        c.isWhitespace() || c == '=' || c == '/' || c == '>' || c == '<' || c == '"' || c == '\''
}

/** Zone du curseur — le scanner tranche, les contributeurs consomment. */
public sealed interface Context {
    /** Aucune complétion (texte, fermante, hors balise). */
    public data object Muet : Context

    /**
     * Nom de BALISE en frappe (juste après `<`).
     *
     * @property prefixeTape ce qui est déjà tapé du nom (peut être vide).
     * @property parent conteneur ouvert à la position (le futur parent
     *           de l'élément — XE2 propose toutes les vues, le parent
     *           servira au filtrage ultérieur).
     */
    public data class NameOfBalise(
        public val prefixTape: String,
        public val parent: XmlElement?,
    ) : Context

    /**
     * Nom d'ATTRIBUT en frappe (dans une balise ouverte, avant le `=`).
     *
     * @property prefixeTape préfixe tapé (avec son deux-points —
     *           `android:te` : les contributeurs DISTINGUENT les
     *           espaces de noms sur ce préfixe).
     * @property element élément porteur (tag en cours — `null` si le
     *           nom de balise n'existe pas encore).
     */
    public data class NameAttribute(
        public val prefixTape: String,
        public val element: XmlElement?,
    ) : Context

    /**
     * VALEUR d'attribut en frappe (entre guillemets).
     *
     * @property prefixeTape valeur partielle tapée.
     * @property element élément porteur.
     * @property attribut nom COMPLET de l'attribut en cours de valeur
     *           (`android:text`) — le contributeur valeurs en déduit
     *           le format (XE3).
     */
    public data class Value(
        public val prefixTape: String,
        public val element: XmlElement?,
        public val attribute: String,
    ) : Context
}
