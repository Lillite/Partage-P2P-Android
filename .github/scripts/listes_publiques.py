#!/usr/bin/env python3
"""RS-100, RS-108 : vérifie chaque semaine que les listes du catalogue répondent encore.

Lit core/src/main/resources/fr/lillite/partage/core/index/listes-publiques.json. Une liste lue
en direct ou un fichier .torrent doit répondre (HEAD, puis GET d'un seul octet si le serveur
refuse HEAD) avec un code inférieur à 400. Un magnet doit porter une empreinte, et sa page
d'origine, s'il en a une, doit répondre aussi. Avec --hors-ligne (sur une PR), seule la forme est lue. Écrit le rapport en Markdown sur la sortie et,
avec --problemes FICHIER, la liste des adresses mortes (vide si tout répond) : le robot ouvre
alors un ticket. Code de sortie 0 dans tous les cas : une adresse morte n'est pas une panne du
robot, le ticket la dit.
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

ICI = os.path.dirname(os.path.abspath(__file__))
CATALOGUE = os.path.join(ICI, "..", "..", "core", "src", "main", "resources", "fr", "lillite", "partage", "core", "index", "listes-publiques.json")
MAGNET = re.compile(r"xt=urn:btih:([0-9A-Fa-f]{40}|[A-Za-z2-7]{32})(&|$)")
AGENT = "PartageP2P-listes/1.0"


def repond(url, delai=30, essais=3, pause=10):
    """(vrai si l'adresse répond, détail lisible), après [essais] essais espacés si la réponse est passagère."""
    for n in range(essais):
        ok, detail, passager = repond_une_fois(url, delai)
        if ok or not passager or n == essais - 1:
            return ok, detail
        time.sleep(pause * (n + 1))
    return False, "aucune réponse"


def repond_une_fois(url, delai):
    """(répond, détail, passager) : un 429, un 5xx ou une coupure sont passagers, un 404 non."""
    for methode, entetes in (("HEAD", {}), ("GET", {"Range": "bytes=0-0"})):
        req = urllib.request.Request(url, method=methode, headers={"User-Agent": AGENT, **entetes})
        try:
            with urllib.request.urlopen(req, timeout=delai) as r:
                return True, f"{methode} {r.status}", False
        except urllib.error.HTTPError as e:
            if methode == "HEAD" and e.code in (403, 405, 501):
                continue
            return False, f"{methode} {e.code}", e.code == 429 or e.code >= 500
        except (urllib.error.URLError, OSError) as e:
            return False, f"{methode} injoignable ({getattr(e, 'reason', e)})", True
    return False, "aucune réponse", True


def verifier(catalogue, sonde=repond):
    """Lignes du rapport et liste des problèmes."""
    lignes, problemes = [], []
    for e in catalogue.get("lists", []):
        nom, url, facon = e.get("name", e.get("id", "?")), e.get("url", ""), e.get("get", "")
        if facon == "magnet":
            # un magnet ne s'essaie pas sans client BitTorrent : sa forme, puis sa page d'origine
            ok, detail = (True, "empreinte présente") if MAGNET.search(url) else (False, "magnet sans empreinte")
        elif facon in ("http", "torrent"):
            ok, detail = sonde(url)
        else:
            ok, detail = False, f"façon de télécharger inconnue « {facon} »"
        if ok and e.get("page"):
            ok, page = sonde(e["page"])
            detail += " ; page : " + page
        lignes.append(f"| {nom} | {e.get('section', '?')} | {'oui' if ok else 'NON'} | {detail} |")
        if not ok:
            problemes.append(f"- {nom} ({e.get('id')}) : {detail} — {e.get('page') or url}")
    return lignes, problemes


ARCHIVE = "https://archive.org/services/search/v1/scrape?fields=identifier,title,btih,item_size&count=100&q=collection%3Afeature_films"
BTIH = re.compile(r"^[0-9A-Fa-f]{40}$")


def lire(url, delai=60):
    req = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=delai) as r:
        return r.read().decode("utf-8")


ARCHIVE_DEPUIS = ARCHIVE + "%20AND%20addeddate%3A%5B2020-01-01%20TO%20*%5D"


def sonde_archive(lecteur=lire):
    """RS-101 : (vrai si l'API de moisson d'Internet Archive donne encore l'empreinte btih, et accepte la requête des nouveautés, détail)."""
    try:
        reponse = json.loads(lecteur(ARCHIVE))
        depuis = json.loads(lecteur(ARCHIVE_DEPUIS))
    except (urllib.error.URLError, OSError, ValueError) as e:
        return False, f"injoignable ou illisible ({getattr(e, 'reason', e)})"
    if depuis.get("error") or "items" not in depuis:
        return False, f"requête des nouveautés (addeddate) refusée : {depuis.get('error', 'sans items')}"
    elements = reponse.get("items") or []
    avec = sum(1 for i in elements if BTIH.match(str(i.get("btih", ""))))
    if not elements:
        return False, "aucun élément"
    if avec == 0:
        return False, f"{len(elements)} éléments, aucun champ btih : la moisson RS-101 ne trouve plus rien"
    return True, f"{avec} éléments sur {len(elements)} avec btih, suite {'oui' if reponse.get('cursor') else 'non'}"


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("--catalogue", default=CATALOGUE)
    p.add_argument("--problemes")
    p.add_argument("--hors-ligne", action="store_true", help="forme du catalogue seulement, aucune adresse essayée")
    a = p.parse_args(argv)
    with open(a.catalogue, encoding="utf-8") as f:
        catalogue = json.load(f)
    lignes, problemes = verifier(catalogue, (lambda u: (True, "non essayée")) if a.hors_ligne else repond)
    if not a.hors_ligne:
        ok, detail = sonde_archive()
        lignes.append(f"| Internet Archive (moisson RS-101) | public | {'oui' if ok else 'NON'} | {detail} |")
        if not ok:
            problemes.append(f"- Internet Archive (moisson RS-101) : {detail} — {ARCHIVE}")
    if a.hors_ligne and problemes:
        print("\n".join(problemes), file=sys.stderr)
        return 1
    print("| Liste | Section | Répond | Détail |\n|---|---|---|---|")
    print("\n".join(lignes))
    if a.problemes:
        with open(a.problemes, "w", encoding="utf-8") as f:
            f.write("\n".join(problemes) + ("\n" if problemes else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
