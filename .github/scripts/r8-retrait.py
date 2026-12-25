#!/usr/bin/env python3
"""Classes de l'appli et des moteurs que R8 retire entièrement de la version optimisée (PF-A12).

R8 retire le code que rien n'appelle : c'est normal et sans effet. Une classe qui se met à
disparaître alors qu'elle était gardée dans main mérite un coup d'œil (fonction débranchée par
erreur, ou réflexion que R8 ne voit pas). INFORMATION SEULEMENT : avertissement, jamais bloquant.
Usage : r8-retrait.py <usage.txt> [<usage.txt de main>]  → Markdown sur la sortie standard.
"""
import os
import sys

PREFIXE = "fr.lillite.partage."
# GitHub ne garde que 10 avertissements par étape, et « Tests instables signalés » refuse un job qui
# en compte 10 (une rechute a pu être perdue). Le job « Version optimisée (R8) » en a déjà jusqu'à
# 6 d'autres étapes (2 essais ratés du NDK, 2 de CMake, 2 de verifier-release.py), plus ceux que
# GitHub ou une action ajoutent parfois : ce script n'en donne qu'un. Une classe : son annotation,
# comme avant ; plusieurs : une seule qui les cite toutes (la liste reste aussi dans le résumé).
ANNOTATIONS_SEULES = 1


def annoncer(classes: list, sortie=sys.stderr) -> None:
    if len(classes) <= ANNOTATIONS_SEULES:
        for c in classes:
            print(f"::warning::R8 retire maintenant {c.replace('%', '%25')} (gardée dans main)", file=sortie)
    elif classes:
        # %0A : retour à la ligne dans le message d'une annotation GitHub.
        print(f"::warning::R8 retire maintenant {len(classes)} classes gardées dans main :%0A"
              + "%0A".join(c.replace("%", "%25") for c in classes), file=sortie)


def classes_retirees(texte: str) -> set:
    """Lignes sans retrait ni « : » final = classes retirées en entier (format -printusage)."""
    return {l.strip() for l in texte.splitlines()
            if l and not l[0].isspace() and not l.rstrip().endswith(":") and l.startswith(PREFIXE)}


def nouvelles(texte: str, reference: str) -> list:
    return sorted(classes_retirees(texte) - classes_retirees(reference))


def main() -> int:
    texte = open(sys.argv[1], encoding="utf-8").read()
    ref = sys.argv[2] if len(sys.argv) > 2 and os.path.isfile(sys.argv[2]) else None
    retirees = classes_retirees(texte)
    print("## Code de l'appli retiré par R8\n")
    print(f"{len(retirees)} classes de l'appli et des moteurs ne sont appelées par rien et sont retirées.\n")
    if ref:
        n = nouvelles(texte, open(ref, encoding="utf-8").read())
        if n:
            print("Nouvelles par rapport à main (à vérifier : fonction débranchée ou réflexion invisible pour R8) :\n")
            for c in n[:50]:
                print(f"- `{c}`")
            annoncer(n[:50])
        else:
            print("Aucune classe nouvellement retirée par rapport à main.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
