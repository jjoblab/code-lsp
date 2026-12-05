package biblio.util;

/**
 * Validation des ISBN-13 (banc projet réel lspjava) : somme pondérée
 * alternée 1/3 sur les 13 chiffres.
 */
public final class ValidateurIsbn {

    /** Utilitaire : jamais instancié. */
    private ValidateurIsbn() {
    }

    /**
     * Vérifie un ISBN-13 (tirets et espaces ignorés).
     *
     * @param candidat la chaîne candidate, non null
     * @return vrai si la somme de contrôle est valide
     */
    public static boolean estValide(String candidat) {
        String chiffres = candidat.replaceAll("[- ]", "");
        if (chiffres.length() != 13) {
            return false;
        }
        int somme = 0;
        for (int i = 0; i < 13; i++) {
            int chiffre = chiffres.charAt(i) - '0';
            if (chiffre < 0 || chiffre > 9) {
                return false;
            }
            somme += (i % 2 == 0) ? chiffre : 3 * chiffre;
        }
        return somme % 10 == 0;
    }
}
