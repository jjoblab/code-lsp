package jo.lspxml.parse

/**
 * Entités XML — utilitaires PARTAGÉS parseur/règles (XE1) : validation
 * de FORME (`&nom;`, `&#123;`, `&#x1F;`) et décodage. Le registre exact
 * des noms appartient à aapt : la forme suffit à notre décision (X4
 * conservatoire — une forme inconnue reste TELLE QUELLE, jamais de
 * faux diagnostic).
 */

/** Base hexadécimale des entités numériques `&#x1F;`. */
private const val BASE_HEXA: Int = 16

/** Base décimale des entités numériques `&#123;`. */
private const val BASE_DECIMALE: Int = 10

/**
 * Longueur d'une entité LÉGALE démarrant à [debut] dans [texte] (l'&
 * et le `;` compris), `0` si la forme n'est pas légale — utilisée par
 * le parseur (esperluettes notées par section) et par les règles
 * (esperluettes dans les valeurs d'attribut) : UNE seule définition.
 */
internal fun lengthEntityLegale(
    text: CharSequence,
    start: Int,
): Int {
    if (start >= text.length || text[start] != '&') return 0
    val endBody = endBodyEntity(text, start + 1)
    val legale = endBody > start + 1 && endBody < text.length && text[endBody] == ';'
    return if (legale) endBody + 1 - start else 0
}

/**
 * Fin du CORPS de l'entité démarrant à [debutCorps] (après l'&) —
 * gère le préfixe `#`/`#x` puis scanne les caractères admissibles.
 */
private fun endBodyEntity(
    text: CharSequence,
    startBody: Int,
): Int {
    var cursor = startBody
    var numerique = false
    if (cursor < text.length && text[cursor] == '#') {
        numerique = true
        cursor += 1
        if (cursor < text.length && (text[cursor] == 'x' || text[cursor] == 'X')) cursor += 1
    }
    while (cursor < text.length && text[cursor].isCaractereEntity(numerique)) {
        cursor += 1
    }
    return cursor
}

/** Caractère de corps d'entité : chiffre (numérique) ou nom (nommée). */
private fun Char.isCaractereEntity(numerique: Boolean): Boolean =
    if (numerique) {
        isDigit() || this in 'a'..'f' || this in 'A'..'F'
    } else {
        isLetterOrDigit() || this == '.' || this == '-' || this == '_'
    }

/**
 * Décode les entités XML d'une valeur d'attribut (`&lt;` `&gt;` `&amp;`
 * `&apos;` `&quot;` + numériques) — les formes inconnues restent telles
 * quelles (conservatoire : aapt tranchera).
 */
internal fun decoderEntities(brute: String): String {
    if (!brute.contains('&')) return brute
    val sb = StringBuilder(brute.length)
    var cursor = 0
    while (cursor < brute.length) {
        val entity = decoderAEntity(brute, cursor)
        if (entity == null) {
            sb.append(brute[cursor])
            cursor += 1
        } else {
            sb.append(entity.caractere)
            cursor = entity.end
        }
    }
    return sb.toString()
}

/** Entité décodée (caractère + position APRÈS le `;`). */
private class EntityDecodee(
    val caractere: Char,
    val end: Int,
)

/** Décode l'entité démarrant à [debut] de [brute], `null` si illégale. */
private fun decoderAEntity(
    brute: String,
    start: Int,
): EntityDecodee? {
    val length = lengthEntityLegale(brute, start)
    if (length == 0) return null
    val pointVirgule = start + length - 1
    val caractere = decoderBody(brute.substring(start + 1, pointVirgule))
    return caractere?.let { EntityDecodee(it, pointVirgule + 1) }
}

/** Corps d'entité (`lt`, `amp`, `#123`, `#x1F`) → caractère. */
private fun decoderBody(body: String): Char? =
    when (body) {
        "lt" -> '<'
        "gt" -> '>'
        "amp" -> '&'
        "apos" -> '\''
        "quot" -> '"'
        else -> decoderNumerique(body)
    }

/**
 * Entité numérique (`#123` ou `#x1F`) → caractère, `null` si invalide.
 *
 * Exemption detekt ciblée (règle 16) : SwallowedException — le décodage
 * numérique est BEST-EFFORT par contrat (une entité malformée reste
 * TELLE QU ELLE, l'exception est le signal, pas une perte).
 */
@Suppress("SwallowedException")
private fun decoderNumerique(body: String): Char? {
    if (!body.startsWith("#")) return null
    return try {
        if (body.length > 2 && (body[1] == 'x' || body[1] == 'X')) {
            body.substring(2).toInt(BASE_HEXA).toChar()
        } else {
            body.substring(1).toInt(BASE_DECIMALE).toChar()
        }
    } catch (t: Throwable) {
        null
    }
}
