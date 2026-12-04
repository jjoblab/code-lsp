#!/usr/bin/env python3
"""Itération du lot L1 : balaye lsp-java avec le traducteur et liste les
mots FRANÇAIS encore non couverts par le dictionnaire (les mots anglais
non couverts sont du passe-plat LÉGITIME — on les ignore)."""
import sys
import json
import re
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from renommer_identifiants import Traducteur, Rafteur  # noqa: E402

RACINES = ["../../lsp-java/moteur/src/main", "../../lsp-java/moteur/src/test", "../../lsp-java/moteur/src/bancStubs"]

# Mots anglais légitimes observés (passe-plat — jamais traduits).
EXCLUS = set(
    """val source import string return null fun java assert org list type public eclipse
    true private int test node lsp internal codeide offset jo class compiler to is jdt
    empty binding text equals ast declaration params map path get index resolve document
    var boolean file files uri lsp4j scope in reference kotlin false override package
    fqcn position not or code diagnostic else size for length service name item api demo
    add trim start try completion exception array indent with diagnostics lookup catch
    main jupiter junit nio fqn write unit module items client let message jar run imports
    base android method substring append create last end set catching diagnose caret while
    first util cache action object arguments xml continue expression usages data compilation
    contains kind range concurrent all filter field identifier signature and sdk did
    jars any locale const hash directories mutable time id instruction app jdk read
    replace resilient temp starts annotation system navigation count visit directory
    static src variable home layout inspection local open symbol single total resolved
    classpath join qualified env selector options at super value workspace ecj statement
    assume new down size copy paste get set put add let run take give find seek tell
    call make keep hold list sort fill swap move cast type name value data info text
    body head tail item pair group part side edge tree leaf root node path route index
    token label title mark sign flag state phase stage level layer slice chunk piece
    block frame slot cell panel board scope range bound limit threshold cap budget
    input output entry exit source target origin stream buffer reader writer loader
    parser lexer scanner visitor walker runner walker builder factory provider server
    client host agent service worker pool queue stack heap ring cycle loop pass turn
    batch burst chunk flow pipe channel port socket cable link bridge gateway router
    dispatcher scheduler monitor listener observer subscriber publisher emitter sender
    receiver consumer producer wrapper adapter delegate proxy mediator broker handler
    holder container carrier carrier basket bin trunk vault shelf rack stack pile heap
    map grid table matrix chart graph diagram layout template schema model pattern
    form format style theme skin flavor brand label badge stamp icon avatar picture
    image photo video audio sound voice speech text word letter digit number figure
    count total sum product ratio rate percent share quota slice portion piece part
    average mean median deviation variance distribution frequency percentile sample
    population corpus dataset specimen probe sensor gauge meter clock timer calendar
    date day month year hour minute second moment instant period phase stage epoch
    era age duration latency throughput capacity load pressure stress strain tension
    force power energy weight mass volume density size scale dimension measure metric
    score rank grade level degree order sequence series chain link ring network mesh
    grid lattice frame structure frame shell skin core kernel engine motor machine
    device tool instrument utensil gadget appliance fixture harness rig mount bracket
    clip clamp pin bolt screw nut nail rivet seam joint weld bond tie knot lace cord
    rope string thread yarn fiber filament wire cable line trace track trail path way
    road street avenue lane boulevard highway route passage corridor hall room chamber
    house home dwelling abode residence quarters shelter cover roof wall floor ceiling
    door gate portal entry exit mouth opening hole gap slit slot notch groove channel
    duct tube pipe hose conduit line vein artery capillary vessel container tank drum
    barrel bucket pail basin bowl cup mug glass bottle flask vial jar jug pitcher teapot
    kettle pot pan skillet wok boiler furnace oven stove grill toaster blender mixer
    grinder juicer squeezer press vise clamp cradle sling hammock nest den burrow lair
    cage pen coop kennel stable barn shed silo granary storehouse depot warehouse
    stock inventory supply reserve stockpile backlog queue backlog inventory roster
    register list index catalog directory annuary registry ledger journal log diary
    chronicle history archive record file dossier folder binder portfolio case crate
    box chest trunk case bag sack pouch wallet purse pocket sack pack bundle package
    parcel packet envelope wrapper casing shell husk pod capsule cartridge clip magazine
    charger adapter plug socket outlet port jack connector link coupler fitting joint
    hinge pivot axle shaft rod bar stick pole mast tower column pillar post stake peg
    hook loop ring clasp latch lock bolt bar chain rope cable wire cord line strand
    filament yarn thread string fiber filament hair bristle whisker spine thorn prickle
    spike point tip end edge border margin rim brink verge fringe trim skirt flap lid
    cover cap crown crest summit peak top apex vertex zenith nadir base bottom foot
    foundation ground floor terrain soil earth dirt dust mud clay loam silt sand grain
    gravel pebble stone rock boulder cliff crag ledge shelf sill sill ledge projection
    jut bulge bump knob node knot gnarl lump clump cluster bunch bundle group set lot
    batch stack pile heap mass bulk volume size extent area range scope reach span
    width breadth depth height altitude elevation stature size dimension magnitude
   """.split()
)

MOTIF_FR = re.compile(
    r"(tion|tions|ment|ments|eurs?|euses?|ance|ence|age|ages|ite|ites|aire|aires|able|ible|ibles|"
    r"aux|eux|el|elle|elles|ette|ettes|eque|eques|iere|ieres|iere|oire|oires)$"
)
FR_CONNUS = {
    "symbole", "symboles", "membre", "membres", "brut", "bruts", "sur", "un", "une", "au", "est",
    "sont", "etat", "etats", "cle", "cles", "chemin", "chemins", "fichier", "fichiers", "mot",
    "mots", "nom", "noms", "liste", "piles", "fils", "fille", "filles", "enfant", "enfants",
    "compteur", "compteurs", "longueur", "fenetre", "fenetres", "espace", "etendu", "etendue",
    "etendues", "etendus", "modificateur", "modificateurs", "legende", "legendes", "rendu",
    "rendus", "rendue", "rendues", "objet", "objets", "champ", "champs", "valeur", "valeurs",
}


def principal() -> int:
    traducteur = Traducteur(json.load(open("dictionnaire.json", encoding="utf-8")))

    class Espion(Rafteur):
        def traiter_texte(self, texte, carte_seulement=False):
            traducteur.carte = {}
            Rafteur.traiter_texte(self, texte, False)
            traducteur.carte = {}
            return texte

    rafteur = Espion(traducteur, appliquer=False)
    reliquats: Counter = Counter()
    for racine in RACINES:
        for fichier in Path(racine).rglob("*.kt"):
            rafteur.traiter_texte(fichier.read_text(encoding="utf-8"))
            reliquats.update(traducteur.reliquats)
            traducteur.reliquats.clear()

    francais = {
        m: n
        for m, n in reliquats.items()
        if m not in traducteur.composants
        and not m.startswith("!")
        and len(m) > 2
        and m not in EXCLUS
        and (MOTIF_FR.search(m) or m in FR_CONNUS)
    }
    print(f"{len(francais)} mots français probables non couverts :")
    for mot, nombre in sorted(francais.items(), key=lambda kv: -kv[1]):
        print(f"{mot}:{nombre}", end="  ")
    print()
    return 0


if __name__ == "__main__":
    sys.exit(principal())
