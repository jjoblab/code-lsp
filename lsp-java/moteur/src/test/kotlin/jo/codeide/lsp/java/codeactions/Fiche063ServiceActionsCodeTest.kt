package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.IndexNames
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Fiche 063 — CodeActionServiceTest : les quick-fixes à ÉDITS RÉELS
 * ([ServiceActionsCode]) — suppression d'import inutilisé (ligne entière),
 * insertion du point-virgule manquant, suppression prudente des
 * déclarations inutilisées, « Entourer avec try-catch » / « Déclarer
 * throws » sur exception non gérée, « Insérer un cast » vers le type
 * attendu, et « Importer X (fqn) » depuis l'index.
 *
 * Deux montages (fiche 063) :
 *  - **service TEXTE pur** (sans environnement — fixes sans index) : la
 *    note de réécriture de la fiche est appliquée — les fixes texte sont
 *    DÉTACHÉS de la dépendance SDK, le banc s'exécute partout ;
 *  - **service AVEC INDEX** : la réécriture requalifie le montage
 *    « jrt du JDK + android.jar » en **index factice PRÊT** (convention
 *    fiche 032 du même module : java.util.List côté plateforme,
 *    java.awt.List côté android.jar, java.lang.String côté java.lang) —
 *    les invariants du service (candidats, exclusions, insertion pure)
 *    sont indépendants de la plateforme ; le port contre le VRAI index
 *    disque relève de la couche d'intégration (:testing, ADR 0008).
 *
 * Diagnostics SYNTHÉTIQUES (montage du cahier) : plage + sévérité ERROR +
 * code « &lt;ID ecj&gt; » + arguments structurés — le dispatch ID-FIRST ne
 * lit JAMAIS le message.
 */
class Fiche063ServiceActionsCodeTest {

