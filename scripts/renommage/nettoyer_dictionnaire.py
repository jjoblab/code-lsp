#!/usr/bin/env python3
"""Nettoyage du dictionnaire de renommage (lot L1) :
  - JSON : les clés dupliquées sont SILENCIEUSES (dernière valeur gagne) —
    on éclate puis re-fusionne explicitement pour tracer les conflits ;
  - SUPPRESSION des composants qui sont des MOTS ANGLAIS courants du code
    Kotlin (file, case, part, gain…) : les traduire corromprait les
    identifiants anglais existants (lowerCase → lowerCell…) ;
  - harmonisation des conflits (retour → result, jamais le mot-clé return).
"""
import json
from collections import defaultdict
from pathlib import Path

CHEMIN = Path(__file__).with_name("dictionnaire.json")

# Composants INTERDITS à la traduction : mots anglais réellement présents
# dans les identifiants du code (le passe-plat les conserve déjà).
INTERDITS = {
    "file", "case", "part", "gain", "note", "sur", "second", "seconds",
    "suite", "some", "charge", "mission", "observation", "division",
    "main", "mineur", "nature", "natures", "parent", "parents",
    "type", "types", "token", "tokens", "state", "status",
    "position", "positions", "value", "values", "name", "names",
    "text", "texts", "string", "strings", "content", "contents",
    "label", "labels", "title", "titles", "detail", "details",
    "index", "indexes", "line", "lines", "column", "columns",
    "code", "codes", "version", "versions", "revision", "revisions",
    "iteration", "iterations", "test", "tests", "sample", "samples",
    "element", "elements", "item", "items", "collection", "collections",
    "component", "components", "module", "modules", "interface",
    "interfaces", "api", "apis", "doc", "docs", "example", "examples",
    "model", "models", "protocol", "protocols", "source", "sources",
    "target", "targets", "path", "paths", "root", "roots", "node",
    "nodes", "branch", "branches", "level", "levels", "layer", "layers",
    "block", "blocks", "section", "sections", "fragment", "fragments",
    "instance", "instances", "original", "category", "categories",
    "family", "families", "form", "forms", "format", "formats",
    "structure", "structures", "pattern", "patterns", "table", "tables",
    "grid", "grids", "map", "maps", "order", "group", "groups",
    "set", "sets", "sequence", "sequences", "limit", "limits",
    "rule", "rules", "policy", "policies", "strategy", "strategies",
    "method", "methods", "function", "functions", "call", "calls",
    "parameter", "parameters", "argument", "arguments", "field",
    "fields", "member", "members", "attribute", "attributes",
    "property", "properties", "annotation", "annotations", "modifier",
    "modifiers", "declaration", "declarations", "definition",
    "definitions", "expression", "expressions", "statement",
    "statements", "instruction", "instructions", "command", "commands",
    "process", "daemon", "task", "tasks", "work", "pool", "pools",
    "service", "services", "application", "applications", "program",
    "programs", "script", "scripts", "tool", "tools", "library",
    "libraries", "server", "servers", "client", "clients", "host",
    "hosts", "agent", "agents", "core", "cores", "engine", "engines",
    "frame", "frames", "slot", "slots", "cell", "cells", "buffer",
    "buffers", "stream", "streams", "reader", "readers", "writer",
    "writers", "offset", "offsets", "length", "size", "count",
    "counter", "counters", "number", "numbers", "digit", "digits",
    "byte", "bytes", "word", "words", "time", "clock", "date",
    "dates", "year", "month", "day", "days", "hour", "hours",
    "minute", "minutes", "memory", "allocation", "allocations",
    "release", "releases", "leak", "leaks", "cache", "caches",
    "guard", "guards", "lock", "locks", "protection", "security",
    "safety", "condition", "conditions", "signal", "signals",
    "notification", "notifications", "message", "messages", "info",
    "diagnostic", "diagnostics", "trace", "traces", "log", "logs",
    "history", "histories", "archive", "archives", "result", "results",
    "effect", "effects", "impact", "impacts", "influence", "output",
    "outputs", "input", "inputs", "entry", "entries", "exit",
    "response", "responses", "request", "requests", "callback",
    "callbacks", "hook", "hooks", "listener", "listeners", "observer",
    "observers", "subscriber", "subscribers", "provider", "providers",
    "factory", "factories", "constructor", "constructors", "builder",
    "builders", "adapter", "adapters", "wrapper", "wrappers", "proxy",
    "proxies", "delegate", "delegates", "container", "containers",
    "holder", "holders", "discovery", "failure", "failures", "error",
    "errors", "warning", "warnings", "alert", "alerts", "problem",
    "problems", "symptom", "symptoms", "verdict", "verdicts",
    "conclusion", "conclusions", "remark", "remarks", "success",
    "feedback", "loss", "losses", "risk", "risks", "danger", "dangers",
    "threat", "threats", "constraint", "constraints", "deadline",
    "deadline", "budget", "budgets", "quota", "period", "periods",
    "delay", "delays", "expiry", "rate", "throughput", "capacity",
    "capacities", "overload", "overloads", "load", "loads", "balance",
    "metric", "metrics", "statistic", "statistics", "variance",
    "distribution", "frequency", "frequencies", "ratio", "ratios",
    "share", "shares", "total", "sum", "product", "products",
    "formula", "formulas", "calculation", "calculations", "estimation",
    "accuracy", "seed", "draw", "draws", "population", "timeout",
    "timeouts", "phase", "phases", "stage", "stages", "transition",
    "transitions", "machine", "machines", "workflow", "continuity",
    "resume", "suspend", "suspended", "pause", "idle", "active",
    "inactive", "dormant", "wakeup", "timer", "timers", "emergency",
    "emergencies", "priority", "priorities", "preference",
    "preferences", "option", "options", "alternative", "alternatives",
    "possibility", "possibilities", "margin", "margins", "freedom",
    "flexibility", "obligation", "obligations", "duty", "duties",
    "responsibility", "responsibilities", "role", "roles", "goal",
    "goals", "purpose", "intent", "intents", "wish", "wishes",
    "offer", "offers", "proposal", "proposals", "advice", "directive",
    "directives", "order", "execution", "executions", "launch",
    "boot", "bootstrap", "initialization", "installation", "deploy",
    "configuration", "settings", "adjustment", "calibration",
    "optimization", "performance", "latency", "speed", "consumption",
    "usage", "usage", "activation", "deactivation", "toggle",
    "toggles", "switch", "switches", "measure", "measures",
    "deviation", "cumulative", "product", "remainder", "modulo",
    "factor", "factors", "coefficient", "coefficients", "constant",
    "constants", "variable", "variables", "unknown", "equation",
    "approximation", "rounding", "precision", "tolerance", "exact",
    "random", "saturation", "balancing", "default", "initialValue",
}

