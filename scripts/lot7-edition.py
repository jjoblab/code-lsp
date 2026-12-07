#!/usr/bin/env python3
"""Lot 7 — le client d'édition du banc mémoire : LSP 3.17 sur stdio vers
les serveurs lancés par mesurer-lot7.sh. Ouvre les documents principaux
du projet Compose moyen, puis une session d'édition compressée (un
didChange/seconde). Le banc mesure la mémoire PENDANT cette session."""
import json
import os
import subprocess
import sys
import time

DUREE = float(sys.argv[1]) if len(sys.argv) > 1 else 90.0
PROJET = "/home/z/my-project/forge-clone/examples/application-compose"
KOTLIN = "/home/z/my-project/code-lsp/lsp-kotlin/moteur/build/distribution/lspkotlin/bin/lspkotlin"
XML = "/home/z/my-project/code-lsp/lsp-xml/moteur/build/distribution/lspxml/bin/lspxml"
JAVA = os.path.expanduser("~/.local/jdk/bin/java")


def lancement(cmd):
    return subprocess.Popen(
        cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL
    )


def envoyer(proc, objet):
    corps = json.dumps(objet).encode()
    entete = f"Content-Length: {len(corps)}\r\n\r\n".encode()
    proc.stdin.write(entete + corps)
    proc.stdin.flush()


def attendre_id(proc, identifiant, delai=30.0):
    """Lit le fil du serveur jusqu'à la réponse de `identifiant`."""
    debut = time.time()
    tampon = b""
    while time.time() - debut < delai:
        morceau = proc.stdout.read(1)
        if not morceau:
            time.sleep(0.05)
            continue
        tampon += morceau
        if b"\r\n\r\n" in tampon:
            lignes = tampon.split(b"\r\n\r\n", 1)[0].decode()
            taille = 0
            for ligne in lignes.split("\r\n"):
                if ligne.lower().startswith("content-length:"):
                    taille = int(ligne.split(":")[1].strip())
            reste = tampon.split(b"\r\n\r\n", 1)[1]
            while len(reste) < taille:
                morceau = proc.stdout.read(taille - len(reste))
                if morceau:
                    reste += morceau
                else:
                    time.sleep(0.05)
            message = json.loads(reste[:taille])
            if message.get("id") == identifiant:
                return message
            tampon = b""
    return None


def session(proc, uri, texte, duree):
    """Ouvre le document puis didChange espacés pendant `duree` secondes."""
    envoyer(proc, {
        "jsonrpc": "2.0", "id": 1, "method": "initialize",
        "params": {"processId": os.getpid(), "rootUri": "file://" + PROJET,
                    "capabilities": {}}})
    attendre_id(proc, 1)
    envoyer(proc, {"jsonrpc": "2.0", "method": "initialized", "params": {}})
    envoyer(proc, {"jsonrpc": "2.0", "method": "textDocument/didOpen", "params": {
        "textDocument": {"uri": uri, "languageId": "kotlin", "version": 1,
                          "text": texte}}})
    fin = time.time() + duree
    version = 1
    while time.time() < fin:
        time.sleep(1.0)
        version += 1
        envoyer(proc, {"jsonrpc": "2.0", "method": "textDocument/didChange",
                        "params": {
                            "textDocument": {"uri": uri, "version": version},
                            "contentChanges": [
                                {"text": texte + "\n// édition " + str(version)}]}})
    envoyer(proc, {"jsonrpc": "2.0", "method": "textDocument/didClose",
                   "params": {"textDocument": {"uri": uri}}})


def main():
    uri_kotlin = "file://" + PROJET + "/app/src/main/kotlin/demo/app/MainActivity.kt"
    chemin_kotlin = uri_kotlin[len("file://"):]
    try:
        with open(chemin_kotlin, encoding="utf-8") as f:
            texte_kotlin = f.read()
    except OSError:
        print("document Kotlin introuvable :", chemin_kotlin, file=sys.stderr)
        texte_kotlin = "fun main() {}\n"
    uri_xml = "file://" + PROJET + "/app/src/main/AndroidManifest.xml"
    try:
        with open(uri_xml[len("file://"):], encoding="utf-8") as f:
            texte_xml = f.read()
    except OSError:
        print("manifeste introuvable", file=sys.stderr)
        texte_xml = "<manifest/>\n"
    # Session compressée : DUREE répartie sur les DEUX serveurs (la
    # fenêtre mémoire commune couvre l'édition des deux langages).
    proc_kotlin = lancement(["bash",
        "/home/z/my-project/code-lsp/lsp-kotlin/moteur/build/distribution/lspkotlin/bin/lspkotlin"])
    proc_xml = lancement(["bash",
        "/home/z/my-project/code-lsp/lsp-xml/moteur/build/distribution/lspxml/bin/lspxml"])
    moitie = DUREE / 2
    session(proc_kotlin, uri_kotlin, texte_kotlin, moitie)
    session(proc_xml, uri_xml, texte_xml, moitie)
    for proc in (proc_kotlin, proc_xml):
        try:
            proc.stdin.close()
            proc.terminate()
        except Exception:
            pass
    print("session d'édition compressée terminée")


if __name__ == "__main__":
    main()
