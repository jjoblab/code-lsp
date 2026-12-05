# PLAN — Renommage des identifiants en anglais

> Décision propriétaire (04/12/2026) : « seuls les commentaires et la
> javadoc ont le droit d'être en français, le code source doit être écrit
> en anglais ». Ce document est le plan d'exécution ; le lot 1 (lsp-java)
> est **LIVRÉ** par ce document, les lots suivants sont planifiés.
>
> Ce renommage est le volet IDENTIFIANTS du chantier
> [REFONTE-AUTONOMIE-SERVEURS.md](REFONTE-AUTONOMIE-SERVEURS.md) : les
> lanceurs autonomes (étapes 1 et 2) ont déjà introduit la règle pour le
> code NEUF ; ce plan l'étend au code EXISTANT.

## 1. Principes (non négociables)

1. **Commentaires et KDoc restent en français** — la documentation est
   un produit français ; seule la MÉCANIQUE du code devient anglaise.
2. **Les chaînes de caractères restent en français** — messages de
   journal, diagnostics moteur, textes `--aide` : texte destiné à
   l'utilisateur final francophone du produit.
3. **Les corpus de tests (ressources) restent intacts** — les projets
   analysés par les tests (`src/test/resources/projetandroid/…`) sont
   des DONNÉES : les renommer changerait les attentes référencées par
   les littéraux de chaîne des tests.
4. **Un lot est atomique** : module + ses consommateurs in-repo +
   paquets + fichiers + tests + docs + baseline re-signée dans le MÊME
   commit ; le dépôt reste COMPILABLE et VERT à chaque commit (jamais
   de demi-renommage poussé).
5. **Compatibilité publiée** : le renommage de l'API publique
   (MoteurJava → JavaEngine, etc.) est un CHANGEMENT CASSANT pour les
   consommateurs externes (CodeIDE via JitPack) — assumé par la
   refonte, matérialisé par la montée de version **2.0.0**. Pas d'alias
   de dépréciation : le propriétaire migre l'app dans la refonte.
6. **Membres d'API externes protégés** : les membres stdlib/ECJ/lsp4j
   appelés par le code (`.indices`, `.traverse`, …) ne sont JAMAIS
   traduits — le dictionnaire n'en contient pas et l'outil les
   conserve en passe-plat.

## 2. Périmètre et lots

