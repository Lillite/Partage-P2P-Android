#!/usr/bin/env python3
"""Couverture en parties : fusionne les relevés binaires de Kover de chaque part.

Chaque part dépose ses relevés <module>/build/kover/bin-reports/<tâche>.ic dans son propre
dossier (artefact). Pour chaque chemin relatif, toutes les copies sont fusionnées par la
commande merge de kover-cli, puis écrites au même chemin dans le dépôt : koverXmlReport, lancé
ensuite sans relancer les tests, lit alors la couverture de toutes les parts, avec les réglages
Kover du projet (essai du 2 janv. 2027 : une seule part donne une méthode non couverte, la
fusion la donne couverte).
  fusion-couverture.py <dossier des artefacts> <racine du dépôt> <kover-cli.jar>
"""
import collections
import pathlib
import subprocess
import sys


def releves(dossier):
    par_chemin = collections.defaultdict(list)
    for f in sorted(pathlib.Path(dossier).rglob("*.ic")):
        parts = f.parts
        if "bin-reports" not in parts:
            continue
        i = parts.index("bin-reports")
        # artefact/<module…>/build/kover/bin-reports/x.ic -> <module…>/build/kover/bin-reports/x.ic
        rel = pathlib.Path(*parts[len(pathlib.Path(dossier).parts) + 1:i + 2])
        par_chemin[rel].append(f)
    return par_chemin


def fusionner(dossier, racine, jar, lancer=subprocess.run):
    par_chemin = releves(dossier)
    if not par_chemin:
        print("::error::aucun relevé de couverture trouvé dans les parts")
        return 1
    for rel, fichiers in sorted(par_chemin.items()):
        cible = pathlib.Path(racine, rel)
        cible.parent.mkdir(parents=True, exist_ok=True)
        r = lancer(["java", "-jar", jar, "merge", *map(str, fichiers), "--target", str(cible)])
        if r.returncode != 0 or not cible.is_file():
            print(f"::error::fusion de {rel} impossible ({len(fichiers)} relevés)")
            return 1
        print(f"{rel} : {len(fichiers)} relevé(s) fusionné(s)")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 4:
        print(__doc__)
        sys.exit(2)
    sys.exit(fusionner(*sys.argv[1:]))
