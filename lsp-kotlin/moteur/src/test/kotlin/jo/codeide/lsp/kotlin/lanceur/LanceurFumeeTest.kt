package jo.codeide.lsp.kotlin.lanceur

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import jo.codeide.lsp.kotlin.protocole.CapacitesServeur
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
import kotlin.test.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Fumée BOUT-EN-BOUCHE de la distribution autonome `lspkotlin`
 * (refonte/autonomie-serveurs), miroir de celle de lspjava : le jar DÉPLOYÉ
 * (celui de `build/distribution/lspkotlin/`, manifeste Main-Class +
 * Class-Path) est lancé comme un VRAI SOUS-PROCESSUS — exactement ce que
 * fait un éditeur.
 *
 * Ce que la fumée prouve, que les tests in-process ne prouvent pas :
 *  - le jar démarre SEUL (`java -jar`, manifeste complet) ;
 *  - le Class-Path du manifeste résout lsp4j/gson/kotlin-stdlib ;
 *  - la grammaire vendorée embarquée dans le jar PARSE (hover sur une
 *    déclaration de la source ouverte) ;
 *  - la session complète tient sur le fil : initialize → initialized →
 *    didOpen → hover → shutdown → exit (code de sortie 0).
 *
 * Porte de sortie honnête (miroir des gates du dépôt) : sans propriété
 * `lanceur.distribution` ou sans jar déployé, la fumée S'AUTO-SKIP avec
 * raison — `./gradlew :kotlin:test` construit la distribution d'abord
 * (branchement dans build.gradle.kts), une exécution IDE sans build
 * la saute sans mentir.
 */
class LanceurFumeeTest {

    /** Le dossier de distribution déployé, ou null (skip honnête). */
    private val dossier: File? =
        System.getProperty("lanceur.distribution")?.let(::File)?.takeIf { it.isDirectory }

    /** Le jar du serveur dans la distribution. */
    private val jar: File? = dossier?.resolve("lib/lspkotlin.jar")?.takeIf { it.isFile }

    /** L'exécutable java de la JVM courante (le jar exige JDK 17+). */
    private val java: String =
        File(File(System.getProperty("java.home"), "bin"), "java").absolutePath

    /** versionAffichee — « java -jar lspkotlin.jar --version » rend la vraie version. */
    @Test
    fun versionAffichee() {
        assumeTrue(jar != null, "distribution lspkotlin absente — fumée sautée (raison : pas de build de distribution)")
        val processus = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--version")
            .redirectErrorStream(false)
            .start()
        val sortie = InputStreamReader(processus.inputStream, Charsets.UTF_8).readText()
        val code = processus.waitFor()
        assertEquals(0, code, "code de sortie de --version")
        assertTrue(
            sortie.trim() == "lspkotlin ${CapacitesServeur.versionDuPack()}",
            "sortie exacte « lspkotlin <version> », lue : « ${sortie.trim()} »",
        )
    }

    /** aideAffichee — « --aide » rend l'usage, code 0. */
    @Test
    fun aideAffichee() {
        assumeTrue(jar != null, "distribution lspkotlin absente — fumée sautée (raison : pas de build de distribution)")
        val processus = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--aide").start()
        val sortie = InputStreamReader(processus.inputStream, Charsets.UTF_8).readText()
        assertEquals(0, processus.waitFor(), "code de sortie de --aide")
        assertTrue("--port" in sortie && "--racine" in sortie, "l'aide cite les options")
    }

    /**
     * sessionStdioComplete — le parcours d'un éditeur : initialize
     * (serverInfo + capabilities), initialized, didOpen d'une source
     * Kotlin réelle, hover SUR UNE DÉCLARATION (la grammaire vendorée a
     * chargé et parsé), shutdown, exit (arrêt propre du processus).
     */
    @Test
    fun sessionStdioComplete() {
        assumeTrue(jar != null, "distribution lspkotlin absente — fumée sautée (raison : pas de build de distribution)")
        val projet = Files.createTempDirectory("fumee-lspkotlin").toFile()
        val source = File(projet, "Demo.kt").apply {
            writeText(
                """
                |class Demo {
                |    val nom: String = "demo"
                |    fun taille(): Int = nom.length
                |}
                """.trimMargin(),
            )
        }

        val processus = ProcessBuilder(java, "-jar", jar!!.absolutePath, "--stdio")
            .redirectErrorStream(false)
            .start()
        drainerErr(processus)
        try {
            val lecteur = LecteurJsonRpc(processus.inputStream)

            // Le rythme d'un VRAI client (spec LSP) : chaque requête attend
            // sa réponse avant la suivante — l'échange n'est JAMAIS pipeliné
            // au point d'envoyer exit pendant qu'une requête vit encore.
            ecrire(processus.outputStream, requete(1, "initialize", paramsInitialize(projet)))
            val initialise = lecteur.attendre(1)
            val result = assertNotNull(initialise?.get("result")?.asJsonObject, "initialize rend un résultat")
            assertEquals("lspkotlin", result.getAsJsonObject("serverInfo").get("name").asString, "serverInfo.name")
            assertNotNull(result.getAsJsonObject("capabilities"), "capabilities rendues")

            ecrire(processus.outputStream, notification("initialized", JsonObject()))
            ecrire(processus.outputStream, notification("textDocument/didOpen", paramsDidOpen(source)))
            ecrire(processus.outputStream, requete(2, "textDocument/hover", paramsHover(source)))
            val survol = lecteur.attendre(2)
            assertTrue(
                survol?.get("result") != null && survol.get("error") == null,
                "hover RÉSOUT (grammaire vendorée chargée depuis le manifeste) — réponse : $survol",
            )

            ecrire(processus.outputStream, requete(3, "shutdown", JsonObject()))
            val arret = lecteur.attendre(3)
            assertNotNull(arret?.get("result"), "shutdown rend un résultat null : ${arret}")

            ecrire(processus.outputStream, notification("exit", JsonObject()))
            assertTrue(
                processus.waitFor(90, TimeUnit.SECONDS),
                "exit arrête le processus (mode autonome) sous 90 s",
            )
            assertEquals(0, processus.exitValue(), "code de sortie propre après exit")
        } finally {
            if (processus.isAlive) processus.destroyForcibly()
            projet.deleteRecursively()
        }
    }

