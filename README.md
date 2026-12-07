# Branche `maven` — le dépôt Maven des serveurs LSP de code-lsp

Cette branche n'est **pas du code source** : c'est un dépôt Maven servi en
lecture anonyme par GitHub (`raw.githubusercontent.com`), pour que les IDE
et applications consomment les packs LSP **sans jeton GitHub Packages**
(contrairement à `maven.pkg.github.com`, qui exige un PAT `read:packages`
même sur un dépôt public).

## Artefacts servis

| Coordonnées | Contenu | Licence |
|---|---|---|
| `jo.codeide.lsp.java:jo-codeide-lsp-java:<v>` | moteur Java LSP (réécriture intégrale Kotlin, bytecode 17) | Apache-2.0 |
| `jo.codeide.lsp.java:jo-codeide-lsp-java-ecj-art:<v>` | compagnon runtime ECJ 3.40.0 patché ART (à ajouter au classpath pour compiler du Java) | EPL-2.0 |
| `jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin:<v>` | pack langue Kotlin (voie C hybride, grammaire vendorée) | Apache-2.0 |
| `jo.codeide.lsp.xml:jo-codeide-lsp-xml:<v>` | pack langue XML (parseur maison, zéro dépendance) | Apache-2.0 |

Version courante : **2.2.0** (tag `v2.2.0` — le chantier « fournisseur
d'espace de travail » est complet : pont `:forge-bridge`, lanceurs
`--forge`, classes générées light/R.txt, diagnostics Kotlin deux niveaux).

Les **distributions autonomes** (lspjava/lspkotlin/lspxml — bin/, lib/,
licences) ne vivent PAS ici : elles sont attachées aux
[releases GitHub](https://github.com/jjoblab/code-lsp/releases).

## Consommer depuis Gradle

```kotlin
repositories {
    maven(url = "https://raw.githubusercontent.com/jjoblab/code-lsp/maven/")
    mavenCentral()  // transitifs (lsp4j, kotlin-stdlib…)
}
dependencies {
    implementation("jo.codeide.lsp.java:jo-codeide-lsp-java:2.2.0")
    runtimeOnly("jo.codeide.lsp.java:jo-codeide-lsp-java-ecj-art:2.2.0") // EPL-2.0 — requis pour du Java
    // ou : implementation("jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin:2.2.0")
    //      implementation("jo.codeide.lsp.xml:jo-codeide-lsp-xml:2.2.0")
}
```

**Pack Kotlin uniquement** : le transitif `org.jetbrains:syntax-api:0.3.340`
(grammaire amont, P-K2) vit sur le miroir public
`https://cache-redirector.jetbrains.com/intellij-dependencies` — ajouter ce
dépôt pour consommer le pack langue Kotlin (même configuration que le dépôt
source, `settings.gradle.kts`).

## Régénérer cette branche

```bash
./gradlew :java:publishToMavenLocal :ecj-art:publishToMavenLocal \
          :kotlin:publishToMavenLocal :xml:publishToMavenLocal
# puis copier ~/.m2/repository/jo/codeide/lsp/ dans la branche maven et pousser
```
