package biblio.service;

import biblio.model.Livre;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Implémentation mémoire du {@link Catalogue} : une liste simple,
 * suffisant pour le banc projet réel lspjava.
 */
public class CatalogueMemoire implements Catalogue {

    /** Les livres inscrits au catalogue. */
    private final List<Livre> livres = new ArrayList<>();

    /**
     * Inscrit un livre au catalogue.
     *
     * @param livre le livre, non null
     * @return ce catalogue (chaînage)
     */
    public CatalogueMemoire ajouter(Livre livre) {
        livres.add(livre);
        return this;
    }

    /** {@inheritDoc} */
    @Override
    public List<Livre> rechercherParTitre(String fragment) {
        List<Livre> trouves = new ArrayList<>();
        String minuscule = fragment.toLowerCase(Locale.ROOT);
        for (Livre livre : livres) {
            if (livre.titre().toLowerCase(Locale.ROOT).contains(minuscule)) {
                trouves.add(livre);
            }
        }
        return trouves;
    }

    /** {@inheritDoc} */
    @Override
    public Optional<Livre> parIsbn(String isbn) {
        for (Livre livre : livres) {
            if (livre.isbn().equals(isbn)) {
                return Optional.of(livre);
            }
        }
        return Optional.empty();
    }

    /** {@inheritDoc} */
    @Override
    public List<Livre> tous() {
        return List.copyOf(livres);
    }
}
