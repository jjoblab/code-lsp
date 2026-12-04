// Sonde : que contient l'index pour les fabriques stdlib (mutableMapOf,
// listOf…) — typeRetour et paramètres rendus par les métadonnées ?
package jo.codeide.lsp.kotlin.bench

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import jo.codeide.lsp.kotlin.session.KotlinLanguageEngineCore
import jo.codeide.lsp.kotlin.session.SessionLanguageKotlinDocuments

fun main() {
    val project = Path.of("/home/z/my-project/projet-test-android")
    val jars = Files.list(project.resolve("classpath-jars")).use { f ->
        f.filter { it.fileName.toString().endsWith(".jar") }.sorted().toList()
    }
    val classpath = ClasspathKotlin(
        entries = jars.mapIndexed { i, j -> EntryClasspathKotlin(KindEntryKotlin.JAR, j.toString(), "sonde-inf:$i:${j.fileName}") },
        rootsSources = listOf(project.resolve("app/src/main/java").toString()),
    )
    val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
    engine.definirClasspath(classpath)
    val session = engine.createSession() as SessionLanguageKotlinDocuments
    session.definirClasspath(classpath)
    val limit = System.currentTimeMillis() + 300_000
    while (System.currentTimeMillis() < limit) {
        if (session.indexSiPret() != null) break
        Thread.sleep(50)
    }
    val view = session.indexSiPret()!!.view
    for (name in listOf("mutableMapOf", "mutableListOf", "listOf", "mapOf", "setOf", "mutableSetOf", "buildList", "emptyList")) {
        val callables = view.topPerName(name)
        println("$name → ${callables.size} entrées")
        for (a in callables.take(4)) {
            println("   paquet=${a.pkg} retour=${a.typeResult} params=${a.parameters.map { "${it.name}:${it.type}" }} recepteur=${a.receiver}")
        }
    }
    // ── Le CHANTIER : typage inféré sans type écrit ────────────────────
    // cas 1 : mutableMapOf inféré → values.filter { it. }
    val s1 = "package demo\n\ndata class Note(val titre: String)\n\nval notes = mutableMapOf<Long, Note>()\n\nfun c(): List<Note> = notes.values.filter { it.ti }\n"
    session.open("file:///inf1.kt", s1)
    val r1 = session.completionArrangee("file:///inf1.kt", s1.indexOf("it.ti") + 3)
    val titlePresent = r1.proposals.any { it.label == "titre" }
    println("INFÉRÉ mutableMapOf values.filter it. → ${r1.proposals.size} items ; titre présent: $titlePresent")
    // cas 2 : mutableListOf inféré → filter
    val s2 = "package demo\n\ndata class Note(val titre: String)\n\nval notes = mutableListOf<Note>()\n\nfun c(): List<Note> = notes.filter { it.ti }\n"
    session.open("file:///inf2.kt", s2)
    val r2 = session.completionArrangee("file:///inf2.kt", s2.indexOf("it.ti") + 3)
    println("INFÉRÉ mutableListOf filter it. → ${r2.proposals.size} items")
    // cas 3 : listOf inféré
    val s3 = "package demo\n\ndata class Note(val titre: String)\n\nval notes = listOf<Note>()\n\nfun c(): List<Note> = notes.filter { it.ti }\n"
    session.open("file:///inf3.kt", s3)
    val r3 = session.completionArrangee("file:///inf3.kt", s3.indexOf("it.ti") + 3)
    println("INFÉRÉ listOf filter it. → ${r3.proposals.size} items")
    session.close()
    println("FIN")
}
