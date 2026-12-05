# BANC PROJET RÉEL — `lspxml` (05/12/2026)

> Compte-rendu du banc « projet réel » de la distribution autonome
> `lspxml` : montage, fonctionnalités éprouvées, enseignements de la mise
> au point, résultats mesurés. Le banc vit dans
> [`lsp-xml/moteur/src/test/kotlin/jo/lspxml/launcher/ProjetReelSessionTest.kt`](../moteur/src/test/kotlin/jo/lspxml/launcher/ProjetReelSessionTest.kt),
> son projet dans
> [`lsp-xml/moteur/src/test/resources/projetreel/`](../moteur/src/test/resources/projetreel/).

## 1. Objectif et montage

Le jar DÉPLOYÉ (`build/distribution/lspxml/`) est lancé comme un VRAI
SOUS-PROCESSUS sur stdio (`--racine`) contre un PROJET ANDROID RÉEL commis
dans le dépôt : `AndroidManifest.xml` + `res/` complet (values
strings/colors/themes, layout, menu, drawable) — références
`@string/…`/`@color/…` croisées ENTRE fichiers, et un défaut structurel
délibéré (balise `<item>` non fermée dans le menu). Le projet est copié en
zone temporaire : le banc mute les tampons (didChange) sans toucher au
dépôt.

## 2. La session (10 étapes S01–S10)

| Étape | Fonctionnalité éprouvée | Garantie |
|---|---|---|
| S01 | `initialize` | serverInfo `lspxml`, 13 capabilities clés annoncées |
| S02 | `didOpen` × 7 + diagnostics | le défaut structurel publié PAR NOTIFICATION, message rendu |
| S03 | `didChange` (fermeture de la balise) | republication propre sans re-initialize |
| S04 | complétion après `@string/` | les ressources DU PROJET (index XE3 du `--racine`) |
| S05 | `hover` sur la référence | « string « titre_ecran_principal » — projet, strings.xml » |
| S06 | `definition` (caret DANS le nom) | `strings.xml`, plage de la DÉCLARATION |
| S07 | `references` DEPUIS la déclaration | usages réels : layout ×2 + menu, plages DISTINCTES |
| S08 | `documentSymbol` du manifest | hiérarchie manifest/application |
| S09 | `formatting` | l'indentation exagérée (+4 espaces) est rétablie |
| S10 | `shutdown` + `exit` | arrêt propre du processus, code 0 |

## 3. Enseignements de la mise au point (tout est mesuré)

**Aucun défaut du MOTEUR XML n'a été détecté** — le bilan des correctifs
de l'étape se limite à deux pièces de TEST :

1. **`IndexResourcesTest` « scan increment » était FLAKY** (corrigé au
   commit `lsp-xml(tests):` du 05/12/2026) : le mtime implicite de
   `writeText` peut tomber dans le même grain d'horloge que le scan
   précédent sur un filesystem rapide — le test échouait dans le build
   complet et passait seul. Le mtime est désormais POSÉ explicitement.

2. **Le crash initial du banc était un défaut du HARNais, pas du
   serveur** : le scénario échouait sur `IndexOutOfBoundsException
   Index -1 out of bounds for length 30` — cause : un prédicat de
   recherche qui exigeait un guillemet fermant absent de la ligne
   « frappée » (`indexOfFirst` → -1 → `lignes[-1]`). L'enquête a été
   brouillée par des RAPPORTS XML PÉRIMÉS (des runs ultérieurs échouaient
   à la compilation et l'analyseur relisait le rapport du dernier run
   réel — leçon consignée : toujours vérifier la ligne de pile du run
   COURANT, jamais seulement le message).

Comportements mesurés, verrouillés par le banc comme CONTRATS :
- la `definition` d'une référence `@string/…` rend la cible quand le
  caret est DANS le nom (sur le « @ » : liste vide) ;
- les `references` d'une ressource se requêtent DEPUIS sa déclaration
  (le caret sur la valeur de l'attribut `name`), et rendent les usages
  croisés du PROJET — le layout ET le menu — sans duplication de plage.

## 4. Résultats mesurés

Banc : **1 test (session complète S01–S10), 0 échec** ; suite `:xml:test`
complète : **283 tests, 0 échec, 3 ignorés** (gates, motif documenté).
Chronologie : les publications arrivent en ~1 s après `didOpen`
(débounce 100 ms par URI), la republication après correction à chaud en
~100 ms, chaque étape répond ≤ 100 ms.
