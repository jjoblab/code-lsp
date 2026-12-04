package jo.codeide.lsp.java.rename

import jo.codeide.lsp.java.JavaEngine
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Vague V-D TRANCHE 3 — RENOMMAGE DE RESSOURCE (écart G-028 : « pas de
 * rename de ressource (propagation code + XML) ») : `R.<type>.<nom>` au
 * caret renomme la ressource dans le CODE Java (bindings des classes
 * light) ET dans les XML (déclaration `name=`, références `@type/`,
 * `@+id/`, `?attr/`, expressions de data binding).
 *
 * Critères :
 *  - l'oracle « 0 occurrence manquée » : chaque occurrence Java et XML de
 *    la ressource est retouchée (aucune trace de l'ancien nom ne survit) ;
 *  - le résultat COMPILE (le nouveau `R.string.<nouveau>` résout sur un
 *    moteur NEUF reconstruit sur les sources renommées — le référentiel
 *    rescanné sert la classe light) ;
 *  - refus honnêtes (R1) : ressource-fichier (layout — le nom vit dans le
 *    nom du fichier), styleable, autre paquet (android.R) ;
 *  - collisions typées : identifiant invalide, nom déjà pris du même type.
 */
class RenameRessourcesTest {

    /** Une racine de module Android minimal : sources + res/. */
    private data class Module(val root: Path)

    private fun module(
        java: Map<String, String>,
        xml: Map<String, String>,
    ): Module {
        val root = Files.createTempDirectory("vd3-ressources")
        Files.createDirectories(root.resolve("demo"))
        for ((name, text) in java) {
            root.resolve("demo").resolve(name).writeText(text)
        }
        for ((path, text) in xml) {
            val file = root.resolve(path)
            file.parent?.let { Files.createDirectories(it) }
            file.writeText(text)
        }
        return Module(root)
    }

    private fun engineOf(module: Module): JavaEngine {
        val contract = jo.codeide.lsp.java.androidproject.ContractAndroidEngine(
            namespace = "demo",
            directoriesRes = listOf(module.root.resolve("res")),
        )
        return JavaEngine(listOf(module.root), emptyList(), null, "17", null, null, contract)
    }

    /** Applique les éditions par fichier (clé : chemin disque) aux fichiers du module. */
    private fun apply(module: Module, edits: Map<String, List<jo.codeide.lsp.java.tools.EditText>>) {
        for ((file, list) in edits) {
            val path = Path.of(file)
            val text = path.toFile().readText()
            path.toFile().writeText(jo.codeide.lsp.java.tools.applyEdits(text, list))
        }
    }

    /** Vrai ssi le fichier du module contient le texte. */
    private fun contains(module: Module, pathRelative: String, aiguille: String): Boolean =
        module.root.resolve(pathRelative).toFile().readText().contains(aiguille)

    // ------------------------------------------------------------------ //
    // La cible au caret
    // ------------------------------------------------------------------ //

    @Test
    fun `the ressource au caret is identifiee per bindings (type R and name)`() {
        val source = """
            package demo;
            public class Main {
                int texte() { return R.string.bonjour; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source),
            xml = mapOf(
                "res/values/strings.xml" to """
                    <resources>
                        <string name="bonjour">Salut</string>
                        <string name="au_revoir">Bye</string>
                    </resources>
                """.trimIndent(),
            ),
        )
        val engine = engineOf(module)
        val offset = source.indexOf("bonjour")
        val target = engine.targetRessourceA("demo/Main.java", source, offset)
        assertNotNull(target, "R.string.bonjour au caret EST une ressource")
        assertEquals("string", target!!.type)
        assertEquals("bonjour", target.name)
        assertNull(target.refusal, "une ressource values est renommable")
        assertEquals("bonjour", source.substring(target.token.startOffset, target.token.endOffset), "le jeton couvre exactement le nom")

        // Une autre position du même fichier n'est PAS une ressource.
        assertNull(engine.targetRessourceA("demo/Main.java", source, source.indexOf("texte()")), "hors R.<type>.<nom> : null")
    }

    @Test
    fun `all ressources file and styleable refusent honestly`() {
        val source = """
            package demo;
            public class Main {
                int vue() { return R.layout.activity; }
                int attr() { return R.styleable.Exemple_libelle; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source),
            xml = mapOf(
                "res/layout/activity.xml" to "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\"/>",
                "res/values/attrs.xml" to """
                    <resources>
                        <declare-styleable name="Exemple">
                            <attr name="libelle" format="string"/>
                        </declare-styleable>
                    </resources>
                """.trimIndent(),
            ),
        )
        val engine = engineOf(module)
        val layout = engine.targetRessourceA("demo/Main.java", source, source.indexOf("activity"))
        assertNotNull(layout)
        assertEquals("fichier", layout!!.refusal, "un layout vit dans le NOM DE FICHIER — le rename de fichier appartient au client")
        val styleable = engine.targetRessourceA("demo/Main.java", source, source.indexOf("libelle"))
        assertNotNull(styleable)
        assertEquals("styleable", styleable!!.refusal, "un champ de declare-styleable appartient à la structure du styleable")
    }

    // ------------------------------------------------------------------ //
    // La propagation code + XML
    // ------------------------------------------------------------------ //

    @Test
    fun `renommer a ressource propagates code java and xml (declaration and references)`() {
        val source = """
            package demo;
            public class Main {
                int texte() { return R.string.bonjour; }
            }
        """.trimIndent()
        val client = """
            package demo;
            public class Client {
                int texteDistant() { return demo.R.string.bonjour; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source, "Client.java" to client),
            xml = mapOf(
                "res/values/strings.xml" to """
                    <resources>
                        <string name="bonjour">Salut</string>
                        <string name="autre">Autre</string>
                    </resources>
                """.trimIndent(),
                "res/values-fr/strings.xml" to """
                    <resources>
                        <string name="bonjour">Coucou</string>
                    </resources>
                """.trimIndent(),
                "res/layout/activity.xml" to """
                    <TextView xmlns:android="http://schemas.android.com/apk/res/android"
                        android:text="@string/bonjour"/>
                """.trimIndent(),
                "res/menu/main.xml" to """
                    <menu xmlns:android="http://schemas.android.com/apk/res/android">
                        <item android:title="@demo:string/bonjour"/>
                    </menu>
                """.trimIndent(),
            ),
        )
        val engine = engineOf(module)
        val offset = source.indexOf("bonjour")

        // prepareRename : le placeholder EXACT.
        val service = ServiceRename(engine)
        val preparation = service.prepareRename("demo/Main.java", source, offset)
        assertNotNull(preparation)
        assertEquals("bonjour", preparation!!.placeholder)

        val edits = engine.renameRessource("demo/Main.java", source, offset, "salutations")
        assertTrue(edits.isNotEmpty(), "les éditions couvrent Java ET XML")
        apply(module, edits)

        // ORACLE « 0 occurrence manquée » : plus AUCUNE trace de l'ancien
        // nom nulle part (Java, values, values-fr, layout, menu).
        assertTrue(contains(module, "demo/Main.java", "R.string.salutations"), "le code Java courant est retouché")
        assertTrue(contains(module, "demo/Client.java", "demo.R.string.salutations"), "la référence QUALIFIÉE distante est retouchée")
        assertTrue(contains(module, "res/values/strings.xml", "name=\"salutations\""), "la déclaration values est retouchée")
        assertTrue(contains(module, "res/values-fr/strings.xml", "name=\"salutations\""), "la configuration values-fr est retouchée")
        assertTrue(contains(module, "res/layout/activity.xml", "@string/salutations"), "la référence @string/ du layout est retouchée")
        assertTrue(contains(module, "res/menu/main.xml", "@demo:string/salutations"), "la référence à paquet explicite est retouchée")
        for (path in listOf(
            "demo/Main.java", "demo/Client.java", "res/values/strings.xml",
            "res/values-fr/strings.xml", "res/layout/activity.xml", "res/menu/main.xml",
        )) {
            assertEquals(false, contains(module, path, "bonjour"), "aucune trace de l'ancien nom dans $path")
        }

        // Le RÉSULTAT COMPILE : un moteur NEUF sur les sources renommées
        // sert la classe light depuis le référentiel rescanné.
        val witness = engineOf(module)
        val sourceAfter = module.root.resolve("demo/Main.java").toFile().readText()
        val clientAfter = module.root.resolve("demo/Client.java").toFile().readText()
        assertEquals(
            0,
            witness.diagnose("demo/Main.java", sourceAfter).count { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR },
            "R.string.salutations résout après renommage",
        )
        assertEquals(
            0,
            witness.diagnose("demo/Client.java", clientAfter).count { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR },
        )
    }

    @Test
    fun `renommer un id propagates all declarations inline and the data binding`() {
        val source = """
            package demo;
            public class Main {
                int vue() { return R.id.zone; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source),
            xml = mapOf(
                "res/layout/activity.xml" to """
                    <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
                        android:id="@+id/zone"
                        android:tag="@{String.valueOf(R.id.zone)}">
                        <TextView android:id="@id/zone"/>
                    </LinearLayout>
                """.trimIndent(),
                "res/menu/main.xml" to """
                    <menu xmlns:android="http://schemas.android.com/apk/res/android">
                        <item android:id="@+id/zone"/>
                    </menu>
                """.trimIndent(),
            ),
        )
        val engine = engineOf(module)
        val edits = engine.renameRessource("demo/Main.java", source, source.indexOf("zone"), "surface")
        assertTrue(edits.isNotEmpty())
        apply(module, edits)
        assertTrue(contains(module, "res/layout/activity.xml", "@+id/surface"), "la déclaration inline @+id est retouchée")
        assertTrue(contains(module, "res/layout/activity.xml", "@id/surface"), "la référence @id est retouchée")
        assertTrue(contains(module, "res/layout/activity.xml", "R.id.surface"), "l'expression de DATA BINDING est retouchée")
        assertTrue(contains(module, "res/menu/main.xml", "@+id/surface"), "le id de menu est retouché")
        assertEquals(false, contains(module, "res/layout/activity.xml", "zone"), "aucune trace de l'ancien id")
    }

    @Test
    fun `renommer refused l homonyme d un other type R (tiebreak per bindings)`() {
        val source = """
            package demo;
            public class Main {
                int a() { return R.string.nom; }
                int b() { return R.layout.nom; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source),
            xml = mapOf(
                "res/values/strings.xml" to "<resources><string name=\"nom\">X</string></resources>",
                "res/layout/nom.xml" to "<merge/>",
            ),
        )
        val engine = engineOf(module)
        val edits = engine.renameRessource("demo/Main.java", source, source.indexOf("nom"), "titre")
        apply(module, edits)
        assertTrue(contains(module, "demo/Main.java", "R.string.titre"), "R.string.nom est renommé")
        assertTrue(contains(module, "demo/Main.java", "R.layout.nom;"), "R.layout.nom n'est PAS touché (le type R départage)")
    }

    // ------------------------------------------------------------------ //
    // Collisions
    // ------------------------------------------------------------------ //

    @Test
    fun `all collisions d un rename of ressource are typed`() {
        val source = """
            package demo;
            public class Main {
                int texte() { return R.string.bonjour; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source),
            xml = mapOf(
                "res/values/strings.xml" to "<resources><string name=\"bonjour\">Salut</string><string name=\"titre\">T</string></resources>",
            ),
        )
        val engine = engineOf(module)
        val offset = source.indexOf("bonjour")

        val invalides = engine.conflictsRessource("demo/Main.java", source, offset, "3invalides")
        assertTrue(invalides.any { it.kind == KindConflict.IDENTIFIANT_INVALID }, "un nom de ressource devient un champ Java : identifiant requis")

        val pris = engine.conflictsRessource("demo/Main.java", source, offset, "titre")
        assertTrue(pris.any { it.kind == KindConflict.NAME_PRIS }, "le référentiel est la source de vérité du nom pris")

        val free = engine.conflictsRessource("demo/Main.java", source, offset, "salutations")
        assertTrue(free.isEmpty(), "un nom libre ne collisionne pas")
    }

    @Test
    fun `the service of rename serves the forme negociee multi-files`() {
        val source = """
            package demo;
            public class Main {
                int texte() { return R.string.bonjour; }
            }
        """.trimIndent()
        val module = module(
            java = mapOf("Main.java" to source),
            xml = mapOf(
                "res/values/strings.xml" to "<resources><string name=\"bonjour\">Salut</string></resources>",
            ),
        )
        val engine = engineOf(module)
        val service = ServiceRename(engine)
        val edit = service.rename(
            uri = module.root.resolve("demo/Main.java").toUri().toString(),
            path = "demo/Main.java",
            source = source,
            offset = source.indexOf("bonjour"),
            newName = "salutations",
        )
        val uris = edit.changes?.keys ?: emptyList()
        assertTrue(uris.any { it.endsWith("demo/Main.java") }, "le document courant voyage sous SON URI")
        assertTrue(uris.any { it.endsWith("strings.xml") }, "le XML voyage sous file:// — $uris")
        assertEquals(2, edit.nombreEdits(), "une édition Java + une édition XML (name=)")
    }
}
