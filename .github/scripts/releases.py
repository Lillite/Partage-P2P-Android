#!/usr/bin/env python3
"""Releases GitHub : ordre d'affichage et notes complètes (cahier RL-1 à RL-31).

Sous-commandes :
  ordre   [--corriger] [--essai] [--sauvegarde F]    vérifie que la page Releases suit les numéros de build (RL-6, RL-7) ;
                                       --corriger renomme les étiquettes sans zéros (build.94 → build.00094,
                                       RL-3, RL-8) : même release, mêmes APK, ancienne étiquette gardée (RL-4).
  notes   --tag T [--sha S] [--sortie F] [--sans-liste-github] [--publier] [--essai]
                                       notes complètes d'une release (RL-11 à RL-16, RL-21 à RL-27).
  traduction                          avertit si nouveautes-en.txt n'a pas toutes les sections de nouveautes.txt (RL-24).
  toutes  [--publier] [--essai]       notes complètes de toutes les releases publiées (RL-19, RL-20, RL-29).

Uniquement la bibliothèque standard ; l'API passe par la commande `gh` (GH_TOKEN).
Rien n'est jamais supprimé : ni release, ni étiquette, ni APK, ni texte d'origine.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path

DEPOT = os.environ.get("GITHUB_REPOSITORY", "Lillite/Partage-P2P-Android")
RACINE = Path(__file__).resolve().parents[2]
DOSSIER_VERSIONS = RACINE / "docs" / "versions"
NOUVEAUTES = "app/src/main/assets/nouveautes.txt"
NOUVEAUTES_EN = "app/src/main/assets/nouveautes-en.txt"
DEBUT = "<!-- notes-completes:debut -->"
FIN = "<!-- notes-completes:fin -->"
LIMITE = 125_000  # longueur maximale du texte d'une release sur GitHub (RL-27)
MARGE = 4_000
MAX_COMMITS = 300  # au-delà, le lien « Comparer » donne la suite (notes plus légères pour la mise à jour intégrée)
CHIFFRES = 5
DOSSIER_TRACKERS = RACINE / "search" / "src" / "main" / "kotlin" / "fr" / "lillite" / "partage" / "search" / "trackers"

# Fichiers de ce dossier qui ne contiennent que des sites publics : leurs noms peuvent être écrits dans les notes.
FICHIERS_PUBLICS = {"PublicSites.kt", "OfficialSites.kt", "SearchPage.kt"}

# ---------------------------------------------------------------- discrétion (RL-31, règles du mainteneur du 10 déc.)
# Les notes ne nomment jamais un tracker privé ni une communauté discrète, et ne donnent ni adresse
# ni lien vers un site : « tracker privé » en général. Les textes des PR ne sont jamais recopiés.

import hashlib  # noqa: E402

# Noms lus dans le code : nom affiché, identifiant (premier argument), objets NativeTracker.
_NOM_CODE = re.compile(r'override val (?:name|id) = "([^"]+)"'
                       r'|\b[A-Z]\w*\(\s*"([a-z0-9-]+)",\s*"([^"]+)"'
                       r'|\bobject (\w+)\s*:\s*NativeTracker\b'
                       r'|\(([A-Z][\w ]+)\)\s*:')  # alias entre parenthèses dans une description : « AvistaZ (Alias) : … »
# Alias et sigles connus qui n'apparaissent pas dans le code : seulement leur empreinte SHA-256
# (16 premiers caractères) de la forme normalisée, pour ne pas les écrire en clair dans le dépôt.
_ALIAS = {"6b52931fcab2b96f", "559684d78e2a9d2f", "77e24b991f303ef8", "e57a765f330ec8b2", "273e7a66577187bf",
          "65196ed6271d06f2", "602c548fb2009908", "9ca9ce659931a57c"}
# Sigles (2 à 4 lettres) : masqués seulement écrits en majuscules, pour ne pas toucher aux mots courants.
_SIGLES = {"e31d7ce27125e7f4", "2dbdc96b9117837a", "24b6b27909d04734", "b0012c4fd6399601", "b1f51a511f1da0cd",
           "a92c36e66a25ee99", "6a476cb0b34af275", "3b1f12a82e6e8d42", "bf28519cc7e8d580"}
_MIN_NOMS = 30
# Informations personnelles (règle du mainteneur, 10 déc.) : jamais de prénom, nom, adresse e-mail ni identifiant
# GitHub de personne dans les notes. Prénoms et noms privés : lus dans le secret facultatif
# PARTAGE_NOMS_PRIVES (noms séparés par des virgules, passé par env:), jamais écrits dans le dépôt,
# même sous forme d'empreinte (une empreinte de prénom se retrouve en hachant une liste de prénoms).


def noms_prives() -> set[str]:
    return {_norm(n) for n in re.split(r"[,\n]", os.environ.get("PARTAGE_NOMS_PRIVES", "")) if len(_norm(n)) >= 2}


_EMAIL = re.compile(r"(?<![\w.+-])[\w.+-]++@[\w-]+(?:\.[\w-]+)+")
_MENTION = re.compile(r"(?<![\w/])@[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})\b")
_IPV6 = r"\[(?=[0-9a-f.]*:)[0-9a-f:.]*+\](?::\d+)?|\b(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{0,4}(?:::?[0-9a-f]{1,4})*\b|\b[0-9a-f]{1,4}::(?:[0-9a-f]{1,4}:?)*\b"
_ADRESSE = re.compile(r"\b(?:https?|udp|wss?|ftp|magnet|ed2k):(?://)?[^\s<>()\]]*[^\s<>()\].,;:!?'\"]"
                      r"|\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b|" + _IPV6 +
                      r"|\b(?:[a-z0-9-]+\.)+[a-z][a-z0-9-]*(?::\d+)?(?:/[^\s<>()\]]*[^\s<>()\].,;:!?'\"])?", re.I)
_FICHIER = re.compile(r"[\w-]+(?:\.[\w-]+)*\.(?:kt|kts|java|py|sh|yml|yaml|json|txt|md|xml|toml|gradle|dat|met|apk|torrent|zip|7z|rar|gz"
                      r"|so|cpp|h|properties|pro|html|js|csv|bundle|aar|jar|png|svg|p12)", re.I)
# Paquets : coordonnées Maven « groupe:artefact » (org.bouncycastle:bcutil) ou racines androidx/kotlinx,
# jamais une adresse de site. Tout le reste est masqué, même s'il ressemble à un paquet.
_PAQUET = re.compile(r"(?:androidx|kotlinx)(?:\.[a-z_][a-z0-9_]*)+", re.I)
_COORDONNEE = re.compile(r":[A-Za-z][\w.-]*")
_DEPOT_URL = re.compile(r"(?:https://)?github\.com/" + re.escape(DEPOT) + r"(?:[/#?][^\s<>()\]]*)?", re.I)


def _norm(t: str) -> str:
    return re.sub(r"[\s._-]+", "", t).lower()


def _empreinte(t: str) -> str:
    return hashlib.sha256(_norm(t).encode()).hexdigest()[:16]


def noms_sensibles(dossier: Path = DOSSIER_TRACKERS) -> list[str]:
    """Les trackers privés programmés dans l'appli (search/trackers), lus dans le code : rien à tenir à jour.
    Lève une erreur si la liste est anormalement courte (dossier déplacé) : jamais de masque vide en silence."""
    noms: set[str] = set()
    for f in sorted(dossier.glob("*.kt")) if dossier.is_dir() else []:
        if f.name in FICHIERS_PUBLICS:
            continue
        for m in _NOM_CODE.finditer(f.read_text(encoding="utf-8")):
            for nom in m.groups():
                if nom and len(_norm(nom)) >= 3:
                    noms.add(nom.strip())
    if len(noms) < _MIN_NOMS:
        raise RuntimeError(f"masque de discrétion : {len(noms)} noms lus dans {dossier}, au moins {_MIN_NOMS} attendus")
    return sorted(noms, key=len, reverse=True)


def _adresse(m: re.Match) -> str:
    a = m.group(0)
    if _DEPOT_URL.fullmatch(a):
        return a  # liens vers ce dépôt : gardés
    if "/" not in a and ":" not in a and _FICHIER.fullmatch(a):
        return a  # nom de fichier (build.yml, Ed2kUploads.kt…), pas une adresse
    if "/" not in a and ":" not in a and (_PAQUET.fullmatch(a) or _COORDONNEE.match(m.string, m.end())):
        return a  # nom de paquet Java/Kotlin (org.bouncycastle:bcutil, androidx.compose…), pas une adresse
    if re.fullmatch(r"v?\d+(?:\.\d+)+(?:[-+.\w]*)?|[a-z]\.[a-z]\.?|[A-Z]\.\d+", a, re.I) and not re.fullmatch(
            r"(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?", a):
        return a  # numéros de version (1.0.0-alpha1, H.264), abréviations
    return "[adresse]"


def masquer(texte: str, noms: list[str] | None = None) -> str:
    """Remplace les adresses (d'abord) par « [adresse] », puis les noms de trackers privés par « tracker privé »."""
    if not texte:
        return texte
    texte = _EMAIL.sub("[e-mail]", texte)
    texte = _APPAREIL[1].sub("téléphone", _APPAREIL[0].sub("", texte))
    # « par @x dans … » des listes de GitHub : l'auteur n'est jamais cité.
    texte = re.sub(r" by @[A-Za-z0-9-]+(?:\[bot\])? in ", " : ", texte)
    texte = re.sub(r"(?m)^#+ New Contributors[ \t]*\n(?:\* [^\n]*\n?)*", "", texte)
    texte = _MENTION.sub("@…", texte)
    texte = _ADRESSE.sub(_adresse, texte)
    connus = {_norm(n) for n in (noms if noms is not None else noms_sensibles())}
    mots = list(re.finditer(r"[A-Za-z0-9]+", texte))
    prives = noms_prives()
    remplacer: list[tuple[int, int]] = []
    i = 0
    while i < len(mots):
        trouve = None
        for j in range(min(len(mots), i + 4) - 1, i - 1, -1):  # fenêtres de 1 à 4 mots, la plus longue d'abord
            if any(texte[mots[k].end():mots[k + 1].start()] not in (" ", "-", ".", "_") for k in range(i, j)):
                continue
            n = _norm(texte[mots[i].start():mots[j].end()])
            if n in connus or _empreinte(n) in _ALIAS:
                trouve = j
                break
        mot = mots[i].group(0)
        if trouve is None and len(mot) >= 6 and any(len(c) >= 6 and mot.lower().startswith(c) for c in connus):
            trouve = i  # nom collé dans un identifiant : PassThePopcornTracker, IPTorrentsTest
        if trouve is None and mot.isupper() and 2 <= len(mot) <= 4 and _empreinte(mot) in _SIGLES:
            trouve = i
        if trouve is None and _norm(mot) in prives:
            remplacer.append((mots[i].start(), mots[i].end(), "le mainteneur"))
            i += 1
            continue
        if trouve is not None:
            remplacer.append((mots[i].start(), mots[trouve].end(), "tracker privé"))
            i = trouve + 1
        else:
            i += 1
    for debut, fin, par in reversed(remplacer):
        texte = texte[:debut] + par + texte[fin:]
    return texte


def sensibles_dans(texte: str, noms: list[str] | None = None) -> list[str]:
    """Ce que [masquer] changerait : vide pour un texte écrit à la main correct (test RL-31)."""
    return [] if masquer(texte, noms) == texte else ["nom ou adresse à masquer"]


def echapper(texte: str) -> str:
    """Titres de PR et de commits : aucun HTML ni marqueur recopié brut (un « <!-- » cacherait la suite)."""
    return texte.replace("<", "&lt;").replace(">", "&gt;")


# ---------------------------------------------------------------- étiquettes et numéros de build

_BUILD = re.compile(r"build\.(\d+)$")


def numero_build(tag: str) -> int | None:
    """Le numéro de build d'une étiquette (« build.94 » ou « build.00094 » → 94), comme UpdatePolicy.versionCode."""
    m = _BUILD.search(tag)
    return int(m.group(1)) if m else None


def etiquette_triable(tag: str) -> str:
    """L'étiquette sur 5 chiffres (RL-1, RL-3) ; inchangée si elle l'est déjà ou n'a pas de build."""
    m = _BUILD.search(tag)
    if not m or len(m.group(1)) >= CHIFFRES:
        return tag
    return tag[: m.start(1)] + m.group(1).zfill(CHIFFRES)


def version_code(tag: str) -> int | None:
    """Même règle que l'appli : 1000 + numéro de build (RL-2)."""
    n = numero_build(tag)
    return None if n is None else 1000 + n


def ordre_chronologique(releases: list[dict]) -> list[dict]:
    """Les releases de la plus ancienne à la plus récente : date de création, puis numéro de build."""
    return sorted(releases, key=lambda r: (r["created_at"], numero_build(r["tag_name"]) or 0))


def precedente(releases: list[dict], tag: str, created_at: str | None = None) -> dict | None:
    """La release publiée juste avant [tag] (RL-21), jamais d'après l'ordre d'affichage de GitHub."""
    publiees = [r for r in releases if not r.get("draft")]
    n = numero_build(tag)
    autres = [r for r in publiees if r["tag_name"] != tag and etiquette_triable(r["tag_name"]) != etiquette_triable(tag)]
    if n is not None:
        avant = [r for r in autres if (numero_build(r["tag_name"]) or -1) < n and numero_build(r["tag_name"]) is not None]
        # Versions sans build (0.x d'avant la refonte, versions finales v1.0.0…) : rangées par date de création.
        date = created_at or next((r["created_at"] for r in publiees if r["tag_name"] == tag), None)
        avant += [r for r in autres if numero_build(r["tag_name"]) is None and (date is None or r["created_at"] < date)]
    else:
        date = created_at or next((r["created_at"] for r in publiees if r["tag_name"] == tag), None)
        avant = [r for r in autres if date is None or r["created_at"] < date]
    return ordre_chronologique(avant)[-1] if avant else None


def ecarts_ordre(affichees: list[dict]) -> list[str]:
    """RL-6, RL-7 : les builds doivent apparaître de la plus grande à la plus petite dans l'ordre de GitHub."""
    builds = [(r["tag_name"], numero_build(r["tag_name"])) for r in affichees]
    builds = [(t, n) for t, n in builds if n is not None]
    return [f"{a} (build {na}) est affichée avant {b} (build {nb})"
            for (a, na), (b, nb) in zip(builds, builds[1:]) if na < nb]


# ---------------------------------------------------------------- nouveautes.txt

@dataclass
class Section:
    titre: str
    date: str | None
    lignes: list[str] = field(default_factory=list)


def lire_sections(texte: str) -> list[Section]:
    """Même format que WhatsNew.parse : « ## AAAA-MM-JJ », « # titre », puis des lignes « - … »."""
    out: list[Section] = []
    date = None
    courante: Section | None = None
    for brute in texte.splitlines():
        ligne = brute.strip()
        if ligne.startswith("## "):
            courante = None
            date = ligne[3:].strip()
        elif ligne.startswith("# "):
            courante = Section(ligne[2:].strip(), date)
            out.append(courante)
        elif ligne and courante is not None:
            courante.lignes.append(ligne[2:].strip() if ligne.startswith("- ") else ligne)
    return out


def nouveautes_ajoutees(avant: str, apres: str) -> list[Section]:
    """RL-22, RL-23 : les lignes apparues entre deux versions, avec le titre de leur section."""
    deja = {(s.titre, l) for s in lire_sections(avant) for l in s.lignes}
    out = []
    for s in lire_sections(apres):
        neuves = [l for l in s.lignes if (s.titre, l) not in deja]
        if neuves:
            out.append(Section(s.titre, s.date, neuves))
    return out


def rendu_sections(sections: list[Section]) -> str:
    return "\n\n".join(f"### {s.titre}\n" + "\n".join(f"- {l}" for l in s.lignes) for s in sections)


def ecarts_traduction(fr: str, en: str) -> list[str]:
    """RL-23, RL-24 : sections et lignes françaises sans équivalent anglais (même ordre, même nombre)."""
    sf, se = lire_sections(fr), lire_sections(en)
    out = []
    for i, s in enumerate(sf):
        if i >= len(se):
            out.append(f"section « {s.titre} » sans traduction anglaise")
        elif s.date != se[i].date or len(s.lignes) != len(se[i].lignes):
            out.append(f"section « {s.titre} » : traduction incomplète ({len(se[i].lignes)}/{len(s.lignes)} lignes)")
    return out


# Fragments (un petit fichier par changement, même nom en français et en anglais) : voir WhatsNew.FRAGMENTS.
FRAGMENTS = "app/src/main/assets/nouveautes"


def assembler_nouveautes(base: str, fragments: list[tuple[str, str]]) -> str:
    """Même assemblage que WhatsNew.assemble : la base, puis chaque fragment (nom, texte) dans l'ordre des
    noms, sur ses propres lignes après une ligne vide. Sans fragment : la base elle-même, octet pour octet."""
    if not fragments:
        return base
    out = base
    if base and not base.endswith("\n"):
        out += "\n"
    for _, texte in sorted(fragments, key=lambda f: f[0]):
        out += "\n" + texte.rstrip("\r\n") + "\n"
    return out


def fragments_locaux(dossier: Path) -> list[tuple[str, str]]:
    if not dossier.is_dir():
        return []
    return [(f.name, f.read_text(encoding="utf-8")) for f in sorted(dossier.iterdir()) if f.is_file() and f.name.endswith(".txt")]


def nouveautes_locales(racine: Path = RACINE, anglais: bool = False) -> str:
    """Le texte complet d'une langue dans les sources (base et fragments)."""
    base = racine / (NOUVEAUTES_EN if anglais else NOUVEAUTES)
    texte = base.read_text(encoding="utf-8") if base.is_file() else ""
    return assembler_nouveautes(texte, fragments_locaux(racine / FRAGMENTS / ("en" if anglais else "fr")))


def fragments_a(ref: str, langue: str) -> list[tuple[str, str]]:
    """Les fragments d'une langue à un commit ; aucun si le dossier n'existe pas encore à ce commit."""
    try:
        liste = json.loads(fichier_a(ref, f"{FRAGMENTS}/{langue}") or "null")
    except ValueError:
        return []
    if not isinstance(liste, list):
        return []
    noms = sorted(e["name"] for e in liste
                  if isinstance(e, dict) and e.get("type") == "file" and str(e.get("name", "")).endswith(".txt"))
    out = []
    for n in noms:
        texte = fichier_a(ref, f"{FRAGMENTS}/{langue}/{n}")
        if not texte.strip():
            # Un fragment listé mais illisible (API en panne) : jamais des notes fausses en silence
            # (lignes perdues, anciennes lignes dites nouvelles) ; « toutes » saute cette release et le dit.
            raise RuntimeError(f"{FRAGMENTS}/{langue}/{n} illisible à {ref}")
        out.append((n, texte))
    return out


_NOUVEAUTES_LUES: dict[tuple[str, bool], str] = {}


def nouveautes_a(ref: str, anglais: bool = False) -> str:
    """Le texte complet d'une langue à un commit (base et fragments), tel que l'appli de ce commit l'affiche.
    Lu une fois par passage : le commit d'une release sert aussi de départ à la suivante."""
    cle = (ref, anglais)
    if cle not in _NOUVEAUTES_LUES:
        _NOUVEAUTES_LUES[cle] = _nouveautes_a(ref, anglais)
    return _NOUVEAUTES_LUES[cle]


def _nouveautes_a(ref: str, anglais: bool) -> str:
    return assembler_nouveautes(fichier_a(ref, NOUVEAUTES_EN if anglais else NOUVEAUTES), fragments_a(ref, "en" if anglais else "fr"))


# ---------------------------------------------------------------- textes écrits à la main (docs/versions)

def fichier_version(tag: str, dossier: Path = DOSSIER_VERSIONS) -> Path | None:
    """Le texte écrit à la main d'une version. RL-37 : le numéro de build d'une version finale n'est connu
    qu'après la fusion de ses notes ; « v1.0.0-build.02600 » lit donc aussi « v1.0.0.md ». Une
    pré-version (« -alpha1 », « -rc1 »…) n'en profite jamais."""
    noms = [etiquette_triable(tag)]
    finale = re.fullmatch(r"(v\d+\.\d+\.\d+)-build\.\d+", tag)
    if finale:
        noms.append(finale[1])
    return next((f for f in (dossier / f"{n}.md" for n in noms) if f.is_file()), None)


def lire_texte_version(tag: str, dossier: Path = DOSSIER_VERSIONS) -> tuple[str | None, str | None]:
    """RL-19 : (sous-titre, texte) de docs/versions/<étiquette triable>.md, s'il existe."""
    f = fichier_version(tag, dossier)
    if f is None:
        return None, None
    texte = f.read_text(encoding="utf-8")
    titre = None
    m = re.match(r"\A---\n(.*?)\n---\n", texte, re.S)
    if m:
        for ligne in m.group(1).splitlines():
            if ligne.startswith("titre:"):
                titre = ligne.split(":", 1)[1].strip()
        texte = texte[m.end():]
    return titre, texte.strip()


def titre_complete(nom: str, sous_titre: str | None) -> str:
    """RL-17 : ajoute le thème au titre, sans rien perdre ; rien si le titre en a déjà un."""
    if not sous_titre or sous_titre in nom or re.search(r" [·–—-] ", nom):
        return nom
    return f"{nom} · {sous_titre}"


# ---------------------------------------------------------------- pull requests et commits

_PR_FUSION = re.compile(r"^Merge pull request #(\d+)\b")
_PR_SQUASH = re.compile(r"\(#(\d+)\)\s*$")


def numeros_pr(messages: list[str]) -> list[int]:
    """Les PR d'une liste de commits : fusions « Merge pull request #N » et « titre (#N) » (squash)."""
    vus: list[int] = []
    for m in messages:
        premiere = m.splitlines()[0] if m else ""
        r = _PR_FUSION.match(premiere) or _PR_SQUASH.search(premiere)
        if r and int(r.group(1)) not in vus:
            vus.append(int(r.group(1)))
    return sorted(vus)


def details(resume: str, corps: str) -> str:
    return f"<details><summary>{resume}</summary>\n\n{corps.strip()}\n\n</details>"


@dataclass
class Contexte:
    tag: str
    titre: str
    url_depot: str
    precedente: dict | None
    commits: list[dict]          # {"sha", "message", "url"}
    prs: list[dict]              # {"number", "title", "body", "html_url"}
    texte_main: str | None       # docs/versions (RL-19)
    nouveautes_fr: list[Section]
    nouveautes_en: list[Section]
    manque_en: list[str]
    notes_github: str | None = None  # liste des PR générée par GitHub (classée par .github/release.yml)
    noms: list[str] | None = None    # noms à masquer (RL-31) ; None = lus dans search/trackers


def nom_court(tag: str) -> str:
    n = numero_build(tag)
    return f"build {n}" if n is not None else tag


def nombre_pr(c: Contexte) -> int:
    nums = {pr["number"] for pr in c.prs}
    nums |= {int(n) for n in re.findall(r"/pull/(\d+)", c.notes_github or "")}
    return len(nums)


def rendu(c: Contexte) -> str:
    """Le bloc complet, entre marqueurs (RL-11 à RL-16, RL-20, RL-27)."""
    p = c.precedente
    npr = nombre_pr(c)
    if p:
        comparer = f"{c.url_depot}/compare/{p['tag_name']}...{c.tag}"
        tete = (f"Version précédente : [{nom_court(p['tag_name'])}]({c.url_depot}/releases/tag/{p['tag_name']}) "
                f"→ cette version : **{nom_court(c.tag)}**. "
                f"{npr} pull request(s), {len(c.commits)} commit(s). [Comparer les deux versions]({comparer}).\n\n"
                f"Previous version: {nom_court(p['tag_name'])} → this version: {nom_court(c.tag)}. "
                f"{npr} pull request(s), {len(c.commits)} commit(s).")
    else:
        comparer = None
        tete = (f"Première version publiée. {len(c.commits)} commit(s).\n\n"
                f"First published version. {len(c.commits)} commit(s).")
    parties = [DEBUT, "## D'où on part, où on arrive / From where to where", tete]
    if c.texte_main:
        parties.append(c.texte_main)
    else:
        if c.nouveautes_fr:
            parties += ["## Nouveautés", rendu_sections(c.nouveautes_fr)]
        if c.nouveautes_en:
            parties += ["## What's new", rendu_sections(c.nouveautes_en)]
        if c.nouveautes_fr and c.manque_en:
            parties.append("_English translation not yet available for: " + "; ".join(c.manque_en) + "._")
        if not c.nouveautes_fr:
            parties.append("## Nouveautés\n\nPas de nouveauté visible pour l'utilisateur dans cette version : "
                           "seulement des changements internes, détaillés ci-dessous.\n\n"
                           "No user-visible change in this version: internal changes only, listed below.")
    fixes = [masquer("\n\n".join(parties), c.noms)]
    if c.notes_github:
        # Liste classée par .github/release.yml (PR 24), demandée à GitHub puis passée au masque (RL-25, RL-31).
        liste = re.sub(r"^## What's Changed\s*\n", "", c.notes_github.strip())
        variables = ["## Pull requests incluses\n\n" + echapper(masquer(liste, c.noms)), ""]
    elif c.prs:
        lignes = [f"- #{pr['number']} {echapper(masquer(pr['title'], c.noms))} ([lien]({pr['html_url']}))" for pr in c.prs]
        variables = ["## Pull requests incluses\n\n" + "\n".join(lignes), ""]
    else:
        variables = ["", ""]
    lignes_commits = [f"- [`{x['sha'][:7]}`]({x['url']}) {echapper(masquer(x['message'].splitlines()[0] if x['message'] else '', c.noms))}"
                      for x in c.commits[:MAX_COMMITS]]
    if len(c.commits) > MAX_COMMITS:
        lignes_commits.append(f"- … et {len(c.commits) - MAX_COMMITS} autres : voir la comparaison complète.")
    commits = "\n".join(lignes_commits)
    variables.append(details(f"Tous les commits ({len(c.commits)})", commits or "_aucun_"))
    return assembler(fixes[0], variables, comparer)


def assembler(fixe: str, variables: list[str], comparer: str | None) -> str:
    """RL-27 : les nouveautés ne sont jamais coupées ; les blocs repliables le sont en dernier."""
    def texte(vs: list[str]) -> str:
        return "\n\n".join([fixe] + [v for v in vs if v] + [FIN])
    out = texte(variables)
    budget = LIMITE - MARGE
    if len(out) <= budget:
        return out
    note = (f"\n\n_Texte raccourci pour tenir dans la page GitHub ; tout est dans la [comparaison complète]({comparer})._"
            if comparer else "\n\n_Texte raccourci pour tenir dans la page GitHub._")
    vs = list(variables)
    for i in (2, 0):  # commits puis liste des PR
        reste = budget - (len(texte(vs)) - len(vs[i])) - len(note)
        if reste < len(vs[i]):
            vs[i] = (vs[i][: max(reste - 20, 0)].rstrip() + "\n\n</details>" + note) if reste > 200 else note.strip()
        if len(texte(vs)) <= budget:
            break
    out = texte(vs)
    if len(out) > budget:
        # Dernier recours : la partie fixe seule, coupée proprement ; jamais plus long que ce que GitHub accepte.
        out = texte([note.strip()]) if len(texte([note.strip()])) <= budget else \
            fixe[: budget - len(note) - len(FIN) - 10].rstrip() + note + "\n\n" + FIN
    return out


def fusionner(ancien: str | None, bloc: str) -> str:
    """RL-20, RL-28 : remplace seulement le bloc entre marqueurs ; le texte d'origine reste, mot pour mot, en dessous."""
    ancien = (ancien or "").replace("\r\n", "\n")
    if DEBUT in ancien and FIN in ancien:
        avant, reste = ancien.split(DEBUT, 1)
        apres = reste.split(FIN, 1)[1]
        return (avant + bloc + apres).strip() + "\n"
    if not ancien.strip():
        return bloc + "\n"
    return bloc + "\n\n---\n\n" + ancien.strip() + "\n"


# ---------------------------------------------------------------- accès à GitHub (gh api)

def _executer(cmd: list[str], entree: str | None = None) -> subprocess.CompletedProcess:
    r = subprocess.run(cmd, input=entree, capture_output=True, text=True)
    secours = os.environ.get("GH_TOKEN_SECOURS")
    if r.returncode != 0 and secours and secours != os.environ.get("GH_TOKEN") and \
            re.search(r"Bad credentials|HTTP 401", r.stderr + r.stdout):
        # Jeton JETON_RELEASES expiré ou révoqué : on continue avec le jeton d'Actions (suffit hors renommage).
        os.environ["GH_TOKEN"] = secours
        resume("::warning::Jeton JETON_RELEASES refusé (expiré ?) : suite avec le jeton d'Actions.")
        r = subprocess.run(cmd, input=entree, capture_output=True, text=True)
    return r


def gh(chemin: str, methode: str = "GET", champs: dict | None = None):
    cmd = ["gh", "api", "-X", methode, chemin, "-H", "Accept: application/vnd.github+json"]
    entree = None
    if champs is not None:
        cmd += ["--input", "-"]
        entree = json.dumps(champs)
    r = _executer(cmd, entree)
    if r.returncode != 0:
        raise RuntimeError(f"gh api {methode} {chemin} : {r.stderr.strip() or r.stdout.strip()}")
    return json.loads(r.stdout) if r.stdout.strip() else None


def pages(chemin: str) -> list:
    out, n = [], 1
    while True:
        sep = "&" if "?" in chemin else "?"
        lot = gh(f"{chemin}{sep}per_page=100&page={n}")
        if not lot:
            return out
        out += lot
        if len(lot) < 100:
            return out
        n += 1


def toutes_les_releases() -> list[dict]:
    return pages(f"repos/{DEPOT}/releases")


def fichier_a(ref: str, chemin: str) -> str:
    try:
        r = _executer(["gh", "api", f"repos/{DEPOT}/contents/{chemin}?ref={ref}",
                       "-H", "Accept: application/vnd.github.raw"])
        return r.stdout if r.returncode == 0 else ""
    except OSError:
        return ""


def commits_entre(base: str | None, tete: str) -> list[dict]:
    if base is None:
        brut = pages(f"repos/{DEPOT}/commits?sha={tete}")
        brut.reverse()
    else:
        brut, n = [], 1
        while True:
            c = gh(f"repos/{DEPOT}/compare/{base}...{tete}?per_page=100&page={n}")
            brut += c.get("commits", [])
            if len(c.get("commits", [])) < 100:
                break
            n += 1
    return [{"sha": x["sha"], "message": x["commit"]["message"], "url": x["html_url"]} for x in brut]


def pr(numero: int) -> dict | None:
    try:
        p = gh(f"repos/{DEPOT}/pulls/{numero}")
    except RuntimeError:
        return None
    return {"number": p["number"], "title": p["title"], "body": p.get("body") or "", "html_url": p["html_url"]}


def notes_generees(tag: str, sha: str, base: str | None) -> str | None:
    """La liste des PR que GitHub écrit pour --generate-notes, classée par .github/release.yml (RL-25)."""
    champs = {"tag_name": tag, "target_commitish": sha}
    if base:
        champs["previous_tag_name"] = base
    try:
        return gh(f"repos/{DEPOT}/releases/generate-notes", "POST", champs).get("body")
    except (RuntimeError, AttributeError):
        return None  # pas le droit (essai local) : la liste maison prend le relais


def contexte(tag: str, sha: str, releases: list[dict], titre: str = "", liste_github: bool = True,
             created_at: str | None = None) -> Contexte:
    prec = precedente(releases, tag, created_at)
    base = prec["tag_name"] if prec else None
    commits = commits_entre(base, sha)
    prs = [p for p in (pr(n) for n in numeros_pr([c["message"] for c in commits])) if p]
    fr_avant = nouveautes_a(base) if base else ""
    en_avant = nouveautes_a(base, anglais=True) if base else ""
    fr, en = nouveautes_a(sha), nouveautes_a(sha, anglais=True)
    _, texte = lire_texte_version(tag)
    return Contexte(tag=tag, titre=titre, url_depot=f"https://github.com/{DEPOT}", precedente=prec, commits=commits,
                    prs=prs, texte_main=texte, nouveautes_fr=nouveautes_ajoutees(fr_avant, fr),
                    nouveautes_en=nouveautes_ajoutees(en_avant, en), manque_en=ecarts_traduction(fr, en),
                    notes_github=notes_generees(tag, sha, base) if liste_github else None)


# ---------------------------------------------------------------- sous-commandes

def resume(texte: str) -> None:
    print(texte)
    f = os.environ.get("GITHUB_STEP_SUMMARY")
    if f:
        with open(f, "a", encoding="utf-8") as s:
            s.write(texte + "\n")


def sha_de_l_etiquette(tag: str) -> str:
    ref = gh(f"repos/{DEPOT}/git/ref/tags/{tag}")
    obj = ref["object"]
    while obj["type"] == "tag":  # étiquette annotée : on suit jusqu'au commit
        obj = gh(f"repos/{DEPOT}/git/tags/{obj['sha']}")["object"]
    return obj["sha"]


def etiquette_existe(tag: str) -> bool:
    """Seul un 404 veut dire « absente » : une autre erreur (403, 5xx, quota) remonte."""
    try:
        gh(f"repos/{DEPOT}/git/ref/tags/{tag}")
        return True
    except RuntimeError as e:
        if "404" in str(e) or "Not Found" in str(e):
            return False
        raise


def renommages(releases: list[dict]) -> list[tuple[dict, str]]:
    """RL-3 : les releases dont l'étiquette n'a pas encore ses 5 chiffres."""
    return [(r, etiquette_triable(r["tag_name"])) for r in releases
            if etiquette_triable(r["tag_name"]) != r["tag_name"]]


def empreinte_apk(r: dict) -> list[tuple]:
    return sorted((a["name"], a["size"], a.get("digest")) for a in r.get("assets", []))


def cmd_ordre(a) -> int:
    releases = toutes_les_releases()
    plan = renommages(releases)
    for r, neuf in plan:
        resume(f"- Étiquette {r['tag_name']} → {neuf} (release {r['id']}, {len(r['assets'])} fichiers)")
    if a.sauvegarde:
        # RL-5 : copie complète avant toute modification, pour pouvoir tout remettre à l'identique.
        Path(a.sauvegarde).write_text(json.dumps(releases, ensure_ascii=False, indent=1), encoding="utf-8")
    if a.corriger and not a.essai and plan and os.environ.get("GITHUB_ACTIONS") != "true" and not a.hors_actions:
        # Avec un jeton personnel, rien d'autre que ce robot ne doit poser d'étiquette : seulement depuis Actions.
        resume("::error::Renommage refusé hors de GitHub Actions (--hors-actions pour forcer, en connaissance de cause)")
        return 1
    echecs, refus = 0, 0
    if a.corriger and not a.essai:
        for r, neuf in plan:
            try:
                sha = sha_de_l_etiquette(r["tag_name"])
                if not etiquette_existe(neuf):
                    # Le jeton d'Actions ne peut pas poser d'étiquette sur un commit ancien dont les workflows
                    # diffèrent de ceux de main (403) : il faut le jeton JETON_RELEASES (Contents + Workflows).
                    gh(f"repos/{DEPOT}/git/refs", "POST", {"ref": f"refs/tags/{neuf}", "sha": sha})
                if sha_de_l_etiquette(neuf) != sha:
                    resume(f"::error::{neuf} existe déjà sur un autre commit que {r['tag_name']} : rien n'est changé pour cette release")
                    echecs += 1
                    continue
            except RuntimeError as e:
                # Une release qui résiste n'empêche pas les autres (ni les notes, étape suivante).
                refus += "403" in str(e) or "not accessible" in str(e)
                resume(f"::error::{r['tag_name']} : étiquette {neuf} impossible à créer ({e})")
                echecs += 1
                continue
            avant = empreinte_apk(r)
            apres = gh(f"repos/{DEPOT}/releases/{r['id']}", "PATCH", {"tag_name": neuf})
            if empreinte_apk(apres) != avant or apres["tag_name"] != neuf:
                # Anomalie inexpliquée sur les fichiers : on s'arrête tout de suite (sauvegarde JSON gardée).
                resume(f"::error::{r['tag_name']} : fichiers différents après renommage, arrêt")
                return 1
        if refus:
            resume("::error::Création d'étiquettes refusée par GitHub (403) : le jeton d'Actions ne peut pas "
                   "étiqueter d'anciens commits. Ajouter le secret JETON_RELEASES (jeton à grain fin, "
                   "Contents et Workflows en écriture sur ce dépôt), puis relancer ce robot.")
        releases = toutes_les_releases() if plan else releases
    ecarts = ecarts_ordre(releases)
    if ecarts:
        resume("Ordre de la page Releases : écarts\n" + "\n".join(f"- {e}" for e in ecarts))
        for e in ecarts:
            print(f"::warning::{e}")
    else:
        resume(f"Ordre de la page Releases : correct ({len(releases)} releases, builds décroissantes).")
    return 1 if echecs else 0


def cmd_notes(a) -> int:
    releases = toutes_les_releases()
    existante = next((r for r in releases if r["tag_name"] == a.tag), None)
    sha = a.sha or (existante and existante["target_commitish"]) or a.tag
    if existante and not a.sha:
        try:
            sha = sha_de_l_etiquette(a.tag)
        except RuntimeError:
            pass
    c = contexte(a.tag, sha, releases, liste_github=not a.sans_liste_github,
                 created_at=existante["created_at"] if existante else None)
    bloc = rendu(c)
    if a.sortie:
        Path(a.sortie).write_text(bloc + "\n", encoding="utf-8")
    if a.publier and existante:
        publier(existante, bloc, a.essai)
    elif not a.sortie:
        print(bloc)
    return 0


_APPAREIL = (re.compile(r" ?\(One ?Plus ?\d*\w* compris\)", re.I), re.compile(r"\bOne ?Plus(?: ?\d+\w*)?", re.I))
_ORIGINE_PERSONNEL = [
    (_APPAREIL[0], ""),
    # Appareil du mainteneur : jamais nommé, quelle que soit la tournure (« sur OnePlus physique »…).
    (_APPAREIL[1], "téléphone"),
    # Listes brutes de GitHub (--generate-notes d'avant le cahier RL) : jamais l'auteur ni les nouveaux venus.
    (re.compile(r" by @(?:[A-Za-z0-9-]+|…)(?:\[bot\])? in "), " : "),
    (re.compile(r"(?m)^#+ New Contributors[ \t]*\n(?:\* [^\n]*\n?)*"), ""),
    # Adresses de hubs Direct Connect des anciens essais (ancienne appli) : jamais publiées.
    (re.compile(r"\b(?:dchub|nmdcs?|adcs?)://[^\s`<>()\]]+", re.I), "[adresse]"),
]


def _motif_nom(nom: str) -> re.Pattern:
    """« Jean Dupont » attrape aussi « jean.dupont », « Jean  Dupont », « jean-dupont »."""
    mots = re.findall(r"[^\W_]+", nom)
    return re.compile(r"(?<![^\W_])" + r"[\s._-]*".join(map(re.escape, mots)) + r"(?![^\W_])", re.I)


def nettoyer_origine(corps: str | None) -> str | None:
    """Règle du mainteneur (10 déc.) : le texte d'origine des releases est gardé, sauf ce qui décrit
    son propre appareil, ce qui le nomme (secret PARTAGE_NOMS_PRIVES), les auteurs, e-mails et adresses ;
    le reste n'est pas touché."""
    if corps is None:
        return None
    for motif, par in _ORIGINE_PERSONNEL:
        corps = motif.sub(par, corps)
    corps = _EMAIL.sub("[e-mail]", corps)
    corps = _MENTION.sub("@…", corps)
    corps = _ADRESSE.sub(_adresse, corps)
    noms = [n.strip() for n in re.split(r"[,\n]", os.environ.get("PARTAGE_NOMS_PRIVES", ""))]
    for nom in sorted((n for n in noms if len(_norm(n)) >= 2), key=len, reverse=True):
        corps = _motif_nom(nom).sub("le mainteneur", corps)
    return corps


def publier(r: dict, bloc: str, essai: bool) -> bool:
    corps = fusionner(nettoyer_origine(r.get("body")), bloc)
    sous_titre, _ = lire_texte_version(r["tag_name"])
    nom = titre_complete(r.get("name") or r["tag_name"], sous_titre)
    if corps.strip() == (r.get("body") or "").replace("\r\n", "\n").strip() and nom == r.get("name"):
        resume(f"- {r['tag_name']} : notes déjà à jour")
        return False
    resume(f"- {r['tag_name']} : notes {'à écrire (essai)' if essai else 'écrites'} ({len(corps)} caractères), titre « {nom} »")
    if not essai:
        gh(f"repos/{DEPOT}/releases/{r['id']}", "PATCH", {"body": corps, "name": nom})
    return True


def a_traiter(releases: list[dict], recentes: int | None, maximum: int | None, maintenant: str) -> list[dict]:
    """RL-29 : toutes, ou seulement celles sans notes complètes et celles des [recentes] derniers jours
    (passage quotidien économe en requêtes) ; [maximum] = les plus récentes seulement (essai sur une PR)."""
    rs = ordre_chronologique([x for x in releases if not x.get("draft")])
    if recentes is not None:
        import datetime as dt
        limite = (dt.datetime.fromisoformat(maintenant.replace("Z", "+00:00")) - dt.timedelta(days=recentes)).isoformat()
        rs = [x for x in rs if DEBUT not in (x.get("body") or "") or x["created_at"].replace("Z", "+00:00") >= limite]
    return rs[-maximum:] if maximum else rs


def cmd_toutes(a) -> int:
    import datetime as dt
    releases = toutes_les_releases()
    maintenant = dt.datetime.now(dt.timezone.utc).isoformat()
    echecs = 0
    for r in a_traiter(releases, a.recentes, a.max, maintenant):
        try:
            try:
                sha = sha_de_l_etiquette(r["tag_name"])
            except RuntimeError:
                sha = r["target_commitish"]
            c = contexte(r["tag_name"], sha, releases, created_at=r["created_at"])
            bloc = rendu(c)
            if a.publier:
                publier(r, bloc, a.essai)
            else:
                print(bloc, "\n\n==========\n")
        except Exception as e:  # une release en erreur n'empêche pas les suivantes
            echecs += 1
            resume(f"::warning::{r['tag_name']} : notes non écrites ({e})")
    return 1 if echecs and a.strict else 0


def cmd_traduction(a) -> int:
    """RL-24 : avertit (sans bloquer) quand une nouveauté française n'a pas sa traduction anglaise."""
    if a.fr is None and a.en is None:  # les sources : base et fragments de chaque langue
        fr, en = nouveautes_locales(), nouveautes_locales(anglais=True)
    else:
        fr = Path(a.fr or RACINE / NOUVEAUTES).read_text(encoding="utf-8")
        en_chemin = Path(a.en or RACINE / NOUVEAUTES_EN)
        en = en_chemin.read_text(encoding="utf-8") if en_chemin.is_file() else ""
    ecarts = ecarts_traduction(fr, en)
    for e in ecarts:
        print(f"::warning file={a.en or NOUVEAUTES_EN}::{e} : ajoute la traduction dans nouveautes-en.txt ou dans le fragment anglais du même nom (notes des releases en anglais)")
    resume("Traduction anglaise des nouveautés : " + ("complète." if not ecarts else f"{len(ecarts)} écart(s)."))
    return 0


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sp = p.add_subparsers(dest="cmd", required=True)
    o = sp.add_parser("ordre")
    o.add_argument("--corriger", action="store_true")
    o.add_argument("--essai", action="store_true")
    o.add_argument("--sauvegarde")
    o.add_argument("--hors-actions", action="store_true")
    tr = sp.add_parser("traduction")
    tr.add_argument("--fr", help="un seul fichier français (par défaut : base et fragments des sources)")
    tr.add_argument("--en", help="un seul fichier anglais (par défaut : base et fragments des sources)")
    n = sp.add_parser("notes")
    n.add_argument("--tag", required=True)
    n.add_argument("--sha")
    n.add_argument("--sortie")
    n.add_argument("--sans-liste-github", action="store_true")
    n.add_argument("--publier", action="store_true")
    n.add_argument("--essai", action="store_true")
    t = sp.add_parser("toutes")
    t.add_argument("--publier", action="store_true")
    t.add_argument("--essai", action="store_true")
    t.add_argument("--recentes", type=int, help="seulement les releases sans notes complètes et celles de ces N derniers jours")
    t.add_argument("--max", type=int, help="seulement les N plus récentes")
    t.add_argument("--strict", action="store_true", help="code d'erreur si une release a échoué")
    a = p.parse_args(argv)
    return {"ordre": cmd_ordre, "notes": cmd_notes, "toutes": cmd_toutes, "traduction": cmd_traduction}[a.cmd](a)


if __name__ == "__main__":
    sys.exit(main())
