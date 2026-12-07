# ADR 0002 — Topologie des processus et budget mémoire de l'appareil

- **Statut** : Accepté (lot 7 de la refonte « code-lsp alimenté par un
  fournisseur d'espace de travail » — mesures du 07/12/2026)
- **Date** : 2026-12-07
- **Chantier** : [docs/REFONTE-FOURNISSEUR-ESPACE-TRAVAIL.md](../REFONTE-FOURNISSEUR-ESPACE-TRAVAIL.md)
  (branche `refonte/forge-bridge`)
- **Succède à** : ADR 0001 (le contrat neutre) ; budgets vagues V-F3/V-F4
  des moteurs (`onTrimMemory`, budgets d'octets — ADR 0029 phases 3-4 de
  `lsp-java`)

## Contexte

L'application embarque désormais cinq processus ART potentiels : le moteur
Forge, son travailleur compilateur, et trois serveurs LSP (Java, Kotlin,
XML). Le plan de mission exigeait de **mesurer avant de décider** la
topologie (options A/B/C ci-dessous), sur l'appareil de référence, en
édition d'un projet Compose moyen.

## Mesures (banc du 07/12/2026, sandbox de référence)

Banc : projet `application-compose` de Forge (module Compose moyen), session
d'édition compressée de 60 s par option — `didOpen` + un `didChange`
/seconde sur `MainActivity.kt` et `AndroidManifest.xml`, serveurs réels en
processus séparés (distributions `bin/lspXXX`), RSS mesuré par `/proc`
toutes les 5 s. Le moteur Forge (EngineMain, protocole 15) vit en tête.
Scripts persistés : `scripts/mesurer-lot7.sh`, `scripts/lot7-edition.py`,
`scripts/lot7-option-a.py` (mesures `lot7-mesures-{A,B,C}.jsonl`).

| Topologie | Processus | RSS moyen | RSS max | Total mesuré |
|---|---|---|---|---|
| **A. Deux LSP dans une JVM** (kotlin+xml fusionnés) | 1 JVM + Forge | 89 Mo (JVM) + 15 Mo (Forge) | 97 Mo | **≈ 104 Mo** |
| **B. Un processus par LSP** (nominal actuel) | 3 LSP + Forge | 90 + 70 + 15 (lspjava vide) + 15 | 95 + 72 + 15 | **≈ 176 Mo** |
| **C. Analyse Java confiée au travailleur Forge** | 2 LSP + Forge(+travailleur) | 87 + 67 + 15 | 94 + 69 | **≈ 169 Mo** |

Lecture honnête des mesures :

- le serveur **lspjava à vide** (aucun document ouvert) tient à ~15 Mo :
  son coût réel ne paraît qu'à l'usage — c'est le régime du banc qui le
  laisse inactif, pas une propriété de l'option B ;
- **l'option A économise ~72 Mo** (une seule JVM pour deux moteurs : un
  seul runtime, un seul tas, un jeu de classes partagé) — c'est l'écart
  mesuré le plus robuste du banc ;
- l'option C ne gagne que ~7 Mo dans CE banc (lspjava est inactif) : son
  vrai gain serait ailleurs (un seul ECJ chargé côté Forge) mais au prix
  d'un couplage protocolaire que le plan jugeait prématuré ;
- le moteur Forge au repos tient à **15 Mo** — le budget dominant reste
  le couple kotlin+xml (≈ 160 Mo en processus séparés).

## Décision

1. **Topologie B conservée par défaut** (un processus par LSP) : isolation
   des pannes — un plantage n'emporte qu'un langage, le critère
   opérationnel du plan ; le surcoût mesuré (72 Mo vs A) est acceptable
   au budget V-F4.
2. **Le pont `:forge-bridge` pose un budget mémoire documenté de
   190 Mo** pour l'ensemble (Forge + 3 LSP + marge de travail des caches
   d'index), à relayer depuis l'application : les seuils d'alerte V-F3
   (`onTrimMemory` déjà relayé par chaque moteur) restent la régulation
   courante — ce budget est le plafond observé, pas un cap dur.
3. **Option A notée pour une vague suivante** (les lecteurs de zip et le
   registre de classpath partageables) : l'écart mesuré (72 Mo) la rend
   attractive si l'appareil de référence contraint le budget ; elle
   exige une cloison interne (un langage qui plante ne tue pas les deux).
4. **Option C rejetée pour l'instant** : gain de banc nul à lspjava
   inactif ; couplage analyse-Java/Forge prématuré (le plan de mission le
   conditionnait à un arbitrage que les mesures ne justifient pas).

## Conséquences

- La régulation mémoire reste **par moteur** (V-F3/V-F4 : `onTrimMemory`
  de chaque serveur LSP, déjà en place — `PressureMemory` côté Java,
  relais multi-modules du shim côté `CompilationEnvironment`) : aucun
  changement de code n'est requis par cet ADR.
- Le banc de mesure est **persisté et rejouable** (`scripts/mesurer-lot7.sh`)
  : la décision se ré-évalue sur l'appareil réel de référence en un tour.
- Le budget de 190 Mo et les mesures alimentent la documentation de
  déploiement de l'application (relais `onTrimMemory` applicatif →
  chaque serveur, déjà branché par les budgets V-F3).

## Références

- Plan de mission, lot 7 (« mesurer avant de décider », options A/B/C) ;
- ADR 0011 `lsp-java` (mémoire et cycle de vie), ADR 0029 phases 3-4
  (budgets V-F3/V-F4) ;
- Bancs : `lot7-mesures-{A,B,C}.jsonl` (échantillons bruts, 5 s d'intervalle).
