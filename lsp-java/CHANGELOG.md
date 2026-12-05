# CHANGELOG — engine Java LSP (`lspjava`)

> Reconstitué since les en-têtes of version du `build.gradle.kts` root
> (l. 17–408), les messages of commits et le registry of publication
> (GitHub Packages, tailles mesurées le 03/11/2026). Le contenu complet of
> chaque version (validation, pièges, référentiels) vit dans l'en-tête of
> version cité. Format : **Ajouté / Modifié / Corrigé**.

## 2.0.0 — renommage anglais des identifiants (04/12/2026, lot L1 du plan docs/PLAN-RENOMMAGE-ANGLAIS.md)

- **CHANGEMENT CASSANT — identifiants API en ANGLAIS** (règle propriétaire :
  seuls commentaires/KDoc restent français) : MoteurJava→JavaEngine,
  ServeurLangageJava→JavaLanguageServer, EnvironnementCompilation→
  CompilationEnvironment, CapacitesServeur→ServerCapabilityCatalog,
  ConvertisseurLsp→LspConverter, RepereLignes→LineMap, Plage→TextRange ;
  membres, paramètres, variables et tests renommés par dictionnaire de
  composants (~1400 entrées) via un rafteur conscient de la syntaxe Kotlin
  (chaînes/commentaires/gabarits protégés) ; 15 paquets renommés
  (protocole→protocol, survol→hover, renommage→rename, …) ; le préfixe
  `jo.codeide.lsp.java` est STABLE.
- **Intacts** : comportement mesuré (862 tests verts/0 échec, fumée
  distribution 2.0.0), corpus de tests (données), messages/diagnostics et
  aide CLI français. Les consommateurs in-repo (lsp-host, lanceurs)
  suivent la même passe (carte exacte) ; les consommateurs EXTERNES
  migrent avec la refonte (montée de version majeure).
- Outil et dictionnaire livrés : `scripts/renommage/` (rafteur
  renommer_identifiants.py, dictionnaire, détecteur de manques) — lots
  suivants : lsp-kotlin (L2), lsp-xml (L3), socle (L4).


## 2.0.0 — renommage anglais des identifiants (04/12/2026, lot L1 du plan docs/PLAN-RENOMMAGE-ANGLAIS.md)

- **CHANGEMENT CASSANT — identifiants API en ANGLAIS** (règle propriétaire :
  seuls commentaires/KDoc restent français) : `JavaEngine`→`JavaEngine`,
  `JavaLanguageServer`→`JavaLanguageServer`, `CompilationEnvironment`→
  `CompilationEnvironment`, `ServerCapabilityCatalog`→`ServerCapabilityCatalog`,
  `LspConverter`→`LspConverter`, `RepereLignes`→`LineMap`, `TextRange`→
  `TextRange` ; membres, paramètres, variables et tests renommés par
  dictionnaire de composants (~1400 entrées) via un rafteur conscient de la
  syntaxe Kotlin (chaînes/commentaires/gabarits protégés) ; 15 paquets
  renommés (protocole→protocol, survol→hover, renommage→rename, …) ; le
  préfixe `jo.codeide.lsp.java` est STABLE.
- **Intacts** : comportement mesuré (862 tests verts/0 échec, fumée
  distribution), corpus de tests (données), messages/diagnostics français,
  chaînes d'aide. Les consommateurs in-repo (`lsp-host`, lanceurs) suivent
  la même passe (carte exacte) ; les consommateurs EXTERNES migrent avec
  la refonte (montée de version majeure).
- Outil et dictionnaire livrés : `scripts/renommage/` (rafteur
  `renommer_identifiants.py`, dictionnaire, détecteur de manques) — lots
  suivants : lsp-kotlin (L2), lsp-xml (L3), socle (L4).


## 1.16.0 — autonomie des serveurs + nourrissage (04/12/2026, branche refonte/autonomie-serveurs)

