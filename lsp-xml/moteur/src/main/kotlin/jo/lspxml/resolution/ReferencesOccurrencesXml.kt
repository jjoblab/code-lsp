package jo.lspxml.resolution

import jo.lspxml.api.LocationXml
import jo.lspxml.api.KindHighlightingXml
import jo.lspxml.api.RangeSurligneeXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.ParseurXml
import jo.lspxml.parse.TextRange
import jo.lspxml.resources.IndexResources
import java.io.File

/**
 * RÉFÉRENCES et SURLIGNAGE d'occurrences des ressources projet (lot L3
 * du plan 1.3.0 — `textDocument/references` et `documentHighlight`) :
 * le MÊME substrat de preuve que le renommage borné S3
 * ([RenommageXml]) — cible qualifiée par la référence sous le curseur
 * (`@type/nom`, `@+type/nom`, `?attr/nom`) ou la déclarante `values`,
 * occurrences DÉDUPLIQUÉES par (uri, plage). Une seule source de
 * vérité : ce que l'index ne prouve pas n'apparaît pas (X4/D3).
 *
 * Différence de contrat avec le renommage : une ressource est
 * RÉFÉRENÇABLE dès que ses occurrences sont prouvées (déclarant
 * `values` de l'index OU déclarante `@+id` dans un document ouvert) —
 * la garde RENOMMABLE de S3 (au moins un déclarant `values` à plage
 * réelle) ne s'applique PAS : trouver les usages d'un id déclaré
 * `@+id` dans un layout est un service honnête, seul l'ÉDITER hors
 * `values` resterait borné.
 */
internal object ReferencesOccurrencesXml {
    /** Une occurrence qualifiée : emplacement + nature (écriture/lecture). */
    internal data class Occurrence(
        val uri: String,
        val range: TextRange,
        val write: Boolean,
    )

    /**
     * Occurrences PROUVÉES de la ressource sous le curseur —
     * déclarations d'abord (chaque fichier déclarant de l'index à
     * plage réelle, tampon ouvert puis disque : une ÉCRITURE), puis
     * références des documents OUVERTS (document courant en tête :
     * des LECTURES, la déclarante `@+id` comptant comme ÉCRITURE).
     * Liste vide sans cible prouvée (référence framework, curseur
     * hors ressource, index froid sans déclarant ni déclarante).
     *
     * Exemption detekt ciblée (règle 16) : CyclomaticComplexMethod —
     * les DEUX phases (déclarants de l'index, références des ouverts)
     * sont deux machines DISTINCTES du même contrat de preuve ;
     * LoopWithTooManyJumpStatements — les gardes du scan déclarants
     * (plage fantôme, illisible, introuvable) sont des états DISTINCTS
     * (miroir RenommageXml.declarationsDe).
     *
     * @param uriDocument uri du document COURANT (priorité de tri).
     * @param documentsOuverts les documents OUVERTS de la session
     *        (uri → texte) — bornage du balayage références.
     */
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
    internal fun occurrences(
        document: DocumentXml,
        uriDocument: String,
        offset: Int,
        index: IndexResources,
        documentsOpened: Map<String, String>,
    ): List<Occurrence> {
        val target = RenameXml.targetAuCursor(document, offset, index) ?: return emptyList()
        val results = mutableListOf<Occurrence>()
        val views = mutableSetOf<Pair<String, Int>>()
        // 1. Déclarants `values` de l'index (plage réelle) — ÉCRITURES.
        for (declaring in index.declarantsOf(target.type, target.name)) {
            if (declaring.range == TextRange(0, 0)) continue // ressource par fichier : nom = fichier, pas un jeton
            val uri = uriOpenedOf(declaring.file, documentsOpened)
                ?: ("file://" + declaring.file.absolutePath)
            val text = textOf(declaring.file, documentsOpened) ?: continue
            val range = RenameXml.rangeDeclaring(ParseurXml().analyze(text), target, index) ?: continue
            if (views.add(uri to range.start)) {
                results.add(Occurrence(uri, range, write = true))
            }
        }
        // 2. Références des documents OUVERTS (courant en tête) — la
        //    déclarante `@+id` est une ÉCRITURE, les autres des LECTURES.
        val urisSorted = documentsOpened.keys.sortedBy { if (it == uriDocument) "" else it }
        for (uri in urisSorted) {
            val textOpened = documentsOpened[uri] ?: continue
            for (range in RenameXml.occurrencesInDocument(ParseurXml().analyze(textOpened), target)) {
                if (views.add(uri to range.start)) {
                    results.add(Occurrence(uri, range, write = isDeclaring(textOpened, range)))
                }
            }
        }
        return results
    }

    /**
     * Emplacements LSP des occurrences (references) — la déclaration
     * incluse ou non selon [inclureDeclaration] (elle vit en tête).
     */
    internal fun locations(
        occurrences: List<Occurrence>,
        includeDeclaration: Boolean,
    ): List<LocationXml> =
        occurrences
            .filter { occurrence -> includeDeclaration || !occurrence.write }
            .map { occurrence -> LocationXml(occurrence.uri, occurrence.range.start, occurrence.range.end) }

    /**
     * Surlignages du document COURANT (documentHighlight) — occurrences
     * de ce seul document, ÉCRITURE en écriture, LECTURE en lecture.
     */
    internal fun highlights(
        occurrences: List<Occurrence>,
        uriDocument: String,
    ): List<RangeSurligneeXml> =
        occurrences
            .filter { occurrence -> occurrence.uri == uriDocument }
            .map { occurrence ->
                RangeSurligneeXml(
                    occurrence.range.start,
                    occurrence.range.end,
                    if (occurrence.write) KindHighlightingXml.WRITE else KindHighlightingXml.READ,
                )
            }

    /**
     * La plage du document OUVERT est-elle une DÉCLARANTE `@+type/nom`
     * (elle CRÉE la ressource — une écriture) ? On remonte du début du
     * nom vers l'amorce `@`/`?` de la référence (le nom ne contient ni
     * espace ni chevron — miroir de [ReferencesXml.referenceSous]) : la
     * déclarante porte un `+` IMMÉDIATEMENT après l'amorce.
     */
    @Suppress("ReturnCount")
    private fun isDeclaring(
        text: String,
        range: TextRange,
    ): Boolean {
        var index = range.start - 1
        while (index >= 0) {
            val c = text[index]
            if (c == '@' || c == '?') {
                return c == '@' && text.getOrNull(index + 1) == '+'
            }
            if (c.isWhitespace()) return false
            index -= 1
        }
        return false
    }

    /** Texte du déclarant : tampon ouvert (version vive) PUIS disque. */
    @Suppress("SwallowedException")
    private fun textOf(
        file: File,
        documentsOpened: Map<String, String>,
    ): String? {
        uriOpenedOf(file, documentsOpened)?.let { return documentsOpened[it] }
        return try {
            file.readText()
        } catch (t: Throwable) {
            null // illisible : déclarant OMIS (jamais d'emplacement faux)
        }
    }

    /** Uri OUVERTE d'un fichier (chemins canonisés) — `null` si fermé. */
    @Suppress("SwallowedException")
    private fun uriOpenedOf(
        file: File,
        documentsOpened: Map<String, String>,
    ): String? {
        val canonique =
            try {
                file.canonicalPath
            } catch (t: Throwable) {
                file.absolutePath
            }
        return documentsOpened.keys.firstOrNull { uri ->
            uri.removePrefix("file://").let { path ->
                try {
                    File(path).canonicalPath == canonique
                } catch (t: Throwable) {
                    path == canonique
                }
            }
        }
    }
}
