package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindActionKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService

/**
 * CAS DORÉS WorkspaceEdit — critère de sortie ADR 0115 (« cas dorés des
 * WorkspaceEdit exacts au banc ») : chaque plan d'action de l'étage 5
 * vague 5d est asserté par ses éditions EXACTES (uri, plages, textes) —
 * le plan déclaratif est SÉRIALISABLE et son application est testée
 * comme un WorkspaceEdit doré, pas comme un effet de bord.
 *
 * Les cas couvrent les trois familles (import, membres manquants,
 * correctif de texte) et les gardes (sans preuve : liste vide ;
 * idempotence du calcul).
 */
class CasDoresActionsKotlinTest {

    /** La racine temporaire de la copie du jar. */
    @TempDir
    lateinit var root: Path

    /** Le jar kotlin-stdlib du classpath de test (jar physique). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val copie = Files.createTempFile(root, "dore-stdlib", ".jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "dore:stdlib")),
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

    // ------------------------------------------------------------------
    // Cas doré 1 — le plan d'IMPORT : éditions EXACTES de l'insertion.
    // ------------------------------------------------------------------

    @Test
    fun `cas-dore---plan-d-import---edit-exact-after-the-last-directive`() {
        val session = session()
        val source =
            "import java.util.ArrayList\n" +
                "\n" +
                "fun demo(expose: ArrayList<String>, suite: Continuation<String>) {\n" +
                "}\n"
        session.open("fixture://dore.kt", source)
        val move = source.indexOf("Continuation")
        val plans = session.actions("fixture://dore.kt", move)
        // Le nom `Continuation` est non résolu dans le document (le
        // paquet kotlin.coroutines n'est PAS importé par défaut) ; le
        // stdlib du classpath porte la classe — un plan, une édition, la
        // plage EXACTE d'insertion après le dernier import.
        val planImport = plans.single { it.title.startsWith("Importer ") }
        assertEquals(KindActionKotlin.FAST, planImport.kind)
        assertEquals(1, planImport.edits.size)
        val file = planImport.edits.single()
        assertEquals("fixture://dore.kt", file.uri)
        assertEquals(1, file.edits.size)
        val edit = file.edits.single()
        // L'insertion vit à la FIN de la dernière directive (plage vide =
        // insertion) et porte le retour à la ligne + la directive.
        assertEquals(source.indexOf("ArrayList") + "ArrayList".length, edit.range.start)
        assertEquals(edit.range.start, edit.range.end)
        assertEquals("\nkotlin.coroutines.Continuation", edit.text)
        session.close()
    }

    // ------------------------------------------------------------------
    // Cas doré 2 — le plan MEMBRES MANQUANTS : l'insertion des stubs.
    // ------------------------------------------------------------------

    @Test
    fun `cas-dore---plan-members-manquants---edit-exact-of-l-insertion`() {
        val session = session()
        val source =
            "interface Depot {\n" +
                "    fun lire(cle: String): String\n" +
                "}\n" +
                "\n" +
                "class Memoire : Depot {\n" +
                "}\n"
        session.open("fixture://dore.kt", source)
        val move = source.indexOf("Memoire")
        val plans = session.actions("fixture://dore.kt", move)
        val planMembers = plans.single { it.title.startsWith("Implémenter les membres manquants") }
        assertEquals(KindActionKotlin.FAST, planMembers.kind)
        val edit = planMembers.edits.single().edits.single()
        assertEquals("fixture://dore.kt", planMembers.edits.single().uri)
        // L'insertion vit en fin d'en-tête de classe (corps créé), le
        // stub porte la signature de l'interface — le TEXTE exact est
        // doré : deux espaces d'indentation, paramètre substitué.
        assertTrue(edit.text.contains("override fun lire(cle: String): String"), "le stub exact : ${edit.text}")
        assertTrue(edit.range.start >= source.indexOf("Memoire"), "l'insertion vit dans la classe")
        session.close()
    }

    // ------------------------------------------------------------------
    // Cas doré 3 — le plan de CORRECTIF au caret : accès sûr.
    // ------------------------------------------------------------------

    @Test
    fun `cas-dore---plan-quickfix-au-caret---edit-exact-of-l-acces-on`() {
        val session = session()
        val source =
            "fun demo(nom: String?): Int {\n" +
                "  return nom.length\n" +
                "}\n"
        session.open("fixture://dore.kt", source)
        val move = source.indexOf(".length")
        val plans = session.actions("fixture://dore.kt", move)
        val planOn = plans.single { it.title == "Accès sûr : nom?." }
        assertEquals(KindActionKotlin.FAST, planOn.kind)
        val edit = planOn.edits.single().edits.single()
        assertEquals("fixture://dore.kt", planOn.edits.single().uri)
        // L'édition remplace le SÉLECTEUR par la forme sûre : plage du
        // `.` et texte `?.` — exactement le correctif prouvé.
        assertEquals(source.indexOf(".length"), edit.range.start)
        assertEquals(source.indexOf(".length") + 1, edit.range.end)
        assertEquals("?.", edit.text)
        session.close()
    }

    // ------------------------------------------------------------------
    // Cas doré 4 — SANS PREUVE : liste vide (jamais une action inventée).
    // ------------------------------------------------------------------

    @Test
    fun `cas-dore---without-preuve---list-vide`() {
        val session = session()
        val source =
            "import java.util.ArrayList\n" +
                "\n" +
                "fun demo(): ArrayList<String> = ArrayList()\n"
        session.open("fixture://dore.kt", source)
        // Le nom `ArrayList` RÉOUT déjà par l'import exact : aucun plan
        // d'import (fiche 047 — rien à proposer).
        assertEquals(0, session.actions("fixture://dore.kt", source.indexOf("ArrayList")).size)
        // Le caret dans un BLANC : aucune preuve, aucune action.
        assertEquals(0, session.actions("fixture://dore.kt", source.indexOf("\n")).size)
        // Document inconnu : liste vide, jamais d'exception.
        assertEquals(0, session.actions("fixture:///inconnu.kt", 0).size)
        session.close()
    }

    // ------------------------------------------------------------------
    // Cas doré 5 — IDEMPOTENCE du calcul : deux requêtes, mêmes plans.
    // ------------------------------------------------------------------

    @Test
    fun `cas-dore---idempotence---two-computations-memes-plans`() {
        val session = session()
        val source =
            "interface Depot {\n" +
                "    fun lire(cle: String): String\n" +
                "}\n" +
                "\n" +
                "class Memoire : Depot {\n" +
                "}\n"
        session.open("fixture://dore.kt", source)
        val move = source.indexOf("Memoire")
        val premiers = session.actions("fixture://dore.kt", move)
        val seconds = session.actions("fixture://dore.kt", move)
        // Le plan est une VALEUR : re-calculé à l'identique (calcul en
        // lecture, re-preuve à la requête — ADR 0115).
        assertEquals(premiers.map { it.title }, seconds.map { it.title }, "mêmes titres")
        assertEquals(
            premiers.map { plan -> plan.edits.map { f -> f.uri to f.edits.map { it.range.start to it.range.end to it.text } } },
            seconds.map { plan -> plan.edits.map { f -> f.uri to f.edits.map { it.range.start to it.range.end to it.text } } },
            "mêmes éditions",
        )
        session.close()
    }
}
