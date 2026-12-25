#!/usr/bin/env python3
"""Les « versions minimales forcées » de docs/PROJETS.md suivent le build (build.gradle.kts racine).

build.gradle.kts force des versions minimales à deux endroits : les contraintes du classpath de
buildscript (`classpath("groupe:nom:version")` dans `constraints { }`) et la table
`versionsMinimales` des configurations des modules. Ce contrôle refuse :
- une bibliothèque forcée par le build et absente du tableau ;
- une ligne du tableau qui ne correspond plus à rien dans le build ;
- une version du tableau différente de celle du build (contrainte du classpath, ou à défaut table
  versionsMinimales) ; par exemple jose4j 0.9.6 dans la doc alors que le build force 0.9.7 ;
- une bibliothèque forcée à deux versions différentes par les deux endroits du build ;
- un build.gradle.kts où l'un des deux endroits est introuvable ou vide (rien ne passe en silence).
Les commentaires `// …` du script sont ignorés.

Dans le tableau, la colonne Coordonnées peut abréger un même groupe :
« org.bouncycastle:bcprov-jdk18on, bcpkix-jdk18on » = deux modules du groupe org.bouncycastle.

  verifier-versions-forcees.py [RACINE]     code 0 = à jour, 1 = écart (détaillé)
"""
from __future__ import annotations

import pathlib
import re
import sys

CONTRAINTE = re.compile(r'classpath\("([\w.\-]+):([\w.\-]+):([\w.\-]+)"\)')
ENTREE = re.compile(r'"([\w.\-]+):([\w.\-]+)"\s+to\s+"([\w.\-]+)"')
COMMENTAIRE = re.compile(r"(^|\s)//.*$", re.M)
TITRE = "### Versions minimales forcées"


class BuildIllisible(Exception):
    pass


def bloc_apres(texte: str, debut: int, ouvrant: str, fermant: str) -> str:
    """Contenu entre le premier `ouvrant` à partir de `debut` et son `fermant` correspondant."""
    i = texte.index(ouvrant, debut)
    profondeur = 0
    for j in range(i, len(texte)):
        if texte[j] == ouvrant:
            profondeur += 1
        elif texte[j] == fermant:
            profondeur -= 1
            if profondeur == 0:
                return texte[i + 1:j]
    raise BuildIllisible(f"« {ouvrant} » sans « {fermant} » correspondant")


def sources_du_build(script: str) -> tuple[dict[str, str], dict[str, str]]:
    """(contraintes du classpath de buildscript, table versionsMinimales), commentaires retirés."""
    script = COMMENTAIRE.sub(r"\1", script)
    m = re.search(r"^buildscript\s*\{", script, re.M)
    if not m:
        raise BuildIllisible("bloc buildscript introuvable dans build.gradle.kts")
    buildscript = bloc_apres(script, m.start(), "{", "}")
    c = re.search(r"\bconstraints\s*\{", buildscript)
    if not c:
        raise BuildIllisible("bloc constraints introuvable dans le buildscript de build.gradle.kts")
    contraintes = {f"{g}:{n}": v for g, n, v in CONTRAINTE.findall(bloc_apres(buildscript, c.start(), "{", "}"))}
    t = re.search(r"\bval versionsMinimales\s*=\s*mapOf\s*\(", script)
    if not t:
        raise BuildIllisible("table versionsMinimales introuvable dans build.gradle.kts")
    table = {f"{g}:{n}": v for g, n, v in ENTREE.findall(bloc_apres(script, t.end() - 1, "(", ")"))}
    if not contraintes or not table:
        raise BuildIllisible("contraintes du classpath ou table versionsMinimales vides : rien à comparer")
    return contraintes, table


def base(version: str) -> str:
    """33.8.0-jre -> 33.8.0 : la table compare des numéros, la contrainte écrit la version publiée."""
    return re.sub(r"-[A-Za-z][\w.]*$", "", version)


def versions_du_build(script: str) -> dict[str, str]:
    """module -> version forcée ; la contrainte du classpath (version exacte écrite) l'emporte."""
    contraintes, table = sources_du_build(script)
    return {**table, **contraintes}


def desaccords_du_build(script: str) -> list[str]:
    contraintes, table = sources_du_build(script)
    return [f"{m} : {contraintes[m]} dans les contraintes du classpath, {table[m]} dans versionsMinimales "
            "(build.gradle.kts doit forcer la même version aux deux endroits)"
            for m in sorted(set(contraintes) & set(table)) if base(contraintes[m]) != base(table[m])]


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
    try:
        build = versions_du_build(script)
        erreurs = desaccords_du_build(script)
    except (BuildIllisible, ValueError) as e:
        return [f"build.gradle.kts illisible pour ce contrôle : {e}"]
    lignes = lignes_de_la_doc(doc)
    if not lignes:
        return [f"docs/PROJETS.md : section « {TITRE[4:]} » introuvable ou vide"]
    vus: set[str] = set()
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
    script = (racine / "build.gradle.kts").read_text(encoding="utf-8")
    erreurs = ecarts(script, (racine / "docs/PROJETS.md").read_text(encoding="utf-8"))
    for e in erreurs:
        print(f"::error file=docs/PROJETS.md::{e}")
    if erreurs:
        return 1
    print(f"Versions minimales forcées à jour : {len(versions_du_build(script))} bibliothèques.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
