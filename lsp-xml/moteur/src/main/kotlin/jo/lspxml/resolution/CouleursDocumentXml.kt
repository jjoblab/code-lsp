package jo.lspxml.resolution

import jo.lspxml.api.CouleurDocumentXml
import jo.lspxml.api.PresentationCouleurXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement
import jo.lspxml.resources.IndexResources
import java.io.File

/**
 * COULEURS DE DOCUMENT (`textDocument/documentColor` et
 * `colorPresentation`, lot L3 du plan 1.3.0) : chaque littéral
 * `#RGB`, `#ARGB`, `#RRGGBB`, `#AARRGGBB` d'une valeur d'attribut et
 * chaque référence `@color/nom` RÉSOLUE par l'index (la valeur du
 * déclarant `values`, tampon ouvert puis disque) devient une couleur
 * LSP (RGBA 0..1) — l'éditeur peut afficher la pastille et l'ouvrir
 * en sélecteur.
 *
 * Honnêteté (X4/D3) : une référence `@color/…` non résolue (index
 * froid, ressource par FICHIER sans valeur, déclarant illisible) ne
 * rend RIEN ; une valeur sans forme de couleur ne rend RIEN. Le
 * format `?attr/…` n'est PAS une couleur (un attribut de thème).
 */
/**
 * Exemptions detekt ciblées (règle 16) : LoopWithTooManyJumpStatements
 * — les continue du balayage (valeur absente, plage absente, déclarant
 * illisible) sont des états DISTINCTS du contrat best-effort D3 ;
 * MagicNumber — les longueurs de formes hexadécimales (3, 4, 6, 8)
 * sont le CATALOGUE du format de couleur Android, pas des nombres
 * magiques.
 */
@Suppress("LoopWithTooManyJumpStatements", "MagicNumber")
internal object CouleursDocumentXml {
    /** Formes hexadécimales admissibles : #RGB, #ARGB, #RRGGBB, #AARRGGBB. */
    private val FORME_HEXA = Regex("[0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8}")
    /**
     * Couleurs du document : littéraux hexadécimaux et références
     * `@color/…` résolues, ordonnées par position.
     */
    internal fun couleurs(
        document: DocumentXml,
        index: IndexResources,
    ): List<CouleurDocumentXml> {
        val results = mutableListOf<CouleurDocumentXml>()
        for (element in elementsOf(document)) {
            for (attribute in element.attributes) {
                val value = attribute.value ?: continue
                val range = attribute.rangeValue ?: continue
                couleurLitterale(value, range)?.let { results.add(it) }
                results.addAll(couleursReference(value, range, index))
            }
        }
        return results.sortedBy { couleur -> couleur.start }
    }

    /**
     * Présentation d'une couleur (colorPresentation) : le libellé
     * canonique `#AARRGGBB` (alpha omis s'il est opaque) et l'édition
     * de remplacement de la plage d'origine par CE libellé.
     */
    internal fun presentation(
        couleur: CouleurDocumentXml,
    ): PresentationCouleurXml {
        val label = labelOf(couleur)
        return PresentationCouleurXml(
            start = couleur.start,
            end = couleur.end,
            label = label,
        )
    }

    /** Libellé canonique `#RRGGBB` (opaque) ou `#AARRGGBB`. */
    private fun labelOf(couleur: CouleurDocumentXml): String {
        fun byte(value: Double): String =
            Math.round(value * 255.0).toInt().toString(16).padStart(2, '0')
        val rvb = byte(couleur.rouge) + byte(couleur.vert) + byte(couleur.bleu)
        return if (couleur.alpha >= 1.0) {
            "#$rvb"
        } else {
            "#" + byte(couleur.alpha) + rvb
        }
    }

    /**
     * Littéral hexadécimal de la valeur ENTIÈRE — `#RGB`, `#ARGB`,
     * `#RRGGBB`, `#AARRGGBB` ; `null` pour toute autre forme (le
     * préfixe canal `@android:color/…` n'est pas un littéral).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — chaque garde
     * (sans #, forme non reconnue, longueur inconnue) est une ISSUE
     * distincte du catalogue de formes.
     */
    @Suppress("ReturnCount")
    private fun couleurLitterale(
        value: String,
        range: jo.lspxml.parse.TextRange,
    ): CouleurDocumentXml? {
        if (!value.startsWith("#")) return null
        val hex = value.substring(1)
        if (!hex.matches(FORME_HEXA)) {
            return null
        }
        return when (hex.length) {
            3 -> CouleurDocumentXml(
                start = range.start + 1,
                end = range.end,
                rouge = channel(hex[0], hex[0]),
                vert = channel(hex[1], hex[1]),
                bleu = channel(hex[2], hex[2]),
                alpha = 1.0,
            )
            4 -> couleurOfChannelSimple(range, hex)
            6 -> CouleurDocumentXml(
                start = range.start + 1,
                end = range.end,
                rouge = channel(hex[0], hex[1]),
                vert = channel(hex[2], hex[3]),
                bleu = channel(hex[4], hex[5]),
                alpha = 1.0,
            )
            8 -> CouleurDocumentXml(
                start = range.start + 1,
                end = range.end,
                rouge = channel(hex[2], hex[3]),
                vert = channel(hex[4], hex[5]),
                bleu = channel(hex[6], hex[7]),
                alpha = channel(hex[0], hex[1]),
            )
            else -> null
        }
    }

