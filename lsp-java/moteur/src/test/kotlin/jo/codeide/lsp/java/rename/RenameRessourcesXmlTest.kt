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
 * COMPLÉMENT DE CATALOGUE — RENAME DEPUIS UN DOCUMENT XML (ADR 0032,
 * reste consigné du PV V-D3 / matrice G-028 : « rename DEPUIS un XML =
 * famille suivante ») : la ressource au caret d'un XML (DÉCLARATION
 * `name="…"` des values, RÉFÉRENCE `@type/…`, `@+type/…`, `?type/…`,
 * expression `R.type.…` du data binding) renomme la ressource PARTOUT —
 * code Java (bindings) ET XML du module — le document XML COURANT servi
 * depuis son TAMPON OUVERT (fait foi).
 *
 * Critères :
 *  - l'oracle « 0 occurrence manquée » étendu au départ XML ;
 *  - le TAMPON OUVERT fait foi (le disque peut être périmé) ;
 *  - refus honnêtes (R1) : ressource-fichier, inconnu ;
 *  - collisions typées : identifiant invalide, nom déjà pris ;
 *  - le service `ServiceRenommage` sert prepareRename/rename XML sous
 *    la forme NÉGOCIÉE (changes ou documentChanges versionnée).
 */
class RenameRessourcesXmlTest {

    /** Une racine de module Android minimal : sources + res/. */
    private data class Module(val root: Path)

