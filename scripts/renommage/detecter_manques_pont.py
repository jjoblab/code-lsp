#!/usr/bin/env python3
"""Itération du lot « pont forge-bridge » : balaye pont/forge-bridge avec
le traducteur du plan de renommage et liste les identifiants FRANÇAIS
encore non couverts (les mots anglais non couverts sont du passe-plat
LÉGITIME — on les ignore), plus un état de couverture par fichier."""
import sys
import json
import re
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from renommer_identifiants import Traducteur  # noqa: E402

RACINE_PONT = Path(__file__).parent.parent.parent / "pont" / "forge-bridge" / "src"


def principal() -> int:
    traducteur = Traducteur(json.load(open(Path(__file__).parent / "dictionnaire.json", encoding="utf-8")))
    declares_tous = []
    par_fichier: dict[str, list[str]] = {}
    for fichier in sorted(RACINE_PONT.rglob("*.kt")):
        txt = fichier.read_text(encoding="utf-8")
        declares = re.findall(
            r"(?:fun|val|var|class|object|interface|enum class)\s+`?([A-Za-zÀ-ÿ0-9_]+)`?", txt
        )
        declares_tous.extend(declares)
        traduits = {d: traducteur.traduire(d) for d in declares}
        changés = {d: t for d, t in traduits.items() if t is not None}
        if changés:
            par_fichier[str(fichier.relative_to(RACINE_PONT))] = changés
    print("== identifiants déclarés du pont traduits par le dictionnaire ==")
    for f, changés in par_fichier.items():
        print(f"  {f}")
        for avant, apres in changés.items():
            print(f"    {avant}  →  {apres}")
    print()
    print("== reliquats FRANÇAIS non couverts (à ajouter au dictionnaire) ==")
    for mot, n in sorted(traducteur.reliquats.items(), key=lambda kv: -kv[1]):
        if not mot.startswith("!"):
            print(f"  {mot: <40} {n}")
    return 0


if __name__ == "__main__":
    sys.exit(principal())
