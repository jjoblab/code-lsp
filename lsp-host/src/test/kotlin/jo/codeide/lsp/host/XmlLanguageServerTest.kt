package jo.codeide.lsp.host

import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.services.LanguageClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tests du serveur LSP XML (XE1) — VRAI flux LSP4J comme
 * KotlinLanguageServerTest côté Kotlin : serveur + client espion
 * branchés par connect(), didOpen/didChange appelés en direct, les
 * publishDiagnostics collectés. Le moteur est RÉEL (l'implémentation
 * maison du classpath de test) — seuls les tests de CYCLE DE VIE de la
 * façade utilisent un moteur factice injecté.
 */
class XmlLanguageServerTest {
    /** Dossier temporaire des racines de projet (Jupiter). */
    @field:TempDir
    public lateinit var dossierTemp: File

    /** Façade + serveur RÉEL branché à l'espion (moteur réel). */
    private class Espace(
        public val facade: SessionLspXml,
        public val serveur: XmlLanguageServer,
        public val espion: EspionClient,
    ) {
        public fun close() = facade.close()
    }

    /** Ouvre une façade + serveur réel, branché à un client espion. */
    private fun espaceAvecEspion(): Espace {
        val facade = SessionLspXml(dossierTemp.resolve("projet-${System.nanoTime()}"))
        val espion = EspionClient()
        val serveur = facade.serveur() as XmlLanguageServer
        serveur.connect(espion)
        return Espace(facade, serveur, espion)
    }

    @Test
    fun `initialize - capacites honnetes et serverInfo`() {
        val espace = espaceAvecEspion()
        // v0.134.4 — XP9 corrigé : SANS capacités clientes (client
        // minimal), le serveur déclare TOUT ce qu'il sait faire — un
        // client qui n'envoie pas textDocument.definition (cas réel de
        // cel-lsp) mais qui CONSOMME la définition ne doit pas la perdre.
        val result = espace.serveur.initialize(InitializeParams()).join()
        val capabilities = result.capabilities
        // XE2 : complétion déclarée (balises/attributs) ; XE3 : survol et
        // définition ; XE4 : quick-fixes — RIEN d'autre.
        assertEquals(org.eclipse.lsp4j.TextDocumentSyncKind.Full, capabilities.textDocumentSync.left)
        assertTrue(capabilities.completionProvider != null, "complétion déclarée à XE2")
        assertEquals(listOf("<", "=", ":", "\""), capabilities.completionProvider?.triggerCharacters)
        // v0.134.4 — déclarés INCONDITIONNELLEMENT (XP9 v0.134.1
        // sous-déclarait pour cel-lsp qui n'envoie pas ces caps).
        assertEquals(true, capabilities.hoverProvider.left, "survol déclaré à XE3")
        assertEquals(true, capabilities.definitionProvider.left, "définition déclarée à XE3")
        assertEquals(true, capabilities.codeActionProvider.left, "quick-fixes déclarés à XE4")
        assertEquals(true, capabilities.documentSymbolProvider.left, "outline déclaré (S1)")
        assertEquals(true, capabilities.foldingRangeProvider.left, "pliage déclaré (XP11)")
        // S3 : rename borné (prepareProvider) + formatage ré-indentation.
        assertTrue(capabilities.renameProvider.right != null, "rename déclaré (S3)")
        assertEquals(true, capabilities.renameProvider.right?.prepareProvider, "prepareRename déclaré (S3)")
        assertEquals(true, capabilities.documentFormattingProvider.left, "formatage déclaré (S3)")
        assertEquals("codeide-xml", result.serverInfo.name)
        assertTrue(result.serverInfo.version != "inconnue")
        espace.close()
    }

