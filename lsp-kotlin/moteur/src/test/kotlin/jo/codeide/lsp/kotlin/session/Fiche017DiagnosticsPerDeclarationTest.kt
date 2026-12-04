package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fiche 017 — DiagnosticsParDeclarationTest : tests du chantier P1-A
 * « diagnostics par déclaration » (garde d'édition du texte vivant) — un
 * document portant des marqueurs d'erreur n'est plus écarté EN BLOC : seules
 * les DÉCLARATIONS dont le sous-arbre parse proprement sont diagnostiquées.
 *
 * Le câblage suit le chemin de production (D6) : le moteur nourricier pose
 * le classpath (UNE passe, ADR 0211), la session se branche, et le guichet
 * d'index est attendu par SONDAGE BORNÉ — c'est lui qui établit l'univers
 * des preuves (miroir du patron de la fiche 042 ; le classpath vide mais
 * DÉCLARÉ rend l'univers établi et VIDE : les preuves d'absence ne
 * dépendent que de la structure).
 *
 * - la RÉGION PROPRE garde ses preuves quand la frappe casse ailleurs ;
 * - un nom DÉCLARÉ n'importe où (déclaration en cours de frappe ou avalie
 *   par la récupération) n'est JAMAIS signalé ;
 * - une ZONE import brisée coupe la preuve d'absence sur TOUT le document ;
 * - un EN-TÊTE de classe brisée rend l'absence muette dans les membres ;
 * - une surcharge en cours de frappe n'est pas un témoin d'arité (la famille
 *   `kt.argumentCount` naît en vague 2b — le comportement reste vert par
 *   l'absence d'émission, et la propreté du témoin y sera verrouillée).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier lsp-kotlin/docs/cahier-specifications-kotlin/).
 */
class Fiche017DiagnosticsPerDeclarationTest {

    /** Session branchée sur un classpath VIDE mais DÉCLARÉ (univers établi). */
    private fun session(): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val classpath = ClasspathKotlin(entries = emptyList(), rootsSources = emptyList())
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
    private fun attendreCouvert(
        session: SessionLanguageKotlinDocuments,
        seconds: Long = 90,
    ) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    @Test
    fun `region-propre---the-frappe-au-low-of-file-n'eteint-pas-all-preuves-of-dessus`() {
        val session = session()
        val source = "fun propre() {\n  introuvable\n}\n\nfun cassee( {\n"
        val uri = "file:///edition-bas.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertTrue(
            diagnostics.any { it.code == CodeDiagnosticKotlin.SYNTAX },
            "le marqueur de syntaxe reste rendu",
        )
        val nonResolus = diagnostics.filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
        assertEquals(1, nonResolus.size, "la déclaration PROPRE garde son diagnostic")
        assertEquals(source.indexOf("introuvable"), nonResolus.single().range.start)
        session.close()
    }

    @Test
    fun `region-propre---preuve-locale-(result-missing)-pendant-l'edit-elsewhere`() {
        val session = session()
        val source = "fun retourne(): Int {\n  val a = 1\n}\n\nfun cassee( {\n"
        val uri = "file:///edition-retour.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertTrue(
            diagnostics.any { it.code == CodeDiagnosticKotlin.RESULT_MISSING },
            "le retour manquant de la fonction PROPRE est signalé",
        )
        session.close()
    }

    @Test
    fun `class---member-propre-diagnostique,-member-broken-muet`() {
        val session = session()
        val source =
            "class Maison {\n  fun propre() {\n    introuvable\n  }\n\n  fun cassee( {\n  }\n}\n"
        val uri = "file:///edition-classe.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        val nonResolus = diagnostics.filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
        assertEquals(1, nonResolus.size, "le membre PROPRE reste diagnostiqué")
        assertEquals(source.indexOf("introuvable"), nonResolus.single().range.start)
        session.close()
    }

    @Test
    fun `name-declare-en-cours-of-frappe---never-signale-non-resolved`() {
        val session = session()
        val source = "fun appelant() {\n  encours()\n}\n\nfun encours( {\n"
        val uri = "file:///edition-declare.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertTrue(
            diagnostics.none { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED },
            "un nom DÉCLARÉ (déclaration en cours) n'est jamais non résolu",
        )
        assertTrue(
            diagnostics.none { it.code == CodeDiagnosticKotlin.NOMBRE_ARGUMENTS },
            "la surcharge en cours de frappe n'est pas un témoin d'arité",
        )
        session.close()
    }

    @Test
    fun `zone-import-brisee---preuve-d'absence-muette-on-all-the-document`() {
        val session = session()
        val source = "import android.\n\nfun propre() {\n  introuvable\n}\n"
        val uri = "file:///edition-import.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertTrue(
            diagnostics.any { it.code == CodeDiagnosticKotlin.SYNTAX },
            "le marqueur de syntaxe de la zone import est rendu",
        )
        assertTrue(
            diagnostics.none { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED },
            "zone package/import brisée : aucun kt.unresolved sur le document",
        )
        session.close()
    }

    @Test
    fun `en-head-of-class-brise---absence-muette-in-all-members-propres`() {
        val session = session()
        val source = "class Maison : Base< {\n  fun membre() {\n    introuvable\n  }\n}\n"
        val uri = "file:///edition-entete.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertTrue(
            diagnostics.none { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED },
            "en-tête brisée : les membres hérités ne sont pas lisibles, absence muette",
        )
        session.close()
    }

    @Test
    fun `overload-en-cours-of-frappe---candidate-d'arity-ecartee`() {
        val session = session()
        val source = "fun consomme() {\n  canal(1, 2)\n}\n\nfun canal( {\n"
        val uri = "file:///edition-arite.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertTrue(
            diagnostics.none { it.code == CodeDiagnosticKotlin.NOMBRE_ARGUMENTS },
            "la surcharge cassée n'est pas un témoin d'arité fiable",
        )
        session.close()
    }

    @Test
    fun `document-propre---behavior-inchange`() {
        val session = session()
        val source = "fun demo() {\n  introuvable\n}\n"
        val uri = "file:///propre.kt"
        session.open(uri, source)
        val diagnostics = session.diagnostics(uri)
        assertEquals(
            1,
            diagnostics.filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }.size,
            "sans marqueur d'erreur, le diagnostic historique est inchangé",
        )
        session.close()
    }
}
