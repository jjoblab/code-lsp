package jo.lspxml.session

import jo.lspxml.api.ClasspathXml
import jo.lspxml.api.ContenuSurvoleXml
import jo.lspxml.api.QuickfixXml
import jo.lspxml.api.KindCompletionXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.LocationXml
import jo.lspxml.api.ChannelsCouleurXml
import jo.lspxml.api.ChainSelectionXml
import jo.lspxml.api.CouleurDocumentXml
import jo.lspxml.api.PresentationCouleurXml
import jo.lspxml.api.RangeLieeXml
import jo.lspxml.api.RangeSurligneeXml
import jo.lspxml.api.EditXml
import jo.lspxml.api.RangePliableXml
import jo.lspxml.api.RangeRenamableXml
import jo.lspxml.api.ProposalCompletionXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.api.SymbolDocumentXml
import jo.lspxml.catalog.CataloguesPartages
import jo.lspxml.completion.RankingXml
import jo.lspxml.completion.CompletionAnimateursXml
import jo.lspxml.completion.CompletionAnimationsXml
import jo.lspxml.completion.CompletionCouleursXml
import jo.lspxml.completion.CompletionDrawablesXml
import jo.lspxml.completion.CompletionEntriesXml
import jo.lspxml.completion.CompletionMenusXml
import jo.lspxml.completion.CompletionNavigationXml
import jo.lspxml.completion.CompletionPolicesXml
import jo.lspxml.format.FormatXml
import jo.lspxml.resolution.CouleursDocumentXml
import jo.lspxml.resolution.EditLieeSelectionXml
import jo.lspxml.resolution.ReferencesOccurrencesXml
import jo.lspxml.resolution.RenameXml
import jo.lspxml.completion.CompletionTransitionsXml
import jo.lspxml.completion.CompletionValuesXml
import jo.lspxml.completion.CompletionXmlApp
import jo.lspxml.completion.CompletionXml
import jo.lspxml.context.Context
import jo.lspxml.context.ContextCursor
import jo.lspxml.parse.ParseurXml
import jo.lspxml.parse.XmlElement
import jo.lspxml.plis.PlisDocumentXml
import jo.lspxml.resolution.ReferencesXml
import jo.lspxml.resources.IndexResources
import jo.lspxml.rules.KindDocument
import jo.lspxml.rules.ReglesManifest
import jo.lspxml.rules.ReglesReferences
import jo.lspxml.rules.ReglesStructure
import jo.lspxml.rules.ReglesTagUnknown
import jo.lspxml.symbols.SymbolsDocumentXml
import java.util.concurrent.ConcurrentHashMap

/**
 * Implémentation de [jo.lspxml.api.SessionLangageXml] (XE1,
 * LSP_XML.md §4.1 « session ») — documents qui entrent, diagnostics
 * neutres qui sortent ; le moteur ne connaît pas LSP4J, l'hôte ne
 * connaît pas le parseur (X2).
 *
 * Tolérance (X1) : aucune méthode ne lève sur du texte invalide — le
 * parseur est tolérant par construction, les erreurs voyagent comme
 * diagnostics. Réouvrir un document ouvert le REMPLACE ; modifier un
 * document inconnu équivaut à l'ouvrir ; fermer un document inconnu est
 * sans effet.
 *
 * Performance (cadrage §6) : la re-parse COMPLÈTE est le budget
 * incrémental à l'échelle visée (< 10 ms pour 1 500 lignes, un seul
 * passage mémoire bornée par l'arbre) ; les diagnostics ne sont JAMAIS
 * mis en cache (le coût est un parcours d'arbre, la source est là).
 *
 * @param parseur parseur tolérant — PARTAGÉ par les sessions du moteur
 *        (sans état entre deux appels, sûr par construction).
 * @param catalogues cache de catalogues de plateforme PARTAGÉ par le
 *        moteur (XE2 : chargé une fois par plateforme, §4.2) — la
 *        session y consulte la plateforme de SON classpath.
 * @param indexRessources index des ressources du PROJET (XE3) —
 *        PARTAGÉ par le moteur (un projet = un moteur côté façade) :
 *        scan incrémental par mtime, les connexions successives ne
 *        re-scannent que les fichiers changés.
 *
 * Exemption detekt ciblée (règle 16) : TooManyFunctions — une méthode
 * publique PAR requête du contrat de session (documents, diagnostics,
 * complétion, survol, définitions, classpath) — la découper en
 * fichiers casserait le miroir du contrat.
 */
