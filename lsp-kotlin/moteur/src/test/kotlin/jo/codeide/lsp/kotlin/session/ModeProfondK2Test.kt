// CodeIDE — tests du MODE PROFOND K2 optionnel (module :kotlin, vague
// V-H — ADR 0124 option 2 : le processus déporté en germe ; ADR 0122 :
// la provenance `palier 3`). Code NEUF jjoblab (clean-room — le service
// est DÉSACTIVÉ par défaut : jamais sur le chemin de frappe, le repli
// palier 1/2 est immédiat ; l'oracle du banc (kotlin-compiler-embeddable
// en classpath de TEST SEULEMENT) sert la vérification).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * La vague V-H — le mode profond K2 optionnel (ADR 0124 option 2) :
 * désactivé par défaut, activation par l'utilisateur, provenance
 * `palier 3`, repli immédiat, l'oracle du banc en service.
 */
class ModeProfondK2Test {

    /** La racine temporaire des fichiers de test. */
    @org.junit.jupiter.api.io.TempDir
    lateinit var root: Path

    // ── Le drapeau : désactivé par défaut, repli immédiat ────────────

    @Test
    fun `flag---désactivé-per-default,-fallback-step-1-2-immédiat`() {
        val mode = ModeProfondK2()
        assertEquals(false, mode.isActive(), "désactivé par défaut (jamais sur le chemin de frappe)")
        // Éteint : erreursProfondes rend `null` (le palier 1/2 reprend).
        val file = root.resolve("demo.kt").toFile()
        Files.writeString(file.toPath(), "fun demo() = inconnu()\n")
        assertNull(
            mode.errorsProfondes(file, emptyList()),
            "service éteint : `null` (repli palier 1/2 immédiat, CI inchangée)",
        )
    }

    @Test
    fun `flag---activation-per-l'user-then-désactivation`() {
        val mode = ModeProfondK2()
        mode.activate()
        assertEquals(true, mode.isActive(), "l'activation est l'acte de l'utilisateur")
        mode.deactivate()
        assertEquals(false, mode.isActive(), "la désactivation est immédiate (repli)")
    }

    // ── L'oracle du banc en service (provenance palier 3) ────────────

    @Test
    fun `oracle---all-errors-of-compiler-véritable-portent-the-provenance`() {
        // L'oracle exige kotlin-compiler-embeddable au classpath de TEST
        // (miroir du banc BancFideliteK2Test) : le sous-processus l'emprunte.
        val ancre = try {
            Class.forName("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
        if (!ancre) {
            // Le compilateur n'est pas au classpath (CI sans la dépendance
            // de test) : le service rend VIDE en repli honnête (D3).
            return
        }
        val mode = ModeProfondK2()
        mode.activate()
        // Un fichier avec une référence NON RÉSOLUE : l'oracle K2 la voit.
        val file = root.resolve("profond.kt").toFile()
        Files.writeString(file.toPath(), "fun demo() = introuvable()\n")
        val errors = mode.errorsProfondes(file, emptyList())
        assertNotNull(errors, "service actif : la réponse existe (palier 3)")
        assertTrue(
            errors.any { it.line == 1 && "introuvable" in it.message },
            "l'oracle voit la référence introuvable : $errors",
        )
        // La PROVENANCE : chaque erreur porte « palier 3 » (ADR 0122 —
        // jamais une réponse du palier 3 ne se fait passer pour 1/2).
        assertTrue(
            errors.all { it.provenance == "palier 3" },
            "la provenance est étiquetée palier 3 : ${errors.map { it.provenance }}",
        )
        mode.deactivate()
    }

    @Test
    fun `oracle---un-file-sain-ne-produit-none-error`() {
        val ancre = try {
            Class.forName("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
        if (!ancre) return
        val mode = ModeProfondK2()
        mode.activate()
        val file = root.resolve("sain.kt").toFile()
        Files.writeString(file.toPath(), "fun demo(): Int = 1\n")
        val errors = mode.errorsProfondes(file, emptyList())
        assertNotNull(errors, "service actif : la réponse existe")
        assertTrue(
            errors.none { it.line == 1 },
            "un fichier sain ne produit aucune erreur ligne 1 : $errors",
        )
        mode.deactivate()
    }

    // ── L'échec du processus déporté n'est jamais une erreur moteur ──

    @Test
    fun `tolérance---un-failure-of-processus-is-un-fallback-quiet`() {
        val ancre = try {
            Class.forName("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
        if (!ancre) return
        val mode = ModeProfondK2()
        mode.activate()
        // Un fichier ILLISIBLE (qui n'existe pas) : le processus déporté
        // échoue — le service rend VIDE (jamais d'exception vers
        // l'appelant, D3 : le palier 1/2 reprend).
        val errors = mode.errorsProfondes(root.resolve("absent.kt").toFile(), emptyList())
        assertNotNull(errors, "la réponse existe (vide — repli honnête)")
        assertTrue(errors.isEmpty(), "un échec du processus déporté est un repli silencieux")
        mode.deactivate()
    }
}
