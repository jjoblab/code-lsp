# lspkotlin — serveur de langage Kotlin autonome (CodeIDE)

Ce dossier est le serveur de langage Kotlin **`lspkotlin`** de CodeIDE,
prêt à l'emploi : aucun montage à écrire, aucun jeton de dépôt Maven,
aucune construction Gradle. Un JDK 17 (ou plus récent) suffit.

## Démarrage en 10 secondes

```sh
bin/lspkotlin --version          # vérifie : « lspkotlin <version> »
bin/lspkotlin                    # serveur LSP sur stdio (transport par défaut)
bin/lspkotlin --aide             # toutes les options
```

Câblage type dans un éditeur (transport stdio) :

```sh
bin/lspkotlin --racine /chemin/du/projet
```

## Options de la ligne de commande

| Option | Effet |
|---|---|
| `--stdio` | transport stdio (défaut) |
| `--port <N>` | transport TCP sur localhost ; `0` = port libre, affiché sur stderr |
| `--racine <rép>` | racine des sources du projet (défaut : `rootUri` de `initialize`) |
| `--source <rép>` | racine source ADDITIONNELLE — répétable (modules frères) |
| `--jar <fichier>` | jar/aar du classpath du projet — répétable, ordre conservé (AAR normalisés du cache Gradle compris) |
| `--journal <fichier>` | journalisation dans un fichier (défaut : stderr) |
| `--version` / `-V` | afficher la version puis sortir |
| `--aide` / `--help` / `-h` | l'aide complète |

Les options à valeur s'écrivent `--option valeur` ou `--option=valeur`.
Sur stdio, **stdout porte le protocole** ; les bannières et le journal vont
sur stderr (jamais sur stdout).

## Contenu du dossier

```
bin/lspkotlin, bin/lspkotlin.cmd scripts de lancement (sh / cmd)
lib/lspkotlin.jar               jar du serveur : moteur + grammaire
                                vendorée + lanceur, Main-Class et
                                Class-Path dans le manifeste
lib/*.jar                       dépendances tierces (lsp4j EPL-2.0, gson,
                                syntax-api/grammaire, kotlin-stdlib…)
LICENSE, NOTICE                 Apache-2.0 et chaîne de licences
```

## Protocole

LSP 3.17 sur JSON-RPC : `initialize` / `initialized` / cycle de documents /
`shutdown` / `exit`. La surface exacte (capabilities servies, absences
assumées — pas de jetons sémantiques ni de lentilles, la matrice fait foi)
est décrite dans `lsp-kotlin/USAGE.md` du dépôt `github.com/jjoblab/code-lsp`.

## Licences

Ce dossier redistribue le moteur et sa grammaire vendorée (`lspkotlin.jar`,
Apache-2.0 — notices dans le jar : `META-INF/vendor-kotlin/`) et des
bibliothèques tierces — le détail exact et les obligations dans `LICENSE`
et `NOTICE`.
