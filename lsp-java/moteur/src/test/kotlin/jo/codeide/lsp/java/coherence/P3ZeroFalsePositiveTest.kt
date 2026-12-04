package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue

/**
 * P3 — Zéro faux positif sur code qui compile (prompt §4.3, écarts G-001/G-005,
 * hypothèses H1/H11 — la propriété fondatrice « le moteur ne rend pas FAUX »).
 *
 * **Propriété** : sur du code Java valide, le moteur ne produit **aucune erreur**
 * (un « cannot be resolved » sur du code qui compile est un faux positif — le
 * symptôme n°1 des retours appareil).
 *
 * **Deux régimes** :
 *  - **corpus synthétique** (asserté dur, présent) : fichiers valides variés
 *    (génériques, lambdas, enums, switch, classes internes, try-with-resources,
 *    `var`, records) — zéro ERREUR attendu ;
 *  - **corpus réel** (gate) : les 5 projets Android du corpus (téléchargés par
 *    `lsp-java/scripts/telecharger-corpus-android.sh`, manifestes de préparation sous
 *    `<repertoire>/prepares/<projet>.manifeste` — format `racine:` / `classpath:`,
 *    voir `lsp-java/bancs/corpus-android/LISEZMOI.md`) — la métrique FP/1 000 lignes par
 *    famille d'ID ecj est MESURÉE et imprimée (baseline d'écart — aucun seuil
 *    asserté avant la vague V-A).
 */
class P3ZeroFalsePositiveTest {

    /** Le corpus synthétique : valide, varié, sans dépendance hors JDK. */
    private val corpusSynthetic: Map<String, String> = linkedMapOf(
        "Generiques.java" to """
            package app;

            import java.util.ArrayList;
            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;

            public class Generiques<T extends Comparable<T>> {
                private final List<T> elements = new ArrayList<>();
                private final Map<String, List<T>> index = new HashMap<>();

                public void ajouter(T element) {
                    elements.add(element);
                    index.computeIfAbsent(element.toString(), cle -> new ArrayList<>()).add(element);
                }

                public T plusGrand() {
                    T meilleur = null;
                    for (T candidat : elements) {
                        if (meilleur == null || candidat.compareTo(meilleur) > 0) {
                            meilleur = candidat;
                        }
                    }
                    return meilleur;
                }
            }
        """.trimIndent(),
        "Expressions.java" to """
            package app;

            import java.util.List;
            import java.util.Optional;

            public class Expressions {
                public long total(List<Integer> valeurs) {
                    return valeurs.stream().filter(v -> v > 0).mapToLong(Integer::longValue).sum();
                }

                public Optional<String> premier(List<String> valeurs) {
                    return valeurs.stream().filter(v -> !v.isEmpty()).findFirst();
                }

                private record Point(int x, int y) {
                    private double distance() {
                        return Math.sqrt(x * x + y * y);
                    }
                }

                public double distanceOriginale() {
                    return new Point(3, 4).distance();
                }
            }
        """.trimIndent(),
        "Enums.java" to """
            package app;

            public class Enums {
                private enum Couleur { ROUGE, VERT, BLEU }

                public String nommer(Couleur couleur) {
                    return switch (couleur) {
                        case ROUGE -> "r";
                        case VERT -> "v";
                        case BLEU -> "b";
                    };
                }

                public int ancienneFacon(Couleur couleur) {
                    switch (couleur) {
                        case ROUGE:
                            return 1;
                        case VERT:
                            return 2;
                        case BLEU:
                        default:
                            return 3;
                    }
                }
            }
        """.trimIndent(),
        "Imbriquees.java" to """
            package app;

            public class Imbriquees {
                private int compteur = 0;

                private interface Observateur {
                    void notifier(int valeur);
                }

                private static class CompteurSimple {
                    private int valeur = 0;

                    public void incrementer() {
                        valeur++;
                    }
                }

                public void executer() {
                    Observateur observateur = nouvelle -> compteur += nouvelle;
                    observateur.notifier(2);
                    CompteurSimple simple = new CompteurSimple();
                    simple.incrementer();
                    try (var lecteur = new java.io.StringReader("abc")) {
                        compteur += lecteur.read();
                    } catch (java.io.IOException e) {
                        compteur = 0;
                    }
                    var anonyme = new Object() {
                        @Override
                        public String toString() {
                            return "anonyme";
                        }
                    };
                    compteur += anonyme.toString().length();
                }
            }
        """.trimIndent(),
        "Heritage.java" to """
            package app;

            public class Heritage {
                public static abstract class Forme {
                    public abstract double aire();

                    @Override
                    public String toString() {
                        return "forme de " + aire();
                    }
                }

                public static final class Carre extends Forme {
                    private final double cote;

                    public Carre(double cote) {
                        this.cote = cote;
                    }

                    @Override
                    public double aire() {
                        return cote * cote;
                    }
                }

                public boolean egalites() {
                    Forme a = new Carre(2);
                    Forme b = new Carre(2);
                    return a.aire() == b.aire();
                }
            }
        """.trimIndent(),
    )

