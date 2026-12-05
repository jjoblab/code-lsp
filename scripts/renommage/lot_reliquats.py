#!/usr/bin/env python3
"""Lot reliquats (05/12 soir) : renomme les identifiants français restants
dans le code EXISTANT (règle du 04/12 — plan PLAN-RENOMMAGE-ANGLAIS.md).
Cible : `excédent`, `evictée`, `littéral`, `formattingFrappé` (main) et les
variables locales accentuées des tests. Le dictionnaire reçoit D'ABORD les
composants manquants, puis les fichiers sont réécrits mot exact (casse et
contexte vérifiés : seulement les identifiants, jamais les commentaires ni
les chaînes)."""
import json
import re
import sys
from pathlib import Path

RACINE = Path(__file__).parent.parent.parent

# (fichier, [ (mot_exact, traduction) ]) — pivots du MAIN d'abord.
MAIN = [
    (
        "lsp-java/moteur/src/main/kotlin/jo/codeide/lsp/java/codeactions/FixerAdditionParameters.kt",
        [("excédent", "excess")],
    ),
    (
        "lsp-java/moteur/src/main/kotlin/jo/codeide/lsp/java/internal/CacheParse.kt",
        [("evictée", "evicted")],
    ),
    (
        "lsp-xml/moteur/src/main/kotlin/jo/lspxml/resolution/CouleursDocumentXml.kt",
        [("littéral", "literal")],
    ),
]

# formattingFrappé : méthode PUBLIQUE du SPI Kotlin → onTypeFormatting
# (miroir LSP `textDocument/onTypeFormatting`). Ordre des fichiers :
# SPI d'abord, puis implémentation, serveur, catalogue, test.
FRAPPE = [
    "lsp-kotlin/moteur/src/main/kotlin/jo/codeide/lsp/kotlin/api/KotlinLanguageSession.kt",
    "lsp-kotlin/moteur/src/main/kotlin/jo/codeide/lsp/kotlin/session/SessionLanguageKotlinDocuments.kt",
    "lsp-kotlin/moteur/src/main/kotlin/jo/codeide/lsp/kotlin/session/CapabilitiesTree.kt",
    "lsp-kotlin/moteur/src/main/kotlin/jo/codeide/lsp/kotlin/protocol/ServerCapabilityCatalog.kt",
    "lsp-kotlin/moteur/src/main/kotlin/jo/codeide/lsp/kotlin/protocol/ServerLanguageKotlin.kt",
    "lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/session/CapabilitiesTreeKotlinTest.kt",
]

