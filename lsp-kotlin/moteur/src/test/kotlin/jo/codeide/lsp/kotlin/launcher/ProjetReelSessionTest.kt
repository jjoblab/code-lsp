package jo.codeide.lsp.kotlin.launcher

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
 * BANC PROJET RÉEL de la distribution autonome `lspkotlin` : le jar DÉPLOYÉ
 * (`build/distribution/lspkotlin/`) est lancé comme un VRAI SOUS-PROCESSUS
 * sur stdio contre un PROJET RÉEL multi-fichiers commis dans le dépôt
 * (`src/test/resources/projetreel/` — 6 fichiers Kotlin, 3 paquets, data
 * classes, interface + implémentation, appels CHAÎNÉS sur 3 lignes, erreur
 * délibérée `valideIsbn`), NOURRI avec le kotlin-stdlib de la distribution
 * (`--jar` — le régime pleine capacité documenté par USAGE §6).
 *
 * Ce que le banc éprouve, que la fumée (un fichier, un hover) et les tests
 * in-process n'éprouvent pas : le NOURRISSAGE `--jar` du serveur autonome
 * (régression du 05/12/2026 : le lanceur ne transmettait JAMAIS le
 * classpath au MOTEUR nourricier — la passe de l'index partagé ne
 * démarrait pas, `kt.unresolved` restait muet et la complétion membre des
 * types stdlib était vide), l'attente de la passe d'index puis la
 * republication AVEC le diagnostic exact, la correction à chaud, la
 * navigation croisée inter-fichiers, les usages DISTINCTS du chaînage
 * `.ajouter(…).ajouter(…).ajouter(…)`, le renommage sûr, la complétion
 * d'import sur le texte FRAPPÉ (didChange avec `import kotlin.` en cours)
 * et le formatage.
 *
 * Porte de sortie honnête : sans `launcher.distribution` ni jar déployé, le
 * banc S'AUTO-SKIP avec raison.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(OrderAnnotation::class)
class ProjetReelSessionTest {

    private val distDir: File? =
        System.getProperty("launcher.distribution")?.let(::File)?.takeIf { it.isDirectory }

    private val jar: File? = distDir?.resolve("lib/lspkotlin.jar")?.takeIf { it.isFile }

    /** Le kotlin-stdlib de la distribution (le nourrissage `--jar`). */
    private val stdlib: File? =
        distDir?.resolve("lib")?.listFiles { f -> f.name.startsWith("kotlin-stdlib-") && f.name.endsWith(".jar") }
            ?.firstOrNull()

    private val java: String =
        File(File(System.getProperty("java.home"), "bin"), "java").absolutePath

    private var racineSource: File? = null

    private var client: ClientEditeur? = null

    companion object {
        private val FICHIERS = listOf(
            "biblio/App.kt",
            "biblio/model/Livre.kt",
            "biblio/model/Auteur.kt",
            "biblio/service/Catalogue.kt",
            "biblio/service/CatalogueMemoire.kt",
            "biblio/util/ValidateurIsbn.kt",
        )
    }

