package jo.lspxml.resolution

import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.ParseurXml
import jo.lspxml.parse.TextRange
import jo.lspxml.parse.XmlElement
import jo.lspxml.resources.IndexResources
import java.io.File

/**
 * RENOMMAGE BORNÉ des ressources projet (S3 — plan de stabilisation
 * LSP §3.3 « rename borné des entrées values », miroir du « rename
 * honnête » Java/I8 et du rename Kotlin) : le SUBSTRAT commun de
 * `plageRenommable` (prepareRename) et `renommage` (rename).
 *
 * ## Cible
 * Le nom d'une ressource projet sous le curseur, deux FAMILLES :
 *  1. **référence** `@type/nom` / `@+type/nom` (déclarante) /
 *     `?attr/nom` dans une valeur d'attribut — extraite par
 *     [ReferencesXml.referenceSous] (la MÊME analyse que le survol et
 *     la définition : une seule source de vérité) ;
 *  2. **déclarante `values`** — la valeur de l'attribut `name` d'une
     * entrée dont le TAG se qualifie ([IndexRessources.typeDEntree] :
     * le MÊME mappage que l'indexation).
 *
 * ## Bornage assumé
 * Les ÉDITIONS couvrent : les fichiers DÉCLARANTS connus de l'index
 * (tampon ouvert PUIS disque — miroir de l'« overlay des tampons
 * ouverts » Java) et les références des documents OUVERTS. Un fichier
 * fermé qui ne déclare pas la ressource ne passe PAS — jamais
 * d'édition à l'aveugle sur un texte non vu. Le renommage d'une
 * ressource PAR FICHIER (layout, drawable…) est HORS bornage (ce
 * serait un renommage de FICHIER, pas une édition texte) — le
 * renommable s'arrête aux entrées `values` et aux ids déclarants.
 *
 * ## Honnêteté (X4)
 * Référence framework (`@android:…`) : JAMAIS renommable (ressource
 * système). Index froid : pas de cible déclarante prouvable — refuse
 * (miroir XP6 : on ne renomme pas ce qu'on ne sait pas qualifier).
 * Le cursus des éditions ne MOUVEMENT jamais le contenu autour du
 * nom : seul le SEGMENT nom voyage.
 */
    @Suppress("TooManyFunctions")
    internal object RenameXml {
    /** Cible qualifiée du curseur : type + nom de ressource projet. */
    internal data class Target(
        val type: String,
        val name: String,
        /** Le curseur est sur la DÉCLARANTE `@+type/nom` ? */
        val declaring: Boolean,
    )

    /** Plage FANTÔME d'une ressource PAR FICHIER (l'indexation pose
     *  `Plage(0, 0)` — le nom est le FICHIER, pas un jeton). */
    private val RANGE_FILE = TextRange(0, 0)

    /**
     * Cible du curseur — référence non-framework d'abord, déclarante
     * `values` ensuite ; `null` hors cible.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont des RÉGIMES distincts (référence framework refusée,
     * référence projet, déclarante values — la couper brouillerait
     * la lecture de la chaîne de qualification).
     */
    @Suppress("ReturnCount")
    internal fun targetAuCursor(
        document: DocumentXml,
        offset: Int,
        index: IndexResources,
    ): Target? {
        val reference = referenceAuCursor(document, offset)
        if (reference != null) {
            if (reference.framework) return null
            return Target(reference.type, reference.name, reference.declaring)
        }
        return declaringValuesAuCursor(document, offset, index)
    }

    /** Référence du curseur (miroir de la session — la MÊME analyse). */
    private fun referenceAuCursor(
        document: DocumentXml,
        offset: Int,
    ): ReferencesXml.Reference? =
        elementsOf(document)
            .mapNotNull { element -> ReferencesXml.attributePortant(element, offset) }
            .mapNotNull { attribute ->
                val value = attribute.value
                val range = attribute.rangeValue
                if (value != null && range != null) {
                    ReferencesXml.referenceSub(value, offset - range.start, range)
                } else {
                    null
                }
            }
            .firstOrNull()

    /**
     * Déclarante `values` du curseur : l'élément le plus profond dont
     * la VALEUR de l'attribut `name` couvre le curseur, tag qualifié
     * par le mappage d'indexation.
     */
    private fun declaringValuesAuCursor(
        document: DocumentXml,
        offset: Int,
        index: IndexResources,
    ): Target? =
        elementsOf(document)
            .mapNotNull { element ->
                val valueName = element.attribute("name") ?: return@mapNotNull null
                val range = valueName.rangeValue ?: return@mapNotNull null
                val name = valueName.value ?: return@mapNotNull null
                val type = index.typeDEntry(element.name) ?: return@mapNotNull null
                // La VALEUR (entre guillemets) couvre le curseur —
                // inclusif à droite (curseur collé à la quote fermante).
                if (offset in (range.start + 1)..range.end) {
                    Target(type, name, declaring = true)
                } else {
                    null
                }
            }
            // PREMIER en ordre du document (les entrées values ne
            // s'imbriquent pas — au plus une plage couvre le curseur ;
            // la lecture séquentielle est le choix honnête de reprise).
            .firstOrNull()

    /**
     * La cible est-elle RENOMMABLE ? Déclarante `@+` : oui (elle CRÉE
     * la ressource). Sinon l'index doit prouver AU MOINS un déclarant
     * `values` (plage réelle) — une ressource PAR FICHIER ou un index
     * froid refuse (honnêteté : on ne propose pas un geste qui
     * n'éditerait que des références orphelines).
     */
    internal fun renamable(target: Target, index: IndexResources): Boolean =
        target.declaring ||
            index.declarantsOf(target.type, target.name).any { it.range != RANGE_FILE }

    /**
     * Plage du NOM de la cible au curseur (prepareRename) — la plage
     * de la référence (segment nom) ou de la VALEUR `name` (entre
     * guillemets, exclus) ; `null` hors cible renommable.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — mêmes
     * régimes que cibleAuCurseur (framework, projet, déclarante).
     */
    @Suppress("ReturnCount")
    internal fun rangeNameAuCursor(
        document: DocumentXml,
        offset: Int,
        index: IndexResources,
    ): TextRange? {
        val reference = referenceAuCursor(document, offset)
        if (reference != null) {
            if (reference.framework) return null
            val target = Target(reference.type, reference.name, reference.declaring)
            return if (renamable(target, index)) reference.rangeName else null
        }
        val target = declaringValuesAuCursor(document, offset, index) ?: return null
        return rangeDeclaring(document, target, index)
    }

    /**
     * Plage de la VALEUR `name` de la cible DÉCLARANTE dans [document].
     *
     * Internal (lot L3) : partagée avec le moteur de références.
     */
    internal fun rangeDeclaring(
        document: DocumentXml,
        target: Target,
        index: IndexResources,
    ): TextRange? =
        elementsOf(document)
            .mapNotNull { element ->
                val valueName = element.attribute("name") ?: return@mapNotNull null
                if (valueName.value == target.name &&
                    index.typeDEntry(element.name) == target.type
                ) {
                    valueName.rangeValue
                } else {
                    null
                }
            }
            .firstOrNull()

    /**
     * Occurrences BORNÉES de la cible — déclarations d'abord (chaque
     * fichier déclarant de l'index, tampon ouvert PUIS disque),
     * références ensuite (documents ouverts, document courant en tête,
     * puis ordre d'uri). Liste vide sans cible renommable (l'hôte
     * traduit en erreur typée — jamais de succès vide silencieux).
     *
     * @param uriDocument uri du document COURANT (priorité de tri).
     * @param documentsOuverts les documents OUVERTS de la session
     *        (uri → texte) — le bornage du balayage références.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — session
     * fermée, sans cible, non renommable : trois régimes distincts.
     */
    @Suppress("ReturnCount")
    internal fun occurrences(
        document: DocumentXml,
        uriDocument: String,
        offset: Int,
        index: IndexResources,
        documentsOpened: Map<String, String>,
    ): List<jo.lspxml.api.LocationXml> {
        val target = targetAuCursor(document, offset, index) ?: return emptyList()
        if (!renamable(target, index)) return emptyList()

        val locations = mutableListOf<jo.lspxml.api.LocationXml>()
        val views = mutableSetOf<Pair<String, Int>>()
        locations.addAll(declarationsOf(target, index, documentsOpened, views))
        locations.addAll(referencesSomeOpened(target, uriDocument, documentsOpened, views))
        return locations
    }

    /**
     * Éditions DÉCLARANTES de la cible — chaque fichier déclarant de
     * l'index (plage réelle), tampon ouvert PUIS disque ; le déclarant
     * illisible ou introuvable est OMIS (jamais d'édition fausse).
     *
     * Exemption detekt ciblée (règle 16) : LoopWithTooManyJumpStatements
     * — les gardes du scan (plage fantôme, tampon illisible, plage
     * introuvable) sont des états DISTINCTS (miroir IndexRessources).
     */
    @Suppress("LoopWithTooManyJumpStatements")
    private fun declarationsOf(
        target: Target,
        index: IndexResources,
        documentsOpened: Map<String, String>,
        views: MutableSet<Pair<String, Int>>,
    ): List<jo.lspxml.api.LocationXml> {
        val locations = mutableListOf<jo.lspxml.api.LocationXml>()
        for (declaring in index.declarantsOf(target.type, target.name)) {
            if (declaring.range == RANGE_FILE) continue // ressource par fichier : hors bornage
            val text = textDeclaring(declaring.file, documentsOpened) ?: continue
            val range = rangeDeclaring(ParseurXml().analyze(text), target, index) ?: continue
            val uri = uriOfFile(declaring.file, documentsOpened)
                ?: ("file://" + declaring.file.absolutePath)
            if (views.add(uri to range.start)) {
                locations.add(jo.lspxml.api.LocationXml(uri, range.start, range.end))
            }
        }
        return locations
    }

    /**
     * Éditions RÉFÉRENCES de la cible — documents OUVERTS seulement
     * (bornage assumé), document courant en tête puis ordre d'uri ;
     * chaque tampon est re-parcé (le DOM porte les plages exactes).
     */
    private fun referencesSomeOpened(
        target: Target,
        uriDocument: String,
        documentsOpened: Map<String, String>,
        views: MutableSet<Pair<String, Int>>,
    ): List<jo.lspxml.api.LocationXml> {
        val locations = mutableListOf<jo.lspxml.api.LocationXml>()
        val urisSorted =
            documentsOpened.keys.sortedBy { if (it == uriDocument) "" else it }
        for (uri in urisSorted) {
            val textOpened = documentsOpened[uri] ?: continue
            for (occurrence in occurrencesInDocument(ParseurXml().analyze(textOpened), target)) {
                if (views.add(uri to occurrence.start)) {
                    locations.add(jo.lspxml.api.LocationXml(uri, occurrence.start, occurrence.end))
                }
            }
        }
        return locations
    }

    /**
     * Texte du déclarant : tampon ouvert (version vive) PUIS disque.
     *
     * Exemption detekt ciblée (règle 16) : SwallowedException — la
     * lecture disque best-effort EST le contrat (miroir locationLspDe :
     * fichier illisible = déclarant omis, jamais une édition fausse).
    */
    @Suppress("SwallowedException")
    private fun textDeclaring(
        file: File,
        documentsOpened: Map<String, String>,
    ): String? {
        uriOfFile(file, documentsOpened)?.let { return documentsOpened[it] }
        return try {
            file.readText()
        } catch (t: Throwable) {
            null // illisible : déclarant OMIS (jamais d'édition fausse)
        }
    }

    /**
     * Uri OUVERTE d'un fichier (chemins canonisés) — `null` si fermé.
     *
     * Exemption detekt ciblée (règle 16) : SwallowedException — la
     * canonisation best-effort EST le contrat (chemin non canonisable
     * = comparaison littérale, jamais une correspondance fausse).
    */
    @Suppress("SwallowedException")
    private fun uriOfFile(
        file: File,
        documentsOpened: Map<String, String>,
    ): String? {
        val canonique = try {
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

    /**
     * TOUTES les références de [document] visant (type, nom) — une
     * valeur d'attribut peut porter PLUSIEURS références (sélecteurs
     * `|`, listes `,` : le terminateur de nom le sait) ; chaque
     * amorçage `@`/`?` de la valeur est sondé, dédoublonné par plage.
     *
     * Internal (lot L3) : le moteur de références/surlignage réutilise
     * CE balayage — une seule source de vérité avec le renommage.
     */
    internal fun occurrencesInDocument(
        document: DocumentXml,
        target: Target,
    ): List<TextRange> =
        elementsOf(document)
            .flatMap { element -> element.attributes.asSequence() }
            .flatMap { attribute -> occurrencesValue(attribute, target).asSequence() }
            .distinct()
            .toList()

    /**
     * Les occurrences de la cible DANS UNE VALEUR d'attribut — chaque
     * amorçage `@`/`?` est un candidat (une valeur peut porter
     * PLUSIEURS références : sélecteurs `|`, listes `,`) ; les
     * références framework sont ignorées (ressource système).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les gardes
     * de valeur (absente, plage absente, hors référence) sont des
     * états DISTINCTS du protocole de scan.
     */
    @Suppress("ReturnCount")
    private fun occurrencesValue(
        attribute: jo.lspxml.parse.XmlAttribute,
        target: Target,
    ): List<TextRange> {
        val value = attribute.value ?: return emptyList()
        val rangeValue = attribute.rangeValue ?: return emptyList()
        if (!value.startsWith("@") && !value.startsWith("?")) return emptyList()
        return value.indices
            .filter { index -> isPrimer(value[index]) }
            .mapNotNull { index -> ReferencesXml.referenceSub(value, index, rangeValue) }
            .filter { reference -> vise(reference, target) }
            .map { reference -> reference.rangeName }
    }

    /** Un caractère AMORCE de référence (la valeur commence par lui). */
    private fun isPrimer(c: Char): Boolean = c == '@' || c == '?'

    /** La référence vise-t-elle la cible (projet, même type et nom) ? */
    private fun vise(
        reference: ReferencesXml.Reference,
        target: Target,
    ): Boolean = !reference.framework && reference.type == target.type && reference.name == target.name

    /** Tous les éléments du document, en FLUX plat (miroir session). */
    private fun elementsOf(document: DocumentXml): Sequence<XmlElement> =
        document.roots.asSequence().flatMap { sequenceOf(it) + it.descendants().asSequence() }
}
