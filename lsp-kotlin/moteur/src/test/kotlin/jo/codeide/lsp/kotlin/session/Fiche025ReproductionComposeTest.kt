package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindSymbolKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 025 — ReproductionComposeTest : REPRODUCTION des faux positifs
 * `kt.unresolved` signalés par le propriétaire sur un projet Android
 * Compose (25/10/2026) — 12 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Classpath : kotlin-stdlib RÉEL (voie 6 d'ADR 0203) — les motifs ne
 * dépendent d'aucune AAR Compose, ils isolent les FORMES.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche025ReproductionComposeTest {

    /** La racine temporaire de la copie du jar. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une copie isolée du jar (le classpath de test reste intact). */
    private fun copieStdlib(): java.io.File {
        val copie = Files.createTempFile(root, "f025-stdlib", ".jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        return copie
    }

    /** Session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copieStdlib().path, "f025:stdlib")),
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
    fun `repro---lambda-final-a-parameter-nomme-(Scaffold-innerPadding)`() {
        val session = session()
        val source =
            """
            class PaddingValues

            fun Scaffold(contenu: (PaddingValues) -> Unit) {}

            fun Ecran() {
              Scaffold { innerPadding ->
                val p: PaddingValues = innerPadding
              }
            }
            """.trimIndent()
        val uri = "file:///compose-scaffold.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("innerPadding") },
            "la lambda finale à paramètre nommé type son paramètre : $received",
        )
        session.close()
    }

    @Test
    fun `repro---lambda-nested-parameters-nommes`() {
        val session = session()
        val source =
            """
            fun Conteneur(contenu: (Int) -> Unit) {}

            fun Ecran() {
              Conteneur { a ->
                Conteneur { b ->
                  val s = a + b
                }
              }
            }
            """.trimIndent()
        val uri = "file:///compose-imbriquee.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("a +") || it.contains("b") },
            "les lambdas imbriquées à paramètres nommés typent leurs paramètres : $received",
        )
        session.close()
    }

    @Test
    fun `repro---call-complet-qualifie-first-segment-(pkg)`() {
        val session = session()
        val source =
            """
            fun demo() {
              kotlin.io.println("x")
            }
            """.trimIndent()
        val uri = "file:///compose-qualifie-paquet.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le PREMIER segment d'un appel complet qualifié est un PAQUET
        // (`kotlin.io`) : il n'est JAMAIS signalé — la feuille seule est
        // faillible comme appelable du package.
        assertTrue(received.none { it.contains("kotlin") || it.contains("io") || it.contains("println") },
            "l'appel complet qualifié par paquet est muet : $received",
        )
        session.close()
    }

    @Test
    fun `repro---annotation-qualifiee`() {
        val session = session()
        val source =
            """
            @kotlin.jvm.JvmName("nomAlternatif")
            fun originale() {}
            """.trimIndent()
        val uri = "file:///compose-annotation.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("JvmName") || it.contains("jvm") },
            "l'annotation qualifiée résout par son chemin de classe : $received",
        )
        session.close()
    }

    @Test
    fun `repro---delegation-by-lazy`() {
        val session = session()
        val source =
            """
            class Ecran {
              val titre: String by lazy { "chargé" }
            }
            """.trimIndent()
        val uri = "file:///compose-by-lazy.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("lazy") },
            "la délégation by lazy résout (facade LazyKt du stdlib) : $received",
        )
        session.close()
    }

    @Test
    fun `repro---import-alias-then-usage`() {
        val session = session()
        val source =
            """
            import kotlin.text.Regex as Motif

            fun demo(): Boolean = Motif("a.b").matches("a.b")
            """.trimIndent()
        val uri = "file:///compose-import-alias.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("Motif") || it.contains("matches") },
            "l'import alias puis l'usage résolvent : $received",
        )
        session.close()
    }

    @Test
    fun `repro---import-joker-then-usage`() {
        val session = session()
        val source =
            """
            import kotlin.text.*

            fun demo(): Boolean = Regex("a").matches("a")
            """.trimIndent()
        val uri = "file:///compose-import-joker.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("Regex") || it.contains("matches") },
            "l'import joker puis l'usage restent muets : $received",
        )
        session.close()
    }

    @Test
    fun `repro---call-of-function-importee-prefixee-per-pkg`() {
        val session = session()
        val source =
            """
            import kotlin.io.println

            fun demo() {
              println("x")
            }
            """.trimIndent()
        val uri = "file:///compose-import-fonction.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("println") },
            "l'appel de la fonction importée (chemin préfixé par paquet) est muet : $received",
        )
        session.close()
    }

    @Test
    fun `sondage---hover-d'un-callable-top-level-of-classpath-(println)`() {
        val session = session()
        val source =
            """
            fun demo() {
              println("x")
            }
            """.trimIndent()
        val uri = "file:///compose-survol-println.kt"
        session.open(uri, source)
        // Le SURVOL d'un appelable top-level du classpath : la signature
        // dépouillée de l'index ; le package déclarant vit en
        // DOCUMENTATION depuis le chantier B (quick-doc parité — la
        // signature reste du code pur, le paquet et les surcharges
        // l'accompagnent).
        val hover = session.hover(uri, source.indexOf("println"))
        assertTrue(
            hover != null && hover.signature.contains("println"),
            "le survol de println rend la signature de l'index : ${hover?.signature}",
        )
        assertTrue(
            hover?.documentation?.contains("kotlin.io") == true,
            "le package déclarant accompagne la signature (chantier B) : ${hover?.documentation}",
        )
        session.close()
    }

    @Test
    fun `sondage---symbols-of-document-d'un-file-Compose-like`() {
        val session = session()
        val source =
            """
            class Ecran(val titre: String) {
              fun rafraichir() {}
            }

            object Routes {
              val accueil = "accueil"
            }

            fun chargerDonnees(): List<String> = emptyList()
            """.trimIndent()
        val uri = "file:///compose-symboles.kt"
        session.open(uri, source)
        val symbols = session.symbols(uri)
        val names = symbols.map { it.name }
        // Le PLAN du fichier : les déclarations nommées avec leurs genres
        // neutres (Ecran CLASSE, rafraichir FONCTION, Routes OBJET,
        // accueil PROPRIETE, chargerDonnees FONCTION).
        assertTrue(
            "Ecran" in names && "rafraichir" in names && "Routes" in names &&
                "accueil" in names && "chargerDonnees" in names,
            "les symboles du document couvrent les déclarations : $names",
        )
        assertEquals(KindSymbolKotlin.CLASSE, symbols.first { it.name == "Ecran" }.kind)
        assertEquals(KindSymbolKotlin.FUNCTION, symbols.first { it.name == "rafraichir" }.kind)
        assertEquals(KindSymbolKotlin.OBJET, symbols.first { it.name == "Routes" }.kind)
        assertEquals(KindSymbolKotlin.PROPERTY, symbols.first { it.name == "accueil" }.kind)
        session.close()
    }

    @Test
    fun `sondage---references-d'a-function-project`() {
        val session = session()
        val source =
            """
            fun saluer(destinataire: String): String = "Bonjour " + destinataire

            fun demo(): String {
              val a = saluer("Léa")
              val b = saluer("Marc")
              return a + b
            }
            """.trimIndent()
        val uri = "file:///compose-references.kt"
        session.open(uri, source)
        // Les RÉFÉRENCES d'une fonction projet : le site de DÉCLARATION
        // puis les deux USAGES, en ordre du document.
        val occurrences = session.occurrences(uri, source.indexOf("saluer"))
        assertEquals(3, occurrences.size, "une déclaration + deux usages : $occurrences")
        val ranges = occurrences.map { it.range.start }
        assertEquals(ranges, ranges.sorted(), "les occurrences sont en ordre du document")
        session.close()
    }

    @Test
    fun `sondage---completion-of-name-in-un-body`() {
        val session = session()
        val source =
            """
            fun chargerDonnees(): List<String> = emptyList()

            fun demo() {
              charg
            }
            """.trimIndent()
        val uri = "file:///compose-completion-nom.kt"
        session.open(uri, source)
        // La COMPLÉTION de nom dans un corps : le préfixe frappé `charg`
        // propose la fonction déclarée `chargerDonnees`.
        val point = source.indexOf("charg") + "charg".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("chargerDonnees" in proposals,
            "la complétion de nom propose les déclarés par préfixe : $proposals",
        )
        session.close()
    }
}
