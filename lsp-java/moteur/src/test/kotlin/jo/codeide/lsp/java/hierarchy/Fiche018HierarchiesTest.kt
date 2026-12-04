package jo.codeide.lsp.java.hierarchy

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fiche 018 — EcjHierarchiesTest : hiérarchies de TYPES et d'APPELS sur
 * un projet multi-fichiers réel écrit dans un répertoire temporaire
 * (racines sources = ce répertoire, conformité « 17 »).
 *
 * Fixture du cahier : `demo.Base` (méthodes `utilise(int)`, `log(int)`,
 * `fournis()`), `demo.Contrat` (interface `fournis()`), `demo.Enfant
 * extends Base implements Contrat`, `demo.Appelant` (appelle `b.utilise(3)`
 * et `b.utilise(4)` depuis `declenche()`).
 *
 * Invariants verrouillés : les éléments vivent dans les SOURCES du projet
 * (jamais d'URI factice pour un binaire — règle D3), les appels entrants
 * sont groupés par méthode appelante, les sortants résolus vers des
 * déclarations source (cibles binaires écartées).
 */
class Fiche018HierarchiesTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path

        val SOURCE_BASE = """
            package demo;

            public class Base {
                public int utilise(int n) {
                    log(n);
                    return n;
                }

                public void log(int n) {
                }

                public String fournis() {
                    return "x";
                }
            }
        """.trimIndent()

        val SOURCE_CONTRACT = """
            package demo;

            public interface Contrat {
                String fournis();
            }
        """.trimIndent()

        val SOURCE_CHILD = """
            package demo;

            public class Enfant extends Base implements Contrat {
                @Override
                public String fournis() {
                    return "y";
                }
            }
        """.trimIndent()

        val SOURCE_CALLER = """
            package demo;

            public class Appelant {
                public int declenche(Base b) {
                    b.utilise(3);
                    return b.utilise(4);
                }
            }
        """.trimIndent()

        fun text(path: String): String = PROJECT.resolve(path).toFile().readText()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("fiche018")
            val directory = Files.createDirectories(PROJECT.resolve("demo"))
            directory.resolve("Base.java").writeText(SOURCE_BASE)
            directory.resolve("Contrat.java").writeText(SOURCE_CONTRACT)
            directory.resolve("Enfant.java").writeText(SOURCE_CHILD)
            directory.resolve("Appelant.java").writeText(SOURCE_CALLER)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — hiérarchies ignorées")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** elementTypeAuCaretSurUneReference — type au caret sur une référence. */
    @Test
    fun elementTypeAuCaretOnAReference() {
        val source = text("demo/Enfant.java")
        val caret = offsetOf(source, "Base")
        val target = ENGINE.typeAuCaret("demo/Enfant.java", source, caret)
        assertNotNull(target, "une cible de hiérarchie est retournée (caret sur « Base » de extends)")
        assertEquals("Base", target.nameSimple, "nom simple « Base »")
        assertTrue(target.path.toString().endsWith("demo/Base.java"), "SA source, pas d'URI factice — ${target.path}")
        val textBase = text("demo/Base.java")
        assertEquals("Base", textBase.substring(target.rangeName.startOffset, target.rangeName.endOffset), "la plage nom vise le jeton « Base »")
        val declaration = textBase.substring(target.rangeDeclaration.startOffset, target.rangeDeclaration.endOffset)
        assertTrue("class Base" in declaration, "la plage déclaration couvre la classe")
    }

    /** supertypesDirectsClasseEtInterface — superclasse + interface directs. */
    @Test
    fun supertypesDirectsClassAndInterface() {
        val source = text("demo/Enfant.java")
        val caret = offsetOf(source, "Enfant")
        val supertypes = ENGINE.supertypesDirects("demo/Enfant.java", source, caret)
        assertEquals(2, supertypes.size, "exactement 2 supertypes directs — obtenu : ${supertypes.map { it.nameSimple }}")
        val names = supertypes.map { it.nameSimple }.toSet()
        assertTrue("Base" in names, "superclasse « Base »")
        assertTrue("Contrat" in names, "interface « Contrat »")
        for (superType in supertypes) {
            assertTrue("demo" in superType.path.toString(), "localisé dans les sources du projet — ${superType.path}")
        }
    }

    /** sousTypesViaBalayageProjet — sous-types par balayage des racines. */
    @Test
    fun subTypesViaScanProject() {
        val source = text("demo/Base.java")
        val caret = offsetOf(source, "Base")
        val subTypes = ENGINE.subTypes("demo/Base.java", source, caret)
        assertEquals(1, subTypes.size, "exactement 1 sous-type — obtenu : ${subTypes.map { it.nameSimple }}")
        assertEquals("Enfant", subTypes[0].nameSimple)
        assertTrue(subTypes[0].path.toString().endsWith("Enfant.java"), "balayage des racines sources")
    }

    /** typeBinaireAuCaretNullPasDUriFactice — pas de type projet au caret → null. */
    @Test
    fun typeBinaryAuCaretNullPasDUriFake() {
        val source = text("demo/Enfant.java")
        val caret = offsetOf(source, "Override")
        assertNull(
            ENGINE.typeAuCaret("demo/Enfant.java", source, caret),
            "la cible de hiérarchie est NULL — jamais une URI factice pour un binaire",
        )
    }

    /** elementMethodeAuCaretSurUnAppel — méthode au caret sur un appel. */
    @Test
    fun elementMethodAuCaretOnUnCall() {
        val source = text("demo/Appelant.java")
        val caret = offsetOf(source, "utilise")
        val target = ENGINE.methodAuCaret("demo/Appelant.java", source, caret)
        assertNotNull(target, "cible résolue et localisée")
        assertEquals("utilise", target.name)
        assertTrue(target.path.toString().endsWith("Base.java"), "la déclaration vit dans Base.java")
        val textBase = text("demo/Base.java")
        assertEquals("utilise", textBase.substring(target.rangeName.startOffset, target.rangeName.endOffset), "plage nom sur le jeton dans Base")
    }

    /** appelsEntrantsGroupesParAppelant — appelants entrants groupés avec leurs sites. */
    @Test
    fun callsIncomingGroupesPerCaller() {
        val source = text("demo/Base.java")
        val caret = offsetOf(source, "utilise")
        val incoming = ENGINE.callsIncoming("demo/Base.java", source, caret)
        assertEquals(1, incoming.size, "exactement 1 appelant — obtenu : ${incoming.map { it.nameMethod }}")
        val caller = incoming[0]
        assertEquals("declenche", caller.nameMethod, "méthode appelante « declenche »")
        assertTrue(caller.path.toString().endsWith("Appelant.java"), "l'appelant vit dans Appelant.java")
        assertEquals(2, caller.sites.size, "2 sites d'appel")
        for (site in caller.sites) {
            assertTrue(site.startsWith("b.utilise"), "chaque site extrait commence par « b.utilise » — obtenu : $site")
        }
    }

    /** appelsSortantsResolusVersSourcesDuProjet — sortants résolus en source (D3). */
    @Test
    fun callsOutgoingResolusToSourcesOfProject() {
        val source = text("demo/Appelant.java")
        val caret = offsetOf(source, "declenche")
        val outgoing = ENGINE.callsOutgoing("demo/Appelant.java", source, caret)
        assertEquals(1, outgoing.size, "exactement 1 cible sortante — obtenu : ${outgoing.map { it.name }}")
        val target = outgoing[0]
        assertEquals("utilise", target.name)
        assertEquals("demo.Base", target.classOwner, "classe propriétaire « demo.Base »")
        assertEquals(2, target.sites.size, "2 sites d'appel")
        assertTrue(target.sites.all { it.startsWith("b.utilise") }, "les sites vivent dans declenche")
    }

    /** pasDeMethodeAuCaretListesVides — pas de méthode au caret → liste vide. */
    @Test
    fun pasOfMethodAuCaretListsVides() {
        val source = text("demo/Base.java")
        val caret = offsetOf(source, "tu") // littéral « return n; » — sur « tu » de return
        val incoming = ENGINE.callsIncoming("demo/Base.java", source, caret)
        assertEquals(emptyList(), incoming, "la liste des appels entrants est VIDE (pas de méthode au caret)")
    }
}
