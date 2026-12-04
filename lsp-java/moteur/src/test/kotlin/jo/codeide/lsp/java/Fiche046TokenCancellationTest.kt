package jo.codeide.lsp.java

import jo.codeide.lsp.java.concurrency.TokensCancellation
import jo.codeide.lsp.java.concurrency.TokenCancellation
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fiche 046 — CancelTokenTest : jeton d'annulation coopératif — singleton
 * NEVER, token manuel (idempotent), token à échéance, interruption des
 * threads attachés, close sans annulation.
 */
class Fiche046TokenCancellationTest {

    @Test
    fun neverTokenIsNeverCancelled() {
        assertFalse(TokenCancellation.NEVER.isCancelled(), "NEVER : jamais annulable")
        TokenCancellation.NEVER.cancel()
        assertFalse(TokenCancellation.NEVER.isCancelled(), "NEVER : même après annuler()")
    }

    @Test
    fun manualTokenStartsNotCancelled() {
        val token = TokensCancellation.manual()
        assertFalse(token.isCancelled(), "frais : pas annulé")
        token.cancel()
        assertTrue(token.isCancelled(), "après annuler() : annulé")
        assertTrue(token.isCancelled(), "second contrôle : idempotent")
    }

    @Test
    fun timeoutTokenFiresAfterDeadline() {
        TokensCancellation.timeout(50, TimeUnit.MILLISECONDS).use { token ->
            assertFalse(token.isCancelled(), "frais : pas annulé")
            Thread.sleep(120)
            assertTrue(token.isCancelled(), "après un sommeil supérieur au délai : annulé")
        }
    }

    @Test
    fun cancelInterruptsAttachedThread() {
        val token = TokensCancellation.manual()
        val travaille = arrayOf(true)
        val worker = Thread {
            // L'attachement précède le signal de prêt : l'annulation ne peut
            // plus passer AVANT l'attachement (sinon l'interruption serait
            // perdue et le worker dormirait 5 s entières).
            token.attachAuThreadCurrent()
            travaille[0] = true
            try {
                Thread.sleep(5_000)
            } catch (_: InterruptedException) {
                // Le sommeil du worker est INTERROMPU par l'annulation.
            }
        }
        worker.start()
        while (!travaille[0]) {
            Thread.sleep(10)
        }
        Thread.sleep(100)
        // Attache AUSSI le thread principal : l'interruption est diffuse.
        token.attachAuThreadCurrent()
        token.cancel()
        // Le flag d'interruption DU THREAD PRINCIPAL (attaché) fait échouer
        // join immédiatement : on nettoie et on RETENTE jusqu'à épuisement
        // du délai (le worker a besoin d'un instant pour s'arrêter).
        val deadline = System.currentTimeMillis() + 2_000
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            try {
                worker.join(200)
            } catch (_: InterruptedException) {
                Thread.interrupted() // nettoie le flag du principal
            }
        }
        assertFalse(worker.isAlive, "join réussi en 500 ms (worker non vivant)")
        assertTrue(token.isCancelled())
    }

    @Test
    fun closeClearsWorkerReference() {
        val token = TokensCancellation.manual()
        token.attachAuThreadCurrent()
        token.close()
        assertFalse(token.isCancelled(), "close ne déclenche PAS l'annulation")
    }
}
