package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Corpus doré des COLLISIONS typées (étage N5 — critère de sortie
 * « 0 conflit manqué (oracle) », ADR 0014 §tests : « scénarios dorés :
 * renommage champ/méthode/classe, homonymes, overrides, imports
 * statiques, @Override cassé »).
 *
 * Couvert :
 *  - le RAPPEL des occurrences : la requête INDEXÉE égale l'ORACLE
 *    (balayage complet, même correspondance par clé) ;
 *  - NOM_PRIS (champ vers champ, méthode vers champ — tout genre
 *    confondu) ;
 *  - MASQUAGE (champ vers locale, locale vers champ englobant) et son
 *    anti-faux-positif (une locale d'une AUTRE méthode ne compte pas) ;
 *  - IDENTIFIANT_INVALIDE (mot-clé, identifiant illégal) ;
 *  - OVERRIDE_NON_SUIVI (défaut : l'override garde l'ancien nom, son
 *    @Override devient faux) et l'opt-in explicite (les déclarations
 *    outrépassées suivent, plus de collision) ;
 *  - l'import STATIQUE nominatif retouché (réparation) ;
 *  - l'APERÇU : preview = résultat.
 */
class CollisionsRenameTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path

        val SOURCE_COLLISION = """
            package demo;

            public class Collision {
                int gauche;
                int droite;

                public int calculer() {
                    int local = gauche + 1;
                    gauche = local;
                    return droite;
                }

                public void autre() {
                    int voisin = 2;
                }
            }
        """.trimIndent()

        val SOURCE_BASE = """
            package demo;

            public class Base {
                public void marcher() {
                }
            }
        """.trimIndent()

        val SOURCE_IMPL = """
            package demo;

            public class Impl extends Base {
                @Override
                public void marcher() {
                }
            }
        """.trimIndent()

        val SOURCE_CALLER = """
            package demo;

            public class Appelant {
                public void go(Impl impl, Base base) {
                    impl.marcher();
                    base.marcher();
                }
            }
        """.trimIndent()

        val SOURCE_OUTIL = """
            package demo;

            public class Outil {
                public static int PLAFOND = 100;
            }
        """.trimIndent()

        val SOURCE_CONSUMER = """
            package demo;

            import static demo.Outil.PLAFOND;

            public class Consommateur {
                public int borne() {
                    return PLAFOND;
                }
            }
        """.trimIndent()

        fun text(name: String): String = PROJECT.resolve("demo").resolve(name).toFile().readText()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("renommage-conflits")
            val directory = Files.createDirectories(PROJECT.resolve("demo"))
            directory.resolve("Collision.java").writeText(SOURCE_COLLISION)
            directory.resolve("Base.java").writeText(SOURCE_BASE)
            directory.resolve("Impl.java").writeText(SOURCE_IMPL)
            directory.resolve("Appelant.java").writeText(SOURCE_CALLER)
            directory.resolve("Outil.java").writeText(SOURCE_OUTIL)
            directory.resolve("Consommateur.java").writeText(SOURCE_CONSUMER)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — renommage ignoré")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** rappelEgalOracle — la requête indexée égale l'oracle (champ, méthode, type). */
    @Test
    fun callbackEgalOracle() {
        // Champ.
        val source = text("Collision.java")
        var caret = offsetOf(source, "int gauche;") + "int ".length
        assertEquals(
            ENGINE.renameProjectPerScanComplet("demo/Collision.java", source, caret),
            ENGINE.renameProject("demo/Collision.java", source, caret),
            "rappel = oracle (champ)",
        )
        // Méthode (override + appelants croix-fichiers).
        val sourceBase = text("Base.java")
        caret = offsetOf(sourceBase, "public void marcher()") + "public void ".length
        assertEquals(
            ENGINE.renameProjectPerScanComplet("demo/Base.java", sourceBase, caret),
            ENGINE.renameProject("demo/Base.java", sourceBase, caret),
            "rappel = oracle (méthode)",
        )
        // Type.
        caret = offsetOf(sourceBase, "class Base {") + "class ".length
        assertEquals(
            ENGINE.renameProjectPerScanComplet("demo/Base.java", sourceBase, caret),
            ENGINE.renameProject("demo/Base.java", sourceBase, caret),
            "rappel = oracle (type)",
        )
    }

    /** champVersChampExistant — NOM_PRIS (genre confondu : le nouveau nom est déjà un membre). */
    @Test
    fun fieldToFieldExisting() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int gauche;") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "droite")
        assertTrue(
            conflicts.any { it.kind == KindConflict.NAME_PRIS },
            "« droite » est déjà un champ de demo.Collision : ${conflicts.map { it.kind }}",
        )
    }

    /** methodeVersChampExistant — NOM_PRIS croix-genre (une méthode ne prend pas le nom d'un champ). */
    @Test
    fun methodToFieldExisting() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "public int calculer()") + "public int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "droite")
        assertTrue(
            conflicts.any { it.kind == KindConflict.NAME_PRIS },
            "une méthode nommée « droite » colliderait avec le champ : ${conflicts.map { it.kind }}",
        )
    }

    /** champVersLocaleDeMethode — MASQUAGE (le champ renommé serait masqué par une locale). */
    @Test
    fun fieldToLocaleOfMethod() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int gauche;") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "local")
        assertTrue(
            conflicts.any { it.kind == KindConflict.MASKING },
            "le champ « gauche » renommé « local » serait masqué par la locale : ${conflicts.map { it.kind }}",
        )
    }

    /** localeVersChampEnglobant — MASQUAGE (la locale renommée masquerait le champ). */
    @Test
    fun localeToFieldEnglobant() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int local =") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "gauche")
        assertTrue(
            conflicts.any { it.kind == KindConflict.MASKING },
            "la locale « local » renommée « gauche » masquerait le champ : ${conflicts.map { it.kind }}",
        )
    }

    /** localeVersLocaleDuneAutreMethode — PAS de faux positif (périmètre de la méthode hôte). */
    @Test
    fun localeToLocaleDuneOtherMethod() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int local =") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "voisin")
        assertTrue(
            conflicts.none { it.kind == KindConflict.NAME_PRIS || it.kind == KindConflict.MASKING },
            "une locale d'une AUTRE méthode ne compte pas (anti R1) : ${conflicts.map { it.kind }}",
        )
    }

    /** nouveauNomMotCle — IDENTIFIANT_INVALIDE (mot-clé). */
    @Test
    fun newNameWordKey() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int gauche;") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "class")
        assertEquals(1, conflicts.size, "une seule collision, immédiate")
        assertEquals(KindConflict.IDENTIFIANT_INVALID, conflicts.first().kind)
    }

    /** nouveauNomInvalide — IDENTIFIANT_INVALIDE (identifiant illégal). */
    @Test
    fun newNameInvalid() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int gauche;") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "9solde")
        assertEquals(1, conflicts.size, "une seule collision, immédiate")
        assertEquals(KindConflict.IDENTIFIANT_INVALID, conflicts.first().kind)
    }

    /** renommagePropreZeroConflit — aucune collision sur un renommage sain. */
    @Test
    fun renamePropreZeroConflict() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int gauche;") + "int ".length
        val conflicts = ENGINE.conflictsRename("demo/Collision.java", source, caret, "centre")
        assertTrue(conflicts.isEmpty(), "renommage propre — zéro collision : ${conflicts}")
    }

    /** overrideNonSuivi — défaut : la déclaration outrépassée garde l'ancien nom (collision typée). */
    @Test
    fun overrideNonSuivi() {
        val source = text("Base.java")
        val caret = offsetOf(source, "public void marcher()") + "public void ".length
        val conflicts = ENGINE.conflictsRename("demo/Base.java", source, caret, "courir")
        val nonSuivis = conflicts.filter { it.kind == KindConflict.OVERRIDE_NON_SUIVI }
        assertEquals(1, nonSuivis.size, "Impl.marcher est outrépassée et non suivie : ${conflicts.map { it.kind }}")
        val conflict = nonSuivis.first()
        assertTrue(conflict.path!!.endsWith("demo/Impl.java"), "la collision vit dans le fichier du sous-type")
        val textImpl = text("Impl.java")
        assertEquals("marcher", textImpl.substring(conflict.range!!.startOffset, conflict.range.endOffset), "plage du sélecteur outrépassé")
    }

    /** overrideSuiviOptIn — l'opt-in explicite : les déclarations outrépassées suivent, plus de collision. */
    @Test
    fun overrideSuiviOptIn() {
        val source = text("Base.java")
        val caret = offsetOf(source, "public void marcher()") + "public void ".length
        val conflicts = ENGINE.conflictsRename("demo/Base.java", source, caret, "courir", followOverrides = true)
        assertTrue(
            conflicts.none { it.kind == KindConflict.OVERRIDE_NON_SUIVI },
            "opt-in armé : plus de collision d'override : ${conflicts.map { it.kind }}",
        )
        val perFile = ENGINE.renameProject("demo/Base.java", source, caret, followOverrides = true)
        val occurrencesImpl = perFile.filterKeys { it.endsWith("demo/Impl.java") }.values.flatten()
        assertEquals(1, occurrencesImpl.size, "la déclaration outrépassée EST retouchée")
        val textImpl = text("Impl.java")
        assertEquals(
            "marcher",
            textImpl.substring(occurrencesImpl.first().range.startOffset, occurrencesImpl.first().range.endOffset),
        )
    }

    /** importStatiqueRetouche — le segment d'un import statique nominatif est retouché (réparation). */
    @Test
    fun importStaticRetouche() {
        val source = text("Outil.java")
        val caret = offsetOf(source, "public static int PLAFOND") + "public static int ".length
        val perFile = ENGINE.renameProject("demo/Outil.java", source, caret)
        val occurrencesConsumer = perFile.filterKeys { it.endsWith("demo/Consommateur.java") }.values.flatten()
        assertEquals(2, occurrencesConsumer.size, "le segment d'import + l'usage : ${occurrencesConsumer.size}")
        val textConsumer = text("Consommateur.java")
        val onImport = occurrencesConsumer.any {
            val line = textConsumer.substringBefore('\n').let { _ ->
                var start = 0
                for (i in 0 until it.range.startOffset) {
                    if (textConsumer[i] == '\n') start = i + 1
                }
                var end = textConsumer.indexOf('\n', it.range.startOffset)
                if (end < 0) end = textConsumer.length
                textConsumer.substring(start, end)
            }
            line.trim().startsWith("import")
        }
        assertTrue(onImport, "l'import statique nominatif est retouché")
    }

    /** previewEgalResultat — l'aperçu EST le résultat de l'application des éditions. */
    @Test
    fun previewEgalResult() {
        val source = text("Collision.java")
        val caret = offsetOf(source, "int gauche;") + "int ".length
        val occurrences = ENGINE.renameProject("demo/Collision.java", source, caret)
            .values.flatten()
            .sortedBy { it.range.startOffset }
        val edits = ENGINE.editsRename("centre", occurrences)
        val preview = ENGINE.previewRename(source, edits)
        assertEquals(source.replace("gauche", "centre"), preview, "preview = résultat")
        assertTrue("centre" in preview && "gauche" !in preview, "le renommage est appliqué dans l'aperçu")
    }
}
