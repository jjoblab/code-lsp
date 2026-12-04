# CHANGELOG — moteur Kotlin LSP (`lspkotlin`)

> Le pack langue est publié sur GitHub Packages à partir de la 1.13.0
> (coordonnées `jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin`, Q-K4 tranché le
> 03/11/2026 — mécanisme miroir `:java`). Les versions antérieures sont
> reconstituées depuis les journaux d'étages
> (`lsp-kotlin/docs/etudes/moteur-kotlin/`) et l'en-tête de version du module.
> Format : **Ajouté / Modifié / Corrigé**.

## 2.0.0 — renommage anglais des identifiants (04/12/2026, lot L2 du plan docs/PLAN-RENOMMAGE-ANGLAIS.md)

- **CHANGEMENT CASSANT — identifiants API en ANGLAIS** (règle
  propriétaire : seuls commentaires/KDoc restent français) : pivots ServiceMoteurLangageKotlin→KotlinLanguageEngineService, MoteurLangageKotlinNoyau→KotlinLanguageEngineCore, SessionLangageKotlin→KotlinLanguageSession ;
  membres, paramètres, variables et tests renommés par dictionnaire ;
  paquets renommés (plis→folds, protocole→protocol…, préfixe de paquet
  STABLE) ; descripteur SPI ServiceLoader RENOMMÉ en conséquence.
- **Intacts** : le VENDOR (grammaire + parseur généré — tiers épinglé,
  jamais renommé), le comportement mesuré (suite du module verte),
  corpus de tests, messages/diagnostics français.
- Consommateurs in-repo (`lsp-host`) : carte exacte propagée ;
  consommateurs EXTERNES : migration par la refonte (2.0.0).


## 1.16.0 — autonomie des serveurs + nourrissage (04/12/2026, branche refonte/autonomie-serveurs)

- **Ajouté** : le serveur est **autonome et complet** — lanceur de ligne
  de commande (`jo.codeide.lsp.kotlin.launcher`, code neuf, miroir
  lspjava, identifiants anglais + KDoc français depuis l'étape 2) :
  `--version`, `--aide`/`--help`/`-h`, `--stdio` (défaut),
  `--port <N>` (TCP localhost, `0` = port libre), `--racine`, `--source`
  (racines additionnelles), `--jar` (répétable, jar ou aar, empreinte de
  contenu sha-256 — le rôle d'hôte attendu par le moteur), `--journal`.
  PAS d'options `--jdk-home`/`--compliance` : la session Kotlin n'expose
  ni home JDK ni compliance (différence assumée, documentée). Le
  nourrissage est documenté dans USAGE.md §6.0.
- **Ajouté** : tâche `:kotlin:distribuer` — distribution prête à l'emploi
  (`bin/lspkotlin[.cmd]`, `lib/lspkotlin.jar` = contenu EXACT de
  l'artefact du module (grammaire vendorée + notices
  `META-INF/vendor-kotlin` + descripteur D6), manifeste `Main-Class` +
  `Class-Path` vers les tiers de `lib/` — jamais fusionnés, ADR 0017 —,
  `LISEZMOI.md`, `LICENSE`, `NOTICE`, zip
  `build/distributions/lspkotlin-<version>.zip`).
- **Ajouté** : fumée CI `LanceurFumeeTest` — jar DÉPLOYÉ en
  sous-processus, session complète initialize → didOpen → hover (grammaire
  vendorée chargée) → shutdown → exit (code 0) + 12 tests unitaires
  d'analyse des arguments.
- **Modifié** : `CapacitesServeur.versionDuPack` devient PUBLIQUE — le
  `--version` du lanceur rend la même version que `serverInfo`, de la même
  source ; `USAGE.md` §6 : le mode autonome devient la voie par défaut.

## 1.15.0 — colorPresentation servi (V-I1) + accueil de la migration :host/:xml (13/11/2026, PUBLIÉE v1.15.0)

- **Corrigé — V-I1 : l'annonce `colorProvider` n'est plus un stub** : la
  garde L0 de l'hôte (CapacitesLspPariteTest, TABLE_KOTLIN) avait révélé
  `colorPresentation` annoncé mais non servi — le service est livré
  (miroir de la parité des tables). Le digeste structurel du corpus
  (fiche 010) est RE-SIGNÉ (le fichier de test rejoint le corpus).
- **Modifié — MIGRATION :host/:xml (décision propriétaire du 13/11)** :
  les modules `:lsp:host` et `:lsp:xml` de codeide-lsp migrent dans CE
  dépôt (`lsp-host/`, `lsp-xml/moteur/` — registres PROVENANCE) ;
  codeide-lsp est archivé et rendu privé après bascule CodeIDE. Le pack
  Kotlin est consommé par l'hôte par SA COORDONNÉE publiée (substitution
  en-build par la racine, POM inchangé pour CodeIDE).

