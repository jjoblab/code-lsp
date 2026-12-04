package jo.codeide.lsp.kotlin.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.services.LanguageServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Les CAS DORÉS PROTOCOLE de l'étage 6 (ADR 0118 — les critères de sortie
 * assertés par la boucle locale JSON-RPC : serveur réel + client espion,
 * allers-retours lsp4j AUTHENTIQUES).
 *
 * Les TROIS critères de sortie de l'étage y sont prouvés :
 *  - **Matrice reproduite** : les capabilities annoncées sont EXACTEMENT
 *    la colonne Kotlin de la matrice (annoncées/servies, non-annoncées
 *    honnêtes) — verrouillées par le doré matrice ;
 *  - **Codes exacts** : -32002 avant `initialized`, -32600 après
 *    `shutdown` et au second `initialize`, notifications hors fenêtre
 *    ignorées ;
 *  - **0 réponse périmée** : l'époque copy-on-write invalide les calculs
 *    révolus (le doré époque, mécanique complète : ouverture, mutation,
 *    péremption, recalcul frais).
 *
 * Plus le cycle de vie complet, la publication de diagnostics (didOpen
 * puis didChange), le didSave sans texte (republication du buffer) et le
 * survol bout-en-bout par le transport réel.
 */
class CasDoresProtocolKotlinTest {

    /** Le dossier des sources du serveur (la racine annoncée). */
    @TempDir
    lateinit var directory: Path

    /** Un serveur NEUF en protocole pur (sans racine). */
    private fun serverPur(): ServerLanguageKotlin = ServerLanguageKotlin(fabriqueSession = { null })

    /** Les paramètres d'initialisation (racine annoncée ou pas). */
    private fun parameters(root: Path? = null): InitializeParams = InitializeParams().apply {
        rootUri = root?.toUri()?.toString()
    }

    /** Le code d'erreur d'un futur en échec (l'exception est typée — le code EXACT). */
    private fun codeOf(futur: java.util.concurrent.CompletableFuture<*>): Int = try {
        futur.join()
        -1
    } catch (e: java.util.concurrent.CompletionException) {
        (e.cause as? ResponseErrorException)?.responseError?.code ?: -1
    } catch (e: ExecutionException) {
        (e.cause as? ResponseErrorException)?.responseError?.code ?: -1
    }

    // ── Cycle de vie ───────────────────────────────────────────────────

    @Test
    fun `cycleDeVie---all-cinq-états-in-l-order,-exit-in-process-ne-tue-never-the-JVM`() {
        val server = serverPur()
        assertEquals(CycleVie.State.UNINITIALIZED, server.state(), "l'état exposé initial est UNINITIALIZED")
        server.initialize(parameters()).join()
        assertEquals(CycleVie.State.INITIALIZING, server.state(), "initialize répond et passe en INITIALIZING")
        server.initialized(org.eclipse.lsp4j.InitializedParams())
        assertEquals(CycleVie.State.INITIALIZED, server.state(), "initialized finalise l'initialisation")
        server.shutdown().join()
        assertEquals(CycleVie.State.SHUTDOWN, server.state())
        server.setStandaloneMode(false) // mode in-process (le défaut des tests).
        server.exit()
        assertEquals(CycleVie.State.EXITED, server.state())
        // La JVM SURVIT (le test continue de s'exécuter — la preuve même).
        assertTrue(true, "la JVM hôte a survécu à exit (mode in-process)")
    }

    // ── Codes exacts (critère de sortie) ───────────────────────────────

