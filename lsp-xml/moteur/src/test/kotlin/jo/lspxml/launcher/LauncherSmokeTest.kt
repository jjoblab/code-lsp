package jo.lspxml.launcher

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Fumée BOUT-EN-BOUCHE de la distribution autonome `lspxml`
 * (refonte/autonomie-serveurs), miroir de celles de lspjava/lspkotlin :
 * le jar DÉPLOYÉ (celui de `build/distribution/lspxml/`, manifeste
 * Main-Class + Class-Path) est lancé comme un VRAI SOUS-PROCESSUS —
 * exactement ce que fait un éditeur.
 *
 * Ce que la fumée prouve, que les tests in-process ne prouvent pas :
 *  - le jar démarre SEUL (`java -jar`, manifeste complet) ;
 *  - le Class-Path du manifeste résout lsp4j/gson/kotlin-stdlib ;
 *  - la COUCHE PROTOCOLE tient sur le fil : initialize → initialized →
 *    didOpen → diagnostics PUBLIÉS (notification) → hover → shutdown →
 *    exit (code de sortie 0) — le moteur XML parse et diagnostique
 *    DEPUIS le jar distribué.
 *
 * Porte de sortie honnête (miroir des gates du dépôt) : sans propriété
 * `launcher.distribution` ou sans jar déployé, la fumée S'AUTO-SKIP avec
 * raison — `./gradlew :xml:test` construit la distribution d'abord
 * (branchement dans build.gradle.kts), une exécution IDE sans build
 * la saute sans mentir.
 */
class LauncherSmokeTest {

    /** Le dossier de distribution déployé, ou null (skip honnête). */
    private val distDir: File? =
        System.getProperty("launcher.distribution")?.let(::File)?.takeIf { it.isDirectory }

    /** Le jar du serveur dans la distribution. */
    private val jar: File? = distDir?.resolve("lib/lspxml.jar")?.takeIf { it.isFile }

    /** L'exécutable java de la JVM courante (le jar exige JDK 17+). */
    private val java: String =
        File(File(System.getProperty("java.home"), "bin"), "java").absolutePath

    /** versionPrinted — « java -jar lspxml.jar --version » rend la version du pack. */
    @Test
    fun versionPrinted() {
        assumeTrue("distribution lspxml absente — fumée sautée (raison : pas de build de distribution)", jar != null)
        val process = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--version")
            .redirectErrorStream(false)
            .start()
        val output = InputStreamReader(process.inputStream, Charsets.UTF_8).readText()
        val code = process.waitFor()
        assertEquals(0, code, "code de sortie de --version")
        assertTrue(
            output.trim().startsWith("lspxml "),
            "sortie « lspxml <version> », lue : « ${output.trim()} »",
        )
    }

    /** helpPrinted — « --aide » rend l'usage (nourrissage compris), code 0. */
    @Test
    fun helpPrinted() {
        assumeTrue("distribution lspxml absente — fumée sautée (raison : pas de build de distribution)", jar != null)
        val process = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--aide").start()
        val output = InputStreamReader(process.inputStream, Charsets.UTF_8).readText()
        assertEquals(0, process.waitFor(), "code de sortie de --aide")
        assertTrue("--port" in output && "--racine" in output, "l'aide cite les options")
        assertTrue(
            "--platform" in output && "--aar" in output,
            "l'aide documente le NOURRISSAGE (plateforme, AAR)",
        )
    }

    /** usageError — un argument inconnu rend un message + le code 2. */
    @Test
    fun usageErrorExitsWithTwo() {
        assumeTrue("distribution lspxml absente — fumée sautée (raison : pas de build de distribution)", jar != null)
        val process = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--inconnu").start()
        val output = InputStreamReader(process.errorStream, Charsets.UTF_8).readText()
        val code = process.waitFor()
        assertEquals(2, code, "code de sortie d'usage invalide")
        assertTrue("--inconnu" in output, "stderr cite l'argument fautif : $output")
    }

