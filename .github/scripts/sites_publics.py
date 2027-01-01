#!/usr/bin/env python3
"""RS-159, RS-162, RS-164 : sonde hebdomadaire des sites publics de recherche.

Lit la liste publique de Prowlarr (la même que l'appli), garde les sites de type « public »,
et essaie la page d'accueil de chacun trois fois au plus, à deux secondes d'écart (RS-165 : trois
demandes par site et par semaine, jamais plus). Pour chaque site : vivant ou non, temps de
réponse médian, part d'échecs, et les signes d'une fausse copie (RS-164) : la page part sur un
autre domaine, propose un programme à installer, ou n'a ni lien magnet ni lien .torrent.

Écrit sites-publics.json (ce que lit l'appli) et un rapport Markdown. Un site est « conseillé »
(allumé par défaut, RS-159) quand il est vivant, pas réservé aux adultes, sans signe de fausse
copie, avec une réponse médiane de 8 s au plus et au moins deux réponses sur trois. Avec
--hors-ligne, seul le format d'un fichier déjà écrit est vérifié (tests et PR). Avec --problemes
FICHIER, la liste des sites conseillés la semaine passée et morts cette semaine y est écrite.
Aucun défi anti-robots n'est contourné (RS-166) : une page de défi compte comme « navigateur
nécessaire », ni vivante ni morte.
"""
import argparse
import json
import re
import statistics
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

INDEX = "https://indexers.prowlarr.com/master/12"
AGENT = "Mozilla/5.0 (Android 17; Mobile) PartageP2P-sonde/1.0"
ESSAIS = 3
PAUSE = 2.0
DELAI = 20
LENT_MS = 8000
LIEN_TORRENT = re.compile(r"""(magnet:\?xt=urn:bt[im]h:|\.torrent["'?#\s]|/torrent/|/download/)""", re.I)
PROGRAMME = re.compile(r"""href=["'][^"']+\.(exe|msi|apk|dmg|scr|bat)["'?#]""", re.I)
DEFI = re.compile(r"(cf-chl-|challenge-platform|just a moment\.\.\.|ddos-guard|checking your browser)", re.I)
ADULTE = re.compile(r"\b(xxx|porn|adult|hentai|sex)\b", re.I)
VERSION = 1


def lire(url, delai=DELAI):
    """(code, texte, adresse finale, millisecondes) ; code 0 quand rien n'a répondu."""
    debut = time.monotonic()
    req = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "text/html,*/*"})
    try:
        with urllib.request.urlopen(req, timeout=delai) as r:
            corps = r.read(600_000).decode("utf-8", "replace")
            return r.status, corps, r.geturl(), int((time.monotonic() - debut) * 1000)
    except urllib.error.HTTPError as e:
        corps = e.read(200_000).decode("utf-8", "replace") if e.fp else ""
        return e.code, corps, url, int((time.monotonic() - debut) * 1000)
    except Exception:  # coupure, délai, certificat : le site n'a pas répondu
        return 0, "", url, int((time.monotonic() - debut) * 1000)


def domaine(url):
    hote = urllib.parse.urlsplit(url).hostname or ""
    parts = hote.lower().removeprefix("www.").split(".")
    return ".".join(parts[-2:]) if len(parts) >= 2 else hote


def juger(site, reponses):
    """Le verdict d'un site d'après ses réponses [(code, texte, finale, ms)]."""
    lien = site["lien"]
    bonnes = [r for r in reponses if 200 <= r[0] < 400]
    defi = any(DEFI.search(r[1] or "") for r in reponses if r[0] in (403, 503, 200))
    finales = {domaine(r[2]) for r in bonnes}
    ailleurs = sorted(d for d in finales if d and d != domaine(lien))
    textes = " ".join(r[1] for r in bonnes)
    copie = []
    if ailleurs:
        copie.append("redirection")
    if bonnes and PROGRAMME.search(textes):
        copie.append("programme")
    if bonnes and not defi and not LIEN_TORRENT.search(textes):
        copie.append("sans-liens")
    ms = int(statistics.median([r[3] for r in bonnes])) if bonnes else None
    echecs = len(reponses) - len(bonnes)
    vivant = bool(bonnes) and not defi
    conseille = (
        vivant and not site["adulte"] and not copie and ms is not None and ms <= LENT_MS and echecs * 2 < len(reponses)
    )
    return {
        "vivant": vivant,
        "navigateur": defi,
        "ms": ms,
        "echecs": echecs,
        "essais": len(reponses),
        "copie": copie,
        "ailleurs": ailleurs,
        "adulte": site["adulte"],
        "conseille": conseille,
    }


