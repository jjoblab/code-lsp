# USAGE — serveur de langage Kotlin (`lspkotlin`)

> Guide d'utilisation du serveur Kotlin, construit (Phase 3, 03/11/2026)
> depuis le **journal d'exécution de l'étage 6** (serveur LSP + protocole
> riche — `lsp-kotlin/docs/etudes/moteur-kotlin/09-execution-etage6.md`) et la
> **matrice de capacités paritaire** qu'il verrouille. Tous les
> comportements décrits sont couverts par le cahier (469/469) et les 12 cas
> dorés. Le miroir architectural est le [`USAGE.md`](../lsp-java/USAGE.md)
> du serveur Java.

## 1. Identification et dépendances

- `serverInfo.name` = **`lspkotlin`** ; `serverInfo.version` = la version
  **réelle du descripteur de pack** (fiche 001 — jamais une valeur codée en
  dur).
- Le câble **lsp4j 0.21.2** (même version que `:java` — le câble
  `cel-lsp` étant commun) est **fourni par l'hôte** : le jar du moteur ne
  l'embarque PAS (miroir `:java` ; budget dex inchangé).
- La grammaire officielle vendorée est embarquée (notices Apache-2.0 dans
  `src/main/vendor/` — VENDOR.md).

## 2. Surface LSP exacte (matrice paritaire — verrouillée par le cas doré `matrice-paritaire`)

### 2.1 Capacités ANNONCÉES et servies (26)

