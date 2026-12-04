package jo.lspxml.rules

import jo.lspxml.api.DiagnosticXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement

/**
 * RÈGLES DE STRUCTURE pures sur le DOM (XE1, LSP_XML.md §4.1 « rules »,
 * décision X4 : motif projet tiers de référence) — ORCHESTRATEUR : parcours l'arbre,
 * accumule les contextes, délègue aux catalogues PAR GENRE
 * ([ReglesGeneriques], [ReglesLayout], [ReglesValues]) ; les
 * diagnostics ne signalent que ce qu'ils SAVENT, la couture absente =
 * silence (jamais de faux positif).
 *
 * Les diagnostics de RECOUVREMENT du parseur (balise non fermée…)
 * ne sont PAS produits ici — ils vivent dans le [DocumentXml] et la
 * session les convertit (même gravité ERREUR).
 */
public object ReglesStructure {
    /**
     * Genres soumis à la règle xmlns:android (XE5 + XP12) — tous les
     * genres dont les catalogues portent des attributs android: ; la
     * règle ne sonne que si un attribut android: est UTILISÉ (les
     * fichiers sans namespace — FileProvider, sécurité réseau — ne
     * déclenchent rien).
     */
    private val KINDS_XMLNS_ANDROID: Set<KindDocument> =
        setOf(
            KindDocument.LAYOUT,
            KindDocument.DRAWABLE,
            KindDocument.MENU,
            KindDocument.COULEUR,
            KindDocument.ANIMATION,
            KindDocument.ANIMATEUR,
            KindDocument.XML_APP,
            KindDocument.NAVIGATION,
            KindDocument.TRANSITION,
            KindDocument.POLICE,
        )

    /**
     * Diagnostique un document pour son [genre] — parcours de l'arbre,
     * ordre du document ; la SESSION trie par position avant publication.
     */
    public fun diagnose(
        document: DocumentXml,
        kind: KindDocument,
    ): List<DiagnosticXml> {
        val diagnostics = mutableListOf<DiagnosticXml>()
        val contexts = mutableListOf<Context>()
        for (index in document.roots.indices) {
            visit(document.roots[index], kind, diagnostics, contexts, isFirstRoot = index == 0)
        }
        ReglesGeneriques.regleEntitiesText(document, diagnostics)
        // XE5 + XP12 : l'exigence xmlns:android s'étend à tous les
        // genres qui consomment des attributs android: (un
        // `android:shape=` sans déclaration est la même ERREUR de
        // gonfleur — idem `android:duration`, `android:fontWeight`…)
        // ; les ids @+id/ dupliqués gardent le layout et le MENU (les
        // ids d'items de menu sont des vrais ids).
        if (kind in KINDS_XMLNS_ANDROID) {
            ReglesLayout.regleXmlnsAndroid(document, diagnostics)
        }
        if (kind == KindDocument.LAYOUT || kind == KindDocument.MENU) {
            ReglesLayout.regleIdsDupliques(contexts, diagnostics)
        }
        if (kind == KindDocument.VALUES) {
            ReglesValues.regleNamesDupliques(contexts, diagnostics)
        }
        return diagnostics
    }

    /** Parcours d'un élément : règles génériques + délégation par genre. */
    private fun visit(
        element: XmlElement,
        kind: KindDocument,
        diagnostics: MutableList<DiagnosticXml>,
        contexts: MutableList<Context>,
        isFirstRoot: Boolean,
    ) {
        ReglesGeneriques.regleAttributeDuplicated(element, diagnostics)
        ReglesGeneriques.regleEntitiesValues(element, diagnostics)
        contexts.add(Context(element))
        when (kind) {
            KindDocument.LAYOUT -> {
                ReglesLayout.regleTaillesManquantes(element, diagnostics)
                ReglesLayout.regleIncludeWithoutLayout(element, diagnostics)
                ReglesLayout.regleMergeNonRoot(element, isFirstRoot, diagnostics)
            }

            KindDocument.VALUES -> ReglesValues.regleEntryWithoutName(element, diagnostics)

            KindDocument.MANIFEST,
            KindDocument.DRAWABLE,
            KindDocument.MENU,
            KindDocument.COULEUR,
            KindDocument.ANIMATION,
            KindDocument.ANIMATEUR,
            KindDocument.XML_APP,
            KindDocument.NAVIGATION,
            KindDocument.TRANSITION,
            KindDocument.POLICE,
            KindDocument.OTHER -> Unit
        }
        element.children.forEach { child ->
            visit(child, kind, diagnostics, contexts, isFirstRoot = false)
        }
    }
}

/**
 * Contexte de règle accumulé par élément (ids de layout, entrées
 * nommées de values) — les règles de FICHIER (duplicata) consomment
 * les contextes APRÈS le parcours complet.
 */
internal class Context(
    val element: XmlElement,
) {
    /** Plage de l'identifiant `@+id/…` porté par l'élément (null sinon). */
    internal val rangeId: TextRange? =
        element.attribute("android:id")?.takeIf { it.value?.startsWith("@+id/") == true }?.rangeValue

    /** Nom (`name`) d'une entrée de values portée (null sinon). */
    internal val nameEntry: String? = element.attribute("name")?.value
}
