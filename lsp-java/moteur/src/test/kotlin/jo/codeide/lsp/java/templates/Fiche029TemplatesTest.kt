package jo.codeide.lsp.java.templates

import jo.codeide.lsp.java.JavaEngine
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Fiche 029 — EcjTemplatesTest (classe interne `JdtTemplatesTest` — portage
 * de Live/PostfixTemplates v1.3.0) : gabarits de complétion, trois niveaux —
 * unitaire (tiering de pertinence, scan du récepteur, prédicats sans
 * binding = conscience de type), intégration moteur (item SNIPPET avec
 * éditions additionnelles en offsets de la source originale) et API
 * (isSnippet, insertText, relevance).
 *
 * Sémantique clé (cahier) : les gabarits vivants sortent en position
 * d'INSTRUCTION et jamais en position d'expression ; les postfixes
 * respectent le type résolu du récepteur (`opt` référence, `if` booléen) ;
 * les éditions additionnelles ne chevauchent JAMAIS la plage principale.
 *
 * Anomalie de nommage du domaine consignée au cahier (fichier
 * `EcjTemplatesTest.java`, classe `JdtTemplatesTest`) : la réécriture
 * NOMME les classes d'après le CONTRAT, sans préfixe Ecj/Jdt.
 */
class Fiche029TemplatesTest {

    private companion object {

        lateinit var ENGINE: JavaEngine

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            ENGINE = JavaEngine(roots = emptyList(), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — gabarits ignorés")
        }

        /** Squelette : un corps de méthode où la LIGNE est insérée telle quelle. */
        fun sourceWith(line: String): String = """
            package demo;

            public class Main {
                void f() {
                    String name = "x";
                    $line
                }
            }
        """.trimIndent() + "\n"

        /** Complétion à la fin de la ligne insérée. */
        fun completerEndOfLine(line: String) = ENGINE.completer(
            "/demo/Main.java",
            sourceWith(line),
            sourceWith(line).indexOf(line) + line.length,
        )
    }

    // ------------------------------------------------------------------ //
    // Niveau unitaire — gabarits vivants
    // ------------------------------------------------------------------ //

    /** liveTemplatesVidesAuCaretNu — caret nu : aucune live template. */
    @Test
    fun liveTemplatesVidesAuCaretNu() {
        assertEquals(emptyList(), TemplatesLive.itemsFor(""))
        assertEquals(emptyList(), TemplatesLive.itemsFor(null))
    }

    /** liveTemplatesTiering — tiering de pertinence exact/partiel. */
    @Test
    fun liveTemplatesTiering() {
        val items = TemplatesLive.itemsFor("sout")
        assertEquals(2, items.size, "clé exacte + clé partielle — obtenu : $items")
        assertEquals("sout", items[0].template.key)
        assertEquals(TemplatesLive.RELEVANCE_EXACT, items[0].relevance, "relevance exacte = 2500")
        assertEquals("soutv", items[1].template.key)
        assertEquals(TemplatesLive.RELEVANCE_PARTIAL, items[1].relevance, "relevance partielle = 100")
        assertEquals("System.out.println(\$0);", items[0].template.extracted, "snippet de « sout »")
    }

    /** liveTemplatesTabStopsLies — tab stops liés et placeholders. */
    @Test
    fun liveTemplatesTabStopsLies() {
        val fori = TemplatesLive.itemsFor("fori").first().template.extracted
        assertTrue("\${1:i}" in fori, "tab stop lié nommé — obtenu : $fori")
        val trial = TemplatesLive.itemsFor("try").first().template.extracted
        assertTrue("catch (\${1:Exception}" in trial, "placeholder dans le catch — obtenu : $trial")
    }

    /** positionInstruction — garde textuelle position instruction/expression. */
    @Test
    fun positionInstruction() {
        fun position(text: String): Boolean {
            val startKey = text.indexOf("sout")
            return TemplatesLive.isPositionInstruction(text, startKey)
        }
        assertTrue(position("void f() {\n    sout"), "tête de ligne après « { »")
        assertTrue(position("a(); sout"), "après « ; »")
        assertTrue(position("if (x) { sout"), "après « { »")
        assertTrue(position("sout"), "début de fichier")
        assertTrue(!position("x = sout"), "après « = » : expression")
        assertTrue(!position("foo(sout"), "dans des arguments")
        assertTrue(!position("x.sout"), "après un point : accès membre")
    }

