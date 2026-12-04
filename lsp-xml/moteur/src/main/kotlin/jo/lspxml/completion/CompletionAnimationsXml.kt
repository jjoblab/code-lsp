package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.context.Context

/**
 * Complétion du genre ANIMATION (XP12, plan de stabilisation LSP
 * §3.3 S2 — « genres étendus … res/anim* ») : animations de vue
 * TWEEN (v0.117+ `android.view.animation`) — racines `set`/`alpha`/
 * `scale`/`translate`/`rotate` (un élément isolé est une racine
 * légale), `set` imbriqués ; attributs PAR BALISE (fromX/toY de
 * chaque transformation) PLUS les attributs communs de timing
 * (duration, startOffset, fill*, repeat*) et les interpolateurs
 * du framework en valeur de `android:interpolator`.
 *
 * Catalogue FIXE par la documentation (motif XE2/XE4/XE5) — les
 * attributs tween ne vivent dans AUCUN styleable de vues.
 * Conservateur (X4) : parent inconnu = silence. Les animateurs de
 * PROPRIÉTÉ (`res/animator*`) voyagent dans [CompletionAnimateursXml]
 * — les deux familles ont des racines distinctes (alpha vs
 * objectAnimator) et ne se confondent PAS.
 */
internal object CompletionAnimationsXml {
    /** Balises d'une animation tween (nom → détail). */
    private val BALISES: Map<String, String> =
        mapOf(
            "set" to "groupe d'animations (ordre de déclaration)",
            "alpha" to "fondu (fromAlpha, toAlpha)",
            "scale" to "échelle (fromXScale, toYScale, pivot)",
            "translate" to "translation (fromXDelta, toYDelta)",
            "rotate" to "rotation (fromDegrees, pivot)",
        )

    /** Balises usuelles d'abord. */
    private val BALISES_FREQUENTES: List<String> =
        listOf("set", "alpha", "scale", "translate", "rotate")

    /** Enfants ADMISSIBLES selon le parent (null = racine du fichier). */
    private val CHILDREN: Map<String, List<String>> =
        mapOf(
            "set" to listOf("set", "alpha", "scale", "translate", "rotate"),
        )

    /** Attributs COMMUNS de timing (toutes les balises de tween). */
    private val ATTRIBUTES_COMMUNS: List<Pair<String, String>> =
        listOf(
            "android:duration" to "durée (ms)",
            "android:startOffset" to "décalage avant démarrage (ms)",
            "android:fillAfter" to "garder la transformation finale",
            "android:fillBefore" to "appliquer la transformation avant démarrage",
            "android:fillEnabled" to "activer fillBefore/fillAfter",
            "android:repeatCount" to "répétitions (-1 = infini)",
            "android:repeatMode" to "reprise : restart, reverse",
            "android:interpolator" to "interpolateur (@android:anim/…)",
            "android:zAdjustment" to "ordre Z pendant l'animation : normal, top, bottom",
        )

    /** Attributs PAR BALISE (spécifiques — communs ajoutés au rendu). */
    private val ATTRIBUTES_SPECIFIQUES: Map<String, List<Pair<String, String>>> =
        mapOf(
            "set" to listOf(
                "android:shareInterpolator" to "interpolateur partagé aux enfants",
            ),
            "alpha" to listOf(
                "android:fromAlpha" to "opacité de départ (0–1)",
                "android:toAlpha" to "opacité d'arrivée (0–1)",
            ),
            "scale" to listOf(
                "android:fromXScale" to "échelle X de départ (1 = neutre)",
                "android:toXScale" to "échelle X d'arrivée",
                "android:fromYScale" to "échelle Y de départ",
                "android:toYScale" to "échelle Y d'arrivée",
                "android:pivotX" to "pivot X (px, % ou %p)",
                "android:pivotY" to "pivot Y (px, % ou %p)",
            ),
            "translate" to listOf(
                "android:fromXDelta" to "translation X de départ (px, % ou %p)",
                "android:toXDelta" to "translation X d'arrivée",
                "android:fromYDelta" to "translation Y de départ",
                "android:toYDelta" to "translation Y d'arrivée",
            ),
            "rotate" to listOf(
                "android:fromDegrees" to "angle de départ (degrés)",
                "android:toDegrees" to "angle d'arrivée",
                "android:pivotX" to "pivot X (px, % ou %p)",
                "android:pivotY" to "pivot Y (px, % ou %p)",
            ),
        )