    /**
     * completeStdioSession — le parcours d'un éditeur : initialize
     * (serverInfo + capabilities), initialized, didOpen d'un layout
     * MALFORMÉ, diagnostics PUBLIÉS (la couche protocole + le moteur
     * travaillent depuis le jar), hover, shutdown, exit (code 0).
     */
    @Test
    fun completeStdioSession() {
        assumeTrue("distribution lspxml absente — fumée sautée (raison : pas de build de distribution)", jar != null)
        val project = Files.createTempDirectory("smoke-lspxml").toFile()
        val source = File(project, "layout.xml").apply {
            writeText(
                """
                |<LinearLayout>
                |    <TextView
                |</LinearLayout>
                """.trimMargin(),
            )
        }

        val process = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--stdio")
            .redirectErrorStream(false)
            .start()
        drainStderr(process)
        try {
            val reader = JsonRpcReader(process.inputStream)

            // Le rythme d'un VRAI client (spec LSP) : chaque requête attend
            // sa réponse avant la suivante.
            write(process.outputStream, request(1, "initialize", initializeParams(project)))
            val initialized = reader.await(1)
            val result = assertNotNull(initialized?.get("result")?.asJsonObject, "initialize rend un résultat")
            assertEquals("lspxml", result.getAsJsonObject("serverInfo").get("name").asString, "serverInfo.name")
            assertNotNull(result.getAsJsonObject("capabilities"), "capabilities rendues")

            write(process.outputStream, notification("initialized", JsonObject()))
            write(process.outputStream, notification("textDocument/didOpen", didOpenParams(source)))

            // Les diagnostics arrivent en NOTIFICATION débouncée (100 ms) :
            // le layout malformé doit produire une publication NON VIDE.
            val publication = reader.awaitNotification("textDocument/publishDiagnostics")
            val params = assertNotNull(publication?.get("params")?.asJsonObject, "params de publication")
            assertEquals(source.toURI().toString(), params.get("uri").asString, "publication pour le document ouvert")
            val diagnostics = params.getAsJsonArray("diagnostics")
            assertTrue(diagnostics.size() > 0, "le XML malformé produit des diagnostics sur le fil")

            write(process.outputStream, request(2, "textDocument/hover", hoverParams(source)))
            val hover = reader.await(2)
            assertTrue(
                hover?.get("result") != null && hover.get("error") == null,
                "hover servi sans erreur — réponse : $hover",
            )

            write(process.outputStream, request(3, "shutdown", JsonObject()))
            val stopped = reader.await(3)
            assertNotNull(stopped?.get("result"), "shutdown rend un résultat null : $stopped")

            write(process.outputStream, notification("exit", JsonObject()))
            assertTrue(
                process.waitFor(30, TimeUnit.SECONDS),
                "exit arrête le processus (mode autonome) sous 30 s",
            )
            assertEquals(0, process.exitValue(), "code de sortie propre après exit")
        } finally {
            if (process.isAlive) process.destroyForcibly()
            project.deleteRecursively()
        }
    }

    // ----------------------------------------------------------------- //
    // Harnais : trames JSON-RPC brutes (aucune dépendance — le protocole
    // est des octets : Content-Length + JSON).
    // ----------------------------------------------------------------- //

    /** Écrit une trame JSON-RPC sur le flux (en-têtes + corps UTF-8). */
    private fun write(output: java.io.OutputStream, json: JsonObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        output.write("Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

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

    /** Les paramètres d'initialize du parcours éditeur. */
    private fun initializeParams(root: File): JsonObject = JsonObject().apply {
        addProperty("processId", null as String?)
        addProperty("rootUri", root.toURI().toString())
        add("capabilities", JsonObject())
    }

    /** Les paramètres de didOpen : document plein texte. */
    private fun didOpenParams(file: File): JsonObject = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", file.toURI().toString())
            addProperty("languageId", "xml")
            addProperty("version", 1)
            addProperty("text", file.readText())
        })
    }

    /** Les paramètres de hover sur la balise racine de la source de fumée. */
    private fun hoverParams(file: File): JsonObject {
        val lines = file.readText().lines()
        val line = lines.indexOfFirst { "LinearLayout" in it }
        assertTrue(line >= 0, "la source de fumée contient la balise attendue")
        val column = lines[line].indexOf("LinearLayout")
        return JsonObject().apply {
            add("textDocument", JsonObject().apply { addProperty("uri", file.toURI().toString()) })
            add("position", JsonObject().apply {
                addProperty("line", line)
                addProperty("character", column)
            })
        }
    }

    /** Draine stderr en tâche de fond (bannière, journal) — jamais lu ailleurs. */
    private fun drainStderr(process: Process) {
        Thread {
            try {
                process.errorStream.readBytes()
            } catch (_: Exception) {
                // fin du processus : drainage terminé
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Lecteur de trames JSON-RPC en tâche de fond : pousse chaque message
     * complet dans une file ; les tests attendent par id (réponses) ou par
     * méthode (notifications).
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
                    // En-têtes jusqu'à la ligne vide.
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

        /** Attend la réponse portant cet id (les notifications passent, ignorées). */
        fun await(id: Int, timeoutMs: Long = 30_000): JsonObject? {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val seen = mutableListOf<JsonObject>()
            while (System.nanoTime() < deadline) {
                val message = messages.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                val messageId = message.get("id") ?: run {
                    seen.add(message); continue
                }
                if (messageId.asInt == id) return message
                seen.add(message)
            }
            seen.addAll(messages)
            return fail("aucune réponse pour id=$id — messages vus : $seen")
        }

        /** Attend la PREMIÈRE notification de cette méthode (diagnostics…). */
        fun awaitNotification(method: String, timeoutMs: Long = 30_000): JsonObject? {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val seen = mutableListOf<JsonObject>()
            while (System.nanoTime() < deadline) {
                val message = messages.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                if (message.get("method")?.asString == method) return message
                seen.add(message)
            }
            seen.addAll(messages)
            return fail("aucune notification $method — messages vus : $seen")
        }

        private fun fail(message: String): Nothing = throw AssertionError(message)
    }
}
