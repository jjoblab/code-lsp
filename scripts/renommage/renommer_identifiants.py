#!/usr/bin/env python3
"""Renommage des identifiants Kotlin FR→EN — outil du lot L1 du plan
docs/PLAN-RENOMMAGE-ANGLAIS.md.

Principes (plan §3) :
  - un TOKENIZER conscient de la syntaxe Kotlin : commentaires, KDoc et
    CHAÎNES sont protégés (jamais réécrits) ; seuls les identifiants de
    l'état CODE le sont — y compris dans les gabarits ${…} (du code) ;
  - un DICTIONNAIRE à deux étages : `entiers` (identifiants verrouillés,
    ex. MoteurJava→JavaEngine) puis `composants` (mots camelCase,
    ex. compteur→counter) ;
  - la COHÉRENCE référentielle : la passe « agressive » (composants) ne
    s'applique qu'au module renommé ; les consommateurs (lsp-host,
    scripts, docs) ne reçoivent que la carte EXACTE des symboles
    renommés — aucune traduction approximative contre des API externes ;

Modes :
  scan      : histogramme des composants (sans rien écrire) — pour
              compléter le dictionnaire ;
  traduire  : applique le dictionnaire au périmètre du module, renomme
              les fichiers et les paquets, écrit la carte des symboles ;
  propager  : applique la carte exacte aux fichiers consommateurs.

Le mode dry-run est le DÉFAUT (--appliquer pour écrire).
"""

import argparse
import json
import re
import shutil
import sys
from collections import Counter
from pathlib import Path

# Mots-clés durs de Kotlin : une traduction qui en produirait un doit être
# refusée (identifiant backtick interdit par convention du dépôt).
MOTS_CLES = {
    "as", "break", "class", "continue", "do", "else", "false", "for",
    "fun", "if", "in", "interface", "is", "null", "object", "package",
    "return", "super", "this", "throw", "true", "try", "typealias",
    "typeof", "val", "var", "when", "while",
}

IDENTIFIANT = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
MOT_ACCENTUE = re.compile(r"[A-Za-zÀ-ÿ_][A-Za-zÀ-ÿ0-9_]*")


def segmenter(nom: str) -> list[tuple[str, str]]:
    """Segmente un identifiant en (texte, séparateur) — casse conservée.

    Les séparateurs sont "" (camelCase) ou "_" (constantes) ; les suites
    de MAJUSCULES forment un segment (API, URL, LSP, MAX_VALUE…).
    """
    morceaux = re.findall(r"[A-Z]+(?![a-z])|[A-Z][a-z0-9]*|[a-z0-9]+|_", nom)
    segments: list[tuple[str, str]] = []
    for morceau in morceaux:
        if morceau == "_":
            if segments:
                texte_seg, sep = segments[-1]
                segments[-1] = (texte_seg, sep + "_")
            else:
                segments.append(("", "_"))
        elif segments and segments[-1][0] == "":
            texte_seg, sep = segments.pop()
            segments.append((morceau, sep))
        else:
            segments.append((morceau, ""))
    return segments


def caser(mot: str, modele: str) -> str:
    """Applique la CASSE du segment modèle au mot traduit."""
    if modele.isupper():
        return mot.upper()
    if modele[:1].isupper():
        return mot[:1].upper() + mot[1:]
    return mot


def decomposer(nom: str) -> list[str]:
    """Décompose un identifiant camelCase en composants minuscules (legacy)."""
    return [t.lower() for t, _ in segmenter(nom) if t]


