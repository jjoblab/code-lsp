// FUMÉE CONSOMMATEUR — reproduit exactement ce qu'un utilisateur externe
// fait : résoudre les artefacts du dépôt depuis https://jitpack.io, SANS
// jeton. Lancé par : ../../gradlew -p scripts/consommation-jitpack verifier
// depuis la RACINE du dépôt. Reproduit la documentation README §3 c).
repositories {
    mavenCentral()   // transitifs des moteurs (lsp4j, kotlin-stdlib…)
    // requis pour le moteur KOTLIN uniquement (syntax-api — grammaire amont
    // JetBrains, miroir public ; cf. lsp-kotlin/moteur/build.gradle.kts) :
    maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
    maven("https://jitpack.io")
}

configurations { create("consommation") }

dependencies {
    "consommation"("com.github.jjoblab.code-lsp:jo-codeide-lsp-java:v2.0.1")
    "consommation"("com.github.jjoblab.code-lsp:jo-codeide-lsp-java-ecj-art:v2.0.1")
    "consommation"("com.github.jjoblab.code-lsp:jo-codeide-lsp-kotlin:v2.0.1")
    "consommation"("com.github.jjoblab.code-lsp:jo-codeide-lsp-xml:v2.0.1")
}

tasks.register("verifier") {
    doLast {
        configurations["consommation"].resolve().forEach { println("RÉSOLU : " + it.name + " (" + it.length() + " octets)") }
        println("CONSOMMATION JITPACK : OK")
    }
}
