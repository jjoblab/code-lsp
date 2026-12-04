// Sonde du choix de candidate (chantier B) : que contient l'index pour
// map (récepteurs), et que type le caret ?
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
        entries = jars.mapIndexed { i, j -> EntryClasspathKotlin(KindEntryKotlin.JAR, j.toString(), "sc:$i") },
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
    println("=== récepteurs de map :")
    for (a in view.topPerName("map")) {
        println("  ${a.pkg} recepteur=${a.receiver}")
    }
    println("=== récepteurs de padding (material3/ui) :")
    for (a in view.topPerName("padding")) {
        println("  ${a.pkg} recepteur=${a.receiver}")
    }
    session.close()
    println("FIN")
}