# Variables locales accentuées des TESTS (identifiants internes — aucune
# incidence publique ; traduction simple et sûre).
TESTS = [
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/DoubleBufferTest.kt", [("levée", "raised")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/Fiche001DiagnosticServiceTest.kt", [("syntaxCassée", "brokenSyntax")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/Fiche047RouterFileTest.kt", [("engineRouté", "routedEngine")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/IntentsAndGeneratedTest.kt", [("doré", "golden")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/Fiche024CacheLocationTest.kt", [("encodé", "encoded")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/protocol/UsagesGroupesRpcTest.kt", [("entryVideViewVideHonnête", "emptyEntryEmptyViewHonest")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/coherence/P2ZeroFalsePositiveCorpusTest.kt", [("zéro", "zero")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/coherence/P6CompletionResolubleTest.kt", [("couvertureTypée", "typedCoverage"), ("muté", "mutated")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/coherence/P7RenameOnTest.kt", [("mutés", "mutated"), ("résultat", "result"), ("sessionVérif", "sessionCheck")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/coherence/P8CohrenceInterFilesTest.kt", [("recalculés", "recalculated"), ("textAMuté", "textMutated"), ("éditer", "edit")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/coherence/P9ResistanceFrappeTest.kt", [("membersClassés", "membersSorted"), ("tronqué", "truncated")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/parite/Fiche011ToleranceErrorsTest.kt", [("mutée", "mutated")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/protocol/CasDoresProtocolKotlinTest.kt", [("époque", "epoch")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/session/Fiche045SessionLanguageKotlinK3Test.kt", [("après", "after"), ("complétion", "completion"), ("définition", "definition")]),
    ("lsp-kotlin/moteur/src/test/kotlin/jo/codeide/lsp/kotlin/session/ModeProfondK2Test.kt", [("tolérance", "tolerance")]),
    ("lsp-kotlin/moteur/src/main/kotlin/jo/codeide/lsp/kotlin/session/ScanGenerated.kt", [("publiées", "published")]),
    ("lsp-kotlin/moteur/src/bench/kotlin/jo/codeide/lsp/kotlin/bench/CorpusQualityCompletion.kt", [("motCleTémoin", "keywordWitness")]),
    ("lsp-java/moteur/src/bench/kotlin/jo/codeide/lsp/java/bench/CorpusQualityCompletion.kt", [("déterministe", "deterministic")]),
    ("lsp-java/moteur/src/main/kotlin/jo/codeide/lsp/java/androidproject/WriterClassLegere.kt", [("implémentée", "implemented")]),
    ("lsp-java/moteur/src/main/kotlin/jo/codeide/lsp/java/inspections/InspectionsPilotes.kt", [("implémentée", "implemented")]),
    ("lsp-java/moteur/src/main/kotlin/jo/codeide/lsp/java/JavaEngine.kt", [("cachée", "hidden")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/hover/ChantierAJavadocClasspathTest.kt", [("ignoré", "ignored")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/hover/ChantierDOrigineHoverTest.kt", [("ignoré", "ignored")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/protocol/ChantierBSymbolsLibrariesTest.kt", [("ignoré", "ignored")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/protocol/ChantierCResolveDocumentationTest.kt", [("ignoré", "ignored")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/protocol/ChantierHLinkSourceDecompileeTest.kt", [("ignoré", "ignored")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/protocol/ChantierIDocumentLinkTest.kt", [("ignoré", "ignored")]),
    ("lsp-java/moteur/src/test/kotlin/jo/codeide/lsp/java/protocol/P1CamelHumpsSymbolsTest.kt", [("ignoré", "ignored")]),
    ("lsp-xml/moteur/src/main/kotlin/jo/lspxml/resolution/RenameXml.kt", [("éditer", "edit")]),
]


def remplacer_identifiants(texte: str, mot: str, trad: str) -> tuple[str, int]:
    """Remplace le mot UNIQUEMENT hors commentaires et hors chaînes.

    Analyse naïve mais suffisante pour ces fichiers Kotlin : on retire les
    commentaires et le contenu des chaînes en les masquant, on remplace
    par limite de mot, puis on réinjekte.
    """
    masques: list[str] = []

    def masquer(m: re.Match) -> str:
        masques.append(m.group(0))
        return f"\x00M{len(masques) - 1}\x00"

    # chaînes (y compris brutes et gabarits) et commentaires, MASQUÉS
    contenu = re.sub(
        r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"' + r"|'(?:\\.|[^'\\\n])*'" + r"|\`[^\`\n]*\`",
        masquer,
        texte,
    )
    contenu = re.sub(r"/\*[\s\S]*?\*/", masquer, contenu)
    contenu = re.sub(r"//[^\n]*", masquer, contenu)
    nouveau, n = re.subn(rf"\b{re.escape(mot)}\b", trad, contenu)
    # réinjection des masques
    while "\x00M" in nouveau:

        def demasquer(m: re.Match) -> str:
            return masques[int(m.group(1))]

        nouveau = re.sub(r"\x00M(\d+)\x00", demasquer, nouveau)
    return nouveau, n


def principal() -> int:
    total = 0
    for chemin, paires in MAIN + TESTS:
        f = RACINE / chemin
        texte = f.read_text(encoding="utf-8")
        for mot, trad in paires:
            texte, n = remplacer_identifiants(texte, mot, trad)
            if n == 0:
                print(f"AVERTISSEMENT : {mot} introuvable en identifiant dans {chemin}")
            total += n
        f.write_text(texte, encoding="utf-8")
        print(f"  réécrit : {chemin}")
    # formattingFrappé → onTypeFormatting partout (identifiant exact,
    # jamais présent dans les chaînes du dépôt)
    for chemin in FRAPPE:
        f = RACINE / chemin
        texte = f.read_text(encoding="utf-8")
        texte, n = remplacer_identifiants(texte, "formattingFrappé", "onTypeFormatting")
        if n == 0:
            print(f"AVERTISSEMENT : formattingFrappé introuvable dans {chemin}")
        total += n
        f.write_text(texte, encoding="utf-8")
        print(f"  réécrit : {chemin} ({n}× formattingFrappé)")
    print(f"TOTAL remplacements : {total}")

    # dictionnaire : consigner les composants ajoutés par ce lot
    dico = json.loads((RACINE / "scripts/renommage/dictionnaire.json").read_text(encoding="utf-8"))
    for mot, trad in {
        "excédent": "excess",
        "excédé": "exceeded",
        "evictée": "evicted",
        "littéral": "literal",
        "frappé": "typed",
        "cachée": "hidden",
        "levée": "raised",
        "mutée": "mutated",
        "muté": "mutated",
        "mutés": "mutated",
        "publiées": "published",
        "implémentée": "implemented",
        "ignoré": "ignored",
        "encodé": "encoded",
        "tronqué": "truncated",
        "zéro": "zero",
        "époque": "epoch",
        "tolérance": "tolerance",
        "après": "after",
        "définition": "definition",
        "complétion": "completion",
        "résultat": "result",
        "doré": "golden",
        "évi": "evi",
    }.items():
        if mot not in dico["composants"]:
            dico["composants"][mot] = trad
    (RACINE / "scripts/renommage/dictionnaire.json").write_text(
        json.dumps(dico, ensure_ascii=False, indent=1), encoding="utf-8"
    )
    print("dictionnaire : composants du lot consignés")
    return 0


if __name__ == "__main__":
    sys.exit(principal())
