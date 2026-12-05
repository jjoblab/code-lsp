# 02 — Serveurs de référence : comment les serveurs LSP modernes sont alimentés

> Étude du 05/12/2026, menée avant toute conception du pont
> `:forge-bridge` (chantier `docs/REFONTE-FOURNISSEUR-ESPACE-TRAVAIL.md`).
> Objectif du propriétaire : « consulter d'autres serveurs LSP Java,
> Kotlin, XML pour voir comment c'est fait généralement, éviter toute
> mauvaise architecture, ne pas s'écarter de ce qui se fait de nos
> jours — comme ça les LSP de code-lsp seront compatibles avec d'autres
> moteurs ». Les serveurs étudiés ne figurent PAS tous sur la liste
> blanche des références nommables : les comportements observés sont
> décrits pour eux-mêmes, seuls les projets de la liste blanche sont
> nommés.

## 1. Ce que fait la majorité des serveurs LSP modernes

Le consensus observé (2026) chez les serveurs alimentés par un moteur de
build est une séparation en QUATRE couches, chacune remplaçable :

1. **le noyau d'analyse** — réutilisé, jamais réécrit (compilateur
   existant embarqué, ou analyseur d'IDE) ;
2. **la couche LSP** (LSP4J) — la traduction des capacités du noyau ;
3. **les importeurs de projet** — découplés et ordonnés : build tool
   d'abord, repli tolérant ensuite, mode fichier isolé en dernier ;
4. **la source de vérité du build** — un canal DÉDIÉ vers le moteur de
   build (protocole de build séparé, ou API d'outillage embarquée),
   qui fournit modules, racines, classpath, sources générées.

Point clé pour notre refonte : **personne ne met la lecture du build dans
le moteur d'analyse**. Le moteur consomme un modèle de workspace déjà
constitué ; la constitution (import, résolution, rafraîchissement) vit
dans une couche séparée — exactement la séparation
« moteur / pont / fournisseur » du plan de mission.

## 2. Le rafraîchissement à chaud du classpath

Le triptyque observé partout :

- **observation des descripteurs de build** (notification standard
  `workspace/didChangeWatchedFiles`) avec **condensé/digest** des
  descripteurs pour ne réimporter que ce qui a réellement changé ;
- **traitement des événements sur un fil séparé** du fil protocole ;
- **une resynchronisation par re-quête du fournisseur** (requête
  propriétaire au-dessus de LSP, réglable : jamais automatique / à
  la demande / toujours) — JAMAIS un redémarrage du serveur.

Le pendant : le changement de classpath se pousse **en masse et par
lot** (une requête par cible, batch des cibles), pas entrée par entrée.

## 3. Les sources générées (KSP/APT, ViewBinding…)

Observé : le serveur d'analyse ne FABRIQUE pas les sources générées —
il les **reçoit comme racines supplémentaires** du moteur de build, qui
les marque « générées ». La réactivité à la frappe sur les ressources
vivant (classes light) est un complément local, jamais un substitut :
les deux coexistent, avec frontière claire — le plan de mission (lot 4 :
`R` et ViewBinding light au LSP, configurés par le contrat ;
KSP/Room/Hilt générés par le fournisseur) suit exactement ce partage.

## 4. Pièges d'architecture à éviter (observés comme causes d'échec)

1. **dépendre des API internes d'un compilateur** — le serveur
   communautaire Kotlin qui a fait ce choix est aujourd'hui déprécié
   pour cette raison (cassé à chaque version du compilateur) ;
2. **import monolithique bloquant dans `initialize`** — les diagnostics
   doivent pouvoir démarrer en mode dégradé pendant l'import ;
   l'import doit être observable (progression) et non bloquant ;
3. **régénérer tout le workspace à chaque événement de watcher** —
   digests et batching obligatoires ;
4. **couplage fort client ↔ serveur** (bundles injectés par le client,
   parties propriétaires) — pour un IDE mobile il faut un serveur
   stdio/TCP auto-suffisant, embarquable ;
5. **un seul canal de build sans repli** — exclut les projets sans build
   ; le repli tolérant doit être la porte de sortie permanente.

## 5. Invariants de compatibilité LSP 3.17 (multi-clients)

Pour que nos serveurs restent consommables par des clients divers
(éditeur mobile, VS Code, Neovim) :

- ne compter QUE sur le LSP standard pour le socle ; les extensions
  propriétaires (`x-codeide.…`, requête de resynchronisation) restent
  des optimisations optionnelles — un client standard doit fonctionner
  sans elles ;
- la configuration passe par `initializationOptions` /
  `workspace/didChangeConfiguration` (le pont n'impose PAS sa
  configuration par fichier : l'option `--forge` de la ligne de
  commande est notre extension locale, la porte standard reste
  disponible) ;
- transports stdio ET TCP (le pattern observé : le client crée la
  connexion) — déjà livré par les lanceurs autonomes.

## 6. Conclusion pour la refonte

Le plan de mission est confirmé point par point par les pratiques
observées : un **contrat de données dédié et versionné** entre le pont
et le fournisseur (l'équivalent du protocole de build observé chez les
serveurs de référence), un **pont séparé des moteurs** (l'équivalent de
la couche importeur), le **repli tolérant permanent** (l'équivalent du
mode fichier isolé), et le **rafraîchissement à chaud par notification +
digest** (l'équivalent du triptyque watchers). La conformité
« multi-moteurs » demandée par le propriétaire s'obtient par la neutralité
du contrat : il ne mentionne AUCUN fournisseur — un fournisseur Gradle
de bureau pourrait l'implémenter demain sans toucher aux moteurs.
