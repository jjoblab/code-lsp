// Module :forge-bridge — pont entre un fournisseur d'espace de travail et
// les moteurs LSP de code-lsp (ADR racine docs/adr/0001). SEUL module du
// dépôt qui connaît un fournisseur ; les moteurs (:java, :kotlin, :xml)
// ne dépendent NI du pont NI du contrat.
//
// Lot 1 : le CONTRAT DE DONNÉES « espace de travail » — des types purs
// (identifiants anglais, KDoc français) sérialisables en JSON versionné.
// Le contrat est NEUTRE : aucun fournisseur n'y est nommé (Forge est
// l'implémentation de référence, un fournisseur Gradle de bureau peut
// l'implémenter tel quel — compatibilité multi-moteurs exigée par le
// propriétaire).
plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    explicitApi()
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// La sérialisation du contrat est faite à la main (kotlinx-serialization
// n'est PAS embarquée : le pont doit rester un petit artefact sans
// dépendance lourde — miroir de la contrainte « petit jar sans dépendance
// lourde » du client du fournisseur côté Forge). Gson n'est pas non plus
// requis au stade du contrat : les fichiers d'exemple sont relus par le
// lecteur JSON minimal embarqué ici.

// ---------------------------------------------------------------------------
// Lot 2 — LE PONT : dépendance au moteur :java par ses surfaces vivantes
// PUBLIQUES uniquement (CompilationEnvironment, ContractAndroidEngine).
// Le sens de la dépendance est l'INVERSE du futur fournisseur : le pont
// consomme le moteur, le moteur ne connaît RIEN du pont (ADR racine).
// ---------------------------------------------------------------------------
dependencies {
    implementation(project(":java"))
    implementation(project(":kotlin"))
    implementation(project(":xml"))
    // Lot « source vivante » — la bibliothèque cliente OFFICIELLE du protocole
    // espace de travail (protocole 15, chantier 8.2 Forge). Résolution : la
    // branche maven du dépôt Forge (raw.githubusercontent, lecture anonyme —
    // Q-FL5) ; 0.4.9 est la première publication PORTANT le protocole
    // espace de travail (0.4.8 précédait le chantier 8 : build/cancel/tasks
    // seulement, SANS Workspace*). mavenLocal reste prioritaire en tête de
    // settings pour la republication fraîche en développement.
    implementation("jo.forge:client:0.4.10")
    testImplementation(kotlin("test"))
    // JUnit Jupiter (convention du dépôt — les fumées et harnais du pont
    // utilisent Assumptions/BeforeEach jupiter, miroir des moteurs).
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
}

// La tâche test du module (tests du contrat : aller-retour sérialisation
// sur les fichiers d'exemple versionnés).
tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
    systemProperty(
        "contract.examples",
        layout.projectDirectory.dir("src/test/resources/contract").asFile.absolutePath,
    )
    // Le classpath du MOTEUR Forge (test d'intégration de la source vivante) :
    // passé par -Pforge.engine.classpath=… (bac à sable, CI dédiée) ; absent,
    // le test d'intégration se SAUTE (assomption maison — jamais d'échec faux).
    providers.gradleProperty("forge.engine.classpath").orNull?.let { cp ->
        systemProperty("forge.engine.classpath", cp)
    }
    // La racine des exemples du dépôt Forge (kotlin-hilt) ; défaut bac à sable.
    providers.gradleProperty("forge.examples.root").orNull?.let { root ->
        systemProperty("forge.examples.root", root)
    }
}
