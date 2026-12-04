# CHANGELOG — moteur XML LSP (`lspxml`)

> MIGRATION : ce module est repris INTÉGRALEMENT du dépôt `jjoblab/codeide-lsp`
> (décision propriétaire du 13/11/2026 — registre
> `lsp-xml/docs/PROVENANCE-REPRISE-XML.md`). Les versions antérieures à la
> reprise vivent dans l'historique de l'ancien dépôt (archivé et rendu
> privé). Format : **Ajouté / Modifié / Corrigé**.

## 2.0.0 — renommage anglais des identifiants (04/12/2026, lot L3 du plan docs/PLAN-RENOMMAGE-ANGLAIS.md)

- **CHANGEMENT CASSANT — identifiants API en ANGLAIS** (règle
  propriétaire : seuls commentaires/KDoc restent français) : pivots MoteurLangageXml→XmlLanguageEngine, MoteurXmlMaison→XmlEngineInHouse, SessionLangageXml→XmlLanguageSession ;
  membres, paramètres, variables et tests renommés par dictionnaire ;
  paquets renommés (plis→folds, protocole→protocol…, préfixe de paquet
  STABLE) ; descripteur SPI ServiceLoader RENOMMÉ en conséquence.
- **Intacts** : le VENDOR (grammaire + parseur généré — tiers épinglé,
  jamais renommé), le comportement mesuré (suite du module verte),
  corpus de tests, messages/diagnostics français.
- Consommateurs in-repo (`lsp-host`) : carte exacte propagée ;
  consommateurs EXTERNES : migration par la refonte (2.0.0).


## 04/12/2026 — étape « autonomie des serveurs » (branche refonte/autonomie-serveurs, version du dépôt 1.16.0)

- **Ajouté** : le serveur est **autonome et complet** — couche protocole
  LSP4J NEUVE (`jo.lspxml.server.XmlLanguageServer`, identifiants anglais
  + KDoc français — règle propriétaire du 04/12/2026) au-dessus du SPI
  inchangé : complétion, survol, définitions, références, surlignage,
  symboles hiérarchiques, pliage, formatage (document + plage), renommage
  préparé, actions de code (quickfix), couleurs + présentations, plages de
  sélection, édition liée ; conversion décalages ↔ positions UTF-16 ;
  diagnostics PUBLIÉS débouncés (100 ms), vidés à la fermeture, rafraîchis
  sur didChangeWatchedFiles ; gardes protocolaires -32002/-32600 ;
  `exit` en mode autonome arrête le processus.
- **Ajouté** : lanceur de ligne de commande (`jo.lspxml.launcher`) avec
  NOURRISSAGE par arguments : `--racine`, `--source` (répétable),
  `--platform` (dossier `platforms/android-XX` — catalogue XE2/XE3),
  `--aar` (répétable — ressources de bibliothèques P3), plus
  `--stdio`/`--port`/`--journal`/`--version`/`--aide` ; refus explicite des
  entrées incorrectes (code de sortie 2).
- **Ajouté** : tâche `:xml:distribuer` — `bin/lspxml[.cmd]`,
  `lib/lspxml.jar` (contenu EXACT de l'artefact du module + manifeste
  `Main-Class` + `Class-Path`), tiers de `lib/` JAMAIS fusionnés (ADR
  0017), `LISEZMOI.md`, `LICENSE`, `NOTICE`, zip
  `build/distributions/lspxml-<version>.zip` (joint aux releases, publish.yml).
- **Ajouté** : tests — 11 unitaires (analyse CLI), 8 protocole in-process
  (matrice de capacités honnête, gardes, conversion exacte des plages,
  publications/fermeture), 4 fumée (jar DÉPLOYÉ en sous-processus, session
  complète jusqu'à `exit`, diagnostics vérifiés SUR LE FIL) ; suite
  reprise 259 tests / 0 échec.
- **Modifié** : dépendance `org.eclipse.lsp4j` 0.21.2 en RUNTIME pour la
  SEULE couche protocole (miroir :kotlin étage 6 — le MOTEUR reste à zéro
  import lsp4j, le POM du pack la porte) ; README réécrit (l'état
  « réservé » datait d'avant la migration du 13/11) ; USAGE.md créé
  (serveur autonome, nourrissage, matrice).

## 1.15.0 — migration dans code-lsp, publication en pack langue (13/11/2026, PUBLIÉE v1.15.0)

- **Ajouté — MIGRATION (décision propriétaire)** : reprise intégrale du
  module `:lsp:xml` de codeide-lsp (parseur tolérant écrit main, DOM
  neutre, règles pures, complétion par contributeurs — zéro dépendance,
  258 tests dont corpus LayoutLib auto-skip). Publication en PACK LANGUE
  `jo.codeide.lsp.xml:jo-codeide-lsp-xml` sur le registre
  maven.pkg.github.com/jjoblab/code-lsp (ancienne coordonnée :
  `com.github.jjoblab.codeide-lsp:xml`) ; l'hôte migré (`lsp-host/`)
  consomme le SPI `jo.lspxml.api.MoteurLangageXml` par api.
- **Modifié — chaîne de build** : build.gradle.kts réécrit pour le DSL
  de code-lsp (JUnit 4 4.13.2, publication miroir :java/:kotlin) ;
  wrapper Gradle 9.7.1 (exigé par l'AAR hôte du même dépôt). Le code
  source est repris TEL QUEL — le descripteur de pack embarqué
  (`jo/lspxml/pack/version.properties`, version 0.134.20) est inchangé.
