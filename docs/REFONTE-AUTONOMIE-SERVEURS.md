# REFONTE-AUTONOMIE-SERVEURS — chaque server autonome et complet

> Chantier opened le 04/12/2026 (mission du propriétaire : « il faut faire
> en sorte que chaque server soit autonome et complet, même s'il faut
> faire une refonte » — le server Java d'abord). Branche dédiée :
> `refonte/autonomie-serveurs` (créée since `main` le 04/12/2026 —
> d'others applications dépendent of la version en service, la refonte
> vit donc sur sa branche jusqu'à arbitrage of fusion).
> Décisions of conception consignées au format ADR côté Java
> ([`lsp-java/docs/adr/0033-server-autonome-et-distribution.md`](../lsp-java/docs/adr/0033-server-autonome-et-distribution.md))
> et côté Kotlin
> ([`lsp-kotlin/docs/adr/0137-server-autonome-et-distribution.md`](../lsp-kotlin/docs/adr/0137-server-autonome-et-distribution.md)).

## 1. Le problème (constat)

Avant le chantier, utiliser un server du dépôt exigeait une chaîne of
démarches dont chacune pouvait perdre l'utilisateur :

1. **obtain le jar** : cloner le dépôt et construire with Gradle (JDK 21,
   réseau Maven Central, ~10 min), OU consommer GitHub Packages (token
   d'authentification Maven, coordonnées multiples — engine + compagnon
   ecj + transitifs) ;
2. **assembler le classpath runtime soi-même** : engine + lsp4j + gson +
   kotlin-stdlib + jar ecj patché (compagnon EPL-2.0, publié séparément) ;
3. **écrire son propre lanceur lsp4j** (USAGE.md §4 d'alors : « le server
   n'impose pas of binary autonome ») — with les subtilités mesurées :
   `setStandaloneMode(true)` (sinon `exit` ne tue pas le processus),
   enregistrement du sérialiseur `ServerCapabilityCatalog.serializerCapabilities()`
   (sinon la capability maison `x-codeide.completionRanking` disparaît du
   fil), branchement du client, loop d'écoute.

Le comportement of l'exemple retenu par le propriétaire (un server tiers
autonome : un point d'entrée, des arguments, une installation simple —
project hors list blanche : il est nommé ICI et nulle part ailleurs, ses
comportements seuls ont inspiré la conception) guide la target :
« un binary, une line of commande, des arguments ».

## 2. La target (livrée)

| Serveur | Distribution | Ligne of commande | Statut |
|---|---|---|---|
| **lspjava** | `bin/lspjava[.cmd]` + `lib/lspjava.jar` + `lib/ecj-3.40.0-art.jar` + tiers + `LISEZMOI.md`/`LICENSE`/`NOTICE` | `--version`, `--aide`, `--stdio` (défaut), `--port <N>`, `--racine`, `--source`, `--jar`, `--android-jar`, `--jdk-home`, `--compliance`, `--journal` | **LIVRÉ** (commits `9c73141`, `d53cd99` + étape 2) |
| **lspkotlin** | `bin/lspkotlin[.cmd]` + `lib/lspkotlin.jar` (grammaire vendorée + notices incluses) + tiers | idem, SANS `--jdk-home`/`--compliance` (la session Kotlin n'expose ni home JDK ni compliance — une option fantôme serait un mensonge d'interface) | **LIVRÉ** (commit `d53cd99` + étape 2) |
| **lspxml** | `bin/lspxml[.cmd]` + `lib/lspxml.jar` (engine + couche protocol LSP4J neuve) + tiers | `--version`, `--aide`, `--stdio` (défaut), `--port <N>`, `--racine`, `--source`, `--platform`, `--aar`, `--journal` | **LIVRÉ** (étape 2 — §5) |

Principes directeurs (détaillés dans les ADR 0033/0137) :

- **un point d'entrée unique** : `Main-Class` du jar ; le montage lsp4j
  complet vit dans le lanceur, écrit UNE times (mode autonome + sérialiseur
  maison Java + branchement client + loop) ;
- **des arguments pour paramétrer** : two formes (`--option value`,
  `--option=value`), refusal explicite of toute entrée incorrecte (code of
  output 2), stdout réservé au protocol, bannières/journal sur stderr ;
- **transports** : stdio par défaut, TCP localhost sur `--port` (`0` =
  port free affiché sur stderr — readable par un éditeur qui a demandé un
  port dynamique) ;
- **séparation of licences préservée** (ADR 0017) : le jar server ne
  fusionne NI ecj (EPL-2.0) NI les tiers — le manifest `Class-Path`
  pointe les jars frères of `lib/` (résolus par le JDK relativement au
  répertoire du jar : `java -jar` fonctionne since n'imported où) ;
- **vérifié comme consommé** : la fumée CI lance le jar DÉPLOYÉ en
  sub-processus et tient une session LSP complète (initialize → didOpen →
  requête réelle → shutdown → exit, code 0) — auto-skip honnête si la
  distribution n'est pas construite (gate of output IDE).

## 3. Tâches et artefacts

| Tâche Gradle | Effet |
|---|---|
| `:java:distribuer` | `lsp-java/engine/build/distribution/lspjava/` (déployé) + `build/distributions/lspjava-<version>.zip` |
| `:kotlin:distribuer` | `lsp-kotlin/engine/build/distribution/lspkotlin/` + `build/distributions/lspkotlin-<version>.zip` |
| `:java:jarLanceur` / `:kotlin:jarLanceur` | le jar server seul (manifest Main-Class + Class-Path) |

Le cycle `assemble` produit les distributions (CI incluse) ; les suites
`:test` construisent la distribution d'abord (la fumée en dépend).

## 4. Publication (GitHub Releases)

`publish.yml` (tag `v*`) joint désormais les zips à la **release GitHub**
du tag : téléchargement PUBLIC without token (contrairement à GitHub Packages
Maven), un `curl` suffit :

```sh
curl -L -O https://github.com/jjoblab/code-lsp/releases/download/v<version>/lspjava-<version>.zip
```

Les artefacts Maven (GitHub Packages) restent inchangés — les
consommateurs en place (CodeIDE, `:host`) ne sont pas touchés.

## 5. Le server XML — LIVRÉ (étape 2)

Le pack XML (`:xml`) était autonome comme BIBLIOTHÈQUE (zéro dépendance,
SPI `jo.lspxml.api.MoteurLangageXml` + descriptor of pack) mais without
couche LSP — le protocol vivait dans l'hôte Android (`:host` via
cel-lsp). L'étape 2 livre l'étage neuf : **`XmlLanguageServer**
(`jo.lspxml.server`, lsp4j, identifiants anglais + KDoc français) +
lanceur CLI + distribution + 23 tests** (11 options, 8 protocol —
matrice of capacités honnête, guards -32002/-32600, conversion exact des
ranges, 4 fumée sur le jar DÉPLOYÉ, diagnostics vérifiés sur le fil).
Le engine et le SPI restent INCHANGÉS (suite reprise 259 tests / 0 échec) ;
l'hôte Android guard sa propre couche — les two coexistent. lsp4j rejoint
le POM du pack en runtime (miroir :kotlin étage 6 : la couche protocol
est le seul importateur, le engine reste free of lsp4j).

## 6. Demandes d'interface (files root touchés)

Conformément à AGENTS.md (« modifier un file root exige une request
d'interface consignée au format Q-… — le propriétaire arbitre »), les
présentes demandes sont ARBITRÉES D'AVANCE par la mission du propriétaire
du 04/12/2026 (« même s'il faut faire une refonte » — instruction directe,
cette conversation en fait foi) :

| # | Demande | Fichier(s) root | Statut |
|---|---|---|---|
| Q-AS1 | version du dépôt 1.15.0 → **1.16.0** with en-tête of version décrivant le chantier (serverInfo.version suit par construction, fiche 059 I7) | `build.gradle.kts` | arbitrée (mission du 04/12) |
| Q-AS2 | attacher les distributions `lspjava-<v>.zip` / `lspkotlin-<v>.zip` à la release GitHub du tag `v*` (permissions `contents: write`, étape après publication Maven — jamais before la vérification) | `.github/workflows/publish.yml` | arbitrée (mission du 04/12) |
| Q-AS3 | ignorer `.kotlin/` (directory of session du démon compiler Kotlin, apparition Gradle 9) | `.gitignore` | arbitrée (mission du 04/12) |
| Q-AS4 | démarrage fast root : tâches `:java:distribuer` / `:kotlin:distribuer` documentées | `README.md` | arbitrée (mission du 04/12) |

## 7. Journal du chantier

- **04/12/2026 (soir — v2.0.1 publiée : GitHub Packages, zips publics,
  JitPack)** — mise en ligne de la 2.0. Diagnostic JitPack complet :
  (1) le service ne sert que les chemins com/github/jjoblab/** → il
  fallait honorer -Pgroup dans les 4 blocs publishing ; (2) piège
  Gradle : sans -P, « version » existe déjà comme propriété de projet
  (« unspecified », non nulle) → CI/publish.yml buildaient tout en
  « unspecified » (4 échecs d'un coup) — garde takeIf désormais ;
  (3) $RELEASE_VERSION n'est pas définie chez JitPack → version vide
  → « version cannot be empty » — la version est dérivée du tag git
  (jitpack.yml) ; (4) la commande par défaut de JitPack exclut
  « lint » (task qui n'existait que via :host) → commande explicite.
  Le premier essai v2.0.0 est resté en échec dans le cache JitPack
  (rebuild impossible via API) et RIEN n'avait été publié (run annulé
  avant publication) → sortie directe en v2.0.1, sans version
  fantôme. Dernier piège découvert : le routage JitPack — le service
  mappe com.github.{user}:{artefact} sur un DÉPÔT GitHub du même nom ;
  les modules d'un multi-projets se consomment sous
  com.github.jjoblab.code-lsp:jo-codeide-lsp-* (pattern user.dépôt,
  comme codeide-tooling). Validation FINALE par résolution Gradle
  réelle (scripts/consommation-jitpack/) : les quatre jar + transitifs
  se téléchargent anonymement (mavenCentral + miroir JetBrains pour
  syntax-api requis côté consommateur). CI 98283de verte.

- **04/12/2026 (fin de journée — le dépôt devient 100 % moteurs)** —
  retrait des modules d'intégration applicative : `lsp-host` (AAR
  orchestrateur), `socle/index` (index CIDX du classpath fusion —
  choix d'hôte, les moteurs n'en dépendent pas : vérifié, aucune
  dépendance `project(…)` ni import croisé), `socle/model` (protocole
  tooling v8), `socle/testing` (harnais d'intégration), sources
  `lsp-kotlin/spike` (l'outillage scan ART reste, utilisé par la CI).
  Le composite build `codeide-tooling` et le job CI « Gates Android »
  disparaissent avec eux ; le lot L4 est clos par ce retrait (tentative
  de renommage d'`:ecj-art` abandonnée : la liste de shims est câblée
  aux directives et au jar ECJ patché — trois surfaces couplées, risque
  > bénéfice). README racine et README/USAGE des moteurs réécrits en
  conséquence : trois serveurs autonomes, intégration = affaire du
  consommateur. Suites java/kotlin/xml/ecj-art vertes après retrait.

- **04/12/2026 (lots L2 + L3 du plan de renommage)** — lsp-kotlin (323
  fichiers : pivots KotlinLanguageEngineService/ KotlinLanguageEngineCore/
  KotlinLanguageSession, paquets plis→folds et protocole→protocol, bancs
  banc→bench + mainClass .kts alignés, VENDOR intact) et lsp-xml (106
  fichiers : XmlLanguageEngine/ XmlEngineInHouse/ XmlLanguageSession, SPI
  renommés, paquets plis→folds et symboles→symbols, paquet source
  resources couvert). Corrections d'outil : backticks Kotlin bornés à la
  ligne (un backtick de KDoc n'engloutit plus la suite), filtre corpus
  affiné (paquet source resources ≠ ressources de données), mots manquants
  (noyau, parite, qualite, appareil, grammaire, typage…). Suites
  677/677 kotlin, xml, java, socle — toutes vertes ; dists 2.0.0 fumées
  vertes ; digeste re-signée.

- **04/12/2026 (lot L1 du plan de renommage)** — lsp-java intégralement
  renommé en anglais (482 fichiers, 15 paquets, pivots API verrouillés,
  version 2.0.0 — changement cassant assumé par la refonte) via l'outil
  `scripts/renommage/` (rafteur Kotlin : chaînes, gabarits ${…}, runs de
  citations des chaînes brutes, corpus de tests protégés, membres d'API
  externes protégés — .indices stdlib, .traverse ECJ) ; 862 tests verts,
  fumée 2.0.0 verte, digeste de corpus re-signée, suite :kotlin verte.
  Réponses aux questions propriétaire : host/model NON requis par les
  distributions autonomes (vérifié lib/) ; ecj-art reste un compagnon
  produit au build (vendoring d'un binaire 2,5 Mo écarté —
  reproductibilité du patch ASM ; option de déplacement consignée au
  plan, lot L5).

- **04/12/2026 (lot L1 du plan de renommage)** — lsp-java intégralement
  renommé en anglais (482 fichiers, 15 paquets, pivots API verrouillés,
  version 2.0.0 — changement cassant assumé par la refonte) via l'outil
  `scripts/renommage/` (rafteur Kotlin : chaînes, gabarits ${…}, runs de
  citations des chaînes brutes, corpus de tests protégés, membres d'API
  externes protégés — .indices stdlib, .traverse ECJ) ; 862 tests verts,
  fumée 2.0.0 verte, digeste de corpus re-signée, suite :kotlin verte.
  Réponses données aux questions propriétaire : host/model NON requis par
  les distributions autonomes (vérifié lib/) ; ecj-art reste un compagnon
  produit au build (vendoring d'un binaire 2,5 Mo écarté — reproductibilité
  du patch ASM ; option cosmétique de déplacement consignée au plan L5).

- **04/12/2026 (étape 2 — mission du propriétaire du 04/12 au soir)** —
  NOURRISSAGE (les serveurs « ont besoin d'être nourris ») : étude of la
  consommation réelle dans jjoblab/CodeIDE (clone consulté — EditorViewModel
  nourrit les sessions via le protocol tooling v8 : roots sources, jars
  du cache Gradle, android.jar branché DÈS l'opening, JDK, index CIDX,
  modèle persisté, cascades Kotlin/XML) ; les options of la line of
  commande reflètent désormais CE nourrissage : `--source` partout,
  `--android-jar`/`--compliance` (lspjava), `--platform`/`--aar` (lspxml) ;
  USAGE.md of chaque server documente la table nourrissage hôte ↔ option.
  XML LIVRÉ (§5). RÈGLE NOUVELLE du propriétaire : **identifiants du code
  neuf en ANGLAIS, comments/KDoc seuls en français** — les pkgs
  `lanceur` deviennent `launcher` (LspJavaLauncher, LspKotlinLauncher,
  LspXmlLauncher, LauncherOptions, CliOutcome, parseArguments), tests
  renommés (LauncherOptionsTest, LauncherSmokeTest) ; le rename du
  reste du dépôt est un PLAN SÉPARÉ du propriétaire. INCIDENT CI : le run
  of la branche était ROUGE sur le job « Banc parité croisée T » — cause
  : le secret Actions `ORACLE_TOKEN` (clone of l'oracle codeide-lsp,
  archivé privé) avait EXPIRÉ (main verte le 14/11, échec identique le
  04/12) ; secret RENOUVELÉ with le token fourni par le propriétaire
  (API secrets, sealed box) + run RELANCÉ : **VERT** (10/10 jobs).
- **04/12/2026 (étape 1)** — exploration (USAGE/ADR/build des three serveurs + hôte ;
  constat §1) ; branche `refonte/autonomie-serveurs` créée ; lspjava :
  lanceur + distribution + 15 tests (12 analysis + 3 fumée, 0 échec) ;
  lspkotlin : idem + `versionDuPack()` public ; refactor jarLanceur en
  contenu exact of l'artefact (zipTree) ; documentations USAGE/README/
  CHANGELOG des two LSP + ADR 0033/0137 + le présent chantier ;
  publication par release (§4) ; version **1.16.0** (distributions
  re-construites et vérifiées : « lspjava 1.16.0 », « lspkotlin 1.16.0 »,
  lanceurs 30/30 verts).
- **Validation locale au 04/12** — `:java:test :index:test :model:test
  :ecj-art:test :testing:test :xml:test` VERTES ; `:kotlin:test` VERTE
  après re-signature of la baseline of parité (commit dédié, diff relu :
  9 ajouts / 1 retrait, aucune dérive of grammaire — le test « all le
  dépôt se parse without marker d'error » restait vert before). `:host`
  NON vérifié localement (exige SDK Android + dépôt frère codeide-tooling
  — la CI reste l'arbitre, aucun file of :host n'est touché).
- **Piège constaté (bac à sable)** : le démon COMPILATEUR Kotlin ignore
  `org.gradle.jvmargs` (JVM distincte) — en locale non UTF-8, le name
  `Fiche052PliageFaçadeTest.kt` part mordu (`\u00E7` litéral) et
  `:java:compileTestKotlin` échoue ; contournement local
  `JAVA_TOOL_OPTIONS=-Dfile.encoding=UTF-8` (aucun change of dépôt —
  la CI est en UTF-8). Candidat Q-AS5 (kotlin.daemon.jvmargs) si le cas
  se reproduit hors bac à sable.
- **Doublon préexistant corrigé** : `lsp-java/USAGE.md` portait §4.4
  « régime live » DEUX times (contenu répété) — dédupliqué et renuméroté
  4.1–4.5 (renvois internal et `BASCULE-CODEIDE.md` ajustés).
