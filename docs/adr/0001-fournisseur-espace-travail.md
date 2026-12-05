# ADR 0001 — Un fournisseur d'espace de travail derrière un contrat neutre

- **Statut** : Accepté (mission propriétaire du 05/12/2026 — plan de
  mission « code-lsp alimenté par un fournisseur d'espace de travail »)
- **Date** : 2026-12-05
- **Chantier** : [docs/REFONTE-FOURNISSEUR-ESPACE-TRAVAIL.md](../REFONTE-FOURNISSEUR-ESPACE-TRAVAIL.md)
  (branche `refonte/forge-bridge`)
- **Demandes d'interface associées** : Q-FL1 (Forge sur la liste blanche
  des références externes), Q-FL2 (module `:forge-bridge`),
  Q-FL3 (version 2.2.0)

## Contexte

Depuis le retrait de `lsp-host` (04/12/2026), les trois serveurs sont
autonomes mais **nourris personne ne les alimente** : le régime figé
(ligne de commande) exige un redémarrage pour toute dépendance
supplémentaire et pointe vers des caches Gradle de bureau inexistant
sur appareil ; le régime vivant (`replaceContextModule`) exige un hôte
qui n'existe plus. L'étude des serveurs de référence
([docs/etudes/editeur-lsp/02-serveurs-de-reference.md](../etudes/editeur-lsp/02-serveurs-de-reference.md))
confirme le pattern dominant : une couche d'alimentation séparée du
noyau d'analyse, un canal dédié vers le moteur de build, un repli
tolérant permanent.

Le propriétaire demande en outre que le pont reste **compatible Gradle**
— le point d'entrée `--forge` ne doit pas enfermer les serveurs dans un
seul fournisseur.

## Décision

1. **Un module unique `:forge-bridge`** (répertoire `pont/forge-bridge`)
   dépend du contrat de données « espace de travail » et des moteurs
   par leurs surfaces vivantes publiques ; **aucun moteur
   (`:java`, `:kotlin`, `:xml`) ne dépend du pont ni du contrat** —
   l'alimentation vivante existante (`CompilationEnvironment`,
   session Kotlin, racines XML) reste l'unique frontière.
2. **Le contrat de données est neutre et versionné** : un schéma JSON
   (« workspace contract ») qui décrit modules, racines (y compris
   générées), classpath ordonné avec empreintes, plateforme Android
   (champ pour champ le miroir de `ContractAndroidEngine`), niveau Java,
   sondes Kotlin et écarts d'import. Le contrat ne mentionne AUCUN
   fournisseur : Forge est l'implémentation de référence sur appareil ;
   un fournisseur Gradle de bureau peut l'implémenter tel quel.
3. **Le pont joue le rôle de l'ancien hôte** : il construit le routeur
   fichier → module d'après le modèle du contrat, pousse les contextes
   par `replaceContextModule` (Java), l'équivalent vivant Kotlin et les
   racines XML, écoute les notifications de changement du contrat et
   reconfigure à chaud le seul module touché. Il est utilisable :
   - depuis la ligne de commande (`--forge <racine du projet>`,
     lot 3) ;
   - embarqué (API publique du pont, constructeur de `JavaLanguageServer`
     vivant inchangé).
4. **Repli tolérant permanent** : sans fournisseur, ou connexion
   perdue, le pont signale par `window/logMessage` et laisse la
   dérivation disque (`ModelAndroidDerived`) et le régime figé servir —
   jamais un échec d'alimentation ne casse une session LSP ouverte.
5. **Rafraîchissement par notification + empreinte** : le pont ne
   reconfigure un module QUE sur notification de changement du
   fournisseur (ou digest modifié du contrat) ; l'empreinte de contenu
   du contrat évite les reconfigurations redondantes (la sémantique
   « remplacer tout — configuration identique = aucun effet », déjà
   verrouillée par la fiche 034 côté moteur, s'applique telle quelle).

## Options écartées

- **Hôte maison restauré** (`lsp-host`) : reconstituer l'orchestrateur
  applicatif (AAR, protocole tooling v8) — rejeté : le retrait du 04/12
  était une décision d'architecture (les serveurs autonomes sont la
  cible), et l'orchestration applicative vit dans l'application
  CodeIDE ; le pont est UNE alimentation, pas un hôte.
- **Lecture de Gradle dans chaque moteur** : rejeté — duplique
  l'importeur dans trois moteurs (le doublon exact que le plan de
  mission §1.3 constate avec Forge), et lie chaque moteur à un seul
  format de build.
- **Fusion des deux dépôts** (code-lsp absorbe le fournisseur) :
  rejetée — langages, licences, cadences et consommateurs différents ;
  le contrat JSON est la frontière durable.
- **Types partagés compilés entre dépôts** (artefact commun de
  modèles) : rejeté — couplage de versions de build entre deux dépôts
  aux cadences distinctes ; le contrat versionné + fichiers d'exemple +
  test de (dé)sérialisation des deux côtés est la frontière basse
  maintenance observée chez les serveurs de référence.

## Conséquences

- Le module `:forge-bridge` est le SEUL point où un fournisseur est
  nommé (Forge, après arbitrage Q-FL1) — usage mesuré : le contrat, les
  moteurs et les tests de ceux-ci restent neutres.
- La CI gagne (lot 8) un job d'intégration qui construit le
  fournisseur à un commit épinglé ; jusqu'au lot 2, le pont se teste
  contre le contrat seul (fichiers d'exemple versionnés) — aucune
  dépendance de build au dépôt du fournisseur.
- La publication Maven (branche `maven`, façon Forge) n'aura lieu
  qu'à la fin des chantiers — décision du propriétaire ; cette branche
  ne publie rien.
