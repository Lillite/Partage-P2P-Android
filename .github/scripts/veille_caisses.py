#!/usr/bin/env python3
"""Nouvelles versions des caisses Rust que nous choisissons nous-mêmes (moteur des tunnels).

audit_rustsec.py ne signale que les failles ; ce script signale les nouvelles versions des
dépendances directes de nos Cargo.toml (native/tunnels, native/bencode), celles qu'aucun autre
robot ne suit (Dependabot ne peut pas lire native/tunnels : le moteur ipv8-rust-tunnels n'est
présent qu'après native/build-native.sh). Les caisses du moteur lui-même suivent ipv8-rust-tunnels
(veille de son dépôt). Lit l'index de crates.io (https://index.crates.io, une ligne JSON par
version) ; une ligne JSON par caisse en retard : la dernière version stable non retirée est plus
récente que celle que notre exigence a verrouillée dans Cargo.lock (même si une autre caisse en tire une
plus récente : num-traits 0.1 et 0.2 ensemble, par exemple). Aucune dépendance hors de Python.

    python3 veille_caisses.py <Cargo.lock> <Cargo.toml>... [--index URL ou dossier]

Le premier Cargo.toml est celui du Cargo.lock (ses dépendances de test comptent) ; les suivants sont
branchés par chemin ([patch]) et seules leurs dépendances de compilation sont verrouillées.
Code 0 : lecture faite ; 3 : index de crates.io illisible (passager) ; autre : vraie erreur.
"""
import importlib.util
import json
import os
import re
import sys
import tomllib
import urllib.error
import urllib.request

INDEX = "https://index.crates.io"
INDEX_ILLISIBLE = 3

# la lecture des exigences Cargo (« 0.2 », « ^1.4 », « >= 1, < 2 ») est celle d'audit_rustsec.py
_spec = importlib.util.spec_from_file_location(
    "audit_rustsec", os.path.join(os.path.dirname(os.path.abspath(__file__)), "audit_rustsec.py"))
_audit = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_audit)


def version(v):
    """« 1.2.3 » -> (1, 2, 3) ; les parties absentes valent 0."""
    nombres = [int(x) for x in re.findall(r"\d+", v.split("-")[0].split("+")[0])[:3]]
    return tuple(nombres + [0] * (3 - len(nombres)))


def chemin_index(nom):
    """Chemin d'une caisse dans l'index de crates.io (règle des préfixes de Cargo)."""
    n = nom.lower()
    if len(n) <= 2:
        return f"{len(n)}/{n}"
    if len(n) == 3:
        return f"3/{n[0]}/{n}"
    return f"{n[:2]}/{n[2:4]}/{n}"


def directes(cargo_toml, tests=True):
    """Dépendances directes prises sur crates.io : {nom de la caisse: exigence}. tests=False :
    sans les dépendances de test (un paquet branché par [patch] ne les verrouille pas)."""
    with open(cargo_toml, "rb") as f:
        t = tomllib.load(f)
    sections = ["dependencies", "build-dependencies"] + (["dev-dependencies"] if tests else [])
    tables = [t] + list(t.get("target", {}).values())  # [target.'cfg(…)'.dependencies] compris
    sortie = {}
    for table in tables:
        for section in sections:
            for cle, spec in table.get(section, {}).items():
                if isinstance(spec, str):
                    sortie[cle] = spec
                elif "path" in spec or "git" in spec or "registry" in spec:
                    continue  # notre code, un dépôt ou un autre registre : pas sur crates.io
                else:
                    sortie[spec.get("package", cle)] = spec.get("version", "*")
    return sortie


def verrouillees(cargo_lock):
    """{nom: [versions verrouillées prises sur crates.io]}."""
    with open(cargo_lock, "rb") as f:
        lock = tomllib.load(f)
    sortie = {}
    for p in lock.get("package", []):
        if str(p.get("source", "")).startswith("registry+"):
            sortie.setdefault(p["name"], []).append(p["version"])
    return sortie


def lire_index(nom, index):
    """Lignes JSON de l'index pour une caisse (URL ou copie locale, pour les tests)."""
    chemin = chemin_index(nom)
    if index.startswith("http"):
        req = urllib.request.Request(f"{index}/{chemin}", headers={"User-Agent": "veille-caisses"})
        with urllib.request.urlopen(req, timeout=60) as r:
            texte = r.read().decode("utf-8")
    else:
        with open(os.path.join(index, chemin), encoding="utf-8") as f:
            texte = f.read()
    return [json.loads(l) for l in texte.splitlines() if l.strip()]


def derniere(lignes):
    """Dernière version stable (sans « -beta ») et non retirée, ou None."""
    stables = [l["vers"] for l in lignes if not l.get("yanked") and "-" not in l["vers"]]
    return max(stables, key=version, default=None)


def en_retard(cargo_lock, tomls, index=INDEX):
    lock = verrouillees(cargo_lock)
    vues = set()
    for i, toml in enumerate(tomls):
        for nom, exigence in sorted(directes(toml, tests=i == 0).items()):
            if nom in vues:
                continue
            vues.add(nom)
            # la version que NOTRE exigence a verrouillée (une autre caisse peut en tirer une autre)
            nous = max((x for x in lock.get(nom, []) if exigence == "*" or _audit.satisfait(x, exigence)),
                       key=version, default=None)
            if nous is None:
                yield {"caisse": nom, "erreur": "absente de Cargo.lock", "fichier": toml}
                continue
            d = derniere(lire_index(nom, index))
            if d is not None and version(d) > version(nous):
                yield {"caisse": nom, "nous": nous, "derniere": d, "exigence": exigence, "fichier": toml}


def main(argv):
    index = INDEX
    if "--index" in argv:
        i = argv.index("--index")
        index = argv[i + 1]
        argv = argv[:i] + argv[i + 2:]
    if len(argv) < 2:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        lignes = list(en_retard(argv[0], argv[1:], index))
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as e:
        print(f"index de crates.io illisible : {e}", file=sys.stderr)
        return INDEX_ILLISIBLE
    for ligne in lignes:
        print(json.dumps(ligne, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
