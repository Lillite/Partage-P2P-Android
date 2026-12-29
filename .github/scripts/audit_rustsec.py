#!/usr/bin/env python3
"""Failles connues des paquets Rust du moteur des tunnels (native/tunnels/Cargo.lock).

Lit une copie de la base RustSec (https://github.com/rustsec/advisory-db) et affiche une ligne
JSON par avis qui touche une version verrouillée : faille, ou avis d'information (paquet
abandonné, code douteux). Les versions retirées de crates.io ne sont pas dans cette base.
Le robot « Veille moteur natif » ouvre un ticket par avis. Aucune dépendance hors de Python.

    python3 audit_rustsec.py <Cargo.lock> <dossier advisory-db>
"""
import json
import os
import re
import sys
import tomllib


def version(v):
    """« 1.2.3-beta » -> (1, 2, 3) ; les parties absentes valent 0."""
    nombres = [int(x) for x in re.findall(r"\d+", v.split("-")[0].split("+")[0])[:3]]
    return tuple(nombres + [0] * (3 - len(nombres)))


def satisfait(v, exigence):
    """Vrai si la version v répond à une exigence Cargo (« >= 1.2, < 1.4 », « ^0.3.1 », « 1.2 »)."""
    vv = version(v)
    for partie in exigence.split(","):
        partie = partie.strip()
        m = re.match(r"(>=|<=|>|<|=|\^|~)?\s*(\d+(?:\.\d+){0,2})", partie)
        if not m:
            return False
        op = m.group(1) or "^"
        nb = len(m.group(2).split("."))
        b = version(m.group(2))
        if op == ">=":
            ok = vv >= b
        elif op == "<=":
            ok = vv <= b
        elif op == ">":
            ok = vv > b
        elif op == "<":
            ok = vv < b
        elif op == "=":
            ok = vv[:nb] == b[:nb]
        elif op == "~":
            ok = vv >= b and vv[: min(nb, 2)] == b[: min(nb, 2)]
        else:  # ^ : même premier nombre non nul
            if b[0] > 0 or nb == 1:
                ok = vv >= b and vv[0] == b[0]
            elif b[1] > 0 or nb == 2:
                ok = vv >= b and vv[:2] == b[:2]
            else:
                ok = vv == b
        if not ok:
            return False
    return True


def lire_avis(chemin):
    """Le bloc TOML d'un avis RustSec (fichier Markdown) et son titre."""
    texte = open(chemin, encoding="utf-8").read()
    m = re.search(r"```toml\n(.*?)```", texte, re.S)
    if not m:
        return None
    avis = tomllib.loads(m.group(1))
    titre = re.search(r"^# (.+)$", texte[m.end():], re.M)
    avis["titre"] = titre.group(1).strip() if titre else ""
    return avis


def auditer(lock, base):
    paquets = tomllib.load(open(lock, "rb")).get("package", [])
    trouves = []
    for p in paquets:
        if "source" not in p:  # paquet local (notre façade, le moteur patché) : pas sur crates.io
            continue
        dossier = os.path.join(base, "crates", p["name"])
        if not os.path.isdir(dossier):
            continue
        for nom in sorted(os.listdir(dossier)):
            avis = lire_avis(os.path.join(dossier, nom))
            if not avis:
                continue
            a = avis.get("advisory", {})
            if a.get("withdrawn"):
                continue
            versions = avis.get("versions", {})
            sures = versions.get("patched", []) + versions.get("unaffected", [])
            if any(satisfait(p["version"], e) for e in sures):
                continue
            trouves.append({
                "id": a.get("id", nom[:-3]),
                "paquet": p["name"],
                "version": p["version"],
                "genre": a.get("informational") or "faille",
                "titre": avis["titre"],
                "corrige": versions.get("patched", []),
                "url": f"https://rustsec.org/advisories/{a.get('id', nom[:-3])}.html",
            })
    return trouves


def principal(args):
    if len(args) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    for t in auditer(args[0], args[1]):
        print(json.dumps(t, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