    @Test
    fun `codes-exacts---second-initialize--32600,-before-initialized--32002,-après-shutdown--32600`() {
        val server = serverPur()
        server.initialize(parameters()).join()
        // I3 — un SECOND initialize : InvalidRequest (-32600), le message
        // contient « initialize ».
        val second = server.initialize(parameters())
        assertEquals(-32600, codeOf(second), "second initialize : InvalidRequest")
        // La racine du message : l'exception typée porte « initialize ».
        val message = try {
            second.join()
            ""
        } catch (e: java.util.concurrent.CompletionException) {
            (e.cause as? ResponseErrorException)?.responseError?.message.orEmpty()
        } catch (e: ExecutionException) {
            (e.cause as? ResponseErrorException)?.responseError?.message.orEmpty()
        }
        assertTrue("initialize" in message, "le message du rejet contient « initialize » : $message")
        // I2 — une requête AVANT initialized : ServerNotInitialized (-32002).
        val hoverBefore = server.hover(
            org.eclipse.lsp4j.HoverParams(
                TextDocumentIdentifier("file:///x.kt"),
                Position(0, 0),
            ),
        )
        assertEquals(-32002, codeOf(hoverBefore), "avant initialized : ServerNotInitialized")
        server.initialized(org.eclipse.lsp4j.InitializedParams())
        server.shutdown().join()
        // I2 — une requête APRÈS shutdown : InvalidRequest (-32600).
        val hoverAfter = server.hover(
            org.eclipse.lsp4j.HoverParams(
                TextDocumentIdentifier("file:///x.kt"),
                Position(0, 0),
            ),
        )
        assertEquals(-32600, codeOf(hoverAfter), "après shutdown : InvalidRequest")
    }

