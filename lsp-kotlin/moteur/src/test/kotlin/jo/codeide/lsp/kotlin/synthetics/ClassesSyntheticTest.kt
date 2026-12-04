// CodeIDE — tests des groupes synthétiques Android (module :kotlin, étage
// 1 vague 1e). Tests NEUFS jjoblab : AUCUN test source dédié à la zone
// synthetics/ n'existe dans le cahier (la capacité y est éprouvée via les
// fiches 039/040/045/047 des étages 2–3) ; le présent contrat est spécifié
// par le KDoc du module repris (R2 — sources DÉMONTRABLES seules, coupure
// à la fusion, paresseux invalidé au changement de racines, bornes D3).
package jo.codeide.lsp.kotlin.synthetics

import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Tests de [ClassesSynthetiques] — les groupes synthétiques Android : `R`,
 * `BuildConfig`, ViewBinding/DataBinding AVANT TOUT BUILD. Chaque groupe
 * est un FQCN de tête plus ses déclarations ; les sources sont
 * DÉMONTRABLES seules (convention AGP : racine `src/main/java|kotlin`,
 * manifeste avec attribut `package`, répertoire frère `res`) ; le calcul
 * est PARESSEUX et invalidé au SEUL changement de racines ; les familles
 * sont BORNÉES (troncation honnête D3).
 */
class ClassesSyntheticTest {

    /** La racine temporaire (projets factices isolés). */
    @TempDir
    lateinit var directory: Path

    /** Écrit un fichier (parents créés). */
    private fun write(path: Path, contenu: String): Path {
        Files.createDirectories(path.parent)
        Files.writeString(path, contenu)
        return path
    }

    /**
     * Pose un projet Android factice COMPLET sous [base] : manifeste
     * `com.ex.app`, un layout ViewBinding (`activity_main`), un layout
     * DataBinding (`ecran_compte`), un `<merge>` (`item_liste`), des
     * valeurs, un drawable, un mipmap.
     *
     * @return la racine SOURCE (`src/main/java`) à poser au synthétiseur.
     */
    private fun projectComplet(base: Path): Path {
        write(base.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        write(
            base.resolve("src/main/res/layout/activity_main.xml"),
            """
            <ScrollView xmlns:android="http://schemas.android.com/apk/res/android">
                <TextView android:id="@+id/textView"/>
            </ScrollView>
            """.trimIndent(),
        )
        write(
            base.resolve("src/main/res/layout/ecran_compte.xml"),
            """
            <layout xmlns:android="http://schemas.android.com/apk/res/android">
                <data>
                    <variable name="utilisateur" type="com.ex.app.Utilisateur"/>
                </data>
                <LinearLayout>
                    <EditText android:id="@+id/champ"/>
                </LinearLayout>
            </layout>
            """.trimIndent(),
        )
        write(
            base.resolve("src/main/res/layout/item_liste.xml"),
            """<merge xmlns:android="http://schemas.android.com/apk/res/android"><TextView android:id="@+id/titre"/></merge>""",
        )
        write(
            base.resolve("src/main/res/values/strings.xml"),
            """<resources><string name="app_nom">App</string><string name="autre">Autre</string></resources>""",
        )
        write(
            base.resolve("src/main/res/values/colors.xml"),
            """<resources><color name="accent">#FF0000</color></resources>""",
        )
        write(base.resolve("src/main/res/drawable/ic_logo.xml"), "<vector/>")
        write(base.resolve("src/main/res/mipmap/ic_launcher.png"), "")
        return Files.createDirectories(base.resolve("src/main/java"))
    }

    /** Les déclarations d'un groupe, indexées par nom. */
    private fun perName(groupe: ClassesSynthetic.GroupeSynthetic): Map<String, DeclarationProject> =
        groupe.declarations.associateBy { it.name }

    // ------------------------------------------------------------------
    // Catalogue des groupes.
    // ------------------------------------------------------------------

    /** Projet complet : R, BuildConfig, deux bindings — `<merge>` exclu. */
    @Test
    fun groupesOfProjectAndroidComplet() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val fqcns = classes.groupes().map { it.fqcn }.toSet()
        assertEquals(
            setOf(
                "com.ex.app.R",
                "com.ex.app.BuildConfig",
                "com.ex.app.databinding.ActivityMainBinding",
                "com.ex.app.databinding.EcranCompteBinding",
            ),
            fqcns,
        )
    }

    /** Groupe `R` : classe de tête, sous-objets par famille, entrées `Int`. */
    @Test
    fun groupeRFamillesAndMembers() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val groupeR = classes.groupes().first { it.fqcn == "com.ex.app.R" }
        val perName = perName(groupeR)

