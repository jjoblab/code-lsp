package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

/**
 * P5 — Cycle quick-fix (prompt §4.3, écart G-004/H7 — « un quick-fix appliqué fait
 * disparaître son diagnostic sans en créer »).
 *
 * **Propriété** : pour toute action de code proposée sur un diagnostic : (a) après
 * application de ses éditions, le diagnostic CIBLE disparaît ; (b) AUCUNE nouvelle
 * erreur n'apparaît ; (c) le texte résultat reste compilable (zéro ERREUR sur des
 * fixtures par ailleurs valides).
 *
 * **Précision d'implémentation (vague V-A, alignée sur la propriété ci-dessus)** :
 * (b) compare les erreurs AVANT/APRÈS par SIGNATURE (sévérité + code + message,
 * plage ignorée — une erreur qui se DÉPLACE n'est pas nouvelle) ; (c) ne s'applique
 * qu'aux fixtures PAR AILLEURS VALIDES (une seule erreur avant : la cible) — une
 * fixture portant DEUX problèmes indépendants (frappe interrompue : point-virgule
 * + nom non résolu) ne peut être entièrement réparée par un fix qui n'en cible qu'un :
 * l'erreur sœur PRÉEXISTANTE n'est pas une « nouvelle erreur » (b), et la fixture
 * n'est pas « par ailleurs valide » (c). L'implémentation d'origine appliquait (c)
 * inconditionnellement — plus stricte que la propriété écrite, elle comptait des
 * violations hors de son périmètre (mesuré : Aventurier, correctif vague V-A).
 *
 * **Mode** : les trois fixtures couvertes par le cahier (import inutilisé,
 * point-virgule manquant, création de méthode — fiches 063/064) sont **assertées
 * dures** ; le balayage exhaustif (tous diagnostics × toutes actions d'un corpus
 * élargi) est **mesuré** et rapporté.
 */
class P5CycleQuickFixTest {

    /** Fixture 1 : import inutilisé (fiche 063 — suppression de ligne entière). */
    private val importInutilise = """
        package app;

        import java.util.List;

        public class Entrepot {
            private int casiers = 4;
        }
    """.trimIndent()

    /** Fixture 2 : point-virgule manquant (fiche 063 — insertion). */
    private val semiMissing = """
        package app;

        public class Compteur {
            private int valeur = 0;

            public void avancer() {
                valeur = valeur + 1
            }
        }
    """.trimIndent()

    /** Fixture 3 : méthode inexistante en APPEL-INSTRUCTION (fiche 064 —
     *  stub `private void` inséré, compilable par construction). */
    private val methodInexistante = """
        package app;

        public class Rapport {
            public void titrer() {
                formater("activite");
            }
        }
    """.trimIndent()

    /**
     * La signature d'une erreur SANS plage — une erreur qui se DÉPLACE (édition
     * en amont) n'est pas une « nouvelle » erreur (propriété (b)).
     */
    private fun signatureError(d: jo.codeide.lsp.java.diagnostics.Diagnostic): String =
        "${d.severity}|${d.code}|${d.message}"

    /**
     * Applique le cycle complet sur une fixture : diagnostiquer → collecter les
     * actions → appliquer CHAQUE action sur la source → re-diagnostiquer.
     *
     * @return la liste de violations rencontrées (vide = propriété tenue).
     */
    private fun cycle(path: String, source: String, causeRoot: String): SocleConsistency.Report {
        val report = SocleConsistency.Report("P5", "cycle quick-fix (cible disparue, zéro nouvelle erreur, compilable)")
        val engine = JavaEngine()
        val before = engine.diagnose(path, source)
        val actions = engine.actionsCode(path, source, before)
        val errorsBefore = SocleConsistency.errors(before)
        val signaturesBefore = errorsBefore.groupingBy(::signatureError).eachCount()
        // « Fixture par ailleurs valide » : la SEULE erreur avant est la cible —
        // c'est le périmètre où la propriété exige un résultat COMPILABLE (c).
        val perElsewhereValid = errorsBefore.size <= 1
        for (action in actions) {
            val target = action.diagnostic
            val afterSource = jo.codeide.lsp.java.tools.applyEdits(source, action.edits)
            val after = SocleConsistency.witnessNeuf().diagnose(path, afterSource)
            val errorsAfter = SocleConsistency.errors(after)

            // (c) compilable : zéro erreur — fixtures PAR AILLEURS VALIDES
            //     uniquement (propriété ci-dessus, précision vague V-A).
            if (perElsewhereValid && errorsAfter.isNotEmpty()) {
                report.violate(
                    "action « ${action.title} » : ${errorsAfter.size} erreur(s) après application " +
                        "(${errorsAfter.joinToString { it.message }})",
                    causeRoot,
                )
                continue
            }

            // (b) AUCUNE erreur NOUVELLE : compte par signature, plage ignorée.
            val signaturesAfter = errorsAfter.groupingBy(::signatureError).eachCount()
            val new = signaturesAfter.filter { (signature, nombre) ->
                (signaturesBefore[signature] ?: 0) < nombre
            }
            if (new.isNotEmpty()) {
                report.violate(
                    "action « ${action.title} » : ${new.size} nouvelle(s) erreur(s) après application " +
                        "(${new.keys.joinToString()})",
                    causeRoot,
                )
                continue
            }

            // (a) la cible disparaît (même code d'ID, plus aucune occurrence).
            if (target != null) {
                val residu = after.filter {
                    it.code == target.code && it.severity == target.severity && it.message == target.message
                }
                if (residu.isNotEmpty()) {
                    report.violate(
                        "action « ${action.title} » : le diagnostic cible survit " +
                            "(${residu.joinToString { it.message }})",
                        causeRoot,
                    )
                    continue
                }
            }
            report.measure()
        }
        if (actions.isEmpty()) {
            report.violate("aucune action proposée pour ${path.substringAfterLast('/')}", causeRoot)
        }
        return report
    }

