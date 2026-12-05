# code-lsp — serveurs de langage (LSP) autonomes Java / Kotlin / XML

> Trois serveurs LSP **autonomes**, un par langage, livrés chacun comme une
> distribution qui se suffit à elle-même (JDK 21, protocole LSP sur stdio).
> Ce dépôt est le point de départ unique pour travailler sur ces moteurs ;
> il ne contient plus **rien** de l'application hôte.

**Rupture 2.0 (04/12/2026, publiée en 2.0.1)** — identifiants publics en **anglais**
(commentaires et diagnostics métier français conservés — règle
propriétaire). Les consommateurs des artefacts 1.x doivent suivre
[`docs/PLAN-RENOMMAGE-ANGLAIS.md`](docs/PLAN-RENOMMAGE-ANGLAIS.md).

## 1. Carte des LSP

| LSP | Distribution | État | Détail |
|---|---|---|---|
| **Java** (`lspjava` 2.0.1) | `lsp-java/` | **EN SERVICE** — étages N1–N8+T, mission « niveau Android Studio » livrée ; 890 tests verts ; banc projet réel (S01–S13), parité oracle et dist fumée en CI | [`lsp-java/README.md`](lsp-java/README.md) |
| **Kotlin** (`lspkotlin` 2.0.1) | `lsp-kotlin/` | **LIVRÉ** — programme étages 0–6+T clos (cahier 469/469) ; 690 tests verts ; grammaire JetBrains vendorée intacte ; scan ART + bancs + banc projet réel en CI | [`lsp-kotlin/README.md`](lsp-kotlin/README.md) |
| **XML** (`lspxml` 2.0.1) | `lsp-xml/` | **LIVRÉ** — moteur repris de codeide-lsp (provenance tracée) puis renommé anglais (lot L3) ; 283 tests verts ; banc projet réel (S01–S10) + dist fumée en CI | [`lsp-xml/README.md`](lsp-xml/README.md) |

Chaque moteur est **autonome** : aucun ne dépend d'un autre module du
dépôt (vérifié : aucune dépendance `project(…)` ni import croisé). Le
moteur Java résout son compagnon ECJ patché — **`:ecj-art`**, l'unique
module du socle restant — par coordonnées d'artefact, pas par lien
inter-projets.

## 2. Ce que ce dépôt n'est plus (et pourquoi)

Retirés le 04/12/2026 — pièces d'**intégration applicative**, utiles
seulement à l'ancien hôte Android :

- `lsp-host/` — l'AAR qui orchestrait les moteurs côté application ;
- `socle/index/` — l'index CIDX du classpath **fusion** (pertinent quand
  UNE session applicative partage l'index entre langages — un choix de
  l'hôte, pas des moteurs) ;
