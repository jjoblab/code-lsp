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
 * Fiche 033 — ReproductionObjetsClasspathTest : REPRODUCTION des OBJETS DU
 * CLASSPATH (retour utilisateurs 25/10/2026, familles A du programme
 * U1-U4) — 9 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Un objet Kotlin compilé est une classe au champ STATIQUE `INSTANCE` dont
 * les membres sont des membres d'INSTANCE : le jar de fixture calque la
 * structure RÉELLE de Compose (`exo.theme.MaterialTheme` — champ statique
 * INSTANCE + propriétés membres ; `exo.layout.Arrangement` — fonction
 * membre), lu par la vue JVM du moteur comme une bibliothèque véritable.
 * Les coroutines sont RÉELLES (kotlinx-coroutines-core 1.9.0 du classpath
 * de test) : `collect` est une extension suspend sur `Flow`, atteinte par
 * le MAILLON DISTANCIÉ `SharedFlow`/`StateFlow` de la chaîne.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche033ReproductionObjetsClasspathTest {

    /** La racine temporaire des jars. */
    @TempDir
    lateinit var root: Path

    /**
     * Le jar de fixture des objets Compose-like : `MaterialTheme` (champ
     * statique INSTANCE + deux propriétés membres), `Arrangement` (fonction
     * membre `spacedBy`), leurs classes support vides — TOUT se lit par la
     * vue JVM comme un classpath véritable.
     */
    private fun jarObjets(): java.io.File =
        ToolsJarFixture.Batisseur()
            .classe(
                "exo.theme.MaterialTheme", null,
                ToolsJarFixture.fieldStatic("INSTANCE", "Lexo/theme/MaterialTheme;"),
                ToolsJarFixture.field("typography", "Lexo/theme/Typography;"),
                ToolsJarFixture.field("colorant", "Lexo/theme/ColorScheme;"),
            )
            .classe(
                "exo.layout.Arrangement", null,
                ToolsJarFixture.fieldStatic("INSTANCE", "Lexo/layout/Arrangement;"),
                ToolsJarFixture.method("spacedBy", "(I)Lexo/layout/Dp;"),
            )
            .classe("exo.theme.Typography", null)
            .classe("exo.theme.ColorScheme", null)
            .classe("exo.layout.Dp", null)
            .write(root, "fixture-objets-compose.jar")

    /** Le jar kotlinx-coroutines-core du classpath de test (jar physique réel). */
    private fun jarCoroutines(): java.io.File =
        java.io.File(
            kotlinx.coroutines.flow.Flow::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée sur les jars donnés (guichet attendu par sondage borné). */
    private fun session(jars: List<java.io.File>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f033:$i:${jar.name}")
            },
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Une copie isolée d'un jar (le classpath de test reste intact). */
    private fun copieOf(jar: java.io.File, suffix: String): java.io.File {
        val copie = Files.createTempFile(root, "f033-$suffix", ".jar").toFile()
        copie.writeBytes(jar.readBytes())
        return copie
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

    /** Les messages « non résolue » du document. */
    private fun nonResolved(session: SessionLanguageKotlinDocuments, uri: String): List<String> =
        session.diagnostics(uri)
            .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
            .map { it.message }

    @Test
    fun `object-classpath---property-member,-zero-false-positive`() {
        val session = session(listOf(jarObjets()))
        val source =
            """
            import exo.theme.MaterialTheme

            fun demo() {
              val t = MaterialTheme.typography
            }
            """.trimIndent()
        val uri = "file:///objet-classpath-propriete.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("typography") },
            "MaterialTheme.typography (propriété membre de l'objet) muet : $received",
        )
        session.close()
    }

    @Test
    fun `object-classpath---second-member,-zero-false-positive`() {
        val session = session(listOf(jarObjets()))
        val source =
            """
            import exo.theme.MaterialTheme

            fun demo() {
              val c = MaterialTheme.colorant
            }
            """.trimIndent()
        val uri = "file:///objet-classpath-second-membre.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("colorant") },
            "MaterialTheme.colorant (second membre de l'objet) muet : $received",
        )
        session.close()
    }

    @Test
    fun `object-classpath---function-member-appelee,-zero-false-positive`() {
        val session = session(listOf(jarObjets()))
        val source =
            """
            import exo.layout.Arrangement

            fun demo() {
              val e = Arrangement.spacedBy(8)
            }
            """.trimIndent()
        val uri = "file:///objet-classpath-fonction.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.none { it.contains("spacedBy") },
            "Arrangement.spacedBy(8) (fonction membre de l'objet) muet : $received",
        )
        session.close()
    }

    @Test
    fun `object-classpath---member-inexistant,-toujours-signale`() {
        val session = session(listOf(jarObjets()))
        val source =
            """
            import exo.theme.MaterialTheme

            fun demo() {
              val t = MaterialTheme.membreInexistantDuBytecode
            }
            """.trimIndent()
        val uri = "file:///objet-classpath-inexistant.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le vrai négatif de contrôle : la classe objet est close (super
        // Object terminal connu), le champ n'y vit pas — l'absence se PROUVE.
        assertEquals(1, received.size, "un membre inexistant d'un objet reste signalé : $received")
        assertTrue(received.single().contains("membreInexistantDuBytecode"))
        session.close()
    }

    @Test
    fun `object-classpath---hover-of-member`() {
        val session = session(listOf(jarObjets()))
        val source =
            """
            import exo.theme.MaterialTheme

            fun demo() {
              val t = MaterialTheme.typography
            }
            """.trimIndent()
        val uri = "file:///objet-classpath-survol.kt"
        session.open(uri, source)
        // Le SURVOL du membre : la signature dépouillée du descripteur du
        // champ + le PROPRIÉTAIRE déclarant (miroir Android Studio).
        val hover = session.hover(uri, source.indexOf("typography"))
        assertTrue(
            hover != null && hover.signature.contains("typography") &&
                hover.signature.contains("Typography") &&
                hover.signature.contains("MaterialTheme"),
            "le survol de MaterialTheme.typography rend la signature typée : ${hover?.signature}",
        )
        session.close()
    }

    @Test
    fun `coroutines-real---collect-suspend-extension,-zero-false-positive`() {
        val session = session(listOf(copieOf(jarCoroutines(), "coroutines")))
        val source =
            """
            import kotlinx.coroutines.flow.Flow

            fun demo(flux: Flow<Int>) {
              flux.collect { valeur -> valeur + 1 }
            }
            """.trimIndent()
        val uri = "file:///coroutines-collect.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // `collect` est une extension suspend declaree sur Flow : le
        // recepteur EXACT la porte dans l'index — zero faux positif.
        assertTrue(received.none { it.contains("collect") },
            "flux.collect (extension suspend sur Flow) muet : $received",
        )
        session.close()
    }

    @Test
    fun `coroutines-real---collect-on-member-distancie-SharedFlow,-zero-false-positive`() {
        val session = session(listOf(copieOf(jarCoroutines(), "coroutines")))
        val source =
            """
            import kotlinx.coroutines.flow.SharedFlow

            class ModeleEcran {
              val etat: SharedFlow<Int>? = null
            }

            fun demo(m: ModeleEcran) {
              m.etat?.collect { valeur -> valeur + 1 }
            }
            """.trimIndent()
        val uri = "file:///coroutines-collect-distancie.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // `collect` vit sur le MAILLON DISTANCIÉ Flow de la chaîne
        // SharedFlow → Flow : l'extension s'y atteint, zero faux positif.
        assertTrue(received.none { it.contains("collect") },
            "m.etat?.collect (membre distancié SharedFlow) muet : $received",
        )
        session.close()
    }

    @Test
    fun `coroutines-real---collect-on-member-dont-l-import-vit-elsewhere,-zero-false-positive`() {
        val session = session(listOf(copieOf(jarCoroutines(), "coroutines")))
        val source =
            """
            import kotlinx.coroutines.flow.StateFlow

            class Depot {
              val etat: StateFlow<Int>? = null
            }

            fun demo(depot: Depot) {
              depot.etat?.collect { valeur -> valeur + 1 }
            }
            """.trimIndent()
        val uri = "file:///coroutines-collect-import-ailleurs.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le type du membre (StateFlow) est importé d'ailleurs que la
        // déclaration de `collect` : la résolution par le RÉCEPTEUR (chaîne
        // StateFlow → SharedFlow → Flow) n'en dépend PAS — zero faux positif.
        assertTrue(received.none { it.contains("collect") },
            "depot.etat?.collect (import du membre ailleurs) muet : $received",
        )
        session.close()
    }

    @Test
    fun `objectimporte---the-member-inexistant-d-un-object-of-project-is-signale`() {
        val session = session(listOf(jarObjets()))
        val source =
            """
            object Reglages {
              const val cle: String = "x"
            }

            fun demo(): String = Reglages.cle + Reglages.membreInconnuDuProjet
            """.trimIndent()
        val uri = "file:///object-importe.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le vrai négatif de contrôle côté PROJET : l'objet Reglages est
        // close (membres énumérés), le membre inconnu reste SIGNALÉ.
        assertEquals(1, received.size, "le membre inexistant d'un object du projet est signalé : $received")
        assertTrue(received.single().contains("membreInconnuDuProjet"))
        session.close()
    }
}
