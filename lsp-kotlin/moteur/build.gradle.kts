import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion

// Module :kotlin — moteur Kotlin LSP de CodeIDE (voie C hybride, ADR 0100
// ACCEPTÉE le 2026-10-30 ; stratégie sémantique (i), ADR 0103 acceptée).
//
// ÉTAGE 0 — AMORÇAGE (plan §4 de la synthèse, lsp-kotlin/docs/etudes/moteur-kotlin/) :
//   - grammaire officielle vendorée par RÉ-OBTENTION AMONT (tag v2.3.0,
//     R9.2 — jamais depuis codeide-lsp) dans `src/main/vendor/` ;
//   - suite de parité « grammaire » (fiches 010–012 du cahier
//     lsp-kotlin/docs/cahier-specifications-kotlin/) : corpus du dépôt sans marqueur
//     d'erreur + digeste structurel + tolérance aux fautes + fixtures ;
//     la fiche 013 (façade `Kt*`) est l'étage 1 — périmètre documenté ;
//   - descripteur de pack langue (contrat D6, ADR 0101) généré ;
//   - banc d'empreinte/latence (nombres, aucun seuil — miroir :java:bench).
//
// Les étages 1+ (noyau parse/session/classpath, résolution, diagnostics,
// complétion, navigation, serveur LSP) naîtront du CAHIER — le code de
// l'ancien moteur (codeide-lsp:lsp/kotlin) n'est JAMAIS lu pour le noyau
// (clean-room, AGENTS.md) ; les modules différenciants repris (voie C) sont
// inscrits au préalable au manifeste lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md.
//
// Règles : Kotlin 100 %, KDoc français détaillé, explicitApi sur le code
// neuf (le vendoring en est EXEMPTÉ — compilation séparée ci-dessous,
// miroir ADR 0115.4 ancien consigné ADR 0104). Bytecode 17 (consommable
// par la chaîne Android/ART d8 — convention dépôt).
plugins {
    kotlin("jvm")
    `maven-publish`
}

// ---------------------------------------------------------------------------
// Version de la grammaire vendorée — ÉPINGLAGE UNIQUE (ADR 0121).
// ---------------------------------------------------------------------------
// Règle d'épinglage : tag compilé par un bootstrap ≤ notre chaîne d'outils
// (v2.3.0 est compilé par le bootstrap 2.2.x ; notre chaîne est KGP 2.2.10).
// Toute montée passe par lsp-kotlin/scripts/vendor-grammaire-kotlin.sh (remplacement
// intégral) + gates (suite de parité + re-signature digeste + revue du diff).
val VERSION_GRAMMAIRE = "v2.3.0"

// ---------------------------------------------------------------------------
// Version du JDK de la toolchain — ÉPINGLAGE UNIQUE (exigence appareil).
// ---------------------------------------------------------------------------
// L'appareil de mesure (banc-appareil, Termux) exécute openjdk 17 : depuis
// l'incident du 30/10 (java.util.List.removeLast JDK 21 dans le bytecode
// 61 — NoSuchMethodError appareil invisible en CI JDK 21), le module
// compile, TESTE et MESURE sous le MÊME JDK que l'appareil (17) : la
// compilation y rend invisibles les API JDK 21 (retombée sur le chemin
// sûr) et les erreurs de cette famille échouent la CI, plus l'appareil.
val VERSION_JDK = 17

// ---------------------------------------------------------------------------
// Grammaire vendorée : compilation SÉPARÉE (exemption explicitApi).
// ---------------------------------------------------------------------------
// Les sources amont (org.jetbrains.kotlin.kmp.*, Apache-2.0, octet pour
// octet — VENDOR.md) n'utilisent pas les modificateurs de visibilité
// explicites : les compiler avec `explicitApi()` échouerait. Le code neuf
// (src/main/kotlin) compile lui AVEC explicitApi Strict (tâche compileKotlin
// ci-dessous) — l'exemption est donc limitée au vendoring par construction.
val grammaireVendor = sourceSets.create("vendor") {
    kotlin.srcDir("src/main/vendor")
}