    @Test
    fun `cycle on import inutilise`() {
        val report = cycle("/app/Entrepot.java", importInutilise, "quick-fix import (fiche 063 — G-014)")
        // Dur (précédent fiche 063) : au moins une action, cycle propre — le
        // clore() AVANT l'assert imprime les violations si elles existent.
        report.close("import inutilisé")
        assertTrue(report.nbViolations == 0, "le cycle quick-fix de l'import inutilisé doit être propre")
    }

    @Test
    fun `cycle on point-virgule missing`() {
        val report = cycle("/app/Compteur.java", semiMissing, "quick-fix point-virgule (fiche 063 — G-014)")
        report.close("point-virgule manquant")
        assertTrue(report.nbViolations == 0, "le cycle quick-fix du point-virgule doit être propre")
    }

    @Test
    fun `cycle on creation of method`() {
        val report = cycle("/app/Rapport.java", methodInexistante, "quick-fix création de méthode (fiche 064 — G-014)")
        report.close("méthode inexistante (appel-instruction)")
        assertTrue(report.nbViolations == 0, "le cycle quick-fix de création de méthode doit être propre")
    }

    @Test
    fun `scan some actions on corpus elargi (measure)`() {
        val report = SocleConsistency.Report("P5", "balayage élargi des cycles quick-fix")
        val corpus = listOf(
            "/app/Mutations.java" to """
                package app;

                import java.util.Map;

                public class Mutations {
                    private int cle = 1;

                    public int lire() {
                        introuvable();
                        return cle;
                    }
                }
            """.trimIndent(),
            "/app/Aventurier.java" to """
                package app;

                public class Aventurier {
                    private String nom = "Ada";

                    public String saluer() {
                        return inconnue
                    }
                }
            """.trimIndent(),
            // Appel-EXPRESSION dans un contexte typé : le correcteur de création
            // insère un stub de retour Object — l'erreur cible disparaît mais une
            // erreur de TYPE peut subsister (retour Object depuis une méthode
            // String). C'est une violation MESURÉE de la propriété « le texte
            // reste compilable » — baseline de l'écart G-014 (le fix ne tient pas
            // compte du type de retour attendu par le contexte).
            "/app/Redacteur.java" to """
                package app;

                public class Redacteur {
                    public String titrer() {
                        return formater("activite");
                    }
                }
            """.trimIndent(),
            // V-D — familles étendues (ADR 0027 (a)) : le balayage P5 couvre
            // l'ENSEMBLE EXPOSÉ (critère de sortie de la vague).
            "/app/Incomplete.java" to """
                package app;

                public class Incomplete implements Runnable {
                }
            """.trimIndent(),
            "/app/SansCorps.java" to """
                package app;

                public class SansCorps {
                    void avancer();
                }
            """.trimIndent(),
            "/app/RetourVoid.java" to """
                package app;

                public class RetourVoid {
                    void avancer() { return 3; }
                }
            """.trimIndent(),
            "/app/ImportConflit.java" to """
                package app;

                import java.util.List;
                import java.awt.List;

                public class ImportConflit {
                    private List<String> noms;
                }
            """.trimIndent(),
        )
        for ((path, source) in corpus) {
            val subReport = cycle(path, source, "action hors cas dorés (G-014 — catalogue étendu V-D, fix non contextuel)")
            for (i in 0 until subReport.nbViolations) {
                report.violate("$path : violation #$i", "balayage élargi (G-014)")
            }
        }
        report.close("${corpus.size} fixtures additionnelles")
    }
}