    // ----------------------------------------------------------------- //
    // Harnais : trames JSON-RPC brutes (aucune dépendance — le protocole
    // est des octets : Content-Length + JSON).
    // ----------------------------------------------------------------- //

    /** Écrit une trame JSON-RPC sur le flux (en-têtes + corps UTF-8). */
    private fun ecrire(sortie: java.io.OutputStream, json: JsonObject) {
        val corps = json.toString().toByteArray(Charsets.UTF_8)
        sortie.write("Content-Length: ${corps.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
        sortie.write(corps)
        sortie.flush()
    }

    /** Construit une REQUÊTE (id numérique). */
    private fun requete(id: Int, methode: String, params: JsonObject): JsonObject =
        JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", methode)
            add("params", params)
        }

    /** Construit une NOTIFICATION (sans id). */
    private fun notification(methode: String, params: JsonObject): JsonObject =
        JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("method", methode)
            add("params", params)
        }

    /** Les paramètres d'initialize du parcours éditeur. */
    private fun paramsInitialize(racine: File): JsonObject = JsonObject().apply {
        addProperty("processId", null as String?)
        addProperty("rootUri", racine.toURI().toString())
        add("capabilities", JsonObject())
    }

    /** Les paramètres de didOpen : document plein texte. */
    private fun paramsDidOpen(fichier: File): JsonObject = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", fichier.toURI().toString())
            addProperty("languageId", "kotlin")
            addProperty("version", 1)
            addProperty("text", fichier.readText())
        })
    }

    /** Les paramètres de hover sur la DÉCLARATION `nom` de la source de fumée. */
    private fun paramsHover(fichier: File): JsonObject {
        val lignes = fichier.readText().lines()
        val ligne = lignes.indexOfFirst { "val nom" in it }
        assertTrue(ligne >= 0, "la source de fumée contient la déclaration attendue")
        val colonne = lignes[ligne].indexOf("nom")
        return JsonObject().apply {
            add("textDocument", JsonObject().apply { addProperty("uri", fichier.toURI().toString()) })
            add("position", JsonObject().apply {
                addProperty("line", ligne)
                addProperty("character", colonne)
            })
        }
    }

    /** Draine stderr en tâche de fond (bannière, journal) — jamais lu ailleurs. */
    private fun drainerErr(processus: Process) {
        Thread {
            try {
                processus.errorStream.readBytes()
            } catch (_: Exception) {
                // fin du processus : drainage terminé
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Lecteur de trames JSON-RPC en tâche de fond : pousse chaque message
     * complet dans une file ; les tests attendent par id.
     */
    private class LecteurJsonRpc(flux: InputStream) : Thread() {
        private val messages = LinkedBlockingQueue<JsonObject>()
        private val entree = BufferedInputStream(flux)

        init {
            isDaemon = true
            start()
        }

        override fun run() {
            try {
                while (true) {
                    var longueur = -1
                    // En-têtes jusqu'à la ligne vide.
                    while (true) {
                        val ligne = lireLigne() ?: return
                        if (ligne.isEmpty()) break
                        if (ligne.startsWith("Content-Length:", ignoreCase = true)) {
                            longueur = ligne.substringAfter(':').trim().toInt()
                        }
                    }
                    if (longueur <= 0) continue
                    val corps = ByteArray(longueur)
                    var lus = 0
                    while (lus < longueur) {
                        val n = entree.read(corps, lus, longueur - lus)
                        if (n < 0) return
                        lus += n
                    }
                    messages.add(JsonParser.parseString(String(corps, Charsets.UTF_8)).asJsonObject)
                }
            } catch (_: Exception) {
                // Flux fermé (arrêt du serveur) : le lecteur s'éteint.
            }
        }

        /** Lit une ligne terminée par CRLF (octet par octet). */
        private fun lireLigne(): String? {
            val octets = mutableListOf<Byte>()
            while (true) {
                val octet = entree.read()
                if (octet < 0) return if (octets.isEmpty()) null else octets.toByteArray().decodeToString()
                if (octet == '\n'.code) {
                    if (octets.lastOrNull() == '\r'.code.toByte()) octets.removeAt(octets.size - 1)
                    return octets.toByteArray().decodeToString()
                }
                octets.add(octet.toByte())
            }
        }

        /** Attend la réponse portant cet id (les notifications passent, ignorées). */
        fun attendre(id: Int, delaiMs: Long = 90_000): JsonObject? {
            val echeance = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delaiMs)
            val vus = mutableListOf<JsonObject>()
            while (System.nanoTime() < echeance) {
                val message = messages.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                val idMessage = message.get("id") ?: run {
                    vus.add(message); continue // notification (diagnostics…) : ignorée ici
                }
                if (idMessage.asInt == id) return message
                vus.add(message)
            }
            vus.addAll(messages)
            return fail("aucune réponse pour id=$id — messages vus : $vus")
        }
    }
}
