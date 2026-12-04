package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.JavaEngine
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Retours appareil du 31/10 au soir (v1.1.6) — « le moteur n'est pas
 * intelligent : dépendamment où l'utilisateur tape, il doit savoir où il
 * est ; s'il veut utiliser l'une des méthodes de SES classes, il doit les
 * voir dans les suggestions de complétion ET dans l'aide de signature ».
 *
 * Ce harnais verrouille les trois correctifs de la vague :
 *
 *  1. **mots-clés en position de top level** (écart consigné
 *     INTEGRATION-CODEIDE §13.4) : `i|`, `im|` AVANT l'espace rendaient 0
 *     item là où Android Studio propose `import`/`interface` — le genre
 *     TOP_NIVEAU et ses gardes textuelles (profondeur d'accolades zéro,
 *     tête de déclaration, littéraux/commentaires) ;
 *  2. **aide de signature niveau 4 sur méthode du PROJET** : la virgule
 *     traînante `repeter("monip", ` rendait RIEN — la fermeture de la
 *     liste d'arguments s'insère désormais AVANT l'accolade du bloc
 *     englobant (l'ancienne queue plaçait le «)» après les «}») ;
 *  3. **latence de la résolution marquée** : la réduction SourceFocuser
 *     (corps étrangers effacés) — couverte au banc (S17/large fichier),
 *     ce harnais verrouille la NON-régression du classement.
 */
class ResultsAppareilV116Test {

    private companion object {

        /** Racine de sources du projet simulé (Greeter + MainActivity). */
        val ROOT: Path by lazy {
            val root = Files.createTempDirectory("retours-v116")
            val greeter = root.resolve("com/exemple/monip/Greeter.java")
            Files.createDirectories(greeter.parent)
            greeter.writeText(
                """
                package com.exemple.monip;

                public class Greeter {
                    private String politesse = "Bonjour";

                    public String saluer(String nom) {
                        return politesse + " " + nom + " !";
                    }

                    public String repeter(String nom, int fois) {
                        return nom.repeat(fois);
                    }
                }
                """.trimIndent(),
            )
            val principal = root.resolve("com/ex/exemple/MainActivity.java")
            Files.createDirectories(principal.parent)
            principal.writeText(
                """
                package com.ex.exemple;

                import com.exemple.monip.Greeter;

                public class MainActivity {
                    private Greeter liaison = new Greeter();

                    public void onCreate() {
                        String texte = liaison.saluer("monip");
                    }
                }
                """.trimIndent(),
            )
            root
        }

        /** Moteur sur le projet simulé (plateforme du jrt du JVM de test). */
        val ENGINE: JavaEngine by lazy { JavaEngine(roots = listOf(ROOT), jars = emptyList()) }

        /** Le squelette d'unité pour les complétions de top level. */
        val UNIT = """
            package com.ex.exemple;

            import com.exemple.monip.Greeter;

            ANCRE

            public class MainActivity {
                public void onCreate() {
                }
            }
        """.trimIndent()

        /** Complète `ancre` (contenant le marqueur ¦) en position de top level. */
        fun completerTopLevel(ancre: String): jo.codeide.lsp.java.completion.ResponseCompletion {
            val marked = ancre.indexOf('¦')
            val text = UNIT.replace("ANCRE", ancre.replace("¦", ""))
            val offset = text.indexOf(ancre.replace("¦", "")) + marked
            return ENGINE.completer("/com/ex/exemple/MainActivity.java", text, offset)
        }

        /** L'aide de signature sur l'unité de travail à l'ancre donnée. */
        fun signatureOn(source: String, offset: Int) =
            ENGINE.signatureHelp("/com/ex/exemple/MainActivity.java", source, offset)
    }

    // ------------------------------------------------------------------ //
    // 1. Mots-clés en position de top level (écart §13.4)
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun wordKeyImportBeforeLSpace() {
        val response = completerTopLevel("im¦")
        assertEquals(KindContext.TOP_LEVEL, response.kind, "la position `im|` est classée TOP_NIVEAU")
        val labels = response.items.map { it.label }
        assertTrue("import" in labels, "`im|` propose « import » — reçu : $labels")
        assertTrue(
            labels.none { it == "class" || it == "enum" },
            "les mots-clés hors préfixe ne paraissent pas — reçu : $labels",
        )
    }

    @org.junit.jupiter.api.Test
    fun wordKeyInterfaceAndImplementsSinceI() {
        val response = completerTopLevel("i¦")
        val labels = response.items.map { it.label }
        assertTrue("interface" in labels, "`i|` propose « interface » — reçu : $labels")
        assertTrue("implements" in labels, "`i|` propose « implements » — reçu : $labels")
        assertTrue("import" in labels, "`i|` propose « import » — reçu : $labels")
    }

    @org.junit.jupiter.api.Test
    fun wordKeyPackageSinceP() {
        val response = completerTopLevel("p¦")
        val labels = response.items.map { it.label }
        assertTrue("package" in labels, "`p|` propose « package » — reçu : $labels")
        assertTrue("public" in labels, "`p|` propose « public » — reçu : $labels")
    }

    @org.junit.jupiter.api.Test
    fun wordKeyExtendsInTheHeadOfDeclaration() {
        // La tête de déclaration vit à profondeur zéro. AVANT V-C3, la
        // classification marquée y capturait le sélecteur de MÉTHODE en
        // cours (variante «() {}» — fiche 007 : CORPS_CLASSE) et le repli
        // TOP_NIVEAU ne s'y appliquait PAS : le mot-clé `extends` était
        // MUET pendant sa frappe (l'ÉCART documenté lsp-java/docs/ECARTS-SERVEUR.md
        // = G-024/M1). AMENDÉ PAR LA VAGUE V-C3 (décision D7) : la tête de
        // déclaration rend TOP_NIVEAU — les MOTS-CLÉS de clause proposés
        // PENDANT leur frappe, FUSIONNÉS aux stubs d'override de la
        // hiérarchie du type en cours de déclaration (le comportement
        // Android Studio). Borne documentée : une tête LOCALE (classe dans
        // un corps de méthode) reste un artefact de recovery d'ecj.
        val skeleton = """
            package demo;

            public class Principal e¦
        """.trimIndent()
        val marked = skeleton.indexOf('¦')
        val text = skeleton.replace("¦", "")
        val response = ENGINE.completer("/demo/Principal.java", text, marked)
        assertEquals(KindContext.TOP_LEVEL, response.kind, "la tête de déclaration rend TOP_NIVEAU (D7/M1 — mots-clés de clause)")
        val labels = response.items.map { it.label }
        assertTrue("extends" in labels, "le mot-clé extends est proposé pendant sa frappe — reçu : ${labels.take(6)}")
        assertTrue(
            labels.any { it.startsWith("equals") },
            "un stub d'override accompagne (fusion D7) — reçu : ${labels.take(6)}",
        )
    }

    @org.junit.jupiter.api.Test
    fun pasOfWordsKeysTopLevelInUnBodyOfMethod() {
        // À profondeur ≥ 1, la complétion de nom reste le popup NOM complet
        // (locales + membres + mots-clés + types) — PAS le genre TOP_NIVEAU.
        val skeleton = """
            package demo;

            public class Principal {
                public void run() {
                    int titre = 1;
                    ti¦
                }
            }
        """.trimIndent()
        val marked = skeleton.indexOf('¦')
        val text = skeleton.replace("¦", "")
        val response = ENGINE.completer("/demo/Principal.java", text, marked)
        assertTrue(
            response.kind != KindContext.TOP_LEVEL,
            "un corps de méthode n'est jamais classé TOP_NIVEAU — genre=${response.kind}",
        )
        assertTrue(
            response.items.any { it.label == "titre" },
            "la locale en tête du popup NOM (retour v1.1.5 tenu) — reçu : ${response.items.map { it.label }.take(6)}",
        )
    }

    @org.junit.jupiter.api.Test
    fun pasOfWordsKeysTopLevelAfterTheWordClass() {
        // `class Fo|` : la position porte un NOM de type — jamais de
        // mots-clés de déclaration (garde TETES_DECLARATION).
        val skeleton = """
            package demo;

            public class Fo¦
        """.trimIndent()
        val marked = skeleton.indexOf('¦')
        val text = skeleton.replace("¦", "")
        val response = ENGINE.completer("/demo/Principal.java", text, marked)
        assertTrue(
            response.kind != KindContext.TOP_LEVEL,
            "`class Fo|` n'est pas une position de mot-clé — genre=${response.kind}",
        )
    }

    @org.junit.jupiter.api.Test
    fun pasOfWordsKeysTopLevelInUnComment() {
        // Le caret dans un commentaire de top level : jamais de complétion
        // de mots-clés (la garde franchit les littéraux/commentaires).
        val skeleton = """
            package demo;

            // note im¦

            public class Principal {
            }
        """.trimIndent()
        val marked = skeleton.indexOf('¦')
        val text = skeleton.replace("¦", "")
        val response = ENGINE.completer("/demo/Principal.java", text, marked)
        assertTrue(
            response.items.none { it.label == "import" },
            "un commentaire ne propose pas « import » — reçu : ${response.items.map { it.label }}",
        )
    }

    // ------------------------------------------------------------------ //
    // 2. Aide de signature niveau 4 sur méthode du PROJET
    // ------------------------------------------------------------------ //

    @org.junit.jupiter.api.Test
    fun signatureMethodProjectVirguleTrainante() {
        // LA repro du retour : « je veux voir les méthodes de mes classes
        // dans l'aide signature » — deux arguments, le second en cours.
        val source = """
            package com.ex.exemple;

            import com.exemple.monip.Greeter;

            public class MainActivity {
                private Greeter liaison = new Greeter();

                public void onCreate() {
                    String texte = liaison.repeter("monip", ${'¦'}
                }
            }
        """.trimIndent()
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val aide = signatureOn(text, marked)
        assertNotNull(aide, "la virgule traînante rend une aide (niveau 4)")
        assertTrue(
            aide.signatures.any { it.label.contains("repeter") && it.label.contains("int") },
            "la signature PROJET repeter(String, int) est servie — reçu : ${aide.signatures.map { it.label }}",
        )
        assertEquals(1, aide.parameterActive, "le paramètre ACTIF est le second (fois)")
    }

    @org.junit.jupiter.api.Test
    fun signatureMethodProjectParametersNommesSinceTheSource() {
        // Les noms de paramètres viennent de la SOURCE du projet (pas des
        // binaires) — `nom`/`fois` doivent paraître dans le libellé.
        val source = """
            package com.ex.exemple;

            import com.exemple.monip.Greeter;

            public class MainActivity {
                private Greeter liaison = new Greeter();

                public void onCreate() {
                    String texte = liaison.repeter("monip", 2¦
                }
            }
        """.trimIndent()
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val aide = signatureOn(text, marked)
        assertNotNull(aide, "l'appel au second argument rend une aide")
        val label = aide.signatures.first().label
        assertTrue(
            " nom" in label && " fois" in label,
            "les noms de paramètres de la SOURCE paraissent — reçu : $label",
        )
    }

    @org.junit.jupiter.api.Test
    fun signatureMethodProjectChainOpened() {
        // Famille A : chaîne non refermée au premier argument.
        val source = """
            package com.ex.exemple;

            import com.exemple.monip.Greeter;

            public class MainActivity {
                private Greeter liaison = new Greeter();

                public void onCreate() {
                    String texte = liaison.saluer("monip¦
                }
            }
        """.trimIndent()
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val aide = signatureOn(text, marked)
        assertNotNull(aide, "la chaîne ouverte rend une aide (famille A)")
        assertTrue(
            aide.signatures.any { it.label.contains("saluer") },
            "la signature PROJET saluer(String) est servie — reçu : ${aide.signatures.map { it.label }}",
        )
        assertEquals(0, aide.parameterActive, "le paramètre actif est le premier (nom)")
    }

    @org.junit.jupiter.api.Test
    fun signatureOutsideCallToujoursNulle() {
        // La garde absolue de la fiche 023 tient toujours : hors appel,
        // RIEN n'est inventé — même en top level.
        val source = """
            package demo;

            public class Principal {
                public void run() {
                    int x = 5;¦
                }
            }
        """.trimIndent()
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        assertNull(signatureOn(text, marked), "hors appel : null, jamais rien d'inventé")
    }
}
