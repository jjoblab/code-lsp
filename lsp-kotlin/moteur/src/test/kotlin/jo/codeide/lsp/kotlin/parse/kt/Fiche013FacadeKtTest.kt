package jo.codeide.lsp.kotlin.parse.kt

import jo.codeide.lsp.kotlin.parse.ParseurKotlin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fiche 013 — FacadeKtTest : tests de la façade `Kt*` au-dessus du harnais
 * (l'autre moitié du noyau parse de l'étage 1). Le contrat de la fiche :
 * « les accesseurs portent le vocabulaire du compilateur et RESTENT
 * conservateurs (D3) — introuvable = null/vide ».
 *
 * Les fixtures sont calibrées sur le comportement RÉEL de la grammaire
 * vendorée (sondé avant écriture, miroir de la méthode de la fiche 049) :
 * chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche013FacadeKtTest {

    private val parseur = ParseurKotlin()

    @Test
    fun `directive-package---name-qualifie`() {
        val file = parseur.tree("package demo.parse\n\nval x = 1\n")
        assertEquals("demo.parse", file.directivePackage()?.nameQualifie())
    }

    @Test
    fun `file-without-package---name-qualifie-null-(directive-vide-presented)`() {
        val file = parseur.tree("val x = 1\n")
        val directive = file.directivePackage()
        assertNotNull(directive, "la directive vide est présente dans l'arbre (plage nulle)")
        assertNull(directive.nameQualifie(), "sans package écrit, le nom qualifié est null — pas une exception")
    }

    @Test
    fun `imports-simple-alias-and-wildcard`() {
        val source = (
            "import java.util.ArrayList\n" +
                "import kotlin.math.PI as constante\n" +
                "import java.io.*\n"
            )
        val imports = parseur.tree(source).imports()
        assertEquals(3, imports.size, "trois directives d'import en ordre du document")

        assertEquals("java.util.ArrayList", imports[0].nameQualifie())
        assertNull(imports[0].alias(), "un import simple n'a pas d'alias")
        assertFalse(imports[0].isJoker(), "un import simple n'est pas un joker")

        assertEquals("kotlin.math.PI", imports[1].nameQualifie())
        assertEquals("constante", imports[1].alias())
        assertFalse(imports[1].isJoker())

        assertEquals("java.io", imports[2].nameQualifie(), "le joker rend la partie qualifiée écrite")
        assertNull(imports[2].alias())
        assertTrue(imports[2].isJoker(), "le jeton * marque le joker")
    }

    @Test
    fun `alias-without-identifiant-behind-as---null-conservateur`() {
        val file = parseur.tree("import java.util.ArrayList as\n")
        // La directive est aliasée mais tronquée avant l'identifiant : la
        // réponse est null, AUCUNE exception n'est levée (D3).
        assertNull(file.imports().single().alias())
    }

    @Test
    fun `declarations-of-first-level---names-and-kinds`() {
        val source = (
            "class Premiere\n" +
                "interface Ile\n" +
                "object Unique\n" +
                "typealias Alias = Int\n" +
                "fun racine(): Int = 0\n" +
                "val compteur = 1\n"
            )
        val declarations = parseur.tree(source).declarations()
        assertEquals(
            listOf("Premiere", "Ile", "Unique", "Alias", "racine", "compteur"),
            declarations.mapNotNull { it.name() },
            "les noms se lisent en ordre du document",
        )
        assertTrue(declarations[0] is KtClass)
        assertEquals(KtKindClass.CLASSE, (declarations[0] as KtClass).kindClass)
        assertTrue(declarations[1] is KtClass)
        assertEquals(KtKindClass.INTERFACE, (declarations[1] as KtClass).kindClass)
        assertTrue(declarations[2] is KtObject)
        assertTrue(declarations[3] is KtTypealias)
        assertTrue(declarations[4] is KtFunction)
        assertTrue(declarations[5] is KtProperty)
    }

    @Test
    fun `class---members,-interface,-enum`() {
        val source = (
            "class Serviteur {\n" +
                "    val nom: String = \"\"\n" +
                "    fun saluer(): String = nom\n" +
                "}\n" +
                "interface Service {\n" +
                "    fun executer()\n" +
                "}\n" +
                "enum class Etat { ACTIF, VEILLE }\n"
            )
        val declarations = parseur.tree(source).declarations()
        assertEquals(3, declarations.size)

        val classe = declarations[0] as KtClass
        assertEquals(KtKindClass.CLASSE, classe.kindClass)
        assertEquals(listOf("nom", "saluer"), classe.members().mapNotNull { it.name() })
        assertTrue(classe.members()[0] is KtProperty)
        assertTrue(classe.members()[1] is KtFunction)

        val iface = declarations[1] as KtClass
        assertEquals(KtKindClass.INTERFACE, iface.kindClass)
        assertEquals(listOf("executer"), iface.members().mapNotNull { it.name() })

        val enum = declarations[2] as KtClass
        assertEquals(KtKindClass.ENUM, enum.kindClass)
        assertEquals(
            listOf("ACTIF", "VEILLE"),
            enum.members().filterIsInstance<KtEntryEnum>().mapNotNull { it.name() },
            "les entrées d'enum sont des membres",
        )
    }

    @Test
    fun `function---parameters-nommes`() {
        val file = parseur.tree("fun additionne(a: Int, b: Int = 1): Int = a + b\n")
        val function = file.declarations().single() as KtFunction
        assertEquals(listOf("a", "b"), function.parameters().mapNotNull { it.name() })
    }

    @Test
    fun `property-with-object-anonyme---name-of-property-conservateur`() {
        val source = "val pont: Runnable = object : Runnable {\n    override fun run() {}\n}\n"
        val property = parseur.tree(source).declarations().single() as KtProperty
        assertEquals("pont", property.name(), "le nom reste celui de la propriété, pas celui de l'objet anonyme")
    }

    @Test
    fun `declaration-tronquee-without-identifiant---name-null-without-lever`() {
        val file = parseur.tree("class\n")
        val declarations = file.declarations()
        assertEquals(1, declarations.size, "la déclaration tronquée produit quand même un nœud")
        assertNull(declarations[0].name(), "sans identifiant écrit, le nom est null — AUCUNE exception")
    }

    @Test
    fun `navigation-generique---children-per-type`() {
        val source = "class A {\n    fun f() {}\n    fun g() {}\n    val x = 1\n}\n"
        val file = parseur.tree(source)

        val classes = file.children("CLASS")
        assertEquals(1, classes.size)
        assertEquals("CLASS", classes[0].kind)

        val body = classes[0].children("CLASS_BODY")
        assertEquals(1, body.size)

        assertEquals(2, body[0].children("FUN").size, "deux fonctions par navigation générique")
        assertEquals(1, body[0].children("PROPERTY").size, "une propriété par navigation générique")
        assertEquals(0, file.children("FUN").size, "rien de tout cela au premier niveau")
    }

    @Test
    fun `annotations---names-ecrits-and-order-of-document`() {
        val source = "@Alpha\n@kotlin.Beta\nclass Annotee\n"
        val classe = parseur.tree(source).declarations().single() as KtClass
        assertEquals(
            listOf("Alpha", "kotlin.Beta"),
            classe.annotations().mapNotNull { it.name() },
            "les noms sont rendus TELS QU'ÉCRITS, en ordre du document",
        )
    }

    @Test
    fun `annotations---arguments-nommes-with-ranges-of-values`() {
        val source = "@Deprecated(message = \"obsolète\", level = DeprecationLevel.WARNING)\nfun ancien() = 1\n"
        val function = parseur.tree(source).declarations().single() as KtFunction
        val annotation = function.annotations().single()
        assertEquals("Deprecated", annotation.name())

        val arguments = annotation.arguments()
        assertEquals(listOf("message", "level"), arguments.mapNotNull { it.name() }, "arguments nommés en ordre d'écriture")

        // Plages de valeurs : offsets EXACTS de l'expression écrite après « = ».
        val startMessage = source.indexOf("\"obsolète\"")
        val rangeMessage = arguments[0].rangeValue()
        assertNotNull(rangeMessage)
        assertEquals(startMessage, rangeMessage.start)
        assertEquals(startMessage + "\"obsolète\"".length, rangeMessage.end)

        val startLevel = source.indexOf("DeprecationLevel.WARNING")
        val rangeLevel = arguments[1].rangeValue()
        assertNotNull(rangeLevel)
        assertEquals(startLevel, rangeLevel.start)
        assertEquals(startLevel + "DeprecationLevel.WARNING".length, rangeLevel.end)
    }

    @Test
    fun `annotations---function-without-annotations-and-function-with-body`() {
        val source = "fun nue(): Int = 0\n\nfun avecCorps() {\n    val interne = 1\n}\n"
        val functions = parseur.tree(source).declarations().filterIsInstance<KtFunction>()
        assertEquals(2, functions.size)
        assertTrue(functions[0].annotations().isEmpty(), "une fonction sans annotations rend une liste vide")
        assertFalse(functions[0].possedeBodyBloc(), "corps d'expression : pas de bloc")
        assertTrue(functions[1].possedeBodyBloc(), "corps de bloc présent")
    }
}
