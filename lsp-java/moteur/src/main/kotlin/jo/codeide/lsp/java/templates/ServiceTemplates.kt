package jo.codeide.lsp.java.templates

import jo.codeide.lsp.java.completion.ContextCompletion
import jo.codeide.lsp.java.completion.KindContext
import jo.codeide.lsp.java.internal.ItemCompletion
import jo.codeide.lsp.java.internal.NatureItem

/**
 * Intégration des gabarits dans le pipeline de complétion (étage N7 —
 * cahier fiche 029, niveau « intégration moteur »).
 *
 * Les gabarits s'injectent APRÈS l'arrangement D8 (la chaîne de peseurs et
 * le gel des têtes restent intacts — aucune régression de classement) :
 *  - VIVANTS : en genre NOM et position d'INSTRUCTION uniquement — la clé
 *    exacte (pertinence 2500) passe EN TÊTE de la liste, les clés
 *    partielles (100) restent DISCRÈTES en queue ;
 *  - POSTFIXES : en genre MEMBRE — l'item remplace le récepteur ET la clé
 *    (édition additionnelle de suppression), la conscience de type vient
 *    du binding du récepteur diagnostiqué par l'analyseur ;
 *  - ANTI-POLLUTION : préfixe vide, contexte d'import, position
 *    d'expression — AUCUN gabarit ne sort.
 */
public object ServiceTemplates {

    /**
     * Enrichit la liste ordonnée des items avec les gabarits du caret.
     *
     * @param items les items ordinaires, déjà arrangés (ordre D8, gel,
     *   plafond honnête).
     * @param contexte le contexte diagnostiqué au caret.
     * @param source la source ORIGINALE (les éditions additionnelles s'y
     *   expriment — jamais dans le système de la source marquée).
     * @param offset la position du caret dans la source originale.
     * @return la liste enrichie (tête : postfixe ou vivante exacte ;
     *   queue : vivantes partielles).
     */
    public fun enrich(
        items: List<ItemCompletion>,
        context: ContextCompletion,
        source: String,
        offset: Int,
    ): List<ItemCompletion> {
        val prefix = context.prefix
        if (prefix.isEmpty()) return items
        val startKey = (offset - prefix.length).coerceAtLeast(0)

        // Postfixes : `recepteur.cle` — genres de MEMBRE uniquement.
        if (context.kind == KindContext.MEMBER || context.kind == KindContext.MEMBER_STATIC) {
            val typeResolved = context.typeReceiver?.readableName()?.let { String(it) }
            val postfixes = TemplatesPostfixes.itemsFor(source, startKey, prefix, typeResolved)
            if (postfixes.isNotEmpty()) {
                val converted = postfixes.map { item ->
                    ItemCompletion(
                        label = item.key,
                        nature = NatureItem.EXTRACTED,
                        textInsertion = item.extracted,
                        extracted = true,
                        relevance = item.relevance,
                        editsAdditional = item.edits,
                    )
                }
                return converted + items
            }
            return items
        }

        // Vivants : genre NOM + position d'INSTRUCTION (garde textuelle).
        if (context.kind == KindContext.NAME && TemplatesLive.isPositionInstruction(source, startKey)) {
            val live = TemplatesLive.itemsFor(prefix)
            if (live.isEmpty()) return items
            val head = live.filter { it.relevance == TemplatesLive.RELEVANCE_EXACT }.map { live ->
                ItemCompletion(
                    label = live.template.key,
                    nature = NatureItem.EXTRACTED,
                    textInsertion = live.template.extracted,
                    extracted = true,
                    relevance = live.relevance,
                )
            }
            val queue = live.filter { it.relevance == TemplatesLive.RELEVANCE_PARTIAL }.map { live ->
                ItemCompletion(
                    label = live.template.key,
                    nature = NatureItem.EXTRACTED,
                    textInsertion = live.template.extracted,
                    extracted = true,
                    relevance = live.relevance,
                )
            }
            return head + items + queue
        }

        return items
    }
}
