package biblio.service

import biblio.model.Livre

/**
 * Le catalogue de la bibliothèque : recherche et recensement.
 *
 * Interface du projet réel de test (banc projet réel lspkotlin) —
 * l'implémentation de référence est [CatalogueMemoire].
 */
interface Catalogue {

    /**
     * Recherche les livres dont le titre contient le fragment donné
     * (ignorant la casse).
     *
     * @param fragment le fragment recherché, non vide.
     * @return les livres trouvés.
     */
    fun rechercherParTitre(fragment: String): List<Livre>

    /**
     * Cherche l'unique livre portant exactement cet ISBN-13.
     *
     * @param isbn l'ISBN-13 exact.
     * @return le livre trouvé, null sinon.
     */
    fun parIsbn(isbn: String): Livre?

    /** Tous les livres du catalogue. */
    fun tous(): List<Livre>
}
