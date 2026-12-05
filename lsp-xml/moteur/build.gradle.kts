// Module :xml — moteur d'analyse XML Android de CodeIDE (MIGRATION du
// module :lsp:xml du dépôt jjoblab/codeide-lsp — décision propriétaire du
// 13/11/2026 : « migrer le lsp xml de codeide-lsp vers code-lsp ainsi que
// les modules qui lui sont nécessaires comme host », code-lsp devient le
// dépôt officiel des LSP, codeide-lsp est archivé et rendu privé).
//
// Le code est repris TEL QUEL de codeide-lsp (lsp/xml, XE1) : parseur
// tolérant écrit main, DOM neutre, règles pures, complétion par
// contributeurs — PAS de Lemminx, PAS de XSD. Registre de provenance :
// lsp-xml/docs/PROVENANCE-REPRISE-XML.md (R9.2 — inscription préalable).
//
// ENTITÉ INDÉPENDANTE (miroir :kotlin) : aucune dépendance vers un module
// CodeIDE — le module reste découplable en « pack langue » téléchargeable ;
// l'app ne voit que le SPI mince jo.lspxml.api.MoteurLangageXml derrière
// ServiceLoader + le descripteur de pack jo/lspxml/pack/version.properties.
//
// Dépendances : le MOTEUR n'a RIEN (Kotlin JVM pur, zéro bibliothèque — le
// parseur est écrit main précisément pour ça : aucun XmlPullParser/DOM tiers
// sur le chemin critique de l'édition, comportement identique JVM/ART).
// Étape « autonomie des serveurs » (04/12/2026) : la COUCHE PROTOCOLE
// (jo.lspxml.server) ajoute lsp4j en RUNTIME (miroir de la convention :kotlin
// étage 6 — le moteur reste LIBRE de lsp4j, la conversion est le travail de
// la couche protocole) ; le POM du pack la porte — consommateur déjà pourvu
// (l'hôte :host via cel-lsp, distributions autonomes).
//
// Tests : JUnit 4 (suite reprise telle quelle — 63 tests unitaires +
// corpus LayoutLib auto-skip honnête si le dépôt frère est absent).
plugins {
    kotlin("jvm")
    `maven-publish`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Couche protocole LSP (jo.lspxml.server) — ÉPINGLÉE à la MÊME version
    // que :java et :kotlin (0.21.2 : le câble lsp4j est commun, EPL-2.0,
    // conditions binaires du lot P-K2). Moteur inchangé : zéro import
    // lsp4j hors des paquets server/launcher.
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:0.21.2")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<Test>().configureEach {
    useJUnit()
    // Corpus LayoutLib (dépôt frère, LSP_XML §7) : les fixtures de
    // validation deviennent corpus du parseur — absent (CI sans frère)
    // : la suite S'AUTO-SKIP honnêtement (patron PariteCorpusDepotTest).
    System.getProperty("corpus.racine")
        ?.let { systemProperty("corpus.racine", it) }
}

// ---------------------------------------------------------------------------
// Publication GitHub Packages (miroir :java/:kotlin — même dépôt
// jjoblab/code-lsp, coordonnées jo.codeide.lsp.*) : le pack langue XML
// remplace la coordonnée com.github.jjoblab.codeide-lsp:xml de l'ancien
// dépôt — la bascule CodeIDE consomme jo.codeide.lsp.xml:jo-codeide-lsp-xml.
// ---------------------------------------------------------------------------
val depotGithubPackages = uri("https://maven.pkg.github.com/jjoblab/code-lsp")
val utilisateurPackages =
    providers.gradleProperty("github.packages.user")
        .orElse(providers.environmentVariable("GITHUB_ACTOR"))
val jetonPackages =
    providers.gradleProperty("github.packages.pat")
        .orElse(providers.environmentVariable("GITHUB_TOKEN"))

