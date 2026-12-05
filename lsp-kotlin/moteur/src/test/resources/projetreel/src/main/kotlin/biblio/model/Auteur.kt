package biblio.model

/**
 * Un auteur du catalogue : nom complet et nationalité.
 *
 * Classe du projet réel de test (banc projet réel lspkotlin) : elle est
 * référencée par [Livre] et par l'application.
 *
 * @property nomComplet le nom complet (prénom et nom), jamais vide.
 * @property nationalite le code pays ISO 3166-1 alpha-2 (ex. « FR »).
 */
data class Auteur(
    val nomComplet: String,
    val nationalite: String,
)
