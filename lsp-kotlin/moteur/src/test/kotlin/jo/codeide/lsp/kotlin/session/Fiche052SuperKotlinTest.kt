package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 052 — SuperKotlinTest : le GO-TO « Super » Kotlin (ADR 0210 —
 * `textDocument/superDefinition`, miroir des scénarios
 * `NavigationFacadeTest` du LSP Java) — 10 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le montage éprouve le CHEMIN DE PRODUCTION D6 (moteur nourricier réel
 * + session branchée + guichet attendu) : un projet multi-fichiers sur
 * DISQUE (racines sources du scan, même montage que les types L2) — les
 * documents sont ouverts sous leur URI disque RÉELLE (comme la
 * production : le scan exclut les documents ouverts PAR URI).
 *
 * Le cœur éprouvé : les DEUX chemins du picker Super — (1) MEMBRE au
 * caret (déclaration outrepassante, ou usage RÉSOLU par la cible
 * occurrences — un homonyme AMBIGU n'est jamais présumé, borne O3) → le
 * même-nommé dans chaque supertype TRANSITIF projet (`« run  ·  Base »`) ;
 * (2) sinon le type en contexte (référence de type, à défaut la classe
 * englobante) → ses supertypes DIRECTS (`« Simple  ·  pkg »`). Chaque
 * supertype est prouvé PAR FQCN (les imports de SON fichier) — jamais
 * par homonymie ; un supertype sans source projet est ABSENT.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche052SuperKotlinTest {

    /** La racine temporaire des sources (projet multi-fichiers du scan). */
    @TempDir
    lateinit var directory: Path

    /**
     * Session avec racines sources (scan multi-fichiers actif) — rend la
     * session et les URI DISQUE RÉELLES des fichiers écrits.
     */
    private fun sessionWithRoots(
        vararg files: Pair<String, String>,
    ): Pair<SessionLanguageKotlinDocuments, Map<String, String>> {
        val root = Files.createDirectories(directory.resolve("src"))
        val uris = mutableMapOf<String, String>()
        for ((path, contenu) in files) {
            val file = root.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, contenu)
            uris[path] = file.toUri().toString()
        }
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = emptyList(),
            rootsSources = listOf(root.toAbsolutePath().toString()),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session to uris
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

    /** Décalage du PREMIER caractère de [occurrence] dans [texte]. */
    private fun offsetOf(text: String, occurrence: String, numero: Int = 0): Int {
        var index = -1
        repeat(numero + 1) {
            index = text.indexOf(occurrence, index + 1)
        }
        return index
    }

    // ── Fixtures (miroir NavigationFacadeTest du LSP Java) ──────────

    private val baseKt =
        """
        package demo

        open class Base {
            val compteur: Int = 0

            open fun run() {
            }
        }
        """.trimIndent()

    private val implAKt =
        """
        package demo

        class ImplA : Base() {
            val tag: Int = 1

            override fun run() {
                compteur + 1
            }
        }
        """.trimIndent()

    private val implBKt =
        """
        package demo

        class ImplB : ImplA() {
            override fun run() {
            }
        }
        """.trimIndent()

    private val greeterKt =
        """
        package demo

        interface Greeter {
            fun greet()
        }
        """.trimIndent()

    private val enGreeterKt =
        """
        package demo

        class EnGreeter : Greeter {
            override fun greet() {
            }
        }
        """.trimIndent()

    private val mainKt =
        """
        package demo

        class Main {
            fun use(a: ImplA) {
                a.run()
            }
        }
        """.trimIndent()

    // ── Chemin MEMBRE ────────────────────────────────────────────────

    @Test
    fun `super-on-déclaration-outrepassante---the-same-nommé-of-supertype-direct`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
            )
        val uriImpl = uris.getValue("demo/ImplA.kt")
        session.open(uriImpl, implAKt)
        // Caret sur « run » — la déclaration OUTREPASSANTE dans ImplA.
        val targets = session.superDefinition(uriImpl, offsetOf(implAKt, "run()"))
        assertEquals(1, targets.size, "run() de Base : $targets")
        val target = targets.single()
        assertEquals(uris.getValue("demo/Base.kt"), target.uri)
        assertEquals("run  ·  Base", target.label, "libellé picker (miroir ecj)")
        assertEquals(
            baseKt.indexOf("fun run()") + "fun ".length,
            target.range.start,
            "plage du NOM run dans Base.kt",
        )
        assertEquals(baseKt.indexOf("run()") + "run".length, target.range.end, "fin du nom")
        session.close()
    }

    @Test
    fun `super-on-déclaration-outrepassante---closure-TRANSITIVE-(two-levels)`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
                "demo/ImplB.kt" to implBKt,
            )
        val uriImplB = uris.getValue("demo/ImplB.kt")
        session.open(uriImplB, implBKt)
        // ImplB.run outrepasse ImplA.run qui outrepasse Base.run — la
        // clôture transitive rend les DEUX (miroir allSupertypes ecj).
        val targets = session.superDefinition(uriImplB, offsetOf(implBKt, "run()"))
        assertEquals(2, targets.size, "ImplA puis Base : $targets")
        assertEquals("run  ·  Base", targets[0].label, "tri par libellé")
        assertEquals("run  ·  ImplA", targets[1].label)
        assertEquals(uris.getValue("demo/Base.kt"), targets[0].uri)
        assertEquals(uris.getValue("demo/ImplA.kt"), targets[1].uri)
        session.close()
    }

    @Test
    fun `super-on-déclaration-d'a-IMPLÉMENTATION-d'interface`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Greeter.kt" to greeterKt,
                "demo/EnGreeter.kt" to enGreeterKt,
            )
        val uriEn = uris.getValue("demo/EnGreeter.kt")
        session.open(uriEn, enGreeterKt)
        val targets = session.superDefinition(uriEn, offsetOf(enGreeterKt, "greet()"))
        assertEquals(1, targets.size, "greet() de l'interface : $targets")
        val target = targets.single()
        assertEquals(uris.getValue("demo/Greeter.kt"), target.uri)
        assertEquals("greet  ·  Greeter", target.label)
        session.close()
    }

    @Test
    fun `super-on-usage-AMBIGU-d'un-override---vide-honest-(bound-O3)`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
                "demo/Main.kt" to mainKt,
            )
        val uriMain = uris.getValue("demo/Main.kt")
        session.open(uriMain, mainKt)
        // Caret sur l'INVOCATION a.run() : DEUX homonymes projet
        // (Base.run + ImplA.run) — la cible occurrences refuse
        // l'ambiguïté (miroir du renommage) : le moteur ne présage
        // JAMAIS le membre d'un récepteur de type projet (borne O3 de
        // l'audit — membres hérités non résolus pour récepteurs
        // projet). L'option Super n'apparaît pas : vide, jamais un
        // faux jalon. Le chemin usuel (curseur sur la DÉCLARATION
        // outrepassante) est couvert par les tests ci-dessus.
        val targets = session.superDefinition(uriMain, offsetOf(mainKt, "run()"))
        assertTrue(targets.isEmpty(), "usage ambigu : vide (borne O3), pas un faux jalon : $targets")
        session.close()
    }

    @Test
    fun `super-on-usage-UNIQUE-d'un-member---all-supertypes-of-déclarant`() {
        val usageKt =
            """
            package demo

            class Usage {
                val hote: ImplA = ImplA()

                fun appel(): Int = hote.tag
            }
            """.trimIndent()
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
                "demo/Usage.kt" to usageKt,
            )
        val uriUsage = uris.getValue("demo/Usage.kt")
        session.open(uriUsage, usageKt)
        // `tag` n'existe que dans ImplA (cible UNIQUE → prouvée) : le
        // chemin membre éprouve les supertypes du déclarant ImplA,
        // AUCUN homonyme `tag` n'y vit → retombée TYPE : la classe
        // englobante Usage n'a pas de supertype écrit → vide.
        val targets = session.superDefinition(uriUsage, offsetOf(usageKt, "tag"))
        assertTrue(targets.isEmpty(), "usage unique sans super vivant : $targets")
        session.close()
    }

    @Test
    fun `super-on-propriété-NON-outrepassante---retombée-class-englobante`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
            )
        val uriImpl = uris.getValue("demo/ImplA.kt")
        session.open(uriImpl, implAKt)
        // Caret sur le champ « tag » (aucun homonyme dans Base) — le
        // chemin membre ne trouve rien, la retombée TYPE montre les
        // supertypes DIRECTS de la classe ENGLOBANTE ImplA.
        val targets = session.superDefinition(uriImpl, offsetOf(implAKt, "tag"))
        assertEquals(1, targets.size, "le supertype direct : $targets")
        val target = targets.single()
        assertEquals(uris.getValue("demo/Base.kt"), target.uri)
        assertEquals("Base  ·  demo", target.label, "libellé picker « Simple  ·  pkg »")
        assertEquals(
            baseKt.indexOf("class Base") + "class ".length,
            target.range.start,
            "plage du NOM Base",
        )
        session.close()
    }

    // ── Chemin TYPE ─────────────────────────────────────────────────

    @Test
    fun `super-on-référence-of-type---all-supertypes-of-type-visé`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
                "demo/Main.kt" to mainKt,
            )
        val uriMain = uris.getValue("demo/Main.kt")
        session.open(uriMain, mainKt)
        // Caret sur « ImplA » (référence de type dans la signature) —
        // le type en contexte EST ImplA (miroir contextType ecj), ses
        // supertypes DIRECTS : Base.
        val targets = session.superDefinition(uriMain, offsetOf(mainKt, "ImplA"))
        assertEquals(1, targets.size, "supertype direct de ImplA : $targets")
        assertEquals("Base  ·  demo", targets.single().label)
        assertEquals(uris.getValue("demo/Base.kt"), targets.single().uri)
        session.close()
    }

    @Test
    fun `super-class-root-without-clause---none-target-(guard-D3)`() {
        val (session, uris) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
                "demo/ImplA.kt" to implAKt,
                "demo/Main.kt" to mainKt,
            )
        val uriBase = uris.getValue("demo/Base.kt")
        session.open(uriBase, baseKt)
        // Caret sur le champ « compteur » DANS Base : le chemin membre
        // ne trouve pas d'homonyme (Any est IMPLICITE — jamais écrit),
        // la retombée type ne montre que les supertypes ÉCRITS de
        // Base : aucun → vide honnête.
        val targets = session.superDefinition(uriBase, offsetOf(baseKt, "compteur"))
        assertTrue(targets.isEmpty(), "aucun supertype écrit : $targets")
        session.close()
    }

    @Test
    fun `supertype-classpath-without-source-project---none-target-(guard-D3)`() {
        val androidViewKt =
            """
            package demo

            import android.view.View

            class MaVue : View {
                val tag: Int = 1

                override fun toString(): String = "x"
            }
            """.trimIndent()
        // Vue NULLE (classpath absent) : le supertype écrit ne résout
        // vers AUCUNE déclaration projet — vide, jamais un faux jalon.
        val (session, uris) =
            sessionWithRoots(
                "demo/MaVue.kt" to androidViewKt,
            )
        val uriView = uris.getValue("demo/MaVue.kt")
        session.open(uriView, androidViewKt)
        val targets = session.superDefinition(uriView, offsetOf(androidViewKt, "tag"))
        assertTrue(targets.isEmpty(), "supertype classpath sans source : $targets")
        session.close()
    }

    @Test
    fun `document-unknown-or-fermé---list-vide,-never-d'exception`() {
        val (session, _) =
            sessionWithRoots(
                "demo/Base.kt" to baseKt,
            )
        assertTrue(session.superDefinition("file:///introuvable.kt", 3).isEmpty(), "document inconnu : vide")
        session.close()
        assertTrue(
            session.superDefinition("file:///quelconque.kt", 3).isEmpty(),
            "session fermée : vide",
        )
    }
}
