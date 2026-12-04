package jo.codeide.lsp.java.protocol

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSerializer
import java.util.Properties
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeLensOptions
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.DocumentOnTypeFormattingOptions
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.PositionEncodingKind
import org.eclipse.lsp4j.RenameOptions
import org.eclipse.lsp4j.SaveOptions
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.SignatureHelpOptions
import org.eclipse.lsp4j.TextDocumentSyncKind
import org.eclipse.lsp4j.TextDocumentSyncOptions
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.SemanticTokensLegend
import org.eclipse.lsp4j.SemanticTokensServerFull
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions

/**
 * Les capabilities du serveur + la réponse `initialize` (étage N8 — cahier
 * fiches 055/056/058/059).
 *
 * **Règle matrice (ADR 0015)** : « capacité testée = annoncée ; sinon
 * absente ». Chaque capability ci-dessous renvoie à un comportement du
 * cahier VERROUILLÉ PAR TEST — `semanticTokens` est annoncé depuis la
 * vague V-G (ADR 0031 (a) : le banc de rendu et la latence mesurée
 * verrouillent le contrat).
 *
 * **Capability maison** (design intégré de l'ancienne vague 4, plan §4 N8 ;
 * ADR 0012 vague (b) ; ADR 0015 : préfixe `x-codeide.`, versionné) :
 * `x-codeide.completionRanking` annonce le protocole riche de classement —
 * chaque item de complétion porte dans son champ `data` un payload de
 * CLASSEMENT (poids packé + matcher sérialisé,
 * [jo.codeide.lsp.java.completion.FrontiereRpc]) qui permet au client le
 * RE-FILTRAGE LOCAL par frappe sans aller-retour serveur (la réponse
 * structurelle au facteur ART 3–5×, ADR 0012).
 *
 * **Sérialisation du champ maison** [mesuré sur le fil — sonde du 29/10] :
 * Gson sérialise les champs du type DÉCLARÉ — une sous-classe de
 * [ServerCapabilities] perd ses champs propres au passage. La capability
 * voyage donc via un [JsonSerializer] dédié enregistré pour
 * `ServerCapabilities` (crochet `configureGson` du `Launcher.Builder`) :
 * la BASE est sérialisée par le Gson lsp4j standard (champs `Either`
 * correctement dépliés), le champ maison est ADDITIONNÉ à l'arbre si la
 * valeur est du type [CapacitesEtendues]. L'absence de la capability chez
 * un client qui ne connaît pas le champ = repli automatique (ADR 0015).
 *
 * **serverInfo** (fiche 055/059) : nom EXACT « lspjava » ; version lue de
 * la ressource `version.properties` EMBARQUÉE (clé `version`) — générée à
 * la construction depuis la version du projet (jamais codée en dur ; la
 * valeur fantôme « 1.2.0 » du vendored est proscrite par la fiche 059 I7).
 */
public object ServerCapabilityCatalog {

    /** Le nom du serveur (fiche 055 : serverInfo.name exact « lspjava »). */
    public const val NAME_SERVER: String = "lspjava"

    /** Le champ capability maison du protocole riche (ADR 0012/0015). */
    public const val FIELD_COMPLETION_RANKING: String = "x-codeide.completionRanking"

    /**
     * La LÉGENDE des types de jetons sémantiques (V-G — ADR 0031 (a)) :
     * l'ordre EST le contrat du vecteur (l'index du type voyage dans les
     * données encodées). Types STANDARD LSP pour la compatibilité client.
     */
    public val TYPES_LEGEND_SEMANTIC: List<String> = listOf(
        "class", "interface", "enum", "decorator", "method", "property", "parameter", "variable",
    )

    /** La LÉGENDE des modificateurs (V-G) — l'ordre est le contrat du bitfield. */
    public val MODIFIERS_LEGEND_SEMANTIC: List<String> = listOf(
        "declaration", "static", "final", "abstract",
    )

    /**
     * La version du protocole maison (évolution = nouvelle version, jamais
     * de mutation silencieuse). **v2 = V-C3** (ADR 0026 (a)) : le poids packé
     * gagne la dimension COMPATIBILITÉ au type attendu (entre correspondance
     * et nature) — l'ordre du re-filtrage local du client suit l'ordre smart
     * du serveur ; les clés du payload sont inchangées.
     */
    public const val VERSION_PROTOCOL_RANKING: Int = 2