sourceSets.named("main") {
    // Le moteur voit la grammaire vendorée au classpath de compilation.
    compileClasspath += grammaireVendor.output
    runtimeClasspath += grammaireVendor.output
}

sourceSets.named("test") {
    compileClasspath += grammaireVendor.output
    runtimeClasspath += grammaireVendor.output
}

kotlin {
    // Toolchain 17 — EXIGENCE APPAREIL (banc-appareil du 30/10, moto g06 /
    // Termux openjdk 17.0.19) : la grammaire vendorée appelle
    // MutableList.removeLast() (gen/KotlinFlexLexer.kt:774) ; compilée sous
    // JDK 21, le MEMBRE java.util.List.removeLast (JDK 21 SEUL) prime sur
    // l'extension kotlin.collections et se retrouve DANS le bytecode 61
    // quel que soit jvmTarget (vérifié par expérience : -jvm-target 17 et 21
    // émettent l'un et l'autre l'InterfaceMethodref) — NoSuchMethodError
    // sur l'openjdk 17 de l'appareil, invisible en bac à sable/CI JDK 21
    // (la méthode y existe). La compilation SOUS JDK 17 rend le membre
    // INVISIBLE à la résolution (retombée sur le chemin sûr) ET fait
    // exécuter tests et bancs SUR 17 : cette classe d'erreur devient un
    // ÉCHEC CI, pas une panne appareil. Gardes complémentaires :
    // CompatibiliteJdk17Test (pool de constantes du code compilé) et
    // scan-art.py (MOTIFS_MEMBRES famille SequencedCollection — la CI
    // scanne le jar assemblé).
    jvmToolchain(VERSION_JDK)
    compilerOptions {
        // Même cible que les modules du dépôt (bytecode consommable par d8/ART).
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// explicitApi STRICT pour le code neuf UNIQUEMENT (la compilation « vendor »
// ci-dessus n'est pas touchée) — convention AGENTS.md, comme :java.
tasks.named<KotlinCompile>("compileKotlin") {
    compilerOptions {
        explicitApiMode.set(ExplicitApiMode.Strict)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Le jar du module embarque la grammaire vendorée + le code neuf (le pack
// langue Kotlin est UN artefact — ADR 0101) ET les notices du vendoring
// sous META-INF/vendor-kotlin/ (Apache-2.0 : la licence accompagne la
// redistribution — miroir du registre META-INF/ECJ-ART-MODIFICATIONS.txt
// de :ecj-art, ADR 0120 ; l'ancien artefact publié n'embarquait RIEN,
// la présente voie corrige cela dès l'étage 0).
tasks.jar {
    from(grammaireVendor.output)
    from(layout.projectDirectory.dir("src/main/vendor")) {
        include("VENDOR.md", "LICENSE.txt", "COPYRIGHT.txt")
        into("META-INF/vendor-kotlin")
    }
}

tasks.test {
    useJUnitPlatform()
    // Convention CI du dépôt (tas borné).
    maxHeapSize = "640m"
    // Passage des propriétés de la suite de parité (fiche 010) vers la JVM
    // de test : -D est lu par la JVM de BUILD, il faut le transporter.
    //   -Dparite.majBase=true       → re-signature de la baseline digeste
    //     (avec --rerun-tasks OBLIGATOIRE — cf. KDoc de PariteCorpusDepotTest) ;
    //   -Dparite.racineCorpus=chemin → corpus externe (sweep d'un checkout) ;
    //   -Dfidelite.majBase=true     → re-signature de la baseline du banc de
    //     fidélité K2 (vague 2g — même discipline : --rerun-tasks).
    systemProperty("parite.majBase", providers.systemProperty("parite.majBase").getOrElse("false"))
    systemProperty("parite.racineCorpus", providers.systemProperty("parite.racineCorpus").getOrElse(""))
    systemProperty("fidelite.majBase", providers.systemProperty("fidelite.majBase").getOrElse("false"))
    testLogging {
        events("failed")
    }
}

// ---------------------------------------------------------------------------
// Descripteur de pack langue (contrat D6 ancien, ADR 0101) — GÉNÉRÉ.
// ---------------------------------------------------------------------------
// id/version/minApp/grammaire : valeurs RÉELLES (fiche 001 : « valeurs
// réelles pas des replis ») — la version vient du projet racine, la version
// de grammaire est ÉPINGLÉE par VERSION_GRAMMAIRE (unique point de vérité,
// miroir de genererVersionProps de :java). Les noms de clés seront
// verrouillés par le test du SPI (fiche 001, étage 6) ; minApp est la
// version d'app du premier consommateur potentiel du pack (bascule Java
// §8.5, 1.0.0).
val dossierPackGenere = layout.buildDirectory.dir("version-pack")

val genererDescripteurPack = tasks.register("genererDescripteurPack") {
    description = "Génère le descripteur de pack langue (version.properties, contrat D6) depuis la version du projet."
    inputs.property("version", project.version)
    inputs.property("versionGrammaire", VERSION_GRAMMAIRE)
    outputs.dir(dossierPackGenere)
    doLast {
        val cible = dossierPackGenere.get()
            .dir("jo/codeide/lsp/kotlin/pack").asFile
            .resolve("version.properties")
        cible.parentFile.mkdirs()
        cible.writeText(
            """
            |# Généré par :kotlin:genererDescripteurPack — NE PAS ÉDITER (contrat D6).
            |id=jo-codeide-lsp-kotlin
            |version=${project.version}
            |minApp=1.0.0
            |grammaire=${VERSION_GRAMMAIRE}
            """.trimMargin() + "\n",
        )
    }
}

sourceSets.main {
    resources.srcDir(dossierPackGenere)
}

tasks.processResources {
    dependsOn(genererDescripteurPack)
}

dependencies {
    // Pile S2 de l'étude (ADR 0103 accepté) : le parseur officiel —
    // syntax-api (intellij-dependencies, Apache-2.0 sources ; épinglée par
    // le tag amont v2.3.0 de la grammaire ; conditions des BINAIRES à
    // confirmer par le propriétaire — alerte P-K2, miroir AL1 Java, avant
    // toute publication du pack) + transitifs lang-syntax/annotations.
    // Résolution : cache-redirector (settings.gradle.kts, FAIL_ON_PROJECT_REPOS).
    // Déclarée DEUX fois : la compilation « vendor » a SON classpath propre
    // (elle ne voit pas les dépendances de main) — la grammaire amont est
    // écrite CONTRE syntax-api.
    implementation("org.jetbrains:syntax-api:0.3.340")
    "vendorImplementation"("org.jetbrains:syntax-api:0.3.340")
    // annotations en portée COMPILE pour le vendoring : la grammaire amont
    // importe org.jetbrains.annotations.ApiStatus (le POM de syntax-api ne
    // la porte qu'en runtime — insuffisant pour compiler les sources).
    "vendorImplementation"("org.jetbrains:annotations:26.0.2")

    // ── Serveur LSP4J du module (étage 6 vague 6e — ADR 0118 option 1,
    // miroir :java N8) : les liaisons du protocole LSP 3.17. Épinglée à la
    // MÊME version que :java (0.21.2 — le câble cel-lsp étant commun, les
    // deux serveurs partagent la pile ; EPL-2.0 côté Eclipse : les
    // conditions binaires rejoignent P-K2, alerte du journal 09 §4).
    // Runtime SEUL de la pile chaude : aucune dépendance de compilation
    // n'est ajoutée au code moteur (les paquets moteur restent LIBRES de
    // lsp4j — convention N1 Java, la conversion est le travail de la
    // couche protocole).
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:0.21.2")

    // Décodage @Metadata (vague 1d — ADR 0108 : le décodeur vit côté :kotlin,
    // kotlinx-metadata-jvm en artefact ; Q-K2 documente l'alternative maison).
    // Épinglée à la chaîne d'outils (manifeste §4 — monte avec elle, ADR 0121).
    // Empreinte mesurée avant adoption (30/10, bac à sable) : 492 classes /
    // 1 141 méthodes / class-file 49:81+52:411 / AUCUNE référence sensible
    // ART (ServiceLoader OK — descripteur MetadataExtensions vérifié) ; dex
    // pile complète mesuré : 24 372 méthodes / 3 728 244 o (seuils tenus).
    implementation("org.jetbrains.kotlin:kotlin-metadata-jvm:2.2.10")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")

    // ── Corpus de test de la vague 1d (fiches 002–005/008/009/034) ──────
    // Tous localisés au runtime par leurs ANCRES de classe, jamais résolus
    // en code (miroir de l'ancien dépôt — jars RÉELS du classpath de test).
    testImplementation("com.google.android:android:4.1.1.4")
    testImplementation("org.jetbrains.kotlinx:kotlinx-datetime-jvm:0.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.9.0")

    // ── Corpus de test de la vague 2d (fiche 033 — coroutines RÉELLES) ──
    // `collect` suspend extension sur Flow/SharedFlow : le jar véritable du
    // classpath de test, ancré par classe (kotlinx.coroutines.flow.Flow) —
    // AUCUN impact dex (test seul, jamais la pile chaude du moteur).
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0")

    // ── Oracle K2 du banc de fidélité (vague 2g, ADR 0119) ──────────────
    // Le compilateur véritable en SOUS-PROCESSUS (le banc lance
    // org.jetbrains.kotlin.cli.jvm.K2JVMCompiler sur le classpath de test)
    // — AUCUN impact dex (test seul) ; les faux positifs du moteur face à
    // l'oracle doivent rester À ZÉRO (invariant §4), les faux négatifs
    // sont BASELINÉS signés.
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.2.10")
}

// ---------------------------------------------------------------------------
// Banc d'empreinte/latence de la grammaire (étage 0) — NOMBRES SEULEMENT.
// ---------------------------------------------------------------------------
// Miroir de :java:bench : aucune assertion de seuil (les seuils arrivent
// avec les bancs de parité ADR 0119) — le banc produit des nombres à
// comparer entre versions : démarrage à froid, parse p50/p95 (corpus 500 et
// 3 000 lignes), volumétrie d'arbre, tas au repos, taille du jar.
val bancSourceSet =
    sourceSets.create("bench") {
        java.srcDir("src/bench/kotlin")
        compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
        runtimeClasspath += sourceSets.main.get().output + sourceSets.main.get().runtimeClasspath
    }

tasks.register<JavaExec>("bench") {
    group = "verification"
    description = "Banc d'empreinte et de latence de la grammaire (étage 0 — p50/p95 + tas + taille jar)."
    mainClass.set("jo.codeide.lsp.kotlin.bench.BenchGrammarKt")
    classpath = bancSourceSet.runtimeClasspath
    // Le banc s'exécute SUR la toolchain du module (JDK 17 — même JVM que
    // l'appareil Termux) : un banc JDK 21 a MASQUÉ l'incident du 30/10
    // (List.removeLast y existe) — les nombres du bac à sable doivent être
    // mesurés dans les CONDITIONS de l'appareil, pas seulement compilés
    // pour lui.
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(VERSION_JDK)) },
    )
    // JVM bornée comme les bancs du domaine (-Xmx2g, SerialGC — mesures
    // reproductibles, miroir :java:bench / :index:bench).
    jvmArgs("-Xmx2g", "-XX:+UseSerialGC")
}

// ---------------------------------------------------------------------------
// ÉTAGE 3 VAGUE 3e — banc de QUALITÉ de complétion (critère de sortie,
// ADR 0119 option 1 / ADR 0113 : miroir de :java:benchQualite).
// ---------------------------------------------------------------------------
// La compilation « bench » est ASSOCIÉE à « main » (chemins amis KGP) : le
// banc voit les membres INTERNAL du moteur — le SONDAGE du guichet de
// nourrissage (indexSiPret, le miroir exact du monteur de la fiche 045 :
// le banc mesure le CHEMIN DE PRODUCTION, moteur nourricier + session
// branchée + attente bornée de la publication, pas un raccourci synchrone
// qui n'existerait pas côté hôte).
kotlin.target.compilations.configureEach {
    if (name == "bench") {
        associateWith(kotlin.target.compilations.getByName("main"))
    }
}

// Banc de QUALITÉ (étage 3 — critère de sortie, ADR 0119 option 1) :
// recall/top-1/MRR + p95 + zéro saut sur corpus versionné, comparés à la
// baseline JSON signée (lsp-kotlin/bancs/baselines/completion-kotlin.json) — la
// tâche ÉCHOUE sur régression (CI bloquante) ; la chaîne livrée doit
// battre la naïve alphabétique de ≥ 5 points top-1/MRR (miroir ADR
// 0012/0016 Java). Re-signature : PR dédiée avec -Presigner.
tasks.register<JavaExec>("benchQualite") {
    group = "verification"
    description = "Banc de qualité de complétion Kotlin (étage 3 — recall/top-1/MRR vs baseline signée) — échoue sur régression."
    mainClass.set("jo.codeide.lsp.kotlin.bench.BenchQualityCompletionKt")
    classpath = bancSourceSet.runtimeClasspath
    // JDK 17 — EXIGENCE APPAREIL (miroir de :kotlin:bench : les nombres du
    // bac à sable se mesurent dans les CONDITIONS de l'appareil).
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(VERSION_JDK)) },
    )
    jvmArgs("-Xmx2g", "-XX:+UseSerialGC")
    systemProperty("banc.baseline", rootProject.file("lsp-kotlin/bancs/baselines/completion-kotlin.json").absolutePath)
    if (project.hasProperty("resigner")) {
        args("--resigner")
    }
}

