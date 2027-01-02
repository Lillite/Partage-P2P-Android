#!/usr/bin/env python3
"""Des tests qui ne prouvent rien ne comptent pas comme réussis.

Lit les rapports JUnit d'un dossier et échoue si, parmi les classes qui correspondent au motif
(joker * comme Gradle), aucun test n'a tourné ou si un seul a été ignoré. Sert aux robots dont
les tests sont ignorés hors de leur banc (laboratoire « réseaux difficiles » : un test RD ignoré
veut dire que le laboratoire n'était pas là).
  verifier-tests-joues.py <dossier des rapports> <motif>
"""
import fnmatch
import pathlib
import sys
import xml.etree.ElementTree as ET


def compter(dossier, motif):
    joues = ignores = 0
    noms = []
    for f in sorted(pathlib.Path(dossier).glob("TEST-*.xml")):
        racine = ET.parse(f).getroot()
        nom = racine.get("name", "")
        if not fnmatch.fnmatchcase(nom, motif):
            continue
        t = int(racine.get("tests", 0))
        s = int(racine.get("skipped", 0))
        joues += t - s
        ignores += s
        noms.append(f"{nom} : {t - s} joués, {s} ignorés")
    return joues, ignores, noms


def principal(argv):
    if len(argv) != 2:
        print(__doc__)
        return 2
    joues, ignores, noms = compter(*argv)
    for n in noms:
        print(n)
    if joues == 0:
        print(f"::error::aucun test joué pour « {argv[1]} »")
        return 1
    if ignores:
        print(f"::error::{ignores} test(s) ignoré(s) pour « {argv[1]} » : le banc n'était pas en place")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
