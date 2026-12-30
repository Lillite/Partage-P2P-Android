#!/usr/bin/env python3
"""Prochain numéro d'une famille d'identifiants (docs/origines/<FAMILLE>.md).

Deux PR ouvertes en même temps prenaient le même numéro (DG-66, PR 397, 30 déc. 2026) : chacune ne
voyait que main. Ce script regarde aussi les numéros déjà pris par les PR ouvertes, et la copie de
travail, puis donne le numéro qui suit le plus grand de tous (les trous ne sont jamais repris :
un numéro retiré a pu être cité ailleurs) :

  python3 .github/scripts/prochain-identifiant.py DG          → le numéro suivant (et qui tient quoi)

Sources lues : le fichier de la famille dans la copie de travail, sur origin/main (git show), et les
lignes ajoutées à ce fichier par chaque PR ouverte vers main (gh api). Si gh ne répond pas, le script
le dit et donne le numéro d'après main et la copie de travail seulement (code 2).
"""
from __future__ import annotations

import json
import pathlib
import re
import subprocess
import sys

RACINE = pathlib.Path(__file__).resolve().parents[2]


def numeros(texte: str, famille: str, ajouts_seulement: bool = False) -> set[int]:
    motif = re.compile(r"^%s\|\s*%s-(\d+)\s*\|" % (r"\+" if ajouts_seulement else "", re.escape(famille)), re.M)
    return {int(m.group(1)) for m in motif.finditer(texte)}


def lancer(args: list[str]) -> str | None:
    try:
        p = subprocess.run(args, capture_output=True, text=True, timeout=60, cwd=RACINE)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return p.stdout if p.returncode == 0 else None


def depot() -> str | None:
    url = lancer(["git", "remote", "get-url", "origin"]) or ""
    # github.com en HTTPS ou SSH, ou relais local d'une session (…/git/<propriétaire>/<dépôt>)
    m = re.search(r"(?:github\.com[:/]|/git/)([^/\s]+/[^/\s]+?)(?:\.git)?/?\s*$", url)
    return m.group(1) if m else None


def pris_par_les_pr(famille: str, nom: str, lire=lancer) -> dict[int, set[int]] | None:
    """Numéro de PR -> numéros que ses changements ajoutent dans docs/origines/<FAMILLE>.md."""
    d = depot()
    if d is None:
        return None
    numeros_pr, page = [], 1
    while True:
        sortie = lire(["gh", "api", f"repos/{d}/pulls?state=open&base=main&per_page=100&page={page}",
                       "--jq", "[.[].number]"])
        if sortie is None:
            return None
        lot = json.loads(sortie)
        numeros_pr += lot
        if len(lot) < 100:
            break
        page += 1
    out = {}
    for n in numeros_pr:
        page, ajoutes = 1, set()
        while True:
            s = lire(["gh", "api", f"repos/{d}/pulls/{n}/files?per_page=100&page={page}"])
            if s is None:
                return None
            lot = json.loads(s)
            for f in lot:
                if f.get("filename") == nom:
                    ajoutes |= numeros(f.get("patch") or "", famille, ajouts_seulement=True)
                    if f.get("patch") is None and f.get("status") != "removed":
                        print(f"  PR {n} : diff de {nom} trop gros pour GitHub, numéros non relus",
                              file=sys.stderr)
            if len(lot) < 100:
                break
            page += 1
        if ajoutes:
            out[n] = ajoutes
    return out


def principal(argv: list[str], lire=lancer) -> int:
    if len(argv) != 1 or not re.fullmatch(r"[A-Z][A-Z0-9]{0,5}", argv[0]):
        print(__doc__, file=sys.stderr)
        return 64
    famille = argv[0]
    nom = f"docs/origines/{famille}.md"
    chemin = RACINE / nom
    local = numeros(chemin.read_text(encoding="utf-8"), famille) if chemin.exists() else set()
    sur_main = numeros(lire(["git", "show", f"origin/main:{nom}"]) or "", famille)
    if not local and not sur_main:
        print(f"Famille {famille} inconnue : {nom} n'existe ni ici ni sur origin/main.", file=sys.stderr)
        return 1
    prs = pris_par_les_pr(famille, nom, lire)
    tous = set(local) | sur_main | set().union(*(prs or {}).values())
    print(f"{famille}-{max(tous) + 1}")
    print(f"  main : jusqu'à {famille}-{max(sur_main) if sur_main else 0} ; "
          f"copie de travail : jusqu'à {famille}-{max(local) if local else 0}", file=sys.stderr)
    if prs is None:
        print("  PR ouvertes non lues (gh ne répond pas) : vérifier à la main avant de prendre ce numéro.",
              file=sys.stderr)
        return 2
    for n, pris in sorted(prs.items()):
        print(f"  PR {n} : " + ", ".join(f"{famille}-{x}" for x in sorted(pris)), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