// ---------------------------------------------------------------------------
// Publication Maven du pack langue Kotlin (Q-K4 — ADR 0136, GK-028 ;
// miroir exact de :java, bascule §8.5 du 30/10/2026).
// ---------------------------------------------------------------------------
// Coordonnées FIXÉES ici (rien ne les épingle ailleurs) :
//   jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin:<version du dépôt>
//   → https://maven.pkg.github.com/jjoblab/code-lsp (workflow publish.yml,
//     déclenché sur tag v*).
// L'artefact est le pack langue COMPLET (ADR 0101) : code neuf + grammaire
// vendorée (jar `tasks.jar` ci-dessus, notices META-INF/vendor-kotlin) +
// descripteur `version.properties` GÉNÉRÉ (contrat D6 — id
// `jo-codeide-lsp-kotlin`, version du projet, minApp, grammaire ; le
// serverInfo « lspkotlin » du serveur porte la version RÉELLE du
// descripteur, fiche 001).
// Jetons : propriétés Gradle `githubPackagesUtilisateur` /
// `githubPackagesJeton`, sinon variables d'environnement GITHUB_ACTOR /
// GITHUB_TOKEN (fournies par Actions au publish) — JAMAIS codées en dur.
// publishToMavenLocal fonctionne sans jeton (dépôt local, aucun contact
// réseau) : c'est le chemin de test documenté (I2 de la bascule,
// miroir BASCULE-CODEIDE §3.2 du :java).
// Dépendances du POM (scope runtime) : syntax-api 0.3.340 (Apache-2.0,
// alerte P-K2 LEVÉE le 31/10/2026), kotlin-metadata-jvm 2.2.10 (Apache-2.0)
// et lsp4j 0.21.2 (EPL-2.0 — PORTÉE PAR L'HÔTE en service : le câble
// cel-lsp impose 0.22.0, le moteur est binaire sous 0.22.0, même recette
// que :java et que le vendored ; filet AlignementLsp4jTest côté hôte).
val depotGithubPackages = uri("https://maven.pkg.github.com/jjoblab/code-lsp")
val utilisateurPackages = providers.gradleProperty("githubPackagesUtilisateur")
    .orElse(providers.environmentVariable("GITHUB_ACTOR"))
