package jo.codeide.lsp.java.tools

/**
 * Édition de texte exprimée en offsets de la source ORIGINALE (étage N7 —
 * cahier fiches 016 et 029) : le substrat commun du formatage de plage et
 * des éditions additionnelles de complétion.
 *
 * Contrat transverse (fiche 016, note de réécriture) : une liste d'éditions
 * voyage en ordre CROISSANT d'offset et ses plages sont DISJOINTES — c'est
 * ce qui permet au client LSP de les appliquer en ordre DÉCROISSANT sans
 * invalider les offsets amont. La plage principale d'un item de complétion
 * et ses éditions additionnelles obéissent à la même interdiction de
 * chevauchement (fiche 029, contrainte LSP).
 *
 * @property offset le début de la plage remplacée, dans la source originale.
 * @property longueur la longueur de la plage remplacée (0 = insertion
 *   pure — p. ex. l'insertion d'un import à l'ancre, fiche 029).
 * @property texte le texte de remplacement ("" = suppression pure — p. ex.
 *   la suppression du récepteur d'une template postfixe).
 */
public data class EditText(
    public val offset: Int,
    public val length: Int,
    public val text: String,
)

/**
 * Application d'une liste d'éditions à une source (fiche 016 : le client
 * LSP applique en ordre DÉCROISSANT d'offset — les offsets amont restent
 * valides parce que les éditions sont disjointes).
 *
 * @param source la source originale.
 * @param editions les éditions (n'importe quel ordre — triées ici).
 * @return le texte résultat de l'application de toutes les éditions.
 */
public fun applyEdits(source: String, edits: List<EditText>): String {
    val sb = StringBuilder(source)
    // Ordre DÉCROISSANT : chaque remplacement laisse intacts les offsets
    // des éditions situées en amont.
    for (edit in edits.sortedByDescending { it.offset }) {
        val end = (edit.offset + edit.length).coerceAtMost(sb.length)
        sb.replace(edit.offset.coerceAtMost(sb.length), end, edit.text)
    }
    return sb.toString()
}
