#!/usr/bin/env python3
"""Des tests qui ne prouvent rien ne comptent pas comme réussis.

Lit les rapports JUnit d'un dossier et échoue si, parmi les classes qui correspondent au motif
(joker * comme Gradle), aucun test n'a tourné ou si un seul a été ignoré. Sert aux robots dont
les tests sont ignorés hors de leur banc (laboratoire « réseaux difficiles » : un test RD ignoré
veut dire que le laboratoire n'était pas là).
  verifier-tests-joues.py <dossier des rapports> <motif> [--sources <dossier des tests>]
Avec --sources, chaque classe *Test.kt de ce dossier doit aussi avoir son rapport : une classe
qui ne tournerait plus (renommée, filtre trop étroit) ne passe pas inaperçue.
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


def classes_sans_rapport(dossier, motif, sources):
    """Les classes *Test.kt de [sources] qui n'ont aucun rapport parmi ceux du motif."""
    vues = set()
    for f in pathlib.Path(dossier).glob("TEST-*.xml"):
        nom = ET.parse(f).getroot().get("name", "")
        if fnmatch.fnmatchcase(nom, motif):
            vues.add(nom.rsplit(".", 1)[-1])
    return sorted(f.stem for f in pathlib.Path(sources).rglob("*Test.kt") if f.stem not in vues)


def principal(argv):
    sources = None
    if "--sources" in argv:
        i = argv.index("--sources")
        if i + 1 >= len(argv):
            print(__doc__)
            return 2
        sources = argv[i + 1]
        argv = argv[:i] + argv[i + 2:]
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
    if sources:
        if not pathlib.Path(sources).is_dir():
            print(f"::error::dossier des tests introuvable : {sources}")
            return 2
        manquantes = classes_sans_rapport(argv[0], argv[1], sources)
        if manquantes:
            print(f"::error::classes de tests sans rapport : {', '.join(manquantes)}")
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(principal(sys.argv[1:]))
