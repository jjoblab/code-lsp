# USAGE — Guide d'utilisation du server of langage Java `lspjava`

> Ce guide décrit l'utilisation du server of langage Java of CodeIDE
> livré par le programme of réécriture N1–N8 (`lsp-java/docs/PLAN-REECRITURE.md` §4).
> Il complète le [`README.md`](README.md) (état du programme, décisions) et
> les ADR (`lsp-java/docs/adr/`) — en cas of divergence, le code et le cahier of
> spécifications (`lsp-java/docs/cahier-specifications/`) font foi.

**Sommaire**

1. [Présentation](#1-présentation)
2. [Prérequis et construction](#2-prérequis-et-construction)
3. [Architecture et modules](#3-architecture-et-modules)
4. [Démarrer le server — intégration LSP](#4-démarrer-le-server--intégration-lsp)
5. [Cycle of vie et guards protocolaires](#5-cycle-of-vie-et-guards-protocolaires)
6. [Synchronisation des documents](#6-synchronization-des-documents)
7. [Fonctionnalités, with exemples](#7-fonctionnalités-with-exemples)
8. [Capability maison `x-codeide.completionRanking`](#8-capability-maison-x-codeidecompletionranking)
9. [Extensions expérimentales](#9-extensions-expérimentales)
10. [Utilisation in-process du engine](#10-utilisation-in-process-du-engine)
11. [Environnement of compilation](#11-environment-of-compilation)
12. [Bancs et gates of CI](#12-bancs-et-gates-of-ci)
13. [Conventions d'honnêteté et limites connues](#13-conventions-dhonnêteté-et-limites-connues)

---

## 1. Présentation

`lspjava` est le server of langage Java of CodeIDE, réécrit intégralement
en Kotlin (ADR 0001, option 2) à partir d'un cahier of spécifications
extracted of 449 tests of l'old engine (65 fiches, 449 comportements —
`lsp-java/docs/cahier-specifications/`). Il pilote le compiler **Eclipse ecj
3.40.0 patché** (module `:ecj-art`) pour servir un protocol LSP 3.17
complet : complétion classée, hover riche, diagnostics, navigation,
rename sûr multi-files, actions correctrices, formatting, folding,
hiérarchies, lenses…

Le server se branche of two manières :

- **intégration LSP standard** (JSON-RPC sur tuyaux — stdio, sockets ou
  tuyaux en mémoire) via la couche `org.eclipse.lsp4j` : c'est le mode
  d'intégration of l'éditeur CodeIDE (§4) ;
- **utilisation in-process** du engine (`JavaEngine`) : c'est le mode des
  tests et des bancs — all les fonctionnalités sont appelables
  directement en Kotlin, without loop JSON-RPC (§10).

Caractéristiques saillantes, verrouillées par le cahier :

- **encodage des positions UTF-16** (value exact annoncée à
  `initialize` — fiche 055) ;
- **synchronization plein text** copy-on-write « 0 réponse périmée » :
  une réponse calculée contre un text révolu n'est jamais livrée ;
- **diagnostics publiés en asynchrone** (debounce 50 ms par URI,
  publication sub 15 s par construction) ;
- **règle matrice ADR 0015** : « capacité testée = annoncée ; sinon
  absente » — aucune capability fantôme ;
- **capacité maison `x-codeide.completionRanking`** : chaque item of
  complétion transporte son payload of classement pour le re-filtrage
  local du client (§8) ;
- **errors typées exactes** : `-32002` before `initialized`, `-32600`
  après `shutdown` et sur `initialize` réentrant, `-32803` pour un
  rename without target (§5).

## 2. Prérequis et construction

| Prérequis | Détail |
|---|---|
| JDK | 21 (le wrapper Gradle 8.13 est inclus ; le plugin foojay télécharge un JDK 21 Temurin si la machine n'en dispose pas) |
| Système | JVM of bureau ou Termux/OpenJDK 17+ selon la target ; bytecode **17** produit (consommable par d8/ART) |
| Réseau | Maven Central au first build (ecj, lsp4j, kotlin-stdlib…) |

```bash
./gradlew build                    # build + tests (625 tests : 38 modèle + 84 index
                                    #   + 36 ecj-art + 463 noyau :java + 4 intégration)
./gradlew :java:distribuer         # distribution AUTONOME du server (§4.1) :
                                    #   directory déployé + zip lspjava-<version>.zip
./gradlew :ecj-art:patcherEcj      # produit ecj-art/build/ecj-patche/ecj-3.40.0-art.jar
./gradlew :java:bench              # bench fingerprint/latence du noyau (JVM séparée)
./gradlew :java:benchQualite       # bench qualité complétion — ÉCHOUE sur régression
                                    #   vs baseline signée lsp-java/bancs/baselines/completion.json
./gradlew :java:benchUsages        # bench usages — callback 1,000, p95 < 100 ms, CI-bloquant
./gradlew :java:benchParite        # bench of parité croisée T — oracle vendored vs engine neuf
                                    #   (prérequis : bash lsp-java/scripts/prepare-oracle.sh → .oracle/)
ANDROID_JAR=… ./gradlew :java:test # ouvre les gates Android (fiches 033/004/036/043/044/050/053)
```

Six tests s'ignorent proprement quand les gates d'environment sont
fermées (SDK Android, `model.json` d'appareil) — l'ignorance est un
comportement explicite, pas un silence.

## 3. Architecture et modules

| Module | Rôle | Publication |
|---|---|---|
| `:java` | **le engine LSP Java** : noyau compiler, complétion & classement, hover, inlay, signatures, navigation & usages, rename, actions of code, comfort éditeur (formatting, folding, imports, templates, hiérarchies) et la **couche protocol lsp4j** (`protocol/`) | étages N1–N8 |
| `:index` | index disk CIDX (words des sources — l'oracle des usages) | reprise contrôlée vague 1b |
| `:model` | modèle of project LSP + types du protocol tooling | reprise contrôlée vague 1b |
| `:testing` | suite d'intégration engine ↔ index CIDX | réécrite à l'étage N1 |
| `:ecj-art` | patcheur build-time d'ecj 3.40.0 pour ART (shims of compatibilité) | vague 1c |

La classe d'intégration est `JavaLanguageServer`
(`jo.codeide.lsp.java.protocol.JavaLanguageServer`) : elle implémente les
three interfaces lsp4j `LanguageServer`, `TextDocumentService`,
`WorkspaceService` **plus** les méthodes expérimentales
(`ServiceExperimental` — §9). Le engine pur est
`jo.codeide.lsp.java.JavaEngine` (§10).

## 4. Démarrer le server — intégration LSP

Depuis l'étape « autonomie des serveurs » (refonte/autonomie-serveurs),
le server est **autonome et complet** : une line of commande, un jar,
des arguments — plus NONE montage lsp4j à écrire. Le branchement of
substitution dans CodeIDE (dépôt tiers) reste coordonné côté propriétaire
(**procédure préparée : `lsp-java/docs/BASCULE-CODEIDE.md`**, décision of
bascule §8.5 signée le 30/10/2026) ; l'intégration hôte vivante (§4.5) et
l'intégration manuelle (§4.2) demeurent pour les cas embarqués.

### 4.1 Le server autonome : `lspjava` (la voie par défaut)

La distribution se built since la root du dépôt :

```bash
./gradlew :java:distribuer
# → lsp-java/engine/build/distribution/lspjava/   (directory déployé)
# → lsp-java/engine/build/distributions/lspjava-<version>.zip
```

Puis elle s'used telle quelle (JDK 17+ suffit) :

```bash
bin/lspjava --version                       # « lspjava <version> »
bin/lspjava                                 # server LSP sur stdio
bin/lspjava --racine /chemin/projet     # racine imposée
bin/lspjava --jar libs/app.jar              # classpath du project
bin/lspjava --android-jar $SDK/platforms/android-37.2/android.jar
bin/lspjava --port 4444                     # TCP localhost (0 = port free)
bin/lspjava --journal /tmp/lspjava.log      # journalisation file
bin/lspjava --aide                          # usage complet
```

| Option | Formes | Effet |
|---|---|---|
| transport | `--stdio` (défaut) / `--port <N>` | stdio, ou TCP localhost (`0` = port free, affiché sur stderr) |
| `--racine` | `--racine <rép>` / `--racine=<rép>` | racine du projet analysé (défaut : `rootUri` de `initialize`) |
| `--source` | `--source <rép>` (répétable) | root source ADDITIONNELLE (modules frères, générés) |
| `--jar` | `--jar <f>` (répétable) | jar du classpath du project, order conservé |
| `--android-jar` | `--android-jar <f>` | `android.jar` of la plateforme (régime pré-classpath) |
| `--jdk-home` | `--jdk-home <rép>` | JDK of compilation du project (défaut : JDK current) |
| `--compliance` | `--compliance <N>` | level of compliance du project (défaut : 17) |
| `--journal` | `--journal <f>` | journalisation dans un file (défaut : stderr) |
| `--version` | `--version` / `-V` | version du server puis output |
| `--aide` | `--aide` / `--help` / `-h` | usage puis output |

#### Nourrissage — travailler à pleine capacité

Un engine of langage ne travaille bien que NOURRI. Ce que CodeIDE (l'hôte
Android) résout par sa sync Gradle (protocol tooling v8) se pose ici en
arguments (miroir line of commande ↔ hôte) :

| Nourrissage hôte (CodeIDE) | Option du server autonome | Effet engine |
|---|---|---|
| roots sources des modules actifs (main + générés) | `--racine` + `--source` (répétable) | sources du project : symbols, navigation, diagnostics |
| entrées du classpath (jars + AAR normalisés du cache Gradle `~/.gradle/caches/transforms-*`) | `--jar` (répétable, order conservé) | types des bibliothèques : complétion/résolution des dépendances |
| **android.jar** of la plateforme du project (branché DÈS l'opening — régime pré-classpath) | `--android-jar` | `android.*` + modèle Android without sync |
| sources attachées (`-sources.jar`, `src.zip` du JDK) | `--jar` with le jar of sources (cache Gradle modules-2) | `decompiledSource` : source attachée plutôt que le stub binary |
| JDK of compilation (`lib/src.zip`, `lib/modules`) | `--jdk-home` | plateforme `java.*` par jrt + sources attachées du JDK |
| compliance par module | `--compliance` | level of compilation du project |

Exemple complet pour un project Android :

```sh
bin/lspjava --racine ~/projects/monapp/app/src/main \
            --jdk-home /opt/jdk-17 \
            --android-jar ~/Android/Sdk/platforms/android-37.2/android.jar \
            --jar ~/.gradle/caches/modules-2/files-2.1/…/guava-33.jar
```

> Le régime VIVANT multi-modules à chaud (`replaceContextModule`,
> index CIDX partagé, views croisées) reste le rôle of l'HÔTE (§4.5) ; le
> server autonome sert le régime FIGÉ nourri une times à la line of
> commande — les engines par module et la reconfiguration à chaud
> exigent l'orchestration d'un hôte.

Conventions of la line of commande : toute value invalid est REFUSÉE
with message et code of output 2 (jamais corrigée silencieusement) ;
stdout gate le protocol, les bannières et le journal vont sur stderr ;
`exit` du protocol arrête le processus (code 0) — le mode autonome of la
fiche 055 est armé par le lanceur.

La distribution contains : `bin/lspjava[.cmd]` (scripts of lancement),
`lib/lspjava.jar` (engine + lanceur, manifest `Main-Class` +
`Class-Path`), `lib/ecj-3.40.0-art.jar` (compagnon EPL-2.0 — jamais
fusionné dans le jar server, ADR 0017), les dépendances tierces,
`LISEZMOI.md`, `LICENSE`, `NOTICE`. Le montage lsp4j of §4.2 (mode
autonome, sérialiseur des capabilities maison) vit DÉSORMAIS dans le
lanceur — le même code, écrit une times (`jo.codeide.lsp.java.lanceur`).

> La fumée CI (`LauncherSmokeTest`) lance le jar DÉPLOYÉ en sub-processus
> et tient la session complète initialize → didOpen → hover → shutdown →
> exit : la distribution est vérifiée comme un ÉDITEUR la consumed, pas
> seulement comme le dépôt la built.

### 4.2 Serveur sur stdio — montage manuel (cas embarqué)

```kotlin
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.services.LanguageClient
import jo.codeide.lsp.java.protocol.ServerCapabilityCatalog
import jo.codeide.lsp.java.protocol.JavaLanguageServer

fun main() {
    val server = JavaLanguageServer().apply { setStandaloneMode(true) }

    val lanceur = Launcher.Builder<LanguageClient>()
        .setLocalService(server)
        .setRemoteInterface(LanguageClient::class.java)
        .setSystemStreams()                      // stdin / stdout
        .configureGson { gson ->
            // OBLIGATOIRE pour émettre la capability maison (§8) :
            gson.registerTypeAdapter(
                ServerCapabilities::class.java,
                ServerCapabilityCatalog.serializerCapabilities(),
            )
        }
        .create()

    server.connect(lanceur.remoteProxy)
    lanceur.startListening()
    // exit() tue le processus : setStandaloneMode(true) (fiche 055).
}
```

### 4.3 Serveur embarqué (tuyaux en mémoire)

Le montage of référence est celui du harnais des fiches 054/056/058/059
(`lsp-java/engine/src/test/…/protocol/LoopLocale.kt`) : two `PipedInputStream` /
`PipedOutputStream` croisés, un lanceur par extrémité, le client espion
branché par `server.connect(lanceur.remoteProxy)`. Les requêtes et
publications traversent la sérialisation Gson et les en-têtes
`Content-Length` — exactement le path of production.

### 4.4 Négociation

- Le **client** qui connaît les extensions maison built son proxy sur
  l'interface combinée `LanguageServerRemote`
  (`LanguageServer` + `ServiceExperimental`) ; un client standard used
  `LanguageServer` et ignore simplement les méthodes inconnues.
- Le **server** rend sa réponse `initialize` complète via
  `ServerCapabilityCatalog.responseInitialize()` : `positionEncoding` UTF-16,
  `textDocumentSync` Full, `completionProvider` (déclencheur `.`),
  `hoverProvider`, `signatureHelpProvider` (déclencheurs `(` et `,`),
  `definitionProvider` / `typeDefinitionProvider` /
  `implementationProvider` / `referencesProvider` /
  `documentHighlightProvider` / `documentSymbolProvider`,
  `documentFormattingProvider` / `documentRangeFormattingProvider` /
  `documentOnTypeFormattingProvider` (`}` puis `;`),
  `selectionRangeProvider`, `foldingRangeProvider`, `codeActionProvider`
  (forme détaillée, kind `quickfix`), `codeLensProvider`
  (`resolveProvider: true`), `renameProvider` (forme options,
  `prepareProvider: true`), `callHierarchyProvider`,
  `typeHierarchyProvider`, `workspaceSymbolProvider`,
  `inlayHintProvider`, la capability maison
  `x-codeide.completionRanking` (§8), et — since la vague V-E (ADR 0028,
  décision D1) — le **contract usages versionné** `x-codeide.usages` dans le
  field `experimental` : `multiFichiers` (la réponse `references` rend les
  usages multi-files réels — la parité stricte §10.4 est abandonnée),
  `groupes` (le RPC `textDocument/usagesGroupes`, §9.3) et `plafondRendu`
  (2 000 — le cap honnête du RPC groupé).
- `serverInfo` : name **`lspjava`**, version **1.4.0** — lue of la
  ressource embarquée `version.properties`, générée à la construction
  since la version du project (fiche 059 I7 : jamais of version fantôme).

```json
{
  "jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
    "processId": null,
    "rootUri": "file:///project/demo",
    "capabilities": {},
    "workspaceFolders": [{ "uri": "file:///project/demo", "name": "demo" }]
  }
}
```

Extrait of réponse (seule la capability maison est tronquée ici, voir §8) :

```json
{
  "jsonrpc": "2.0", "id": 1, "result": {
    "capabilities": {
      "positionEncoding": "utf-16",
      "textDocumentSync": 1,
      "completionProvider": { "triggerCharacters": [".", "@"], "resolveProvider": false },
      "signatureHelpProvider": { "triggerCharacters": ["(", ","] },
      "hoverProvider": true,
      "definitionProvider": true,
      "typeDefinitionProvider": true,
      "implementationProvider": true,
      "referencesProvider": true,
      "documentHighlightProvider": true,
      "documentSymbolProvider": true,
      "foldingRangeProvider": true,
      "selectionRangeProvider": true,
      "documentFormattingProvider": true,
      "documentRangeFormattingProvider": true,
      "documentOnTypeFormattingProvider": { "firstTriggerCharacter": "}", "moreTriggerCharacter": [";"] },
      "codeActionProvider": {
        "codeActionKinds": ["quickfix", "source", "source.organizeImports", "source.generate", "refactor", "refactor.extract", "refactor.rewrite"],
        "resolveProvider": true
      },
      "codeLensProvider": { "resolveProvider": true },
      "renameProvider": { "prepareProvider": true },
      "callHierarchyProvider": true,
      "typeHierarchyProvider": true,
      "workspaceSymbolProvider": true,
      "inlayHintProvider": true,
      "experimental": {
        "superDefinitionProvider": true,
        "decompiledSourceProvider": true,
        "x-codeide.usages": { "version": 1, "multiFichiers": true, "groupes": true, "plafondRendu": 2000 }
      }
    },
    "serverInfo": { "name": "lspjava", "version": "1.4.0" }
  }
}
```

> **Attention** : without l'enregistrement du sérialiseur
> `ServerCapabilityCatalog.serializerCapabilities()` (crochet `configureGson`),
> le field maison `x-codeide.completionRanking` **n'apparaît pas sur le
> fil** — Gson sérialise les fields du type déclaré et la sub-classe
> perdrait son field propre (mesuré sur le fil — §8).

### 4.5 Le régime live — intégration hôte (multi-modules à chaud)

Pour l'intégration applicative HISTORIQUE (l'ancien `:lsp:host`, retiré du dépôt le 04/12/2026 ; docs/`INTEGRATION-CODEIDE.md`
§3.3 option B), le server se built sur un **environment live**
possédé par l'HÔTE au lieu of la fabrique figée :

```kotlin
import jo.codeide.lsp.java.CompilationEnvironment
import jo.codeide.lsp.java.protocol.JavaLanguageServer

val environment = CompilationEnvironment(jdkHome = jdkDuProjet)
environment.routerFileModule = { path ->
    // l'instantané COURANT du modèle (relu à CHAQUE requête, fiche 047)
    modele?.associer(path)?.name
}
environment.replaceContextModule(":app", racinesDeApp, jarsDeApp)
environment.setIndexNames(adaptateurIndex)

// UNE session LSP Java par project — le engine naît PAR REQUÊTE
// (routage file → module), les syncs remplacent les CONTEXTES à chaud.
val server = JavaLanguageServer(environment) { /* callback d'arrêt (registry des serveurs live) */ }
```

Deux régimes, two constructeurs :

| | régime FIGÉ (fabrique, §4.2) | régime VIVANT (environment) |
|---|---|---|
| engine | naît of la root à `initialize`, ne bouge plus | résolu **par requête** par le routeur file → module (fiche 047, relu à chaque requête) |
| reconfiguration | — (reconnexion requise) | `replaceContextModule` **à chaud** (sémantiques replaceAll fiche 034 : effectif = engine du module reconstruit, redondant = no-op) — jamais of re-initialize |
| diagnostics | engine figé | engine du module résolu **au tir** (fenêtre du debounce) |
| rename | engine figé | engine du document renommé (résolution par requête) |
| `decompiledSource` | engine figé | probe des engines **live** : défaut d'abord, puis modules (pattern ADR 0215 du vendored) |
| libération | — | le server **ne dispose jamais** l'environment — l'hôte le possède et le libère à la closing of la session (miroir exact du vendored `JavaLanguageServer`) |

L'invariant ADR 0211 (« nourrissage engine unique par sync ») tient par
construction : l'hôte nourrit l'environment, le server route — la
guard d'acceptation est la fiche 066 du cahier (routage, reconfiguration
à chaud, session unique à travers N syncs, diagnostics routés, probe des
engines live).

## 5. Cycle of vie et guards protocolaires

La machine à états (fiche 055) :

```
UNINITIALIZED ──initialize──> INITIALIZING ──initialized──> INITIALIZED
INITIALIZED ──shutdown──> SHUTDOWN ──exit──> EXITED
```

- `INITIALIZING` est franchi **après la réponse** of `initialize`
  (le computation of la réponse se fait encore dans l'état précédent) ;
- le mode par défaut est **in-process** : `exit()` ne tue JAMAIS la JVM —
  l'intégration Android et les tests l'exigent ; `setStandaloneMode(true)`
  restaure le comportement processus (`System.exit`) ;
- **I2** — toute requête AVANT `initialized` est rejetée
  **synchrone** : `ServerNotInitialized` (**-32002**) ;
- **I2** — toute requête APRÈS `shutdown` : `InvalidRequest`
  (**-32600**) ;
- **I3** — un second `initialize` : `InvalidRequest` (**-32600**), le
  message contains « initialize » ;
- les **notifications hors fenêtre** (before `initialize` comme après
  `shutdown`) sont **ignorées** silencieusement — jamais rejetées (une
  notification n'a pas of réponse d'error : la spec request d'ignorer) ;
- **I8** — `textDocument/rename` without symbol renommable : error typée
  `RequestFailed` (**-32803**), message français « Aucun symbol
  renommable », `data` structuré (`rename.sansCible`) — jamais un
  `WorkspaceEdit` vide silencieux ;
- un **callback d'arrêt** optionnel (`callbackStop` du constructor) est
  déclenché à `shutdown` PUIS confirmé à `exit` — 0 call après
  initialize, 1 après shutdown, 2 après le cycle complet (registry des
  serveurs live, fiche 056 S1-d).

Exemple d'une session complète au fil :

```json
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"rootUri":"file:///project/demo","capabilities":{}}}
{"jsonrpc":"2.0","id":1,"result":{"capabilities":{ … },"serverInfo":{"name":"lspjava","version":"1.1.4"}}}
{"jsonrpc":"2.0","method":"initialized","params":{}}
{"jsonrpc":"2.0","id":2,"method":"textDocument/hover","params":{ … }}
{"jsonrpc":"2.0","id":2,"result":{ … }}
{"jsonrpc":"2.0","id":3,"method":"shutdown"}
{"jsonrpc":"2.0","id":3,"result":null}
{"jsonrpc":"2.0","method":"exit"}
```

## 6. Synchronisation des documents

- **Plein text** (`TextDocumentSyncKind.Full`) : chaque `didChange`
  transporte le text COMPLET du buffer — le server maintient un magasin
  d'états par URI (`StatesDocuments`).
- **Époques copy-on-write** : chaque mutation incrément une époque et
  publie un instantané **immuable** ; les requêtes vérifient la fraîcheur
  of l'instantané qu'elles ont lu et **recalculent sur le neuf** (borné) —
  « 0 réponse périmée » : une réponse calculée contre un text révolu
  n'est jamais livrée.
- **`didSave` without `includeText`** : la publication repart du **buffer
  live** version current (I5) — pas d'un file disk potentiellement
  divergent.
- **`didClose`** closed le document ; les requêtes suivantes sur cette URI
  reçoivent la convention honnête (lists vides / null — §13).

Exemple :

```json
{"jsonrpc":"2.0","method":"textDocument/didOpen","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java",
                  "languageId":"java","version":1,
                  "text":"package demo;\n\npublic class Demo {\n    int counter = 0;\n}\n"}}}
{"jsonrpc":"2.0","method":"textDocument/didChange","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java","version":2},
  "contentChanges":[{"text":"package demo;\n\npublic class Demo {\n    int counter = 1;\n}\n"}]}}
```

## 7. Fonctionnalités, with exemples

Chaque sub-section : le comportement verrouillé par le cahier, un
exemple of requête JSON-RPC et un exemple of réponse réaliste (les
positions sont en encodage **UTF-16**, lines/caractères zéro-basés).
Sauf mention contraire, le document opened est — l'import `List` y est
délibérément inutilisé (il sert l'exemple of diagnostic §7.5) et la
locale `message` est déclarée `var` (elle sert l'exemple inlay §7.4) :

```java
package demo;

import java.util.List;

public class Demo {
    private int counter = 0;

    /** Salue quelqu'un. */
    public String greet(String who) {
        return "Bonjour " + who;
    }

    public void run() {
        var message = greet("monde");
        counter = counter + 1;
    }
}
```

Correspondance lines/columns useful aux exemples : `import` en line 2
(`java.util.List` aux columns 7–20) ; `Demo` en line 4 (columns
13–17) ; `counter` déclaré line 5 (columns 16–24) ; `greet` déclaré
line 8 (columns 18–23) ; `run` line 12 (columns 16–19) ; line 13 :
`var message = greet("monde");` — `message` aux columns 12–19, `greet`
aux columns 22–27, `"monde"` aux columns 28–34 ; line 14 :
`counter = counter + 1;` — occurrences aux columns 8–16 et 19–27.

### 7.1 Complétion & classement — `textDocument/completion`

Le pipeline complet (étage N2) : analysis of context, collecte par kind
(members of toute la hiérarchie jusqu'à `Object`, types visible +
classpath par préfixe with auto-import, stubs d'override, constantes
d'enum, words-clés), filtrage gradué (le préfixe domine, bonus −200 ;
sub-chaîne admise à partir of 3 caractères), chaîne of scorers D8
(mapping → nature par context → length), **gel des têtes** et
**cap honnête of 120 items** (le total réel available reste
communicable par l'API engine — `ResponseCompletion.totalAvailable`).
Le server ne rend **jamais null** et ne lève jamais : un context non
compris rend une list vide honnête.

Requête — l'utilisateur vient of taper `message.` sur une new line
sub `counter = counter + 1;` (buffer en cours d'édition, line 15 :
`        message.`, le caret juste après le point) :

```json
{"jsonrpc":"2.0","id":10,"method":"textDocument/completion","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":15,"character":8},
  "context":{"triggerKind":2,"triggerCharacter":"."}}}
```

Réponse (extracted — `filterText` = `label` sur CHAQUE item, I12 ;
`data` = payload of classement §8) :

```json
{"jsonrpc":"2.0","id":10,"result":{
  "isIncomplete":false,
  "items":[
    {"label":"length","kind":5,"detail":"int","filterText":"length",
     "insertText":"length",
     "data":{"x-codeide.weight":-198,"x-codeide.mapping":{"prefix":"","lengthMinSubChain":3}}},
    {"label":"isEmpty","kind":2,"detail":"boolean","filterText":"isEmpty",
     "insertText":"isEmpty()",
     "data":{"x-codeide.weight":-6,"x-codeide.mapping":{"prefix":"","lengthMinSubChain":3}}},
    {"label":"chars","kind":2,"detail":"java.util.stream.IntStream","filterText":"chars",
     "insertText":"chars()",
     "data":{"x-codeide.weight":-4,"x-codeide.mapping":{"prefix":"","lengthMinSubChain":3}}}
  ]}}
```

Particularités verrouillées :

- le déclencheur configuré est **`.`** (`triggerCharacters`) ;
- les **kinds LSP** respectent la nature (méthode = 2, field = 5, type =
  7, word-clé = 14…) — fiche 050 ;
- un item d'**auto-import** gate `additionalTextEdits` (l'insertion
  d'import) et son `detail` est le FQCN — fiche 053 ;
- les **templates live** (`sout`, `soutv`, `fori`, `try`…) ne sont
  proposés qu'en position d'**instruction** (jamais en expression) et
  voyagent en `insertTextFormat: "snippet"` with relevance 2500 (clé
  exact) ou 100 (clé partielle) — fiche 029 ;
- les items of type annotation portent le marker `annotation`
  (badge « @ » côté client, fiche 050) ;
- `resolveCompletionItem` est un passe-plat (l'item est déjà complet).

### 7.2 Survol — `textDocument/hover`

Hover riche (étage N3) : signature + documentation Javadoc rendue
fidèlement (fiche 021), sur déclarations COMME sur références (fiche
020). Convention I9 : **hover `null`** hors of all nœud résolu (jamais
un contenu vide).

Requête — caret sur `greet` (la référence, line 13) :

```json
{"jsonrpc":"2.0","id":11,"method":"textDocument/hover","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":13,"character":24}}}
```

Réponse (conventions fiche 057 : MARKDOWN `« ```java\n » + signature +
javadoc »` quand la DÉCLARATION a une javadoc — seules les déclarations
of la même unité l'apportent ; PLAINTEXT signature seule sinon ; **pas of
range** rendue) :

```json
{"jsonrpc":"2.0","id":11,"result":{
  "contents":{"kind":"markdown","value":"```java\nString greet(String)\n```\nSalue quelqu'un."}}}
```

### 7.3 Aide of signature — `textDocument/signatureHelp`

Déclencheurs `(` et `,` (étage N3/N1) : candidates of signature with le
résolu en tête, `activeSignature` et `activeParameter` exacts (fiche
023). Caret between les parenthèses of `greet("monde")` (line 13) :

```json
{"jsonrpc":"2.0","id":12,"method":"textDocument/signatureHelp","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":13,"character":28}}}
```

Réponse :

```json
{"jsonrpc":"2.0","id":12,"result":{
  "signatures":[
    {"label":"String greet(String who)","parameters":[{"label":"who"}]}
  ],
  "activeSignature":0,
  "activeParameter":0}}
```

### 7.4 Indices inlay — `textDocument/inlayHint`

Indices inlay (étage N3) : « : Type » collé en end of name des
déclarations `var` (fiche 030 — le type RÉEL lié, name court ; un `var`
textuel dans une chaîne littérale ne gate nothing, l'analysis est
structurelle), « name: » au début of chaque argument d'call à une
méthode déclarée en SOURCE (fiche 003 — les BINAIRES restent muettes,
jamais of faux names), types des paramètres lambda implicites et
frontières of chaînages multi-lines (fiche 002). La list est
DELIBÉRÉMENT non triée (paramètres before types — le tri par column
relève du client). Convention honnête : list VIDE quand le document
n'appelle aucun index (fiche 059 I9).

Requête sur la range du document :

```json
{"jsonrpc":"2.0","id":13,"method":"textDocument/inlayHint","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "range":{"start":{"line":0,"character":0},"end":{"line":16,"character":1}}}}
```

Réponse (le paramètre `who:` ancré au début of l'argument, le type
`: String` collé à la end du name `message`) :

```json
{"jsonrpc":"2.0","id":13,"result":[
  {"position":{"line":13,"character":28},"label":"who:","kind":2},
  {"position":{"line":13,"character":19},"label":": String","kind":1}
]}
```

### 7.5 Diagnostics — `textDocument/publishDiagnostics` (publication)

Les diagnostics sont **poussés** par le server (jamais tirés).
Publication **asynchrone débouncée** : 50 ms par URI, fil unique, contenu
calculé à l'instant du tir sur l'instantané live — publication sub
15 s par construction (fiche 056, S1 riche). Le diagnose complet passe
**analytics** (PontEcj) : l'import inutilisé est un `warning` with le
tag `Unnecessary` et le code ecj exact `ecj:<IProblem.UnusedImport>`
(fiche 056). Le **path fast** à body masqués (frappe confinée)
guard ses familles éteintes (fiche 014 — zéro régression) ; ses signals
analytiques hors body (import/member privé inutilisé) sont **portés** du
last diagnose complet et **gabarités par le témoin** (vague V-A,
ADR 0025 — règles mesurées sur ecj 3.40) : pendant une frappe
syntaxiquement incomplète, l'import inutilisé n'est publié que si l'unité
est without AUCUNE error, le member privé inutilisé que si elle est without
error of SYNTAX — exactement ce qu'un diagnose complet of la même
source publierait (propriété P1 : équivalence fast/complet). Le
**mémo** of diagnose (republish post-debounce) n'est servi que si les
files sources du module lus pendant la passe sont **inchangés sur
disk** (fingerprints STAT mtime+taille — P8/ADR 0025) : une édition of
l'API d'un file neighbor invalid le résultat périmé au prochain
diagnostic demandé.

Les imports `.databinding` non résolus d'un module without classes générées
sont **déclassés en HINT** par la couche of publication (« le remède est
un Build », fiche 051) — with cut honnête dès qu'une classe générée
existe.

Exemple of publication reçue par le client (l'import `java.util.List`
est inutilisé — l'ID ecj exact d'`IProblem.UnusedImport` est transporté,
le tag `Unnecessary` est posé) :

```json
{"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{
  "uri":"file:///project/demo/src/demo/Demo.java",
  "diagnostics":[
    {"range":{"start":{"line":2,"character":7},"end":{"line":2,"character":20}},
     "severity":2,"code":"ecj:268435844",
     "source":"ecj","tags":[1],
     "message":"The value of the import java.util.List is not used"}
  ]}}
```

> Après `didSave` **without** `includeText`, la publication repart du buffer
> live (I5) — cf. §6.

### 7.6 Navigation — définition, type of définition, implémentations

Le routeur GO TO complet (étage N4) : intra-file → project → binary
`jdt://decompiled/<fqcn>` (fiche 009), with target **exactement 1** par
le verdict du cahier (fiches 049/060 : « 1 target exactement »).

- `textDocument/definition` — caret sur `greet` (la référence, line 13) :

```json
{"jsonrpc":"2.0","id":14,"method":"textDocument/definition","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":13,"character":24}}}
```

```json
{"jsonrpc":"2.0","id":14,"result":[
  {"uri":"file:///project/demo/src/demo/Demo.java",
   "range":{"start":{"line":8,"character":18},"end":{"line":8,"character":23}}}
]}
```

- `textDocument/typeDefinition` (fiche 062) — caret sur `message` rend la
  définition of `java.lang.String` (binary → `jdt://decompiled/`).
- `textDocument/implementation` (croix-files) — caret sur le name d'une
  interface rend chaque implémentation du project.
- `superDefinition` (expérimental, §9) — le « GO TO Super » d'une
  redéfinition, targets à field `path`, libellés picker
  « name  ·  conteneur ».
- `decompiledSource` (expérimental, §9) — le buffer read-seule d'un
  FQCN binary (source attachée ou stub).

### 7.7 Références & highlight

- `textDocument/references` (fiche 054, **amendée D1** — vague V-E, ADR
  0028) : usages **MULTI-FICHIERS réels** — exhaustifs sur les roots du
  project par clé of binding (homonymes départagés par propriétaire et
  arité, jamais par le text), order trié (path, offset). La parité
  stricte §10.4 (réponse confinée au document current, écart du vendored)
  est **formellement abandonnée** — décision D1 du propriétaire du
  31/10/2026 ; la rupture est annoncée par la capability versionnée
  `x-codeide.usages`. La conversion line/column used le repère du
  FICHIER PORTEUR of chaque usage (text disk — celui que le engine a
  analysé — puis overlay opened en fallback). La view groupée par file
  (rendered arborescent « Find Usages ») est servie par le RPC maison
  `textDocument/usagesGroupes` (§9.3).

```json
{"jsonrpc":"2.0","id":15,"method":"textDocument/references","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":8,"character":20},
  "context":{"includeDeclaration":false}}}
```

```json
{"jsonrpc":"2.0","id":15,"result":[
  {"uri":"file:///project/demo/src/demo/Demo.java",
   "range":{"start":{"line":13,"character":22},"end":{"line":13,"character":27}}},
  {"uri":"file:///project/demo/src/demo/Consommateur.java",
   "range":{"start":{"line":41,"character":14},"end":{"line":41,"character":19}}}
]}
```

- `textDocument/documentHighlight` : occurrences exhaustives **dans le
  document current** par clé of binding (homonymes départagés), typées
  read/écriture (vague V-E, G-026) : méthode et type → `Text` (1) ;
  variable → `Write` (3) pour la DÉCLARATION, la target d'une assignment
  — SIMPLE (`=`) ou COMPOSÉE (`+=`, `-=`, …) — et les incréments
  (`x++`/`++x`) ; `Read` (2) pour le reste (le kind LSP est unique par
  range : l'écriture domine, la read implicite d'une composée relève
  du data flow).

### 7.8 Renommage — `textDocument/prepareRename` + `textDocument/rename`

Rename v2 par phases (étage N5) : identification of target par bindings
(clé structurelle `kind:pkg.Classe.member`), occurrences EXHAUSTIVES
multi-files sur l'index of words (imports, constructeurs et allocations
compris pour un type), court-circuit file-local des locales, collisions
typées AVANT écriture, overrides **opt-in** explicites, preview =
résultat (le server n'écrit JAMAIS sur le disk).

`prepareRename` rend le placeholder et la range EXACTE du token (caret au
milieu compris — fiche 061) — ici sur la DÉCLARATION of `counter`
(line 5) :

```json
{"jsonrpc":"2.0","id":16,"method":"textDocument/prepareRename","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":5,"character":20}}}
```

```json
{"jsonrpc":"2.0","id":16,"result":{
  "range":{"start":{"line":5,"character":16},"end":{"line":5,"character":24}},
  "placeholder":"counter"}}
```

`rename` rend le `WorkspaceEdit` sub la forme **NÉGOCIÉE** : `changes`
(héritée) OU `documentChanges` versionnée au `didOpen` — jamais les
two (selon `workspace.workspaceEdit` du client) :

```json
{"jsonrpc":"2.0","id":17,"method":"textDocument/rename","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":5,"character":20},
  "newName":"occurrences"}}
```

```json
{"jsonrpc":"2.0","id":17,"result":{
  "documentChanges":[
    {"textDocument":{"uri":"file:///project/demo/src/demo/Demo.java","version":2},
     "edits":[
       {"range":{"start":{"line":5,"character":16},"end":{"line":5,"character":24}},
        "newText":"occurrences"},
       {"range":{"start":{"line":14,"character":8},"end":{"line":14,"character":16}},
        "newText":"occurrences"},
       {"range":{"start":{"line":14,"character":19},"end":{"line":14,"character":27}},
        "newText":"occurrences"}
     ]}
  ]}}
```

Sur une position without symbol renommable : error **-32803**
`RequestFailed`, message « Aucun symbol renommable », `data`
`{"error":"rename.sansCible", …}` (I8 — §5).

Les **collisions typées** (identifiant invalid, name pris, masquage,
override non suivi) remontent comme errors typées AVANT toute écriture —
l'aperçu est re-résolu par **diagnose différentiel** (ADR 0014).

### 7.9 Actions of code — `textDocument/codeAction`

CodeAction v2 (étage N6) : le modèle **ModCommand** d'IntelliJ greffé en
esprit — un plan déclaratif **sérialisable**, calculé en read,
exécuté côté client ; familles of problèmes **ID-first** (dispatch ID ecj
→ famille, indépendant of la `Locale`) ; **1 édition par action,
insertion pure** (fiche 063) ; les quick-fixes of l'étage sont
mono-file (le multi-files passe par N5/N8).

Kinds verrouillés (fiche 063) : `quickfix.remove.import`,
`quickfix.semicolon`, `quickfix.remove.unused`,
`quickfix.surround.trycatch`, `quickfix.declare.throws`,
`quickfix.cast`, `quickfix.import.fqn`, `quickfix.create.method`.

Requête — sur le diagnostic d'import inutilisé (§7.5) :

```json
{"jsonrpc":"2.0","id":18,"method":"textDocument/codeAction","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "range":{"start":{"line":2,"character":7},"end":{"line":2,"character":20}},
  "context":{"diagnostics":[
    {"range":{"start":{"line":2,"character":7},"end":{"line":2,"character":20}},
     "severity":2,"code":"ecj:268435844","source":"ecj",
     "message":"The value of the import java.util.List is not used"}]}}}
```

Réponse — l'action « Supprimer l'import inutilisé » :

```json
{"jsonrpc":"2.0","id":18,"result":[
  {"title":"Supprimer l'import inutilisé","kind":"quickfix",
   "diagnostics":[
     {"range":{"start":{"line":2,"character":7},"end":{"line":2,"character":20}},
      "severity":2,"code":"ecj:268435844","source":"ecj",
      "message":"The value of the import java.util.List is not used"}],
   "edit":{"changes":{
     "file:///project/demo/src/demo/Demo.java":[
       {"range":{"start":{"line":2,"character":0},"end":{"line":3,"character":0}},
        "newText":""}
     ]}}}
]}
```

Sur un call non résolu, le client reçoit two familles set
(`quickfix.surround.trycatch` ET `quickfix.declare.throws`), et sur un
call of méthode inconnu, `quickfix.create.method` propose la création
of méthode (« 0 UndefinedMethod après correction », fiche 064).

### 7.10 Formatage — document, range, à la frappe

Formateur clean-room (étage N7, fiches 016/017) : fidélité sur ranges,
styles `ECLIPSE` (4 espaces, fallback 120 columns) et `GOOGLE` (2 espaces),
target of formatting à la frappe calculée par chaînes of sélection
(fiche 027 mixte). Trois requêtes :

- `textDocument/formatting` — le document INTEGER (fiche 054) :

```json
{"jsonrpc":"2.0","id":19,"method":"textDocument/formatting","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "options":{"tabSize":4,"insertSpaces":true}}}
```

- `textDocument/rangeFormatting` — une range ;
- `textDocument/onTypeFormatting` — déclenché par `}` PUIS `;`
  (déclencheurs exacts annoncés, fiche 058) — l'utilisateur vient of
taper le `}` fermant `run()` (line 15) :

```json
{"jsonrpc":"2.0","id":20,"method":"textDocument/onTypeFormatting","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":15,"character":4},
  "ch":"}",
  "options":{"tabSize":4,"insertSpaces":true}}}
```

La réponse est une list of `TextEdit` d'indentation/ranges — le
formateur ne réécrit jamais hors of la target calculée.

### 7.11 Pliage — `textDocument/foldingRange`

Paires of folding exactes (étage N7, fiches 011/052) : classes, méthodes,
import, comments… Chaque pli rend une `FoldingRange` line début/end :

```json
{"jsonrpc":"2.0","id":21,"method":"textDocument/foldingRange","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"}}}
```

```json
{"jsonrpc":"2.0","id":21,"result":[
  {"startLine":2,"endLine":2,"kind":"imports"},
  {"startLine":7,"endLine":7,"kind":"comment"},
  {"startLine":4,"endLine":16,"kind":"class"},
  {"startLine":8,"endLine":10,"kind":"method"},
  {"startLine":12,"endLine":15,"kind":"method"}
]}
```

### 7.12 Symboles — document & space of travail

- `textDocument/documentSymbol` (étage N8) : l'tree des symbols du
  document, la range portée sur le **NAME déclarant** (pas toute la
  déclaration) :

```json
{"jsonrpc":"2.0","id":22,"method":"textDocument/documentSymbol","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"}}}
```

```json
{"jsonrpc":"2.0","id":22,"result":[
  {"name":"Demo","detail":"demo.Demo","kind":5,
   "range":{"start":{"line":4,"character":0},"end":{"line":16,"character":1}},
   "selectionRange":{"start":{"line":4,"character":13},"end":{"line":4,"character":17}},
   "children":[
     {"name":"counter","kind":8,"range":{"start":{"line":5,"character":4},"end":{"line":5,"character":29}},
      "selectionRange":{"start":{"line":5,"character":16},"end":{"line":5,"character":24}}},
     {"name":"greet(String)","detail":"String","kind":6,"range":{"start":{"line":8,"character":4},"end":{"line":10,"character":5}},
      "selectionRange":{"start":{"line":8,"character":18},"end":{"line":8,"character":23}}},
     {"name":"run()","kind":6,"range":{"start":{"line":12,"character":4},"end":{"line":15,"character":5}},
      "selectionRange":{"start":{"line":12,"character":16},"end":{"line":12,"character":19}}}
   ]}
]}
```

- `workspace/symbol` (fiche 056) : recherche par préfixe sur les symbols
  des sources ouvertes + roots server — la forme booléenne TRUE est
  annoncée :

```json
{"jsonrpc":"2.0","id":23,"method":"workspace/symbol","params":{"query":"Gre"}}
```

### 7.13 Lentilles of code — `textDocument/codeLens` + `codeLens/resolve`

Lentilles à **resolve paresseux** (fiche 058) : la requête initiale rend
des lenses brutes, `codeLens/resolve` achève le comptage. Le comptage
« 0/1 référence » used le balayage **overlay + disk** (index of
words), déclaration EXCLUE (fiche 058).

```json
{"jsonrpc":"2.0","id":24,"method":"textDocument/codeLens","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"}}}
```

```json
{"jsonrpc":"2.0","id":24,"result":[
  {"range":{"start":{"line":8,"character":18},"end":{"line":8,"character":23}}},
  {"range":{"start":{"line":12,"character":16},"end":{"line":12,"character":19}}}
]}
```

Puis :

```json
{"jsonrpc":"2.0","id":25,"method":"codeLens/resolve","params":{
  "range":{"start":{"line":8,"character":18},"end":{"line":8,"character":23}}}}
```

```json
{"jsonrpc":"2.0","id":25,"result":{
  "range":{"start":{"line":8,"character":18},"end":{"line":8,"character":23}},
  "command":{"title":"1 référence","command":""}}}
```

### 7.14 Hiérarchies of types et d'calls (LSP 3.17)

Quatre temps par hiérarchie (étage N7, fiche 018 ; étage N8 pour le
branchement protocol) : `prepare` au caret, puis supertypes/subtypes
(types) ou incoming/outgoing (calls). L'englobant des calls gate son
`contextType`, les targets sont **localisées dans leur source of
DÉCLARATION**.

```json
{"jsonrpc":"2.0","id":26,"method":"textDocument/prepareTypeHierarchy","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":4,"character":13}}}
```

```json
{"jsonrpc":"2.0","id":26,"result":[
  {"name":"Demo","kind":5,"uri":"file:///project/demo/src/demo/Demo.java",
   "range":{"start":{"line":4,"character":0},"end":{"line":16,"character":1}},
   "selectionRange":{"start":{"line":4,"character":13},"end":{"line":4,"character":17}}}
]}
```

Puis `typeHierarchy/supertypes` (rend `java.lang.Object` pour une classe
without superclasse) / `typeHierarchy/subtypes`, et côté calls :
`prepareCallHierarchy` sur `greet`, puis `callHierarchy/incomingCalls`
(les callers — `run` dans notre exemple) / `callHierarchy/outgoingCalls`.

### 7.15 Chaînes of sélection — `textDocument/selectionRange`

Chaînes strictement croissantes (fiche 027/058) : chaque maillon englobe
le précédent — du token to l'expression, le bloc, la méthode, le type.
C'est aussi la base of la **target of formatting à la frappe** (§7.10).

```json
{"jsonrpc":"2.0","id":27,"method":"textDocument/selectionRange","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "positions":[{"line":13,"character":24}]}}
```

```json
{"jsonrpc":"2.0","id":27,"result":[
  {"range":{"start":{"line":13,"character":22},"end":{"line":13,"character":27}},
   "parent":{"range":{"start":{"line":13,"character":22},"end":{"line":13,"character":35}},
     "parent":{"range":{"start":{"line":13,"character":8},"end":{"line":13,"character":35}}}}}
]}
```

(du token `greet` to l'call `greet("monde")` to la déclaration
`var message = greet("monde");` — chaque maillon englobe strictement le
précédent.)

### 7.16 `textDocument/semanticTokens/full` — coloring sémantique (vague V-G)

Annoncé since la vague V-G (ADR 0031 (a) — la capability voyage with sa
**légende**, annoncée ⇔ testée) : le computation parcourt l'tree **RÉSOLU**
du document (résolution complète, jamais masquée — la coloring gate
sur TOUT le file) et rend le vecteur **encodé en deltas relatifs**
(spécification LSP 3.17 : 5 entiers par token — delta of line, delta of
column, length, index du type dans la légende, bitfield des
modifiers). Légende des types : `class`, `interface`, `enum`,
`decorator` (annotations), `method` (déclarations, invocations et
**constructeurs** — miroir V-D2), `property` (fields), `parameter`,
`variable` (locales) ; modifiers : `declaration`, `static`, `final`,
`abstract`.

```json
{"jsonrpc":"2.0","id":28,"result":{"data":[0,6,5,0,1,0,8,7,4,0,…]}}
```

**Pas of delta server** (bound honnête documentée) : `range` n'est pas
servi, le client re-request le vecteur complet à chaque édition — jamais
un delta faux. Document absent ou engine notFound : `data` vide
(I9 — jamais null, jamais d'exception). Latence mesurée au bench : p95
**1 ms** sur le cas doré JVM (target ADR 0031 : < 25 ms — §12).

### 7.17 Organisation des imports (API engine)

L'organisateur d'imports (étage N7, fiche 022) — identification des FQN
à importer since les **bindings**, règles d'exemption (`java.lang`,
même pkg, pkg couvert par un on-demand existing), replacement du
bloc existing par un bloc **trié** — est servi par l'API engine
(`JavaEngine.organizeImports`, §10) ET, since la vague V-D tranche 1,
comme action `source.organizeImports` au fil LSP (§7.22). Exemple
d'emploi en Kotlin :

```kotlin
val proposal = engine.organizeImports(path, source)
proposal?.let {
    // it.fqcn : les imports triés à écrire
    // it.bloc : le bloc « import x.y.Z;\n… » PRÊT À ÉCRIRE
    // it.startReplacement / it.endReplacement : les offsets du bloc
    // existing à remplacer dans la source
}
```

### 7.18 Projet Android — classes light, référentiel, interop Kotlin (vague V-B)

Le engine connaît le project Android **without Gradle ni build** (ADR
0020/0021/0022, décisions D2/D3/D6) :

- **Contrat Android** (`ContractAndroidEngine`) : two producteurs, un
  contract. L'hôte pose celui of la sync (overload
  `CompilationEnvironment.replaceContextModule(…, projectAndroid)` —
  la sync PRIME) ; sinon le engine le **dérive du disk**
  (`build.gradle(.kts)` KTS/Groovy tolérant + manifest + `res/` par
  convention). Correspondance des fields with `ModuleLsp.android` du
  modèle v11 : `namespace`, `applicationId`, `minSdk`, `targetSdk`,
  `compileSdk`, `directoriesRes`, `manifest`, `viewBinding`, `dataBinding`,
  `buildConfig`, `nonTransitiveRClass`, `nonFinalResIds`, `resValues`,
  `buildConfigFields`.
- **Classes light** (order of fallback : sources → synthétiques → jars →
  jrt → stubs ; la source générée réelle PRIME toujours) : `R` +
  imbriquées, `BuildConfig` (si `buildFeatures.buildConfig`),
  `<ns>.databinding.*Binding` + `BR` — résolus, complétés, décompilables
  (aperçu API) et navigables to le XML déclarant (`R.layout.x`,
  `R.id.x`, `R.string.x`, `R.styleable.X_a`, `binding.textTitre` →
  `@+id/text_titre`).
- **MAJ ciblée des ressources** : un `didChange` d'un document `.xml`
  rafraîchit le référentiel du module (re-scan du SEUL file) et
  invalid les diagnostics mis en mémoire — les fields of `R` suivent
  l'édition du layout.
- **Interop Kotlin** : les déclarations publiques `.kt` of first
  level (classes/objets/énum) et les facades `*Kt` (fonctions et
  propriétés top-level à signature certaine) résolvent et se complètent
  since Java — aperçu honnête (API seule), navigation to le `.kt`.
- **Drapeaux of fallback** (propriétés système) :
  `jo.codeide.lsp.java.androidproject.derivation.disabled`,
  `jo.codeide.lsp.java.androidproject.classelegere.disabled`,
  `jo.codeide.lsp.java.interoperabilite.kotlin.disabled`.
- Sondes engine : `contractAndroid()`, `aClassesLegereAndroid()`,
  `classesLegereAndroid()`, `declarationsKotlin()`,
  `generatedRessources()`, `refreshFileXml(path)`.
- **Retrait (v1.4.0, décision D6)** : `JavaEngine.declasserDatabinding`
  n'existe plus — l'import `.databinding` RÉSOUT before build (fiche 051
  amendée « couvert par résolution »).

### 7.19 Double-buffer et époques of l'environment (vague V-F1)

**Ce que voit le client pendant et après une sync Gradle** (replacement
effectif of context — roots, classpath, level ou contract Android) :

1. **Pendant la reconstruction** (l'appareil y paie 11–12 s, la JVM des
   tests ~0,3 s) : **nothing ne se fige**. L'old engine CONTINUE of servir
   all les requêtes — c'est l'époque VIVANTE jusqu'au swap ; les
   diagnostics of cette fenêtre reflètent légitimement l'ANCIEN classpath
   (le même comportement que la fenêtre of sync d'Android Studio, without le
   figage).
2. **Au swap** (atomique, dès que le engine neuf est built et
   réchauffé) : les documents OUVERTS du module sont **REPUBLIÉS** sur
   l'époque neuve — les faux « cannot be resolved » s'effacent SANS
   attendre la frappe suivante (le client peut donc recevoir plusieurs
   `publishDiagnostics` par document autour d'une sync : comportement LSP
   standard, la dernière publication fait foi).
3. **Requêtes en vol au moment du swap** : elles sont **REJOUÉES** sur
   l'époque current (« 0 réponse périmée ») — la réponse livrée reflète
   toujours l'époque vivante au moment of la livraison ; les boucles
   longues (collecte of complétion, balayage d'usages) sont COUPÉES puis
   rejouées plutôt que solvées pour nothing (annulation fine coopérative).

**Repli documenté** : la propriété système
`jo.codeide.lsp.java.doubletampon.disabled=true` rétablit le comportement
d'before V-F1 — dispose immédiat et synchrone du engine à chaque sync (la
requête suivante paie la reconstruction froide, le figage revient) ; le
protocol d'époque (rejeu des réponses périmées) reste active dans les DEUX
régimes. Bounds d'honnêteté du rejeu : 3 résultats périmés puis livraison
du last (clause miroir des documents), 8 cuts puis error franche
sub churn of syncs soutenu.

### 7.20 Concurrence, inspections et lint Android (vagues V-F2/V-C1/V-C2)

**Verrous par périmètre (V-F2 — ADR 0029 phase 2)** : le moniteur
d'instance history du engine est remplacé par des verrous NOMMÉS, with
un order global documenté (orchestration → compilation → services →
feuilles). Ce que voit le client :

- la **frappe ne se met plus derrière le travail des others files** :
  un hit of mémo of diagnose, une complétion CHAUDE (probe sur l'tree du
  cache) ou un hover servi since le cache répondent PENDANT la diagnose
  d'un other file du module (bench of charge : complétion p95 33 ms
  concurrent vs 43 ms séquentiel) ;
- les **balayages longs** (usages, rename project) ne tiennent plus le
  périmètre compilation pendant leurs reads disk — chaque résolution
  of candidate reprend le lock individuellement ;
- **two modules vivent en parallèle complet** (isolation lot E intacte).

Replis documentés : l'scheduler (fiche 048 amendée) est un POOL
plafonné — `jo.codeide.lsp.java.scheduler.workers=1` rétablit le
worker unique d'before V-F2 (jamais two tâches du même file en vol
dans all les régimes) ; les verrous par périmètre sont un refactor
conservant la sémantique (aucun drapeau : le fallback est le revert du
commit). La métrique CI « comptage `synchronized(` < 6 » est portée par
`LocksPerimetreTest` (value mesurée : 0).

**Inspections (V-C1 — ADR 0023)** : la couche IDE au-dessus du
compiler — 8 inspections pilotes (StringEquality, IgnoreResultOfCall
`@CheckResult`, RedundantCast, EqualsHashCode appareillés,
SizeReplaceableByIsEmpty, StaticFieldReferenceOnSubclass,
WrongPackageStatement, FormatString). Règle ADR 0013 inchangée : **le
rouge n'a qu'une source (ecj)** — les inspections ajoutent des
Warning/Info, JAMAIS une error ; leur provenance est transportée par le
field `source` du diagnostic (`"inspection"` / `"lint"` — filtrage et
rendered côté hôte, relatedInformation en V-G). Suppressions :
`@SuppressWarnings("id")` (portée = déclaration entière), `//noinspection
id` (line current ou précédente), tokens javac alignés quand ils
existent. Les signals survivent à la frappe confinée (porting des body
masqués — équivalence P1 éprouvée). Repli :
`jo.codeide.lsp.java.inspections.disabled=true` (result au rouge ecj
seul).

**Lint Android (V-C2 — ADR 0024)** : contrôles à value Java,
mono-file, provenance `"lint"`, Warning LSP par défaut — NewApi
signale du code VALIDE en compilation mais cassé à l'exécution sur
minSdk. Livrés : **NewApi** (with les échappatoires `@RequiresApi(n)` /
`@TargetApi(n)` et guards `Build.VERSION.SDK_INT >= n`),
**InlinedApi**, **ObsoleteSdkInt**, **MissingSuperCall** (fix
`super.x();` suggéré dans le message), **SetTextI18n**. Suppression :
`@SuppressLint("NewApi")` (values scalaires ou tableaux). La base
`api-versions.xml` du SDK (≈ 5,5 Mo, jamais committée) se prépare par
`bash lsp-java/scripts/prepare-base-api.sh` et se pose via
`-Djo.codeide.lsp.java.lint.baseapi=<path>` ; **fallback honnête** : without
base ou without contract Android (minSdk inconnu), les contrôles of level
d'API restent MUETS — jamais un faux silence non plus : la présence of
la base est observable (`BaseApiAndroid.available()`), et la passe lint
se tait sur une unité portant une error of résolution (guard du circuit
annotator of la référence).

### 7.21 Complétion smart, typedef, R.*, second call, chaîne, statement (vague V-C3)

**Smart — filtrage gradué par type attendu** (ADR 0026 (a), fiches C-03) :
aux positions où un type attendu est calculable par les **bindings ecj**
(assignment, initialiseur, argument d'call — union des overloads **à
l'arité of l'call**, `return`, ternary, lambda, allocation, cast), les
candidates **type-compatibles remontent**, les others **descendent** —
**jamais cachés** (la list plafonnée à 120 et le filtrage par préfixe
restent intacts, le total réel voyage toujours). La dimension rejoint la
chaîne D8 (`ScorerCompatibility`, 2ᵉ dimension) et le weight RPC packé —
capability **`x-codeide.completionRanking` v2** (§8).

**Typedef `@IntDef`/`@StringDef`** (fiche C-04) : les constantes
AUTORISÉES sont proposées **en tête** aux positions argument annoté,
assignment of field annoté et label of `switch` — même non importées :
l'élément simple gate une édition `import static …;`, l'élément qualifié
s'insère sub sa forme qualifiée (insertion **compilable**, P6). Les names
sont lus dans la **source déclarante** : un typedef déclaré dans un type
**binary** (androidx en AAR) reste muet — les names ne vivent pas dans le
`.class` (même contrainte que la référence).

**Littéraux `R.*`** (B11) : le caret **dans un littéral of chaîne**
occupant un argument annoté `@…Res` (21 annotations mappées) propose les
**names of ressources** du référentiel (ADR 0020) — kind
`LITTÉRAL_RESSOURCE`, insertion du name, détail `R.<type>.<name>`. Sans
annotation ou without référentiel : list vide honnête (comme before V-C3).

**Second call** (fiche C-08) : counter d'invocation par (document,
kind, ancre, **préfixe**) côté server — un change of préfixe **rouvre
le context**. **2ᵉ call** : les members **inaccessibles** (JLS 6.6 —
éprouvés dès le 1ᵉʳ call, ils n'y figurent plus) s'ajoutent **marqués**
(`data.marker = "inaccessible"`) et **derrière** les accessibles ;
les members **static importables** (imports explicits + pkg current +
panneau java.lang borné, énumération mémoïsée) portent une édition
`import static …;`. **3ᵉ call** : types du **project entier** par l'index
of names partagé (CIDX), import automatique — engine without index : nothing
d'ajouté (honnête).

**Chaîne** (ADR 0026 (b)) : quand NONE candidate direct type-compatible ne
survit au préfixe, les méthodes du récepteur **retournant le type attendu
en two jumps** sont proposées (`w.builder().text()`) — budgets bornés
(40 méthodes au first level, 12 items).

**Statement completion** (ADR 0026 (c) — le geste Ctrl+Shift+Enter) :
`JavaEngine.completerInstruction` et l'extension expérimentale
`textDocument/statementCompletion` (§9.4) équilibrent l'instruction au
caret — littéral opened refermé, lists refermées, argument of secours
après virgule traînante, `;` final (ou bloc ` {` d'un word-clé of
contrôle). **Purement lexicale** : servie dans all les régimes, aucun
lock ; nothing à compléter → null (jamais d'édition vide).

**Stats locales opt-in** (G-018) : `CounterUsage` à **fenêtre
glissante** (30 jours, 16 horodatages par libellé, clock injectée,
file local purgable — l'old format `label=fréquence` est ignoré au
chargement), branché en peseur D9 of la chaîne standard : passer le
counter à la construction du engine (`null` par défaut — vie privée) et
noter les sélections par `JavaEngine.noterSelectionCompletion`. Le ML
local reste **rejeté** en v1 (ADR 0026 : gain/cost défavorable without logs
massifs).

**Mémoïsation des members binaries** (reste consigné du PV 1.6.0) : les
members des types **jrt/jar** se mémoïsent par identité of binding (les
sources bougent à l'édition, elles ne s'y mémoïsent pas) ; les levels
d'accès sont consignés dans le mémo — l'épreuve d'accessibilité reste par
context. Verrou d'état **nommé** (le comptage `synchronized(` du module
reste 0, target ADR 0010 < 6).

**Mots-clés of tête of déclaration** (décision D7 — G-024/M1, l'écart
consigné ECARTS-SERVEUR M1) : `extends`/`implements`/`permits` sont
proposés **pendant leur frappe** en tête of déclaration, **fusionnés**
aux stubs d'override of la hiérarchie du type en cours (fiche 007
amendée). Borne : une tête **locale** (classe déclarée dans un body of
méthode) reste un artefact of recovery d'ecj (words-clés non proposés).

### 7.22 Actions of code étendues et complément lint (vagues V-D/V-C2 suite)

**`source.organizeImports` exposé** (M3 — G-020, ADR 0027 (b)) : le fil
`codeAction` sert l'action « Organiser les imports » quand le `only` of
la requête request `source` ou `source.organizeImports` (égalité ou
**préfixe hiérarchique** LSP 3.17 — `source.generate` ne répond PAS à un
`only` = `source.organizeImports`). L'édition unique remplace la range
du bloc d'imports par le bloc **trié** of l'API engine existing (fiche
022) ; `codeActionKinds` annonce désormais `quickfix`, `source`,
`source.organizeImports`, `source.generate`, `refactor`,
`refactor.extract`, `refactor.rewrite`.

**Génération of code — 6 capacités** (G-015, ADR 0027 (d)) : au caret
**sur un field** → getter (préfixe `is` pour `boolean`), setter (jamais
sur `final`), ou le couple ; au caret **sur le name d'un type** →
constructor assignant les fields d'instance, `equals()`/`hashCode()`
(`java.util.Objects` ; `==` sur primitifs, `deepEquals` sur tableaux ;
non servis si déjà déclarés), `toString()` ; dans un type **incomplet**
→ un stub « Implémenter « x(…) » » par méthode abstract missing
(`@Override`, value of result par défaut, `// TODO : implémenter`,
list bornée à 8). Kinds `source.generate.*` ; déclenchement **ciblé**
(miroir of la référence : l'ampoule ne s'allume que là où le geste a du
sens).

**`codeAction/resolve`** (ADR 0027 (f)) : `resolveProvider` annoncé ;
les **générateurs voyagent différés** — la list ne gate que `data`
(`key` + `arguments` + `uri`), les éditions se recalculent
**déterministement** au resolve (même source → mêmes éditions). Les
intents légères restent EAGER.

**Intentions without diagnostic** (G-014, ADR 0027 (c) — ampoule jaune) :
`if/else` **symétrique** (two `return`) → ternary ; littéral au caret
→ **extraction of constante** (`private static final`, name
`CONSTANTE_42`/`CHAINE_<préfixe>`, refusal honnête des names trop pauvres) ;
lambda à récepteur identitaire (`s -> s.length()`) → **référence of
méthode** (`String::length` — name simple pour `java.lang`, sinon qualifié
compilable) ; déclaration locale → **`var` ↔ type explicite** (uniquement
si le type déclaré ÉGALE le type résolu of l'initializer : un
`Object x = "a"` ne change jamais of sémantique). Kinds
`refactor.rewrite` / `refactor.extract`.

**Familles ecj étendues** (G-014, ADR 0027 (a)) : la table ID→famille
covers **+7 IDs** (extraits du jar ecj 3.40.0, jamais codés of mémoire) :
`AbstractMethodMustBeImplemented` (et ses two variants) → **stubs**
(génération par bindings, arguments structurés du diagnostic) ;
`MethodRequiresBody` → insertion d'un body qui **jette** (compilable
pour all type of result) ; `VoidMethodReturnsValue` → removal of
l'instruction of result **entière** ; `ConflictingImport`/`DuplicateImport`
(collision d'imports) → removal of la line ; **cast redondant** → le
signal of l'inspection V-C1 « RedundantCast » (code nommé — alias
`fromCode`, l'ID numérique guard la priorité) gate le retrait du cast.
Le balayage P5 covers l'set exposé (7 fixtures, 0 violation).

**Complément of catalog lint** (ADR 0024, G-011) : quatre contrôles of
plus, mono-file, Warning LSP, `@SuppressLint`, guard « error of
résolution = silence » — **Range** : `@IntRange`/`@FloatRange`/`@Size`
éprouvés sur les arguments **constants** et les results annotés (la
taille des littéraux of chaîne et le cardinal des initialisateurs pour
`@Size`) ; **ResourceType** : famille réelle `R.<famille>.x` ou name
annoté `@…Res` contre la famille attendue du paramètre (l'entier
ordinaire n'est jamais signalé) ; **CommitPrefEdits** : `edit()` without
`commit()`/`apply()` (locales et chaînes nues, évasions silencieuses) ;
**Recycle** : `TypedArray`/`VelocityTracker` obtenus without `recycle()`
(try-with-resources exempté). Le catalog passe à **15 contrôles**
(8 inspections + 7 lint).

**Segment compact of la base API** (ADR 0024) : `api-versions.xml` se
compile en segment binary **CLBA v1** (gzip) —
`lsp-java/scripts/prepare-base-api.sh` appelle `OutilSegmentBaseApi` quand le jar
du engine est available (`lsp-java/engine/build/libs/` ou `JAR_BASE_API`) ; le
loader lit `<base>.seg` **en priorité** sur le xml (ou la propriété
désigne le `.seg` directement), un segment corrompu **retombe** sur le
xml. Re-compilable **bit-à-bit** (fingerprints SHA-256 consignées par
l'outil). Restes : mode global différé (UnusedResources), measure of la
taille sur la vraie base en CI/appareil.

### 7.23 Refactorings lourds : extractions, inline, safe delete (vague V-D tranche 2)

**Extractions sur SÉLECTION** (ADR 0027 (e) — kinds `refactor.extract.variable`,
`refactor.extract.constant`, `refactor.extract.function`) : une sélection qui
covers une EXPRESSION sert l'extraction of variable (`Type name = <expr>;`
insérée au **début of line** of l'instruction of bloc porteuse, sélection
remacée par le name — heuristique of nommage par type : `nombre`, `text`,
`drapeau`…, suffix anti-collision contre les locales, les fields et all
identifiant lu of la méthode), of constante (`private static final` en tête
des members du type, name `CONSTANTE_…`/`CHAINE_…`, littéraux et binaries of
littéraux seulement) et of méthode (**l'call remplace l'expression SUR
PLACE** — l'order d'évaluation est préservé, les locales lues deviennent des
paramètres dans l'order of première read). Une sélection qui covers
**exactement une range contiguë d'instructions d'un même bloc** sert
l'extraction of méthode « instructions » (heuristiques §A5 of la référence :
**une output au plus**, les locales lues before toute écriture deviennent des
paramètres, celles écrites before toute read sont **déclarées dans la
méthode extracted**, `return`/`break`/`continue` dans la sélection = refusal
honnête). Une sélection paresseuse — opérande of `&&`/`||`, branche of
ternary, condition of loop, `assert`, body of lambda — ne propose PAS
l'extraction of variable (R1 : refusal honnête plutôt que transformation
fausse). Tous DIFFÉRÉS : la list ne gate que clé + positions.

**Inline** (kinds `refactor.inline.variable`, `refactor.inline.constant`) :
au caret sur une locale initialisée — chaque READ est remplacée par
l'initializer (parenthésé pour les binaries/ternaires/unaires, lines
repliées), la déclaration est supprimée ; une locale **réaffectée** ne
s'inline jamais, un initializer à effets ne s'inline qu'à usage **unique**
(une lambda qui l'used compte comme différée). Au caret sur un field
`static final` à initializer **constant** — les usages du **file
current** sont remplacés par la value (référence **ENTIÈRE** pour les
qualifiées : `demo.Main.MAX` devient `42` ; value négative parenthésée) ; un
usage hors du file closed la gate honnêtement (le multi-files suit la
tranche 3 with change signature).

**Safe delete** (kind `refactor.rewrite.delete`) : au caret sur une
déclaration (locale, field, méthode, constructor, type). La DÉTECTION des
usages est **multi-files** (socle ADR 0028, exhaustive par clé of
binding) ; la **SUPPRESSION** est mono-file (la déclaration vit toujours
dans le file current). L'API engine `removalSure(path, source,
offset)` rend le verdict complet — `usagesBlocking` (l'oracle : un usage
closed la gate), `edits` (null ssi bloqué), `patternRefusal` (`override` :
la clé d'usages ne suit pas la hiérarchie — tranche 3 ; `paramètre` :
change signature — tranche 3). Le client LSP voit l'action au caret, la
guard se paie au **resolve** (ADR 0027 (f) : nothing d'eager) — un usage
bloquant laisse l'action without édition (refusal honnête), `references` montre
les coupables.

**Socle usages étendu** (V-D2, mesuré) : les sites `new X(…)` comptent pour
la **méthode constructor** (le binding d'une allocation EST le
`MethodBinding` du constructor — son sélecteur LISIBLE est le name du type,
le sélecteur raw `<init>` n'existe pas dans le text source), les
références of méthode `X::m` comptent pour la **méthode visée**
(`getExactMethod` — les non exactes restent hors mapping). Le
symbol au caret identifie désormais les **constructeurs** (clé MÉTHODE au
name du type) et l'égalité d'étendue of la fenêtre « +120 » d'une tête of
méthode laisse passer le **last** candidate (mesuré : des méthodes
rapprochées volaient le caret of la suivante). `codeActionKinds` annonce
les formes précises `refactor.extract.variable/constant/function`,
`refactor.inline.variable/constant` et `refactor.rewrite.delete`
(consommables par préfixe hiérarchique).

Restent (tranche 3) : change signature (graphe d'callers CIDX), rename of
ressource (G-028), création of field sur UndefinedField, removal
hiérarchique (override), inline multi-files — **TOUT LIVRÉ en §7.24**.

### 7.24 Change signature, removal hiérarchique, inline multi-files, création of field, rename of ressource (vague V-D tranche 3)

**Change signature — removal of paramètre** (kind
`refactor.rewrite.signature`, DIFFÉRÉ) : au caret sur le name d'un paramètre
NON utilisé, NON varargs, d'une méthode HORS hiérarchie d'overrides (les
guards locales, peu coûteuses, se paient à la list) ; au **resolve**, la
signature perd le paramètre ET le **graphe des callers** multi-files
perd l'argument au rank — les envois `m(…)`, les sites `new X(…)` et les
calls explicites `this(…)`/`super(…)` (socle ADR 0028, candidates of
l'index of words). Le re-partage des virgules est exact : le paramètre of
TÊTE emmène sa virgule suivante, le TERMINAL part since la end du
précédent (`m(a, b)` removed `, b`, jamais un `a,` orphelin), l'argument
SEUL part without virgule (`m()`). L'oracle engine `changeSignatureSure`
gate le `patternRefusal` — `used` (lu dans le body : sa removal
casserait la compilation), `varargs` (le rank d'un argument ne se sait pas
à l'call), `hierarchy` (override : la famille hiérarchique suit),
`referenceMethode` (un `X::m` fixe la forme) — le nombre d'callers et
les éditions PAR FICHIER. Le resolve sert la forme **multi-URI** (map
file → éditions, convention `file://` du rename N5).

**Suppression hiérarchique** (kind `refactor.rewrite.delete`, title
« Supprimer … et sa hiérarchie », servie au caret d'une méthode qui
OUTREPASSE un supertype) : la chaîne d'overrides **ENTIÈRE** est calculée
au resolve — la outrépassée par **bindings**, les outrépassantes par
**balayage des sources** (closing transitive des sub-types). La guard
d'usages est par **maillon** (chacun gate sa clé) : un site d'call hors
chaîne CLOSED la gate, les calls INTERNES à la chaîne disparaissent with
elle. L'oracle `removalHierarchicalSure` rend la chaîne
(`members` : path + bounds), les `blocking` et les éditions par
file. Corollaire (guard V-D3) : le safe delete SIMPLE refused désormais
`hierarchy` quand un **sub-type** outrepasse la target (la clé d'usages
ne suit pas la hiérarchie descendante — un maillon orphelin ne compile
pas) ; au caret d'une méthode simplement OUTREPASSÉE, l'action simple est
servie mais son resolve refused with le pattern, la variant hiérarchique
reste accessible à l'hôte par l'oracle.

**Inline of constante MULTI-FICHIERS** (kind `refactor.inline.constant`,
clé `refactor.mettreEnLigneConstanteProjet`) : la guard mono-file of la
tranche 2 est LEVÉE — chaque read du field `static final` à
initializer constant, dans **all les files du project** (clé of
field, candidates of l'index of words), reçoit la value (référence
qualifiée remplacée ENTIÈRE, value négative parenthésée) ; la
DÉCLARATION quitte son file.

**Création of field sur UndefinedField** (kind `quickfix.create.field`,
DIFFÉRÉ) : au caret d'un diagnostic « The field T.foo is undefined »
(`this.foo = …`, `x.foo` où le type of `x` est résolu), la déclaration
`<visibilité> Type foo = <défaut>;` naît en tête des members du type
DÉCLARANT — le récepteur peut mener dans un **AUTRE file** (le
WorkspaceEdit multi-URI du resolve) ; le TYPE est inféré par **bindings**
of la value affectée (`this.foo = 3` → `int`), la VISIBILITÉ suit la
portée (`private` dans le type current, package/public sinon — un field
`private` écrit since un other type ne compile pas), la value par
défaut est compilable (`false`/`0`/`null`). Récepteur of type BINAIRE
(`android.jar`, jrt) : refusal honnête — jamais of field dans `java.lang`.

**Renommage of ressource** (G-028, `textDocument/rename`) : au caret sur
le segment `<name>` d'une référence `R.<type>.<name>` (bindings des classes
light — le type R départage les homonymes : `R.string.x` n'est jamais
`R.layout.x`), le rename propage dans le **code Java** (chaque
référence, même qualifiée `demo.R.string.x`) et dans les **XML du
module** : la DÉCLARATION (`name="…"` des `values*`, y compris les
configurations `values-fr`…), les RÉFÉRENCES `@<type>/…`,
`@+<type>/…` (déclaration inline des ids), `?<type>/…` (attributes of
thème) et les expressions `R.<type>.<name>` du **data binding**. Refus
honnêtes : ressource-**FICHIER** (`layout`, `drawable`… — le name vit dans
le name du file, le rename of file appartient au client LSP
`RenameFile`), **styleable** (l'attribute appartient à la structure du
`declare-styleable`). Collisions typées (`conflictsRessource`) :
identifiant invalid (le name devient un field Java), name déjà pris du
MÊME type (le référentiel est la source of vérité). `prepareRename`
sert le placeholder exact ; les formes négociées `changes`/
`documentChanges` couvrent les files Java ET XML.

**Kinds et protocol** : `codeActionKinds` ajoute
`refactor.rewrite.signature` (prolongement hiérarchique of
`refactor.rewrite`, consommable K2 par préfixe) ; `codeAction/resolve`
sert la forme multi-URI — les éditions par file deviennent une map
URI → éditions (le document current sub SON URI, les others sub
`file://<path>`, convention du rename N5).

### 7.25 V-F final — budgets d'bytes, onTrimMemory, range priority (vagues V-F3/V-F4)

**Budgets d'bytes (V-F3 — ADR 0029 phase 3, exécution of l'ADR 0011
point 2)**. Deux caches gagnent une bound en **bytes estimés** (le tas
réel reste l'affaire du bench mémoire, R5) :

- le **cache of parse** (arbres résolus) : coût estimé par entrée =
  source retained × facteur d'tree **estimé** (×6, gestion) + enveloppe ;
  budget par défaut **8 Mio** (généreux devant le régime typique 8
  entrées ≈ 800 Ko of l'audit ADR 0011 — il ne mord que sur les files
  GÉANTS) ; éviction **LRU** au-delà du budget, EN PLUS of la bound en
  entrées. **Garde anti-cyclage** : l'entrée la plus récente est
  TOUJOURS retained — un file unique plus big que le budget vit seul
  jusqu'à la suivante, jamais of put/éviction en loop ;
- le **mémo of location** (verdicts fqcn → jar) : les verdicts
  ne périment jamais par conception (fiche 024) ; budget par défaut
  **2 Mio**, les **NÉGATIFS sont évincés d'abord** (un re-probe honnête
  re-probe les tables centrales, le verdict rendered reste EXACT), et si le
  budget reste dépassé le mémo est vidé ENTIÈREMENT (rare, documenté).
  Les contrats observables of la fiche 024 sont INCHANGÉS — seul le
  COÛT du re-probe revient.

Kill-switch commun :
`jo.codeide.lsp.java.memory.budgets.disabled=true` rétablit les bounds
d'before V-F3 (budget infini).

**Shim `onTrimMemory` (V-F3 — ADR 0029 phase 3, exécution of l'ADR 0011
point 5)**. L'hôte Android relaie
`ComponentCallbacks2.onTrimMemory(level)` to
`JavaEngine.pressureMemory(level)` **with le même entier** (les
constants `LevelsPressureMemory` sont le miroir exact of la
plateforme — identité, pas traduction) ; le relais multi-modules
`CompilationEnvironment.pressureMemory(level)` touche TOUS les
engines live et rend un **report chiffré** (`ReportPressureMemory`
: entrées of parse libérées, mémos of diagnose, négatifs of
location, libération intégrale oui/non — journalisable côté hôte).
Politique cumulative :

| Niveaux reçus | Ce qui est libéré |
|---|---|
| `RUNNING_MODERATE/LOW/CRITICAL` (5/10/15), `UI_HIDDEN` (20) | les arbres RÉSOLUS du cache of parse seuls (le mémo of diagnose reste — la frappe reste servie au path chaud) |
| `BACKGROUND` (40), `MODERATE` (60) | + les MÉMOS of diagnose et les NÉGATIFS of location (les positifs gardent leurs handles) |
| `COMPLETE` (80) | libération INTÉGRALE (`dispose` drainé par le lock of compilation — le engine reste utilisable, all se reconstruit paresseusement) |

Un level UNKNOWN reste servi without exception (< 20 → traitement doux,
≥ 80 → libération intégrale). Le signal ne paie JAMAIS la construction
of l'environment of names (jrt/jars). Kill-switch :
`jo.codeide.lsp.java.memory.ontrim.disabled=true` rend le shim
inopérant (report « nothing libéré »).

**TextRange priority (V-F4 — ADR 0029 phase 4, « zone visible d'abord »)**.
La notification maison `$/codeide/rangeVisible` (§9.5) déclare la zone
of CHAQUE document réellement affichée ; quand une passe à venir serait
COMPLÈTE (probe `serviraitPasseComplete` — opening of large file,
édition structurelle) et que le document dépasse
`JavaEngine.THRESHOLD_PRIORITY` (16 000 caractères ≈ 500 lines), le
publisher publie DEUX times dans le MÊME tir : la passe **PRIORITAIRE**
d'abord (le body VISIBLE intact + all le hors-body — masquage
isomorphe au diagnose fast, fiche 014 ; partielle ASSUMÉE), la passe
COMPLÈTE ensuite — **elle fait foi** (fil unique : l'order d'arrivée au
client est garanti, le client rend la dernière reçue). La passe
priority est **PURE** : elle n'écrit NI mémo NI cache of parse (un
diagnostic partiel ne devient jamais la source of porting d'une passe
fast suivante). Refus honnêtes (null → publication complète
directement) : file sub le threshold, braces déséquilibrées, offset
visible hors of all body, moins of two body, régime non plein. Un
client SANS notification guard le comportement d'before V-F4 **à
l'identique** (une salve = une publication, contrats du cahier intacts).
Kill-switch : `jo.codeide.lsp.java.plageprioritaire.disabled=true`.

**Incrémentalité (V-F5 — report honnête)** : non livrée — conditionnée à
l'ADR 0017 (b) (artefacts JetBrains java-syntax, décision D4 non
tranchée par le propriétaire) ; le critère useful (« la frappe ne paie
pas la re-résolution complète ») est déjà tenu par le diagnose fast
(fiche 014 — frappe confinée, p50 mesuré au bench). La V-F est COMPLÈTE
au sens du plan 04 (phases 1–4 livrées, phase 5 reportée motivée).

### 7.26 V-G — surface protocol : progression, diagnostics enrichis, willRenameFiles, resolve réel (vague V-G)

**Progression d'indexation (ADR 0031 (c), écart G-032)**. Juste après
`initialized`, un fil of démon (`lspjava-indexation`)
**préchauffe** l'index of words du engine par défaut — la construction
froide est payée au moment le plus creux of la session (aucune requête
en vol ; value PROPRE : la première requête d'usages/rename ne paie
plus le cold). Si le client a annoncé `window.workDoneProgress`, le
server ouvre un token `codeide-indexation-*` et envoie
`begin`/`report`/`end` — title « Indexation des sources », pourcentage
RÉEL (les `report` suivent les files effectivement lexés, throttlés
à ~50), `end` TOUJOURS envoyé (le token ne fuit jamais, même sur
exception). Sans la capability : préchauffage silencieux (aucun bruit).
Kill-switch : `jo.codeide.lsp.java.progression.disabled=true` cut le
fil entier.

**Diagnostics enrichis (ADR 0031 (e))**. Chaque diagnostic publié gate
désormais un field `data` **machine-readable** :
`{"provenance": "ecj" | "inspection" | "lint", "code": "<ID nu>"}` — un
client filter ou groupe SANS parser le code préfixé humain (miroir du
field source engine, ADR 0025). `relatedInformation` : le link
« requis par X » of l'enrichissement hiérarchique (fiche 019 — la clause
`extends` exigeante d'un supertype absent du classpath) devient une
location CLIQUABLE dans le document holder. `codeDescription.href`
n'est PAS livré (aucun consumer identifié — écart documenté, la
matrice suit).

**Renommage of file (ADR 0031 (d), écart G-022)**.
`workspace/willRenameFiles` (annoncé via
`workspace.fileOperations.willRename` sur `**/*.java`) : le geste
« renommer / déplacer un `.java` » of l'tree éditeur reçoit, AVANT le
rename effectif, les éditions qui gardent le project cohérent — la
**déclaration of pkg** du file déplacé (le FQCN change) et les
**imports** of ses holders (`import demo.A;`, `import demo.A.Imbrique;`,
`import static demo.A.FIELD;` — le segment FQCN seul est réécrit). La
source fraîche of chaque holder : le TAMPON OPENED si le document
l'est, le DISQUE sinon. Réponse TOUJOURS un `WorkspaceEdit` (vide
honnête si nothing à ajuster — rename conservant le FQCN, file hors
roots). Périmètre honnête : les usages qualifiés complets SANS import
(`demo.A a = …`) ne sont PAS réécrits (le cas doré of la décision est
« package + imports »). `didRenameFiles` (annoncé aussi) invalid la
présence source et l'index of words — le FQCN a changé.

**`completionItem/resolve` réel (ADR 0031 (f), écart G-021)**. Le server
annonce `resolveProvider: true`. La négociation décide : SI le client
annonce `textDocument.completion.completionItem.resolveSupport`, les
items à auto-import perdent leur édition d'import à la list (les
snippets restent) et portent `data.importFqn`/`importStatique`/`uri` —
le **resolve of l'item choisi** recalcule l'insertion sur le TEXT
COURANT (miroir exact des règles fiche 029 : déjà importé exact ou
`.*`, `java.lang`, pkg current, type imbriqué `$` → AUCUNE édition ;
sinon insertion après le DERNIER import, sinon après `package`, sinon au
début) — un seul computation au lieu of N, jamais derrière une compilation en
vol (balayage purement lexical). SANS l'annonce : la list reste
complète d'before V-G, NONE change. Le resolve d'un item without FQCN
différé le rend TEL QUEL (jamais d'édition fabriquée).

**Registry client K2 (ADR 0031 (g))** : `lsp-java/docs/REGISTRE-CLIENT-K2.md` —
le document VIVANT des capacités servies non consommées (l'héritage) et
des new par vague ; prêt à devenir le prompt d'exécution
`cel-lsp`/`code-editor`.

### 7.27 Complément of catalog : ajout/réordonnancement of paramètres, rename since un XML, link of documentation lint (v1.12.0)

Le reste consigné du PV V-D3 et le balance (e) of V-G, en PR unitaires
(ADR 0032).

**Ajouter les paramètres manquants (quickfix, ID-FIRST)** — sur un
call qui passe PLUS d'arguments que la signature n'en prend
(`computation(3, "x", 4L)` sur `computation(int)` ; `new Main(1, "y")` sur
`Main(int)`) :

```java
// AVANT — l'call fautif :
int computation(int a) { return a * 2; }
int call() { return computation(3, "x", 4L); }        // ← le quickfix ici

// APRÈS l'application (action différée, éditions au resolve) :
int computation(int a, String text, long nombre) { return a * 2; }
int call() { return computation(3, "x", 4L); }        // inchangé (il gate déjà les futurs paramètres)
// chaque AUTRE caller of l'old arité reçoit la value PAR DÉFAUT :
// m.computation(4)  →  m.computation(4, null, 0)
```

Les paramètres ajoutés sont typés par les types RÉSOLUS des arguments
excédentaires (FQN shortcuts + import dans le file déclarant),
nommés par l'heuristique par type (`text`, `nombre`…) with
anti-collision (params, locales du body, fields). Refus honnêtes
motivés : pur mismatch of types, littéral `null`, déclarant binary
(SDK), overload (plusieurs méthodes du même sélecteur), constructor
synthétique, varargs, hiérarchie d'overrides, référence `X::m`.

**Déplacer un paramètre (refactor.rewrite.signature)** — au caret d'un
paramètre, « Déplacer le paramètre « x » to la left/right » : les
fragments of la signature s'échangent et CHAQUE caller échange ses
arguments aux mêmes ranks (la link expression↔paramètre est
préservée — `(int a, String b)` → `(String b, int a)` et
`m(1, "x")` → `m("x", 1)`). Le paramètre peut être UTILISÉ (il se
déplace with ses reads). Refus : bound, hiérarchie, frontière
varargs, overload (risque of bascule of résolution), `X::m`,
caller incomplet.

**Renommer une ressource DEPUIS un XML** — `prepareRename`/`rename`
fonctionnent sur un document XML du module : le caret sur
`@string/bonjour` (ou `@+id/…`, `?attr/…`, `R.string.…` du data
binding, ou la value `name="bonjour"` d'une déclaration values) rend
le placeholder exact et propage le rename au code Java ET aux XML du
module — le document XML current est servi since son buffer opened
(fait foi, même non sauvegardé). Refus et collisions identiques au
rename since le code Java (ressource-file, styleable, inconnu ;
identifiant invalid, name déjà pris). Un document XML opened ne publie
JAMAIS of diagnostics Java.

**Lien of documentation des contrôles lint (codeDescription.href)** —
chaque diagnostic of provenance `lint` gate
`codeDescription.href = https://developer.android.com/studio/write/lint`
(la page officielle — VÉRIFIÉE : elle n'a PAS d'ancre par ID ; l'ID
reste dans `data.code` pour un client qui veut naviguer par
identifiant). Les diagnostics ecj/inspection n'ont pas of href : aucune
page officielle stable par error/inspection (documenté).

Latence list mesurée : p95 = 410 µs (budget 30 ms). Validation :
17 tests (cas dorés multi-files re-diagnostiqués — 0 error ;
oracles of motifs ; buffer XML en fait of foi ; client espion — aucun
diagnostic Java publié ; href), cf.
`lsp-java/docs/etudes/level-android-studio/measures/2026-11-01-complement-catalog.txt`.

### 7.28 V-A3 — robustesse des results appareil : pré-chauffe du classpath, budget of complétion, chien of guard (v1.12.1)

Les results appareil du 01/11/2026 (CodeIDE 0.205.0, logs
`codeide-logs-2026-11-01-144401.zip`) montraient un server FIGÉ en
pleine frappe : complétions et diagnostics en timeout en cascade
pendant des minutes, après une second invocation of complétion à la
même ancre. Cause root : les coûts FROIDS du path of complétion
(registry du classpath — le `android.jar` seul gate ~40 000 entrées —
et LookupEnvironment ecj) étaient payés PAR LA PREMIÈRE REQUÊTE qui
les touche, sub le lock of compilation : la diagnose et les
requêtes voisines s'empilaient derrière, la bound client of 5 s
explosait. Trois guard-fous posés :

1. **Pré-chauffe du classpath** (`JavaEngine.prewarmClasspath()`) :
   plateforme + registry (phases 1-3) + une probe ecj chaude. Jouée
   par le réchauffeur du double-buffer (fil of reconstruction, l'old
   engine sert pendant la chauffe) ET à la première pose of chaque
   engine (asynchrone) — plus JAMAIS sur le fil of requête. La
   construction paresseuse d'un engine se joue désormais HORS du
   lock global of l'environment (les requêtes des others modules
   ne se bloquent plus derrière). En fallback documenté
   (`doubletampon.disabled=true`), la pré-chauffe ne part PAS (le
   fallback garantit « aucun travail of fond »).
2. **Budget d'clock of complétion** : 3 s par défaut, SOUS la bound
   client of 5 s. À l'expiration, les boucles d'élargissement
   (imports static of la 2e invocation, types du project of la 3e)
   COUPENT et livrent le PARTIEL honnête déjà collecté. Propriété
   `jo.codeide.lsp.java.completion.budgetms` (bornée 200..60 000 ;
   `0` ramène à 200 ms — le budget ne se désactive pas).
3. **Chien of guard des requêtes lentes** : toute requête server
   (complétion, highlight, inlay, hover, signature, diagnose) qui
   dépasse 2 s publie une line `window/logMessage` (Warning) — cel-lsp
   la relaie dans le journal applicatif of CodeIDE
   (« server/logMessage: lspjava lenteur : … ») : le point of lenteur
   devient VISIBLE sur l'appareil, without deviner. Propriété
   `jo.codeide.lsp.java.lenteur.seuilms` (0 = désactivé).

Latence probe mesurée (bench JVM, android.jar réel 43 Mo) :
invocations 1-3 à 92/118/67 ms — la marge sub la bound vient du
budget (3 s) et of la pré-chauffe. Validation : 4 tests of
reproduction appareil (burst didChange + complétions ×3 à la même
ancre + diagnose concurrente + jar dupliqué ; génériques hérités
propres — les faux positifs « I/O cannot be resolved » des logs
viennent du FICHIER utilisateur qui copie la signature générique with
ses variables of type, javac dirait pareil), cf.
`lsp-java/engine/src/test/kotlin/jo/codeide/lsp/java/Repro*20261101*`.

### 7.29 V-H — répartition priorisée des requêtes : la complétion pendant la tempête (v1.13.0)

Le server répartit ses requêtes of document sur un pool priorisé
(ADR 0010 — « le scheduler 3 lanes est conservé », transposé à la
couche protocol). Avant v1.13.0, chaque requête était calculée
SYNCHRONEMENT sur le fil of read lsp4j : un client qui émet à chaque
frappe une burst complétion + inlayHint + highlights (+ actions sur
idle) plaçait la complétion derrière TOUTE la file (29–87 s mesurés sur
appareil, timeout client 5 s — la complétion ne s'affichait jamais, alors
qu'elle était calculée juste : 120 items rendered two times dans les logs).
Complémentaire of la §7.28 : la pré-chauffe et le budget (V-A3)
attaquent le COÛT of chaque computation, la répartition (V-H) attaque la
FILE — le chien of guard y chronomètre désormais le computation SUR LE
WORKER du répartiteur.

**Trois voies** — la prise d'un worker privilégie la voie la plus basse,
puis l'order of soumission :

| Voie | Requêtes |
|---|---|
| 0 — FRAPPE | `completion`, `signatureHelp`, `statementCompletion` |
| 1 — NAVIGATION | `hover`, `definition`, `typeDefinition`, `implementation`, `references`, `documentHighlight`, `prepareRename`, `rename`, hiérarchies of types et d'calls, `superDefinition`, `usagesGroupes` |
| 2 — CONFORT | `documentSymbol`, formatting (3 formes), `selectionRange`, `foldingRange`, `inlayHint`, `semanticTokensFull`, `codeAction`, `codeLens` |

**Supersession à value (jamais d'annulation)** — une requête EN ATTENTE
remplacée (même document, même voie — ou voie inférieure lors d'une
soumission FRAPPE) est soldée par la **réponse vide honnête** du type of
la requête : list vide, `null` pour le hover (convention I9), jamais
une exception — le client attend une réponse pour l'identifiant qu'il a
émis. Une frappe rend stale les voies inférieures en attente du même
document (le text a bougé, leurs coordonnées sont périmées).

**Capture à la soumission, époque à la livraison** — la requête gate des
positions relatives au text au moment of son émission : le couple
(path, text) est figé à la soumission, et si le document mute pendant
le computation, la réponse calculée ne part JAMAIS — réponse vide honnête
(invariant « 0 réponse périmée » conservé sub le new parallélisme ;
elle remplace `computeFresh` pour la complétion — recalculer contre
un text muté y appliquerait une position révolue).

**Exclusion par file** — jamais two requêtes du MÊME document en vol,
all voies confondues ; les requêtes d'space of travail sont durables
(jamais supersedées). `exit()` balance les requêtes en attente par leur
réponse vide : aucune future en error côté client lors d'un arrêt.

Les verrous : 8 tests (5 sémantiques du répartiteur + 3 au protocol par
loop locale LSP4J authentique — la tempête du journal rejouée ne perd
ni n'échoue aucune future, la complétion rend les members d'une classe
du project PENDANT la tempête), cf.
`lsp-java/docs/etudes/level-android-studio/measures/2026-11-02-vh-repartition.txt`.

## 8. Capability maison `x-codeide.completionRanking`

Le protocol riche of classement (ADR 0012/0015, design intégré N8) :
chaque item of complétion transporte dans son field `data` un payload of
**classement** qui permet au client le **re-filtrage local** par frappe
without aller-result server (la réponse structurelle au facteur ART
3–5×).

Annonce (voyage via le sérialiseur dédié — §4.4) :

```json
"x-codeide.completionRanking": {
  "version": 2,
  "poidsItem": "x-codeide.weight",
  "correspondanceItem": "x-codeide.mapping"
}
```

**v2 = vague V-C3** (ADR 0026 (a), jamais of mutation silencieuse) : le
weight packé gagne la dimension **compatibilité** au type attendu, between la
mapping et la nature — le re-filtrage local du client reproduit
l'order **smart** du server (compatible en tête, jamais caché). Les clés
du payload sont inchangées ; un client v1 qui sorted par le weight packé
reste cohérent (l'order du weight EST l'order server).

Payload par item (clés stables, versionnées par la capability) :

| Field | Rôle |
|---|---|
| `x-codeide.weight` | le weight packé (plus small = plus priority — contract verrouillé ADR 0012 R1) |
| `x-codeide.mapping.prefix` | le préfixe tapé au moment of l'sending |
| `x-codeide.mapping.lengthMinSubChain` | la règle « substring ≥ 3 » (fiche 008) |

Un client qui ignore la capability perd silencieusement ces fields
(comportement spec LSP pour les fields inconnus) et retombe sur le
filtrage standard par `filterText` — **fallback automatique**, aucune
dégradation of service. Un futur protocol v2 se portera en value
`version: 2` (ou capability new), jamais par mutation silencieuse.

**Clés additives V-G (ADR 0031 (f) — la version RESTE 2)** : quand le
client annonce `completionItem.resolveSupport`, le `data` des items à
auto-import gagne `importFqn`, `importStatique` et `uri` (l'édition
d'import est alors différée au resolve, §7.26) — clés ADDITIVES et
conditionnées à l'annonce client : un client old voit la list
complète d'before V-G, NONE change sémantique (règle ADR 0015 R1 :
la version monte sur évolution SÉMANTIQUE, pas additive).

**Capability `x-codeide.rangeVisible` v1 (V-F4 — posée à la livraison,
ADR 0029 phase 4)** : le contract of la notification
`$/codeide/rangeVisible` (§9.5) — offsets ABSOLUS, dernière notification
gagnante, oubli au didClose ; toute évolution sémantique montera la
version.

## 9. Extensions expérimentales

Les extensions MAISON du protocol (héritées du vendored, fiche 054, et
posées par les vagues — chaque annonce est versionnée `x-codeide.*`) —
un client standard ne les appelle jamais :

### 9.1 `superDefinition` — le « GO TO Super »

La méthode of BASE d'une redéfinition au caret. Réponse : list of
targets à field `path` (la forme du vendored), **contract of sérialisation
exact du vendord `NavigationTarget` — miroir du client cel-lsp, aucun
field renommé** : `path`, `start`, `end` (offsets du JETON name déclaré
dans la source target) et `label` (libellé picker « name  ·  conteneur »,
two espaces autour du séparateur). Liste VIDE
honnête si le caret ne gate pas of redéfinition (I9). Exemple — dans un
project où `Demo.greet` REDÉFINIT `Base.greet` :

```json
{"jsonrpc":"2.0","id":30,"method":"superDefinition","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":8,"character":20}}}
```

```json
{"jsonrpc":"2.0","id":30,"result":[
  {"path":"/project/demo/src/base/Base.java","start":76,"end":81,"label":"greet  ·  Base"}
]}
```

### 9.2 `decompiledSource` — la source d'un FQCN binary

Le scénario of production : `definition` a répondu
`jdt://decompiled/<fqcn>` — le client request ici le buffer
read-seule. Le field `source` est null si le FQCN est notFound.

```json
{"jsonrpc":"2.0","id":31,"method":"decompiledSource","params":{
  "fqcn":"java.lang.String"}}
```

```json
{"jsonrpc":"2.0","id":31,"result":{
  "source":"/* décompilé — public final class String … */ …"}}
```

Le câble binary côté engine : `fqcnAt` / `isBinaryType` /
`decompiledSource` (source attachée ou stub, §10).

### 9.3 `usagesGroupes` — les usages groupés par file (vague V-E)

Le rendered arborescent « Find Usages » of la référence (résultats groupés
par files, ADR 0028 (e)) : MÊME requête engine que `references`
(usages multi-files exhaustifs, déclaration **toujours incluse** —
elle est la root of la view), servie groupée. Un groupe par file
holder (order of première apparition of la list triée path, offset),
occurrences par offset croissant, offsets **ABSOLUS** dans le text du
holder (même convention que `superDefinition` : jamais line/column).

Le **cap honnête** (ADR 0028 R1 : jamais of troncature silencieuse) :
au-delà of 2 000 usages rendered, la réponse est tronquée dans l'order
trié et L'ANNONCE TOUJOURS — `total` (le compte exact, jamais plafonné),
`rendered`, `cap` et le drapeau `tronque` ; la list plate standard
`references` reste EXHAUSTIVE (aucune troncature). Le cap est
annoncé dans la capability `x-codeide.usages` (`plafondRendu`).

```json
{"jsonrpc":"2.0","id":32,"method":"textDocument/usagesGroupes","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Demo.java"},
  "position":{"line":8,"character":20}}}
```

```json
{"jsonrpc":"2.0","id":32,"result":{
  "total":2,"rendered":2,"cap":2000,"tronque":false,
  "groupes":[
    {"path":"/project/demo/src/demo/Demo.java",
     "usages":[{"start":146,"end":151,"isDeclaration":true}]},
    {"path":"/project/demo/src/demo/Consommateur.java",
     "usages":[{"start":1024,"end":1029,"isDeclaration":false}]}
  ]}}
```

Vue VIDE honnête si le caret ne gate pas of symbol (I9).

### 9.4 `statementCompletion` — compléter l'instruction (V-C3)

Le geste Ctrl+Shift+Enter of la référence (ADR 0026 (c)) : équilibre
l'instruction au caret — referme le littéral opened, referme les lists
ouvertes, pose un argument of secours après une virgule traînante, termine
par `;` (ou ouvre le bloc ` {` d'un word-clé of contrôle). Calcul
**purement lexical** (aucune résolution — servi dans all les régimes).
Rien à compléter → `edit: false` (jamais d'édition vide).

```json
{"jsonrpc":"2.0","id":41,"method":"textDocument/statementCompletion","params":{
  "textDocument":{"uri":"file:///project/demo/src/demo/Main.java"},
  "position":{"line":8,"character":24}}}
```

```json
{"jsonrpc":"2.0","id":41,"result":{
  "offset":214,"length":0,"text":"0);","caret":217,"edit":true}}
```

Les offsets sont **absolus** (même convention que `superDefinition` : jamais
of conversion line/column). Le client applied l'édition puis pose le
caret à `caret`. Le text tapé APRÈS le caret sur la même instruction reste
à la charge of la frappe (bound honnête). Consommation client à venir
(registry K2) — l'call par un client standard qui ne connaît pas la
méthode est simplement absent.

### 9.5 `$/codeide/rangeVisible` — la zone affichée (V-F4)

La notification MAISON (announce `x-codeide.rangeVisible` **v1** —
ADR 0029 phase 4) par laquelle le client déclare, pour CHAQUE document,
la zone qu'il affiche réellement — le publisher s'en sert pour la
double publication « visible d'abord » sur les grands files (§7.25).

```json
{"jsonrpc":"2.0","method":"$/codeide/rangeVisible","params":{
  "uri":"file:///project/demo/src/demo/Doree.java",
  "start":4210,"end":9877}}
```

Convention : offsets **ABSOLUS** dans le text du document (jamais of
conversion line/column côté server — même convention que
`superDefinition`). Sémantique of fraîcheur : la dernière notification
gagne (la zone défile) ; un document fermé est OUBLIÉ ; l'ABSENCE of
notification = comportement d'before V-F4, à l'identique. Le client
throttle l'sending (défilement + opening) ; hors fenêtre of vie
(before initialize, après shutdown) la notification est ignorée
silencieusement (règle maison des notifications).

## 10. Utilisation in-process du engine

Le engine pur (`jo.codeide.lsp.java.JavaEngine`) s'used without loop
JSON-RPC — c'est le mode des tests et des bancs. Construction sur les
roots du project :

```kotlin
import java.nio.file.Path
import jo.codeide.lsp.java.JavaEngine

val engine = JavaEngine(roots = listOf(Path.of("/project/demo")))

val path = "src/demo/Demo.java"
val source = Files.readString(Path.of("/project/demo/src/demo/Demo.java"))
```

Surface principale (extraits représentatifs — KDoc complète dans le
code) :

| Domaine | Méthodes |
|---|---|
| Diagnostics | `diagnose(path, source)`, `diagnoseSyntax(path, source)` (fallback instantané), `serviraitPasseComplete(…)` + `diagnosePriority(…)` (V-F4 — probe et passe « visible d'abord », §7.25) |
| Complétion | `completer(path, source, offset)` → `ResponseCompletion` (items + `totalAvailable` + kind), `complete(…)` |
| Survol | `hoverAt(path, source, offset)`, `hoverRiche(…)` |
| Signatures / inlay | `signatureHelp(…)` → `AideSignature`, `inlayHints(path, source)` |
| Navigation | `definition`, `typeDefinition`, `implementation`, `superDefinition`, `fqcnAt`, `isBinaryType`, `decompiledSource` |
| Usages | `references`, `referencesPerScanComplet` (l'oracle), `highlights` |
| Renommage | `targetRenameA`, `renameProject`, `conflictsRename`, `editsRename`, `previewRename` (preview sur copie), `editsRenameFile(old, new, textOf)` (V-G — `willRenameFiles`, §7.26) |
| Actions of code | `actionsCode(path, source, diagnostics)`, `actionsCodeFor(…, diagnostic)` |
| Confort éditeur | `format(source, style)`, `formatRange`, `editsFormattingRange`, `plis(source)`, `organizeImports`, `chainsSelection` |
| Hiérarchies | `typeAuCaret`, `supertypesDirects`, `subTypes`, `methodAuCaret`, `callsIncoming`, `callsOutgoing` |
| Coloration | `tokensSemantic(path, source)` (V-G — `semanticTokens`, §7.16) |
| Mémoire | `pressureMemory(level)` → `ReportPressureMemory` (V-F3 — shim `onTrimMemory`, §7.25 ; relais multi-modules `CompilationEnvironment.pressureMemory`), `parseCacheBytesEstimated()` (probe budget) |
| Index / types | `findTypesByPrefix`, `fqnsForSimpleName`, `typesInPkg`, `constructionsIndexWords`, `prewarmIndexWords(report)` (V-G — progression d'indexation, §7.26) |

Exemple — hover + complétion + rename :

```kotlin
// Survol : name + types, sur déclaration COMME sur référence (fiche 020)
val offset = source.indexOf("counter + 1")
val hover = engine.hoverAt(path, source, offset)
checkNotNull(hover)                 // « int counter »

// Complétion of members : après le point of « message. »
val response = engine.completer(path, source, source.indexOf("greet(") - 1)
println(response.items.take(3).map { it.label })
println("total available : ${response.totalAvailable}")

// Renommage sûr : collisions AVANT écriture (fiche 061/026)
val target = engine.targetRenameA(path, source, offset)
val conflicts = engine.conflictsRename(path, source, offset, "occurrences")
val occurrences = engine.renameProject(path, source, offset, "occurrences")
val edits = engine.editsRename("occurrences", occurrences)
val preview = engine.previewRename(source, edits)   // preview = résultat
```

L'scheduler du engine est à **worker unique** with supersession par
file et token d'annulation coopératif (fiches 048/046) — les requêtes
sont sérialisées par file, la dernière frappe gagne.

## 11. Environnement of compilation

Le routeur of classpaths (étage N1, fiches 037/010/042) résout l'order :
**sources ouvertes → jars du classpath → jrt (runtime ou externe) →
stubs intrinsèques**, with FQCN **longest-match** (fiche 010). Le JRT
peut être celui du runtime OU un externe via `jrt-fs.jar` +
`URLClassLoader`/`ServiceLoader` (fiche 031). Un reader ZIP raw
maison lit les jars parité octet à octet with `ZipFile` (fiche 038).

Pour un project Android, le jar `android.jar` (API 34) et l'AAR
appcompat s'ajoutent au classpath — c'est ce que fait la CI pour les
gates (§12) ; la conformité source/target se règle à la construction du
engine.

### 11.1 Double-buffer, époques et surface hôte (vague V-F1)

`CompilationEnvironment` (§4.5 — régime live) expose since V-F1 la
surface of concurrency suivante à l'hôte :

| Membre | Rôle |
|---|---|
| `calculerFraisse(path) { engine -> … }` | le protocol d'époque : capture atomique (engine, génération), calcule, ne LIVRE que si l'époque n'a pas tourné — sinon rejeu (bounds §7.19). Le server route déjà TOUS ses chemins of réponse par là ; l'hôte in-process qui calcique contre un engine routé devrait en faire autant |
| `attendreReconstructions(durationMaxMs)` | bound le moment où les reconstructions of double-buffer en cours sont drainées (après une sync, le engine neuf est live) — probe d'attente pour l'orchestrateur et les bancs |
| `addListenerEpoch { key -> … }` | notifié APRÈS chaque swap EFFECTIF (le engine neuf sert déjà) — l'listener type redemande les calculs des documents ouverts du module (le server y republie ses diagnostics) |
| `generatedOf(module)` / `reconstructionsEnCours()` | sondes d'état (bancs, orchestrateur) |

Comportement of `engine(module)` sub double-buffer : pendant la fenêtre
of reconstruction, il rend l'ANCIEN engine (l'époque vivante — par
conception) ; le neuf n'y devient observable qu'après le swap
(`attendreReconstructions` bound l'attente). Les sémantiques fiche 034
sont INTACTES (no-op redondant, notification EXACTEMENT une times par
replacement effectif, isolation par module) — seul l'observable « engine
reconstruit » est devenu ASYNCHRONE.

## 12. Bancs et gates of CI

| Commande | Rôle |
|---|---|
| `./gradlew :java:bench` | bench fingerprint/latence du noyau (JVM séparée) : diagnose complet p50 11,7 ms / p95 39,8 ms, **diagnose fast p50 1,5 ms**, hover p50 0,12 ms, complétion members p50 0,04 ms, tas au repos 16 Mo |
| `./gradlew :java:benchQualite` | bench qualité complétion (ADR 0016/0030) — corpus versionné **v2 : 24 positions** (dont 6 V-C3 smart/typedef/chaîne/second call, split **train/éval** déterministe), baseline signée `lsp-java/bancs/baselines/completion.json` : **recall 1,000 / top-1 1,000 / MRR 1,000**, sub-set **ÉVAL : 1,000/1,000/1,000** (targets V-C3 ≥ 0,95/≥ 0,80), naïf 0,917/0,458/0,611 (ÉVAL top-1 0,000 — la preuve of value of la vague), zéro saut of list, p95 ~38 ms — **ÉCHOUE sur régression** |
| `./gradlew :java:benchUsages` | bench usages (ADR 0014) — callback 1,000 (oracle), p95 ~62 ms < 100 ms, **CI-bloquant** |
| `bash lsp-java/scripts/prepare-oracle.sh` | built l'**oracle vendored** du bench croisé (clone `codeide-lsp` épinglé cb809e14 + `:lsp:java:jar`, JVM pur — aucun SDK Android) → `.oracle/` (jamais committé, R6.4) |
| `bash lsp-java/scripts/prepare-project-android.sh` | télécharge le **project Android réel du bench** (android.jar 34-ext12 + 16 AARs/jars androidx/material, closing transitive vérifiée) → `lsp-java/bancs/project-android-libs/` (jamais committé, R6.4) |
| `BANC_ANDROID_LIBS=… ./gradlew :java:test --tests jo.codeide.lsp.java.protocol.BenchProjectAndroidRealTest` | **bench project Android réel** (20 tests) : la timeline appareil rejouée au protocol (didOpen before sync → sync → LIVE-REPUBLISH) puis CHAQUE famille of complétion (import, type + auto-import, member, static imbriqué, locale, stub, new, frappe continue, latencies) contre les vraies bibliothèques — la probe of parité Android Studio. Sans les bibliothèques, la suite s'ignore (gate visible) |
| `./gradlew :java:benchParite` | **bench of parité croisée** (étage T, ADR 0016) — le même corpus (**v2 : 24 positions** + 4 frappes) rejoué contre le vendored (**boîte noire en sub-processus JVM isolé**, pilote compilé contre des stubs à alarme) et le engine neuf (in-process) ; baseline signée `lsp-java/bancs/baselines/parite-completion.json` : couverture cahier **1,000**, **314 deltas raw documentés** (re-signés V-C3 : accessibilité JLS 6.6 au 1er call, positions smart, templates of l'oracle — arbitrage consigné dans la baseline) — **ÉCHOUE** sur couverture en baisse, libellé perdu ou dérive of l'oracle ; oracle absent = bench ignoré with message (exit 0), la CI le built d'abord (job `bench-parite` **bloquant**) |
| `bash lsp-java/scripts/kit-bascule.sh` | assemble le **kit of passe bascule sur appareil** (§8.5) : classes du bench + du engine, ecj patché, dépendances, `bench-bascule.sh` — protocol et tables dans `docs/GABARIT-BASCULE-APPAREIL.md` (R5 : measures réelles du propriétaire, jamais simulées) |
| `ANDROID_JAR=… ./gradlew :java:test` | ouvre les gates Android (fiches 033/004/036/043/044/050/053) — la CI télécharge android.jar API 34 (zip officiel) + AAR appcompat |
| `./gradlew :java:test --tests jo.codeide.lsp.java.BenchDoubleBufferTest` | **bench V-F1** (R5) : latence nominale vs PENDANT reconstruction tenue (p50/p95 µs, budget ADR « p95 ≤ 2× » imprimé), reconstruction réelle, coût du rejeu (2 passes) — la suite `DoubleBufferTest` (8 tests) verrouille les invariants : 0 figage, 0 réponse périmée, cuts fines, syncs fast, fallback, republication au swap |
| `./gradlew :java:test --tests jo.codeide.lsp.java.LocksPerimetreTest` | **bench V-F2** : la MÉTRIQUE CI `synchronized(` < 6 dans `lsp-java/engine/src/main` (mesuré : 0) + les chemins without ecj répondent pendant qu'un fil détient le lock of compilation (et un path ecj BLOQUE — la sémantique une-résolution-à-la-times est réelle) |
| `./gradlew :java:test --tests jo.codeide.lsp.java.ChaosConcurrencyTest` | **chaos test V-F2** (ADR 0010/0029) : 6 fils × 90 opérations mêlées (diagnoses, complétions, syncs/époques, XML, invalidations) — 0 interblocement (dump des piles en échec), 0 exception non attendue, verdict fiche 012 préservé |
| `./gradlew :java:test --tests jo.codeide.lsp.java.ChargeConcurrenteTest` | **bench of charge V-F2** (critère ADR 0010) : complétion file A ∥ diagnose file B — p95 of chacun ≤ séquentiel + 10 % + 10 ms (l'old moniteur échouait : concurrent ≈ somme des two) |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.InspectionsTest'` | **bench V-C1** : 12 cas dorés des inspections (détection, non-détection, removal, mutants P4, P3 zéro-error, P1 frappe confinée, dumb-aware) |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.ControlsLintTest'` | **bench V-C2** : 8 cas dorés du lint (échappatoires NewApi une à une, @SuppressLint, base synthétique, fallback honnête, guard errors) — gate android.jar du bench |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.completion.CompletionVagueC3Test'` | **bench V-C3** : 26 cas dorés (smart S1–S5, typedef T1–T3, second call D1–D4 with imports static et index project, chaîne, statement completion, stats à fenêtre glissante, mémo binary with transcript of latence, littéral `R.string.*` sur la fixture mini, words-clés of tête of déclaration D7) |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.RefactoringsVd2Test'` | **bench V-D2** : 22 cas dorés des refactorings lourds (extractions dorées + compilables, refusal honnêtes — paresseuse, condition of loop, return, two sorties, réaffectée, effets multi-usages, hors-file ; oracle safe-delete — usage même file, other file, sites `new`, références `X::m`, override, paramètre, field/locale inutilisés) + `LatencyRefactoringsVd2Test` : transcript of latence of la list with refactorings (48 requêtes, p95 mesuré < 30 ms) |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.memory.MemoryBudgetsBytesTest'` | **bench V-F3** : budgets d'bytes (éviction LRU du cache of parse au-delà du budget, guard anti-cyclage — un file seul plus big que le budget vit seul, cumulative bound d'entrées + budget, invalidation suit les bytes ; mémo of location — négatifs évincés d'abord, verdict rendered EXACT après re-probe, `evictNegative` guard les positifs) + pressions `onTrimMemory` (RUNNING → parse seul et engine utilisable, BACKGROUND → + mémos + négatifs, COMPLETE → libération intégrale et le engine SURVIT, relais environment → all les engines live) |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.protocol.RangePriorityTest'` | **bench V-F4** : la passe priority publie le body visible (pas les masques), les refusal honnêtes rendent null, la probe distingue mémo/confinement SANS compiler, la notification `$/codeide/rangeVisible` déclenche la double publication « visible d'abord » (l'order et la version final font foi), SANS notification le comportement d'before V-F4 est identique |
| `./gradlew :java:test --tests 'jo.codeide.lsp.java.protocol.SurfaceProtocolVgTest'` | **bench V-G** (ADR 0031) : progression `workDoneProgress` (séquence begin/report/end si annoncée, silence sinon), `data.provenance` typée par diagnostic, `willRenameFiles` (déplacer une classe publique → pkg + imports ; FQCN conservé → edit vide honnête), vecteur sémantique du cas doré EXACT (kinds, déclaration, static/final) + **latence p95 mesurée** (target < 25 ms), `completionItem/resolve` (import différé with `resolveSupport`, list complète sinon) |

Re-baseline : par **PR dédiée** uniquement (ADR 0016 — jamais en passant).
Re-pin of l'oracle (montée of version du vendored) : PR dédiée of re-pin +
re-signature of `parite-completion.json` (les stubs of façade suivent).

## 13. Conventions d'honnêteté et limites connues

- **Convention I9** (fiche 059) : hover **null**, structures **VIDES**
  ailleurs — jamais of contenus factices ; une list vide EST une
  réponse.
- **Usages multi-files since V-E (1.3.0)** : `references` rend les
  usages of TOUT le project (décision D1 — ADR 0028 ; la parité stricte
  §10.4 est abandonnée, la rupture est annoncée par `x-codeide.usages`) ;
  le RPC groupé `usagesGroupes` bound à 2 000 rendered AVEC total exact et
  drapeau `tronque` (§9.3).
- **Coloration sémantique (V-G)** : `semanticTokens` ANNONCÉ with légende,
  vecteur **full uniquement** — PAS of delta server (`range` non servi : le
  client re-request le vecteur complet à chaque édition, jamais un delta
  faux) ; `codeDescription.href` NON livré (aucun consumer identifié).
  Cf. §7.16.
- **Quick-fixes mono-file** (fiche 063) : le multi-files passe
  par le rename (N5) et le protocol (N8), jamais par ces édits.
- **`decompiledSource` hors protocol d'époque** (V-F1, résiduel documenté) :
  le RPC probe les engines VIVANTS without path routable (le FQCN ne
  dit pas of quel module il vient — ADR 0215) ; une source décompilée
  pendant un swap peut donc refléter l'époque précédente — la requête
  suivante re-probe (comportement d'aperçu, jamais un diagnostic).
- **Version 1.11.0 = vagues V-F final + V-G (ADR 0029 phases 3–4 +
  ADR 0031 Accepté-livré : budgets d'OCTETS du cache of parse — 8 Mio,
  coût ESTIMÉ source×6, guard anti-cyclage — et du mémo of location
  — 2 Mio, négatifs évincés d'abord, re-probe honnête, contrats fiche 024
  intacts ; shim `onTrimMemory` par levels miroirs ComponentCallbacks2
  with report CHIFFRÉ et relais multi-modules, jamais of construction
  d'environment sur signal mémoire ; range priority `$/codeide/rangeVisible`
  v1 — double publication « visible d'abord » ≥ 16 000 caractères, passe
  priority PURE (aucune écriture d'état), la complète fait foi, INERTE
  without notification ; V-F5 incrémentalité REPORTÉE motivée — conditionnée
  à ADR 0017 (b)/décision D4, critère useful déjà tenu par le diagnose
  fast fiche 014 ; workDoneProgress d'indexation G-032 — préchauffage
  au creux initialized, token begin/report/end throttlé si et seulement si
  annoncé ; diagnostics enrichis — `data {provenance, code}` machine-readable
  + relatedInformation « requis par X » fiche 019 ; willRenameFiles G-022
  — package + imports du cas doré, usages QUALIFIÉS without import non
  réécrits (périmètre honnête) ; semanticTokens G-019 — légende 8 types +
  4 modifiers, full without delta, p95 mesuré 1 ms < 25 ms ;
  completionItem/resolve RÉEL G-021 — import différé négocié par
  resolveSupport, without annonce la list reste complète ; registry client
  K2 live `lsp-java/docs/REGISTRE-CLIENT-K2.md` G-023 partiel — §7.25/§7.26/§9.5)** ;
  - **Version 1.9.0 = vague V-D tranche 2 (refactorings lourds — ADR 0027 Accepté-tranche 2 : extract variable/constante/méthode sur SÉLECTION with heuristiques §A5 — une output au plus, paramètres par première read, locales écrites-d'abord déclarées dedans, refusal honnête des positions paresseuses et du contrôle of stream non local ; inline variable — réaffectations et effets multi-usages fermés — et inline constante mono-file ; safe delete par usages multi-files exhaustifs with oracle « 0 manqué » — refusal motivés override/paramètre ; socle usages étendu aux sites new X(…) et références X::m, constructeurs identifiés au caret, égalité d'étendue of la fenêtre +120 corrigée ; kinds refactor.extract.*/inline.*/rewrite.delete annoncés ; cas dorés compilables par capacité, latence list p95 mesurée 3 881 µs < 30 ms — §7.23)** ; - **Version 1.8.0 = vague V-D tranche 1 + V-C2 complément of catalog (ADR 0027 Accepté-tranche 1 + ADR 0024 : organizeImports exposé M3/G-020 with kinds source.*/refactor.* et codeAction/resolve DIFFÉRÉ ; génération of code — getter/setter/constructor/equals+hashCode/toString/stubs d'outrepassement ; intents without diagnostic — ternary, constante, référence of méthode, var↔explicite ; familles ecj étendues +7 IDs with P5 étendu 0 violation ; latence list p95 mesurée 255 µs < 30 ms ; lint Range/ResourceType/CommitPrefEdits/Recycle — catalog 15 contrôles ; segment compact CLBA of la base api-versions, re-compilable bit-à-bit — §7.22)** ; - **Version 1.7.0 = vague V-C3 (complétion level Android Studio — ADR 0026 Accepté-livré : smart par bindings with filtrage gradué jamais caché, typedef @IntDef/@StringDef en tête with import static, littéraux R.* par @…Res + référentiel, second call — inaccessibles marqués + imports static — et 3ᵉ call project par CIDX, chaîne à two jumps, statement completion lexicale engine + RPC textDocument/statementCompletion, stats locales opt-in à fenêtre glissante, mémoïsation des members binaries, words-clés of tête of déclaration D7/G-024 with fusion stubs ; capability completionRanking **v2** ; corpus qualité **v2 24 positions split train/éval** — ÉVAL 1,000/1,000 ; fiches 066 et 007 amendées, ECARTS-SERVEUR M1 résolu — §7.21/§8/§9.4)** ; **version 1.0.0 = bascule §8.5 SIGNÉE (30/10/2026)** ; **version 1.1.0 = intégration CodeIDE (§4.5 : régime live, option B arbitrée ; superDefinition aligné contract vendord ; fiche 066)** ; **version 1.3.0 = vague V-E (références multi-files D1, highlights composées typées, RPC usagesGroupes ; le 1.2.0 est SAUTÉ : value fantôme du vendord proscrite par la fiche 059 I7)** ; **version 1.4.0 = vague V-B (project Android : modèle v11 + dérivateur disk, référentiel of ressources, classes light R/BuildConfig/Binding/BR, navigation ressource, interop Kotlin — décisions D2/D3/D6 ; `declasserDatabinding` RETIRÉ, rupture d'API consignée)** ; **version 1.5.0 = vague V-F1 (double-buffer + époques of l'environment : 0 figage / 0 réponse périmée, rejeu des requêtes coupées, annulation fine complétion + usages, republication au swap d'époque, fallback `jo.codeide.lsp.java.doubletampon.disabled` — ADR 0029 phase 1, §7.19/§11.1)** ; **version 1.6.0 = vagues V-F2 + V-C1/V-C2 (verrous par périmètre + chaos tests + bench of charge ADR 0010, comptage synchronized 99 → 0 ; inspections — contract, profil, suppressions, 8 pilotes, provenance "inspection" ; lint Android — base api-versions en tâche of fond, NewApi/InlinedApi/ObsoleteSdkInt/MissingSuperCall/SetTextI18n, @SuppressLint, provenance "lint" — §7.20)** : checklist 6/6 du
  template `docs/GABARIT-BASCULE-APPAREIL.md` (passe appareil moto g06 —
  18/18, 0 saut, p50/p95 GLOBAL 42,93/73,01 ms ; deltas 165 arbitrés
  103/62/0 — `ANALYSE-DELTAS-BASCULE.md`) ; `serverInfo.version` rend
  désormais **générée du dépôt** (fiche 059 I7 — la 1.0.0 était
  celle of la signature of bascule, la 1.1.0 celle of l'intégration, la
  1.1.1 celle du correctif du diagnose fast — le body hôte masqué par
  error d'identité, §9 — la **1.1.2 celle du correctif ART** : provider
  jrt du JDK externe ininstanciable sur appareil (ServiceConfigurationError,
  un Error invisible à `catch (Exception)`), fallback régime instantané au
  lieu of « Internal error. » sur toute requête, §10) ;
  mise en œuvre client : `lsp-java/docs/BASCULE-CODEIDE.md` +
  `lsp-java/docs/INTEGRATION-CODEIDE.md` ; suivi post-bascule borné au §6 du
  template.
- **Organisation des imports** : exposée comme action
  `source.organizeImports` au fil LSP since la vague V-D tranche 1
  (§7.22) ET par l'API engine (§7.17).
- Le server n'écrit **jamais** sur le disk : preview = résultat
  (rename, actions of code — le client applied).
