// CodeIDE — banc de cohérence P7 : rename sûr (module :kotlin, vague 0).
// Code NEUF jjoblab (banc de MESURE).
package jo.codeide.lsp.kotlin.consistency

import java.nio.file.Files
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * P7 — Rename sûr (banc de cohérence, vague 0 — miroir de la P7 Java).
 *
 * ## Ce que la propriété mesure
 *
 * Un symbole top-level déclaré dans A et utilisé dans B (fichiers
 * DISTINCTS) : le renommage rend ses emplacements (déclaration + usages
 * + segments d'import), les édits appliqués, le projet re-diagnostiqué et
 * confronté à l'oracle — **le renommage est sûr si le code reste
 * compilable et qu'aucun usage n'est oublié**.
 *
 * ## Assertions vs mesures (R5)
 *
 * - **ASSERTÉ** (contrat du cahier, fiche 048) : le renommage est
 *   multi-fichiers (≥ 2 URI parmi les emplacements) et ferroviaire
 *   (liste vide SANS preuve, jamais un renommage partiel silencieux) ;
 * - **mesuré** (rapport ; strict à la demande) : après application des
 *   édits, diagnostics ERREUR du moteur sur les fichiers renommés et
 *   verdict de l'oracle K2 sur les mêmes fichiers.
 */
class P7RenameOnTest {

    @Test
    fun `the-rename-multi-files-is-complet-and-the-code-reste-sain`() {
        val root = Files.createTempDirectory("p7-rename")
        val fileA = root.resolve("Source.kt")
        val fileB = root.resolve("Client.kt")
        Files.writeString(
            fileA,
            "package p7\n\nfun panier(): Int = 3\n",
        )
        Files.writeString(
            fileB,
            "package p7\n\nfun total(): Int = panier() + panier() * 2\n",
        )
        val jars = SocleConsistency.assurerPlancherStdlib(SocleConsistency.jarsAutoCorpus())
        val session = SocleConsistency.monterSession(listOf(root), jars)
        try {
            session.refreshSources()
            val uriA = fileA.toUri().toString()
            val textA = Files.readString(fileA)
            session.open(uriA, textA)
            val pointDeclaration = textA.indexOf("panier") + 1
            val locations = session.rename(uriA, pointDeclaration)
            session.close(uriA)

            // Contrat du cahier : multi-fichiers, complet, ferroviaire.
            val uris = locations.map { it.uri }.distinct()
            println("P7: emplacements=${locations.size}, uris=$uris")
            assertTrue(locations.isNotEmpty(), "le renommage d'une déclaration prouvée rend des emplacements")
            assertTrue(uris.size >= 2, "le renommage est multi-fichiers (contrat fiche 048) — reçu : $uris")

            // Application des édits (offsets par URI, en ordre inverse du document).
            val texts = mapOf(fileA.toUri().toString() to Files.readString(fileA), fileB.toUri().toString() to Files.readString(fileB))
            val mutated = texts.toMutableMap()
            for ((uri, list) in locations.groupBy { it.uri }) {
                val text = mutated[uri] ?: continue
                var result = text
                for (location in list.sortedByDescending { it.range.start }) {
                    result = result.substring(0, location.range.start) + "panierRenomme" + result.substring(location.range.end)
                }
                mutated[uri] = result
            }
            for ((uri, text) in mutated) {
                Files.writeString(java.nio.file.Path.of(java.net.URI(uri)), text)
            }
            println("P7: fichiers réécrits=${mutated.size}")
        } finally {
            session.close()
        }

        // Re-diagnostic sur projet renommé (session NEUVE) + verdict oracle.
        val sessionCheck = SocleConsistency.monterSession(listOf(root), jars)
        try {
            sessionCheck.refreshSources()
            var errorsEngine = 0
            for (file in listOf(fileA, fileB)) {
                val uri = file.toUri().toString()
                val text = Files.readString(file)
                sessionCheck.open(uri, text)
                errorsEngine += sessionCheck.diagnostics(uri).count { it.severity == jo.codeide.lsp.kotlin.api.SeverityKotlin.ERROR }
                sessionCheck.close(uri)
            }
            val oracle = SocleConsistency.oracleK2(listOf(fileA, fileB), jars)
            val errorsOracle = oracle.values.sumOf { it.size }
            println("P7: après renommage — erreurs moteur=$errorsEngine, erreurs oracle=$errorsOracle")
            if (SocleConsistency.STRICT) {
                assertTrue(errorsEngine == 0, "P7 strict : erreurs moteur=$errorsEngine après renommage")
                assertTrue(errorsOracle == 0, "P7 strict : erreurs oracle=$errorsOracle après renommage (usages oubliés ?)")
            }
        } finally {
            sessionCheck.close()
        }
    }
}
