#!/usr/bin/env python3
"""Outils autour de gradle/verification-metadata.xml (empreintes SHA-256 des bibliothèques de Gradle).

  empreintes.py vider FICHIER            retire toutes les bibliothèques (avant de tout refaire)
  empreintes.py autres-systemes FICHIER  ajoute aapt2 pour Windows et macOS (depuis le dépôt de Google)
  empreintes.py controler FICHIER        code 1 si une bibliothèque échappe à la vérification
  empreintes.py fausser FICHIER          change une empreinte (essai-empreintes.sh)

Voir scripts/empreintes.sh. Python standard seulement.
"""
from __future__ import annotations

import hashlib
import pathlib
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET

NS = "https://schema.gradle.org/dependency-verification"
Q = f"{{{NS}}}"
GOOGLE = "https://dl.google.com/dl/android/maven2"
AAPT2 = ("com.android.tools.build", "aapt2")
AUTRES = ("windows", "osx")


def ecrire(arbre: ET.ElementTree, fichier: pathlib.Path) -> None:
    ET.register_namespace("", NS)
    ET.register_namespace("xsi", "http://www.w3.org/2001/XMLSchema-instance")
    ET.indent(arbre, "   ")
    texte = ET.tostring(arbre.getroot(), encoding="unicode").replace(" />", "/>")
    fichier.write_text('<?xml version="1.0" encoding="UTF-8"?>\n' + texte + "\n", encoding="utf-8")


def vider(fichier: pathlib.Path) -> None:
    if not fichier.is_file():
        return
    arbre = ET.parse(fichier)
    composants = arbre.getroot().find(f"{Q}components")
    if composants is not None:
        composants.clear()
    ecrire(arbre, fichier)


def telecharger(url: str) -> bytes:
    with urllib.request.urlopen(url, timeout=120) as r:  # noqa: S310 (adresse fixe, https)
        return r.read()


def autres_systemes(fichier: pathlib.Path, lire=telecharger) -> int:
    arbre = ET.parse(fichier)
    ajouts = 0
    for c in arbre.getroot().iter(f"{Q}component"):
        if (c.get("group"), c.get("name")) != AAPT2:
            continue
        presents = {a.get("name") for a in c}
        v = c.get("version")
        for systeme in AUTRES:
            nom = f"aapt2-{v}-{systeme}.jar"
            if nom in presents:
                continue
            octets = lire(f"{GOOGLE}/{AAPT2[0].replace('.', '/')}/aapt2/{v}/{nom}")
            a = ET.SubElement(c, f"{Q}artifact", name=nom)
            ET.SubElement(a, f"{Q}sha256", value=hashlib.sha256(octets).hexdigest(), origin="dl.google.com")
            ajouts += 1
        c[:] = sorted(c, key=lambda a: a.get("name"))
    if ajouts:
        ecrire(arbre, fichier)
    return ajouts


def controler(texte: str) -> list[str]:
    racine = ET.fromstring(texte)
    erreurs = []
    conf = racine.find(f"{Q}configuration")
    if conf is None or conf.findtext(f"{Q}verify-metadata") != "true":
        erreurs.append("verify-metadata doit valoir true (les fichiers .pom et .module comptent aussi)")
    if conf is not None:
        for nom in ("trusted-artifacts", "trusted-keys", "ignored-keys"):
            if conf.find(f"{Q}{nom}") is not None:
                erreurs.append(f"<{nom}> laisserait passer des fichiers sans empreinte")
    composants = list(racine.iter(f"{Q}component"))
    if not composants:
        erreurs.append("aucune bibliothèque dans la liste")
    for c in composants:
        for a in c.findall(f"{Q}artifact"):
            s = a.find(f"{Q}sha256")
            if s is None or not re.fullmatch(r"[0-9a-f]{64}", s.get("value", "")):
                erreurs.append(f"{c.get('group')}:{c.get('name')}:{c.get('version')} : {a.get('name')} sans SHA-256")
            elif s.find(f"{Q}also-trust") is not None:
                erreurs.append(f"{a.get('name')} : deux empreintes acceptées")
    return erreurs


def fausser(texte: str, groupe: str = "org.jetbrains.kotlin", nom: str = "kotlin-stdlib") -> str:
    """Change l'empreinte des .jar d'une bibliothèque : le même effet qu'un fichier modifié sur le serveur."""
    motif = re.compile(rf'(<component group="{re.escape(groupe)}" name="{re.escape(nom)}" .*?</component>)', re.S)
    faux, n = motif.subn(
        lambda m: re.sub(r'(\.jar">\s*<sha256 value=")[0-9a-f]{64}', r"\g<1>" + "0" * 64, m.group(1)), texte)
    if not n or faux == texte:
        raise SystemExit(f"{groupe}:{nom} introuvable")
    return faux


def main() -> int:
    action, chemin = sys.argv[1], pathlib.Path(sys.argv[2])
    if action == "vider":
        vider(chemin)
    elif action == "autres-systemes":
        print(f"aapt2 pour les autres systèmes : {autres_systemes(chemin)} ajout(s)")
    elif action == "fausser":
        chemin.write_text(fausser(chemin.read_text(encoding="utf-8")), encoding="utf-8")
    elif action == "controler":
        texte = chemin.read_text(encoding="utf-8")
        erreurs = controler(texte)
        for e in erreurs:
            print(f"::error file={chemin}::{e}")
        print(f"{texte.count('<component ')} bibliothèques, {texte.count('<sha256 ')} fichiers vérifiés")
        return 1 if erreurs else 0
    else:
        print(__doc__, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
