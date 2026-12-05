# BANC PROJET RÉEL — `lspkotlin` (05/12/2026)

> Compte-rendu du banc « projet réel » de la distribution autonome
> `lspkotlin` : montage, fonctionnalités éprouvées, problème détecté et
> corrigé, résultats mesurés. Le banc vit dans
> [`lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/launcher/ProjetReelSessionTest.kt`](../moteur/src/test/kotlin/jo/codeide/lsp/kotlin/launcher/ProjetReelSessionTest.kt),
> son projet dans
> [`lsp-kotlin/moteur/src/test/resources/projetreel/`](../moteur/src/test/resources/projetreel/).

## 1. Objectif et montage

Le jar DÉPLOYÉ (`build/distribution/lspkotlin/`) est lancé comme un VRAI
sous-processus sur stdio contre un PROJET RÉEL commis dans le dépôt :
6 fichiers Kotlin sur 3 paquets (`biblio.model`, `biblio.service`,
`biblio.util`) — data classes, interface + implémentation, appels CHAÎNÉS
sur 3 lignes, erreur délibérée (`valideIsbn` inexistante) — NOURRI avec le
kotlin-stdlib de la distribution (`--jar`, le régime pleine capacité du
USAGE §6). Le projet est copié en zone temporaire : le banc mute les
tampons sans toucher au dépôt.

## 2. La session (13 étapes S01–S13)

initialize/capabilities (26 annoncées) ; didOpen des 6 documents puis
ATTENTE de la passe d'index du moteur nourricier (sonde de complétion
membre) ; republication AVEC le diagnostic EXACT
(`kt.unresolved`, sévérité 1, « Référence non résolue : valideIsbn ») ;
correction à chaud par didChange puis republication PROPRE ; hover riche
(signature + KDoc) ; complétion membre contextuelle (les 4 propriétés du
projet + les extensions stdlib) ; complétion d'import sur le texte FRAPPÉ
(`import kotlin.` inachevé en tampon → `kotlin.collections` proposé) ;
définition croisée inter-paquets ; usages DISTINCTS du chaînage
(`.ajouter(…).ajouter(…).ajouter(…)`, une plage par ligne) ; renommage sûr
(éditions distinctes + déclaration) ; symboles de document ; aide à la
signature ; formatage (l'indentation exagérée est rétablie) ; shutdown +
exit (code 0).

## 3. Problème détecté — et corrigé

### P-K1 — Le nourrissage `--jar` du serveur autonome était IGNORÉ (gravé)

Le lanceur posait le classpath sur la SESSION seule ; or avec un moteur
NOURRICIER (`feedingPerEngine`), le `definirClasspath` de session est un
simple BRANCHEMENT (il re-lect rien) et PERSONNE ne transmettait le
classpath au MOTEUR : la passe de l'index partagé ne démarrait JAMAIS.
Mesuré : `kt.unresolved` muet (guichet muet — fiche 046), complétion
membre des types stdlib VIDE, complétion d'import VIDE — le `--jar`
documenté (USAGE §6 : « nourrit l'index des appelables ») était
silencieusement ignoré en mode autonome.

**Correctif** : le lanceur joue LE RÔLE D'HÔTE du contrat ADR 0211 — il
nourrit le MOTEUR d'abord (`moteur.definirClasspath`, la passe part sur
son fil dédié) puis pose le classpath sur la session (la garde du
guichet). Régression verrouillée par S02/S05/S06 du banc (le diagnostic
et les complétions stdlib n'arrivent QUE nourris).

Écart consigné (non corrigé, à arbitrer) : la complétion d'import ne
propose que les paquets du CLASSPATH (jars) — les paquets du PROJET
(`import biblio.`) ne complètent pas (`CompletionImports` ne lit que la
vue JVM) ; comportement IDE standard absent, signalé au propriétaire.

## 4. Résultats mesurés

Banc : **13/13 verts** ; suite `:kotlin:test` complète : **690 tests,
0 échec, 4 ignorés** (gates corpus, motif documenté). La passe d'index du
stdlib se couvre en quelques secondes (sonde de complétion) ; la
republication après correction à chaud arrive en ~100 ms ; chaque étape
de navigation répond ≤ 100 ms.
