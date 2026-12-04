# lspxml — serveur de langage XML autonome (CodeIDE)

Ce dossier est le serveur de langage XML **`lspxml`** de CodeIDE, prêt à
l'emploi : aucun montage à écrire, aucun jeton de dépôt Maven, aucune
construction Gradle. Un JDK 17 (ou plus récent) suffit.

## Démarrage en 10 secondes

```sh
bin/lspxml --version            # vérifie : « lspxml <version> »
bin/lspxml                      # serveur LSP sur stdio (transport par défaut)
bin/lspxml --aide               # toutes les options
```

Câblage type dans un éditeur (transport stdio), nourri pour un projet
Android :

```sh
bin/lspxml --racine <projet>/app/src/main \
           --platform <sdk>/platforms/android-37.2 \
           --aar <cache-gradle>/transforms-*/transformed/appcompat-*/jars/*.aar
```

## Nourrissage (ce que le moteur attend pour travailler à pleine capacité)

| Option | Effet |
|---|---|
| `--racine <rép>` | racine des sources (les `res/` y sont découverts) |
| `--source <rép>` | racine source additionnelle — répétable |
| `--platform <rép>` | dossier `platforms/android-XX` du SDK : catalogue des widgets et attributs |
| `--aar <fichier>` | AAR d'une dépendance (répétable) : ressources Material/AndroidX |

Sans nourrissage : régime dégradé **honnête** — syntaxe + règles
structurelles seules (le moteur ne signale jamais de balise inconnue sans
la vue de noms du classpath Java, nourrissage réservé à l'hôte).

## Autres options

| Option | Effet |
|---|---|
| `--stdio` | transport stdio (défaut) |
| `--port <N>` | transport TCP sur localhost ; `0` = port libre, affiché sur stderr |
| `--journal <fichier>` | journalisation dans un fichier (défaut : stderr) |
| `--version` / `-V` | afficher la version puis sortir |
| `--aide` / `--help` / `-h` | l'aide complète |

Les options à valeur s'écrivent `--option valeur` ou `--option=valeur`.
Sur stdio, **stdout porte le protocole** ; les bannières et le journal vont
sur stderr.

## Contenu du dossier

```
bin/lspxml, bin/lspxml.cmd   scripts de lancement (sh / cmd)
lib/lspxml.jar                jar du serveur : moteur + couche protocole
                              (lsp4j) + lanceur, Main-Class et Class-Path
                              dans le manifeste
lib/*.jar                     dépendances tierces (lsp4j EPL-2.0, gson,
                              kotlin-stdlib Apache-2.0)
LICENSE, NOTICE               Apache-2.0 et chaîne de licences
```

## Protocole

LSP 3.17 sur JSON-RPC : `initialize` / `initialized` / cycle de documents /
`shutdown` / `exit`. Capabilities servies : complétion, survol,
définitions, références, surlignage, symboles, pliage, formatage (document
et plage), renommage préparé, actions de code (quickfix), couleurs de
document, plages de sélection, édition liée. Absents assumés :
jetons sémantiques, lentilles, symboles d'espace.

## Licences

Ce dossier redistribue le moteur XML (`lspxml.jar`, Apache-2.0) et des
bibliothèques tierces — le détail exact et les obligations dans `LICENSE`
et `NOTICE`.