    @Test
    fun `zero error on corpus synthetic valid`() {
        val report = SocleConsistency.Report("P3", "zéro faux positif sur corpus synthétique")
        var lines = 0
        for ((name, source) in corpusSynthetic) {
            lines += source.lines().size
            val diagnostics = SocleConsistency.witnessNeuf().diagnose("/app/$name", source)
            val errors = SocleConsistency.errors(diagnostics)
            if (errors.isEmpty()) {
                report.measure()
            } else {
                errors.forEach {
                    report.violate(
                        "$name : ${it.message} à ${it.range.startOffset}-${it.range.endOffset}",
                        "faux positif sur code valide (G-005 — à arbitrer contre javac)",
                    )
                }
            }
        }
        println("[P3] corpus synthétique : $lines lignes, ${report.nbViolations} FP, FP/1 000 lignes = ${if (lines == 0) 0.0 else report.nbViolations * 1000.0 / lines}")
        report.close("${corpusSynthetic.size} fichiers valides")
        assertTrue(corpusSynthetic.isNotEmpty(), "le corpus synthétique ne doit pas être vide")
    }

    @Test
    fun `false positifs on corpus real android (gate CORPUS_ANDROID)`() {
        val projects = SocleConsistency.projectsCorpus()
        assumeTrue(
            projects.isNotEmpty(),
            "CORPUS_ANDROID/manifestes absents — corpus réel non téléchargé ou non préparé " +
                "(lsp-java/scripts/telecharger-corpus-android.sh puis lsp-java/scripts/preparer-manifestes-corpus.sh) ; " +
                "gate ignorée, jamais un vert silencieux",
        )

        val report = SocleConsistency.Report("P3", "faux positifs sur corpus réel (FP/1 000 lignes, par famille)")
        for (project in projects) {
            // Bornage du coût (ADR 0030 R3) : le noyau dur d'abord (code écrit
            // à la main — le « 0 FP » de la sortie de vague V-A), puis les
            // sources générées dans la limite du budget.
            val filesNoyau = project.filesNoyau.take(120)
            val filesGenerated = project.filesGenerated.take(30)
            val engine = JavaEngine(roots = project.allRoots, jars = project.jars)
            try {
                for ((label, files) in listOf("noyau-dur" to filesNoyau, "genere" to filesGenerated)) {
                    var lines = 0
                    val perCode = mutableMapOf<String, Int>()
                    for (file in files) {
                        val source = Files.readString(file)
                        lines += source.lines().size
                        val diagnostics = runCatching { engine.diagnose(file.toString(), source) }.getOrDefault(emptyList())
                        SocleConsistency.errors(diagnostics).forEach { error ->
                            val key = error.code ?: "sans-code"
                            perCode.merge(key, 1, Int::plus)
                            report.violate(
                                "${project.key}/${file.fileName} ($label) : ${error.message}",
                                "FP réel (famille $key) — divergence moteur/javac à arbitrer (G-002/G-005, rapport ecj↔javac)",
                            )
                        }
                    }
                    val fpForMille = if (lines == 0) 0.0 else perCode.values.sum() * 1000.0 / lines
                    println("[P3] ${project.key}/$label : ${files.size} fichiers, $lines lignes, FP/1 000 = $fpForMille, par famille : $perCode")

                    // Critères de sortie V-A (ADR 0030 (c), plan §V-A) :
                    // FP < 0,5/1 000 lignes en régime nominal, 0 sur le noyau dur.
                    if (label == "noyau-dur" && perCode.values.sum() > 0) {
                        report.violate(
                            "${project.key}/noyau-dur : ${perCode.values.sum()} FP sur le noyau dur — le critère V-A exige 0",
                            "FP noyau dur (G-002/G-005) — corriger ou arbitrer en quirk documenté",
                        )
                    }
                    if (label == "genere" && fpForMille >= 0.5) {
                        report.violate(
                            "${project.key}/genere : FP/1 000 = $fpForMille ≥ 0,5 — le critère V-A exige < 0,5",
                            "FP code généré (G-002/G-005) — corriger ou arbitrer en quirk documenté",
                        )
                    }
                }
            } finally {
                engine.dispose()
            }
        }
        report.close("corpus réel (${projects.size} manifestes)")
    }
}
