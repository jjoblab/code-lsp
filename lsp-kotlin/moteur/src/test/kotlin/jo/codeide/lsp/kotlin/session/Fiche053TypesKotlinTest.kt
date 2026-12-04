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
 * Fiche 053 — TypesKotlinTest : la NAVIGATION DE TYPES Kotlin (L2 —
 * plan 1.3.0, `textDocument/typeDefinition` et
 * `textDocument/implementation`) — 7 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le montage éprouve le CHEMIN DE PRODUCTION D6 (moteur nourricier réel
 * + session branchée + guichet attendu) : un projet multi-fichiers sur
 * DISQUE (racines sources du scan, même montage que les occurrences S2)
 * — les documents des comportements implementations sont ouverts sous
 * leur URI disque RÉELLE (comme la production : le scan exclut les
 * documents ouverts PAR URI).
 *
 * Le cœur éprouvé : la PREUVE PAR FQCN. Une cible est servie seulement
 * si son nom résout par les IMPORTS du fichier du curseur (ou par
 * unicité projet) ; un héritier est listé seulement si le supertype
 * ÉCRIT résout par les imports de SON PROPRE fichier — jamais par
 * homonymie de nom simple. L'incertain rend VIDE (D3).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche053TypesKotlinTest {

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

    // ── typeDefinition : la chaîne de résolution ─────────────────────

    @Test
    fun `typeDefinition-référence-of-type---the-déclaration-of-type-visé`() {
        val text =
            """
            open class Base

            class Derivee : Base()

            fun f(param: Base) {
                val copie = param
            }
            """.trimIndent()
        val session = sessionWithRoots("Types.kt" to text).first
        session.open("fixture://Types.kt", text)
        // Curseur sur la RÉFÉRENCE de type de « param: Base » (3e
        // occurrence du nom) → le NOM déclaré de la classe.
        val edits = session.typeDefinition("fixture://Types.kt", offsetOf(text, "Base", 2))
        assertEquals(1, edits.size)
        val attendu = offsetOf(text, "Base")
        assertEquals("fixture://Types.kt", edits.single().uri)
        assertEquals(attendu, edits.single().range.start)
        assertEquals(attendu + "Base".length, edits.single().range.end)
        session.close()
    }

    @Test
    fun `typeDefinition-symbol-typé---propriété-and-paramètre-of-type-écrit`() {
        val text =
            """
            open class Base

            val prop: Base = Base()

            fun f(param: Base) {
            }
            """.trimIndent()
        val session = sessionWithRoots("Types.kt" to text).first
        session.open("fixture://Types.kt", text)
        val attendu = offsetOf(text, "Base")
        // Curseur sur le NOM de la propriété → le type ÉCRIT.
        assertEquals(
            listOf(attendu),
            session.typeDefinition("fixture://Types.kt", offsetOf(text, "prop"))
                .map { it.range.start },
        )
        // Curseur sur le NOM du paramètre → le type ÉCRIT.
        assertEquals(
            listOf(attendu),
            session.typeDefinition("fixture://Types.kt", offsetOf(text, "param"))
                .map { it.range.start },
        )
        session.close()
    }

    @Test
    fun `typeDefinition-constructor---the-class-construite`() {
        val text =
            """
            open class Base

            val prop: Base = Base()
            """.trimIndent()
        val session = sessionWithRoots("Types.kt" to text).first
        session.open("fixture://Types.kt", text)
        // Curseur sur l'APPEL constructeur (2e occurrence) → la
        // déclaration de la classe construite.
        val edits = session.typeDefinition("fixture://Types.kt", offsetOf(text, "Base", 1))
        assertEquals(listOf(offsetOf(text, "Base")), edits.map { it.range.start })
        session.close()
    }

    @Test
    fun `typeDefinition-incertain---vide,-never-deviné`() {
        val text =
            """
            open class Base

            val s: String = "x"
            val n = 42
            """.trimIndent()
        val session = sessionWithRoots("Types.kt" to text).first
        session.open("fixture://Types.kt", text)
        // Type du classpath SANS source projet : pas servi.
        assertTrue(session.typeDefinition("fixture://Types.kt", offsetOf(text, "s")).isEmpty())
        // Littéral sans type écrit : rien à prouver.
        assertTrue(session.typeDefinition("fixture://Types.kt", offsetOf(text, "42")).isEmpty())
        // Document inconnu : vide, jamais d'exception.
        assertTrue(session.typeDefinition("fixture://inconnu.kt", 0).isEmpty())
        session.close()
    }

    // ── implementations : la preuve par FQCN ─────────────────────────

    @Test
    fun `implementations---héritiers-prouvés,-document-current-en-tête,-fermés-of-scan-ensuite`() {
        val base =
            """
            package o

            open class Base
            """.trimIndent()
        val heritiers =
            """
            package o

            import o.Base

            class HeriteeA : Base()
            class HeriteeB : Base()
            class Etrangere
            """.trimIndent()
        val closed =
            """
            package o

            import o.Base

            class HeritierFerme : Base()
            """.trimIndent()
        val session = sessionWithRoots(
            "o/Base.kt" to base,
            "o/Heritiers.kt" to heritiers,
            "o/HeritierFerme.kt" to closed,
        )
        val current = session.second.getValue("o/Heritiers.kt")
        session.first.open(current, heritiers)
        // Curseur sur le supertype ÉCRIT de HeriteeA.
        val impls = session.first.implementations(current, offsetOf(heritiers, "Base()"))
        // Les DEUX héritiers du document courant (ordre du fichier)
        // puis le héritier FERMÉ du scan ; l'étrangère sans supertype
        // n'est jamais listée.
        assertEquals(3, impls.size)
        assertEquals(
            listOf(
                offsetOf(heritiers, "HeriteeA"),
                offsetOf(heritiers, "HeriteeB"),
            ),
            impls.take(2).map { it.range.start },
        )
        assertTrue(impls.take(2).all { it.uri == current })
        assertTrue(impls.drop(2).all { it.uri.endsWith("HeritierFerme.kt") })
        session.first.close()
    }

    @Test
    fun `implementations-homonymie---the-supertype-résout-per-all-imports-of-file,-pas-per-name-simple`() {
        val baseO =
            """
            package o

            open class Base
            """.trimIndent()
        val baseZ =
            """
            package z

            open class Base
            """.trimIndent()
        val heritierO =
            """
            package o

            import o.Base

            class HeritierO : Base()
            """.trimIndent()
        val heritierZ =
            """
            package z

            class HeritierZ : Base()
            """.trimIndent()
        val session = sessionWithRoots(
            "o/Base.kt" to baseO,
            "z/Base.kt" to baseZ,
            "o/HeritierO.kt" to heritierO,
            "z/HeritierZ.kt" to heritierZ,
        )
        val current = session.second.getValue("o/HeritierO.kt")
        session.first.open(current, heritierO)
        // Curseur sur le supertype de HeritierO : la cible est o.Base
        // (preuve par l'import du fichier du curseur) ; HeritierZ, dont
        // le « Base » résout vers z.Base (son paquet courant), n'est PAS
        // un héritier de la cible — jamais d'homonymie acceptée.
        val impls = session.first.implementations(current, offsetOf(heritierO, "Base()"))
        assertEquals(1, impls.size)
        assertEquals(offsetOf(heritierO, "HeritierO"), impls.single().range.start)
        assertEquals(current, impls.single().uri)
        session.first.close()
    }

    @Test
    fun `implementations-incertain---vide-without-type-prouvé`() {
        val text =
            """
            val n = 42
            """.trimIndent()
        val session = sessionWithRoots("Seul.kt" to text).first
        session.open("fixture://Seul.kt", text)
        assertTrue(session.implementations("fixture://Seul.kt", offsetOf(text, "42")).isEmpty())
        assertTrue(session.implementations("fixture://inconnu.kt", 0).isEmpty())
        session.close()
    }
}
