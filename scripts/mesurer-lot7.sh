#!/bin/bash
# Lot 7 — banc mémoire : option B (nominal, un processus par LSP) :
# Forge (EngineMain) + lspkotlin + lspxml + session d'édition compressée,
# RSS/tas mesurés par /proc et jcmd pendant la session.
set -u
OPTION="${1:-B}"
DUREE="${2:-90}"
FORGE=/home/z/my-project/forge-clone
JAVA=~/.local/jdk/bin/java
OUT=/home/z/my-project/scripts/lot7-mesures-${OPTION}.jsonl
rm -f "$OUT"

# Forge (EngineMain stdio) : processus moteur (protocole 15, sans client
# ici — vit et garde son espace de travail chaud pré-chargé le cas échéant).
"$JAVA" -cp "$FORGE/engine/build/libs/engine-0.4.8.jar:$FORGE/api/build/libs/api-0.4.8.jar:$FORGE/json/build/libs/json-0.4.8.jar" \
    jo.forge.engine.bootstrap.EngineMain >/tmp/lot7-forge.log 2>&1 &
PID_FORGE=$!

# Session d'édition compressée (les LSP y sont lancés PAR le client) :
python3 /home/z/my-project/scripts/lot7-edition.py "$DUREE" >/tmp/lot7-edition.log 2>&1 &
PID_SESSION=$!

start=$(date +%s)
while [ $(( $(date +%s) - start )) -lt "$DUREE" ]; do
    ts=$(date +%s)
    for pid in $PID_FORGE $(pgrep -f 'lspkotlin|lspxml|lspjava' 2>/dev/null); do
        [ -d "/proc/$pid" ] || continue
        nom=$(tr '\0' ' ' < /proc/$pid/cmdline | grep -o 'lspkotlin\|lspxml\|lspjava' | head -1)
        [ -z "$nom" ] && nom=forge
        rss=$(awk '/VmRSS/ {print $2}' /proc/$pid/status 2>/dev/null)
        echo "{\"option\":\"$OPTION\",\"ts\":$ts,\"proc\":\"$nom\",\"pid\":$pid,\"rss_kb\":${rss:-0}}" >> "$OUT"
    done
    sleep 5
done
kill $PID_FORGE $PID_SESSION 2>/dev/null; pkill -f lspkotlin 2>/dev/null; pkill -f lspxml 2>/dev/null
echo "mesures : $OUT ($(wc -l < "$OUT") échantillons)"
