package jo.lspxml.resolution

import jo.lspxml.api.ContenuSurvoleXml
import jo.lspxml.api.LocationXml
import jo.lspxml.catalog.CatalogPlateforme
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement
import jo.lspxml.resources.IndexResources

/**
 * RÉSOLUTION des références de ressources (XE3, décision X5) —
 * `@type/nom`, `@+type/nom` (déclarante), `@android:type/nom`
 * (framework) et `?attr/nom` (attribut de style) : la complétion de
 * VALEURS, le SURVOL et la DÉFINITION consomment la même analyse.
 *
 * Sources de vérité : l'INDEX PROJET ([IndexRessources], racines
 * sources du classpath) et le CATALOGUE plateforme (ressources
 * PUBLIQUES du framework — `public-final.xml`, X4 : sans catalogue,
 * une référence framework n'est JAMAIS signalée).
 */
public object ReferencesXml {
    /** Une référence de ressource extraite d'une valeur d'attribut. */
    public data class Reference(
        /** Type visé (`string`, `layout`, `attr`…). */
        public val type: String,
        /** Nom visé (SANS le type). */
        public val name: String,
        /** Référence FRAMEWORK (`@android:…`) ? */
        public val framework: Boolean,
        /** Référence DÉCLARANTE (`@+id/…`) ? */
        public val declaring: Boolean,
        /** Attribut de STYLE (`?attr/…`) ? */
        public val attributeStyle: Boolean,
        /** Plage du NOM dans la source (le marqueur va sur le nom). */
        public val rangeName: TextRange,
    )

    /**
     * Extrait la référence sous [decalage] dans la valeur [valeur]
     * (plage [plageValeur] dans la source) — `null` si le curseur n'est
     * pas sur une forme de référence.
     *
     * Exemption detekt ciblée (règle 16) : LongMethod/Complexity/
     * ReturnCount — l'extraction est UNE machine lexicale (borne
     * arrière, préfixes « + », « android: », « * », deux formes
     * @type/nom et ?attr/nom) — la couper casserait la lecture du
     * format.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount", "LoopWithTooManyJumpStatements")
    public fun referenceSub(
        value: String,
        offset: Int,
        rangeValue: TextRange,
    ): Reference? {
        val bound = offset.coerceIn(0, value.length)
        // Trouver le début de la référence : dernier @/? pertinent.
        var start = -1
        var framework = false
        var declaring = false
        var attributeStyle = false
        for (index in bound downTo 0) {
            val c = value.getOrNull(index) ?: continue
            if (c == '@' || c == '?') {
                start = index
                attributeStyle = c == '?'
                break
            }
            // Le nom ne contient ni espace ni chevron : on remonte
            // tant qu'on est DANS la référence.
            if (c.isWhitespace()) break
        }
        if (start < 0) return null
        var cursor = start + 1
        if (value.getOrNull(cursor) == '+') {
            declaring = true
            cursor += 1
        }
        if (value.startsWith("android:", cursor)) {
            framework = true
            cursor += "android:".length
        } else if (value.getOrNull(cursor) == '*') {
            // `@*android:…` (privée) : même régime que le framework.
            framework = true
            cursor += 1
            if (value.startsWith("android:", cursor)) {
                cursor += "android:".length
            }
        }
        if (attributeStyle) {
            // `?attr/nom` (et la forme courte héritée `?nom`).
            if (value.startsWith("attr/", cursor)) cursor += "attr/".length
            val startName = cursor
            while (cursor < value.length && !isEndName(value[cursor])) cursor += 1
            if (cursor <= startName) return null
            return Reference(
                type = "attr",
                name = value.substring(startName, cursor),
                framework = framework,
                declaring = false,
                attributeStyle = true,
                rangeName = TextRange(rangeValue.start + startName, rangeValue.start + cursor),
            )
        }
        // `@type/nom` : le type jusqu'au `/`.
        val separant = value.indexOf('/', cursor)
        if (separant < 0) return null
        val type = value.substring(cursor, separant)
        if (type.isEmpty()) return null
        var end = separant + 1
        while (end < value.length && !isEndName(value[end])) end += 1
        if (end <= separant + 1) return null
        return Reference(
            type = type,
            name = value.substring(separant + 1, end),
            framework = framework,
            declaring = declaring,
            attributeStyle = false,
            rangeName = TextRange(rangeValue.start + separant + 1, rangeValue.start + end),
        )
    }

    /** Caractère qui TERMINE un nom de ressource dans une valeur. */
    private fun isEndName(c: Char): Boolean = c.isWhitespace() || c == ',' || c == '|'

    // ── Résolution ─────────────────────────────────────────────────

