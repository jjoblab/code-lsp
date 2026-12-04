package jo.codeide.lsp.kotlin.session

import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService

/**
 * Fiche 018 — FicheClasspathTest : le chantier P1-D « documentation du
 * classpath au survol et à la signature » (ADR 0230) — par le SPI (chemin
 * de production D6) : la FICHE STRUCTURELLE du survol d'un type du
 * classpath (genre, héritage direct, interfaces, constantes d'enum, champs
 * publics) prouvée par la LECTURE BRUTE du `.class` (partie survol — 6
 * comportements sur 11 ; la partie SIGNATURE vit dans la vague 6d, mêmes
 * racines : les jars de fixture ci-dessous).

 * Les OCTETS sont des class-files de fixture RÉELS (miroir du montage
 * vague 2c : AUCUNE vue factice — la vue JVM du moteur lit les ENTRÉES du
 * classpath comme celles d'une bibliothèque véritable). Chaque test
 * éprouve AUSSI la borne conservatrice : un binaire à hiérarchie
 * illisible tombe sur le genre et les champs, un champ synthétique ou le
 * marqueur `INSTANCE` d'un objet ne se montrent jamais.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche018FicheClasspathTest {

    /** Le dossier des jars de fixture. */
    @TempDir
    lateinit var directory: Path

    /**
     * Le jar des types de la fiche : TextView (classe + héritage + champs
     * publics filtrés), Robot (interface à DEUX interfaces directes),
     * Couleur (enum trois constantes + $VALUES exclu), Outil (objet par
     * marqueur INSTANCE), Nombre (dix champs — le plafond 8), ArcEnCiel
     * (22 constantes — le plafond 20), SansBinaire (hiérarchie BRISEÉ).
     */
    private fun jarFiche(): java.io.File {
        val batisseur = ToolsJarFixture.Batisseur()
        // Classe publique : un champ public, un PRIVÉ (exclu), un
        // synthétique `$` public (exclu).
        batisseur.classGenree(
            "android.widget.TextView", "android.view.View", 0x0021,
            members = arrayOf(
                ToolsJarFixture.field("texte", "Ljava/lang/CharSequence;"),
                ToolsJarFixture.fieldPrivate("cache", "Ljava/lang/String;"),
                ToolsJarFixture.field("\$observateur", "Ljava/lang/Object;"),
                ToolsJarFixture.method("setText", "(Ljava/lang/CharSequence;)V"),
            ),
        )
        // Interface publique à DEUX interfaces directes.
        batisseur.classGenree(
            "demo.Robot", "java.lang.Object", 0x0201,
            interfacesDirectes = listOf("java.lang.Runnable", "demo.Capable"),
            members = arrayOf(ToolsJarFixture.methodIsAbstract("avance", "()V")),
        )
        // Enum : trois constantes (le super java.lang.Enum est MASQUÉ) + le
        // champ synthétique `$VALUES` (privé ET `$`).
        batisseur.classGenree(
            "demo.Couleur", "java.lang.Enum", 0x4001,
            members = arrayOf(
                ToolsJarFixture.constanteEnum("ROUGE", "Ldemo/Couleur;"),
                ToolsJarFixture.constanteEnum("VERT", "Ldemo/Couleur;"),
                ToolsJarFixture.constanteEnum("BLEU", "Ldemo/Couleur;"),
                ToolsJarFixture.fieldPrivate("\$VALUES", "[Ldemo/Couleur;"),
            ),
        )
        // Objet Kotlin : marqueur INSTANCE (statique final) + un vrai champ
        // public.
        batisseur.classGenree(
            "demo.Outil", "java.lang.Object", 0x0031,
            members = arrayOf(
                ToolsJarFixture.fieldStaticFinal("INSTANCE", "Ldemo/Outil;"),
                ToolsJarFixture.field("version", "Ljava/lang/String;"),
            ),
        )
        // Dix champs publics : le plafond 8 + « … ».
        batisseur.classGenree(
            "demo.Nombre", "java.lang.Object", 0x0021,
            members = ('a'..'j').map { lettre -> ToolsJarFixture.field(lettre.toString(), "I") }.toTypedArray(),
        )
        // 22 constantes : le plafond 20 + « … ».
        batisseur.classGenree(
            "demo.ArcEnCiel", "java.lang.Enum", 0x4001,
            members = (1..22).map { index -> ToolsJarFixture.constanteEnum("C$index", "Ldemo/ArcEnCiel;") }.toTypedArray(),
        )
        // La hiérarchie BRISEÉ : le super pointe sur un Utf8 du pool — le
        // genre et les champs restent prouvés, l'héritage se tait (D3).
        batisseur.classGenree(
            "demo.SansBinaire", "java.lang.Object", 0x0021,
            members = arrayOf(ToolsJarFixture.field("nom", "Ljava/lang/String;")),
        ).briserHierarchy("demo.SansBinaire")
        return batisseur.write(directory, "fiche-classpath.jar")
    }

    /** La session branchée sur le jar de la fiche (index attendu). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarFiche().path, "f018:fiche"),
            ),
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend que l'index de la session soit couvert (polling, miroir fiche 032). */
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 90) {
        val end = System.nanoTime() + seconds * 1_000_000_000
        while (System.nanoTime() < end) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
    }

    // ── Fiche de survol d'un type du classpath ─────────────────────────

    @Test
    fun `hover-type-classpath---class,-inheritance-direct-and-fields-publics`() {
        val s = session()
        try {
            val source =
                "import android.widget.TextView\n" +
                    "fun dessiner(vue: TextView) {}\n"
            val uri = "file:///dessin.kt"
            s.open(uri, source)
            val hover = assertNotNull(s.hover(uri, source.indexOf("TextView)")))
            assertEquals("public class android.widget.TextView extends android.view.View", hover.signature)
            assertEquals("Champs publics : CharSequence texte", hover.documentation)
        } finally {
            s.close()
        }
    }

    @Test
    fun `hover-type-classpath---interface,-section-Interfaces,-never-d-extends`() {
        val s = session()
        try {
            val source =
                "import demo.Robot\n" +
                    "fun piloter(robot: Robot) {}\n"
            val uri = "file:///pilotage.kt"
            s.open(uri, source)
            val hover = assertNotNull(s.hover(uri, source.indexOf("Robot)")))
            assertEquals("public interface demo.Robot", hover.signature)
            assertEquals("Interfaces : java.lang.Runnable, demo.Capable", hover.documentation)
        } finally {
            s.close()
        }
    }

    @Test
    fun `hover-type-classpath---enum,-constantes-servies,-super-Enum-masque`() {
        val s = session()
        try {
            val source =
                "import demo.Couleur\n" +
                    "fun peindre(c: Couleur) {}\n"
            val uri = "file:///peinture.kt"
            s.open(uri, source)
            val hover = assertNotNull(s.hover(uri, source.indexOf("Couleur)")))
            assertEquals("public enum demo.Couleur", hover.signature)
            assertEquals("Constantes : ROUGE, VERT, BLEU", hover.documentation)
        } finally {
            s.close()
        }
    }

    @Test
    fun `hover-type-classpath---object-Kotlin-per-field-INSTANCE,-marker-exclu-some-fields`() {
        val s = session()
        try {
            val source =
                "import demo.Outil\n" +
                    "fun verifier(o: Outil) {}\n"
            val uri = "file:///outils.kt"
            s.open(uri, source)
            val hover = assertNotNull(s.hover(uri, source.indexOf("Outil)")))
            assertEquals("public object demo.Outil", hover.signature)
            assertEquals("Champs publics : String version", hover.documentation)
        } finally {
            s.close()
        }
    }

    @Test
    fun `hover-type-classpath---plafonds-d-display,-fields-8-and-constantes-20`() {
        val s = session()
        try {
            val source =
                "import demo.Nombre\n" +
                    "import demo.ArcEnCiel\n" +
                    "fun mesurer(n: Nombre, a: ArcEnCiel) {}\n"
            val uri = "file:///mesures.kt"
            s.open(uri, source)
            val hoverNombre = assertNotNull(s.hover(uri, source.indexOf("Nombre,")))
            assertEquals("public class demo.Nombre", hoverNombre.signature)
            assertEquals(
                "Champs publics : Int a, Int b, Int c, Int d, Int e, Int f, Int g, Int h, …",
                hoverNombre.documentation,
            )
            val hoverArc = assertNotNull(s.hover(uri, source.indexOf("ArcEnCiel)")))
            assertEquals("public enum demo.ArcEnCiel", hoverArc.signature)
            val attendu =
                "Constantes : " + (1..20).joinToString(", ") { index -> "C$index" } + ", …"
            assertEquals(attendu, hoverArc.documentation)
        } finally {
            s.close()
        }
    }

    @Test
    fun `hover-type-classpath---binary-illisible,-kind-and-fields-without-inheritance-ni-interfaces`() {
        val s = session()
        try {
            val source =
                "import demo.SansBinaire\n" +
                    "fun charger(s: SansBinaire) {}\n"
            val uri = "file:///chargement.kt"
            s.open(uri, source)
            val hover = assertNotNull(s.hover(uri, source.indexOf("SansBinaire)")))
            // Hiérarchie brisée dans le binaire : le genre (drapeaux de la
            // classe) et les champs restent prouvés, l'héritage et les
            // interfaces se taisent (D3 — jamais une ligne inventée).
            assertEquals("public class demo.SansBinaire", hover.signature)
            assertEquals("Champs publics : String nom", hover.documentation)
        } finally {
            s.close()
        }
    }

    // ── KDoc des candidates de l'aide à la signature ──────────────────

    @Test
    fun `signature---KDoc-of-document-current-accompagne-the-candidate`() {
        val s = session()
        try {
            val source =
                "/**\n" +
                    " * Additionne deux entiers.\n" +
                    " * @param a le premier terme\n" +
                    " */\n" +
                    "fun ajouter(a: Int, b: Int): Int = a + b\n" +
                    "fun usage(): Int = ajouter(1, 2)\n"
            val uri = "file:///calcul.kt"
            s.open(uri, source)
            val aide = assertNotNull(s.signature(uri, source.indexOf("ajouter(1") + "ajouter(".length))
            assertEquals("ajouter(a: Int, b: Int): Int", aide.signatures[aide.signatureActive].label)
            assertEquals(
                "Additionne deux entiers.\n@param a — le premier terme",
                aide.signatures[aide.signatureActive].documentation,
            )
        } finally {
            s.close()
        }
    }

    @Test
    fun `signature---KDoc-cross-file-per-the-port,-file-tiers-closed`() {
        val bibli =
            "package outils\n" +
                "/**\n" +
                " * Triple la valeur.\n" +
                " */\n" +
                "fun triple(x: Int): Int = x * 3\n"
        val caller =
            "package outils\n" +
                "fun essai(): Int = triple(2)\n"
        val root = directory.resolve("src-f018-ferme").toFile().apply { mkdirs() }
        java.io.File(root, "Biblio.kt").writeText(bibli)
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarFiche().path, "f018:ferme"),
            ),
            rootsSources = listOf(root.path),
        )
        engine.definirClasspath(classpath)
        val s = engine.createSession() as SessionLanguageKotlinDocuments
        try {
            s.definirClasspath(classpath)
            s.refreshSources()
            val uri = "fixture://Essai.kt"
            s.open(uri, caller)
            val aide = assertNotNull(s.signature(uri, caller.indexOf("triple(") + "triple(".length))
            assertEquals("triple(x: Int): Int", aide.signatures[aide.signatureActive].label)
            assertEquals("Triple la valeur.", aide.signatures[aide.signatureActive].documentation)
        } finally {
            s.close()
        }
    }

    @Test
    fun `signature---KDoc-cross-file,-file-tiers-opened,-tree-vif-and-non-disk-expired`() {
        val bibliDisk =
            "package outils\n" +
                "/**\n" +
                " * Triple la valeur (version disque).\n" +
                " */\n" +
                "fun triple(x: Int): Int = x * 3\n"
        val bibliVive =
            "package outils\n" +
                "/**\n" +
                " * Triple la valeur (version vivante).\n" +
                " */\n" +
                "fun triple(x: Int): Int = x * 3\n"
        val caller =
            "package outils\n" +
                "fun essai(): Int = triple(2)\n"
        val root = directory.resolve("src-f018-ouvert").toFile().apply { mkdirs() }
        java.io.File(root, "Biblio.kt").writeText(bibliDisk)
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarFiche().path, "f018:ouvert"),
            ),
            rootsSources = listOf(root.path),
        )
        engine.definirClasspath(classpath)
        val s = engine.createSession() as SessionLanguageKotlinDocuments
        try {
            s.definirClasspath(classpath)
            s.refreshSources()
            val uriBibli = java.io.File(root, "Biblio.kt").toURI().toString()
            s.open(uriBibli, bibliVive)
            val uri = "fixture://Essai.kt"
            s.open(uri, caller)
            val aide = assertNotNull(s.signature(uri, caller.indexOf("triple(") + "triple(".length))
            val documentation = aide.signatures[aide.signatureActive].documentation
            assertTrue(
                documentation?.contains("version vivante") == true,
                "la KDoc vient de l'arbre VIF du document tiers ouvert — obtenu : $documentation",
            )
        } finally {
            s.close()
        }
    }

    @Test
    fun `signature---candidate-of-classpath-without-documentation,-the-bytecode-is-muet`() {
        val s = session()
        try {
            val source =
                "import android.widget.TextView\n" +
                    "fun regler(vue: TextView) {\n" +
                    "  vue.setText(\"x\")\n" +
                    "}\n"
            val uri = "file:///reglage.kt"
            s.open(uri, source)
            val aide = assertNotNull(s.signature(uri, source.indexOf("setText(") + "setText(".length))
            assertEquals("setText(CharSequence): Unit", aide.signatures[aide.signatureActive].label)
            assertEquals(
                null,
                aide.signatures[aide.signatureActive].documentation,
                "la candidate JVM ne porte AUCUNE documentation (bytecode sans doc, D3)",
            )
        } finally {
            s.close()
        }
    }

    @Test
    fun `signature---member-vif-of-the-class-englobante,-KDoc-vive`() {
        val s = session()
        try {
            val source =
                "class Machine {\n" +
                    "  /**\n" +
                    "   * Redémarre la machine.\n" +
                    "   */\n" +
                    "  fun redemarrer(force: Boolean) {}\n" +
                    "  fun essai() {\n" +
                    "    redemarrer(true)\n" +
                    "  }\n" +
                    "}\n"
            val uri = "file:///machine.kt"
            s.open(uri, source)
            val aide = assertNotNull(s.signature(uri, source.indexOf("redemarrer(true)") + "redemarrer(".length))
            assertEquals("redemarrer(force: Boolean)", aide.signatures[aide.signatureActive].label)
            assertEquals("Redémarre la machine.", aide.signatures[aide.signatureActive].documentation)
        } finally {
            s.close()
        }
    }
}
