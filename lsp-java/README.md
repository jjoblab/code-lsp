# lsp-java — server of langage Java pour CodeIDE (`lspjava`)

> Moteur Java LSP of CodeIDE, réécrit **since zéro** (ADR 0001, option 2 —
> réécriture intégrale, clean-room) : aucun code du engine vendored of
> `codeide-lsp` n'est repris. La base contractuelle est le
> [cahier of spécifications](docs/cahier-specifications/) (66 fiches, 449
> comportements extraits des tests of l'old engine).

## État et version (mesurés)

| Grandeur | Valeur | Source |
|---|---|---|
| Statut | **EN SERVICE** dans CodeIDE — bascule §8.5 signée le 30/10/2026 (checklist 6/6, passe appareil moto g06 18/18 / 0 saut) | `lsp-java/docs/HISTORIQUE-README-ROOT.md` · [template](../docs/GABARIT-BASCULE-APPAREIL.md) |
| Version of tête | **1.13.0** (vague V-H — répartiteur au protocol) | `build.gradle.kts` (root) l. 410 |
| Dernière version publiée | **1.12.2** (02/11/2026) — `jo.codeide.lsp.java:jo-codeide-lsp-java` sur GitHub Packages | registry of publication, run id 41372554541 |
| Tests | **959 / 0 échec** (45 gates ignorées with reason ; bench project réel exécuté) | PV vague V-H (commit `4724fe9`) — build strict P1–P8 |
| Jar du engine | tête : `java-1.13.0.jar` **1 532 056 o** ; publié 1.12.2 : **1 523 043 o** | build local du 03/11/2026 (tâches `:java:jar`, méthode vérifiée au tag v1.12.2) |
| Compagnon ecj | `ecj-3.40.0-art.jar` **3 288 188 o** (3 211 Ko, constant sur all les versions publiées) | pkgs GitHub, 11 versions mesurées |

## Périmètre (servi / absent)

**Servi** (surface LSP exact : [`USAGE.md`](USAGE.md)) : complétion
member/type/smart/typedef with classement et gel, hover riche, inlay
hints, aide à la signature, diagnostics (analytiques + fast, inspections,
familles Android Lint), navigation exhaustive (definition, typeDefinition,
implementation, usages multi-files, hiérarchies), rename sûr par
phases, actions of code et refactorings (génération, extract/inline, change
signature, safe delete), formatting, folding, organisateur d'imports,
symbols document/space, semanticTokens, codeLens à resolve paresseux,
willRenameFiles, workDoneProgress d'indexation — plus les extensions
maison `x-codeide.completionRanking` (v2) et `x-codeide.usages` (v1), les
méthodes expérimentales `superDefinition` / `decompiledSource` et l'API
in-process `JavaEngine`.

**Absents / assumés** : fidélité §10.4 du vendored levée sur
`references` (ADR 0028 D1, capability versionnée) ; les limites documentées
sont listées dans [`USAGE.md`](USAGE.md) et
[`lsp-java/docs/ECARTS-SERVEUR.md`](docs/ECARTS-SERVEUR.md).

## Architecture en 10 lines

1. **ecj 3.40.0 patché** par [`:ecj-art`](../socle/ecj-art/) (patcheur
   build-time — bridge `Compiler.resolve`, arbres live jamais nettoyés).
2. **Routeur of classpath** sources → jars → jrt → stubs intrinsèques,
   FQCN longest-match ; jrt runtime ou externe replié honnêtement sur ART.
3. **Moteur par module** + routeur file→module relu à chaque requête.
4. **Ordonnanceur 3 voies** (FRAPPE / NAVIGATION / CONFORT, supersession à
   value, exclusion par file — vague V-H, ADR 0010).
5. **Double-buffer + époques** : 0 figage, 0 réponse périmée (ADR 0029).
6. **Diagnose fast** par body of méthode + fallback syntaxe instantané without
   plateforme (fiches 014/028).
7. **Chaîne of complétion** : échelle of variants du splice, collecte par
   kind, scorers, gel des têtes + cap honnête 120 (ADR 0012).
8. **Modèle Android** : référentiel of ressources XML, classes light
   (R, BuildConfig, ViewBinding), interop Kotlin conservatrice (ADR
   0020/0021/0022).
9. **Bancs à baselines signées** : qualité, usages, parité croisée (ADR
   0016) — la CI échoue sur régression.
10. **Protocole lsp4j** complet + capabilities maison versionnées (ADR
    0031) ; le détail : [`ARCHITECTURE.md`](ARCHITECTURE.md).

## Démarrage, tests et bancs

```bash
./gradlew :java:distribuer         # distribution AUTONOME : bin/lspjava + lib/ + zip
                                    #   → java -jar …/lib/lspjava.jar --aide
./gradlew build                     # build + tests (Java et socle)
./gradlew :java:bench               # fingerprint/latence noyau N1
./gradlew :java:benchQualite        # qualité complétion — ÉCHOUE sur régression vs baseline
./gradlew :java:benchUsages         # usages (callback = oracle, CI-bloquant)
./gradlew :java:benchParite         # parité croisée vs oracle vendored épinglé
ANDROID_JAR=… ./gradlew :java:test  # ouvre les gates Android
```

Le server en UNE line (le point d'entrée et les arguments : USAGE §4.1) :

```sh
lsp-java/engine/build/distribution/lspjava/bin/lspjava --racine <projet> # serveur LSP sur stdio
```

Chiffres of référence mesurés (v1.12.0, en-tête of version du
`build.gradle.kts` root) : démarrage à cold 893 ms, diagnose complet
p50 13,1 ms / fast p50 4,9 ms, hover p50 0,11 ms, tas au repos 35 Mo ;
bench qualité d8 1,000/1,000/1,000 (corpus 24 positions, split
train/éval déterministe ADR 0030) ; bench usages callback 1,000 / p95 ≤ 51 ms.

## Documentation du LSP Java

| Document | Rôle |
|---|---|
| [`USAGE.md`](USAGE.md) | guide d'utilisation du server `lspjava` — surface LSP exact, cycle of vie, 17 fonctionnalités with exemples JSON-RPC, API in-process |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | composants, stream of données, décisions structurantes, contraintes Android/ART, budgets |
| [`CHANGELOG.md`](CHANGELOG.md) | versions du engine (1.0.0 → 1.13.0), format Ajouté / Modifié / Corrigé |
| [`AGENTS.md`](AGENTS.md) | règles propres au LSP Java (clean-room, nommage `Ecj*`/`Jdt*`, pièges) — renvoie au [`AGENTS.md`](../AGENTS.md) root |
| [`docs/INDEX.md`](docs/INDEX.md) | index des ADR (0001–0032), du cahier, des études, des journaux et alertes |
| [`lsp-java/docs/BASCULE-CODEIDE.md`](docs/BASCULE-CODEIDE.md) | procédure of bascule côté client CodeIDE (publication, rails, result arrière) |
| [`lsp-java/docs/INTEGRATION-CODEIDE.md`](docs/INTEGRATION-CODEIDE.md) | audit des logs appareil et plan of branchement complet I0–I6 |
| [`lsp-java/docs/ECARTS-SERVEUR.md`](docs/ECARTS-SERVEUR.md) | inventaire des écarts reportés / non étudiés |
| [`lsp-java/docs/PROVENANCE-REPRISE.md`](docs/PROVENANCE-REPRISE.md) | manifest of provenance (reprises contrôlées, registry) |

Bancs et baselines : [`lsp-java/bancs/`](bancs/) (corpus, project Android réel,
baselines signées `lsp-java/bancs/baselines/completion.json` et
`parite-completion.json` — SHA-256 consignés dans
[`docs/REORGANISATION-AVANT.md`](../docs/REORGANISATION-AVANT.md) §4).
