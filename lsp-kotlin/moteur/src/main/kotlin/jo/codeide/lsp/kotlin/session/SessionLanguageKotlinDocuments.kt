// CodeIDE — session de langage Kotlin « documents » (module :kotlin, étage 1
// vague 1b — session documents ; vague 1c — scan paresseux fiche 041 ;
// vague 2b — quick-fix d'import `importsCandidats`, fiche 046). Code NEUF
// jjoblab (clean-room — contrat : fiches 049/042/041/046 du
// cahier lsp-kotlin/docs/cahier-specifications-kotlin/ ; concurrence ADR 0117/ADR 0212
// ancien : verrou lecture-écriture, écritures = mutations de documents et
// définitions, lectures parallèles = requêtes, JAMAIS de scan sous verrou).
package jo.codeide.lsp.kotlin.session

import java.io.File
import java.nio.file.Files
import java.util.concurrent.locks.ReentrantReadWriteLock
import jo.codeide.lsp.kotlin.api.AideSignatureKotlin
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.ChainSelectionKotlin
import jo.codeide.lsp.kotlin.api.CouleurDocumentKotlin
import jo.codeide.lsp.kotlin.api.DiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EditTextKotlin
import jo.codeide.lsp.kotlin.api.LocationKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.KindSymbolKotlin
import jo.codeide.lsp.kotlin.api.IndexKotlin
import jo.codeide.lsp.kotlin.api.LevelMemoryKotlin
import jo.codeide.lsp.kotlin.api.RangesLieesKotlin
import jo.codeide.lsp.kotlin.api.RangePliableKotlin
import jo.codeide.lsp.kotlin.api.RangeRenamableKotlin
import jo.codeide.lsp.kotlin.api.PlanActionKotlin
import jo.codeide.lsp.kotlin.api.PreviewKotlin
import jo.codeide.lsp.kotlin.api.ProposalKotlin
import jo.codeide.lsp.kotlin.api.ResponseCompletionKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageSession
import jo.codeide.lsp.kotlin.api.HighlightingDocumentKotlin
import jo.codeide.lsp.kotlin.api.HoverKotlin
import jo.codeide.lsp.kotlin.api.SymbolSpaceKotlin
import jo.codeide.lsp.kotlin.format.FormatterKotlin
import jo.codeide.lsp.kotlin.index.IndexCallablesKotlin
import jo.codeide.lsp.kotlin.parse.ParseurKotlin
import jo.codeide.lsp.kotlin.parse.kt.KtDirectiveImport
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import jo.codeide.lsp.kotlin.preview.PreviewsDocumentKotlin
import jo.codeide.lsp.kotlin.resolve.ModelProject
import jo.codeide.lsp.kotlin.plis.PlisDocumentKotlin
import jo.codeide.lsp.kotlin.resolve.StateScan
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Un document ouvert d'une session (interne) : son texte complet et la
 * façade d'arbre analysée (immuable — chaque mutation ré-analyse).
 *
 * @property texte le contenu complet courant du document ;
 * @property arbre la racine de la façade `Kt*` du texte courant.
 */
internal class DocumentOpened(
    internal val text: String,
    internal val tree: KtFile,
)

/**
 * La session de langage Kotlin du noyau — implémentation du contrat
 * [SessionLangageKotlin] (interne au module : l'hôte ne voit que le SPI
 * `api/`, D6).
 *
 * ## Concurrence (ADR 0117 — schéma par périmètre ; ADR 0212)
 *
 * UN verrou lecture-écriture pour cette session :
 * - ÉCRIVENT : [ouvrir], [modifier], [fermer], [definirClasspath], [close]
 *   et la PUBLICATION du scan ([rafraichirSources] — la passe du scan court
 *   sur le fil dédié du scanneur, HORS verrou : jamais de scan sous verrou,
 *   l'attente de la passe est elle aussi hors verrou) ;
 * - LISENT EN PARALLÈLE : [diagnostics], [plagesPliables], [survol] et le
 *   guichet d'index [indexSiPret] — aucune requête ne mute l'état, aucune
 *   ré-entrance lecture→écriture n'existe.
 *
 * L'analyse (parse complet) se fait SOUS le verrou d'écriture, au moment de
 * la mutation : les requêtes ne relisent que des arbres immuables en cache.
 *
 * ## Scan des racines (L1 — vague 1c, fiche 041)
 *
 * Le scan des racines sources vit dans le scanneur paresseux
 * ([ScanProjetParesseux]) : [definirClasspath] y pose les racines (l'amorce
 * WARM part à la définition — le coût n'est pas à la première frappe), mais
 * la session ne SERT un snapshot qu'après [rafraichirSources] (contrat de la
 * vague 1b préservé : avant le rafraîchissement, une déclaration externe
 * reste hors de portée ; la définition reste un branchement qui ne re-lect
 * rien). [rafraichirSources] rafraîchit puis attend l'aboutissement de la
 * passe (HORS verrou) et publie le snapshot immuable — publication hors du
 * chemin des requêtes.
 *
 * ## Classpath (fiche 042 — ADR 0211 ; vague 1d — nourrissage réel)
 *
 * Câblée à un moteur nourricier ([NourrissageMoteur] non nul), la session
 * BRANCHE : [definirClasspath] pose classpath et racines sans rien relire,
 * et chaque requête consulte l'état publié par le moteur via [indexSiPret]
 * — sous-lecture honnête tant que rien n'est couvert, guérison à la requête
 * suivante dès publication. Sans moteur (usage direct — tests, packs
 * anciens), la définition nourrit ICI, SYNCHRONE : l'index LOCAL de la
 * session décode les entrées et la vue n'est publiée que si la couverture
 * tient (une entrée écartée = un guichet muet — jamais de faux négatif).
 *
 * @property moteur la couture de nourrissage du moteur créateur (`null` =
 * usage direct : contrat synchrone) — ne change jamais après construction.
 */
