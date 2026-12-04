package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * P2 — Idempotence et stabilité des diagnostics (prompt §4.3, écart G-002).
 *
 * **Propriétés** :
 *  - (a) déterminisme : un moteur NEUF diagnostique deux fois la même source
 *    exactement de la même façon (froid/froid) ;
 *  - (b) chaud/froid : un moteur ayant un HISTORIQUE d'éditions rend, sur la
 *    source finale, les mêmes diagnostics qu'un moteur neuf (le mémo ne doit
 *    rien changer au fond) ;
 *  - (c) neutralité des blancs/commentaires : insérer un commentaire ou des
 *    espaces ne change PAS les diagnostics (hors décalage des plages).
 *
 * **Mode** : (a) est asserté dur (déterminisme fondamental) ; (b) est mesuré
 * (c'est la même propriété que P1 côté mémo) ; (c) est asserté dur sur
 * l'empreinte hors plages + le décalage exact des plages.
 */
class P2IdempotenceStabilityTest {

    private val source = """
        package app;

        import java.util.ArrayList;
        import java.util.List;

        public class Carnet {
            private List<String> pages = new ArrayList<>();

            void ecrire(String ligne) {
                pages.add(ligne);
            }
        }
    """.trimIndent()

    @Test
    fun `determinisme a cold`() {
        val first = SocleConsistency.witnessNeuf().diagnose("/app/Carnet.java", source)
        val second = SocleConsistency.witnessNeuf().diagnose("/app/Carnet.java", source)
        assertEquals(
            first.map(SocleConsistency::fingerprint),
            second.map(SocleConsistency::fingerprint),
            "deux moteurs neufs doivent rendre exactement les mêmes diagnostics",
        )
    }

    @Test
    fun `hot contre cold after history`() {
        val report = SocleConsistency.Report("P2", "stabilité chaud/froid après historique d'éditions")
        val engine = JavaEngine()

        // Historique : quelques éditions confinées puis retour à la source d'origine.
        val variants = listOf(
            source.replace("pages.add(ligne);", "pages.add(ligne.trim());"),
            source.replace("void ecrire(String ligne) {", "void ecrire(final String ligne) {"),
            source,
        )
        variants.forEach { variant ->
            engine.diagnose("/app/Carnet.java", variant)
            val witness = SocleConsistency.witnessNeuf().diagnose("/app/Carnet.java", variant)
            val differences = SocleConsistency.differences(
                engine.diagnose("/app/Carnet.java", variant),
                witness,
            )
            if (differences.isEmpty()) {
                report.measure()
            } else {
                differences.forEach {
                    report.violate(it, "mémo/état chaud divergent du froid (G-002 — même cause que P1)")
                }
            }
        }
        report.close("3 éditions dont retour à l'original")
    }

    @Test
    fun `neutrality d un comment inserted`() {
        val engine = SocleConsistency.witnessNeuf()
        val before = engine.diagnose("/app/Carnet.java", source)

        // Insertion d'un commentaire neutre (sans task tag) au début de la classe.
        val ancre = source.indexOf("private List<String> pages")
        val insertion = "// note de lecture\n    "
        val afterSource = source.substring(0, ancre) + insertion + source.substring(ancre)
        val after = SocleConsistency.witnessNeuf().diagnose("/app/Carnet.java", afterSource)

        // Même nombre, mêmes sévérités/codes/messages.
        assertEquals(
            before.map { "${it.severity}|${it.code}|${it.message}" },
            after.map { "${it.severity}|${it.code}|${it.message}" },
            "un commentaire neutre ne doit pas changer les diagnostics (hors plages)",
        )
        // Plages : décalées exactement du delta pour les diagnostics après l'ancre.
        val delta = insertion.length
        before.zip(after).forEach { (a, b) ->
            if (a.range.startOffset >= ancre) {
                assertEquals(
                    a.range.startOffset + delta,
                    b.range.startOffset,
                    "la plage après l'insertion doit être décalée du delta exact",
                )
            } else {
                assertEquals(a.range.startOffset, b.range.startOffset, "la plage avant l'insertion ne bouge pas")
            }
        }
    }

    @Test
    fun `neutrality d spaces inseres`() {
        val before = SocleConsistency.witnessNeuf().diagnose("/app/Carnet.java", source)
        val ancre = source.indexOf("void ecrire")
        val afterSource = source.substring(0, ancre) + "    \n    " + source.substring(ancre)
        val after = SocleConsistency.witnessNeuf().diagnose("/app/Carnet.java", afterSource)
        assertEquals(
            before.map { "${it.severity}|${it.code}|${it.message}" },
            after.map { "${it.severity}|${it.code}|${it.message}" },
            "des espaces ne doivent pas changer les diagnostics (hors plages)",
        )
    }
}
