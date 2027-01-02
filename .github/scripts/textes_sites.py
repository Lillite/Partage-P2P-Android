#!/usr/bin/env python3
"""RS-206, RS-207 : part des textes des définitions de sites qui ont leur français dans l'appli.

Lit une fois l'archive des définitions de Prowlarr (même version que l'appli), puis compte, avec
les mêmes règles que SiteTexts.kt, les noms de réglages, les choix des listes, les notes et les
descriptions qui ont leur français dans textes-sites-fr.json. Le rapport donne les parts, et la
liste des textes sans français des sites publics seulement : aucun texte propre à un site privé
n'est écrit dans un rapport public. Ne fait qu'informer : le robot ne s'arrête jamais sur ce compte.
"""
import argparse
import io
import json
import re
import sys
import tarfile
import urllib.request

ARCHIVE = "https://codeload.github.com/Prowlarr/Indexers/tar.gz/refs/heads/master"
VERSION = 12
TABLE = "search/src/main/resources/fr/lillite/partage/search/cardigann/textes-sites-fr.json"
DESCRIPTION = re.compile(
    r"^(.+?) is an? (?:([A-Za-z][A-Za-z -]*?) )?(Public|Private|Semi-Private)(?: (torrent))?(?: (site|tracker|index|indexer))?"
    r"(?: (?:for|dedicated to) ([^.]+?))?(\..*)?$",
    re.I | re.S,
)


class Textes:
    """Les mêmes règles que SiteTexts.kt (RS-203, RS-205)."""

    def __init__(self, table):
        self.t = table
        self.motifs_libelles = [(re.compile(a), b) for a, b in table.get("motifsLibelles", [])]
        self.motifs_textes = [(re.compile(a), b) for a, b in table.get("motifsTextes", [])]

    def libelle(self, en):
        return en in self.t.get("libelles", {}) or any(r.fullmatch(en) for r, _ in self.motifs_libelles)

    def choix(self, en):
        # un code (FRENCH, MULTi…) ou un nombre reste tel quel : il n'a rien à traduire
        return en in self.t.get("choix", {}) or not re.search(r"[a-z]", en) or en == en.upper()

    def texte(self, html):
        h = html.strip()
        return h in self.t.get("textes", {}) or any(r.fullmatch(h) for r, _ in self.motifs_textes)

    def description(self, en):
        d = en.strip()
        if not d or d in self.t.get("descriptions", {}):
            return True
        g = DESCRIPTION.fullmatch(d)
        if not g:
            return False
        _, langue, genre, _torrent, nom, contenus, suite = g.groups()
        if (nom or "").lower() not in self.t.get("noms", {}) or genre.lower() not in self.t.get("types", {}):
            return False
        if langue and langue.strip().upper() not in self.t.get("langues", {}):
            return False
        if contenus and any(p.strip() not in self.t.get("contenus", {}) for p in re.split(r"\s*/\s*", contenus)):
            return False
        reste = (suite or "").strip().lstrip(".").strip()
        return not reste or reste in self.t.get("suites", {}) or reste + "." in self.t.get("suites", {})


def compter(definitions, textes):
    """Les parts couvertes, et les textes sans français des sites publics."""
    parts = {k: [0, 0] for k in ("libelles", "choix", "notes", "descriptions")}
    manquants = set()

    def noter(genre, texte, connu, public):
        parts[genre][1] += 1
        if connu:
            parts[genre][0] += 1
        elif public:
            manquants.add(texte)

    for d in definitions:
        public = str(d.get("type", "")).lower() == "public"
        desc = str(d.get("description") or "")
        if desc.strip():
            noter("descriptions", desc, textes.description(desc), public)
        for s in d.get("settings") or []:
            if not isinstance(s, dict):
                continue
            genre = str(s.get("type", "")).lower()
            if genre == "info":
                note = str(s.get("default") or "")
                if note.strip():
                    noter("notes", note, textes.texte(note), public)
                continue
            if genre.startswith("info"):
                continue
            libelle = str(s.get("label") or s.get("name") or "")
            noter("libelles", libelle, textes.libelle(libelle), public)
            for v in (s.get("options") or {}).values():
                v = str(v)
                if re.search(r"[A-Za-z]", v):
                    noter("choix", v, textes.choix(v), public)
    return parts, sorted(manquants)


def rapport(parts, manquants):
    noms = {"libelles": "Noms des réglages", "choix": "Choix des listes", "notes": "Notes", "descriptions": "Descriptions"}
    lignes = ["## Français des textes des sites", "", "| Textes | En français | Part |", "|---|---|---|"]
    for k, (ok, tout) in parts.items():
        lignes.append(f"| {noms[k]} | {ok} sur {tout} | {round(100 * ok / tout, 1) if tout else 100} % |")
    lignes += ["", f"Textes des sites publics sans français : {len(manquants)}", ""]
    # une seule ligne par texte, sans accent grave : rien d'un texte venu du dehors ne devient une commande
    lignes += ["- `" + " ".join(m.split())[:200].replace("`", "'") + "`" for m in manquants[:100]]
    return "\n".join(lignes)


def lire_archive(octets, version=VERSION):
    import yaml  # PyYAML, présent sur les machines de GitHub

    # comme l'appli : la définition de la version, sinon celle de la version d'avant
    par_version = {version: {}, version - 1: {}}
    with tarfile.open(fileobj=io.BytesIO(octets), mode="r:gz") as tar:
        for m in tar:
            v = next((v for v in par_version if f"/definitions/v{v}/" in m.name), None)
            if v is None or not m.isfile() or not m.name.endswith(".yml"):
                continue
            try:
                d = yaml.safe_load(tar.extractfile(m).read().decode("utf-8"))
            except (yaml.YAMLError, UnicodeDecodeError):
                continue
            if isinstance(d, dict):
                par_version[v][d.get("id") or m.name] = d
    return list({**par_version[version - 1], **par_version[version]}.values())


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--table", default=TABLE)
    a = p.parse_args()
    with open(a.table, encoding="utf-8") as f:
        textes = Textes(json.load(f))
    try:
        with urllib.request.urlopen(urllib.request.Request(ARCHIVE, headers={"User-Agent": "PartageP2P-sonde/1.0"}), timeout=120) as r:
            definitions = lire_archive(r.read())
    except Exception as e:  # noqa: BLE001 -- ne fait qu'informer, une ligne claire suffit
        print(f"Définitions de Prowlarr illisibles : {e}")
        return 0
    print(rapport(*compter(definitions, textes)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
