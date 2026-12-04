# lsp-xml — serveur de langage XML de CodeIDE (`lspxml`)

> Moteur XML migré TEL QUEL de `codeide-lsp` (`:lsp:xml`, XE1 — décision
> propriétaire du 13/11/2026) : parseur tolérant écrit main, DOM neutre,
> règles pures, complétion par contributeurs — PAS de Lemminx, PAS de XSD.
> Registre de provenance : [`docs/PROVENANCE-REPRISE-XML.md`](docs/PROVENANCE-REPRISE-XML.md).
>
> Étape « autonomie des serveurs » (04/12/2026,
> [docs/REFONTE-AUTONOMIE-SERVEURS.md](../docs/REFONTE-AUTONOMIE-SERVEURS.md)) :
> le serveur est **autonome et complet** — couche protocole LSP4J neuve
> (`jo.lspxml.server`) + lanceur de ligne de commande
> (`jo.lspxml.launcher`) + distribution prête à l'emploi. L'hôte Android
> l'ancien module `:host` a été RETIRÉ du dépôt le 04/12/2026 — ce serveur est autonome.

## État et version

| Grandeur | Valeur | Source |
|---|---|---|
| Statut | **EN SERVICE** — serveur autonome `lspxml` (repris 13/11/2026, renommé anglais lot L3 le 04/12/2026, v0.134.20) | registre de publication |
| Version du pack | celle du descripteur `jo/lspxml/pack/version.properties` (clé `version`, jamais codée) | ressource embarquée |
| Tests | 259 tests repris (migration, 25 classes — 0 échec) + 23 tests neufs (11 options, 8 protocole, 4 fumée) | `./gradlew :xml:test` |
| Distribution | `:xml:distribuer` → `build/distribution/lspxml/` + `lspxml-<version>.zip` | USAGE.md §1 |

## Démarrage, tests et distribution

```bash
./gradlew :xml:distribuer           # distribution AUTONOME : bin/lspxml + lib/ + zip
                                     #   → java -jar …/lspxml/lib/lspxml.jar --aide
./gradlew :xml:test                 # suite complète (repris + protocole + fumée)
```

Le serveur en UNE ligne (le point d'entrée, les arguments et le
NOURRISSAGE — plateforme SDK, sources, AAR : USAGE.md §1–§2) :

```sh
lsp-xml/moteur/build/distribution/lspxml/bin/lspxml \
    --racine <projet>/app/src/main --platform <sdk>/platforms/android-37.2
```

## Architecture en 6 lignes

1. **Parseur tolérant écrit main** (zéro dépendance moteur — comportement
   identique JVM/ART, jamais d'exception sur un buffer à moitié tapé).
2. **Règles pures** (structure, manifeste, layout, values, références)
   + garde « balise inconnue » conservatrice X4 (couture classpath).
3. **Nourrissage** : plateforme SDK (catalogue widgets/attrs XE2/XE3),
   racines sources (index des ressources XE3), AAR des dépendances (P3).
4. **Couche protocole LSP4J neuve** : conversions décalages ↔ positions
   UTF-16, diagnostics débouncés, gardes protocolaires (-32002/-32600).
5. **Lanceur CLI** : stdio/TCP, nourrissage par arguments, refus explicite
   des entrées incorrectes (code 2).
6. **SPI inchangé** : `jo.lspxml.api.MoteurLangageXml` derrière
   ServiceLoader + descripteur de pack — l'hôte Android n'a rien à changer.

## Documentation

| Document | Rôle |
|---|---|
| [`USAGE.md`](USAGE.md) | le serveur autonome, le nourrissage, la surface LSP exacte |
| [`docs/PROVENANCE-REPRISE-XML.md`](docs/PROVENANCE-REPRISE-XML.md) | registre de reprise (R9.2) |
| [`docs/PLAN-MIGRATION.md`](docs/PLAN-MIGRATION.md) | plan d'accueil historique (l'état « réservé » qu'il décrit est dépassé) |
| [`CHANGELOG.md`](CHANGELOG.md) | historique des versions |
