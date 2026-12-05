# BANC PROJET RÉEL — `lspjava` (05/12/2026)

> Compte-rendu du banc « projet réel » ajouté à la distribution autonome
> `lspjava` : montage, fonctionnalités éprouvées, problèmes détectés et
> corrigés, résultats mesurés. Le banc vit dans
> [`lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/launcher/ProjetReelSessionTest.kt`](../moteur/src/test/kotlin/jo/codeide/lsp/java/launcher/ProjetReelSessionTest.kt),
> son projet dans
> [`lsp-java/moteur/src/test/resources/projetreel/`](../moteur/src/test/resources/projetreel/).

## 1. Objectif et montage

La fumée (`LauncherSmokeTest`) prouve que le jar démarre et tient UNE
session minimale (un fichier temporaire, un hover). Le banc projet réel
éprouve ce qu'un ÉDITEUR vit vraiment : le jar DÉPLOYÉ (celui de
`build/distribution/lspjava/`) est lancé comme un VRAI sous-processus
(`java -jar lspjava.jar --stdio --racine <projet>`) contre un PROJET
COMPLET commis dans le dépôt, et la session traverse chaque famille de
fonctionnalités dans l'ordre d'une vraie séance de travail.

Le projet réel : 6 classes Java sur 3 paquets (`biblio.model`,
`biblio.service`, `biblio.util`), références croisées (interface +
implémentation, constructeurs inter-paquets, appels CHAÎNÉS sur 3
lignes), une ERREUR DÉLIBÉRÉE (méthode `valideIsbn` inexistante — la
vraie s'appelle `estValide`) et un validateur utilitaire. Le projet est
copié en zone temporaire par le test : le banc mute les tampons
(didChange) sans toucher au dépôt.

## 2. La session (13 étapes S01–S13)

| Étape | Fonctionnalité éprouvée | Garantie |
|---|---|---|
| S01 | `initialize` | serverInfo `lspjava`, 17 capabilities clés annoncées, sync plein texte |
| S02 | `didOpen` × 6 + diagnostics | publication PAR NOTIFICATION, erreur ecj EXACTE (`ecj:67108964`, sévérité 1, ligne du défaut), aucun faux positif `WrongPackageStatement` |
| S03 | `didChange` (correction) | REPUBLATION propre sans re-initialize (critère INTEGRATION) |
| S04 | `hover` | signature résolue inter-fichiers (`java.util.List<biblio.model.Livre>`) |
| S05 | complétion membre | les 4 membres du projet après `livre.`, kind Méthode |
| S06 | complétion import | sous-paquets réels (`model`, `service`, `util`), kind Module |
| S07 | `definition` | croisée inter-paquets → `Livre.java` à la déclaration |
| S08 | `references` | 3 usages DISTINCTS du chaînage `.ajouter(…).ajouter(…).ajouter(…)` |
| S09 | `rename` | 3 éditions DISTINCTES + la déclaration — jamais la même plage deux fois |
| S10 | `documentSymbol` | hiérarchie classe + membres, kinds exacts |
| S11 | `signatureHelp` | libellé `rechercherParTitre(java.lang.String fragment)` |
| S12 | `formatting` | l'indentation déformée (corps à 4 espaces au lieu de 8) est RÉTABLIE |
| S13 | `shutdown` + `exit` | arrêt propre du processus, code de sortie 0 |

## 3. Problèmes détectés — et corrigés

Le banc est né du mandat « tests de projet réel pour voir si les LSP
fonctionnent correctement, et corriger les problèmes détectés ». Quatre
problèmes réels ont été trouvés sur le seul LSP Java :

### P-1 — Documentation fausse : l'option `--root` n'existe pas

`USAGE.md`, `README.md` et `CHANGELOG.md` documentaient
`bin/lspjava --root <rép>` : le binaire REFUSE `--root` (code de sortie
2, « argument inconnu ») — l'option réelle est `--racine`. Toute
personne suivant la documentation mot à mot obtenait un refus.
**Correctif** : les cinq documents concernés citent `--racine`
(y compris le journal de refonte).

### P-2 — `WrongPackageStatement` : faux positif sur chaque fichier

L'inspection calculait le paquet attendu depuis le chemin COMPLET du
document — or en production le chemin logique est ABSOLU
(`/tmp/…/src/main/java/biblio/App.java`) : l'inspection fabriquait
« tmp.…src.main.java.biblio » et signalait CHAQUE fichier d'un vrai
projet. Les tests existants passaient à côté : leurs chemins d'essai
(`demo/Main.java`) étaient courts.
**Correctif** : le paquet attendu se calcule RELATIF à la racine source
porteuse (`ContextInspection.roots`, plus long préfixe) ; sans racine
porteuse, le contrôle se tait (jamais de paquet deviné). Régression
verrouillée par deux nouveaux tests d'`InspectionsTest`.

### P-3 — Usages et renommage dupliqués sur les appels CHAÎNÉS (gravé)

`references`, `rename` et `documentHighlight` rendaient les usages d'un
envoi chaîné `.ajouter(…).ajouter(…).ajouter(…)` TOUS sur la position du
PREMIER maillon : le `sourceStart` d'un `MessageSend` couvre tout le
chaînage, et la recherche du sélecteur depuis là trouve le premier
maillon. Un client appliquant le renommage éditait TROIS FOIS la même
plage et laissait le code cassé.
**Correctif** : `ReadAst.rangeSelector` (nouveau) lit la position EXACTE
du sélecteur (`nameSourcePosition`, compact JDT) — utilisée par les
collecteurs d'usages, de renommage et de change-signature. Régression
verrouillée par S08/S09 (plages distinctes, une par ligne).

### P-4 — `references` sans `context` : erreur interne (NPE)

Un client omettant `context` (champ requis par la spec, mais des
clients réels l'omettent) recevait `-32603` :
`ReferenceParams.getContext()` est null et le serveur déréférence sans
garde.
**Correctif** : `context?.isIncludeDeclaration ?: false` — la requête
répond TOUJOURS (déclaration exclue par défaut), jamais d'erreur
interne pour un champ absent.

## 4. Résultats mesurés

Suite du banc : **13/13 verts** (session complète, JDK 21, ~1,4 s
d'exécution du scénario S01→S13 hors démarrage). Chronologie mesurée
sur le run du 05/12/2026 :

- publications de diagnostics des 6 fichiers : **≤ 1,3 s** après
  `didOpen` (l'erreur d'App.java publiée à ~1,1 s, tampon à froid) ;
- republication propre après la correction à chaud : **~100 ms** ;
- chaque étape de navigation (hover, définition, usages, renommage,
  symboles, formatage) : **≤ 100 ms**.

La suite complète `:java:test` (banc compris) reste verte après les
quatre correctifs — compte-rendu d'exécution dans le journal de
refonte (`docs/REFONTE-AUTONOMIE-SERVEURS.md`).
