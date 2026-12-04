package jo.codeide.lsp.java.protocol

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * Fiche 054 — JavaL4BoutEnBoutTest : suite E2E multi-capacités du « lot
 * L4 » (colonne « preuve E2E » de la matrice de capacités) :
 * aller-retours LSP4J réels sur des capacités non couvertes par les
 * suites existantes — formatage du document ENTIER, références,
 * symboles de document, prepareRename+rename, surlignage d'occurrences,
 * superDefinition et decompiledSource (méthodes expérimentales).
 *
 * Fixtures du cahier : classe `T` mal indentée (`int x=1; total+=x;`),
 * `Base`/`Derivee` (redéfinition), `T`+`U` (appel inter-fichiers),
 * `java.lang.String` (binaire JDK).
 *
 * Montage : serveur réel sur un dossier @TempDir, classpath
 * android.jar réel (l'hypothèse d'environnement est VISIBLE :
 * `assumeTrue(androidJar != null)` — sans jar, tests ignorés, comme les
 * gates N2 033/036/043/044) ; `JO_TEST_JDK_HOME` (ou le runtime)
 * nourrit la source des classes binaires. Les fichiers existent sur
 * disque AVANT l'initialisation pour que la résolution du projet entier
 * se fasse (noms canoniques paquet ↔ chemin).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Fiche054BoutEnBoutL4Test {

    /**
     * La racine des fixtures (MANUELLE — motif Fiche026/066 : le champ
     * @TempDir est RÉINJECTÉ par JUnit après le @BeforeAll, sur un AUTRE
     * répertoire que le paramètre — les relectures disque post-@BeforeAll
     * (le contrat start/end du superDefinition) liraient un répertoire
     * VIDE : NoSuchElementException silencieuse).
     */
    private lateinit var directory: Path

    /** Le serveur réel de la suite (montage du cahier). */
    private var loop: LoopLocale? = null

    /** La classe T mal indentée (champ total, méthode a, corps non indentés). */
    private val sourceT = """
        package demo;

        public class T {
        int total = 0;
        void a() {
        int x=1;
        total+=x;
        }
        }
    """.trimIndent() + "\n"

    /** U : appelante(T t) contenant t.a(). */
    private val sourceU = """
        package demo;

        public class U {
            void appelante(T t) {
                t.a();
            }
        }
    """.trimIndent() + "\n"

    /** Base / Derivee (redéfinition de signaler). */
    private val sourceBase = """
        package demo;

        public class Base {
            public void signaler() {
            }
        }
    """.trimIndent() + "\n"

    private val sourceDerivee = """
        package demo;

        public class Derivee extends Base {
            @Override
            public void signaler() {
            }
        }
    """.trimIndent() + "\n"

    @BeforeAll
    fun beforeAll() {
        directory = Files.createTempDirectory("fiche054-l4")
        // Hypothèse d'environnement VISIBLE du cahier : sans android.jar,
        // les tests du lot sont IGNORÉS (gate dormante — la CI l'ouvre).
        val androidJar = jo.codeide.lsp.java.ToolsFixture.androidJar()
        assumeTrue(androidJar != null, "android.jar indisponible — lot L4 ignoré (gate visible du cahier)")

        // Les fichiers AVANT le serveur (résolution du projet entier).
        val demo = directory.resolve("demo")
        Files.createDirectories(demo)
        Files.writeString(demo.resolve("T.java"), sourceT)
        Files.writeString(demo.resolve("U.java"), sourceU)
        Files.writeString(demo.resolve("Base.java"), sourceBase)
        Files.writeString(demo.resolve("Derivee.java"), sourceDerivee)

        // Le JDK de test (JO_TEST_JDK_HOME, sinon candidats, sinon runtime)
        // nourrit l'attachement de source des classes binaires.
        val jdk = jo.codeide.lsp.java.navigation.JdkOfTest.home()

        val server = JavaLanguageServer(
            fabriqueEngine = { root ->
                root?.let {
                    jo.codeide.lsp.java.JavaEngine(
                        roots = listOf(it),
                        jars = listOfNotNull(androidJar),
                        jdkHome = jdk,
                    )
                }
            },
        )
        loop = LoopLocale(server).also { b ->
            b.start()
            b.client.initialize(
                InitializeParams().apply { rootUri = directory.toUri().toString() },
            ).get()
            b.client.initialized(InitializedParams())
        }
    }

    /** Ouvre (ou ré-ouvre) un document de la suite. */
    private fun open(name: String, text: String, version: Int = 0): TextDocumentIdentifier {
        val b = loop ?: fail("boucle absente")
        val uri = directory.resolve("demo/$name").toUri().toString()
        b.client.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(uri, "java", version, text)),
        )
        return TextDocumentIdentifier(uri)
    }

    /** La position d'un texte cherché dans une source. */
    private fun positionOf(source: String, find: String, occurrence: Int = 0): Position {
        var index = -1
        repeat(occurrence + 1) { index = source.indexOf(find, index + 1) }
        val line = source.substring(0, index).count { it == '\n' }
        val startLine = source.lastIndexOf('\n', index - 1) + 1
        return Position(line, index - startLine)
    }

    /** L'application d'éditions TextEdit à une source (reconstruction). */
    private fun apply(source: String, edits: List<TextEdit>): String {
        val lines = source.split("\n")
        fun offset(position: Position): Int =
            lines.subList(0, position.line).sumOf { it.length + 1 } + position.character
        data class Ed(val start: Int, val end: Int, val text: String)
        val converted = edits.map { Ed(offset(it.range.start), offset(it.range.end), it.newText) }
            .sortedByDescending { it.start }
        val text = StringBuilder(source)
        for (e in converted) text.replace(e.start, e.end, e.text)
        return text.toString()
    }

    /** ---------------------------------------------------------------- */

    /** formattingDocumentEntierReindenteLeCorpsMalIndenté — formatage plein document réindente le corps. */
    @Test
    fun formattingDocumentIntegerReindenteTheBodyMalIndented() {
        val document = open("T.java", sourceT)
        val params = DocumentFormattingParams()
        params.textDocument = document
        params.options = FormattingOptions(4, false) // tabulation 4, pas d'espaces d'insertion
        val edits = loop!!.client.textDocumentService.formatting(params).get()
        assertNotNull(edits, "des éditions sont produites")
        assertTrue(edits.isNotEmpty(), "éditions non vides")

        val reconstruit = apply(sourceT, edits)
        val idx = reconstruit.indexOf("int x = 1;")
        assertTrue(idx >= 0, "le texte reconstruit contient « int x = 1; »")
        val spacesBefore = reconstruit.substring(0, idx).length -
            reconstruit.substring(0, idx).lastIndexOf('\n') - 1
        assertEquals(
            8,
            spacesBefore,
            "« int x = 1; » précédé de 8 espaces — le corps de a() est réindenté (espaces autour du =)",
        )
    }

    /**
     * referencesDUneMéthodeTrouventLesAppels — références d'une méthode :
     * déclaration + appel inter-fichiers (AMENDEMENT D1 du 31/10/2026 —
     * ADR 0028). La gate « taille attendue = 1 » de la fiche d'origine
     * (parité stricte §10.4 — l'appel U.java n'était PAS rendu) est
     * INVERSÉE : la levée du confinement rend les usages MULTI-FICHIERS,
     * borne « 2 exactement ».
     */
    @Test
    fun referencesDAMethodTrouventAllCalls() {
        val t = open("T.java", sourceT)
        open("U.java", sourceU)

        val params = ReferenceParams()
        params.textDocument = t
        params.position = positionOf(sourceT, "a()")
        params.context = ReferenceContext(true) // includeDeclaration
        val references = loop!!.client.textDocumentService.references(params).get()
        assertEquals(
            2,
            references.size,
            "exactement 2 références — la déclaration (T.java) ET l'appel inter-fichiers (U.java) — amendement D1, ADR 0028",
        )
        assertEquals(
            1,
            references.count { it.uri.endsWith("demo/T.java") },
            "la DÉCLARATION vit dans T.java",
        )
        val call = references.single { it.uri.endsWith("demo/U.java") }
        // La plage de l'usage inter-fichiers est convertie avec le repère du
        // FICHIER PORTEUR (U.java) : elle pointe le JETON « a » de t.a().
        val indexA = sourceU.indexOf("t.a()") + 2 // le « a » de l'appel
        val line = sourceU.substring(0, indexA).count { it == '\n' }
        val startLine = sourceU.lastIndexOf('\n', indexA - 1) + 1
        assertEquals(
            Position(line, indexA - startLine),
            call.range.start,
            "la plage pointe le JETON « a » de t.a() dans U.java (repère du porteur, pas du document interrogé)",
        )
        assertEquals(1, call.range.end.character - call.range.start.character, "le jeton « a » seul")
    }

    /** documentSymbolRendLaClasseEtSesMembres — documentSymbol : classe + membres. */
    @Test
    fun documentSymbolRendTheClassAndSesMembers() {
        val document = open("T.java", sourceT)
        val symbols = loop!!.client.textDocumentService.documentSymbol(
            DocumentSymbolParams(document),
        ).get()
        assertEquals(1, symbols.size, "1 symbole au premier niveau (la classe T)")
        val classe = symbols[0].right
        assertNotNull(classe, "forme hiérarchique DocumentSymbol")
        assertEquals("T", classe.name, "le symbole racine est la classe T")
        assertTrue(classe.children.size >= 2, "au moins 2 enfants — trouvé : ${classe.children?.map { it.name }}")
        assertTrue(
            classe.children.any { it.name == "a" },
            "un enfant nommé « a »",
        )
    }

    /** prepareRenamePuisRenameSurUnChamp — prepareRename puis rename sur un champ. */
    @Test
    fun prepareRenameThenRenameOnUnField() {
        val document = open("T.java", sourceT)
        val service = loop!!.client.textDocumentService
        val positionTotal = positionOf(sourceT, "total")

        // prepareRename : résultat non-null (le champ est renommable, forme plage).
        val preparation = service.prepareRename(
            PrepareRenameParams(document, positionTotal),
        ).get()
        assertNotNull(preparation, "prepareRename rend un résultat non-null")
        // La forme plage ({range, placeholder}) — côté du Either3.
        val forme = preparation.second
        assertNotNull(forme, "forme {range, placeholder} (le champ est renommable)")
        assertNotNull(forme.range, "la plage du jeton est non-null")
        assertEquals("total", forme.placeholder, "le placeholder est le nom actuel")

        // rename de « total » en « cumul » : WorkspaceEdit avec des éditions
        // pour l'URI du document courant, au moins 2 (déclaration + usages).
        val edit = service.rename(
            RenameParams(document, positionTotal, "cumul"),
        ).get()
        assertNotNull(edit, "rename rend un WorkspaceEdit")
        val changes = edit.changes
        assertNotNull(changes, "forme changes (le client n'annonce pas documentChanges)")
        val edits = changes[document.uri]
        assertNotNull(edits, "des éditions pour l'URI du document courant")
        assertTrue(
            edits.size >= 2,
            "au moins 2 éditions (déclaration + usages, dont total+=x) — trouvé : ${edits.size}",
        )
    }

    /**
     * documentHighlightDUnChampDéclarationEtUsages — surlignage : déclaration
     * + usage, genres VERROUILLÉS (V-E, G-026) : la déclaration
     * (`int total = 0`) est une ÉCRITURE (DocumentHighlightKind 3) et
     * `total+=x` — affectation COMPOSÉE — est une ÉCRITURE elle aussi (le
     * genre LSP est unique par plage : l'écriture domine, la lecture
     * implicite d'une composée relève du data flow, pas du surlignage).
     * Amendement V-E : la fiche d'origine décrivait l'usage « lecture » —
     * comportement vendored amendé au niveau de la référence (ADR 0028 (b)).
     */
    @Test
    fun documentHighlightDUnFieldDeclarationAndUsages() {
        val document = open("T.java", sourceT)
        val surlignages = loop!!.client.textDocumentService.documentHighlight(
            DocumentHighlightParams(document, positionOf(sourceT, "total")),
        ).get()
        assertEquals(
            2,
            surlignages.size,
            "exactement 2 occurrences surlignées — la déclaration et l'usage total+=x",
        )
        val sorted = surlignages.sortedBy { it.range.start.line }
        assertEquals(
            3,
            sorted[0].kind.value,
            "la déclaration (int total = 0) est une ÉCRITURE — DocumentHighlightKind.Write",
        )
        assertEquals(
            3,
            sorted[1].kind.value,
            "total+=x est une ÉCRITURE (affectation composée — amendement V-E/G-026)",
        )
    }

    /** superDefinitionDuneRedéfinitionTrouveLaMéthodeDeBase — super sur une redéfinition. */
    @Test
    fun superDefinitionDuneRedefinitionFoundTheMethodOfBase() {
        val document = open("Derivee.java", sourceDerivee)
        // Le caret au milieu du nom « signaler() » de la redéfinition.
        val positionSignal = positionOf(sourceDerivee, "signaler")
            .let { Position(it.line, it.character + "signaler".length / 2) }
        val targets = loop!!.experimental.superDefinition(
            org.eclipse.lsp4j.TextDocumentPositionParams(document, positionSignal),
        ).get()
        assertEquals(1, targets.size, "exactement 1 cible (GO TO « Super », méthode expérimentale)")
        assertTrue(
            targets[0].path.endsWith("Base.java"),
            "le chemin se termine par Base.java — la méthode de BASE est la cible — trouvé : ${targets[0].path}",
        )
        // Contrat de sérialisation du vendored (INTEGRATION-CODEIDE §2) :
        // {path, start, end, label} — miroir exact du client cel-lsp. La
        // cible transporte la plage du NOM déclaré DANS la source cible.
        assertTrue(
            targets[0].start < targets[0].end,
            "la plage du nom est bien formée (${targets[0].start} < ${targets[0].end})",
        )
        val extracted = runCatching {
            Files.readString(directory.resolve("demo/Base.java")).substring(targets[0].start, targets[0].end)
        }.getOrDefault("<hors-bornes>")
        assertEquals(
            "signaler",
            extracted,
            "start/end délimitent le JETON « signaler » dans Base.java (contrat vendord, miroir cel-lsp)",
        )
        assertEquals(
            "signaler  ·  Base",
            targets[0].label,
            "libellé picker exact « signaler  ·  Base » (deux espaces autour du séparateur)",
        )
    }

    /** decompiledSourceSurUneClasseDuJdkRendLaSource — decompiledSource sur un FQCN du JDK. */
    @Test
    fun decompiledSourceOnAClassOfJdkRendTheSource() {
        open("T.java", sourceT)
        // Scénario de production : la définition a répondu
        // jdt://decompiled/java.lang.String — le client demande la source.
        val response = loop!!.experimental.decompiledSource(
            ParamsFqcnRpc("java.lang.String"),
        ).get()
        assertNotNull(response, "réponse non-null")
        assertNotNull(response.source, "champ source non-null")
        assertTrue(
            response.source!!.isNotBlank(),
            "source non vide (blank)",
        )
        assertTrue(
            "String" in response.source!!,
            "la source du JDK (attachée ou décompilée) contient « String »",
        )
    }

    /**
     * usagesGroupesParFichier — le RPC maison sert les usages GROUPÉS PAR
     * FICHIER avec le plafond honnête annoncé (vague V-E — ADR 0028 (e)).
     * Un groupe par porteur, déclaration incluse et signalée, offsets
     * ABSOLUS du texte porteur, total exact même sous le plafond.
     */
    @Test
    fun usagesGroupesPerFile() {
        val t = open("T.java", sourceT)
        open("U.java", sourceU)

        val response = loop!!.experimental.usagesGroupes(
            org.eclipse.lsp4j.TextDocumentPositionParams(t, positionOf(sourceT, "a()")),
        ).get()

        assertEquals(2, response.total, "le TOTAL EXACT : déclaration + appel inter-fichiers")
        assertEquals(2, response.rendered, "les 2 usages sont rendus (sous le plafond)")
        assertFalse(response.tronque, "aucune troncature sous le plafond")
        assertEquals(CAP_USAGES_RENDERED, response.cap, "le plafond annoncé est celui de la capability x-codeide.usages")
        assertEquals(2, response.groupes.size, "un groupe par fichier porteur (T.java + U.java)")

        val groupeT = response.groupes.single { it.path.endsWith("demo/T.java") }
        val groupeU = response.groupes.single { it.path.endsWith("demo/U.java") }
        assertEquals(1, groupeT.usages.size, "la déclaration seule dans T.java")
        assertTrue(groupeT.usages[0].isDeclaration, "la DÉCLARATION est incluse et signalée (racine de la vue)")
        assertEquals(1, groupeU.usages.size, "l'appel seul dans U.java")
        assertFalse(groupeU.usages[0].isDeclaration, "l'appel de U.java n'est pas une déclaration")

        // Les offsets désignent le JETON « a » dans le TEXTE DU PORTEUR
        // (convention CibleSuperRpc : offsets absolus, jamais ligne/colonne).
        val textU = Files.readString(directory.resolve("demo/U.java"))
        assertEquals(
            "a",
            textU.substring(groupeU.usages[0].start, groupeU.usages[0].end),
            "start/end délimitent le JETON « a » de t.a() dans U.java",
        )
        val textT = Files.readString(directory.resolve("demo/T.java"))
        assertEquals(
            "a",
            textT.substring(groupeT.usages[0].start, groupeT.usages[0].end),
            "start/end délimitent le JETON « a » de la déclaration dans T.java",
        )
    }
}