    /** Le chemin de la ressource de version embarquée (fiche 059 I7). */
    private const val RESSOURCE_VERSION: String = "/jo/codeide/lsp/java/protocole/version.properties"

    /**
     * Les capabilities étendues : la base standard [ServerCapabilities] PLUS
     * le champ maison [CHAMP_COMPLETION_RANKING].
     *
     * Le champ maison est un payload VERSIONNÉ — un futur protocole v2 se
     * portera en valeur `version: 2` (ou en capability nouvelle), jamais par
     * mutation silencieuse de la sémantique (ADR 0015, risque R1).
     */
    public class CapabilitiesExtended : ServerCapabilities() {

        /**
         * Le payload de la capability maison : version du protocole et
         * adresses des champs transportés dans chaque item (`data`).
         *
         * Sérialisé par [serialisateurCapacites] — jamais par réflexion
         * directe (le type déclaré du champ `capabilities` commande Gson).
         */
        internal val payloadRanking: Map<String, Any> = mapOf(
            "version" to VERSION_PROTOCOL_RANKING,
            "poidsItem" to "x-codeide.poids",
            "correspondanceItem" to "x-codeide.correspondance",
        )
    }

    /**
     * Le sérialiseur des capabilities : base standard via le Gson lsp4j
     * NU + champ maison additionné pour [CapacitesEtendues].
     *
     * À enregistrer sur CHAQUE extrémité qui doit émettre les capabilities
     * étendues (le serveur ; le harnais de test côté client pour lecture
     * brute éventuelle) :
     *
     * ```kotlin
     * Launcher.Builder<...>()
     *     .configureGson { it.registerTypeAdapter(ServerCapabilities::class.java, serialisateurCapacites()) }
     * ```
     *
     * La DÉSÉRIALISATION reste réflexive standard (un client qui ignore le
     * champ maison le perd silencieusement — comportement spec LSP pour
     * les champs inconnus ; repli automatique ADR 0015).
     *
     * @return le sérialiseur à enregistrer pour `ServerCapabilities`.
     */
    public fun serializerCapabilities(): JsonSerializer<ServerCapabilities> {
        val gsonBase = MessageJsonHandler(
            emptyMap<String, org.eclipse.lsp4j.jsonrpc.json.JsonRpcMethod>(),
            { _: GsonBuilder -> },
        ).defaultGsonBuilder.create()
        return JsonSerializer { source, _, _ ->
            val tree = gsonBase.toJsonTree(source, ServerCapabilities::class.java).asJsonObject
            if (source is CapabilitiesExtended) {
                tree.add(FIELD_COMPLETION_RANKING, gsonBase.toJsonTree(source.payloadRanking))
            }
            tree
        }
    }

    /**
     * La valeur `data` à transporter sur CHAQUE item de complétion (le
     * câblage protocole du design ADR 0012 — « frontière RPC en naissance »
     * posée par l'étage N2 dans [jo.codeide.lsp.java.completion.FrontiereRpc]).
     *
     * Le client qui a négocié la capability relit ces champs pour :
     *  - RE-FILTRER localement par préfixe (matcher sérialisé —
     *    `correspondance.prefixe` + `longueurMinSousChaine`) ;
     *  - RE-TRIER localement par poids packé (`poids` : plus petit = plus
     *    prioritaire, contrat verrouillé ADR 0012 R1).
     *
     * La forme est un [JsonObject] (le champ `data` LSP est libre) — les
     * clés sont stables et versionnées par [CHAMP_COMPLETION_RANKING].
     *
     * @param poidsPacke le poids packé de l'item (FrontiereRpc.PoidsRpc.packe).
     * @param prefixe le préfixe tapé au moment de l'envoi.
     * @param longueurMinSousChaine la règle « substring ≥ 3 » (fiche 008).
     * @return l'objet JSON transporté dans `CompletionItem.data`.
     */
    public fun dataItemRanking(weightPacke: Long, prefix: String, lengthMinSubChain: Int): JsonObject {
        val root = JsonObject()
        root.addProperty("x-codeide.poids", weightPacke)
        val mapping = JsonObject()
        mapping.addProperty("prefixe", prefix)
        mapping.addProperty("longueurMinSousChaine", lengthMinSubChain)
        root.add("x-codeide.correspondance", mapping)
        return root
    }