    private companion object {

        lateinit var SERVICE_TEXT: ServiceActionsCode
        lateinit var SERVICE_INDEX: ServiceActionsCode

        /** Index factice PRÊT : plateforme (java.util), android.jar (java.awt), java.lang. */
        private class IndexPlateforme : IndexNames {
            private val fqcnPerName = mapOf(
                "List" to listOf("java.util.List", "java.awt.List"),
                "String" to listOf("java.lang.String"),
            )

            override fun isPret(): Boolean = true

            override fun addObserverPret(observer: () -> Unit) {
                observer() // exécution immédiate (contrat des index factices).
            }

            override fun jarOf(fqcn: String): String? = null

            override fun namesPerPrefix(prefix: String, limit: Int): List<String> =
                fqcnPerName.keys.filter { it.startsWith(prefix) }.take(limit)

            override fun fqnsForSimpleName(name: String): List<String> = fqcnPerName[name] ?: emptyList()

            override fun isPkg(pkg: String): Boolean = false

            override fun subPkgsDirects(pkg: String): List<String> = emptyList()

            override fun typesInPkg(pkg: String): List<String> = emptyList()

            override fun membersStatic(fqcn: String): List<String> = emptyList()
        }

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        /** Un diagnostic synthétique du cahier : ERROR + code ID + plage + arguments structurés. */
        fun diagnostic(
            id: Long,
            arguments: List<String>,
            start: Int,
            end: Int,
            message: String = "synthétique",
        ): Diagnostic = Diagnostic(
            severity = Severity.ERROR,
            message = message,
            range = TextRange(start, end),
            code = id.toString(),
            arguments = arguments,
        )

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            SERVICE_TEXT = ServiceActionsCode()
            SERVICE_INDEX = ServiceActionsCode(
                JavaEngine(emptyList(), emptyList(), null, "17", null, IndexPlateforme()),
            )
        }
    }

    // ---- 1. unusedImportDeletesWholeLine -------------------------------- //

    @Test
    fun `unusedImportDeletesWholeLine`() {
        val source = """
            package demo;

            import java.util.List;
            import java.util.ArrayList;

            class A { }
        """.trimIndent()
        val start = offsetOf(source, "import java.util.List;")
        val diagnostic = diagnostic(268435844L, listOf("java.util.List"), start, start + 7)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val suppressions = actions.filter { it.kind == "quickfix.remove.import" }
        assertEquals(1, suppressions.size, "une action quickfix.remove.import")
        assertEquals(1, suppressions[0].edits.size, "exactement 1 édition (borne de la fiche)")
        val fixed = suppressions[0].preview(source)
        assertTrue(!fixed.contains("import java.util.List;"), "la ligne d'import entière a disparu")
        assertTrue(fixed.contains("import java.util.ArrayList;"), "l'autre import survit")
    }

    // ---- 2. unusedImportNotOfferedOutsideImportLine --------------------- //

    @Test
    fun `unusedImportNotOfferedOutsideImportLine`() {
        val source = "class A { void m() { int List = 0; } }"
        val start = offsetOf(source, "int List")
        val diagnostic = diagnostic(268435844L, listOf("List"), start, start + 8)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        assertEquals(0, actions.count { it.kind == "quickfix.remove.import" }, "aucune suppression hors ligne d'import")
    }

    // ---- 3. missingSemiInsertedAtLineEnd -------------------------------- //

    @Test
    fun `missingSemiInsertedAtLineEnd`() {
        val source = "class A { void m() { int x = 5 } }"
        val start = offsetOf(source, "5")
        val diagnostic = diagnostic(1610612960L, listOf("5"), start, start + 1)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val semicolons = actions.filter { it.kind == "quickfix.semicolon" }
        assertEquals(1, semicolons.size, "une action quickfix.semicolon")
        val fixed = semicolons[0].preview(source)
        assertTrue(fixed.contains("int x = 5;"), "le « ; » se retrouve en fin d'instruction")
    }

    // ---- 4. unusedLocalDeclarationDeleted ------------------------------- //

    @Test
    fun `unusedLocalDeclarationDeleted`() {
        val source = """
            class A {
                void m() {
                    int unused = 5;
                    int suivante = 2;
                }
            }
        """.trimIndent()
        val start = offsetOf(source, "unused")
        val diagnostic = diagnostic(536870973L, listOf("unused"), start, start + 6)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val suppressions = actions.filter { it.kind == "quickfix.remove.unused" }
        assertEquals(1, suppressions.size, "une action quickfix.remove.unused")
        val fixed = suppressions[0].preview(source)
        assertTrue(!fixed.contains("unused"), "la déclaration disparaît")
        assertTrue(fixed.contains("int suivante = 2;"), "l'instruction suivante survit")
    }

    // ---- 5. multiFragmentDeclarationIsLeftAlone ------------------------- //

    @Test
    fun `multiFragmentDeclarationIsLeftAlone`() {
        val source = "class A { void m() { int a = 1, b = 2; System.out.println(a + b); } }"
        val start = offsetOf(source, "b = 2")
        val diagnostic = diagnostic(536870973L, listOf("b"), start, start + 1)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        assertEquals(0, actions.count { it.kind == "quickfix.remove.unused" }, "multi-fragments intact (variable sœur)")
    }

    // ---- 6. parameterIsLeftAlone ----------------------------------------- //

    @Test
    fun `parameterIsLeftAlone`() {
        val source = "class A { void m(int param) { } }"
        val start = offsetOf(source, "param")
        val diagnostic = diagnostic(536870974L, listOf("param"), start, start + 5)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        assertEquals(0, actions.count { it.kind == "quickfix.remove.unused" }, "un paramètre ne se supprime pas")
    }

    // ---- 7. tryCatchWrapsStatementWithExactException --------------------- //

    @Test
    fun `tryCatchWrapsStatementWithExactException`() {
        val source = """
            package demo;

            import java.util.List;

            class A {
                void m() throws Exception {
                    new java.io.FileInputStream(f);
                }
            }
        """.trimIndent()
        val start = offsetOf(source, "new java.io.FileInputStream")
        val diagnostic = diagnostic(
            16777384L, listOf("java.io.FileNotFoundException"), start, start + 30,
        )
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val entourages = actions.filter { it.kind == "quickfix.surround.trycatch" }
        assertEquals(1, entourages.size, "une action quickfix.surround.trycatch")
        val fixed = entourages[0].preview(source)
        assertTrue(fixed.contains("try {"), "un bloc try { ouvre")
        assertTrue(
            fixed.contains("} catch (FileNotFoundException e) {"),
            "le catch cible le type EXACT de l'argument structuré",
        )
        assertTrue(fixed.contains("import java.io.FileNotFoundException;"), "l'import du type hors java.lang est AJOUTÉ")
        assertTrue(fixed.contains("new java.io.FileInputStream(f);"), "l'instruction initiale reste dans le try")
    }

    // ---- 8. throwsCreatedAfterParameterList ------------------------------ //

    @Test
    fun `throwsCreatedAfterParameterList`() {
        val source = "class A { void m(int a) { Thread.sleep(10); } }"
        val start = offsetOf(source, "Thread.sleep")
        val diagnostic = diagnostic(16777384L, listOf("java.lang.InterruptedException"), start, start + 15)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val throws = actions.filter { it.kind == "quickfix.declare.throws" }
        assertEquals(1, throws.size, "une action quickfix.declare.throws")
        val fixed = throws[0].preview(source)
        assertTrue(fixed.contains("void m(int a) throws InterruptedException"), "la clause suit directement la liste de paramètres")
    }

    // ---- 9. throwsAppendedToExistingClause ------------------------------- //

    @Test
    fun `throwsAppendedToExistingClause`() {
        val source = "class A { void m() throws java.io.IOException { Thread.sleep(10); } }"
        val start = offsetOf(source, "Thread.sleep")
        val diagnostic = diagnostic(16777384L, listOf("java.lang.InterruptedException"), start, start + 15)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val throws = actions.filter { it.kind == "quickfix.declare.throws" }
        assertEquals(1, throws.size, "une action quickfix.declare.throws")
        val fixed = throws[0].preview(source)
        assertTrue(
            fixed.contains("throws java.io.IOException, InterruptedException"),
            "la nouvelle exception s'AJOUTE à la clause existante (pas de remplacement)",
        )
    }

    // ---- 10. throwsFindsMethodInsideControlBlocks ------------------------ //

    @Test
    fun `throwsFindsMethodInsideControlBlocks`() {
        val source = "class A { void m() { if (true) { Thread.sleep(10); } } }"
        val start = offsetOf(source, "Thread.sleep")
        val diagnostic = diagnostic(16777384L, listOf("java.lang.InterruptedException"), start, start + 15)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val throws = actions.filter { it.kind == "quickfix.declare.throws" }
        assertEquals(1, throws.size, "une action quickfix.declare.throws")
        val fixed = throws[0].preview(source)
        assertTrue(fixed.contains("void m() throws InterruptedException"), "le throws atterrit sur void m()")
        assertTrue(!fixed.contains("if (true) throws"), "jamais sur le if")
    }

    // ---- 11. castUsesExpectedType ---------------------------------------- //

    @Test
    fun `castUsesExpectedType`() {
        val source = "class A { void m() { Object o = null; String s = o; } }"
        val start = offsetOf(source, "s = o") + 4
        val diagnostic = diagnostic(
            16777233L, listOf("java.lang.Object", "java.lang.String"), start, start + 1,
        )
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        val casts = actions.filter { it.kind == "quickfix.cast" }
        assertEquals(1, casts.size, "une action quickfix.cast")
        val fixed = casts[0].preview(source)
        assertTrue(fixed.contains("(String) o"), "le cast cible le type ATTENDU (deuxième argument)")
    }

    // ---- 12. unresolvedTypeOffersImportCandidates ------------------------ //

    @Test
    fun `unresolvedTypeOffersImportCandidates`() {
        val source = "class A { void m() { List list = null; } }"
        val start = offsetOf(source, "List list")
        val diagnostic = diagnostic(16777218L, listOf("List"), start, start + 4)
        val actions = SERVICE_INDEX.actions("A.java", source, diagnostic)
        val imports = actions.filter { it.kind == "quickfix.import.fqn" }
        assertTrue(imports.isNotEmpty(), "au moins 1 action quickfix.import.fqn")
        assertTrue(
            imports.any { it.title.contains("java.util.List") },
            "au moins un titre contient java.util.List",
        )
        for (action in imports) {
            assertEquals(1, action.edits.size, "1 édition par action (borne de la fiche)")
            val edit = action.edits[0]
            assertEquals(0, edit.length, "insertion PURE (début = fin)")
            assertTrue(edit.text.startsWith("import"), "le texte commence par « import »")
            assertTrue(edit.text.endsWith(";\n"), "le texte finit par « ;\\n »")
        }
    }

    // ---- 13. unresolvedLowercaseNameGetsNoImportFix ---------------------- //

    @Test
    fun `unresolvedLowercaseNameGetsNoImportFix`() {
        val source = "class A { void m() { foo(); } }"
        val start = offsetOf(source, "foo")
        val diagnostic = diagnostic(67108964L, listOf("A", "foo", ""), start, start + 3)
        val actions = SERVICE_INDEX.actions("A.java", source, diagnostic)
        assertEquals(0, actions.count { it.kind == "quickfix.import.fqn" }, "seuls les TYPES reçoivent des candidats d'import")
    }

    // ---- 14. importFixSkipsAlreadyImportedAndJavaLang -------------------- //

    @Test
    fun `importFixSkipsAlreadyImportedAndJavaLang`() {
        val source = """
            package demo;

            import java.util.List;

            class A { void m() { List list = null; String s = "x"; } }
        """.trimIndent()

        // « List » : déjà importé — java.util.List n'est PAS reproposé ;
        // l'hOMONYME du classpath (java.awt.List) reste légitimement proposable.
        val startList = offsetOf(source, "List list")
        val diagnosticList = diagnostic(16777218L, listOf("List"), startList, startList + 4)
        val actionsList = SERVICE_INDEX.actions("A.java", source, diagnosticList)
        val importsList = actionsList.filter { it.kind == "quickfix.import.fqn" }
        assertTrue(
            importsList.none { it.title.contains("java.util.List") },
            "déjà importé : aucun candidat java.util.List",
        )
        assertTrue(
            importsList.any { it.title.contains("java.awt.List") },
            "l'homonyme du classpath reste proposable",
        )

        // « String » : java.lang n'est JAMAIS proposé.
        val startString = offsetOf(source, "String s")
        val diagnosticString = diagnostic(16777218L, listOf("String"), startString, startString + 6)
        val actionsString = SERVICE_INDEX.actions("A.java", source, diagnosticString)
        assertEquals(0, actionsString.count { it.kind == "quickfix.import.fqn" }, "java.lang n'est jamais proposé")
    }

    // ---- 15. noActionWithoutRealEdits ------------------------------------ //

    @Test
    fun `noActionWithoutRealEdits`() {
        val source = "class A { void m() { foo(); } }"
        val start = offsetOf(source, "foo")
        val diagnostic = diagnostic(67108964L, listOf("A", "foo", ""), start, start + 3)
        val actions = SERVICE_TEXT.actions("A.java", source, diagnostic)
        assertTrue(actions.isNotEmpty(), "au moins une action (création de méthode)")
        for (action in actions) {
            assertTrue(
                action.edits.isNotEmpty(),
                "contrat : aucune action « coquille vide » (${action.kind})",
            )
        }
    }
}
