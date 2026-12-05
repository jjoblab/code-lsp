# lspjava — serveur de langage Java autonome (CodeIDE)

Ce dossier est le serveur de langage Java **`lspjava`** de CodeIDE, prêt à
l'emploi : aucun montage à écrire, aucun jeton de dépôt Maven, aucune
construction Gradle. Un JDK 17 (ou plus récent) suffit.

## Démarrage en 10 secondes

```sh
bin/lspjava --version            # vérifie : « lspjava <version> »
bin/lspjava                      # serveur LSP sur stdio (transport par défaut)
bin/lspjava --aide               # toutes les options
```

Câblage type dans un éditeur (transport stdio) :

```sh
bin/lspjava --racine /chemin/du/projet
```

## Options de la ligne de commande

| Option | Effet |
|---|---|
| `--stdio` | transport stdio (défaut) |
| `--port <N>` | transport TCP sur localhost ; `0` = port libre, affiché sur stderr |
| `--racine <rép>` | racine du projet analysé (défaut : `rootUri` de `initialize`) |
| `--forge <rép>` | régime VIVANT : le projet est servi par un fournisseur d'espace de travail (contrat `<rép>/.forge/workspace-contract.json`) — EXCLUSIF avec `--jar`, `--source`, `--android-jar` (le fournisseur apporte le classpath lui-même) |
| `--source <rép>` | racine source ADDITIONNELLE — répétable (modules frères, générés) |
| `--jar <fichier>` | jar du classpath du projet — répétable, ordre conservé (les `-sources.jar` du cache Gradle nourrissent la source décompilée) |
| `--android-jar <f>` | `android.jar` de la plateforme — allume le régime pré-classpath (`android.*`, modèle Android) |
| `--jdk-home <rép>` | JDK de compilation du projet (défaut : JDK courant) |
| `--compliance <N>` | niveau de compliance du projet (défaut : 17) |
| `--journal <fichier>` | journalisation dans un fichier (défaut : stderr) |
| `--version` / `-V` | afficher la version puis sortir |
| `--aide` / `--help` / `-h` | l'aide complète |

Les options à valeur s'écrivent `--option valeur` ou `--option=valeur`.
Sur stdio, **stdout porte le protocole** ; les bannières et le journal vont
sur stderr (jamais sur stdout).

## Contenu du dossier

```
bin/lspjava, bin/lspjava.cmd   scripts de lancement (sh / cmd)
lib/lspjava.jar                jar du serveur : moteur + lanceur, Main-Class
                               et Class-Path dans le manifeste
lib/ecj-3.40.0-art.jar         compilateur ecj 3.40.0 patché (compagnon,
                               EPL-2.0 — jamais fusionné dans lspjava.jar)
lib/forge-bridge-<v>.jar      le pont « espace de travail » (crochet SPI
                               découvert par ServiceLoader — allume --forge)
lib/*.jar                      dépendances tierces (lsp4j EPL-2.0, gson,
                               kotlin-stdlib Apache-2.0)
LICENSE, NOTICE                Apache-2.0 et chaîne de licences
```

## Protocole

LSP 3.17 sur JSON-RPC : `initialize` / `initialized` / cycle de documents /
`shutdown` / `exit`. La surface exacte (capabilities, extensions maison,
limites documentées) est décrite dans `lsp-java/USAGE.md` du dépôt
`github.com/jjoblab/code-lsp`.

## Licences

Ce dossier redistribue le moteur (`lspjava.jar`, Apache-2.0), le jar
compagnon `ecj-3.40.0-art.jar` (EPL-2.0, modifications consignées dans le
jar : `META-INF/ECJ-ART-MODIFICATIONS.txt`) et des bibliothèques tierces —
le détail exact et les obligations dans `LICENSE` et `NOTICE`.
