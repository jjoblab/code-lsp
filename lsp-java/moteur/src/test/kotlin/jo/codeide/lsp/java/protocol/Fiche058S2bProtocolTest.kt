package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.eclipse.lsp4j.CallHierarchyIncomingCallsParams
import org.eclipse.lsp4j.CallHierarchyItem
import org.eclipse.lsp4j.CallHierarchyOutgoingCallsParams
import org.eclipse.lsp4j.CallHierarchyPrepareParams
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentOnTypeFormattingParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 058 — JavaS2bProtocoleTest : lot S2-b « confort structurel
 * restant » : protocole bout-en-bout à travers le serveur réel —
 * `selectionRange` (chaîne strictement croissante), `onTypeFormatting`
 * (« } » reformate le bloc fermé seul), `codeLens` (une lens par
 * déclaration + `resolve` avec comptage de références), hiérarchies de
 * types et d'appels, `filterText` de complétion (I12) et garde lifecycle
 * I2 (rejets avant initialize).
 *
 * Montage SANS classpath (fichiers sources écrits sur disque avant
 * création du serveur) — aucun android.jar requis. La position du
 * déclencheur onTypeFormatting pointe SUR le caractère tapé (le contrat
 * moteur N4 verrouille `source[offset] == déclencheur` ; le caractère
 * étranger → no-op).
 */
class Fiche058S2bProtocolTest {

    @TempDir
    lateinit var directory: Path

    /** La classe T mal indentée (deux méthodes, corps non indentés). */
    private val sourceT = """
        package demo;

        public class T {
        void a() {
        int x=1;
        }
        void b() {
        int y=2;
        }
        }
    """.trimIndent() + "\n"

    /** CLBase isolée (classe + méthode utilise — ligne ≥ 3, cahier). */
    private val sourceClBase = """
        package demo;

        public class CLBase {

            // La méthode ciblée par la lentille.
            public void utilise(int n) {
                return n;
            }
        }
    """.trimIndent() + "\n"

    /** Base (déclare utilise — ligne ≥ 3 pour la lentille). */
    private val sourceBase = """
        package demo;

        public class Base {

            // La méthode comptée par la lentille.
            public void utilise(int n) {
            }
        }
    """.trimIndent() + "\n"

    /** Appelant (appelle b.utilise(3)). */
    private val sourceCaller = """
        package demo;

        public class Appelant {
            public void declenche() {
                Base b = new Base();
                b.utilise(3);
            }
        }
    """.trimIndent() + "\n"

    /** Base2 / Enfant2 (héritage). */
    private val sourceBase2 = """
        package demo;

        public class Base2 {
        }
    """.trimIndent() + "\n"

    private val sourceEnfant2 = """
        package demo;

        public class Enfant2 extends Base2 {
        }
    """.trimIndent() + "\n"

    /** CHA (l'appelant de la hiérarchie d'appels). */
    private val sourceCha = """
        package demo;

        public class CHA {
            public void declenche() {
                Base b = new Base();
                b.utilise(3);
            }
        }
    """.trimIndent() + "\n"

    /** FT (source de l'appelant — complétion juste après « b. »). */
    private val sourceFt = """
        package demo;

        public class FT {
            public void declenche() {
                Base b = new Base();
                b.
            }
        }
    """.trimIndent() + "\n"

    /** Un serveur réel sur le dossier (moteur nu, sans classpath). */
    private fun serverOnDirectory(): JavaLanguageServer = JavaLanguageServer(
        fabriqueEngine = { root -> root?.let { jo.codeide.lsp.java.JavaEngine(roots = listOf(it)) } },
    )

    /** Monte la boucle + initialise le serveur sur le dossier. */
    private fun loopPrete(): LoopLocale {
        val loop = LoopLocale(serverOnDirectory())
        loop.start()
        loop.client.initialize(
            InitializeParams().apply { rootUri = directory.toUri().toString() },
        ).get()
        loop.client.initialized(InitializedParams())
        return loop
    }

    /** Écrit un fichier sous le dossier (noms canoniques). */
    private fun write(name: String, text: String): Path {
        val file = directory.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        return file
    }

