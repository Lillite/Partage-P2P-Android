#!/usr/bin/env python3
"""Les « versions minimales forcées » de docs/PROJETS.md suivent le build (build.gradle.kts racine).

build.gradle.kts force des versions minimales à deux endroits : les contraintes du classpath de
buildscript (`classpath("groupe:nom:version")` dans `constraints { }`) et la table
`versionsMinimales` des configurations des modules. Ce contrôle refuse :
- une bibliothèque forcée par le build et absente du tableau ;
- une ligne du tableau qui ne correspond plus à rien dans le build ;
- une version du tableau différente de celle du build (contrainte du classpath, ou à défaut table
  versionsMinimales) ; par exemple jose4j 0.9.6 dans la doc alors que le build force 0.9.7.

Dans le tableau, la colonne Coordonnées peut abréger un même groupe :
« org.bouncycastle:bcprov-jdk18on, bcpkix-jdk18on » = deux modules du groupe org.bouncycastle.

  verifier-versions-forcees.py [RACINE]     code 0 = à jour, 1 = écart (détaillé)
"""
from __future__ import annotations

import pathlib
import re
import sys

CONTRAINTE = re.compile(r'classpath\("([\w.\-]+):([\w.\-]+):([\w.\-]+)"\)')
TABLE = re.compile(r"val versionsMinimales\s*=\s*mapOf\((.*?)\n\)", re.S)
ENTREE = re.compile(r'"([\w.\-]+):([\w.\-]+)"\s+to\s+"([\w.\-]+)"')
TITRE = "### Versions minimales forcées"


def versions_du_build(script: str) -> dict[str, str]:
    """module -> version forcée ; la contrainte du classpath (version exacte écrite) l'emporte."""
    versions: dict[str, str] = {}
    m = TABLE.search(script)
    if m:
        for g, n, v in ENTREE.findall(m.group(1)):
            versions[f"{g}:{n}"] = v
    bloc = re.search(r"constraints\s*\{(.*?)\n\s*\}", script, re.S)
    if bloc:
        for g, n, v in CONTRAINTE.findall(bloc.group(1)):
            versions[f"{g}:{n}"] = v
    return versions


def lignes_de_la_doc(doc: str) -> list[tuple[str, list[str], str]]:
    """(nom affiché, modules, version) de chaque ligne du tableau des versions forcées."""
    debut = doc.find(TITRE)
    if debut < 0:
        return []
    fin = doc.find("\n#", debut + len(TITRE))
    section = doc[debut: fin if fin >= 0 else len(doc)]
    resultat = []
    for ligne in section.splitlines():
        cases = [c.strip() for c in ligne.strip().strip("|").split("|")]
        if len(cases) < 4 or cases[0] in ("Bibliothèque", "") or set(cases[0]) <= {"-"}:
            continue
        modules, groupe = [], None
        for partie in (p.strip() for p in cases[1].split(",")):
            if ":" in partie:
                groupe, nom = partie.split(":", 1)
            elif groupe:
                nom = partie
            else:
                continue
            modules.append(f"{groupe}:{nom}")
        resultat.append((cases[0], modules, cases[3]))
    return resultat


def ecarts(script: str, doc: str) -> list[str]:
    build = versions_du_build(script)
    lignes = lignes_de_la_doc(doc)
    if not lignes:
        return [f"docs/PROJETS.md : section « {TITRE[4:]} » introuvable ou vide"]
    vus: set[str] = set()
    erreurs = []
    for nom, modules, version in lignes:
        for module in modules:
            vus.add(module)
            if module not in build:
                erreurs.append(f"{nom} ({module}) est dans le tableau mais n'est plus forcé par build.gradle.kts")
            elif build[module] != version:
                erreurs.append(f"{nom} ({module}) : {version} dans docs/PROJETS.md, {build[module]} forcé par build.gradle.kts")
    for module in sorted(set(build) - vus):
        erreurs.append(f"{module} est forcé à {build[module]} par build.gradle.kts mais absent du tableau de docs/PROJETS.md")
    return erreurs


def main(argv=None) -> int:
    argv = sys.argv[1:] if argv is None else argv
    racine = pathlib.Path(argv[0] if argv else ".")
    erreurs = ecarts((racine / "build.gradle.kts").read_text(encoding="utf-8"),
                     (racine / "docs/PROJETS.md").read_text(encoding="utf-8"))
    for e in erreurs:
        print(f"::error file=docs/PROJETS.md::{e}")
    if erreurs:
        return 1
    print(f"Versions minimales forcées à jour : {len(versions_du_build((racine / 'build.gradle.kts').read_text(encoding='utf-8')))} bibliothèques.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