| Lot | Périmètre | Fichiers | Statut |
|---|---|---|---|
| **L1** | `lsp-java` (6 source sets : main, test, bancStubs, bench, piloteOracle, formatBanc) + 45 fichiers `lsp-host` + docs/scripts | 482 réécrits | **LIVRÉ (04/12/2026, v2.0.0)** : 862 tests verts/0 échec, 3 reliquats (faux positifs anglais), fumée dist verte |
| L2 | `lsp-kotlin` (main/test/bench — vendor INTACT) + SPI + 37 fichiers `lsp-host` | 323 réécrits | **LIVRÉ (04/12/2026, v2.0.0)** : suite 677/677 verte, SPI renommé (KotlinLanguageEngineService), digeste re-signée |
| L3 | `lsp-xml` (main/test) + SPI + 20 fichiers `lsp-host` | 106 réécrits | **LIVRÉ (04/12/2026, v2.0.0)** : suite verte, SPI renommé (XmlLanguageEngine), paquet jo.lspxml.resources couvert (filtre corpus affiné) |
| L4 | `socle/index`, `socle/model`, `socle/testing`, `socle/ecj-art` | — | **CLOS PAR RETRAIT (04/12/2026)** : index/model/testing retirés du dépôt (intégration applicative — l'hôte CodeIDE sera réécrit autour des serveurs autonomes) ; `:ecj-art` gardé NON RENOMMÉ (shims câblés au jar ECJ patché : directives + noms de classes sur trois surfaces — risque > bénéfice) |
| **L6** | reliquats du code EXISTANT après les lots L1-L3 (audit 05/12 soir) : pivots du `main` (`excédent`→`excess` dans FixerAdditionParameters, `evictée`→`evicted` dans CacheParse, `littéral`→`literal` dans CouleursDocumentXml, `formattingFrappé`→`onTypeFormatting` sur TOUTE la chaîne SPI Kotlin — api/session/arbre capacités/serveur/test, `optionsFormattingFrappé`→`onTypeFormattingOptions`, `publiées`→`published`, `implémentée`→`implemented`, `cachée`→`hidden`) + variables locales accentuées des tests (syntaxCassée, ignoré, muté(s), doré, levée, époque, zéro, etc.) + 2 classes de test renommées avec leur fichier (`Fiche052FoldingFaçadeTest`→`Fiche052FoldingFacadeTest`, `InférenceFabriquesStdlibTest`→`InferenceFabriquesStdlibTest`) | ~90 remplacements, 32 fichiers | **LIVRÉ (05/12/2026, suite)** : java 879/879, kotlin 690/690, xml 286/286, pont 20/20 — digeste re-signée |
| L5 | option : déplacer `socle/ecj-art` sous `lsp-java/compagnons/ecj-art` (cosmétique — le chemin `:ecj-art` ne change PAS ; la question propriétaire « vendoring ecj » est tranchée : le compagnon PATCHÉ reste produit au build et embarqué dans `lib/` de la dist — vendor un binaire de 2,5 Mo ferait perdre la reproductibilité documentée du patch ASM) | — | option consignée |

Ordre L1→L4 choisi : lsp-java d'abord (demande propriétaire), puis les
LSP frères, le socle en dernier (les modules du socle sont importés par
tout le monde : les renommer d'abord multiplierait les corrections).

## 3. L'outil : `scripts/renommage/`

Un renommage de 43 000 lignes à la main n'est pas réaliste ; un `sed`
naïf détruirait commentaires et chaînes. L'outil du plan est un
**rafteur conscient de la syntaxe Kotlin** (`renommer_identifiants.py`) :

1. **Récursion mutuelle** entre la lecture de chaîne et la lecture de
   gabarit : une chaîne peut contenir `${…}` (lui-même porteur de
   sous-chaînes), une chaîne brute peut se terminer par un RUN de
   citations (`…""""`) dont seules les 3 dernières ferment —
   les identifiants des gabarits (`$x`, `${x()}`) sont du CODE et se
   traduisent, le contenu des chaînes JAMAIS ;
2. **Dictionnaire à deux étages** : `entiers` (identifiants verrouillés,
   ex. MoteurJava→JavaEngine, Plage→TextRange anti-collision lsp4j.Range)
   puis `composants` (mots camelCase, ~1400 entrées) ; la CASSE de
   chaque segment est conservée (MAX_VALUE reste MAJUSCULE, un
   passe-plat ne recase JAMAIS un mot anglais) ;
3. **locutions** : séquences figées (« espace de travail » →
   « workspace », « prise en charge » → « support ») ;
4. **renommage de fichiers** (convention de nommage du dépôt) et de
   **paquets** (répertoires sources KOTLIN seulement — jamais les
   ressources), préfixe `jo.codeide.lsp.java` STABLE ;
5. **cohérence référentielle** : la passe « agressive » (composants) ne
   s'applique qu'au module renommé ; les consommateurs (lsp-host,
   scripts, docs) ne reçoivent que la carte EXACTE des symboles
   renommés — pour les docs, les SYMBOLES seuls (jamais les mots
   simples : la prose reste française) ;
6. **rapport de reliquats** (`detecter_manques.py`) : les mots non
   couverts présumés anglais ; chaque lot itère jusqu'à couverture.

Le détecteur d'homonymes dangereux (membres `. appelés du code
original) a protégé `.indices` (stdlib Kotlin) et `.traverse` (ECJ
ASTNode) — retirés du dictionnaire, ils restent en passe-plat.

## 4. Conventions de traduction (verrouillées pour la cohérence)

| Domaine | Français (avant) | Anglais (après) |
|---|---|---|
| Classes pivots | `MoteurJava` | `JavaEngine` |
| | `ServeurLangageJava` | `JavaLanguageServer` |
| | `EnvironnementCompilation` | `CompilationEnvironment` |
| | `CapacitesServeur` | `ServerCapabilityCatalog` |
| | `ConvertisseurLsp` | `LspConverter` |
| | `RepereLignes` | `LineMap` |
| | `Plage` | `TextRange` (anti-collision `lsp4j.Range`) |
| Paquets | `protocole`→`protocol`, `formatage`→`formatting`, `survol`→`hover`, `renommage`→`rename`, `projetandroid`→`androidproject`, `memoire`→`memory`, `outils`→`tools`, `interne`→`internal`, `concurrence`→`concurrency`, `confort`→`comfort`, `gabarits`→`templates`, `hierarchie`→`hierarchy`, `pliage`→`folding`, `coloration`→`coloring`, `actionscode`→`codeactions` | |
| Composants usuels | moteur→engine, serveur→server, requete→request, compteur→counter, plage→range, decalage→offset, chaine→chain, tampon→buffer, verrou→lock, … | voir `dictionnaire.json` (source de vérité) |

Les baselines signées (parité corpus, bancs empreinte/latence, qualité
complétion) mesurent du COMPORTEMENT (sorties, timings) — un renommage
d'identifiants ne les change pas ; seule la digeste de corpus (hachage
des fichiers) est re-signée à chaque lot.

