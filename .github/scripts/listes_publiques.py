#!/usr/bin/env python3
"""RS-100, RS-108 : vérifie chaque semaine que les listes du catalogue répondent encore.

Lit core/src/main/resources/fr/lillite/partage/core/index/listes-publiques.json. Une liste lue
en direct ou un fichier .torrent doit répondre (HEAD, puis GET d'un seul octet si le serveur
refuse HEAD) avec un code inférieur à 400. Un magnet doit porter une empreinte, et sa page
d'origine, s'il en a une, doit répondre aussi. Écrit le rapport en Markdown sur la sortie et,
avec --problemes FICHIER, la liste des adresses mortes (vide si tout répond) : le robot ouvre
alors un ticket. Code de sortie 0 dans tous les cas : une adresse morte n'est pas une panne du
robot, le ticket la dit.
"""
import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request

ICI = os.path.dirname(os.path.abspath(__file__))
CATALOGUE = os.path.join(ICI, "..", "..", "core", "src", "main", "resources", "fr", "lillite", "partage", "core", "index", "listes-publiques.json")
MAGNET = re.compile(r"xt=urn:btih:([0-9A-Fa-f]{40}|[A-Za-z2-7]{32})(&|$)")
AGENT = "PartageP2P-listes/1.0"


def repond(url, delai=30):
    """(vrai si l'adresse répond, détail lisible)."""
    for methode, entetes in (("HEAD", {}), ("GET", {"Range": "bytes=0-0"})):
        req = urllib.request.Request(url, method=methode, headers={"User-Agent": AGENT, **entetes})
        try:
            with urllib.request.urlopen(req, timeout=delai) as r:
                return True, f"{methode} {r.status}"
        except urllib.error.HTTPError as e:
            if methode == "HEAD" and e.code in (403, 405, 501):
                continue
            return False, f"{methode} {e.code}"
        except (urllib.error.URLError, OSError) as e:
            return False, f"{methode} injoignable ({getattr(e, 'reason', e)})"
    return False, "aucune réponse"


def verifier(catalogue, sonde=repond):
    """Lignes du rapport et liste des problèmes."""
    lignes, problemes = [], []
    for e in catalogue.get("lists", []):
        nom, url, facon = e.get("name", e.get("id", "?")), e.get("url", ""), e.get("get", "")
        if facon == "magnet":
            ok, detail = (True, "empreinte présente") if MAGNET.search(url) else (False, "magnet sans empreinte")
            if ok and e.get("page"):
                ok, detail = sonde(e["page"])
                detail = "page : " + detail
        elif facon in ("http", "torrent"):
            ok, detail = sonde(url)
        else:
            ok, detail = False, f"façon de télécharger inconnue « {facon} »"
        lignes.append(f"| {nom} | {e.get('section', '?')} | {'oui' if ok else 'NON'} | {detail} |")
        if not ok:
            problemes.append(f"- {nom} ({e.get('id')}) : {detail} — {e.get('page') or url}")
    return lignes, problemes


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("--catalogue", default=CATALOGUE)
    p.add_argument("--problemes")
    a = p.parse_args(argv)
    with open(a.catalogue, encoding="utf-8") as f:
        catalogue = json.load(f)
    lignes, problemes = verifier(catalogue)
    print("| Liste | Section | Répond | Détail |\n|---|---|---|---|")
    print("\n".join(lignes))
    if a.problemes:
        with open(a.problemes, "w", encoding="utf-8") as f:
            f.write("\n".join(problemes) + ("\n" if problemes else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