| Famille | Capacités |
|---|---|
| Synchronisation | plein texte, positions UTF-16 |
| Survol | `hover` (markdown ```kotlin + KDoc) |
| Complétion | `completion` (déclencheurs `.` et `(`) |
| Signature | `signatureHelp` (déclencheurs `(` et `,`) |
| Navigation | `definition`, `typeDefinition`, `implementation`, `references` |
| Surlignage | `documentHighlight` |
| Symboles | `documentSymbol`, `workspaceSymbol` |
| Structure | `selectionRange`, `foldingRange` |
| Édition | `formatting`, `rangeFormatting`, `onTypeFormatting` (déclencheurs `\n`, `}` — V-I1) |
| Actions | `codeAction` (quickfix) |
| Confort | `inlayHint` |
| Renommage | `rename` + `prepareRename` |
| Capacités arbre (V-I1) | `linkedEditingRange` (délimiteurs appariés), `documentColor` (hexadécimaux Android 6/8 chiffres) |
| Palier 2 (V-I2) | `semanticTokens/full` (légende contractuelle : class, interface, enum, decorator, method, property, parameter, variable — jamais la variance, KH1), `typeHierarchy` (supertypes écrits, sous-types par FQCN), `callHierarchy` (entrants/sortants de premier niveau), `codeLens` (occurrences documentaires bornées) |

### 2.2 Capacités NON annoncées (honnêtes — 0)

**Aucune** (V-I2 — ADR 0136 B.3 : les 4 absentes — `semanticTokens`,
`codeLens`, `callHierarchy`, `typeHierarchy` — sont passées
ANNONCÉES+SERVIES une à une, jamais annoncée sans être servie). Règle :
**capacité testée = annoncée ; sinon absente**. Les requêtes non
annoncées reçoivent une **réponse vide** (convention I9), jamais une
erreur.

### 2.3 Extensions maison

`x-codeide.completionRanking` n'est **pas annoncée** : le moteur Kotlin
n'a pas de frontière RPC de classement équivalente à celle du serveur Java
(journal étage 6 §7.1 — écart consigné ; ajout à demander au propriétaire
si le re-filtrage local client est voulu).

## 3. Cycle de vie et codes d'erreur (cas dorés `codes-exacts`, `notifications-hors-fenêtre`)

Machine à cinq états :
`UNINITIALIZED → INITIALIZING → INITIALIZED → SHUTDOWN → EXITED`.

| Situation | Comportement |
|---|---|
| Requête avant `initialized` | rejet **synchrone** `-32002` |
| Second `initialize` | rejet `-32600` avec « initialize » dans le message |
| Requête après `shutdown` | rejet `-32600` |
| Notifications hors fenêtre | **ignorées** (jamais d'erreur) |
| `exit` en mode in-process | la JVM n'est **jamais** tuée (mode autonome seul) |

## 4. Cohérence des réponses : l'époque copy-on-write (cas doré `époque-copy-on-write`)

Chaque mutation de document publie un **instantané immuable** et incrémente
l'époque ; TOUTES les requêtes passent par le recalcul frais
(`computeFresh` — rejeu borné à 3 relances) : **0 réponse périmée**, par
construction. `didSave` sans texte conserve l'époque (le texte n'a pas
bougé).

## 5. Publication des diagnostics

- Debounce **50 ms par URI** sur fil dédié (`lspkotlin-publications`) — le
  fil RPC n'attend jamais.
- Publication **< 15 s par construction**, toujours la version COURANTE du
  buffer ; document fermé = liste VIDE.
- Diagnostics `kt.*` avec tags et informations liées (KP15).
- `didChangeWatchedFiles` traité par le fil dédié du scan projet.

## 6. Intégration côté hôte

Depuis l'étape « autonomie des serveurs » (refonte/autonomie-serveurs), le
serveur est **autonome et complet** : une ligne de commande, un jar, des
arguments — plus NONE montage lsp4j à écrire. Les autres modes suivent.

Trois modes :

0. **Serveur autonome (la voie par défaut)** : la distribution construite
   par `./gradlew :kotlin:distribuer` se lance telle quelle (JDK 17+
   suffit) —

   ```sh
   bin/lspkotlin --version                        # « lspkotlin <version> »
   bin/lspkotlin                                  # serveur LSP sur stdio
   bin/lspkotlin --racine /chemin/projet          # racine des sources
   bin/lspkotlin --source /chemin/module-frère    # racine additionnelle
   bin/lspkotlin --forge /chemin/projet           # régime VIVANT (contrat
                                                   # .forge/workspace-contract.json
                                                   # d'un fournisseur d'espace
                                                   # de travail — EXCLUSIF de
                                                   # --jar/--source)
   bin/lspkotlin --jar libs/app.aar               # classpath du projet
   bin/lspkotlin --port 4444                      # TCP localhost (0 = libre)
   bin/lspkotlin --journal /tmp/lspkotlin.log     # journalisation fichier
   bin/lspkotlin --aide                           # usage complet
   ```

   Conventions : options `--option valeur` ou `--option=valeur` ; toute
   valeur invalide est REFUSÉE (code de sortie 2, jamais corrigée
   silencieusement) ; stdout porte le protocole, bannières et journal sur
   stderr ; `exit` arrête le processus (code 0). PAS d'option `--jdk-home`
   — la session Kotlin n'expose pas de home JDK (différence assumée avec
   lspjava, documentée). La distribution contient `bin/lspkotlin[.cmd]`,
   `lib/lspkotlin.jar` (moteur + grammaire vendorée + lanceur, manifeste
   `Main-Class` + `Class-Path`), les tiers de `lib/` — jamais fusionnés
   (ADR 0017) —, `LISEZMOI.md`, `LICENSE`, `NOTICE` (zip
   `build/distributions/lspkotlin-<version>.zip`). La fumée CI
   (`LauncherSmokeTest`) lance le jar DÉPLOYÉ en sous-processus et tient la
   session complète initialize → didOpen → hover → shutdown → exit.

   **Nourrissage** (miroir de ce que l'hôte Android pousse après sync —
   les `--jar` prennent les entrées ordonnées du classpath, AAR normalisés
   du cache Gradle compris ; l'empreinte de contenu sha-256 est posée par
   le lanceur dans le rôle d'hôte) : `--racine` + `--source` nourrissent
   le scan des sources et les classes synthétiques R/BuildConfig ;
   `--jar` nourrit l'index des appelables et les attentes de lambda. Sans
   nourrissage : régime « projet seul » (symboles du projet, `kt.unresolved`
   silencieux — honnêteté documentée). Exemple :

   ```sh
   bin/lspkotlin --forge ~/projets/monapp        # le fournisseur apporte le
                                                   # classpath (contrat) — la
                                                   # reconfiguration est à CHAUD
   bin/lspkotlin --racine ~/projets/monapp/app/src/main/kotlin \
                --jar ~/.gradle/caches/transforms-3/transformed/material-1.12.0/jars/classes.jar
   ```

1. **In-process (embarqué)** : construire le serveur et le brancher sur le
   câble lsp4j de l'hôte — c'est l'assemblage éprouvé par le harnais
   `LoopLocale` du cahier (deux lanceurs piped, allers-retours lsp4j
   authentiques). Le SPI du moteur vit en zone `api/`
   (`KotlinLanguageEngineService`, fiche 042).
2. **Pack langue** : le **descripteur de pack** (fiche 001) porte la
   version réelle et le drapeau pack ; le chargement passe par le
   `ChargeurMoteurKotlin` (fiche 001 — 3 comportements verrouillés par le
   cahier). Le pack est **publié** à partir de la version 1.13.0 (tag
   `v1.13.0`, 03/11/2026) : coordonnées
   `jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin` sur
   `maven.pkg.github.com/jjoblab/code-lsp` (Q-K4 tranché le 03/11/2026 —
   mécanisme miroir `:java`, dépôt et déclencheur partagés).

Configuration serveur : le comportement est piloté par le descripteur de
pack ; aucune propriété système n'est requise en service.

### 6.1 Pression mémoire — le SPI neutre (vague V-A, ADR 0117/0134)

L'hôte qui reçoit les rappels mémoire de SA plateforme (`onTrimMemory`
côté Android) les TRADUIT en niveaux neutres et appelle
`session.reduireMemory(niveau)` :

| Rappel plateforme (Android) | Niveau neutre |
|---|---|
| `TRIM_MEMORY_UI_HIDDEN` | `LevelMemoryKotlin.UI_MASQUEE` |
| `TRIM_MEMORY_RUNNING_MODERATE/LOW`, `TRIM_MEMORY_BACKGROUND` | `LevelMemoryKotlin.WEAK` |
| `TRIM_MEMORY_RUNNING_CRITICAL`, `TRIM_MEMORY_MODERATE` | `LevelMemoryKotlin.CRITICAL` |
| `TRIM_MEMORY_COMPLETE`, `onLowMemory` | `LevelMemoryKotlin.URGENT` |

La réponse est TOUJOURS sûre : les caches de lecture paresseuse du
classpath se vidangent dès `WEAK` (chaque cache porte son plafond
d'octets estimés — vidange totale au plafond), les annuaires de
complétion et les gels de classement dès `CRITICAL` ; les documents
ouverts, l'époque copy-on-write et les index persistants ne partent
JAMAIS — la justesse est intacte, seul le coût de relecture revient. Une
session fermée ignore l'appel (no-op silencieux).

## 7. Procédure de bascule CodeIDE (ADR 0136 — AVANT toute extension)

1. **Publier le pack** (Q-K4 — bloqueurs de licence P-K1/P-K2 levés le
   31/10/2026).
2. **Achever I0–I6** (miroir Java figé à I1, chiffré 3–6 j-h [estimé]) et
   brancher le serveur dans CodeIDE.
3. **Mesurer sur appareil** (gabarit `07-gabarit-mesure-appareil.md`,
   passes 1/2/3 + médiane) — cibles D5 : complétion < 100 ms p95 perçu,
   diagnostics < 300 ms, démarrage chaud < 3 s (facteur ART ≈ 4× observé
   côté Java : aucune extrapolation JVM).
4. **Seulement ensuite** étendre les 7 capacités absentes (écarts GK-025/
   GK-026) et arbitrer la capability de classement.

Sans bascule, toute capacité est **invisible et non mesurable** (KH16) —
c'est la raison d'être du séquencement.

## 8. Diagnostics des problèmes courants

| Symptôme | Cause probable / conduite |
|---|---|
| « Unsupported request method » sur une extension maison | la capacité n'est pas annoncée (§2.2/§2.3) — réponse vide attendue pour les requêtes LSP standard ; une extension maison non annoncée doit être demandée au propriétaire |
| Diagnostics absents | document non ouvert (`didOpen` requis) ou publication débouncée (50 ms) ; document fermé = liste vide par contrat |
| Réponse vide sur une requête récente | supersession/péremption honnête : la frappe a rendu la requête caduque, le client re-émet (époques — §4) |
| Classe introuvable côté hôte (lsp4j) | le câble lsp4j est fourni par l'hôte (§1) — vérifier le classpath hôte, jamais le jar moteur |
| Échec de build Maven Central 429 | panne transitoire déjà consignée (AL4 / E-K10) — relancer, jamais de reprise de code |
| Parité du digeste en échec après déplacement de fichiers | procédure P-1 : preuve d'équivalence puis re-signature dédiée (E-K9 consigné) |

Les alertes complètes : [`lsp-kotlin/docs/etudes/moteur-kotlin/ALERTES.md`](docs/etudes/moteur-kotlin/ALERTES.md).


### Nourrissage `--forge` ↔ contrat d'espace de travail (lot 3-bis)

Quand le projet est servi par un **fournisseur d'espace de travail** (le
contrat `<racine>/.forge/workspace-contract.json`), l'option `--forge`
allume le **régime vivant** : le pont `:forge-bridge` lit le contrat et
alimente le moteur — les données du contrat remplacent les options figées :

| Donnée du contrat | Option figée équivalente | Effet moteur |
|---|---|---|
| `modules[].sourceRoots` (tous modules, y compris frères Java et générées) | `--racine` + `--source` | racines du scan + interop frères |
| `modules[].classpathEntries[].jar` + `androidJar` | `--jar` (répétable) | index des appelables (ordre conservé, empreintes sha-256 du contenu) |
| re-poussée du contrat (notification de changement) | *(redémarrage, avant)* | reconfiguration À CHAUD : `definirClasspath` moteur (index partagé) puis session — les documents ouverts RESTENT OUVERTS |

**Limite honnête** (consignée à l'ADR racine) : le SPI Kotlin est
mono-session — le pont AGGRÈGE les modules (une seule vue du projet) ;
la parité Java (contextes par module, routeur fichier → module) attendra
une évolution du SPI décidée par le propriétaire. `--forge` est EXCLUSIF
de `--jar`/`--source` (refus code 2) : le fournisseur apporte le
classpath lui-même.
