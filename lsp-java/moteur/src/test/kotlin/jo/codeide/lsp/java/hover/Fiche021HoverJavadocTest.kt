package jo.codeide.lsp.java.hover

import jo.codeide.lsp.java.JavaEngine
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fiche 021 — SurvolJavadocTest (étage N3) : le survol RICHE (lot S2-a) —
 * la signature du symbole au caret PLUS la javadoc de sa déclaration quand
 * elle vit dans la MÊME unité ; les symboles binaires n'apportent pas de
 * javadoc (périmètre « honnête » — signature seule). Verrouille aussi le
 * nettoyeur javadoc→markdown en unitaire, et le contrat historique du hover
 * texte (clôtures markdown, jamais de documentation).
 *
 * Le cycle LSP complet du test du domaine (initialize/initialized/didOpen)
 * est porté par le serveur de l'étage N8 ; le présent harnais verrouille
 * le CONTRAT du moteur (survol riche + nettoyeur), conformément au plan.
 *
 * Anomalie de nommage du domaine consignée au cahier (fichier
 * `EcjHoverJavadocTest.java`) : la réécriture NOMME la classe d'après le
 * CONTRAT, sans préfixe Ecj/Jdt — convention de nommage du dépôt (AGENTS.md).
 */
class Fiche021HoverJavadocTest {

    private companion object {

        /** Moteur partagé (jrt paresseux, racines/jars vides — conformité 17). */
        val ENGINE: JavaEngine by lazy { JavaEngine(roots = emptyList(), jars = emptyList()) }

        /** Chemin logique de l'unité de la fiche. */
        const val PATH = "/demo/Main.java"

        /** Fixture du cahier : javadoc sur la classe, le champ, la méthode. */
        val SOURCE = """
            package demo;

            /**
             * Un compteur d'essais.
             */
            public class Main {

                /**
                 * Le total courant.
                 */
                private int total = 0;

                /**
                 * Additionne deux valeurs {@code a} et {@code b}.<p>valeurs.
                 *
                 * Les deux.
                 *
                 * @param a la première valeur
                 * @return la somme
                 */
                int somme(int a, int b) {
                    return a + b;
                }

                void utilise() {
                    int r = somme(total, total);
                    String s = "abc";
                    int n = s.length();
                }

                void pasDeDoc() {
                }
            }
        """.trimIndent()

        /** Offset de la PREMIÈRE occurrence d'un motif (assert explicite si absent). */
        fun offsetOf(pattern: String): Int {
            val i = SOURCE.indexOf(pattern)
            assertTrue(i >= 0, "motif absent de la fixture : « $pattern »")
            return i
        }
    }

    // ------------------------------------------------------------------ //
    // Survol riche — références et déclarations retrouvent la javadoc
    // ------------------------------------------------------------------ //

    @Test
    fun referenceMethodBeforeBackRetrouveTheJavadoc() {
        // Caret sur « somme( » — l'appel vit dans utilise(), la déclaration
        // PLUS HAUT dans le fichier : le registre des déclarations rend
        // l'ordre indifférent (référence avant/après déclaration).
        val hover = ENGINE.hoverRiche(PATH, SOURCE, offsetOf("somme(total"))
        assertNotNull(hover, "survol riche servi sur l'appel")
        assertTrue(hover.signature.contains("somme"), "signature contient « somme » : ${hover.signature}")
        val doc = hover.documentation
        assertNotNull(doc, "la documentation de la déclaration est servie")
        assertTrue(doc.contains("Additionne deux valeurs"), "première ligne : $doc")
        assertTrue(doc.contains("`a` et `b`"), "{@code} converti en code span : $doc")
        assertTrue(doc.contains("@param a la première valeur"), "balises de bloc conservées verbatim : $doc")
        assertTrue(doc.contains("valeurs.\n\nLes deux"), "<p> devient un saut de paragraphe : ${doc.replace("\n", "\\n")}")
    }

    @Test
    fun referenceFieldRetrouveSonJavadoc() {
        // Caret sur le PREMIER « total » argument — référence de champ.
        val hover = ENGINE.hoverRiche(PATH, SOURCE, offsetOf("total, total"))
        assertNotNull(hover)
        assertTrue(hover.signature.contains("total"), "signature contient « total » : ${hover.signature}")
        assertEquals("Le total courant.", hover.documentation, "javadoc du champ servie")
    }

    @Test
    fun declarationClassRetrouveSonJavadoc() {
        // Caret sur le nom « Main » de la déclaration de classe.
        val hover = ENGINE.hoverRiche(PATH, SOURCE, offsetOf("Main {"))
        assertNotNull(hover)
        assertTrue(hover.signature.contains("Main"), "signature contient « Main » : ${hover.signature}")
        assertEquals("Un compteur d'essais.", hover.documentation, "javadoc de la classe servie")
    }

