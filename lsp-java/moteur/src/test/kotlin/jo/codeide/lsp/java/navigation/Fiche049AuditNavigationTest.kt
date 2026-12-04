package jo.codeide.lsp.java.navigation

import jo.codeide.lsp.java.JavaEngine
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fiche 049 — AuditNavigationJavaTest : audit du panneau GO TO —
 * caractérisation à travers le ROUTEUR de navigation du moteur :
 * `definition` et `typeDefinition` CROSS-FICHIERS (chemin intra-fichier →
 * PROJET → binaire décompilé), `superDefinition` (garde de parité),
 * discipline des trois chemins et vide honnête sur document inconnu.
 *
 * Une cible PROJET n'atterrit JAMAIS dans le stub décompilé
 * `jdt://decompiled/…` ; une cible BINAIRE n'atterrit jamais dans les
 * sources. Corpus du cahier : `demo.Base` (champ `compteur`, `run()`,
 * `doubler(int)`, statique `creer()`), `demo.ImplA extends Base` (champ
 * `tag`, `@Override run()`), `demo.Consommateur` (usages croisés),
 * `demo.Utilitaire` + import statique `triple`, `demo.PorteurUn` /
 * `demo.PorteurDeux` (méthodes homonymes `run()`/`run(int)`),
 * `demo.AppeleurDeuxRun`, usages binaires `HashMap`.
 */
class Fiche049AuditNavigationTest {

    private companion object {

        lateinit var ENGINE: JavaEngine
        lateinit var PROJECT: Path
        lateinit var DIRECTORY: Path

        val SOURCE_BASE = """
            package demo;

            public class Base {
                int compteur;

                public void run() {
                }

                public int doubler(int n) {
                    return n * 2;
                }

                public static Base creer() {
                    return new Base();
                }
            }
        """.trimIndent()

        val SOURCE_IMPL_A = """
            package demo;

            public class ImplA extends Base {
                String tag = "a";

                @Override
                public void run() {
                }
            }
        """.trimIndent()

        val SOURCE_CONSUMER = """
            package demo;

            import java.util.HashMap;

            public class Consommateur {
                // un commentaire de repos

                public void use(Base b, ImplA a) {
                    b.run();
                    b.doubler(21);
                    int valeur = a.tag.length();
                    Base fait = Base.creer();
                    int locale = 1;
                    int suivant = locale + 1;
                    HashMap<String, String> carte = new HashMap<>();
                    carte.put("a", "b");
                    int taille = carte.size();
                }

                public String texte() {
                    return "x";
                }
            }
        """.trimIndent()

        val SOURCE_UTILITY = """
            package demo;

            public class Utilitaire {
                public static int triple(int n) {
                    return n * 3;
                }
            }
        """.trimIndent()

        val SOURCE_STATIC = """
            package demo;

            import static demo.Utilitaire.triple;

            public class Statique {
                public int appel() {
                    return triple(2);
                }
            }
        """.trimIndent()

        val SOURCE_HOLDER_UN = """
            package demo;

            public class PorteurUn {
                public void run() {
                }
            }
        """.trimIndent()

        val SOURCE_HOLDER_TWO = """
            package demo;

            public class PorteurDeux {
                public void run(int n) {
                }
            }
        """.trimIndent()

        val SOURCE_CALLER = """
            package demo;

            public class AppeleurDeuxRun {
                public void appeler() {
                    PorteurUn un = new PorteurUn();
                    PorteurDeux deux = new PorteurDeux();
                    un.run();
                    deux.run(5);
                }
            }
        """.trimIndent()

        fun text(name: String): String = DIRECTORY.resolve(name).toFile().readText()

        fun offsetOf(source: String, word: String, occurrence: Int = 0): Int {
            var position = -1
            repeat(occurrence + 1) { position = source.indexOf(word, position + 1) }
            return position
        }

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            PROJECT = Files.createTempDirectory("fiche049")
            DIRECTORY = Files.createDirectories(PROJECT.resolve("demo"))
            DIRECTORY.resolve("Base.java").writeText(SOURCE_BASE)
            DIRECTORY.resolve("ImplA.java").writeText(SOURCE_IMPL_A)
            DIRECTORY.resolve("Consommateur.java").writeText(SOURCE_CONSUMER)
            DIRECTORY.resolve("Utilitaire.java").writeText(SOURCE_UTILITY)
            DIRECTORY.resolve("Statique.java").writeText(SOURCE_STATIC)
            DIRECTORY.resolve("PorteurUn.java").writeText(SOURCE_HOLDER_UN)
            DIRECTORY.resolve("PorteurDeux.java").writeText(SOURCE_HOLDER_TWO)
            DIRECTORY.resolve("AppeleurDeuxRun.java").writeText(SOURCE_CALLER)
            ENGINE = JavaEngine(roots = listOf(PROJECT), jars = emptyList(), compliance = "17")
            assumeTrue(ENGINE.isLikelyUsable(), "image jrt indisponible — audit ignorée")
        }