@Suppress("TooManyFunctions")
internal class SessionLanguageXmlImpl(
    private val parseur: ParseurXml,
    private val catalogues: CataloguesPartages = CataloguesPartages(),
    private val indexResources: IndexResources = IndexResources(),
) : jo.lspxml.api.XmlLanguageSession {
    /** Documents ouverts : URI → dernier texte + DOM. */
    private val documents = ConcurrentHashMap<String, DocumentOpened>()

    /** Classpath courant (XE2/XE3 le consomment ; XE1 le garde). */
    @Volatile
    private var classpath: ClasspathXml? = null

    @Volatile
    private var closed = false

    override val nombreDocuments: Int get() = documents.size

    override fun openDocument(
        uri: String,
        text: CharSequence,
    ) {
        if (closed) return
        documents[uri] = DocumentOpened(text.toString(), parseur.analyze(text))
    }

    override fun modifierDocument(
        uri: String,
        text: CharSequence,
    ) {
        // Modifier un document inconnu ÉQUIVAUT à l'ouvrir (contrat de
        // la session, l'hôte LSP4J ne garantit pas l'ordre).
        openDocument(uri, text)
    }

    override fun closeDocument(uri: String) {
        documents.remove(uri)
    }

    override fun diagnostics(uri: String): List<DiagnosticXml> {
        val document = documents[uri] ?: return emptyList()
        val kind = KindDocument.sinceUri(uri)
        val diagnostics = mutableListOf<DiagnosticXml>()
        // Recouvrements du parseur : la SYNTAXE, gravité ERREUR.
        document.document.recuperations.forEach { recuperation ->
            diagnostics.add(
                DiagnosticXml(
                    code = recuperation.code,
                    severity = SeverityXml.ERROR,
                    message = recuperation.message,
                    start = recuperation.range.start,
                    end = recuperation.range.end,
                ),
            )
        }
        diagnostics.addAll(ReglesStructure.diagnose(document.document, kind))
        // XE3 : références non résolues (COUTURE — index + catalogue,
        // garde dumb mode : index froid = silence).
        diagnostics.addAll(
            ReglesReferences.diagnose(document.document, indexResources, catalogCurrent()),
        )
        // XE4 : règles de MANIFEST (package, composants nommés).
        if (kind == KindDocument.MANIFEST) {
            diagnostics.addAll(ReglesManifest.diagnose(document.document))
        }
        // XE4 : balise de classe INCONNUE (couture conservatrice X4 —
        // catalogue + vue de noms TOUS d'accord, sinon silence).
        if (kind == KindDocument.LAYOUT) {
            diagnostics.addAll(
                ReglesTagUnknown.diagnose(
                    document.document,
                    catalogCurrent(),
                    classpath?.viewNames,
                ),
            )
        }
        // Publication : ordre du document (stable — le recouvrement
        // précède les règles au même décalage par construction du
        // parcours ; même décalage = même cause).
        return diagnostics.sortedBy { it.start }
    }

    override fun definirClasspath(classpath: ClasspathXml) {
        // Tolérant : après close c'est un NO-OP ; un appel identique
        // est un no-op chaud (le catalogue XE2 se charge par empreinte,
        // l'index XE3 re-scanne par mtime — fichiers inchangés épargnés,
        // les AAR P3 par chemin+mtime — archives inchangées épargnées).
        if (closed) return
        this.classpath = classpath
        // ADR 0211 (annexe D1-d) : BRANCHEMENT quand le moteur possède
        // le nourrissage — AUCUN re-balayage ici (le supplier de
        // connexion ne paie plus d'E/S). Hors moteur nourricier
        // (usages directs, packs anciens), le contrat SYNCHRONE
        // historique tient : le balayage a lieu ici et maintenant.
        if (!indexResources.feedingPerEngine) {
            // XE3 : l'index des ressources suit les RACINES SOURCES du
            // classpath (scan incrémental — deltas seuls).
            indexResources.definir(classpath.rootsSources)
            // P3 : le volet BIBLIOTHÈQUES suit les AAR des dépendances
            // (même loi incrémentale — un conteneur inchangé n'est jamais
            // re-décodé).
            indexResources.definirAar(classpath.rootsAar)
            // Lot 4 : les R.txt des AAR EXPLOSÉS du fournisseur d'espace
            // de travail (R transitifs des bibliothèques, sans re-dézipper
            // — le fournisseur a déjà explosé les AAR).
            indexResources.definirRTxt(classpath.filesRTxt)
        }
    }

    /**
     * Classpath courant (SONDAGE de test — XE2/XE3 le consommeront
     * pour le catalogue plateforme et l'index ressources).
     */
    internal fun classpathCurrent(): ClasspathXml? = classpath

    /**
     * Texte vivant d'un document ouvert (SONDAGE de test — le
     * renommage borné S3 vérifie que ses plages tombent sur le nom).
     * `null` pour un document inconnu/fermé.
     */
    internal fun textDocumentInternal(uri: String): String? = documents[uri]?.text

    /** Catalogue courant (de la plateforme du classpath). */
    private fun catalogCurrent() = catalogues.catalog(classpath?.directoryPlateforme)

    /**
     * Complétion à [decalage] (XE2/XE3/XE4/XE5) — le scanner de contexte
     * tranche la ZONE, les contributeurs fusionnent PAR GENRE (chacun
     * délégué à sa méthode privée : LAYOUT, VALUES, DRAWABLE, MENU) ;
     * le manifest reste sans complétion (règles seules).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les RÉGIMES distincts (session fermée, document inconnu,
     * genre hors périmètre) — chacun porte sa décision de silence.
     */
    @Suppress("ReturnCount")
    override fun completion(
        uri: String,
        offset: Int,
    ): List<ProposalCompletionXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        val kind = KindDocument.sinceUri(uri)
        if (kind !in KINDS_COMPLETABLES) return emptyList()
        val context = ContextCursor.analyze(document.text, offset, document.document)
        return completionPerKind(kind, context)
    }

    /**
     * Dispatch PAR GENRE de complétion (le manifest : règles seules,
     * jamais complété) — scindé en DEUX générations pour garder le
     * couplage lisible : XE2-XE5 (v0.118-0.121) puis XP12 (v0.134.10).
     */
    private fun completionPerKind(
        kind: KindDocument,
        context: Context,
    ): List<ProposalCompletionXml> =
        when (kind) {
            KindDocument.VALUES -> completionValues(context)

            KindDocument.LAYOUT -> completionLayout(context)

            KindDocument.DRAWABLE -> completionDrawable(context)

            KindDocument.MENU -> completionMenu(context)

            else -> completionKindExtended(kind, context)
        }

    /** Dispatch des genres ÉTENDUS (XP12) vers leur contributeur. */
    private fun completionKindExtended(
        kind: KindDocument,
        context: Context,
    ): List<ProposalCompletionXml> =
        when (kind) {
            KindDocument.COULEUR -> completionCouleur(context)

            KindDocument.ANIMATION -> completionAnimation(context)

            KindDocument.ANIMATEUR -> completionAnimateur(context)

            KindDocument.XML_APP -> completionXmlApp(context)

            KindDocument.NAVIGATION -> completionNavigation(context)

            KindDocument.TRANSITION -> completionTransition(context)

            KindDocument.POLICE -> completionPolice(context)

            else -> emptyList()
        }

    /** Genres dont la complétion est branchée (le manifest : règles seules). */
    private companion object {
        /** Nombre maximum de vues projet proposées en complétion de balise (XP5). */
        private const val LIMIT_VIEWS_PROJECT: Int = 50

        private val KINDS_COMPLETABLES: Set<KindDocument> =
            setOf(
                KindDocument.LAYOUT,
                KindDocument.VALUES,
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
    }

    /** Complétion VALUES (XE4) — entrées nommées, styles du parent. */
    private fun completionValues(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionEntriesXml.balises(context)

            is Context.NameAttribute -> CompletionEntriesXml.attributes(context)

            is Context.Value ->
                CompletionEntriesXml.values(context, catalogCurrent(), indexResources)

            Context.Muet -> emptyList()
        }

    /** Complétion LAYOUT (XE2/XE3/XP5) — catalogue plateforme +
     *  références + vues projet. */
    private fun completionLayout(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> {
                // XP5 : fusionner les balises du catalogue plateforme
                // avec les vues projet (VueNomsXml) si disponibles.
                val balisesCatalog = CompletionXml.balises(context, catalogCurrent())
                val balisesProject = completionBalisesProject(context)
                (balisesCatalog + balisesProject).distinctBy { it.label }
            }

            is Context.NameAttribute -> CompletionXml.attributes(context, catalogCurrent())

            is Context.Value ->
                CompletionValuesXml.values(context, catalogCurrent(), indexResources)

            Context.Muet -> emptyList()
        }

    /**
     * XP5 : vues personnalisées du projet comme propositions de balises.
     * VueNomsXml porte les noms de classes du projet (venant de la
     * session Java) — on les propose comme balises quand l'utilisateur
     * tape `<`.
     */
    private fun completionBalisesProject(context: Context.NameOfBalise): List<ProposalCompletionXml> {
        val viewNames = classpath?.viewNames ?: return emptyList()
        val prefix = context.prefixTape
        return viewNames.namesCommencantPer(prefix, LIMIT_VIEWS_PROJECT)
            .map { fqcn ->
                val nameSimple = fqcn.substringAfterLast('.')
                ProposalCompletionXml(
                    label = nameSimple,
                    kind = KindCompletionXml.BALISE,
                    detail = "vue projet — $fqcn",
                    textTri = RankingXml.keyTri(RankingXml.RANK_VIEW_PROJECT, nameSimple),
                )
            }
    }

    /**
     * Complétion DRAWABLE (XE5) — balises/attributs du catalogue fixe,
     * valeurs FUSIONNÉES avec le contributeur général (références `@…`
     * + énumérations du catalogue, dédoublonnées par libellé).
     */
    private fun completionDrawable(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionDrawablesXml.balises(context)

            is Context.NameAttribute -> CompletionDrawablesXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionDrawablesXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion MENU (XE5) — comme DRAWABLE, contributeur menu. */
    private fun completionMenu(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionMenusXml.balises(context)

            is Context.NameAttribute -> CompletionMenusXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionMenusXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /**
     * Complétion COULEUR (XP12) — contributeur couleurs (réutilisation
     * du contributeur drawables), valeurs FUSIONNÉES avec le
     * contributeur général (références `@color/…` du projet).
     */
    private fun completionCouleur(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionCouleursXml.balises(context)

            is Context.NameAttribute -> CompletionCouleursXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionCouleursXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion ANIMATION (XP12) — tween, valeurs fusionnées (timing + références `@anim/…`). */
    private fun completionAnimation(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionAnimationsXml.balises(context)

            is Context.NameAttribute -> CompletionAnimationsXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionAnimationsXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion ANIMATEUR (XP12) — propriété, valeurs fusionnées (timing + références `@animator/…`). */
    private fun completionAnimateur(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionAnimateursXml.balises(context)

            is Context.NameAttribute -> CompletionAnimateursXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionAnimateursXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion XML_APP (XP12) — fichiers de configuration d'application. */
    private fun completionXmlApp(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionXmlApp.balises(context)

            is Context.NameAttribute -> CompletionXmlApp.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionXmlApp.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion NAVIGATION (XP12) — graphes de navigation, valeurs fusionnées. */
    private fun completionNavigation(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionNavigationXml.balises(context)

            is Context.NameAttribute -> CompletionNavigationXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionNavigationXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion TRANSITION (XP12) — transitions du framework, valeurs fusionnées. */
    private fun completionTransition(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionTransitionsXml.balises(context)

            is Context.NameAttribute -> CompletionTransitionsXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionTransitionsXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /** Complétion POLICE (XP12) — familles de polices, valeurs fusionnées. */
    private fun completionPolice(context: Context): List<ProposalCompletionXml> =
        when (context) {
            is Context.NameOfBalise -> CompletionPolicesXml.balises(context)

            is Context.NameAttribute -> CompletionPolicesXml.attributes(context)

            is Context.Value ->
                fusionValues(
                    CompletionValuesXml.values(context, catalogCurrent(), indexResources),
                    CompletionPolicesXml.values(context),
                )

            Context.Muet -> emptyList()
        }

    /**
     * FUSION de listes de valeurs (XE5) — dédoublonnée par LIBELLÉ
     * (le catalogue et le contributeur de genre peuvent connaître la
     * même énumération), triée par clé de tri commune.
     */
    private fun fusionValues(vararg lists: List<ProposalCompletionXml>): List<ProposalCompletionXml> =
        lists.asSequence()
            .flatten()
            .distinctBy { it.label }
            .sortedBy { it.textTri }
            .toList()

    /**
     * Survol à [decalage] (XE3) — référence de ressource (projet /
     * framework, déclarant), nom de BALISE (classe du catalogue) ou
     * nom d'ATTRIBUT (format + énumérations). `null` si rien n'est
     * résolu (sous-rapport honnête, X4).
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont les TROIS régimes du survol (référence, balise, attribut)
     * — chacun porte sa décision de silence.
     */
    @Suppress("ReturnCount")
    override fun hover(
        uri: String,
        offset: Int,
    ): ContenuSurvoleXml? {
        if (closed) return null
        val document = documents[uri] ?: return null
        // 1. Référence sous le curseur (valeur d'attribut).
        referenceAuCursor(document, offset)?.let { reference ->
            return ReferencesXml.hover(reference, indexResources)
        }
        val catalog = catalogCurrent()
        val element = elementSub(document.document, offset) ?: return null
        // 2. Nom de balise → classe du catalogue.
        if (offset > element.rangeName.start && offset <= element.rangeName.end) {
            catalog?.balises[element.name]?.let { balise ->
                return ContenuSurvoleXml("class ${balise.fqcn}")
            }
        }
        // 3. Nom d'attribut → format + énumérations.
        return hoverAttribute(element, offset, catalog)
    }

    /** Survol du NOM D'ATTRIBUT de l'élément (format + énumérations). */
    private fun hoverAttribute(
        element: XmlElement,
        offset: Int,
        catalog: jo.lspxml.catalog.CatalogPlateforme?,
    ): ContenuSurvoleXml? {
        val attr =
            element.attributes
                .firstOrNull { attribute -> onName(attribute, offset) }
                ?.let { catalog?.attributes?.get(it.name.substringAfter(':')) }
            ?: return null
        val parts = mutableListOf<String>()
        if (attr.formats.isNotEmpty()) parts.add("format: ${attr.formats.joinToString("|")}")
        if (attr.enumerations.isNotEmpty()) {
            parts.add("enum: ${attr.enumerations.take(RankingXml.PREVIEW_VALUES).joinToString("|")}")
        }
        return if (parts.isEmpty()) null else ContenuSurvoleXml(parts.joinToString(" — "))
    }

    /** Le curseur est-il sur le NOM de cet attribut ? */
    private fun onName(
        attribute: jo.lspxml.parse.XmlAttribute,
        offset: Int,
    ): Boolean = offset > attribute.rangeName.start && offset <= attribute.rangeName.end

    /**
     * Référence sous le curseur (n'importe quel attribut de n'importe
     * quel élément) — parcours en SÉQUENCE plate, première trouvée.
     */
    private fun referenceAuCursor(
        document: DocumentOpened,
        offset: Int,
    ): ReferencesXml.Reference? =
        elementsOf(document.document)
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

    /** Tous les éléments du document, en FLUX plat (racines comprises). */
    private fun elementsOf(document: jo.lspxml.parse.DocumentXml): Sequence<XmlElement> =
        document.roots.asSequence().flatMap { sequenceOf(it) + it.descendants().asSequence() }

    /**
     * Définitions à [decalage] (XE3) — la référence `@type/nom` saute
     * au `res/values` DÉCLARANT (projet uniquement : les ressources
     * framework n'ont pas de source locale).
     */
    override fun definitions(
        uri: String,
        offset: Int,
    ): List<LocationXml> {
        val document = if (closed) null else documents[uri]
        val reference = document?.let { referenceAuCursor(it, offset) }
        return reference?.let { ReferencesXml.definitions(it, indexResources) } ?: emptyList()
    }

    /** Élément le plus profond dont une PLAGE (nom/attribut) couvre le curseur. */
    private fun elementSub(
        document: jo.lspxml.parse.DocumentXml,
        offset: Int,
    ): XmlElement? {
        var found: XmlElement? = null
        fun sonder(element: XmlElement) {
            val inOpening =
                offset > element.rangeOpening.start && offset <= element.rangeOpening.end
            if (inOpening) found = element
            element.children.forEach { sonder(it) }
        }
        document.roots.forEach { sonder(it) }
        return found
    }

    /**
     * Correctifs d'un diagnostic (XE4) — le diagnostic visé est celui
     * dont le DÉBUT est [decalageDuDiagnostic] (l'hôte traduit la
     * plage LSP) ; PLUSIEURS diagnostics peuvent partager un début
     * (balise non fermée + xmlns manquant sur la même racine) : les
     * codes QUICK-FIXABLES sont essayés TOUS. Les éditions couvrent
     * ouvrante ET fermante quand la correction renomme une balise.
     *
     * Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
     * sont des régimes distincts (session fermée, document inconnu,
     * codes sans correctif).
     */
    @Suppress("ReturnCount")
    override fun quickfixes(
        uri: String,
        offsetOfDiagnostic: Int,
    ): List<QuickfixXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        val candidates =
            diagnostics(uri).filter { it.start == offsetOfDiagnostic }
        val quickfixes = mutableListOf<QuickfixXml>()
        for (diagnostic in candidates) {
            when (diagnostic.code) {
                jo.lspxml.api.CodesDiagnosticsXml.MANQUE_XMLNS_ANDROID ->
                    quickfixes.addAll(QuickfixesXml.insertXmlnsAndroid(document.document))

                jo.lspxml.api.CodesDiagnosticsXml.TAG_UNKNOWN -> {
                    val element =
                        elementsOf(document.document)
                            .firstOrNull { it.rangeName.start == offsetOfDiagnostic }
                    element?.let {
                        quickfixes.addAll(QuickfixesXml.renommerBalise(it, catalogCurrent()))
                    }
                }

                else -> Unit
            }
        }
        return quickfixes
    }

    /**
     * Symboles de document (S1) — miroir DOM → outline LSP. Le travail
     * de classification (RACINE / VUE / CONTENEUR / ENTREE_VALEURS…)
     * vit dans [SymbolesDocumentXml] ; la session ne fait que piocher
     * le document courant. Document inconnu/fermé : liste VIDE.
     */
    override fun symbolsDocument(uri: String): List<SymbolDocumentXml> =
        if (closed) {
            emptyList()
        } else {
            documents[uri]?.let { SymbolsDocumentXml.since(it.document) } ?: emptyList()
        }

    /**
     * Plages pliables (XP11) — miroir DOM → foldingRange LSP. Le travail
     * de collecte vit dans [jo.lspxml.plis.PlisDocumentXml] ; la session
     * ne fait que piocher le document courant. Document inconnu/fermé :
     * liste VIDE.
     */
    override fun rangesPliables(uri: String): List<RangePliableXml> =
        if (closed) {
            emptyList()
        } else {
            documents[uri]?.let { PlisDocumentXml.since(it.document) } ?: emptyList()
        }

    /**
     * Plage renommable (S3 — rename borné des entrées values) — le
     * travail vit dans [RenommageXml] ; la session pioche le document
     * courant et l'index. Document inconnu/fermé : `null` (sous-rapport).
     */
        @Suppress("ReturnCount")
override fun rangeRenamable(uri: String, offset: Int): RangeRenamableXml? {
        if (closed) return null
        val document = documents[uri] ?: return null
        val range =
            RenameXml.rangeNameAuCursor(document.document, offset, indexResources)
                ?: return null
        return RangeRenamableXml(range, document.text.substring(range.start, range.end))
    }

    /**
     * Occurrences à renommer (S3 — BORNÉ : déclarations de l'index +
     * références des documents ouverts). Les tampons ouverts voyagent
     * en COPIE (`uri → texte`) — le moteur ne prête jamais ses états
     * internes. Document inconnu/fermé : liste VIDE (l'hôte traduit en
     * erreur typée sans cible).
     */
        @Suppress("ReturnCount")
override fun rename(uri: String, offset: Int): List<LocationXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        return RenameXml.occurrences(
            document.document,
            uri,
            offset,
            indexResources,
            documents.mapValues { (_, doc) -> doc.text },
        )
    }

    /**
     * Références d'une ressource projet (lot L3) — le calcul vit dans
     * [ReferencesOccurrencesXml] (même preuve que le renommage borné :
     * déclarations de l'index, références des documents ouverts) ; la
     * session pioche le document courant et file les tampons OUVERTS
     * en copie. Document inconnu/fermé : liste VIDE.
     */
    @Suppress("ReturnCount")
    override fun references(
        uri: String,
        offset: Int,
        includeDeclaration: Boolean,
    ): List<LocationXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        val occurrences =
            ReferencesOccurrencesXml.occurrences(
                document.document,
                uri,
                offset,
                indexResources,
                documents.mapValues { (_, doc) -> doc.text },
            )
        return ReferencesOccurrencesXml.locations(occurrences, includeDeclaration)
    }

    /**
     * Surlignage d'occurrences du document COURANT (lot L3) — les
     * occurrences prouvées de CE document (déclarante `@+id` en
     * écriture, références en lecture). Document inconnu/fermé :
     * liste VIDE.
     */
    @Suppress("ReturnCount")
    override fun highlightsDocument(uri: String, offset: Int): List<RangeSurligneeXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        val occurrences =
            ReferencesOccurrencesXml.occurrences(
                document.document,
                uri,
                offset,
                indexResources,
                documents.mapValues { (_, doc) -> doc.text },
            )
        return ReferencesOccurrencesXml.highlights(occurrences, uri)
    }

    /**
     * Formatage (S3 — ré-indentation bornée) — le travail vit dans
     * [FormatXml] ; la session pioche le document courant. Document
     * inconnu/fermé : liste VIDE.
     */
        @Suppress("ReturnCount")
override fun formatter(uri: String, tailleIndentation: Int): List<EditXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        return FormatXml.editer(document.document, document.text, tailleIndentation)
    }

    /**
     * Formatage BORNÉ d'une PLAGE (lot L3) — le calcul vit dans
     * [FormatXml.editer] (variante plage) ; seules les lignes qui
     * intersectent la plage sont candidates. Document inconnu/fermé :
     * liste VIDE.
     */
    @Suppress("ReturnCount")
    override fun formatter(
        uri: String,
        startRange: Int,
        endRange: Int,
        tailleIndentation: Int,
    ): List<EditXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        return FormatXml.editer(document.document, document.text, tailleIndentation, startRange, endRange)
    }

    /**
     * Plages LIÉES de la balise sous le curseur (lot L3) — le calcul
     * vit dans [EditionLieeSelectionXml] ; `null` hors nom de balise
     * fermée (jamais de liaison inventée).
     */
    @Suppress("ReturnCount")
    override fun rangesLiees(uri: String, offset: Int): RangeLieeXml? {
        if (closed) return null
        val document = documents[uri] ?: return null
        return EditLieeSelectionXml.rangeLiee(document.document, offset)
    }

    /**
     * Chaînes de sélection (lot L3) — le calcul (chaîne des nœuds
     * englobants, fusion des plages égales) vit dans
     * [EditionLieeSelectionXml].
     */
    @Suppress("ReturnCount")
    override fun selections(uri: String, offsets: List<Int>): List<ChainSelectionXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        return offsets.map { offset -> EditLieeSelectionXml.chain(document.document, offset) }
    }

    /**
     * Couleurs du document (lot L3) — le calcul vit dans
     * [CouleursDocumentXml] (littéraux + références @color résolues
     * par l'index). Document inconnu/fermé : liste VIDE.
     */
    @Suppress("ReturnCount")
    override fun couleurs(uri: String): List<CouleurDocumentXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        return CouleursDocumentXml.couleurs(document.document, indexResources)
    }

    /**
     * Présentation d'une couleur (lot L3) : le libellé canonique de la
     * couleur de la PLAGE d'origine (littéral ou référence) et son
     * édition de remplacement. Sans couleur sur la plage : liste VIDE
     * (l'éditeur garde sa forme — jamais d'invention).
     */
    @Suppress("ReturnCount")
    override fun presentationCouleur(
        uri: String,
        start: Int,
        end: Int,
        channels: ChannelsCouleurXml,
    ): List<PresentationCouleurXml> {
        if (closed) return emptyList()
        val document = documents[uri] ?: return emptyList()
        val couleurs = CouleursDocumentXml.couleurs(document.document, indexResources)
        val couleur =
            couleurs.firstOrNull { couleur -> couleur.start == start && couleur.end == end }
                ?: couleurs.firstOrNull { couleur -> start < couleur.end && end > couleur.start }
                ?: return emptyList()
        return listOf(CouleursDocumentXml.presentation(couleur))
    }

    /**
     * Modifications externes (lot L1) — l'index des ressources est
     * RE-SCANNÉ sur les racines courantes (delta mtime : un fichier
     * inchangé n'est jamais re-parsé) : une ressource créée ou modifiée
     * hors éditeur (build Gradle, terminal) devient visible à la
     * prochaine publication des diagnostics.
     */
    override fun refreshSources() {
        if (closed) return
        val classpathCurrent = classpath ?: return
        indexResources.definir(classpathCurrent.rootsSources)
        indexResources.definirAar(classpathCurrent.rootsAar)
        indexResources.definirRTxt(classpathCurrent.filesRTxt)
    }

    override fun close() {
        if (closed) return
        closed = true
        documents.clear()
        classpath = null
    }

    /** Document ouvert : texte intégral + DOM analysé. */
    private class DocumentOpened(
        val text: String,
        val document: jo.lspxml.parse.DocumentXml,
    )
}    // Exemption detekt ciblée (règle 16) : ReturnCount — les sorties
    // sont des régimes distincts (session fermée, document inconnu,
    // garde cible — même patron que correctifs).