- `socle/model/` — les types du protocole tooling v8 (contrat avec l'outil
  externe de résolution de classpath de l'application) ;
- `socle/testing/` — le harnais d'intégration moteur ↔ index de l'hôte ;
- les sources exploratoires `lsp-kotlin/spike/` (l'outillage de scan ART
  est conservé dans `lsp-kotlin/spike/scripts/`, utilisé par la CI).

L'application CodeIDE sera **réécrite** autour des serveurs autonomes :
elle lancera les distributions (process LSP stdio) ou consommera les
artefacts Maven, et décidera elle-même de son intégration (index partagé,
protocole tooling, cycles de vie). Les moteurs exposent pour cela leurs
API publiques (`jo.codeide.lsp.java`, `jo.codeide.lsp.kotlin`,
`jo.lspxml`), leurs surfaces LSP documentées ([`lsp-java/USAGE.md`](lsp-java/USAGE.md),
[`lsp-kotlin/USAGE.md`](lsp-kotlin/USAGE.md), [`lsp-xml/USAGE.md`](lsp-xml/USAGE.md))
et leurs distributions zip. Les documents d'**intégration historiques**
(bascule CodeIDE de l'ancien hôte) restent consultables dans
[`lsp-java/docs/`](lsp-java/docs/INDEX.md) — ils décrivent un consommateur
qui n'existe plus en l'état.

## 3. Consommer un serveur dans votre projet

Deux voies garanties — choisissez selon que vous branchez un **éditeur**
ou que vous **embarquez** le moteur dans une application.

### a) Voie « distribution » (éditeur, client LSP — recommandée)

Chaque moteur se lance comme un **process LSP sur stdio**, avec son
runtime complet embarqué (aucun classpath à monter ; `lspjava` inclut
le compagnon ECJ patché).

```bash
# 1. Obtenir la distribution : depuis une release (public, sans jeton)…
#    https://github.com/jjoblab/code-lsp/releases → lspjava-2.0.1.zip
#    (zips attachés automatiquement à chaque release de tag ;
#     sinon, la construire en une commande :)
./gradlew :java:distribuer          # → lsp-java/moteur/build/distribution/lspjava/

# 2. Lancer (JDK 21 requis sur la machine)
bin/lspjava                         # ou : java -jar lib/lspjava.jar
bin/lspjava --aide                  # options et drapeaux documentés
bin/lspjava --version
```

Côté client, n'importe quel client LSP standard fait l'affaire :
Neovim (lspconfig : `cmd = { "bin/lspjava" }`, `root_dir` du projet
ouvert), VS Code (extension lançant le binaire via `LanguageClient`),
eclipse LSP4E, ou votre propre client (LSP4J côté Java). Le protocole
et la surface exacte de chaque serveur sont documentés dans son
`USAGE.md` (§ Liens en tête de chaque README moteur).

### b) Voie « artefact Maven » (embarquement applicatif)

Les artefacts vivent sur **GitHub Packages** (jeton PAT `read:packages`
requis pour télécharger — même depuis un dépôt public) :

```kotlin
// Gradle (settings ou build) :
repositories {
    maven("https://maven.pkg.github.com/jjoblab/code-lsp") {
        credentials {
            username = "<votre-utilisateur-GitHub>"
            password = "<PAT read:packages>"
        }
    }
}
dependencies {
    implementation("jo.codeide.lsp.java:jo-codeide-lsp-java:<v>")
    runtimeOnly("jo.codeide.lsp.java:jo-codeide-lsp-java-ecj-art:<v>") // EPL-2.0, compilateur — requis pour du Java
    // ou : implementation("jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin:<v>")
    //      implementation("jo.codeide.lsp.xml:jo-codeide-lsp-xml:<v>")
}
```

Versions en ligne : **2.0.1** (API anglaise, tag `v2.0.1` du 04/12/2026 —
GitHub Packages ci-dessus, zips publics en release, JitPack en c)) et
l'historique **1.x** (API française). Le compagnon ECJ est publié
séparément du moteur (l'artefact moteur reste sans ECJ embarqué — même
politique que le dist).

### c) JitPack — anonyme, sans jeton

Fonctionnelle depuis `v2.0.1` (configuration [`jitpack.yml`](jitpack.yml) :
JDK 21, version dérivée du tag) et **validée par résolution Gradle réelle**
([`scripts/consommation-jitpack/`](scripts/consommation-jitpack/) — les
quatre jar + leurs transitifs se téléchargent sans jeton). Coordonnées :
groupe **`com.github.jjoblab.code-lsp`** (routage JitPack : user.dépôt),
artefacts = les modules :

```kotlin
repositories {
    mavenCentral()  // transitifs (lsp4j, kotlin-stdlib…)
    // requis pour le moteur KOTLIN uniquement (syntax-api, grammaire
    // amont JetBrains — miroir public) :
    maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
    maven("https://jitpack.io")
}
dependencies {
    implementation("com.github.jjoblab.code-lsp:jo-codeide-lsp-java:v2.0.1")
    // compagnon ECJ (requis pour compiler du Java) — même registre :
    runtimeOnly("com.github.jjoblab.code-lsp:jo-codeide-lsp-java-ecj-art:v2.0.1")
    // ou : implementation("com.github.jjoblab.code-lsp:jo-codeide-lsp-kotlin:v2.0.1")
    //      implementation("com.github.jjoblab.code-lsp:jo-codeide-lsp-xml:v2.0.1")
}
```

Notes honnêtes : JitPack ne proxifie PAS Maven Central (ajoutez-le, voir
snippet) ; la chaîne « v2.0.0 » reste marquée « Error » sur JitPack
(premier essai avant correction du build, mis en cache par JitPack —
d'où la sortie directe en 2.0.1).

## 4. Travailler sur les sources (démarrage rapide)

Prérequis : JDK 21 (le plugin foojay le télécharge sinon). Wrapper Gradle
9.7.1 inclus.

```bash
./gradlew build                                  # moteurs Java et XML : build + tests
./gradlew :kotlin:test                           # suite du moteur Kotlin (cahier complet)
./gradlew :java:distribuer                       # distribution lspjava/ (bin + lib + zip)
./gradlew :kotlin:distribuer                     # distribution lspkotlin/ (idem)
./gradlew :xml:distribuer                        # distribution lspxml/ (idem)
java -jar lsp-java/moteur/build/distribution/lspjava/lib/lspjava.jar --aide

./gradlew :java:bench                            # banc empreinte/latence N1 (nombres)
./gradlew :java:benchQualite                     # qualité complétion vs baseline signée
./gradlew :java:benchParite                      # parité croisée T (oracle vendored épinglé)
./gradlew :kotlin:bench :kotlin:benchQualite     # bancs Kotlin (empreinte, qualité signée)
ANDROID_JAR=… ./gradlew :java:test               # gates Android des fiches 033/036/… (SDK local)
```

Les bancs à baselines signées échouent volontairement sur toute divergence
inexpliquée (`-Dparite.majBase=true --rerun-tasks` pour re-signer après un
changement expliqué).

## 5. État de la CI

La CI ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) exécute à
chaque push : build et tests JDK 21, bancs Java (empreinte/latence N1,
qualité complétion, parité croisée oracle), manifeste de provenance
(anti-fichier-hors-registre), et côté Kotlin la suite du module, le scan
ART + dexage d8, et les bancs empreinte/latence et qualité. La publication
([`publish.yml`](.github/workflows/publish.yml), tags `v*` uniquement) met
sur GitHub Packages les artefacts moteurs et le compagnon
`ecj-3.40.0-art.jar`.

`main` est la branche par défaut, **protégée** (checks requis stricts,
force push et suppression interdits). Le chantier en cours vit sur
`refonte/autonomie-serveurs`. Les branches d'étude `etude/moteur-java` et
`etude/moteur-kotlin` sont conservées et tagguées `etude-java-final` /
`etude-kotlin-final`.

## 6. Gouvernance (clean-room, provenance, licences)

- **Licence du dépôt : Apache-2.0** ([`LICENSE`](LICENSE), [`NOTICE`](NOTICE),
  ADR 0001). Dépôt propriétaire `jjoblab` (Olson).
- **Clean-room strict** pour les moteurs réécrits : l'ancien code moteur de
  `codeide-lsp` n'est jamais consulté (sauf oracle en boîte noire) ; la base
  de spécification est le **cahier** extrait des tests —
  [`docs/GOUVERNANCE.md`](docs/GOUVERNANCE.md).
- **Provenance** : toute reprise d'un ancien dépôt est inscrite au
  préalable dans un manifeste ([`lsp-java/docs/PROVENANCE-REPRISE.md`](lsp-java/docs/PROVENANCE-REPRISE.md),
  [`lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md`](lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md),
  [`lsp-xml/docs/PROVENANCE-REPRISE-XML.md`](lsp-xml/docs/PROVENANCE-REPRISE-XML.md)) ;
  la CI refuse tout fichier hors registre
  ([`scripts/verifier-provenance.sh`](scripts/verifier-provenance.sh)).
- **Vendoring** : la grammaire Kotlin officielle est ré-obtenue de l'amont
  JetBrains (`lsp-kotlin/moteur/src/main/vendor/`, notices Apache-2.0) —
  jamais renommée, gardée par la suite de parité (digeste structurel).
- **Références externes** : liste blanche nommable (IntelliJ
  Platform/Android Studio comme références de comportement, ecj/JDT,
  lsp4j, compilateur Kotlin K2…) — aucun autre nom, aucune copie de code.

## 7. Travailler sur le dépôt

Les règles complètes (langue, KDoc, commits, push, multi-agents) sont dans
[`AGENTS.md`](AGENTS.md). En bref :

- **français partout** (documentation, KDoc, commits), **Kotlin 100 %**,
  identifiants anglais (2.x) — dictionnaire et outil dans
  [`scripts/renommage/`](scripts/renommage/) ;
- avant chaque push : `git pull --rebase` puis
  `GITHUB_TOKEN=<jeton> scripts/verifier-push.sh` ;
- jamais de `push --force` sur une branche partagée, jamais de
  squash/rebase des branches publiées — fusions par commit de fusion ;
- un agent = un périmètre de dossiers déclaré ; la **CI est l'arbitre**.

## 8. Index des documents

- Transverse : [`docs/INDEX.md`](docs/INDEX.md),
  [`docs/GOUVERNANCE.md`](docs/GOUVERNANCE.md), journal
  [`docs/REFONTE-AUTONOMIE-SERVEURS.md`](docs/REFONTE-AUTONOMIE-SERVEURS.md),
  plan de renommage [`docs/PLAN-RENOMMAGE-ANGLAIS.md`](docs/PLAN-RENOMMAGE-ANGLAIS.md).
- Par LSP : [`lsp-java/docs/INDEX.md`](lsp-java/docs/INDEX.md) (ADR
  0001–0032, cahier, études), [`lsp-kotlin/docs/INDEX.md`](lsp-kotlin/docs/INDEX.md)
  (ADR 0100–0136, cahier, journaux d'étages) et
  [`lsp-xml/docs/`](lsp-xml/docs/).
- Historique de la mission Java (ancien README racine, conservé tel quel) :
  [`lsp-java/docs/HISTORIQUE-README-RACINE.md`](lsp-java/docs/HISTORIQUE-README-RACINE.md).