    @Test
    fun methodWithoutJavadocDocumentationNulle() {
        // Caret sur « pasDeDoc » — déclaration SANS javadoc : la
        // documentation est NULL (distincte d'une chaîne vide).
        val hover = ENGINE.hoverRiche(PATH, SOURCE, offsetOf("pasDeDoc"))
        assertNotNull(hover, "le survol riche est servi (signature seule)")
        assertTrue(hover.signature.contains("pasDeDoc"), "signature : ${hover.signature}")
        assertNull(hover.documentation, "documentation NULL sans javadoc — pas une chaîne vide")
    }

    @Test
    fun referenceBinaryWithoutDocumentation() {
        // Caret sur « length » de « s.length() » — symbole BINAIRE (jrt).
        // CONTRAT ACTUEL (chantier A — 14/11/2026) : la javadoc d'un
        // binaire n'est JAMAIS devinée ; elle vient des SOURCES ATTACHÉES
        // si un canal existe (le JDK complet de CI porte lib/src.zip —
        // la javadoc de String.length est servie ; le JRE nu du sandbox
        // n'en a pas — null honnête). Le test verrouille les DEUX
        // branches de la symétrie, sans dépendre de l'hôte.
        val srcZip = java.nio.file.Path.of(System.getProperty("java.home"), "lib", "src.zip")
        val channelPresent = java.nio.file.Files.isRegularFile(srcZip)
        val hover = ENGINE.hoverRiche(PATH, SOURCE, offsetOf("length"))
        assertNotNull(hover)
        assertTrue(hover.signature.contains("length"), "signature : ${hover.signature}")
        assertTrue(hover.signature.contains("int"), "type de retour dans la signature : ${hover.signature}")
        if (channelPresent) {
            assertNotNull(hover.documentation, "src.zip présent : la javadoc attachée est servie")
        } else {
            assertNull(hover.documentation, "aucun canal : null honnête, jamais de javadoc devinée")
        }
    }

    @Test
    fun hoverAtResteSubCloturesWithoutDocumentation() {
        // API historique : clôtures markdown, JAMAIS la documentation.
        val text = ENGINE.hoverAt(PATH, SOURCE, offsetOf("somme(total"))
        assertNotNull(text, "hoverAt servi")
        assertTrue(text.startsWith("```java\n"), "commence par la clôture ouvrante : ${text.take(20)}")
        assertTrue(text.endsWith("\n```"), "termine par la clôture fermante : ${text.takeLast(20)}")
        assertFalse(text.contains("Additionne"), "hoverAt ne porte JAMAIS la javadoc")
    }

    // ------------------------------------------------------------------ //
    // Nettoyeur javadoc → markdown — unitaire
    // ------------------------------------------------------------------ //

    @Test
    fun cleanerCasLimits() {
        assertNull(CleanerJavadocMarkdown.nettoyer(null), "null en entrée")
        assertNull(CleanerJavadocMarkdown.nettoyer("   "), "blancs en entrée")
        assertNull(CleanerJavadocMarkdown.nettoyer("/***/"), "commentaire vide")
        assertEquals("x", CleanerJavadocMarkdown.nettoyer("/**x*/"), "contenu collé")
        assertEquals("x", CleanerJavadocMarkdown.nettoyer("/** x */"), "contenu espacé")
    }

    @Test
    fun cleanerAsterisquesOfMarge() {
        assertEquals(
            "Ligne une.\nLigne deux.",
            CleanerJavadocMarkdown.nettoyer("/**\n * Ligne une.\n * Ligne deux.\n */"),
            "astérisques de marge et marqueurs disparus",
        )
    }

    @Test
    fun cleanerBalisesInline() {
        assertEquals("Voir `Foo`.", CleanerJavadocMarkdown.nettoyer("/** Voir {@code Foo}. */"), "{@code} → code span")
        assertEquals("Voir `Foo.bar()`.", CleanerJavadocMarkdown.nettoyer("/** Voir {@link Foo#bar()}. */"), "{@link} → code span, dièse→point")
        assertEquals("Voir `Foo`.", CleanerJavadocMarkdown.nettoyer("/** Voir {@linkplain Foo}. */"), "{@linkplain} → code span")
        assertEquals("abc", CleanerJavadocMarkdown.nettoyer("/**{@literal abc}*/"), "{@literal} → verbatim")
        assertEquals("A\n\nB", CleanerJavadocMarkdown.nettoyer("/** A<p>B */"), "<p> → saut de paragraphe")
        assertEquals("A\nB", CleanerJavadocMarkdown.nettoyer("/** A<br>B */"), "<br> → saut de ligne")
        assertEquals("A\nB", CleanerJavadocMarkdown.nettoyer("/** A<br/>B */"), "<br/> → saut de ligne")
    }
}
