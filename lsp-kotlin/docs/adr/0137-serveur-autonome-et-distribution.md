# ADR 0137 — Serveur autonome : ligne de commande et distribution

- **Statut** : Accepté (mission propriétaire du 04/12/2026 — « chaque serveur
  autonome et complet, même s'il faut faire une refonte »)
- **Date** : 2026-12-04
- **Chantier** : [docs/REFONTE-AUTONOMIE-SERVEURS.md](../../../docs/REFONTE-AUTONOMIE-SERVEURS.md)
  (branche `refonte/autonomie-serveurs`) ; jumeau exact de l'ADR 0033 Java.

## Contexte

Le pack `lspkotlin` est complet (cahier 469/469, serveur LSP4J étage 6)
mais le CONSOMMER exigeait les mêmes démarches que le serveur Java :
obtenir le jar (build OU GitHub Packages avec jeton), assembler le
classpath runtime (pack + lsp4j + gson + kotlin-stdlib + syntax-api…),
puis écrire un lanceur lsp4j (mode autonome, branchement client, boucle)
— USAGE.md §6 d'alors ne documentait que l'in-process et le pack langue.

## Options

Miroir exact de l'ADR 0033 (Java) — les quatre options y sont développées :
statu quo documentaire (rejeté — le fardeau reste côté utilisateur),
**lanceur + distribution (retenu)**, fat jar fusionné (rejeté — ADR 0017,
séparation de licences, et la grammaire vendorée + notices
`META-INF/vendor-kotlin` voyagent déjà avec l'artefact du module),
mutualisation socle (rejeté — un serveur = une distribution autonome).

## Décision

**Lanceur + distribution.** Le paquet `jo.codeide.lsp.kotlin.lanceur`
(code neuf, KDoc, explicitApi) sert :

- `--version` / `-V` (rend `CapacitesServeur.versionDuPack()` — rendue
  PUBLIQUE par cette même étape : le `--version` du lanceur et
  `serverInfo.version` partagent la MÊME source, jamais deux lectures
  divergentes) ;
- `--aide` / `--help` / `-h` ; transports `--stdio` (défaut) et
  `--port <N>` (TCP localhost, un client, `0` = port libre sur stderr) ;
- `--racine <rép>` (prime sur le `rootUri` de initialize), `--jar
  <fichier>` (répétable, jar OU aar — nourrit les entrées ordonnées du
  `ClasspathKotlin`, l'empreinte de contenu sha-256 étant posée par le
  lanceur dans le rôle d'hôte attendu par le moteur : identité STABLE
  d'une session à l'autre pour les segments d'index), `--journal
  <fichier>` ;
- **PAS d'option `--jdk-home`** : la session Kotlin n'expose pas de home
  JDK — une option acceptée et ignorée serait un mensonge d'interface
  (différence assumée avec lspjava, écrite dans `--aide` et l'USAGE).

La tâche `:kotlin:distribuer` produit le dossier déployé + le zip :
`bin/lspkotlin[.cmd]`, `lib/lspkotlin.jar` — le contenu EXACT de
l'artefact du module (grammaire vendorée, notices
`META-INF/vendor-kotlin`, descripteur de pack D6 ; le manifeste du module
est remplacé par `Main-Class` + `Class-Path`) — les tiers de `lib/`
jamais fusionnés (ADR 0017), `LISEZMOI.md`, `LICENSE`, `NOTICE`. Le cycle
`assemble` produit la distribution (CI incluse) ; les suites `:test` la
construisent d'abord — la fumée `LanceurFumeeTest` lance le jar DÉPLOYÉ
en sous-processus (session complète initialize → didOpen → hover →
shutdown → exit, code 0 ; la grammaire vendorée est chargée depuis le
manifeste — preuve que le jar est complet), avec auto-skip honnête.

## Conséquences

- Le montage in-process (USAGE §6.1) et le pack langue (§6.2) demeurent
  pour l'hôte Android — inchangés ; les artefacts Maven et coordonnées
  ne bougent pas (CodeIDE, `:host` non touchés).
- La matrice de capacités (§2 de l'USAGE, verrouillée par le cas doré
  `matrice-paritaire`) n'est PAS modifiée : le lanceur n'ajoute aucune
  annonce — il expose le MÊME serveur (règle « capacité testée = annoncée »
  respectée par construction).
- Le serveur XML (`:xml`) reste l'étape suivante : son pack est autonome
  (zéro dépendance, SPI) mais sans couche LSP — l'étage `ServeurLangageXml`
  neuf est une décision d'étape au propriétaire.

## Tests de non-régression

- `OptionsLanceurTest` (12 tests) : formes, cumul, contradiction
  stdio/port, argument inconnu (y compris `--jdk-home`, absent côté
  Kotlin), valeur manquante, aide prioritaire.
- `LanceurFumeeTest` (3 tests) : `--version` exacte, `--aide`, session
  stdio complète sur le jar DÉPLOYÉ.
- Suite du module inchangée (cahier 469/469) ; `CapacitesServeurTest`
  (verrou de la matrice) inchangé — le passage `versionDuPack` privé →
  public ne change AUCUN comportement.
