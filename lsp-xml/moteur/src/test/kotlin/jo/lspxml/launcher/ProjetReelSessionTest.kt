package jo.lspxml.launcher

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
import org.junit.Assert
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * BANC PROJET RÉEL de la distribution autonome `lspxml` : le jar DÉPLOYÉ
 * (`build/distribution/lspxml/`) est lancé comme un VRAI SOUS-PROCESSUS
 * sur stdio (`--racine`) contre un PROJET ANDROID RÉEL commis dans le
 * dépôt (`src/test/resources/projetreel/` — AndroidManifest, values
 * strings/colors/themes, layout, menu, drawable : références
 * `@string/…`/`@color/…` croisées entre fichiers), et la session suit le
 * rythme d'un ÉDITEUR.
 *
 * Ce que le banc éprouve, que la fumée (un document, un diagnostic) et les
 * tests in-process n'éprouvent pas : l'INDEX des RESSOURCES DU PROJET
 * (XE3 — le `--racine` nourrit le scan de `res/`), les diagnostics de
 * structure publiés par notification puis REPUBLIÉS propres après la
 * correction à chaud, la complétion des ressources du projet après `@`,
 * la DÉFINITION d'une référence `@string/…` VERS son fichier de
 * déclaration, les références croisées, le formatage, les symboles de
 * document et l'arrêt propre (exit code 0).
 *
 * Porte de sortie honnête : sans `launcher.distribution` ni jar déployé,
 * le banc S'AUTO-SKIP avec raison (miroir de la fumée).
 */
class ProjetReelSessionTest {

    private val distDir: File? =
        System.getProperty("launcher.distribution")?.let(::File)?.takeIf { it.isDirectory }

    private val jar: File? = distDir?.resolve("lib/lspxml.jar")?.takeIf { it.isFile }

    private val java: String =
        File(File(System.getProperty("java.home"), "bin"), "java").absolutePath

    /** La session d'éditeur complète, dans l'ordre d'un vrai travail. */
    @Test
    fun `session complete d'un editeur sur un projet android reel`() {
        assumeTrue("distribution lspxml absente — banc projet réel sauté (raison : pas de build de distribution)", jar != null)

        // Le projet réel copié en zone temporaire (les tampons mutent,
        // le dépôt ne bouge pas).
        val source = File(javaClass.getResource("/projetreel")!!.toURI())
        val projet = File(Files.createTempDirectory("projet-reel-lspxml").toFile(), "projetreel")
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

        val manifest = File(projet, "AndroidManifest.xml")
        val strings = File(projet, "res/values/strings.xml")
        val layout = File(projet, "res/layout/ecran_principal.xml")
        val menu = File(projet, "res/menu/menu_principal.xml")

        val process = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--stdio", "--racine", projet.absolutePath)
            .redirectErrorStream(false)
            .start()
        Thread {
            try {
                process.errorStream.readBytes()
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true }.start()
        val reader = JsonRpcReader(process.inputStream)

        try {
            // S01 — initialize : serverInfo + capabilities clés.
            write(process, request(1, "initialize", JsonObject().apply {
                addProperty("processId", null as String?)
                addProperty("rootUri", projet.toURI().toString())
                add("capabilities", JsonObject())
            }))
            val initialise = reader.await(1)
            val resultat = assertNotNull(initialise?.getAsJsonObject("result"), "initialize rend un résultat")
            assertEquals("lspxml", resultat.getAsJsonObject("serverInfo").get("name").asString, "serverInfo.name")
            val caps = resultat.getAsJsonObject("capabilities")
            for (cle in listOf(
                "textDocumentSync", "hoverProvider", "completionProvider",
                "definitionProvider", "referencesProvider", "documentHighlightProvider",
                "documentSymbolProvider", "foldingRangeProvider",
                "documentFormattingProvider", "documentRangeFormattingProvider",
                "codeActionProvider", "selectionRangeProvider", "colorProvider",
            )) {
                assertTrue(caps.get(cle) != null && !caps.get(cle).isJsonNull, "capability annoncée : $cle")
            }
            write(process, notification("initialized", JsonObject()))

            // S02 — didOpen des 6 documents ; le menu porte la balise
            // <item> NON FERMÉE (défaut structurel délibéré du projet).
            for (fichier in listOf(
                manifest, strings, File(projet, "res/values/colors.xml"),
                File(projet, "res/values/themes.xml"), layout, menu,
                File(projet, "res/drawable/ic_logo.xml"),
            )) {
                write(process, notification("textDocument/didOpen", didOpenParams(fichier)))
            }
            val pubMenu = reader.awaitNotificationOf("res/menu/menu_principal.xml")
            val rouge = pubMenu.getAsJsonArray("diagnostics")
                .map { it.asJsonObject }
                .firstOrNull { it.get("severity")?.asInt == 1 }
            assertNotNull(rouge, "le défaut structurel (balise <item> non fermée) est publié : $pubMenu")
            assertTrue(
                rouge!!.get("message").asString.isNotBlank(),
                "le message du diagnostic structurel est rendu",
            )

            // S03 — correction à chaud : la balise est fermée → republication propre.
            val corrige = menu.readText().replace(
                "android:showAsAction=\"never\"\n\n    <item",
                "android:showAsAction=\"never\" />\n\n    <item",
            )
            write(process, notification("textDocument/didChange", JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    addProperty("uri", uri(menu))
                    addProperty("version", 2)
                })
                add("contentChanges", JsonArray().apply { add(JsonObject().apply { addProperty("text", corrige) }) })
            }))
            val propre = reader.awaitNotificationOf("res/menu/menu_principal.xml") { p ->
                p.getAsJsonArray("diagnostics").none { it.asJsonObject.get("severity")?.asInt == 1 }
            }
            assertEquals(
                0,
                propre.getAsJsonArray("diagnostics").count { it.asJsonObject.get("severity")?.asInt == 1 },
                "après correction à chaud, plus AUCUNE erreur sur le menu",
            )

