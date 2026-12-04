package jo.codeide.lsp.java.folding

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 011 — EcjCodeFolderTest : calcul des régions de pliage, parité du
 * plieur du projet de référence — groupe d'imports replié par défaut,
 * régions couvrant l'INTÉRIEUR des accolades (les `{}`/`()` restent
 * visibles), commentaires de bloc et javadoc multi-lignes, RIEN pour les
 * paires monolignes ni pour les accolades dans chaînes/commentaires/
 * blocs-texte, blocs de contrôle et corps de lambda pliables.
 *
 * Le pliage est une fonction PURE du texte (aucune racine, aucun
 * classpath — la fiche le verrouille : « le folding ne dépend d'aucune
 * résolution de type »).
 */
class Fiche011FoldingTest {

    /** importGroupFoldedCollapsedByDefault — groupe d'imports replié par défaut. */
    @org.junit.jupiter.api.Test
    fun importGroupFoldedCollapsedByDefault() {
        val source = "import java.util.List;\nimport java.util.Map;\n\nclass A {\n}\n"
        val plis = ServiceFolding.plis(source)
        val imports = plis.filter { it.kind == KindPli.IMPORTS }
        assertEquals(1, imports.size, "exactement une fold imports")
        val pli = imports[0]
        assertEquals("import ...", pli.textReplie, "placeholder contractuel")
        assertEquals(source.indexOf("import"), pli.start, "start au « import » du PREMIER")
        val lastImport = source.indexOf("import java.util.Map")
        assertEquals(source.indexOf(";", lastImport) + 1, pli.end, "end JUSTE APRÈS le « ; » du DERNIER import")
        assertTrue(pli.repliePerDefaut, "le groupe d'imports est replié par défaut")
    }

    /** noImportFoldWithoutImports — pas d'imports, pas de fold. */
    @org.junit.jupiter.api.Test
    fun noImportFoldWithoutImports() {
        val source = "class A {\n    void run() {\n    }\n}\n"
        val plis = ServiceFolding.plis(source)
        assertTrue(plis.none { it.kind == KindPli.IMPORTS }, "aucune fold imports sans import")
    }

    /** bracePairsFoldInteriorOnly — accolades : intérieur seulement. */
    @org.junit.jupiter.api.Test
    fun bracePairsFoldInteriorOnly() {
        val source = "class A {\n    void run() {\n        int x = 1;\n    }\n}\n"
        val plis = ServiceFolding.plis(source)
        val blocs = plis.filter { it.kind == KindPli.BLOC }
        assertEquals(2, blocs.size, "le corps du type et celui de la méthode — obtenu : $plis")
        val openingClass = source.indexOf('{')
        val closingClass = source.lastIndexOf('}')
        val openingMethod = source.indexOf('{', openingClass + 1)
        val closingMethod = source.lastIndexOf('}', closingClass - 1)
        for (bloc in blocs) {
            assertEquals(false, bloc.repliePerDefaut, "un bloc n'est jamais replié par défaut")
            assertNull(bloc.textReplie, "un bloc n'a pas de texte replié")
        }
        assertTrue(
            blocs.any { it.start == openingClass + 1 && it.end == closingClass },
            "fold du type : start = ouvrante + 1, end = fermante (exclue)",
        )
        assertTrue(
            blocs.any { it.start == openingMethod + 1 && it.end == closingMethod },
            "fold de la méthode : start = ouvrante + 1, end = fermante (exclue)",
        )
    }

    /** singleLineBracesNotFolded — paires monolignes ignorées. */
    @org.junit.jupiter.api.Test
    fun singleLineBracesNotFolded() {
        val source = "public class Main { void run() { int x = 1; } }"
        val plis = ServiceFolding.plis(source)
        assertTrue(plis.isEmpty(), "liste de folds VIDE en monoligne — obtenu : $plis")
    }

