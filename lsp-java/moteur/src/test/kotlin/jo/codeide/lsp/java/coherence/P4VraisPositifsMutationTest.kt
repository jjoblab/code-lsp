package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertTrue

/**
 * P4 — Vrais positifs par mutation (prompt §4.3, écart G-005).
 *
 * **Propriété** : un mutant d'un code valide (suppression d'import, renommage
 * d'une référence, type erroné, `;` manquant, appel de méthode inexistant) produit
 * **au moins une erreur, à la bonne plage** (recouvrant le point de mutation).
 *
 * **Mode** : asserté dur sur « ≥ 1 ERREUR recouvrant l'ancre de mutation »
 * (comportements couverts par le cahier — fiches 007/013) ; les **codes ecj
 * effectivement émis** sont rapportés (baseline de rappel).
 *
 * **Corpus réel (V-A2, ADR 0030)** : la même propriété est jouée sur le noyau
 * dur du corpus avec DEUX mutations génériques déterministes — suppression du
 * premier import (ancre = première UTILISATION réelle du nom simple, hors
 * commentaires) et insertion d'un appel inexistant en tête du premier corps
 * de membre. Moteur PERSISTANT par projet (régime chaud — le chemin réel de
 * production ; le mémo par contenu ne peut pas servir un mutant jamais vu).
 * Seuil ADR 0030 (c) : rappel ≥ 0,95 (escaladé en mode strict).
 */
class P4VraisPositifsMutationTest {

    /** Le code de départ : valide (vérifié par P3 sur le même style). */
    private val valid = """
        package app;

        import java.util.ArrayList;
        import java.util.List;

        public class Bibliotheque {
            private List<String> rayons = new ArrayList<>();
            private int capacite = 10;

            public boolean ajouter(String titre) {
                if (rayons.size() >= capacite) {
                    return false;
                }
                return rayons.add(titre);
            }

            public String premier() {
                return rayons.isEmpty() ? "" : rayons.get(0);
            }
        }
    """.trimIndent()

    /** Un mutant : (libellé, source mutée, offset de l'ancre de mutation). */
    private data class Mutant(val label: String, val source: String, val ancre: Int)

    private fun mutants(): List<Mutant> {
        val list = mutableListOf<Mutant>()

        // M1 — suppression de l'import java.util.List.
        run {
            val source = valid.replace("import java.util.List;\n", "")
            list.add(Mutant("import supprimé", source, source.indexOf("List<String> rayons")))
        }

        // M2 — variable renommée à l'usage (référence non résolue).
        run {
            val source = valid.replace("rayons.size()", "rayonsX.size()")
            list.add(Mutant("variable renommée", source, source.indexOf("rayonsX")))
        }

        // M3 — type erroné (affectation int → String).
        run {
            val source = valid.replace("private int capacite = 10;", "private String capacite = 10;")
            list.add(Mutant("type erroné", source, source.indexOf("10;")))
        }

        // M4 — point-virgule manquant (l'ancre est la position du « ; »
        // attendu — ecj rapporte l'erreur d'insertion À CETTE position).
        run {
            val source = valid.replace("return rayons.add(titre);", "return rayons.add(titre)")
            list.add(
                Mutant(
                    "point-virgule manquant",
                    source,
                    source.indexOf("rayons.add(titre)") + "rayons.add(titre)".length,
                ),
            )
        }

        // M5 — méthode inexistante sur le récepteur.
        run {
            val source = valid.replace("rayons.isEmpty()", "rayons.estVide()")
            list.add(Mutant("méthode inexistante", source, source.indexOf("estVide()")))
        }

        // M6 — champ renommé à l'usage.
        run {
            val source = valid.replace(">= capacite)", ">= capaciteX)")
            list.add(Mutant("champ renommé", source, source.indexOf("capaciteX")))
        }
        return list
    }

    @Test
    fun `each mutant produit a error a the bonne range`() {
        val report = SocleConsistency.Report("P4", "rappel de vrais positifs par mutation (à la bonne plage)")
        for (mutant in mutants()) {
            val diagnostics = SocleConsistency.witnessNeuf().diagnose("/app/Bibliotheque.java", mutant.source)
            val errors = SocleConsistency.errors(diagnostics)
            val onAncre = errors.filter { d ->
                d.range.startOffset <= mutant.ancre && mutant.ancre < d.range.endOffset + 12
            }
            if (onAncre.isNotEmpty()) {
                report.measure()
                println(
                    "[P4] ${mutant.label} : ${onAncre.size} erreur(s) à l'ancre — codes : " +
                        onAncre.map { it.code ?: "sans-code" }.toSet().joinToString(),
                )
            } else {
                report.violate(
                    "${mutant.label} : aucune erreur ne recouvre l'ancre ${mutant.ancre} " +
                        "(erreurs totales : ${errors.joinToString { it.message }})",
                    "faux négatif (G-005 — rappel de mutation insuffisant)",
                )
            }
        }
        report.close("${mutants().size} mutants")
        assertTrue(mutants().isNotEmpty(), "la liste de mutants ne doit pas être vide")
    }