    /** `#ARGB` : quatre nibbles (canal simple). */
    private fun couleurOfChannelSimple(
        range: jo.lspxml.parse.TextRange,
        hex: String,
    ): CouleurDocumentXml =
        CouleurDocumentXml(
            start = range.start + 1,
            end = range.end,
            rouge = channel(hex[1], hex[1]),
            vert = channel(hex[2], hex[2]),
            bleu = channel(hex[3], hex[3]),
            alpha = channel(hex[0], hex[0]),
        )

    /** Canal 0..1 d'une paire de nibbles hexadécimaux. */
    private fun channel(
        high: Char,
        low: Char,
    ): Double = ((Character.digit(high, 16) * 16 + Character.digit(low, 16)) / 255.0)

    /**
     * Références `@color/nom` de la valeur — résolues par l'index
     * (valeur du déclarant `values`, tampon ouvert puis disque) ; le
     * déclarant porte un littéral (récursif borné : un pas — une
     * référence qui pointe une référence n'est pas suivie, D3).
     *
     * Exemptions detekt ciblées (règle 16) : ReturnCount — chaque
     * garde (sans @color/, nom vide, déclarant sans littéral) est une
     * ISSUE distincte du conservatisme D3 ; SwallowedException — la
     * lecture disque best-effort EST le contrat (illisible = référence
     * non résolue, jamais une couleur fausse).
     */
    @Suppress("ReturnCount", "SwallowedException")
    private fun couleursReference(
        value: String,
        range: jo.lspxml.parse.TextRange,
        index: IndexResources,
    ): List<CouleurDocumentXml> {
        if (!value.startsWith("@color/")) return emptyList()
        val name = value.removePrefix("@color/")
        if (name.isEmpty()) return emptyList()
        val declarants = index.declarantsOf("color", name)
        for (declaring in declarants) {
            if (declaring.range == jo.lspxml.parse.TextRange(0, 0)) continue
            val text =
                try {
                    declaring.file.readText()
                } catch (t: Throwable) {
                    continue // illisible : référence non résolue (D3)
                }
            // La valeur du déclarant : l'élément <color name="nom">.
            val couleur = parseurCouleurOf(text, name) ?: continue
            val rangeName = value.length - name.length + range.start
            return listOf(
                CouleurDocumentXml(
                    start = rangeName,
                    end = rangeName + name.length,
                    rouge = couleur.substringBefore(',').toDouble() / 255.0,
                    vert = couleur.substringAfter(',').substringBefore(',').toDouble() / 255.0,
                    bleu = couleur.substringAfterLast(',').toDouble() / 255.0,
                    alpha = 1.0,
                ),
            )
        }
        return emptyList()
    }

    /**
     * Littéral hexadécimal du déclarant `<color name="[nom]">#…</color>`
     * — renvoie « r,g,b » en octets DÉCIMAUX ; `null` sans littéral.
     */
    private fun parseurCouleurOf(
        text: String,
        name: String,
    ): String? {
        val regex = Regex("<color\\s+name=\"$name\"\\s*>\\s*(#[0-9a-fA-F]+)\\s*</color>")
        val littéral = regex.find(text)?.groupValues?.get(1) ?: return null
        val hex = littéral.removePrefix("#")
        return when (hex.length) {
            6 ->
                "${Integer.parseInt(hex.substring(0, 2), 16)}," +
                    "${Integer.parseInt(hex.substring(2, 4), 16)}," +
                    "${Integer.parseInt(hex.substring(4, 6), 16)}"
            8 -> {
                // Alpha en tête : ignoré pour la pastille RVB (l'alpha du
                // déclarant n'est pas celui de la RÉFÉRENCE, D3).
                "${Integer.parseInt(hex.substring(2, 4), 16)}," +
                    "${Integer.parseInt(hex.substring(4, 6), 16)}," +
                    "${Integer.parseInt(hex.substring(6, 8), 16)}"
            }
            else -> null
        }
    }

    /** Tous les éléments du document, en FLUX plat (miroir session). */
    private fun elementsOf(document: DocumentXml): Sequence<XmlElement> =
        document.roots.asSequence().flatMap { sequenceOf(it) + it.descendants().asSequence() }
}
