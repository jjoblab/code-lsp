package jo.codeide.lsp.java.imports

import jo.codeide.lsp.java.JavaEngine
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Fiche 022 — EcjImportOrganizerTest : l'organisateur d'imports —
 * identification des FQN à importer depuis les bindings (types qualifiés
 * utilisés, superclasse), règles d'exemption (java.lang, même paquet,
 * on-demand existant), remplacement du bloc d'imports existant par un
 * bloc trié, insertion après le `package` quand il n'y a pas d'imports,
 * et robustesse au code cassé (aucun faux import).
 *
 * Moteur à racines/classpath VIDES (« 17 ») — les types java.* résolvent
 * via le jrt du JVM de test (fixture du cahier).
 */
class Fiche022OrganizerImportsTest {

    private companion object {

        lateinit var ENGINE: JavaEngine

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            ENGINE = JavaEngine(roots = emptyList(), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — organisateur ignoré")
        }

        /** Classe demo.Main n'utilisant que java.lang et le même paquet. */
        val SOURCE_LANG_AND_PKG = """
            package demo;

            public class Main {
                String salut() {
                    return "x";
                }
            }
        """.trimIndent()

        /** Méthode retournant java.util.List<String> (usage QUALIFIÉ). */
        val SOURCE_QUALIFIE = """
            package demo;

            public class Main {
                public java.util.List<String> tous() {
                    return null;
                }
            }
        """.trimIndent()

        /** Source avec on-demand et usages de List/ArrayList non qualifiés. */
        val SOURCE_ON_DEMAND = """
            package demo;

            import java.util.*;

            public class Main {
                public List<String> tous() {
                    return new ArrayList<>();
                }
            }
        """.trimIndent()
    }

    /** javaLangAndSamePackageNeedNoImport — java.lang et même paquet : aucun import. */
    @Test
    fun javaLangAndSamePackageNeedNoImport() {
        val proposal = ENGINE.organizeImports("/demo/Main.java", SOURCE_LANG_AND_PKG)
        assertNotNull(proposal, "résultat non null")
        assertEquals(0, proposal.fqcn.size, "liste d'imports VIDE — obtenu : ${proposal.fqcn}")
    }

    /** javaUtilTypeNeedsImport — type java.util identifié (usage qualifié). */
    @Test
    fun javaUtilTypeNeedsImport() {
        val proposal = ENGINE.organizeImports("/demo/Main.java", SOURCE_QUALIFIE)
        assertNotNull(proposal)
        assertTrue(
            "java.util.List" in proposal.fqcn,
            "« java.util.List » figure dans les imports identifiés (dé-qualification possible) — obtenu : ${proposal.fqcn}",
        )
    }

    /** onDemandImportCoversPackage — l'on-demand couvre le paquet et est préservé. */
    @Test
    fun onDemandImportCoversPackage() {
        val proposal = ENGINE.organizeImports("/demo/Main.java", SOURCE_ON_DEMAND)
        assertNotNull(proposal)
        assertEquals(listOf("java.util.*"), proposal.fqcn, "la liste est EXACTEMENT « java.util.* »")
        assertEquals("import java.util.*;\n", proposal.bloc, "le bloc d'imports est « import java.util.*;\\n »")
    }

    /** unqualifiedTypeFromOtherPackageIsImported — type d'un autre paquet importé. */
    @Test
    fun unqualifiedTypeFromOtherPackageIsImported() {
        val source = """
            package demo;

            public class Main {
                java.math.BigDecimal total = java.math.BigDecimal.ONE;
            }
        """.trimIndent()
        val proposal = ENGINE.organizeImports("/demo/Main.java", source)
        assertNotNull(proposal)
        assertTrue("java.math.BigDecimal" in proposal.fqcn, "« java.math.BigDecimal » présent — obtenu : ${proposal.fqcn}")
    }

    /** replacesExistingBlockSorted — remplacement du bloc existant, trié. */
    @Test
    fun replacesExistingBlockSorted() {
        val source = """
            package demo;

            import java.util.List;
            import java.math.BigDecimal;

            public class Main {
                java.util.List<String> tous() { return null; }
                java.math.BigDecimal total = java.math.BigDecimal.ONE;
            }
        """.trimIndent()
        val proposal = ENGINE.organizeImports("/demo/Main.java", source)
        assertNotNull(proposal)
        assertEquals(2, proposal.fqcn.size, "2 imports identifiés — obtenu : ${proposal.fqcn}")
        assertTrue(
            proposal.bloc.startsWith("import java.math.BigDecimal;\nimport java.util.List;"),
            "bloc trié alphabétiquement — obtenu : ${proposal.bloc}",
        )
        val firstImport = source.indexOf("import java.util.List")
        val lastSemi = source.indexOf(';', source.indexOf("java.math.BigDecimal;"))
        assertTrue(
            proposal.startReplacement <= firstImport && proposal.endReplacement >= lastSemi,
            "la plage de remplacement couvre les imports existants : [${proposal.startReplacement}, ${proposal.endReplacement})",
        )
    }

    /** insertionAfterPackageWhenNoImports — insertion juste après le package. */
    @Test
    fun insertionAfterPackageWhenNoImports() {
        val proposal = ENGINE.organizeImports("/demo/Main.java", SOURCE_QUALIFIE)
        assertNotNull(proposal)
        val afterPackage = SOURCE_QUALIFIE.indexOf("package demo;") + "package demo;".length
        val beforeClass = SOURCE_QUALIFIE.indexOf("public class")
        assertTrue(
            proposal.startReplacement > afterPackage && proposal.startReplacement < beforeClass,
            "le point d'insertion vit après « package demo; » et avant « public class » : ${proposal.startReplacement}",
        )
        assertEquals(proposal.startReplacement, proposal.endReplacement, "insertion zéro-largeur")
    }

    /** brokenCodeYieldsNoFalseImports — code cassé : aucun faux import. */
    @Test
    fun brokenCodeYieldsNoFalseImports() {
        val source = """
            package demo;

            public class Main {
                UndefinedThing champ = null;
                int x = inconnu + 1;
            }
        """.trimIndent()
        val proposal = ENGINE.organizeImports("/demo/Main.java", source)
        if (proposal != null) {
            assertTrue(
                proposal.fqcn.none { "Undefined" in it || "inconnu" in it },
                "aucun FQN fabriqué sur un binding non résolu — obtenu : ${proposal.fqcn}",
            )
        }
    }

    /** superclassFromOtherPackageIsImported — la superclasse est importée. */
    @Test
    fun superclassFromOtherPackageIsImported() {
        val source = """
            package demo;

            public class Main extends java.util.TimerTask {
                public void run() {
                }
            }
        """.trimIndent()
        val proposal = ENGINE.organizeImports("/demo/Main.java", source)
        assertNotNull(proposal)
        assertTrue("java.util.TimerTask" in proposal.fqcn, "« java.util.TimerTask » présent — obtenu : ${proposal.fqcn}")
    }
}
