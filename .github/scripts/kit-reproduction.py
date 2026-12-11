#!/usr/bin/env python3
"""Manifeste du kit de reproduction d'une release (cahier RP-6), lu par scripts/verifier-reproductible.sh.

Contient tout ce qui, en plus du commit, est entré dans l'APK publié : numéro de build (versionCode),
adresse du relais des rapports de bug, fichiers téléchargés au moment de la compilation (rangés à
côté du manifeste, sous fichiers/, avec leur chemin dans le dépôt), et les empreintes sha256 des APK
et des bibliothèques natives produites, ainsi que l'image de l'environnement figé.
Python standard seulement.
"""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import sys


def sha256(p: pathlib.Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--sortie", required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--build", required=True)
    p.add_argument("--relais", default="")
    p.add_argument("--fichiers", required=True, help="dossier des fichiers d'entrée, rangés selon leur chemin dans le dépôt")
    p.add_argument("--apk", nargs="*", default=[], help="dossiers contenant les APK produits")
    p.add_argument("--natif", default="", help="dossier jniLibs des bibliothèques natives")
    p.add_argument("--image", default="")
    a = p.parse_args(argv)
    if not a.build.isdigit():
        print("numéro de build invalide", file=sys.stderr)
        return 2
    racine = pathlib.Path(a.fichiers)
    m = {
        "format": 1,
        "commit": a.commit,
        "build": int(a.build),
        "relais": a.relais,
        "image": a.image.strip(),
        "date": dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat(),
        "fichiers": {str(f.relative_to(racine)): sha256(f) for f in sorted(racine.rglob("*")) if f.is_file()},
        "apk": {},
        "natif": {},
    }
    for d in a.apk:
        for f in sorted(pathlib.Path(d).glob("*.apk")):
            m["apk"][f.name] = sha256(f)
    if a.natif and pathlib.Path(a.natif).is_dir():
        n = pathlib.Path(a.natif)
        for f in sorted(n.rglob("*.so")):
            m["natif"][str(f.relative_to(n))] = sha256(f)
    pathlib.Path(a.sortie).write_text(json.dumps(m, ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
