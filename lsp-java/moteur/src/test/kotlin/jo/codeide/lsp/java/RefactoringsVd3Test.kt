package jo.codeide.lsp.java

import jo.codeide.lsp.java.codeactions.ModCommande
import jo.codeide.lsp.java.tools.EditText
import jo.codeide.lsp.java.tools.applyEdits
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vague V-D TRANCHE 3 (ADR 0027 (e) — « reste la tranche 3 ») : change
 * signature (suppression de paramètre + graphe des appelants
 * MULTI-FICHIERS), suppression HIÉRARCHIQUE (chaîne d'overrides),
 * inline de constante MULTI-FICHIERS, création de champ sur UndefinedField.
 *
 * Critères (plan 04 §V-D) :
 *  - chaque capacité : WorkspaceEdit DORÉ (texte exact après application,
 *    TOUS les fichiers touchés) ;
 *  - le résultat est COMPILABLE (zéro ERREUR au re-diagnose — esprit P5,
 *    chaque fichier re-diagnostiqué) ;
 *  - les refactorings voyagent DIFFÉRÉS (clé + positions — ADR 0027 (f)) ;
 *  - refus honnêtes (R1) : paramètre utilisé, varargs, hiérarchie,
 *    référence de méthode, usage bloquant la chaîne ;
 *  - l'oracle `changementSignatureSure` / `suppressionHierarchiqueSure`
 *    porte ses motifs.
 *
 * Marqueurs : `§` le caret simple.
 */
class RefactoringsVd3Test {

    /** Le moteur sur une racine temporaire : Main.java + fichiers annexes. */
    private fun engineWith(source: String, vararg others: Pair<String, String>): Pair<JavaEngine, String> {
        val root = Files.createTempDirectory("vd3-refactorings")
        Files.createDirectories(root.resolve("demo"))
        val path = "demo/Main.java"
        root.resolve("demo").resolve("Main.java").writeText(source)
        for ((name, text) in others) {
            root.resolve("demo").resolve(name).writeText(text)
        }
        return JavaEngine(roots = listOf(root)) to path
    }

    /** Le moteur sur des fichiers NOMMÉS (le nom PUBLIC doit suivre le fichier — mesuré). */
    private fun engineFiles(vararg files: Pair<String, String>): JavaEngine {
        val root = Files.createTempDirectory("vd3-fichiers")
        Files.createDirectories(root.resolve("demo"))
        for ((name, text) in files) {
            root.resolve("demo").resolve(name).writeText(text)
        }
        return JavaEngine(roots = listOf(root))
    }

    /** Le caret (offset) du marqueur § dans la source. */
    private fun caret(source: String): Int = source.indexOf("§")

    /** La source sans marqueur. */
    private fun propre(source: String): String = source.replace("§", "")

    /** Les arguments sérialisés d'une commande différée. */
    private fun argumentsOf(action: jo.codeide.lsp.java.codeactions.ActionCode): List<String> =
        (action.commande as? ModCommande.Differee)?.arguments ?: emptyList()

    /**
     * Applique une map d'éditions MULTI-FICHIERS à la map des sources
     * (chemins RELATIFS à la racine — `demo/X.java`).
     */
    private fun applyProject(sources: Map<String, String>, edits: Map<String, List<EditText>>): Map<String, String> {
        val result = HashMap(sources)
        for ((file, list) in edits) {
            val relative = file.substringAfter("/demo/")
            val old = result[relative] ?: continue
            result[relative] = applyEdits(old, list)
        }
        return result
    }

    /** Les ERREURS de CHAQUE fichier, re-diagnostiqués sur un témoin NEUF. */
    private fun errorsOf(sources: Map<String, String>): Map<String, Int> {
        val root = Files.createTempDirectory("vd3-verifie")
        Files.createDirectories(root.resolve("demo"))
        for ((name, text) in sources) {
            root.resolve("demo").resolve(name).writeText(text)
        }
        val witness = JavaEngine(roots = listOf(root))
        return sources.mapValues { (name, text) ->
            witness.diagnose("demo/$name", text).count { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
        }
    }

    // ------------------------------------------------------------------ //
    // Change signature — suppression de paramètre
    // ------------------------------------------------------------------ //

    @Test
    fun `remove un parameter dore the signature and all all callers (multi-files)`() {
        val source = """
            package demo;
            public class Main {
                int calcul(int a, int §inutilise) { return a * 2; }
                int appel() { return calcul(3, 0); }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                int appelDistant(Main m) { return m.calcul(4, 5); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source), "Client.java" to client)
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val change = actions.firstOrNull { it.kind == "refactor.rewrite.signature" }
        assertNotNull(change, "le change signature est servi au caret du paramètre : ${actions.map { it.kind }}")
        val edits = engine.resolveActionProject(path, propre(source), "refactor.supprimerParametre", argumentsOf(change!!))
        assertNotNull(edits, "le resolve rend les éditions multi-fichiers")
        assertEquals(setOf("Main.java", "Client.java"), edits!!.keys.map { it.substringAfter("/demo/") }.toSet(), "la déclaration ET l'appelant distant sont retouchés")
        val after = applyProject(
            mapOf("Main.java" to propre(source), "Client.java" to client),
            edits,
        )
        assertEquals(
            """
            package demo;
            public class Main {
                int calcul(int a) { return a * 2; }
                int appel() { return calcul(3); }
            }
        """.trimIndent(),
            after["Main.java"],
            "WorkspaceEdit doré : la signature ET l'appel local perdent le paramètre",
        )
        assertEquals(
            """
            package demo;
            public class Client {
                int appelDistant(Main m) { return m.calcul(4); }
            }
        """.trimIndent(),
            after["Client.java"],
            "WorkspaceEdit doré : l'appelant DISTANT perd son argument",
        )
        assertEquals(mapOf("Main.java" to 0, "Client.java" to 0), errorsOf(after), "le résultat compile partout")
    }

    @Test
    fun `remove the first parameter dore all calls unaires restants`() {
        val source = """
            package demo;
            public class Main {
                int calcul(int §bruit, int utile) { return utile; }
                int appel() { return calcul(9, 8); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val edits = engine.resolveActionProject(path, propre(source), "refactor.supprimerParametre", listOf(position.toString()))
        assertNotNull(edits)
        val after = applyProject(mapOf("Main.java" to propre(source)), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                int calcul(int utile) { return utile; }
                int appel() { return calcul(8); }
            }
        """.trimIndent(),
            after["Main.java"],
            "le PREMIER argument emmène sa virgule suivante",
        )
        assertEquals(0, errorsOf(after)["Main.java"], "le résultat compile")
    }

    @Test
    fun `remove the parameter unique dore un call without arguments`() {
        val source = """
            package demo;
            public class Main {
                int compteur(int §silence) { return 0; }
                int appel() { return compteur(1); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val edits = engine.resolveActionProject(path, propre(source), "refactor.supprimerParametre", listOf(position.toString()))
        assertNotNull(edits)
        val after = applyProject(mapOf("Main.java" to propre(source)), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                int compteur() { return 0; }
                int appel() { return compteur(); }
            }
        """.trimIndent(),
            after["Main.java"],
            "un argument SEUL part sans virgule (les parenthèses restent)",
        )
        assertEquals(0, errorsOf(after)["Main.java"])
    }

    @Test
    fun `remove un parameter of constructor retouche all sites new and this`() {
        val source = """
            package demo;
            public class Main {
                Main(int a, int §bruit) { }
                Main() { this(1, 2); }
                Main creer() { return new Main(3, 4); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val edits = engine.resolveActionProject(path, propre(source), "refactor.supprimerParametre", listOf(position.toString()))
        assertNotNull(edits, "les sites new et this(…) comptent comme appelants")
        val after = applyProject(mapOf("Main.java" to propre(source)), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                Main(int a) { }
                Main() { this(1); }
                Main creer() { return new Main(3); }
            }
        """.trimIndent(),
            after["Main.java"],
            "le constructeur, le this(…) et le new X(…) perdent l'argument",
        )
        assertEquals(0, errorsOf(after)["Main.java"])
    }

    @Test
    fun `refused the parameter used in the body (oracle motive)`() {
        val source = """
            package demo;
            public class Main {
                int calcul(int a, int §b) { return a + b; }
                int appel() { return calcul(3, 4); }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        // NOTE DE CONTRAT (complément de catalogue — ADR 0032) : le kind
        // refactor.rewrite.signature porte désormais AUSSI le
        // RÉORDONNANCEMENT (un paramètre LU se DÉPLACE avec ses lectures —
        // c'est la SUPPRESSION qui refuse) : la garde R1 se prouve sur le
        // TITRE de suppression, plus sur le kind seul.
        assertTrue(
            engine.intents(path, propre(source), position, position).none { it.kind == "refactor.rewrite.signature" && it.title.startsWith("Supprimer") },
            "un paramètre LU dans le corps ne se SUPPRIME pas (R1)",
        )
        val verdict = engine.changeSignatureSure(path, propre(source), position)
        assertNotNull(verdict)
        assertEquals("utilise", verdict!!.patternRefusal, "l'oracle porte le motif")
        assertNull(verdict.edits)
    }

    @Test
    fun `refused the parameter varargs and the method d a hierarchy (oracle motive)`() {
        val source = """
            package demo;
            public class Main {
                void ecrire(String... §parties) { }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.changeSignatureSure(path, propre(source), position)
        assertNotNull(verdict)
        assertEquals("varargs", verdict!!.patternRefusal, "le rang d'un argument varargs ne se sait pas à l'appel")

        val hierarchy = """
            package demo;
            public class Main extends Base {
                @Override int calc(int a, int §b) { return a; }
            }
        """.trimIndent()
        val base = """
            package demo;
            public abstract class Base {
                abstract int calc(int a, int b);
            }
        """.trimIndent()
        val moteur2 = engineFiles("Main.java" to propre(hierarchy), "Base.java" to base)
        val position2 = caret(hierarchy)
        val verdict2 = moteur2.changeSignatureSure("demo/Main.java", propre(hierarchy), position2)
        assertNotNull(verdict2)
        assertEquals("hierarchie", verdict2!!.patternRefusal, "changer une méthode qui outrepasse casserait le contrat du supertype")
    }

    @Test
    fun `refused the reference of method qui fixed the forme (oracle motive)`() {
        val source = """
            package demo;
            public class Main {
                static int calcul(int a, int §bruit) { return a; }
                java.util.function.IntBinaryOperator ref() { return Main::calcul; }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.changeSignatureSure(path, propre(source), position)
        assertNotNull(verdict)
        assertEquals("referenceMethode", verdict!!.patternRefusal, "un X::m fixe la forme de la méthode")
        assertNull(verdict.edits)
    }

    // ------------------------------------------------------------------ //
    // Suppression hiérarchique
    // ------------------------------------------------------------------ //

    @Test
    fun `remove a method and sa hierarchy dore all two maillons`() {
        val sub = """
            package demo;
            public class Sub extends Base {
                @Override
                void §obsolete() { }
            }
        """.trimIndent()
        val base = """
            package demo;
            public class Base {
                void obsolete() { }
            }
        """.trimIndent()
        val engine = engineFiles("Sub.java" to propre(sub), "Base.java" to base)
        val path = "demo/Sub.java"
        val position = caret(sub)
        val actions = engine.intents(path, propre(sub), position, position)
        val hierarchical = actions.firstOrNull { it.kind == "refactor.rewrite.delete" }
        assertNotNull(hierarchical, "la suppression hiérarchique est servie au caret d'une méthode qui outrepasse : ${actions.map { it.kind }}")
        assertEquals("Supprimer « obsolete » et sa hiérarchie", hierarchical!!.title)

        val verdict = engine.removalHierarchicalSure(path, propre(sub), position)
        assertNotNull(verdict)
        assertEquals(2, verdict!!.members.size, "la chaîne porte la cible ET sa outrépassée")
        assertTrue(verdict.blocking.isEmpty(), "aucun usage hors chaîne")
        val after = applyProject(
            mapOf("Sub.java" to propre(sub), "Base.java" to base),
            verdict.edits!!,
        )
        assertEquals(
            """
            package demo;
            public class Sub extends Base {
            }
        """.trimIndent(),
            after["Sub.java"],
            "l'override quitte le sous-type",
        )
        assertEquals(
            """
            package demo;
            public class Base {
            }
        """.trimIndent(),
            after["Base.java"],
            "la outrépassée quitte le supertype",
        )
        assertEquals(mapOf("Sub.java" to 0, "Base.java" to 0), errorsOf(after), "le résultat compile (aucun @Override orphelin)")
    }

    @Test
    fun `the chain d overrides refused on un usage outside chain (oracle)`() {
        val sub = """
            package demo;
            public class Sub extends Base {
                @Override
                void §obsolete() { }
            }
        """.trimIndent()
        val base = """
            package demo;
            public class Base {
                void obsolete() { }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                void travail(Base b) { b.obsolete(); }
            }
        """.trimIndent()
        val engine = engineFiles("Sub.java" to propre(sub), "Base.java" to base, "Client.java" to client)
        val path = "demo/Sub.java"
        val position = caret(sub)
        val verdict = engine.removalHierarchicalSure(path, propre(sub), position)
        assertNotNull(verdict)
        assertTrue(verdict!!.blocking.isNotEmpty(), "l'appel via le supertype FERME la porte")
        assertNull(verdict.edits, "aucune édition servie sur blocage")
        assertNull(
            engine.resolveActionProject(path, propre(sub), "refactor.supprimerHierarchique", listOf(position.toString())),
            "le resolve refuse honnêtement",
        )
    }

    @Test
    fun `the safe delete simple refused the method outrepassee per un sub-type (guard V-D3)`() {
        val base = """
            package demo;
            public class Base {
                void §obsolete() { }
            }
        """.trimIndent()
        val sub = """
            package demo;
            public class Sub extends Base {
                @Override
                void obsolete() { }
            }
        """.trimIndent()
        val engine = engineFiles("Base.java" to propre(base), "Sub.java" to sub)
        val path = "demo/Base.java"
        val position = caret(base)
        val verdict = engine.removalSure(path, propre(base), position)
        assertNotNull(verdict)
        assertEquals(
            "hierarchie",
            verdict!!.patternRefusal,
            "la clé d'usages ne suit PAS la hiérarchie descendante : un maillon orphelin ne compile pas — refus motivé (garde V-D3)",
        )
        assertNull(verdict.edits)
    }

    // ------------------------------------------------------------------ //
    // Inline de constante MULTI-FICHIERS
    // ------------------------------------------------------------------ //

    @Test
    fun `mettre a constante en line a travers all the project`() {
        val source = """
            package demo;
            public class Main {
                public static final int §MAX = 100;
                int plafond() { return MAX; }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                int plafondDistant() { return Main.MAX; }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source), "Client.java" to client)
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val inline = actions.firstOrNull { it.kind == "refactor.inline.constant" }
        assertNotNull(inline, "l'inline de constante est servi : ${actions.map { it.kind }}")
        assertEquals("refactor.mettreEnLigneConstanteProjet", (inline!!.commande as ModCommande.Differee).key, "la clé PROJET (multi-fichiers, V-D3)")

        val edits = engine.resolveActionProject(path, propre(source), "refactor.mettreEnLigneConstanteProjet", argumentsOf(inline))
        assertNotNull(edits)
        val after = applyProject(mapOf("Main.java" to propre(source), "Client.java" to client), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                int plafond() { return 100; }
            }
        """.trimIndent(),
            after["Main.java"],
            "la déclaration quitte son fichier, l'usage local reçoit la valeur",
        )
        assertEquals(
            """
            package demo;
            public class Client {
                int plafondDistant() { return 100; }
            }
        """.trimIndent(),
            after["Client.java"],
            "la référence QUALIFIÉE est remplacée ENTIÈRE (Main.MAX devient 100)",
        )
        assertEquals(mapOf("Main.java" to 0, "Client.java" to 0), errorsOf(after))
    }

    @Test
    fun `a constante negative se met between parentheses in all all files`() {
        val source = """
            package demo;
            public class Main {
                public static final int §SEUIL = -42;
                int bas() { return SEUIL; }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                int produit() { return Main.SEUIL * 2; }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source), "Client.java" to client)
        val position = caret(source)
        val edits = engine.resolveActionProject(path, propre(source), "refactor.mettreEnLigneConstanteProjet", listOf(position.toString()))
        assertNotNull(edits)
        val after = applyProject(mapOf("Main.java" to propre(source), "Client.java" to client), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                int bas() { return (-42); }
            }
        """.trimIndent(),
            after["Main.java"],
            "la valeur négative se met entre parenthèses (miroir tranche 2)",
        )
        assertEquals(
            """
            package demo;
            public class Client {
                int produit() { return (-42) * 2; }
            }
        """.trimIndent(),
            after["Client.java"],
        )
        assertEquals(0, errorsOf(after)["Client.java"])
    }

    // ------------------------------------------------------------------ //
    // Création de champ sur UndefinedField
    // ------------------------------------------------------------------ //

    @Test
    fun `create the field this pointe in the file current (type infere)`() {
        val source = """
            package demo;
            public class Main {
                void travail() { this.compteur = 3; }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        val diagnostics = engine.diagnose(path, source).filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
        val undefinedField = diagnostics.firstOrNull {
            it.code?.removePrefix("ecj:")?.toLongOrNull() == 33554502L
        }
        assertNotNull(undefinedField, "le diagnostic UndefinedField est servi : ${diagnostics.map { it.code }}")

        val actions = engine.actionsCode(path, source, diagnostics)
        val creation = actions.firstOrNull { it.kind == "quickfix.create.field" }
        assertNotNull(creation, "la création de champ est servie sur UndefinedField : ${actions.map { it.kind }}")

        val edits = engine.resolveActionProject(
            path, source,
            jo.codeide.lsp.java.codeactions.FixerCreationField.KEY_CREATE_FIELD,
            argumentsOf(creation!!),
        )
        assertNotNull(edits)
        val after = applyProject(mapOf("Main.java" to source), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                private int compteur = 0;
                void travail() { this.compteur = 3; }
            }
        """.trimIndent(),
            after["Main.java"],
            "le champ naît en tête des membres, typé par la valeur affectée",
        )
        assertEquals(0, errorsOf(after)["Main.java"], "le résultat compile (esprit P5)")
    }

    @Test
    fun `create the field d un receiver remote ecrit in the file of type declaring`() {
        val source = """
            package demo;
            public class Main {
                void travail(Util u) { u.total = 5; }
            }
        """.trimIndent()
        val util = """
            package demo;
            public class Util {
                int connu = 1;
            }
        """.trimIndent()
        val (engine, path) = engineWith(source, "Util.java" to util)
        val diagnostics = engine.diagnose(path, source).filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
        val undefinedField = diagnostics.firstOrNull {
            it.code?.removePrefix("ecj:")?.toLongOrNull() == 33554502L
        }
        assertNotNull(undefinedField, "UndefinedField sur u.total : ${diagnostics.map { it.code }}")

        val actions = engine.actionsCode(path, source, diagnostics)
        val creation = actions.firstOrNull { it.kind == "quickfix.create.field" }
        assertNotNull(creation)

        val edits = engine.resolveActionProject(
            path, source,
            jo.codeide.lsp.java.codeactions.FixerCreationField.KEY_CREATE_FIELD,
            argumentsOf(creation!!),
        )
        assertNotNull(edits, "l'édition vit dans le fichier du type DÉCLARANT")
        assertEquals(setOf("Util.java"), edits!!.keys.map { it.substringAfter("/demo/") }.toSet(), "SEUL le fichier déclarant est retouché")
        val after = applyProject(mapOf("Main.java" to source, "Util.java" to util), edits)
        assertEquals(
            """
            package demo;
            public class Util {
                int total = 0;
                int connu = 1;
            }
        """.trimIndent(),
            after["Util.java"],
            "le champ naît dans Util — en tête des membres réels, de VISIBILITÉ PACKAGE (le récepteur vit hors du type)",
        )
        assertEquals(mapOf("Main.java" to 0, "Util.java" to 0), errorsOf(after), "le résultat compile partout")
    }

    @Test
    fun `create the field refused un receiver binary (refusal honest)`() {
        val source = """
            package demo;
            public class Main {
                void travail(String s) { s.longueurInconnue = 3; }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        val diagnostics = engine.diagnose(path, source).filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
        val undefinedField = diagnostics.firstOrNull {
            it.code?.removePrefix("ecj:")?.toLongOrNull() == 33554502L
        }
        assertNotNull(undefinedField, "UndefinedField sur un champ de java.lang.String : ${diagnostics.map { it.code }}")
        val actions = engine.actionsCode(path, source, diagnostics)
        val creation = actions.firstOrNull { it.kind == "quickfix.create.field" }
        assertNotNull(creation, "l'action est servie (différée) — le refus se paie au resolve")
        assertNull(
            engine.resolveActionProject(
                path, source,
                jo.codeide.lsp.java.codeactions.FixerCreationField.KEY_CREATE_FIELD,
                argumentsOf(creation!!),
            ),
            "le type déclarant est BINAIRE : refus honnête (R1) — jamais de champ dans java.lang",
        )
    }
}
