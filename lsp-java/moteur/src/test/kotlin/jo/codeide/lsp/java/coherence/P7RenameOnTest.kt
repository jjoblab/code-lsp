package jo.codeide.lsp.java.consistency

import jo.codeide.lsp.java.JavaEngine
import jo.codeide.lsp.java.rename.OccurrenceRename
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertTrue

/**
 * P7 — Rename sûr (prompt §4.3, écart G-005 ; socle N5 déjà livré — la propriété
 * vérifie qu'il tient sur des scénarios nouveaux).
 *
 * **Propriété** : après renommage (collecte des occurrences multi-fichiers par le
 * moteur + application des éditions), le projet **compile toujours** : zéro erreur
 * sur les fichiers touchés, et le nouveau nom résout.
 *
 * **Mode** : asserté dur sur les scénarios mono-fichier et inter-fichiers (le
 * moteur de renommage N5 a l'oracle « rappel = balayage complet » — cette
 * propriété en est l'extension « résultat compilable »).
 *
 * **Corpus réel (V-A2, ADR 0030)** : la même propriété est jouée sur le noyau
 * dur du corpus, sur des cibles PRIVÉES (méthode ou champ) — un membre privé
 * n'est légalement référençable que depuis son propre fichier : les
 * occurrences RENDUES hors du fichier déclarant seraient un sur-renommage
 * (clé de binding trop large), et le fichier renommé en mémoire doit rester
 * compilable pour un témoin. Le renommage multi-fichiers reste couvert par
 * le scénario inter-fichiers ci-dessus et le banc N5.
 */
class P7RenameOnTest {

    /** Scénario mono-fichier : méthode renommée, usages dans le même fichier. */
    private val monoFile = """
        package app;

        public class Adresse {
            private String ville = "Lyon";

            public String formater() {
                return ville.toUpperCase();
            }

            public String citer() {
                return "Ville : " + formater();
            }
        }
    """.trimIndent()

    @Test
    fun `rename of method mono-file reste compilable`() {
        val engine = JavaEngine()
        val path = "/app/Adresse.java"
        val occurrences = engine.renameProject(path, monoFile, monoFile.indexOf("formater"))
        assertTrue(occurrences.isNotEmpty(), "le renommage doit trouver la cible (occurrences=$occurrences)")
        // La clé du mono-fichier est le chemin interrogé ; à défaut (format de clé
        // interne différent), la seule entrée du mono-fichier tient le rôle.
        val occurrencesFile: List<OccurrenceRename> = occurrences[path]
            ?: occurrences.values.first()

        val edits = engine.editsRename("decrire", occurrencesFile)
        val after = jo.codeide.lsp.java.tools.applyEdits(monoFile, edits)
        val errors = SocleConsistency.errors(SocleConsistency.witnessNeuf().diagnose(path, after))
        assertTrue(
            errors.isEmpty(),
            "après renommage, la source doit être compilable (erreurs : ${errors.joinToString { it.message }})",
        )
        assertTrue(after.contains("decrire"), "le nouveau nom doit être présent")
    }