val jetonPackages = providers.gradleProperty("githubPackagesJeton")
    .orElse(providers.environmentVariable("GITHUB_TOKEN"))

java {
    // Sources publiées avec l'artefact (navigation IDE du consommateur —
    // la KDoc française du moteur y est lisible ; miroir :java).
    withSourcesJar()
}

// Le jar sources voit le répertoire GENERE version-pack (srcDir de
// resources du source set main) : dépendance explicite pour l'ordre
// (validation Gradle des sorties implicites) + exclusion de la ressource
// générée — le descripteur de pack est un artefact de construction
// (contrat D6 « NE PAS ÉDITER »), pas une source (miroir :java).
tasks.named<Jar>("sourcesJar") {
    dependsOn(genererDescripteurPack)
    exclude("**/version.properties")
}

// Invariants vérifiés par la publication elle-même (miroir :java) :
//  - le descripteur `version.properties` du pack (id/version/minApp/
//    grammaire) est dans le jar : la ressource générée passe par
//    processResources, donc par la sortie du jar publié — jamais de
//    version fantôme ;
//  - la grammaire vendorée et ses notices voyagent DANS l'artefact
//    (pack UN et indivisible, ADR 0101/0120) ;
//  - lsp4j 0.21.2 est en scope runtime dans le POM (l'hôte fournit le
//    câble 0.22.0 — consommation binaire sous 0.22.0 prouvée par le
//    harnais BoucleLocale du cahier, étage 6e).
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
        create<MavenPublication>("moteur") {
            from(components["java"])
            groupId = (findProperty("groupIdJitpack") as? String)?.takeIf { it.isNotBlank() } ?: "jo.codeide.lsp.kotlin"
            artifactId = "jo-codeide-lsp-kotlin"
            version = project.version.toString()

            pom {
                name.set("Moteur Kotlin LSP de CodeIDE (pack langue)")
                description.set(
                    "Moteur d'analyse Kotlin LSP de CodeIDE — pack langue (voie C " +
                        "hybride, ADR 0100) : code neuf clean-room + grammaire KMP " +
                        "vendorée (notices META-INF/vendor-kotlin). Façades publiques : " +
                        "jo.codeide.lsp.kotlin.protocole.ServeurLangageKotlin (serveur " +
                        "LSP4J in-process) et jo.codeide.lsp.kotlin.api.ServiceMoteurLangageKotlin " +
                        "(SPI du pack, contrat D6 — chargement ServiceLoader). Bytecode 17 " +
                        "(chaîne Android/ART d8).",
                )
                url.set("https://github.com/jjoblab/code-lsp")
                licenses {
                    license {
                        name.set("Apache License 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("jjoblab")
                        name.set("jjoblab")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/jjoblab/code-lsp.git")
                    developerConnection.set("scm:git:https://github.com/jjoblab/code-lsp.git")
                    url.set("https://github.com/jjoblab/code-lsp")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// SONDE Android Compose (test utilisateur — 13/11/2026) : diagnostic manuel
// des pannes de complétion/signature sur le projet Android réel. Usage :
//   ./gradlew :kotlin:sondeAndroid
// ---------------------------------------------------------------------------
tasks.register<JavaExec>("sondeAndroid") {
    group = "verification"
    description = "Sonde de diagnostic : complétions/signature sur le projet Android Compose réel."
    mainClass.set("jo.codeide.lsp.kotlin.bench.ProbeAndroidComposeKt")
    classpath = bancSourceSet.runtimeClasspath
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(VERSION_JDK)) },
    )
    jvmArgs("-Xmx2g", "-XX:+UseSerialGC")
}

// ---------------------------------------------------------------------------
// SONDE typage inféré (chantier parité Android Studio — 14/11/2026) : que
// rend l'index pour les fabriques stdlib génériques.
// ---------------------------------------------------------------------------
tasks.register<JavaExec>("sondeTypageInfere") {
    group = "verification"
    description = "Sonde : fabriques stdlib génériques dans l'index des appelables."
    mainClass.set("jo.codeide.lsp.kotlin.bench.ProbeTypingInferredKt")
    classpath = bancSourceSet.runtimeClasspath
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(VERSION_JDK)) },
    )
    jvmArgs("-Xmx2g", "-XX:+UseSerialGC")
}

