package jo.codeide.lsp.java.completion

/**
 * Grade de correspondance d'un préfixe (étage N2 — cahier fiche 008,
 * « matching gradué », parité PrefixMatcher du projet tiers de référence).
 *
 * L'ordre des valeurs est l'ordre de PRIORITÉ décroissante : EXACT précède
 * PREFIXE qui précède PREFIXE_CI, etc. La sous-chaîne n'est admise qu'à
 * partir de 3 caractères de préfixe ; les matches PAR PRÉFIXE dominent
 * TOUJOURS le classement (contrat de la fiche : le premier item matche
 * toujours par préfixe).
 */
public enum class GradeMapping {
    /** Le nom EST le préfixe (même casse). */
    EXACT,

    /** Le nom démarre par le préfixe (même casse). */
    PREFIX,

    /** Le nom démarre par le préfixe (casse ignorée) — fiche 044 : « Con » matche `content`. */
    PREFIX_CI,

    /** Camel-hump : les majuscules du préfixe correspondent aux majuscules du nom (`IAE` → `IllegalArgumentException`). */
    HUMP,

    /** Sous-chaîne : le nom CONTIENT le préfixe — admise seulement ≥ 3 caractères. */
    SUB_CHAIN,

    /** Aucune correspondance : le candidat est écarté. */
    NONE,
}

/**
 * Correspondance graduée par préfixe (étage N2, fiche 008).
 *
 * Le BONUS de classement suit la convention documentée du domaine
 * (ADR 0012, risque R1) : **plus petit = plus prioritaire**. Un match PAR
 * PRÉFIXE (exact, préfixe ou préfixe insensible à la casse) porte le bonus
 * [BONUS_PREFIXE] de −200 contre 0 pour les autres grades admis — l'écart
 * garantit qu'un match par préfixe précède TOUJOURS un match par
 * sous-chaîne, quelles que soient les dimensions suivantes de la chaîne de
 * classement.
 */
public object MappingGraduated {

    /**
     * Bonus de classement d'un match PAR PRÉFIXE (fiche 008 : « bonus de
     * classement −200 pour un match par préfixe (vs 0) »).
     */
    public const val BONUS_PREFIX: Int = -200

    /**
     * Longueur minimale du préfixe pour qu'un match par SOUS-CHAÎNE soit
     * admis (fiche 008 : « substring autorisée seulement ≥ 3 caractères »).
     */
    public const val LENGTH_MIN_SUB_CHAIN: Int = 3

    /**
     * Grade de correspondance d'un nom pour un préfixe.
     *
     * @param prefixe le préfixe tapé (éventuellement vide — tout grade alors
     *   EXACT : un préfixe vide matche tout nom par préfixe, règle d'or 3,
     *   fiche 044).
     * @param nom le nom candidat.
     * @return le grade ([GradeCorrespondance.AUCUN] si aucun grade ne
     *   s'applique).
     */
    public fun grade(prefix: String, name: String): GradeMapping {
        if (prefix.isEmpty()) return GradeMapping.EXACT
        if (name == prefix) return GradeMapping.EXACT
        if (name.startsWith(prefix)) return GradeMapping.PREFIX
        if (name.startsWith(prefix, ignoreCase = true)) return GradeMapping.PREFIX_CI
        if (isHump(prefix, name)) return GradeMapping.HUMP
        if (prefix.length >= LENGTH_MIN_SUB_CHAIN &&
            name.contains(prefix, ignoreCase = true)
        ) {
            return GradeMapping.SUB_CHAIN
        }
        return GradeMapping.NONE
    }

    /**
     * Bonus de classement du grade (plus petit = plus prioritaire).
     *
     * Les trois grades PAR PRÉFIXE portent [BONUS_PREFIXE] ; HUMP et
     * SOUS_CHAINE portent 0 ; AUCUN n'a pas de bonus (le candidat est écarté
     * avant le classement).
     *
     * @param grade le grade évalué.
     * @return le bonus de classement.
     */
    public fun bonus(grade: GradeMapping): Int = when (grade) {
        GradeMapping.EXACT -> BONUS_PREFIX
        GradeMapping.PREFIX -> BONUS_PREFIX
        GradeMapping.PREFIX_CI -> BONUS_PREFIX
        GradeMapping.HUMP -> 0
        GradeMapping.SUB_CHAIN -> 0
        GradeMapping.NONE -> 0
    }

    /**
     * Épreuve camel-hump : chaque caractère du préfixe correspond, dans
     * l'ordre, à un point de casse du nom (`IAE` → `IllegalArgumentException`).
     *
     * Un préfixe tout-minuscule n'est pas un hump (ce serait une érosion du
     * grade préfixe) : le hump exige au moins une majuscule DANS le préfixe.
     *
     * @param prefixe le préfixe tapé.
     * @param nom le nom candidat.
     * @return vrai ssi le préfixe est un préfixe hump du nom.
     */
    private fun isHump(prefix: String, name: String): Boolean {
        if (prefix.isEmpty() || name.isEmpty()) return false
        if (prefix.none { it.isUpperCase() }) return false
        var indexName = 0
        for (caractere in prefix) {
            val target = caractere.uppercaseChar()
            var found = false
            while (indexName < name.length) {
                val current = name[indexName]
                val currentTarget = current.uppercaseChar()
                val pointOfBroken = indexName == 0 || current.isUpperCase()
                indexName++
                if (pointOfBroken && currentTarget == target) {
                    found = true
                    break
                }
                if (caractere.isLowerCase()) return false
            }
            if (!found) return false
        }
        return true
    }
}
