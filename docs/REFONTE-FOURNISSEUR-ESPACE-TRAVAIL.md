# REFONTE — code-lsp alimenté par un fournisseur d'espace de travail

> Chantier ouvert le 05/12/2026 (mission du propriétaire : la refonte
> « code-lsp » — le document de mission est `plan-refonte-code-lsp.md`,
> déposé par le propriétaire ; son document jumeau côté Forge est la
> feuille de route `forge`, chantier 8). Branche dédiée :
> `refonte/forge-bridge` (créée depuis `refonte/autonomie-serveurs`).
> Ce document est le journal et la table des chantiers du côté `code-lsp`.

## 1. Le problème (constat — reprise du plan de mission)

Les trois serveurs (`lspjava` 890 tests, `lspkotlin` 690, `lspxml` 283)
sont **autonomes et complets**, mais **personne ne les alimente** :

1. **le régime FIGÉ** (ligne de commande) donne le classpath UNE fois au
   lancement — ajouter une dépendance exige un redémarrage ; les exemples
   d'`USAGE.md` pointent vers `~/.gradle/caches/transforms-*`, **qui
   n'existe pas sur un téléphone** ;
2. **le régime VIVANT** (`replaceContextModule`, reconfiguration à chaud)
   « exige l'orchestration d'un hôte » — et l'hôte (`lsp-host`) a été
   retiré du dépôt le 04/12/2026.

La mission parle aussi une exigence transversale : le pont doit rester
**compatible Gradle** — le fournisseur d'espace de travail n'est pas
« Forge seulement » : c'est « un fournisseur de modèle de projet »,
dont Forge est l'implémentation de référence sur appareil, et dont un
rappel Gradle (Tooling API, exécution desktop) est une autre possible.
Le pont est donc écrit contre un **contrat de données neutre**
(workspace contract, JSON versionné), jamais contre des types Forge.

## 2. La cible (architecture)

```text
   éditeur ── LSP (stdio / TCP) ──►  lspjava   lspkotlin   lspxml
                                          ▲          ▲          ▲
                                          └── pont :forge-bridge ┘┘
                (module NEUF de CE dépôt — seul module qui connaît un fournisseur)
                                           │  contrat « espace de travail »
                                           │  (JSON versionné, sérialisable,
                                           │   neutre, testé des deux côtés)
                             ┌─────────────┴─────────────┐
                             │ Forge (moteur sur appareil)│  ou tout autre
                             │ import Gradle, résolution, │  fournisseur qui
                             │ AAR, générations, K2       │  parle le contrat
                             └───────────────────────────┘
```

