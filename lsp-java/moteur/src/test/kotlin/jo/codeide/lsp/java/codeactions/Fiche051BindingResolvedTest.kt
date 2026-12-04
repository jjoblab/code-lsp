package jo.codeide.lsp.java.codeactions

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.diagnostics.Severity
import jo.codeide.lsp.java.androidproject.ModelAndroidDerived

/**
 * Fiche 051 (AMENDÉE par la décision D6 — vague V-B3) : les classes Data
 * Binding sont RÉSOLUES avant tout build par la fabrique light (ADR 0021)
 * — le déclassement `DeclassementDatabinding` est RETIRÉ (son rôle
 * disparaît : plus d'erreur à déclasser).
 *
 * Gate environnementale (motif Fiche004) : la plateforme android.jar est
 * EXIGÉE — un binding réel référence indirectement android.view.* /
 * android.widget.* (super, champs de vues, inflate) : sans plateforme,
 * l'erreur « indirectly referenced » est le comportement documenté de la
 * fiche 028, PAS un défaut du binding light.
 */
class Fiche051BindingResolvedTest {

    private companion object {
        val MINI: Path = Path.of("src/test/resources/projetandroid/mini/app/src/main/java")

        val ANDROID_JAR: Path? =
            sequenceOf(
                System.getenv("BANC_ANDROID_LIBS")?.let { Path.of(it) },
                Path.of("../bancs/projet-android-libs"),
                Path.of("../../bancs/projet-android-libs"),
            ).firstOrNull { p -> p != null && Files.isRegularFile(p.resolve("android-34-ext12.jar")) }
                ?.resolve("android-34-ext12.jar")
    }

    /** Le moteur mini avec dataBinding ACTIVÉ + plateforme réelle. */
    private fun engineDataBinding(): JavaEngine {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!.copy(dataBinding = true)
        return JavaEngine(listOf(MINI), listOf(ANDROID_JAR!!), null, "17", null, null, contract)
    }

    @Test
    fun `l import databinding and l usage complet of binding resolvent before all build`() {
        assumeTrue(ANDROID_JAR != null, "BANC_ANDROID_LIBS absent — plateforme requise (fiche 028)")
        val engine = engineDataBinding()

        // Repro EXACT de la fiche 051 d'origine : l'import `.databinding`
        // sur un projet SANS build — désormais RÉSOLU par la fabrique.
        val source = """
            package com.exemple.mini;

            import com.exemple.mini.databinding.EcranDonneesBinding;

            public class Ecran {
                private EcranDonneesBinding binding;

                void afficher(android.view.LayoutInflater gonfle) {
                    binding = EcranDonneesBinding.inflate(gonfle);
                    binding.textTitre.setText("x");
                    binding.liaison.titre = "x";
                }
            }
        """.trimIndent()
        val errors = engine.diagnose("/com/exemple/mini/Ecran.java", source)
            .filter { it.severity == Severity.ERROR }
        assertTrue(
            errors.isEmpty(),
            "import + inflate + champs de vues + variable : tout résout avant build — erreurs réelles : $errors",
        )
    }

    @Test
    fun `a faute of frappe of binding reste a error integrale - never of downgrade`() {
        assumeTrue(ANDROID_JAR != null, "BANC_ANDROID_LIBS absent — plateforme requise (fiche 028)")
        val engine = engineDataBinding()
        val source = """
            package com.exemple.mini;

            public class EcranFautif {
                Object o = com.exemple.mini.databinding.EcranFantomeBinding.INEXISTANT;
            }
        """.trimIndent()
        val errors = engine.diagnose("/com/exemple/mini/EcranFautif.java", source)
            .filter { it.severity == Severity.ERROR }
        assertTrue(
            errors.any { error -> error.message.contains("EcranFantomeBinding") },
            "la faute de frappe reste une ERROR (l'ancien déclassement en HINT est retiré — D6)",
        )
    }

    @Test
    fun `post-build the source generee real prime on the binding light`() {
        val directory = Files.createTempDirectory("binding-anti-doublon")
        try {
            val root = Files.createDirectories(directory.resolve("com/exemple/mini/databinding"))
            Files.writeString(
                root.resolve("EcranDonneesBinding.java"),
                """
                package com.exemple.mini.databinding;
                public abstract class EcranDonneesBinding {
                    public static EcranDonneesBinding inflate(android.view.LayoutInflater i) { return null; }
                }
                """.trimIndent(),
            )
            val contract = ModelAndroidDerived.derive(listOf(MINI))!!.copy(dataBinding = true)
            val engine = JavaEngine(listOf(directory), emptyList(), null, "17", null, null, contract)
            val location = engine.typeIndex().find("com.exemple.mini.databinding.EcranDonneesBinding")
            assertTrue(
                location is jo.codeide.lsp.java.classpath.EnvironmentNames.Location.Source,
                "le binding généré du build passé gagne sur le light",
            )
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
