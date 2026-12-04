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
 * Vague V-D TRANCHE 2 — REFACTORINGS LOURDS (ADR 0027 (e) — écarts G-016
 * restants) : extract variable/constant/méthode sur SÉLECTION, inline
 * variable/constant, safe delete (usages + conflits, socle ADR 0028).
 *
 * Critères (ADR 0027 / plan 04, tranches 2) :
 *  - chaque capacité : WorkspaceEdit DORÉ (texte exact après application) ;
 *  - le résultat est COMPILABLE (zéro ERREUR au re-diagnose — esprit P5) ;
 *  - les refactorings voyagent DIFFÉRÉS (clé + positions — ADR 0027 (f)) ;
 *  - safe delete : conflits 0 MANQUÉ (oracle — les usages ferment la porte,
 *    multi-fichiers compris ; `new X(…)` et `X::m` comptent désormais) ;
 *  - refus honnêtes (R1) : expression paresseuse, deux sorties, variable
 *    réaffectée, override — l'action n'est PAS servie.
 *
 * Marqueurs : `§` le caret simple ; `⟦…⟧` la SÉLECTION (bornes incluses).
 */
class RefactoringsVd2Test {

    private fun engineWith(source: String, vararg others: Pair<String, String>): Pair<JavaEngine, String> {
        val root = Files.createTempDirectory("vd2-refactorings")
        Files.createDirectories(root.resolve("demo"))
        val path = "demo/Main.java"
        root.resolve("demo").resolve("Main.java").writeText(source)
        for ((name, text) in others) {
            val pathRelative = if (name.contains('/')) name.substringBeforeLast('/') else ""
            if (pathRelative.isNotEmpty()) {
                Files.createDirectories(root.resolve("demo").resolve(pathRelative))
            }
            root.resolve("demo").resolve(name).writeText(text)
        }
        return JavaEngine(roots = listOf(root)) to path
    }

    /** Le caret (offset) d'un marqueur § dans la source. */
    private fun caret(source: String): Int = source.indexOf("§")

    /** La SÉLECTION (début, fin) des marqueurs ⟦…⟧ dans la source. */
    private fun selection(source: String): Pair<Int, Int> {
        val start = source.indexOf("⟦")
        val end = source.indexOf("⟧")
        return start to end - 1 // fin EXCLUE du marqueur, incluse dans la sélection
    }

    /** La source sans marqueurs. */
    private fun propre(source: String): String = source.replace("§", "").replace("⟦", "").replace("⟧", "")

    /** Les arguments sérialisés d'une commande différée. */
    private fun argumentsOf(action: jo.codeide.lsp.java.codeactions.ActionCode): List<String> =
        (action.commande as? ModCommande.Differee)?.arguments ?: emptyList()

    /** Les ERREURS ecj d'une source re-diagnostiquée (témoin neuf). */
    private fun errorsOf(source: String): List<jo.codeide.lsp.java.diagnostics.Diagnostic> {
        val root = Files.createTempDirectory("vd2-verifie")
        Files.createDirectories(root.resolve("demo"))
        root.resolve("demo").resolve("Main.java").writeText(source)
        val witness = JavaEngine(roots = listOf(root))
        return witness.diagnose("demo/Main.java", source).filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
    }

    // ------------------------------------------------------------------ //
    // Extract variable
    // ------------------------------------------------------------------ //

