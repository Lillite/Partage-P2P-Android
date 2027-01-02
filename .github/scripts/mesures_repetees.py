#!/usr/bin/env python3
"""Mesures répétées (cahier MR) : une seule règle pour dire si un écart est réel.

MR-1 au moins 3 relevés ; MR-2 médiane, écart absolu médian (MAD), min, max,
relevés bruts ; MR-3 ordre ABAB ; MR-4 réel si |Δ médianes| > 2 × max(MAD)
ET au-delà du seuil de la mesure ; MR-5 instable si MAD > 15 % de la médiane.

Utilisable comme module (juger, ordre_abab) ou en ligne de commande :
  mesures_repetees.py --seuil 0.20 --avant 10 11 12 --apres 8 8.5 9 [--json f]
Code de sortie : 0 toujours (information), 2 si l'entrée est invalide.
"""
import argparse
import json
import statistics
import sys

RELEVES_MIN = 3
FACTEUR_MAD = 2.0
INSTABLE = 0.15


def resume(releves):
    if len(releves) < RELEVES_MIN:
        raise ValueError(f"{len(releves)} relevés : il en faut au moins {RELEVES_MIN} (MR-1)")
    med = statistics.median(releves)
    mad = statistics.median(abs(x - med) for x in releves)
    return {"mediane": med, "mad": mad, "min": min(releves), "max": max(releves),
            "releves": list(releves), "instable": med != 0 and mad / abs(med) > INSTABLE}


def juger(avant, apres, seuil):
    """Renvoie un dict avec 'verdict' parmi reel, bruit, instable."""
    a, b = resume(avant), resume(apres)
    ecart = b["mediane"] - a["mediane"]
    relatif = ecart / a["mediane"] if a["mediane"] else float("inf")
    if a["instable"] or b["instable"]:
        verdict = "instable"
    elif abs(ecart) > FACTEUR_MAD * max(a["mad"], b["mad"]) and abs(relatif) > seuil:
        verdict = "reel"
    else:
        verdict = "bruit"
    return {"avant": a, "apres": b, "ecart": ecart, "relatif": relatif,
            "seuil": seuil, "verdict": verdict}


def ordre_abab(n):
    """Ordre des passages : A, B, A, B… (n par côté)."""
    if n < RELEVES_MIN:
        raise ValueError(f"il faut au moins {RELEVES_MIN} passages par côté (MR-1)")
    return ["avant", "apres"] * n


def texte(j):
    mots = {"reel": "écart réel", "bruit": "dans le bruit", "instable": "mesure instable"}
    a, b = j["avant"], j["apres"]
    return (f"avant {a['mediane']:g} (écart {a['mad']:g}), après {b['mediane']:g} "
            f"(écart {b['mad']:g}) : {j['relatif']:+.1%}, {mots[j['verdict']]}")


def principal(argv):
    p = argparse.ArgumentParser()
    p.add_argument("--seuil", type=float, required=True)
    p.add_argument("--avant", type=float, nargs="+", required=True)
    p.add_argument("--apres", type=float, nargs="+", required=True)
    p.add_argument("--json")
    x = p.parse_args(argv)
    try:
        j = juger(x.avant, x.apres, x.seuil)
    except ValueError as e:
        print(f"::error::{e}")
        return 2
    print(texte(j))
    if x.json:
        with open(x.json, "w", encoding="utf-8") as f:
            json.dump(j, f, ensure_ascii=False, indent=1)
    return 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