        @AfterAll
        @JvmStatic
        fun afterAll() {
            ENGINE.dispose()
        }
    }

    /** definition_methodeInterFichiers_viseLaClasseDeclarante — méthode projet cross-fichiers. */
    @Test
    fun definitionMethodInterFilesViseTheClassDeclaring() {
        val source = text("Consommateur.java")
        // Caret sur le NOM « run » de « b.run() » (la position est CONTRACTUELLE).
        val caret = offsetOf(source, "b.run()") + 2
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible exactement")
        val target = targets.first()
        assertEquals(KindTarget.SOURCE_PROJECT, target.kind, "la cible vit dans les sources du projet")
        assertTrue(target.path!!.endsWith("demo/Base.java"), "la cible est dans Base.java (fichier NON ouvert) : ${target.path}")
        val textBase = target.path.toFile().readText()
        val attendu = offsetOf(textBase, "void run()") + "void ".length
        assertEquals(attendu, target.range.startOffset, "la plage démarre sur le NOM run de « void run() »")
        assertEquals("run", textBase.substring(target.range.startOffset, target.range.endOffset))
    }

    /** definition_methodeHeritee_viseLeFichierDuDeclarant — méthode héritée : le DÉCLARANT porte la cible. */
    @Test
    fun definitionMethodHeriteeViseTheFileOfDeclaring() {
        val source = text("Consommateur.java")
        // Caret sur le NOM « doubler » de « b.doubler(21) ».
        val caret = offsetOf(source, "b.doubler(21)") + 2
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/Base.java"), "le déclarant Base porte la cible")
        assertEquals("doubler", target.nameSimple, "la plage vise le nom doubler")
    }

    /** definition_champInterFichiers_viseSaDeclaration — champ cross-fichiers (caret sur le SEGMENT). */
    @Test
    fun definitionFieldInterFilesViseSaDeclaration() {
        val source = text("Consommateur.java")
        // Caret SUR le segment « tag » de « a.tag » (le récepteur donnerait
        // le paramètre, le point le dernier chaînon).
        val caret = offsetOf(source, "a.tag") + 2
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/ImplA.java"), "la déclaration du champ vit dans ImplA.java")
        val textImpl = target.path.toFile().readText()
        assertEquals("tag", textImpl.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom du champ tag")
    }

    /** definition_referenceDeType_viseLaClasse — référence de type. */
    @Test
    fun definitionReferenceOfTypeViseTheClass() {
        val source = text("Consommateur.java")
        // Caret sur le NOM « Base » de la signature (après « use( »).
        val caret = offsetOf(source, "use(Base b") + 4
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/Base.java"), "la cible est la classe Base")
        val textBase = target.path.toFile().readText()
        val attendu = offsetOf(textBase, "class Base") + "class ".length
        assertEquals(attendu, target.range.startOffset, "la plage est sur le NOM de la CLASSE (après « class »)")
    }

    /** definition_constructeurProjet_viseLeNomDeLaClasse — invocation statique projet. */
    @Test
    fun definitionInvocationStaticViseTheNameOfTheMethod() {
        val source = text("Consommateur.java")
        val caret = offsetOf(source, "Base.creer()") + "Base.".length
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/Base.java"), "la factory statique vit dans Base.java")
        val textBase = target.path.toFile().readText()
        assertEquals("creer", textBase.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom creer")
    }

    /** definition_importStatique_viseLaMethodeImportee — import statique. */
    @Test
    fun definitionImportStaticViseTheMethodImportee() {
        val source = text("Statique.java")
        val caret = offsetOf(source, "triple(2)")
        val targets = ENGINE.definition("demo/Statique.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/Utilitaire.java"), "le binding résout via l'import statique")
        val textUtil = target.path.toFile().readText()
        assertEquals("triple", textUtil.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom triple")
    }

    /** definition_homonymes_deuxRun_differentParBindings — homonymes départagés par le binding (arité). */
    @Test
    fun definitionHomonymesTwoRunDifferentPerBindings() {
        val source = text("AppeleurDeuxRun.java")
        // Invocation de PorteurUn.run() — sans argument (caret sur « run »).
        val caretUn = offsetOf(source, "un.run()") + 3
        val targetsUn = ENGINE.definition("demo/AppeleurDeuxRun.java", source, caretUn)
        assertEquals(1, targetsUn.size, "1 cible par requête (première)")
        assertTrue(targetsUn.first().path!!.endsWith("demo/PorteurUn.java"), "l'invocation sans argument vise PorteurUn")

        // Invocation de PorteurDeux.run(int) — avec argument (caret sur « run »).
        val caretTwo = offsetOf(source, "deux.run(5)") + 5
        val targetsTwo = ENGINE.definition("demo/AppeleurDeuxRun.java", source, caretTwo)
        assertEquals(1, targetsTwo.size, "1 cible par requête (seconde)")
        assertTrue(targetsTwo.first().path!!.endsWith("demo/PorteurDeux.java"), "l'invocation avec argument vise PorteurDeux")
    }

    /** definition_locale_viseLeFichierCourant — variable locale. */
    @Test
    fun definitionLocaleViseTheFileCurrent() {
        val source = text("Consommateur.java")
        val caret = offsetOf(source, "locale + 1")
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertEquals(KindTarget.SOURCE_CURRENT, target.kind, "la locale vit dans le FICHIER COURANT")
        assertEquals("locale", source.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom de la locale")
    }

    /** definition_cibleBinaire_resteDecompilee — cible binaire. */
    @Test
    fun definitionTargetBinaryResteDecompilee() {
        val source = text("Consommateur.java")
        // Caret sur le NOM « put » de « carte.put( » (récepteur binaire).
        val caret = offsetOf(source, "carte.put(") + 6
        val targets = ENGINE.definition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertEquals(KindTarget.BINARY_DECOMPILE, target.kind, "le fallback décompilé sert, jamais le chemin projet")
        assertTrue(target.uri.startsWith("jdt://decompiled/"), "URI décompilée : ${target.uri}")
        assertEquals(0, target.range.startOffset, "plage vide (le client ouvre le tampon décompilé)")
        assertEquals(0, target.range.endOffset, "plage vide")
    }

    /** typeDefinition_variableProjet_viseLaClasse — type d'une variable projet. */
    @Test
    fun typeDefinitionVariableProjectViseTheClass() {
        val source = text("Consommateur.java")
        // Caret SUR le paramètre « a » (de type ImplA) dans « a.tag ».
        val caret = offsetOf(source, "a.tag")
        val targets = ENGINE.typeDefinition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.path!!.endsWith("demo/ImplA.java"), "le TYPE de la variable (ImplA), pas le champ")
        val textImpl = target.path.toFile().readText()
        assertEquals("ImplA", textImpl.substring(target.range.startOffset, target.range.endOffset), "la plage vise le nom de la classe ImplA")
    }

    /** typeDefinition_typeBinaire_resteDecompile — type binaire. */
    @Test
    fun typeDefinitionTypeBinaryResteDecompile() {
        val source = text("Consommateur.java")
        // Caret sur « String » (type de retour binaire java.lang).
        val caret = offsetOf(source, "public String texte()") + "public ".length
        val targets = ENGINE.typeDefinition("demo/Consommateur.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        val target = targets.first()
        assertTrue(target.uri.startsWith("jdt://decompiled/java/lang/String"), "URI décompilée du type binaire : ${target.uri}")
    }

    /** super_surOverride_viseLaMethodeDuSupertype — super sur override. */
    @Test
    fun superOnOverrideViseTheMethodOfSupertype() {
        val source = text("ImplA.java")
        val caret = offsetOf(source, "public void run()")
        val targets = ENGINE.superDefinition("demo/ImplA.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        assertEquals("run  ·  Base", targets.first().label, "libellé picker exact « run  ·  Base »")
        assertTrue(targets.first().path!!.endsWith("demo/Base.java"), "la méthode du supertype vit dans Base.java")
    }

    /** super_surChampDeClasseSansSuperProjet_vide — super sur champ : retombée supertypes directs. */
    @Test
    fun superOnFieldOfClassRetombeOnTheSupertypeDirect() {
        val source = text("ImplA.java")
        val caret = offsetOf(source, "tag = \"a\"")
        val targets = ENGINE.superDefinition("demo/ImplA.java", source, caret)
        assertEquals(1, targets.size, "1 cible")
        assertEquals("Base  ·  demo", targets.first().label, "libellé picker exact « Base  ·  demo »")
        assertTrue(targets.first().path!!.endsWith("demo/Base.java"), "le supertype DIRECT de ImplA est Base")
    }

    /** ordreDesChemins_projetAvantBinaire_binaireQuandPasProjet — discipline des chemins (même flux). */
    @Test
    fun orderSomePathsProjectBeforeBinary() {
        val source = text("Consommateur.java")
        // Une requête PROJET : b.run() → Base.java (caret sur « run »).
        val targetsProject = ENGINE.definition("demo/Consommateur.java", source, offsetOf(source, "b.run()") + 2)
        assertEquals(1, targetsProject.size)
        assertEquals(KindTarget.SOURCE_PROJECT, targetsProject.first().kind, "b.run() → le régime projet")

        // Puis une requête BINAIRE : .size() sur un HashMap fraîchement alloué.
        val targetsBinary = ENGINE.definition("demo/Consommateur.java", source, offsetOf(source, "carte.size()") + "carte.".length)
        assertEquals(1, targetsBinary.size)
        assertEquals(KindTarget.BINARY_DECOMPILE, targetsBinary.first().kind, ".size() → le régime binaire")
        assertTrue(targetsBinary.first().uri.startsWith("jdt://decompiled/"), "aucune fuite entre les chemins")
    }

    /** definition_documentInconnu_ouCurseurHorsSymbole_vide — vide honnête. */
    @Test
    fun definitionDocumentUnknownOrCursorOutsideSymbolVide() {
        // Document JAMAIS ouvert, position 0:0 — liste NON NULL et VIDE.
        val targets = ENGINE.definition("introuvable.java", "", 0)
        assertNotNull(targets, "le résultat n'est jamais null")
        assertTrue(targets.isEmpty(), "liste VIDE — aucune exception, jamais de cible fantôme")

        // Curseur hors symbole (dans un commentaire) : vide honnête.
        val source = text("Consommateur.java")
        val caret = offsetOf(source, "un commentaire de repos") + 3
        assertTrue(ENGINE.definition("demo/Consommateur.java", source, caret).isEmpty(), "caret hors symbole → vide")
    }
}
