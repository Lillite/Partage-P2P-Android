#!/usr/bin/env python3
"""RS-151 à RS-156, RS-160 : relève de vraies pages des sites publics à lire, une fois, pour écrire
les lecteurs de l'appli contre elles et les garder en pages de test.

Une demande à la fois, trois secondes entre deux, deux pages de détail au plus par page de recherche,
aucun défi anti-robots contourné (la page du défi est gardée telle quelle et marquée). Rien n'est
publié : les pages vont dans l'artefact de l'exécution, avec un index.tsv (site, adresse, code,
adresse finale, octets, défi).
"""
import argparse
import hashlib
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

AGENT = "Mozilla/5.0 (Android 17; Mobile) PartageP2P-releve/1.0"
PAUSE = 3.0
DELAI = 20
MAX_OCTETS = 2_000_000
MAX_DETAILS = 2
DEFI = re.compile(r"(cf-chl-|challenge-platform|just a moment\.\.\.|ddos-guard|checking your browser)", re.I)
LIEN = re.compile(r"""href=["']([^"'#]+)["']""", re.I)


def lire(url):
    """(code, octets, adresse finale) ; code 0 quand rien n'a répondu."""
    req = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "text/html,application/json,*/*"})
    try:
        with urllib.request.urlopen(req, timeout=DELAI) as r:
            return r.status, r.read(MAX_OCTETS), r.geturl()
    except urllib.error.HTTPError as e:
        return e.code, (e.read(MAX_OCTETS) if e.fp else b""), url
    except Exception:  # coupure, délai, certificat
        return 0, b"", url


def lignes(texte):
    """Les lignes (site, adresse, motif) du fichier de la liste, sans commentaires."""
    out = []
    for ligne in texte.splitlines():
        if not ligne.strip() or ligne.lstrip().startswith("#"):
            continue
        parts = ligne.split("\t")
        if len(parts) < 2 or not re.fullmatch(r"[a-z0-9-]{1,40}", parts[0]) or not parts[1].startswith("https://"):
            raise ValueError(f"ligne mal formée : {ligne!r}")
        out.append((parts[0], parts[1], parts[2] if len(parts) > 2 and parts[2] else None))
    return out


def details(page, base, motif, n=MAX_DETAILS):
    """Les n premières pages de détail de [page] dont l'adresse suit [motif], sur le même site."""
    if not motif:
        return []
    hote = urllib.parse.urlsplit(base).hostname
    vus = []
    for href in LIEN.findall(page):
        url = urllib.parse.urljoin(base, href)
        if urllib.parse.urlsplit(url).hostname == hote and re.search(motif, url) and url not in vus and url != base:
            vus.append(url)
        if len(vus) >= n:
            break
    return vus


def nom(site, url):
    return f"{site}-{hashlib.sha1(url.encode()).hexdigest()[:10]}.html"


def relever(liste, dossier, lire=lire, dormir=time.sleep):
    os.makedirs(dossier, exist_ok=True)
    index = []
    premiere = True
    a_faire = [(s, u, m) for s, u, m in liste]
    while a_faire:
        site, url, motif = a_faire.pop(0)
        if not premiere:
            dormir(PAUSE)
        premiere = False
        code, corps, finale = lire(url)
        texte = corps.decode("utf-8", "replace")
        defi = bool(DEFI.search(texte))
        with open(os.path.join(dossier, nom(site, url)), "wb") as f:
            f.write(corps)
        index.append((site, url, code, finale, len(corps), "défi" if defi else ""))
        if 200 <= code < 400 and not defi:
            # les détails passent avant la ligne suivante, sans rien suivre plus loin
            a_faire[0:0] = [(site, d, None) for d in details(texte, finale, motif)]
    with open(os.path.join(dossier, "index.tsv"), "w", encoding="utf-8") as f:
        f.write("site\tadresse\tcode\tfinale\toctets\tdefi\n")
        for ligne in index:
            f.write("\t".join(str(x) for x in ligne) + "\n")
    return index


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--liste", default=".github/capture/sites.tsv")
    p.add_argument("--dossier", required=True)
    p.add_argument("--verifier", action="store_true", help="vérifier la liste sans rien demander")
    a = p.parse_args()
    with open(a.liste, encoding="utf-8") as f:
        liste = lignes(f.read())
    if a.verifier:
        print(f"{len(liste)} pages, forme correcte.")
        return 0
    for site, url, code, finale, octets, defi in relever(liste, a.dossier):
        print(f"{site}\t{code}\t{octets}\t{defi}\t{url} -> {finale}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
