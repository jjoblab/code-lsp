package jo.codeide.lsp.java.launcher

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder

/**
 * BANC PROJET RÉEL de la distribution autonome `lspjava` : le jar DÉPLOYÉ
 * est lancé comme un VRAI SOUS-PROCESSUS sur stdio contre un PROJET RÉEL
 * multi-paquets commis dans le dépôt
 * (`src/test/resources/projetreel/` — 6 classes, paquets `biblio.model` /
 * `biblio.service` / `biblio.util`, références croisées, une erreur
 * délibérée), et la session suit le rythme d'un ÉDITEUR : didOpen de
 * CHAQUE fichier, diagnostics publiés, correction à chaud par didChange,
 * puis chaque famille de fonctionnalités une à une.
 *
 * Ce que ce banc éprouve, que la fumée (`LauncherSmokeTest` — un fichier
 * temporaire, un hover) et les tests in-process (aucun sous-processus)
 * n'éprouvent pas :
 *  - le serveur tient sur un projet COMPLET (6 documents ouverts, index
 *    croisé entre paquets) ;
 *  - les diagnostics arrivent PAR NOTIFICATION avec le message EXACT du
 *    compilateur, puis se REPUBLIENT propres après la correction à chaud ;
 *  - la navigation croise les FICHIERS (définition de `Livre` dans son
 *    fichier source, usages de la méthode `ajouter` dans `App.java`) ;
 *  - les plages rendues sont EXACTES — régressions mesurées le 04/12/2026
 *    : (1) les usages d'un appel CHAÎNÉ (`.ajouter(…).ajouter(…).ajouter(…)`)
 *    se repliaient tous sur la position du PREMIER maillon (rename qui
 *    casse le code) ; (2) l'inspection `WrongPackageStatement` fabriquait
 *    un faux positif sur CHAQUE fichier (paquet attendu calculé depuis
 *    le chemin ABSOLU au lieu de la racine source) ; (3) la documentation
 *    citait l'option `--root` que le binaire REFUSE (`--racine`).
 *
 * Porte de sortie honnête (miroir de la fumée) : sans propriété
 * `launcher.distribution` ou sans jar déployé, le banc S'AUTO-SKIP avec
 * raison — `./gradlew :java:test` construit la distribution d'abord.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(OrderAnnotation::class)
class ProjetReelSessionTest {

    /** Le dossier de distribution déployé, ou null (skip honnête). */
    private val distDir: File? =
        System.getProperty("launcher.distribution")?.let(::File)?.takeIf { it.isDirectory }

    /** Le jar du serveur dans la distribution. */
    private val jar: File? = distDir?.resolve("lib/lspjava.jar")?.takeIf { it.isFile }

    /** L'exécutable java de la JVM courante (le jar exige JDK 17+). */
    private val java: String =
        File(File(System.getProperty("java.home"), "bin"), "java").absolutePath

    /** Le projet réel copié en zone temporaire (muté sans toucher au dépôt). */
    private var projet: File? = null

    /** La racine SOURCE du projet (`src/main/java` — l'option --racine). */
    private var racineSource: File? = null

    /** Le harnais client (processus + lecteur JSON-RPC), ou null si sauté. */
    private var client: ClientEditeur? = null

    /** Les 6 documents du projet, ouverts par didOpen. */
    private val documents = mutableMapOf<String, File>()

    companion object {

        /** Les fichiers du projet réel, paquet par paquet. */
        private val FICHIERS = listOf(
            "biblio/App.java",
            "biblio/model/Livre.java",
            "biblio/model/Auteur.java",
            "biblio/service/Catalogue.java",
            "biblio/service/CatalogueMemoire.java",
            "biblio/util/ValidateurIsbn.java",
        )
    }

    // ------------------------------------------------------------------ //
    // Démarrage : copie du projet réel, sous-processus, session éditeur
    // ------------------------------------------------------------------ //

    /** Copie le projet réel en zone temporaire, lance le serveur, initialise. */
    @BeforeAll
    fun demarrer() {
        assumeTrue(jar != null, "distribution lspjava absente — banc projet réel sauté (raison : pas de build de distribution)")
        val source = File(javaClass.getResource("/projetreel")!!.toURI())
        projet = File(Files.createTempDirectory("projet-reel-lspjava").toFile(), "projetreel")
        Files.createDirectories(projet!!.toPath())
        Files.walk(source.toPath()).use { paths ->
            for (path in paths) {
                val cible = projet!!.toPath().resolve(source.toPath().relativize(path).toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(cible)
                } else {
                    Files.copy(path, cible, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        racineSource = File(projet, "src/main/java")
        client = ClientEditeur(java, jar!!, racineSource!!)
    }

    // ------------------------------------------------------------------ //
    // S01 — Cycle de vie et capabilities annoncées
    // ------------------------------------------------------------------ //

    /** initialize rend serverInfo lspjava et les capabilities clés. */
    @Test
    @Order(1)
    fun s01CycleDeVieEtCapabilities() {
        val c = client ?: return fail("harnais absent")
        val resultat = assertNotNull(c.initializeResult, "initialize a rendu un résultat")
        assertEquals("lspjava", resultat.getAsJsonObject("serverInfo").get("name").asString, "serverInfo.name")
        assertTrue(
            resultat.getAsJsonObject("serverInfo").get("version").asString.isNotBlank(),
            "serverInfo.version non vide",
        )
        val caps = resultat.getAsJsonObject("capabilities")
        for (cle in listOf(
            "textDocumentSync", "hoverProvider", "completionProvider",
            "signatureHelpProvider", "definitionProvider", "typeDefinitionProvider",
            "implementationProvider", "referencesProvider", "documentSymbolProvider",
            "codeActionProvider", "documentFormattingProvider", "foldingRangeProvider",
            "renameProvider", "selectionRangeProvider", "inlayHintProvider",
            "semanticTokensProvider", "diagnosticProvider",
        )) {
            assertTrue(caps.get(cle) != null && !caps.get(cle).isJsonNull, "capability annoncée : $cle")
        }
        assertEquals(1, caps.getAsJsonObject("textDocumentSync").get("change").asInt, "synchronisation plein texte")
    }

    // ------------------------------------------------------------------ //
    // S02 — Ouverture des 6 documents, diagnostics publiés
    // ------------------------------------------------------------------ //

    /**
     * didOpen des 6 fichiers : l'erreur délibérée (méthode inexistante
     * `valideIsbn`) est publiée PAR NOTIFICATION avec son code ecj, et
     * AUCUN fichier ne reçoit le faux positif `WrongPackageStatement`
     * (régression du 04/12/2026 — paquet attendu calculé depuis le chemin
     * absolu).
     */
    @Test
    @Order(2)
    fun s02DiagnosticsPubliesSurProjetReel() {
        val c = client ?: return fail("harnais absent")
        for (nom in FICHIERS) {
            val fichier = File(racineSource, nom)
            documents[nom] = fichier
            c.notifier(
                "textDocument/didOpen",
                didOpenParams(fichier, fichier.readText()),
            )
        }
        // UNE attente par fichier (chaque publication n'arrive qu'UNE fois —
        // la consommer deux fois attendrait indéfiniment).
        val publications = FICHIERS.associateWith { c.awaitPublication(it) }
        // Aucune publication ne porte le faux positif.
        for (nom in FICHIERS) {
            val diags = publications.getValue(nom).params.getAsJsonArray("diagnostics")
            for (i in 0 until diags.size()) {
                val code = diags.get(i).asJsonObject.get("code")?.asString
                assertTrue(
                    code != "WrongPackageStatement",
                    "aucun faux positif WrongPackageStatement sur $nom : ${diags.get(i)}",
                )
            }
        }
        // L'erreur délibérée d'App.java : message EXACT du compilateur.
        val rouge = publications.getValue("biblio/App.java").params.getAsJsonArray("diagnostics")
            .map { it.asJsonObject }
            .firstOrNull { it.get("severity").asInt == 1 }
        assertNotNull(rouge, "l'erreur délibérée (valideIsbn) est publiée en sévérité ERREUR")
        assertTrue(
            rouge!!.get("message").asString.contains("valideIsbn"),
            "le message cite la méthode fautive : ${rouge.get("message")}",
        )
        assertEquals("ecj:67108964", rouge.get("code").asString, "le code ecj du « méthode inexistante »")
        // La plage pointe le sélecteur fautif.
        val ligne = ligneOf("biblio/App.java", "ValidateurIsbn.valideIsbn(")
        assertEquals(ligne, rouge.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt, "la ligne du défaut")
    }

    // ------------------------------------------------------------------ //
    // S03 — Correction à chaud : republication propre SANS re-initialize
    // ------------------------------------------------------------------ //

    /** didChange corrige `valideIsbn` → `estValide` : republication propre. */
    @Test
    @Order(3)
    fun s03CorrectionAChaudRepublicationPropre() {
        val c = client ?: return fail("harnais absent")
        val fichier = documents["biblio/App.java"]!!
        val corrige = fichier.readText().replace("valideIsbn", "estValide")
        c.notifier(
            "textDocument/didChange",
            JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    addProperty("uri", uri(fichier))
                    addProperty("version", 2)
                })
                add("contentChanges", JsonArray().apply { add(JsonObject().apply { addProperty("text", corrige) }) })
            },
        )
        val publication = c.awaitPublication("biblio/App.java") { p ->
            p.params.getAsJsonArray("diagnostics").none { d ->
                d.asJsonObject.get("message")?.asString?.contains("valideIsbn") == true
            }
        }
        assertTrue(
            publication.params.getAsJsonArray("diagnostics").none { it.asJsonObject.get("severity").asInt == 1 },
            "après correction à chaud, plus AUCUNE erreur sur App.java",
        )
    }

    // ------------------------------------------------------------------ //
    // S04 — Hover riche inter-fichiers
    // ------------------------------------------------------------------ //

    /** Hover sur l'appel `rechercherParTitre` : signature + types résolus. */
    @Test
    @Order(4)
    fun s04HoverRicheInterFichiers() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/App.java", "rechercherParTitre(")
        val reponse = c.request("textDocument/hover", positionParams("biblio/App.java", ligne, colonne))
        val contenu = reponse.getAsJsonObject("result")?.getAsJsonObject("contents")
        assertNotNull(contenu, "hover rend un contenu")
        assertEquals("markdown", contenu.get("kind").asString, "hover en markdown")
        val valeur = contenu.get("value").asString
        assertTrue(
            "rechercherParTitre(java.lang.String" in valeur,
            "la signature de l'interface est résolue : $valeur",
        )
        assertTrue(
            "java.util.List<biblio.model.Livre>" in valeur,
            "le type de retour générique est résolu : $valeur",
        )
    }

    // ------------------------------------------------------------------ //
    // S05 — Complétion membre (précision contextuelle)
    // ------------------------------------------------------------------ //

    /** Complétion après `livre.` : les 4 membres du projet, kind méthode. */
    @Test
    @Order(5)
    fun s05CompletionMembreContextuelle() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/service/CatalogueMemoire.java", "livre.titre()")
        val reponse = c.request(
            "textDocument/completion",
            completionParams("biblio/service/CatalogueMemoire.java", ligne, colonne + ".titre".length, "."),
        )
        val items = itemsOf(reponse)
        val labels = items.map { it.get("label").asString }
        for (membre in listOf("titre", "auteur", "annee", "isbn")) {
            assertTrue(membre in labels, "le membre $membre est proposé après « livre. » : $labels")
        }
        assertTrue(
            items.first { it.get("label").asString == "titre" }.get("kind").asInt == 2,
            "les membres de projet sont des kind Méthode",
        )
    }

    // ------------------------------------------------------------------ //
    // S06 — Complétion d'import (paquets du projet)
    // ------------------------------------------------------------------ //

    /** Complétion dans `import biblio.` : les sous-paquets réels. */
    @Test
    @Order(6)
    fun s06CompletionImportPaquets() {
        val c = client ?: return fail("harnais absent")
        val ligne = ligneOf("biblio/App.java", "import biblio.model.Livre;")
        val reponse = c.request(
            "textDocument/completion",
            completionParams("biblio/App.java", ligne, "import biblio.".length, "."),
        )
        val items = itemsOf(reponse)
        val labels = items.map { it.get("label").asString }
        for (paquet in listOf("model", "service", "util")) {
            assertTrue(paquet in labels, "le sous-paquet $paquet est proposé : $labels")
        }
        assertTrue(
            items.first { it.get("label").asString == "model" }.get("kind").asInt == 9,
            "les paquets sont des kind Module",
        )
    }

    // ------------------------------------------------------------------ //
    // S07 — Définition croisée (fichier D'AUTRE paquet)
    // ------------------------------------------------------------------ //

    /** Définition sur `new Livre(` : ouvre Livre.java à sa classe. */
    @Test
    @Order(7)
    fun s07DefinitionCroiseeAutrePaquet() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/App.java", "new Livre(")
        val reponse = c.request("textDocument/definition", positionParams("biblio/App.java", ligne, colonne + "new ".length))
        val locations = reponse.getAsJsonArray("result")
        assertEquals(1, locations.size(), "une seule définition de la classe")
        val location = locations.get(0).asJsonObject
        assertTrue(location.get("uri").asString.endsWith("biblio/model/Livre.java"), "la cible est le fichier source")
        val attendue = ligneOf("biblio/model/Livre.java", "public class Livre")
        assertEquals(
            attendue,
            location.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt,
            "la plage pointe la déclaration de la classe",
        )
    }

    // ------------------------------------------------------------------ //
    // S08 — Usages SANS duplication (régression chaînage 04/12/2026)
    // ------------------------------------------------------------------ //

    /**
     * Les usages de la méthode `ajouter` appelée en CHAÎNAGE
     * (`.ajouter(…).ajouter(…).ajouter(…)` sur 3 lignes) : EXACTEMENT 3
     * plages DISTINCTES, une par ligne — l'ancien calcul repliait chaque
     * maillon sur la position du PREMIER (régression mesurée).
     */
    @Test
    @Order(8)
    fun s08UsagesSansDuplicationSurChainage() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/service/CatalogueMemoire.java", "public CatalogueMemoire ajouter(")
        val reponse = c.request(
            "textDocument/references",
            positionParams("biblio/service/CatalogueMemoire.java", ligne, colonne + "public CatalogueMemoire ".length).apply {
                add("context", JsonObject().apply { addProperty("includeDeclaration", false) })
            },
        )
        val usages = reponse.getAsJsonArray("result")
        assertEquals(3, usages.size(), "3 usages de ajouter dans App.java : ${usages}")
        val lignesVues = usages
            .map { it.asJsonObject }
            .filter { it.get("uri").asString.endsWith("biblio/App.java") }
            .map { it.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt }
        val attendues = lignesOf("biblio/App.java", ".ajouter(new Livre(")
        assertEquals(attendues.size, 3, "le projet compte 3 appels chaînés")
        for (attendue in attendues) {
            assertTrue(attendue in lignesVues, "l'usage à la ligne $attendue est rendu : $lignesVues")
        }
        assertEquals(
            lignesVues.distinct().size,
            lignesVues.size,
            "AUCUNE plage dupliquée (régression chaînage) : $lignesVues",
        )
        // Chaque plage pointe le SÉLECTEUR (colonne de « ajouter »), pas le récepteur.
        for (usage in usages.map { it.asJsonObject }) {
            val texte = ligneTexte(usage.get("uri").asString, usage.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt)
            val colonneDebut = usage.getAsJsonObject("range").getAsJsonObject("start").get("character").asInt
            assertTrue(
                texte.startsWith(".ajouter(", colonneDebut - 1) || texte.startsWith("ajouter", colonneDebut),
                "la plage pointe le sélecteur : « $texte » à $colonneDebut",
            )
        }
    }

    // ------------------------------------------------------------------ //
    // S09 — Renommage sûr : éditions DISTINCTES (régression chaînage)
    // ------------------------------------------------------------------ //

    /**
     * Rename `ajouter` → `inscrire` : 3 éditions DISTINCTES dans App.java
     * (une par maillon du chaînage) + la déclaration dans
     * CatalogueMemoire.java — l'ancien calcul éditait 3 fois la MÊME plage
     * et laissait le code cassé.
     */
    @Test
    @Order(9)
    fun s09RennomageEditionsDistinctesSurChainage() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/service/CatalogueMemoire.java", "public CatalogueMemoire ajouter(")
        val reponse = c.request(
            "textDocument/rename",
            JsonObject().apply {
                add("textDocument", docParams("biblio/service/CatalogueMemoire.java"))
                add("position", position(ligne, colonne + "public CatalogueMemoire ".length))
                addProperty("newName", "inscrire")
            },
        )
        val changes = reponse.getAsJsonObject("result").getAsJsonObject("changes")
        val editionApp = changes.entrySet().firstOrNull { it.key.endsWith("biblio/App.java") }
        assertNotNull(editionApp, "le rename édite App.java")
        val editions = editionApp!!.value.asJsonArray
        assertEquals(3, editions.size(), "3 éditions dans App.java (une par maillon)")
        val lignesEditees = editions.map {
            it.asJsonObject.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt
        }
        assertEquals(
            lignesEditees.distinct().size,
            lignesEditees.size,
            "AUCUNE édition dupliquée à la même plage (régression chaînage) : $lignesEditees",
        )
        val attendues = lignesOf("biblio/App.java", ".ajouter(new Livre(")
        for (attendue in attendues) {
            assertTrue(attendue in lignesEditees, "le maillon à la ligne $attendue est édité : $lignesEditees")
        }
        // La déclaration aussi.
        val editionDecl = changes.entrySet().firstOrNull { it.key.endsWith("biblio/service/CatalogueMemoire.java") }
        assertNotNull(editionDecl, "le rename édite la déclaration dans CatalogueMemoire.java")
        val decl = editionDecl!!.value.asJsonArray.map { it.asJsonObject }
        assertEquals(1, decl.size, "une seule édition de déclaration")
        assertEquals(
            ligneOf("biblio/service/CatalogueMemoire.java", "public CatalogueMemoire ajouter("),
            decl[0].getAsJsonObject("range").getAsJsonObject("start").get("line").asInt,
            "l'édition porte la ligne de déclaration",
        )
    }

    // ------------------------------------------------------------------ //
    // S10 — Symboles de document
    // ------------------------------------------------------------------ //

    /** documentSymbol rend la classe et ses membres (hiérarchie). */
    @Test
    @Order(10)
    fun s10SymbolesDocument() {
        val c = client ?: return fail("harnais absent")
        val reponse = c.request(
            "textDocument/documentSymbol",
            JsonObject().apply { add("textDocument", docParams("biblio/service/CatalogueMemoire.java")) },
        )
        val symboles = reponse.getAsJsonArray("result")
        val classe = symboles.map { it.asJsonObject }.firstOrNull { it.get("name").asString == "CatalogueMemoire" }
        assertNotNull(classe, "la classe CatalogueMemoire est rendue")
        assertEquals(5, classe!!.get("kind").asInt, "kind Class")
        val enfants = classe.getAsJsonArray("children").map { it.asJsonObject }
        for (membre in listOf("ajouter", "rechercherParTitre", "parIsbn", "tous")) {
            assertTrue(
                enfants.any { it.get("name").asString == membre },
                "le membre $membre est rendu : ${enfants.map { it.get("name").asString }}",
            )
        }
        assertTrue(
            enfants.first { it.get("name").asString == "ajouter" }.get("kind").asInt == 6,
            "kind Method pour ajouter",
        )
    }

    // ------------------------------------------------------------------ //
    // S11 — Aide à la signature
    // ------------------------------------------------------------------ //

    /** signatureHelp dans l'appel `rechercherParTitre(…)` : la signature. */
    @Test
    @Order(11)
    fun s11AideSignature() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/App.java", "rechercherParTitre(")
        val reponse = c.request(
            "textDocument/signatureHelp",
            positionParams("biblio/App.java", ligne, colonne + "rechercherParTitre(".length),
        )
        val signatures = reponse.getAsJsonObject("result").getAsJsonArray("signatures")
        assertEquals(1, signatures.size(), "la signature résolue de l'interface")
        assertTrue(
            signatures.get(0).asJsonObject.get("label").asString.contains("rechercherParTitre(java.lang.String fragment)"),
            "le libellé porte le sélecteur et le paramètre : ${signatures.get(0)}",
        )
    }

    // ------------------------------------------------------------------ //
    // S12 — Formatage du document
    // ------------------------------------------------------------------ //

    /** Le formatage rétablit l'indentation d'un document déformé. */
    @Test
    @Order(12)
    fun s12FormatageRetablitIndentation() {
        val c = client ?: return fail("harnais absent")
        val fichier = documents["biblio/service/CatalogueMemoire.java"]!!
        // Déformation DÉTERMINISTE : le corps du document perd une indentation.
        val original = fichier.readText()
        val deforme = original.lines().joinToString("\n") { ligne ->
            if (ligne.startsWith("        ")) ligne.removePrefix("    ") else ligne
        }
        assertTrue(deforme != original, "la déformation a changé le document")
        c.notifier(
            "textDocument/didChange",
            JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    addProperty("uri", uri(fichier))
                    addProperty("version", 2)
                })
                add("contentChanges", JsonArray().apply { add(JsonObject().apply { addProperty("text", deforme) }) })
            },
        )
        // Laisse la republication passer (le contenu déformé est légitime).
        val reponse = c.request(
            "textDocument/formatting",
            JsonObject().apply {
                add("textDocument", docParams("biblio/service/CatalogueMemoire.java"))
                add("options", JsonObject().apply {
                    addProperty("tabSize", 4)
                    addProperty("insertSpaces", true)
                })
            },
        )
        val edits = reponse.getAsJsonArray("result")
        assertTrue(edits != null && edits.size() > 0, "le formatage rend des éditions")
        val complet = edits.map { it.asJsonObject }
            .first { it.get("range") == null || it.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt == 0 }
        val texte = complet.get("newText").asString
        assertTrue(
            "\n        List<Livre> trouves = new ArrayList<>();" in texte,
            "l'indentation à 8 espaces du CORPS de méthode est rétablie",
        )
        assertTrue(
            "\n        livres.add(livre);" in texte,
            "l'indentation du corps de ajouter est rétablie",
        )
        assertTrue(
            "\n    @Override" in texte,
            "l'indentation des membres de classe est préservée",
        )
    }

    // ------------------------------------------------------------------ //
    // S13 — Fermeture propre de la session
    // ------------------------------------------------------------------ //

    /** shutdown puis exit : arrêt propre du processus (code 0). */
    @Test
    @Order(13)
    fun s13FermeturePropre() {
        val c = client ?: return fail("harnais absent")
        val arret = c.request("shutdown", JsonObject())
        assertNotNull(arret.get("result"), "shutdown rend un résultat")
        c.notifier("exit", JsonObject())
        assertTrue(c.attendreSortie(90), "exit arrête le processus sous 90 s")
        assertEquals(0, c.process.exitValue(), "code de sortie propre après exit")
    }

    // ------------------------------------------------------------------ //
    // Aides : positions calculées depuis le contenu RÉEL du projet
    // ------------------------------------------------------------------ //

    /**
     * L'URI `file://` CANONIQUE d'un document (la forme du serveur :
     * `file://` + chemin absolu — `File.toURI()` rend `file:/`, une
     * barre seule, que le serveur ACCEPTE mais ne rend jamais).
     */
    private fun uri(fichier: File): String = "file://" + fichier.absolutePath

    /** L'URI canonique d'un document par son nom relatif dans la racine. */
    private fun uri(nom: String): String = uri(File(racineSource, nom))

    /** Le texte d'une ligne d'un document du projet (0-based). */
    private fun ligneTexte(uri: String, ligne: Int): String {
        val fichier = documents.entries.first { uri(it.value) == uri }.value
        return fichier.readText().lines()[ligne]
    }

    /** La ligne 0-based contenant le motif, ou échec. */
    private fun ligneOf(nom: String, motif: String): Int {
        val fichier = File(racineSource, nom)
        val ligne = fichier.readText().lines().indexOfFirst { motif in it }
        assertTrue(ligne >= 0, "le motif « $motif » existe dans $nom")
        return ligne
    }

    /** TOUTES les lignes 0-based contenant le motif. */
    private fun lignesOf(nom: String, motif: String): List<Int> {
        val fichier = File(racineSource, nom)
        return fichier.readText().lines().withIndex().filter { motif in it.value }.map { it.index }
    }

    /** La position (ligne, colonne 0-based) de la PREMIÈRE occurrence du motif. */
    private fun positionOf(nom: String, motif: String): Pair<Int, Int> {
        val fichier = File(racineSource, nom)
        val lignes = fichier.readText().lines()
        val ligne = lignes.indexOfFirst { motif in it }
        assertTrue(ligne >= 0, "le motif « $motif » existe dans $nom")
        return ligne to lignes[ligne].indexOf(motif)
    }

    /** Les paramètres textDocument d'un document du projet. */
    private fun docParams(nom: String): JsonObject = JsonObject().apply {
        addProperty("uri", uri(nom))
    }

    /** Une position LSP (0-based). */
    private fun position(ligne: Int, colonne: Int): JsonObject = JsonObject().apply {
        addProperty("line", ligne)
        addProperty("character", colonne)
    }

    /** Les paramètres position (hover, définition, usages…). */
    private fun positionParams(nom: String, ligne: Int, colonne: Int): JsonObject = JsonObject().apply {
        add("textDocument", docParams(nom))
        add("position", position(ligne, colonne))
    }

    /** Les paramètres de complétion (déclencheur « . »). */
    private fun completionParams(nom: String, ligne: Int, colonne: Int, declencheur: String): JsonObject =
        JsonObject().apply {
            add("textDocument", docParams(nom))
            add("position", position(ligne, colonne))
            add("context", JsonObject().apply {
                addProperty("triggerKind", 2)
                addProperty("triggerCharacter", declencheur)
            })
        }

    /** Les paramètres de didOpen : document plein texte. */
    private fun didOpenParams(fichier: File, texte: String): JsonObject = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", uri(fichier))
            addProperty("languageId", "java")
            addProperty("version", 1)
            addProperty("text", texte)
        })
    }

    /** Les items d'une réponse de complétion (forme liste ou objet). */
    private fun itemsOf(reponse: JsonObject): List<JsonObject> {
        val resultat = reponse.get("result")
        val items = when {
            resultat == null || resultat.isJsonNull -> null
            resultat.isJsonObject -> resultat.asJsonObject.getAsJsonArray("items")
            else -> resultat.asJsonArray
        } ?: return emptyList()
        return items.map { it.asJsonObject }
    }

    // ------------------------------------------------------------------ //
    // Harnais : le client éditeur (sous-processus + trames JSON-RPC)
    // ------------------------------------------------------------------ //

    /**
     * Le client éditeur du banc : lance le serveur en sous-processus,
     * écrit les trames, attend les réponses PAR ID et les notifications
     * PAR (méthode + prédicat) — le rythme d'un vrai client LSP, chaque
     * requête attend sa réponse avant la suivante.
     */
    private class ClientEditeur(java: String, jar: File, private val racine: File) {

        /** Le processus serveur (le jar déployé, comme un éditeur le lance). */
        val process: Process = ProcessBuilder(java, "-jar", jar.absolutePath, "--stdio", "--racine", racine.absolutePath)
            .redirectErrorStream(false)
            .start()

        /** La réponse `initialize` (consommée à la construction). */
        val initializeResult: JsonObject?

        /** Le lecteur de trames en tâche de fond. */
        private val reader = JsonRpcReader(process.inputStream)

        init {
            // Drainage de stderr (bannière, journal) en tâche de fond.
            Thread {
                try {
                    process.errorStream.readBytes()
                } catch (_: Exception) {
                    // fin du processus : drainage terminé
                }
            }.apply { isDaemon = true }.start()

            // La session s'ouvre comme un éditeur : initialize → initialized.
            write(request(1, "initialize", JsonObject().apply {
                addProperty("processId", null as String?)
                addProperty("rootUri", racine.toURI().toString())
                add("capabilities", JsonObject())
            }))
            val reponse = reader.await(1, 90_000)
            initializeResult = reponse?.getAsJsonObject("result")
            assertNotNull(initializeResult, "initialize rend un résultat : $reponse")
            write(notification("initialized", JsonObject()))
        }

        /** Écrit une trame JSON-RPC sur le flux (en-têtes + corps UTF-8). */
        private fun write(json: JsonObject) {
            val body = json.toString().toByteArray(Charsets.UTF_8)
            process.outputStream.write("Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
            process.outputStream.write(body)
            process.outputStream.flush()
        }

        /** Compteur d'identifiants de requêtes. */
        private var prochainId = 2

        /** Envoie une REQUÊTE et attend SA réponse (id unique). */
        fun request(method: String, params: JsonObject): JsonObject {
            val id = prochainId++
            write(request(id, method, params))
            val reponse = assertNotNull(reader.await(id, 90_000), "réponse de $method")
            if (reponse.get("error") != null) {
                fail("$method a rendu une erreur : ${reponse.get("error")}")
            }
            return reponse
        }

        /** Envoie une NOTIFICATION (sans attente). */
        fun notifier(method: String, params: JsonObject) {
            write(notification(method, params))
        }

        /** Attend la publication de diagnostics d'un document précis. */
        fun awaitPublication(nomRelatif: String, predicat: (Publication) -> Boolean = { true }): Publication {
            val uriAttendu = "file://" + File(racine, nomRelatif).absolutePath
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
            var derniere: Publication? = null
            while (System.nanoTime() < deadline) {
                val message = reader.pollMessage(TimeUnit.SECONDS.toNanos(2))
                    ?: continue
                if (message.get("method")?.asString != "textDocument/publishDiagnostics") continue
                val publication = Publication(message.getAsJsonObject("params"))
                if (publication.params.get("uri").asString != uriAttendu) continue
                derniere = publication
                if (predicat(publication)) return publication
            }
            return fail("aucune publication de diagnostics satisfaisante pour $nomRelatif — dernière vue : $derniere")
        }

        /** Attend la fin du processus (vrai si sorti avant le délai). */
        fun attendreSortie(secondes: Long): Boolean = process.waitFor(secondes, TimeUnit.SECONDS)

        /** Construit une REQUÊTE (id numérique). */
        private fun request(id: Int, method: String, params: JsonObject): JsonObject =
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("id", id)
                addProperty("method", method)
                add("params", params)
            }

        /** Construit une NOTIFICATION (sans id). */
        private fun notification(method: String, params: JsonObject): JsonObject =
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("method", method)
                add("params", params)
            }

        /** Une publication de diagnostics (params bruts). */
        class Publication(val params: JsonObject) {
            override fun toString(): String = params.toString()
        }

        /**
         * Lecteur de trames JSON-RPC en tâche de fond : pousse chaque
         * message complet dans une file ; les tests attendent par id
         * ([await]) ou par méthode au fil de l'eau ([pollMessage]).
         */
        private class JsonRpcReader(stream: InputStream) : Thread() {
            private val messages = LinkedBlockingQueue<JsonObject>()
            private val input = BufferedInputStream(stream)

            init {
                isDaemon = true
                start()
            }

            override fun run() {
                try {
                    while (true) {
                        var length = -1
                        while (true) {
                            val line = readLine() ?: return
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                length = line.substringAfter(':').trim().toInt()
                            }
                        }
                        if (length <= 0) continue
                        val body = ByteArray(length)
                        var read = 0
                        while (read < length) {
                            val n = input.read(body, read, length - read)
                            if (n < 0) return
                            read += n
                        }
                        messages.add(JsonParser.parseString(String(body, Charsets.UTF_8)).asJsonObject)
                    }
                } catch (_: Exception) {
                    // Flux fermé (arrêt du serveur) : le lecteur s'éteint.
                }
            }

            /** Lit une ligne terminée par CRLF (octet par octet). */
            private fun readLine(): String? {
                val bytes = mutableListOf<Byte>()
                while (true) {
                    val byte = input.read()
                    if (byte < 0) return if (bytes.isEmpty()) null else bytes.toByteArray().decodeToString()
                    if (byte == '\n'.code) {
                        if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.removeAt(bytes.size - 1)
                        return bytes.toByteArray().decodeToString()
                    }
                    bytes.add(byte.toByte())
                }
            }

            /** Attend la réponse portant cet id (les notifications passent). */
            fun await(id: Int, timeoutMs: Long): JsonObject? {
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                val seen = mutableListOf<JsonObject>()
                while (System.nanoTime() < deadline) {
                    val message = messages.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                    val messageId = message.get("id") ?: run {
                        seen.add(message); continue
                    }
                    if (messageId.asInt == id) {
                        messages.addAll(seen)
                        return message
                    }
                    seen.add(message)
                }
                seen.addAll(messages)
                return fail("aucune réponse pour id=$id — messages vus : $seen")
            }

            /** Le PROCHAIN message quel qu'il soit (réponse ou notification). */
            fun pollMessage(timeoutNanos: Long): JsonObject? {
                val deadline = System.nanoTime() + timeoutNanos
                while (true) {
                    val restant = deadline - System.nanoTime()
                    if (restant <= 0) return null
                    return messages.poll(restant, TimeUnit.NANOSECONDS)
                }
            }
        }
    }
}
