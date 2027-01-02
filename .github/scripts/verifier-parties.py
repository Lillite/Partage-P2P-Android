#!/usr/bin/env python3
"""Tests en parties : aucune classe de test perdue, aucune lancée deux fois.

Lit les listes build/parties/<tâche>.txt de chaque part (téléchargées dans un dossier par part)
et, pour chaque module, vérifie que :
  - toutes les parts 1..n sont là, avec le même n ;
  - toutes les parts ont vu les mêmes classes (« = ») ;
  - chaque classe vue est gardée (« + ») par exactement une part.
  verifier-parties.py <dossier> --attendus :net-ed2k=3,:net-bittorrent=2
  (code 1 au moindre écart, 2 si l'appel est faux)
"""
import collections
import pathlib
import re
import sys

ENTETE = re.compile(r"^# partie (:[\w:-]+):(\d+)/(\d+)$")


def lire(racine):
    parts = collections.defaultdict(dict)  # (module, tâche) -> {i: (n, vues, gardées)}
    for f in sorted(pathlib.Path(racine).rglob("parties/*.txt")):
        lignes = f.read_text(encoding="utf-8").splitlines()
        m = ENTETE.match(lignes[0]) if lignes else None
        if not m:
            raise ValueError(f"{f} : en-tête illisible")
        module, i, n = m.group(1), int(m.group(2)), int(m.group(3))
        vues = {x[2:] for x in lignes[1:] if x.startswith("= ")}
        gardees = {x[2:] for x in lignes[1:] if x.startswith("+ ")}
        cle = (module, f.stem)
        if i in parts[cle]:
            raise ValueError(f"{module} {f.stem} : part {i} trouvée deux fois")
        parts[cle][i] = (n, vues, gardees)
    return parts


def verifier(parts, attendus):
    erreurs = []
    vus = {module for module, _ in parts}
    for module, n in sorted(attendus.items()):
        if module not in vus:
            erreurs.append(f"{module} : aucune part trouvée ({n} attendues) : ses tests n'ont pas tourné")
    for module in sorted(vus - set(attendus)):
        erreurs.append(f"{module} : coupé en parties sans être attendu")
    for (module, tache), p in sorted(parts.items()):
        ns = {n for n, _, _ in p.values()}
        if len(ns) != 1:
            erreurs.append(f"{module} {tache} : nombre de parts différent selon les parts {sorted(ns)}")
            continue
        n = ns.pop()
        if module in attendus and n != attendus[module]:
            erreurs.append(f"{module} {tache} : {n} parts au lieu de {attendus[module]}")
        manquantes = sorted(set(range(1, n + 1)) - set(p))
        if manquantes:
            erreurs.append(f"{module} {tache} : parts manquantes {manquantes} sur {n}")
            continue
        vues = [v for _, v, _ in p.values()]
        if any(v != vues[0] for v in vues):
            erreurs.append(f"{module} {tache} : les parts n'ont pas vu les mêmes classes")
        compte = collections.Counter(c for _, _, g in p.values() for c in g)
        for c in sorted(vues[0]):
            if compte[c] != 1:
                erreurs.append(f"{module} {tache} : {c} lancée par {compte[c]} part(s) au lieu d'une")
        for c in sorted(set(compte) - vues[0]):
            erreurs.append(f"{module} {tache} : {c} gardée sans avoir été vue")
        if not any(e.startswith(f"{module} ") for e in erreurs):
            print(f"{module} {tache} : {len(vues[0])} classes, {n} parts, chacune lancée une fois")
    return erreurs


def principal(argv):
    if len(argv) != 3 or argv[1] != "--attendus":
        print(__doc__)
        return 2
    try:
        attendus = {m: int(n) for m, n in (x.split("=") for x in argv[2].split(","))}
    except ValueError:
        print(__doc__)
        return 2
    try:
        parts = lire(argv[0])
    except ValueError as e:
        print(f"::error::{e}")
        return 1
    erreurs = verifier(parts, attendus)
    for e in erreurs:
        print(f"::error::{e}")
    return 1 if erreurs else 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