        val classR = perName.getValue("R")
        assertEquals(KindDeclaration.CLASSE, classR.kind)
        assertEquals("com.ex.app", classR.pkg)
        assertNull(classR.container)
        assertNull(classR.typeResult)

        val familleLayout = perName.getValue("layout")
        assertEquals(KindDeclaration.OBJET, familleLayout.kind)
        assertEquals("com.ex.app.R", familleLayout.container)
        assertEquals("com.ex.app.R.layout", familleLayout.typeResult)

        val entry = perName.getValue("app_nom")
        assertEquals(KindDeclaration.PROPERTY, entry.kind)
        assertEquals("Int", entry.typeResult)
        assertEquals("com.ex.app.R.string", entry.container)
        assertEquals("com.ex.app", entry.pkg)

        // Familles démontrées : values (string, color), layouts, ids,
        // fichiers (drawable, mipmap).
        assertEquals(
            setOf("layout", "string", "color", "id", "drawable", "mipmap"),
            groupeR.declarations.filter { it.kind == KindDeclaration.OBJET }.map { it.name }.toSet(),
        )
        assertEquals("com.ex.app.R.layout", perName.getValue("activity_main").container)
        assertEquals("com.ex.app.R.id", perName.getValue("textView").container)
        assertEquals("com.ex.app.R.drawable", perName.getValue("ic_logo").container)
        assertEquals("com.ex.app.R.mipmap", perName.getValue("ic_launcher").container)
        // Les identifiants des TROIS layouts nourrissent la même famille.
        assertEquals(
            setOf("textView", "champ", "titre"),
            groupeR.declarations.filter { it.container == "com.ex.app.R.id" }.map { it.name }.toSet(),
        )
    }

    /** Groupe `BuildConfig` : la CLASSE seule (les champs appartiennent au build). */
    @Test
    fun groupeBuildConfigClassSole() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val groupe = classes.groupes().first { it.fqcn == "com.ex.app.BuildConfig" }
        assertEquals(1, groupe.declarations.size)
        val classe = groupe.declarations.single()
        assertEquals(KindDeclaration.CLASSE, classe.kind)
        assertEquals("BuildConfig", classe.name)
        assertEquals("com.ex.app", classe.pkg)
        assertNull(classe.container)
    }

    /** ViewBinding : sous-paquet `databinding` (ADR 0219), ids + root + inflate/bind. */
    @Test
    fun bindingViewBindingSubPkgDatabinding() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val groupe = classes.groupes().first { it.fqcn == "com.ex.app.databinding.ActivityMainBinding" }
        val perName = perName(groupe)

        val classe = perName.getValue("ActivityMainBinding")
        assertEquals(KindDeclaration.CLASSE, classe.kind)
        assertEquals("com.ex.app.databinding", classe.pkg)
        assertTrue(classe.aVararg)

        val field = perName.getValue("textView")
        assertEquals(KindDeclaration.PROPERTY, field.kind)
        assertEquals("android.widget.TextView", field.typeResult)
        assertEquals("com.ex.app.databinding.ActivityMainBinding", field.container)
        assertTrue(field.uri.endsWith("activity_main.xml"))

        val rootView = perName.getValue("root")
        assertEquals("android.widget.ScrollView", rootView.typeResult)

        for (method in listOf("inflate", "bind")) {
            val declaration = perName.getValue(method)
            assertEquals(KindDeclaration.FUNCTION, declaration.kind)
            assertEquals("ActivityMainBinding", declaration.typeResult)
            assertEquals("com.ex.app.databinding.ActivityMainBinding", declaration.container)
            assertTrue(declaration.aVararg)
            assertTrue(declaration.parameters.isEmpty())
        }
    }

    /** DataBinding : variables `<data>` comme propriétés, PAS de `root`. */
    @Test
    fun bindingDataBindingVariablesWithoutRoot() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val groupe = classes.groupes().first { it.fqcn == "com.ex.app.databinding.EcranCompteBinding" }
        val perName = perName(groupe)
        val variable = perName.getValue("utilisateur")
        assertEquals(KindDeclaration.PROPERTY, variable.kind)
        assertEquals("com.ex.app.Utilisateur", variable.typeResult)
        assertEquals("android.widget.EditText", perName.getValue("champ").typeResult)
        assertNull(perName["root"])
    }

    // ------------------------------------------------------------------
    // Paresse et invalidation.
    // ------------------------------------------------------------------

    /** No-op chaud aux MÊMES racines ; re-calcul au CHANGEMENT seul. */
    @Test
    fun paresseuxNoOpHotAndInvalidationAuChange() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val before = classes.groupes().map { it.fqcn }.toSet()

        // Mutation disque SANS changement de racines : le cache tient
        // (le partiel servi reste celui du calcul courant).
        write(
            root.parent.resolve("res/layout/autre_ecran.xml"),
            """<FrameLayout/>""",
        )
        classes.definirRoots(listOf(root.toFile()))
        assertEquals(before, classes.groupes().map { it.fqcn }.toSet())

        // Changement de racines (une racine saine de plus) : re-calcul.
        val auxiliaire = Files.createDirectories(directory.resolve("ailleurs"))
        classes.definirRoots(listOf(root.toFile(), auxiliaire.toFile()))
        val after = classes.groupes().map { it.fqcn }
        assertTrue("com.ex.app.databinding.AutreEcranBinding" in after)
        assertEquals(before + "com.ex.app.databinding.AutreEcranBinding", after.toSet())
    }

    // ------------------------------------------------------------------
    // Garde-fous D3.
    // ------------------------------------------------------------------

    /** Une racine hors convention AGP ne produit RIEN (sous-rapport). */
    @Test
    fun rootOutsideConventionNeProduitNothing() {
        val elsewhere = Files.createDirectories(directory.resolve("lib"))
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(elsewhere.toFile()))
        assertEquals(emptyList(), classes.groupes())
    }

    /** Un manifeste sans attribut `package` ne produit RIEN. */
    @Test
    fun manifestWithoutPkgNeProduitNothing() {
        val base = directory.resolve("nu")
        write(base.resolve("src/main/AndroidManifest.xml"), """<manifest/>""")
        write(base.resolve("src/main/res/layout/main.xml"), """<FrameLayout/>""")
        val root = Files.createDirectories(base.resolve("src/main/java"))
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        assertEquals(emptyList(), classes.groupes())
    }

    /** Deux racines de MÊME paquet : la première gagne, la seconde est muette. */
    @Test
    fun pkgsDedupliquesFirstRootGagne() {
        val moduleA = directory.resolve("a")
        val moduleB = directory.resolve("b")
        write(moduleA.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        write(moduleA.resolve("src/main/res/layout/un.xml"), """<FrameLayout/>""")
        write(moduleB.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        write(moduleB.resolve("src/main/res/layout/deux.xml"), """<FrameLayout/>""")
        val rootA = Files.createDirectories(moduleA.resolve("src/main/java"))
        val rootB = Files.createDirectories(moduleB.resolve("src/main/java"))

        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(rootA.toFile(), rootB.toFile()))
        val groupeR = classes.groupes().first { it.fqcn == "com.ex.app.R" }
        val layouts = groupeR.declarations.filter { it.container == "com.ex.app.R.layout" }.map { it.name }
        assertEquals(listOf("un"), layouts)
        assertEquals(1, classes.groupes().count { it.fqcn == "com.ex.app.R" })
    }

    /** Troncation honnête : 301 entrées `string` → 300 propriétés servies. */
    @Test
    fun boundThreeCentEntriesPerFamille() {
        val base = directory.resolve("born")
        write(base.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        val chunks = StringBuilder("<resources>")
        repeat(301) { index -> chunks.append("""<string name="s$index">V</string>""") }
        chunks.append("</resources>")
        write(base.resolve("src/main/res/values/strings.xml"), chunks.toString())
        val root = Files.createDirectories(base.resolve("src/main/java"))

        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val groupeR = classes.groupes().first { it.fqcn == "com.ex.app.R" }
        assertEquals(
            300,
            groupeR.declarations.count { it.container == "com.ex.app.R.string" },
        )
    }

    /** Famille `color` : les noms de FICHIERS `res/color*` priment sur `values*`. */
    @Test
    fun familleColorFilesPrimentOnValues() {
        val base = directory.resolve("c")
        write(base.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        write(
            base.resolve("src/main/res/values/colors.xml"),
            """<resources><color name="accent">#FF0000</color></resources>""",
        )
        write(base.resolve("src/main/res/color/selecteur.xml"), "<selector/>")
        val root = Files.createDirectories(base.resolve("src/main/java"))

        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val groupeR = classes.groupes().first { it.fqcn == "com.ex.app.R" }
        assertEquals(
            listOf("selecteur"),
            groupeR.declarations.filter { it.container == "com.ex.app.R.color" }.map { it.name },
        )
    }

    /** Lectures parallèles : une seule construction, un résultat cohérent. */
    @Test
    fun readsParallelesCoherentes() {
        val root = projectComplet(directory)
        val classes = ClassesSynthetic()
        classes.definirRoots(listOf(root.toFile()))
        val results = Collections.synchronizedList(mutableListOf<List<String>>())
        val fils =
            (1..2).map {
                Thread { results.add(classes.groupes().map { groupe -> groupe.fqcn }) }
                    .also(Thread::start)
            }
        fils.forEach(Thread::join)
        assertEquals(results[0], results[1])
        assertEquals(4, results[0].size)
    }
}