# Forçages explicites de conflits relevés à la relecture.
FORCAGES = {
    "retour": "result",       # JAMAIS « return » (mot-clé Kotlin)
    "retours": "results",
    "file": None,             # mot anglais : interdit de traduire
    "case": None,
    "part": None,
    "gain": None,
}


def charger_dictionnaire_brut():
    """Charge le JSON en gardant trace des DOUBLONS (clé → valeurs vues)."""
    entiers = defaultdict(list)
    composants = defaultdict(list)

    def paires(paire):
        if isinstance(paire, dict):
            for cle, valeur in paire.items():
                yield cle, valeur

    from json import JSONDecoder
    decodeur = JSONDecoder(object_pairs_hook=lambda p: p)
    brut = decodeur.decode(CHEMIN.read_text(encoding="utf-8"))
    for cle, section in brut:
        if cle == "entiers":
            for k, v in section:
                entiers[k].append(v)
        elif cle == "composants":
            for k, v in section:
                composants[k].append(v)
    return entiers, composants


entiers, composants = charger_dictionnaire_brut()

conflits = []
for cle, valeurs in list(composants.items()):
    distinctes = set(valeurs)
    if len(distinctes) > 1:
        conflits.append((cle, distinctes))
    if cle in INTERDITS and FORCAGES.get(cle) is None:
        del composants[cle]
        continue
    if cle in FORCAGES and FORCAGES[cle] is None:
        del composants[cle]
        continue
    if cle in FORCAGES:
        composants[cle] = FORCAGES[cle]
    else:
        composants[cle] = valeurs[-1]

for cle, valeurs in list(entiers.items()):
    distinctes = set(valeurs)
    if len(distinctes) > 1:
        conflits.append((cle, distinctes))
    entiers[cle] = valeurs[-1]

if conflits:
    print("CONFLITS de doublons tranchés (dernière valeur) :")
    for cle, valeurs in conflits:
        print(" ", cle, "→", valeurs)

nettoye = {
    "entiers": dict(sorted(entiers.items())),
    "composants": dict(sorted(composants.items())),
}
CHEMIN.write_text(
    json.dumps(nettoye, ensure_ascii=False, indent=1), encoding="utf-8"
)
print(f"dictionnaire nettoyé : {len(entiers)} entiers, {len(composants)} composants")
