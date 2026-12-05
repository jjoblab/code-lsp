package biblio

import biblio.model.Auteur
import biblio.model.Livre
import biblio.service.Catalogue
import biblio.service.CatalogueMemoire
import biblio.util.ValidateurIsbn

/**
 * Application du banc projet réel lspkotlin : monte un catalogue, le
 * consulte et valide les ISBN.
 */
fun main() {
    val catalogue: Catalogue = CatalogueMemoire()
        .ajouter(Livre("Le Procès", Auteur("Franz Kafka", "CZ"), 1925, "978-2-253-09020-5"))
        .ajouter(Livre("1984", Auteur("George Orwell", "GB"), 1949, "978-0-14-118776-1"))
        .ajouter(Livre("Le Petit Prince", Auteur("Antoine de Saint-Exupéry", "FR"), 1943, "978-0-15-601219-5"))

    val trouves = catalogue.rechercherParTitre("procès")
    println("Trouvailles : " + trouves.size)

    // ERREUR DÉLIBÉRÉE du banc : la fonction s'appelle estValide.
    val valide = ValidateurIsbn.valideIsbn("978-2-253-09020-5")
    println("ISBN valide : $valide")
}