    /** ancreImport — ancre d'insertion d'import. */
    @Test
    fun ancreImport() {
        val withImport = "package a.b;\nimport java.util.Map;\n\npublic class C {\n}\n"
        assertEquals(35, AncreImport.ancre(withImport), "juste après le DERNIER import (13 + 22)")
        val withoutImport = "package a.b;\n\nclass C {\n}\n"
        assertEquals(13, AncreImport.ancre(withoutImport), "juste après le package")
        val withoutPkg = "class C {\n}\n"
        assertEquals(0, AncreImport.ancre(withoutPkg), "début de fichier")
    }

    // ------------------------------------------------------------------ //
    // Niveau unitaire — postfixes
    // ------------------------------------------------------------------ //

    /** postfixScanDuRecepteur — scan du récepteur avant la clé. */
    @Test
    fun postfixScanOfReceiver() {
        fun receiver(text: String): String? {
            val key = text.substringAfterLast('.')
            val startKey = text.length - key.length
            return TemplatesPostfixes.scannerReceiver(text, startKey)?.let { text.substring(it.first, it.last + 1) }
        }
        assertEquals("list", receiver("list.sout"))
        assertEquals("foo()", receiver("foo().var"))
        assertEquals("arr[i]", receiver("arr[i].for"))
        assertEquals("a.b().c", receiver("a.b().c.sout"), "avant le DERNIER point")
        assertEquals("\"texte\"", receiver("\"texte\".len"), "littéral de chaîne, guillemets compris")
    }

    /** postfixSansBindingConscienceDeType — postfixes sans binding : conscience de type. */
    @Test
    fun postfixWithoutBindingConscienceOfType() {
        val sout = TemplatesPostfixes.itemsFor("value.sout", 6, "sout", null)
        assertEquals(1, sout.size, "« value.sout » → exactement 1 item")
        assertEquals("System.out.println(value);\$0", sout[0].extracted)
        assertEquals(1, sout[0].edits.size)
        assertEquals(0, sout[0].edits[0].offset, "deleteStart = 0")
        assertEquals(6, sout[0].edits[0].length, "deleteEnd = 6 (récepteur jusqu'avant la clé)")

        val variable = TemplatesPostfixes.itemsFor("value.var", 6, "var", null)
        assertEquals(1, variable.size)
        assertTrue("\${1:" in variable[0].extracted, "snippet avec tab stop nommé — obtenu : ${variable[0].extracted}")
        assertTrue("= value;" in variable[0].extracted, "récepteur réinséré — obtenu : ${variable[0].extracted}")

        assertTrue(TemplatesPostfixes.itemsFor("value.opt", 6, "opt", null).isEmpty(), "opt SANS type résolu → NON proposée (isReference)")
        assertEquals(1, TemplatesPostfixes.itemsFor("value.cast", 6, "cast", null).size, "cast (ANY_VALUE) → proposée")
        assertTrue(TemplatesPostfixes.itemsFor("sout", 4, "sout", null).isEmpty(), "sans point → aucune postfixe")
    }

    // ------------------------------------------------------------------ //
    // Niveau intégration moteur
    // ------------------------------------------------------------------ //

    /** liveTemplateEnPositionInstruction — live template servie en position d'instruction. */
    @Test
    fun liveTemplateEnPositionInstruction() {
        val response = completerEndOfLine("sout")
        val items = response.items
        assertTrue(items.isNotEmpty(), "la complétion rend des items")
        val head = items[0]
        assertEquals("sout", head.label, "l'item « sout » est en TÊTE de la liste — ordre : ${items.take(3)}")
        assertTrue(head.extracted, "isSnippet() vrai — kind SNIPPET")
        assertEquals("System.out.println(\$0);", head.textInsertion, "insertText")
        assertEquals(2500, head.relevance, "relevance 2500")
    }

    /** liveTemplateAbsenteEnPositionExpression — aucune template en position d'expression. */
    @Test
    fun liveTemplateAbsenteEnPositionExpression() {
        val response = completerEndOfLine("int x = sout")
        assertTrue(
            response.items.none { it.extracted && it.label == "sout" },
            "aucune template d'instruction après « = » — obtenu : ${response.items.filter { it.extracted }}",
        )
    }