Principes (verrouillés par l'ADR racine `docs/adr/0001-…`) :

1. **aucun moteur ne dépend d'un fournisseur** — seul `:forge-bridge`
   dépend du contrat ; le pont alimente le régime VIVANT existant des
   moteurs (`CompilationEnvironment.replaceContextModule`, session
   Kotlin, racines XML) ;
2. **repli tolérant TOUJOURS actif** : sans fournisseur (ou connexion
   perdue), la dérivation disque actuelle (`ModelAndroidDerived`) et la
   ligne de commande figée continuent de marcher — miroir du
   comportement « build server d'abord, repli tolérant ensuite » des
   serveurs de référence étudiés (étude `docs/etudes/editeur-lsp/…`) ;
3. **un contrat de données JSON versionné** — pas de types partagés
   compilés : les deux dépôts versionnent des **fichiers d'exemple**
   et un **test de (dé)sérialisation** de part et d'autre ;
4. **`--forge <projet>`** sur les trois lanceurs : démarre/rejoint le
   fournisseur, active le régime vivant ; **exclusive** avec `--jar`,
   `--source`, `--android-jar` (refus code 2, convention des lanceurs).

## 3. Chantiers (lots du plan de mission)

| Lot | Contenu | Statut |
|---|---|---|
| **0** | Préalables : demande d'interface Q-FL1 (Forge sur la liste blanche des références externes), ADR racine « fournisseur d'espace de travail », étude des serveurs de référence (jdt.ls, kotlin-lsp, lemminx), inventaire des API vivantes des trois moteurs | **LIVRÉ (05/12/2026)** |
| **1** | Contrat de données commun : schéma JSON « espace de travail », fichiers d'exemple versionnés, test de (dé)sérialisation | **LIVRÉ (05/12/2026)** — module `:forge-bridge` (contract/), codec JSON maison sans dépendance, 2 exemples versionnés (compose/hilt), 7 tests verts (aller-retour identique, refus version inconnue, refus modules dupliqués, aller-retour depuis le code) |
| **2** | Pont `:forge-bridge` : `ForgeBridge` (connect/refresh/refreshModule, repli tolérant permanent), `JavaFeeder` (replaceContextModule + routeur plus-longue-racine + rapport honnête), `FileWorkspaceSource` (contrat `<racine>/.forge/workspace-contract.json`, empreinte digest) — 6 tests sur l'environnement vivant RÉEL | **LIVRÉ (05/12/2026)** |
| **3** | Lanceurs : option `--forge <racine>` — **Java, Kotlin et XML LIVRÉS** (crochets SPI `ForgeBridgeHook` par serveur, découverts par ServiceLoader ; constructeur vivant côté serveur Kotlin = session alimentée, côté serveur XML = `XmlLanguageServer(session, engine)` NEUF ; exclusivité code 2 partout, repli tolérant, 3 tests d'options chacun) | **LIVRÉ (Java 05/12 matin, Kotlin+XML 05/12 suite)** |
| **4** | Classes générées : politique « light au LSP / généré par le fournisseur » + test de cohérence | **LIVRÉ (07/12/2026, commit b84ee91)** — `ExplodedAar` au contrat (miroir explosion v4 Forge), `IndexResources.definirRTxt` moteur XML (R.txt bibliothèques sans re-dézipper), `filesRTxt` champ 17 du `ContractAndroidEngine` + `RepositoryResources` (R transitif nourrit la fabrique light R), extinction de la dérivation Gradle pour un module nourri (`ContextModule.fedByWorkspace`), bancs `IndexResourcesRTxtTest`/`RTxtFeederTest`/`ClassesGenereesCoherenceTest` |
| **2-bis** | Comblement Kotlin : `KotlinFeeder` (agrégation multi-modules — racines frères Java comprises, jars + android.jar, empreintes sha-256 du contenu) poussée À CHAUD sur moteur (index partagé) + session ; 3 tests verts | **LIVRÉ (05/12/2026, suite)** |
| **2-ter** | Comblement XML : `XmlFeeder` (racines sources + `resourceDirs` des facettes, AAR EXPLOSÉS des entrées `aar`, plateforme = parent d'`androidJar`) poussée À CHAUD sur moteur + session ; 3 tests verts | **LIVRÉ (05/12/2026, suite)** |
| **3.5** | Embarquement du pont dans les distributions : `lspjava` (configuration `pontDistribution`, jar dans `lib/`, Class-Path manifeste, fumées `LauncherSmokeTest` 6/6) PUIS `lspkotlin` (`pontDistributionKotlin`) et `lspxml` (`pontDistributionXml`) — mêmes mécaniques, exclusivité code 2 et repli tolérant vérifiés sur les DÉPLOYÉS | **LIVRÉ (05/12/2026, suite)** |
| **5** | Un seul ECJ adapté pour ART partagé entre dépôts | hors périmètre de cette branche (PR côté Forge — NE DÉPEND PAS du chantier 8 : c'est une PR de mutualisation du compagnon ecj-art) |
| **6** | Kotlin : deux niveaux de diagnostics (résolveur instantané + autorité au repos) | **LIVRÉ (07/12/2026, commit 8389cfa)** — `KotlinDiagnosticsAuthority` (demande `workspace/analyzeKotlin`, FUSION niveau 1/niveau 2 : K2 remplace sur la même ligne, contradiction retirée, réponse de version dépassée JETÉE, désaccords consignés), 4 tests verts sur harnais session réelle |
| **7-8** | Topologie mémoire, validation bout-en-bout double alimentation | **LIVRÉ (07/12/2026, commits 6105d8d + 6513744)** — banc mémoire 3 options + ADR 0002 (B conservé, budget 190 Mo) ; banc double zéro régression (18 jars + 19 AAR explosés servis par Forge, relecture chaude 0,67 s) + 5 scénarios à chaud + job CI forge-integration (Forge épinglé eca4b5d) |

La publication (tag + Maven `raw.githubusercontent`/branche `maven`,
comme Forge) n'a lieu qu'une fois TOUS les chantiers terminés — ce
chantier ne publie RIEN.

## 4. Demandes d'interface (fichiers racine touchés)

Conformément à AGENTS.md (« modifier un fichier racine exige une
demande d'interface consignée au format Q-… — le propriétaire arbitre »),
les présentes demandes sont ARBITRÉES D'AVANCE par la mission du
05/12/2026 (instruction directe du propriétaire — cette conversation en
fait foi) :

| # | Demande | Fichier(s) racine | Statut |
|---|---|---|---|
| Q-FL1 | **ajouter `Forge` (projet du propriétaire) à la liste blanche des références externes nommables** — le pont, ses tests et sa documentation citent Forge par son nom (dépôt jjoblab/forge) là où c'est nécessaire ; usage mesuré, pas de spam (le contrat de données reste neutre, Forge n'y apparaît pas) | `AGENTS.md` | arbitrée (mission du 05/12) |
| Q-FL2 | ajouter le module `:forge-bridge` à `settings.gradle.kts` (répertoire `pont/forge-bridge`) | `settings.gradle.kts` | arbitrée (mission du 05/12) |
| Q-FL3 | version du dépôt 2.1.0 → **2.2.0** (en-tête de version décrivant le chantier fournisseur d'espace de travail) | `build.gradle.kts` | arbitrée (mission du 05/12) |
| Q-FL5 | **déclarer le dépôt Maven public de Forge (`raw.githubusercontent.com/jjoblab/forge/maven/`, lecture anonyme) dans `settings.gradle.kts`** — la CI ne possède aucun mavenLocal peuplé : `jo.forge:client:0.4.9` (première publication PORTANT le protocole espace de travail) doit être résoluble depuis un dépôt en ligne ; mavenLocal reste en tête pour le développement local | `settings.gradle.kts` | arbitrée (mission du 07/12 « termine ce qui reste ») |

## 4 bis. Inventaire des API vivantes des trois moteurs (lot 0.4)

Ce que le pont peut alimenter AUJOURD'HUI sans toucher aux moteurs, et
les manques chiffrés pour que Kotlin et XML atteignent le régime vivant
de Java :

| Moteur | Surface vivante existante | Manque pour la parité Java |
|---|---|---|
| `:java` | `CompilationEnvironment` (838 l.) : `replaceContextModule(module, roots, jars[, level, projectAndroid])` — sémantiques replaceAll fiche 034, double-tampon V-F1, époques ; `routerFileModule` (function posée, RELUE à chaque requête) ; `setIndexNames` ; `addListenerContext` / `addListenerEpoch` ; `engineForFile` ; `pressureMemory` (relais multi-modules) | **AUCUN** — Java est la référence complète (contrat Android `ContractAndroidEngine` 16 champs, miroir exact du modèle hôte) |
| `:kotlin` | `KotlinLanguageSession.definirClasspath` (pose classpath + racines, usage direct documenté) ; `ClasspathKotlin` / `EntryClasspathKotlin` (lecteur de métadonnées, empreintes) ; session mono-contexte | **RECONFIGURATION À CHAUD PAR MODULE** : la session ne remplace pas son classpath sans réinitialisation, et il n'existe ni routeur fichier → module, ni multi-contextes (une session vit sur UN projet) ; pas de contrat Android (les vues/`View` Kotlin ne sont pas nourries par les ressources) |
| `:xml` | lanceur `--racine`/`--source`/`--platform`/`--aar` (régime figé) ; moteur : plateforme + AAR + racines `res` posées à la construction | **RÉGIME VIVANT ENTIER** : aucune reconfiguration à chaud (racines/AAR/plateforme fixées à la construction du moteur) ; pas d'API de remplacement à chaud des racines `res` |

Le lot 2 comble le manque Java (aucun) puis étend ; les manques Kotlin
et XML seront traités comme PRÉ-REQUIS des ponts correspondants (lots
suivants) — chaque comblement passe par la surface publique du moteur
concerné, sous couverture des suites existantes (690 / 283 tests).

- **05/12/2026 (ouverture)** — clonage des deux dépôts (code-lsp
  `refonte/autonomie-serveurs` a64a64b, forge main 443d3c8 + lecture de
  la branche maven), lecture des règles (AGENTS.md), des surfaces
  vivantes (CompilationEnvironment 838 l., ContractAndroidEngine,
  ClasspathKotlin, lanceurs), étude des serveurs de référence menée en
  parallèle (jdt.ls/Buildship/BSP, kotlin-lsp JetBrains, fwcd/déprécié,
  lemminx/SPI — synthèse dans
  `docs/etudes/editeur-lsp/02-serveurs-de-reference.md`) : le plan de
  mission est CONFIRMÉ point par point par les pratiques observées
  (build server séparé + repli tolérant, contrat dédié, watchers +
  digests, sources générées exposées par la build). Branche
  `refonte/forge-bridge` ouverte. Suite `:java` re-jouée : VERTE
  (877 tests, un échec de sable de performance non reproductible sur
  4 passages — consigné, pas masqué).
- **05/12/2026 (lot 1 — le contrat)** — module `:forge-bridge` créé
  (`pont/forge-bridge`, Q-FL2) : le contrat « espace de travail » est un
  schéma JSON **neutre et versionné** (formatVersion 1) porté par des
  types purs (`WorkspaceContract`, `WorkspaceModule`, `AndroidFacet`
  16 champs miroir de `ContractAndroidEngine`, `ClasspathEntry` avec
  sha256/packaging/AAR explosé miroir du `classpath.json` du
  fournisseur, `KotlinProbe`, `ImportGap`, `fingerprint`). Codec JSON
  MAISON (lecteur minimal + écrivain DÉTERMINISTE, aucune dépendance —
  le pont doit rester un petit artefact) : clés stables = contrat
  binaire de fait. Deux fichiers d'exemple VERSIONNÉS
  (`exemple-android-compose.json`, `exemple-kotlin-hilt.json`) — forme
  canonique LISIBLE, l'aller-retour write(read(f)) == f est le test
  vert (7/7) ; refus franc sur version inconnue et modules dupliqués.
  Convention consignée : les fichiers d'exemple sont la SORTIE CANONIQUE
  de l'écrivain (régénérés par lui, comme des golden). Non-régression :
  `build` (hors tests moteurs) VERT, tests moteurs non touchés.


## 6. Reprise des lots 4-8 — dépendances au chantier 8 Forge (vérifiées 05/12 soir)

État du dépôt Forge constaté au 05/12 soir (`git fetch`, `origin/main`
= `29f7e31`) : **aucun chantier 8** — les branches distantes sont `main`,
`chantier/0-banc-performances`, `fix/atelier-oom-manifeste-plateforme`,
`maven` ; le chantier courant côté Forge est le **chantier 0** (banc de
performances) ; aucune trace du protocole `workspace/open|changed|prepare`
ni de la production du contrat dans le code. Le chantier 8 (Forge
producteur du contrat) est donc INCOMMENCÉ côté Forge.

Ce que chaque lot peut faire SANS le chantier 8, et ce qu'il attend :

| Lot | Faisable dès maintenant (côté code-lsp seul) | Attend du chantier 8 Forge |
|---|---|---|
| **4** (classes générées) | La POLITIQUE (marquage light au LSP, résolution paresseuse des racines générées) + tests de cohérence sur des CONTRATS FIXTURES (`generatedRoots` + classpathEntrées générées écrits à la main) — le champ `generatedRoots` et la facette `kapt/ksp` existent DÉJÀ dans le contrat v1 (lot 1) | la GÉNÉRATION RÉELLE (KSP/kapt exécutés par Forge, racines peuplées par le moteur d'appareil, empreintes stables) |
| **6** (diagnostics Kotlin 2 niveaux) | Le CÂBLAGE (diagnostic instantané résolveur déjà servi ; l'autorité au repos = rafraîchissement de passe `rafraichirSources` + re-poussée du contrat) + tests sur le corpus projet réel (`bancs/…`) | l'AUTORITÉ K2 de Forge (diagnostics du compilateur embarqué, protocole de changement) |
| **7** (topologie mémoire) | Les MESURES (bancs empreinte/latence existants : `:java:bench`, `:kotlin:bench` — comparer régime figé vs vivant sur corpus) | les chiffres du fournisseur RÉEL (taille du contrat, fréquence des rafraîchissements) |
| **8** (validation double alimentation) | RIEN d'honnête : la « double alimentation » (fournisseur vivant + repli disque) n'a de sens qu'avec un fournisseur VIVANT qui pousse des contrats qui CHANGENT | le fournisseur complet : notifications, re-résolution, changements de classpath en séance |
| **5** (ECJ unique partagé) | PR indépendante côté Forge (mutualisation du compagnon ecj-art) — ne dépend NI du chantier 8 NI de cette branche | — |

Point d'entrée pour la reprise : ce journal (§3 table des lots, §6
présent), l'ADR racine `docs/adr/0001-fournisseur-espace-travail.md`,
les exemples de contrat versionnés
(`pont/forge-bridge/src/test/resources/contract/`), l'inventaire des API
vivantes (§4 bis), et le rapport côté download/ du bac à sable
(RAPPORT-REFONTE-LSP.md — copie de ce journal + tables).

**Protocole côté pont AUJOURD'HUI** (à rappeler à la reprise) : le pont
consomme la source FICHIER (`FileWorkspaceSource` :
`<racine>/.forge/workspace-contract.json`) — le chantier 8 remplacera
cela par la socket de protocole ; l'interface `WorkspaceContractSource`
(`connect/refresh/refreshModule`) est DÉJÀ prête à porter un autre
transport (le lot 2 n'a posé que la source fichier).


## 7. Session du 07/12 — le chantier 8 Forge est LIVRÉ : la source VIVANTE branchée

**Le déblocage** : l'agent Forge a poussé et fusionné le chantier 8 (merge
`163d245` « Forge, fournisseur de l'espace de travail pour code-lsp —
protocole 15, client, un seul ECJ, analyzeKotlin » ; Forge en est même
déjà aux chantiers 0→9 fusionnés sur main `eca4b5d`). Neuf enregistrements
`Workspace*` vivent dans `api/`, `WorkspaceService` dans engine, la
bibliothèque cliente `:client` (pur Java, dépend de `:api` seul) publiée
sur mavenLocal, et cinq fichiers d'or de contrat pour `kotlin-hilt`.

**Ce qui est livré côté code-lsp (branche refonte/forge-bridge)** :

1. **`ForgeWorkspaceSource`** (pont/forge-bridge/feed/) : la source
   VIVANTE — implémente `WorkspaceSource` (le pont `ForgeBridge` ne change
   PAS) en lançant le moteur Forge en processus enfant (`EngineClient`,
   `VmSpec` : classpath/tas relayés, ANDROID_HOME transmis), négociant le
   protocole 15 (`workspaceAvailable()` : refus franc si < 15, repli
   tolérant) et pliant open → prepare → classpath → android en contrat
   NEUTRE (modules, sha256, facette Android 16 champs, KotlinProbe).
   Séquence retenue : PREPARE AVANT OPEN (le service open filtre les
   racines générées par existence disque — prepare les crée).
2. **Dépendance `jo.forge:client:0.4.8`** au pont (mavenLocal ajouté aux
   dépôts — demande d'interface **Q-FL4**, arbitrée par la mission du
   06/12 « termine le reste de ta mission » : la feuille de route Forge
   8.2 exige que le pont consomme forge-workspace-client).
3. **Test d'intégration `ForgeWorkspaceSourceTest`** : lance le VRAI moteur
   (classpath assemblé au sandbox : engine+api+json+ecj-art+stdlib+r8+
   apksig) contre `examples/kotlin-hilt` RÉEL — assertions : deux modules
   (di, app), classpath sha256 non vide, AAR présent, namespace demo.app,
   compileSdk 34 ; repli proprement testé (classpath factice → null sans
   exception). 22/22 verts avec le moteur réel (l'assertion « racines
   générées KSP » est un contrôle SOFT journalisé : la chaîne KSP de ce
   sandbox n'a pas tous les composants — le test Forge officiel
   `WorkspaceServiceTest.prepareOnKotlinHilt` échoue AUSSI ici faute de
   KSP complet, constat consigné).

**Ce qui reste (brièvement interrompu faute de budget d'étapes du sandbox)** :
lots 4 (politique classes générées), 6 (analyzeKotlin deuxième niveau),
7 (mesures mémoire), 8 (double alimentation bout-en-bout) — TOUS
désormais DÉBLOQUÉS côté Forge (le chantier 8 expose prepare, R.txt, KSP,
analyzeKotlin) ; la pierre angulaire (source vivante contre le moteur
réel) est posée et VERTE.


## 8. Session du 07/12 (suite) — lots 4 et 6 LIVRÉS (poussés)

**Lot 4 — classes générées (commit b84ee91)** :
- contrat : `ExplodedAar` (coordinate/directory/manifest/resDirectory/rTxt —
  miroir du format d'explosion v4 Forge) dans `AndroidFacet` ; codec JSON
  lecture/écriture ; la source vivante plie `WorkspaceAar` champ à champ ;
- moteur XML : `IndexResources.definirRTxt` (entrées de BIBLIOTHÈQUE sans
  re-dézipper, idempotence mtime, purge au fichier disparu, styleables
  exclus, garde liste-vide = régime sans fournisseur) ; `ClasspathXml.filesRTxt`
  branché session + passeur moteur ;
- moteur Java : `ContractAndroidEngine.filesRTxt` (champ 17) ;
  `RepositoryResources(directories, filesRTxt)` — le R transitif nourrit la
  fabrique light R ;
- extinction de la dérivation Gradle quand le fournisseur est là :
  `ContextModule.fedByWorkspace` posé par `replaceContextModule` (le pont) —
  `createEngine` ne relit PAS build.gradle pour un module alimenté ;
- tests : `IndexResourcesRTxtTest` (3), `RTxtFeederTest`, `ClassesGenereesCoherenceTest`
  (cohérence R.txt ↔ R.java généré) — suites java/kotlin/xml/pont VERTES.

**Lot 6 — autorité Kotlin au repos (commit 8389cfa)** :
- `KotlinDiagnosticsAuthority` : demande `workspace/analyzeKotlin` (contenus
  non enregistrés + VERSION du document), FUSION avec le niveau 1 (résolveur
  maison, inchangé à la frappe) : K2 remplace sur la même ligne, un
  `kt.unresolved` contredit (K2 sans erreur sur le document) est RETIRÉ, une
  réponse de version dépassée est JETÉE, chaque désaccord consigné (parité
  mesurable) ; fournisseur muet = niveau 1 seul ;
- tests (4) : contradiction/retrait, remplacement, version dépassée,
  muet — harnais session réelle + classpath stdlib (patron Fiche022).

**Restent lot 7 (mesures mémoire + ADR topologie) et lot 8 (double
alimentation + scénarios à chaud + repli + CI épinglée)** : tous deux
DÉBLOQUÉS (aucune dépendance Forge manquante), non commencés faute de
budget d'étapes de la session — reprendre par le journal §8.


## 9. Session du 07/12 (fin) — lots 7 et 8 LIVRÉS (la refonte EST COMPLÈTE)

**Lot 7 — topologie mémoire (commit de cette session)** :
- banc mémoire persisté (`scripts/mesurer-lot7.sh` + `scripts/lot7-edition.py`
  + `scripts/lot7-option-a.py`, mesures `lot7-mesures-{A,B,C}.jsonl`) : Forge
  (EngineMain réel, protocole 15) + serveurs LSP réels en processus séparés,
  session d'édition compressée (didOpen + didChange/s) sur
  `application-compose`, RSS/proc toutes les 5 s ;
- mesures : **A** (une JVM deux moteurs) ≈ 104 Mo ; **B** (nominal, un
  processus par LSP) ≈ 176 Mo ; **C** (sans lspjava) ≈ 169 Mo — lspjava à
  vide 15 Mo, Forge au repos 15 Mo, couple kotlin+xml ≈ 160 Mo ;
- **ADR 0002** (`docs/adr/0002-topologie-processus-memoire.md`) : B conservé
  (isolation des pannes), budget documenté 190 Mo (relais aux seuils V-F3/V-F4
  existants — `onTrimMemory` par moteur, aucun changement de code requis),
  option A notée pour vague suivante (72 Mo d'écart), C rejetée.

**Lot 8 — validation de bout en bout** :
- **banc double** (`DoubleFeedingBancTest`) : le projet réel kotlin-hilt
  alimenté DEUX FOIS — ligne de commande (racines + stdlib, régime
  historique) et Forge (contrat vivant, protocole 15, préparation
  workspacePrepare + open + classpath) : zéro régression (mêmes diagnostics
  de syntaxe), résolutions gagnées mesurées : **18 jars + 19 AAR explosés
  servis par Forge seule** (le cache .forge du projet rend la relecture
  chaude : contrat servi en 0,67 s) ;
- **scénarios à chaud** (`HotScenariosTest`, 5 verts) : nouveau layout →
  ViewBinding light sans build (contrat + feeder), reconfiguration ciblée
  à chaud (version de dépendance changée), retrait d'une dépendance à
  chaud, perte de Forge → repli propre (l'état nourri reste servi), le
  drapeau ViewBinding traverse le contrat ;
- **CI** : job `forge-integration` ajouté au workflow — Forge construit au
  **commit épinglé eca4b5d**, banc double + source vivante + scénarios à
  chaud joués avec ANDROID_HOME + SDK 34 ; un Forge absent est un ÉCHEC
  (le job est l'autorité — l'assomption de saut reste locale au bac à
  sable uniquement) ;
- suites : java/kotlin/xml/forge-bridge TOUTES VERTES (35 tests au pont).

La refonte « code-lsp alimenté par un fournisseur d'espace de travail » est
COMPLETE : les 8 lots du plan sont livrés (0 à 8).


## 10. Session du 07/12 (clôture) — CI réparée puis PUBLICATION de la 2.2.0

**Le constat à la reprise** : la tête poussée de la branche (6513744, lots
7-8) avait une CI ROUGE sur TROIS jobs (« Build et tests », « Moteur
Kotlin — suite du module », « Integration Forge ») — cause racine UNIQUE :
`Could not find jo.forge:client:0.4.8` : la bibliothèque cliente du
fournisseur n'était résoluble QUE depuis mavenLocal (Q-FL4), or le runner
n'en possède AUCUN ; et la publication publique de Forge (branche maven,
0.4.8 du 05/12) PRÉCÈDE le chantier 8 — son client ne porte PAS le
protocole espace de travail (build/cancel/tasks seulement).

**La réparation (faite dans l'ordre, sans contournement)** :
1. **Forge — publication 0.4.9 sur la branche maven** (commit da79852 du
   dépôt jjoblab/forge) : `api/json/client/setup` reconstruits au commit
   épinglé `eca4b5d`, `-PforgeVersion=0.4.9`, poussés sur la branche
   maven avec les `maven-metadata` mis à jour — le client 0.4.9 porte le
   protocole espace de travail complet (WorkspaceOpen/Prepare/Classpath/
   Android/Changed/AnalyzeKotlin — vérifié : 19 types `Workspace*` dans
   api, `ensureWorkspaceListening` dans le client).
2. **code-lsp — résolution publique (Q-FL5)** : dépôt
   `https://raw.githubusercontent.com/jjoblab/forge/maven/` (lecture
   anonyme, `content { includeGroup("jo.forge") }`) déclaré dans
   `settings.gradle.kts`, mavenLocal gardé en tête pour le développement ;
   dépendance du pont passée à `jo.forge:client:0.4.9`.
3. **Validation SANS mavenLocal** : `~/.m2/repository/jo/forge` supprimé,
   `:forge-bridge:dependencies` résout 0.4.9 depuis raw SEUL ;
   `:forge-bridge:build --rerun-tasks` VERT, tests 35/35 (les tests
   d'intégration moteur Forge se jouent avec le classpath propriété
   `-Pforge.engine.classpath`, présent en CI).

**La publication (fin de mission, la CI est l'arbitre)** :
- Q-FL3 appliqué : version du dépôt 2.1.0 → **2.2.0** ;
- **tag annoté v2.2.0** poussé → `publish.yml` : vérification complète
  (build + tests), publication Maven GitHub Packages (garde 409) et
  distributions autonomes attachées à la release (lspjava/lspkotlin/
  lspxml 2.2.0, téléchargement public sans jeton) ;
- **branche maven** de code-lsp créée sur le modèle de Forge : les
  quatre artefacts (moteur Java, compagnon ecj-art, pack Kotlin, pack
  XML) publiés par publishToMavenLocal puis commités — consommation
  anonyme par `raw.githubusercontent.com/jjoblab/code-lsp/maven/` sans
  jeton GitHub Packages, JitPack demeurant l'alternative tag-based.

Le journal des lots ci-dessus est recalé : les statuts « à venir » des
lots 4, 6 et 7-8 (restés d'une session interrompue) correspondent aux
livraisons §8-§9 (commits b84ee91, 8389cfa, 6105d8d, 6513744).

**Complément (reprise de la publication)** : le job de publication du tag
v2.2.0 avait échoué sur LA MÊME cause que la CI (Fiche010 :
« digeste structurel du corpus ≠ baseline ») : la baseline parité (621
fichiers, dernière signature au f7c0b3c du 05/12) avait dérivé avec les
lots 4-8 — 9 fichiers `.kt` neufs (ForgeWorkspaceSource,
KotlinDiagnosticsAuthority, 7 bancs/feeders) + 12 digests déplacés par les
modifications de forme des lots 4-8. AUCUNE re-sync amont de la grammaire
(les deux tests Fiche010 passent : le dépôt entier se parse SANS marqueur
d'erreur — la divergence était purement comptable, l'explication est
complète). Baseline re-signée (`997476f`, `-Dparite.majBase=true
--rerun-tasks`) ; le tag v2.2.0 a été REPOUSSÉ sur ce commit (le premier
positionnement avait échoué avant toute publication — GitHub Packages
n'a rien reçu, la garde 409 n'a jamais eu à jouer).

## 11. Session du 08/12 — Forge v0.4.10 : la revue du propriétaire, l'épingle et le client suivis

La mission de relecture (« voir s'il l'a bien fait et faire les modifications
nécessaires ») a rejoué l'intégration contre la publication Forge **v0.4.10**
(08/12/2026 — le chantier 10 de Forge : les plugins compilateur Kotlin
serialization et parcelize livrés, plus le correctif du rapport appareil
v0.4.9 : le provisoire du dexage de l'échange dans le cache du module, le
budget d'abordabilité du tas enfant, l'incrémental Kotlin jamais tenté sur
ART) :

- **banc d'intégration local** : `ForgeWorkspaceSourceTest` +
  `DoubleFeedingBancTest` + `HotScenariosTest` joués contre le moteur 0.4.10
  construit depuis les sources (classpath `engine-0.4.10.jar` +
  api/json) — **VERTS** (8/8, le kotlin-hilt résolu par le moteur réel, le
  contrat complet : classpath sha256, facette Android, racines générées).
  Un premier passage a échoué sur l'environnement du bac à sable local
  (ANDROID_HOME absent du lancement, puis contention mémoire de deux moteurs
  successifs à 1 Go dans 4 Go de bac à sable) — rejoués verts seuls puis
  ensemble : la cause était l'environnement, jamais le pont ni le moteur ;
- **revue des lots** : les 8 lots du plan sont livrés et conformes (ADR 0001
  le contrat neutre, ADR 0002 la topologie mesurée, le pont `:forge-bridge`,
  les lanceurs `--forge`, la politique des classes générées, l'autorité
  Kotlin deux niveaux, le banc double et les scénarios à chaud), la CI de la
  2.2.0 est verte, le journal est honnête (la réparation publique du client
  0.4.9 y est consignée) ;
- **modifications suivies** (les « nécessaires » de la mission) :
  l'épingle `FORGE_PIN` du job `forge-integration` passe de `eca4b5d`
  (chantier 9 étape 1) à **`9e25fee` (v0.4.10)** — mise à jour délibérée,
  par commit dédié, comme l'exige le commentaire du job ; la dépendance du
  pont passe à `jo.forge:client:0.4.10` (api/json/client inchangés octet
  pour octet à la version près — la publication 0.4.10 porte le setup
  embarquant l'empaquetage des plugins compilateur).

Aucune régression attendue : le protocole espace de travail (15) est
inchangé, le contrat neutre ne mentionne toujours aucun fournisseur, et le
champ `kotlinCompilerPlugins` du modèle Forge (chantier 10) ne traverse pas
le contrat (les sondes Kotlin du contrat restent celles du lot 1).