tasks.register<JavaExec>("sondeChoixCandidate") {
    group = "verification"
    description = "Sonde : récepteurs d'extension décodés dans l'index (chantier B)."
    mainClass.set("jo.codeide.lsp.kotlin.bench.ProbeChoiceCandidateKt")
    classpath = bancSourceSet.runtimeClasspath
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(VERSION_JDK)) },
    )
    jvmArgs("-Xmx2g", "-XX:+UseSerialGC")
}



// ---------------------------------------------------------------------------
// Étape « autonomie des serveurs » (refonte/autonomie-serveurs) —
// DISTRIBUTION AUTONOME du serveur lspkotlin, miroir de lspjava : « java -jar
// lspkotlin.jar » suffit, sans Gradle, sans jeton GitHub Packages, sans
// montage lsp4j à écrire.
//
//   build/distribution/lspkotlin/         dossier DÉPLOYÉ (fumée incluse)
//   build/distributions/lspkotlin-<v>.zip archive publiable (release)
//     bin/lspkotlin[.cmd]   scripts de lancement (java -jar …)
//     lib/lspkotlin.jar     jar LANCEUR : le CONTENU EXACT de l'artefact du
//                           module (moteur + grammaire vendorée + notices
//                           META-INF/vendor-kotlin + descripteur de pack D6),
//                           manifeste remplacé (Main-Class + Class-Path vers
//                           les jars frères de lib/)
//     lib/<tiers>           dépendances tierces — JAMAIS fusionnées (ADR 0017)
//     LISEZMOI.md, LICENSE, NOTICE
// ---------------------------------------------------------------------------
val dossierDistribution = layout.buildDirectory.dir("distribution/lspkotlin")