def sonder(site, lire=lire, dormir=time.sleep):
    """Trois essais au plus, deux secondes entre deux ; un défi ou un 404 arrête tout de suite."""
    reponses = []
    for n in range(ESSAIS):
        if n:
            dormir(PAUSE)
        r = lire(site["lien"])
        reponses.append(r)
        if r[0] == 404 or DEFI.search(r[1] or ""):
            break
    return juger(site, reponses)


def sites_publics(index):
    """Les sites publics de la liste de Prowlarr : id, nom, langue, premier lien, réservé aux adultes."""
    out = []
    for d in index:
        if (d.get("type") or "").lower() != "public":
            continue
        liens = d.get("links") or []
        if not liens:
            continue
        texte = " ".join([d.get("name") or "", d.get("description") or ""])
        out.append({
            "id": d.get("id") or d.get("file") or "",
            "nom": d.get("name") or "",
            "langue": d.get("language") or "",
            "lien": liens[0],
            "adulte": bool(ADULTE.search(texte)),
        })
    return [s for s in out if s["id"]]


def verifier_forme(donnees):
    """Les erreurs de forme d'un sites-publics.json (vide s'il est bon)."""
    erreurs = []
    if donnees.get("version") != VERSION:
        erreurs.append("version inconnue")
    if not isinstance(donnees.get("sites"), dict):
        return erreurs + ["« sites » manquant"]
    for i, v in donnees["sites"].items():
        for cle, genre in (("vivant", bool), ("conseille", bool), ("copie", list), ("echecs", int)):
            if not isinstance(v.get(cle), genre):
                erreurs.append(f"{i} : « {cle} » manquant ou mal formé")
        if v.get("conseille") and (not v.get("vivant") or v.get("copie") or v.get("adulte")):
            erreurs.append(f"{i} : conseillé sans être vivant et sûr")
    return erreurs


def rapport(donnees):
    s = donnees["sites"]
    vivants = sum(1 for v in s.values() if v["vivant"])
    conseilles = sorted(i for i, v in s.items() if v["conseille"])
    copies = sorted(f"{i} ({', '.join(v['copie'])})" for i, v in s.items() if v.get("copie"))
    nav = sorted(i for i, v in s.items() if v.get("navigateur"))
    lignes = [
        f"## Sites publics du {donnees['date']}",
        "",
        f"- Sites essayés : {len(s)} ; vivants : {vivants} ; conseillés : {len(conseilles)}",
        f"- Navigateur nécessaire : {len(nav)}",
        f"- Signes de fausse copie : {len(copies)}",
        "",
    ]
    if copies:
        lignes += ["**Fausses copies possibles :** " + ", ".join(copies), ""]
    return "\n".join(lignes)


def morts_depuis(avant, maintenant):
    """Les sites conseillés la semaine passée et qui ne répondent plus."""
    if not avant:
        return []
    return sorted(i for i, v in avant.get("sites", {}).items() if v.get("conseille") and not maintenant["sites"].get(i, {}).get("vivant"))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--sortie", default="sites-publics.json")
    p.add_argument("--avant", help="le fichier de la semaine passée, pour les sites morts depuis")
    p.add_argument("--problemes")
    p.add_argument("--hors-ligne", action="store_true")
    a = p.parse_args()
    if a.hors_ligne:
        with open(a.sortie, encoding="utf-8") as f:
            erreurs = verifier_forme(json.load(f))
        print("\n".join(erreurs) or "Forme correcte.")
        return 1 if erreurs else 0
    code, texte, _, _ = lire(INDEX, delai=60)
    if code != 200:
        print(f"Liste de Prowlarr illisible (code {code}).")
        return 1
    sites = sites_publics(json.loads(texte))
    donnees = {"version": VERSION, "date": time.strftime("%Y-%m-%d", time.gmtime()), "sites": {}}
    for s in sites:
        v = sonder(s)
        v["langue"] = s["langue"]
        donnees["sites"][s["id"]] = v
    with open(a.sortie, "w", encoding="utf-8") as f:
        json.dump(donnees, f, ensure_ascii=False, indent=1, sort_keys=True)
    print(rapport(donnees))
    if a.problemes:
        avant = None
        if a.avant:
            try:
                with open(a.avant, encoding="utf-8") as f:
                    avant = json.load(f)
            except (OSError, ValueError):
                avant = None
        with open(a.problemes, "w", encoding="utf-8") as f:
            f.write("".join(f"- {i}\n" for i in morts_depuis(avant, donnees)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
