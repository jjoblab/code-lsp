package jo.codeide.lsp.kotlin.session

import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindContextKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 043 — SessionLangageKotlinCompletionContextuelleTest : la
 * complétion CONTEXTUELLE Kotlin (vague 1 du chantier du rapport d'analyse
 * du 28/10/2026 — ADR 0228 ancien, repris en parité par l'ADR 0113) — 14
 * comportements du cahier lsp-kotlin/docs/cahier-specifications-kotlin/ : les trois
 * contextes portés du moteur Java 1.16.0, par le SPI (chemin de production
 * D6) — arguments NOMMÉS d'un appel, CONSTANTES d'enum des branches d'un
 * `when`, ATTRIBUTS d'annotation. Chaque comportement éprouve AUSSI la
 * borne conservatrice (D3) : position de valeur muette, candidat inconnu,
 * repli honnête sur le régime de nom.
 *
 * L'enum et l'annotation du CLASSPATH vivent dans un JAR DE FIXTURE
 * (discipline pilotée par les entrées — la vue JVM lit les class-files
 * réels : superclasse `java.lang.Enum` de l'enum, méthodes ABSTRAITES de
 * l'annotation).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche043SessionLanguageKotlinCompletionContextuelleTest {

    /** La racine temporaire des jars de fixture. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /**
     * Le jar de fixture du CLASSPATH démo : l'ANNOTATION `demo.Anno`
     * (attributs `level`/`nom` abstraits, `helper` concret) et l'ENUM
     * `demo.Couleur` (ROUGE/VERT/BLEU statiques typés par elle-même,
     * `ordre` champ d'instance Int hors jeu).
     */
    private fun jarDemo(): java.io.File =
        ToolsJarFixture.Batisseur()
            .classe(
                "demo.Anno",
                "java.lang.Object",
                ToolsJarFixture.methodIsAbstract("level", "()Ldemo/Level;"),
                ToolsJarFixture.methodIsAbstract("nom", "()Ljava/lang/String;"),
                ToolsJarFixture.method("helper", "()V"),
            )
            .classe(
                "demo.Couleur",
                "java.lang.Enum",
                ToolsJarFixture.fieldStatic("ROUGE", "Ldemo/Couleur;"),
                ToolsJarFixture.fieldStatic("VERT", "Ldemo/Couleur;"),
                ToolsJarFixture.fieldStatic("BLEU", "Ldemo/Couleur;"),
                ToolsJarFixture.field("ordre", "I"),
            )
            .write(root, "demo-contextuel.jar")

    /** Session branchée sur les jars donnés (guichet attendu par sondage borné). */
    private fun session(jars: List<java.io.File>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f043:$i:${jar.name}")
            },
            rootsSources = emptyList(),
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

    // ── Arguments nommés ───────────────────────────────────────────────

    @Test
    fun `arguments-nommes---overload-of-project,-insertion-with-separateur`() {
        val session = session(listOf(jarStdlib()))
        val source = "fun creer(nom: String, age: Int) { }\nfun demo() { creer( }\n"
        val uri = "file:///nommes.kt"
        session.open(uri, source)
        val offset = source.indexOf("creer( ") + "creer(".length
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.ARGUMENTS_NOMMES, response.kind, "le contexte est classifié")
        val perLabel = response.proposals.associateBy { it.label }
        val name = perLabel["nom ="]
        assertEquals(NatureProposalKotlin.PARAMETER, name?.nature, "la nature est paramètre")
        assertEquals("nom = ", name?.textInsertion, "l'insertion porte le séparateur")
        assertEquals("creer(nom: String, age: Int)", name?.detail, "le détail porte la signature écrite")
        assertNotNull(perLabel["age ="], "l'autre paramètre s'offre")
        session.close()
    }

    @Test
    fun `arguments-nommes---argument-deja-fourni-en-forme-nommee-exclu`() {
        val session = session(listOf(jarStdlib()))
        val source = "fun creer(nom: String, age: Int) { }\nfun demo() { creer(nom = \"x\", }\n"
        val uri = "file:///exclus.kt"
        session.open(uri, source)
        val offset = source.indexOf("\"x\", ") + 5
        val labels = session.completion(uri, offset).map { it.label }
        assertTrue("age =" in labels, "`age =` devait être offert")
        assertTrue("nom =" !in labels, "`nom =` déjà fourni ne devait pas revenir")
        session.close()
    }

    @Test
    fun `arguments-nommes---position-of-value-muette-(literal-chain)`() {
        val session = session(listOf(jarStdlib()))
        val source = "fun creer(nom: String) { }\nfun demo() { creer(\" }\n"
        val uri = "file:///valeur.kt"
        session.open(uri, source)
        val offset = source.indexOf("(\" ") + 2
        val response = session.completionArrangee(uri, offset)
        // Une valeur en cours de frappe n'offre AUCUN argument nommé (le
        // régime de nom reprend — mots-clés visibles, préfixe vide).
        assertTrue(
            response.proposals.none { it.textInsertion != null },
            "aucun argument nommé ne s'offre en position de valeur",
        )
        assertTrue(
            response.proposals.any { it.label == "class" },
            "le régime de nom reprend (mots-clés visibles) : ${response.proposals.take(5).map { it.label }}",
        )
        session.close()
    }

    @Test
    fun `arguments-nommes---call-member-qualifie-of-project`() {
        val session = session(listOf(jarStdlib()))
        val source =
            "class Modele {\n  fun copier(titre: String): Modele = this\n}\n" +
                "fun demo() { val m = Modele(); m.copier( }\n"
        val uri = "file:///qualifie.kt"
        session.open(uri, source)
        val offset = source.indexOf("copier( ") + "copier(".length
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.ARGUMENTS_NOMMES, response.kind, "le contexte est classifié")
        assertEquals(
            "titre = ",
            response.proposals.firstOrNull { it.label == "titre =" }?.textInsertion,
            "le paramètre du MEMBRE s'offre avec séparateur",
        )
        session.close()
    }

    @Test
    fun `arguments-nommes---call-unknown,-none-invention-(D3)`() {
        val session = session(listOf(jarStdlib()))
        val source = "fun demo() { inconnu( }\n"
        val uri = "file:///inconnu.kt"
        session.open(uri, source)
        val offset = source.indexOf("inconnu( ") + "inconnu(".length
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.none { it.textInsertion != null },
            "un appel inconnu n'invente AUCUN argument nommé",
        )
        assertTrue(
            response.proposals.any { it.label == "class" },
            "le régime de nom reprend honnêtement",
        )
        session.close()
    }

    @Test
    fun `arguments-nommes---filter-per-prefix-of-name-of-parameter`() {
        val session = session(listOf(jarStdlib()))
        val source = "fun creer(nom: String, age: Int) { }\nfun demo() { creer(ag }\n"
        val uri = "file:///prefixe.kt"
        session.open(uri, source)
        val offset = source.indexOf("ag ") + 2
        val labels = session.completion(uri, offset).map { it.label }
        assertTrue("age =" in labels, "age = passe le préfixe")
        assertTrue("nom =" !in labels, "nom = ne porte pas le préfixe")
        session.close()
    }

    // ── Constantes d'enum (branches d'un when) ─────────────────────────

    @Test
    fun `constantes-enum---when-a-sujet-enum-of-project,-context-exclusif`() {
        val session = session(listOf(jarStdlib()))
        val source =
            "enum class Couleur { ROUGE, VERT, BLEU }\n" +
                "fun demo(c: Couleur) {\n  when (c) {\n  \n}\n}\n"
        val uri = "file:///enum-projet.kt"
        session.open(uri, source)
        // Préfixe vide, juste après l'accolade du when : position de
        // condition — les constantes ET RIEN D'AUTRE.
        val offset = source.indexOf("when (c) {\n") + "when (c) {\n".length
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.CONSTANTES_ENUM, response.kind, "le contexte est classifié")
        val perLabel = response.proposals.associateBy { it.label }
        assertEquals(NatureProposalKotlin.ENUM, perLabel["ROUGE"]?.nature, "la nature est constante d'enum")
        assertEquals("Couleur", perLabel["ROUGE"]?.detail, "le détail porte l'enum porteuse")
        assertNotNull(perLabel["VERT"], "VERT s'offre")
        assertNotNull(perLabel["BLEU"], "BLEU s'offre")
        assertTrue(
            response.proposals.none { it.nature == NatureProposalKotlin.WORD_KEY },
            "le contexte est exclusif — aucun mot-clé ne devait suivre",
        )
        session.close()
    }

    @Test
    fun `constantes-enum---filter-per-prefix-and-sujet-enum-of-classpath`() {
        val session = session(listOf(jarDemo(), jarStdlib()))
        val source = "import demo.Couleur\nfun demo(c: Couleur) {\n  when (c) {\n    V\n}\n}\n"
        val uri = "file:///enum-classpath.kt"
        session.open(uri, source)
        val offset = source.indexOf("V\n}") + 1
        val response = session.completionArrangee(uri, offset)
        val perLabel = response.proposals.associateBy { it.label }
        assertEquals(NatureProposalKotlin.ENUM, perLabel["VERT"]?.nature, "VERT constante d'enum du classpath")
        assertEquals("Couleur", perLabel["VERT"]?.detail, "le détail porte l'enum porteuse")
        assertTrue(
            perLabel.keys.none { it == "ROUGE" },
            "ROUGE ne devait pas passer le préfixe",
        )
        assertTrue(
            perLabel.keys.none { it == "ordre" },
            "ordre (champ d'instance) ne devait pas s'offrir",
        )
        session.close()
    }

    @Test
    fun `constantes-enum---sujet-non-enum,-fallback-honest-on-the-mode-of-name`() {
        val session = session(listOf(jarStdlib()))
        val source = "fun demo(n: Int) {\n  when (n) {\n    r\n}\n}\n"
        val uri = "file:///pas-enum.kt"
        session.open(uri, source)
        val offset = source.indexOf("r\n}") + 1
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.none { it.nature == NatureProposalKotlin.ENUM },
            "un sujet non enum ne propose AUCUNE constante",
        )
        assertTrue(
            response.proposals.any { it.label == "return" },
            "le régime de nom reprend (mots-clés)",
        )
        session.close()
    }

    @Test
    fun `constantes-enum---body-of-branche-muet`() {
        val session = session(listOf(jarStdlib()))
        val source =
            "enum class Couleur { ROUGE }\n" +
                "fun demo(c: Couleur) {\n  when (c) {\n    ROUGE -> 1 + r\n  }\n}\n"
        val uri = "file:///corps.kt"
        session.open(uri, source)
        val offset = source.indexOf("1 + r") + 5
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.none { it.nature == NatureProposalKotlin.ENUM },
            "le corps d'une branche n'est pas une position de condition",
        )
        assertTrue(response.proposals.any { it.label == "return" }, "le régime de nom reprend")
        session.close()
    }

    // ── Attributs d'annotation ─────────────────────────────────────────

    @Test
    fun `attributes-annotation---non-fournis,-insertion-with-separateur`() {
        val session = session(listOf(jarDemo(), jarStdlib()))
        val source = "import demo.Anno\n@Anno(\nclass A\n"
        val uri = "file:///anno.kt"
        session.open(uri, source)
        val offset = source.indexOf("(\nclass") + 1
        val response = session.completionArrangee(uri, offset)
        assertEquals(KindContextKotlin.ATTRIBUTES_ANNOTATION, response.kind, "le contexte est classifié")
        val perLabel = response.proposals.associateBy { it.label }
        val level = perLabel["level ="]
        assertEquals(NatureProposalKotlin.PROPERTY, level?.nature, "la nature est propriété")
        assertEquals("level = ", level?.textInsertion, "l'insertion porte le séparateur")
        assertEquals("demo.Anno", level?.detail, "le détail porte le FQCN de l'annotation")
        assertNotNull(perLabel["nom ="], "l'autre attribut s'offre")
        assertTrue(
            response.proposals.none { it.nature == NatureProposalKotlin.WORD_KEY },
            "le contexte est exclusif — aucun mot-clé ne devait suivre",
        )
        session.close()
    }

    @Test
    fun `attributes-annotation---attribute-deja-fourni-exclu`() {
        val session = session(listOf(jarDemo(), jarStdlib()))
        val source = "import demo.Anno\n@Anno(level = 1, no\nclass A\n"
        val uri = "file:///anno-exclus.kt"
        session.open(uri, source)
        val offset = source.indexOf("no\nclass") + 2
        val labels = session.completion(uri, offset).map { it.label }
        assertTrue(
            "nom =" in labels,
            "`nom =` devait être offert",
        )
        assertTrue(
            "level =" !in labels,
            "`level =` déjà fourni ne devait pas revenir",
        )
        assertTrue(
            "helper =" !in labels,
            "`helper` (méthode concrète) n'est pas un attribut",
        )
        session.close()
    }

    @Test
    fun `attributes-annotation---position-of-value-muette`() {
        val session = session(listOf(jarDemo(), jarStdlib()))
        val source = "import demo.Anno\n@Anno(level = \nclass A\n"
        val uri = "file:///anno-valeur.kt"
        session.open(uri, source)
        val offset = source.indexOf("= \nclass") + 2
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.none { it.textInsertion != null },
            "une valeur en cours de frappe n'offre AUCUN attribut",
        )
        assertTrue(
            response.proposals.any { it.label == "class" },
            "le régime de nom reprend (mots-clés)",
        )
        session.close()
    }

    @Test
    fun `attributes-annotation---annotation-non-resolved,-fallback-honest`() {
        val session = session(listOf(jarStdlib()))
        val source = "@Inconnu(c\nclass A\n"
        val uri = "file:///anno-inconnu.kt"
        session.open(uri, source)
        val offset = source.indexOf("c\nclass") + 1
        val response = session.completionArrangee(uri, offset)
        assertTrue(
            response.proposals.none { it.textInsertion != null },
            "une annotation non résolue n'invente AUCUN attribut",
        )
        assertTrue(
            response.proposals.any { it.label == "class" },
            "le régime de nom reprend (mots-clés)",
        )
        session.close()
    }
}
