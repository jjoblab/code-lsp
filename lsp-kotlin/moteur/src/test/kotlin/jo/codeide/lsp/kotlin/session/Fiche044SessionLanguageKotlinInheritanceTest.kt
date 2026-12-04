package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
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
 * Fiche 044 — SessionLangageKotlinHeritageTest : la voie 2-ter « membres
 * HÉRITÉS » d'ADR 0216 (vague 2c — la CLÔTURE des supertypes, mixte
 * projet/classpath) — 13 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le câblage suit le chemin de production (D6 — miroir du patron fiche
 * 046) : moteur nourricier + session branchée + guichet attendu par sondage
 * borné. Les supertypes BINARIES vivent sur un JAR DE FIXTURE — des
 * class-files minimaux mais RÉELS (champs et méthodes avec descripteurs)
 * posés comme ENTRÉES du classpath : AUCUNE vue factice, la vue JVM du
 * moteur lit ces entrées comme celles d'une bibliothèque véritable
 * (miroir honnête du bug rapporté : supertype binaire, pas source projet).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche044SessionLanguageKotlinInheritanceTest {

    /** La racine temporaire des jars de fixture et des racines sources. */
    @TempDir
    lateinit var root: Path

    /**
     * Le jar de fixture de l'héritage : `android.app.Activity`
     * (setContentView/findViewById/moveTaskToBack + champ protégé mFenetre),
     * `androidx.fragment.app.FragmentFactory` (instantiate), les feuilles
     * Fragment/Bundle/View.
     */
    private fun jarInheritance(): java.io.File =
        ToolsJarFixture.Batisseur()
            .classe(
                "android.app.Activity", "java.lang.Object",
                ToolsJarFixture.field("mFenetre", "Landroid/view/View;"),
                ToolsJarFixture.method("setContentView", "(Landroid/view/View;)V"),
                ToolsJarFixture.method("findViewById", "(I)Landroid/view/View;"),
                ToolsJarFixture.method("moveTaskToBack", "(Z)Z"),
            )
            .classe(
                "androidx.fragment.app.FragmentFactory", "java.lang.Object",
                ToolsJarFixture.method(
                    "instantiate",
                    "(Ljava/lang/ClassLoader;Ljava/lang/String;)Landroidx/fragment/app/Fragment;",
                ),
            )
            .classe("androidx.fragment.app.Fragment", "java.lang.Object")
            .classe("android.os.Bundle", "java.lang.Object")
            .classe("android.view.View", "java.lang.Object")
            .write(root, "fixture-heritage.jar")

    /** Session branchée sur les jars et racines donnés (guichet attendu par sondage borné). */
    private fun session(
        jars: List<java.io.File>,
        roots: List<Path> = emptyList(),
    ): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f044:$i:${jar.name}")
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
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 90) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Les messages « non résolue » du document (code + texte). */
    private fun nonResolved(session: SessionLanguageKotlinDocuments, uri: String): List<String> =
        session.diagnostics(uri)
            .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
            .map { it.message }

    /** Sème un paquet `com.ex.app` dans une racine sources et rend la racine. */
    private fun semerPkg(vararg classes: Pair<String, String>): Path {
        val rootSources = Files.createDirectories(root.resolve("src").resolve("com/ex/app"))
        for ((nameFile, contenu) in classes) {
            Files.writeString(rootSources.resolve(nameFile), contenu)
        }
        return root.resolve("src")
    }

    // ── Héritage DIRECT classpath ──────────────────────────────────────

    @Test
    fun `method-heritee-directe---setContentView-non-signalee`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              fun demo() {
                setContentView(null)
              }
            }
            """.trimIndent()
        val uri = "file:///mon-activite.kt"
        session.open(uri, source)
        val nonResolus = nonResolved(session, uri)
        // AVANT ADR 0216 : « Référence non résolue : setContentView » — la
        // voie 2 (membres DÉCLARÉS) ne voit pas l'héritage ; la clôture 2c
        // traverse la chaîne binaire des entrées.
        assertEquals(0,
            nonResolus.size,
            "le membre hérité doit résoudre : $nonResolus",
        )
        session.close()
    }

    @Test
    fun `method-heritee-transitives---findViewById-and-moveTaskToBack-non-signales`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              fun demo(): Boolean {
                findViewById(1)
                return moveTaskToBack(true)
              }
            }
            """.trimIndent()
        val uri = "file:///transitive.kt"
        session.open(uri, source)
        assertEquals(0, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `field-inherited---mFenetre-non-signale`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              fun lit(): Int = mFenetre
            }
            """.trimIndent()
        val uri = "file:///champ.kt"
        session.open(uri, source)
        assertEquals(0, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `instantiate-inherited---FragmentFactory-non-signale`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import androidx.fragment.app.FragmentFactory

            class MaFabrique : FragmentFactory() {
              fun creer() {
                instantiate(null, "com.ex.Zzz")
              }
            }
            """.trimIndent()
        val uri = "file:///fabrique.kt"
        session.open(uri, source)
        assertEquals(0, nonResolved(session, uri).size)
        session.close()
    }

    // ── Chaîne PROJET → classpath (le port du GO TO Super) ────────────

    private val baseActiviteSource =
        """
        package com.ex.app

        import android.app.Activity

        open class BaseActivite : Activity() {
          fun aCote() = 1
        }
        """.trimIndent() + "\n"

    @Test
    fun `frere-project-between-l-call-and-the-classpath---setContentView-non-signalee`() {
        val rootSources = semerPkg("BaseActivite.kt" to baseActiviteSource)
        val session = session(listOf(jarInheritance()), listOf(rootSources))
        val source =
            """
            package com.ex.app

            class Enfant : BaseActivite() {
              fun go() {
                setContentView(null)
              }
            }
            """.trimIndent()
        val uri = "file:///com/ex/app/Enfant.kt"
        session.open(uri, source)
        // La clôture traverse Enfant → BaseActivite (FRÈRE projet, lu du
        // scan) → Activity (classpath des entrées) → setContentView.
        assertEquals(0, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `member-declare-of-frere-project-inherited---aCote-non-signale`() {
        val rootSources = semerPkg("BaseActivite.kt" to baseActiviteSource)
        val session = session(listOf(jarInheritance()), listOf(rootSources))
        val source =
            """
            package com.ex.app

            class Enfant : BaseActivite() {
              fun go(): Int = aCote()
            }
            """.trimIndent()
        val uri = "file:///com/ex/app/Enfant.kt"
        session.open(uri, source)
        assertEquals(0, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `frere-opened-live---setContentView-non-signalee-(tree-vif)`() {
        // Le disque porte un frère SANS le membre vivant ; le document
        // OUVERT en ajoute un — la clôture doit lire l'ARBRE VIF (jamais le
        // disque périmé) : `vivant()` ne résout QUE par le frère ouvert.
        val rootSources = semerPkg(
            "BaseActivite.kt" to baseActiviteSource.replace("  fun aCote() = 1\n", ""),
        )
        val session = session(listOf(jarInheritance()), listOf(rootSources))
        val uriBase = "file:///com/ex/app/BaseActivite.kt"
        session.open(uriBase, baseActiviteSource)
        val source =
            """
            package com.ex.app

            class Enfant : BaseActivite() {
              fun go() {
                setContentView(null)
                vivant()
              }
            }
            """.trimIndent()
        val uri = "file:///com/ex/app/Enfant.kt"
        session.open(uri, source)
        val nonResolus = nonResolved(session, uri)
        assertTrue(nonResolus.isEmpty(),
            "setContentView ET vivant (membre de l'arbre VIF du frère ouvert) résolvent : $nonResolus",
        )
        session.close()
    }

    // ── Types qualifiés (E4/E4bis) ─────────────────────────────────────

    @Test
    fun `E4---type-qualifie-existing---segments-muets-(android-os-Bundle)`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              override fun onCreate(savedInstanceState: android.os.Bundle?) {
                super.onCreate(savedInstanceState)
                setContentView(null)
              }
            }
            """.trimIndent()
        val uri = "file:///type-qualifie.kt"
        session.open(uri, source)
        // AVANT E4 : TROIS faux « Référence non résolue » — android, os,
        // Bundle — alors que le type COMPLET vit dans les entrées du
        // classpath (le chemin `android.os.Bundle` résout).
        assertEquals(0, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `E4bis---type-qualifie-inexistant---un-sole-segment-faillible`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            fun demo(param: zz.qqq.Inconnu) {
            }
            """.trimIndent()
        val uri = "file:///type-inconnu.kt"
        session.open(uri, source)
        val nonResolus = nonResolved(session, uri)
        // kotlinc signale UN segment faillible, jamais les PAQUETS zz/qqq :
        // seul le DERNIER segment (nom de classe) est émis.
        assertEquals(1,
            nonResolus.size,
            "seul le DERNIER segment (nom de classe) : $nonResolus",
        )
        assertTrue(nonResolus.single().contains("Inconnu"))
        session.close()
    }

    // ── Régressions : le diagnostic reste UN ALTER ego honnête ────────

    @Test
    fun `regression---name-reellement-unknown-reste-signale`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              fun demo() {
                zzInconnuNu()
              }
            }
            """.trimIndent()
        val uri = "file:///regression.kt"
        session.open(uri, source)
        val nonResolus = nonResolved(session, uri)
        assertEquals(1,
            nonResolus.size,
            "un vrai inconnu DOIT rester signalé : $nonResolus",
        )
        assertTrue(nonResolus.single().contains("zzInconnuNu"))
        session.close()
    }

    @Test
    fun `regression---method-absente-of-supertype-reste-signalee`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              fun demo() {
                methodeQuiNexistePas()
              }
            }
            """.trimIndent()
        val uri = "file:///regression-absente.kt"
        session.open(uri, source)
        assertEquals(1, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `regression---without-supertype,-pas-of-voie-heritee-magique`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            class TouteSeule {
              fun demo() {
                setContentView(null)
              }
            }
            """.trimIndent()
        val uri = "file:///sans-supertype.kt"
        session.open(uri, source)
        // Pas de clause de supertype : la voie 2-ter ne peut RIEN prouver —
        // le diagnostic reste (Activity n'est PAS un supertype de TouteSeule).
        assertEquals(1, nonResolved(session, uri).size)
        session.close()
    }

    @Test
    fun `quick-fix-import---member-inherited-ne-offer-none-import`() {
        val session = session(listOf(jarInheritance()))
        val source =
            """
            import android.app.Activity

            class MonActivite : Activity() {
              fun demo() {
                setContentView(null)
              }
            }
            """.trimIndent()
        val uri = "file:///quickfix.kt"
        session.open(uri, source)
        val offset = source.indexOf("setContentView")
        // MÊME prédicat que le diagnostic (ADR 0216) : résolu par
        // héritage ⇒ AUCUN candidat d'import — sinon l'ampoule
        // proposerait un import absurde pour un appel déjà résolu.
        assertEquals(0, session.importsCandidates(uri, offset).size)
        session.close()
    }
}
