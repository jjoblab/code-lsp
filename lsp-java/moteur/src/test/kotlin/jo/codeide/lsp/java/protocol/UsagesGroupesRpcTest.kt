package jo.codeide.lsp.java.protocol

import jo.codeide.lsp.java.diagnostics.TextRange
import jo.codeide.lsp.java.navigation.Usage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Le regroupement d'usages par fichier + le plafond honnête (vague V-E —
 * ADR 0028 (e)/R1) : la fonction pure [grouperUsages] porte les
 * invariants du RPC `textDocument/usagesGroupes` SANS serveur :
 *
 *  - un groupe par fichier porteur, ordre de PREMIÈRE APPARITION de la
 *    liste triée (chemin, offset) — l'ordre du moteur ;
 *  - le TOTAL est EXACT même quand le plafond écarte des usages (jamais
 *    de troncature silencieuse : `rendus`, `plafond` et `tronque`
 *    l'annoncent) ;
 *  - plafond ≤ 0 : réponse vide mais total exact ;
 *  - la troncature garde les PREMIERS usages de l'ordre trié.
 */
class UsagesGroupesRpcTest {

    /** Un usage de test (chemin, offset, déclaration ?). */
    private fun usage(path: String, offset: Int, declaration: Boolean = false) =
        Usage(path, TextRange(offset, offset + 1), declaration)

    /** regroupement_ordre — groupes par première apparition, offsets croissants. */
    @Test
    fun groupingPerFileOrderFirstAppearance() {
        val usages = listOf(
            usage("/demo/A.java", 10),
            usage("/demo/A.java", 5, declaration = true),
            usage("/demo/B.java", 3),
            usage("/demo/A.java", 20),
        )
        val response = groupUsages(usages, cap = 100)

        assertEquals(4, response.total, "le total exact")
        assertEquals(4, response.rendered, "tout est rendu sous le plafond")
        assertFalse(response.tronque, "aucune troncature")
        assertEquals(listOf("/demo/A.java", "/demo/B.java"), response.groupes.map { it.path }, "ordre de première apparition")

        val groupeA = response.groupes[0]
        assertEquals(3, groupeA.usages.size, "les 3 occurrences de A.java")
        assertEquals(listOf(10, 5, 20), groupeA.usages.map { it.start }, "l'ordre des offsets de l'entrée est conservé")
        assertTrue(groupeA.usages[1].isDeclaration, "le drapeau déclaration est reporté")
        assertEquals(1, response.groupes[1].usages.size, "l'occurrence de B.java")
    }

    /** plafond_tronque — les PREMIERS de l'ordre trié sont rendus, le total reste exact. */
    @Test
    fun capTronqueAndAnnounced() {
        val usages = listOf(
            usage("/demo/A.java", 1, declaration = true),
            usage("/demo/A.java", 2),
            usage("/demo/A.java", 3),
            usage("/demo/B.java", 4),
            usage("/demo/B.java", 5),
        )
        val response = groupUsages(usages, cap = 3)

        assertEquals(5, response.total, "le TOTAL EXACT, jamais plafonné")
        assertEquals(3, response.rendered, "seuls les 3 premiers sont rendus")
        assertEquals(3, response.cap, "le plafond appliqué est annoncé")
        assertTrue(response.tronque, "la troncature est SIGNALÉE (jamais silencieuse)")
        assertEquals(1, response.groupes.size, "seul A.java est rendu (premier de l'ordre trié)")
        assertEquals(listOf(1, 2, 3), response.groupes[0].usages.map { it.start }, "les premiers offsets de l'ordre")
    }

    /** plafond_nul — réponse vide mais total exact (le plafond 0 ne ment pas). */
    @Test
    fun capNulVideMaisTotalExact() {
        val usages = listOf(usage("/demo/A.java", 1), usage("/demo/B.java", 2))
        val response = groupUsages(usages, cap = 0)

        assertEquals(2, response.total, "le total reste exact")
        assertEquals(0, response.rendered, "rien n'est rendu")
        assertTrue(response.tronque, "la troncature est signalée")
        assertTrue(response.groupes.isEmpty(), "aucun groupe")
    }

    /** entrée_vide — la vue vide honnête (convention I9). */
    @Test
    fun emptyEntryEmptyViewHonest() {
        val response = groupUsages(emptyList(), cap = CAP_USAGES_RENDERED)
        assertEquals(0, response.total)
        assertEquals(0, response.rendered)
        assertFalse(response.tronque)
        assertTrue(response.groupes.isEmpty())
        assertEquals(CAP_USAGES_RENDERED, response.cap, "le plafond constant du serveur est annoncé tel quel")
    }
}