    /** Énumérations des attributs CONNUS (nom local → valeurs). */
    private val ENUMERATIONS: Map<String, List<String>> =
        mapOf(
            "repeatMode" to listOf("restart", "reverse"),
            "zAdjustment" to listOf("normal", "top", "bottom"),
            "fillAfter" to listOf("true", "false"),
            "fillBefore" to listOf("true", "false"),
            "fillEnabled" to listOf("true", "false"),
            "shareInterpolator" to listOf("true", "false"),
        )

    /**
     * Interpolateurs du FRAMEWORK (valeur de `android:interpolator`,
     * `@android:anim/…` — public par construction, comme les styles
     * `@android:style/` du contributeur XE4).
     */
    private val INTERPOLATEURS: List<String> =
        listOf(
            "@android:anim/accelerate_decelerate_interpolator",
            "@android:anim/accelerate_interpolator",
            "@android:anim/anticipate_interpolator",
            "@android:anim/anticipate_overshoot_interpolator",
            "@android:anim/bounce_interpolator",
            "@android:anim/cycle_interpolator",
            "@android:anim/decelerate_interpolator",
            "@android:anim/linear_interpolator",
            "@android:anim/overshoot_interpolator",
        )

    /**
     * Complétion du NOM DE BALISE — racines tween (élément isolé
     * légal) ou enfants d'un `set` (X4 : autre parent = silence).
     */
    internal fun balises(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val parent = context.parent
        val admissibles =
            when {
                parent == null -> BALISES.keys.toList()

                CHILDREN.containsKey(parent.name) -> CHILDREN.getValue(parent.name)

                else -> return emptyList()
            }
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        for (name in admissibles) {
            if (prefix.isEmpty() || name.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.BALISE,
                        detail = BALISES[name],
                        textTri =
                            RankingXml.keyTri(
                                BALISES_FREQUENTES.indexOf(name).takeIf { it >= 0 }
                                    ?: RankingXml.rankBalise(name),
                                name,
                            ),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }
    }

    /**
     * Complétion du NOM D'ATTRIBUT — spécifiques de la balise PLUS
     * communs de timing ; déclarations xmlns: en frappe de préfixe.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les RÉGIMES distincts (xmlns en frappe, balise inconnue) —
     * chacun porte sa décision de silence X4.
     */
    @Suppress("ReturnCount")
    internal fun attributes(context: Context.NameAttribute): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        if (CompletionXml.frappeOfDeclarationXmlns(prefix)) {
            return CompletionXml.attributesXmlns(prefix)
        }
        val element = context.element ?: return emptyList()
        val specifiques = ATTRIBUTES_SPECIFIQUES[element.name] ?: return emptyList()
        val candidates = specifiques + ATTRIBUTES_COMMUNS
        val proposals = mutableListOf<ProposalCompletionXml>()
        for ((name, detail) in candidates) {
            if (CompletionXml.mappingPrefix(prefix, name)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = name,
                        kind = KindCompletionXml.ATTRIBUTE,
                        detail = detail,
                        textTri = RankingXml.keyTri(RankingXml.rankAttribute(name), name),
                    ),
                )
            }
        }
        return proposals.sortedBy { it.textTri }.distinctBy { it.label }
    }

    /**
     * Complétion de VALEUR — énumérations de timing ET interpolateurs
     * du framework sur `android:interpolator` (le contributeur
     * général XE3 complète avec les références `@anim/…` du projet).
     */
    internal fun values(context: Context.Value): List<ProposalCompletionXml> {
        val prefix = context.prefixTape
        val proposals = mutableListOf<ProposalCompletionXml>()
        if (context.attribute.substringAfter(':') == "interpolator") {
            for (reference in INTERPOLATEURS) {
                if (prefix.isEmpty() || reference.startsWith(prefix)) {
                    proposals.add(
                        ProposalCompletionXml(
                            label = reference,
                            kind = KindCompletionXml.REFERENCE,
                            detail = "interpolateur framework",
                            textTri = RankingXml.keyTri(RankingXml.RANK_REFERENCE_FW, reference),
                        ),
                    )
                }
            }
        }
        val enumerations = ENUMERATIONS[context.attribute.substringAfter(':')] ?: return proposals
        for (value in enumerations) {
            if (prefix.isEmpty() || value.startsWith(prefix)) {
                proposals.add(
                    ProposalCompletionXml(
                        label = value,
                        kind = KindCompletionXml.VALUE_ENUM,
                        detail = "enum",
                        textTri = RankingXml.keyTri(RankingXml.RANK_VALUE, value),
                    ),
                )
            }
        }
        return proposals
    }
}