internal class SessionLanguageKotlinDocuments(
    private val engine: FeedingEngine?,
    bornFilesScan: Int = ScanProjectParesseux.BORN_FILES,
    chainCompletion: jo.codeide.lsp.kotlin.api.ChainRankingKotlin =
        jo.codeide.lsp.kotlin.api.ChainRankingKotlin(),
) : KotlinLanguageSession {

    /** Le verrou de la session (écritures mutent, lectures parallèles). */
    private val lock = ReentrantReadWriteLock()

    /** Le parseur de la session (sans état — sert chaque mutation). */
    private val parseur = ParseurKotlin()

    /**
     * L'ARRANGEMENT de complétion de la session (étage 3 vague 3c — ADR
     * 0113 : chaîne de classement + GELS par clé de contexte — les gels
     * sont À SESSION, états étanches) ; la chaîne est INJECTABLE (le banc
     * de qualité compare la chaîne livrée à la naïve alphabétique).
     */
    private val arrangementCompletion =
        jo.codeide.lsp.kotlin.api.ArrangementListKotlin(chainCompletion)

    /** Le drapeau de fermeture : après close(), tout est no-op honnête. */
    private var closed: Boolean = false

    /** Les documents ouverts, en ordre d'ouverture (LinkedHashMap). */
    private val documents = LinkedHashMap<String, DocumentOpened>()

    /** Le classpath posé par la dernière définition (entrées + racines). */
    private var classpathPose: ClasspathKotlin? = null

    /**
     * L'index LOCAL de la session (usage direct — vague 1d) : nourri ICI,
     * SYNCHRONE à chaque définition hors moteur nourricier (contrat
     * historique ADR 0211). Interne : les fiches 034/008 l'inspectent
     * (couverture, segments). Un moteur nourricier ne l'utilise jamais —
     * la session branchée sert le snapshot PUBLIÉ.
     */
    internal val indexLocal = IndexCallablesKotlin()

    /** La vue locale (usage direct uniquement — nourrie ICI, synchrone). */
    private var viewLocale: SnapshotClasspath? = null

    /** Le dernier scan des racines publié (L1 — `null` tant qu'inexistant). */
    private var scanPublished: ScanSources? = null

    /**
     * V-E2 — le scan DÉDIÉ des racines `build/generated` (ADR 0127 :
     * levée de H2, miroir Java 0021 R1) : les déclarations GÉNÉRÉES lues
     * du disque post-build. La PRIORITÉ « généré réel > light » est la
     * règle : une classe générée réelle EFFACE le groupe synthétique
     * homonyme (coupure ClassesSynthetiques) et RELÈVE la convention
     * muette `estNomGenere` — un nom généré dont la source est LUE
     * résout.
     */
    private val scanGenerated = ScanGenerated()

    /** Les déclarations générées publiées par la dernière re-passe (V-E2). */
    @Volatile
    private var generatedPubliees: Map<String, DeclarationGeneree> = emptyMap()

    /**
     * Le scanneur paresseux des racines sources (L1 — vague 1c, fiche 041 :
     * passe bornée annulable sur fil dédié, cache mtime, progression). Ses
     * résultats ne sont SERVIS par la session qu'à la publication de
     * [rafraichirSources] (contrat vague 1b inchangé).
     */
    private val scanneur = ScanProjectParesseux(bornFilesScan)

    // ------------------------------------------------------------------
    // Cycle de vie des documents (écritures).
    // ------------------------------------------------------------------

    /**
     * Ouvre un document : le texte devient l'état courant, analysé sous le
     * verrou d'écriture. Une session fermée ignore silencieusement l'appel.
     */
    override fun open(uri: String, text: CharSequence) {
        lock.write {
            if (closed) return@write
            documents[uri] = analyze(uri, text)
        }
    }

    /**
     * Modifie un document (synchronisation intégrale) : vaut une ouverture
     * si le document est inconnu. Une session fermée ignore l'appel.
     */
    override fun modifier(uri: String, text: CharSequence) {
        lock.write {
            if (closed) return@write
            documents[uri] = analyze(uri, text)
        }
    }

    /**
     * Ferme (oublie) un document ; une URI inconnue est ignorée sans
     * exception.
     */
    override fun close(uri: String) {
        lock.write {
            if (closed) return@write
            documents.remove(uri)
        }
    }

    // ------------------------------------------------------------------
    // Requêtes (lectures parallèles).
    // ------------------------------------------------------------------

    /**
     * Rend les diagnostics courants du document : erreurs de syntaxe
     * (`kt.syntax` — plage et message du parseur), imports inutilisés
     * (`kt.unusedImport` — joker et directives en édition JAMAIS signalés),
     * imports conflictuels (`kt.conflictingImport` — signalés sur le plus
     * tardif, information liée sur la première directive, KP15) et — depuis
     * l'étage 2 — la passe SÉMANTIQUE (`kt.unresolved` par preuve d'absence
     * avec la garde par déclaration, `kt.missingReturn` — fiches 017/022).
     *
     * La passe sémantique consulte l'UNIVERS des preuves HORS verrou
     * d'écriture : elle REJOINT la passe de scan en vol (jamais de scan sur
     * le fil appelant — fiche 041) et consulte le guichet d'index À CHAQUE
     * requête (fiche 042) ; le régime dégradé (classpath non posé ou passe
     * non publiée) ne prouve RIEN (sous-lecture honnête).
     *
     * @param uri l'identifiant du document ;
     * @return les diagnostics, en ordre du document ; liste VIDE pour un
     * document inconnu, fermé ou sain — jamais `null`, jamais d'exception.
     */
    override fun diagnostics(uri: String): List<DiagnosticKotlin> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        // L'univers des preuves se consulte HORS verrou de lecture : la
        // jointure de la passe de scan peut ATTENDRE (fiche 041) et le
        // guichet d'index lit l'état publié du moteur — aucune de ces
        // lectures ne mutile le document, le verrou n'a rien à garder.
        val syntaxAndImports = lock.read { DiagnosticsImports.compute(document) }
        val guichet = indexSiPret()
        val semantic = DiagnosticsSemantic.compute(
            document = document,
            uri = uri,
            contributionsScan = contributionsAuConsult(uri),
            stateScan = stateScanAuConsult(),
            index = guichet?.view,
            viewJvm = guichet?.viewJvm,
        )
        // V-G (ADR 0130 G6) : les diagnostics BORNÉS du catalogue de
        // versions (clé `libs.…` inconnue — preuve par parse du disque) —
        // seulement pour un document `.kts` (le catalogue est l'affaire
        // des scripts Gradle).
        val catalog = if (uri.endsWith(".kts")) {
            directoryDocument(uri)?.let { directory ->
                AccesCatalog.diagnostics(document.tree, directory, -1)
            }.orEmpty()
        } else {
            emptyList()
        }
        return syntaxAndImports + semantic + catalog
    }

    /** Le répertoire du document (URI file:) — `null` sinon (document virtuel). */
    private fun directoryDocument(uri: String): java.nio.file.Path? {
        if (!uri.startsWith("file:")) return null
        return try {
            java.nio.file.Path.of(java.net.URI(uri)).parent
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Rend les propositions de complétion au point demandé (étage 3 —
     * ADR 0113 : le pipeline complet — classification du caret, régimes de
     * collecte, arrangement honnête ; le germe membre vague 2a reste couvert
     * par le régime MEMBRE).
     *
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret dans le texte du document ;
     * @return les propositions ARRANGÉES (≤ plafond d'affichage) ; liste
     * VIDE pour un document inconnu/fermé ou une position sans contexte —
     * jamais `null`, jamais d'exception.
     */
    override fun completion(uri: String, move: Int): List<ProposalKotlin> {
        return completionArrangee(uri, move).proposals
    }

    /**
     * Rend la réponse ARRANGÉE de complétion au point demandé (étage 3 —
     * ADR 0113 : le genre du contexte et le TOTAL RÉEL de l'espace de
     * candidats voyagent avec la liste plafonnée — le plafond ne ment
     * jamais).
     *
     * @param uri l'identifiant du document ;
     * @param deplacement l'offset du caret dans le texte du document ;
     * @return la réponse arrangée ; propositions VIDE et genre INCONNU pour
     * un document inconnu/fermé — jamais `null`, jamais d'exception.
     */
    override fun completionArrangee(uri: String, move: Int): ResponseCompletionKotlin {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return ResponseCompletionKotlin(KindContextKotlin.UNKNOWN, emptyList(), 0)
        val guichet = indexSiPret()
        return CompletionPipeline.offer(
            document = document,
            uri = uri,
            move = move,
            contributionsScan = contributionsAuConsult(uri),
            stateScan = stateScanAuConsult(),
            index = guichet?.view,
            viewJvm = guichet?.viewJvm,
            arrangement = arrangementCompletion,
        )
    }

    /**
     * Rend les FQCN candidats à l'IMPORT pour le nom sous le point (fiche
     * 046 — vague 2b) : les classes des ENTRÉES du classpath portant
     * EXACTEMENT ce nom simple, MOINS celles déjà résolues (import exact de
     * même nom effectif, ou joker couvrant le package). Document inconnu,
     * position sans identifiant, guichet muet : liste vide honnête.
     */
    override fun importsCandidates(uri: String, move: Int): List<String> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret() ?: return emptyList()

        // L'IDENTIFIANT sous le point : la plus profonde référence couvrant
        // la position (nom de type ou d'expression).
        val identifiant = referenceCouvrante(document.tree.node, move) ?: return emptyList()
        val name = identifiant.textCanonique
        if (name.isEmpty() || name.contains('.')) return emptyList()

        // Déjà résolu par un import EXACT (même nom effectif) : rien à
        // proposer ; les candidats couverts par un JOKER sont écartés.
        val imports = document.tree.imports()
        if (imports.any { nameEffectifImport(it) == name }) return emptyList()
        val jokers = imports.filter { it.isJoker() }.mapNotNull { it.nameQualifie() }.toSet()

        // Déjà résolu par la RÉSOLUTION elle-même (vague 2c — fiche 044 :
        // un membre HÉRITÉ ne propose AUCUN import — même prédicat que le
        // diagnostic ADR 0216, sinon l'ampoule proposerai un import absurde
        // pour un appel déjà résolu).
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm)
        if (univers != null) {
            val region = regionContenantDocument(document.tree.node, move)
            val link = jo.codeide.lsp.kotlin.resolve.MarcheTypee.Link(
                tree = document.tree, univers = univers, region = region,
            )
            val stack = jo.codeide.lsp.kotlin.resolve.Couches.aPosition(document.tree, univers, link, move)
            val declares = namesDeclaresOfDocument(document)
            if (univers.resolveNameNu(name, declares, link, stack) != jo.codeide.lsp.kotlin.resolve.UniversPreuves.Verdict.SIGNALABLE &&
                univers.resolveNameType(name, stack) != jo.codeide.lsp.kotlin.resolve.UniversPreuves.Verdict.SIGNALABLE
            ) {
                return emptyList()
            }
        }

        return guichet.viewJvm.fqcnPerNameSimple(name)
            .filterNot { fqcn ->
                val pkg = fqcn.substringBeforeLast('.', "")
                pkg in jokers
            }
    }

    /** La plus profonde déclaration FUN/PROPERTY couvrant la position (ou `null`). */
    private fun regionContenantDocument(
        root: jo.codeide.lsp.kotlin.parse.NodeTree,
        move: Int,
    ): jo.codeide.lsp.kotlin.parse.NodeTree? {
        var found: jo.codeide.lsp.kotlin.parse.NodeTree? = null
        fun walk(node: jo.codeide.lsp.kotlin.parse.NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == org.jetbrains.kotlin.kmp.parser.KtNodeTypes.FUN ||
                node.kind == org.jetbrains.kotlin.kmp.parser.KtNodeTypes.PROPERTY
            ) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** Les noms DÉCLARÉS du document (la garde documentaire, fiche 017). */
    private fun namesDeclaresOfDocument(document: DocumentOpened): Set<String> {
        val names = mutableSetOf<String>()
        fun collect(node: jo.codeide.lsp.kotlin.parse.NodeTree, inPrimaire: Boolean) {
            val parameterNuOfPrimaire = inPrimaire &&
                node.kind == org.jetbrains.kotlin.kmp.parser.KtNodeTypes.VALUE_PARAMETER &&
                node.tokensPropres.none {
                    it.kind == org.jetbrains.kotlin.kmp.lexer.KtTokens.VAL_KEYWORD ||
                        it.kind == org.jetbrains.kotlin.kmp.lexer.KtTokens.VAR_KEYWORD
                }
            if (node.kind in jo.codeide.lsp.kotlin.resolve.UniversPreuves.KINDS_DECLARATION && !parameterNuOfPrimaire) {
                node.tokensPropres
                    .firstOrNull { it.kind == org.jetbrains.kotlin.kmp.lexer.KtTokens.IDENTIFIER }?.text
                    ?.let { names.add(it) }
            }
            for (child in node.children) {
                collect(child, inPrimaire || child.kind == org.jetbrains.kotlin.kmp.parser.KtNodeTypes.PRIMARY_CONSTRUCTOR)
            }
        }
        collect(document.tree.node, inPrimaire = false)
        return names
    }

    /** La plus profonde REFERENCE_EXPRESSION couvrant la position (ou `null`). */
    private fun referenceCouvrante(
        root: jo.codeide.lsp.kotlin.parse.NodeTree,
        move: Int,
    ): jo.codeide.lsp.kotlin.parse.NodeTree? {
        var found: jo.codeide.lsp.kotlin.parse.NodeTree? = null
        fun walk(node: jo.codeide.lsp.kotlin.parse.NodeTree) {
            if (move < node.start || move > node.end) return
            if (node.kind == org.jetbrains.kotlin.kmp.parser.KtNodeTypes.REFERENCE_EXPRESSION) {
                found = node
            }
            node.children.forEach(::walk)
        }
        walk(root)
        return found
    }

    /** Le nom EFFECTIF d'un import (alias, sinon dernier segment). */
    private fun nameEffectifImport(directive: KtDirectiveImport): String? {
        directive.alias()?.let { return it }
        val path = directive.nameQualifie() ?: return null
        return path.substringAfterLast('.').ifEmpty { null }
    }

    /**
     * Rend les plages pliables du document (classe, fonctions, imports,
     * KDoc — fiche 049). Document inconnu, fermé ou vide : liste vide.
     */
    override fun rangesPliables(uri: String): List<RangePliableKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            PlisDocumentKotlin.since(document.tree.node)
        }
    }

    /**
     * V-I1 — les PLAGES LIÉES (linkedEditingRange) : la paire de
     * délimiteurs appariés couvrant le point (document inconnu/fermé =
     * `null` honnête).
     */
    override fun rangesLiees(uri: String, move: Int): RangesLieesKotlin? {
        return lock.read {
            if (closed) return@read null
            val document = documents[uri] ?: return@read null
            CapabilitiesTree.rangesLiees(document.tree, move)
        }
    }

    /**
     * V-I1 — les COULEURS littérales (documentColor) : les hexadécimaux
     * Android 6/8 chiffres du document (document inconnu/fermé = vide).
     */
    override fun couleursDocument(uri: String): List<CouleurDocumentKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            CapabilitiesTree.couleurs(document.tree)
        }
    }

    /**
     * V-I1 — la RÉ-INDENTATION après frappe (onTypeFormatting) : le blanc
     * de tête de la ligne concernée, miroir borné du formateur.
     */
    override fun formattingFrappé(
        uri: String,
        move: Int,
        caractere: Char,
        tailleIndentation: Int,
    ): List<EditTextKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            CapabilitiesTree.formattingFrappé(document.text, move, caractere, tailleIndentation)
        }
    }

    /**
     * V-I2 — les JETONS SÉMANTIQUES (semanticTokens/full, borné KH1) : la
     * coloration de l'arbre + la résolution bornée (document inconnu,
     * fermé ou guichet muet = vide — la coloration exige l'univers).
     */
    override fun tokensSemantic(uri: String): List<jo.codeide.lsp.kotlin.api.TokenSemanticKotlin> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret() ?: return emptyList()
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            ColoringSemantic.tokens(document.tree, univers)
        }
    }

    /**
     * V-I2 — la PRÉPARATION de hiérarchie de TYPES : la déclaration du
     * type projet sous le point (sans preuve : `null`, D3).
     */
    override fun prepareHierarchyTypes(
        uri: String,
        move: Int,
    ): jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi? {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return null
        val guichet = indexSiPret() ?: return null
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return null
        return lock.read {
            if (closed) return@read null
            val item = HierarchiesAndLens.prepareType(document.tree, univers, uri, move)
            item?.let {
                jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi(it.name, uri, it.range, it.kind)
            }
        }
    }

    /**
     * V-I2 — les SUPERTYPES de l'item (la clause ÉCRITE résolue ; les
     * maillons classpath rendent une item au FQCN sans uri).
     */
    override fun supertypesHierarchy(
        uri: String,
        item: jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi,
    ): List<jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret() ?: return emptyList()
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            val internal = ItemHierarchyKotlin(item.name, item.uri, item.range, item.kind)
            HierarchiesAndLens.supertypes(document.tree, univers, internal).map {
                jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi(it.name, it.uri, it.range, it.kind)
            }
        }
    }

    /**
     * V-I2 — les SOUS-TYPES de l'item (les types du modèle dont la clause
     * ÉCRITE résout vers l'item — preuve par FQCN).
     */
    override fun subTypesHierarchy(
        uri: String,
        item: jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi,
    ): List<jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret() ?: return emptyList()
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            val internal = ItemHierarchyKotlin(item.name, item.uri, item.range, item.kind)
            HierarchiesAndLens.subTypes(document.tree, univers, internal).map {
                jo.codeide.lsp.kotlin.api.ItemHierarchyKotlinApi(it.name, it.uri, it.range, it.kind)
            }
        }
    }

    /**
     * V-I2 — la PRÉPARATION de hiérarchie d'APPELS : la déclaration de
     * l'appelable de premier niveau sous le point.
     */
    override fun prepareHierarchyCalls(
        uri: String,
        move: Int,
    ): jo.codeide.lsp.kotlin.api.ItemCallKotlinApi? {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return null
        val guichet = indexSiPret() ?: return null
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return null
        return lock.read {
            if (closed) return@read null
            val item = HierarchiesAndLens.prepareCall(document.tree, univers, uri, move)
            item?.let {
                jo.codeide.lsp.kotlin.api.ItemCallKotlinApi(it.name, uri, it.range, it.detail)
            }
        }
    }

    /**
     * V-I2 — les APPELS ENTRANTS de l'item (les appelants du projet dont
     * le corps appelle le nom NU).
     */
    override fun callsIncoming(
        uri: String,
        item: jo.codeide.lsp.kotlin.api.ItemCallKotlinApi,
    ): List<jo.codeide.lsp.kotlin.api.AreteCallKotlinApi> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret() ?: return emptyList()
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            val internal = ItemCallKotlin(item.name, item.uri, item.range, item.detail)
            HierarchiesAndLens.callsIncoming(document.tree, univers, internal).map { arete ->
                jo.codeide.lsp.kotlin.api.AreteCallKotlinApi(
                    jo.codeide.lsp.kotlin.api.ItemCallKotlinApi(
                        arete.item.name, arete.item.uri, arete.item.range, arete.item.detail,
                    ),
                    arete.rangesCall,
                )
            }
        }
    }

    /**
     * V-I2 — les APPELS SORTANTS de l'item (les appelables du projet
     * appelés NU dans le corps de la déclaration).
     */
    override fun callsOutgoing(
        uri: String,
        item: jo.codeide.lsp.kotlin.api.ItemCallKotlinApi,
    ): List<jo.codeide.lsp.kotlin.api.AreteCallKotlinApi> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret() ?: return emptyList()
        val univers = buildUnivers(document, uri, guichet.view, guichet.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            val internal = ItemCallKotlin(item.name, item.uri, item.range, item.detail)
            HierarchiesAndLens.callsOutgoing(document.tree, univers, internal).map { arete ->
                jo.codeide.lsp.kotlin.api.AreteCallKotlinApi(
                    jo.codeide.lsp.kotlin.api.ItemCallKotlinApi(
                        arete.item.name, arete.item.uri, arete.item.range, arete.item.detail,
                    ),
                    arete.rangesCall,
                )
            }
        }
    }

    /**
     * V-I2 — les LENTILLES du document (codeLens paresseux, périmètre
     * BORNÉ : chaque déclaration top-level porte son compte d'usages
     * documentaire).
     */
    override fun lenses(uri: String): List<jo.codeide.lsp.kotlin.api.LensDocumentKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            HierarchiesAndLens.lenses(document.tree, uri).map { (range, name, usages) ->
                jo.codeide.lsp.kotlin.api.LensDocumentKotlin(range, name, usages)
            }
        }
    }

    /**
     * Rend les éditions de ré-indentation du document entier (étage 5
     * vague 5a — fiche 019 : le formateur borné repris R6, ré-indentation
     * canonique seule ; le refus sur arbre en erreur et les intouchables
     * vivent dans le moteur).
     */
    override fun formatting(uri: String, tailleIndentation: Int): List<EditTextKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            FormatterKotlin.editer(document.tree, tailleIndentation)
        }
    }

    /**
     * Rend les éditions de ré-indentation restreintes à la PLAGE (fiche
     * 019, `rangeFormatting` L2) : seules les lignes qui intersectent la
     * plage bougent.
     */
    override fun formattingRange(
        uri: String,
        startRange: Int,
        endRange: Int,
        tailleIndentation: Int,
    ): List<EditTextKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            FormatterKotlin.editer(document.tree, tailleIndentation, startRange, endRange)
        }
    }

    /**
     * Rend le survol (S2) au point demandé — chaîne conservatrice : document
     * courant, autres documents ouverts, scan des racines (fiche 049) ;
     * vague 2c (fiche 040) : à défaut, la résolution des membres HÉRITÉS de
     * bibliothèque (vue JVM — `val layoutInflater: LayoutInflater` avec
     * propriétaire). L'univers se construit HORS verrou de lecture (miroir
     * de la passe de diagnostics).
     */
    override fun hover(uri: String, move: Int): HoverKotlin? {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return null
        val others = lock.read {
            if (closed) return@read emptyList()
            documents.entries.filter { it.key != uri }.map { it.key to it.value }
        }
        val guichet = indexSiPret()
        val univers = buildUnivers(document, uri, guichet?.view, guichet?.viewJvm)
        return lock.read {
            if (closed) return@read null
            HoverDocuments.hover(document, others, scanPublished, move, univers)
        }
    }

    override fun documentationSymbol(uri: String, name: String): String? {
        // CHANTIER K — resolve différé : la KDoc de la déclaration
        // TOP-LEVEL du document portant ce nom (la complétion marque
        // l'item ; le client résout À LA DEMANDE — jamais de charge
        // inutile aux items non consultés).
        return lock.read {
            if (closed) return@read null
            val document = documents[uri] ?: return@read null
            val declaration = document.tree.declarations()
                .firstOrNull { it.name() == name } ?: return@read null
            jo.codeide.lsp.kotlin.documentation.DocumentationKotlin
                .kdocOf(declaration, document.tree.node.comments)
        }
    }

    /**
     * Construit l'univers des preuves d'un document (vague 2c — survol et
     * quick-fix d'import consultent la même matière que la passe de
     * diagnostics : modèle du document + contributions, index, vue JVM).
     */
    private fun buildUnivers(
        document: DocumentOpened,
        uri: String,
        index: jo.codeide.lsp.kotlin.index.ViewCallables?,
        viewJvm: jo.codeide.lsp.kotlin.resolve.ViewJvmMembers?,
    ): jo.codeide.lsp.kotlin.resolve.UniversPreuves? {
        if (index == null) return null
        val batisseur = jo.codeide.lsp.kotlin.resolve.ModelProject.Batisseur()
        batisseur.add(jo.codeide.lsp.kotlin.resolve.ModelProject.contributionKotlin(document.tree, uri = ""))
        contributionsAuConsult(uri).forEach(batisseur::add)
        return jo.codeide.lsp.kotlin.resolve.UniversPreuves(
            tree = document.tree,
            pkg = document.tree.directivePackage()?.nameQualifie().orEmpty(),
            model = batisseur.figer(),
            index = index,
            stateScan = stateScanAuConsult(),
            script = uri.endsWith(".kts"),
            viewJvm = viewJvm,
        )
    }

    // ------------------------------------------------------------------
    // Classpath et scan (fiches 042/049).
    // ------------------------------------------------------------------

    /**
     * Pose le classpath : BRANCHEMENT si un moteur nourricier est câblé
     * (aucune re-lecture — les requêtes consultent l'état publié), nourrissage
     * ICI synchrone sinon (usage direct — le décodage des jars vit HORS
     * verrou, ADR 0212 : jamais d'I/O sous le verrou de session). Les racines
     * sont posées au scanneur paresseux — l'amorce WARM y part à la
     * définition (fiche 041) mais la session n'en SERT rien avant
     * [rafraichirSources] : le scan précédent reste abandonné (moins riche
     * mais jamais faux).
     */
    override fun definirClasspath(classpath: ClasspathKotlin) {
        val nourrirLocalement: Boolean? =
            lock.write {
                if (closed) return
                classpathPose = classpath
                viewLocale = null
                scanPublished = null
                scanneur.definirRoots(classpath.rootsSources)
                if (engine == null || !engine.feedingPerEngine) true else null
            }
        if (nourrirLocalement != true) return
        // Nourrissage SYNCHRONE local (usage direct) — HORS verrou : le
        // décodage des entrées peut durer des secondes, il ne tient jamais
        // le verrou d'écriture (miroir de rafraichirSources / ADR 0212).
        indexLocal.definir(classpath.entries, classpath.directoryIndex?.let(::File))
        lock.write {
            if (!closed && classpathPose === classpath && indexLocal.covers(classpath.entries)) {
                viewLocale = SnapshotClasspath(classpath, indexLocal)
            }
        }
    }

    /**
     * Re-scanne les racines sources (L1) : rafraîchit la passe du scanneur
     * paresseux (delta-only — cache mtime, fiche 041), ATTEND son
     * aboutissement HORS verrou (jamais de scan sous verrou — ADR 0212), puis
     * publie le snapshot immuable : une déclaration externe devient
     * résolvable pour le survol à partir de la requête suivante. Une session
     * fermée l'ignore silencieusement ; une publication dont les racines
     * auraient changé entre-temps n'est pas servie (jamais faux).
     */
    override fun refreshSources() {
        val roots = lock.read {
            if (closed) return
            classpathPose?.rootsSources ?: return
        }
        scanneur.refresh()
        scanneur.attendrePassageCurrent()
        val fresh = scanneur.snapshotCurrent()
        // V-E2 — le scan DÉDIÉ des racines GÉNÉRÉES (ADR 0127 : levée de
        // H2, miroir Java 0021 R1) : les déclarations générées lues du
        // disque post-build (KSP/KAPT : Room, Hilt, Safe Args) entrent
        // au modèle de preuves — HORS verrou (la lecture du disque ne
        // tient jamais le verrou, miroir ADR 0212).
        val generated = scanGenerated.repasser(roots)
        lock.write {
            if (!closed && classpathPose?.rootsSources == roots) {
                scanPublished = fresh
                generatedPubliees = generated
            }
        }
    }

    // ------------------------------------------------------------------
    // Navigation (étage 2 vague 2e — fiches 031/025).
    // ------------------------------------------------------------------

    /**
     * Rend les CORRECTIFS DE TEXTE du document (fiche 016) : le moteur
     * re-prouve le document courant — les familles « accès non sûr » et
     * « conversion de littéral » dérivent leurs correctifs des MÊMES
     * prédicats que la passe typée (alignement par construction).
     */
    override fun quickfixesText(uri: String): List<jo.codeide.lsp.kotlin.api.QuickfixTextKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        val guichet = indexSiPret()
        val univers = buildUnivers(document, uri, guichet?.view, guichet?.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            QuickfixesText.compute(document, uri, univers)
        }
    }

    /**
     * Rend le correctif « IMPLÉMENTER LES MEMBRES MANQUANTS » de la
     * déclaration sous le point (fiche 020, chantier P1-C ADR 0229).
     */
    override fun membersManquants(uri: String, move: Int): List<jo.codeide.lsp.kotlin.api.QuickfixTextKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        val guichet = indexSiPret()
        val univers = buildUnivers(document, uri, guichet?.view, guichet?.viewJvm) ?: return emptyList()
        return lock.read {
            if (closed) return@read emptyList()
            MembersManquants.compute(document, univers, move)
        }
    }

    /**
     * Rend les emplacements de DÉFINITION du nom sous le point (fiche 031 :
     * go-to-definition de l'usage commonMain vers l'`expect` KMP) — la
     * chaîne conservatrice du survol : document courant (site désigné puis
     * même nom), autres documents ouverts, scan des racines (URI de fichier
     * + plage du nom).
     */
    override fun definition(uri: String, move: Int): List<jo.codeide.lsp.kotlin.api.LocationKotlin> {
        // V-G (ADR 0130 G5) : la navigation kts → TOML d'un accès
        // `libs.…` (l'entrée du catalogue, ou l'entrée [versions]
        // référencée) — AVANT la navigation standard (l'accès catalogue
        // est une convention Gradle, pas une expression Kotlin).
        if (uri.endsWith(".kts")) {
            val toCatalog = lock.read {
                if (closed) return@read null
                val document = documents[uri] ?: return@read null
                directoryDocument(uri)?.let { directory ->
                    AccesCatalog.definitionCatalog(document.tree, directory, null, move)
                }
            }
            if (toCatalog != null) return listOf(toCatalog)
        }
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            val others = documents.entries.filter { it.key != uri }.map { it.key to it.value }
            // Les types EXTERNES du modèle (vague 2f — fiche 047 : le java
            // du scan, le fichier de layout d'un binding synthétique) —
            // l'URI portée par la contribution, jamais re-parsée.
            val external = contributionsAuConsult(uri).flatMap { contribution ->
                contribution.types.map { it.nameSimple to (it.uri ?: contribution.uri) }
            }
            // L'univers des preuves pour la résolution CLASSPATH (miroir
            // signature/survol) : la définition d'un appelable IMPORTÉ
            // (`padding`, `Text`) ouvre le jar porteur, jamais le silence.
            val guichet = indexSiPret()
            val univers = universOfPreuves(document, uri, guichet?.view, guichet?.viewJvm)
            NavigationDocuments.definition(document, uri, others, scanPublished, move, external, univers)
        }
    }

    /**
     * Rend les SYMBOLES du document (fiche 025 : le plan d'un fichier
     * Compose-like) : chaque déclaration nommée avec son genre neutre et
     * ses plages, PLATE en ordre du document.
     */
    override fun symbols(uri: String): List<jo.codeide.lsp.kotlin.api.SymbolDocumentKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            NavigationDocuments.symbols(document)
        }
    }

    /**
     * Rend les RÉFÉRENCES du nom sous le point (fiche 025 : références
     * d'une fonction projet) : le site de déclaration puis chaque référence
     * du même nom dans le document, en ordre du document.
     */
    override fun occurrences(uri: String, move: Int): List<LocationKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            NavigationDocuments.occurrences(document, uri, move)
        }
    }

    // ------------------------------------------------------------------
    // Occurrences prouvées (étage 4 vague 4a — fiche 048).
    // ------------------------------------------------------------------

    /**
     * Le MONTAGE des occurrences prouvées (étage 4 — fiche 048) : les
     * documents OUVERTS (arbres vifs, l'ordre d'ouverture), les fichiers
     * Kotlin du scan NON OUVERTS (re-parsés paresseusement à la demande),
     * les contributions au modèle (ouvertes vives PRIMANT leurs doublons
     * scannés) et le guichet de classpath. Assemblé HORS verrou : la
     * lecture des fichiers fermés et leur parse ne tiennent JAMAIS le
     * verrou de session (ADR 0212) — les instantanés sont immuables.
     */
    private fun assemblyOccurrences(): OccurrencesProuvees.Assembly {
        val opened = lock.read {
            if (closed) return@read emptyList()
            documents.entries.map { it.key to it.value }
        }
        val contributions = contributionsAuConsult("")
        val guichet = indexSiPret()
        val urisScan = scanneur.snapshotAuConsult()?.contributions
            ?.map { it.uri }
            ?.filter { it.endsWith(".kt") || it.endsWith(".kts") }
            ?.distinct()
            .orEmpty()
        return OccurrencesProuvees.Assembly(
            documents = opened.toMap(),
            orderDocuments = opened.map { it.first },
            urisScan = urisScan,
            contributions = contributions,
            index = guichet?.view,
            viewJvm = guichet?.viewJvm,
            stateScan = stateScanAuConsult(),
        )
    }

    /**
     * Rend les RÉFÉRENCES PROUVÉES du symbole sous le point (étage 4 —
     * fiche 048 : le contrat S2 multi-fichiers par la preuve de liaison —
     * import exact, même paquet sans homonyme, même fichier déclarant,
     * typage du récepteur ; repli mot-clé ADR 0218).
     */
    override fun references(
        uri: String,
        move: Int,
        includeDeclaration: Boolean,
    ): List<LocationKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        return OccurrencesProuvees.references(
            document = document,
            uri = uri,
            move = move,
            includeDeclaration = includeDeclaration,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend les SURLIGNAGES de document au point (étage 4 — fiche 048 :
     * documentHighlight — déclaration ECRITURE, usages LECTURE, ombrage
     * exclu, en ordre du document).
     */
    override fun highlightsDocument(uri: String, move: Int): List<HighlightingDocumentKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        return OccurrencesProuvees.highlights(
            document = document,
            uri = uri,
            move = move,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend la PLAGE RENOMMABLE sous le point (étage 4 — fiche 048 :
     * prepareRename — placeholder exact, `null` hors identifiant, jamais
     * deviné).
     */
    override fun rangeRenamable(uri: String, move: Int): RangeRenamableKotlin? {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return null
        return OccurrencesProuvees.rangeRenamable(
            document = document,
            move = move,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend les occurrences à ÉDITER du RENOMMAGE BORNÉ (étage 4 —
     * fiche 048 : déclaration + usages + segments d'import, multi-fichiers —
     * liste VIDE sans cible prouvée, l'hôte en fait une erreur typée).
     */
    override fun rename(uri: String, move: Int): List<LocationKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        return OccurrencesProuvees.rename(
            document = document,
            uri = uri,
            move = move,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend les DÉFINITIONS DE TYPE du symbole sous le point (étage 4 —
     * fiche 053 : typeDefinition L2 — la preuve projet par les imports du
     * fichier du curseur).
     */
    override fun typeDefinition(uri: String, move: Int): List<LocationKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        return NavigationTypes.typeDefinition(
            document = document,
            uri = uri,
            move = move,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend les IMPLÉMENTATIONS du type sous le point (étage 4 —
     * fiche 053 : les héritiers PROUVÉS par FQCN — le supertype écrit de
     * chaque héritier résout par les imports de SON fichier, jamais par
     * homonymie de nom simple).
     */
    override fun implementations(uri: String, move: Int): List<LocationKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        return NavigationTypes.implementations(
            document = document,
            uri = uri,
            move = move,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend les CIBLES du GO-TO SUPER du symbole sous le point (étage 4 —
     * fiche 052 : ADR 0210 — les DEUX chemins du picker, membre puis type
     * en contexte, chaque supertype prouvé PAR FQCN).
     */
    override fun superDefinition(uri: String, move: Int): List<jo.codeide.lsp.kotlin.api.TargetSuperKotlin> {
        val document = lock.read {
            if (closed) return@read null
            documents[uri]
        } ?: return emptyList()
        return NavigationSuper.superDefinition(
            document = document,
            uri = uri,
            move = move,
            assembly = assemblyOccurrences(),
        )
    }

    /**
     * Rend les previews Compose du document (étage 5 vague 5c — fiche 050 :
     * la reprise R3 `PreviewsDocumentKotlin` conduit TOUTE la marche ; la
     * session lui fournit le document, le MODÈLE du projet (document +
     * contributions du scan) et le PORT vers les autres fichiers —
     * documents ouverts d'abord, disque re-parsé ensuite, TOUJOURS hors
     * verrou pour la lecture disque, ADR 0212).
     */
    override fun previews(uri: String): List<PreviewKotlin> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val pkg = document.tree.directivePackage()?.nameQualifie()

        // Le modèle et les appelables du projet : le document (uri RÉELLE —
        // le port y retrouve l'arbre vif) puis les contributions du scan
        // (les autres documents ouverts et les fichiers fermés).
        val contributionCurrent = ModelProject.contributionKotlin(document.tree, uri)
        val contributions = contributionsAuConsult(uri)
        val batisseur = ModelProject.Batisseur()
        batisseur.add(contributionCurrent)
        contributions.forEach(batisseur::add)
        val declarationsProject =
            contributionCurrent.callables + contributions.flatMap { it.callables }

        val port = object : PreviewsDocumentKotlin.Port {
            override fun fileOf(uriTarget: String): Pair<KtFile, CharSequence>? {
                // Le document OUVERT d'abord (l'arbre vif prime le disque).
                val opened =
                    lock.read {
                        if (closed) return@read null
                        documents[uriTarget]
                    }
                if (opened != null) return Pair(opened.tree, opened.text)
                // Le DISQUE ensuite : lecture et parse HORS verrou (ADR 0212
                // — jamais d'I/O sous le verrou de session).
                return try {
                    val file = File(java.net.URI(uriTarget))
                    if (!file.isFile) return null
                    val text = String(Files.readAllBytes(file.toPath()), Charsets.UTF_8)
                    Pair(parseur.tree(text, uriTarget.endsWith(".kts")), text)
                } catch (_: Exception) {
                    null
                }
            }

            override fun contextNameOf(file: KtFile): PreviewsDocumentKotlin.ContextName =
                PreviewsDocumentKotlin.ContextName(
                    pkg = file.directivePackage()?.nameQualifie().orEmpty(),
                    imports = file.imports(),
                )
        }
        val context =
            PreviewsDocumentKotlin.Context(
                uri = uri,
                text = document.text,
                contextName = port.contextNameOf(document.tree),
                model = batisseur.figer(),
                declarationsProject = declarationsProject,
                port = port,
            )
        return PreviewsDocumentKotlin.collect(context, document.tree.node, pkg)
    }

    /**
     * Rend les plans d'action déclaratifs au point demandé (étage 5 vague
     * 5d — ADR 0115 : [ActionsDeclarees] assemble les plans des preuves
     * COURANTES — import, membres manquants, correctifs au caret ; la
     * session fournit le point d'insertion d'une nouvelle directive
     * d'import, calculé sous verrou de lecture).
     */
    override fun actions(uri: String, move: Int): List<PlanActionKotlin> {
        // Le point d'insertion d'une NOUVELLE directive d'import : sous
        // verrou de lecture (calcul pur sur l'arbre immuable) — après la
        // DERNIÈRE directive existante, sinon après le package, sinon en
        // tête du document.
        val ancrage: Triple<RangeText, String, String>? =
            lock.read {
                if (closed) return@read null
                val document = documents[uri] ?: return@read null
                val imports = document.tree.imports()
                if (imports.isNotEmpty()) {
                    val bound = imports.last().node.end
                    return@read Triple(RangeText(bound, bound), "\n", "")
                }
                val packageDirective = document.tree.directivePackage()
                if (packageDirective != null && packageDirective.node.end > 0) {
                    val bound = packageDirective.node.end
                    return@read Triple(RangeText(bound, bound), "\n\n", "")
                }
                return@read Triple(RangeText(0, 0), "", "\n")
            }
        if (ancrage == null) return emptyList()

        // Les PREUVES : chaque entrée du contrat gère SON verrou et ses
        // consultations HORS verrou (index, scan en vol — ADR 0212 :
        // jamais de scan sous le verrou de session) ; les plans
        // assemblés re-prouvent le document à la requête.
        val (insertion, prefix, suffix) = ancrage
        val fast = ActionsDeclarees.compute(
            uri = uri,
            move = move,
            importsCandidates = importsCandidates(uri, move),
            membersManquants = membersManquants(uri, move),
            quickfixes = quickfixesText(uri),
            insertionImport = insertion,
            prefixImport = prefix,
            suffixImport = suffix,
        )
        // Chantier G — le quickfix @Suppress : le diagnostic couvrant
        // le caret devient une SUPPRESSION sur la déclaration englobante
        // (parité IntelliJ « Suppress… »). Les diagnostics vivent HORS
        // verrou (consultations d'index) ; l'arbre est relu sous verrou
        // de lecture APRÈS la passe.
        val suppressions: PlanActionKotlin? =
            diagnostics(uri).takeIf { it.isNotEmpty() }?.let { diags ->
                lock.read {
                    if (closed) return@read null
                    documents[uri]?.let { document ->
                        ActionsSource.removeDiagnostic(document.tree, uri, move, diags)
                    }
                }
            }
        // V-F — les actions de SOURCE et REFACTORING (KC-10/KC-11, ADR
        // 0131) : l'organisation des imports (le plan n'existe que si le
        // bloc CHANGE — idempotence I1) et l'extraction de variable
        // bornée (l'expression du caret, intra-fonction Q5). Calcul PUR
        // sous verrou de lecture.
        val sourceAndRefactorings =
            lock.read {
                if (closed) return@read emptyList()
                val document = documents[uri] ?: return@read emptyList()
                listOfNotNull(
                    ActionsSource.organizeImports(document.tree, uri, move),
                    ActionsSource.extractVariable(document.tree, uri, move),
                    ActionsSource.extractFunction(document.tree, uri, move),
                    ActionsSource.changerMutabilite(document.tree, uri, move),
                    ActionsSource.inlineVariable(document.tree, uri, move),
                )
            }
        return fast + listOfNotNull(suppressions) + sourceAndRefactorings
    }

    /**
     * Les statistiques du DERNIER passage du scanneur (vague 2e — fiche
     * 036 : le fichier au-delà de la borne est COMPTÉ — total réel des
     * fichiers éligibles vus par la marche, `faits < total` signale la
     * troncation). INTERNE : le bilan d'inspection, pas un contrat d'hôte.
     */
    internal fun statsLastPassageScan(): ScanProjectParesseux.StatsPassage =
        scanneur.statsLastPassage()

    // ------------------------------------------------------------------
    // Capacités L2 (étage 6 vague 6b — fiche 015 : indices, symboles
    // d'espace, chaînes de sélection).
    // ------------------------------------------------------------------

    /**
     * Rend les indices en ligne de la plage (fiche 015) : l'univers des
     * preuves se construit HORS verrou (miroir de la passe de survol) —
     * le guichet d'index PEUT être absent (classpath non posé) : le modèle
     * du document et du scan suffit aux preuves locales (littéraux,
     * constructeurs, candidates projet), l'attente des lambdas ne consulte
     * l'index que pour les attentes de bibliothèque.
     */
    override fun indices(uri: String, startRange: Int, endRange: Int): List<IndexKotlin> {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return emptyList()
        val guichet = indexSiPret()
        val univers = universOfPreuves(document, uri, guichet?.view, guichet?.viewJvm)
        return lock.read {
            if (closed) return@read emptyList()
            IndicesDocuments.indices(document, univers, startRange, endRange)
        }
    }

    /**
     * Rend les symboles d'espace de la requête (fiche 015) : les arbres
     * VIVANTS des documents ouverts priment leurs doublons périmés du scan
     * (miroir de [contributionsAuConsult]) — le scan filtré des URI
     * ouvertes complète.
     */
    override fun symbolsSpace(request: String): List<SymbolSpaceKotlin> {
        val documentsLive: List<Pair<String, KtFile>> =
            lock.read {
                if (closed) return@read emptyList()
                documents.entries.map { (uri, document) -> uri to document.tree }
            }
        val urisOuvertes = documentsLive.map { it.first }.toSet()
        val scan = lock.read {
            if (closed) return@read emptyList()
            scanPublished?.contributions?.filter { it.uri !in urisOuvertes }.orEmpty()
        }
        val ofProject = SymbolsSpaceDocuments.symbols(documentsLive, scan, request)
        // CHANTIER J — les classes de la BIBLIOTHÈQUE (le classpath posé)
        // se proposent aussi : Go to Class/Symbol incluant bibliothèques.
        // Bornes : requête NON VIDE (un balayage sans préfixe noierait le
        // dialogue), préfixe (miroir nomsTopParPrefixe), et PAS de doublon
        // avec les symboles du projet (le même nom simple reste UN item).
        if (request.isEmpty()) return ofProject
        val guichet = indexSiPret() ?: return ofProject
        val namesOfProject = ofProject.map { it.name }.toSet()
        // Les CLASSES du classpath (balayage BORNÉ de l'index central des
        // zips — les imbriquées `$` exclues, package/module-info aussi).
        val ofLibrary = guichet.viewJvm.namesClassesPerPrefix(request, 20)
            .mapNotNull { fqcn ->
                val nameSimple = fqcn.substringAfterLast('.')
                if (nameSimple in namesOfProject) return@mapNotNull null
                SymbolSpaceKotlin(
                    name = nameSimple,
                    kind = KindSymbolKotlin.CLASSE,
                    uri = "classpath:$fqcn",
                    rangeName = null,
                    fqcn = fqcn,
                )
            }
        return ofProject + ofLibrary
    }

    /**
     * Rend les chaînes de sélection des positions (fiche 015) : calcul pur
     * sur l'arbre immuable, sous verrou de lecture.
     */
    override fun selections(uri: String, moves: List<Int>): List<ChainSelectionKotlin> {
        return lock.read {
            if (closed) return@read emptyList()
            val document = documents[uri] ?: return@read emptyList()
            SelectionsDocuments.selections(document.tree, moves)
        }
    }

    /**
     * Rend l'aide à la signature au point demandé (fiches 051/018) : la
     * chaîne des appels ancêtres se parcourt du plus profond au plus
     * externe ; les documents ouverts et le scan se consultent HORS verrou
     * (miroir du survol), l'univers tolère un index absent (les candidates
     * PROJET ne consultent pas le classpath).
     */
    override fun signature(uri: String, move: Int): AideSignatureKotlin? {
        val document =
            lock.read {
                if (closed) return@read null
                documents[uri]
            } ?: return null
        val others: List<Pair<String, DocumentOpened>> =
            lock.read {
                if (closed) return@read emptyList()
                documents.entries.filter { it.key != uri }.map { it.key to it.value }
            }
        val scan = lock.read {
            if (closed) return@read null
            scanPublished
        }
        val guichet = indexSiPret()
        val univers = universOfPreuves(document, uri, guichet?.view, guichet?.viewJvm)
        return lock.read {
            if (closed) return@read null
            SignatureDocuments.signature(document, others, scan, move, univers)
        }
    }

    /**
     * Construit l'univers des preuves SANS exiger l'index (étage 6 —
     * variante de [construireUnivers] pour les capacités L2 : les preuves
     * LOCALES (littéraux, constructeurs, candidates projet, attentes des
     * lambdas) ne consultent pas l'index — un classpath absent ne doit pas
     * réduire au silence les indices d'un document sans bibliothèques).
     */
    private fun universOfPreuves(
        document: DocumentOpened,
        uri: String,
        index: jo.codeide.lsp.kotlin.index.ViewCallables?,
        viewJvm: jo.codeide.lsp.kotlin.resolve.ViewJvmMembers?,
    ): jo.codeide.lsp.kotlin.resolve.UniversPreuves {
        val batisseur = ModelProject.Batisseur()
        batisseur.add(ModelProject.contributionKotlin(document.tree, uri = ""))
        contributionsAuConsult(uri).forEach(batisseur::add)
        return jo.codeide.lsp.kotlin.resolve.UniversPreuves(
            tree = document.tree,
            pkg = document.tree.directivePackage()?.nameQualifie().orEmpty(),
            model = batisseur.figer(),
            index = index,
            stateScan = stateScanAuConsult(),
            script = uri.endsWith(".kts"),
            viewJvm = viewJvm,
        )
    }

    // ------------------------------------------------------------------
    // Fermeture (fiche 049 : tout abandonné, no-ops postérieurs).
    // ------------------------------------------------------------------

    /**
     * V-A — réduit l'empreinte mémoire (ADR 0117/0134 : l'observateur
     * `onTrimMemory` branché par l'hôte, SPI neutre). Les caches de lecture
     * paresseuse de la vue JVM se vidangent dès [NiveauMemoireKotlin.FAIBLE]
     * ; les annuaires et les gels de classement dès
     * [NiveauMemoireKotlin.CRITIQUE] — tout se RECONSTRUIT à la demande,
     * la justesse est intacte (documents, époque et index persistants ne
     * partent jamais).
     */
    override fun reduireMemory(level: LevelMemoryKotlin) {
        if (lock.read { closed }) return
        val pressure = level >= LevelMemoryKotlin.CRITICAL
        indexSiPret()?.viewJvm?.clearCaches(withRegistry = pressure)
        if (pressure) {
            arrangementCompletion.reset()
        }
    }

    /**
     * Abandonne TOUT : documents, classpath, vue et scan (le fil dédié du
     * scanneur est interrompu). Les appels postérieurs sont des no-ops
     * silencieux ; la fermeture est idempotente.
     */
    override fun close() {
        lock.write {
            closed = true
            documents.clear()
            classpathPose = null
            viewLocale = null
            scanPublished = null
        }
        scanneur.close()
    }

    // ------------------------------------------------------------------
    // Guichet d'index (fiche 042 — interne).
    // ------------------------------------------------------------------

    /**
     * Les contributions du modèle de symboles au CONSULT (étage 2) : la
     * passe de scan est REJOINTE si elle est en vol (fiche 041 — jamais de
     * scan sur le fil appelant), le document COURANT est exclu de la
     * matière (son arbre frais prime sur son doublon du scan).
     *
     * @param uriExclue l'URI du document consulté ;
     * @return les contributions du scan hors document ; liste vide sans
     * racines posées (projet vide — connaissance complète).
     */
    internal fun contributionsAuConsult(uriExclue: String): List<jo.codeide.lsp.kotlin.resolve.ContributionFile> {
        // V-A — la fraîcheur inter-fichiers par empreinte STAT (GK-038,
        // miroir du schéma Java ADR 0025) : une sonde THROTTLEE compare le
        // disque au scan — un fichier modifié hors éditeur déclenche la
        // passe delta-only ASYNCHRONE (le consult COURANT sert le snapshot
        // publié, honnête ; le suivant rejoint l'état frais).
        sonderFreshnessDisk()
        // Les documents OUVERTS priment leurs doublons du scan (vague 2c —
        // fiche 044 : le frère OUVERT VIVANT, l'arbre frais JAMAIS le disque
        // périmé) : leurs contributions vives d'abord, le scan filtré de
        // leurs URI ensuite (le document COURANT est ajouté séparément par
        // la passe, uri `""`).
        val ouvertes = lock.read {
            if (closed) return@read emptyList()
            documents.entries
                .filter { it.key != uriExclue }
                .map { (uri, document) ->
                    jo.codeide.lsp.kotlin.resolve.ModelProject.contributionKotlin(document.tree, uri)
                }
        }
        val scan = scanneur.snapshotAuConsult()?.contributionsOutside(uriExclue).orEmpty()
        val urisOuvertes = ouvertes.map { it.uri }.toSet()
        val reelles = ouvertes + scan.filter { it.uri !in urisOuvertes }

        // V-E2 — les déclarations GÉNÉRÉES post-build (ADR 0127 :
        // priorité « généré réel > light », miroir Java 0021 R1) : les
        // classes KSP/KAPT lues du disque `build/generated` entrent au
        // modèle de preuves AVANT les synthétiques — leurs FQCN comptent
        // à la COUPURE (une classe générée réelle efface le groupe
        // synthétique homonyme, miroir de la règle R du synthétique).
        val generated = lock.read { if (closed) emptyMap() else generatedPubliees }
            .values
            .map(::contributionGeneree)
            .filter { it.uri != uriExclue }

        // La fusion des groupes SYNTHÉTIQUES AVEC COUPURE (vague 2f —
        // fiche 047 : R, BuildConfig, ViewBinding/DataBinding) : chaque
        // groupe entre au modèle de preuves TANT qu'aucune classe RÉELLE
        // du même FQCN (document ouvert, scan ou GÉNÉRÉE V-E2) ne
        // l'EFFACE — une classe R réelle du scan efface le synthétique
        // homonyme.
        val fqcnsReels = (reelles + generated).flatMap { contribution -> contribution.types.map { it.fqcn } }.toSet()
        val synthetic = engine?.groupesSynthetic().orEmpty()
            .filter { it.fqcn !in fqcnsReels }
            .mapNotNull(::contributionSynthetic)
        return reelles + generated + synthetic
    }

    /**
     * V-E2 — la CONTRIBUTION d'une déclaration GÉNÉRÉE lue du disque
     * post-build : le type entre au modèle de preuves (complétion,
     * navigation, typage) — le paquet est le package ÉCRIT du fichier
     * généré (les conventions KSP le portent).
     */
    private fun contributionGeneree(declaration: DeclarationGeneree): jo.codeide.lsp.kotlin.resolve.ContributionFile {
        val pkg = "" // Le paquet du fichier généré est lu à la re-passe si nécessaire (le nom simple suffit à la résolution bornée).
        return jo.codeide.lsp.kotlin.resolve.ContributionFile(
            uri = declaration.uri,
            pkg = pkg,
            types = listOf(
                jo.codeide.lsp.kotlin.resolve.TypeProject(
                    uri = declaration.uri,
                    fqcn = declaration.name,
                    nameSimple = declaration.name,
                    kind = jo.codeide.lsp.kotlin.resolve.KindTypeProject.CLASSE,
                    supertypesEcrits = declaration.supertypesEcrits,
                    members = declaration.members.map { member ->
                        jo.codeide.lsp.kotlin.resolve.MemberProject(
                            name = member.name,
                            kind = if (member.kind == "fun") {
                                jo.codeide.lsp.kotlin.resolve.KindMemberProject.FUNCTION
                            } else {
                                jo.codeide.lsp.kotlin.resolve.KindMemberProject.PROPERTY
                            },
                            typeResultNomme = member.typeResult,
                            parameters = member.parameters.map { nameParameter ->
                                jo.codeide.lsp.kotlin.resolve.ParameterProject(
                                    name = nameParameter,
                                    typeEcrit = null,
                                    typeFunction = null,
                                    aDefaut = false,
                                    isVararg = false,
                                )
                            },
                            receiverNomme = null,
                            isAbstrait = member.isAbstrait,
                        )
                    },
                    isData = false,
                    entriesEnum = emptyList(),
                ),
            ),
            callables = emptyList(),
            extensions = emptyList(),
        )
    }

    /**
     * V-A — la SONDE de fraîcheur inter-fichiers (GK-038) : au plus une
     * par [INTERVAL_SONDE_STAT_MS] — le stat de chaque fichier du scan
     * coûte des microsecondes, la sonde ne ralentit jamais la frappe. Un
     * disque qui a bougé déclenche la passe delta-only ASYNCHRONE : le
     * consult courant sert l'état publié (honnête), le suivant voit l'état
     * frais (la re-publication est un bloc).
     */
    private var lastProbeStat = 0L

    /** La sonde elle-même (throttle inclus). */
    private fun sonderFreshnessDisk() {
        val now = System.currentTimeMillis()
        if (now - lastProbeStat < INTERVAL_PROBE_STAT_MS) return
        lastProbeStat = now
        if (scanneur.expiredAuStat()) scanneur.refresh()
    }

    /**
     * La CONTRIBUTION au modèle d'un groupe synthétique (vague 2f) : la
     * classe de tête (`R`, `ActivityMainBinding`, `BuildConfig`) avec ses
     * membres, ses sous-objets (`R.layout`) en types IMBRIQUÉS pointés —
     * l'URI synthétique `synthetique://` n'entre jamais en collision avec
     * les documents ouverts (uri `""`) ni les fichiers scannés.
     */
    private fun contributionSynthetic(
        groupe: jo.codeide.lsp.kotlin.synthetics.ClassesSynthetic.GroupeSynthetic,
    ): jo.codeide.lsp.kotlin.resolve.ContributionFile? {
        val head = groupe.declarations.firstOrNull {
            it.kind == jo.codeide.lsp.kotlin.synthetics.KindDeclaration.CLASSE
        } ?: return null
        val pkg = groupe.fqcn.substringBeforeLast('.', "")
        val membersHead = mutableListOf<jo.codeide.lsp.kotlin.resolve.MemberProject>()
        val imbriques = mutableListOf<jo.codeide.lsp.kotlin.resolve.TypeProject>()
        for (declaration in groupe.declarations) {
            when (declaration.kind) {
                jo.codeide.lsp.kotlin.synthetics.KindDeclaration.OBJET -> {
                    if (declaration.container != groupe.fqcn) continue
                    membersHead.add(
                        jo.codeide.lsp.kotlin.resolve.MemberProject(
                            declaration.name,
                            jo.codeide.lsp.kotlin.resolve.KindMemberProject.TYPE_NESTED,
                            null,
                        ),
                    )
                    imbriques.add(
                        jo.codeide.lsp.kotlin.resolve.TypeProject(
                            uri = declaration.uri.ifEmpty { null },
                            fqcn = declaration.container + "." + declaration.name,
                            nameSimple = declaration.name,
                            kind = jo.codeide.lsp.kotlin.resolve.KindTypeProject.OBJET,
                            supertypesEcrits = emptyList(),
                            members = groupe.declarations
                                .filter { it.container == declaration.container + "." + declaration.name }
                                .map { member ->
                                    jo.codeide.lsp.kotlin.resolve.MemberProject(
                                        member.name,
                                        jo.codeide.lsp.kotlin.resolve.KindMemberProject.PROPERTY,
                                        member.typeResult,
                                    )
                                },
                            isData = false,
                            entriesEnum = emptyList(),
                        ),
                    )
                }
                jo.codeide.lsp.kotlin.synthetics.KindDeclaration.PROPERTY -> {
                    if (declaration.container != groupe.fqcn) continue
                    membersHead.add(
                        jo.codeide.lsp.kotlin.resolve.MemberProject(
                            declaration.name,
                            jo.codeide.lsp.kotlin.resolve.KindMemberProject.PROPERTY,
                            declaration.typeResult,
                        ),
                    )
                }
                jo.codeide.lsp.kotlin.synthetics.KindDeclaration.FUNCTION -> {
                    if (declaration.container != groupe.fqcn) continue
                    membersHead.add(
                        jo.codeide.lsp.kotlin.resolve.MemberProject(
                            declaration.name,
                            jo.codeide.lsp.kotlin.resolve.KindMemberProject.FUNCTION,
                            declaration.typeResult,
                        ),
                    )
                }
                else -> Unit
            }
        }
        val typeHead = jo.codeide.lsp.kotlin.resolve.TypeProject(
            uri = head.uri.ifEmpty { null },
            fqcn = groupe.fqcn,
            nameSimple = head.name,
            kind = jo.codeide.lsp.kotlin.resolve.KindTypeProject.CLASSE,
            supertypesEcrits = emptyList(),
            members = membersHead,
            isData = false,
            entriesEnum = emptyList(),
            // BuildConfig : la classe SEULE est synthétisée — ses champs
            // réels vivent dans la génération AGP, jamais lus (fiche 047 :
            // membres sous-reportés, l'absence d'un sélecteur ne se prouve
            // jamais, D3).
            membersSubRapportes = head.name == "BuildConfig",
        )
        return jo.codeide.lsp.kotlin.resolve.ContributionFile(
            uri = "synthetique://" + groupe.fqcn,
            pkg = pkg,
            types = listOf(typeHead) + imbriques,
            callables = emptyList(),
            extensions = emptyList(),
        )
    }

    /**
     * L'état du scan au CONSULT (étage 2 — l'univers des preuves, fiche
     * 006) : ABSENT sans racines posées, COMPLET si la dernière passe a
     * couvert tous les fichiers éligibles vus, PARTIEL sinon (annulée ou
     * tronquée — les preuves d'absence s'y taisent, fiche 036 à venir).
     */
    internal fun stateScanAuConsult(): StateScan {
        val snapshot = scanneur.snapshotAuConsult() ?: return StateScan.ABSENT
        return if (snapshot.complet) StateScan.COMPLET else StateScan.PARTIAL
    }

    /**
     * Le guichet d'index de la session (interne — fiche 042) : l'état de
     * couverture CONSULTÉ À CHAQUE REQUÊTE.
     *
     * - usage direct : la vue locale (nourrie ICI à la définition, si la
     *   couverture tient — une entrée écartée garde le guichet MUET) ;
     * - branchement : le snapshot PUBLIÉ par le moteur s'il couvre les
     *   entrées posées (garde de liste ordonnée) — `null` tant qu'aucune
     *   passe n'a abouti (sous-lecture honnête : les requêtes qui prouvent
     *   par l'absence restent muettes, aucun faux négatif) ;
     * - session fermée : `null`.
     *
     * Depuis la vague 1d le snapshot porte la VUE des appelables
     * (`vue.topParNom`, `extensionsSur`…) : les diagnostics `kt.unresolved`
     * de l'étage 2 s'y brancheront — le même guichet, sans nouvelle
     * couture.
     *
     * @return la vue d'index couvrant le classpath posé ; `null` si rien
     * n'est couvert.
     */
    internal fun indexSiPret(): SnapshotClasspath? {
        return lock.read {
            if (closed) return@read null
            val classpath = classpathPose ?: return@read null
            val locale = viewLocale
            if (locale != null) return@read locale
            return@read engine?.indexSiPret(classpath.entries)
        }
    }

    // ------------------------------------------------------------------
    // Aides.
    // ------------------------------------------------------------------

    /**
     * Analyse un texte de document (parse complet sous verrou d'écriture) —
     * le mode script se déduit du suffixe `.kts` de l'URI.
     *
     * @param uri l'identifiant du document ;
     * @param texte le contenu complet à analyser ;
     * @return le document ouvert prêt à servir les requêtes.
     */
    private fun analyze(uri: String, text: CharSequence): DocumentOpened {
        val script = uri.endsWith(".kts")
        return DocumentOpened(text = text.toString(), tree = parseur.tree(text, script))
    }

    internal companion object {
        /**
         * V-A — l'intervalle minimum entre deux sondes STAT de fraîcheur
         * inter-fichiers (GK-038) : le stat de chaque fichier du scan coûte
         * des microsecondes, la sonde reste un arrière-plan léger — jamais
         * sur le chemin critique de chaque frappe.
         */
        internal const val INTERVAL_PROBE_STAT_MS: Long = 500L
    }
}
