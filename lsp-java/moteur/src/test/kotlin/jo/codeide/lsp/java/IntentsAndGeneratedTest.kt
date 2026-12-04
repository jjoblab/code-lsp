package jo.codeide.lsp.java

import jo.codeide.lsp.java.codeactions.ModCommande
import jo.codeide.lsp.java.tools.applyEdits
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Vague V-D — INTENTIONS et GÉNÉRATION DE CODE (ADR 0027, écarts
 * G-014/G-015/G-020) : les ampoules SANS diagnostic au caret.
 *
 * Critères (ADR 0027 / plan 04) :
 *  - chaque capacité : WorkspaceEdit DORÉ (texte exact après application) ;
 *  - le résultat est COMPILABLE (zéro ERREUR au re-diagnose — esprit P5,
 *    sans diagnostic source : la propriété (c) seule s'applique) ;
 *  - les générateurs voyagent DIFFÉRÉS (clé + positions, éditions au
 *    resolve — ADR 0027 (f)) : la liste ne porte JAMAIS les gros textes ;
 *  - `organizeImports` exposé (M3 — G-020) : l'édition du bloc trié.
 */
class IntentsAndGeneratedTest {

    private fun engineWith(source: String): Pair<JavaEngine, String> {
        val root = Files.createTempDirectory("vd-actions")
        Files.createDirectories(root.resolve("demo"))
        val path = "/demo/Main.java"
        val file = root.resolve("demo").resolve("Main.java")
        file.writeText(source)
        return JavaEngine(roots = listOf(root)) to path
    }

    /** Le caret (offset) d'un marqueur § dans la source. */
    private fun caret(source: String): Int = source.indexOf("§")

    /** La source sans le marqueur. */
    private fun propre(source: String): String = source.replace("§", "")

    @Test
    fun `the getter and the setter se generent au caret d'un field (dore + compilable)`() {
        val source = """
            package demo;
            public class Main {
                private String §nom = "Ada";
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val getter = actions.firstOrNull { it.kind == "source.generate.getter" }
        val setter = actions.firstOrNull { it.kind == "source.generate.setter" }
        val couple = actions.firstOrNull { it.kind == "source.generate.getterSetteur" }
        assertTrue(getter != null && setter != null && couple != null, "les trois actions sont servies : ${actions.map { it.kind }}")
        // DIFFÉRÉES : la liste ne porte PAS les éditions (ADR 0027 (f)).
        assertTrue(getter!!.edits.isEmpty() && getter.commande is ModCommande.Differee, "le générateur voyage différé")

        val edits = engine.resolveAction(path, propre(source), "generer.getter", argumentsOf(getter))
        assertTrue(edits != null && edits.isNotEmpty(), "le resolve rend les éditions du getter")
        val after = applyEdits(propre(source), edits)
        assertEquals(
            """
            package demo;
            public class Main {
                private String nom = "Ada";
                public String getNom() {
                    return nom;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré du getter",
        )
        assertEquals(0, errorsOf(after).size, "le getter généré compile")

        val editsSetter = engine.resolveAction(path, propre(source), "generer.getterSetteur", argumentsOf(couple!!))
        val afterTwo = applyEdits(propre(source), editsSetter!!)
        assertTrue(afterTwo.contains("public void setNom(String nom)"), "le couple porte le setter : $afterTwo")
        assertTrue(afterTwo.contains("this.nom = nom;"), "le setter assigne le champ")
        assertEquals(0, errorsOf(afterTwo).size, "getter+setter générés compilent")
    }

    @Test
    fun `the constructor assigne all fields d'instance (dore + compilable)`() {
        val source = """
            package demo;
            public class §Main {
                private final String nom;
                private final int age;
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val constructor = actions.firstOrNull { it.kind == "source.generate.constructor" }
        assertTrue(constructor != null, "le constructeur est servi au nom du type : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "generer.constructeur", argumentsOf(constructor!!))
        val after = applyEdits(propre(source), edits!!)
        assertTrue(after.contains("public Main(String nom, int age) {"), "signature dorée : $after")
        assertTrue(after.contains("this.nom = nom;") && after.contains("this.age = age;"), "assignations des champs")
        assertEquals(0, errorsOf(after).size, "le constructeur généré compile (final assignés)")
    }

    @Test
    fun `equals hashCode and toString se generent (dore + compilable)`() {
        val source = """
            package demo;
            public class §Main {
                private String nom = "Ada";
                private int age = 36;
                private boolean actif = true;
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val egaliseur = actions.firstOrNull { it.kind == "source.generate.equalsHashcode" }
        val text = actions.firstOrNull { it.kind == "source.generate.toString" }
        assertTrue(egaliseur != null && text != null, "equals/hashCode et toString sont servis : ${actions.map { it.kind }}")

        val afterEgal = applyEdits(propre(source), engine.resolveAction(path, propre(source), "generer.equalsHashcode", argumentsOf(egaliseur!!))!!)
        assertTrue(afterEgal.contains("public boolean equals(Object autre)"), "signature equals")
        assertTrue(afterEgal.contains("Main cela = (Main) autre;"), "cast doré")
        assertTrue(afterEgal.contains("nom == cela.nom") || afterEgal.contains("java.util.Objects.equals(nom, cela.nom)"), "comparaison des champs")
        assertTrue(afterEgal.contains("java.util.Objects.hash(nom, age, actif)"), "hashCode par Objects.hash")
        assertEquals(0, errorsOf(afterEgal).size, "equals/hashCode générés compilent")

        val afterText = applyEdits(propre(source), engine.resolveAction(path, propre(source), "generer.toString", argumentsOf(text!!))!!)
        assertTrue(afterText.contains("public String toString()"), "signature toString")
        assertTrue(afterText.contains("Main{nom=\" + nom + \", age=\" + age + \", actif=\" + actif + \"}\""), "corps doré : $afterText")
        assertEquals(0, errorsOf(afterText).size, "toString généré compile")
    }

    @Test
    fun `all stubs d'overriding implement all abstract (compilable)`() {
        val source = """
            package demo;
            interface Forme {
                double aire();
                String nom();
            }
            public class §Main implements Forme {
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val stubs = actions.filter { it.kind == "source.generate.override" }
        assertEquals(2, stubs.size, "aire() et nom() manquantes : ${stubs.map { it.title }}")
        val edits = engine.resolveAction(path, propre(source), "generer.outrepasser", argumentsOf(stubs[0]))
        val after = applyEdits(propre(source), edits!!)
        assertTrue(after.contains("@Override"), "le stub porte @Override")
        assertTrue(after.contains("public double aire() {") || after.contains("public String nom() {"), "signature du stub : $after")
        assertTrue(after.contains("// TODO : implémenter"), "le stub porte le marqueur TODO")
        // Avant l'édition : les DEUX abstraites manquent ; après UNE : la
        // couverte disparaît, l'autre reste (préexistante, pas nouvelle),
        // et AUCUNE erreur de syntaxe n'apparaît.
        val afterErrors = errorsOf(after)
        assertTrue(afterErrors.none { it.message.contains("Syntax") || it.message.contains("record") }, "aucune erreur de syntaxe : ${afterErrors.map { it.message }}")
        assertTrue(afterErrors.none { it.message.contains("aire()") }, "aire() est couverte par le stub")
        assertTrue(afterErrors.any { it.message.contains("nom()") }, "nom() reste à couvrir (l'autre stub)")
    }

    @Test
    fun `l'intent ternary remplace un if else symetrique of results`() {
        val source = """
            package demo;
            public class Main {
                String etiquette(boolean majeur) {
                    if (majeur) {
                        return "adulte";
                    } else {
                        return "enfant";
                    }
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        val position = source.indexOf("if (majeur)")
        val actions = engine.intents(path, source, position, position)
        val ternary = actions.firstOrNull { it.title.contains("ternaire") }
        assertTrue(ternary != null, "l'intention est servie : ${actions.map { it.title }}")
        assertTrue(ternary!!.edits.isNotEmpty(), "l'intention est EAGER (édits portés)")
        val after = applyEdits(source, ternary.edits)
        assertTrue(after.contains("""return majeur ? "adulte" : "enfant";"""), "ternaire doré : $after")
        assertEquals(0, errorsOf(after).size, "le ternaire compile")
    }

    @Test
    fun `l'intent constante extracted un literal au caret`() {
        val source = """
            package demo;
            public class Main {
                int plafond() {
                    return §42;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val constante = actions.firstOrNull { it.kind == "refactor.extract" && it.title.contains("CONSTANTE_42") }
        assertTrue(constante != null, "l'extraction est servie : ${actions.map { it.title }}")
        val after = applyEdits(propre(source), constante!!.edits)
        assertTrue(after.contains("private static final int CONSTANTE_42 = 42;"), "déclaration dorée : $after")
        assertTrue(after.contains("return CONSTANTE_42;"), "le littéral est remplacé")
        assertEquals(0, errorsOf(after).size, "la constante compile")
    }

    @Test
    fun `l'intent reference of method remplace the lambda a un parameter`() {
        val source = """
            package demo;
            import java.util.function.Function;
            public class Main {
                Function<String, Integer> longueurs() {
                    return s§ -> s.length();
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val reference = actions.firstOrNull { it.title.contains("lambda") }
        assertTrue(reference != null, "l'intention est servie : ${actions.map { it.title }}")
        val after = applyEdits(propre(source), reference!!.edits)
        assertTrue(after.contains("return String::length;"), "référence dorée : $after")
        assertEquals(0, errorsOf(after).size, "la référence de méthode compile")
    }

    @Test
    fun `l'intent var remplace the type exact and l'inverse the retape`() {
        val source = """
            package demo;
            public class Main {
                void go() {
                    String §salut = "bonjour";
                    var compte = 3;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val toVar = actions.firstOrNull { it.title.contains("var") }
        assertTrue(toVar != null, "l'intention var est servie : ${actions.map { it.title }}")
        val after = applyEdits(propre(source), toVar!!.edits)
        assertTrue(after.contains("var salut = \"bonjour\";"), "var doré : $after")
        assertEquals(0, errorsOf(after).size, "var compile (type exact String)")

        // L'inverse : le caret sur « var compte » retape explicitement.
        val positionVar = propre(source).indexOf("var compte")
        val actionsInverse = engine.intents(path, propre(source), positionVar, positionVar)
        val toExplicit = actionsInverse.firstOrNull { it.title.contains("explicitement") }
        assertTrue(toExplicit != null, "l'intention inverse est servie : ${actionsInverse.map { it.title }}")
        val afterInverse = applyEdits(propre(source), toExplicit!!.edits)
        assertTrue(afterInverse.contains("int compte = 3;"), "retypage doré : $afterInverse")
        assertEquals(0, errorsOf(afterInverse).size, "le type explicite compile")
    }

    @Test
    fun `organizeImports rend l'edit of bloc sorted (M3 - G-020)`() {
        val source = """
            package demo;
            import java.util.Map;
            import java.util.List;
            public class Main {
                private List<String> noms;
                private Map<String, List<String>> index;
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        val edits = engine.organizeImportsEdits(path, source)
        assertTrue(edits != null && edits.size == 1, "UNE édition de bloc")
        val after = applyEdits(source, edits!!)
        assertTrue(after.indexOf("import java.util.List;") < after.indexOf("import java.util.Map;"), "bloc trié : $after")
        assertEquals(0, errorsOf(after).size, "les imports organisés compilent")
    }

    @Test
    fun `without applicable au caret the list d'intents is honestly vide`() {
        val source = """
            package demo;
            public class Main {
                void go(int dynamique) {
                    int total = dynamique + 1;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(source)
        val position = source.indexOf("void")
        assertEquals(0, engine.intents(path, source, position, position).size, "rien d'applicable : silence honnête")
    }

    // ------------------------------------------------------------------ //

    /** Les arguments sérialisés d'une commande différée. */
    private fun argumentsOf(action: jo.codeide.lsp.java.codeactions.ActionCode): List<String> =
        (action.commande as? ModCommande.Differee)?.arguments ?: emptyList()

    /** Les ERREUR ecj d'une source re-diagnostiquée (témoin neuf). */
    private fun errorsOf(source: String): List<jo.codeide.lsp.java.diagnostics.Diagnostic> {
        val root = Files.createTempDirectory("vd-verifie")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(source)
        val witness = JavaEngine(roots = listOf(root))
        return witness.diagnose("/demo/Main.java", source).filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
    }
}
