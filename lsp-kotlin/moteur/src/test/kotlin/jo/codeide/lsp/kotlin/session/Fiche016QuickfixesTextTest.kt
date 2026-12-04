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
 * Fiche 016 — CorrectifsTexteTest : les correctifs de texte du cahier
 * (fiches 016 — accès non sûr `?.`/`!!`/entourage, conversions de
 * littéraux fermées par famille) — 13 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le moteur RE-PROUVE le document à la requête : un correctif existe si
 * et seulement si le diagnostic correspondant existe (alignement par
 * construction — les familles dérivent des MÊMES prédicats que la passe
 * typée).
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche016QuickfixesTextTest {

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
        val copie = Files.createTempFile(root, "f016-stdlib", ".jar").toFile()
        copie.writeBytes(jarStdlib().readBytes())
        val classpath = ClasspathKotlin(
            entries = listOf(EntryClasspathKotlin(KindEntryKotlin.JAR, copie.path, "f016:stdlib")),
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

    /** Les codes des diagnostics courants du document. */
    private fun codes(session: SessionLanguageKotlinDocuments, uri: String): List<jo.codeide.lsp.kotlin.api.DiagnosticKotlin> =
        session.diagnostics(uri)

    @Test
    fun `acces-non-on---call-on,-assertion-non-nulle-and-entourage-multi-line`() {
        val session = session()
        val source =
            """
            fun demo(nom: String?) {
              nom.length
            }
            """.trimIndent()
        val uri = "file:///acces-multiligne.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val titles = quickfixes.map { it.title }
        // Les TROIS formes : l'appel sûr (le point devient ?.), l'assertion
        // non nulle (!! après le récepteur) et l'entourage multi-ligne de
        // l'instruction ENTIERE (l'instruction s'étend sur des lignes).
        assertTrue(titles.any { it.startsWith("Accès sûr") }, "l'appel sûr est proposé : $titles")
        assertTrue(titles.any { it.startsWith("Assertion non nulle") }, "l'assertion est proposée : $titles")
        val entourage = quickfixes.first { it.title.startsWith("Entourer") }
        assertTrue(entourage.text.startsWith("if (nom != null) {\n"), "l'entourage multi-ligne : ${entourage.text}")
        assertTrue(entourage.text.endsWith("\n}"), "l'entourage multi-ligne ferme : ${entourage.text}")
        session.close()
    }

    @Test
    fun `acces-non-on---instruction-partageant-sa-line,-entourage-en-line`() {
        val session = session()
        val source =
            """
            fun demo(nom: String?) {
              val l = nom.length; nom.hashCode()
            }
            """.trimIndent()
        val uri = "file:///acces-enligne.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val entourage = quickfixes.first { it.title.startsWith("Entourer") }
        // L'instruction PARTAGE sa ligne : l'entourage est EN LIGNE.
        assertTrue(
            entourage.text.startsWith("if (nom != null) { ") && entourage.text.endsWith(" }"),
            "l'entourage en ligne : ${entourage.text}",
        )
        session.close()
    }

    @Test
    fun `acces-non-on---property-locale-entouree,-l'instruction-whole`() {
        val session = session()
        val source =
            """
            fun demo() {
              val nom: String? = lire()
              nom.length
            }

            fun lire(): String? = null
            """.trimIndent()
        val uri = "file:///acces-locale.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val entourage = quickfixes.first { it.title.startsWith("Entourer") }
        // La propriété LOCALE entourée : l'INSTRUCTION ENTIÈRE (nom.length)
        // est remplacée — jamais la propriété seule.
        assertTrue(entourage.text.contains("nom.length"), "l'instruction entière : ${entourage.text}")
        assertTrue(!entourage.text.contains("val nom"), "jamais la propriété : ${entourage.text}")
        session.close()
    }

    @Test
    fun `acces-non-on---first-level-without-bloc,-pas-d'entourage-(D3)`() {
        val session = session()
        val source =
            """
            val nom: String? = null

            val longueur = nom.length
            """.trimIndent()
        val uri = "file:///acces-premierniveau.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val titles = quickfixes.map { it.title }
        // Le PREMIER NIVEAU sans bloc : pas d'entourage (D3) — l'appel sûr
        // et l'assertion restent proposés.
        assertTrue(titles.none { it.startsWith("Entourer") }, "pas d'entourage au premier niveau : $titles")
        assertTrue(titles.any { it.startsWith("Accès sûr") }, "l'appel sûr reste proposé : $titles")
        session.close()
    }

    @Test
    fun `acces-non-on---segment-nested,-the-point-of-segment-the-plus-profond`() {
        val session = session()
        val source =
            """
            fun demo(adresse: String?) {
              val s = adresse.length.toString()
            }
            """.trimIndent()
        val uri = "file:///acces-imbrique.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val callOn = quickfixes.first { it.title.startsWith("Accès sûr") }
        // Le POINT du segment le plus profond porté par le récepteur :
        // le point ENTRE `adresse` et `length` devient `?.`.
        val point = source.indexOf("adresse.length") + "adresse".length
        assertEquals(point, callOn.range.start, "le point après le récepteur : ${callOn.range}")
        assertEquals("?.", callOn.text)
        session.close()
    }

    @Test
    fun `acces-on-or-guard-of-nullite---none-quickfix-(D3)`() {
        val session = session()
        val source =
            """
            fun demo(nom: String?) {
              val a = nom?.length
              if (nom != null) {
                nom.hashCode()
              }
            }
            """.trimIndent()
        val uri = "file:///acces-garde.kt"
        session.open(uri, source)
        // L'accès SÛR et la GARDE de nullité : la passe n'émet pas, le
        // correctif non plus (D3 — liste vide honnête).
        assertTrue(session.quickfixesText(uri).isEmpty(), "aucun correctif sur accès sûr ou gardé")
        session.close()
    }

    @Test
    fun `diagnostic-expired---the-engine-re-prouve,-rend-vide-(honest)`() {
        val session = session()
        val source =
            """
            fun demo(nom: String?) {
              nom.length
            }
            """.trimIndent()
        val uri = "file:///perime.kt"
        session.open(uri, source)
        // Le document ÉVOLUE : l'accès devient sûr — le moteur re-prouve,
        // le correctif de l'ANCIEN diagnostic ne revient pas (réponse
        // vide honnête).
        session.modifier(
            uri,
            """
            fun demo(nom: String?) {
              nom?.length
            }
            """.trimIndent(),
        )
        assertTrue(session.quickfixesText(uri).isEmpty(), "le moteur re-prouve : vide honnête")
        session.close()
    }

    @Test
    fun `literal-chain-to-Int---change-of-type-and-conversion-toInt`() {
        val session = session()
        val source = """val age: Int = "5"""" + "\n"
        val uri = "file:///conversion-int.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val titles = quickfixes.map { it.title }
        // Le changement de TYPE (Int → String) ET la CONVERSION (.toInt()
        // après le littéral).
        assertTrue(titles.any { it.startsWith("Changer le type") }, "le changement de type : $titles")
        val conversion = quickfixes.first { it.title.startsWith("Convertir") }
        assertEquals(".toInt()", conversion.text, "la conversion toInt : ${conversion.text}")
        assertEquals(source.indexOf("\"5\"") + 3, conversion.range.start, "après le littéral")
        session.close()
    }

    @Test
    fun `target-non-primitive---change-of-type-sole-(D3)`() {
        val session = session()
        val source =
            """
            class Boite

            val b: Boite = "x"
            """.trimIndent()
        val uri = "file:///conversion-nonprimitif.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        val titles = quickfixes.map { it.title }
        // La cible NON PRIMITIVE : le changement de type SEUL (la matrice
        // de conversion ne couvre pas Boite, D3).
        assertTrue(titles.any { it.startsWith("Changer le type") }, "le changement de type : $titles")
        assertTrue(titles.none { it.startsWith("Convertir") }, "aucune conversion vers Boite : $titles")
        session.close()
    }

    @Test
    fun `matrice-of-conversion---closed-per-famille-(D3)`() {
        val session = session()
        val source = """val c: Boolean = "x"""" + "\n"
        val uri = "file:///conversion-matrice.kt"
        session.open(uri, source)
        val quickfixes = session.quickfixesText(uri)
        // La matrice est FERMÉE : String → Boolean n'y vit pas — seul le
        // changement de type est proposé (jamais un toBoolean inventé).
        assertTrue(
            quickfixes.none { it.title.startsWith("Convertir") },
            "la matrice fermée n'invente rien : ${quickfixes.map { it.title }}",
        )
        assertTrue(quickfixes.any { it.title.startsWith("Changer le type") })
        session.close()
    }

    @Test
    fun `type-nullable-or-conversion-legale---none-quickfix-(D3)`() {
        val session = session()
        val source =
            """
            fun demo() {
              val a: Int? = 5
              val b: Double = 7
            }
            """.trimIndent()
        val uri = "file:///conversion-legale.kt"
        session.open(uri, source)
        // Le type NULLABLE et la conversion numérique LÉGITIME : la passe
        // n'émet pas, le correctif non plus.
        assertTrue(session.quickfixesText(uri).isEmpty(), "aucun correctif sur nullable ou légal")
        session.close()
    }

    @Test
    fun `alignement---un-quickfix-si-and-only-si-the-diagnostic-matching`() {
        val session = session()
        val source =
            """
            fun demo(nom: String?) {
              nom.length
              nom.hashCode()
            }
            """.trimIndent()
        val uri = "file:///alignement.kt"
        session.open(uri, source)
        val diags = codes(session, uri).filter { it.code == CodeDiagnosticKotlin.ACCES_NON_ON }
        val entourages = session.quickfixesText(uri).filter { it.title.startsWith("Entourer") }
        // ALIGNEMENT : DEUX diagnostics d'accès non sûr → DEUX
        // entourages (un correctif si et seulement si le diagnostic).
        assertEquals(2, diags.size, "deux diagnostics : $diags")
        assertEquals(2, entourages.size, "deux entourages alignés : $entourages")
        session.close()
    }

    @Test
    fun `document-unknown-or-closed---list-vide-honest`() {
        val session = session()
        // Document INCONNU : liste vide honnête.
        assertTrue(session.quickfixesText("file:///inconnu.kt").isEmpty(), "document inconnu : vide")
        val uri = "file:///ferme.kt"
        session.open(uri, "fun demo() {}")
        session.close()
        // Session FERMÉE : liste vide honnête.
        assertTrue(session.quickfixesText(uri).isEmpty(), "session fermée : vide")
    }
}
