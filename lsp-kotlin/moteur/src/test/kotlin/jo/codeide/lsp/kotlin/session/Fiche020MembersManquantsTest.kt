package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 020 — MembresManquantsTest : le quick-fix « IMPLÉMENTER LES
 * MEMBRES MANQUANTS » (chantier P1-C, ADR 0229) — 10 comportements du
 * cahier lsp-kotlin/docs/cahier-specifications-kotlin/ : la clôture des supertypes
 * (PROJET via le modèle, CLASSPATH via la vue JVM), la substitution des
 * paramètres de type, l'appariement getters/setters en propriétés et les
 * exclusions du corps — chaque test éprouve AUSSI la borne.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche020MembersManquantsTest {

    /** La racine temporaire. */
    @TempDir
    lateinit var root: Path

    /** Le jar android.jar AOSP du classpath de test (interface binaire). */
    private fun jarAndroid(): java.io.File =
        java.io.File(
            android.util.Log::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée sur les jars donnés (guichet attendu par sondage borné). */
    private fun session(jars: List<java.io.File>): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f020:$i:${jar.name}")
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
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 90) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Le caret dans le nom de la classe déclarée. */
    private fun caret(source: String, name: String): Int = source.indexOf(name)

    @Test
    fun `members-manquants---interface-of-project,-body-vide-remplace`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Depot {
              fun lire(): Int
              val taille: Int
            }

            class Memoire : Depot {}
            """.trimIndent()
        val uri = "file:///mm-vide.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "Memoire"))
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        val quickfix = quickfixes.single()
        // Le corps VIDE est REMPLACÉ par les membres manquants.
        assertTrue(quickfix.text.contains("override fun lire(): Int"), "lire généré : ${quickfix.text}")
        assertTrue(quickfix.text.contains("override val taille: Int"), "taille générée : ${quickfix.text}")
        assertTrue(quickfix.range.start == source.indexOf("{}"), "le corps vide est la plage")
        session.close()
    }

    @Test
    fun `members-manquants---all-implemente,-quickfix-absent-(D3)`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Depot {
              fun lire(): Int
            }

            class Memoire : Depot {
              override fun lire(): Int = 1
            }
            """.trimIndent()
        val uri = "file:///mm-complete.kt"
        session.open(uri, source)
        // Tout est IMPLÉMENTÉ : le correctif est ABSENT (D3 — la borne
        // ne propose jamais un travail nul).
        assertTrue(session.membersManquants(uri, caret(source, "Memoire")).isEmpty(), "rien à implémenter")
        session.close()
    }

    @Test
    fun `members-manquants---implementation-partial,-insertion-after-the-last-member`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Depot {
              fun lire(): Int
              fun ecrire(valeur: Int)
            }

            class Memoire : Depot {
              override fun lire(): Int = 1
            }
            """.trimIndent()
        val uri = "file:///mm-partielle.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "Memoire"))
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        val quickfix = quickfixes.single()
        assertTrue(quickfix.text.contains("override fun ecrire(valeur: Int)"), "ecrire généré : ${quickfix.text}")
        // L'INSERTION se fait APRÈS le DERNIER MEMBRE (plage vide à la
        // fin du membre lire).
        val endLast = source.indexOf("override fun lire(): Int = 1") + "override fun lire(): Int = 1".length
        assertEquals(endLast, quickfix.range.start, "insertion après le dernier membre")
        session.close()
    }

    @Test
    fun `members-manquants---parameters-of-type-substitues-per-the-clause-ecrite`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Depot<T> {
              fun lire(): T
              fun ranger(valeur: T)
            }

            class Textes : Depot<String>
            """.trimIndent()
        val uri = "file:///mm-generique.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "Textes"))
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        // Les paramètres de TYPE sont SUBSTITUÉS par la clause écrite
        // (`T` devient `String`).
        assertTrue(quickfixes.single().text.contains("override fun lire(): String"), "T → String : ${quickfixes.single().text}")
        assertTrue(quickfixes.single().text.contains("override fun ranger(valeur: String)"))
        session.close()
    }

    @Test
    fun `members-manquants---clause-nue-on-type-generique,-member-muet-(D3)`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Depot<T> {
              fun lire(): T
            }

            class Archive : Depot
            """.trimIndent()
        val uri = "file:///mm-clause-nue.kt"
        session.open(uri, source)
        // La clause NUE sur un type GÉNÉRIQUE : la substitution est
        // impossible, le membre reste MUET (D3).
        assertTrue(session.membersManquants(uri, caret(source, "Archive")).isEmpty(), "clause nue : muet")
        session.close()
    }

    @Test
    fun `members-manquants---body-absent,-body-created-en-end-d'en-head`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Service {
              fun servir()
            }

            class Garcon : Service
            """.trimIndent()
        val uri = "file:///mm-sanscorps.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "Garcon"))
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        val quickfix = quickfixes.single()
        // Le corps ABSENT : le CORPS est CRÉÉ en fin d'en-tête (insertion
        // à la fin de la déclaration).
        assertEquals(source.length, quickfix.range.start, "en fin d'en-tête")
        assertTrue(quickfix.text.startsWith(" {\n"), "le corps créé : ${quickfix.text}")
        assertTrue(quickfix.text.contains("override fun servir()"))
        session.close()
    }

    @Test
    fun `members-manquants---object-implementant-l'interface`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Horloge {
              fun maintenant(): Int
            }

            object HorlogeFixe : Horloge {}
            """.trimIndent()
        val uri = "file:///mm-objet.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "HorlogeFixe"))
        // Un OBJET implémentant l'interface reçoit le correctif aussi.
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        assertTrue(quickfixes.single().text.contains("override fun maintenant(): Int"))
        session.close()
    }

    @Test
    fun `members-manquants---target-interface-or-class-isAbstract,-action-absente-(D3)`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            interface Depot {
              fun lire(): Int
            }

            abstract class Base : Depot

            class Autre
            """.trimIndent()
        val uri = "file:///mm-cible.kt"
        session.open(uri, source)
        // La cible INTERFACE (Depot) ou CLASSE ABSTRAITE (Base)
        // ELLE-MÊME : l'action est ABSENTE (le correctif vise
        // l'implémenteur, jamais le contrat).
        assertTrue(session.membersManquants(uri, caret(source, "Depot")).isEmpty(), "interface : absent")
        assertTrue(session.membersManquants(uri, caret(source, "Base")).isEmpty(), "abstraite : absent")
        // Une classe SANS supertype : rien non plus.
        assertTrue(session.membersManquants(uri, caret(source, "Autre")).isEmpty(), "sans supertype : absent")
        session.close()
    }

    @Test
    fun `members-manquants---member-concret-of-supertype,-never-collecte`() {
        val session = session(listOf(jarStdlib()))
        val source =
            """
            open class Base {
              fun concret(): Int = 1
              abstract fun abstrait(): Int
            }

            class Feuille : Base()
            """.trimIndent()
        val uri = "file:///mm-concret.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "Feuille"))
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        // Le membre CONCRET du supertype n'est JAMAIS collecté — seul
        // l'abstrait l'est.
        assertTrue(quickfixes.single().text.contains("override fun abstrait(): Int"), "l'abstrait : ${quickfixes.single().text}")
        assertTrue(!quickfixes.single().text.contains("concret"), "le concret exclu : ${quickfixes.single().text}")
        session.close()
    }

    @Test
    fun `members-manquants---interface-of-classpath,-method-and-properties-appariees`() {
        // L'interface du CLASSPATH par FIXTURE binaire : méthodes ABSTRAITES
        // (ACC_ABSTRACT) dont un couple getter/setter APPARIÉ en propriété
        // VAR et un getter seul en VAL.
        val jar = ToolsJarFixture.Batisseur()
            .classe(
                "exo.service.Capteur", null,
                ToolsJarFixture.methodIsAbstract("lireValeur", "()I"),
                ToolsJarFixture.methodIsAbstract("getUnite", "()Ljava/lang/String;"),
                ToolsJarFixture.methodIsAbstract("setUnite", "(Ljava/lang/String;)V"),
                ToolsJarFixture.methodIsAbstract("getNom", "()Ljava/lang/String;"),
            )
            .write(root, "fixture-interface.jar")
        val session = session(listOf(jar, jarStdlib()))
        val source =
            """
            import exo.service.Capteur

            class CapteurSec : Capteur {}
            """.trimIndent()
        val uri = "file:///mm-classpath.kt"
        session.open(uri, source)
        val quickfixes = session.membersManquants(uri, caret(source, "CapteurSec"))
        assertEquals(1, quickfixes.size, "un correctif : $quickfixes")
        val text = quickfixes.single().text
        assertTrue(text.contains("override fun lireValeur(): Int"), "la méthode générée : $text")
        assertTrue(text.contains("override var unite: String"), "le couple apparié en var : $text")
        assertTrue(text.contains("override val nom: String"), "le getter seul en val : $text")
        session.close()
    }
}
