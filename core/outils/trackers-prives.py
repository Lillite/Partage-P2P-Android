#!/usr/bin/env python3
"""Liste des trackers privés connus, pour core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt.

Sources (lues, jamais exécutées) :
  - définitions Cardigann de Prowlarr (github.com/Prowlarr/Indexers, definitions/v*/*.yml),
    celles marquées « type: private » : leurs adresses (links, legacylinks) ;
  - indexeurs écrits en C# de Prowlarr (github.com/Prowlarr/Prowlarr,
    src/NzbDrone.Core/Indexers/Definitions) marqués IndexerPrivacy.Private : leurs IndexerUrls ;
  - EXTRA ci-dessous : domaines d'annonce différents du site, vérifiés à la main.

Usage : trackers-prives.py <dossier definitions Prowlarr/Indexers> <dossier Definitions C#> <sortie>
Sans dépendance (pas de PyYAML) : les champs utiles se lisent ligne par ligne.
"""
import os
import re
import sys
from urllib.parse import urlsplit

# Domaine d'annonce distinct du domaine du site (à compléter seulement avec une source sûre).
EXTRA = {
    "flacsfor.me",        # Redacted
    "home.opsfet.ch",     # Orpheus
    "please.passthe.tea", # PassThePopcorn
    "landof.tv",          # BroadcasTheNet
    "tleechreload.org",   # TorrentLeech
}


def host(url):
    h = (urlsplit(url.strip()).hostname or "").lower().strip(".")
    return h[4:] if h.startswith("www.") else h


def from_yaml(path, out):
    with open(path, encoding="utf-8", errors="replace") as f:
        lines = f.read().splitlines()
    if not any(re.fullmatch(r"type:\s*private\s*", l) for l in lines):
        return
    in_links = False
    for l in lines:
        if re.match(r"^(links|legacylinks):\s*$", l):
            in_links = True
            continue
        if in_links:
            m = re.match(r"^\s+-\s*['\"]?(https?://[^'\"\s]+)", l)
            if m:
                h = host(m.group(1))
                if h:
                    out.add(h)
            elif l.strip() and not l.startswith(" "):
                in_links = False


def from_csharp(path, out):
    with open(path, encoding="utf-8", errors="replace") as f:
        src = f.read()
    if "IndexerPrivacy.Private" not in src:
        return
    m = re.search(r"IndexerUrls\s*=>\s*new\[\]\s*\{(.*?)\}", src, re.S) or re.search(r"IndexerUrls\s*=>\s*new\s+string\[\]\s*\{(.*?)\}", src, re.S)
    if not m:
        return
    for u in re.findall(r'"(https?://[^"]+)"', m.group(1)):
        h = host(u)
        if h:
            out.add(h)


def main():
    yaml_dir, cs_dir, dest = sys.argv[1:4]
    found = set(EXTRA)
    for root, _, files in os.walk(yaml_dir):
        for n in files:
            if n.endswith((".yml", ".yaml")):
                from_yaml(os.path.join(root, n), found)
    for root, _, files in os.walk(cs_dir):
        for n in files:
            if n.endswith(".cs"):
                from_csharp(os.path.join(root, n), found)
    # Garde-fou : jamais d'adresse locale ni de nom sans point.
    found = sorted(h for h in found if "." in h and not h.endswith((".local", ".lan")) and not re.fullmatch(r"[\d.]+", h))
    # Rien n'est jamais retiré : un domaine que Prowlarr ne liste plus reste reconnu comme privé
    # (tracker fermé, renommé ou retiré de Prowlarr : le traiter comme public ajouterait des
    # trackers publics et nos fonctions maison à un torrent privé). Il est gardé dans une section
    # à part, marquée, pour qu'on le voie.
    kept = sorted(set(previous(dest)) - set(found))
    with open(dest, "w", encoding="utf-8") as f:
        f.write("# Trackers privés connus (domaines des sites et de leurs annonces), un par ligne.\n")
        f.write("# Généré par core/outils/trackers-prives.py depuis Prowlarr (Indexers + Prowlarr) ; ne pas modifier à la main.\n")
        f.write("# Un tracker dont l'hôte est l'un de ces domaines, ou un de leurs sous-domaines, est traité comme privé.\n")
        for h in found:
            f.write(h + "\n")
        if kept:
            f.write(KEPT_HEADER + "\n")
            for h in kept:
                f.write(h + "\n")
    print(f"{len(found)} domaines écrits dans {dest}, plus {len(kept)} gardés (plus listés par Prowlarr)")


KEPT_HEADER = "# Plus listés par Prowlarr, gardés (jamais retirés : un torrent privé doit rester reconnu)."


def previous(dest):
    """Domaines déjà présents dans la liste (les deux sections), dans l'ordre."""
    if not os.path.exists(dest):
        return []
    with open(dest, encoding="utf-8") as f:
        return [l.strip().lower() for l in f if l.strip() and not l.startswith("#")]


if __name__ == "__main__":
    main()