            // S04 — complétion des ressources DU PROJET après « @string/ »
            // (l'index XE3 du --racine), à la position de la référence.
            val original = layout.readText()
            val lignes = original.lines()
            val lRef = lignes.indexOfFirst { "@string/titre_ecran_principal" in it }
            assertTrue(lRef >= 0, "la référence existe dans le layout")
            val cSlash = lignes[lRef].indexOf("@string/") + "@string/".length
            write(process, request(3, "textDocument/completion", JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", uri(layout)) })
                add("position", JsonObject().apply {
                    addProperty("line", lRef)
                    addProperty("character", cSlash)
                })
                add("context", JsonObject().apply {
                    addProperty("triggerKind", 2)
                    addProperty("triggerCharacter", "/")
                })
            }))
            val labels = try {
                itemsOf(reader.await(3)).mapNotNull { item -> item.get("label")?.asString }
            } catch (e: Exception) {
                emptyList<String>()
            }
            assertTrue(
                labels.any { it.contains("titre_ecran_principal") || it.contains("app_name") },
                "les ressources @string du projet sont proposées : $labels",
            )

            // S05 — hover de la référence : la ressource ET son fichier.
            write(process, request(4, "textDocument/hover", JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", uri(layout)) })
                add("position", JsonObject().apply {
                    addProperty("line", lRef)
                    addProperty("character", cSlash)
                })
            }))
            val valeurHover = reader.await(4).getAsJsonObject("result")
                .getAsJsonObject("contents").get("value").asString
            assertTrue(
                "titre_ecran_principal" in valeurHover && "strings.xml" in valeurHover,
                "le hover rend la ressource et son fichier : $valeurHover",
            )

            // S06 — définition de @string/… (caret DANS le nom, après le
            // slash — mesuré : sur le « @ » la réponse est vide) → strings.xml.
            write(process, request(5, "textDocument/definition", JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", uri(layout)) })
                add("position", JsonObject().apply {
                    addProperty("line", lRef)
                    addProperty("character", cSlash)
                })
            }))
            val defs = reader.await(5).getAsJsonArray("result")
            assertTrue(defs != null && defs.size() > 0, "la définition de la référence est rendue")
            val cible = defs.get(0).asJsonObject
            assertTrue(
                cible.get("uri").asString.endsWith("res/values/strings.xml"),
                "la cible est le fichier de déclaration : $cible",
            )
            val lignesStrings = strings.readText().lines()
            val lDecl = lignesStrings.indexOfFirst { "name=\"titre_ecran_principal\"" in it }
            assertTrue(lDecl >= 0, "la déclaration existe dans strings.xml")
            assertEquals(
                lDecl,
                cible.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt,
                "la plage pointe la déclaration de la ressource",
            )

            // S07 — references DEPUIS la déclaration : les usages réels du
            // projet (layout ×2 + manifest du menu), plages distinctes.
            write(process, request(6, "textDocument/references", JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", uri(strings)) })
                add("position", JsonObject().apply {
                    addProperty("line", lDecl)
                    addProperty("character", lignesStrings[lDecl].indexOf("titre_ecran_principal") + 2)
                })
                add("context", JsonObject().apply { addProperty("includeDeclaration", false) })
            }))
            val usages = reader.await(6).getAsJsonArray("result")
            assertTrue(usages != null && usages.size() >= 3, "les usages réels sont rendus : $usages")
            val fichiersVus = usages.map { it.asJsonObject.get("uri").asString.substringAfterLast("/") }
            assertTrue("ecran_principal.xml" in fichiersVus, "les usages du layout sont rendus : $fichiersVus")
            assertTrue("menu_principal.xml" in fichiersVus, "l'usage du menu est rendu : $fichiersVus")
            val lignesLayoutVues = usages.map { it.asJsonObject }
                .filter { it.get("uri").asString.endsWith("ecran_principal.xml") }
                .map { it.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt }
            for (attendue in lignesOf(original, "@string/titre_ecran_principal")) {
                assertTrue(attendue in lignesLayoutVues, "l'usage à la ligne $attendue est rendu : $lignesLayoutVues")
            }
            assertEquals(
                lignesLayoutVues.distinct().size,
                lignesLayoutVues.size,
                "AUCUNE plage dupliquée : $lignesLayoutVues",
            )

            // S08 — symboles de document du manifest (hiérarchiques).
            write(process, request(7, "textDocument/documentSymbol", JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", uri(manifest)) })
            }))
            val symboles = reader.await(7).getAsJsonArray("result")
            assertTrue(symboles != null && symboles.size() > 0, "les symboles du manifest sont rendus")
            val noms = symboles.map { it.asJsonObject.get("name").asString }
            assertTrue("manifest" in noms || "application" in noms, "les éléments structurants sont rendus : $noms")

            // S09 — formatage : l'indentation exagérée est rétablie.
            val deforme = original.lines().joinToString("\n") { ligne ->
                if (ligne.startsWith("    ")) "    " + ligne else ligne
            }
            write(process, notification("textDocument/didChange", JsonObject().apply {
                add("textDocument", JsonObject().apply {
                    addProperty("uri", uri(layout))
                    addProperty("version", 6)
                })
                add("contentChanges", JsonArray().apply { add(JsonObject().apply { addProperty("text", deforme) }) })
            }))
            write(process, request(8, "textDocument/formatting", JsonObject().apply {
                add("textDocument", JsonObject().apply { addProperty("uri", uri(layout)) })
                add("options", JsonObject().apply {
                    addProperty("tabSize", 4)
                    addProperty("insertSpaces", true)
                })
            }))
            val edits = reader.await(8).getAsJsonArray("result")
            assertTrue(edits != null && edits.size() > 0, "le formatage rend des éditions")

            // S10 — shutdown puis exit : arrêt propre du processus.
            write(process, request(9, "shutdown", JsonObject()))
            assertNotNull(reader.await(9)?.get("result"), "shutdown rend un résultat")
            write(process, notification("exit", JsonObject()))
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), "exit arrête le processus sous 90 s")
            assertEquals(0, process.exitValue(), "code de sortie propre après exit")
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    // ------------------------------------------------------------------ //
    // Aides
    // ------------------------------------------------------------------ //

    private fun uri(fichier: File): String = "file://" + fichier.absolutePath

    private fun didOpenParams(fichier: File): JsonObject = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", uri(fichier))
            addProperty("languageId", "xml")
            addProperty("version", 1)
            addProperty("text", fichier.readText())
        })
    }

    /** Les lignes 0-based contenant le motif. */
    private fun lignesOf(texte: String, motif: String): List<Int> =
        texte.lines().withIndex().filter { motif in it.value }.map { it.index }

    private fun itemsOf(reponse: JsonObject?): List<JsonObject> {
        val resultat = reponse?.get("result")
        val items = when {
            resultat == null || resultat.isJsonNull -> null
            resultat.isJsonObject -> resultat.asJsonObject.getAsJsonArray("items")
            else -> resultat.asJsonArray
        } ?: return emptyList()
        return items.map { it.asJsonObject }
    }

    private fun write(process: Process, json: JsonObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        process.outputStream.write("Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
        process.outputStream.write(body)
        process.outputStream.flush()
    }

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

    /** Attend la publication de diagnostics d'un document du projet. */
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

        fun await(id: Int, timeoutMs: Long = 90_000): JsonObject {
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

        /** La publication de diagnostics d'un document précis du projet. */
        fun awaitNotificationOf(suffixe: String, timeoutMs: Long = 60_000, predicat: (JsonObject) -> Boolean = { true }): JsonObject {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            var derniere: JsonObject? = null
            while (System.nanoTime() < deadline) {
                val message = messages.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                if (message.get("method")?.asString != "textDocument/publishDiagnostics") continue
                val params = message.getAsJsonObject("params")
                if (!params.get("uri").asString.endsWith(suffixe)) continue
                derniere = params
                if (predicat(params)) return params
            }
            return fail("aucune publication satisfaisante pour $suffixe — dernière vue : $derniere")
        }
    }
}