// Noms RELATIFS des jars frères de lib/ (le Class-Path du manifeste) :
// fournisseur PARESSEUX — résolu uniquement à l'exécution (aucune résolution
// réseau en phase de configuration, convention du dépôt), et consigné comme
// ENTRÉE du jar lanceur : changer une dépendance invalide le jar.
// Refonte fournisseur d'espace de travail (lot 3-bis) : le PONT est un
// compagnon de la distribution — MÉCANIQUE MIROIR de lspjava : le moteur
// ne dépend PAS du pont à la compilation (le pont dépend de :kotlin),
// le jar du pont vit À CÔTÉ dans lib/ et le Class-Path du manifeste le
// résout — ServiceLoader découvre le crochet ForgeBridgeHook Kotlin et
// `--forge <projet>` fonctionne dans la distribution livrée.
val pontDistributionKotlin: Configuration = configurations.create("pontDistributionKotlin") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    "pontDistributionKotlin"(project(mapOf("path" to ":forge-bridge", "configuration" to "runtimeElements")))
}

val nomsJarsLib = provider {
    (pontDistributionKotlin.resolve().filter { it.name.startsWith("forge-bridge") } +
        configurations.runtimeClasspath.get().filter { it.isFile })
        .distinctBy { it.name }
        .joinToString(" ") { it.name }
}

