# ADR 0033 — Serveur autonome : ligne de commande et distribution

- **Statut** : Accepté (mission propriétaire du 04/12/2026 — « chaque serveur
  autonome et complet, même s'il faut faire une refonte »)
- **Date** : 2026-12-04
- **Chantier** : [docs/REFONTE-AUTONOMIE-SERVEURS.md](../../docs/REFONTE-AUTONOMIE-SERVEURS.md)
  (branche `refonte/autonomie-serveurs`)

## Contexte

Le serveur `lspjava` est complet (surface LSP étendue, 959 tests) mais
l'utiliser exige une chaîne de démarches : obtenir le jar (build Gradle OU
GitHub Packages avec jeton), assembler le classpath runtime (moteur +
lsp4j + gson + kotlin-stdlib + compagnon ecj-art), puis ÉCRIRE un lanceur
lsp4j — avec trois subtilités mesurées sans lesquelles le serveur se
comporte mal en production : `setStandaloneMode(true)` (sinon `exit` ne
tue pas le processus, fiche 055), l'enregistrement du sérialiseur
`CapacitesServeur.serialisateurCapacites()` (sinon la capability maison
`x-codeide.completionRanking` disparaît du fil, USAGE §4.4), le branchement
client + la boucle d'écoute. USAGE.md §4 d'alors le disait : « le serveur
n'impose pas de binaire autonome » — chaque intégrateur réécrivait ce
montage.

## Options

**Option 1 — Statu quo (documentation du montage).** Plus de recettes
dans USAGE.md. Rejetée : le fardeau reste DU CÔTÉ DE CHAQUE utilisateur ;
les subtilités mesurées se réapprennent en production.

**Option 2 — Lanceur + distribution (retenue).** Un point d'entrée unique
(`jo.codeide.lsp.java.lanceur`, code neuf) : le montage lsp4j complet vit
DANS le binaire, écrit une fois ; une tâche Gradle `:java:distribuer`
assemble un dossier + un zip prêts à l'emploi (`bin/lspjava[.cmd]`,
`lib/lspjava.jar`, compagnon ecj et tiers À CÔTÉ, jamais fusionnés) ; le
manifeste du jar porte `Main-Class` + `Class-Path` (noms relatifs vers
`lib/`) — `java -jar lspjava.jar` fonctionne depuis n'importe où.

**Option 3 — Fat jar tout-en-un (fusion moteur + ecj + tiers).** Rejetée :
elle briserait la séparation de licences Apache-2.0 / EPL-2.0 (ADR 0017 :
jamais d'ecj embarqué dans l'artefact moteur) et l'obligation de mention
des modifications ecj ; le Class-Path du manifeste donne le même confort
sans y toucher.

**Option 4 — Mutaliser le lanceur dans le socle.** Rejetée : un serveur =
une distribution qui tient sans les autres (la demande d'interface socle
et la coordination multi-agents coûteraient plus que la centaine de lignes
recopiée par LSP) ; chaque LSP garde son rythme.

## Décision

**Option 2.** Le lanceur (paquet `lanceur`, Kotlin 100 %, KDoc) sert :

- `--version` / `-V` (rend `CapacitesServeur.versionDuDepot()` — la MÊME
  source que `serverInfo`, fiche 059 I7) ;
- `--aide` / `--help` / `-h` ;
- transports : `--stdio` (défaut), `--port <N>` (TCP localhost, un client,
  arrêt à la fermeture ; `0` = port libre affiché sur stderr) ;
- configuration : `--racine <rép>` (prime sur le `rootUri` de initialize),
  `--jar <fichier>` (répétable, classpath du projet — nourrit
  `MoteurJava.jars`), `--jdk-home <rép>`, `--journal <fichier>` (sinon
  stderr — stdout est RÉSERVÉ au protocole) ;
- conventions : formes `--option valeur` et `--option=valeur` ; toute
  entrée incorrecte est REFUSÉE (message + usage sur stderr, code de
  sortie 2) ; codes 0/1/2 (normal/erreur d'exécution/usage).

La distribution vérifie les invariants existants : licences (ADR 0017 —
ecj compagnon séparé, NOTICE et LICENSE embarqués), version embarquée
générée (fiche 059 I7), bytecode 17. La tâche `:java:distribuer` produit
`build/distribution/lspjava/` (dossier déployé) et
`build/distributions/lspjava-<version>.zip` ; le cycle `assemble` l'appelle
(CI incluse) et les suites `:test` la construisent d'abord — la FUMÉE
(`LanceurFumeeTest`) lance le jar DÉPLOYÉ en sous-processus et tient la
session complète initialize → didOpen → hover (résolution réelle) →
shutdown → exit (code 0), avec auto-skip honnête si la distribution manque.

## Conséquences

- L'intégrateur standard N'ÉCRIT PLUS RIEN : `bin/lspjava --racine …`.
  Le montage manuel (USAGE §4.2) et le régime vivant (§4.5) demeurent
  pour les cas embarqués (hôte Android) — inchangés.
- Les artefacts Maven et leurs coordonnées restent inchangés (CodeIDE,
  `:host` non touchés) ; la publication par release GitHub (zip public,
  sans jeton) s'ajoute sans remplacer.
- Toute évolution des dépendances runtime se reflète automatiquement :
  le `Class-Path` du manifeste est calculé des configurations résolues
  (entrée de tâche traçable — une dépendance changée invalide le jar).
- L'expérience s'étend : le même schéma est livré pour `lspkotlin`
  (ADR 0137) ; le serveur XML exigera un étage neuf `ServeurLangageXml`
  (le pack est autonome, la couche LSP vit aujourd'hui dans l'hôte) —
  décision d'étape au propriétaire.

## Tests de non-régression

- `OptionsLanceurTest` (12 tests) : deux formes par option, cumul `--jar`,
  contradiction stdio/port, argument inconnu, valeur manquante, aide qui
  court-circuite.
- `LanceurFumeeTest` (3 tests) : `--version` exacte, `--aide`, session
  stdio complète sur le jar DÉPLOYÉ (serverInfo, capabilities, hover
  résolu, shutdown, exit code 0).
- Suites du module inchangées (959 tests) — le lanceur n'ajoute AUCUN
  changement de comportement visible du protocole (USAGE §5–§13
  intacts ; règle ADR 0015 respectée : rien n'est annoncé en plus).

## Risques

- **R1 — Dérive manifeste/contenu** : atténuée par l'entrée de tâche
  `libClassPath` (toute dépendance changée re-construit le jar).
- **R2 — Coût CI** : distribution + fumée ≈ quelques secondes par build
  (un jar des classes déjà compilées + une JVM de fumée) — mesuré
  négligeable devant les bancs.
- **R3 — Adopté comme couplage** : le lanceur est un point d'entrée, pas
  une API ; les façades `ServeurLangageJava`/`MoteurJava` restent les
  contrats publics (aucun consommateur n'a à connaître le paquet lanceur).
