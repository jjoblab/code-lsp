package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.KindRangePliable
import jo.codeide.lsp.kotlin.api.SeverityKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.api.TagDiagnosticKotlin
import jo.codeide.lsp.kotlin.parse.kt.RangeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 049 — SessionLangageKotlinParseTest : tests du contrat de session K2
 * (« session LSP minimale », LSP_KOTLIN.md §5) — PAR LE SPI
 * ([ServiceMoteurLangageKotlin.unique]), PAS par le type concret : c'est le
 * chemin de production de l'hôte (D6 — le pack futur se branche là, et
 * uniquement là).
 *
 * Comportements éprouvés (fixtures calibrées sur le comportement RÉEL de la
 * grammaire vendorée, sondé avant écriture — miroir de la méthode vague 1a) :
 * tolérance (aucun texte ne lève), cycle de vie didOpen/didChange/didClose,
 * diagnostics d'imports INUTILE/conflictuels (tags et informations liées
 * KP15), plages pliables, survol S2 et rafraichirSources (L1). Chaque
 * comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche049SessionLanguageKotlinParseTest {

    /** Le moteur chargé par le SPI (chemin de production de l'hôte, D6). */
    private val engine = KotlinLanguageEngineService.unique

    /** La racine temporaire des sources externes (comportement L1). */
    @TempDir
    lateinit var root: Path

    /** Une session NEUVE par test (états indépendants — comportement dédié ci-dessous). */
    private fun session() = engine.createSession()

    // ------------------------------------------------------------------
    // Cycle de vie et tolérance.
    // ------------------------------------------------------------------

    @Test
    fun `didOpen-invalid---a-error-of-syntax,-range-and-message-of-parseur`() {
        val s = session()
        // Sonde : « val x = » rend UN marqueur mono-entrée (7..7) portant le
        // message amont « Expecting an expression ».
        s.open("file:///a.kt", "val x = ")
        val diagnostics = s.diagnostics("file:///a.kt")
        assertEquals(1, diagnostics.size, "une seule erreur de syntaxe")
        val diagnostic = diagnostics.single()
        assertEquals(CodeDiagnosticKotlin.SYNTAX, diagnostic.code)
        assertEquals(SeverityKotlin.ERROR, diagnostic.severity)
        assertEquals("Expecting an expression", diagnostic.message, "message du parseur repris tel quel")
        assertEquals(RangeText(7, 7), diagnostic.range, "plage du marqueur du parseur (fidèle, vide)")
    }

    @Test
    fun `didChange-fixed---all-diagnostics-disparaissent`() {
        val s = session()
        s.open("file:///a.kt", "val x = ")
        assertEquals(1, s.diagnostics("file:///a.kt").size, "l'ouverture invalide signale")
        s.modifier("file:///a.kt", "val x = 1\n")
        assertEquals(0, s.diagnostics("file:///a.kt").size, "la correction efface les diagnostics")
    }

    @Test
    fun `didClose---the-document-is-oublie`() {
        val s = session()
        s.open("file:///a.kt", "val x = ")
        assertEquals(1, s.diagnostics("file:///a.kt").size)
        s.close("file:///a.kt")
        assertEquals(0, s.diagnostics("file:///a.kt").size, "le document fermé est un inconnu : liste vide")
    }

    @Test
    fun `document-unknown---list-vide,-never-d'exception`() {
        val s = session()
        assertEquals(0, s.diagnostics("file:///jamais-ouvert.kt").size, "réponse vide honnête, pas d'exception")
    }

    // ------------------------------------------------------------------
    // Diagnostics d'imports (K2) : INUTILISE, joker, conflits, alias.
    // ------------------------------------------------------------------

    @Test
    fun `import-inutilise---signale`() {
        val s = session()
        s.open("file:///a.kt", "import java.util.ArrayList\n\nval exemple = 1\n")
        val diagnostics = s.diagnostics("file:///a.kt")
        assertEquals(1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertEquals(CodeDiagnosticKotlin.IMPORT_INUTILISE, diagnostic.code)
        assertEquals(RangeText(0, 26), diagnostic.range, "plage de la directive entière")
        assertTrue(diagnostic.message.contains("java.util.ArrayList"), "le message porte le chemin importé")
    }

    @Test
    fun `name-present-en-comment-only---l'import-reste-inutilise`() {
        val s = session()
        s.open("file:///a.kt", "import java.util.ArrayList\n// ArrayList en commentaire\nval exemple = 1\n")
        val diagnostics = s.diagnostics("file:///a.kt")
        assertEquals(1, diagnostics.size, "un nom en COMMENTAIRE ne compte pas — seuls les identifiants de code comptent")
        assertEquals(CodeDiagnosticKotlin.IMPORT_INUTILISE, diagnostics.single().code)
    }

    @Test
    fun `import-used---none-diagnostic-(sub-report)`() {
        val s = session()
        s.open("file:///a.kt", "import java.util.ArrayList\nval liste = ArrayList()\n")
        assertEquals(0, s.diagnostics("file:///a.kt").size, "silence conservateur D3 : rien à signaler")
    }

    @Test
    fun `joker---never-signale`() {
        val s = session()
        s.open("file:///a.kt", "import java.io.*\nval exemple = 1\n")
        assertEquals(0, s.diagnostics("file:///a.kt").size, "le joker n'est jamais signalé")
    }

    @Test
    fun `imports-conflictuels---signale-on-the-plus-tardif-with-all-two-names`() {
        val s = session()
        val source = (
            "import java.util.LinkedList\n" +
                "import java.awt.LinkedList\n" +
                "\n" +
                "val fil: LinkedList? = null\n"
            )
        s.open("file:///a.kt", source)
        val diagnostics = s.diagnostics("file:///a.kt")
        assertEquals(1, diagnostics.size, "un seul diagnostic : le conflit (le nom est utilisé, pas d'inutilisé)")
        val diagnostic = diagnostics.single()
        assertEquals(CodeDiagnosticKotlin.IMPORT_CONFLICTUEL, diagnostic.code)
        val startTardif = source.indexOf("import java.awt.LinkedList")
        assertEquals(
            RangeText(startTardif, startTardif + "import java.awt.LinkedList".length),
            diagnostic.range,
            "signalé sur le PLUS TARDIF des deux directives",
        )
        assertTrue(diagnostic.message.contains("java.util.LinkedList"), "le message porte le premier nom")
        assertTrue(diagnostic.message.contains("java.awt.LinkedList"), "le message porte le second nom")
    }

    @Test
    fun `same-import-repete---pas-un-conflict-(sub-report)`() {
        val s = session()
        s.open(
            "file:///a.kt",
            "import java.util.LinkedList\nimport java.util.LinkedList\n\nval fil: LinkedList? = null\n",
        )
        assertEquals(0, s.diagnostics("file:///a.kt").size, "même chemin répété : silence conservateur D3")
    }

    @Test
    fun `alias-inutilise---signale`() {
        val s = session()
        s.open("file:///a.kt", "import kotlin.math.PI as constante\n\nval exemple = 1\n")
        val diagnostics = s.diagnostics("file:///a.kt")
        assertEquals(1, diagnostics.size, "l'alias est le nom effectif : absent du code, il se signale")
        val diagnostic = diagnostics.single()
        assertEquals(CodeDiagnosticKotlin.IMPORT_INUTILISE, diagnostic.code)
        assertTrue(diagnostic.message.contains("constante"), "le message porte l'alias effectif")
    }

    @Test
    fun `alias-used---none-diagnostic`() {
        val s = session()
        s.open("file:///a.kt", "import kotlin.math.PI as constante\n\nval rayon = constante\n")
        assertEquals(0, s.diagnostics("file:///a.kt").size)
    }

    @Test
    fun `script-kts---parse-and-diagnostics-en-mode-script`() {
        val s = session()
        // Sonde : en mode fichier, ces instructions de premier niveau lèvent
        // « Expecting a top level declaration » ; en mode script (.kts),
        // AUCUNE erreur — le parse suit l'extension de l'URI.
        s.open("file:///build.kts", "import java.util.ArrayList\nprintln(\"bonjour\")\n")
        val diagnostics = s.diagnostics("file:///build.kts")
        assertEquals(1, diagnostics.size, "parse script SAIN (aucune erreur de syntaxe) + l'import inutilisé se signale")
        assertEquals(CodeDiagnosticKotlin.IMPORT_INUTILISE, diagnostics.single().code)
    }

    @Test
    fun `didChange-without-didOpen---tolerant,-vaut-a-opening`() {
        val s = session()
        s.modifier("file:///a.kt", "val x = ")
        assertEquals(1, s.diagnostics("file:///a.kt").size, "la modification sans ouverture vaut une ouverture")
    }

    @Test
    fun `closing---all-abandonne,-mutations-posterieures-no-ops`() {
        val s = session()
        s.open("file:///a.kt", "val x = ")
        assertEquals(1, s.diagnostics("file:///a.kt").size)
        s.close()
        // TOUTES les mutations postérieures sont des no-ops silencieux.
        s.open("file:///b.kt", "val y = ")
        s.modifier("file:///a.kt", "val y = 2\n")
        s.close("file:///a.kt")
        s.definirClasspath(ClasspathKotlin(entries = emptyList(), rootsSources = emptyList()))
        s.refreshSources()
        assertEquals(0, s.diagnostics("file:///a.kt").size, "le document d'avant la fermeture est oublié")
        assertEquals(0, s.diagnostics("file:///b.kt").size, "aucun nouveau document n'est admis après fermeture")
        assertEquals(0, s.rangesPliables("file:///a.kt").size)
        assertNull(s.hover("file:///a.kt", 0), "aucune requête ne rend plus rien après fermeture")
    }

    @Test
    fun `sessions-distinctes---states-independants`() {
        val a = engine.createSession()
        val b = engine.createSession()
        a.open("file:///a.kt", "val x = ")
        assertEquals(1, a.diagnostics("file:///a.kt").size, "la session A voit son document")
        assertEquals(0, b.diagnostics("file:///a.kt").size, "la session B est étanche : elle ne connaît PAS le document de A")
        a.close("file:///a.kt")
        assertEquals(0, a.diagnostics("file:///a.kt").size)
    }

    // ------------------------------------------------------------------
    // Tags et informations liées (KP15).
    // ------------------------------------------------------------------

    @Test
    fun `import-inutilise---gate-the-tag-useless-(KP15)`() {
        val s = session()
        s.open("file:///a.kt", "import java.util.ArrayList\n\nval exemple = 1\n")
        val diagnostic = s.diagnostics("file:///a.kt").single()
        assertEquals(listOf(TagDiagnosticKotlin.USELESS), diagnostic.tags, "l'import inutilisé porte le tag INUTILE")
    }

    @Test
    fun `error-of-syntax---none-tag-(KP15,-sub-report)`() {
        val s = session()
        s.open("file:///a.kt", "val x = ")
        val diagnostic = s.diagnostics("file:///a.kt").single()
        assertEquals(0, diagnostic.tags.size, "silence conservateur : l'erreur de syntaxe ne porte AUCUN tag")
    }

    @Test
    fun `imports-conflictuels---information-liee-on-the-first-directive-(KP15)`() {
        val s = session()
        val source = (
            "import java.util.LinkedList\n" +
                "import java.awt.LinkedList\n" +
                "\n" +
                "val fil: LinkedList? = null\n"
            )
        s.open("file:///a.kt", source)
        val diagnostic = s.diagnostics("file:///a.kt").single()
        assertEquals(1, diagnostic.informationsLiees.size, "le conflit porte UNE information liée")
        val information = diagnostic.informationsLiees.single()
        assertEquals(RangeText(0, "import java.util.LinkedList".length), information.range, "l'information liée pointe la PREMIÈRE directive")
        assertTrue(information.message.isNotBlank(), "le message de l'information liée est lisible")
    }

    @Test
    fun `import-inutilise---none-information-liee-(KP15)`() {
        val s = session()
        s.open("file:///a.kt", "import java.util.ArrayList\n\nval exemple = 1\n")
        val diagnostic = s.diagnostics("file:///a.kt").single()
        assertEquals(0, diagnostic.informationsLiees.size, "l'import inutilisé ne porte AUCUNE information liée")
    }

    // ------------------------------------------------------------------
    // Plages pliables (classe, fonctions, imports, KDoc).
    // ------------------------------------------------------------------

    @Test
    fun `ranges-pliables---class,-functions,-imports-and-KDoc`() {
        val s = session()
        val textKdoc = "/** KDoc de la classe. */"
        val source = (
            "import java.util.ArrayList\n" +
                "\n" +
                "$textKdoc\n" +
                "class Serviteur {\n" +
                "    val nom: String = \"a\"\n" +
                "\n" +
                "    fun saluer(): String {\n" +
                "        return nom\n" +
                "    }\n" +
                "}\n" +
                "\n" +
                "fun racine(): Int {\n" +
                "    return 0\n" +
                "}\n"
            )
        s.open("file:///a.kt", source)
        val ranges = s.rangesPliables("file:///a.kt")

        val imports = ranges.filter { it.kind == KindRangePliable.IMPORTS }
        val kdoc = ranges.filter { it.kind == KindRangePliable.KDOC }
        val classes = ranges.filter { it.kind == KindRangePliable.CLASSE }
        val functions = ranges.filter { it.kind == KindRangePliable.FUNCTION }

        assertEquals(1, imports.size, "une plage pour le bloc des imports")
        assertEquals(RangeText(0, 26), imports.single().range)

        assertEquals(1, kdoc.size, "une plage pour le KDoc")
        assertEquals(
            RangeText(source.indexOf(textKdoc), source.indexOf(textKdoc) + textKdoc.length),
            kdoc.single().range,
        )

        assertEquals(1, classes.size, "une plage pour le corps de la classe")
        assertTrue(classes.single().range.start < classes.single().range.end)

        assertEquals(2, functions.size, "une plage par corps de bloc de fonction (saluer, racine)")
        functions.forEach { assertTrue(it.range.start < it.range.end) }
    }

    @Test
    fun `ranges-pliables---document-unknown,-closed-or-vide,-never-d-exception`() {
        val s = session()
        assertEquals(0, s.rangesPliables("file:///inconnu.kt").size, "document inconnu : liste vide")
        s.open("file:///vide.kt", "")
        assertEquals(0, s.rangesPliables("file:///vide.kt").size, "document vide : liste vide")
        s.open("file:///ferme.kt", "class A {\n    fun f() {}\n}\n")
        s.close("file:///ferme.kt")
        assertEquals(0, s.rangesPliables("file:///ferme.kt").size, "document fermé : liste vide")
    }

    // ------------------------------------------------------------------
    // Survol (S2) et rafraichirSources (L1).
    // ------------------------------------------------------------------

    @Test
    fun `hover-riche---the-KDoc-of-document-current-accompagne-the-signature-(S2)`() {
        val s = session()
        val source = (
            "/** Salue le destinataire reçu. */\n" +
                "fun saluer(destinataire: String): String {\n" +
                "    return \"Bonjour\"\n" +
                "}\n" +
                "\n" +
                "fun appelant(): String = saluer(\"monde\")\n"
            )
        s.open("file:///a.kt", source)
        val move = source.indexOf("= saluer") + 2
        val hover = s.hover("file:///a.kt", move)
        assertNotNull(hover, "la référence au nom déclaré se résout dans le document courant")
        assertTrue(hover.signature.contains("saluer"), "la signature de la déclaration visée")
        assertTrue(hover.signature.contains("fun"), "la signature rend la forme écrite de la fonction")
        assertEquals("Salue le destinataire reçu.", hover.documentation, "la KDoc du document courant accompagne la signature")
    }

    @Test
    fun `hover-without-KDoc---documentation-absente,-signature-sole`() {
        val s = session()
        val source = "fun calculer(): Int = 1\nval resultat = calculer()\n"
        s.open("file:///a.kt", source)
        val move = source.indexOf("= calculer") + 2
        val hover = s.hover("file:///a.kt", move)
        assertNotNull(hover)
        assertTrue(hover.signature.contains("calculer"))
        assertNull(hover.documentation, "sans KDoc : documentation absente, signature seule")
    }

    @Test
    fun `rafraichirSources---a-declaration-externe-devient-resolvable-(L1)`() {
        val externe = root.resolve("Fabrique.kt")
        Files.writeString(
            externe,
            "/** Fabrique des instances. */\nclass Fabrique {\n    fun creer(): Int = 1\n}\n",
        )
        val s = session()
        s.definirClasspath(
            ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.toAbsolutePath().toString())),
        )
        val uri = "file:///principal.kt"
        val text = "val usine = Fabrique()\n"
        s.open(uri, text)
        val move = text.indexOf("Fabrique")
        assertNull(s.hover(uri, move), "AVANT le rafraîchissement : la déclaration externe est hors de portée")
        s.refreshSources()
        val hover = s.hover(uri, move)
        assertNotNull(hover, "APRÈS le rafraîchissement : la déclaration externe devient resolvable")
        assertTrue(hover.signature.contains("Fabrique"))
        assertEquals("Fabrique des instances.", hover.documentation, "la KDoc de la source externe voyage avec la signature")
    }

    @Test
    fun `rafraichirSources---session-closed,-no-op-honest-(L1)`() {
        val s = session()
        s.definirClasspath(
            ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.toAbsolutePath().toString())),
        )
        s.close()
        s.refreshSources() // no-op honnête : aucune exception, aucun effet
        assertNull(s.hover("file:///a.kt", 0), "la session fermée ne rend plus rien")
    }
}
