package jo.codeide.lsp.java

import jo.codeide.lsp.java.codeactions.ModCommande
import jo.codeide.lsp.java.diagnostics.Diagnostic
import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.applyEdits
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * COMPLÉMENT DE CATALOGUE — les RESTES DES FAMILLES UNITAIRES (ADR 0032,
 * reste consigné du PV V-D3 : « ajout/réordonnancement de paramètres,
 * rename de ressource DEPUIS un document XML » + le solde V-G (e) :
 * codeDescription.href) :
 *
 *  - **AJOUT de paramètres** : le quickfix ID-FIRST sur l'appel fautif
 *    (ParameterMismatch 67108979 / UndefinedConstructor 134217858 — IDs
 *    MESURÉS) étend la signature des types RÉSOLUS des arguments
 *    excédentaires, chaque autre appelant recevant la valeur PAR DÉFAUT ;
 *  - **RÉORDONNANCEMENT** : le paramètre au caret s'échange avec son
 *    voisin (signature + arguments de chaque appelant — la liaison
 *    expression↔paramètre est préservée) ;
 *  - **codeDescription.href** : le lien de documentation officiel des
 *    contrôles LINT (page vérifiée — aucune ancre par ID n'existe).
 *
 * Critères (esprit P5) : chaque WorkspaceEdit doré appliqué puis
 * RE-DIAGNOSTIQUÉ fichier par fichier sur un témoin NEUF — 0 ERREUR ;
 * refus honnêtes motivés (oracle) ; actions DIFFÉRÉES (clé + positions).
 *
 * Marqueurs : `§` le caret simple.
 */
class ComplementCatalogTest {

    /** Le moteur sur une racine temporaire : Main.java + fichiers annexes. */
    private fun engineWith(source: String, vararg others: Pair<String, String>): Pair<JavaEngine, String> {
        val root = Files.createTempDirectory("cat-complement")
        Files.createDirectories(root.resolve("demo"))
        val path = "demo/Main.java"
        root.resolve("demo").resolve("Main.java").writeText(source)
        for ((name, text) in others) {
            root.resolve("demo").resolve(name).writeText(text)
        }
        return JavaEngine(roots = listOf(root)) to path
    }

    /** Les sources par fichier RELATIF (demo/X.java) d'une racine. */
    private fun sourcesOf(vararg files: Pair<String, String>): Map<String, String> = files.toMap()

    /** Applique une map d'éditions MULTI-FICHIERS (clé : chemin disque). */
    private fun applyProject(sources: Map<String, String>, edits: Map<String, List<EditText>>): Map<String, String> {
        val result = HashMap(sources)
        for ((file, list) in edits) {
            val relative = file.substringAfter("/demo/")
            val old = result[relative] ?: continue
            result[relative] = applyEdits(old, list)
        }
        return result
    }

    /** Les ERREURS de CHAQUE fichier, re-diagnostiqués sur un témoin NEUF (esprit P5). */
    private fun errorsOf(sources: Map<String, String>): Map<String, Int> {
        val root = Files.createTempDirectory("cat-verifie")
        Files.createDirectories(root.resolve("demo"))
        for ((name, text) in sources) {
            root.resolve("demo").resolve(name).writeText(text)
        }
        val witness = JavaEngine(roots = listOf(root))
        return sources.mapValues { (name, text) ->
            witness.diagnose("demo/$name", text).count { it.severity == Severity.ERROR }
        }
    }

    /** Les arguments sérialisés d'une commande différée. */
    private fun argumentsOf(action: jo.codeide.lsp.java.codeactions.ActionCode): List<String> =
        (action.commande as? ModCommande.Differee)?.arguments ?: emptyList()

    /** Le quickfix d'ajout de paramètres servi sur les diagnostics du document. */
    private fun actionAddition(engine: JavaEngine, path: String, source: String): jo.codeide.lsp.java.codeactions.ActionCode? {
        val diagnostics = engine.diagnose(path, source)
        return engine.actionsCode(path, source, diagnostics)
            .firstOrNull { (it.commande as? ModCommande.Differee)?.key == jo.codeide.lsp.java.codeactions.FixerAdditionParameters.KEY_ADD_PARAMETERS }
    }

    // ------------------------------------------------------------------ //
    // Ajout de paramètres — la MÉTHODE
    // ------------------------------------------------------------------ //

    @Test
    fun `add some parameters dore the signature and serves all defauts aux callers (multi-files)`() {
        val source = """
            package demo;
            public class Main {
                int calcul(int a) { return a * 2; }
                int appel() { return calcul(3, "x", 4L); }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                int appelDistant(Main m) { return m.calcul(4); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source, "Client.java" to client)
        val action = actionAddition(engine, path, source)
        assertNotNull(action, "le quickfix d'ajout est servi sur l'appel fautif")
        assertEquals("Ajouter les 2 paramètres manquants à « calcul »", action!!.title)

        val verdict = engine.additionParametersSure(path, source, argumentsOf(action).first().toInt())
        assertNotNull(verdict, "l'oracle sert le verdict")
        assertNull(verdict!!.patternRefusal, "aucun refus : ${verdict.patternRefusal}")
        assertEquals(2, verdict.added, "deux paramètres ajoutés (String, long)")
        assertEquals(1, verdict.callers, "l'appelant distant de l'ancienne arité")

        val applied = applyProject(sourcesOf("Main.java" to source, "Client.java" to client), verdict.edits!!)
        assertEquals(
            "int calcul(int a, String texte, long nombre) { return a * 2; }",
            Regex("int calcul\\([^)]*\\) \\{ return a \\* 2; \\}").find(applied["Main.java"]!!)!!.value,
            "la signature est étendue des types résolus",
        )
        assertTrue(applied["Main.java"]!!.contains("calcul(3, \"x\", 4L)"), "le site fautif ne se retouche pas (il porte déjà les futurs paramètres)")
        assertTrue(applied["Client.java"]!!.contains("m.calcul(4, null, 0)"), "l'appelant reçoit les valeurs par défaut")

        val errors = errorsOf(applied)
        assertTrue(errors.values.all { it == 0 }, "re-diagnose 0 erreur partout : $errors")
    }

    @Test
    fun `add un parameter raccourcit the type and pose l import in the file declaring`() {
        val source = """
            package demo;
            public class Main {
                int total(int a) { return a; }
                int appel() { return total(3, new java.math.BigDecimal("1")); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        val action = actionAddition(engine, path, source)
        assertNotNull(action, "le quickfix est servi (1 paramètre manquant)")
        assertEquals("Ajouter le paramètre manquant à « total »", action!!.title)

        val verdict = engine.additionParametersSure(path, source, argumentsOf(action).first().toInt())
        assertNull(verdict!!.patternRefusal)
        val mainApplied = applyEdits(source, verdict.edits!![verdict.edits.keys.first()]!!)
        assertTrue(mainApplied.contains("import java.math.BigDecimal;"), "l'import du type raccourci est posé dans le fichier déclarant")
        assertTrue(mainApplied.contains("int total(int a, BigDecimal bigDecimal)"), "le FQN est raccourci vers le nom simple : ${Regex("int total\\([^)]*\\)").find(mainApplied)!!.value}")
        assertTrue(mainApplied.contains("total(3, new java.math.BigDecimal(\"1\"))"), "le site fautif ne se retouche pas")

        val errors = errorsOf(mapOf("Main.java" to mainApplied))
        assertEquals(0, errors["Main.java"], "re-diagnose 0 erreur")
    }

    @Test
    fun `l action n is pas served without argument excedentaire ni on un null literral`() {
        val source = """
            package demo;
            public class Main {
                int calcul(int a) { return a * 2; }
                int mismatch() { return calcul("x"); }
                int nul() { return calcul(3, null); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        // mismatch pur (aucun argument excédentaire) et null littéral (type
        // inconnu) : la liste ne sert RIEN.
        assertNull(actionAddition(engine, path, source), "aucune action d'ajout sur ces profils")
        // L'oracle confirme : le premier site fautif est un mismatch pur.
        val diagnostics = engine.diagnose(path, source).filter { it.code == "67108979" }
        assertTrue(diagnostics.isNotEmpty(), "les deux appels fautifs émettent ParameterMismatch")
        val verdict = engine.additionParametersSure(path, source, diagnostics.first().range.startOffset)
        assertNotNull(verdict)
        assertEquals("mismatch", verdict!!.patternRefusal, "pur mismatch de types : pas un ajout")
    }

    // ------------------------------------------------------------------ //
    // Ajout de paramètres — le CONSTRUCTEUR
    // ------------------------------------------------------------------ //

    @Test
    fun `etendre the constructor dore the signature and serves all defauts aux others new`() {
        val source = """
            package demo;
            public class Main {
                private int a;
                public Main(int a) { this.a = a; }
                void ctor() { new Main(1, "y"); }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                Client() { new Main(2); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source, "Client.java" to client)
        val action = actionAddition(engine, path, source)
        assertNotNull(action, "le quickfix d'extension est servi sur le new fautif")
        assertEquals("Étendre le constructeur « Main »", action!!.title)

        val verdict = engine.additionParametersSure(path, source, argumentsOf(action).first().toInt())
        assertNull(verdict!!.patternRefusal, "aucun refus : ${verdict.patternRefusal}")
        assertEquals(1, verdict.added)

        val applied = applyProject(sourcesOf("Main.java" to source, "Client.java" to client), verdict.edits!!)
        assertTrue(applied["Main.java"]!!.contains("public Main(int a, String texte)"), "le constructeur est étendu : ${Regex("public Main\\([^)]*\\)").find(applied["Main.java"]!!)!!.value}")
        assertTrue(applied["Main.java"]!!.contains("new Main(1, \"y\")"), "le site fautif ne se retouche pas")
        assertTrue(applied["Client.java"]!!.contains("new Main(2, null)"), "l'autre site new reçoit la valeur par défaut")

        val errors = errorsOf(applied)
        assertTrue(errors.values.all { it == 0 }, "re-diagnose 0 erreur partout : $errors")
    }

    // ------------------------------------------------------------------ //
    // Ajout de paramètres — refus honnêtes (oracle)
    // ------------------------------------------------------------------ //

    @Test
    fun `all refusal honnetes of l addition portent their pattern (oracle)`() {
        // SURCHARGE : deux méthodes du même sélecteur — étendre le candidat
        // le plus proche serait le choix d'ecj, pas celui de l'utilisateur.
        val overload = """
            package demo;
            public class Main {
                int calcul(int a) { return a; }
                int calcul(String s) { return s.length(); }
                int appel() { return calcul(3, "x"); }
            }
        """.trimIndent()
        engineWith(overload).let { (engine, path) ->
            val action = actionAddition(engine, path, overload)
            assertNotNull(action, "la liste sert (gardes locales passées)")
            val verdict = engine.additionParametersSure(path, overload, argumentsOf(action!!).first().toInt())
            assertEquals("surcharge", verdict!!.patternRefusal)
        }

        // VARARGS : le rang d'un argument étalé ne se sait pas à l'appel.
        val varargs = """
            package demo;
            public class Main {
                int somme(int... b) { return b.length; }
                int appel() { return somme(1, "x"); }
            }
        """.trimIndent()
        engineWith(varargs).let { (engine, path) ->
            val action = actionAddition(engine, path, varargs)
            assertNotNull(action)
            val verdict = engine.additionParametersSure(path, varargs, argumentsOf(action!!).first().toInt())
            assertEquals("varargs", verdict!!.patternRefusal)
        }

        // HÉRARCHIE : la méthode outrepasse — la classe entière devrait suivre.
        val hierarchy = """
            package demo;
            public class Main {
                int appel(Sub s) { return s.calcul(3, "x"); }
            }
        """.trimIndent()
        val base = """
            package demo;
            public class Base {
                int calcul(int a) { return a; }
            }
        """.trimIndent()
        val sub = """
            package demo;
            public class Sub extends Base {
                @Override
                int calcul(int a) { return a * 2; }
            }
        """.trimIndent()
        engineWith(hierarchy, "Base.java" to base, "Sub.java" to sub).let { (engine, path) ->
            val action = actionAddition(engine, path, hierarchy)
            assertNotNull(action)
            val verdict = engine.additionParametersSure(path, hierarchy, argumentsOf(action!!).first().toInt())
            assertEquals("hierarchie", verdict!!.patternRefusal)
        }

        // BINAIRE : la méthode visée vit dans le JDK — rien à étendre.
        val binary = """
            package demo;
            public class Main {
                int appel() { return Math.max(1, 2, 3); }
            }
        """.trimIndent()
        engineWith(binary).let { (engine, path) ->
            val action = actionAddition(engine, path, binary)
            assertNotNull(action, "la liste sert (arithmétique des arguments seule)")
            val verdict = engine.additionParametersSure(path, binary, argumentsOf(action!!).first().toInt())
            assertEquals("binaire", verdict!!.patternRefusal)
        }

        // SANS CONSTRUCTEUR : le constructeur par défaut est synthétique.
        val withoutCtor = """
            package demo;
            public class Main {
                int a;
                void ctor() { new Main(1, "y"); }
            }
        """.trimIndent()
        engineWith(withoutCtor).let { (engine, path) ->
            val action = actionAddition(engine, path, withoutCtor)
            assertNotNull(action)
            val verdict = engine.additionParametersSure(path, withoutCtor, argumentsOf(action!!).first().toInt())
            assertEquals("sansConstructeur", verdict!!.patternRefusal)
        }
    }

    // ------------------------------------------------------------------ //
    // Réordonnancement
    // ------------------------------------------------------------------ //

    @Test
    fun `move un parameter exchange all fragments and all arguments some callers (multi-files)`() {
        val source = """
            package demo;
            public class Main {
                String formater(int nombre, String §texte) { return texte + nombre; }
                String appel() { return formater(3, "x"); }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                String appelDistant(Main m) { return m.formater(4, "y"); }
            }
        """.trimIndent()
        val propre = source.replace("§", "")
        val position = source.indexOf("§")
        val (engine, path) = engineWith(propre, "Client.java" to client)

        // La liste sert GAUCHE seulement (le paramètre est TERMINAL — les
        // paramètres SONT utilisés : ils se déplacent avec leurs lectures).
        val actions = engine.intents(path, propre, position, position)
            .filter { it.kind == "refactor.rewrite.signature" }
        val left = actions.firstOrNull { it.title.contains("vers la gauche") }
        val right = actions.firstOrNull { it.title.contains("vers la droite") }
        assertNotNull(left, "le déplacement vers la gauche est servi")
        assertNull(right, "le paramètre terminal ne se déplace pas vers la droite")
        assertEquals("Déplacer le paramètre « texte » vers la gauche", left!!.title)

        val verdict = engine.moveParameterSure(path, propre, position, -1)
        assertNotNull(verdict)
        assertNull(verdict!!.patternRefusal, "aucun refus : ${verdict.patternRefusal}")

        val applied = applyProject(sourcesOf("Main.java" to propre, "Client.java" to client), verdict.edits!!)
        assertEquals(
            "String formater(String texte, int nombre) { return texte + nombre; }",
            Regex("String formater\\([^)]*\\) \\{ return texte \\+ nombre; \\}").find(applied["Main.java"]!!)!!.value,
            "les deux fragments s'échangent (virgule et blancs intermédiaires intacts)",
        )
        assertTrue(applied["Main.java"]!!.contains("formater(\"x\", 3)"), "l'appel local échange ses arguments")
        assertTrue(applied["Client.java"]!!.contains("m.formater(\"y\", 4)"), "l'appelant distant échange ses arguments")

        val errors = errorsOf(applied)
        assertTrue(errors.values.all { it == 0 }, "la liaison expression↔paramètre est préservée (0 erreur) : $errors")
    }

    @Test
    fun `move to the right the first parameter (dore and re-diagnostique)`() {
        val source = """
            package demo;
            public class Main {
                String formater(int §nombre, String texte) { return texte + nombre; }
                String appel() { return formater(3, "x"); }
            }
        """.trimIndent()
        val propre = source.replace("§", "")
        val position = source.indexOf("§")
        val (engine, path) = engineWith(propre)

        val actions = engine.intents(path, propre, position, position).filter { it.kind == "refactor.rewrite.signature" }
        assertNull(actions.firstOrNull { it.title.contains("vers la gauche") }, "le premier paramètre n'a pas de voisin gauche")
        assertNotNull(actions.firstOrNull { it.title.contains("vers la droite") }, "le déplacement vers la droite est servi")

        val verdict = engine.moveParameterSure(path, propre, position, +1)
        assertNull(verdict!!.patternRefusal)
        val applied = applyProject(sourcesOf("Main.java" to propre), verdict.edits!!)
        assertEquals("String formater(String texte, int nombre) { return texte + nombre; }", Regex("String formater\\([^)]*\\) \\{ return texte \\+ nombre; \\}").find(applied["Main.java"]!!)!!.value)
        assertTrue(applied["Main.java"]!!.contains("formater(\"x\", 3)"), "l'appel échange ses arguments")
        assertEquals(0, errorsOf(applied)["Main.java"])
    }

    @Test
    fun `all refusal honnetes of move portent their pattern (oracle)`() {
        // VARARGS : l'échange toucherait le paramètre étalé (toujours dernier).
        val varargs = """
            package demo;
            public class Main {
                int somme(int §a, int... b) { return a + b.length; }
            }
        """.trimIndent()
        val propreVarargs = varargs.replace("§", "")
        engineWith(propreVarargs).let { (engine, path) ->
            val actions = engine.intents(path, propreVarargs, varargs.indexOf("§"), varargs.indexOf("§"))
                .filter { it.kind == "refactor.rewrite.signature" }
            assertTrue(actions.none { it.title.contains("Déplacer") }, "aucun déplacement servi à la frontière varargs : ${actions.map { it.title }}")
            val verdict = engine.moveParameterSure(path, propreVarargs, varargs.indexOf("§"), +1)
            assertEquals("varargs", verdict!!.patternRefusal)
        }

        // SURCHARGE : l'échange d'arguments aux sites d'appel pourrait
        // déplacer la résolution vers l'autre surcharge.
        val overload = """
            package demo;
            public class Main {
                void m(int a, String §b) { }
                void m(String a, int b) { }
                void appel() { m(1, "x"); }
            }
        """.trimIndent()
        val propreOverload = overload.replace("§", "")
        engineWith(propreOverload).let { (engine, path) ->
            val position = overload.indexOf("§")
            val actions = engine.intents(path, propreOverload, position, position).filter { it.kind == "refactor.rewrite.signature" }
            assertNotNull(actions.firstOrNull { it.title.contains("Déplacer") }, "la liste sert (gardes locales passées)")
            val verdict = engine.moveParameterSure(path, propreOverload, position, -1)
            assertEquals("surcharge", verdict!!.patternRefusal)
        }

        // RÉFÉRENCE DE MÉTHODE : `this::m` fixe la forme.
        val withRef = """
            package demo;
            public class Main {
                String m(int §a, String b) { return b + a; }
                java.util.function.BiFunction<Integer, String, String> ref = this::m;
            }
        """.trimIndent()
        engineWith(withRef.replace("§", "")).let { (engine, path) ->
            val verdict = engine.moveParameterSure(path, withRef.replace("§", ""), withRef.indexOf("§"), +1)
            assertEquals("referenceMethode", verdict!!.patternRefusal, "un X::m visant la méthode fixe sa forme")
        }
    }

    // ------------------------------------------------------------------ //
    // codeDescription.href (G-023 — solde V-G (e))
    // ------------------------------------------------------------------ //

    @Test
    fun `the link of documentation is servi for the provenance lint only (verified, without ancre per id)`() {
        val map = jo.codeide.lsp.java.protocol.LspConverter.map("int x = 0;")
        val lint = Diagnostic(Severity.WARNING, "Recycle", TextRange(0, 3), code = "Recycle", source = "lint")
        val ecj = Diagnostic(Severity.ERROR, "erreur", TextRange(0, 3), code = "16777218")
        val inspection = Diagnostic(Severity.WARNING, "cast inutile", TextRange(0, 3), source = "inspection")

        val hrefLint = jo.codeide.lsp.java.protocol.LspConverter.diagnostic(lint, map).lsp.codeDescription
        assertNotNull(hrefLint, "un contrôle lint porte son lien de documentation")
        assertEquals("https://developer.android.com/studio/write/lint", hrefLint!!.href, "la page officielle des contrôles lint (vérifiée : aucune ancre par ID)")

        assertNull(jo.codeide.lsp.java.protocol.LspConverter.diagnostic(ecj, map).lsp.codeDescription, "un diagnostic ecj n'a pas de href (aucune page officielle stable par erreur)")
        assertNull(jo.codeide.lsp.java.protocol.LspConverter.diagnostic(inspection, map).lsp.codeDescription, "une inspection n'a pas de href (documenté)")
    }
}
