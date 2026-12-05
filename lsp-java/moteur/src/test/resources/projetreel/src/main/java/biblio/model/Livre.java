package biblio.model;

/**
 * Un livre du catalogue : titre, auteur, année et ISBN.
 *
 * <p>Classe du projet réel de test (banc projet réel lspjava) : elle est
 * référencée par le service {@code biblio.service.Catalogue} et par
 * l'application.</p>
 */
public class Livre {

    /** Le titre du livre, jamais vide. */
    private final String titre;

    /** L'auteur du livre, jamais null. */
    private final Auteur auteur;

    /** L'année de première publication (ex. 1925). */
    private final int annee;

    /** L'ISBN-13 (13 chiffres, tirets acceptés). */
    private final String isbn;

    /**
     * Construit un livre.
     *
     * @param titre le titre, non vide
     * @param auteur l'auteur, non null
     * @param annee l'année de première publication
     * @param isbn l'ISBN-13
     */
    public Livre(String titre, Auteur auteur, int annee, String isbn) {
        this.titre = titre;
        this.auteur = auteur;
        this.annee = annee;
        this.isbn = isbn;
    }

    /** @return le titre, jamais vide */
    public String titre() {
        return titre;
    }

    /** @return l'auteur, jamais null */
    public Auteur auteur() {
        return auteur;
    }

    /** @return l'année de première publication */
    public int annee() {
        return annee;
    }

    /** @return l'ISBN-13 */
    public String isbn() {
        return isbn;
    }

    /** @return la fiche lisible, ex. « Livre[Le Procès (1925)] » */
    @Override
    public String toString() {
        return "Livre[" + titre + " (" + annee + ")]";
    }
}