- **Ajouté** : le server est **autonome et complet** — lanceur of line
  of commande (`jo.codeide.lsp.java.launcher`, code neuf, identifiants
  anglais + KDoc français since l'étape 2) : `--version`,
  `--aide`/`--help`/`-h`, `--stdio` (défaut), `--port <N>` (TCP localhost,
  `0` = port free affiché sur stderr), `--racine`, `--source` (racines
  additionnelles), `--jar` (répétable), `--android-jar` (régime
  pré-classpath), `--jdk-home`, `--compliance`, `--journal` ; formes
  `--option value` et `--option=value`, refusal explicite des arguments
  incorrects (code of output 2). Le NOURRISSAGE est documenté table par
  table dans USAGE.md §4.1 (miroir of ce que l'hôte CodeIDE pousse par le
  protocol tooling v8 : roots, jars du cache Gradle, android.jar dès
  l'opening, sources attachées, JDK, compliance).
- **Ajouté** : tâche `:java:distribuer` — distribution prête à l'emploi
  (`bin/lspjava[.cmd]`, `lib/lspjava.jar` à manifest `Main-Class` +
  `Class-Path`, compagnon ecj-art et tiers of `lib/` — jamais fusionnés,
  ADR 0017, `LISEZMOI.md`, `LICENSE`, `NOTICE`, zip
  `build/distributions/lspjava-<version>.zip`). Le montage lsp4j (mode
  autonome fiche 055 + sérialiseur des capabilities maison) vit dans le
  lanceur — le fardeau d'intégration of l'USAGE §4 d'before l'étape
  disparaît.
- **Ajouté** : fumée CI `LanceurFumeeTest` — le jar DÉPLOYÉ lancé en
  sub-processus, session complète initialize → didOpen → hover (résolution
  réelle) → shutdown → exit (code 0) + 12 tests unitaires d'analysis des
  arguments.
- **Modifié** : `USAGE.md` §4 réorganisé (le server autonome devient la
  voie par défaut §4.1) ; doublon préexistant of §4.4 « régime live »
  supprimé, renumérotation 4.1–4.5.

## 1.15.0 — republication à l'identique (13/11/2026, PUBLIÉE v1.15.0)

> Entrée of rattrapage : la 1.15.0 republie le engine Java à l'identique
> (aucun diff Java) — l'incrément gate la MIGRATION des modules :host et
> :xml since codeide-lsp (décision propriétaire du 13/11/2026 : code-lsp
> devient le dépôt unique des LSP, codeide-lsp est archivé et rendered
> privé) et le correctif colorPresentation du pack Kotlin. Le engine est
> consommé par l'hôte migré par sa coordonnée publiée (substitution
> en-build ; compagnon ecj-art en scope runtime dans le POM of l'hôte).

## 1.14.0 — alignement of version with le pack langue Kotlin (12/11/2026, PUBLIÉE v1.14.0)

> Entrée of rattrapage (13/11/2026) : la 1.14.0 a republié le engine Java à
> l'identique — aucun diff Java between v1.13.0 et v1.14.0 (vérifié au dépôt),
> l'incrément portait le pack langue Kotlin (`jo-codeide-lsp-kotlin` 1.14.0 :
> plan « level Android Studio » complet, vagues V-A → V-H). La 1.13.0
> ci-dessous, marquée « NON PUBLIÉE, tête » au moment of son écriture, A ÉTÉ
> PUBLIÉE par la suite (registry GitHub Packages : `jo-codeide-lsp-java`
> 1.13.0 présent, run Publication n° 13).

## 1.13.0 — V-H : répartiteur au protocol (02/11/2026, PUBLIÉE v1.13.0)

- **Ajouté** : `SchedulerEngine.submitPriority` — 3 voies
  FRAPPE/NAVIGATION/CONFORT câblées sur 29 méthodes of document ; supersession
  **à value** (réponse vide honnête, jamais une annulation), frappe-caducité,
  exclusion par file ; capture du document À LA SOUMISSION + vérification
  d'époque à la livraison ; `exit()` balance les requêtes en attente.
- **Corrigé** : tempête of requêtes appareil (29 s / 87 s mesurés en file)
  — le chien of guard chronomètre désormais sur le worker du répartiteur.
- Validation : 959 tests / 0 échec (ADR 0010 à jour, PV
  `measures/2026-11-02-vh-repartition.txt`).

## 1.12.2 — correctif interop Kotlin (01/11/2026, PUBLIÉE v1.12.2)

- **Corrigé** : une `open class` Kotlin était synthétisée FINALE —
  `DeclarationsKotlin` capte open/abstract/sealed/data/value (final par
  défaut, interface jamais marquée) ; limit documentée (ADR 0022
  complément) : les members d'object/class restent hors du scanner lexical.

## 1.12.1 — robustesse des results appareil (01/11/2026, PUBLIÉE v1.12.1)

- **Ajouté** : pré-chauffe du classpath hors lock (jouée par le
  réchauffeur du double-buffer et à la première pose asynchrone) ; budget
  d'clock of complétion 3 s (`…completion.budgetms`) ; chien of guard des
  requêtes lentes (2 s, `…lenteur.seuilms`, journalisé côté hôte).
- **Corrigé** : server figé en pleine frappe (coûts froids of l'registry
  android.jar ~40 000 entrées et du LookupEnvironment payés sub le lock).

## 1.12.0 — complément of catalog (01/11/2026, PUBLIÉE v1.12.0)

- **Ajouté** : ajout et réordonnancement of paramètres au site d'call
  fautif (quickfix ID-first, IDs mesurés) ; rename since un document XML
  (propagation code + XML, buffer opened en fait of foi) ;
  `codeDescription.href` (provenance lint → page officielle vérifiée).
- Validation : 900 tests ; latence list p95 mesurée 410 µs.

## 1.11.0 — vagues V-F final + V-G (31/10/2026, NON PUBLIÉE)

- **Ajouté** : budgets d'bytes des caches (guard anti-cyclage) + shim
  `onTrimMemory` (report chiffré, kill-switches) ; range priority
  (`$/codeide.rangeVisible` v1, double publication « visible d'abord ») ;
  workDoneProgress d'indexation ; diagnostics enrichis (data
  `{provenance, code}` + relatedInformation) ; `willRenameFiles` ;
  semanticTokens sur bindings (légende 8 types + 4 modifiers) ;
  `completionItem/resolve` réel (auto-import différé négocié) ; registry
  client K2.
- Validation : 919 tests ; semanticTokens p95 1 ms.

## 1.10.0 — V-D tranche 3 (01/11/2026, NON PUBLIÉE)

- **Ajouté** : CHANGE SIGNATURE (ré-écriture du graphe des callers) ;
  removal hiérarchique (chaîne d'overrides entière) ; inline of
  constante multi-files ; création of field sur `UndefinedField` ;
  rename of ressource (propagation code + XML) ; `resolveCodeAction`
  multi-URI.

## 1.9.0 — V-D tranche 2 : refactorings lourds (01/11/2026, NON PUBLIÉE)

- **Ajouté** : EXTRACT variable/constante/méthode sur sélection ; INLINE
  variable/constante ; SAFE DELETE par usages multi-files exhaustifs
  (oracle « 0 manqué »).

## 1.8.0 — V-D tranche 1 + V-C2 catalog lint (31/10/2026, NON PUBLIÉE)

- **Ajouté** : organizeImports au fil codeAction (filter `only` LSP 3.17) ;
  codeAction/resolve différé ; génération of code (6 capacités) ;
  intents without diagnostic ; +7 familles ecj (stubs d'abstract, body
  manquant, result en void, imports en conflict, cast inutile) ; contrôles
  Range/ResourceType/CommitPrefEdits/Recycle ; segment CIDX compact CLBA
  of la base api-versions.
- Validation : 850 tests ; latence list p95 255 µs.

## 1.7.0 — V-C3 : complétion level Android Studio (31/10/2026, NON PUBLIÉE)

- **Ajouté** : SMART completion (type attendu par bindings, union des
  overloads à l'arité) ; typedef `@IntDef`/`@StringDef` ; littéraux
  `R.*` ; second call (members marqués + static importables) ; chaîne
  à two jumps ; statement completion lexicale + RPC ; stats locales
  opt-in à fenêtre glissante ; mémoïsation des members binaries ;
  `extends/implements/permits` en tête of déclaration ; capability
  `x-codeide.completionRanking` **v2**.
- **Modifié** : bench qualité v2 (corpus 24 positions, split train/éval
  déterministe ADR 0030) — baseline re-signée (corpus v2).

## 1.6.0 — V-F2 + V-C1/V-C2 (31/10/2026, NON PUBLIÉE)

- **Modifié** : le moniteur d'instance du engine remplacé par des verrous
  nommés (order global documenté, comptage synchronized 99 → 0, target
  < 6) ; scheduler en pool plafonné 2.
- **Ajouté** : engine d'inspections (contract + profil + suppressions, 8
  pilotes) ; familles Android Lint (NewApi, InlinedApi, ObsoleteSdkInt,
  MissingSuperCall, SetTextI18n, `@SuppressLint`).
- Validation : 792 tests ; complétion concurrente p95 33 ms (vs 43).

## 1.5.0 — V-F1 : double-buffer + époques (31/10/2026, NON PUBLIÉE)

- **Ajouté** : double-buffer of l'environment (0 figé, swap atomique),
  époques (« 0 réponse périmée », rejeu borné 3/8), annulation fine,
  republication des documents ouverts à chaque swap, fallback documenté
  `…doubletampon.disabled`.
- Validation : 730 tests ; frappe pendant reconstruction tenue ×1,20 p50 /
  ×0,58 p95 (budget ≤ 2×).

## 1.4.0 — V-B : project Android (31/10/2026, NON PUBLIÉE)

- **Ajouté** : contract `:model` v11 (ModuleAndroidLsp, dérivateur disk
  KTS/Groovy tolérant — la sync prime) ; référentiel of ressources XML
  (values/ids/styleables, MAJ ciblée, bytes compacts) ; classes light
  (R, BuildConfig, ViewBinding, DataBinding) ; navigation ressource to
  XML déclarant ; interop Kotlin conservatrice.
- **Modifié** : RETRAIT of `declasserDatabinding` (rupture d'API arbitrée
  D6 — l'import `.databinding` résout before build).

## 1.3.0 — V-E : navigation/références (31/10/2026, NON PUBLIÉE)

- **Ajouté** : `references` multi-files réels (levée du confinement,
  capability `x-codeide.usages` v1) ; typage read/écriture complet du
  documentHighlight (assignments composées, incréments) ; RPC maison
  `textDocument/usagesGroupes` (cap honnête 2 000).
- Note : le **1.2.0 est sauté délibérément** (value fantôme du vendord,
  proscrite par la fiche 059 I7).

## 1.1.6 — vague corrective complétion (31/10/2026, PUBLIÉE v1.1.6)

- **Corrigé** : results appareil du 31/10 — inventaire des écarts
  ([`lsp-java/docs/ECARTS-SERVEUR.md`](docs/ECARTS-SERVEUR.md)) + les three
  urgences of la complétion (commit `f15b738`).

## 1.1.5 — bench project Android réel (31/10/2026, PUBLIÉE v1.1.5)

- **Ajouté** : `lsp-java/bancs/project-android/` (réplique monip + sources générées,
  16 AARs/jars réels) et `BenchProjectAndroidRealTest` (20 tests — timeline
  appareil rejouée au protocol).
- **Corrigé** : qualifier imbriqué muet, auto-import muet (devenu
  `additionalTextEdits`), marker of splice en fuite, identifiant isolé
  en body of méthode.

## 1.1.4 — passe appareil 0.204.3 (30/10/2026, PUBLIÉE v1.1.4)

- **Corrigé** : l'appareil vivait en régime instantané — la probe
  `plateformeResolvable()` (java.lang.Object résoluble par jrt OU jar
  holder) repasse les guards/diagnose/complétion en régime plein ;
  régression ART simulée verrouillée (`PlateformeClasspathARTTest`, 8
  tests).

## 1.1.3 — results appareil 0.204.2 (30/10/2026, PUBLIÉE v1.1.3)

- **Corrigé** : extensions maison sub leur name COMPLET
  (`textDocument/superDefinition`…) ; familles analytiques élargies
  (locale inutilisée sur la table fast, privé inutilisé + porting hors
  body pendant la frappe) ; déclencheurs of complétion `.` ET `@`.

## 1.1.2 — incident ART (30/10/2026, PUBLIÉE v1.1.2)

- **Corrigé** : `ServiceConfigurationError` (un `Error`, pas une
  `Exception`) à l'instanciation du provider jrt sur ART — capture
  `Throwable`, fallback silencieux to le régime instantané documenté.

## 1.1.1 — body hôte du diagnose fast (30/10/2026, PUBLIÉE v1.1.1)

- **Corrigé** : le body hôte du diagnose fast reconnu structurellement —
  la frappe of l'utilisateur n'est plus effacée du text diagnostiqué
  (commit `91b5ce8`).

## 1.1.0 — intégration CodeIDE (30/10/2026, PUBLIÉE v1.1.0)

- **Ajouté** : constructor VIVANT `JavaLanguageServer(environment)` ;
  routeur multi-modules AU PROTOCOLE (résolution par requête, replaceAll à
  chaud, jamais of re-initialize) ; sérialisation `superDefinition` alignée
  sur le vendord (fiche 066).

## 1.0.0 — bascule (30/10/2026, PUBLIÉE v1.0.0 — run 40942576172)

- **Ajouté** : première version publiée du engine réécrit — étages N1–N8+T
  intégralement livrés (noyau compiler & environment, complétion &
  classement, hover/inlay/signatures, comfort éditeur, navigation & usages,
  rename v2, CodeAction ModCommand, cycle of vie LSP & protocol riche,
  bench of parité croisé) ; 625 tests / 0 échec.
- **Bascule §8.5 signée** : checklist 6/6, passe appareil moto g06 18/18 /
  0 saut, deltas arbitrés 103 bruit / 62 assumées / 0 à rattraper.

---

## Tailles des artefacts publiés (mesurées le 03/11/2026, GitHub Packages)

| Version | `jo-codeide-lsp-java` (bytes) | Compagnon `ecj-art` (bytes) |
|---|---:|---:|
| 1.0.0 | 780 607 | 3 288 188 |
| 1.1.0 | 785 870 | 3 288 188 |
| 1.1.1 | 785 868 | 3 288 188 |
| 1.1.2 | 786 963 | 3 288 188 |
| 1.1.3 | 787 983 | 3 288 188 |
| 1.1.4 | 788 974 | 3 288 188 |
| 1.1.5 | 790 879 | 3 288 188 |
| 1.1.6 | 793 678 | 3 288 188 |
| 1.12.0 | 1 517 604 | 3 288 188 |
| 1.12.1 | 1 522 136 | 3 288 188 |
| 1.12.2 | 1 523 043 | 3 288 188 |

Le compagnon ecj est constant (ecj 3.40.0 épinglé). Le jar of la tête
(1.13.0, non publiée) measure **1 532 056 bytes** (build local du
03/11/2026 — méthode vérifiée : le build au tag v1.12.2 reproduit la
taille publiée à l'octet près).