    @BeforeAll
    fun demarrer() {
        assumeTrue(jar != null, "distribution lspkotlin absente — banc projet réel sauté (raison : pas de build de distribution)")
        assumeTrue(stdlib != null, "kotlin-stdlib absente de la distribution — banc sauté")
        val source = File(javaClass.getResource("/projetreel")!!.toURI())
        val projet = File(Files.createTempDirectory("projet-reel-lspkotlin").toFile(), "projetreel")
        Files.createDirectories(projet.toPath())
        Files.walk(source.toPath()).use { paths ->
            for (path in paths) {
                val cible = projet.toPath().resolve(source.toPath().relativize(path).toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(cible)
                } else {
                    Files.copy(path, cible, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        racineSource = File(projet, "src/main/kotlin")
        client = ClientEditeur(java, jar!!, racineSource!!, stdlib!!)
    }

    // S01 — cycle de vie et capabilities
    @Test
    @Order(1)
    fun s01CycleDeVieEtCapabilities() {
        val c = client ?: return fail("harnais absent")
        val resultat = assertNotNull(c.initializeResult, "initialize a rendu un résultat")
        assertEquals("lspkotlin", resultat.getAsJsonObject("serverInfo").get("name").asString, "serverInfo.name")
        assertTrue(resultat.getAsJsonObject("serverInfo").get("version").asString.isNotBlank(), "serverInfo.version non vide")
        val caps = resultat.getAsJsonObject("capabilities")
        for (cle in listOf(
            "textDocumentSync", "hoverProvider", "completionProvider",
            "signatureHelpProvider", "definitionProvider", "typeDefinitionProvider",
            "implementationProvider", "referencesProvider", "documentSymbolProvider",
            "workspaceSymbolProvider", "codeActionProvider", "documentFormattingProvider",
            "documentRangeFormattingProvider", "foldingRangeProvider",
            "renameProvider", "selectionRangeProvider", "inlayHintProvider",
            "semanticTokensProvider", "codeLensProvider", "typeHierarchyProvider",
            "callHierarchyProvider", "linkedEditingRangeProvider", "colorProvider",
            "documentHighlightProvider", "documentOnTypeFormattingProvider",
        )) {
            assertTrue(caps.get(cle) != null && !caps.get(cle).isJsonNull, "capability annoncée : $cle")
        }
    }

    // S02 — ouverture, attente de l'index, republication AVEC l'erreur
    @Test
    @Order(2)
    fun s02DiagnosticsApresNourrissage() {
        val c = client ?: return fail("harnais absent")
        for (nom in FICHIERS) {
            val fichier = File(racineSource, nom)
            c.notifier("textDocument/didOpen", didOpenParams(fichier, fichier.readText()))
        }
        // La passe d'index du moteur nourricier est ASYNCHRONE : on attend
        // qu'elle couvre le classpath en sondant la complétion membre (les
        // items stdlib n'arrivent qu'index couvert — le guichet).
        assertTrue(c.attendreIndexCouvert(), "la passe d'index du moteur couvre le classpath nourri (régression --jar)")
        // didChange (même texte, version 2) : la republication porte
        // l'erreur délibérée — preuve que le nourrissage --jar atteint
        // le guichet des diagnostics.
        val fichier = File(racineSource, "biblio/App.kt")
        c.notifier("textDocument/didChange", changeParams(fichier, fichier.readText(), 2))
        val publication = c.awaitPublication("biblio/App.kt") { p ->
            (p.params.get("version")?.asInt ?: 0) >= 2
        }
        val rouge = publication.params.getAsJsonArray("diagnostics")
            .map { it.asJsonObject }
            .firstOrNull { it.get("severity")?.asInt == 1 }
        assertNotNull(rouge, "l'erreur délibérée (valideIsbn) est publiée en sévérité ERREUR : ${publication.params}")
        assertEquals("kt.unresolved", rouge!!.get("code").asString, "le code du diagnostic")
        assertTrue(
            rouge.get("message").asString.contains("valideIsbn"),
            "le message cite la référence fautive : ${rouge.get("message")}",
        )
    }

    // S03 — correction à chaud → republication propre
    @Test
    @Order(3)
    fun s03CorrectionAChaudRepublicationPropre() {
        val c = client ?: return fail("harnais absent")
        val fichier = File(racineSource, "biblio/App.kt")
        val corrige = fichier.readText().replace("valideIsbn", "estValide")
        c.notifier("textDocument/didChange", changeParams(fichier, corrige, 3))
        val publication = c.awaitPublication("biblio/App.kt") { p ->
            p.params.getAsJsonArray("diagnostics").none { it.asJsonObject.get("severity")?.asInt == 1 }
        }
        assertEquals(
            0,
            publication.params.getAsJsonArray("diagnostics").size(),
            "après correction à chaud, plus AUCUNE erreur sur App.kt",
        )
    }

    // S04 — hover riche (signature + KDoc)
    @Test
    @Order(4)
    fun s04HoverRicheAvecKdoc() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/App.kt", "rechercherParTitre(")
        val reponse = c.request("textDocument/hover", positionParams("biblio/App.kt", ligne, colonne))
        val contenu = reponse.getAsJsonObject("result")?.getAsJsonObject("contents")
        assertNotNull(contenu, "hover rend un contenu")
        assertEquals("markdown", contenu.get("kind").asString, "hover en markdown")
        val valeur = contenu.get("value").asString
        assertTrue("fun rechercherParTitre(fragment: String): List<Livre>" in valeur, "la signature est résolue : $valeur")
        assertTrue("Recherche les livres" in valeur, "la KDoc est rendue : $valeur")
    }

    // S05 — complétion membre contextuelle (types PROJET + stdlib)
    @Test
    @Order(5)
    fun s05CompletionMembreContextuelle() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/service/CatalogueMemoire.kt", "it.titre.")
        val reponse = c.request(
            "textDocument/completion",
            completionParams("biblio/service/CatalogueMemoire.kt", ligne, colonne + "it.".length, "."),
        )
        val labels = itemsOf(reponse).map { it.get("label").asString }
        for (membre in listOf("titre", "auteur", "annee", "isbn")) {
            assertTrue(membre in labels, "le membre $membre est proposé après « it. » : $labels")
        }
        assertTrue("let" in labels, "les extensions stdlib (let) sont proposées une fois l'index nourri : $labels")
    }

    // S06 — complétion d'import sur le texte FRAPPÉ (flux éditeur réel)
    @Test
    @Order(6)
    fun s06CompletionImportSurTexteFrappe() {
        val c = client ?: return fail("harnais absent")
        val fichier = File(racineSource, "biblio/App.kt")
        val original = fichier.readText()
        // L'éditeur FRAPPE : le tampon contient `import kotlin.` inachevé.
        val frappe = original.replaceFirst("import biblio.model.Livre", "import kotlin.\nimport biblio.model.Livre")
        c.notifier("textDocument/didChange", changeParams(fichier, frappe, 4))
        var labels: List<String> = emptyList()
        try {
            val reponse = c.request(
                "textDocument/completion",
                completionParams("biblio/App.kt", 3, "import kotlin.".length, "."),
            )
            labels = itemsOf(reponse).map { it.get("label").asString }
        } finally {
            // Le tampon redevient l'original AVANT toute assertion : les
            // étapes suivantes positionnent sur le texte original.
            c.notifier("textDocument/didChange", changeParams(fichier, original, 5))
        }
        assertTrue(
            "collections" in labels,
            "les sous-paquets du stdlib nourri (kotlin.collections…) sont proposés à l'import : $labels",
        )
    }

    // S07 — définition croisée inter-paquets
    @Test
    @Order(7)
    fun s07DefinitionCroiseeAutrePaquet() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/App.kt", "Livre(\"Le Procès\"")
        val reponse = c.request("textDocument/definition", positionParams("biblio/App.kt", ligne, colonne))
        val locations = reponse.getAsJsonArray("result")
        assertEquals(1, locations.size(), "une seule définition de la classe")
        val location = locations.get(0).asJsonObject
        assertTrue(location.get("uri").asString.endsWith("biblio/model/Livre.kt"), "la cible est le fichier source")
        assertEquals(
            ligneOf("biblio/model/Livre.kt", "data class Livre"),
            location.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt,
            "la plage pointe la déclaration",
        )
    }

    // S08 — usages DISTINCTS du chaînage (3 lignes)
    @Test
    @Order(8)
    fun s08UsagesSansDuplicationSurChainage() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/service/CatalogueMemoire.kt", "fun ajouter(")
        val reponse = c.request(
            "textDocument/references",
            positionParams("biblio/service/CatalogueMemoire.kt", ligne, colonne + "fun ".length).apply {
                add("context", JsonObject().apply { addProperty("includeDeclaration", false) })
            },
        )
        val usages = reponse.getAsJsonArray("result")
        assertEquals(3, usages.size(), "3 usages de ajouter dans App.kt : $usages")
        val lignesVues = usages.map { it.asJsonObject }
            .filter { it.get("uri").asString.endsWith("biblio/App.kt") }
            .map { it.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt }
        val attendues = lignesOf("biblio/App.kt", ".ajouter(Livre(")
        assertEquals(attendues.size, 3, "le projet compte 3 appels chaînés")
        for (attendue in attendues) assertTrue(attendue in lignesVues, "l'usage à la ligne $attendue est rendu : $lignesVues")
        assertEquals(lignesVues.distinct().size, lignesVues.size, "AUCUNE plage dupliquée : $lignesVues")
    }

    // S09 — renommage sûr : éditions DISTINCTES
    @Test
    @Order(9)
    fun s09RennomageEditionsDistinctesSurChainage() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/service/CatalogueMemoire.kt", "fun ajouter(")
        val reponse = c.request(
            "textDocument/rename",
            JsonObject().apply {
                add("textDocument", docParams("biblio/service/CatalogueMemoire.kt"))
                add("position", position(ligne, colonne + "fun ".length))
                addProperty("newName", "inscrire")
            },
        )
        val changes = reponse.getAsJsonObject("result").getAsJsonObject("changes")
        val editionApp = changes.entrySet().firstOrNull { it.key.endsWith("biblio/App.kt") }
        assertNotNull(editionApp, "le rename édite App.kt")
        val lignesEditees = editionApp!!.value.asJsonArray.map {
            it.asJsonObject.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt
        }
        assertEquals(3, lignesEditees.size, "3 éditions dans App.kt (une par maillon)")
        assertEquals(lignesEditees.distinct().size, lignesEditees.size, "AUCUNE édition dupliquée : $lignesEditees")
        for (attendue in lignesOf("biblio/App.kt", ".ajouter(Livre(")) {
            assertTrue(attendue in lignesEditees, "le maillon à la ligne $attendue est édité : $lignesEditees")
        }
        val editionDecl = changes.entrySet().firstOrNull { it.key.endsWith("biblio/service/CatalogueMemoire.kt") }
        assertNotNull(editionDecl, "le rename édite la déclaration")
    }

    // S10 — symboles de document
    @Test
    @Order(10)
    fun s10SymbolesDocument() {
        val c = client ?: return fail("harnais absent")
        val reponse = c.request(
            "textDocument/documentSymbol",
            JsonObject().apply { add("textDocument", docParams("biblio/service/CatalogueMemoire.kt")) },
        )
        val symboles = reponse.getAsJsonArray("result").map { it.asJsonObject }
        val classe = symboles.firstOrNull { it.get("name").asString == "CatalogueMemoire" }
        assertNotNull(classe, "la classe CatalogueMemoire est rendue")
        assertEquals(5, classe!!.get("kind").asInt, "kind Class")
        for (membre in listOf("ajouter", "rechercherParTitre", "parIsbn", "tous")) {
            assertTrue(membre in symboles.map { it.get("name").asString }, "le membre $membre est rendu")
        }
        assertEquals(12, symboles.first { it.get("name").asString == "ajouter" }.get("kind").asInt, "kind Function pour ajouter")
    }

    // S11 — aide à la signature
    @Test
    @Order(11)
    fun s11AideSignature() {
        val c = client ?: return fail("harnais absent")
        val (ligne, colonne) = positionOf("biblio/App.kt", "rechercherParTitre(")
        val reponse = c.request(
            "textDocument/signatureHelp",
            positionParams("biblio/App.kt", ligne, colonne + "rechercherParTitre(".length),
        )
        val signatures = reponse.getAsJsonObject("result").getAsJsonArray("signatures")
        assertEquals(1, signatures.size(), "la signature résolue de l'interface")
        assertTrue(
            signatures.get(0).asJsonObject.get("label").asString.contains("rechercherParTitre(fragment: String)"),
            "le libellé porte le sélecteur et le paramètre : ${signatures.get(0)}",
        )
    }

    // S12 — formatage : l'indentation exagérée est rétablie
    @Test
    @Order(12)
    fun s12FormatageRetablitIndentation() {
        val c = client ?: return fail("harnais absent")
        val fichier = File(racineSource, "biblio/service/CatalogueMemoire.kt")
        val original = fichier.readText()
        // Déformation DÉTERMINISTE : chaque ligne de corps (8 espaces)
        // reçoit 4 espaces DE TROP (12).
        val deforme = original.lines().joinToString("\n") { ligne ->
            if (ligne.startsWith("        ")) "    " + ligne else ligne
        }
        assertTrue(deforme != original, "la déformation a changé le document")
        c.notifier("textDocument/didChange", changeParams(fichier, deforme, 4))
        val reponse = c.request(
            "textDocument/formatting",
            JsonObject().apply {
                add("textDocument", docParams("biblio/service/CatalogueMemoire.kt"))
                add("options", JsonObject().apply {
                    addProperty("tabSize", 4)
                    addProperty("insertSpaces", true)
                })
            },
        )
        val edits = reponse.getAsJsonArray("result")
        assertTrue(edits != null && edits.size() > 0, "le formatage rend des éditions")
        // Application des éditions (plages d'une seule ligne) : le texte
        // résultant ne contient PLUS la ligne de corps à 12 espaces.
        val lignes = deforme.lines().toMutableList()
        for (edit in edits.map { it.asJsonObject }.sortedByDescending {
            it.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt
        }) {
            val debut = edit.getAsJsonObject("range").getAsJsonObject("start")
            val fin = edit.getAsJsonObject("range").getAsJsonObject("end")
            if (debut.get("line").asInt == fin.get("line").asInt) {
                val l = debut.get("line").asInt
                val texte = lignes[l]
                lignes[l] = texte.substring(0, debut.get("character").asInt) +
                    edit.get("newText").asString +
                    texte.substring(fin.get("character").asInt)
            }
        }
        val resultat = lignes.joinToString("\n")
        assertTrue(
            "\n            livres.filter" !in resultat,
            "aucune ligne de corps à 12 espaces ne survit au formatage",
        )
    }

    // S13 — fermeture propre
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
    // Aides
    // ------------------------------------------------------------------ //

    private fun uri(fichier: File): String = "file://" + fichier.absolutePath
    private fun uri(nom: String): String = uri(File(racineSource, nom))

    private fun ligneOf(nom: String, motif: String): Int {
        val ligne = File(racineSource, nom).readText().lines().indexOfFirst { motif in it }
        assertTrue(ligne >= 0, "le motif « $motif » existe dans $nom")
        return ligne
    }

    private fun lignesOf(nom: String, motif: String): List<Int> =
        File(racineSource, nom).readText().lines().withIndex().filter { motif in it.value }.map { it.index }

    private fun positionOf(nom: String, motif: String): Pair<Int, Int> {
        val lignes = File(racineSource, nom).readText().lines()
        val ligne = lignes.indexOfFirst { motif in it }
        assertTrue(ligne >= 0, "le motif « $motif » existe dans $nom")
        return ligne to lignes[ligne].indexOf(motif)
    }

    private fun docParams(nom: String): JsonObject = JsonObject().apply { addProperty("uri", uri(nom)) }

    private fun position(ligne: Int, colonne: Int): JsonObject = JsonObject().apply {
        addProperty("line", ligne)
        addProperty("character", colonne)
    }

    private fun positionParams(nom: String, ligne: Int, colonne: Int): JsonObject = JsonObject().apply {
        add("textDocument", docParams(nom))
        add("position", position(ligne, colonne))
    }

    private fun completionParams(nom: String, ligne: Int, colonne: Int, declencheur: String): JsonObject =
        JsonObject().apply {
            add("textDocument", docParams(nom))
            add("position", position(ligne, colonne))
            add("context", JsonObject().apply {
                addProperty("triggerKind", 2)
                addProperty("triggerCharacter", declencheur)
            })
        }

    private fun didOpenParams(fichier: File, texte: String): JsonObject = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", uri(fichier))
            addProperty("languageId", "kotlin")
            addProperty("version", 1)
            addProperty("text", texte)
        })
    }

    private fun changeParams(fichier: File, texte: String, version: Int): JsonObject = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", uri(fichier))
            addProperty("version", version)
        })
        add("contentChanges", JsonArray().apply { add(JsonObject().apply { addProperty("text", texte) }) })
    }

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

    private class ClientEditeur(java: String, jar: File, private val racine: File, stdlib: File) {

        val process: Process = ProcessBuilder(
            java, "-jar", jar.absolutePath,
            "--stdio", "--racine", racine.absolutePath,
            "--jar", stdlib.absolutePath,
        ).redirectErrorStream(false).start()

        val initializeResult: JsonObject?

        private val reader = JsonRpcReader(process.inputStream)

        init {
            Thread {
                try {
                    process.errorStream.readBytes()
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true }.start()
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

        /** Vrai dès que la passe d'index couvre le classpath (complétion membre non vide). */
        fun attendreIndexCouvert(maxSecondes: Long = 120): Boolean {
            val fichier = File(racine, "biblio/service/CatalogueMemoire.kt")
            val lignes = fichier.readText().lines()
            val ligne = lignes.indexOfFirst { "it.titre." in it }
            val colonne = lignes[ligne].indexOf("it.titre.")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(maxSecondes)
            while (System.nanoTime() < deadline) {
                val reponse = request(
                    "textDocument/completion",
                    completionParams(racine, fichier, ligne, colonne + "it.".length),
                )
                val resultat = reponse.get("result")
                val items = when {
                    resultat == null || resultat.isJsonNull -> null
                    resultat.isJsonObject -> resultat.asJsonObject.getAsJsonArray("items")
                    else -> resultat.asJsonArray
                }
                if (items != null && items.size() > 0) return true
                Thread.sleep(1000)
            }
            return false
        }

        private fun write(json: JsonObject) {
            val body = json.toString().toByteArray(Charsets.UTF_8)
            process.outputStream.write("Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
            process.outputStream.write(body)
            process.outputStream.flush()
        }

        private var prochainId = 2

        fun request(method: String, params: JsonObject): JsonObject {
            val id = prochainId++
            write(request(id, method, params))
            val reponse = assertNotNull(reader.await(id, 90_000), "réponse de $method")
            if (reponse.get("error") != null) {
                fail("$method a rendu une erreur : ${reponse.get("error")}")
            }
            return reponse
        }

        fun notifier(method: String, params: JsonObject) {
            write(notification(method, params))
        }

        fun awaitPublication(nomRelatif: String, predicat: (Publication) -> Boolean = { true }): Publication {
            val uriAttendu = "file://" + File(racine, nomRelatif).absolutePath
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
            var derniere: Publication? = null
            while (System.nanoTime() < deadline) {
                val message = reader.pollMessage(TimeUnit.SECONDS.toNanos(2)) ?: continue
                if (message.get("method")?.asString != "textDocument/publishDiagnostics") continue
                val publication = Publication(message.getAsJsonObject("params"))
                if (publication.params.get("uri").asString != uriAttendu) continue
                derniere = publication
                if (predicat(publication)) return publication
            }
            return fail("aucune publication de diagnostics satisfaisante pour $nomRelatif — dernière vue : $derniere")
        }

        fun attendreSortie(secondes: Long): Boolean = process.waitFor(secondes, TimeUnit.SECONDS)

        private fun request(id: Int, method: String, params: JsonObject): JsonObject =
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("id", id)
                addProperty("method", method)
                add("params", params)
            }

        private fun notification(method: String, params: JsonObject): JsonObject =
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("method", method)
                add("params", params)
            }

        private fun didOpenParams(fichier: File, texte: String): JsonObject = JsonObject().apply {
            add("textDocument", JsonObject().apply {
                addProperty("uri", "file://" + fichier.absolutePath)
                addProperty("languageId", "kotlin")
                addProperty("version", 1)
                addProperty("text", texte)
            })
        }

        private fun completionParams(racine: File, fichier: File, ligne: Int, colonne: Int): JsonObject =
            JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", "file://" + fichier.absolutePath) })
                add("position", JsonObject().apply {
                    addProperty("line", ligne)
                    addProperty("character", colonne)
                })
                add("context", JsonObject().apply {
                    addProperty("triggerKind", 2)
                    addProperty("triggerCharacter", ".")
                })
            }

        class Publication(val params: JsonObject) {
            override fun toString(): String = params.toString()
        }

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
                }
            }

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
