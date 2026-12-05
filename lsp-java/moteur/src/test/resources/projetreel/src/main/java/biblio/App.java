package biblio;

import biblio.model.Auteur;
import biblio.model.Livre;
import biblio.service.Catalogue;
import biblio.service.CatalogueMemoire;
import biblio.util.ValidateurIsbn;
import java.util.List;

/**
 * Application du banc projet réel lspjava : monte un catalogue, le
 * consulte et valide les ISBN.
 */
public final class App {

    private App() {
    }

    /**
     * Point d'entrée : recense trois livres, cherche « procès » et
     * valide l'ISBN du premier.
     *
     * @param args ignorés
     */
    public static void main(String[] args) {
        Catalogue catalogue = new CatalogueMemoire()
            .ajouter(new Livre("Le Procès", new Auteur("Franz Kafka", "CZ"), 1925, "978-2-253-09020-5"))
            .ajouter(new Livre("1984", new Auteur("George Orwell", "GB"), 1949, "978-0-14-118776-1"))
            .ajouter(new Livre("Le Petit Prince", new Auteur("Antoine de Saint-Exupéry", "FR"), 1943, "978-0-15-601219-5"));

        List<Livre> trouves = catalogue.rechercherParTitre("procès");
        System.out.println("Trouvailles : " + trouves.size());

        // ERREUR DÉLIBÉRÉE du banc : la méthode s'appelle estValide.
        boolean valide = ValidateurIsbn.valideIsbn("978-2-253-09020-5");
        System.out.println("ISBN valide : " + valide);
    }
}
