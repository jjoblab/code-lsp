package jo.codeide.lsp.kotlin.session

import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 032 — ReproductionMembresClasspathTest : REPRODUCTION H5 (mission
 * fiabilisation, étape A.2 — hypothèses « entrées d'enum (`entries`,
 * `values()`), membres statiques de bibliothèques ») — 3 comportements du
 * cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le moteur résout les sélecteurs d'un récepteur CLASSPATH via la vue JVM
 * (champs + méthodes du bytecode de la chaîne). Le jar de fixture calque
 * le contenu RÉEL d'un `.class` d'enum Kotlin 1.9+ : les constantes en
 * champs statiques, le getter STATIQUE `getEntries()` (EnumEntries),
 * `values()`/`valueOf(String)` statiques historiques, `toString` — la
 * superclasse BINAIRE `java.lang.Enum` est un TERMINAL CONNU de la vue
 * (socle commun des récepteurs d'enum, jamais requis dans les entrées).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche032ReproductionMembersClasspathTest {

    /** La racine temporaire du jar de fixture. */
    @TempDir
    lateinit var root: Path

    /**
     * Le jar de fixture de l'enum classpath : `exo.lib.Couleur` — champ
     * statique des constantes, getter STATIQUE `getEntries()` (EnumEntries),
     * `values()`/`valueOf` statiques, `toString` d'instance déclaré.
     */
    private fun jarEnum(): java.io.File =
        ToolsJarFixture.Batisseur()
            .classe(
                "exo.lib.Couleur", "java.lang.Enum",
                ToolsJarFixture.field("ROUGE", "Lexo/lib/Couleur;"),
                ToolsJarFixture.field("VERT", "Lexo/lib/Couleur;"),
                ToolsJarFixture.method("getEntries", "()Lkotlin/EnumEntries;"),
                ToolsJarFixture.method("values", "()[Lexo/lib/Couleur;"),
                ToolsJarFixture.method("valueOf", "(Ljava/lang/String;)Lexo/lib/Couleur;"),
                ToolsJarFixture.method("toString", "()Ljava/lang/String;"),
            )
            .write(root, "fixture-enum.jar")

    /** Session branchée sur le jar de fixture (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val jar = jarEnum()
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f032:enum")),
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 90) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Les messages « non résolue » du document. */
    private fun nonResolved(session: SessionLanguageKotlinDocuments, uri: String): List<String> =
        session.diagnostics(uri)
            .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
            .map { it.message }

    @Test
    fun `enum-classpath---field-static,-values-and-valueOf-are-muets`() {
        val session = session()
        val source =
            """
            import exo.lib.Couleur

            fun demo(c: Couleur) {
              val a = Couleur.ROUGE
              val b = Couleur.values()
              val d = Couleur.valueOf("ROUGE")
            }
            """.trimIndent()
        val uri = "file:///enum-classpath.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("ROUGE") || it.contains("values") || it.contains("valueOf") },
            "champ statique (ROUGE), values() et valueOf(…) muets : $received",
        )
        session.close()
    }

    @Test
    fun `enum-classpath---entries-(getter-static)-is-muet-(miroir-ADR-0222)`() {
        val session = session()
        val source =
            """
            import exo.lib.Couleur

            fun demo(): Int = Couleur.entries.size
            """.trimIndent()
        val uri = "file:///enum-entries.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le getter STATIQUE getEntries() (aucun paramètre) dérive la
        // propriété `entries` (miroir ADR 0222 — Kotlin 1.9+) : le sélecteur
        // résout, plus de faux `kt.unresolved`.
        assertTrue(received.none { it.contains("entries") },
            "entries (propriété du getter STATIQUE getEntries()) muet : $received",
        )
        session.close()
    }

    @Test
    fun `control---un-member-reellement-absent-reste-signale`() {
        val session = session()
        val source =
            """
            import exo.lib.Couleur

            fun demo(): Int = Couleur.absenteDuBytecode
            """.trimIndent()
        val uri = "file:///enum-controle.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le vrai négatif de contrôle : la chaîne se ferme (Couleur →
        // java.lang.Enum TERMINAL CONNU) — l'absence se PROUVE, le harnais
        // ne valide pas un « tout muet ».
        assertEquals(1, received.size, "un membre réellement absent reste signalé : $received")
        assertTrue(received.single().contains("absenteDuBytecode"))
        session.close()
    }
}
