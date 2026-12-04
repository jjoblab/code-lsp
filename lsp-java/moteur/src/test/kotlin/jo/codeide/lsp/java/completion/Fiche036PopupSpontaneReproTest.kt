package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.ToolsFixture
import jo.codeide.lsp.java.internal.NatureItem
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Fiche 036 — PopupSpontaneReproTest : reproduction du retour propriétaire
 * — popup de complétion spontané juste après une déclaration de variable /
 * un retour à la ligne, avec des suggestions « R$style / R$id / R$string ».
 *
 * Le banc du cahier n'avait AUCUNE assertion (valeur = reproduction du
 * symptôme + dump) ; la note de réécriture exige la transformation en
 * VRAIE caractérisation : assertions sur la présence/absence des `R$*` PAR
 * CONTEXTE. Le contrat verrouillé ici :
 *
 *  - la réponse n'est JAMAIS nulle (fiche 035) ;
 *  - AUCUN libellé ne contient `$` dans AUCUN contexte — les imbriquées du
 *    R.jar ne fuient jamais dans le popup (le bug device : les classes
 *    internes `R$style`/`R$id`/`R$string` proposées comme des types) ;
 *  - la forme LÉGITIME « R » (type direct du paquet du projet) est proposée
 *    dans le contexte import du paquet projet.
 *
 * Fixture du cahier : un R.jar « réaliste » (aapt2-like) —
 * [OutilsFixture.fabriquerRJar] (fiche 037) — ajouté au classpath À CÔTÉ
 * d'android.jar (API 37.2 cherchée parmi les chemins candidats machine —
 * la réécriture accepte 34/35/ANDROID_JAR) ; moteur compliance « 17 » ;
 * racine `app/src/main/java/com/example/monip`.
 */
class Fiche036PopupSpontaneReproTest {

    private companion object {

        /** La source MainActivity du cahier : paquet projet + import Bundle. */
        val SOURCE_PRINCIPALE = """
            package com.example.monip;

            import android.os.Bundle;

            public class MainActivity {
                void onCreate(Bundle b) {
                    int x = 5;
                    CORPS
                }
            }
        """.trimIndent()

        /**
         * Complétion au caret marqué « ¦ » dans le corps de onCreate (fin de
         * source si absent — la convention de la suite).
         */
        fun completerA(body: String): ResponseCompletion {
            val ancre = body.replace("¦", "")
            val source = SOURCE_PRINCIPALE.replace("CORPS", ancre)
            val marked = body.indexOf('¦')
            val offset = source.indexOf(ancre) + if (marked >= 0) marked else ancre.length
            return ENGINE.completer("/com/example/monip/MainActivity.java", source, offset)
        }

        /** Dump de diagnostic (valeur d'exploration conservée du cahier). */
        fun dumper(name: String, response: ResponseCompletion) {
            println("fiche036 $name : genre=${response.kind}, ${response.items.size} items / ${response.totalAvailable}")
            response.items.take(12).forEach { println("  ${it.nature} ${it.label} detail=${it.detail} autoImport=${it.autoImportFqn}") }
        }

        /** L'invariant central du bug device : aucun `R$*` ne fuit. */
        fun noneNested(name: String, response: ResponseCompletion) {
            assertTrue(
                response.items.none { it.label.contains('$') },
                "$name : AUCUN libellé ne contient « $ » (R\$style/R\$id/R\$string ne fuient jamais) — " +
                    "fuites=${response.items.filter { it.label.contains('$') }.map { it.label }}",
            )
        }

        lateinit var ENGINE: JavaEngine

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            val android = ToolsFixture.androidJar()
            assumeTrue(android != null, "android.jar absent (ANDROID_JAR/ANDROID_HOME/chemins machine) — repro ignorée")
            val directory = Files.createTempDirectory("fiche036")
            val rJar = ToolsFixture.fabriquerRJar(directory)
            val root = Files.createDirectories(directory.resolve("app/src/main/java/com/example/monip"))
            root.resolve("MainActivity.java").writeText(SOURCE_PRINCIPALE.replace("CORPS", ""))
            ENGINE = JavaEngine(roots = listOf(root), jars = listOf(android!!, rJar))
        }
    }

    @Test
    fun popupAfterDeclarationVariable() {
        // Caret juste après l'espace qui suit le « ; » de `int x = 5;`.
        val response = completerA("int x = 5; ¦")
        assertNotNull(response, "la réponse n'est jamais nulle (fiche 035)")
        dumper("popupApresDeclarationVariable", response)
        noneNested("popupApresDeclarationVariable", response)
        assertTrue(response.items.isNotEmpty(), "des items sont rendus après une déclaration (le popup spontané existe — c'est son CONTENU qui est caractérisé)")
    }

    @Test
    fun popupAfterResultLine() {
        // Caret sur la ligne vide suivant la déclaration (après l'indentation).
        val response = completerA("int x = 5;\n            ¦")
        assertNotNull(response, "la réponse n'est jamais nulle (fiche 035)")
        dumper("popupApresRetourLigne", response)
        noneNested("popupApresRetourLigne", response)
    }

    @Test
    fun popupAfterSpaceInDeclaration() {
        // Déclaration incomplète `String nom ` — caret après l'espace. Le
        // moteur du domaine rendait ICI les `R$*` (le popup spontané du
        // retour propriétaire) ; la réécriture rend le verdict honnête
        // INCONNU → liste VIDE (fiche 035) : le symptôme disparaît à la
        // racine, pas seulement son contenu.
        val response = completerA("int x = 5;\n            String nom ¦")
        assertNotNull(response, "la réponse n'est jamais nulle (fiche 035)")
        dumper("popupApresEspaceDansDeclaration", response)
        noneNested("popupApresEspaceDansDeclaration", response)
        assertTrue(
            response.items.none { it.label.startsWith("R") },
            "aucune suggestion R* ne s'immisce dans une déclaration en cours — items=${response.items.take(8).map { it.label }}",
        )
    }

    @Test
    fun importAfterPkgProject() {
        // `import com.example.monip.` : les types directs du paquet projet
        // remontent (la forme LÉGITIME « R ») — mais JAMAIS les imbriquées.
        val source = """
            package com.example.monip;

            import com.example.monip.¦

            public class MainActivity {
            }
        """.trimIndent()
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val response = ENGINE.completer("/com/example/monip/MainActivity.java", text, marked)
        dumper("importApresPaquetProjet", response)
        noneNested("importApresPaquetProjet", response)
        assertTrue(
            response.items.any { it.label == "R" && it.nature == NatureItem.CLASSE },
            "« R » (type DIRECT du paquet projet, forme légitime) est proposé — items=${response.items.map { it.label }}",
        )
    }
}
