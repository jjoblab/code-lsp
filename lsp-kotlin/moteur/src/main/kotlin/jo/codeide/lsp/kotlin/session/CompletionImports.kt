// CodeIDE — complétion d'IMPORT au point (module :kotlin, étage 3 vague 3a
// — ADR 0113 ; fiche 045 : « complétion import : sous-paquets du paquet
// tapé » — les sous-paquets DOMINENT les types directs du paquet, miroir
// de la fiche 008 Java). Code NEUF jjoblab (clean-room).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.index.ViewCallables
import jo.codeide.lsp.kotlin.resolve.ViewJvmMembers

/**
 * Le régime d'IMPORT (étage 3 — fiche 045) : le caret vit dans une
 * directive d'import, un chemin en cours de frappe (`import android.wid|`).
 *
 * Le paquet TAPÉ se coupe au dernier point : le PARENT (`android`) ouvre
 * la consultation, le PRÉFIXE (`wid`) filtre. Les sources, dans l'ordre
 * de dominance :
 *
 *  1. les SOUS-PAQUETS DIRECTS du parent (nature PAQUET, le FQCN en
 *     détail — `widget` détail `android.widget`) : dominants, la
 *     navigation par paquet précède le choix de type ;
 *  2. les TYPES DIRECTS du parent (nature CLASSE, FQCN en détail et en
 *     import éditable — l'import se termine ici).
 *
 * Un parent INCONNU des entrées rend une liste VIDE honnête (D3 — jamais
 * une invention de paquet) ; le préfixe VIDE propose tout le niveau (la
 * liste du niveau est finie).
 */
internal object CompletionImports {

    /**
     * Collecte les propositions du régime d'IMPORT.
     *
     * @param cheminTape le chemin tapé à l'import, coupé au caret
     * (`android.wid` — vide si rien n'est tapé) ;
     * @param vueJvm la vue JVM des entrées (`null` = pas d'annuaire :
     * liste vide honnête) ;
     * @param index l'index des appelables Kotlin (`null` = sans classpath
     * Kotlin : seuls sous-paquets et types sont proposés) ;
     * @return les propositions (sous-paquets, types puis appelables du
     * paquet — les fonctions top-level `Text` s'importent comme les
     * types, comportement IDE).
     */
    internal fun collect(
        pathTape: String,
        viewJvm: ViewJvmMembers?,
        index: ViewCallables? = null,
    ): List<ProposalKotlin> {
        if (viewJvm == null) return emptyList()
        // Le parent et le préfixe : sans point, TOUT le chemin tapé est le
        // préfixe du niveau racine (parent vide).
        val parent = if (pathTape.contains('.')) pathTape.substringBeforeLast('.') else ""
        val prefix = pathTape.substringAfterLast('.')

        val proposals = LinkedHashMap<String, ProposalKotlin>()

        // 1. Les SOUS-PAQUETS DIRECTS du parent — dominants (fiche 008
        // Java : « dominants sur les seuls types directs »).
        for (subPkg in viewJvm.subPkgsDirects(parent)) {
            val nameSimple = subPkg.substringAfterLast('.')
            if (prefix.isNotEmpty() && !nameSimple.startsWith(prefix)) continue
            proposals[nameSimple] = ProposalKotlin(
                label = nameSimple,
                nature = NatureProposalKotlin.PKG,
                detail = subPkg,
            )
        }

        // 2. Les TYPES DIRECTS du parent (l'import se termine ici : FQCN
        // en détail ET en import éditable).
        for (fqcn in viewJvm.typesInPkg(parent)) {
            val nameSimple = fqcn.substringAfterLast('.')
            if (prefix.isNotEmpty() && !nameSimple.startsWith(prefix)) continue
            if (nameSimple in proposals) continue
            proposals[nameSimple] = ProposalKotlin(
                label = nameSimple,
                nature = NatureProposalKotlin.CLASSE,
                detail = fqcn,
                fqcnImport = fqcn,
            )
        }

        // 3. Les APPELABLES de premier niveau du paquet (les fonctions
        // top-level `Text` de `TextKt` ne sont PAS des types — l'index
        // des appelables les porte ; l'import `androidx.compose
        // .material3.Text` est la forme écrite par l'IDE, fqcnImport
        // éditable compris).
        if (index != null && parent.isNotEmpty()) {
            for (callable in index.topInPkg(prefix, parent, LIMIT_CALLABLES)) {
                if (callable.name in proposals) continue
                proposals[callable.name] = ProposalKotlin(
                    label = callable.name,
                    nature = if (callable.kind == jo.codeide.lsp.kotlin.index.KindCallable.PROPERTY) {
                        NatureProposalKotlin.PROPERTY
                    } else {
                        NatureProposalKotlin.FUNCTION
                    },
                    detail = "${callable.container} (${callable.pkg})",
                    fqcnImport = "${callable.pkg}.${callable.name}",
                )
            }
        }
        return proposals.values.toList()
    }

    /** La borne de la marche des appelables du paquet (anti-déluge). */
    private const val LIMIT_CALLABLES: Int = 200
}