    @Test
    fun `notifications-outside-fenêtre---ignorées-silencieusement-never-d-exception`() {
        val server = serverPur()
        // AVANT initialize : la notification didOpen est IGNORÉE (une
        // notification n'a pas de réponse d'erreur — la spec demande
        // d'ignorer, pas de rejeter).
        server.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem("file:///avant.kt", "kotlin", 0, "val x = 1\n"),
            ),
        )
        assertEquals(CycleVie.State.UNINITIALIZED, server.state(), "rien n'a changé : la notification est ignorée")
        // Le serveur s'initialise NORMALEMENT ensuite (rien n'est cassé).
        server.initialize(parameters()).join()
        server.initialized(org.eclipse.lsp4j.InitializedParams())
        assertEquals(CycleVie.State.INITIALIZED, server.state())
        server.shutdown().join()
        // APRÈS shutdown : didChange ignoré, jamais d'exception.
        server.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier("file:///avant.kt", 1),
                listOf(TextDocumentContentChangeEvent("val x = 2\n")),
            ),
        )
        assertEquals(CycleVie.State.SHUTDOWN, server.state())
    }

    // ── Matrice paritaire (critère de sortie) ──────────────────────────

    @Test
    fun `matrice-paritaire---capabilities-exactly-the-column-Kotlin-of-the-matrice`() {
        val server = serverPur()
        val loop = LoopLocale(server)
        loop.start()
        val result = loop.client.initialize(parameters()).join()
        // serverInfo : nom EXACT « lspkotlin », version RÉELLE du pack.
        assertNotNull(result.serverInfo)
        assertEquals("lspkotlin", result.serverInfo.name)
        assertFalse(result.serverInfo.version.isNullOrEmpty(), "la version du pack est réelle (fiche 001)")
        val capabilities = assertNotNull(result.capabilities)
        // Les ANNONCÉES (annoncées ET servies — chaque case testée par le
        // cahier moteur correspondant).
        assertEquals("utf-16", capabilities.positionEncoding, "positionEncoding = UTF-16 (valeur exacte)")
        assertEquals(
            org.eclipse.lsp4j.TextDocumentSyncKind.Full,
            capabilities.textDocumentSync.left ?: org.eclipse.lsp4j.TextDocumentSyncKind.Full,
            "synchronisation PLEIN TEXTE",
        )
        assertEquals(true, capabilities.hoverProvider.left ?: capabilities.hoverProvider.right, "hover")
        assertTrue(capabilities.completionProvider != null, "completion (options)")
        assertTrue(capabilities.signatureHelpProvider != null, "signatureHelp (options)")
        assertEquals(true, capabilities.definitionProvider.isLeft && capabilities.definitionProvider.left, "definition")
        assertTrue(capabilities.typeDefinitionProvider.isLeft && capabilities.typeDefinitionProvider.left, "typeDefinition")
        assertTrue(capabilities.implementationProvider.isLeft && capabilities.implementationProvider.left, "implementation")
        assertTrue(capabilities.referencesProvider.isLeft && capabilities.referencesProvider.left, "references")
        assertTrue(capabilities.documentHighlightProvider.isLeft && capabilities.documentHighlightProvider.left, "documentHighlight")
        assertTrue(capabilities.documentSymbolProvider.isLeft && capabilities.documentSymbolProvider.left, "documentSymbol")
        // CHANTIER J — le provider est en forme OPTIONS (le resolve
        // différé des symboles bibliothèque y est annoncé).
        assertTrue(
            capabilities.workspaceSymbolProvider.isRight &&
                capabilities.workspaceSymbolProvider.right.resolveProvider == true,
            "workspaceSymbol (options + resolveProvider)",
        )
        assertTrue(capabilities.selectionRangeProvider.isLeft && capabilities.selectionRangeProvider.left, "selectionRange")
        assertTrue(capabilities.foldingRangeProvider.isLeft && capabilities.foldingRangeProvider.left, "foldingRange")
        assertTrue(capabilities.documentFormattingProvider.isLeft && capabilities.documentFormattingProvider.left, "formatting")
        assertTrue(capabilities.documentRangeFormattingProvider.isLeft && capabilities.documentRangeFormattingProvider.left, "rangeFormatting")
        assertTrue(capabilities.inlayHintProvider.isLeft && capabilities.inlayHintProvider.left, "inlayHint")
        assertTrue(capabilities.renameProvider.isRight, "rename (options avec préparation)")
        assertTrue(capabilities.renameProvider.right.prepareProvider, "rename.prepareProvider")
        assertTrue(capabilities.codeActionProvider.isRight, "codeAction (options)")
        // V-F (ADR 0131/KC-10/KC-11) + chantiers D/E (parité IDE) — les
        // kinds EXACTS annoncés : quickfix (correctifs sur diagnostics),
        // source.organizeImports (organisateur d'imports),
        // refactor.extract (extraction de variable bornée),
        // refactor.rewrite (mutabilité val → var), refactor.inline
        // (inline de variable) ; le RESOLVE est annoncé (l'action rendue
        // est complète — identité stable).
        assertEquals(
            listOf(
                org.eclipse.lsp4j.CodeActionKind.QuickFix,
                org.eclipse.lsp4j.CodeActionKind.SourceOrganizeImports,
                org.eclipse.lsp4j.CodeActionKind.RefactorExtract,
                org.eclipse.lsp4j.CodeActionKind.RefactorRewrite,
                org.eclipse.lsp4j.CodeActionKind.RefactorInline,
            ),
            capabilities.codeActionProvider.right.codeActionKinds,
            "codeActionKinds = quickfix + source.organizeImports + refactor.extract + refactor.rewrite + refactor.inline exactement",
        )
        assertEquals(true, capabilities.codeActionProvider.right.resolveProvider, "codeAction.resolveProvider (V-F)")
        // V-I2 (ADR 0136 étape B.3) — les CAPACITÉS PALIER 2 passent
        // ANNONCÉES (annoncées ET servies — les tests
        // CapacitesPalier2KotlinTest) : la coloration sémantique (légende
        // contractuelle, KH1 : jamais la variance), les hiérarchies de
        // types et d'appels, les lentilles d'occurrences. La matrice
        // passe 26 annoncées / 0 absentes.
        assertNotNull(capabilities.semanticTokensProvider, "semanticTokens annoncée (V-I2)")
        val legend = capabilities.semanticTokensProvider.legend
        assertEquals(
            listOf("class", "interface", "enum", "decorator", "method", "property", "parameter", "variable"),
            legend.tokenTypes,
            "la légende des types est contractuelle (miroir Java V-G)",
        )
        assertEquals(
            listOf("declaration", "static", "final", "abstract"),
            legend.tokenModifiers,
            "la légende des modificateurs est contractuelle",
        )
        assertNotNull(capabilities.codeLensProvider, "codeLens annoncé (V-I2)")
        assertEquals(false, capabilities.codeLensProvider.resolveProvider, "codeLens : PAS de résolveur différé")
        assertEquals(
            true,
            capabilities.callHierarchyProvider.isLeft && capabilities.callHierarchyProvider.left,
            "callHierarchy annoncée (V-I2)",
        )
        assertEquals(
            true,
            capabilities.typeHierarchyProvider.isLeft && capabilities.typeHierarchyProvider.left,
            "typeHierarchy annoncée (V-I2)",
        )
        // V-I1 (ADR 0136 étape B.2) — les CAPACITÉS ARBRE passent ANNONCÉES
        // (annoncées ET servies — les tests CapacitesArbreKotlinTest).
        assertEquals(
            true,
            capabilities.linkedEditingRangeProvider.isLeft && capabilities.linkedEditingRangeProvider.left,
            "linkedEditingRange annoncée (V-I1)",
        )
        assertEquals(
            true,
            capabilities.colorProvider.isLeft && capabilities.colorProvider.left,
            "documentColor annoncé (V-I1)",
        )
        assertNotNull(capabilities.documentOnTypeFormattingProvider, "onTypeFormatting annoncé (V-I1)")
        assertEquals(
            "\n",
            capabilities.documentOnTypeFormattingProvider.firstTriggerCharacter,
            "onTypeFormatting : déclencheur \\n exact",
        )
        assertEquals(
            listOf("}"),
            capabilities.documentOnTypeFormattingProvider.moreTriggerCharacter,
            "onTypeFormatting : déclencheur } exact",
        )
    }

    // ── Époque copy-on-write (critère de sortie) ───────────────────────

    @Test
    fun `époque-copy-on-write---0-réponse-périmée`() {
        val states = StatesDocuments()
        // L'ouverture publie l'instantané initial (version 0).
        val opening = states.open("file:///a.kt", "val un = 1\n", 0)
        assertEquals("val un = 1\n", opening.text)
        assertEquals(1, opening.epoch, "la première ouverture naît à l'époque 1")
        assertFalse(states.isExpired(opening), "l'instantané courant est frais")
        // Le changement publie un NOUVEL instantané et INCRÉMENTE l'époque :
        // le calcul lancé contre l'ancien devient PÉRIMÉ.
        val change = states.changer("file:///a.kt", "val deux = 2\n", 1)
        assertEquals(2, change.epoch)
        assertTrue(states.isExpired(opening), "l'instantané d'avant le didChange est périmé")
        // Le calcul FRAIS rejoue sur le texte VIVANT — la réponse livrée
        // n'est JAMAIS calculée contre le texte révolu.
        val rendered = states.computeFresh("file:///a.kt") { snapshot -> snapshot.text.length }
        assertEquals("val deux = 2\n".length, rendered, "le calcul frais voit le texte NOUVEAU")
        // didSave SANS texte : la version courante est conservée (le texte
        // n'a pas bougé, l'époque non plus).
        val sauvegarde = states.sauver("file:///a.kt", null)
        assertEquals(change.epoch, sauvegarde?.epoch, "didSave ne change PAS l'époque")
        // La fermeture oublie le document : plus d'instantané, le calcul
        // rend null (le document n'est plus ouvert).
        states.close("file:///a.kt")
        assertNull(states.snapshot("file:///a.kt"))
        assertNull(states.computeFresh("file:///a.kt") { it.text.length })
    }

    // ── Publication de diagnostics (bout-en-bout) ──────────────────────

    @Test
    fun `publication---didOpen-published-kt-unusedImport,-didChange-efface`() {
        val server = ServerLanguageKotlin(fabriqueSession = { _ ->
            jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique.createSession()
        })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(parameters()).join()
        loop.client.initialized(org.eclipse.lsp4j.InitializedParams())
        val uri = "file:///publie.kt"
        val source = "import java.util.ArrayList\n\nval x = 1\n"
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 0, source)),
        )
        // La publication arrive (debounce 50 ms — borne S1 15 s).
        val first = assertNotNull(loop.attendrePublication(uri), "la publication de didOpen arrive")
        assertEquals(uri, first.uri)
        assertTrue(
            first.diagnostics.any { it.code.left == "kt.unusedImport" },
            "l'import non utilisé est publié : ${first.diagnostics}",
        )
        // didChange (l'import devient utilisé) : la NOUVELLE publication
        // porte la liste VIDE (effacement des squiggles) et la version 1.
        loop.client.textDocumentService.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier(uri, 1),
                listOf(TextDocumentContentChangeEvent("import java.util.ArrayList\n\nval x = ArrayList<String>()\n")),
            ),
        )
        val cumulative = loop.attendreCumulative(2)
        assertTrue(cumulative, "la seconde publication arrive")
        val ofUri = loop.espion.publications.filter { it.uri == uri }
        val last = ofUri.last()
        assertTrue(
            ofUri.any { it.diagnostics.isEmpty() },
            "au moins une publication VIDE après le changement : $ofUri",
        )
        assertTrue(
            last.diagnostics.none { it.code.left == "kt.unusedImport" },
            "l'import est utilisé : plus de diagnostic",
        )
    }

    // ── Survol bout-en-bout par le transport réel ──────────────────────

    @Test
    fun `hover---bout-en-bout-per-the-loop-markdown-kotlin`() {
        val server = ServerLanguageKotlin(fabriqueSession = { _ ->
            jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique.createSession()
        })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(parameters()).join()
        loop.client.initialized(org.eclipse.lsp4j.InitializedParams())
        val uri = "file:///survol.kt"
        val source =
            "/**\n * Additionne deux entiers.\n */\nfun ajouter(a: Int, b: Int): Int = a + b\n" +
                "fun usage(): Int = ajouter(1, 2)\n"
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 0, source)),
        )
        val hover = loop.client.textDocumentService.hover(
            org.eclipse.lsp4j.HoverParams(
                TextDocumentIdentifier(uri),
                Position(4, 23), // sur « ajouter » de l'appel (ligne 4).
            ),
        ).join()
        assertNotNull(hover, "le survol de l'appel résolu répond")
        val contenu = (hover.contents?.left as? org.eclipse.lsp4j.MarkupContent)?.value
            ?: hover.contents?.toString().orEmpty()
        assertTrue(
            "```kotlin" in contenu && "fun ajouter(a: Int, b: Int): Int" in contenu,
            "la signature voyage en bloc kotlin markdown : $contenu",
        )
        assertTrue("Additionne deux entiers." in (contenu), "la KDoc accompagne : $contenu")
    }

    // ── Présentation de couleur (bout-en-bout, V-I1 — garde hôte L0) ──

    /** Le color picker édite par `colorPresentation` : l'édition rendue est
     *  le littéral hexadécimal Android 0xAARRGGBB, recalculé des canaux
     *  normalisés — jamais un stub (l'hôte codeide-lsp vérifie annonce ⇒
     *  surcharge, la garde L0 « couleurs de document »). */
    @Test
    fun `couleurs---colorPresentation-rend-the-literal-argb`() {
        val server = ServerLanguageKotlin(fabriqueSession = { _ ->
            jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService.unique.createSession()
        })
        val loop = LoopLocale(server)
        loop.start()
        loop.client.initialize(parameters()).join()
        loop.client.initialized(org.eclipse.lsp4j.InitializedParams())
        val uri = "file:///couleurs.kt"
        val source = "val primaire = 0xFF1A73E8\n"
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "kotlin", 0, source)),
        )
        // Le picker sélectionne le littéral et exige sa présentation.
        val presentation =
            loop.client.textDocumentService.colorPresentation(
                org.eclipse.lsp4j.ColorPresentationParams(
                    TextDocumentIdentifier(uri),
                    org.eclipse.lsp4j.Color(0x1A / 255.0, 0x73 / 255.0, 0xE8 / 255.0, 1.0),
                    Range(Position(0, 16), Position(0, 26)),
                ),
            ).join()
        assertEquals(1, presentation.size, "une présentation exacte, jamais vide")
        assertEquals(
            "0xFF1A73E8",
            presentation[0].label,
            "l'édition est le littéral Android 0xAARRGGBB",
        )
        assertEquals(
            Range(Position(0, 16), Position(0, 26)),
            presentation[0].textEdit?.range,
            "la plage de l'édition est celle du littéral sélectionné",
        )
        assertEquals(
            "0xFF1A73E8",
            presentation[0].textEdit?.newText,
            "le texte de l'édition est le littéral recalculé",
        )
    }
}
