package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindHighlightingKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 048 — SessionLangageKotlinOccurrencesTest : le contrat de session
 * OCCURRENCES (S2, plan de stabilisation LSP §3.2 : `references`,
 * `documentHighlight`, rename borné miroir Java) — 21 comportements du
 * cahier lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Le montage éprouve le CHEMIN DE PRODUCTION D6 (moteur nourricier réel
 * par le SPI + session branchée + guichet attendu par sondage borné) : un
 * projet multi-fichiers sur DISQUE (racines sources du scan) porte les
 * usages des fichiers FERMÉS — la preuve de liaison multi-fichiers s'y
 * joue pour de vrai.
 *
 * Le cœur éprouvé : le CONSERVATISME. Chaque référence NON prouvée
 * (homonyme d'un autre paquet sans import, locale ombrageante, sélecteur
 * sans récepteur démontrable) reste HORS liste — jamais de faux usage,
 * jamais de faux renommage.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche048SessionLanguageKotlinOccurrencesTest {

    /** La racine temporaire des sources (projet multi-fichiers du scan). */
    @TempDir
    lateinit var directory: Path

    /**
     * Session branchée sur un projet multi-fichiers : chaque fichier est
     * écrit sous la racine AVANT la pose du classpath (la passe du scan
     * les voit), le moteur nourricier est RÉEL (chemin de production D6).
     */
    private fun sessionWithRoots(vararg files: Pair<String, String>): SessionLanguageKotlinDocuments {
        val root = Files.createDirectories(directory.resolve("src"))
        for ((path, contenu) in files) {
            val file = root.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, contenu)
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

    /** Décalage du PREMIER caractère de [occurrence] dans [texte]. */
    private fun offsetOf(text: String, occurrence: String, numero: Int = 0): Int {
        var index = -1
        repeat(numero + 1) {
            index = text.indexOf(occurrence, index + 1)
        }
        return index
    }

    /**
     * L'URI DISQUE RÉELLE d'un fichier du projet — la convention
     * `fixture://` des autres tests crée une COPIE fantôme au balayage
     * (le document ouvert et le fichier du scan portent des URI
     * DISTINCTES) ; l'URI réelle garantit l'exclusion du balayage, miroir
     * de la production (didOpen et scan partagent le même file:// URI).
     */
    private fun uriReal(path: String): String =
        directory.resolve("src/$path").toUri().toString()

    // ── Références : locale file-local ────────────────────────────────

    @Test
    fun `references-locale---usages-of-file-déclarant-sole,-ombrage-exclu`() {
        val text =
            """
            fun principale() {
                val compteur = 0
                val somme = compteur + compteur
            }

            fun autre() {
                val compteur = 9
                val copie = compteur
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Sur la DÉCLARATION de compteur (1re occurrence) — usages dans
        // principale() SEULEMENT (la locale de autre() est un homonyme).
        val offset = offsetOf(text, "compteur")
        val references = session.references("fixture://Main.kt", offset, includeDeclaration = true)
        assertEquals(3, references.size)
        assertTrue(references.all { it.uri == "fixture://Main.kt" })
        // Sans la déclaration : les deux usages seulement.
        val usages = session.references("fixture://Main.kt", offsetOf(text, "compteur"), false)
        assertEquals(2, usages.size)
        session.close()
    }

    @Test
    fun `references-paramètre---confiné-au-file,-usages-of-body`() {
        val text =
            """
            fun saluer(nom: String): String = "Bonjour " + nom
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        val usages = session.references("fixture://Main.kt", offsetOf(text, "nom"), false)
        assertEquals(1, usages.size)
        session.close()
    }

    // ── Références : fonction top-level multi-fichiers ────────────────

    @Test
    fun `references-function-top-level---same-pkg,-other-file-fermé-of-scan`() {
        val bibli =
            """
            package outils

            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val caller =
            """
            package outils

            fun essai(): Int = triple(2) + triple(3)
            """.trimIndent()
        val session = sessionWithRoots("Biblio.kt" to bibli, "Appelant.kt" to caller)
        session.open("fixture://Biblio.kt", bibli)
        // Sur la DÉCLARATION de triple dans Biblio.kt OUVERT — les usages
        // vivent dans Appelant.kt, fichier FERMÉ du scan (même paquet,
        // preuve par paquet sans homonyme local).
        val references = session.references("fixture://Biblio.kt", offsetOf(bibli, "triple"), false)
        assertEquals(2, references.size)
        assertTrue(references.all { it.uri.endsWith("Appelant.kt") })
        session.close()
    }

    @Test
    fun `references-function-top-level---import-explicit-d'un-other-pkg`() {
        val bibli =
            """
            package outils

            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val caller =
            """
            package principal

            import outils.triple

            fun essai(): Int = triple(2)
            """.trimIndent()
        val session = sessionWithRoots("Biblio.kt" to bibli, "Appelant.kt" to caller)
        session.open("fixture://Biblio.kt", bibli)
        val references = session.references("fixture://Biblio.kt", offsetOf(bibli, "triple"), false)
        // L'USAGE + le segment d'IMPORT (miroir IntelliJ : les usages
        // listent aussi l'import à renommer).
        assertEquals(2, references.size)
        assertTrue(references.all { it.uri.endsWith("Appelant.kt") })
        session.close()
    }

    @Test
    fun `references-homonyme-without-preuve---vide-(conservatisme-D3)`() {
        val bibli =
            """
            package outils

            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        // Même paquet principal, AUTRE fonction homonyme — l'usage
        // principal() désigne SA fonction, jamais celle d'outils.
        val other =
            """
            package principal

            fun triple(x: Int): Int = x * 30

            fun essai(): Int = triple(2)
            """.trimIndent()
        val session = sessionWithRoots("Biblio.kt" to bibli, "Autre.kt" to other)
        session.open("fixture://Biblio.kt", bibli)
        val references = session.references("fixture://Biblio.kt", offsetOf(bibli, "triple"), false)
        assertTrue(references.isEmpty(), "l'homonyme sans preuve rend VIDE (D3)")
        session.close()
    }

    // ── Références : type via import + appel de constructeur ──────────

    @Test
    fun `references-class---import,-usage,-and-import-renommé-also`() {
        val bibli =
            """
            package outils

            class Outil(val nom: String)
            """.trimIndent()
        val caller =
            """
            package principal

            import outils.Outil

            fun fabrique(): Outil = Outil("clef")
            """.trimIndent()
        val session = sessionWithRoots("Biblio.kt" to bibli, "Appelant.kt" to caller)
        session.open("fixture://Biblio.kt", bibli)
        val references = session.references("fixture://Biblio.kt", offsetOf(bibli, "Outil"), false)
        // L'IMPORT, le TYPE DE RETOUR et le CONSTRUCTEUR sont prouvés
        // (FQCN résolu dans le fichier appelant).
        assertEquals(3, references.size)
        assertTrue(references.all { it.uri.endsWith("Appelant.kt") })
        session.close()
    }

    @Test
    fun `references-member-qualifié---récepteur-typé-prouve-the-target`() {
        val bibli =
            """
            package outils

            class Boite {
                fun ouvrir(): Int = 1
            }
            """.trimIndent()
        val caller =
            """
            package principal

            import outils.Boite

            fun essai(b: Boite): Int = b.ouvrir() + b.ouvrir()
            """.trimIndent()
        val session = sessionWithRoots("Biblio.kt" to bibli, "Appelant.kt" to caller)
        session.open("fixture://Biblio.kt", bibli)
        // Sur la DÉCLARATION de ouvrir (membre) — les sélecteurs
        // qualifiés b.ouvrir() sont prouvés par le typage du récepteur.
        val references = session.references("fixture://Biblio.kt", offsetOf(bibli, "ouvrir"), false)
        assertEquals(2, references.size)
        assertTrue(references.all { it.uri.endsWith("Appelant.kt") })
        session.close()
    }

    // ── documentHighlight ─────────────────────────────────────────────

    @Test
    fun `documentHighlight---déclaration-en-écriture,-références-en-read,-ombrage-exclu`() {
        val text =
            """
            fun principale() {
                val total = 1
                val doubling = total + total
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        val highlights = session.highlightsDocument("fixture://Main.kt", offsetOf(text, "total"))
        assertEquals(3, highlights.size)
        assertEquals(KindHighlightingKotlin.WRITE, highlights.first().kind)
        assertTrue(highlights.drop(1).all { it.kind == KindHighlightingKotlin.READ })
        // En ordre du document.
        assertTrue(highlights.zipWithNext().all { (a, b) -> a.range.start < b.range.start })
        session.close()
    }

    @Test
    fun `documentHighlight---cursor-on-référence,-pas-on-the-déclaration`() {
        val text =
            """
            fun principale() {
                val total = 1
                val copie = total
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Curseur sur l'USAGE (2e occurrence de total).
        val highlights =
            session.highlightsDocument("fixture://Main.kt", offsetOf(text, "total", numero = 1))
        assertEquals(2, highlights.size)
        session.close()
    }

    // ── Références : appelables top-level du MÊME fichier (ADR 0204) ───

    @Test
    fun `references-function-top-level---usages-of-same-file-déclarant-(ADR-0204)`() {
        val text =
            """
            fun triple(x: Int): Int = x * 3

            fun essai(): Int = triple(2) + triple(3)
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Sur la DÉCLARATION : la déclaration + les DEUX usages du même
        // fichier — le garde d'homonymie ne confond plus la cible avec
        // un homonyme (elle-même), et la COPIE FANTÔME du scan (URI
        // distincte) est écartée par sa propre déclaration homonyme.
        val references = session.references("fixture://Main.kt", offsetOf(text, "triple"), true)
        assertEquals(3, references.size)
        assertTrue(references.all { it.uri == "fixture://Main.kt" })
        // En ordre du document : déclaration, puis les deux usages.
        assertTrue(references.zipWithNext().all { (a, b) -> a.range.start < b.range.start })
        // Curseur sur un USAGE : mêmes occurrences.
        val sinceUsage =
            session.references("fixture://Main.kt", offsetOf(text, "triple", numero = 1), false)
        assertEquals(2, sinceUsage.size)
        // documentHighlight : le surlignage couvre déclaration + usages.
        val highlights = session.highlightsDocument("fixture://Main.kt", offsetOf(text, "triple"))
        assertEquals(3, highlights.size)
        assertEquals(KindHighlightingKotlin.WRITE, highlights.first().kind)
        assertTrue(highlights.drop(1).all { it.kind == KindHighlightingKotlin.READ })
        session.close()
    }

    @Test
    fun `rename-same-file---déclaration-and-usages-of-file-déclarant-édités-(ADR-0204)`() {
        val text =
            """
            fun triple(x: Int): Int = x * 3

            fun essai(): Int = triple(2) + triple(3)
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Le renommage couvre déclaration + usages — le correctif ADR
        // 0204 : AVANT, la déclaration seule était éditée (code cassé).
        val occurrences = session.rename("fixture://Main.kt", offsetOf(text, "triple"))
        assertEquals(3, occurrences.size, "le renommage doit couvrir déclaration + usages")
        assertTrue(occurrences.all { it.uri == "fixture://Main.kt" })
        session.close()
    }

    @Test
    fun `references-propriété-of-constructor---usage-non-qualifié-prouvé-(ADR-0206)`() {
        val text =
            """
            class Boite(private val contenu: Int) {
                fun lire(): Int = contenu
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Le paramètre-propriété est DEUX choses (paramètre + PROPRIÉTÉ
        // membre) : l'usage non qualifié dans lire() prouve la cible.
        val references = session.references("fixture://Main.kt", offsetOf(text, "contenu"), true)
        assertEquals(2, references.size)
        assertTrue(references.all { it.uri == "fixture://Main.kt" })
        assertTrue(references.zipWithNext().all { (a, b) -> a.range.start < b.range.start })
        // Même preuve depuis l'USAGE.
        val sinceUsage =
            session.references("fixture://Main.kt", offsetOf(text, "contenu", numero = 1), false)
        assertEquals(1, sinceUsage.size)
        // Et le surlignage document (miroir S8 : propriété de corps).
        val highlights = session.highlightsDocument("fixture://Main.kt", offsetOf(text, "contenu"))
        assertEquals(2, highlights.size)
        assertEquals(KindHighlightingKotlin.WRITE, highlights.first().kind)
        session.close()
    }

    @Test
    fun `rename-propriété-of-constructor---déclaration-and-usage-édités-(ADR-0206)`() {
        val text =
            """
            class Boite(private val contenu: Int) {
                fun lire(): Int = contenu
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        val occurrences = session.rename("fixture://Main.kt", offsetOf(text, "contenu"))
        assertEquals(2, occurrences.size, "renommage complet du paramètre-propriété")
        assertTrue(occurrences.all { it.uri == "fixture://Main.kt" })
        session.close()
    }

    // ── prepareRename / renommage ─────────────────────────────────────

    @Test
    fun `plageRenommable---placeholder-exact-on-the-name-déclaré`() {
        val text =
            """
            class Pompe {
                fun amorcer(): Int = 1
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        val range = session.rangeRenamable("fixture://Main.kt", offsetOf(text, "amorcer"))
        assertNotNull(range)
        assertEquals("amorcer", range!!.placeholder)
        assertEquals(offsetOf(text, "amorcer"), range.range.start)
        session.close()
    }

    @Test
    fun `plageRenommable---outside-identifiant,-null-(never-deviné)`() {
        val text =
            """
            val x = "litteral"
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Curseur DANS le littéral chaîne.
        assertNull(session.rangeRenamable("fixture://Main.kt", offsetOf(text, "litteral") + 2))
        session.close()
    }

    @Test
    fun `rename---déclaration,-usages-and-import-multi-files`() {
        val bibli =
            """
            package outils

            fun triple(x: Int): Int = x * 3
            """.trimIndent()
        val caller =
            """
            package principal

            import outils.triple

            fun essai(): Int = triple(2)
            """.trimIndent()
        val session = sessionWithRoots("Biblio.kt" to bibli, "Appelant.kt" to caller)
        session.open("fixture://Biblio.kt", bibli)
        val occurrences = session.rename("fixture://Biblio.kt", offsetOf(bibli, "triple"))
        // Déclaration (Biblio) + usage + import (Appelant).
        assertEquals(3, occurrences.size)
        assertEquals(1, occurrences.count { it.uri.endsWith("Biblio.kt") })
        assertEquals(2, occurrences.count { it.uri.endsWith("Appelant.kt") })
        session.close()
    }

    @Test
    fun `rename---without-target-prouvée,-list-vide-(l'hôte-en-fait-a-error-typée)`() {
        val text =
            """
            val x = 1
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        session.open("fixture://Main.kt", text)
        // Curseur sur le littéral : rien à renommer.
        assertTrue(session.rename("fixture://Main.kt", offsetOf(text, "1")).isEmpty())
        session.close()
    }

    // ── ADR 0218 : repli Android Studio, curseur sur le MOT-CLÉ ────────

    @Test
    fun `references---cursor-on-the-word-key-fun,-the-declaration-englobante-is-visee-(ADR-0218)`() {
        val text =
            """
            fun saluer(nom: String): String = nom

            fun appel(): String = saluer("monde")
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        val uri = uriReal("Main.kt")
        session.open(uri, text)
        // Curseur sur le MOT-CLÉ `fun` de la DÉCLARATION (aucun
        // identifiant sous le curseur) — Android Studio y répond
        // Find Usages : la déclaration englobante est la cible.
        val references = session.references(uri, offsetOf(text, "fun saluer"), true)
        assertEquals(2, references.size, "déclaration + usage de saluer trouvés depuis le mot-clé fun")
        session.close()
    }

    @Test
    fun `references---cursor-on-the-word-key-class,-the-declaration-englobante-is-visee-(ADR-0218)`() {
        val text =
            """
            class Pompe {
                fun amorcer(): Int = 1
            }

            fun usage(): Pompe = Pompe()
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        val uri = uriReal("Main.kt")
        session.open(uri, text)
        val references = session.references(uri, offsetOf(text, "class Pompe"), true)
        assertEquals(
            3,
            references.size,
            "déclaration + type écrit + construction de Pompe trouvés depuis le mot-clé class",
        )
        session.close()
    }

    @Test
    fun `references---cursor-in-the-body-d'a-function,-none-target-(the-body-n'is-pas-l'en-tête)`() {
        val text =
            """
            fun saluer(): String {
                return "bonjour"
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        val uri = uriReal("Main.kt")
        session.open(uri, text)
        // Curseur sur `return` — DANS le corps : le repli ne vise PAS la
        // fonction englobante (le corps appartient aux expressions).
        assertTrue(session.references(uri, offsetOf(text, "return"), false).isEmpty())
        session.close()
    }

    // ── Tolérance ─────────────────────────────────────────────────────

    @Test
    fun `document-unknown-and-session-fermée---lists-vides,-without-exception`() {
        val session = sessionWithRoots("Main.kt" to "val x = 1")
        assertTrue(session.references("fixture://Inconnu.kt", 0, false).isEmpty())
        assertTrue(session.highlightsDocument("fixture://Inconnu.kt", 0).isEmpty())
        assertNull(session.rangeRenamable("fixture://Inconnu.kt", 0))
        assertTrue(session.rename("fixture://Inconnu.kt", 0).isEmpty())
        session.open("fixture://Main.kt", "val x = 1")
        session.close()
        assertTrue(session.references("fixture://Main.kt", 0, false).isEmpty())
        assertTrue(session.highlightsDocument("fixture://Main.kt", 0).isEmpty())
        assertNull(session.rangeRenamable("fixture://Main.kt", 0))
        assertTrue(session.rename("fixture://Main.kt", 0).isEmpty())
    }
}
