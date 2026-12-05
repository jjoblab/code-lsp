package biblio.service;

import biblio.model.Livre;
import java.util.List;
import java.util.Optional;

/**
 * Le catalogue de la bibliothèque : recherche et recensement.
 *
 * <p>Interface du projet réel de test (banc projet réel lspjava) —
 * l'implémentation de référence est {@link CatalogueMemoire}.</p>
 */
public interface Catalogue {

    /**
     * Recherche les livres dont le titre contient le fragment donné
     * (ignorant la casse).
     *
     * @param fragment le fragment recherché, non vide
     * @return les livres trouvés, jamais null
     */
    List<Livre> rechercherParTitre(String fragment);

    /**
     * Cherche l'unique livre portant exactement cet ISBN-13.
     *
     * @param isbn l'ISBN-13 exact
     * @return le livre trouvé, vide sinon
     */
    Optional<Livre> parIsbn(String isbn);

    /** @return tous les livres du catalogue, jamais null */
    List<Livre> tous();
}