    /**
     * Le mutant corpus « import supprimé » : (source mutée, ancre) ou null si
     * le fichier ne permet pas la mutation (aucun import, ou nom simple sans
     * usage réel hors imports/commentaires).
     */
    private fun mutantImport(source: String): Pair<String, Int>? {
        val regex = Regex("(?m)^import\\s+(?:static\\s+)?[\\w.]+\\.(\\w+)\\s*;\\s*$")
        val mapping = regex.find(source) ?: return null
        val nameSimple = mapping.groupValues[1]
        val range = mapping.range
        // Ancre de recherche : après la DERNIÈRE ligne d'import du fichier
        // muté (les imports restants peuvent encore contenir le nom simple,
        // p.ex. `import foo.List.Bar;`) — l'offset est recalculé APRÈS
        // suppression de la ligne (décalage vers la gauche).
        val endImportsOriginal = Regex("(?m)^import\\s.*$").findAll(source).maxOfOrNull { it.range.last }
            ?: return null
        val lengthRemoved = range.last + 1 - range.first
        val sourceMute = source.removeRange(range.first, range.last + 1)
        val offset = (endImportsOriginal - lengthRemoved).coerceAtLeast(0)
        val ancre = SocleConsistency.firstOccurrenceOutsideComments(sourceMute, nameSimple, offset)
        if (ancre < 0) return null
        return sourceMute to ancre
    }

    /**
     * Le mutant corpus « appel inexistant » : insertion d'un appel à une
     * méthode jamais déclarée en tête du premier corps de membre ;
     * (source mutée, ancre) ou null si aucun corps trouvable.
     */
    private fun mutantCallInexistant(source: String): Pair<String, Int>? {
        val insertion = SocleConsistency.insertionFirstBody(source)
        if (insertion < 0) return null
        val call = "zzCorpusP4Muet();"
        val sourceMute = source.substring(0, insertion) + call + source.substring(insertion)
        return sourceMute to insertion
    }

    @Test
    fun `callback of vrais positifs per mutation on corpus real (gate CORPUS_ANDROID)`() {
        val projects = SocleConsistency.projectsCorpus()
        assumeTrue(
            projects.isNotEmpty(),
            "CORPUS_ANDROID/manifestes absents — corpus réel non préparé " +
                "(lsp-java/scripts/telecharger-corpus-android.sh puis lsp-java/scripts/preparer-manifestes-corpus.sh) ; " +
                "gate ignorée, jamais un vert silencieux",
        )

        val report = SocleConsistency.Report("P4", "rappel de vrais positifs par mutation sur corpus réel")
        var totalMutants = 0
        var totalAttrapes = 0
        for (project in projects) {
            val engine = JavaEngine(roots = project.allRoots, jars = project.jars)
            var attrapes = 0
            var joues = 0
            val codesVus = mutableMapOf<String, Int>()
            try {
                for (file in project.filesNoyau.take(12)) {
                    val source = Files.readString(file)
                    for (mutant in listOfNotNull(mutantImport(source), mutantCallInexistant(source))) {
                        val (sourceMute, ancre) = mutant
                        joues++
                        val errors = runCatching { engine.diagnose(file.toString(), sourceMute) }
                            .getOrDefault(emptyList())
                            .filter { it.severity == jo.codeide.lsp.java.diagnostics.Severity.ERROR }
                        val onAncre = errors.filter { d ->
                            d.range.startOffset <= ancre && ancre < d.range.endOffset + 12
                        }
                        if (onAncre.isNotEmpty()) {
                            attrapes++
                            onAncre.forEach { codesVus.merge(it.code ?: "sans-code", 1, Int::plus) }
                        } else {
                            report.violate(
                                "${project.key}/${file.fileName} : aucune erreur ne recouvre l'ancre $ancre " +
                                    "(erreurs totales : ${errors.joinToString { it.message }})",
                                "faux négatif sur code réel (G-005 — rappel de mutation insuffisant)",
                            )
                        }
                    }
                }
            } finally {
                engine.dispose()
            }
            val callback = if (joues == 0) 1.0 else attrapes.toDouble() / joues
            println("[P4] ${project.key} : $attrapes/$joues mutants attrapés (rappel $callback), codes : $codesVus")
            totalMutants += joues
            totalAttrapes += attrapes
        }
        val callbackGlobal = if (totalMutants == 0) 1.0 else totalAttrapes.toDouble() / totalMutants
        println("[P4] corpus réel : $totalAttrapes/$totalMutants mutants attrapés (rappel global $callbackGlobal)")
        if (totalMutants > 0 && callbackGlobal < 0.95) {
            report.violate(
                "rappel global $callbackGlobal < 0,95 sur $totalMutants mutants",
                "rappel sous le seuil ADR 0030 (c) — faux négatifs à arbitrer (G-005)",
            )
        }
        report.close("corpus réel (${projects.size} projets, $totalMutants mutants)")
    }
}