    private fun module(
        java: Map<String, String>,
        xml: Map<String, String>,
    ): Module {
        val root = Files.createTempDirectory("cat-xml")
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

    // ------------------------------------------------------------------ //
    // La cible au caret d'un XML
    // ------------------------------------------------------------------ //

    @Test
    fun `the reference string in un layout identifie the ressource au caret`() {
        val layout = """
            <LinearLayout>
                <TextView android:text="@string/bonjour"/>
                <TextView android:text="@string/au_revoir"/>
            </LinearLayout>
        """.trimIndent()
        val module = module(
            java = mapOf(
                "Main.java" to """
                    package demo;
                    public class Main {
                        String texte() { return getString(); }
                        String getString() { return null; }
                    }
                """.trimIndent(),
            ),
            xml = mapOf(
                "res/values/strings.xml" to """
                    <resources>
                        <string name="bonjour">Salut</string>
                        <string name="au_revoir">Bye</string>
                    </resources>
                """.trimIndent(),
                "res/layout/activity.xml" to layout,
            ),
        )
        val engine = engineOf(module)
        val pathLayout = module.root.resolve("res/layout/activity.xml").toString()
        val offset = layout.indexOf("bonjour")

        val target = engine.targetRessourceXmlA(pathLayout, layout, offset)
        assertNotNull(target, "@string/bonjour au caret EST une ressource")
        assertEquals("string", target!!.type)
        assertEquals("bonjour", target.name)
        assertNull(target.refusal, "une ressource values référencée depuis un XML est renommable")
        assertEquals("bonjour", layout.substring(target.token.startOffset, target.token.endOffset), "le jeton couvre exactement le segment nom")

        // Une position hors référence n'est PAS une ressource.
        assertNull(engine.targetRessourceXmlA(pathLayout, layout, layout.indexOf("LinearLayout")), "hors référence : null")
        // La référence VOISINE ne vole pas le caret.
        assertEquals("au_revoir", engine.targetRessourceXmlA(pathLayout, layout, layout.indexOf("au_revoir"))!!.name)
    }

    @Test
    fun `the declaration name some values identifie the ressource au caret`() {
        val strings = """
            <resources>
                <string name="bonjour">Salut</string>
            </resources>
        """.trimIndent()
        val module = module(
            java = mapOf(
                "Main.java" to """
                    package demo;
                    public class Main {
                        int texte() { return R.string.bonjour; }
                    }
                """.trimIndent(),
            ),
            xml = mapOf("res/values/strings.xml" to strings),
        )
        val engine = engineOf(module)
        val path = module.root.resolve("res/values/strings.xml").toString()
        val target = engine.targetRessourceXmlA(path, strings, strings.indexOf("bonjour\""))
        assertNotNull(target, "la déclaration name= porte la ressource")
        assertEquals("string", target!!.type)
        assertEquals("bonjour", target.name)
        assertNull(target.refusal)
    }

    // ------------------------------------------------------------------ //
    // La propagation (tampon ouvert fait foi)
    // ------------------------------------------------------------------ //

    @Test
    fun `renommer since un layout propagates code java and xml with the buffer opened en fait of foi`() {
        val layoutDisk = """
            <LinearLayout>
                <TextView android:text="@string/bonjour"/>
            </LinearLayout>
        """.trimIndent()
        // Le TAMPOIN OUVERT diffère du disque : une référence de PLUS vit
        // dans le tampon (le client a édité sans sauvegarder).
        val layoutBuffer = """
            <LinearLayout>
                <TextView android:text="@string/bonjour"/>
                <Button android:text="@string/bonjour"/>
            </LinearLayout>
        """.trimIndent()
        val menu = """
            <menu>
                <item android:title="@string/bonjour"/>
            </menu>
        """.trimIndent()
        val module = module(
            java = mapOf(
                "Main.java" to """
                    package demo;
                    public class Main {
                        String texte() { return String.valueOf(R.string.bonjour); }
                    }
                """.trimIndent(),
            ),
            xml = mapOf(
                "res/values/strings.xml" to """
                    <resources>
                        <string name="bonjour">Salut</string>
                        <string name="au_revoir">Bye</string>
                    </resources>
                """.trimIndent(),
                "res/layout/activity.xml" to layoutDisk,
                "res/menu/principal.xml" to menu,
            ),
        )
        val engine = engineOf(module)
        val pathLayout = module.root.resolve("res/layout/activity.xml").toString()
        val offset = layoutBuffer.indexOf("bonjour")

        val edits = engine.renameRessourceXml(pathLayout, layoutBuffer, offset, "salutations")
        assertTrue(edits.isNotEmpty(), "le renommage propage")

        // Le CODE Java.
        val javaApplied = jo.codeide.lsp.java.tools.applyEdits(
            module.root.resolve("demo").resolve("Main.java").toFile().readText(),
            edits[module.root.resolve("demo").resolve("Main.java").toString()]!!,
        )
        assertTrue(javaApplied.contains("R.string.salutations"), "la référence Java est retouchée")
        assertTrue(!javaApplied.contains("R.string.bonjour"), "aucune trace de l'ancien nom côté Java")

        // La DÉCLARATION values.
        val stringsApplied = jo.codeide.lsp.java.tools.applyEdits(
            module.root.resolve("res/values/strings.xml").toFile().readText(),
            edits[module.root.resolve("res/values/strings.xml").toString()]!!,
        )
        assertTrue(stringsApplied.contains("<string name=\"salutations\">"), "la déclaration est retouchée")

        // Le document COURANT : les occurrences du TAMPON (pas du disque).
        val layoutApplied = jo.codeide.lsp.java.tools.applyEdits(layoutBuffer, edits[pathLayout]!!)
        assertEquals(2, Regex("@string/salutations").findAll(layoutApplied).count(), "les DEUX occurrences du tampon (TextView + Button) sont retouchées")

        // Le menu distant.
        val menuApplied = jo.codeide.lsp.java.tools.applyEdits(
            menu,
            edits[module.root.resolve("res/menu/principal.xml").toString()]!!,
        )
        assertTrue(menuApplied.contains("@string/salutations"))
    }

    @Test
    fun `all refusal honnetes since un xml portent leur pattern`() {
        val layout = """
            <LinearLayout>
                <include layout="@layout/autre"/>
            </LinearLayout>
        """.trimIndent()
        val module = module(
            java = mapOf(
                "Main.java" to """
                    package demo;
                    public class Main {
                        int vue() { return R.layout.autre; }
                    }
                """.trimIndent(),
            ),
            xml = mapOf(
                "res/layout/activity.xml" to layout,
                "res/layout/autre.xml" to "<merge/>",
            ),
        )
        val engine = engineOf(module)
        val path = module.root.resolve("res/layout/activity.xml").toString()
        val target = engine.targetRessourceXmlA(path, layout, layout.indexOf("autre"))
        assertNotNull(target, "la référence @layout/autre est localisée")
        assertEquals("fichier", target!!.refusal, "une ressource-fichier refuse (le nom vit dans le nom du fichier)")

        // Hors dossiers res du module : null.
        val outsideModule = module.root.resolve("demo").resolve("hors.xml").writeText("<x a=\"@string/bonjour\"/>")
        assertNull(engine.targetRessourceXmlA(outsideModule.toString(), "<x a=\"@string/bonjour\"/>", 6), "un XML hors res/ n'est pas servi")

        // Une référence INCONNUE du référentiel refuse.
        val layoutUnknown = "<TextView android:text=\"@string/fantome\"/>"
        val moduleUnknown = module(
            java = mapOf("Main.java" to "package demo;\npublic class Main {}"),
            xml = mapOf("res/layout/activity.xml" to layoutUnknown),
        )
        val engineUnknown = engineOf(moduleUnknown)
        val targetUnknown = engineUnknown.targetRessourceXmlA(
            moduleUnknown.root.resolve("res/layout/activity.xml").toString(),
            layoutUnknown,
            layoutUnknown.indexOf("fantome"),
        )
        assertNotNull(targetUnknown)
        assertEquals("inconnu", targetUnknown!!.refusal, "le référentiel ne connaît pas la ressource")
    }

    @Test
    fun `all collisions since un xml restent typed (repository source of truth)`() {
        val layout = "<TextView android:text=\"@string/bonjour\"/>"
        val module = module(
            java = mapOf("Main.java" to "package demo;\npublic class Main {}"),
            xml = mapOf(
                "res/values/strings.xml" to """
                    <resources>
                        <string name="bonjour">Salut</string>
                        <string name="au_revoir">Bye</string>
                    </resources>
                """.trimIndent(),
                "res/layout/activity.xml" to layout,
            ),
        )
        val engine = engineOf(module)
        val path = module.root.resolve("res/layout/activity.xml").toString()
        val offset = layout.indexOf("bonjour")

        val pris = engine.conflictsRessourceXml(path, layout, offset, "au_revoir")
        assertTrue(pris.any { it.kind == KindConflict.NAME_PRIS }, "le nom déjà pris du même type collisionne")

        val invalid = engine.conflictsRessourceXml(path, layout, offset, "9fantome")
        assertTrue(invalid.any { it.kind == KindConflict.IDENTIFIANT_INVALID }, "un identifiant invalide collisionne")

        assertTrue(engine.conflictsRessourceXml(path, layout, offset, "salutations").isEmpty(), "un nom libre ne collisionne pas")
    }

    // ------------------------------------------------------------------ //
    // Le service (prepareRename / rename — forme négociée)
    // ------------------------------------------------------------------ //

    @Test
    fun `the service serves prepareRename and rename d un document xml sub the forme negociee`() {
        val layout = "<TextView android:text=\"@string/bonjour\"/>"
        val module = module(
            java = mapOf(
                "Main.java" to """
                    package demo;
                    public class Main {
                        int texte() { return R.string.bonjour; }
                    }
                """.trimIndent(),
            ),
            xml = mapOf(
                "res/values/strings.xml" to "<resources><string name=\"bonjour\">Salut</string></resources>",
                "res/layout/activity.xml" to layout,
            ),
        )
        val engine = engineOf(module)
        val pathLayout = module.root.resolve("res/layout/activity.xml").toString()
        val uriLayout = "file://$pathLayout"
        val offset = layout.indexOf("bonjour")

        // Sans annonce documentChanges : la forme héritée `changes`.
        val service = ServiceRename(engine, CapsWorkspaceClient())
        val preparation = service.prepareRenameXml(pathLayout, layout, offset)
        assertNotNull(preparation, "prepareRename sert la ressource XML")
        assertEquals("bonjour", preparation!!.placeholder)
        assertEquals("bonjour", layout.substring(preparation.range.startOffset, preparation.range.endOffset))

        val edit = service.renameXml(uriLayout, pathLayout, layout, offset, "salutations")
        assertNotNull(edit.changes, "sans annonce : la forme héritée changes")
        assertNull(edit.documentChanges, "jamais les deux formes")
        assertTrue(edit.changes!!.keys.any { it.endsWith("Main.java") }, "le code Java est retouché")
        assertTrue(edit.changes!!.keys.any { it.endsWith("values/strings.xml") }, "la déclaration est retouchée")
        assertTrue(edit.changes!!.containsKey(uriLayout), "le document XML courant voyage sous SON URI")

        // Le document FERMÉ sans ressource renommable : erreur typée.
        val onBlanc = service.prepareRenameXml(pathLayout, layout, layout.indexOf("TextView"))
        assertNull(onBlanc, "caret hors ressource : pas de préparation")
        try {
            service.renameXml(uriLayout, pathLayout, layout, layout.indexOf("TextView"), "x")
            throw AssertionError("un caret sans ressource doit REJETER (erreur typée)")
        } catch (e: RenameWithoutTarget) {
            assertNotNull(e.message)
        }
    }
}
