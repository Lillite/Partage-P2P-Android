#!/usr/bin/env python3
"""Noms des APK de l'appli publiés dans une release (cahier PF-A15).

Usage : noms-release.py <étiquette> <dossier APK débogage> <dossier APK optimisés> <dossier dist>

- La version optimisée (R8) prend les noms habituels, PartageP2P-<étiquette>-<abi>.apk : ce sont
  ceux que la mise à jour intégrée télécharge (Updater.chooseApk).
- L'APK de débogage reste publié à côté, PartageP2P-<étiquette>-<abi>-debug.apk.
- Sans version optimisée (R8 en échec sur ce passage), l'APK de débogage garde les noms
  habituels, comme avant la bascule, et un avertissement le dit : la release part quand même.
"""
import glob
import os
import re
import shutil
import sys


def suffixe(nom: str, genre: str) -> str:
    """« app-arm64-v8a-release.apk » → « arm64-v8a » ; « app-release.apk » → ''."""
    base = re.sub(r"\.apk$", "", os.path.basename(nom))
    base = re.sub(r"^app-?", "", base)
    return re.sub(rf"-?{genre}$", "", base)


def noms(tag: str, debug: list, optimises: list) -> dict:
    """Fichier source → nom publié."""
    out = {}
    if optimises:
        for f in optimises:
            s = suffixe(f, "release")
            out[f] = f"PartageP2P-{tag}{'-' + s if s else ''}.apk"
        for f in debug:
            s = suffixe(f, "debug")
            out[f] = f"PartageP2P-{tag}{'-' + s if s else ''}-debug.apk"
    else:
        for f in debug:
            s = suffixe(f, "debug")
            out[f] = f"PartageP2P-{tag}{'-' + s if s else ''}.apk"
    return out


def main() -> int:
    tag, debug_dir, release_dir, dist = sys.argv[1:5]
    debug = sorted(glob.glob(os.path.join(debug_dir, "*.apk")))
    optimises = sorted(glob.glob(os.path.join(release_dir, "*.apk")))
    if not debug:
        print("::error::Aucun APK de débogage à publier.", file=sys.stderr)
        return 1
    if not optimises:
        print("::warning::Pas de version optimisée sur ce passage : l'APK de débogage est publié sous les noms habituels.", file=sys.stderr)
    os.makedirs(dist, exist_ok=True)
    for src, nom in noms(tag, debug, optimises).items():
        shutil.copyfile(src, os.path.join(dist, nom))
        print(f"{os.path.basename(src)} → {nom}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