    /** Le nom existe-t-il dans le PROJET (index chaud) ? */
    private fun inProject(
        index: IndexResources,
        type: String,
        name: String,
    ): Boolean = index.resolve(type, name) != null

    /** Le nom existe-t-il dans le FRAMEWORK (catalogue chargé) ? */
    private fun inFramework(
        catalog: CatalogPlateforme?,
        type: String,
        name: String,
    ): Boolean = catalog?.resourcesFramework?.get(type)?.contains(name) == true

    /**
     * Une référence est-elle RÉSOLUE ? Garde X4 : une référence
     * DÉCLARANTE (`@+id`) ne se résout jamais (elle CRÉE) ; sans index
     * chaud ni catalogue, TOUT est résolu (dumb mode — la règle ne
     * signale que ce qu'elle SAIT manquer). P3 : l'INDEX BIBLIOTHÈQUE
     * (AAR des dépendances) complète projet et framework.
     */
    internal fun isResolved(
        reference: Reference,
        index: IndexResources,
        catalog: CatalogPlateforme?,
    ): Boolean =
        when {
            reference.declaring -> true
            reference.framework -> !catalogIsCharge(catalog) ||
                inFramework(catalog, reference.type, reference.name)

            index.isHot -> inProject(index, reference.type, reference.name) ||
                inLib(index, reference.type, reference.name) ||
                (catalogIsCharge(catalog) && inFramework(catalog, reference.type, reference.name))

            else -> true // index froid : silence (dumb mode)
        }

    /** Le nom existe-t-il dans les BIBLIOTHÈQUES (AAR indexées) ? */
    private fun inLib(
        index: IndexResources,
        type: String,
        name: String,
    ): Boolean = index.resolveLib(type, name) != null

    /** Le catalogue porte-t-il les ressources framework ? */
    private fun catalogIsCharge(catalog: CatalogPlateforme?): Boolean =
        catalog != null && catalog.resourcesFramework.isNotEmpty()

    /**
     * SURVOL d'une référence — `string « hello » — projet,
     * values/strings.xml`, `style « Theme.Material3.DayNight » —
     * bibliothèque, material-1.12.0.aar` (P3) ou `string « ok » » —
     * framework android` ; `null` si rien n'est résolu (sous-rapport
     * honnête).
     */
    internal fun hover(
        reference: Reference,
        index: IndexResources,
    ): ContenuSurvoleXml? {
        if (reference.declaring) {
            return ContenuSurvoleXml("${reference.type} « ${reference.name} » — déclaré ici (@+)")
        }
        val declaration = index.resolve(reference.type, reference.name)
        return when {
            declaration != null ->
                ContenuSurvoleXml(
                    "${reference.type} « ${reference.name} » — projet, ${declaration.file.name}",
                )

            // XP6 : si l'index est froid (dumb mode), on NE MENT PAS —
            // retourner null (sous-rapport honnête) au lieu d'affirmer
            // "framework android" pour une ressource projet non indexée.
            reference.framework -> ContenuSurvoleXml("${reference.type} « ${reference.name} » — framework android")
            !index.isHot -> null
            // P3 : le nom vit dans une DÉPENDANCE (AAR) — détail = nom
            // du conteneur déclarant.
            else ->
                index.resolveLib(reference.type, reference.name)?.let { pathAar ->
                    ContenuSurvoleXml(
                        "${reference.type} « ${reference.name} » — bibliothèque, " +
                            "${java.io.File(pathAar).name}",
                    )
                }
        }
    }

    /**
     * DÉFINITIONS d'une référence — le `res/values` DÉCLARANT (projet
     * uniquement : les ressources framework n'ont pas de source locale
     * et les entrées de BIBLIOTHÈQUE vivent DANS une archive — D3
     * conservateur, jamais d'URI factice vers un conteneur) ; liste
     * vide sinon.
     */
    internal fun definitions(
        reference: Reference,
        index: IndexResources,
    ): List<LocationXml> {
        val declaration =
            if (reference.framework || reference.declaring) {
                null
            } else {
                index.resolve(reference.type, reference.name)
            }
        return declaration?.let { declarationProject ->
            listOf(
                LocationXml(
                    uri = "file://${declarationProject.file.absolutePath}",
                    start = declarationProject.range.start,
                    end = declarationProject.range.end,
                ),
            )
        } ?: emptyList()
    }
    /** Cherche l'attribut portant une valeur de référence à [decalage]. */
    internal fun attributePortant(
        element: XmlElement,
        offset: Int,
    ): jo.lspxml.parse.XmlAttribute? =
        element.attributes.firstOrNull { attribute ->
            val range = attribute.rangeValue
            val value = attribute.value
            range != null && value != null &&
                offset > range.start && offset <= range.end &&
                (value.startsWith("@") || value.startsWith("?"))
        }
}
