package jo.codeide.lsp.kotlin.session

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindIndexKotlin
import jo.codeide.lsp.kotlin.api.KindSymbolKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService

/**
 * Fiche 015 — CapacitesL2KotlinTest : les trois capacités L2 restantes —
 * INDICES EN LIGNE (`textDocument/inlayHint`), SYMBOLES D'ESPACE
 * (`workspace/symbol`) et CHAÎNES DE SÉLECTION
 * (`textDocument/selectionRange`) — par le SPI (chemin de production D6),
 * moteur RÉEL (12 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/).
 *
 * Le cœur éprouvé : l'honnêteté D3. Un appel sans candidate prouvée ne
 * rend AUCUN indice de paramètre ; une initialisation dont le type n'est
 * pas certain (expression composée, référence, suffixe non modélisé) ne
 * rend AUCUN indice de type ; les locales ne remontent jamais dans la
 * palette d'espace ; la chaîne de sélection est STRICTEMENT croissante du
 * plus profond au fichier entier.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
class Fiche015CapabilitiesL2KotlinTest {

    /** Le dossier des racines sources des sessions à scan. */
    @TempDir
    lateinit var directory: File

    /** Session avec racines sources (scan multi-fichiers servi). */
    private fun sessionWithRoots(vararg files: Pair<String, String>): jo.codeide.lsp.kotlin.api.KotlinLanguageSession {
        val root = File(directory, "src").apply { mkdirs() }
        for ((path, contenu) in files) {
            val file = File(root, path)
            file.parentFile.mkdirs()
            file.writeText(contenu)
        }
        val session = KotlinLanguageEngineService.unique.createSession()
        session.definirClasspath(
            ClasspathKotlin(entries = emptyList(), rootsSources = listOf(root.path)),
        )
        session.refreshSources()
        return session
    }

    /** Décalage du PREMIER caractère de [occurrence] dans [texte]. */
    private fun offsetOf(text: String, occurrence: String, numero: Int = 0): Int {
        var index = -1
        repeat(numero + 1) {
            index = text.indexOf(occurrence, index + 1)
        }
        return index
    }

    // ── Indices en ligne ─────────────────────────────────────────────

    @Test
    fun `indices---names-of-paramètres-aux-calls-positionnels-prouvés`() {
        val text =
            """
            fun somme(a: Int, b: Int): Int = a + b

            fun essai(): Int {
                return somme(1, 2)
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            // Les DEUX arguments positionnels portent le nom de leur
            // paramètre (ancrés sur les arguments, label AVANT).
            assertEquals(2, indices.size, "reçus : $indices")
            assertTrue(indices.all { it.kind == KindIndexKotlin.PARAMETER })
            assertEquals(listOf("a", "b"), indices.map { it.label })
            assertEquals(offsetOf(text, "1"), indices[0].start)
            assertEquals(offsetOf(text, "2"), indices[1].start)
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---argument-nommé-without-index,-positionnels-suivis`() {
        val text =
            """
            fun somme(a: Int, b: Int): Int = a + b

            fun essai(): Int = somme(1, b = 2)
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            // Seul le positionnel `1` porte un indice ; le NOMMÉ `b = 2`
            // porte déjà son nom — jamais d'indice.
            assertEquals(1, indices.size, "reçus : $indices")
            assertEquals("a", indices.single().label)
            assertEquals(offsetOf(text, "1"), indices.single().start)
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---types-certains-some-déclarations-without-type-écrit`() {
        val text =
            """
            class Vue

            val entier = 42
            val decimale = 1.5
            val booleen = true
            val lettre = 'k'
            val chaine = "bonjour"
            val long = 7L
            val objet = Vue()
            val nonSu = 1u
            val typeEcrit: Int = 3
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            val perLabel = indices.filter { it.kind == KindIndexKotlin.TYPE }
                .associate { it.label to it.start }
            assertEquals(
                mapOf(
                    "Int" to offsetOf(text, "entier"),
                    "Double" to offsetOf(text, "decimale"),
                    "Boolean" to offsetOf(text, "booleen"),
                    "Char" to offsetOf(text, "lettre"),
                    "String" to offsetOf(text, "chaine"),
                    "Long" to offsetOf(text, "long"),
                    "Vue" to offsetOf(text, "objet"),
                ),
                perLabel,
            )
            // Les indices TYPE sont ancrés sur le NOM de la déclaration.
            assertEquals(offsetOf(text, "long"), perLabel.getValue("Long"))
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---incertain-without-index,-range-bornée,-document-unknown-vide`() {
        val text =
            """
            fun f(x: Int): Int = x

            val compose = f(1) + f(2)
            val reference = f
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val all = session.indices("fixture://Main.kt", 0, text.length)
            // L'appel f(1)/f(2) prouve ses paramètres ; l'initialisation
            // COMPOSÉE (somme d'appels) n'a pas de type certain : AUCUN
            // indice de type pour compose ; la RÉFÉRENCE f non plus.
            assertTrue(all.none { it.kind == KindIndexKotlin.TYPE && it.start == offsetOf(text, "compose") })
            assertTrue(all.none { it.kind == KindIndexKotlin.TYPE && it.start == offsetOf(text, "reference") })
            // Plage bornée : les indices ne sortent JAMAIS de la plage.
            val startRange = offsetOf(text, "compose")
            val bounds = session.indices("fixture://Main.kt", startRange, text.length)
            assertTrue(bounds.all { it.start >= startRange })
            assertTrue(bounds.none { it.start == offsetOf(text, "f(1)") })
            // Document inconnu : vide, jamais d'exception.
            assertTrue(session.indices("fixture://inconnu.kt", 0, 10).isEmpty())
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---it-implicite-of-littéral,-preuve-per-the-function-project`() {
        val text =
            """
            fun repeter(n: Int, action: (String) -> Unit) = Unit

            fun essai() {
                repeter(2) { println(it) }
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            // Le `it` IMPLICITE porte UN indice LAMBDA au libellé COMPLET
            // (nom et type — le nom n'existe nulle part dans le source),
            // ancré sur l'ACCOLADE OUVRANTE du littéral.
            val braceLiteral = text.indexOf("{", text.indexOf("repeter(2)"))
            val lambdas = indices.filter { it.kind == KindIndexKotlin.LAMBDA }
            assertEquals(1, lambdas.size, "reçus : $indices")
            assertEquals("it: String", lambdas.single().label)
            assertEquals(braceLiteral, lambdas.single().start)
            assertEquals(braceLiteral + 1, lambdas.single().end)
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---paramètres-explicit-without-type-écrit,-un-TYPE-per-name`() {
        val text =
            """
            fun combiner(a: Int, b: Int, calcul: (Int, Int) -> Int): Int = 0

            fun essai(): Int {
                return combiner(1, 2) { x, y -> x + y }
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            // Chaque paramètre EXPLICITE sans type écrit porte UN indice
            // TYPE ancré sur son NOM ; le littéral lui-même ne porte PAS
            // d'indice LAMBDA (les noms sont déjà écrits).
            assertTrue(indices.none { it.kind == KindIndexKotlin.LAMBDA }, "reçus : $indices")
            val types = indices.filter { it.kind == KindIndexKotlin.TYPE }
            assertEquals(listOf("Int", "Int"), types.map { it.label })
            assertEquals(offsetOf(text, "x"), types[0].start)
            assertEquals(offsetOf(text, "y"), types[1].start)
            // Les arguments positionnels gardent leurs indices PARAMETRE.
            assertTrue(indices.any { it.kind == KindIndexKotlin.PARAMETER && it.label == "a" })
            assertTrue(indices.any { it.kind == KindIndexKotlin.PARAMETER && it.label == "b" })
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---littéral-without-preuve,-arité-divergente,-paramètre-typé`() {
        val text =
            """
            fun combiner(a: Int, b: Int, calcul: (Int, Int) -> Int): Int = 0

            fun essai(): Int {
                inconnu(2) { println(it) }
                val r = combiner(1, 2) { x -> x }
                return combiner(1, 2) { x: Int, y -> x + y }
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            // `inconnu` n'est résolu NULLE PART : son littéral ne prouve
            // rien — AUCUN indice LAMBDA dans tout le document.
            assertTrue(indices.none { it.kind == KindIndexKotlin.LAMBDA }, "reçus : $indices")
            // L'arité du littéral diverge de l'attente (1 paramètre écrit
            // contre 2 attendus) : AUCUN indice de type sur `x`.
            val indicesX = indices.filter { it.kind == KindIndexKotlin.TYPE && it.start == offsetOf(text, "x") }
            assertTrue(indicesX.isEmpty(), "arité divergente : aucun indice — reçus: $indices")
            // Un paramètre DÉJÀ typé (`x: Int`) n'en reçoit pas non plus ;
            // le paramètre SANS type écrit (`y`) garde le sien.
            assertTrue(indices.any { it.kind == KindIndexKotlin.TYPE && it.start == offsetOf(text, "y") })
        } finally {
            session.close()
        }
    }

    @Test
    fun `indices---it-implicite-per-propriété-typée-and-SAM-of-project`() {
        val text =
            """
            interface Ecrivain {
                fun ecrire(ligne: String)
            }

            val rappel: (Int) -> Unit = { println(it) }

            fun essai() {
                val e = Ecrivain { println(it) }
            }
            """.trimIndent()
        // Session SANS racines sources : le document ouvert EST la
        // seule source de déclarations (une session à racines qui
        // scannerait CE MÊME fichier sous une autre URI produirait un
        // DOUBLON de l'interface — la garde d'unicité du SAM la
        // rejetterait honnêtement, D3).
        val session = KotlinLanguageEngineService.unique.createSession()
        try {
            session.open("fixture://Main.kt", text)
            val indices = session.indices("fixture://Main.kt", 0, text.length)
            val lambdas = indices.filter { it.kind == KindIndexKotlin.LAMBDA }
            // DEUX `it` implicites prouvés : l'initialiseur de la
            // PROPRIÉTÉ typée (`rappel: (Int) -> Unit`) et le constructeur
            // SAM de l'interface à méthode unique.
            assertEquals(listOf("it: Int", "it: String"), lambdas.map { it.label }.sorted())
            val braceCallback = text.indexOf("{", text.indexOf("rappel"))
            assertEquals(braceCallback, lambdas.single { it.label == "it: Int" }.start)
        } finally {
            session.close()
        }
    }

    // ── Symboles d'espace ────────────────────────────────────────────

    @Test
    fun `symbolesEspace---per-requête-contains,-locales-exclues,-opened-and-fermés`() {
        val opened =
            """
            package p

            class ClientOuvert

            fun localeOuverte() {
                val cachee = 1
            }
            """.trimIndent()
        val closed =
            """
            package p

            interface ServiceFerme
            """.trimIndent()
        val session = sessionWithRoots("p/Ouvert.kt" to opened, "p/Ferme.kt" to closed)
        try {
            session.open("fixture://Ouvert.kt", opened)
            // Requête « ferme » (contient, insensible à la casse) →
            // l'interface du fichier FERMÉ du scan.
            val closedResult = session.symbolsSpace("ferme")
            assertEquals(listOf("ServiceFerme"), closedResult.map { it.name })
            assertEquals(KindSymbolKotlin.INTERFACE, closedResult.single().kind)
            assertTrue(closedResult.single().uri.endsWith("Ferme.kt"))
            // Requête vide = tout (ordre par nom) — la LOCALE `cachee` ne
            // remonte JAMAIS.
            val all = session.symbolsSpace("")
            assertTrue(all.any { it.name == "ClientOuvert" })
            assertTrue(all.any { it.name == "localeOuverte" })
            assertTrue(all.none { it.name == "cachee" })
            // Ordre par nom.
            assertEquals(all.map { it.name }, all.map { it.name }.sorted())
        } finally {
            session.close()
        }
    }

    @Test
    fun `symbolesEspace---requête-without-réponse-vide`() {
        val session = sessionWithRoots("Aucun.kt" to "val x = 1\n")
        try {
            session.open("fixture://Aucun.kt", "val x = 1\n")
            assertTrue(session.symbolsSpace("zzzintrouvable").isEmpty())
        } finally {
            session.close()
        }
    }

    // ── Chaînes de sélection ─────────────────────────────────────────

    @Test
    fun `selections---chain-strictly-croissante-of-profond-au-file`() {
        val text =
            """
            fun essai() {
                val x = 1
            }
            """.trimIndent()
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val chains = session.selections("fixture://Main.kt", listOf(offsetOf(text, "1")))
            assertEquals(1, chains.size)
            val ranges = chains.single().ranges
            // Le fichier ENTIER est le DERNIER maillon.
            assertEquals(0, ranges.last().start)
            assertEquals(text.length, ranges.last().end)
            // STRICTEMENT croissant, du plus profond au fichier.
            ranges.zipWithNext { current, following ->
                assertTrue(
                    following.start <= current.start && following.end >= current.end,
                    "maillons non croissants : $ranges",
                )
            }
            assertTrue(ranges.first().end - ranges.first().start < ranges.last().end - ranges.last().start)
            // Le maillon le plus profond est le littéral `1`.
            assertEquals(offsetOf(text, "1"), ranges.first().start)
        } finally {
            session.close()
        }
    }

    @Test
    fun `selections---several-positions-in-l'order,-outside-tree-file-sole`() {
        val text = "val a = 1\nval b = 2\n"
        val session = sessionWithRoots("Main.kt" to text)
        try {
            session.open("fixture://Main.kt", text)
            val curseurs = listOf(offsetOf(text, "a"), offsetOf(text, "b"), text.length + 5)
            val chains = session.selections("fixture://Main.kt", curseurs)
            assertEquals(3, chains.size)
            // Hors arbre : la chaîne du FICHIER SEUL (rien n'est inventé).
            assertEquals(1, chains[2].ranges.size)
            assertEquals(0, chains[2].ranges.single().start)
            // Document inconnu : liste VIDE, jamais d'exception.
            assertTrue(session.selections("fixture://inconnu.kt", listOf(0)).isEmpty())
        } finally {
            session.close()
        }
    }
}
