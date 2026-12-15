#!/usr/bin/env python3
"""Contrôle un profil de démarrage (Baseline Profile) avant de l'intégrer à l'APK (cahier PF-B12).

Le profil vient de la branche donnees-profil, écrite par performances.yml sur main. Chaque ligne
doit être une règle du format d'Android (drapeaux HSP puis une classe ou une méthode) : un fichier
abîmé ou vide n'entre jamais dans l'APK, la compilation garde alors l'APK sans profil.
Usage : profil-valide.py <fichier> [<minimum de règles>]  → code 0 si valide.
"""
import re
import sys

REGLE = re.compile(r"^[HSP]*L[^;\s]+;(->[^\s]+)?$")


def valide(texte: str, minimum: int) -> tuple:
    lignes = [l.strip() for l in texte.splitlines() if l.strip() and not l.startswith("#")]
    mauvaises = [l for l in lignes if not REGLE.match(l)]
    if mauvaises:
        return False, f"{len(mauvaises)} lignes illisibles (ex. {mauvaises[0][:80]})"
    if len(lignes) < minimum:
        return False, f"seulement {len(lignes)} règles (minimum {minimum})"
    return True, f"{len(lignes)} règles"


def main() -> int:
    minimum = int(sys.argv[2]) if len(sys.argv) > 2 else 100
    try:
        texte = open(sys.argv[1], encoding="utf-8").read()
    except OSError as e:
        print(f"Profil illisible : {e}")
        return 1
    ok, raison = valide(texte, minimum)
    print(("Profil valide : " if ok else "Profil refusé : ") + raison)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
