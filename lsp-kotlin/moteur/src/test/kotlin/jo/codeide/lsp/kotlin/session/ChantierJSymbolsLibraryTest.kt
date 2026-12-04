// CodeIDE — CHANTIER J (parité Android Studio « Go to Class/Symbol
// incluant bibliothèques », 14/11/2026) : workspace/symbol propose AUSSI
// les classes du CLASSPATH (l'index nourri) — sans location (le jar n'a
// pas d'offsets), le FQCN en data — et workspaceSymbol/resolve remplit la
// location quand la source vit dans un document OUVERT.
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Le chantier J : les symboles BIBLIOTHÈQUE dans workspace/symbol.
 *
 * **Les cas verrouillés** :
 *  - un préfixe de classe du stdlib (ex. `StringBu`) propose la classe
 *    `StringBuilder` avec son FQCN (`kotlin.text.StringBuilder`) ;
 *  - requête VIDE : les symboles bibliothèque ne débordent PAS (borne
 *    anti-noyade) ;
 *  - pas de DOUBLON : un nom du projet ne reçoit pas l'ombre
 *    bibliothèque ;
 *  - un symbole de PROJET (document ouvert) garde sa forme complète
 *    (uri + plageNom).
 */
class ChantierJSymbolsLibraryTest {

    /** Le jar kotlin-stdlib du RUNTIME (ancre de classe, miroir banc). */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Une session branchée sur le stdlib (guichet attendu par sondage borné). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(
            entries = listOf(
                EntryClasspathKotlin(KindEntryKotlin.JAR, jarStdlib().path, "cj:stdlib"),
            ),
            rootsSources = emptyList(),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        val limit = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return session
            Thread.sleep(10)
        }
        return session
    }

    @Test
    fun `chantierJ---the-prefix-offer-all-classes-of-classpath`() {
        val session = session()
        // NOTE : kotlin.text.StringBuilder n'est PAS un class-file du jar
        // (expect/actual mappé sur java.lang) — la preuve cible des
        // classes RÉELLES du stdlib (kotlin.collections.Abstract*).
        val symbols = session.symbolsSpace("AbstractCol")
        val bibli = symbols.filter { it.fqcn != null }
        assertTrue(
            bibli.isNotEmpty(),
            "`AbstractCol` devait proposer les classes du classpath ; rendu : ${symbols.map { it.name }}",
        )
        val ac = bibli.firstOrNull { it.name == "AbstractCollection" }
        assertNotNull(ac, "AbstractCollection devait être proposé ; rendu : ${bibli.map { it.name }}")
        assertEquals("kotlin.collections.AbstractCollection", ac.fqcn)
        assertEquals(null, ac.rangeName, "un symbole bibliothèque n'a PAS de plage (jar sans offsets)")
        session.close()
    }

    @Test
    fun `chantierJ---request-vide-ne-debordent-pas-the-library`() {
        val session = session()
        val symbols = session.symbolsSpace("")
        assertTrue(
            symbols.none { it.fqcn != null },
            "une requête VIDE ne doit proposer AUCUN symbole bibliothèque (anti-noyade) ; rendus : " +
                symbols.filter { it.fqcn != null }.map { it.fqcn }.take(5),
        )
        session.close()
    }

    @Test
    fun `chantierJ---pas-of-duplicate-project-to-library`() {
        val session = session()
        // Le document OUVERT déclare `Ecran` ; la requête `Ecr` ne doit
        // rendre le symbole bibliothèque QUE si le projet n'a pas déjà
        // le même nom simple.
        val uri = "file:///cj1.kt"
        session.open(uri, "package demo\n\nclass Ecran {\n    fun afficher() = 1\n}\n")
        val symbols = session.symbolsSpace("Ecran")
        assertTrue(symbols.any { it.name == "Ecran" && it.fqcn == null }, "le symbole du PROJET est rendu")
        assertTrue(
            symbols.none { it.fqcn != null && it.name == "Ecran" },
            "un nom du projet ne reçoit PAS l'ombre bibliothèque ; rendu : ${symbols.map { it.name to it.fqcn }}",
        )
        session.close()
    }

    @Test
    fun `chantierJ---the-symbol-project-guard-uri-and-range`() {
        val session = session()
        val uri = "file:///cj2.kt"
        val source = "package demo\n\nclass NoteRepository {\n    fun charger() = 1\n}\n"
        session.open(uri, source)
        val symbols = session.symbolsSpace("NoteRepository")
        val note = symbols.firstOrNull { it.name == "NoteRepository" }
        assertNotNull(note, "le symbole du document ouvert est rendu")
        assertEquals(uri, note.uri)
        assertEquals(null, note.fqcn, "un symbole de projet n'a PAS de fqcn")
        assertEquals("NoteRepository", source.substring(note.rangeName!!.start, note.rangeName!!.end))
        session.close()
    }
}
