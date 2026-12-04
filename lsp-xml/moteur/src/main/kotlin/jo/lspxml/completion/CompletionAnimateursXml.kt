package jo.lspxml.completion

import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.context.Context

/**
 * Complétion du genre ANIMATEUR (XP12, plan de stabilisation LSP
 * §3.3 S2 — « genres étendus … res/anim* » côté `res/animator*`) :
 * animateurs de PROPRIÉTÉ (`android.animation`) — racines `set`,
 * `objectAnimator`, `animator` (un `propertyValuesHolder` n'est JAMAIS
 * racine), `propertyValuesHolder` sous un objectAnimator ou un set ;
 * attributs de propriété (`propertyName`, `valueFrom`/`valueTo`,
 * `valueType`) et de timing (duration, repeat*), `ordering` sur les
 * sets.
 *
 * Catalogue FIXE par la documentation (motif XE5). Conservateur
 * (X4) : parent inconnu = silence ; les animations TWEEN de
 * `res/anim*` voyagent dans [CompletionAnimationsXml] — proposer un
 * `objectAnimator` dans un tween (ou l'inverse) ferait un XML qui
 * plante au gonflage.
 */
internal object CompletionAnimateursXml {
    /** Balises d'un animateur de propriété (nom → détail). */
    private val BALISES: Map<String, String> =
        mapOf(
            "set" to "groupe d'animateurs (ordering together/sequentially)",
            "objectAnimator" to "animation d'une propriété nommée (propertyName)",
            "animator" to "ValueAnimator (valeurs brutes, sans propertyName)",
            "propertyValuesHolder" to "porte-valeurs nommé (keyframes)",
        )

    /** Enfants ADMISSIBLES selon le parent (null = racine du fichier). */
    private val CHILDREN: Map<String, List<String>> =
        mapOf(
            "set" to listOf("set", "objectAnimator", "animator", "propertyValuesHolder"),
            "objectAnimator" to listOf("propertyValuesHolder"),
        )

    /** Attributs COMMUNS de timing (set exclu — ordering le remplace). */
    private val ATTRIBUTES_COMMUNS: List<Pair<String, String>> =
        listOf(
            "android:duration" to "durée (ms)",
            "android:startOffset" to "décalage avant démarrage (ms)",
            "android:repeatCount" to "répétitions (-1 = infini)",
            "android:repeatMode" to "reprise : restart, reverse",
            "android:interpolator" to "interpolateur (@android:anim/…)",
        )

    /** Attributs PAR BALISE (spécifiques — communs ajoutés au rendu). */
    private val ATTRIBUTES_SPECIFIQUES: Map<String, List<Pair<String, String>>> =
        mapOf(
            "set" to listOf(
                "android:ordering" to "ordre des enfants : together, sequentially",
            ),
            "objectAnimator" to listOf(
                "android:propertyName" to "propriété animée (setters propertyName/…)",
                "android:valueFrom" to "valeur de départ",
                "android:valueTo" to "valeur d'arrivée",
                "android:valueType" to "type des valeurs : floatType, intType, pathType",
            ),
            "animator" to listOf(
                "android:valueFrom" to "valeur de départ",
                "android:valueTo" to "valeur d'arrivée",
                "android:valueType" to "type des valeurs : floatType, intType, pathType",
            ),
            "propertyValuesHolder" to listOf(
                "android:propertyName" to "propriété portée par le holder",
                "android:valueFrom" to "valeur de départ",
                "android:valueTo" to "valeur d'arrivée",
                "android:valueType" to "type des valeurs : floatType, intType, pathType",
            ),
        )

    /** Énumérations des attributs CONNUS (nom local → valeurs). */
    private val ENUMERATIONS: Map<String, List<String>> =
        mapOf(
            "ordering" to listOf("together", "sequentially"),
            "valueType" to listOf("floatType", "intType", "pathType"),
            "repeatMode" to listOf("restart", "reverse"),
        )

    /** Interpolateurs du FRAMEWORK (même liste que les tween — XP12). */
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
     * Complétion du NOM DE BALISE — racines animateurs ou enfants du
     * parent connu (X4 : autre parent = silence, propertyValuesHolder
     * jamais racine).
     */
    internal fun balises(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val parent = context.parent
        val admissibles =
            when {
                parent == null -> listOf("set", "objectAnimator", "animator")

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
                        textTri = RankingXml.keyTri(RankingXml.rankBalise(name), name),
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
     * Complétion de VALEUR — énumérations de propriété (ordering,
     * valueType) ET interpolateurs du framework sur
     * `android:interpolator` (le contributeur général XE3 complète
     * avec les références `@animator/…` du projet).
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