    /** postfixVarSurRecepteurResolu — `.var` conscient du type résolu. */
    @Test
    fun postfixVarOnReceiverResolved() {
        val response = completerEndOfLine("name.var")
        val item = response.items.firstOrNull { it.extracted && it.label == "var" }
        assertNotNull(item, "item « var » SNIPPET — obtenu : ${response.items}")
        assertEquals("String \${1:string} = name;\$0", item.textInsertion, "type du binding, nom dérivé du type")
        assertEquals(1, item.editsAdditional.size, "1 édition additionnelle")
        val removal = item.editsAdditional[0]
        assertEquals("", removal.text, "texte de remplacement vide")
        val startNameVar = sourceWith("name.var").indexOf("name.var")
        assertEquals(startNameVar, removal.offset, "suppression au début de « name.var »")
        assertEquals(5, removal.length, "suppression de « name. » (5 caractères)")
        // La plage principale (la clé « var ») ne chevauche jamais l'édition.
        val startKey = startNameVar + 5
        assertTrue(
            removal.offset + removal.length <= startKey,
            "l'édition additionnelle ne chevauche jamais la plage principale",
        )
    }

    /** postfixOptImporteOptionalToutSeul — `.opt` importe Optional. */
    @Test
    fun postfixOptImportedOptionalAllSole() {
        val response = completerEndOfLine("name.opt")
        val item = response.items.firstOrNull { it.extracted && it.label == "opt" }
        assertNotNull(item, "item « opt » — obtenu : ${response.items}")
        assertEquals("Optional.ofNullable(name)\$0", item.textInsertion)
        assertEquals(2, item.editsAdditional.size, "2 éditions additionnelles : suppression + import")
        val import = item.editsAdditional.first { it.length == 0 }
        assertEquals("import java.util.Optional;\n", import.text)
        val source = sourceWith("name.opt")
        assertEquals(source.indexOf('\n') + 1, import.offset, "insertion zéro-largeur juste après la ligne package")
    }

    /** postfixBoolFiltreesParType — postfixes booléennes filtrées par type. */
    @Test
    fun postfixBoolFiltreesPerType() {
        val booleen = ENGINE.completer(
            "/demo/Main.java",
            sourceWithBooleen(),
            sourceWithBooleen().indexOf("ok.if") + 5,
        )
        val itemIf = booleen.items.firstOrNull { it.extracted && it.label == "if" }
        assertNotNull(itemIf, "sur booléen : item « if » — obtenu : ${booleen.items}")
        assertEquals("if (ok) {\n    \$0\n}", itemIf.textInsertion)

        val chain = ENGINE.completer(
            "/demo/Main.java",
            sourceWithChain(),
            sourceWithChain().indexOf("ok.if") + 5,
        )
        assertTrue(
            chain.items.none { it.extracted },
            "sur String : AUCUNE template postfixe proposée — obtenu : ${chain.items.filter { it.extracted }}",
        )
    }

    /** lesTemplatesNePolluentPasLesContextesNonPrevus — anti-pollution. */
    @Test
    fun allTemplatesNePolluentPasAllContextsNonPrevus() {
        // Caret nu (préfixe vide) en position d'instruction.
        val source = sourceWith("")
        val nu = ENGINE.completer("/demo/Main.java", source, source.indexOf("String name") - 4)
        assertTrue(nu.items.none { it.extracted }, "caret nu : aucun item isSnippet — obtenu : ${nu.items.filter { it.extracted }}")

        // Complétion dans « import java.util. » (contexte IMPORT).
        val sourceImport = "package demo;\n\nimport java.util.¦\n\nclass C {\n}\n".replace("¦", "")
        val response = ENGINE.completer("/demo/Main.java", sourceImport, sourceImport.indexOf("import java.util.") + "import java.util.".length)
        assertTrue(
            response.items.none { it.extracted },
            "contexte import : aucun item isSnippet — obtenu : ${response.items.filter { it.extracted }}",
        )
        assertNull(response.items.firstOrNull { it.label == "sout" })
    }

    /** Source avec `boolean ok = true;` puis `ok.if`. */
    private fun sourceWithBooleen(): String = """
        package demo;

        public class Main {
            void f() {
                boolean ok = true;
                ok.if
            }
        }
    """.trimIndent() + "\n"

    /** Source avec `String ok = "x";` puis `ok.if`. */
    private fun sourceWithChain(): String = """
        package demo;

        public class Main {
            void f() {
                String ok = "x";
                ok.if
            }
        }
    """.trimIndent() + "\n"
}
