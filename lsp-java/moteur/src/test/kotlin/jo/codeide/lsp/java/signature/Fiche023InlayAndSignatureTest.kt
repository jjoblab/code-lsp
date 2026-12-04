package jo.codeide.lsp.java.signature

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.inlay.KindIndex
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 023 — InlayAndSignatureTest (étage N3) : les inlay hints de
 * PARAMÈTRES et l'aide de signature sur bindings ecj.
 *
 * Inlays : un hint par argument (« nom: ») ancré avant l'argument, noms
 * issus de la DÉCLARATION — même fichier ou AUTRE fichier du projet
 * (racine source déclarée au moteur), résolution d'overload, et silence
 * total pour les méthodes binaires (jamais de faux noms).
 *
 * Signature help : énumération des surcharges (binaires comprises),
 * paramètre actif compté (virgules hors littéraux), noms de paramètres
 * source, et « niveau 4 » — le texte vivant CASSÉ (parenthèse ouverte,
 * virgule de fin, argument à moitié tapé, chaîne non refermée,
 * constructeur ouvert, booléen) est quand même servi via variantes
 * réparées ; hors appel, la réponse reste null.
 *
 * Les cas « niveau 4 » reproduisent le TEXTE VIVANT du domaine : la
 * frappe interrompt l'unité — le squelette OUVERT n'a plus ses
 * accolades fermantes, le caret vit à la FIN du texte, et la variante
 * réparée referme tout (listes d'arguments, instruction, corps).
 *
 * Anomalie de nommage du domaine consignée au cahier (fichier
 * `EcjInlayAndSignatureTest.java`, classe interne
 * `JdtInlayAndSignatureTest`) : la réécriture NOMME la classe d'après le
 * CONTRAT, sans préfixe Ecj/Jdt.
 */
class Fiche023InlayAndSignatureTest {

    private companion object {

        /** Chemin logique de l'unité principale. */
        const val PATH = "/demo/Main.java"

        /** Helper du cahier — déclaré dans UN AUTRE FICHIER du projet. */
        val SOURCE_HELPER = """
            package demo;

            public class Helper {
                public int add(int first, int second) {
                    return first + second;
                }
            }
        """.trimIndent()

        /** Main du cahier : greet, area surchargée, toggle, corps injecté. */
        val SKELETON = """
            package demo;

            public class Main {
                void greet(String name, int times) {
                }

                int area(int size) {
                    return size * size;
                }

                int area(int width, int height) {
                    return width * height;
                }

                void toggle(boolean flag) {
                }

                void run() {
                    BLOC
                }
            }
        """.trimIndent()

        /**
         * Squelette OUVERT pour les cas « niveau 4 » : la frappe interrompt
         * l'unité — le corps de run() et la classe ne sont plus fermés,
         * le texte vivant S'ARRÊTE au caret.
         */
        val SKELETON_OPENED = """
            package demo;

            public class Main {
                void toggle(boolean flag) {
                }

                void run() {
                    BLOC
        """.trimIndent()

        /** Source complète (squelette fermé) avec le corps injecté. */
        fun sourceWith(bloc: String): String = SKELETON.replace("BLOC", bloc.trimIndent())

        /** Source vivante tronquée au caret (squelette ouvert). */
        fun sourceOpened(bloc: String): String = SKELETON_OPENED.replace("BLOC", bloc.trimIndent())

        /** Racine source temporaire avec demo/Helper.java écrit sur disque. */
        fun rootWithHelper(): java.nio.file.Path {
            val root = Files.createTempDirectory("fiche023")
            Files.createDirectories(root.resolve("demo"))
            Files.writeString(root.resolve("demo/Helper.java"), SOURCE_HELPER)
            return root
        }

        /** Moteur avec la racine source déclarée (Helper visible), amorcé sur la source. */
        fun engineWith(source: String, root: java.nio.file.Path? = null): JavaEngine {
            val engine = JavaEngine(roots = listOf(root ?: rootWithHelper()), jars = emptyList())
            // Amorce l'environnement pour que la première requête ne paie
            // pas seule l'ouverture jrt (convention des harnais voisins).
            engine.diagnose(PATH, source)
            return engine
        }

        /** Offset de la première occurrence d'un motif. */
        fun offsetOf(source: String, pattern: String): Int {
            val i = source.indexOf(pattern)
            assertTrue(i >= 0, "motif absent : « $pattern »")
            return i
        }
    }

    // ------------------------------------------------------------------ //
    // Inlay hints de paramètres
    // ------------------------------------------------------------------ //

    @Test
    fun hintsForLocalMethodCall() {
        // greet("world", 3) — 2 hints « name: » et « times: », ancrés juste
        // avant CHAQUE argument.
        val bloc = "greet(\"world\", 3);"
        val source = sourceWith(bloc)
        val indices = engineWith(source).inlayHints(PATH, source)
        val params = indices.filter { it.kind == KindIndex.PARAMETER }
        assertEquals(2, params.size, "2 hints exactement : $indices")
        assertEquals(listOf("name:", "times:"), params.map { it.label }, "noms de la déclaration")
        val monde = offsetOf(source, "\"world\"")
        val three = offsetOf(source, "3);")
        assertEquals(monde, params[0].offset, "« name: » ancré juste avant l'argument « world »")
        assertEquals(three, params[1].offset, "« times: » ancré juste avant l'argument 3")
    }

    @Test
    fun hintsForMethodDeclaredInAnotherFile() {
        // h.add(10, 20) dans Main — les noms viennent de la déclaration de
        // demo/Helper.java, l'AUTRE fichier du projet.
        val source = sourceWith(
            """
            Helper h = new Helper();
            h.add(10, 20);
            """,
        )
        val indices = engineWith(source).inlayHints(PATH, source)
        val params = indices.filter { it.kind == KindIndex.PARAMETER }
        assertEquals(2, params.size, "2 hints exactement : $indices")
        assertEquals(listOf("first:", "second:"), params.map { it.label }, "noms depuis l'AUTRE fichier")
    }

    @Test
    fun noHintsForBinaryMethod() {
        // s.substring(1, 4) — méthode du jrt, BINAIRE : aucun hint (pas de
        // noms de paramètres disponibles → jamais de faux noms).
        val source = sourceWith(
            """
            String s = "abcdef";
            s.substring(1, 4);
            """,
        )
        val indices = engineWith(source).inlayHints(PATH, source)
        assertEquals(0, indices.count { it.kind == KindIndex.PARAMETER }, "AUCUN hint pour la méthode binaire : $indices")
    }

    @Test
    fun overloadResolutionPicksRightParameterNames() {
        // area(2, 3) — l'appel à 2 arguments résout vers area(int, int) :
        // hints « width: » et « height: » (pas ceux d'area(int)).
        val source = sourceWith("area(2, 3);")
        val indices = engineWith(source).inlayHints(PATH, source)
        val params = indices.filter { it.kind == KindIndex.PARAMETER }
        assertEquals(2, params.size, "2 hints exactement : $indices")
        assertEquals(listOf("width:", "height:"), params.map { it.label }, "résolution d'overload")
    }

    // ------------------------------------------------------------------ //
    // Signature help — énumération et paramètre actif
    // ------------------------------------------------------------------ //

    @Test
    fun signatureHelpListsBinaryOverloads() {
        // sb.append("hello") — ≥ 5 signatures (les surcharges de
        // StringBuilder.append), labels contenant « append( », paramètre
        // actif = 0 (caret dans le premier argument).
        val source = sourceWith(
            """
            StringBuilder sb = new StringBuilder();
            sb.append("hello");
            """,
        )
        val engine = engineWith(source)
        val caret = offsetOf(source, "\"hello\"") + 2
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "aide servie sur l'appel binaire")
        assertTrue(aide.signatures.size >= 5, "≥ 5 surcharges énumérées : ${aide.signatures.size}")
        assertTrue(aide.signatures.all { it.label.contains("append(") }, "labels contenant « append( »")
        assertEquals(0, aide.parameterActive, "paramètre actif = 0")
    }

    @Test
    fun signatureHelpCountsActiveParameter() {
        // sb.append("a").append('b') — caret AVANT l'argument « 'b' » du
        // second appel : paramètre actif = 0.
        val source = sourceWith(
            """
            StringBuilder sb = new StringBuilder();
            sb.append("a").append('b');
            """,
        )
        val engine = engineWith(source)
        val caret = offsetOf(source, "'b'")
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "aide servie sur le second appel")
        assertEquals(0, aide.parameterActive, "paramètre actif = 0 dans l'appel chaîné")
    }

    @Test
    fun signatureHelpSourceParameterNames() {
        // h.add(1, 2) — 1 signature exactement ; le label contient « first »
        // et « second » ; la liste des noms est EXACTEMENT [first, second].
        val source = sourceWith(
            """
            Helper h = new Helper();
            h.add(1, 2);
            """,
        )
        val engine = engineWith(source)
        val caret = offsetOf(source, "1, 2") + 1
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide)
        assertEquals(1, aide.signatures.size, "1 signature exactement : ${aide.signatures.map { it.label }}")
        val signature = aide.signatures[0]
        assertTrue(signature.label.contains("first") && signature.label.contains("second"), "label : ${signature.label}")
        assertEquals(listOf("first", "second"), signature.parameters, "noms de paramètres source")
    }

    @Test
    fun signatureHelpNullOutsideCall() {
        // Caret sur « int x » (déclaration locale, pas dans un appel) : null.
        val source = sourceWith("int x = 1;")
        val engine = engineWith(source)
        val caret = offsetOf(source, "int x")
        assertNull(engine.signatureHelp(PATH, source, caret), "null hors appel")
    }

    @Test
    fun activeParameterCountsCommasNotInStrings() {
        // « run(a, "x,y", c); » — caret après « "x,y" » : la virgule DANS la
        // chaîne n'est pas un séparateur — index d'argument 1.
        val text = "run(a, \"x,y\", c);"
        val startList = text.indexOf('(') + 1
        val caret = text.indexOf("\"x,y\"") + "\"x,y\"".length
        assertEquals(1, AideSignatures.compterParameterActive(text, startList, caret), "virgules dans les chaînes ignorées")
    }

    // ------------------------------------------------------------------ //
    // Signature help niveau 4 — texte vivant cassé (squelette ouvert)
    // ------------------------------------------------------------------ //

    @Test
    fun signatureHelpSurvivesOpenParen() {
        // « sb.append( » sans fermeture, caret juste après la parenthèse
        // ouverte : la variante réparée referme l'appel — ≥ 5 signatures,
        // paramètre actif = 0.
        val source = sourceOpened(
            """
            StringBuilder sb = new StringBuilder();
            sb.append(
            """,
        )
        val engine = engineWith(source)
        val caret = source.length
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "l'appel non refermé est quand même servi")
        assertTrue(aide.signatures.size >= 5, "≥ 5 signatures : ${aide.signatures.size}")
        assertEquals(0, aide.parameterActive, "paramètre actif = 0")
    }

    @Test
    fun signatureHelpSurvivesTrailingComma() {
        // « h.add(1, » non refermé (virgule traînante), caret après la
        // virgule : apposition d'un littéral de secours — paramètre actif
        // = 1 ; au moins une signature portant le sélecteur « add( ».
        val source = sourceOpened(
            """
            Helper h = new Helper();
            h.add(1,
            """,
        )
        val engine = engineWith(source)
        val caret = source.length
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "la virgule traînante est servie")
        assertEquals(1, aide.parameterActive, "paramètre actif = 1")
        assertTrue(aide.signatures.any { it.label.contains("add(") }, "sélecteur « add( » présent : ${aide.signatures.map { it.label }}")
    }

    @Test
    fun signatureHelpSurvivesMidWordArgument() {
        // « sb.append("a").append(fi » — identifiant en cours de frappe :
        // substitution de l'argument — paramètre actif = 0, sélecteur
        // « append( » présent.
        val source = sourceOpened(
            """
            StringBuilder sb = new StringBuilder();
            sb.append("a").append(fi
            """,
        )
        val engine = engineWith(source)
        val caret = source.length
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "l'argument à moitié tapé est servi")
        assertEquals(0, aide.parameterActive, "paramètre actif = 0")
        assertTrue(aide.signatures.any { it.label.contains("append(") }, "sélecteur « append( » : ${aide.signatures.map { it.label }}")
    }

    @Test
    fun signatureHelpSurvivesUnterminatedString() {
        // « sb.append("abc » — littéral ouvert : refermeture du littéral
        // puis de l'appel — paramètre actif = 0.
        val source = sourceOpened(
            """
            StringBuilder sb = new StringBuilder();
            sb.append("abc
            """,
        )
        val engine = engineWith(source)
        val caret = source.length
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "la chaîne non refermée est servie")
        assertEquals(0, aide.parameterActive, "paramètre actif = 0")
        assertTrue(aide.signatures.size >= 5, "≥ 5 signatures : ${aide.signatures.size}")
    }

    @Test
    fun signatureHelpSurvivesOpenConstructor() {
        // « new StringBuilder( » sans fermeture : ≥ 3 constructeurs de
        // StringBuilder énumérés.
        val source = sourceOpened("new StringBuilder(")
        val engine = engineWith(source)
        val caret = source.length
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "le constructeur non refermé est servi")
        assertTrue(aide.signatures.size >= 3, "≥ 3 constructeurs : ${aide.signatures.map { it.label }}")
    }

    @Test
    fun signatureHelpSurvivesBooleanParameter() {
        // « toggle( » ouvert, toggle(boolean flag) étant l'unique surcharge
        // (0 argument impossible) : substitution true — 1 signature
        // contenant « boolean ».
        val source = sourceOpened("toggle(")
        val engine = engineWith(source)
        val caret = source.length
        val aide = engine.signatureHelp(PATH, source, caret)
        assertNotNull(aide, "le booléen est servi par substitution")
        assertEquals(1, aide.signatures.size, "1 signature exactement : ${aide.signatures.map { it.label }}")
        assertTrue(aide.signatures[0].label.contains("boolean"), "la signature porte « boolean » : ${aide.signatures[0].label}")
    }

    @Test
    fun signatureHelpStillNullOutsideCall() {
        // « int x = 1 + » — expression incomplète, AUCUNE parenthèse d'appel
        // ouverte : null — le niveau 4 ne doit RIEN inventer hors d'une
        // liste d'arguments.
        val source = sourceOpened("int x = 1 +")
        val engine = engineWith(source)
        val caret = source.length
        assertNull(engine.signatureHelp(PATH, source, caret), "null — garde absolue hors appel")
    }
}