publishing {
    repositories {
        maven {
            name = "GitHubPackages"
            url = depotGithubPackages
            credentials {
                username = utilisateurPackages.orNull ?: ""
                password = jetonPackages.orNull ?: ""
            }
        }
    }
    publications {
        create<MavenPublication>("pack") {
            from(components["java"])
            groupId = (findProperty("groupIdJitpack") as? String)?.takeIf { it.isNotBlank() } ?: "jo.codeide.lsp.xml"
            artifactId = "jo-codeide-lsp-xml"
            version = project.version.toString()

            pom {
                name.set("Moteur XML LSP de CodeIDE (pack langue)")
                description.set(
                    "Moteur d'analyse XML Android de CodeIDE — parseur tolérant écrit " +
                        "main, DOM neutre, règles pures, complétion par contributeurs " +
                        "(catalogue plateforme + index ressources). Aucune dépendance.",
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) —
// DISTRIBUTION AUTONOME du serveur lspxml, miroir de lspjava/lspkotlin :
// « java -jar lspxml.jar » suffit, sans Gradle, sans jeton, sans montage
// lsp4j à écrire. La couche protocole (jo.lspxml.server) vit DÉSORMAIS
// dans le pack — l'hôte Android garde la sienne (AAR :host), le serveur
// autonome prend le relais côté bureau.
//
//   build/distribution/lspxml/         dossier DÉPLOYÉ (fumée incluse)
//   build/distributions/lspxml-<v>.zip archive publiable (release)
//     bin/lspxml[.cmd]     scripts de lancement (java -jar …)
//     lib/lspxml.jar       jar LANCEUR : le CONTENU EXACT de l'artefact
//                           du module (moteur + couche protocole + lanceur),
//                           manifeste remplacé (Main-Class + Class-Path vers
//                           les jars frères de lib/)
//     lib/<tiers>          lsp4j + gson + kotlin-stdlib — JAMAIS fusionnés
//                           (ADR 0017)
//     LISEZMOI.md, LICENSE, NOTICE
// ---------------------------------------------------------------------------
val dossierDistribution = layout.buildDirectory.dir("distribution/lspxml")

// Noms RELATIFS des jars frères de lib/ (le Class-Path du manifeste) :
// fournisseur PARESSEUX — résolu uniquement à l'exécution (aucune résolution
// réseau en phase de configuration, convention du dépôt), et consigné comme
// ENTRÉE du jar lanceur : changer une dépendance invalide le jar.
// Refonte fournisseur d'espace de travail (lot 3-ter) : le PONT compagnon
// de la distribution — MÉCANIQUE MIROIR de lspjava/lspkotlin.
val pontDistributionXml: Configuration = configurations.create("pontDistributionXml") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    "pontDistributionXml"(project(mapOf("path" to ":forge-bridge", "configuration" to "runtimeElements")))
}

val nomsJarsLib = provider {
    (pontDistributionXml.resolve().filter { it.name.startsWith("forge-bridge") } +
        configurations.runtimeClasspath.get().filter { it.isFile })
        .distinctBy { it.name }
        .joinToString(" ") { it.name }
}

val jarLanceur = tasks.register<Jar>("jarLanceur") {
    group = "distribution"
    description = "Jar autonome du serveur lspxml : moteur + couche protocole + lanceur CLI (manifeste Main-Class + Class-Path vers lib/)."
    archiveFileName.set("lspxml.jar")
    destinationDirectory.set(layout.buildDirectory.dir("jar-lanceur"))
    dependsOn(tasks.jar)
    // Contenu EXACT de l'artefact du module (source de vérité unique :
    // classes, descripteur de pack version.properties) — son manifeste est
    // remplacé par celui du lanceur ci-dessous.
    from(zipTree(tasks.jar.get().archiveFile.get().asFile)) {
        exclude("META-INF/MANIFEST.MF")
    }
    manifest {
        attributes(
            "Main-Class" to "jo.lspxml.launcher.LspXmlLauncherKt",
            "Implementation-Title" to "lspxml",
            "Implementation-Version" to project.version.toString(),
        )
    }
    // Le Class-Path du manifeste suit les jars de lib/ (voir fournisseur).
    inputs.property("libClassPath", nomsJarsLib)
    doFirst {
        manifest.attributes(mapOf("Class-Path" to nomsJarsLib.get()))
    }
}

val preparerDistribution = tasks.register<Sync>("preparerDistribution") {
    group = "distribution"
    description = "Assemble le dossier de distribution lspxml (bin/, lib/, LISEZMOI, licences) — fumée incluse."
    into(dossierDistribution)
    into("lib") {
        from(jarLanceur)
        // Le jar du pont forge-bridge (seul — runtimeElements résout AUSSI
        // les artefacts des moteurs déjà servis par le jar lanceur).
        from(pontDistributionXml) {
            include { it.name.startsWith("forge-bridge") }
        }
        from(configurations.runtimeClasspath)
    }
    into("bin") {
        from("src/distribution/bin")
        // Exécutable pour tous (0755) : le .sh en a BESOIN, le .cmd s'en
        // moque — la copie Gradle ne préserve PAS le bit du dépôt.
        filePermissions { unix("rwxr-xr-x") }
    }
    from("src/distribution/LISEZMOI.md")
    from(rootProject.file("LICENSE"))
    from(rootProject.file("NOTICE"))
}

tasks.register<Zip>("distribuer") {
    group = "distribution"
    description = "Archive la distribution autonome lspxml (build/distributions/lspxml-<version>.zip, publiable en release)."
    dependsOn(preparerDistribution)
    archiveFileName.set("lspxml-${project.version}.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(dossierDistribution)
}

// La distribution est un LIVRABLE de premier rang : le cycle assemble la
// produit (CI incluse — build = assemble + check).
tasks.assemble {
    dependsOn(tasks.named("distribuer"))
}

// La FUMÉE (LauncherSmokeTest) exige le dossier DÉPLOYÉ : les tests de la
// suite standard construisent la distribution d'abord. L'auto-skip honnête
// du test reste la porte de sortie d'une exécution sans build (IDE).
tasks.test {
    dependsOn(preparerDistribution)
    systemProperty("launcher.distribution", dossierDistribution.get().asFile.absolutePath)
}
