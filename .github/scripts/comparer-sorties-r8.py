#!/usr/bin/env python3
"""Compare les sorties de R8 de deux compilations du même commit (ticket #332).

Appelé par reproductibilite.yml quand les APK optimisés diffèrent. Les fichiers comparés disent à
quelle étape les deux passes se séparent :
- configuration.txt contient toutes les règles que R8 a reçues. S'il diffère, l'écart vient de
  l'entrée (règles générées par aapt2, bibliothèques, ordre des fichiers), pas de R8 ;
- seeds.txt liste ce que les règles gardent, et usage.txt ce que R8 a retiré. S'ils diffèrent avec
  la même configuration, R8 a réduit le code autrement ;
- resources.txt décrit les ressources gardées ou retirées ;
- mapping.txt donne les noms raccourcis. S'il est le seul à différer, les choix d'optimisation
  (fusion de classes, noms) changent sur une même entrée.

Pour chaque fichier, le script écrit s'il est identique, absent d'un côté, ou différent. S'il
diffère, il donne le nombre de lignes de chaque côté, les lignes présentes d'un seul côté (triées,
donc un simple changement d'ordre est reconnu comme tel) et le début du diff dans l'ordre réel.

  comparer-sorties-r8.py [--max-lignes N] DOSSIER_1 DOSSIER_2

Code de sortie : 0 (rapport écrit), 2 (arguments faux). Le script décrit, il ne décide rien : la
comparaison des APK reste seule juge.
"""
from __future__ import annotations

import argparse
import collections
import difflib
import pathlib
import sys

FICHIERS = ("configuration.txt", "seeds.txt", "usage.txt", "resources.txt", "mapping.txt")
LECTURE = {
    "configuration.txt": "les règles reçues par R8 diffèrent : l'écart vient de l'entrée, pas de R8",
    "seeds.txt": "ce que les règles gardent diffère",
    "usage.txt": "ce que R8 a retiré diffère",
    "resources.txt": "les ressources gardées ou retirées diffèrent",
    "mapping.txt": "les noms raccourcis ou les fusions de classes diffèrent",
}


def lignes(chemin: pathlib.Path) -> list[str]:
    return chemin.read_text(encoding="utf-8", errors="replace").splitlines()


def comparer(nom: str, a: pathlib.Path, b: pathlib.Path, max_lignes: int) -> tuple[str, list[str]]:
    """Rend l'état (identique, absent, ordre, différent) et les lignes du rapport."""
    if not a.exists() and not b.exists():
        return "absent", [f"{nom} : absent des deux côtés."]
    if not a.exists() or not b.exists():
        cote = "première" if not a.exists() else "seconde"
        return "absent", [f"{nom} : absent de la {cote} passe."]
    if a.read_bytes() == b.read_bytes():
        return "identique", [f"{nom} : identique."]
    la, lb = lignes(a), lignes(b)
    ca, cb = collections.Counter(la), collections.Counter(lb)
    seul_a = sorted((ca - cb).elements())
    seul_b = sorted((cb - ca).elements())
    rapport = [f"{nom} : DIFFÉRENT ({len(la)} lignes contre {len(lb)}), {LECTURE.get(nom, 'contenu différent')}."]
    if not seul_a and not seul_b:
        rapport.append("  Mêmes lignes dans un autre ordre.")
        etat = "ordre"
    else:
        etat = "différent"
        for titre, liste in (("Seulement dans la première passe", seul_a), ("Seulement dans la seconde passe", seul_b)):
            rapport.append(f"  {titre} : {len(liste)} ligne(s).")
            rapport.extend(f"    {x}" for x in liste[:max_lignes])
            if len(liste) > max_lignes:
                rapport.append(f"    … et {len(liste) - max_lignes} autre(s).")
    rapport.append("  Début du diff dans l'ordre réel :")
    montrees = 0
    for x in difflib.unified_diff(la, lb, "passe-1/" + nom, "passe-2/" + nom, n=1, lineterm=""):
        if montrees == max_lignes:
            rapport.append("    … diff coupé.")
            break
        rapport.append("    " + x)
        montrees += 1
    return etat, rapport


def principal(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--max-lignes", type=int, default=40, help="Le nombre maximal de lignes montrées par liste.")
    p.add_argument("dossier_1")
    p.add_argument("dossier_2")
    a = p.parse_args(argv)
    if a.max_lignes <= 0:
        p.error("--max-lignes doit être positif")
    d1, d2 = pathlib.Path(a.dossier_1), pathlib.Path(a.dossier_2)
    etats = {}
    for nom in FICHIERS:
        try:
            etat, rapport = comparer(nom, d1 / nom, d2 / nom, a.max_lignes)
        except OSError as e:
            etat, rapport = "illisible", [f"{nom} : illisible ({e})."]
        etats[nom] = etat
        print("\n".join(rapport), flush=True)
    # Conclusion : la première étape qui diffère.
    for nom in FICHIERS:
        if etats[nom] in ("différent", "ordre"):
            print(f"Première sortie qui diffère : {nom} ({LECTURE[nom]}).")
            break
    else:
        print("Aucune sortie de R8 ne diffère : l'écart est ailleurs dans l'APK (voir le diagnostic des dex).")
    return 0


if __name__ == "__main__":
    sys.exit(principal())
