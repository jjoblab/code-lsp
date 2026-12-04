package jo.lspxml.completion

/**
 * SCOREUR de complétion XML (XE2, risque §7 « complétion bruyante ») :
 * le classement (fréquence SDK, poids sémantique) et la CLÉ de tri
 * voyagent ici — un seul endroit à accorder quand le terrain dira.
 */
internal object RankingXml {
    /**
     * Vues USUELLES d'abord (fréquence SDK — le candidat probable doit
     * rester en tête de palette même à préfixe égal).
     */
    internal val BALISES_FREQUCENTES: List<String> =
        listOf(
            "TextView", "Button", "ImageView", "EditText", "LinearLayout",
            "RelativeLayout", "FrameLayout", "CheckBox", "Switch",
            "RecyclerView", "ViewPager", "Spinner", "ImageButton",
        )

    /** Aperçu des énumérations/fanions dans le détail d'une proposition. */
    internal const val PREVIEW_VALUES: Int = 6

    /** Rang de classement d'une RÉFÉRENCE projet (@type/nom, ?attr). */
    internal const val RANK_REFERENCE: Int = 20

    /** Rang de classement d'une référence FRAMEWORK (après projet). */
    internal const val RANK_REFERENCE_FW: Int = 30

    /** Rang de classement d'une BALISE de vue PROJET (après framework, avant courant). */
    internal const val RANK_VIEW_PROJECT: Int = 50

    /** Rang de classement d'une VALEUR d'énumération/fanion. */
    internal const val RANK_VALUE: Int = 10

    /** Rang de classement d'une BALISE (fréquentes d'abord). */
    internal fun rankBalise(name: String): Int {
        val rank = BALISES_FREQUCENTES.indexOf(name)
        return if (rank >= 0) rank else RANK_CURRENT
    }

    /** Rang de classement d'un ATTRIBUT (id, layout_*, reste, tools:). */
    internal fun rankAttribute(name: String): Int =
        when {
            name == "android:id" -> RANK_ID

            name.startsWith("android:layout_") -> RANK_LAYOUT

            name.startsWith("tools:") -> RANK_TOOLS

            else -> RANK_CURRENT
        }

    /**
     * Clé de tri LSP (le client trie par sortText SEUL — la pertinence
     * décroissante, la longueur puis le libellé voyagent DANS la clé,
     * motif du LSP Java/Kotlin).
     */
    internal fun keyTri(ranking: Int, label: String): String {
        val rank = ranking.coerceAtLeast(0).coerceAtMost(CAP_RANKING)
        return rank.toString().padStart(WIDTH_RANKING, '0') +
            label.length.toString().padStart(WIDTH_LENGTH, '0') +
            label
    }

    private const val RANK_ID: Int = 0

    private const val RANK_LAYOUT: Int = 1

    private const val RANK_TOOLS: Int = 80

    private const val RANK_CURRENT: Int = 60

    private const val CAP_RANKING: Int = 99

    private const val WIDTH_RANKING: Int = 2

    private const val WIDTH_LENGTH: Int = 4
}
