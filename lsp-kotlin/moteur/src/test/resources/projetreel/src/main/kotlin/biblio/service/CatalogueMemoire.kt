package biblio.service

import biblio.model.Livre

/**
 * Implémentation mémoire du [Catalogue] : une liste simple, suffisant
 * pour le banc projet réel lspkotlin.
 */
class CatalogueMemoire : Catalogue {

    /** Les livres inscrits au catalogue. */
    private val livres = mutableListOf<Livre>()

    /**
     * Inscrit un livre au catalogue.
     *
     * @param livre le livre.
     * @return ce catalogue (chaînage).
     */
    fun ajouter(livre: Livre): CatalogueMemoire {
        livres.add(livre)
        return this
    }

    /** {@inheritDoc} */
    override fun rechercherParTitre(fragment: String): List<Livre> =
        livres.filter { it.titre.lowercase().contains(fragment.lowercase()) }

    /** {@inheritDoc} */
    override fun parIsbn(isbn: String): Livre? =
        livres.firstOrNull { it.isbn == isbn }

    /** {@inheritDoc} */
    override fun tous(): List<Livre> =
        livres.toList()
}
