package biblio.model;

/**
 * Un auteur du catalogue : nom complet et nationalité.
 *
 * <p>Classe du projet réel de test (banc projet réel lspjava) : elle est
 * référencée par {@link Livre} et par l'application.</p>
 */
public class Auteur {

    /** Le nom complet (prénom et nom), jamais vide. */
    private final String nomComplet;

    /** La nationalité (code ISO 3166-1 alpha-2, ex. « FR »). */
    private final String nationalite;

    /**
     * Construit un auteur.
     *
     * @param nomComplet le nom complet, non vide
     * @param nationalite le code pays, non vide
     */
    public Auteur(String nomComplet, String nationalite) {
        this.nomComplet = nomComplet;
        this.nationalite = nationalite;
    }

    /** @return le nom complet, jamais vide */
    public String nomComplet() {
        return nomComplet;
    }

    /** @return le code pays, jamais vide */
    public String nationalite() {
        return nationalite;
    }

    /** @return la fiche lisible, ex. « Auteur[Franz Kafka, CZ] » */
    @Override
    public String toString() {
        return "Auteur[" + nomComplet + ", " + nationalite + "]";
    }
}
