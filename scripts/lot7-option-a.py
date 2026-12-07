#!/usr/bin/env python3
"""Lot 7 — option A : les deux moteurs LSP dans UN SEUL processus JVM.
Le client ouvre une session LSP sur le launcher kotlin (classpath +
lspxml.jar chargés dans la MÊME JVM) et maintient la session par des
didChange espacés pendant la durée."""
import json, os, subprocess, sys, time

JAVA = os.path.expanduser("~/.local/jdk/bin/java")
CLASSPATH = ("/home/z/my-project/code-lsp/lsp-kotlin/moteur/build/distribution/lspkotlin/lib/lspkotlin.jar:"
             "/home/z/my-project/code-lsp/lsp-xml/moteur/build/distribution/lspxml/lib/lspxml.jar")
PROJET = "/home/z/my-project/forge-clone/examples/application-compose"
KOTLIN = PROJET + "/app/src/main/kotlin/demo/app/MainActivity.kt"

with open(KOTLIN, encoding="utf-8") as f:
    texte = f.read()

proc = subprocess.Popen(
    [JAVA, "-cp", CLASSPATH, "jo.codeide.lsp.kotlin.launcher.LspKotlinLauncherKt"],
    stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

def envoyer(objet):
    corps = json.dumps(objet).encode()
    try:
        proc.stdin.write(f"Content-Length: {len(corps)}\r\n\r\n".encode() + corps)
        proc.stdin.flush()
    except (BrokenPipeError, ValueError):
        pass

envoyer({"jsonrpc": "2.0", "id": 1, "method": "initialize",
         "params": {"processId": os.getpid(), "rootUri": "file://" + PROJET,
                      "capabilities": {}}})
envoyer({"jsonrpc": "2.0", "method": "initialized", "params": {}})
uri = "file://" + KOTLIN
envoyer({"jsonrpc": "2.0", "method": "textDocument/didOpen", "params": {
    "textDocument": {"uri": uri, "languageId": "kotlin", "version": 1, "text": texte}}})
fin = time.time() + float(sys.argv[1] if len(sys.argv) > 1 else 60)
version = 1
while time.time() < fin:
    time.sleep(1.0)
    version += 1
    envoyer({"jsonrpc": "2.0", "method": "textDocument/didChange",
             "params": {"textDocument": {"uri": uri, "version": version},
                         "contentChanges": [{"text": texte + f"\n// édition {version}"}]}})
try:
    proc.stdin.close()
    proc.terminate()
except Exception:
    pass
