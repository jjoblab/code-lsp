package biblio.util

/**
 * Validation des ISBN-13 (banc projet réel lspkotlin) : somme pondérée
 * alternée 1/3 sur les 13 chiffres.
 */
object ValidateurIsbn {

    /**
     * Vérifie un ISBN-13 (tirets et espaces ignorés).
     *
     * @param candidat la chaîne candidate.
     * @return vrai si la somme de contrôle est valide.
     */
    fun estValide(candidat: String): Boolean {
        val chiffres = candidat.filter { it.isDigit() }
        if (chiffres.length != 13) return false
        var somme = 0
        chiffres.forEachIndexed { index, chiffre ->
            val valeur = chiffre - '0'
            somme += if (index % 2 == 0) valeur else 3 * valeur
        }
        return somme % 10 == 0
    }
}
