package jo.lspxml.corpus

import jo.lspxml.parse.ParseurXml
import jo.lspxml.rules.KindDocument
import jo.lspxml.rules.ReglesStructure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Suite corpus LayoutLib (XE1, LSP_XML.md §7 — « les 50 layouts de
 * validation deviennent fixtures partagées ») : TOUT fichier `.xml` du
 * dépôt frère LayoutLib est analysé par le parseur tolérant —
 * - AUCUNE exception (tolérance X1 — le parseur ne lève jamais) ;
 * - les fichiers SAINS ne produisent AUCUN recouvrement de parseur
 *   (balise non fermée, fermante incohérente…) : le corpus est la
 *   preuve du REJET ZÉRO sur du XML réel d'Android ;
 * - les règles de structure tournent sur l'arbre (garde anti-crash ;
 *   les fixtures de LayoutLib portent des layouts que aapt accepte —
 *   les diagnostics RÈGLES, eux, peuvent exister et sont seulement
 *   comptés, jamais échoués : ce corpus éprouve le PARSEUR).
 *
 * Auto-skip honnête (patron PariteCorpusDepotTest) : dépôt frère
 * absent (CI sans LayoutLib) → la suite se saute EXPLICITEMENT ;
 * `-Dcorpus.racine=…` force la racine.
 */
class CorpusLayoutLibTest {
    private val parseur = ParseurXml()

    /**
     * Exemption detekt ciblée (règle 16) : ReturnCount — remontée par
     * niveaux avec sortie ANTICIPÉE au frère trouvé, un return unique
     * noierait la convention dossier.
     */
    @Suppress("ReturnCount")
    private fun rootCorpus(): File? {
        System.getProperty("corpus.racine")?.let { return File(it) }
        // Remontée depuis le répertoire de travail du test (lsp/xml)
        // jusqu'au frère LayoutLib (convention sandbox/CI, §7).
        var current: File? = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            val directory = current ?: return null
            val parent = directory.parentFile ?: return null
            val frere = File(parent, "LayoutLib")
            if (frere.isDirectory) return frere
            current = parent
        }
        return null
    }

    private fun filesCorpus(root: File): List<File> {
        val exclus = setOf("build", ".git", ".gradle")
        val result = mutableListOf<File>()
        fun traverse(directory: File) {
            val children = directory.listFiles() ?: return
            for (child in children.sortedBy { it.name }) {
                when {
                    child.isDirectory -> if (child.name !in exclus) traverse(child)
                    child.isFile && child.extension.equals("xml", ignoreCase = true) -> result.add(child)
                }
            }
        }
        traverse(root)
        return result.sortedBy { it.relativeTo(root).path }
    }

    @Test
    fun `all the corpus LayoutLib — zero recouvrement of parseur`() {
        val root = rootCorpus()
        assumeTrue("dépôt LayoutLib absent — suite sautée honnêtement", root != null)
        val files = filesCorpus(root!!)
        assumeTrue("corpus vide — suite sautée honnêtement", files.isNotEmpty())
        assertTrue("corpus significatif (50+ fichiers), trouvé : ${files.size}", files.size >= 50)

        var analyses = 0
        val recouvrements = mutableListOf<String>()
        for (file in files) {
            val text = file.readText()
            // Tolérance X1 : l'analyse ne lève JAMAIS — aucune try
            // nécessaire, une exception est un ÉCHEC du test.
            val document = parseur.analyze(text)
            analyses += 1
            document.recuperations.forEach { recouvrement ->
                recouvrements.add("${file.name} : ${recouvrement.code} — ${recouvrement.message}")
            }
            // Les règles tournent (garde anti-crash sur tout le corpus).
            ReglesStructure.diagnose(document, KindDocument.sinceUri(file.path))
        }
        assertEquals(
            "le corpus LayoutLib est du XML VALIDE — recouvrements inattendus :\n" +
                recouvrements.joinToString("\n"),
            0,
            recouvrements.size,
        )
        assertTrue("corpus analysé intégralement : $analyses", analyses == files.size)
    }

    @Test
    fun `budget of re-parse — corpus integral sub the second`() {
        val root = rootCorpus()
        assumeTrue("dépôt LayoutLib absent — suite sautée honnêtement", root != null)
        val files = filesCorpus(root!!)
        assumeTrue("corpus vide — suite sautée honnêtement", files.isNotEmpty())
        val texts = files.map { it.readText() }
        // Deux passages (froid + chaud) — le budget cadrage §6 est
        // < 10 ms par édition de 1 500 lignes : le corpus entier (des
        // dizaines de fichiers) doit rester de l'ordre de la seconde.
        val start = System.nanoTime()
        repeat(2) {
            texts.forEach { parseur.analyze(it) }
        }
        val duration = (System.nanoTime() - start) / 1_000_000
        assertTrue(
            "corpus (${files.size} fichiers) re-parsé 2x en ${duration} ms — budget cadrage §6",
            duration < 5_000,
        )
    }
}