class Traducteur:
    """Le traducteur d'identifiants : entiers, locutions, composants.

    Ordre de priorité : identifiant ENTIERS (noms d'API verrouillés) ;
    LOCUCTIONS (séquences de segments — « espace de travail » →
    « workspace ») ; COMPOSANTS (mot à mot). La CASSE de chaque segment
    est conservée (MAX_VALUE reste MAJUSCULE — un passe-plat ne recase
    JAMAIS un mot anglais).
    """

    def __init__(self, dictionnaire: dict):
        self.entiers: dict[str, str] = dictionnaire.get("entiers", {})
        self.composants: dict[str, str] = dictionnaire.get("composants", {})
        # Locutions : séquences de composants FR → traduction EN unique.
        locutions: dict[str, str] = {
            "espace de travail": "workspace",
            "prise en charge": "support",
            "serveur de langage": "language server",
            "retour a la ligne": "newline",
            "mise a jour": "update",
            "mise en cache": "caching",
            "mise en oeuvre": "implementation",
            "file d attente": "queue",
            "garde fou": "guardrail",
            "mise en page": "layout",
        }
        self.locutions: dict[tuple[str, ...], str] = {
            tuple(k.split()): v for k, v in locutions.items()
        }
        self.reliquats: Counter = Counter()
        self.carte: dict[str, str] = {}

    def traduire(self, nom: str) -> str | None:
        """Traduit un identifiant ; None s'il doit rester tel quel.

        Sémantique « passe-plat » : un composant ABSENT du dictionnaire est
        supposé anglais et CONSERVÉ — les identifiants mixtes
        (`moteurSource`) se traduisent donc ; un mot français manquant
        reste en français et est consigné au rapport (reliquat, lot
        suivant du plan).
        """
        if nom in self.entiers:
            return self.entiers[nom]
        segments = segmenter(nom)
        if not segments:
            return None
        bases = [t.lower() for t, _ in segments]

        # Locutions d'abord : une séquence connue devient UN segment
        # (casse du PREMIER segment, séparateur du DERNIER consommé).
        pieces: list[tuple[str, str]] = []
        traduit = False
        i = 0
        while i < len(segments):
            locution_trouvee = False
            for longueur in range(min(4, len(segments) - i), 1, -1):
                cle = tuple(bases[i : i + longueur])
                if cle in self.locutions:
                    piece = caser(self.locutions[cle], segments[i][0])
                    pieces.append((piece, segments[i + longueur - 1][1]))
                    traduit = True
                    i += longueur
                    locution_trouvee = True
                    break
            if locution_trouvee:
                continue
            segment_texte, separateur = segments[i]
            base = bases[i]
            t = self.composants.get(base)
            if t is None:
                # Passe-plat (présumé anglais) : le segment reste TEL QUEL
                # (casse incluse — jamais de recasage d'un mot anglais).
                self.reliquats[base] += 1
                pieces.append((segment_texte, separateur))
            else:
                traduit = True
                pieces.append((caser(t, segment_texte), separateur))
            i += 1
        if not traduit:
            return None
        # Recomposition : chaque pièce garde SON séparateur (camelCase ou _).
        resultat = "".join(texte_piece + sep for texte_piece, sep in pieces)
        if resultat == nom:
            return None
        if resultat.lower() in MOTS_CLES:
            # Collision avec un mot-clé : refus, consigné au rapport.
            self.reliquats["!" + nom] += 1
            return None
        return resultat

    def traduire_accentue(self, contenu: str) -> str | None:
        """Traduit le contenu d'un identifiant backtick (`nom en français`)."""
        if contenu.strip() == "":
            return None

        def remplacer(correspondance: re.Match) -> str:
            mot = correspondance.group(0)
            traduit = self.composants.get(mot.lower())
            if traduit is None:
                self.reliquats[mot.lower()] += 1
                return mot
            # On préserve la casse simple (minuscule) des noms de test.
            return traduit

        resultat = MOT_ACCENTUE.sub(remplacer, contenu)
        if resultat == contenu:
            return None
        return resultat


