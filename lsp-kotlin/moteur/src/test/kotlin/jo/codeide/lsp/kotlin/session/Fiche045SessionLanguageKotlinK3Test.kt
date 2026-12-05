package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 045 — SessionLangageKotlinK3Test : le contrat de session K3
 * (LSP_KOTLIN.md §5, K3 « symboles + completion + survol + definition »)
 * — 21 comportements du cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le montage éprouve le CHEMIN DE PRODUCTION D6 (moteur nourricier par le
 * SPI + session branchée + guichet attendu par sondage borné) : le jar
 * kotlin-stdlib RÉEL et le jar android AOSP RÉEL du classpath de test
 * servent d'entrées d'appelables et de types (extensions véritables,
 * chaîne TextView→View véritable) ; des racines sources temporaires
 * portent les definitions inter-fichiers.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche045SessionLanguageKotlinK3Test {

    /** La racine temporaire des sources externes (definitions inter-fichiers). */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Le jar android.jar AOSP du classpath de test. */
    private fun jarAndroid(): java.io.File =
        java.io.File(
            android.util.Log::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée sur les jars et racines donnés (guichet attendu). */
    private fun session(
        jars: List<java.io.File> = listOf(jarStdlib()),
        roots: List<Path> = emptyList(),
    ): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f045:$i:${jar.name}")
            },
            rootsSources = roots.map { it.toAbsolutePath().toString() },
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 120) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    // ── Complétion de noms ─────────────────────────────────────────────

    @Test
    fun `completion-name---locales,-members,-words-keys-per-préfixe`() {
        val session = session()
        val source =
            """
            class Vue {
              val titre: String = "a"
              fun demo(nom: String) {
                val compte = 1
                co
              }
            }
            """.trimIndent()
        val uri = "file:///vue.kt"
        session.open(uri, source)
        val point = source.indexOf("co\n") + 2
        val proposals = session.completionArrangee(uri, point)
        assertEquals(KindContextKotlin.NAME, proposals.kind, "le contexte est le régime de nom")
        val perLabel = proposals.proposals.associateBy { it.label }
        // Locale en portée (nature VARIABLE, type écrit en détail).
        assertEquals(NatureProposalKotlin.VARIABLE, perLabel["compte"]?.nature, "la locale en portée")
        // Mot-clé du langage.
        assertNotNull(perLabel["companion"], "le mot-clé companion se propose au préfixe co")
        // Le membre `titre` de l'englobante n'apparaît pas sous « co »
        // (filtré par le préfixe).
        assertTrue(perLabel.keys.none { it == "titre" }, "titre ne porte pas le préfixe co")
        session.close()
    }

    @Test
    fun `completion-name---types-of-classpath-with-auto-import`() {
        val session = session(jars = listOf(jarAndroid(), jarStdlib()))
        val source = "fun main() { val v: TextV }\n"
        val uri = "file:///main.kt"
        session.open(uri, source)
        val point = source.indexOf("TextV") + 5
        val proposals = session.completionArrangee(uri, point)
        val textView = proposals.proposals.firstOrNull { it.label == "TextView" }
        assertNotNull(textView, "TextView (android.jar réel) se propose au préfixe TextV")
        // Le FQCN voyage en DÉTAIL et en IMPORT AUTO-ÉDITABLE (l'hôte
        // arbitre par import).
        assertEquals("android.widget.TextView", textView.detail, "le détail porte le FQCN")
        assertEquals("android.widget.TextView", textView.fqcnImport, "l'import auto-éditable porte le FQCN")
        assertEquals(NatureProposalKotlin.CLASSE, textView.nature, "la nature est classe")
        session.close()
    }

    // ── Complétion membre ──────────────────────────────────────────────

    @Test
    fun `completion-member---field-and-méthode-the-long-of-the-chain-of-supertypes`() {
        val session = session(jars = listOf(jarAndroid(), jarStdlib()))
        val source =
            """
            import android.widget.TextView
            fun demo() {
              val v: TextView = creer()
              v.
            }
            fun creer(): TextView = creer()
            """.trimIndent()
        val uri = "file:///demo.kt"
        session.open(uri, source)
        val point = source.indexOf("v.") + 2
        val proposals = session.completionArrangee(uri, point)
        assertEquals(KindContextKotlin.MEMBER, proposals.kind, "le contexte est le régime membre")
        val perLabel = proposals.proposals.associateBy { it.label }
        // Champ DÉCLARÉ de TextView (propriété dérivée du getter Android
        // réel — `text` de getText(): CharSequence).
        val text = perLabel["text"]
        assertNotNull(text, "text (dérivée du getter réel) se propose")
        assertEquals(NatureProposalKotlin.PROPERTY, text.nature, "la nature est propriété")
        assertEquals("CharSequence", text.detail, "le détail porte le type du getter")
        // Méthode HÉRITÉE de View (chaîne véritable d'android.jar).
        val requestLayout = perLabel["requestLayout"]
        assertNotNull(requestLayout, "requestLayout (héritée de View) se propose")
        assertEquals(NatureProposalKotlin.FUNCTION, requestLayout.nature, "la nature est fonction")
        session.close()
    }

    @Test
    fun `completion-member---extensions-réelles-of-stdlib-on-String`() {
        // stdlib SEULE : java.lang.String n'y vit pas (la vue JVM n'y
        // propose RIEN) — seules les EXTENSIONS DÉCODÉES du stdlib réel
        // s'offrent : la matière de ce comportement.
        val session = session(jars = listOf(jarStdlib()))
        val source = "fun demo() { val s = \"x\"; s. }\n"
        val uri = "file:///chaine.kt"
        session.open(uri, source)
        val point = source.indexOf("s.") + 2
        val proposals = session.completionArrangee(uri, point)
        val trim = proposals.proposals.firstOrNull { it.label == "trim" }
        assertNotNull(trim, "une extension RÉELLE du stdlib (trim) se propose sur String")
        assertEquals(NatureProposalKotlin.FUNCTION, trim.nature, "l'extension est une fonction")
        session.close()
    }

    @Test
    fun `completion-member---récepteur-of-type-project-(déclarations-of-the-class)`() {
        val session = session()
        val source =
            """
            class Modele {
              val nom: String = "a"
              fun afficher() { }
              fun demo() {
                val m = Modele()
                m.
              }
            }
            """.trimIndent()
        val uri = "file:///modele.kt"
        session.open(uri, source)
        val point = source.indexOf("m.") + 2
        val proposals = session.completionArrangee(uri, point)
        val perLabel = proposals.proposals.associateBy { it.label }
        assertEquals(NatureProposalKotlin.PROPERTY, perLabel["nom"]?.nature, "la propriété déclarée")
        assertEquals("String", perLabel["nom"]?.detail, "le type écrit voyage en détail")
        assertEquals(NatureProposalKotlin.FUNCTION, perLabel["afficher"]?.nature, "la méthode déclarée")
        session.close()
    }

    @Test
    fun `completion-member---récepteur-non-résolu,-none-proposal-(D3)`() {
        val session = session()
        val source = "fun demo(x: Inconnu) { x. }\n"
        val uri = "file:///inconnu.kt"
        session.open(uri, source)
        val point = source.indexOf("x.") + 2
        val proposals = session.completionArrangee(uri, point)
        assertTrue(
            proposals.proposals.isEmpty(),
            "un récepteur non résolu ne propose RIEN (D3) : ${proposals.proposals.map { it.label }}",
        )
        session.close()
    }

    @Test
    fun `completion-import---sub-pkgs-of-pkg-tapé`() {
        val session = session(jars = listOf(jarAndroid(), jarStdlib()))
        val source = "import android.wid\n"
        val uri = "file:///imports.kt"
        session.open(uri, source)
        val point = source.indexOf("wid") + 3
        val proposals = session.completionArrangee(uri, point)
        assertEquals(KindContextKotlin.IMPORT, proposals.kind, "le contexte est le régime d'import")
        val perLabel = proposals.proposals.associateBy { it.label }
        val widget = perLabel["widget"]
        assertNotNull(widget, "le sous-paquet widget du paquet tapé android se propose")
        assertEquals(NatureProposalKotlin.PKG, widget.nature, "la nature est paquet")
        assertEquals("android.widget", widget.detail, "le détail porte le FQCN du paquet")
        session.close()
    }

    // ── Survol ─────────────────────────────────────────────────────────

    @Test
    fun `hover---locale-with-type-écrit`() {
        val session = session()
        val source = "fun demo() { val titre: String = \"a\" }\n"
        val uri = "file:///survol.kt"
        session.open(uri, source)
        val hover = session.hover(uri, source.indexOf("titre") + 1)
        assertEquals("val titre: String", hover?.signature)
        session.close()
    }

    @Test
    fun `hover---function-of-file-with-signature-complète`() {
        val session = session()
        val source = "fun creer(nom: String): Int = 1\n"
        val uri = "file:///fonction.kt"
        session.open(uri, source)
        val hover = session.hover(uri, source.indexOf("creer") + 1)
        assertEquals("fun creer(nom: String): Int", hover?.signature)
        session.close()
    }

    @Test
    fun `hover---member-qualifié-hérité-(propriétaire-classpath)`() {
        val session = session(jars = listOf(jarAndroid(), jarStdlib()))
        val source =
            """
            import android.widget.TextView
            fun demo() {
              val v: TextView = creer()
              v.requestLayout()
            }
            fun creer(): TextView = creer()
            """.trimIndent()
        val uri = "file:///herit.kt"
        session.open(uri, source)
        val move = source.indexOf("requestLayout") + 3
        val hover = session.hover(uri, move)
        assertNotNull(hover, "le membre hérité de la chaîne véritable se survole")
        assertTrue(hover.signature.contains("requestLayout"), "la signature du membre")
        assertTrue(
            hover.signature.contains("android.view.View"),
            "le propriétaire déclarant (View, maillon de la chaîne réelle) accompagne : ${hover.signature}",
        )
        session.close()
    }

    @Test
    fun `hover---member-déclaré-on-récepteur-kotlin-String-via-l'alias-JVM-(ADR-0205)`() {
        // La VÉRITÉ JVM modélisée par les ENTRÉES (discipline pilotée par
        // les données, miroir du classpath réel stdlib + android.jar) :
        // AUCUN jar ne porte `kotlin.String` — un jar de FIXTURE porte le
        // maillon BINAIRE java.lang.String (méthode length) que le moteur
        // n'atteint que par l'ALIAS ADR 0205.
        val jarAlias = ToolsJarFixture.Batisseur()
            .classe("java.lang.String", "java.lang.Object", ToolsJarFixture.method("length", "()I"))
            .write(root, "alias-jvm-string.jar")
        val session = session(jars = listOf(jarAlias, jarStdlib()))
        val source =
            """
            fun demo(s: String): Int {
              return s.length
            }
            """.trimIndent()
        val uri = "file:///alias-jvm.kt"
        session.open(uri, source)
        val move = source.indexOf("length") + 2
        val hover = session.hover(uri, move)
        assertNotNull(hover, "le membre de String se survole par l'alias JVM java.lang.String")
        assertTrue(hover.signature.contains("length"), "la signature du membre")
        assertTrue(hover.signature.contains("Int"), "le type de retour Int")
        session.close()
    }

    @Test
    fun `hover-usage-document-current---KDoc-of-the-déclaration-vive-(ADR-0207)`() {
        val session = session()
        val source =
            """
            /**
             * Calcule le total pondéré.
             */
            fun total(x: Int): Int = x * 2

            fun appel(): Int = total(21)
            """.trimIndent()
        val uri = "file:///kdoc-usage.kt"
        session.open(uri, source)
        // Curseur sur l'USAGE de total dans appel() — la KDoc de la
        // déclaration VIVE du même document accompagne la signature.
        val hover = session.hover(uri, source.lastIndexOf("total") + 2)
        assertEquals("fun total(x: Int): Int", hover?.signature)
        assertNotNull(hover?.documentation, "la KDoc accompagne l'usage dans le document courant")
        assertTrue(
            hover?.documentation?.contains("Calcule le total pondéré") == true,
            "la KDoc rendue porte le texte du commentaire",
        )
        session.close()
    }

    @Test
    fun `hover-usage-déclaration-of-SCAN---KDoc-cross-file-fermée-(ADR-0208)`() {
        val bibli =
            """
            package outils

            /**
             * Triple la valeur.
             */
            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        Files.createDirectories(root.resolve("outils"))
        Files.writeString(root.resolve("outils/Biblio.kt"), bibli)
        val caller =
            """
            package outils

            fun essai(): Int = triple(2)
            """.trimIndent()
        val session = session(roots = listOf(root))
        session.open("fixture://Essai.kt", caller)
        session.refreshSources()
        val hover = session.hover("fixture://Essai.kt", caller.indexOf("triple") + 2)
        assertNotNull(hover, "la déclaration du SCAN (fichier fermé) se survole")
        assertTrue(hover.signature.contains("triple"), "la signature de la déclaration scannée")
        assertNotNull(hover.documentation, "la KDoc tierce accompagne l'usage (lecture des racines)")
        assertTrue(
            hover.documentation.contains("Triple la valeur"),
            "la KDoc rendue porte le texte du fichier déclarant",
        )
        session.close()
    }

    @Test
    fun `hover-usage-déclaration-TIERCE-opened---KDoc-of-l'tree-vif,-pas-of-disk-(ADR-0208)`() {
        // Disque : KDoc périmée — le document OUVERT porte la vérité.
        val bibliDisk =
            """
            package outils

            /**
             * Triple la valeur (version disque).
             */
            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val bibliVive =
            """
            package outils

            /**
             * Triple la valeur (version vivante).
             */
            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val caller =
            """
            package outils

            fun essai(): Int = triple(2)
            """.trimIndent()
        Files.createDirectories(root.resolve("outils"))
        val uriBibli = root.resolve("outils/Biblio.kt")
        Files.writeString(uriBibli, bibliDisk)
        val session = session(roots = listOf(root))
        session.open(uriBibli.toUri().toString(), bibliVive)
        session.open("fixture://Essai.kt", caller)
        session.refreshSources()
        val hover = session.hover("fixture://Essai.kt", caller.indexOf("triple") + 2)
        assertNotNull(hover, "la déclaration tierce ouverte se survole")
        assertTrue(
            hover.documentation?.contains("version vivante") == true,
            "la KDoc vient de l'arbre VIF du document tiers (jamais du disque périmé) : ${hover.documentation}",
        )
        session.close()
    }

    @Test
    fun `hover-usage-déclaration-tierce-without-KDoc---signature-sole-(guard-ADR-0208)`() {
        val bibli =
            """
            package outils

            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val caller =
            """
            package outils

            fun essai(): Int = triple(2)
            """.trimIndent()
        Files.createDirectories(root.resolve("outils"))
        Files.writeString(root.resolve("outils/Biblio.kt"), bibli)
        val session = session(roots = listOf(root))
        session.open("fixture://Essai.kt", caller)
        session.refreshSources()
        val hover = session.hover("fixture://Essai.kt", caller.indexOf("triple") + 2)
        assertNotNull(hover, "la déclaration tierce sans KDoc se survole")
        assertTrue(hover.signature.contains("triple"), "la signature seule")
        assertNull(hover.documentation, "sans KDoc tierce, pas de documentation")
        session.close()
    }

    @Test
    fun `hover-usage-déclaration-tierce-ILLISIBLE---signature-sole-(guard-D3-ADR-0208)`() {
        val bibli =
            """
            package outils

            /**
             * Triple la valeur.
             */
            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val caller =
            """
            package outils

            fun essai(): Int = triple(2)
            """.trimIndent()
        Files.createDirectories(root.resolve("outils"))
        val uriBibli = root.resolve("outils/Biblio.kt")
        Files.writeString(uriBibli, bibli)
        val session = session(roots = listOf(root))
        session.open("fixture://Essai.kt", caller)
        session.refreshSources()
        // Premier survol : la KDoc tierce est servie (le fichier existe).
        val before = session.hover("fixture://Essai.kt", caller.indexOf("triple") + 2)
        assertNotNull(before?.documentation, "KDoc tierce servie avant disparition")
        // Le fichier déclarant DISPARAÎT : la re-lecture échoue
        // honnêtement — signature seule, jamais d'exception.
        Files.delete(uriBibli)
        val hover = session.hover("fixture://Essai.kt", caller.indexOf("triple") + 2)
        assertNotNull(hover, "la déclaration survit au snapshot du scan")
        assertNull(hover.documentation, "fichier déclarant illisible : signature seule")
        session.close()
    }

    // ── Définition ─────────────────────────────────────────────────────

    @Test
    fun `definition---locale-of-document-current-(range-of-name)`() {
        val session = session()
        val source = "fun demo() { val titre = 1 }\n"
        val uri = "file:///def.kt"
        session.open(uri, source)
        val definitions = session.definition(uri, source.indexOf("titre") + 1)
        assertEquals(1, definitions.size, "un emplacement : $definitions")
        assertEquals(uri, definitions.single().uri)
        assertEquals(source.indexOf("titre"), definitions.single().range.start)
        assertEquals(source.indexOf("titre") + "titre".length, definitions.single().range.end)
        session.close()
    }

    @Test
    fun `definition---déclaration-d'un-other-file-some-roots-sources`() {
        Files.createDirectories(root.resolve("demo"))
        val fileOther = root.resolve("demo/Autre.kt")
        Files.writeString(fileOther, "package demo\n\nclass Autre { fun biz() { } }\n")
        val session = session(roots = listOf(root))
        val source = "import demo.Autre\n\nfun main() { val a = Autre() }\n"
        val uri = "file:///principal.kt"
        session.open(uri, source)
        session.refreshSources()
        val definitions = session.definition(uri, source.indexOf("Autre()") + 1)
        assertEquals(1, definitions.size, "un emplacement : $definitions")
        assertEquals(fileOther.toUri().toString(), definitions.single().uri)
        val contenu = Files.readString(fileOther)
        // Plage = le NOM déclaré dans l'AUTRE fichier (« class Autre »).
        assertEquals(contenu.indexOf("Autre"), definitions.single().range.start)
        assertEquals(contenu.indexOf("Autre") + "Autre".length, definitions.single().range.end)
        session.close()
    }

    @Test
    fun `definition---target-classpath,-list-vide-(D3-documenté)`() {
        val session = session(jars = listOf(jarAndroid(), jarStdlib()))
        val source =
            """
            import android.widget.TextView
            fun creer(): TextView = creer()
            fun demo() { creer() }
            """.trimIndent()
        val uri = "file:///classpath.kt"
        session.open(uri, source)
        // `creer` est une fonction du PROJET → definition locale ; la
        // cible TYPE (TextView) elle-même rend vide : pas d'URI de
        // bibliothèque (D3 documenté).
        val definitions = session.definition(uri, source.indexOf("creer()") + 1)
        assertEquals(uri, definitions.single().uri)
        val onType = session.definition(uri, source.indexOf("TextView") + 1)
        assertTrue(onType.isEmpty(), "une cible classpath rend une liste vide (D3)")
        session.close()
    }

    // ── Tolérances ─────────────────────────────────────────────────────

    @Test
    fun `document-unknown---requêtes-vides,-never-d'exception`() {
        val session = session()
        assertTrue(session.completion("file:///x.kt", 0).isEmpty())
        assertNull(session.hover("file:///x.kt", 0))
        assertTrue(session.definition("file:///x.kt", 0).isEmpty())
        session.close()
    }

    @Test
    fun `after-close---définirClasspath-and-requêtes-are-some-no-ops`() {
        val session = session()
        session.close()
        session.definirClasspath(ClasspathKotlin(entries = emptyList(), rootsSources = emptyList()))
        assertTrue(session.completion("file:///x.kt", 0).isEmpty())
        assertNull(session.hover("file:///x.kt", 0))
        assertTrue(session.definition("file:///x.kt", 0).isEmpty())
        session.close()
    }
}