    /** Ouvre un document du dossier (didOpen version 0). */
    private fun open(loop: LoopLocale, file: Path, text: String) {
        loop.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(file.toUri().toString(), "java", 0, text)),
        )
    }

    /** La position LSP d'un texte cherché dans une source. */
    private fun positionOf(source: String, find: String, occurrence: Int = 0): Position {
        var index = -1
        repeat(occurrence + 1) { index = source.indexOf(find, index + 1) }
        val line = source.substring(0, index).count { it == '\n' }
        val startLine = source.lastIndexOf('\n', index - 1) + 1
        return Position(line, index - startLine)
    }

    /** ---------------------------------------------------------------- */

    /** capabilitiesS2bDeclarees — capabilities S2-b annoncées. */
    @Test
    fun capabilitiesS2bDeclarees() {
        val loop = LoopLocale(serverOnDirectory())
        loop.start()
        val capabilities = loop.client.initialize(
            InitializeParams().apply { rootUri = directory.toUri().toString() },
        ).get().capabilities

        assertEquals(true, capabilities.selectionRangeProvider.left, "selectionRangeProvider booléen TRUE (gauche)")

        val frappe = capabilities.documentOnTypeFormattingProvider
        assertNotNull(frappe, "documentOnTypeFormattingProvider non-null")
        assertEquals("}", frappe.firstTriggerCharacter, "premier déclencheur « } »")
        assertTrue(
            frappe.moreTriggerCharacter.contains(";"),
            "« ; » présent dans moreTriggerCharacter — trouvé : ${frappe.moreTriggerCharacter}",
        )

        val lenses = capabilities.codeLensProvider
        assertNotNull(lenses, "codeLensProvider non-null")
        assertEquals(true, lenses.resolveProvider, "resolveProvider TRUE")

        assertEquals(true, capabilities.callHierarchyProvider.left, "callHierarchyProvider booléen TRUE (gauche)")
        assertEquals(true, capabilities.typeHierarchyProvider.left, "typeHierarchyProvider booléen TRUE (gauche)")
    }

    /** selectionRangeChaineCroissanteBoutEnBout — chaîne de plages strictement croissante. */
    @Test
    fun selectionRangeChainCroissanteBoutEnBout() {
        val file = write("demo/T.java", sourceT)
        val loop = loopPrete()
        open(loop, file, sourceT)

        val params = SelectionRangeParams()
        params.textDocument = TextDocumentIdentifier(file.toUri().toString())
        params.positions = listOf(positionOf(sourceT, "int y=2;"))
        val chains = loop.client.textDocumentService.selectionRange(params).get()
        assertEquals(1, chains.size, "exactement 1 réponse (autant que de positions demandées)")

        // En descendant la chaîne parent : plages non vides, longueur
        // STRICTEMENT croissante, profondeur ≥ 4.
        var level = chains[0]
        var depth = 0
        var lengthPrevious = -1
        while (true) {
            val range = level.range
            val length = lengthOf(range)
            assertTrue(length > 0, "chaque plage est non vide (niveau $depth)")
            assertTrue(
                length > lengthPrevious,
                "longueur STRICTEMENT croissante au niveau $depth : $length après $lengthPrevious",
            )
            lengthPrevious = length
            depth++
            level = level.parent ?: break
        }
        assertTrue(depth >= 4, "la profondeur atteinte est ≥ 4 niveaux — trouvée : $depth")
    }

    /** La longueur (en caractères) d'une plage LSP. */
    private fun lengthOf(range: Range): Int {
        val start = range.start.line * 100_000 + range.start.character
        val end = range.end.line * 100_000 + range.end.character
        return end - start
    }

    /** onTypeFormattingAccoladeReformateLeBlocSeulement — « } » reformate le bloc seul. */
    @Test
    fun onTypeFormattingBraceReformateTheBlocOnly() {
        val file = write("demo/TF.java", sourceT)
        val loop = loopPrete()
        open(loop, file, sourceT)

        // La position DU « } » fermant la méthode b() (le contrat moteur
        // verrouille le caractère À la position ; le caret de l'éditeur
        // se retrouve juste après la frappe).
        val positionClosingB = positionOf(sourceT, "int y=2;")
            .let { Position(it.line + 1, 0) } // la ligne après le corps de b
        val params = DocumentOnTypeFormattingParams(
            TextDocumentIdentifier(file.toUri().toString()),
            org.eclipse.lsp4j.FormattingOptions(4, false),
            positionClosingB,
            "}",
        )
        val edits = loop.client.textDocumentService.onTypeFormatting(params).get()
        assertNotNull(edits, "la liste d'éditions est non-null")
        assertTrue(edits.isNotEmpty(), "éditions non vides")

        // Le texte reconstruit : « int y = 2; » formaté, « int x=1; » intact.
        val reconstruit = apply(sourceT, edits)
        assertTrue(
            "int y = 2;" in reconstruit,
            "« int y = 2; » (bloc b) est formaté — reconstruit : $reconstruit",
        )
        assertTrue(
            "int x=1;" in reconstruit,
            "« int x=1; » (méthode a, hors bloc) reste intact",
        )
    }

    /** Application d'éditions TextEdit LSP à une source. */
    private fun apply(source: String, edits: List<org.eclipse.lsp4j.TextEdit>): String {
        val lines = source.split("\n")
        fun offset(position: Position): Int =
            lines.subList(0, position.line).sumOf { it.length + 1 } + position.character
        data class Edit(val start: Int, val end: Int, val text: String)
        val converted = edits.map { Edit(offset(it.range.start), offset(it.range.end), it.newText) }
            .sortedByDescending { it.start }
        val text = StringBuilder(source)
        for (e in converted) {
            text.replace(e.start, e.end, e.text)
        }
        return text.toString()
    }

    /** onTypeFormattingCaractereEtrangerAucuneEdition — caractère inattendu → no-op. */
    @Test
    fun onTypeFormattingCaractereEtrangerNoneEdit() {
        val file = write("demo/TF.java", sourceT)
        val loop = loopPrete()
        open(loop, file, sourceT)
        // Position 0 : le caractère à cet offset (« p » de public) n'est
        // pas « } ».
        val params = DocumentOnTypeFormattingParams(
            TextDocumentIdentifier(file.toUri().toString()),
            org.eclipse.lsp4j.FormattingOptions(4, false),
            Position(0, 0),
            "}",
        )
        val edits = loop.client.textDocumentService.onTypeFormatting(params).get()
        assertNotNull(edits, "liste non-null")
        assertTrue(edits.isEmpty(), "liste d'éditions VIDE (aucune action)")
    }

    /** codeLensParDeclarationResolveCompte — lens par déclaration, resolve paresseux. */
    @Test
    fun codeLensPerDeclarationResolveCompte() {
        // Serveur ISOLÉ : SEUL CLBase.java sous la racine.
        val file = write("demo/CLBase.java", sourceClBase)
        val loop = loopPrete()
        open(loop, file, sourceClBase)

        val lenses = loop.client.textDocumentService.codeLens(
            CodeLensParams(TextDocumentIdentifier(file.toUri().toString())),
        ).get()
        assertEquals(2, lenses.size, "exactement 2 lenses (une par déclaration : classe + méthode)")

        // La lens brute n'a PAS encore de commande (resolve paresseux).
        assertTrue(
            lenses.all { it.command == null },
            "la lens brute n'a PAS encore de commande — trouvé : ${lenses.map { it.command }}",
        )

        // La lens de la MÉTHODE (ligne ≥ 3) résolue : « 0 référence ».
        val lensMethod = lenses.first { it.range.start.line >= 3 }
        val resolved = loop.client.textDocumentService.resolveCodeLens(lensMethod).get()
        assertNotNull(resolved.command, "la lens résolue porte une commande")
        assertEquals("0 référence", resolved.command.title, "titre exact « 0 référence » (projet isolé)")
    }

    /** codeLensCompteLesReferencesMultiFichiers — comptage multi-fichiers, déclaration exclue. */
    @Test
    fun codeLensCompteAllReferencesMultiFiles() {
        // Serveur isolé : Base + Appelant AUSSI sur disque (noms canoniques).
        val base = write("demo/Base.java", sourceBase)
        write("demo/Appelant.java", sourceCaller)
        val loop = loopPrete()
        // Base OUVERT, Appelant seulement sur disque.
        open(loop, base, sourceBase)

        val lenses = loop.client.textDocumentService.codeLens(
            CodeLensParams(TextDocumentIdentifier(base.toUri().toString())),
        ).get()
        val lensMethod = lenses.first { it.range.start.line >= 3 }
        val resolved = loop.client.textDocumentService.resolveCodeLens(lensMethod).get()
        assertEquals(
            "1 référence",
            resolved.command.title,
            "titre exactement « 1 référence » — l'appel b.utilise(3) du fichier non ouvert est compté (overlay PUIS disque), la déclaration est exclue",
        )
    }

    /** typeHierarchyPrepareSupertypesSubtypes — prepare/supertypes/subtypes. */
    @Test
    fun typeHierarchyPrepareSupertypesSubtypes() {
        val base2 = write("demo/Base2.java", sourceBase2)
        val enfant2 = write("demo/Enfant2.java", sourceEnfant2)
        val loop = loopPrete()
        open(loop, base2, sourceBase2)
        open(loop, enfant2, sourceEnfant2)

        // prepare sur la référence « extends Base2 » (fichier Enfant2).
        val prepareReference = TypeHierarchyPrepareParams(
            TextDocumentIdentifier(enfant2.toUri().toString()),
            positionOf(sourceEnfant2, "Base2"),
        )
        val itemsReference = loop.client.textDocumentService.prepareTypeHierarchy(prepareReference).get()
        assertEquals(1, itemsReference.size, "1 élément (la référence « extends Base2 »)")
        assertEquals("Base2", itemsReference[0].name, "l'élément rendu est « Base2 »")
        assertTrue(
            itemsReference[0].uri.endsWith("Base2.java"),
            "localisé dans SA source (Base2.java) — trouvé : ${itemsReference[0].uri}",
        )

        // prepare sur « Enfant2 » (sa propre déclaration) → supertypes.
        val prepareChild = TypeHierarchyPrepareParams(
            TextDocumentIdentifier(enfant2.toUri().toString()),
            positionOf(sourceEnfant2, "Enfant2"),
        )
        val child = loop.client.textDocumentService.prepareTypeHierarchy(prepareChild).get()
        assertEquals(1, child.size, "prepare sur Enfant2 : 1 élément")
        val supertypes = loop.client.textDocumentService.typeHierarchySupertypes(
            TypeHierarchySupertypesParams(child[0]),
        ).get()
        assertEquals(1, supertypes.size, "supertypes de Enfant2 = exactement 1")
        assertEquals("Base2", supertypes[0].name, "le supertype est « Base2 »")

        // subtypes de l'élément Base2 préparé.
        val subtypes = loop.client.textDocumentService.typeHierarchySubtypes(
            TypeHierarchySubtypesParams(itemsReference[0]),
        ).get()
        assertEquals(1, subtypes.size, "subtypes de Base2 = exactement 1 (balayage des racines sources)")
        assertEquals("Enfant2", subtypes[0].name, "le subtype est « Enfant2 »")
    }

    /** typeHierarchyPasDeTypeAuCaretListeVide — caret sans type : englobant ou vide. */
    @Test
    fun typeHierarchyPasOfTypeAuCaretListVide() {
        val base2 = write("demo/Base2.java", sourceBase2)
        val enfant2 = write("demo/Enfant2.java", sourceEnfant2)
        val loop = loopPrete()
        open(loop, enfant2, sourceEnfant2)

        // Caret dans le corps VIDE de la classe (juste après « { ») : le
        // type ENGLOBANT compte — 1 élément « Enfant2 ».
        val bodyVide = loop.client.textDocumentService.prepareTypeHierarchy(
            TypeHierarchyPrepareParams(
                TextDocumentIdentifier(enfant2.toUri().toString()),
                positionOf(sourceEnfant2, "Base2 {").let { Position(it.line, it.character + "Base2 {".length) },
            ),
        ).get()
        assertEquals(1, bodyVide.size, "corps vide → 1 élément (le type ENGLOBANT compte)")
        assertEquals("Enfant2", bodyVide[0].name, "l'englobant est « Enfant2 »")

        // Caret sur « package » (avant toute classe) : liste VIDE.
        val beforeAll = loop.client.textDocumentService.prepareTypeHierarchy(
            TypeHierarchyPrepareParams(
                TextDocumentIdentifier(enfant2.toUri().toString()),
                Position(0, 2),
            ),
        ).get()
        assertEquals(0, beforeAll.size, "sur « package » → liste VIDE (aucun type référencé ni englobant)")
    }

    /** callHierarchyPrepareIncomingOutgoing — hiérarchie d'appels complète. */
    @Test
    fun callHierarchyPrepareIncomingOutgoing() {
        val base = write("demo/Base.java", sourceBase)
        val cha = write("demo/CHA.java", sourceCha)
        val loop = loopPrete()
        open(loop, cha, sourceCha)

        // prepare sur l'APPEL « b.utilise(3) » : rend la DÉCLARATION.
        val prepareCall = CallHierarchyPrepareParams(
            TextDocumentIdentifier(cha.toUri().toString()),
            positionOf(sourceCha, "utilise"),
        )
        val targets = loop.client.textDocumentService.prepareCallHierarchy(prepareCall).get()
        assertEquals(1, targets.size, "1 élément")
        assertEquals("utilise", targets[0].name, "le prepare sur l'APPEL rend « utilise » (la DÉCLARATION)")
        assertTrue(
            targets[0].uri.endsWith("Base.java"),
            "localisé dans Base.java — trouvé : ${targets[0].uri}",
        )

        // incoming : exactement 1 appelant « declenche » avec 1 site.
        val incoming = loop.client.textDocumentService.callHierarchyIncomingCalls(
            CallHierarchyIncomingCallsParams(targets[0]),
        ).get()
        assertEquals(1, incoming.size, "incoming = exactement 1 appelant")
        assertEquals("declenche", incoming[0].from.name, "l'appelant est « declenche »")
        assertEquals(1, incoming[0].fromRanges.size, "exactement 1 site d'appel (fromRanges)")

        // prepare sur « declenche() » puis outgoing : 1 cible source.
        val prepareTriggered = CallHierarchyPrepareParams(
            TextDocumentIdentifier(cha.toUri().toString()),
            positionOf(sourceCha, "declenche"),
        )
        val triggered = loop.client.textDocumentService.prepareCallHierarchy(prepareTriggered).get()
        assertEquals(1, triggered.size, "prepare sur declenche : 1 élément")
        val outgoing = loop.client.textDocumentService.callHierarchyOutgoingCalls(
            CallHierarchyOutgoingCallsParams(triggered[0]),
        ).get()
        assertEquals(1, outgoing.size, "outgoing de declenche = exactement 1 cible (les binaires sont écartées)")
        assertEquals("utilise", outgoing[0].to.name, "la cible source est « utilise »")
        assertTrue(outgoing[0].to.uri.endsWith("Base.java"), "la cible est localisée dans SA déclaration")
    }

    /** completionPorteFilterTextAligneSurLeLabel — filterText = label (I12). */
    @Test
    fun completionGateFilterTextAlignedOnTheLabel() {
        val base = write("demo/Base.java", sourceBase)
        val ft = write("demo/FT.java", sourceFt)
        val loop = loopPrete()
        open(loop, ft, sourceFt)

        // Requête juste après « b. » (membres de Base).
        val positionAfterPoint = positionOf(sourceFt, "b.")
            .let { Position(it.line, it.character + 2) }
        val params = org.eclipse.lsp4j.CompletionParams()
        params.textDocument = TextDocumentIdentifier(ft.toUri().toString())
        params.position = positionAfterPoint
        val response = loop.client.textDocumentService.completion(params).get()
        val list = response.right
        assertNotNull(list, "une CompletionList (forme droite)")
        assertTrue(list.items.isNotEmpty(), "liste non vide (membres de Base)")

        // CHAQUE item porte un filterText non-null strictement ÉGAL à son label.
        for (item in list.items) {
            assertNotNull(item.filterText, "filterText non-null pour « ${item.label} »")
            assertEquals(
                item.label,
                item.filterText,
                "filterText strictement ÉGAL au label pour « ${item.label} »",
            )
        }
    }

    /** requetesAvantInitialisationRejetees — garde I2 sur les 5 requêtes S2-b. */
    @Test
    fun requestsBeforeInitialisationRejetees() {
        val server = serverOnDirectory()
        val loop = LoopLocale(server)
        loop.start()
        // Serveur NON initialisé : cinq requêtes successives.
        val fictif = directory.resolve("demo/Fictif.java").toUri().toString()
        val service = loop.client.textDocumentService

        val requests: List<() -> java.util.concurrent.CompletableFuture<*>> = listOf(
            {
                val p = SelectionRangeParams()
                p.textDocument = TextDocumentIdentifier(fictif)
                p.positions = listOf(Position(0, 0))
                service.selectionRange(p)
            },
            {
                val p = DocumentOnTypeFormattingParams(
                    TextDocumentIdentifier(fictif),
                    org.eclipse.lsp4j.FormattingOptions(4, false),
                    Position(0, 0),
                    "}",
                )
                service.onTypeFormatting(p)
            },
            { service.codeLens(CodeLensParams(TextDocumentIdentifier(fictif))) },
            {
                service.prepareTypeHierarchy(
                    TypeHierarchyPrepareParams(TextDocumentIdentifier(fictif), Position(0, 0)),
                )
            },
            {
                service.prepareCallHierarchy(
                    CallHierarchyPrepareParams(TextDocumentIdentifier(fictif), Position(0, 0)),
                )
            },
        )
        for ((index, request) in requests.withIndex()) {
            try {
                request().get()
                fail("la requête $index devait être rejetée (garde lifecycle I2)")
            } catch (e: ExecutionException) {
                val response = e.cause as? ResponseErrorException
                    ?: fail("requête $index : la cause devait être ResponseErrorException — trouvé : ${e.cause}")
                assertEquals(
                    -32002,
                    response.responseError?.code,
                    "requête $index : ServerNotInitialized (-32002)",
                )
            }
        }
    }
}