    /** bracesInStringsAndCommentsIgnored — accolades dans chaînes / commentaires / blocs-texte. */
    @org.junit.jupiter.api.Test
    fun bracesInStringsAndCommentsIgnored() {
        val blocText = "\"\"\"\n" + "text { block } content\n" + "\"\"\""
        val source = "class A {\n    String s = \"{ not a fold\";\n    /* bloc\n       multi { lignes } */\n    String t = $blocText;\n    void run() {\n    }\n}\n"
        val plis = ServiceFolding.plis(source)
        // La fold « comment » placeholder « slash-étoile…étoile-slash » existe.
        assertTrue(
            plis.any { it.kind == KindPli.COMMENT && it.textReplie == ServiceFolding.TEXT_COMMENT },
            "la fold comment existe — obtenu : $plis",
        )
        // Aucune fold ne démarre juste après l'accolade de la chaîne.
        val braceChain = source.indexOf("{ not a fold")
        assertTrue(
            plis.none { it.start == braceChain + 1 },
            "aucune fold ne démarre juste après l'accolade de la chaîne",
        )
        // Aucune fold « block » ne se ferme sur l'accolade interne du bloc-texte.
        val braceInternal = source.indexOf("{ block }")
        assertTrue(
            plis.none { it.kind == KindPli.BLOC && it.end == braceInternal },
            "aucune fold block fermée sur l'accolade interne du bloc-texte",
        )
    }

    /** controlFlowAndLambdaBlocksFold — blocs if et lambda pliables. */
    @org.junit.jupiter.api.Test
    fun controlFlowAndLambdaBlocksFold() {
        val source = """
            import java.util.function.Consumer;

            class A {
                void run(int n) {
                    if (n > 0) {
                        System.out.println(n);
                    }
                    Consumer<Integer> c = valeur -> {
                        System.out.println(valeur);
                    };
                }
            }
        """.trimIndent() + "\n"
        val plis = ServiceFolding.plis(source)
        val openingIf = source.indexOf('{', source.indexOf("if ("))
        val openingLambda = source.indexOf('{', source.indexOf("->"))
        assertTrue(
            plis.any { it.kind == KindPli.BLOC && it.start == openingIf + 1 },
            "une fold block contient la position juste après l'accolade du if — obtenu : $plis",
        )
        assertTrue(
            plis.any { it.kind == KindPli.BLOC && it.start == openingLambda + 1 },
            "une fold block contient la position juste après l'accolade du lambda",
        )
    }

    /** blockAndJavadocCommentsFold — javadoc et commentaires de bloc. */
    @org.junit.jupiter.api.Test
    fun blockAndJavadocCommentsFold() {
        val source = """
            /**
             * Javadoc de la classe.
             */
            class A {
                /* bloc
                   multi-lignes */
                void run() {
                }
            }
        """.trimIndent() + "\n"
        val plis = ServiceFolding.plis(source)
        val javadoc = plis.first { it.kind == KindPli.COMMENT && it.textReplie == ServiceFolding.TEXT_JAVADOC }
        assertEquals(source.indexOf("/**"), javadoc.start, "start au double-slash-étoile")
        assertEquals(source.indexOf("*/") + 2, javadoc.end, "end = index de l'étoile-slash + 2 (borne incluse)")
        val bloc = plis.first { it.kind == KindPli.COMMENT && it.textReplie == ServiceFolding.TEXT_COMMENT }
        assertEquals(source.indexOf("/*", source.indexOf("class A")), bloc.start, "start au slash-étoile du bloc")
    }

    /** lineCommentsNeverFold — commentaires de ligne jamais pliés. */
    @org.junit.jupiter.api.Test
    fun lineCommentsNeverFold() {
        val source = "class A {\n    // un commentaire\n    // un autre\n    void run() {\n    }\n}\n"
        val plis = ServiceFolding.plis(source)
        assertTrue(plis.none { it.kind == KindPli.COMMENT }, "aucune fold comment pour des lignes // — obtenu : $plis")
    }
}