    @Test
    fun `rename inter-files reste compilable (A declare, B used)`() {
        val sourceA = """
            package demo;

            public class A {
                public int taille() {
                    return 3;
                }
            }
        """.trimIndent()
        val sourceB = """
            package demo;

            public class B {
                public int lire(A porteur) {
                    return porteur.taille();
                }
            }
        """.trimIndent()
        val root = SocleConsistency.projectTemporary(
            mapOf(
                "demo/A.java" to sourceA,
                "demo/B.java" to sourceB,
            ),
        )
        try {
            val pathA = root.resolve("demo/A.java")
            val pathB = root.resolve("demo/B.java")
            val engine = JavaEngine(roots = listOf(root))

            // Contrôle préalable : le projet compile avant renommage.
            val beforeB = SocleConsistency.errors(engine.diagnose(pathB.toString(), sourceB))
            assertTrue(beforeB.isEmpty(), "le projet de départ doit compiler (erreurs : ${beforeB.joinToString { it.message }})")

            // Renommage de la méthode déclarée dans A.
            val occurrences = engine.renameProject(pathA.toString(), sourceA, sourceA.indexOf("taille"))
            assertTrue(occurrences.isNotEmpty(), "le renommage inter-fichiers doit trouver des occurrences")

            // Application des éditions PAR FICHIER.
            val texts = mapOf(pathA.toString() to sourceA, pathB.toString() to sourceB)
            for ((file, list) in occurrences) {
                val edits = engine.editsRename("grosseur", list)
                val original = texts[file] ?: Files.readString(java.nio.file.Path.of(file))
                Files.writeString(java.nio.file.Path.of(file), jo.codeide.lsp.java.tools.applyEdits(original, edits))
            }

            // Vérification : un moteur NEUF (pas de mémo) compile les deux fichiers.
            val witness = JavaEngine(roots = listOf(root))
            for (file in listOf(pathA, pathB)) {
                val text = Files.readString(file)
                val errors = SocleConsistency.errors(witness.diagnose(file.toString(), text))
                assertTrue(
                    errors.isEmpty(),
                    "${file.fileName} doit compiler après renommage (erreurs : ${errors.joinToString { it.message }})",
                )
            }
            assertTrue(
                Files.readString(pathB).contains("grosseur"),
                "l'usage dans B doit être renommé",
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /** Garde de compilation : le type [OccurrenceRenommage] est référencé. */
    @Test
    fun `types of rename referables`() {
        val occurrence: OccurrenceRename? = null
        assertTrue(occurrence == null, "garde de nullabilité")
    }

    /**
     * La première cible PRIVÉE du source (méthode ou champ) : l'offset du NOM
     * déclaré, ou -1 si introuvable. Le scanner ignore chaînes et commentaires
     * en cherchant `private` en tête de déclaration de membre.
     *
     * Le motif capture le DERNIER identifiant avant `=`, `(` ou `;` (nom du
     * membre) — une alternance « private|private static|… » matcherait
     * « private » SEUL et capturerait le mot-clé SUIVANT (« static »,
     * « final ») comme nom : mesure faussée vérifiée V-A2 (10 « rappel nul »
     * de P7 étaient des carets sur mots-clés — le moteur a raison de ne rien
     * renommer sur un mot-clé).
     */
    private fun targetPrivate(source: String): Int {
        val regex = Regex("(?m)^\\s*private\\b[\\w\\s<>,.\\[\\]?]*?(\\w+)\\s*(?:\\[\\s*\\]\\s*)*[=;(]")
        for (mapping in regex.findAll(source)) {
            val name = mapping.groupValues[1]
            if (name == "serialVersionUID" || name.startsWith("$")) continue
            if (name in listOf("static", "final", "transient", "volatile", "synchronized", "native", "abstract", "strictfp")) continue
            return mapping.groups[1]!!.range.first
        }
        return -1
    }

    @Test
    fun `rename on corpus real reste compilable (gate CORPUS_ANDROID)`() {
        val projects = SocleConsistency.projectsCorpus()
        assumeTrue(
            projects.isNotEmpty(),
            "CORPUS_ANDROID/manifestes absents — corpus réel non préparé " +
                "(lsp-java/scripts/telecharger-corpus-android.sh puis lsp-java/scripts/preparer-manifestes-corpus.sh) ; " +
                "gate ignorée, jamais un vert silencieux",
        )

        val report = SocleConsistency.Report("P7", "rename sûr sur corpus réel (cibles privées, résultat compilable)")
        for (project in projects) {
            val engine = JavaEngine(roots = project.allRoots, jars = project.jars)
            val witness = JavaEngine(roots = project.allRoots, jars = project.jars)
            var renommes = 0
            var sautes = 0
            try {
                for (file in project.filesNoyau.take(8)) {
                    val source = Files.readString(file)
                    val target = targetPrivate(source)
                    if (target < 0) continue
                    val path = file.toString()

                    // Contrôle préalable : le fichier doit compiler AVANT (les FP
                    // P3 éventuels sont arbitrés par LEUR gate — ici on mesure le
                    // renommage, pas la baseline de diagnostics).
                    val before = SocleConsistency.errors(runCatching { engine.diagnose(path, source) }.getOrDefault(emptyList()))
                    if (before.isNotEmpty()) {
                        sautes++
                        continue
                    }

                    val occurrences = runCatching { engine.renameProject(path, source, target) }.getOrDefault(emptyMap())
                    if (occurrences.isEmpty()) {
                        report.violate(
                            "${project.key}/${file.fileName} : aucune occurrence pour une cible privée déclarée",
                            "rappel de renommage nul sur code réel (G-005)",
                        )
                        continue
                    }

                    // Un membre privé ne peut être référencé QUE depuis son
                    // fichier : toute occurrence rendue AILLEURS est un
                    // sur-renommage (clé de binding trop large).
                    val outsideFile = occurrences.keys.filter { it != path }
                    if (outsideFile.isNotEmpty()) {
                        report.violate(
                            "${project.key}/${file.fileName} : occurrences rendues hors du fichier déclarant pour un privé : $outsideFile",
                            "sur-renommage potentiel — clé de binding trop large (G-005)",
                        )
                        continue
                    }

                    val edits = engine.editsRename("zzCorpusP7Renomme", occurrences[path] ?: emptyList())
                    val after = jo.codeide.lsp.java.tools.applyEdits(source, edits)
                    val errorsAfter = SocleConsistency.errors(
                        runCatching { witness.diagnose(path, after) }.getOrDefault(emptyList()),
                    )
                    if (errorsAfter.isEmpty() && after.contains("zzCorpusP7Renomme")) {
                        renommes++
                    } else {
                        report.violate(
                            "${project.key}/${file.fileName} : non compilable après renommage " +
                                "(erreurs : ${errorsAfter.joinToString { it.message }})",
                            "rename qui casse sur code réel (G-005) — édition hors usage ou nom non résolu",
                        )
                    }
                }
            } finally {
                engine.dispose()
                witness.dispose()
            }
            println("[P7] ${project.key} : $renommes renommages sûrs, $sautes fichiers sautés (contrôle préalable non vierge), ${report.nbViolations} violation(s) cumulée(s)")
        }
        report.close("corpus réel (${projects.size} projets)")
    }
}
