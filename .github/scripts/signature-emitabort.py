#!/usr/bin/env python3
"""Montre où R8 a rangé emitAbort de kotlinx.coroutines et s'il a resserré ses types (#332).

Lit un ou plusieurs mapping.txt. Pour chaque occurrence de la fonction privée
emitAbort$FlowKt__LimitKt, écrit la classe qui la contient et la ligne « residualsignature »
qui la suit, s'il y en a une. Avertit (annotation GitHub) si la fonction est rangée sous une autre
classe que FlowKt__LimitKt ou si ses types ont été resserrés : la règle R8 de #332 ne s'applique
alors plus. Code de sortie toujours 0 : c'est un diagnostic.
"""
import sys

METHODE = "kotlinx.coroutines.flow.FlowKt__LimitKt.emitAbort$FlowKt__LimitKt("
METHODE_LOCALE = " emitAbort$FlowKt__LimitKt("
CLASSE = "kotlinx.coroutines.flow.FlowKt__LimitKt -> "


def analyser(lignes):
    """Rend la liste (classe, ligne de la fonction, residualsignature ou None)."""
    vus, classe = [], None
    for i, ligne in enumerate(lignes):
        if ligne and not ligne[0].isspace() and not ligne.startswith("#"):
            classe = ligne.rstrip("\n")
            continue
        if METHODE in ligne or (classe and classe.startswith(CLASSE) and METHODE_LOCALE in ligne):
            if "access$" in ligne.split("(")[0]:
                continue
            suite = lignes[i + 1] if i + 1 < len(lignes) else ""
            resid = suite.strip() if "residualsignature" in suite else None
            vus.append((classe, ligne.strip(), resid))
    return vus


def main(chemins):
    for chemin in chemins:
        print(f"== {chemin}")
        try:
            with open(chemin, encoding="utf-8") as f:
                lignes = f.readlines()
        except OSError as e:
            print(f"mapping absent ou illisible : {e}")
            continue
        vus = analyser(lignes)
        if not vus:
            print("emitAbort absente (retirée par R8, ou kotlinx.coroutines l'a renommée)")
            continue
        for classe, ligne, resid in vus:
            print(f"  classe : {classe}\n  {ligne}\n  {resid or 'pas de residualsignature (attendu)'}")
            if not (classe or "").startswith(CLASSE) or resid:
                print(f"::warning::{chemin} : emitAbort rangée sous « {classe} »"
                      f"{' avec types resserrés' if resid else ''} : la règle R8 de #332 ne s'applique plus.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
