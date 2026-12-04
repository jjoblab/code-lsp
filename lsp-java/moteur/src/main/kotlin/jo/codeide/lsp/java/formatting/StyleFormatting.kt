package jo.codeide.lsp.java.formatting

/**
 * Style de formatage (étage N7 — cahier fiches 016/017 ; catalogue
 * étendu session 5, 15/11/2026) : une INTERFACE — les styles NOMMÉS
 * sont des objets (ECLIPSE, GOOGLE, ANDROID) et le style CUSTOM est
 * une data class aux mesures libres validées.
 *
 * @property indentation l'unité d'indentation (espaces par niveau).
 * @property largeurLigne la largeur de repli cible (le cahier vérifie
 *   chaque ligne ≤ largeur + 10 pour Eclipse).
 * @property indentationContinuation le surcroît d'indentation des lignes
 *   repliées.
 */
public interface StyleFormatting {
    public val indentation: Int
    public val widthLine: Int
    public val indentationContinuation: Int

    /** Style Eclipse par défaut : 4 espaces, repli à 120 colonnes. */
    public object ECLIPSE : StyleFormatting {
        override val indentation: Int = 4
        override val widthLine: Int = 120
        override val indentationContinuation: Int = 8
    }

    /** Style Google Java Style : 2 espaces, repli à 100 colonnes. */
    public object GOOGLE : StyleFormatting {
        override val indentation: Int = 2
        override val widthLine: Int = 100
        override val indentationContinuation: Int = 4
    }

    /**
     * Style Android (AOSP — la convention des sources de la plateforme
     * et des bibliothèques AndroidX) : 8 espaces par niveau, repli à
     * 100 colonnes. Session 5 (15/11/2026).
     */
    public object ANDROID : StyleFormatting {
        override val indentation: Int = 8
        override val widthLine: Int = 100
        override val indentationContinuation: Int = 8
    }

    public companion object {
        /**
         * Le style des FormattingOptions LSP (session 5) : la clé
         * `style` (« google », « android », « eclipse » — insensible à
         * la casse) ; « custom » (ou toute valeur inconnue ACCOMPAGNÉE
         * de mesures) bâtit [CUSTOM] avec `indentSize` et `lineWidth`
         * (bornes honnêtes : indent 1..16, largeur 20..400 — une
         * valeur hors bornes est IGNORÉE, jamais de style absurde).
         *
         * @param nom la valeur de la clé `style` (null/blank = Eclipse).
         * @param indentCustom l'indentation demandée (custom).
         * @param largeurCustom la largeur demandée (custom).
         */
        @JvmStatic
        public fun sinceOptions(
            name: String?,
            indentCustom: Int?,
            widthCustom: Int?,
        ): StyleFormatting {
            val measureIndent = indentCustom?.takeIf { it in 1..16 }
            val measureWidth = widthCustom?.takeIf { it in 20..400 }
            return when (name?.trim()?.lowercase()) {
                "google" -> GOOGLE.withMeasures(measureIndent, measureWidth)
                "android", "aosp" -> ANDROID.withMeasures(measureIndent, measureWidth)
                "eclipse" -> ECLIPSE.withMeasures(measureIndent, measureWidth)
                // CUSTOM — et tout nom inconnu SANS mesure reste Eclipse
                // (le défaut du cahier, jamais une erreur).
                else -> CUSTOM.of(measureIndent, measureWidth) ?: ECLIPSE
            }
        }

        /** Le style aux mesures remplacées (les invalides restent). */
        private fun StyleFormatting.withMeasures(
            indent: Int?,
            width: Int?,
        ): StyleFormatting =
            if (indent != null || width != null) {
                CUSTOM.of(indent ?: indentation, width ?: widthLine) ?: this
            } else {
                this
            }
    }
}

/**
 * Le style CUSTOM (session 5) : des mesures LIBRES validées —
 * l'indentation 1..16, la largeur 20..400, la continuation
 * proportionnelle (le double de l'unité, plafonnée à 12 — les mesures
 * extrêmes produisent des replis illisibles).
 */
public data class CUSTOM(
    override val indentation: Int,
    override val widthLine: Int,
) : StyleFormatting {
    override val indentationContinuation: Int = (indentation * 2).coerceAtMost(12)

    public companion object {
        /**
         * La fabrique validée : toute mesure hors bornes (ou les DEUX
         * absentes) rend null — l'appelant garde alors son style.
         */
        @JvmStatic
        public fun of(indent: Int?, width: Int?): CUSTOM? {
            if (indent != null && indent !in 1..16) return null
            if (width != null && width !in 20..400) return null
            if (indent == null && width == null) return null
            return CUSTOM(indent ?: 4, width ?: 100)
        }
    }
}