    @Test
    fun `extract the variable dore and compile (selection d expression)`() {
        val source = """
            package demo;
            public class Main {
                public int travail(int a, int b) {
                    int y = ⟦a + b⟧;
                    return y;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        val extraction = actions.firstOrNull { it.kind == "refactor.extract.variable" }
        assertTrue(extraction != null, "l'extraction est servie sur sélection : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "refactor.extraireVariable", argumentsOf(extraction!!))
        assertTrue(edits != null && edits.isNotEmpty(), "le resolve rend les éditions")
        val after = applyEdits(propre(source), edits)
        assertEquals(
            """
            package demo;
            public class Main {
                public int travail(int a, int b) {
                    int nombre = a + b;
                    int y = nombre;
                    return y;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré de l'extraction de variable",
        )
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `extract the variable refused l expression lazy (operande of and logique)`() {
        val source = """
            package demo;
            public class Main {
                public boolean valide(String s) {
                    return s != null && ⟦s.length() > 2⟧;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        assertTrue(
            actions.none { it.kind == "refactor.extract.variable" },
            "un opérande de && est en position paresseuse : refus honnête (R1) — ${actions.map { it.kind }}",
        )
    }

    @Test
    fun `extract the variable refused the condition of loop (reevaluation)`() {
        val source = """
            package demo;
            public class Main {
                public void compte(java.util.List<String> xs) {
                    int n = 0;
                    while (⟦n < xs.size()⟧) {
                        n++;
                    }
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        assertTrue(
            actions.none { it.kind == "refactor.extract.variable" },
            "une condition de while ré-évaluée ne s'extrait pas en variable",
        )
    }

    // ------------------------------------------------------------------ //
    // Extract constante
    // ------------------------------------------------------------------ //

    @Test
    fun `extract the constante dore and compile (literal selectionne)`() {
        val source = """
            package demo;
            public class Main {
                public int plafond() {
                    return ⟦100⟧;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        val extraction = actions.firstOrNull { it.kind == "refactor.extract.constant" }
        assertTrue(extraction != null, "l'extraction de constante est servie : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "refactor.extraireConstante", argumentsOf(extraction!!))
        val after = applyEdits(propre(source), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                private static final int CONSTANTE_100 = 100;
                public int plafond() {
                    return CONSTANTE_100;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré de l'extraction de constante",
        )
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    // ------------------------------------------------------------------ //
    // Extract méthode
    // ------------------------------------------------------------------ //

    @Test
    fun `extract the method since a expression dore and compile (entries en parameters)`() {
        val source = """
            package demo;
            public class Main {
                public int aire(int largeur, int hauteur) {
                    int resultat = ⟦largeur * hauteur⟧;
                    return resultat;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        val extraction = actions.firstOrNull { it.kind == "refactor.extract.function" }
        assertTrue(extraction != null, "l'extraction de méthode (expression) est servie : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "refactor.extraireMethode", argumentsOf(extraction!!))
        val after = applyEdits(propre(source), edits!!)
        assertTrue(after.contains("private int calculer(int largeur, int hauteur) {"), "signature dorée : $after")
        assertTrue(after.contains("return largeur * hauteur;"), "le corps rend l'expression")
        assertTrue(after.contains("int resultat = calculer(largeur, hauteur);"), "l'appel remplace l'expression SUR PLACE")
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `extract the method since some instructions dore and compile (output unique)`() {
        val source = """
            package demo;
            public class Main {
                public int total(int a, int b) {
                    int somme = 0;
                    ⟦somme = a + b;
                    somme = somme + 1;⟧
                    return somme;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        val extraction = actions.firstOrNull { it.kind == "refactor.extract.function" }
        assertTrue(extraction != null, "l'extraction de méthode (instructions) est servie : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "refactor.extraireMethode", argumentsOf(extraction!!))
        val after = applyEdits(propre(source), edits!!)
        assertTrue(after.contains("private int calculer(int a, int b)"), "signature dorée (somme est ÉCRITE avant toute lecture : déclarée dedans, pas un paramètre) : $after")
        assertTrue(after.contains("int somme;"), "la locale écrite-d'abord est déclarée dans la méthode extraite : $after")
        assertTrue(after.contains("somme = calculer(a, b);"), "l'appel assigne la sortie (la locale déclarée DEHORS reste au site) : $after")
        assertTrue(after.contains("somme = a + b;") && after.contains("somme = somme + 1;"), "les instructions extraites vivent dans la nouvelle méthode")
        assertTrue(after.contains("return somme;"), "la sortie est retournée")
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `extract the method refused the control of stream non local (return)`() {
        val source = """
            package demo;
            public class Main {
                public int garde(int x) {
                    ⟦if (x < 0) {
                        return 0;
                    }⟧
                    return x;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        assertTrue(
            actions.none { it.kind == "refactor.extract.function" },
            "un return dans la sélection est un contrôle non local : refus honnête (R1)",
        )
    }

    @Test
    fun `extract the method refused two outputs`() {
        val source = """
            package demo;
            public class Main {
                public int travail(int a, int b) {
                    int x = 0;
                    int y = 0;
                    ⟦x = a + 1;
                    y = b + 1;⟧
                    return x + y;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val (start, end) = selection(source)
        val actions = engine.intents(path, propre(source), start, end)
        assertTrue(
            actions.none { it.kind == "refactor.extract.function" },
            "deux sorties (x et y lues après) : refus honnête (heuristique §A5)",
        )
    }

    // ------------------------------------------------------------------ //
    // Inline variable
    // ------------------------------------------------------------------ //

    @Test
    fun `mettre en line a locale dore and compile (usage unique)`() {
        val source = """
            package demo;
            public class Main {
                public int calcul() {
                    int §deux = 2;
                    return 3 + deux;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val inline = actions.firstOrNull { it.kind == "refactor.inline.variable" }
        assertTrue(inline != null, "l'inline est servi au caret d'une locale : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "refactor.mettreEnLigne", argumentsOf(inline!!))
        val after = applyEdits(propre(source), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                public int calcul() {
                    return 3 + 2;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré de l'inline (déclaration supprimée, usage remplacé)",
        )
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `mettre en line refused a locale reaffectee`() {
        val source = """
            package demo;
            public class Main {
                public int calcul() {
                    int §n = 2;
                    n = n + 1;
                    return n;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        assertTrue(
            actions.none { it.kind == "refactor.inline.variable" },
            "une locale réaffectée ne se met pas en ligne (sa valeur n'est pas l'initialisateur)",
        )
    }

    @Test
    fun `mettre en line refused l initializer a effets en multi-usage`() {
        val source = """
            package demo;
            public class Main {
                int base = 1;
                public int calcul() {
                    int §n = suivant();
                    return n + n;
                }
                int suivant() { base++; return base; }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        assertTrue(
            actions.none { it.kind == "refactor.inline.variable" },
            "ré-évaluer un appel à effet deux fois changerait la sémantique : refus honnête",
        )
    }

    // ------------------------------------------------------------------ //
    // Inline constante
    // ------------------------------------------------------------------ //

    @Test
    fun `mettre en line a constante dore and compile (usages qualifies compris)`() {
        val source = """
            package demo;
            public class Main {
                public static final int §MAX = 100;
                public int plafond() {
                    return Main.MAX;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val inline = actions.firstOrNull { it.kind == "refactor.inline.constant" }
        assertTrue(inline != null, "l'inline de constante est servi : ${actions.map { it.kind }}")
        val edits = engine.resolveAction(path, propre(source), "refactor.mettreEnLigneConstante", argumentsOf(inline!!))
        val after = applyEdits(propre(source), edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                public int plafond() {
                    return 100;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré de l'inline de constante (référence ENTIÈRE remplacée)",
        )
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `mettre en line a constante refused l usage outside of file current`() {
        val other = """
            package demo;
            public class Autre {
                public int plafond() {
                    return Main.MAX;
                }
            }
        """.trimIndent()
        val source = """
            package demo;
            public class Main {
                public static final int §MAX = 100;
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source), "Autre.java" to other)
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        assertTrue(
            actions.any { it.kind == "refactor.inline.constant" },
            "la liste sert l'inline (la garde se paie au resolve)",
        )
        val edits = engine.resolveAction(path, propre(source), "refactor.mettreEnLigneConstante", listOf(position.toString()))
        assertTrue(edits == null, "un usage hors du fichier courant ferme la porte (mono-fichier en tranche 2)")
    }

    // ------------------------------------------------------------------ //
    // Safe delete — l'oracle des conflits
    // ------------------------------------------------------------------ //

    @Test
    fun `remove without danger a method inutilisee dore and compile`() {
        val source = """
            package demo;
            public class Main {
                public int travail() {
                    return 1;
                }
                private void §obsolete() {
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)
        assertTrue(verdict != null, "le verdict est rendu")
        assertTrue(verdict!!.usagesBlocking.isEmpty(), "aucun usage : rien ne bloque")
        val edits = verdict.edits
        assertTrue(edits != null && edits.isNotEmpty(), "les éditions de suppression sont servies")
        val after = applyEdits(propre(source), edits)
        assertEquals(
            """
            package demo;
            public class Main {
                public int travail() {
                    return 1;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré de la suppression",
        )
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `remove without danger serves l action differree and the resolve bloque on all usages`() {
        val source = """
            package demo;
            public class Main {
                public int travail() {
                    returnobsolete();
                }
                private int §obsolete() {
                    return 2;
                }
            }
        """.trimIndent().replace("returnobsolete", "return obsolete")
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val actions = engine.intents(path, propre(source), position, position)
        val removal = actions.firstOrNull { it.kind == "refactor.rewrite.delete" }
        assertTrue(removal != null, "l'action safe delete est servie au caret : ${actions.map { it.kind }}")
        // Le RESOLVE paie la garde : l'usage dans le fichier FERME la porte.
        val edits = engine.resolveAction(path, propre(source), "refactor.supprimerSure", argumentsOf(removal!!))
        assertTrue(edits == null, "un usage ferme la porte au resolve (refus honnête)")
        // L'ORACLE : le verdict porte les usages bloquants.
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertEquals(1, verdict.usagesBlocking.size, "l'appel dans travail() bloque")
        assertTrue(verdict.edits == null, "pas d'éditions quand les usages ferment la porte")
    }

    @Test
    fun `remove without danger bloque on un usage in un other file (multi-files)`() {
        val other = """
            package demo;
            public class Autre {
                public int appel() {
                    Main m = new Main();
                    return m.obsolete();
                }
            }
        """.trimIndent()
        val source = """
            package demo;
            public class Main {
                int §obsolete() {
                    return 3;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source), "Autre.java" to other)
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertEquals(1, verdict.usagesBlocking.size, "l'usage multi-fichiers est détecté (0 manqué)")
        assertTrue(verdict.usagesBlocking[0].path.endsWith("Autre.java"), "l'usage bloquant vit dans l'autre fichier")
        assertTrue(verdict.edits == null, "la porte est fermée")
    }

    @Test
    fun `remove un constructor bloque on all sites new (extension V-D2 of socle usages)`() {
        val source = """
            package demo;
            public class Main {
                public §Main() {
                }
            }
        """.trimIndent()
        val other = """
            package demo;
            public class Autre {
                public Main fabriquer() {
                    return new Main();
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source), "Autre.java" to other)
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertTrue(verdict.usagesBlocking.isNotEmpty(), "le site new Main() compte pour le constructeur (0 manqué)")
        assertTrue(verdict.edits == null, "la porte est fermée")
    }

    @Test
    fun `remove a method bloque on a reference of method (extension V-D2)`() {
        val source = """
            package demo;
            public class Main {
                int §creer() {
                    return 4;
                }
                public java.util.function.IntSupplier fournisseur() {
                    return this::creer;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertTrue(verdict.usagesBlocking.isNotEmpty(), "la référence de méthode this::creer compte (0 manqué)")
        assertTrue(verdict.edits == null, "la porte est fermée")
    }

    @Test
    fun `remove a method qui outrepasse refused honestly (pattern override)`() {
        val source = """
            package demo;
            interface Base {
                int taille();
            }
            public class Main implements Base {
                public int §taille() {
                    return 5;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertEquals("override", verdict.patternRefusal, "le refus honnête porte son motif")
        assertTrue(verdict.edits == null && verdict.usagesBlocking.isEmpty(), "pas d'éditions, pas de fausse garde")
        // L'action SIMPLE n'est PAS servie (le resolve mourrait) — miroir
        // liste ; V-D3 : la variante HIÉRARCHIQUE est désormais servie au
        // caret d'un override (tranche 3 — le refus de la tranche 2 se
        // débloque par la chaîne complète).
        val actions = engine.intents(path, propre(source), position, position)
        assertTrue(
            actions.none { it.kind == "refactor.rewrite.delete" && !it.title.contains("hiérarchie") },
            "pas d'action safe delete SIMPLE sur un override",
        )
        assertTrue(
            actions.any { it.kind == "refactor.rewrite.delete" && it.title.contains("hiérarchie") },
            "la suppression HIÉRARCHIQUE est servie sur un override (V-D3)",
        )
    }

    @Test
    fun `remove un parameter refused honestly (pattern parameter)`() {
        val source = """
            package demo;
            public class Main {
                public int travail(int §inutilise) {
                    return 6;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertEquals("parametre", verdict.patternRefusal, "le refus honnête porte son motif (change signature = tranche 3)")
    }

    @Test
    fun `remove un field inutilise dore and compile`() {
        val source = """
            package demo;
            public class Main {
                private int §morte = 7;
                public int travail() {
                    return 8;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertTrue(verdict.usagesBlocking.isEmpty(), "aucun usage")
        val after = applyEdits(propre(source), verdict.edits!!)
        assertEquals(
            """
            package demo;
            public class Main {
                public int travail() {
                    return 8;
                }
            }
        """.trimIndent(),
            after,
            "WorkspaceEdit doré de la suppression du champ",
        )
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }

    @Test
    fun `remove a locale inutilisee dore and compile`() {
        val source = """
            package demo;
            public class Main {
                public int travail() {
                    int §morte = 9;
                    return 10;
                }
            }
        """.trimIndent()
        val (engine, path) = engineWith(propre(source))
        val position = caret(source)
        val verdict = engine.removalSure(path, propre(source), position)!!
        assertTrue(verdict.usagesBlocking.isEmpty(), "aucun usage")
        val after = applyEdits(propre(source), verdict.edits!!)
        assertTrue(!after.contains("morte"), "la locale est partie : $after")
        assertEquals(0, errorsOf(after).size, "le résultat compile")
    }
}
