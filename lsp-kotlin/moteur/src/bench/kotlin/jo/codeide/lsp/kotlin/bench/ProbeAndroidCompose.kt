// Sonde manuelle : que rend le moteur sur les positions défaillantes ?
// (script de diagnostic, pas un test du cahier)
package jo.codeide.lsp.kotlin.bench

import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.session.KotlinLanguageEngineCore
import jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments
import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val project = Path.of("/home/z/my-project/projet-test-android")
    val jars = Files.list(project.resolve("classpath-jars")).use { f ->
        f.filter { it.fileName.toString().endsWith(".jar") }.sorted().toList()
    }
    println("jars: ${jars.size}")
    val classpath = ClasspathKotlin(
        entries = jars.mapIndexed { i, j -> EntryClasspathKotlin(KindEntryKotlin.JAR, j.toString(), "sonde:$i:${j.fileName}") },
        rootsSources = listOf(project.resolve("app/src/main/java").toString()),
    )
    val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
    engine.definirClasspath(classpath)
    val session = engine.createSession() as SessionLanguageKotlinDocuments
    session.definirClasspath(classpath)

    // Attente index
    val limit = System.currentTimeMillis() + 300_000
    while (System.currentTimeMillis() < limit) {
        if (session.indexSiPret() != null) break
        Thread.sleep(50)
    }
    println("index prêt: ${session.indexSiPret() != null}")

    // ── Sonde 1 : it. dans un lambda filter (data class Note)
    val source = """
        package demo

        data class Note(val id: Long, val titre: String, val contenu: String)

        fun test(notes: List<Note>) {
            notes.filter { it.ti }
        }
    """.trimIndent() + "\n"
    session.open("file:///sonde1.kt", source)
    val off1 = source.indexOf("it.ti") + 3 // après le point
    val rep1 = session.completionArrangee("file:///sonde1.kt", off1)
    println("SONDE it. → ${rep1.proposals.size} items : ${rep1.proposals.take(8).map { it.label }}")

    // ── Sonde 2 : même chose avec lambda param nommé (n -> n.ti)
    val source2 = """
        package demo

        data class Note(val id: Long, val titre: String)

        fun test(notes: List<Note>) {
            notes.filter { n -> n.ti }
        }
    """.trimIndent() + "\n"
    session.open("file:///sonde2.kt", source2)
    val off2 = source2.indexOf("n.ti") + 2
    val rep2 = session.completionArrangee("file:///sonde2.kt", off2)
    println("SONDE n. (param lambda) → ${rep2.proposals.size} items : ${rep2.proposals.take(8).map { it.label }}")

    // ── Sonde 3 : import androidx.compose.material3. (après le point final)
    val source3 = "package demo\n\nimport androidx.compose.material3.Te\n\nfun x() {}\n"
    session.open("file:///sonde3.kt", source3)
    val off3 = source3.indexOf("material3.Te") + "material3.".length
    val rep3 = session.completion("file:///sonde3.kt", off3)
    val withText = rep3.any { it.label == "Text" }
    val withButton = rep3.any { it.label == "Button" }
    println("SONDE import material3 (caret après point, préfixe Te) → ${rep3.size} items ; contient Text: $withText ; contient Button: $withButton ; extraits=${rep3.take(8).map { it.label }}")
    // Sonde 3b : caret APRÈS le "Te" complet (le vrai point d'insertion).
    val off3b = source3.indexOf("material3.Te") + "material3.Te".length
    val rep3b = session.completion("file:///sonde3.kt", off3b)
    val withTextB = rep3b.any { it.label == "Text" }
    println("SONDE import material3.Te (caret après Te) → ${rep3b.size} items ; contient Text: $withTextB ; extraits=${rep3b.take(8).map { it.label }}")
    // Sonde 3c : l'index porte-t-il Text de material3 ?
    val guichetProbe = session.indexSiPret()
    val textIdx = guichetProbe?.view?.topPerName("Text").orEmpty()
    println("SONDE index topParNom(Text) → ${textIdx.size} appelables ; paquets=${textIdx.map { it.pkg }.distinct().take(6)}")
    val inPkg = guichetProbe?.view?.topInPkg("", "androidx.compose.material3", 400).orEmpty()
    val textInPkg = inPkg.any { it.name == "Text" }
    println("SONDE index topDansPaquet(material3, préfixe vide) → ${inPkg.size} appelables ; contient Text: $textInPkg")

    // ── Sonde 4 : signature help Text(
    val source4 = """
        package demo

        import androidx.compose.material3.Text

        @Composable
        fun e() {
            Text(text = "x" )
        }
    """.trimIndent() + "\n"
    session.open("file:///sonde4.kt", source4)
    val off4 = source4.indexOf("Text(") + 5
    val aide = session.signature("file:///sonde4.kt", off4)
    println("SONDE signature Text( → ${aide?.signatures?.size ?: 0} signatures ; première = ${aide?.signatures?.firstOrNull()?.label}")

    // ── Sonde 5 : modifier.padding — définition
    val source5 = """
        package demo

        import androidx.compose.ui.Modifier
        import androidx.compose.foundation.layout.padding

        fun e(m: Modifier): Modifier = m.padding(8)
    """.trimIndent() + "\n"
    session.open("file:///sonde5.kt", source5)
    val off5 = source5.indexOf("m.padding")
    val defs = session.definition("file:///sonde5.kt", off5 + 2)
    println("SONDE definition padding → ${defs.size} locs : ${defs.take(2).map { it.uri }}")

    // ── Sonde 6 : position EXACTE du test LSP dans le vrai fichier Note.kt
    val noteReal = Files.readString(project.resolve("app/src/main/java/com/demo/noteapp/Note.kt"))
    session.open("file:///note-reel.kt", noteReal)
    val offIt = noteReal.indexOf("it.titre.contains")
    val repIt = session.completionArrangee("file:///note-reel.kt", offIt + 3)
    println("SONDE it.titre (vrai fichier, caret sur t) → ${repIt.proposals.size} items, genre=${repIt.kind} ; extraits=${repIt.proposals.take(6).map { it.label }}")
    // Variante : récepteur List<Note> explicite (comme la sonde 1)
    val srcList = "package demo\n\ndata class Note(val titre: String)\n\nclass R {\n    val notes: List<Note> = listOf()\n    fun c(): List<Note> = notes.filter { it.ti }\n}\n"
    session.open("file:///sonde-liste.kt", srcList)
    val offL = srcList.indexOf("it.ti") + 3
    val repL = session.completionArrangee("file:///sonde-liste.kt", offL)
    println("SONDE List filter it. (classe membre) → ${repL.proposals.size} items ; extraits=${repL.proposals.take(5).map { it.label }}")
    // Variante : Map.values.filter { it. }
    val srcVals = "package demo\n\ndata class Note(val titre: String)\n\nclass R {\n    val notes = mutableMapOf<Long, Note>()\n    fun c(): List<Note> = notes.values.filter { it.ti }\n}\n"
    session.open("file:///sonde-vals.kt", srcVals)
    val offV = srcVals.indexOf("it.ti") + 3
    val repV = session.completionArrangee("file:///sonde-vals.kt", offV)
    println("SONDE Map.values filter it. → ${repV.proposals.size} items ; extraits=${repV.proposals.take(5).map { it.label }}")
    // Variante : top-level fun avec Map.values (comme le vrai fichier)
    val srcTop = "package demo\n\ndata class Note(val titre: String)\nval notes = mutableMapOf<Long, Note>()\nfun c(): List<Note> = notes.values.filter { it.ti }\n"
    session.open("file:///sonde-top.kt", srcTop)
    val offT = srcTop.indexOf("it.ti") + 3
    val repT = session.completionArrangee("file:///sonde-top.kt", offT)
    println("SONDE top-level Map.values filter it. → ${repT.proposals.size} items ; extraits=${repT.proposals.take(5).map { it.label }}")

    session.close()
    println("FIN SONDE")
}