## 1.14.1 — série appareil des 3 passes du gabarit 07 : le dossier d'arbitrage V-H COMPLET (13/11/2026, PUBLIÉE v1.14.1)

- **Ajouté — V-H : le banc de mesure appareil du gabarit 07 ENRICHI**
  (ADR 0124) : `BancMesureAppareil` (750 l. — sections K7/S/F/C/Q/M/H,
  sonde d'environnement déporté, tableau de relevé auto) + kit
  `scripts/kit-mesure-kotlin.sh` (archive 57 Mo, sha256 consigné) +
  `CONSIGNES-MESURE-APPAREIL.md` + transcripts bruts (jamais retouchés).
- **Ajouté — la SÉRIE PROTOCOLAIRE des 3 passes** (moto g06, 12/11,
  17:07/17:11/17:25, espacements ≥ 30 s, **médiane retenue** — gabarit 07
  §2 COMPLET) + la passe témoin 16:59 (conservée hors série) : 4
  transcripts + 2 PV de lecture (`mesures/`, médianes et facteurs
  calculés par code, `scripts/lecture-*.py`).
- **Mesuré — le verdict V-H sur médiane** : H1 **18 985 ms** (×1,9 la
  cible < 10 s), H2 **18 956 ms** (×9,5 la cible < 2 s) — **H2 ≈ H1
  confirmé 3/3** (ratios 0,908/0,998/1,005) : l'option 2 RE-PAYE
  l'amorçage du sous-process K2 à chaque requête, pas de « chaud » sans
  démon. Rejet motivé de l'option 2 sans démon CONFIRMÉ PAR LA SÉRIE ;
  l'option 3 (démon résident) reste la seule voie crédible — verdict
  final au propriétaire (ADR 0124 §10).
- **Mesuré — la baseline appareil du chemin de frappe ACQUISE SUR
  MÉDIANE** : F1-F4 p95 ≤ 9 ms (cible 100, marges ×11 à ×50), S1 249 ms
  (cible 3 s), F6 p99 28 ms (aucune fige), C1 facteur ×1,00, Q1 72 ms,
  zéro réponse périmée 3/3, tas 8→12 Mo. F5 géant 1 803 l. : médiane
  p95 1 411 ms (×4,7 la cible 300 ms — recalibrage ~1 500 ms proposé).
  Q-K7 ACQUIS (4 exécutions, `com.acside`, OpenJDK 17.0.19 aarch64).
- **Modifié** : re-baseline complétion après V-D (rang attendu des
  arguments nommés, ADR 0126 — effet attendu du peseur TYPE ATTENDU) +
  tolérance d'arrondi (5e-4) de la comparaison à la baseline — aucune
  régression (top1 0,938 / MRR 0,958 re-signés par la procédure dédiée).
- Aucun code moteur : les changements sont exclusivement
  banc/tests/docs/scripts (zéro `src/main` — version patch). Validation :
  1 572 tests / 0 échec (793 java + 613 kotlin + 166 socle ; 80 ignorés —
  gates corpus/environnement avec raison) ; CI verte.

## 1.14.0 — le plan « niveau Android Studio » COMPLET : vagues V-A → V-H (12/11/2026, PUBLIÉE v1.14.0)

- **Ajouté — V-I1/V-I2 : le protocole étendu** (ADR 0136 B.2/B.3) : les
  capacités ARBRE (`linkedEditingRange`, `documentColor`,
  `onTypeFormatting`) puis PALIER 2 : `semanticTokens/full` BORNÉ KH1
  (légende contractuelle — jamais la variance), `typeHierarchy`
  (supertypes écrits, sous-types par FQCN), `callHierarchy`
  (entrants/sortants de premier niveau), `codeLens` (occurrences
  documentaires bornées) — matrice **26 annoncées / 0 absentes**,
  jamais annoncée sans être servie.
- **Ajouté — V-D : la complétion smart** (ADR 0126, KC-01/02/04/05) : le
  peseur de TYPE ATTENDU (argument, return, initialisateur, branche
  d'if/when), les CHAÎNES d'extensions applicables (profondeur ≤ 2), les
  constantes DÉJÀ CITÉES d'un `when` déclassées, le contexte OVERRIDE
  (abstraits devant ouverts, signature complète à l'insertion).
- **Ajouté — V-F : actions de source et refactoring** (ADR 0131,
  KC-10/KC-11) : `source.organizeImports` (tri stable idempotent, retrait
  des inutilisés PROUVÉS lexicalement, alias/jokers conservés, doublons
  fusionnés), `refactor.extract` variable bornée (intra-fonction), kinds
  LSP exacts, `codeAction/resolve` identité — cycle P5 ×2.
- **Ajouté — V-G : Gradle KTS & catalogue de versions** (ADR 0130) :
  parseur TOML tolérant, accesseurs `libs.…` par lecture disque SANS
  sync (G4), navigation kts → entrée du catalogue (G5), diagnostic borné
  `kt.cleCatalogueInconnue` (G6) — jamais un appel réseau.
- **Ajouté — V-E : Android réel** (ADR 0127/0128/0129) : le scan DÉDIÉ
  post-build des racines `build/generated` (levée de H2, priorité
  « généré réel > light », coupure des synthétiques, convention
  `estNomGenere` BORNÉE PAR PREUVE), les plugins déclaratifs
  (`@Composable`/`suspend` au survol, Parcelize : supertype
  `Parcelable` INJECTÉ), le namespace du `build.gradle.kts` PRIME le
  paquet du manifest (AGP ≥ 8).
- **Ajouté — V-H : le mode profond K2 optionnel** (ADR 0124 option 2,
  germe) : `ModeProfondK2` derrière drapeau DÉSACTIVÉ par défaut —
  l'oracle du banc en service optionnel, provenance `palier 3`
  étiquetée (ADR 0122), repli palier 1/2 immédiat, échec du processus
  déporté = repli silencieux ; le verdict final (mesures moto g06 +
  Q-K7) reste au propriétaire.
- **Validation** : 613 tests / 0 échec (577 → 613 sur la mission) ;
  re-signatures du digeste de parité à chaque vague (E-K9 consigné) ;
  CI 10 jobs inchangée.

## V-A — vague « Fiabilité » du plan niveau Android Studio (12/11/2026)

- **Corrigé — les HUIT familles de faux positifs mesurées (GK-002)** : la
  P1 auto-corpus passe de **980 FP (28,05/1 000 l.) à 0 FP (0,000/1 000 l.
  — mode strict VERT)** — gardes partagées noms nus ↔ chemins FQN
  (`it.name`, `this.x`), chemins amorce connus (racines `jo`/`org` muettes),
  catalogue KP8 élargi (imports implicites `kotlin.*` : IntArray,
  ArrayDeque, LazyThreadSafetyMode, Charsets, Comparator…), paramètres de
  type `T`, zone de construction de la clause super, récepteur d'extension
  dans la pile des this, compagnons des supertypes à la clôture, supertype
  délégué (`by`), cible gauche de `kt.valReassign` + définition garantie,
  témoins d'arité (fonctions nichées, constructeurs secondaires), smart
  casts étendus (when à sujet, elvis terminal, disjonction, while,
  requireNotNull, accès sûr), extensions à récepteur nullable, références
  appelables `x::m` vérifiées par sélecteur.
- **Ajouté — SPI mémoire neutre** (GK-031, ADR 0117/0134) :
  `NiveauMemoireKotlin` + `SessionLangageKotlin.reduireMemoire(niveau)` —
  l'hôte traduit ses rappels `onTrimMemory` en niveaux neutres, la session
  vidange ce qui se reconstruit (caches vue JVM dès FAIBLE, annuaires et
  gels dès CRITIQUE) ; documents, époque et index persistants ne partent
  jamais.
- **Ajouté — budgets d'octets** (ADR 0117/0134) : les 7 caches de la vue
  JVM portent chacun un plafond d'octets ESTIMÉS (512 KiB – 4 MiB) avec
  vidange totale au plafond (`CacheBorneOctets`) + observabilité
  (`occupationOctetsEstimee`).
- **Ajouté — fraîcheur inter-fichiers par empreinte STAT** (GK-038, miroir
  Java ADR 0025) : sonde throttlée (500 ms) au consult — un fichier
  modifié hors éditeur déclenche la passe delta-only asynchrone ; le
  consult suivant voit l'état frais.
- **Modifié — complétion** : à préfixe VIDE, la source du catalogue KP8 se
  borne à 80 types (ordre alphabétique déterministe) pour que le TÉMOIN
  mots-clés du régime de repli (fiche 043) survive au plafond
  d'affichage 120 malgré l'élargissement du catalogue ; à préfixe non
  vide le catalogue reste intégral (banc de qualité re-signé VERT).
- Suite : **542 tests verts** (534 + 6 mémoire + 2 fraîcheur) ; digeste de
  parité re-signé (E-K9 consigné au journal V-A — le corpus EST le
  module, les correctifs en modifient les sources).

## 1.13.0 — version unifiée par la fusion + PREMIÈRE PUBLICATION (03/11/2026, PUBLIÉE v1.13.0)

- **Modifié** : la version du dépôt est unifiée à **1.13.0** par la fusion
  des branches d'étude (la version vient du projet racine) — seul
  `version.properties` change dans le jar (991 021 → 991 023 o, +2 o,
  385/386 entrées identiques — preuve par CRC, mesure du 03/11/2026) ;
  aucun `1.0.0` codé en dur dans les tests, `minApp` du descripteur de
  pack indépendant.
- **Ajouté** : **publication Maven du pack langue** (Q-K4 — ADR 0136,
  GK-028) — coordonnées `jo.codeide.lsp.kotlin:jo-codeide-lsp-kotlin`,
  dépôt `maven.pkg.github.com/jjoblab/code-lsp`, déclencheur tag `v*`
  partagé avec le moteur Java (workflow `publish.yml`) ; l'artefact
  embarque code neuf + grammaire vendorée (notices
  `META-INF/vendor-kotlin`) + descripteur D6 généré (`id=jo-codeide-lsp-kotlin`,
  `version=1.13.0`, `minApp=1.0.0`, `grammaire=v2.3.0` — vérifié dans le
  jar `publishToMavenLocal` du 03/11/2026) + jar sources (descripteur
  exclu) ; POM : syntax-api 0.3.340, kotlin-metadata-jvm 2.2.10 et
  lsp4j 0.21.2 en scope runtime (le câble 0.22.0 reste porté par l'hôte).

## 1.0.0 — programme des étages 0–6 + transverse T (30–31/10/2026, NON PUBLIÉE)

Clos **sur preuve mécanique** le 31/10/2026 (CI verte 10/10, run 41165869078 :
cahier **469/469** comportements + 12 cas dorés, bancs signés, dex d8
26 590 méthodes / 4,10 Mo sous seuils).

- **Ajouté — étage 0 (amorçage, 30/10)** : module `:kotlin`, grammaire
  officielle vendorée v2.3.0 (ré-obtention amont), suite de parité +
  baseline, CI dex/scan/seuils, gabarit appareil.
- **Ajouté — étage 1 (30/10)** : façade `Kt*` (fiche 013) ; session
  documents (fiches 049/042 — SPI `api/`) ; scan projet paresseux (fiche
  041) — suite 72 tests verts.
- **Ajouté — étage 2 (31/10)** : classpath et index (fiches 002–005,
  008/009, 034) — reprises contrôlées R4/R5, index dédié
  `kotlin-appelables/*.kidx`.
- **Ajouté — étage 3 (31/10)** : complétion et classement avec banc de
  qualité à **baseline signée** (étage 3).
- **Ajouté — étage 4 (31/10)** : confort (formatage, imports, pliage —
  reprises R6/R7/R8), diagnostics `kt.*`.
- **Ajouté — étage 5 (31/10)** : renommage sûr / WorkspaceEdit — 5 cas dorés
  (41/41 comportements confort, E-K8 sous seuils : 26 040 méthodes /
  4,00 Mo).
- **Ajouté — étage 6 (31/10)** : **serveur LSP4J + protocole riche** —
  cycle de vie cinq états, époque copy-on-write (0 réponse périmée),
  **matrice paritaire** (19 annoncées / 7 absentes honnêtes), convertisseur
  UTF-16, publicateur débouncé 50 ms, descripteur de pack (fiche 001) ;
  38 comportements + 7 cas dorés protocole (suite 522 tests).
- **Ajouté — transverse T (31/10)** : fiche 021 (mesures perf), 12 cas
  dorés, digeste de parité re-signé au fil des vagues (401 → 411 → 432
  fichiers).

## Étude post-clôture « niveau Android Studio » (31/10/2026 — diff DOCUMENT SEUL)

- **Ajouté (documentation)** : audit du moteur (KH1–KH16 confirmés avec
  preuves), référence Android Studio, matrice d'écarts GK-001…GK-038
  priorisée P0–P3, plan par vagues V-A…V-I (112–192 j-h [estimé]), ADR
  0131–0136 (toutes Proposées — amendements datés aux 8 ADR impactées),
  synthèse et recommandation (paliers 1/2/3 chiffrés, décisions demandées).
- Décisions propriétaire reçues le 31/10 : P-K1 (audit similarité GPL) et
  P-K2 (conditions des artefacts binaires) **levées** — le dernier
  bloqueur de la publication du pack est levé (Q-K4 reste à exécuter).

---

## Tailles de l'artefact (mesurées)

| Date / état | Jar du moteur | Source |
|---|---:|---|
| Clôture étage 5 (31/10) | 892 147 o | journal étage 6 §9.3 |
| Clôture étage 6 (31/10) | 990 859 o | journal étage 6 §9.3 |
| Tête d'étude (8856b95, 31/10) | 991 021 o (`kotlin-1.0.0.jar`) | build local 03/11/2026 |
| Tête fusionnée 1.13.0 (03/11) | **991 023 o** (`kotlin-1.13.0.jar`) | build local 03/11/2026 — 385/386 entrées identiques par CRC, seule `version.properties` change |

Budget dex (pile chaude, CI) : **26 590 method_ids / classes.dex
4 294 352 o (4,10 Mo)** — identique avant/après réorganisation (runs 41196064353
et 41511834656) ; câble lsp4j non compté (porté par l'hôte).