class Rafteur:
    """Tokeniseur Kotlin + réécriture des identifiants de l'état CODE.

    Les gabarits de chaîne (${…} et $ident) contiennent du CODE : ils
    sont traités par RÉCURSION (recherche de l'accolade fermante
    consciente des chaînes et gabarits imbriqués) — aucun suivi
    incrémental de profondeur, aucune désynchronisation possible.
    """

    def __init__(self, traducteur: Traducteur, appliquer: bool, enregistrer: bool = True):
        self.traducteur = traducteur
        self.appliquer = appliquer
        self.enregistrer = enregistrer

    # ----------------------------------------------------------------- //
    # Recherche de la fin d'un gabarit ${…} : accolade fermante APPARIÉE.
    # ----------------------------------------------------------------- //

    def fin_gabarit(self, texte: str, i: int) -> int:
        """Index de l'accolade fermant le gabarit ouvert en [i) (après « ${ »).

        Saute les chaînes (et leurs gabarits) et compte les accolades de
        code ; rend -1 si non trouvée (fin du texte : gabarit tronqué).
        """
        profondeur = 1
        n = len(texte)
        while i < n:
            c = texte[i]
            deux = texte[i : i + 2]
            trois = texte[i : i + 3]
            if trois == '"""':
                j = self.fin_brute(texte, i + 3)
                i = j
            elif c == '"':
                i = self.fin_chaine(texte, i + 1)
            elif c == "'":
                j = i + 1
                while j < n and texte[j] != "'":
                    j += 2 if texte[j] == "\\" else 1
                i = j + 1
            elif deux == "${":
                j = self.fin_gabarit(texte, i + 2)
                i = (j + 1) if j >= 0 else n
            elif c == "{":
                profondeur += 1
                i += 1
            elif c == "}":
                profondeur -= 1
                if profondeur == 0:
                    return i
                i += 1
            elif deux == "//":
                j = texte.find("\n", i)
                i = j if j >= 0 else n
            elif trois == "/**" or deux == "/*":
                j = texte.find("*/", i + 2)
                i = (j + 2) if j >= 0 else n
            else:
                i += 1
        return -1

    def fin_chaine(self, texte: str, i: int) -> int:
        """Index APRÈS la chaîne ordinaire ouverte avant [i).

        Récursion mutuelle avec [fin_gabarit] : une chaîne peut CONTENIR
        des gabarits ${…} (eux-mêmes porteurs de sous-chaînes) — leur
        citation n'est JAMAIS la fermeture de la chaîne englobante.
        """
        n = len(texte)
        while i < n:
            c = texte[i]
            deux = texte[i : i + 2]
            if c == "\\":
                i += 2
            elif c == '"':
                return i + 1
            elif deux == "${":
                j = self.fin_gabarit(texte, i + 2)
                i = (j + 1) if j >= 0 else n
            else:
                i += 1
        return n

    def fin_brute(self, texte: str, i: int) -> int:
        """Index APRÈS la chaîne brute (triple guillemets) ouverte avant [i).

        Règle Kotlin sur les runs de citations finales : les 3
        les 3 DERNIÈRES ferment la chaîne, les précédentes sont du
        — on consomme donc le run ENTIER dès qu'il atteint 3.
        """
        n = len(texte)
        while i < n:
            if texte[i : i + 3] == '"""':
                j = i
                while j < n and texte[j] == '"':
                    j += 1
                return j
            i += 1
        return n

    # ----------------------------------------------------------------- //
    # Traduction d'une zone de CODE (entre deux bornes, sans gabarit ouvert).
    # ----------------------------------------------------------------- //

    def traduire_code(self, jeton: str, carte_seulement: bool) -> str:
        if carte_seulement:
            return self.traducteur.carte.get(jeton, jeton)
        traduit = self.traducteur.traduire(jeton)
        if traduit is not None:
            if self.enregistrer:
                self.traducteur.carte[jeton] = traduit
            return traduit
        return jeton

    def traduire_zone(self, texte: str, debut: int, fin: int, sortie: list, carte_seulement: bool) -> None:
        """Traduit la zone de code [debut, fin) en APPENDANT dans sortie."""
        i = debut
        while i < fin:
            c = texte[i]
            deux = texte[i : i + 2]
            trois = texte[i : i + 3]
            if deux == "//":
                j = texte.find("\n", i)
                j = fin if j < 0 or j > fin else j
                sortie.append(texte[i:j])
                i = j
            elif trois == "/**" or deux == "/*":
                j = texte.find("*/", i + 2)
                j = fin if j < 0 or j > fin else j + 2
                j = min(j, fin)
                sortie.append(texte[i:j])
                i = j
            elif trois == '"""':
                j = self.fin_brute(texte, i + 3)
                j = min(j, fin)
                self.traduire_brute(texte, i, j, sortie, carte_seulement)
                i = j
            elif c == '"':
                j = self.fin_chaine(texte, i + 1)
                j = min(j, fin)
                self.traduire_chaine(texte, i, j, sortie, carte_seulement)
                i = j
            elif c == "'":
                j = i + 1
                while j < fin and texte[j] != "'":
                    j += 2 if texte[j] == "\\" else 1
                sortie.append(texte[i : min(j + 1, fin)])
                i = min(j + 1, fin)
            elif c == "`":
                # Identifiant backtick : UN SEUL LIGNE (la grammaire Kotlin
                # interdit les retours à la ligne dans un identifiant) — un
                # backtick de KDoc (`/** … */`) ne peut JAMAIS engloutir la
                # suite du fichier.
                j = texte.find("`", i + 1)
                fin_ligne = texte.find("\n", i + 1)
                if fin_ligne < 0:
                    fin_ligne = fin
                if j < 0 or j > fin_ligne:
                    # pas de fermant sur la ligne : caractère littéral
                    sortie.append(c)
                    i += 1
                    continue
                j = min(j + 1, fin)
                contenu = texte[i + 1 : j - 1]
                if carte_seulement:
                    sortie.append(texte[i:j])
                else:
                    traduit = self.traducteur.traduire_accentue(contenu)
                    if traduit is not None and self.enregistrer:
                        self.traducteur.carte[f"`{contenu}`"] = traduit
                    sortie.append("`" + (traduit or contenu) + "`")
                i = j
            else:
                correspondance = IDENTIFIANT.match(texte, i)
                if correspondance:
                    jeton = correspondance.group(0)
                    sortie.append(self.traduire_code(jeton, carte_seulement))
                    i = correspondance.end()
                else:
                    sortie.append(c)
                    i += 1

    def traduire_chaine(self, texte: str, debut: int, fin: int, sortie: list, carte_seulement: bool) -> None:
        """Traduit une chaîne ordinaire [debut, fin) : gabarits $… = du CODE."""
        i = debut + 1
        sortie.append(texte[debut])
        while i < fin:
            c = texte[i]
            deux = texte[i : i + 2]
            if c == "\\":
                sortie.append(texte[i : i + 2])
                i += 2
            elif deux == "${":
                j = self.fin_gabarit(texte, i + 2)
                if j < 0 or j >= fin:
                    # gabarit tronqué : le reste part tel quel
                    sortie.append(texte[i:fin])
                    i = fin
                else:
                    sortie.append("${")
                    self.traduire_zone(texte, i + 2, j, sortie, carte_seulement)
                    sortie.append("}")
                    i = j + 1
            elif c == "$":
                correspondance = IDENTIFIANT.match(texte, i + 1)
                if correspondance:
                    sortie.append("$")
                    sortie.append(self.traduire_code(correspondance.group(0), carte_seulement))
                    i = correspondance.end()
                else:
                    sortie.append(c)
                    i += 1
            else:
                sortie.append(c)
                i += 1

    def traduire_brute(self, texte: str, debut: int, fin: int, sortie: list, carte_seulement: bool) -> None:
        """Traduit une chaîne brute (triple guillemets) : gabarits = du CODE."""
        i = debut + 3
        sortie.append(texte[debut : debut + 3])
        while i < fin:
            c = texte[i]
            deux = texte[i : i + 2]
            if deux == "${":
                j = self.fin_gabarit(texte, i + 2)
                if j < 0 or j >= fin:
                    sortie.append(texte[i:fin])
                    i = fin
                else:
                    sortie.append("${")
                    self.traduire_zone(texte, i + 2, j, sortie, carte_seulement)
                    sortie.append("}")
                    i = j + 1
            elif c == "$":
                correspondance = IDENTIFIANT.match(texte, i + 1)
                if correspondance:
                    sortie.append("$")
                    sortie.append(self.traduire_code(correspondance.group(0), carte_seulement))
                    i = correspondance.end()
                else:
                    sortie.append(c)
                    i += 1
            else:
                sortie.append(c)
                i += 1

    def traiter_texte(self, texte: str, carte_seulement: bool = False) -> str:
        """Réécrit les identifiants CODE du texte (chaînes/commentaires protégés)."""
        sortie: list[str] = []
        self.traduire_zone(texte, 0, len(texte), sortie, carte_seulement)
        return "".join(sortie)


