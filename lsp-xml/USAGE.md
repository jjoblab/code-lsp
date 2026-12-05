# USAGE — Guide d'utilisation du serveur de langage XML `lspxml`

> Ce guide décrit l'utilisation du serveur de langage XML de CodeIDE
> (module `:xml`, moteur migré de codeide-lsp le 13/11/2026, XE1 —
> registre [`docs/PROVENANCE-REPRISE-XML.md`](docs/PROVENANCE-REPRISE-XML.md)).
> Depuis l'étape « autonomie des serveurs » (04/12/2026,
> [docs/REFONTE-AUTONOMIE-SERVEURS.md](../docs/REFONTE-AUTONOMIE-SERVEURS.md)),
> le serveur est **autonome et complet** : une ligne de commande, un jar,
> des arguments.

**Sommaire**

1. [Le serveur autonome (voie par défaut)](#1-le-serveur-autonome-voie-par-défaut)
2. [Nourrissage — travailler à pleine capacité](#2-nourrissage--travailler-à-pleine-capacité)
3. [Surface LSP exacte (matrice honnête)](#3-surface-lsp-exacte-matrice-honnête)
4. [Cycle de vie et gardes protocolaires](#4-cycle-de-vie-et-gardes-protocolaires)
5. [Conventions et limites connues](#5-conventions-et-limites-connues)

---

## 1. Le serveur autonome (voie par défaut)

La distribution se construit depuis la racine du dépôt :

```bash
./gradlew :xml:distribuer
# → lsp-xml/moteur/build/distribution/lspxml/   (dossier déployé)
# → lsp-xml/moteur/build/distributions/lspxml-<version>.zip
```

Puis elle s'utilise telle quelle (JDK 17+ suffit) :

```bash
bin/lspxml --version               # « lspxml <version du pack> »
bin/lspxml                         # serveur LSP sur stdio
bin/lspxml --aide                   # usage complet
```

| Option | Formes | Effet |
|---|---|---|
| `--stdio` | seul | transport stdio (défaut) |
| `--port` | `--port <N>` / `--port=<N>` | TCP localhost (`0` = port libre, affiché sur stderr) |
| `--racine` | `--racine <rép>` | racine des sources (défaut : `rootUri` de `initialize`) |
| `--source` | `--source <rép>` (répétable) | racine source additionnelle |
| `--forge` | `--forge <rép>` | régime VIVANT : le projet est servi par un fournisseur d'espace de travail (contrat `<rép>/.forge/workspace-contract.json`) — EXCLUSIF de `--source`/`--platform`/`--aar` |
| `--platform` | `--platform <rép>` | dossier `platforms/android-XX` du SDK |
| `--aar` | `--aar <fichier>` (répétable) | AAR d'une dépendance |
| `--journal` | `--journal <f>` | journalisation fichier (défaut : stderr) |
| `--version` / `--aide` | `-V` / `--help` / `-h` | information puis sortie |

Conventions : `--option valeur` ou `--option=valeur` ; toute entrée
incorrecte est REFUSÉE avec message et code de sortie 2 (jamais corrigée
silencieusement) ; stdout porte le protocole, bannières et journal sur
stderr ; `exit` du protocole arrête le processus (code 0).

Le montage lsp4j (mode autonome, branchement client, boucle d'écoute) vit
dans le lanceur (`jo.lspxml.launcher`) — l'intégrateur n'écrit plus rien.
La couche protocole (`jo.lspxml.server.XmlLanguageServer`) reste
UTILISABLE IN-PROCESS pour un hôte embarqué (c'est l'assemblage de
l'hôte Android `:host`, qui garde sa propre couche via cel-lsp — les deux
coexistent, aucun changement pour l'hôte).

## 2. Nourrissage — travailler à pleine capacité

Un moteur de langage ne travaille bien que NOURRI : classpath, SDK et
sources du projet. Ce que CodeIDE (l'hôte Android) pousse après chaque
sync Gradle (protocole tooling v8) est reproduit par la ligne de commande :

| Nourrissage hôte | Option du serveur autonome | Effet moteur |
|---|---|---|
| racines sources des modules actifs | `--racine` + `--source` (répétable) | index des RESSOURCES du projet (XE3) : `res/` et `AndroidManifest.xml` découverts sous chaque racine (une racine sans `res/` est ignorée) |
| plateforme du projet (`platforms/android-*` du modèle v8) | `--platform <rép>` | catalogue XE2/XE3 : widgets, attributs (`data/res/values/attrs.xml`), ressources publiques — VERSIONNÉ par plateforme |
| AAR des dépendances (`ClasspathEntry.aar`) | `--aar <fichier>` (répétable) | index des ressources de BIBLIOTHÈQUES (P3) : `@style/Theme.Material3…` cesse d'être un faux positif |
| vue de noms du classpath Java | — (rôle hôte) | garde « balise inconnue » X4 : SANS la vue, le moteur ne signale JAMAIS de classe inconnue (dégradation honnête) |

Exemple complet pour un projet Android :

```sh
bin/lspxml --racine ~/projets/monapp/app/src/main \
           --source ~/projets/monapp/app/src/debug \
           --platform ~/Android/Sdk/platforms/android-37.2 \
           --aar ~/.gradle/caches/transforms-3/transformed/appcompat-1.7.0/jars/classes.jar
```

> Les AAR du cache Gradle sont NORMALISÉS par les transforms : le chemin
> utile est `~/.gradle/caches/transforms-*/transformed/<artefact>/`
> (les `res/` y sont extraits) — l'option accepte aussi le `.aar` d'origine
> (le moteur lit ses `res/` en mémoire, ADR 0120).

Sans nourrissage : régime dégradé **honnête** — syntaxe + règles
structurelles seules (balise non fermée, attribut dupliqué, entité
invalide…), complétion sans le contributeur plateforme, silence sur les
références de ressources. Le moteur ne devine JAMAIS.

## 3. Surface LSP exacte (matrice honnête)

**Servies** (annoncées à `initialize`, verrouillées par
`XmlLanguageServerProtocolTest`) :

| Requête | Source moteur |
|---|---|
| complétion (`<`, `/`, `:`, `=`, `@`, `.`) | `SessionLangageXml.completion` |
| survol | `survol` |
| définitions | `definitions` |
| références | `references` |
| surlignage de document | `highlightsDocument` |
| symboles de document (hiérarchiques) | `symbolesDocument` |
| pliage | `rangesPliables` |
| formatage document + plage | `formatter` (2 formes) |
| renommage préparé (`prepareProvider`) | `rangeRenamable` + `renommage` |
| actions de code (kind `quickfix`) | `correctifs` |
| couleurs de document + présentations | `couleurs` + `presentationCouleur` |
| plages de sélection | `selections` |
| édition liée | `rangesLiees` |

**Non annoncées (honnêtes)** : jetons sémantiques, lentilles, symboles
d'espace, hiérarchies, formatage à la frappe, inlay hints. Les requêtes
non annoncées restent TOLÉRANTES (réponse vide, jamais d'exception).

Encodage des positions : **UTF-16** (annoncé). Synchronisation : plein
texte. Diagnostics : publication DÉBOUNCÉE (100 ms par URI), vidée à la
fermeture du document, rafraîchie sur `didChangeWatchedFiles`.

## 4. Cycle de vie et gardes protocolaires

`UNINITIALIZED → INITIALIZING → INITIALIZED → SHUTDOWN → EXITED`.

- toute requête AVANT `initialized` : `-32002` (ServerNotInitialized) ;
- un second `initialize` : `-32600` (InvalidRequest) ;
- toute requête APRÈS `shutdown` : `-32600` ;
- les notifications hors fenêtre sont ignorées silencieusement (spec).

`serverInfo` : nom **`lspxml`**, version lue du descripteur de pack
embarqué (`jo/lspxml/pack/version.properties`, clé `version` — jamais
codée en dur). Mode autonome : `exit` arrête le processus (armé par le
lanceur) ; in-process : jamais.

## 5. Conventions et limites connues

- `didSave` est muet (la fraîcheur repose sur `didChange` plein texte —
  I4) ; `didChangeWatchedFiles` re-scanne l'index des ressources (delta
  mtime) et republie les documents ouverts.
- Les définitions vers des fichiers NON ouverts convertissent leurs
  décalages en lisant le fichier cible au disque (cache) ; un fichier
  illisible dégrade la plage en (0,0)–(0,0), jamais un faux offset.
- La couche protocole est du CODE NEUF à identifiants ANGLAIS
  (commentaires/KDoc français — règle propriétaire du 04/12/2026) ;
  `MoteurLangageXml` (SPI) et `SessionLangageXml` restent le contrat
  public, inchangés — aucun changement du MOTEUR ni de ses tests
  (suite JUnit 4 reprise telle quelle).


### Nourrissage `--forge` ↔ contrat d'espace de travail (lot 3-ter)

Quand le projet est servi par un **fournisseur d'espace de travail**, le
pont `:forge-bridge` traduit le contrat en classpath XML (reconfiguration
À CHAUD — `definirClasspath` moteur puis session) :

| Donnée du contrat | Option figée équivalente | Effet moteur |
|---|---|---|
| `modules[].sourceRoots` + `modules[].android.resourceDirs` | `--racine` + `--source` | racines où `res/` est découvert (index des ressources) |
| `modules[].classpathEntries[packaging=aar].exploded` | `--aar` (répétable) | `res/` des bibliothèques (AAR explosés du fournisseur) |
| `modules[].android.androidJar` (parent) | `--platform <rép>` | catalogue XE2/XE3 (widgets, attrs) pré-chauffé |

`--forge` est EXCLUSIF de `--source`/`--platform`/`--aar` (refus code 2).
