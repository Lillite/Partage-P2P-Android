#!/usr/bin/env python3
"""Résume le rapport de couverture Kover (format XML JaCoCo) par module, en Markdown."""
import sys
import xml.etree.ElementTree as ET

MODULES = [
    ("fr/lillite/partage/core", "core (modèle, liens, journal)"),
    ("fr/lillite/partage/search", "search (recherche)"),
    ("fr/lillite/partage/bittorrent", "net-bittorrent"),
    ("fr/lillite/partage/ed2k", "net-ed2k (eMule)"),
    ("org/dkf/jed2k", "jed2k (moteur eD2k/Kad)"),
]


def lignes(element) -> tuple[int, int]:
    for c in element.findall("counter"):
        if c.get("type") == "LINE":
            return int(c.get("covered", 0)), int(c.get("missed", 0))
    return 0, 0


def pct(cov: int, miss: int) -> str:
    total = cov + miss
    return f"{100 * cov / total:.1f} %" if total else "–"


def main() -> None:
    root = ET.parse(sys.argv[1]).getroot()
    totaux = {nom: [0, 0] for _, nom in MODULES}
    for paquet in root.iter("package"):
        nom_paquet = paquet.get("name", "")
        for prefixe, nom in MODULES:
            if nom_paquet == prefixe or nom_paquet.startswith(prefixe + "/"):
                cov, miss = lignes(paquet)
                totaux[nom][0] += cov
                totaux[nom][1] += miss
                break
    print("## Couverture des tests (lignes exécutées par les tests)\n")
    print("| Module | Couverture | Lignes testées |")
    print("|---|---:|---:|")
    for _, nom in MODULES:
        cov, miss = totaux[nom]
        print(f"| {nom} | {pct(cov, miss)} | {cov} / {cov + miss} |")
    cov, miss = lignes(root)
    print(f"| **Total** | **{pct(cov, miss)}** | {cov} / {cov + miss} |")
    print("\nRapport détaillé (fichier par fichier) : artefact « couverture », ouvrir html/index.html.")


if __name__ == "__main__":
    main()
