package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.JavaEngine
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Régression V-A2 (G-005, mesurée sur corpus réel basicsample/AppExecutors) :
 * les occurrences de renommage d'un champ via `this.champ` (FieldReference
 * en LHS d'affectation de constructeur) étaient PERDUES — plageJeton traite
 * sa limite comme EXCLUE alors qu'ecj pose sourceEnd sur le dernier
 * caractère (inclus) : la fenêtre amputée du caractère final ne trouvait pas
 * le jeton, l'occurrence était silencieusement écartée et le renommage
 * laissait `this.ancienNom` en référence pendante.
 */
class OccurrenceThisFieldTest {

    @Test
    fun `this point field compte comme occurrence and the rename reste compilable`() {
        val root = Files.createTempDirectory("occurrence-this")
        val file = root.resolve("AppExecutors.java")
        Files.writeString(
            file,
            """
            package app;

            public class AppExecutors {
                private final Executor mDiskIO;
                private final Executor mNetworkIO;

                private AppExecutors(Executor diskIO, Executor networkIO) {
                    this.mDiskIO = diskIO;
                    this.mNetworkIO = networkIO;
                }

                public AppExecutors() {
                    this(new E1(), new E2());
                }

                public Executor diskIO() {
                    return mDiskIO;
                }

                public Executor networkIO() {
                    return this.mNetworkIO;
                }
            }

            interface Executor {}
            class E1 implements Executor {}
            class E2 implements Executor {}
            """.trimIndent(),
        )
        val source = Files.readString(file)
        val target = source.indexOf("mDiskIO")
        val engine = JavaEngine(roots = listOf(root))
        val witness = JavaEngine(roots = listOf(root))
        try {
            val occurrences = engine.renameProject(file.toString(), source, target)
            val list = occurrences[file.toString()].orEmpty()
            // Déclaration + this.mDiskIO (constructeur) + return mDiskIO.
            assertEquals(3, list.size, "occurrences attendues : déclaration + this.mDiskIO + return ; eu $list")

            val edits = engine.editsRename("zzRenomme", list)
            val after = jo.codeide.lsp.java.tools.applyEdits(source, edits)
            assertTrue("zzRenomme" in after && "mDiskIO" !in after, "toutes les occurrences renommées")

            val errors = witness.diagnose(file.toString(), after).filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
            assertTrue(errors.isEmpty(), "le renommé doit compiler — erreurs : ${errors.map { it.message }}")
        } finally {
            engine.dispose()
            witness.dispose()
        }
    }

    @Test
    fun `this point field is a target valid of caret`() {
        val root = Files.createTempDirectory("cible-this")
        val file = root.resolve("Boite.java")
        Files.writeString(
            file,
            """
            package app;

            public class Boite {
                private int valeur;

                public Boite(int v) {
                    this.valeur = v;
                }

                public int valeur() {
                    return this.valeur;
                }
            }
            """.trimIndent(),
        )
        val source = Files.readString(file)
        // Le caret SUR l'usage this.valeur (pas sur la déclaration) : la cible
        // doit être le champ (le collecteur de cible partage plageJeton).
        val target = source.indexOf("this.valeur") + "this.".length
        val engine = JavaEngine(roots = listOf(root))
        try {
            val occurrences = engine.renameProject(file.toString(), source, target)
            val list = occurrences[file.toString()].orEmpty()
            assertEquals(3, list.size, "caret sur this.valeur : déclaration + this + return attendus ; eu $list")
        } finally {
            engine.dispose()
        }
    }
}