## 5. Jalons du lot L1 (livrés)

Bilan mesuré : **482 fichiers réécrits**, 15 paquets renommés, pivots
API verrouillés (JavaEngine, JavaLanguageServer, CompilationEnvironment,
ServerCapabilityCatalog, LspConverter, LineMap, TextRange), corpus de
tests INTACTS (données), suite **862/862 verte**, distribution 2.0.0
fumée verte, suite :kotlin verte après re-signature de la digeste.

Limites connues : les liens KDoc `[symbole]` vers les symboles renommés
dégénèrent en texte simple (cosmétique — le renommage du doc vivra avec
le lot docs) ; l'ordre des mots des composés français est préservé
(CibleNavigation→TargetNavigation : lisible ; les inversions sensibles
sont verrouillées dans `entiers`) ; 3 reliquats détectés sont des faux
positifs anglais (derive, deriveAndroid, deriveDuneRoot).

Jalons des lots L2/L3 (04/12/2026) : le VENDOR kotlin (grammaire + parseur
généré — `src/main/vendor`) est INTACT (tiers épinglé, jamais renommé) ; le
filtre « corpus de tests protégés » a été AFFINÉ — le PAQUET source
`jo.lspxml.resources` est traduit, seules les ressourrces de DONNÉES
(`src/<set>/resources`) restent intouchées ; corruption homonyme
`parameterActive` (fusion actif/active) réparée et suite 677/677 verte ;
les appels hôte sur-traduits au L1 sur l'API xml française RÉSOLVENT
désormais contre l'API renommée (same dictionary, même traduction).

Jalons du lot L6 (05/12 soir) : le pont `:forge-bridge` était DÉJÀ conforme
(écrit anglais dès le lot 2 — la règle du 04/12 s'applique au code NEUF) ;
l'audit complet (identifiants accentués hors commentaires/chaînes, gabarits
`${…}` compris, noms de test backtick traduits quand identifiants, pivots
français type `Plage`/`MoteurJava` vérifiés = KDoc/seulement) a cerné ~90
reliquats réels sur 32 fichiers. Les NOMS DE TEST en prose mi-française
(`fun \`zéro-false-positive…\``) restent TELS QUELS : convention assumée des
suites (prose de test, pas identifiants d'API — même choix que les lots
L2/L3). Dictionnaire : composants du lot consignés (excédent, evictée,
littéral, frappé, mutée…). Outil du lot : `scripts/renommage/lot_reliquats.py`
+ détecteur dédié `detecter_manques_pont.py`.

Jalons du lot : plan + outil + dictionnaire (itéré) ; passe lsp-java +
lsp-host + scripts + docs ; compile verte ; suite 862/862 verte ;
digeste re-signée ; version 2.0.0, distributions, CHANGELOG, journal du
chantier ; push + CI verte.