    /**
     * Construit la réponse `initialize` complète (fiche 055 : « InitializeResult
     * non-null avec capabilities non-null et serverInfo non-null »).
     *
     * Les formes verrouillées par le cahier :
     *  - `positionEncoding` = UTF-16 (fiche 055, valeur exacte) ;
     *  - `codeActionProvider` = forme DÉTAILLÉE avec `codeActionKinds`
     *    contenant « quickfix » (fiche 055) ;
     *  - `selectionRangeProvider`/`callHierarchyProvider`/`typeHierarchyProvider`/
     *    `workspaceSymbolProvider`/`foldingRangeProvider` = booléens VRAIS
     *    (côté GAUCHE du Either — fiches 056/058) ;
     *  - `documentOnTypeFormattingProvider` : premier déclencheur « } »,
     *    second « ; » (fiche 058 — déclencheurs exacts) ;
     *  - `codeLensProvider` : `resolveProvider` VRAI (fiche 058 — resolve
     *    paresseux) ;
     *  - `renameProvider` : forme options avec `prepareProvider` (fiche 054 :
     *    prepareRename servi).
     *
     * @return la réponse initialize (capabilities + serverInfo).
     */
    public fun responseInitialize(): InitializeResult {
        val capabilities = CapabilitiesExtended()

        // Synchronisation plein texte (fiche 059 : didChange full-sync,
        // didSave sans texte → republier depuis le buffer vivant).
        // CHANTIER E (14/11/2026) : la sauvegarde porte le TEXTE
        // (SaveOptions.includeText) et le serveur PARTICIPE à la
        // sauvegarde (willSaveWaitUntil : les éditions d'ORGANISATION des
        // imports sont rendues AVANT l'écriture disque — « Optimize
        // imports on the fly » d'IntelliJ, miroir du chantier F Kotlin).
        val synchronization = TextDocumentSyncOptions()
        synchronization.openClose = true
        synchronization.change = TextDocumentSyncKind.Full
        synchronization.save = Either.forRight(SaveOptions().apply { includeText = true })
        synchronization.willSaveWaitUntil = true
        capabilities.setTextDocumentSync(Either.forRight(synchronization))

        // Encodage des positions (fiche 055 : valeur exacte UTF-16).
        capabilities.setPositionEncoding(PositionEncodingKind.UTF16)

        // Complétion (étage N2 — fiches 007/008/036/043/044/050/053).
        // Déclencheurs « . » ET « @ » — miroir EXACT du vendored
        // (`ServerCapabilitiesProvider` de :lspjava, `List.of(".", "@")`) :
        // « @ » arme la complétion d'ANNOTATION à la frappe. Le préfixe
        // VIDE après un déclencheur est le seul chemin d'ouverture
        // automatique côté client cel-lsp (politique « préfixe vide =
        // légitime uniquement après un char déclencheur »).
        // V-G (ADR 0031 (f)) : `resolveProvider` VRAI — quand le client
        // annonce `resolveSupport`, l'édition d'AUTO-IMPORT de l'item
        // choisi est calculée au RESOLVE (texte courant) au lieu de la
        // liste (N items) ; sans resolveSupport, la liste reste complète.
        capabilities.setCompletionProvider(
            CompletionOptions(false, listOf(".", "@")).apply {
                resolveProvider = true
            },
        )

        // Survol (étage N3 — fiches 020/021), aide de signature (fiche 023).
        capabilities.setHoverProvider(true)
        capabilities.setSignatureHelpProvider(SignatureHelpOptions(listOf("(", ",")))

        // CHANTIER I (14/11/2026) — documentLink : les références
        // {@link} de la javadoc du document deviennent des liens cliquables
        // (définition source du projet, ou jdt://decompiled/ pour binaire).
        capabilities.setDocumentLinkProvider(
            org.eclipse.lsp4j.DocumentLinkOptions().apply { resolveProvider = false },
        )

        // CHANTIER J (14/11/2026) + P2 (15/11/2026) — pull diagnostics :
        // le client moderne peut TIRER les diagnostics du DOCUMENT
        // (documentDiagnostic) et le rapport d'ESPACE (workspaceDiagnostic
        // — P2 : les documents ouverts, forme pleine, sans identifiants)
        // au lieu d'attendre la publication push ; la publication push
        // reste le chemin par défaut (fiche 059).
        capabilities.setDiagnosticProvider(
            org.eclipse.lsp4j.DiagnosticRegistrationOptions().apply {
                setInterFileDependencies(false)
                setWorkspaceDiagnostics(true)
            },
        )

        // CHANTIER H — la commande du lien « source décompilée » du hover
        // (codeide.decompiledSource) : annoncée pour que le client sache
        // qu'il peut la rejouer.
        capabilities.setExecuteCommandProvider(
            org.eclipse.lsp4j.ExecuteCommandOptions(
                listOf("codeide.decompiledSource"),
            ),
        )

        // Navigation (étage N4 — fiches 005/009/049/060/062 ; fiche 054
        // pour les références et le surlignage).
        capabilities.setDefinitionProvider(true)
        capabilities.setTypeDefinitionProvider(true)
        capabilities.setImplementationProvider(true)
        capabilities.setReferencesProvider(true)
        capabilities.setDocumentHighlightProvider(true)
        capabilities.setDocumentSymbolProvider(true)

        // Formatage (étage N4/N7 — fiches 016/017/057 ; fiche 054 pour le
        // document ENTIER ; fiche 058 pour la frappe).
        capabilities.setDocumentFormattingProvider(true)
        capabilities.setDocumentRangeFormattingProvider(true)
        capabilities.setDocumentOnTypeFormattingProvider(
            DocumentOnTypeFormattingOptions("}", listOf(";")),
        )

        // Sélection (fiche 027/058 : chaîne strictement croissante).
        capabilities.setSelectionRangeProvider(true)

        // Pliage (étage N7 — fiches 011/052 ; forme booléenne gauche).
        capabilities.setFoldingRangeProvider(true)

        // Actions de code (étage N6 — fiches 063/064/065/051 ; fiche 055 :
        // forme DÉTAILLÉE ; vague V-D — ADR 0027 : kinds ÉTENDUS au-delà
        // de quickfix : source (organizeImports M3), source.generate (les
        // six capacités de génération), refactor (intentions) ; V-D2 —
        // refactor.extract/inline en formes PRÉCISES + refactor.rewrite.delete
        // (safe delete) ; V-D3 — refactor.rewrite.signature (change
        // signature), consommables K2 par préfixe hiérarchique ;
        // resolveProvider VRAI — le calcul différé des générateurs passe
        // par codeAction/resolve).
        val optionsActions = CodeActionOptions()
        optionsActions.codeActionKinds = listOf(
            CodeActionKind.QuickFix,
            CodeActionKind.Source,
            CodeActionKind.SourceOrganizeImports,
            "source.generate",
            CodeActionKind.Refactor,
            CodeActionKind.RefactorExtract,
            "refactor.extract.variable",
            "refactor.extract.constant",
            "refactor.extract.function",
            CodeActionKind.RefactorInline,
            "refactor.inline.variable",
            "refactor.inline.constant",
            CodeActionKind.RefactorRewrite,
            "refactor.rewrite.delete",
            "refactor.rewrite.signature",
        )
        optionsActions.resolveProvider = true
        capabilities.setCodeActionProvider(optionsActions)

        // Lentilles (fiche 058 : resolve paresseux).
        capabilities.setCodeLensProvider(CodeLensOptions(true))

        // Renommage (étage N5 — fiches 026/061 ; prepareRename servi, fiche 054).
        val optionsRename = RenameOptions()
        optionsRename.prepareProvider = true
        capabilities.setRenameProvider(optionsRename)

        // Hiérarchies (étage N7 — fiche 018 ; formes booléennes gauches,
        // fiche 058).
        capabilities.setCallHierarchyProvider(true)
        capabilities.setTypeHierarchyProvider(true)

        // Symboles d'espace de travail (fiche 056 : forme booléenne TRUE).
        capabilities.setWorkspaceSymbolProvider(true)

        // Opérations de fichiers (V-G — ADR 0031 (d)) : le serveur sert
        // `workspace/willRenameFiles` pour les `.java` — le geste « renommer
        // / déplacer » de l'arbre éditeur reçoit les éditions (package +
        // imports) AVANT le renommage effectif. Annoncé ⇔ testé (ADR 0015).
        val operationsFile = org.eclipse.lsp4j.FileOperationsServerCapabilities()
        operationsFile.willRename = org.eclipse.lsp4j.FileOperationOptions(
            listOf(org.eclipse.lsp4j.FileOperationFilter(org.eclipse.lsp4j.FileOperationPattern("**/*.java"))),
        )
        operationsFile.didRename = org.eclipse.lsp4j.FileOperationOptions(
            listOf(org.eclipse.lsp4j.FileOperationFilter(org.eclipse.lsp4j.FileOperationPattern("**/*.java"))),
        )
        capabilities.workspace = org.eclipse.lsp4j.WorkspaceServerCapabilities().apply {
            fileOperations = operationsFile
        }

        // Indices inlay (étage N3 — fiches 002/003/030 ; fiche 059 : liste
        // vide honnête).
        capabilities.setInlayHintProvider(true)

        // Coloration SÉMANTIQUE (V-G — ADR 0031 (a)) : `semanticTokensFull`
        // sur bindings — le calcul parcourt l'arbre RÉSOLU (traversée
        // résiliente, jamais d'échec sur code en recovery). Annoncé ⇔ testé
        // (ADR 0015) : le banc de rendu (cas dorés → vecteur attendu) et la
        // latence mesurée (< 25 ms p95) verrouillent le contrat. PAS de
        // delta serveur (le client re-demande le vecteur complet — honnête,
        // jamais un delta faux).
        val legend = SemanticTokensLegend(
            TYPES_LEGEND_SEMANTIC,
            MODIFIERS_LEGEND_SEMANTIC,
        )
        val optionsTokens = SemanticTokensWithRegistrationOptions(legend)
        optionsTokens.full = org.eclipse.lsp4j.jsonrpc.messages.Either.forRight(SemanticTokensServerFull(false))
        capabilities.setSemanticTokensProvider(optionsTokens)

        // Extensions MAISON (fiche 054 — INTEGRATION-CODEIDE §2) :
        // `superDefinition` et `decompiledSource` sont annoncées dans
        // `experimental`, miroir EXACT du vendord (clés
        // `superDefinitionProvider` / `decompiledSourceProvider`) : le
        // client cel-lsp conditionne ses entrées UI GO TO « Super » et
        // « source décompilée » à cette annonce — SANS elle, les boutons
        // disparaîtraient silencieusement (écart d'intégration, critère 2
        // de « tout connecté, cohérent »).
        //
        // `x-codeide.usages` (vague V-E — ADR 0028, décision D1) : le
        // contrat USAGES versionné — la RUPTURE de parité stricte §10.4
        // y est annoncée (`multiFichiers`) pour qu'un client ancien qui
        // s'appuyait sur le confinement puisse s'adapter, le RPC groupé
        // (`groupes`) et le plafond rendu (`plafondRendu`) complètent le
        // contrat. Version 1 : posée À LA LEVÉE du confinement — toute
        // évolution sémantique ultérieure montera la version (jamais de
        // mutation silencieuse, ADR 0015 R1).
        capabilities.setExperimental(
            mapOf(
                "superDefinitionProvider" to true,
                "decompiledSourceProvider" to true,
                "x-codeide.usages" to mapOf(
                    "version" to 1,
                    "multiFichiers" to true,
                    "groupes" to true,
                    "plafondRendu" to CAP_USAGES_RENDERED,
                ),
                // V-F4 (ADR 0029 phase 4) : le contrat de la PLAGE VISIBLE
                // — la notification `$/codeide/plageVisible` (offsets
                // absolus) déclenche la double publication « visible
                // d'abord » sur les grands fichiers. Version 1 : posée À
                // LA LIVRAISON — toute évolution sémantique montera la
                // version (jamais de mutation silencieuse, ADR 0015 R1).
                "x-codeide.plageVisible" to mapOf(
                    "version" to 1,
                ),
            ),
        )

        return InitializeResult(capabilities, ServerInfo(NAME_SERVER, versionOfDepot()))
    }

    /**
     * La version du serveur lue de la ressource EMBARQUÉE (fiche 059 I7) :
     * `jo/codeide/lsp/java/protocole/version.properties`, clé `version` —
     * générée à la construction depuis la version Gradle du projet.
     *
     * @return la version lue, ou « inconnue » si la ressource manque (cas
     *   de banc sans ressources — JAMAIS la fantôme « 1.2.0 »).
     */
    public fun versionOfDepot(): String = runCatching {
        val prop = Properties()
        ServerCapabilityCatalog::class.java.getResourceAsStream(RESSOURCE_VERSION)?.use { stream ->
            prop.load(stream)
        }
        prop.getProperty("version")?.takeIf { it.isNotBlank() } ?: VERSION_UNKNOWN
    }.getOrDefault(VERSION_UNKNOWN)

    /** La version de repli (jamais la fantôme « 1.2.0 » proscrite). */
    public const val VERSION_UNKNOWN: String = "inconnue"
}