    @Test
    fun `didOpen layout - recouvrements et regles traduits en LSP`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        // Layout non fermé + attribut android: sans xmlns : DEUX
        // diagnostics (récupération + règle) publiés en positions LSP.
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem("file:///res/layout/main.xml", "xml", 3, "<LinearLayout android:id=\"@+id/x\">"),
            ),
        )
        val publication = espace.espion.recus.single()
        assertEquals("file:///res/layout/main.xml", publication.uri)
        assertEquals(3, publication.version)
        val codes = publication.diagnostics.map { it.code.left }
        assertTrue(codes.contains("xml.tagNonFermee"))
        assertTrue(codes.contains("xml.manqueXmlnsAndroid"))
        val nonFermee = publication.diagnostics.single { it.code.left == "xml.tagNonFermee" }
        assertEquals(org.eclipse.lsp4j.DiagnosticSeverity.Error, nonFermee.severity)
        assertEquals("codeide-xml", nonFermee.source)
        // Le nom « LinearLayout » occupe les offsets 1..13 (fin
        // exclusive) → ligne 0.
        assertEquals(1, nonFermee.range.start.character)
        assertEquals(13, nonFermee.range.end.character)
        espace.close()
    }

    @Test
    fun `didChange corrige - la publication suivante est vide`() {
        val espace = espaceAvecEspion()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem("file:///res/layout/main.xml", "xml", 1, "<LinearLayout>"),
            ),
        )
        espace.serveur.textDocumentService.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier("file:///res/layout/main.xml", 2),
                listOf(
                    TextDocumentContentChangeEvent(
                        "<merge xmlns:android=\"u\" android:layout_width=\"1\" android:layout_height=\"2\"/>",
                    ),
                ),
            ),
        )
        val derniere = espace.espion.recus.last()
        assertEquals(2, derniere.version)
        assertTrue(derniere.diagnostics.isEmpty(), "un layout sain ne publie rien")
        espace.close()
    }

    @Test
    fun `didClose - vidange LSP du document`() {
        val espace = espaceAvecEspion()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(
                    "file:///res/values/s.xml",
                    "xml",
                    1,
                    "<resources><string/></resources>",
                ),
            ),
        )
        espace.serveur.textDocumentService.didClose(
            DidCloseTextDocumentParams(TextDocumentIdentifier("file:///res/values/s.xml")),
        )
        val derniere = espace.espion.recus.last()
        assertEquals("file:///res/values/s.xml", derniere.uri)
        assertTrue(derniere.diagnostics.isEmpty(), "les squiggles partent avec le document")
        espace.close()
    }

    @Test
    fun `completion — traduite en CompletionItems LSP (kind, detail, sortText)`() {
        val espace = espaceAvecEspion()
        espace.facade.appliquerModele(projetMiniPlateforme(), null)
        val text = "<But"
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem("file:///res/layout/main.xml", "xml", 1, text)),
        )
        val reponse =
            espace.serveur.textDocumentService
                .completion(
                    org.eclipse.lsp4j.CompletionParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/layout/main.xml"),
                        org.eclipse.lsp4j.Position(0, text.length),
                    ),
                ).join()
        val items = reponse.right.items
        assertTrue(items.isNotEmpty(), "la complétion balise répond")
        val bouton = items.single { it.label == "Button" }
        assertEquals(org.eclipse.lsp4j.CompletionItemKind.Class, bouton.kind)
        assertEquals("android.widget.Button", bouton.detail)
        // Clé de tri : rang 01 (fréquentes) + longueur 0006 + libellé.
        assertEquals("010006Button", bouton.sortText)
        espace.close()
    }

    /**
     * Projet minimal portant une MINI-PLATEFORME (patron
     * SessionLspXmlTest — le moteur y lira son catalogue) ; la racine
     * source est INJECTABLE (hover/définition : une racine avec res/).
     */
    private fun projetMiniPlateforme(racineSources: java.io.File? = null): jo.codeide.lsp.model.ProjetLsp {
        val root = racineSources ?: dossierTemp.resolve("src").apply { mkdirs() }
        val plateforme = dossierTemp.resolve("platforms/android-test")
        val data = plateforme.resolve("data").apply { mkdirs() }
        data.resolve("widgets.txt").writeText(
            "Wandroid.widget.Button android.widget.TextView android.view.View java.lang.Object\n",
        )
        val values = data.resolve("res/values").apply { mkdirs() }
        values.resolve("attrs.xml").writeText(
            "<resources>" +
                "<declare-styleable name=\"TextView\"><attr name=\"text\" format=\"string\"/></declare-styleable>" +
                "</resources>",
        )
        val androidJar = plateforme.resolve("android.jar").apply { writeBytes(byteArrayOf(1)) }
        return jo.codeide.lsp.model.ProjetLsp(
            dossierTemp.path,
            listOf(
                jo.codeide.lsp.model.ModuleLsp(
                    nom = ":app",
                    type = jo.codeide.lsp.model.TypeModuleLsp.JVM,
                    variante = null,
                    sources =
                        jo.codeide.lsp.model.EnsemblesSources(
                            principal = listOf(root.path),
                            test = emptyList(),
                            generes = emptyList(),
                        ),
                    classpath =
                        jo.codeide.lsp.model
                            .ClasspathInstantane(emptyList(), "instantane"),
                    dependancesModules = emptyList(),
                    androidJar = androidJar.path,
                    ignore = false,
                    raisonIgnore = null,
                    avertissements = emptyList(),
                    empreinte = "module-app",
                ),
            ),
            "projet",
        )
    }

    @Test
    fun `hover et definition — reference projet traduite en LSP`() {
        val espace = espaceAvecEspion()
        // Racine source avec une string DÉCLARÉE (l'index y puisera).
        val root = dossierTemp.resolve("src-res").apply { mkdirs() }
        root
            .resolve("res/values")
            .apply { mkdirs() }
            .resolve("strings.xml")
            .writeText("<resources><string name=\"hello\">Salut</string></resources>")
        espace.facade.appliquerModele(projetMiniPlateforme(root), null)
        val text = "<Button android:text=\"@string/hello\""
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem("file:///res/layout/main.xml", "xml", 1, text)),
        )
        val colonne = text.indexOf("hello") + 2
        val hover =
            espace.serveur.textDocumentService
                .hover(
                    org.eclipse.lsp4j.HoverParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/layout/main.xml"),
                        org.eclipse.lsp4j.Position(0, colonne),
                    ),
                ).join()
        val contenuAttendu =
            org.eclipse.lsp4j.MarkupContent(
                org.eclipse.lsp4j.MarkupKind.PLAINTEXT,
                "string « hello » — projet, strings.xml",
            )
        assertEquals(contenuAttendu, hover?.contents?.right)
        val definition =
            espace.serveur.textDocumentService
                .definition(
                    org.eclipse.lsp4j.DefinitionParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/layout/main.xml"),
                        org.eclipse.lsp4j.Position(0, colonne),
                    ),
                ).join()
        val locations = definition.left
        assertEquals(1, locations.size)
        assertTrue(locations.single().uri.endsWith("strings.xml"))
        espace.close()
    }

    @Test
    fun `codeAction - insertion xmlns android traduite en quick-fix`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        // Layout SANS xmlns:android (attribut android: utilisé) →
        // diagnostic xml.manqueXmlnsAndroid sur la racine, quick-fix
        // d'insertion attendu (did-you-mean : mêmes tests session).
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem("file:///res/layout/main.xml", "xml", 1, "<LinearLayout android:id=\"@+id/x\"/>"),
            ),
        )
        val publication = espace.espion.recus.single()
        val manqueXmlns =
            publication.diagnostics.single { it.code.left == "xml.manqueXmlnsAndroid" }
        val actions =
            espace.serveur.textDocumentService
                .codeAction(
                    org.eclipse.lsp4j.CodeActionParams(
                        TextDocumentIdentifier("file:///res/layout/main.xml"),
                        manqueXmlns.range,
                        org.eclipse.lsp4j.CodeActionContext(listOf(manqueXmlns)),
                    ),
                ).join()
        assertEquals(1, actions.size)
        val action = actions.single().right
        assertEquals("Insérer xmlns:android sur « LinearLayout »", action.title)
        assertEquals(org.eclipse.lsp4j.CodeActionKind.QuickFix, action.kind)
        assertEquals(1, action.diagnostics.size)
        // Insertion juste APRÈS le nom de racine (fin exclusive = 13).
        val edits = action.edit.changes[publication.uri].orEmpty()
        assertEquals(1, edits.size)
        val edit = edits.single()
        assertEquals(13, edit.range.start.character)
        assertEquals(13, edit.range.end.character)
        assertEquals(
            " xmlns:android=\"http://schemas.android.com/apk/res/android\"",
            edit.newText,
        )
        espace.close()
    }

    @Test
    fun `codeAction - diagnostic non xml ignore, liste vide`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem("file:///res/layout/main.xml", "xml", 1, "<LinearLayout android:id=\"@+id/x\"/>"),
            ),
        )
        // Diagnostic d'un AUTRE serveur (code hors « xml. ») : silence.
        val etranger =
            org.eclipse.lsp4j.Diagnostic().apply {
                code =
                    org.eclipse.lsp4j.jsonrpc.messages.Either
                        .forLeft("kotlin.quelconque")
            }
        val actions =
            espace.serveur.textDocumentService
                .codeAction(
                    org.eclipse.lsp4j.CodeActionParams(
                        TextDocumentIdentifier("file:///res/layout/main.xml"),
                        org.eclipse.lsp4j.Range(
                            org.eclipse.lsp4j.Position(0, 1),
                            org.eclipse.lsp4j.Position(0, 13),
                        ),
                        org.eclipse.lsp4j.CodeActionContext(listOf(etranger)),
                    ),
                ).join()
        assertTrue(actions.isEmpty(), "aucun quick-fix pour un code étranger")
        espace.close()
    }

    @Test
    fun `shutdown puis exit - session refermee une seule fois`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.shutdown().join()
        espace.serveur.exit()
        // didChange TARDIF (entre shutdown et exit) : toléré, sans effet.
        espace.serveur.textDocumentService.didChange(
            DidChangeTextDocumentParams(
                VersionedTextDocumentIdentifier("file:///a.xml", 2),
                listOf(TextDocumentContentChangeEvent("<a/>")),
            ),
        )
        espace.close()
        assertTrue(true, "aucune exception au fil du cycle brutal")
    }

    @Test
    fun `documentSymbol - layout hierarchique rendu en DocumentSymbols LSP`() {
        val espace = espaceAvecEspion()
        val text =
            "<LinearLayout xmlns:android=\"u\" android:layout_width=\"1\" " +
                "android:layout_height=\"2\">" +
                "<TextView android:text=\"x\"/>" +
                "<Button android:id=\"@+id/b\"/>" +
                "</LinearLayout>"
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem("file:///res/layout/main.xml", "xml", 1, text)),
        )
        val symbols =
            espace.serveur.textDocumentService
                .documentSymbol(
                    org.eclipse.lsp4j.DocumentSymbolParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/layout/main.xml"),
                    ),
                ).join()
        // La racine seule — pas de « sœurs de reprise » dans un layout sain.
        assertEquals(1, symbols.size, "un seul symbole racine")
        val root = symbols.single().right
        assertEquals("LinearLayout", root.name)
        assertEquals(org.eclipse.lsp4j.SymbolKind.Module, root.kind, "RACINE → SymbolKind.Module")
        // Deux enfants : TextView + Button (tous deux VUE → SymbolKind.Class).
        assertEquals(2, root.children.size, "deux enfants déclarés")
        val noms = root.children.map { it.name }
        assertTrue(noms.contains("TextView"), "TextView présent dans l'outline")
        assertTrue(noms.contains("Button"), "Button présent dans l'outline")
        // La selectionRange est STRICTEMENT incluse dans range (spéc LSP).
        root.children.forEach { enfant ->
            assertTrue(enfant.range.start.line <= enfant.selectionRange.start.line, "selectionRange dans range")
            assertTrue(enfant.range.end.line >= enfant.selectionRange.end.line, "selectionRange dans range")
        }
        espace.close()
    }

    @Test
    fun `documentSymbol - res values enrichi de l attribut name entre crochets`() {
        val espace = espaceAvecEspion()
        val text = "<resources><string name=\"hello\">Salut</string><color name=\"bg\">#FFF</color></resources>"
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem("file:///res/values/strings.xml", "xml", 1, text)),
        )
        val symbols =
            espace.serveur.textDocumentService
                .documentSymbol(
                    org.eclipse.lsp4j.DocumentSymbolParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/values/strings.xml"),
                    ),
                ).join()
        val root = symbols.single().right
        assertEquals("resources", root.name, "racine values = <resources>")
        val noms = root.children.map { it.name }
        assertTrue(noms.contains("string[hello]"), "entrée string[name] marquée")
        assertTrue(noms.contains("color[bg]"), "entrée color[name] marquée")
        espace.close()
    }

    @Test
    fun `documentSymbol - document inconnu rend liste vide, sans exception`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        val symbols =
            espace.serveur.textDocumentService
                .documentSymbol(
                    org.eclipse.lsp4j.DocumentSymbolParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///inconnu.xml"),
                    ),
                ).join()
        assertTrue(symbols.isEmpty(), "document inconnu → outline vide")
        espace.close()
    }

    // ── XP11 — foldingRange (plan de stabilisation LSP §3.3 S2) ─────────

    @Test
    fun `foldingRange - layout multiligne rendu en FoldingRange LSP`() {
        val espace = espaceAvecEspion()
        val text =
            "<LinearLayout>\n" +
                "    <TextView android:text=\"x\"/>\n" +
                "    <Button>\n" +
                "        <TextView android:text=\"y\"/>\n" +
                "    </Button>\n" +
                "</LinearLayout>\n"
        espace.serveur.initialize(InitializeParams()).join()
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem("file:///res/layout/main.xml", "xml", 1, text)),
        )
        val plis =
            espace.serveur.textDocumentService
                .foldingRange(
                    org.eclipse.lsp4j.FoldingRangeRequestParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/layout/main.xml"),
                    ),
                ).join()
        // Deux plis : LinearLayout (lignes 0 → 5) et Button (2 → 4) —
        // les deux TextView AUTO-FERMANTES ne produisent RIEN.
        assertEquals(2, plis.size, "deux plis (racine + Button)")
        val root = plis.first()
        assertEquals(0, root.startLine, "pli racine : ligne 0")
        assertEquals(5, root.endLine, "pli racine : ligne fermante")
        val bouton = plis.last()
        assertEquals(2, bouton.startLine, "pli Button : ligne ouvrante")
        assertEquals(4, bouton.endLine, "pli Button : ligne fermante")
        espace.close()
    }

    @Test
    fun `foldingRange - pli mono-ligne non emis, document inconnu liste vide`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        // Tout sur UNE ligne : le pli racine (mono-ligne) n'est pas émis.
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(
                    "file:///res/values/strings.xml",
                    "xml",
                    1,
                    "<resources><string name=\"a\">x</string></resources>",
                ),
            ),
        )
        val plis =
            espace.serveur.textDocumentService
                .foldingRange(
                    org.eclipse.lsp4j.FoldingRangeRequestParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///res/values/strings.xml"),
                    ),
                ).join()
        assertTrue(plis.isEmpty(), "aucun pli mono-ligne (choix documenté)")
        // Document inconnu : liste vide, jamais d'exception.
        val inconnu =
            espace.serveur.textDocumentService
                .foldingRange(
                    org.eclipse.lsp4j.FoldingRangeRequestParams(
                        org.eclipse.lsp4j.TextDocumentIdentifier("file:///inconnu.xml"),
                    ),
                ).join()
        assertTrue(inconnu.isEmpty(), "document inconnu → plis vides")
        espace.close()
    }

    /** Client espion : collecte les publications de diagnostics. */
    private class EspionClient : LanguageClient {
        public val recus: CopyOnWriteArrayList<PublishDiagnosticsParams> = CopyOnWriteArrayList()

        override fun telemetryEvent(obj: Any?) {
            // Non sollicité.
        }

        override fun publishDiagnostics(params: PublishDiagnosticsParams) {
            recus.add(params)
        }

        override fun showMessage(params: MessageParams) {
            // Non sollicité.
        }

        override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(MessageActionItem())

        override fun logMessage(params: MessageParams) {
            // Non sollicité.
        }
    }

    // ── S3 : rename borné + formatage ──────────────────────────────────

    /** Ouvre [texte] au [uri] donné (didOpen complet). */
    private fun ouvrir(
        espace: Espace,
        uri: String,
        text: String,
    ) {
        espace.serveur.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "xml", 1, text)),
        )
    }

    @Test
    fun `rename borne - declarante plus-id et references des ouverts editees`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        val texte1 = "<Button android:id=\"@+id/valider\"/>"
        val uri1 = "file:///res/layout/form.xml"
        ouvrir(espace, uri1, texte1)
        val texte2 = "<Button android:id=\"@id/valider\"/>"
        val uri2 = "file:///res/layout/confirm.xml"
        ouvrir(espace, uri2, texte2)

        val position = org.eclipse.lsp4j.Position(0, texte1.indexOf("@+id/valider") + "@+id/".length)
        // prepareRename : plage du nom + placeholder.
        val prepare =
            espace.serveur.textDocumentService
                .prepareRename(
                    org.eclipse.lsp4j.PrepareRenameParams(VersionedTextDocumentIdentifier(uri1, 1), position),
                ).join()
        val result = prepare!!.second
        assertEquals("valider", result.placeholder)
        assertEquals(texte1.indexOf("valider"), result.range.start.character)
        assertEquals(texte1.indexOf("valider") + "valider".length, result.range.end.character)

        // rename : WorkspaceEdit legacy `changes` — les DEUX documents.
        val edit =
            espace.serveur.textDocumentService
                .rename(
                    org.eclipse.lsp4j.RenameParams(
                        VersionedTextDocumentIdentifier(uri1, 1),
                        position,
                        "confirmer",
                    ),
                ).join()
        val changes = edit.changes
        assertEquals(setOf(uri1, uri2), changes.keys)
        assertEquals("confirmer", changes[uri1]!!.single().newText)
        assertEquals(
            texte1.indexOf("valider"),
            changes[uri1]!!
                .single()
                .range.start.character,
        )
        assertEquals("confirmer", changes[uri2]!!.single().newText)
        espace.close()
    }

    @Test
    fun `rename sans cible - erreur typee RequestFailed`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        val uri = "file:///res/layout/main.xml"
        ouvrir(espace, uri, "<TextView android:text=\"pas une reference\"/>")
        val erreur =
            org.junit.jupiter.api.assertThrows<java.util.concurrent.CompletionException> {
                espace.serveur.textDocumentService
                    .rename(
                        org.eclipse.lsp4j.RenameParams(
                            VersionedTextDocumentIdentifier(uri, 1),
                            org.eclipse.lsp4j.Position(0, 3),
                            "x",
                        ),
                    ).join()
            }
        val cause = erreur.cause as org.eclipse.lsp4j.jsonrpc.ResponseErrorException
        assertEquals(
            org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode.RequestFailed.value,
            cause.responseError.code,
        )
        assertEquals("renommage.sansCible", (cause.responseError.data as Map<*, *>)["code"])
        espace.close()
    }

    @Test
    fun `formatting - re-indentation traduite en TextEdits LSP`() {
        val espace = espaceAvecEspion()
        espace.serveur.initialize(InitializeParams()).join()
        val uri = "file:///res/values/strings.xml"
        val desordonne = "<resources>\n<string name=\"a\">Bonjour</string>\n</resources>\n"
        ouvrir(espace, uri, desordonne)
        val edits =
            espace.serveur.textDocumentService
                .formatting(
                    org.eclipse.lsp4j.DocumentFormattingParams(
                        TextDocumentIdentifier(uri),
                        org.eclipse.lsp4j.FormattingOptions(4, true),
                    ),
                ).join()
        // Une seule édition : la ligne intérieure décalée.
        assertEquals(1, edits.size)
        assertEquals(1, edits[0].range.start.line)
        assertEquals(0, edits[0].range.start.character)
        assertEquals("    ", edits[0].newText)
        espace.close()
    }
}
