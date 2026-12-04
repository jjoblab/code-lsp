package jo.lspxml.session

import jo.lspxml.api.QuickfixXml
import jo.lspxml.api.EditXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement

/**
 * QUICK-FIXES du moteur XML (XE4, LSP_XML.md §5 — « insérer xmlns,
 * renommer "did you mean" ») : le moteur rend des ÉDITIONS neutres
 * (décalages + remplacements), l'hôte traduit en CodeAction LSP —
 * miroir de `importsCandidats` Kotlin (le moteur possède la
 * SÉMANTIQUE, l'hôte possède le document).
 */
internal object QuickfixesXml {
    /** URI de l'espace de noms Android (insertion xmlns). */
    private const val URI_ANDROID: String = "http://schemas.android.com/apk/res/android"

    /** Nombre maximum de « did you mean » par balise. */
    private const val CAP_DID_YOU_MEAN: Int = 4

    /**
     * Correctif du diagnostic `xml.manqueXmlnsAndroid` : insérer
     * `xmlns:android="…"` juste APRÈS le nom de la racine (là où
     * Android Studio l'insère).
     */
    internal fun insertXmlnsAndroid(document: DocumentXml): List<QuickfixXml> {
        val root = document.root ?: return emptyList()
        val insertion = root.rangeName.end
        return listOf(
            QuickfixXml(
                title = "Insérer xmlns:android sur « ${root.name} »",
                edits =
                    listOf(
                        EditXml(
                            start = insertion,
                            end = insertion,
                            text = " xmlns:android=\"$URI_ANDROID\"",
                        ),
                    ),
            ),
        )
    }

    /**
     * Correctifs du diagnostic `xml.tagInconnu` : « did you mean » —
     * les balises du catalogue les PLUS PROCHES (préfixe commun le
     * plus long, puis distance d'édition bornée) ; chaque candidat
     * REMPLACE le nom (ouvrante ET fermante si présente).
     */
    internal fun renommerBalise(
        element: XmlElement,
        catalog: CatalogPlateforme?,
    ): List<QuickfixXml> {
        if (catalog == null) return emptyList()
        val candidates = candidatesProches(element.name, catalog)
        return candidates.map { candidate ->
            val edits =
                mutableListOf(
                    EditXml(
                        start = element.rangeName.start,
                        end = element.rangeName.end,
                        text = candidate,
                    ),
                )
            element.rangeClosing?.let { closing ->
                // Le nom dans la fermante : même longueur, décalée de
                // `</` depuis le début de fermante.
                edits.add(
                    EditXml(
                        start = closing.start + 2,
                        end = closing.start + 2 + element.name.length,
                        text = candidate,
                    ),
                )
            }
            QuickfixXml(
                title = "Remplacer « ${element.name} » par « $candidate »",
                edits = edits,
            )
        }
    }

    /**
     * Candidats les plus proches : PREFIXE commun d'abord (TextV →
     * TextView), puis distance de Levenshtein bornée sur les noms du
     * catalogue.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les branches
     * sont les DEUX stratégies de rapprochement (préfixe exact, puis
     * distance) — chacune court-circuite l'autre.
     */
    @Suppress("ReturnCount")
    private fun candidatesProches(
        name: String,
        catalog: CatalogPlateforme,
    ): List<String> {
        if (name.length < 2) return emptyList()
        val perPrefix =
            catalog.balises.keys
                .filter { it != name && it.startsWith(name) }
                .sorted()
                .take(CAP_DID_YOU_MEAN)
        if (perPrefix.isNotEmpty()) return perPrefix
        // Distance bornée : au plus la moitié du nom tapé.
        val bound = name.length / 2
        return catalog.balises.keys
            .filter { it != name && it.length >= 2 }
            .map { it to distance(name, it, bound) }
            .filter { (_, distance) -> distance <= bound }
            .sortedBy { (nameCandidate, distance) -> distance * DISTANCE_WEIGHT + nameCandidate.length }
            .map { (nameCandidate, _) -> nameCandidate }
            .take(CAP_DID_YOU_MEAN)
    }

    /**
     * Distance de Levenshtein BORNÉE ([borne] max — coupe les
     * candidats absurdes tôt), algorithme à une ligne précédente.
     */
    private fun distance(
        a: String,
        b: String,
        bound: Int,
    ): Int {
        if (kotlin.math.abs(a.length - b.length) > bound) return bound + 1
        val previous = IntArray(b.length + 1) { it }
        val current = IntArray(b.length + 1)
        for (indexA in 1..a.length) {
            current[0] = indexA
            for (indexB in 1..b.length) {
                val substitution =
                    previous[indexB - 1] + if (a[indexA - 1] == b[indexB - 1]) 0 else 1
                current[indexB] =
                    minOf(
                        previous[indexB] + 1,
                        current[indexB - 1] + 1,
                        substitution,
                    )
            }
            System.arraycopy(current, 0, previous, 0, current.size)
        }
        return previous[b.length]
    }

    /** Poids de tri : la distance domine, la longueur départage. */
    private const val DISTANCE_WEIGHT: Int = 10
}
