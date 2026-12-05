package biblio.model

/**
 * Un livre du catalogue : titre, auteur, année et ISBN.
 *
 * Classe du projet réel de test (banc projet réel lspkotlin) : elle est
 * référencée par le service `biblio.service.Catalogue` et par
 * l'application.
 *
 * @property titre le titre du livre, jamais vide.
 * @property auteur l'auteur du livre.
 * @property annee l'année de première publication (ex. 1925).
 * @property isbn l'ISBN-13 (13 chiffres, tirets acceptés).
 */
data class Livre(
    val titre: String,
    val auteur: Auteur,
    val annee: Int,
    val isbn: String,
)