val jarLanceur = tasks.register<Jar>("jarLanceur") {
    group = "distribution"
    description = "Jar autonome du serveur lspkotlin : moteur + grammaire vendorée + lanceur CLI (manifeste Main-Class + Class-Path vers lib/)."
    archiveFileName.set("lspkotlin.jar")
    destinationDirectory.set(layout.buildDirectory.dir("jar-lanceur"))
    dependsOn(tasks.jar)
    // Contenu EXACT de l'artefact du module (source de vérité unique :
    // classes, grammaire vendorée, notices META-INF/vendor-kotlin,
    // descripteur de pack version.properties D6) — son manifeste est
    // remplacé par celui du lanceur ci-dessous.
    from(zipTree(tasks.jar.get().archiveFile.get().asFile)) {
        exclude("META-INF/MANIFEST.MF")
    }
    manifest {
        attributes(
            "Main-Class" to "jo.codeide.lsp.kotlin.launcher.LspKotlinLauncherKt",
            "Implementation-Title" to "lspkotlin",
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
    description = "Assemble le dossier de distribution lspkotlin (bin/, lib/, LISEZMOI, licences) — fumée incluse."
    into(dossierDistribution)
    into("lib") {
        from(jarLanceur)
        // Le jar du pont forge-bridge (seul — runtimeElements résout AUSSI
        // les artefacts :java/:kotlin déjà servis par le jar lanceur).
        from(pontDistributionKotlin) {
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
    description = "Archive la distribution autonome lspkotlin (build/distributions/lspkotlin-<version>.zip, publiable en release)."
    dependsOn(preparerDistribution)
    archiveFileName.set("lspkotlin-${project.version}.zip")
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