def fichiers_kotlin(racines: list[Path]) -> list[Path]:
    """Les .kt SOURCES seuls : les RESSOURCES (corpus de tests) sont des
    données — jamais traduites, jamais renommées (les chaînes des tests
    référencent leurs noms originaux)."""
    resultat = []
    for racine in racines:
        if racine.is_file():
            resultat.append(racine)
        else:
            resultat.extend(racine.rglob("*.kt"))
    def est_ressource_donnees(chemin: Path) -> bool:
        """RESSOURCES DE DONNÉES seulement : src/<sourceSet>/resources —
        jamais un PAQUET source qui s'appellerait « resources » (le moteur
        XML en a un : jo/lspxml.resources)."""
        parties = chemin.parts
        for i, partie in enumerate(parties):
            if partie == "resources" and i >= 2:
                if parties[i - 1] in ("main", "test") and parties[i - 2] == "src":
                    return True
        return False

    return [p for p in resultat if "build" not in p.parts and not est_ressource_donnees(p)]


def mode_scan(racines: list[Path], sortie: Path) -> int:
    """Histogramme des composants d'identifiants CODE (rien n'est écrit)."""
    compteur: Counter = Counter()
    traducteur = Traducteur({"entiers": {}, "composants": {}})

    class CompteurRafteur(Rafteur):
        def traiter_texte(self, texte, carte_seulement=False):
            # Version instrumentée : compte au lieu d'écrire.
            original = self.traducteur.carte
            self.traducteur.carte = {}
            Rafteur.traiter_texte(self, texte, False)
            self.traducteur.carte = original
            return texte

    rafteur = CompteurRafteur(traducteur, appliquer=False)
    for fichier in fichiers_kotlin(racines):
        rafteur.traiter_texte(fichier.read_text(encoding="utf-8"))
        compteur.update(traducteur.reliquats)
        traducteur.reliquats.clear()
    histogramme = {mot: nombre for mot, nombre in compteur.most_common()}
    sortie.write_text(json.dumps(histogramme, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"{len(histogramme)} composants distincts — histogramme : {sortie}")
    return 0


def mode_traduire(
    racines: list[Path],
    dictionnaire: dict,
    renommage_paquets: dict[str, str],
    appliquer: bool,
    sortie_carte: Path,
) -> int:
    """Passe agressive sur le module : identifiants + fichiers + paquets."""
    traducteur = Traducteur(dictionnaire)
    rafteur = Rafteur(traducteur, appliquer)
    cible = fichiers_kotlin(racines)

    renommages_fichiers: list[tuple[Path, Path]] = []
    for fichier in cible:
        texte = fichier.read_text(encoding="utf-8")
        traduit = rafteur.traiter_texte(texte)
        if traduit != texte:
            if appliquer:
                fichier.write_text(traduit, encoding="utf-8")
                print(f"réécrit : {fichier}")
        # Renommage du fichier si son nom est un identifiant renommé.
        base = fichier.stem
        nouveau = traducteur.traduire(base)
        if nouveau:
            destination = fichier.with_name(nouveau + ".kt")
            renommages_fichiers.append((fichier, destination))

    for source, destination in renommages_fichiers:
        if appliquer:
            if destination.exists():
                print(f"CONFLIT de renommage : {destination} existe déjà", file=sys.stderr)
                return 1
            source.rename(destination)
            print(f"fichier renommé : {source.name} -> {destination.name}")

    # Paquets : répertoires + lignes package/import (sweep du dépôt entier).
    if appliquer and renommage_paquets:
        deplacer_paquets(racines, renommage_paquets)
        reecrire_imports(Path("."), renommage_paquets, cible)

    sortie_carte.parent.mkdir(parents=True, exist_ok=True)
    sortie_carte.write_text(
        json.dumps(traducteur.carte, ensure_ascii=False, indent=1, sort_keys=True),
        encoding="utf-8",
    )
    print(f"carte des symboles renommés ({len(traducteur.carte)}) : {sortie_carte}")
    if traducteur.reliquats:
        print("composants non couverts (reliquats) :")
        for mot, nombre in traducteur.reliquats.most_common(40):
            print(f"  {mot}: {nombre}")
    return 0


def deplacer_paquets(racines: list[Path], renommage: dict[str, str]) -> None:
    """Déplace les répertoires de paquets français vers leurs noms anglais.

    SOURCES KOTLIN SEULEMENT : les répertoires hors arborescence
    ``*/kotlin/`` (ressources de tests notamment) ne BOUGENT PAS — ce
    sont des données, citées par des littéraux de chaîne protégés.
    """
    for racine in racines:
        if not racine.is_dir():
            continue
        for chemin in sorted(racine.rglob("*/"), key=lambda p: -len(p.parts)):
            if "kotlin" not in chemin.parts:
                continue
            nom = chemin.name
            if nom in renommage:
                destination = chemin.with_name(renommage[nom])
                if destination.exists():
                    print(f"CONFLIT de paquet : {destination} existe déjà", file=sys.stderr)
                    continue
                chemin.rename(destination)
                print(f"paquet déplacé : {chemin} -> {destination}")


def reecrire_imports(racine: Path, renommage: dict[str, str], exclus: list[Path]) -> None:
    """Réécrit les segments de paquet dans TOUT fichier .kt du dépôt."""
    exclus_resolus = {p.resolve() for p in exclus}
    for fichier in racine.rglob("*.kt"):
        if "build" in fichier.parts or fichier.resolve() in exclus_resolus:
            continue
        texte = fichier.read_text(encoding="utf-8")
        nouveau = texte
        for ancien, neuf in renommage.items():
            nouveau = nouveau.replace(
                f"jo.codeide.lsp.java.{ancien}", f"jo.codeide.lsp.java.{neuf}"
            )
        if nouveau != texte:
            fichier.write_text(nouveau, encoding="utf-8")
            print(f"imports réécrits : {fichier}")


def mode_propager(cibles: list[Path], carte: dict[str, str], appliquer: bool) -> int:
    """Applique la carte EXACTE des symboles aux consommateurs (aucune invention)."""
    fichiers: list[Path] = []
    for cible in cibles:
        if cible.is_dir():
            fichiers.extend(cible.rglob("*.kt"))
        else:
            fichiers.append(cible)
    traducteur = Traducteur({})
    traducteur.carte = {k.strip("`"): v for k, v in carte.items() if not k.startswith("`")}
    rafteur = Rafteur(traducteur, appliquer, enregistrer=False)
    for fichier in fichiers:
        if fichier.suffix == ".kt":
            texte = fichier.read_text(encoding="utf-8")
            traduit = rafteur.traiter_texte(texte, carte_seulement=True)
            if traduit != texte:
                if appliquer:
                    fichier.write_text(traduit, encoding="utf-8")
                print(f"propagé : {fichier}")
        else:
            # Scripts et docs : remplacement textuel des symboles exacts.
            texte = fichier.read_text(encoding="utf-8")
            traduit = texte
            for ancien, neuf in traducteur.carte.items():
                traduit = re.sub(rf"\b{re.escape(ancien)}\b", neuf, traduit)
            if traduit != texte:
                if appliquer:
                    fichier.write_text(traduit, encoding="utf-8")
                print(f"propagé (texte) : {fichier}")
    return 0


def principal() -> int:
    analyseur = argparse.ArgumentParser(description=__doc__)
    analyseur.add_argument("mode", choices=["scan", "traduire", "propager"])
    analyseur.add_argument("--cible", nargs="+", type=Path, required=True,
                           help="répertoires/fichiers du périmètre")
    analyseur.add_argument("--dictionnaire", type=Path, default=None)
    analyseur.add_argument("--paquets", type=Path, default=None,
                           help="JSON {fr: en} des paquets à renommer")
    analyseur.add_argument("--carte", type=Path, default=None,
                           help="carte des symboles (sortie de traduire, entrée de propager)")
    analyseur.add_argument("--sortie", type=Path, default=None,
                           help="fichier de sortie (histogramme ou carte)")
    analyseur.add_argument("--appliquer", action="store_true",
                           help="écrire les modifications (sinon dry-run)")

    args = analyseur.parse_args()

    if args.mode == "scan":
        sortie = args.sortie or Path("histogramme.json")
        return mode_scan(args.cible, sortie)

    dictionnaire = {}
    if args.dictionnaire:
        dictionnaire = json.loads(args.dictionnaire.read_text(encoding="utf-8"))
    paquets = {}
    if args.paquets:
        paquets = json.loads(args.paquets.read_text(encoding="utf-8"))

    if args.mode == "traduire":
        sortie = args.sortie or Path("carte-symboles.json")
        return mode_traduire(args.cible, dictionnaire, paquets, args.appliquer, sortie)

    carte = {}
    if args.carte:
        carte = json.loads(args.carte.read_text(encoding="utf-8"))
    return mode_propager(args.cible, carte, args.appliquer)


if __name__ == "__main__":
    sys.exit(principal())
