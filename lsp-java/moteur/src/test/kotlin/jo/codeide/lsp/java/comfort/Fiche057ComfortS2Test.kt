package jo.codeide.lsp.java.comfort

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.tools.applyEdits
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Fiche 057 — JavaS2ConfortTest : lot S2-a « confort structurel » —
 * formatage de SÉLECTION (`rangeFormatting` : capacité déclarée, éditions
 * bornées à la plage, code hors plage jamais touché, garde lifecycle) et
 * survol riche (`hover` : signature seule → PLAINTEXT ; signature +
 * javadoc → MARKDOWN ; la forme MarkedString-string dépréciée est
 * proscrite).
 *
 * Le harnais du domaine éprouvait la FAÇADE LSP réelle (`JavaTextDocumentService`,
 * didOpen + requête asynchrone) sur un serveur SANS classpath ; la
 * réécriture verrouille le MIROIR MOTEUR : [ServiceConfort] — capacités,
 * garde lifecycle I2, formatage de plage et contenus de survol marqués.
 * La couche LSP4J (MarkupContent, Either) arrive à l'étage N8 ; ses kinds
 * et son préfixe « ```java\n » sont déjà fidèles au protocole.
 *
 * Fixtures du cahier : classe `T` à deux méthodes mal indentées (`a()`
 * hors sélection, `b()` ciblée) et classe `H` avec javadoc (`somme`
 * documentée « Additionne deux valeurs. », appelée depuis `doubleSomme`,
 * `sansDoc` sans doc).
 */
class Fiche057ComfortS2Test {

    private companion object {

        lateinit var ENGINE: JavaEngine

        /** Classe T : deux méthodes mal indentées. */
        val SOURCE_T = """
            public class T {
            void a() {
            int x=1;
            }
            void b() {
            int y=2;
            }
            }
        """.trimIndent()

        /** Classe H : somme documentée, doubleSomme qui l'appelle, sansDoc sans doc. */
        val SOURCE_H = """
            package demo;

            public class H {
                /** Additionne deux valeurs. */
                public int somme(int a, int b) {
                    return a + b;
                }

                public int doubleSomme(int a, int b) {
                    return somme(a, b) * 2;
                }

                public int sansDoc(int a) {
                    return a;
                }
            }
        """.trimIndent()

        /** La sélection couvre « void b() » jusqu'à l'accolade fermante incluse. */
        fun selectionB(): Pair<Int, Int> {
            val start = SOURCE_T.indexOf("void b()")
            val end = SOURCE_T.indexOf('}', SOURCE_T.indexOf("int y=2;")) + 1
            return start to end
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            ENGINE = JavaEngine(roots = emptyList(), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — confort S2 ignoré")
        }
    }

    /** capaciteRangeFormattingDeclaree — capacité rangeFormatting annoncée. */
    @Test
    fun capacityRangeFormattingDeclaree() {
        val service = ServiceComfort(ENGINE)
        val capabilities = service.capabilities()
        // Annoncée en forme BOOLÉENNE TRUE (côté gauche du Either côté LSP4J).
        assertEquals(true, capabilities.formattingRangeDocument, "documentRangeFormattingProvider = true (booléen)")
    }

    /** formatageDeSelectionBornesALaPlage — formatage de sélection borné à la plage. */
    @Test
    fun formattingOfSelectionBoundsATheRange() {
        val service = ServiceComfort(ENGINE)
        service.initialiser()
        val (start, end) = selectionB()
        val edits = service.formattingRange("/T.java", SOURCE_T, start, end - start)
        assertNotNull(edits, "éditions non-null (source saine)")
        assertTrue(edits.isNotEmpty(), "éditions non vides (méthode b mal indentée)")
        val lineB = SOURCE_T.substring(0, start).count { it == '\n' }
        for (edit in edits) {
            val lineEdit = SOURCE_T.substring(0, edit.offset).count { it == '\n' }
            assertTrue(lineEdit >= lineB, "toutes les éditions commencent à une ligne ≥ ligne de b()")
        }
        val applied = applyEdits(SOURCE_T, edits)
        assertTrue("int y = 2;" in applied, "« int y = 2; » (dans la plage) est formatée — obtenu : $applied")
        assertTrue("int x=1;" in applied, "« int x=1; » (méthode a, hors plage) reste inchangée")
    }

    /** rangeFormattingAvantInitialisationRejetee — garde lifecycle sur rangeFormatting. */
    @Test
    fun rangeFormattingBeforeInitialisationRejetee() {
        val service = ServiceComfort(ENGINE)
        // Serveur NON initialisé (jamais d'initialized) : rejet I2.
        try {
            service.formattingRange("/fictif.java", "class A {\n}\n", 0, 5)
            fail("la requête doit être rejetée avant initialization (garde I2)")
        } catch (attendu: RequestRefused) {
            // Rejet par l'équivalent moteur de la ResponseErrorException.
            assertTrue(attendu.message!!.contains("rangeFormatting"))
        }
    }

    /** hoverSignatureSeuleEnPlaintext — hover signature seule en PLAINTEXT. */
    @Test
    fun hoverSignatureSoleEnPlaintext() {
        val service = ServiceComfort(ENGINE)
        service.initialiser()
        val caret = SOURCE_H.indexOf("sansDoc")
        val contenu = service.contenuHover("/demo/H.java", SOURCE_H, caret)
        assertNotNull(contenu, "hover non-null sur « sansDoc » (méthode sans javadoc)")
        assertEquals(KindMarking.TEXT_RAW, contenu.kind, "kind PLAINTEXT (signature seule)")
        assertTrue("sansDoc" in contenu.value, "la signature nomme la méthode")
        assertTrue("```" !in contenu.value, "AUCUNE clôture de code en PLAINTEXT — obtenu : ${contenu.value}")
    }

    /** hoverAvecJavadocEnMarkdown — hover signature + javadoc en MARKDOWN. */
    @Test
    fun hoverWithJavadocEnMarkdown() {
        val service = ServiceComfort(ENGINE)
        service.initialiser()
        // Hover sur l'APPEL « somme(a, b) » dans doubleSomme — la déclaration
        // porte sa javadoc ailleurs dans le fichier.
        val caret = SOURCE_H.indexOf("somme(a, b)")
        val contenu = service.contenuHover("/demo/H.java", SOURCE_H, caret)
        assertNotNull(contenu, "hover non-null sur l'appel « somme(a, b) »")
        assertEquals(KindMarking.MARKDOWN, contenu.kind, "kind MARKDOWN (signature + javadoc)")
        assertTrue(contenu.value.startsWith("```java\n"), "préfixe exact « ```java\\n » — obtenu : ${contenu.value.take(40)}")
        assertTrue("Additionne deux valeurs" in contenu.value, "le texte de la javadoc est rendu")
    }
}
