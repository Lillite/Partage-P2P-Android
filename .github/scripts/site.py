#!/usr/bin/env python3
"""Site public de Partage P2P (cahier SI, lot 1).

Python standard seulement. Lancé par publier-tableaux.yml APRÈS `tableaux.py site` : les pages des
tableaux (interop/, performances/, reproductible/) restent telles quelles ; ce script ajoute la
vitrine en français (racine) et en anglais (en/), toute la documentation de docs/ en HTML, le flux
Atom des versions, la recherche locale, le plan du site, puis vérifie le résultat.

  site.py --racine DEPOT --sortie _site [--donnees DIR] [--releases F.json] [--pulls F.json]
          [--depot owner/name] [--adresse https://…/] [--verifier]

Variables facultatives (réglées par le mainteneur dans les variables du dépôt) :
  SITE_GISCUS_REPO_ID, SITE_GISCUS_CATEGORIE, SITE_GISCUS_CATEGORIE_ID  commentaires (SI-38)
  SITE_DISCORD_INVITATION (https://discord.gg/…), SITE_DISCORD_ID          Discord (SI-40)
Sans elles, les blocs concernés n'apparaissent pas.

Aucun traceur, aucun cookie, aucune ressource externe chargée sans clic (SI-5, SI-6).
"""
from __future__ import annotations

import argparse
import datetime as dt
import html
import importlib.util
import json
import os
import pathlib
import re
import shutil
import sys
import urllib.parse
import xml.etree.ElementTree as ET

ICI = pathlib.Path(__file__).resolve().parent


def _module(nom: str, fichier: str):
    """Charge un script voisin sans toucher à sys.path (évite de masquer d'autres modules)."""
    spec = importlib.util.spec_from_file_location(nom, ICI / fichier)
    m = importlib.util.module_from_spec(spec)
    sys.modules.setdefault(nom, m)
    spec.loader.exec_module(m)
    return m


_md = _module("markdown_site", "markdown_site.py")
Convertisseur, entete_yaml, texte_brut = _md.Convertisseur, _md.entete_yaml, _md.texte_brut


def extrait(texte: str, n: int) -> str:
    """Les n premiers caractères, coupés à la fin d'un mot : un mot tronqué (« ip » de « ipv8 ») collé
    au texte suivant de l'index de recherche pourrait former un nom surveillé par le contrôle de confidentialité."""
    if len(texte) <= n:
        return texte
    coupe = texte[:n]
    espace = coupe.rfind(" ")
    return (coupe[:espace] if espace > 0 else coupe).rstrip() + " …"
_vitrine = _module("vitrine_site", "vitrine.py")

# SI-36 : illustrations du guide de démarrage, par numéro de section (le même en FR et en EN) :
# « 2. Premier lancement » montre l'accueil, etc. Captures de la vitrine (lot 2).
GUIDE_ILLUSTRATIONS = {"2": "accueil", "3": "recherche", "4": "torrents", "5": "emule", "6": "reglages"}

E = html.escape
LANGUES = ("fr", "en")
PREFIXE = {"fr": "", "en": "en/"}
DEPOT_DEFAUT = "Lillite/Partage-P2P-Android"
ADRESSE_DEFAUT = "https://lillite.github.io/Partage-P2P-Android/"
POIDS_MAX = 100_000  # SI-10 : octets par page de la vitrine (HTML + CSS + JS), hors images
NOTES_MAX = 25_000  # octets de HTML par release dans nouveautes.html : 3 releases tiennent sous POIDS_MAX
GISCUS = "https://giscus.app"
DISCORD = "https://discord.com"

# SI-5 : politique de sécurité du contenu, identique dans chaque page. Seuls Giscus et Discord,
# chargés après un clic, dans un cadre isolé.
CSP = ("default-src 'self'; script-src 'self' " + GISCUS + "; style-src 'self' " + GISCUS + "; img-src 'self' data:; "
       "frame-src " + GISCUS + " " + DISCORD + "; connect-src 'self'; font-src 'self'; object-src 'none'; "
       "base-uri 'self'; form-action 'none'")

# SI-2 : navigation commune (clé, FR, EN, chemin dans la langue)
NAV = [
    ("accueil", "Accueil", "Home", "index.html"),
    ("telecharger", "Télécharger", "Download", "telecharger.html"),
    ("fonctions", "Fonctions", "Features", "fonctions.html"),
    ("preuves", "Preuves", "Evidence", "preuves.html"),
    ("documentation", "Documentation", "Documentation", "documentation.html"),
    ("communaute", "Communauté", "Community", "communaute.html"),
    ("feuille", "Feuille de route", "Roadmap", "feuille-de-route.html"),
    ("faq", "FAQ", "FAQ", "faq.html"),
]

# SI-39 : formulaires du dépôt (.github/ISSUE_TEMPLATE) -> libellés
FORMULAIRES = {
    "1-plantage.yml": ("L'appli a planté", "The app crashed"),
    "2-bug.yml": ("Signaler un bug", "Report a bug"),
    "3-idee.yml": ("Proposer une idée", "Suggest an idea"),
    "4-origine-manquante.yml": ("Origine de fonction manquante", "Missing feature origin"),
    "5-performance.yml": ("Problème de performance", "Performance problem"),
    "6-interoperabilite.yml": ("Problème avec un autre client", "Problem with another client"),
    "7-documentation.yml": ("Améliorer la documentation", "Improve the documentation"),
    "8-traduction.yml": ("Traduction", "Translation"),
}

# SI-32 : documentation par public (chemins dans docs/, sans .md)
PUBLICS = [
    ("Utilisateurs", "Users", ["DEMARRER", "FONCTIONS", "REGLAGES", "versions/README", "SECURITE"]),
    ("Contributeurs", "Contributors", ["CONTRIBUER", "ARCHITECTURE", "ROBOTS", "REPRODUCTIBLE", "TABLEAUX", "SITE", "INTERDITS"]),
    ("Experts", "Experts", ["PROTOCOLES", "specs/README", "adr/README", "CORRECTIFS", "ORIGINES", "PROJETS", "PROBLEMES-OUVERTS"]),
]

T = {  # textes du gabarit
    "evitement": ("Aller au contenu", "Skip to content"),
    "theme": ("Clair ou sombre", "Light or dark"),
    "langue": ("English", "Français"),
    "pied": ("Logiciel libre sous licence GPL v3. Site produit par les robots du dépôt, sans traceur ni cookie.",
             "Free software under the GPL v3 licence. Site built by the repository's robots, with no tracker and no cookie."),
    "source": ("Code source", "Source code"),
    "securite": ("Signaler une faille", "Report a vulnerability"),
    "vie_privee": ("Vie privée", "Privacy"),
    "flux": ("Flux des versions (Atom)", "Releases feed (Atom)"),
    "commentaires": ("Commentaires", "Comments"),
    "commentaires_texte": ("Les commentaires sont des discussions GitHub, affichées par Giscus. En cliquant, votre navigateur contacte giscus.app et github.com ; il faut un compte GitHub pour écrire.",
                           "Comments are GitHub discussions, shown by Giscus. When you click, your browser contacts giscus.app and github.com; writing needs a GitHub account."),
    "commentaires_bouton": ("Afficher les commentaires", "Show comments"),
    "voir_source": ("Voir la source", "View source"),
    "modifier": ("Proposer une modification", "Suggest an edit"),
    "seulement_fr": ("Ce document n'existe qu'en français.", "This document is only available in French."),
    "filtre": ("Filtrer le tableau", "Filter the table"),
    "filtre_aide": ("Tapez un mot : seules les lignes qui le contiennent restent.", "Type a word: only matching rows stay."),
}


def t(cle: str, lang: str) -> str:
    return T[cle][0 if lang == "fr" else 1]


def charger_module(nom: str, fichier: str):
    spec = importlib.util.spec_from_file_location(nom, ICI / fichier)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def relatif(depuis: str, vers: str) -> str:
    """Lien relatif de la page `depuis` vers le fichier `vers` (chemins dans le site)."""
    base = os.path.dirname(depuis)
    cible, _, ancre = vers.partition("#")
    r = os.path.relpath(cible, base or ".").replace(os.sep, "/")
    if vers.endswith("/") and not r.endswith("/"):
        r += "/"
    return r + ("#" + ancre if ancre else "")


def lire_json(f) -> object:
    if not f:
        return None
    try:
        return json.loads(pathlib.Path(f).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def lire_jsonl(f: pathlib.Path) -> list[dict]:
    if not f.is_file():
        return []
    out = []
    for ligne in f.read_text(encoding="utf-8").splitlines():
        try:
            out.append(json.loads(ligne))
        except ValueError:
            continue
    return out


def taille(octets: int) -> str:
    if octets >= 1_000_000:
        return f"{octets / 1_000_000:.1f} Mo".replace(".", ",")
    return f"{max(1, round(octets / 1000))} Ko"


def taille_en(octets: int) -> str:
    return f"{octets / 1_000_000:.1f} MB" if octets >= 1_000_000 else f"{max(1, round(octets / 1000))} kB"


# ============================================================================ le site

class Site:
    def __init__(self, racine: pathlib.Path, sortie: pathlib.Path, depot: str, adresse: str,
                 donnees: pathlib.Path | None, releases: list | None, pulls: list | None, env=os.environ):
        self.racine, self.sortie, self.depot = racine, sortie, depot
        self.adresse = adresse if adresse.endswith("/") else adresse + "/"
        self.donnees = donnees
        self.releases = [r for r in (releases or []) if isinstance(r, dict) and not r.get("draft")]
        self.pulls = pulls if isinstance(pulls, list) else None
        self.contenu = json.loads((racine / "site" / "contenu.json").read_text(encoding="utf-8"))
        self.gh = f"https://github.com/{depot}"
        self.giscus = None
        if env.get("SITE_GISCUS_REPO_ID") and env.get("SITE_GISCUS_CATEGORIE_ID"):
            self.giscus = {"repo": depot, "repoId": env["SITE_GISCUS_REPO_ID"],
                           "categorie": env.get("SITE_GISCUS_CATEGORIE") or "Commentaires du site",
                           "categorieId": env["SITE_GISCUS_CATEGORIE_ID"]}
        inv = env.get("SITE_DISCORD_INVITATION", "").strip()
        self.discord_invitation = inv if re.fullmatch(r"https://(discord\.gg|discord\.com/invite)/[\w-]+", inv) else None
        did = env.get("SITE_DISCORD_ID", "").strip()
        self.discord_id = did if re.fullmatch(r"\d{15,22}", did) else None
        self.pages: list[str] = []          # pages HTML écrites par ce script (chemins dans le site)
        self.sitemap: list[tuple[str, str | None]] = []  # (chemin, chemin de l'autre langue)
        self.index_recherche = {"fr": [], "en": []}
        self.docs: dict[str, dict] = {}     # clé (docs/X sans .md ni .en) -> infos
        self.vitrine: dict | None = None    # manifest.json de la vitrine (lot 2), si publiée et conforme

    # ------------------------------------------------------------------ gabarit
    def ecrire(self, chemin: str, contenu: str | bytes) -> None:
        f = self.sortie / chemin
        f.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(contenu, bytes):
            f.write_bytes(contenu)
        else:
            f.write_text(contenu, encoding="utf-8")

    def page(self, lang: str, chemin: str, titre: str, description: str, corps: str, cle_nav: str = "",
             autre: str | None = None, commentaires: str | None = None, filtre: bool = False) -> None:
        """SI-2..9 : écrit une page complète. `chemin` est le chemin dans le site, `autre` celui
        de la même page dans l'autre langue."""
        r = lambda vers: relatif(chemin, vers)
        p = PREFIXE[lang]
        autre_lang = "en" if lang == "fr" else "fr"
        nav = "".join(
            f"<a href=\"{r(p + href)}\"{' aria-current=\"page\"' if cle == cle_nav else ''}>{E(fr if lang == 'fr' else en)}</a>"
            for cle, fr, en, href in NAV)
        alternes = ""
        if autre:
            alternes = (f"<link rel=\"alternate\" hreflang=\"{lang}\" href=\"{E(self.adresse + chemin)}\">"
                        f"<link rel=\"alternate\" hreflang=\"{autre_lang}\" href=\"{E(self.adresse + autre)}\">")
        bloc_com = self.bloc_commentaires(lang, commentaires) if commentaires else ""
        giscus_meta = ""
        if commentaires and self.giscus:
            giscus_meta = f"<meta name=\"partage:giscus\" content=\"{E(json.dumps(self.giscus, ensure_ascii=False))}\">"
        langue = (f"<a class=\"langue\" href=\"{r(autre)}\" hreflang=\"{autre_lang}\" lang=\"{autre_lang}\">{E(t('langue', lang))}</a>"
                  if autre else "")
        filtre_html = ""
        if filtre:
            filtre_html = (f"<div class=\"filtre\" hidden><label for=\"filtre\">{E(t('filtre', lang))}</label> "
                           f"<input id=\"filtre\" type=\"search\" data-filtre autocomplete=\"off\"> "
                           f"<span class=\"note\">{E(t('filtre_aide', lang))}</span> <output id=\"filtre-compte\" class=\"note\"></output></div>")
        texte = (
            "<!DOCTYPE html>\n"
            f"<html lang=\"{lang}\"><head><meta charset=\"utf-8\">"
            f"<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            f"<meta http-equiv=\"Content-Security-Policy\" content=\"{CSP}\">"
            f"<meta name=\"referrer\" content=\"strict-origin-when-cross-origin\">"
            f"<title>{E(titre)} · Partage P2P</title>"
            f"<meta name=\"description\" content=\"{E(description)}\">"
            f"<link rel=\"canonical\" href=\"{E(self.adresse + chemin)}\">{alternes}"
            f"<meta property=\"og:type\" content=\"website\"><meta property=\"og:site_name\" content=\"Partage P2P\">"
            f"<meta property=\"og:title\" content=\"{E(titre)}\"><meta property=\"og:description\" content=\"{E(description)}\">"
            f"<meta property=\"og:url\" content=\"{E(self.adresse + chemin)}\"><meta property=\"og:image\" content=\"{E(self.adresse)}assets/apercu.png\">"
            f"<meta property=\"og:locale\" content=\"{'fr_FR' if lang == 'fr' else 'en_US'}\"><meta name=\"twitter:card\" content=\"summary_large_image\">"
            f"<link rel=\"icon\" href=\"{r('assets/icone.svg')}\" type=\"image/svg+xml\">"
            f"<link rel=\"alternate\" type=\"application/atom+xml\" title=\"{E(t('flux', lang))}\" href=\"{r(p + 'versions.xml')}\">"
            f"<link rel=\"stylesheet\" href=\"{r('assets/site.css')}\">{giscus_meta}"
            f"<script src=\"{r('assets/site.js')}\" defer></script></head><body>"
            f"<a class=\"evitement\" href=\"#contenu\">{E(t('evitement', lang))}</a>"
            f"<header class=\"entete\"><a class=\"marque\" href=\"{r(p + 'index.html')}\"><img src=\"{r('assets/icone.svg')}\" alt=\"\" width=\"32\" height=\"32\">"
            f"<span>Partage P2P</span></a><nav aria-label=\"{'Navigation principale' if lang == 'fr' else 'Main navigation'}\">{nav}</nav>"
            f"<div class=\"outils\">{langue}<button type=\"button\" class=\"theme\" hidden aria-label=\"{E(t('theme', lang))}\" title=\"{E(t('theme', lang))}\"><svg viewBox=\"0 0 24 24\" width=\"20\" height=\"20\" aria-hidden=\"true\"><circle cx=\"12\" cy=\"12\" r=\"9\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"/><path d=\"M12 3a9 9 0 0 0 0 18z\" fill=\"currentColor\"/></svg></button></div></header>"
            f"<main id=\"contenu\" tabindex=\"-1\">{filtre_html}{corps}{bloc_com}</main>"
            f"<footer class=\"pied\"><p>{E(t('pied', lang))}</p><p>"
            f"<a href=\"{self.gh}\">{E(t('source', lang))}</a> · <a href=\"{self.gh}/security/advisories/new\">{E(t('securite', lang))}</a> · "
            f"<a href=\"{r(p + 'vie-privee.html')}\">{E(t('vie_privee', lang))}</a> · <a href=\"{r(p + 'versions.xml')}\">{E(t('flux', lang))}</a></p></footer>"
            "</body></html>\n")
        self.ecrire(chemin, texte)
        self.pages.append(chemin)
        self.sitemap.append((chemin, autre))

    def bloc_commentaires(self, lang: str, terme: str) -> str:
        """SI-38 : rien n'est chargé sans clic ; absent sans configuration."""
        if not self.giscus:
            return ""
        return (f"<section class=\"commentaires\" aria-labelledby=\"titre-commentaires\"><h2 id=\"titre-commentaires\">{E(t('commentaires', lang))}</h2>"
                f"<p class=\"note\">{E(t('commentaires_texte', lang))}</p>"
                f"<button type=\"button\" class=\"bouton charger-commentaires\" data-terme=\"{E(terme)}\" data-langue=\"{lang}\">{E(t('commentaires_bouton', lang))}</button>"
                f"<div class=\"giscus\"></div></section>")

    def deux(self, chemin_fr: str, fabrique, cle_nav: str = "", commentaires: str | None = None, filtre: bool = False) -> None:
        """Écrit une page dans les deux langues. fabrique(lang) -> (titre, description, corps)."""
        chemins = {"fr": chemin_fr, "en": "en/" + chemin_fr}
        for lang in LANGUES:
            titre, desc, corps = fabrique(lang)
            self.page(lang, chemins[lang], titre, desc, corps, cle_nav, chemins["en" if lang == "fr" else "fr"], commentaires, filtre)

    # ------------------------------------------------------------------ données vivantes
    def derniere_release(self) -> dict | None:
        """Celle à télécharger : la version finale la plus récente dès qu'il y en a une, sinon la dernière pré-version."""
        return next((r for r in self.releases if not r.get("prerelease") and not r.get("draft")), self.releases[0] if self.releases else None)

    def chiffres(self) -> dict:
        """SI-13 : chiffres calculés, jamais écrits à la main ; absents s'ils sont introuvables."""
        c: dict = {}
        try:
            vo = charger_module("verifier_origines", "verifier-origines.py")
            texte = charger_module("origines_familles", "origines_familles.py").assembler(str(self.racine))
            _, total = vo.comptes(texte)
            c["fonctions"], c["faites"] = total[0], total[1]
        except Exception:  # noqa: BLE001 - un chiffre absent ne doit jamais casser le site
            pass
        try:
            if (self.racine / ".github" / "scripts" / "reglages.py").resolve() == (ICI / "reglages.py").resolve():
                rg = charger_module("reglages_site", "reglages.py")
                del rg.COMPTES[:]
                rg.generer()
                c["reglages"] = rg.COMPTES[-1][2]
        except Exception:  # noqa: BLE001
            pass
        if self.donnees:
            hist = lire_jsonl(self.donnees / "interop" / "historique.jsonl")
            if hist:
                cases = [x for x in hist[-1].get("cases", []) if x.get("statut") in ("reussi", "reussi_relance", "echec")]
                c["interop"] = (sum(1 for x in cases if x["statut"] != "echec"), len(cases))
            repro = [e for e in lire_jsonl(self.donnees / "reproductible" / "historique.jsonl") if e.get("mode") == "release"]
            if repro:
                c["reproductible"] = (bool(repro[-1].get("reproductible")), repro[-1].get("tag", ""))
        r = self.derniere_release()
        if r:
            c["version"] = (r.get("name") or r.get("tag_name") or "", (r.get("published_at") or "")[:10], bool(r.get("prerelease")))
        return c

    # ------------------------------------------------------------------ documentation
    def sortie_doc(self, chemin_md: str) -> str:
        """docs/X.md -> docs/X.html ; docs/X.en.md -> en/docs/X.html ; README -> index."""
        anglais = chemin_md.endswith(".en.md")
        base = chemin_md[:-6] if anglais else chemin_md[:-3]
        if base.endswith("/README") or base == "README":
            base = base[:-6] + "index"
        return ("en/" if anglais else "") + base + ".html"

    def lien_doc(self, chemin_md: str | None, sortie: str, url: str, vers_en: bool = False) -> str:
        """Réécrit un lien d'un document du dépôt pour le site. vers_en : page anglaise produite
        depuis un document qui n'existe qu'en français ; ses liens visent alors les pages anglaises."""
        if re.match(r"^[a-z][a-z0-9+.-]*:", url, re.I) or url.startswith("//"):
            return url
        if url.startswith("#") or chemin_md is None:
            return url
        cible, _, ancre = url.partition("#")
        chemin = os.path.normpath(os.path.join(os.path.dirname(chemin_md), urllib.parse.unquote(cible))).replace(os.sep, "/")
        if chemin.startswith(".."):
            return url
        f = self.racine / chemin
        if f.is_dir():
            if (f / "README.md").is_file() and chemin.startswith("docs"):
                chemin = chemin + "/README.md"
            else:
                return f"{self.gh}/tree/main/{chemin}" + ("#" + ancre if ancre else "")
        if chemin.startswith("docs/") and chemin.endswith(".md"):
            if vers_en and not chemin.endswith(".en.md"):
                chemin = chemin[:-3] + ".en.md"
            return relatif(sortie, self.sortie_doc(chemin)) + ("#" + ancre if ancre else "")
        if chemin.startswith("docs/") and re.search(r"\.(png|jpe?g|svg|webp|gif)$", chemin, re.I):
            return relatif(sortie, chemin)
        return f"{self.gh}/blob/main/{chemin}" + ("#" + ancre if ancre else "")

    def convertir(self, md: str, chemin_md: str | None, sortie: str, vers_en: bool = False) -> tuple[str, Convertisseur]:
        c = Convertisseur(lien=lambda u: self.lien_doc(chemin_md, sortie, u, vers_en))
        return c.convertir(md), c

    def documentation(self) -> None:
        """SI-31, 33, 34 : chaque document de docs/ en HTML, FR et EN."""
        docs = self.racine / "docs"
        # docs/origines/<FAMILLE>.md : chaque famille d'ORIGINES.md, montrée à sa place dans la page ORIGINES
        tous = sorted(p.relative_to(self.racine).as_posix() for p in docs.rglob("*.md")
                      if not p.relative_to(self.racine).as_posix().startswith("docs/origines/"))
        cles: dict[str, dict] = {}
        for c in tous:
            cle = c[:-6] if c.endswith(".en.md") else c[:-3]
            cles.setdefault(cle, {})["en" if c.endswith(".en.md") else "fr"] = c
        # images et fichiers de données de docs/ copiés tels quels
        for f in docs.rglob("*"):
            if f.is_file() and f.suffix.lower() in (".png", ".jpg", ".jpeg", ".svg", ".webp", ".gif"):
                self.ecrire(f.relative_to(self.racine).as_posix(), f.read_bytes())
        for cle, versions in cles.items():
            source_fr = versions.get("fr") or versions["en"]
            sorties = {"fr": self.sortie_doc(cle + ".md"), "en": self.sortie_doc(cle + ".en.md")}
            infos = {}
            for lang in LANGUES:
                source = versions.get(lang) or source_fr
                sortie = sorties[lang]
                brut = (self.racine / source).read_text(encoding="utf-8")
                if source == "docs/ORIGINES.md":
                    brut = charger_module("origines_familles", "origines_familles.py").assembler(str(self.racine))
                meta, md = entete_yaml(brut)
                corps, conv = self.convertir(md, source, sortie, vers_en=lang == "en" and "en" not in versions)
                if cle == "docs/DEMARRER":
                    corps = self.illustrer_guide(corps, sortie, lang)
                titre = meta.get("titre") or next((txt for niv, txt, _ in conv.titres if niv == 1), None) or cle.split("/")[-1]
                if cle.startswith("docs/versions/v") and meta.get("titre"):
                    titre = cle.split("/")[-1].lstrip("v").replace("-build.", " build ") + " : " + meta["titre"]
                if not any(niv == 1 for niv, _, _ in conv.titres):
                    corps = f"<h1>{E(titre)}</h1>" + corps
                note = "" if lang in versions else f"<p class=\"note encadre\">{E(t('seulement_fr', lang))}</p>"
                outils = (f"<p class=\"outils-doc note\"><a href=\"{self.gh}/blob/main/{source}\">{E(t('voir_source', lang))}</a> · "
                          f"<a href=\"{self.gh}/edit/main/{source}\">{E(t('modifier', lang))}</a></p>")
                lignes_tableau = corps.count("<tr>")
                desc = extrait(texte_brut(md), 180)
                self.page(lang, sortie, titre, desc, f"<article class=\"doc\">{note}{corps}</article>{outils}", "documentation",
                          sorties["en" if lang == "fr" else "fr"], commentaires=cle, filtre=lignes_tableau > 25)
                infos[lang] = {"titre": titre, "sortie": sortie}
                # SI-34 : index de recherche, une entrée par section. L'annuaire des serveurs eMule
                # (adresses IP publiques, permises seulement dans son propre document) n'y entre pas.
                if not cle.endswith("serveurs-emule"):
                    self.indexer(lang, sortie, titre, md, conv)
            cles[cle]["infos"] = infos
        self.docs = cles

    def indexer(self, lang: str, sortie: str, titre: str, md: str, conv: Convertisseur) -> None:
        """Une entrée pour le document entier, puis une par section (titre, ancre, début du texte)."""
        u = sortie[len(PREFIXE[lang]):]
        self.index_recherche[lang].append({"t": titre, "u": u, "x": extrait(texte_brut(md), 300)})
        sections = re.split(r"^ {0,3}#{1,6}[ \t]+.*$", md, flags=re.M)[1:]
        for (niveau, nom, ancre), texte in zip(conv.titres, sections):
            if niveau == 1 and nom == titre:
                continue
            self.index_recherche[lang].append({"t": f"{titre} › {nom}", "u": f"{u}#{ancre}", "x": extrait(texte_brut(texte), 300)})

    def doc(self, depuis: str, lang: str, nom: str) -> str:
        """Lien de la page `depuis` vers le document docs/<nom> dans la langue de la page ;
        vers GitHub si le document n'existe pas (jamais de lien cassé)."""
        cible = ("en/" if lang == "en" else "") + f"docs/{nom}.html"
        if (self.sortie / cible).is_file():
            return relatif(depuis, cible)
        return f"{self.gh}/tree/main/docs"

    # ------------------------------------------------------------------ pages de la vitrine
    def c(self, obj, lang: str) -> str:
        if isinstance(obj, dict):
            return obj.get(lang) or obj.get("fr") or ""
        return obj or ""

    def accueil(self) -> None:
        ch = self.chiffres()
        a = self.contenu["accroche"]

        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            r = lambda v: relatif(p + "index.html", v)
            corps = [f"<section class=\"heros\"><h1>{E(self.c(a['titre'], lang))}</h1><p class=\"chapo\">{E(self.c(a['sous_titre'], lang))}</p>",
                     self.bouton_telecharger(lang, p + "index.html"),
                     "</section>"]
            # SI-13 chiffres vivants
            tuiles = []
            if "fonctions" in ch:
                tuiles.append((f"{ch['fonctions']}", "fonctions documentées" if fr else "documented features", self.doc(p + "index.html", lang, "ORIGINES")))
            if "reglages" in ch:
                tuiles.append((f"{ch['reglages']}", "réglages" if fr else "settings", self.doc(p + "index.html", lang, "REGLAGES")))
            if "interop" in ch:
                ok, n = ch["interop"]
                tuiles.append((f"{ok}/{n}", "cases d'interopérabilité réussies cette nuit" if fr else "interoperability cells passed tonight", r("interop/index.html")))
            if "reproductible" in ch:
                ok, tag = ch["reproductible"]
                tuiles.append(("oui" if ok and fr else "yes" if ok else "non" if fr else "no",
                               ("compilation reproductible, " if fr else "reproducible build, ") + tag, r("reproductible/index.html")))
            if "version" in ch:
                nom, date, pre = ch["version"]
                tuiles.append((date, ("dernière version" if fr else "latest version") + f" : {nom}" + (" (pré-version)" if pre and fr else " (pre-release)" if pre else ""), r(p + "nouveautes.html")))
            if tuiles:
                corps.append("<section aria-label=\"" + ("Chiffres" if fr else "Figures") + "\" class=\"chiffres\">" + "".join(
                    f"<a class=\"tuile\" href=\"{h}\"><strong>{E(v)}</strong><span>{E(l)}</span></a>" for v, l, h in tuiles) + "</section>")
            # SI-14 cartes par réseau
            corps.append(f"<h2>{'Réseaux' if fr else 'Networks'}</h2><div class=\"grille grille-4\">")
            for res in self.contenu["reseaux"]:
                nom = res.get("nom_en", res["nom"]) if not fr else res["nom"]
                corps.append(f"<div class=\"carte\"><h3>{E(nom)}</h3><p>{E(self.c(res['texte'], lang))}</p>"
                             f"<p><a href=\"{r(p + 'fonctions.html')}\">{'Toutes les fonctions' if fr else 'All features'}</a></p></div>")
            corps.append("</div>")
            # SI-15 galerie (lot 2) : affichée si des captures existent
            corps.append(self.galerie(lang, p + "index.html"))
            # SI-17 confiance
            corps.append(f"<h2>{'Pourquoi lui faire confiance' if fr else 'Why you can trust it'}</h2><div class=\"grille grille-4\">")
            for b in self.contenu["confiance"]:
                lien = b["lien"]
                href = self.doc(p + "index.html", lang, lien[5:-5]) if lien.startswith("docs/") else r(lien)
                corps.append(f"<a class=\"carte lien-carte\" href=\"{href}\"><h3>{E(self.c(b['titre'], lang))}</h3><p>{E(self.c(b['texte'], lang))}</p></a>")
            corps.append("</div>")
            # SI-18 contribuer
            corps.append(f"<section class=\"appel\"><h2>{'Envie de participer ?' if fr else 'Want to help?'}</h2><p>"
                         + ("Code, traduction, essais sur votre téléphone, documentation, idées : chaque aide compte."
                            if fr else "Code, translation, testing on your phone, documentation, ideas: every bit helps.")
                         + f"</p><p><a class=\"bouton\" href=\"{r(p + 'communaute.html')}\">{'Rejoindre la communauté' if fr else 'Join the community'}</a> "
                         f"<a class=\"bouton secondaire\" href=\"{self.doc(p + 'index.html', lang, 'CONTRIBUER')}\">{'Guide du contributeur' if fr else 'Contributor guide'}</a></p></section>")
            return ("Partage P2P" if fr else "Partage P2P", self.c(a["sous_titre"], lang), "".join(corps))
        self.deux("index.html", fab, "accueil", commentaires="accueil")

    def galerie(self, lang: str, chemin: str) -> str:
        """SI-15 : galerie de la vitrine (chaque écran en clair et en sombre, agrandissable, textes
        alternatifs FR et EN), puis la vidéo (SI-16). Sans vitrine, captures de assets/captures/ s'il y en a ;
        rien sinon."""
        if self.vitrine and self.vitrine.get("captures"):
            fr = lang == "fr"
            ecrans = list(dict.fromkeys(c["ecran"] for c in self.vitrine["captures"]))
            ordre = list(_vitrine.ECRANS)
            items = []
            for ecran in sorted(ecrans, key=lambda e: ordre.index(e) if e in ordre else len(ordre)):
                images = [self.capture(ecran, t, lang) for t in ("clair", "sombre")]
                images = [i for i in images if i]
                titre = _vitrine.ECRANS.get(ecran, (ecran, ecran))[0 if fr else 1]
                items.append(f"<figure><div class=\"paire\">{''.join(self.image_vitrine(i, lang, chemin) for i in images)}</div>"
                             f"<figcaption>{E(titre)}</figcaption></figure>")
            note = ("" if fr or any(c.get("langue") == "en" for c in self.vitrine["captures"])
                    else "<p class=\"note\">The app's interface is in French for now; an English translation is on its way.</p>")
            return (f"<h2>{'Captures' if fr else 'Screenshots'}</h2>{note}<p class=\"note\">"
                    + ("Prises par la CI sur un émulateur Android 17, en clair et en sombre. Touchez une image pour l'agrandir."
                       if fr else "Taken by the CI on an Android 17 emulator, light and dark. Tap an image to enlarge it.")
                    + f"</p><div class=\"galerie galerie-vitrine\">{''.join(items)}</div>" + self.video(lang, chemin))
        dossier = self.sortie / "assets" / "captures"
        images = sorted(dossier.glob("*.png")) if dossier.is_dir() else []
        if not images:
            return ""
        fr = lang == "fr"
        items = "".join(
            f"<figure><a href=\"{relatif(chemin, 'assets/captures/' + f.name)}\"><img src=\"{relatif(chemin, 'assets/captures/' + f.name)}\" "
            f"alt=\"{E(('Capture : ' if fr else 'Screenshot: ') + f.stem.replace('-', ' '))}\" loading=\"lazy\"></a>"
            f"<figcaption>{E(f.stem.replace('-', ' '))}</figcaption></figure>" for f in images)
        return f"<h2>{'Captures' if fr else 'Screenshots'}</h2><div class=\"galerie\">{items}</div>"

    def actifs(self, r: dict) -> list[dict]:
        return [a for a in r.get("assets", []) if isinstance(a, dict) and a.get("name")]

    def recommande(self, r: dict) -> dict | None:
        for a in self.actifs(r):
            if a["name"].endswith("-arm64-v8a.apk"):
                return a
        return None

    def bouton_telecharger(self, lang: str, chemin: str) -> str:
        """SI-12 : bouton vers l'APK recommandé ; repli sur la page des releases (SI-24)."""
        fr = lang == "fr"
        r = self.derniere_release()
        a = self.recommande(r) if r else None
        page = relatif(chemin, PREFIXE[lang] + "telecharger.html")
        if not a:
            return (f"<p><a class=\"bouton grand\" href=\"{self.gh}/releases\">{'Télécharger' if fr else 'Download'}</a> "
                    f"<a class=\"bouton secondaire\" href=\"{page}\">{'Vérifier un APK' if fr else 'Verify an APK'}</a></p>")
        pre = (" <span class=\"etiquette\">" + ("pré-version" if fr else "pre-release") + "</span>") if r.get("prerelease") else ""
        t_ = taille(a.get("size", 0)) if fr else taille_en(a.get("size", 0))
        return (f"<p><a class=\"bouton grand\" href=\"{E(a.get('browser_download_url', ''))}\">{'Télécharger' if fr else 'Download'} "
                f"<small>{E(r.get('name') or r.get('tag_name', ''))} · arm64-v8a · {t_}</small></a>{pre} "
                f"<a class=\"bouton secondaire\" href=\"{page}\">{'Autres fichiers et vérification' if fr else 'Other files and verification'}</a></p>"
                f"<p class=\"note\">{'Android 9 ou plus récent. Pour presque tous les téléphones récents.' if fr else 'Android 9 or newer. For almost all recent phones.'}</p>")

    def empreinte_certificat(self) -> str | None:
        f = self.racine / "docs" / "REPRODUCTIBLE.md"
        if f.is_file():
            m = re.search(r"AllowedAPKSigningKeys:\s*([0-9a-f]{64})", f.read_text(encoding="utf-8"))
            if m:
                return m.group(1)
        return None

    def telecharger(self) -> None:
        """SI-19..21, SI-24."""
        cert = self.empreinte_certificat()

        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            ch = p + "telecharger.html"
            r = self.derniere_release()
            corps = [f"<h1>{'Télécharger et vérifier' if fr else 'Download and verify'}</h1>", self.bouton_telecharger(lang, ch)]
            if r:
                lignes = []
                # PF-A15 : « -debug.apk » d'abord (son nom contient aussi l'architecture).
                aides = {"-debug.apk": ("version de débogage, pour le diagnostic, plus lourde : prenez plutôt le fichier sans « -debug »",
                                        "debug build, for diagnostics, larger: prefer the file without “-debug”"),
                         "arm64-v8a": ("presque tous les téléphones récents (conseillé)", "almost all recent phones (recommended)"),
                         "armeabi-v7a": ("anciens téléphones 32 bits", "older 32-bit phones"),
                         "x86_64": ("émulateurs et Chromebook", "emulators and Chromebooks"),
                         "universal": ("toutes les architectures, plus lourd", "every architecture, larger"),
                         "reproduction.zip": ("kit pour recompiler cette version", "kit to rebuild this version"),
                         "sbom.cdx.json": ("liste des composants (SBOM CycloneDX)", "component list (CycloneDX SBOM)"),
                         "ExtensionRAR": ("extension facultative pour ouvrir les archives RAR", "optional extension to open RAR archives")}
                for a in self.actifs(r):
                    aide = next((v for k, v in aides.items() if k in a["name"]), ("", ""))
                    emp = (a.get("digest") or "").removeprefix("sha256:")
                    lignes.append(f"<tr><td><a href=\"{E(a.get('browser_download_url', ''))}\">{E(a['name'])}</a><br><span class=\"note\">{E(aide[0 if fr else 1])}</span></td>"
                                  f"<td>{E(taille(a.get('size', 0)) if fr else taille_en(a.get('size', 0)))}</td>"
                                  f"<td><code class=\"empreinte\">{E(emp) if emp else '—'}</code></td></tr>")
                date = (r.get("published_at") or "")[:10]
                corps.append(f"<h2>{E(r.get('name') or r.get('tag_name', ''))} <span class=\"note\">{E(date)}</span></h2>"
                             f"<div class=\"tableau\"><table><thead><tr><th scope=\"col\">{'Fichier' if fr else 'File'}</th><th scope=\"col\">{'Taille' if fr else 'Size'}</th>"
                             f"<th scope=\"col\">SHA-256</th></tr></thead><tbody>{''.join(lignes)}</tbody></table></div>"
                             f"<p><a href=\"{E(r.get('html_url') or self.gh + '/releases')}\">{'Page de la version sur GitHub' if fr else 'Release page on GitHub'}</a> · "
                             f"<a href=\"{relatif(ch, p + 'versions.html')}\">{'Toutes les versions' if fr else 'All versions'}</a></p>")
            else:
                corps.append(f"<p>{'La liste des fichiers est sur' if fr else 'The files are listed on'} <a href=\"{self.gh}/releases\">GitHub Releases</a>.</p>")
            nom = (self.recommande(r) or {}).get("name") if r else None
            nom = nom or "PartageP2P-<version>-arm64-v8a.apk"
            tag = (r or {}).get("tag_name") or "<étiquette>"
            n = E(nom)
            corps.append(f"<h2>{'Vérifier le fichier' if fr else 'Verify the file'}</h2><ol class=\"etapes\">"
                         f"<li><strong>{'Empreinte SHA-256' if fr else 'SHA-256 checksum'}</strong> : "
                         + ("comparez le résultat avec la colonne SHA-256 ci-dessus." if fr else "compare the result with the SHA-256 column above.")
                         + f"<pre><code># Linux\nsha256sum {n}\n# Mac\nshasum -a 256 {n}\n# Windows (PowerShell)\nGet-FileHash {n} -Algorithm SHA256\n# Windows (cmd)\ncertutil -hashfile {n} SHA256</code></pre></li>")
            if cert:
                corps.append(f"<li><strong>{'Signature' if fr else 'Signature'}</strong> : "
                             + ("toutes les versions sont signées par la même clé. L'outil apksigner du SDK Android doit afficher cette empreinte de certificat :"
                                if fr else "every version is signed with the same key. The Android SDK apksigner tool must show this certificate digest:")
                             + f"<pre><code>apksigner verify --print-certs {n}\n# Signer #1 certificate SHA-256 digest: {cert}</code></pre>"
                             + ("Sur le téléphone, l'appli libre AppVerifier vérifie la même chose : nom du paquet <code>fr.lillite.partage</code> et cette empreinte."
                                if fr else "On the phone, the free AppVerifier app checks the same thing: package name <code>fr.lillite.partage</code> and this digest.")
                             + "</li>")
            corps.append(f"<li><strong>{'Attestation GitHub' if fr else 'GitHub attestation'}</strong> : "
                         + ("prouve que le fichier a été produit par les robots publics de ce dépôt, depuis un commit précis."
                            if fr else "proves the file was produced by this repository's public robots, from a specific commit.")
                         + f"<pre><code>gh attestation verify {n} --repo {E(self.depot)}</code></pre></li>"
                         f"<li><strong>{'Recompilation reproductible' if fr else 'Reproducible rebuild'}</strong> : "
                         + ("recompilez la version vous-même (Docker suffit) et comparez-la au bit près, signature mise à part."
                            if fr else "rebuild the version yourself (Docker is enough) and compare it bit for bit, signature aside.")
                         + f"<pre><code>git clone {self.gh}.git\ncd {E(self.depot.split('/')[-1])}\nscripts/verifier-reproductible.sh {E(tag)}</code></pre>"
                         + f"<a href=\"{self.doc(ch, lang, 'REPRODUCTIBLE')}\">{'Détails' if fr else 'Details'}</a> · "
                         f"<a href=\"{relatif(ch, 'reproductible/index.html')}\">{'Résultats des robots' if fr else 'Robot results'}</a></li></ol>")
            corps.append(f"<h2>{'Configuration requise' if fr else 'Requirements'}</h2><ul><li>{'Android 9 (API 28) ou plus récent' if fr else 'Android 9 (API 28) or newer'}</li>"
                         f"<li>{'Processeur arm64-v8a, armeabi-v7a ou x86_64' if fr else 'arm64-v8a, armeabi-v7a or x86_64 processor'}</li>"
                         f"<li>{'Installation hors magasin : autoriser l’installation depuis le navigateur ou le gestionnaire de fichiers. Les mises à jour suivantes se font ensuite dans l’appli, signature vérifiée.' if fr else 'Installation outside a store: allow installs from the browser or file manager. Later updates then happen inside the app, signature checked.'}</li></ul>")
            return ("Télécharger" if fr else "Download",
                    "Dernière version de Partage P2P, empreintes SHA-256 et vérification pas à pas." if fr else "Latest Partage P2P version, SHA-256 checksums and step-by-step verification.",
                    "".join(corps))
        self.deux("telecharger.html", fab, "telecharger")

    def lien_note(self, url: str) -> str:
        """Liens des notes de release : relatifs -> fichier du dépôt sur GitHub (jamais cassés)."""
        if re.match(r"^[a-z][a-z0-9+.-]*:", url, re.I) or url.startswith(("//", "#")):
            return url
        return f"{self.gh}/blob/main/" + url.lstrip("./")

    def notes_html(self, corps_md: str, chemin: str, budget: int = NOTES_MAX, url: str = "", lang: str = "fr") -> str:
        """SI-47 : notes d'une release. Images remplacées par des liens (aucune ressource externe),
        notes trop longues coupées à une ligne entière avec un lien vers la suite (poids SI-10)."""
        def rendre(md):
            c = Convertisseur(lien=self.lien_note, image=self.lien_note)
            h = c.convertir(md)
            return re.sub(r"<img src=\"([^\"]*)\" alt=\"([^\"]*)\" loading=\"lazy\">",
                          lambda m: f"<a href=\"{m.group(1)}\">{m.group(2) or 'image'}</a>", h)
        md = corps_md or ""
        h = rendre(md)
        coupe = False
        while len(h.encode("utf-8")) > budget and len(md) > 200:
            md = md[:max(100, len(md) * budget // len(h.encode("utf-8")) - 200)]
            md = md[:md.rfind("\n")] if "\n" in md else md
            h = rendre(md)
            coupe = True
        if coupe:
            h += (f"<p><a href=\"{E(url or self.gh + '/releases')}\">"
                  + ("Suite des notes sur GitHub" if lang == "fr" else "Rest of the notes on GitHub") + "</a></p>")
        return h

    def versions(self) -> None:
        """SI-22 (toutes les versions) et SI-47 (nouveautés)."""
        def fab_liste(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            lignes = []
            for r in self.releases:
                lignes.append(f"<tr><td>{E((r.get('published_at') or '')[:10])}</td><td><a href=\"{E(r.get('html_url') or '')}\">{E(r.get('name') or r.get('tag_name', ''))}</a></td>"
                              f"<td>{'pré-version' if r.get('prerelease') and fr else 'pre-release' if r.get('prerelease') else ('version' if fr else 'release')}</td></tr>")
            hist = self.doc(p + "versions.html", lang, "versions/index")
            corps = (f"<h1>{'Toutes les versions' if fr else 'All versions'}</h1>"
                     f"<p><a href=\"{relatif(p + 'versions.html', p + 'nouveautes.html')}\">{'Nouveautés des dernières versions' if fr else 'What is new in the latest versions'}</a> · "
                     f"<a href=\"{hist}\">{'Historique des premières versions' if fr else 'Early version history'}</a> · <a href=\"{relatif(p + 'versions.html', p + 'versions.xml')}\">Atom</a></p>")
            if lignes:
                corps += (f"<div class=\"tableau\"><table><thead><tr><th scope=\"col\">Date</th><th scope=\"col\">Version</th><th scope=\"col\">Type</th></tr></thead>"
                          f"<tbody>{''.join(lignes)}</tbody></table></div>")
            else:
                corps += f"<p><a href=\"{self.gh}/releases\">GitHub Releases</a></p>"
            return ("Versions", "Toutes les versions publiées de Partage P2P." if fr else "Every published Partage P2P version.", corps)

        def fab_nouv(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            corps = [f"<h1>{'Nouveautés' if fr else 'What is new'}</h1>"]
            for r in self.releases[:3]:
                corps.append(f"<article class=\"carte\"><h2><a href=\"{E(r.get('html_url') or '')}\">{E(r.get('name') or r.get('tag_name', ''))}</a> "
                             f"<span class=\"note\">{E((r.get('published_at') or '')[:10])}</span></h2>{self.notes_html(r.get('body') or '', p + 'nouveautes.html', url=r.get('html_url') or '', lang=lang)}</article>")
            if not self.releases:
                corps.append(f"<p><a href=\"{self.gh}/releases\">GitHub Releases</a></p>")
            corps.append(f"<p><a href=\"{relatif(p + 'nouveautes.html', p + 'versions.html')}\">{'Toutes les versions' if fr else 'All versions'}</a></p>")
            return ("Nouveautés" if fr else "What is new", "Notes des dernières versions." if fr else "Notes of the latest versions.", "".join(corps))
        self.deux("versions.html", fab_liste, "telecharger")
        self.deux("nouveautes.html", fab_nouv, "telecharger")

    def flux_atom(self) -> None:
        """SI-23 : flux Atom des versions, FR et EN (le texte des notes est déjà bilingue)."""
        for lang in LANGUES:
            fr = lang == "fr"
            chemin = PREFIXE[lang] + "versions.xml"
            ns = "http://www.w3.org/2005/Atom"
            ET.register_namespace("", ns)
            racine = ET.Element(f"{{{ns}}}feed", {"xml:lang": lang})
            ET.SubElement(racine, f"{{{ns}}}title").text = "Partage P2P : versions" if fr else "Partage P2P: releases"
            ET.SubElement(racine, f"{{{ns}}}id").text = self.adresse + chemin
            ET.SubElement(racine, f"{{{ns}}}link", {"rel": "self", "href": self.adresse + chemin})
            ET.SubElement(racine, f"{{{ns}}}link", {"href": self.adresse + PREFIXE[lang] + "nouveautes.html"})
            maj = (self.releases[0].get("published_at") if self.releases else None) or "2026-12-01T00:00:00Z"
            ET.SubElement(racine, f"{{{ns}}}updated").text = maj
            auteur = ET.SubElement(racine, f"{{{ns}}}author")
            ET.SubElement(auteur, f"{{{ns}}}name").text = "Partage P2P"
            for r in self.releases[:30]:
                e = ET.SubElement(racine, f"{{{ns}}}entry")
                ET.SubElement(e, f"{{{ns}}}title").text = r.get("name") or r.get("tag_name", "")
                ET.SubElement(e, f"{{{ns}}}id").text = r.get("html_url") or f"{self.gh}/releases/tag/{r.get('tag_name', '')}"
                ET.SubElement(e, f"{{{ns}}}link", {"href": r.get("html_url") or self.gh + "/releases"})
                ET.SubElement(e, f"{{{ns}}}updated").text = r.get("published_at") or maj
                ET.SubElement(e, f"{{{ns}}}content", {"type": "html"}).text = self.notes_html(r.get("body") or "", chemin)
            texte = ET.tostring(racine, encoding="unicode", xml_declaration=False)
            self.ecrire(chemin, "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" + texte + "\n")

    def fonctions(self) -> None:
        """SI-25..27 : la carte des fonctions, puis les liens vers origines, projets et réglages."""
        ch = self.chiffres()

        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            chemin = p + "fonctions.html"
            source = "docs/FONCTIONS.md" if fr or not (self.racine / "docs/FONCTIONS.en.md").is_file() else "docs/FONCTIONS.en.md"
            _, md = entete_yaml((self.racine / source).read_text(encoding="utf-8"))
            corps, _ = self.convertir(md, source, chemin)
            liens = []
            for nom_doc, fr_t, en_t in (("ORIGINES", "Origine de chaque fonction", "Origin of every feature"),
                                        ("PROJETS", "Projets et bibliothèques utilisés", "Projects and libraries used"),
                                        ("REGLAGES", "Tous les réglages", "Every setting")):
                liens.append(f"<a class=\"carte lien-carte\" href=\"{self.doc(chemin, lang, nom_doc)}\"><h3>{E(fr_t if fr else en_t)}</h3></a>")
            entete = ""
            if "fonctions" in ch:
                entete = (f"<p class=\"chapo\">{ch['fonctions']} {'fonctions documentées, dont' if fr else 'documented features, of which'} "
                          f"{ch['faites']} {'faites' if fr else 'done'}.</p>")
            return ("Fonctions" if fr else "Features",
                    "Toutes les fonctions de Partage P2P, réseau par réseau, et leur origine." if fr else "Every Partage P2P feature, network by network, and its origin.",
                    entete + f"<div class=\"grille\">{''.join(liens)}</div><article class=\"doc\">{corps}</article>")
        self.deux("fonctions.html", fab, "fonctions", commentaires="fonctions", filtre=True)

    def preuves(self) -> None:
        """SI-28 : les trois tableaux existants et les contrôles de sécurité."""
        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            c = p + "preuves.html"
            cartes = [
                ("interop/index.html", "Interopérabilité", "Interoperability",
                 "Chaque nuit, échanges réels avec qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI et i2psnark.",
                 "Every night, real exchanges with qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI and i2psnark."),
                ("performances/index.html", "Performances", "Performance",
                 "Démarrage, fluidité, mémoire, débits et taille de l'APK, version par version.",
                 "Startup, smoothness, memory, throughput and APK size, version by version."),
                ("reproductible/index.html", "Compilations reproductibles", "Reproducible builds",
                 "Chaque APK publié est recompilé et comparé au bit près.", "Every published APK is rebuilt and compared bit for bit."),
                (f"{self.gh}/security/code-scanning", "Analyse de sécurité", "Security analysis",
                 "Résultats publics de CodeQL et des autres analyseurs du dépôt.", "Public results of CodeQL and the repository's other analysers."),
                (f"https://scorecard.dev/viewer/?uri=github.com/{self.depot}", "Score OpenSSF", "OpenSSF Scorecard",
                 "Note publique des bonnes pratiques de sécurité du dépôt.", "Public rating of the repository's security practices."),
                ("doc:ROBOTS", "Tous les robots", "Every robot",
                 "Ce que vérifie chaque robot du dépôt, à chaque PR et chaque nuit.", "What each repository robot checks, on every PR and every night."),
            ]
            html_c = "".join(
                f"<a class=\"carte lien-carte\" href=\"{E(h if h.startswith('http') else self.doc(c, lang, h[4:]) if h.startswith('doc:') else relatif(c, h))}\"><h2>{E(tf if fr else te)}</h2><p>{E(df if fr else de)}</p></a>"
                for h, tf, te, df, de in cartes)
            return ("Preuves" if fr else "Evidence",
                    "Les preuves publiques de Partage P2P, mises à jour automatiquement." if fr else "Public, automatically updated evidence.",
                    f"<h1>{'Preuves publiques' if fr else 'Public evidence'}</h1><p class=\"chapo\">"
                    + ("Ce que fait vraiment l'appli, mesuré par les robots et non affirmé." if fr else "What the app really does, measured by robots rather than claimed.")
                    + f"</p><div class=\"grille\">{html_c}</div>")
        self.deux("preuves.html", fab, "preuves")

    def documentation_index(self) -> None:
        """SI-32 (par public) et SI-34 (recherche locale)."""
        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            c = p + "documentation.html"
            corps = [f"<h1>Documentation</h1>",
                     f"<form class=\"recherche\" role=\"search\" hidden data-index=\"{relatif(c, p + 'recherche.json')}\" data-racine=\"./\">"
                     f"<label for=\"recherche\">{'Chercher dans toute la documentation' if fr else 'Search the whole documentation'}</label> "
                     f"<input id=\"recherche\" type=\"search\" autocomplete=\"off\"><output id=\"recherche-compte\" class=\"note\"></output><ol id=\"resultats\"></ol></form>"
                     f"<noscript><p class=\"note\">{'La recherche demande JavaScript ; tous les documents sont listés ci-dessous.' if fr else 'Search needs JavaScript; every document is listed below.'}</p></noscript>"]
            vus = set()
            corps.append("<div class=\"grille\">")
            for public_fr, public_en, liste in PUBLICS:
                items = []
                for nom in liste:
                    cle = "docs/" + nom
                    info = self.docs.get(cle, {}).get("infos", {}).get(lang)
                    if info:
                        vus.add(cle)
                        items.append(f"<li><a href=\"{relatif(c, info['sortie'])}\">{E(info['titre'])}</a></li>")
                corps.append(f"<div class=\"carte\"><h2>{E(public_fr if fr else public_en)}</h2><ul>{''.join(items)}</ul></div>")
            corps.append("</div>")
            corps.append(f"<h2>{'Tous les documents' if fr else 'Every document'}</h2>")
            groupes: dict[str, list[str]] = {}
            for cle, v in sorted(self.docs.items()):
                info = v.get("infos", {}).get(lang)
                if not info:
                    continue
                dossier = os.path.dirname(cle)[len("docs"):].strip("/") or ("général" if fr else "general")
                groupes.setdefault(dossier, []).append(f"<li><a href=\"{relatif(c, info['sortie'])}\">{E(info['titre'])}</a></li>")
            for dossier, items in groupes.items():
                corps.append(f"<details{' open' if dossier in ('général', 'general') else ''}><summary>{E(dossier)} ({len(items)})</summary><ul>{''.join(items)}</ul></details>")
            return ("Documentation", "Toute la documentation de Partage P2P : utilisateurs, contributeurs, experts." if fr
                    else "All Partage P2P documentation: users, contributors, experts.", "".join(corps))
        self.deux("documentation.html", fab, "documentation")
        for lang in LANGUES:
            self.ecrire(PREFIXE[lang] + "recherche.json", json.dumps(self.index_recherche[lang], ensure_ascii=False, separators=(",", ":")))

    def communaute(self) -> None:
        """SI-37, 39, 40, 41."""
        modeles = self.racine / ".github" / "ISSUE_TEMPLATE"
        presents = sorted(f.name for f in modeles.glob("*.yml") if f.name != "config.yml") if modeles.is_dir() else []
        soutien = self.financement()

        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            c = p + "communaute.html"
            corps = [f"<h1>{'Communauté' if fr else 'Community'}</h1><p class=\"chapo\">"
                     + ("Posez vos questions, signalez un problème, proposez une idée ou participez au code."
                        if fr else "Ask questions, report a problem, suggest an idea or help with the code.") + "</p><div class=\"grille\">"]
            corps.append(f"<div class=\"carte\"><h2>{'Discussions' if fr else 'Discussions'}</h2><p>"
                         + ("Le lieu de référence pour les questions, les idées et l'entraide, gardé pour toujours et lisible sans compte."
                            if fr else "The reference place for questions, ideas and help, kept forever and readable without an account.")
                         + f"</p><p><a class=\"bouton\" href=\"{self.gh}/discussions\">{'Ouvrir les discussions' if fr else 'Open discussions'}</a></p></div>")
            # SI-59 : règles de la communauté (Discord, Discussions, tickets, commentaires)
            corps.append(f"<div class=\"carte\"><h2>{'Règles de la communauté' if fr else 'Community rules'}</h2><p>"
                         + ("On parle du développement de l'appli. Aucun lien ni aucune demande de contenu protégé, aucun nom de tracker privé, "
                            "aucune passkey ni donnée personnelle, seulement des fichiers libres pour les tests, ni invitation vers un autre serveur, ni publicité, "
                            "respect de chacun."
                            if fr else "We talk about developing the app. No link to or request for protected content, no private tracker name, "
                            "no passkey or personal data, only free files for tests, no invitation to another server, no advertising, "
                            "respect for everyone.")
                         + f"</p><p><a class=\"bouton secondaire\" href=\"{self.doc(c, lang, 'COMMUNAUTE')}\">{'Lire les règles' if fr else 'Read the rules'}</a></p></div>")
            if self.discord_invitation:
                widget = ""
                if self.discord_id:
                    widget = (f"<p class=\"note\">{'Le widget est fourni par Discord : en cliquant, votre navigateur contacte discord.com.' if fr else 'The widget is provided by Discord: when you click, your browser contacts discord.com.'}</p>"
                              f"<button type=\"button\" class=\"bouton secondaire charger-discord\" data-id=\"{E(self.discord_id)}\">"
                              f"{'Voir qui est en ligne' if fr else 'See who is online'}</button><div class=\"discord-widget\"></div>")
                corps.append(f"<div class=\"carte\"><h2>Discord</h2><p>"
                             + ("Discussion en direct sur le développement de l'appli. Règles : on parle du code et de l'appli ; aucun lien ni aucune demande de contenu protégé ; aucun nom de tracker privé ; aucune donnée personnelle."
                                if fr else "Live chat about the app's development. Rules: we talk about the code and the app; no link to or request for protected content; no private tracker name; no personal data.")
                             + f"</p><p><a class=\"bouton\" href=\"{E(self.discord_invitation)}\" rel=\"noopener\">{'Rejoindre le serveur' if fr else 'Join the server'}</a></p>{widget}</div>")
            corps.append(f"<div class=\"carte\"><h2>{'Contribuer' if fr else 'Contribute'}</h2><p>"
                         + ("Code, tests, documentation : le guide explique comment compiler, tester et proposer une modification."
                            if fr else "Code, tests, documentation: the guide explains how to build, test and propose a change.")
                         + f"</p><p><a class=\"bouton\" href=\"{self.doc(c, lang, 'CONTRIBUER')}\">{'Guide du contributeur' if fr else 'Contributor guide'}</a> "
                         f"<a class=\"bouton secondaire\" href=\"{self.gh}/issues?q=is%3Aissue+is%3Aopen\">{'Tickets ouverts' if fr else 'Open issues'}</a></p></div>")
            if soutien:
                liens = " ".join(f"<a class=\"bouton\" href=\"{E(u)}\" rel=\"noopener\">{E(n)}</a>" for n, u in soutien)
                corps.append(f"<div class=\"carte\"><h2>{'Soutenir le projet' if fr else 'Support the project'}</h2><p>"
                             + ("Le projet est gratuit et sans publicité ; un soutien aide à y consacrer du temps." if fr
                                else "The project is free and ad-free; support helps spend time on it.") + f"</p><p>{liens}</p></div>")
            corps.append("</div>")
            # SI-39 formulaires
            boutons = []
            for f in presents:
                fr_l, en_l = FORMULAIRES.get(f, (f[:-4].split("-", 1)[-1].replace("-", " ").capitalize(),) * 2)
                boutons.append(f"<a class=\"bouton secondaire\" href=\"{self.gh}/issues/new?template={urllib.parse.quote(f)}\">{E(fr_l if fr else en_l)}</a>")
            corps.append(f"<h2>{'Ouvrir un ticket' if fr else 'Open an issue'}</h2><p>"
                         + ("Chaque bouton ouvre le bon formulaire sur GitHub, déjà prêt à remplir." if fr else "Each button opens the right form on GitHub, ready to fill in.")
                         + f"</p><p class=\"boutons\">{' '.join(boutons)}</p>"
                         f"<p class=\"encadre\">{'Une faille de sécurité ne se signale jamais dans un ticket public :' if fr else 'Never report a security flaw in a public issue:'} "
                         f"<a href=\"{self.gh}/security/advisories/new\">{'signalement privé' if fr else 'private report'}</a>.</p>")
            return ("Communauté" if fr else "Community",
                    "Discussions, Discord, tickets et contribution à Partage P2P." if fr else "Discussions, Discord, issues and contributing to Partage P2P.",
                    "".join(corps))
        self.deux("communaute.html", fab, "communaute", commentaires="communaute")

    def financement(self) -> list[tuple[str, str]]:
        """SI-41 : liens de .github/FUNDING.yml (format GitHub), vide si le fichier n'existe pas."""
        f = self.racine / ".github" / "FUNDING.yml"
        if not f.is_file():
            return []
        modeles = {"github": "https://github.com/sponsors/{}", "liberapay": "https://liberapay.com/{}",
                   "open_collective": "https://opencollective.com/{}", "ko_fi": "https://ko-fi.com/{}",
                   "patreon": "https://www.patreon.com/{}", "buy_me_a_coffee": "https://buymeacoffee.com/{}",
                   "polar": "https://polar.sh/{}", "thanks_dev": "https://thanks.dev/{}"}
        noms = {"github": "GitHub Sponsors", "liberapay": "Liberapay", "open_collective": "Open Collective", "ko_fi": "Ko-fi",
                "patreon": "Patreon", "buy_me_a_coffee": "Buy Me a Coffee", "polar": "Polar", "thanks_dev": "thanks.dev"}
        out = []
        for ligne in f.read_text(encoding="utf-8").splitlines():
            ligne = ligne.split("#", 1)[0].strip()
            cle, _, val = ligne.partition(":")
            cle, val = cle.strip(), val.strip()
            if not val:
                continue
            valeurs = [v.strip().strip("'\"") for v in val.strip("[]").split(",") if v.strip()]
            for v in valeurs:
                if cle == "custom":
                    if v.startswith("https://"):
                        out.append((urllib.parse.urlparse(v).netloc, v))
                elif cle in modeles and re.fullmatch(r"[\w.-]+", v):
                    out.append((noms[cle], modeles[cle].format(v)))
        return out

    def feuille_de_route(self) -> None:
        """SI-43 (frise dessinée) et SI-44 (travaux en cours lus dans l'API)."""
        fdr = self.contenu["feuille_de_route"]

        def frise(lang):
            fr = lang == "fr"
            colonnes = [("en_cours", "En cours", "In progress", "c1"), ("ensuite", "Ensuite", "Next", "c2"), ("plus_tard", "Plus tard", "Later", "c3")]
            larg, col_l, haut_l = 960, 300, 44
            n = max(len(fdr[k]) for k, *_ in colonnes)
            haut = 70 + n * (haut_l + 10)
            parts = [f"<svg class=\"frise-route\" viewBox=\"0 0 {larg} {haut}\" role=\"img\" aria-labelledby=\"frise-titre\">"
                     f"<title id=\"frise-titre\">{'Feuille de route : en cours, ensuite, plus tard' if fr else 'Roadmap: in progress, next, later'}</title>"
                     f"<line x1=\"20\" y1=\"40\" x2=\"{larg - 20}\" y2=\"40\" class=\"axe\"/>"
                     f"<polygon points=\"{larg - 20},34 {larg - 8},40 {larg - 20},46\" class=\"fleche\"/>"]
            for k, (cle, tfr, ten, cls) in enumerate(colonnes):
                x = 20 + k * (col_l + 20)
                parts.append(f"<circle cx=\"{x + 10}\" cy=\"40\" r=\"8\" class=\"{cls}\"/><text x=\"{x + 26}\" y=\"28\" class=\"etape\">{E(tfr if fr else ten)}</text>")
                for j, item in enumerate(fdr[cle]):
                    y = 60 + j * (haut_l + 10)
                    texte = self.c(item, lang)
                    lignes = couper(texte, 38)
                    parts.append(f"<rect x=\"{x}\" y=\"{y}\" width=\"{col_l}\" height=\"{haut_l}\" rx=\"8\" class=\"boite {cls}\"/>")
                    for m, l in enumerate(lignes[:2]):
                        parts.append(f"<text x=\"{x + 12}\" y=\"{y + (19 if len(lignes) > 1 else 27) + m * 16}\" class=\"texte\">{E(l)}</text>")
            parts.append("</svg>")
            return "".join(parts)

        def fab(lang):
            fr = lang == "fr"
            corps = [f"<h1>{'Feuille de route' if fr else 'Roadmap'}</h1><p class=\"chapo\">"
                     + ("Les chantiers avancent dans cet ordre : eMule et BitTorrent d'abord, jusqu'à ce qu'ils soient parfaits, puis les autres réseaux."
                        if fr else "Work goes in this order: eMule and BitTorrent first, until they are perfect, then the other networks.") + "</p>",
                     f"<div class=\"carte\">{frise(lang)}</div>"]
            corps.append(f"<details><summary>{'Version texte de la frise' if fr else 'Text version of the timeline'}</summary>")
            for cle, tfr, ten in (("en_cours", "En cours", "In progress"), ("ensuite", "Ensuite", "Next"), ("plus_tard", "Plus tard", "Later")):
                corps.append(f"<h2>{E(tfr if fr else ten)}</h2><ul>" + "".join(f"<li>{E(self.c(i, lang))}</li>" for i in fdr[cle]) + "</ul>")
            corps.append("</details>")
            if self.pulls is not None:
                # Seulement les branches du dépôt lui-même (jamais un fork : un inconnu ne doit ni
                # afficher son texte sur le site, ni bloquer la publication par un titre refusé).
                ouvertes = [p for p in self.pulls if isinstance(p, dict)
                            and not str((p.get("user") or {}).get("login", "")).startswith("dependabot")
                            and ((p.get("head") or {}).get("repo") or {}).get("full_name") == self.depot]
                corps.append(f"<h2>{'Travaux en cours sur GitHub' if fr else 'Work in progress on GitHub'} ({len(ouvertes)})</h2>")
                if ouvertes:
                    corps.append("<ul class=\"pr\">" + "".join(
                        f"<li><a href=\"{E(p.get('html_url') or '')}\">#{int(p.get('number') or 0)} {E(p.get('title') or '')}</a>"
                        f"{(' <span class=\"etiquette\">' + ('brouillon' if fr else 'draft') + '</span>') if p.get('draft') else ''}</li>" for p in ouvertes) + "</ul>")
                else:
                    corps.append(f"<p>{'Aucune pull request ouverte.' if fr else 'No open pull request.'}</p>")
            corps.append(f"<p><a href=\"{self.gh}/pulls\">{'Toutes les pull requests' if fr else 'Every pull request'}</a></p>")
            return ("Feuille de route" if fr else "Roadmap", "Ce qui est en cours, ce qui vient ensuite, ce qui viendra plus tard." if fr
                    else "What is in progress, what comes next, what comes later.", "".join(corps))
        self.deux("feuille-de-route.html", fab, "feuille", commentaires="feuille-de-route")

    def comparatif(self) -> None:
        """SI-45 : critères vérifiables, chaque ligne sourcée et datée."""
        cmp_ = self.contenu["comparatif"]

        def fab(lang):
            fr = lang == "fr"
            tr = cmp_.get("valeurs_en", {})
            tete = "".join(f"<th scope=\"col\">{E(c['fr'] if fr else c['en'])}</th>" for c in cmp_["criteres"])
            rangs = []
            for cl in cmp_["clients"]:
                cellules = ""
                for c in cmp_["criteres"]:
                    v = cl["valeurs"].get(c["cle"], "")
                    aff = v if fr else tr.get(v, v)
                    cls = " class=\"oui\"" if v == "oui" else " class=\"non\"" if v == "non" else ""
                    cellules += f"<td{cls}>{E(aff)}</td>"
                sources = " ".join(f"<a href=\"{E(cl[k])}\" rel=\"noopener\">{'source' if k == 'source' else 'source 2'}</a>" for k in ("source", "source2") if cl.get(k))
                rangs.append(f"<tr><th scope=\"row\">{E(cl['nom'])}</th>{cellules}<td>{sources}</td></tr>")
            corps = (f"<h1>{'Comparer avec d’autres clients libres' if fr else 'Compare with other free clients'}</h1><p class=\"chapo\">"
                     + ("Seulement des critères vérifiables, relevés dans le dépôt officiel de chaque client (colonne Source) le " if fr
                        else "Only verifiable criteria, taken from each client's official repository (Source column) on ")
                     + E(cmp_["date"]) + ".</p>"
                     f"<div class=\"tableau\"><table class=\"comparatif\"><thead><tr><th scope=\"col\">Client</th>{tete}<th scope=\"col\">Source</th></tr></thead>"
                     f"<tbody>{''.join(rangs)}</tbody></table></div>"
                     f"<p class=\"note\">{'Une erreur ? Proposez une correction avec sa source :' if fr else 'A mistake? Suggest a fix with its source:'} "
                     f"<a href=\"{self.gh}/edit/main/site/contenu.json\">site/contenu.json</a>.</p>")
            return ("Comparatif" if fr else "Comparison", "Partage P2P comparé à d'autres clients libres, critère par critère, avec sources." if fr
                    else "Partage P2P compared with other free clients, criterion by criterion, with sources.", corps)
        self.deux("comparatif.html", fab, "fonctions")

    def faq(self) -> None:
        """SI-46."""
        def fab(lang):
            fr = lang == "fr"
            p = PREFIXE[lang]
            items = "".join(f"<details class=\"carte\"><summary><h2>{E(self.c(q['q'], lang))}</h2></summary><p>{E(self.c(q['r'], lang))}</p></details>"
                            for q in self.contenu["faq"])
            return ("FAQ", "Questions fréquentes sur Partage P2P." if fr else "Frequently asked questions about Partage P2P.",
                    f"<h1>{'Questions fréquentes' if fr else 'Frequently asked questions'}</h1>{items}"
                    f"<p><a href=\"{relatif(p + 'faq.html', p + 'comparatif.html')}\">{'Comparer avec d’autres clients' if fr else 'Compare with other clients'}</a> · "
                    f"<a href=\"{relatif(p + 'faq.html', p + 'communaute.html')}\">{'Poser une autre question' if fr else 'Ask another question'}</a></p>")
        self.deux("faq.html", fab, "faq", commentaires="faq")

    def vie_privee(self) -> None:
        """SI-42."""
        def fab(lang):
            fr = lang == "fr"
            if fr:
                corps = ("<h1>Vie privée</h1><ul>"
                         "<li>Ce site ne pose aucun cookie et n'utilise aucune mesure d'audience, aucune publicité, aucune police ni image externe.</li>"
                         "<li>Il est hébergé par GitHub Pages, qui reçoit l'adresse IP de chaque visiteur comme tout hébergeur (voir la déclaration de confidentialité de GitHub).</li>"
                         "<li>Le bouton clair ou sombre garde votre choix dans le stockage local de votre navigateur, jamais envoyé.</li>"
                         "<li>Les commentaires (Giscus) ne se chargent qu'après un clic : votre navigateur contacte alors giscus.app et github.com ; écrire demande un compte GitHub ; Giscus garde sa session dans le stockage local.</li>"
                         "<li>Le widget Discord ne se charge qu'après un clic : votre navigateur contacte alors discord.com.</li>"
                         "<li>Une politique de sécurité du contenu, présente dans chaque page, interdit tout autre contenu externe.</li></ul>")
            else:
                corps = ("<h1>Privacy</h1><ul>"
                         "<li>This site sets no cookie and uses no analytics, no ads, no external font or image.</li>"
                         "<li>It is hosted by GitHub Pages, which receives each visitor's IP address like any host (see GitHub's privacy statement).</li>"
                         "<li>The light or dark button keeps your choice in your browser's local storage, never sent.</li>"
                         "<li>Comments (Giscus) load only after a click: your browser then contacts giscus.app and github.com; writing needs a GitHub account; Giscus keeps its session in local storage.</li>"
                         "<li>The Discord widget loads only after a click: your browser then contacts discord.com.</li>"
                         "<li>A content security policy, present in every page, forbids any other external content.</li></ul>")
            return ("Vie privée" if fr else "Privacy", "Ce que le site collecte : rien." if fr else "What the site collects: nothing.", corps)
        self.deux("vie-privee.html", fab)

    def page_404(self) -> None:
        """SI-9 : GitHub Pages sert /404.html pour toute adresse inconnue (chemins absolus)."""
        base = urllib.parse.urlparse(self.adresse).path or "/"
        def fab(lang):
            fr = lang == "fr"
            liens = "".join(f"<li><a href=\"{E(base + PREFIXE[lang] + h)}\">{E(f if fr else e)}</a></li>" for _, f, e, h in NAV)
            corps = (f"<h1>{'Page introuvable' if fr else 'Page not found'}</h1><p>"
                     + ("Cette adresse n'existe pas ou plus. Voici les pages principales :" if fr else "This address does not exist (any more). Main pages:")
                     + f"</p><ul>{liens}</ul>")
            if fr:
                # GitHub Pages ne sert que /404.html : la version racine porte aussi l'anglais.
                liens_en = "".join(f"<li><a href=\"{E(base + 'en/' + h)}\">{E(e)}</a></li>" for _, _, e, h in NAV)
                corps += (f"<section lang=\"en\"><h2>Page not found</h2><p>This address does not exist (any more). "
                          f"Main pages:</p><ul>{liens_en}</ul></section>")
            return ("Page introuvable" if fr else "Page not found", "Page introuvable." if fr else "Page not found.", corps)
        self.deux("404.html", fab)
        # 404.html est servie à n'importe quelle profondeur : liens et ressources en chemins absolus.
        for chemin in ("404.html", "en/404.html"):
            f = self.sortie / chemin
            texte = f.read_text(encoding="utf-8")
            prefixe = "../" if chemin.startswith("en/") else ""
            for res in ("assets/site.css", "assets/site.js", "assets/icone.svg"):
                texte = texte.replace(f"\"{prefixe}{res}\"", f"\"{base}{res}\"")
            texte = re.sub(r'href="(?!https?:|/|#)([^"]+)"', lambda m: f'href="{base}{os.path.normpath(os.path.join(os.path.dirname(chemin), m.group(1)))}"', texte)
            f.write_text(texte, encoding="utf-8")

    # ------------------------------------------------------------------ ressources communes
    def ressources(self) -> None:
        for nom in ("site.css", "site.js", "icone.svg"):
            self.ecrire("assets/" + nom, (self.racine / "site" / nom).read_bytes())
        if (self.racine / "site" / "apercu.png").is_file():
            self.ecrire("assets/apercu.png", (self.racine / "site" / "apercu.png").read_bytes())
        self.ecrire(".nojekyll", "")
        self.charger_vitrine()

    def charger_vitrine(self) -> None:
        """SI-54, SI-55 : vitrine/ de la branche tableaux, copiée dans assets/vitrine/ seulement si
        vitrine.py la juge conforme (poids, formats, textes alternatifs) ; sinon le site s'en passe."""
        source = self.donnees / "vitrine" if self.donnees else None
        if not source or not (source / "manifest.json").is_file():
            return
        erreurs = _vitrine.verifier(source)
        if erreurs:
            print("::warning::Vitrine ignorée : " + " ; ".join(erreurs[:5]))
            return
        manifeste = json.loads((source / "manifest.json").read_text(encoding="utf-8"))
        for f in sorted(source.rglob("*")):
            rel = f.relative_to(source).as_posix()
            if f.is_file() and _vitrine.FICHIERS_PERMIS.match(rel) and rel != "manifest.json":
                self.ecrire("assets/vitrine/" + rel, f.read_bytes())
        self.vitrine = manifeste

    def capture(self, ecran: str, theme: str, lang: str) -> dict | None:
        """Capture de la vitrine dans la langue de la page, sinon en français (interface de l'appli)."""
        captures = (self.vitrine or {}).get("captures") or []
        trouve = [c for c in captures if c.get("ecran") == ecran and c.get("theme") == theme]
        return next((c for c in trouve if c.get("langue") == lang), None) or next((c for c in trouve if c.get("langue") == "fr"), None)

    def image_vitrine(self, c: dict, lang: str, chemin: str) -> str:
        src = E(relatif(chemin, "assets/vitrine/" + c["fichier"]))
        taille = f" width=\"{int(c['largeur'])}\" height=\"{int(c['hauteur'])}\"" if c.get("largeur") and c.get("hauteur") else ""
        return (f"<a href=\"{src}\"><img src=\"{src}\" alt=\"{E(c['alt'][lang])}\"{taille} loading=\"lazy\"></a>")

    def video(self, lang: str, chemin: str) -> str:
        """SI-16 : vidéo locale, sans lecture automatique ni son, image d'attente, sous-titres FR et EN."""
        v = (self.vitrine or {}).get("video")
        if not v:
            return ""
        fr = lang == "fr"
        r = lambda f: E(relatif(chemin, "assets/vitrine/" + f))  # noqa: E731
        taille = f" width=\"{int(v['largeur'])}\" height=\"{int(v['hauteur'])}\"" if v.get("largeur") and v.get("hauteur") else ""
        pistes = "".join(
            f"<track kind=\"subtitles\" srclang=\"{l}\" label=\"{n}\" src=\"{r(v['sous_titres'][l])}\"{' default' if l == lang else ''}>"
            for l, n in (("fr", "Français"), ("en", "English")))
        duree = f"{round(v['duree_s'])} s" if v.get("duree_s") else ""
        return (f"<h2>{'Démonstration' if fr else 'Demo'}</h2><figure class=\"video\">"
                f"<video controls preload=\"none\" playsinline poster=\"{r(v['affiche'])}\"{taille}>"
                f"<source src=\"{r(v['fichier'])}\" type=\"video/mp4\">{pistes}</video>"
                f"<figcaption>{'Parcours filmé sur un émulateur Android 17 par la CI, muet, sous-titré' if fr else 'Tour filmed on an Android 17 emulator by the CI, silent, subtitled'}"
                f"{(' (' + duree + ')') if duree else ''}. <a href=\"{r(v['fichier'])}\" download>{'Télécharger la vidéo' if fr else 'Download the video'}</a></figcaption></figure>")

    def illustrer_guide(self, corps: str, sortie: str, lang: str) -> str:
        """SI-36 : une capture (claire, la sombre en lien) sous chaque section illustrée du guide."""
        if not self.vitrine:
            return corps
        for numero, ecran in GUIDE_ILLUSTRATIONS.items():
            c, s = self.capture(ecran, "clair", lang), self.capture(ecran, "sombre", lang)
            if not c:
                continue
            sombre = (f" <a href=\"{E(relatif(sortie, 'assets/vitrine/' + s['fichier']))}\">{'en sombre' if lang == 'fr' else 'dark theme'}</a>" if s else "")
            figure = (f"<figure class=\"illustration\">{self.image_vitrine(c, lang, sortie)}"
                      f"<figcaption>{E(c['alt'][lang])}{sombre}</figcaption></figure>")
            corps = re.sub(r"(<h2 id=\"" + numero + r"-[^\"]*\">.*?</h2>)", lambda m: m.group(1) + figure, corps, count=1)
        return corps

    def plan(self) -> None:
        """SI-8 : sitemap.xml (avec les variantes de langue) et robots.txt."""
        ns = "http://www.sitemaps.org/schemas/sitemap/0.9"
        xh = "http://www.w3.org/1999/xhtml"
        lignes = [f"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<urlset xmlns=\"{ns}\" xmlns:xhtml=\"{xh}\">"]
        vus = set()
        for chemin, autre in self.sitemap:
            if chemin in vus or chemin.endswith("404.html"):
                continue
            vus.add(chemin)
            alt = ""
            if autre:
                lang = "en" if chemin.startswith("en/") else "fr"
                alt = (f"<xhtml:link rel=\"alternate\" hreflang=\"{lang}\" href=\"{E(self.adresse + chemin)}\"/>"
                       f"<xhtml:link rel=\"alternate\" hreflang=\"{'fr' if lang == 'en' else 'en'}\" href=\"{E(self.adresse + autre)}\"/>")
            lignes.append(f"<url><loc>{E(self.adresse + chemin)}</loc>{alt}</url>")
        for tab in ("interop/index.html", "performances/index.html", "reproductible/index.html"):
            if (self.sortie / tab).is_file():
                lignes.append(f"<url><loc>{E(self.adresse + tab)}</loc></url>")
        lignes.append("</urlset>")
        self.ecrire("sitemap.xml", "\n".join(lignes) + "\n")
        self.ecrire("robots.txt", f"User-agent: *\nAllow: /\nSitemap: {self.adresse}sitemap.xml\n")

    def tout(self) -> None:
        self.ressources()  # avant les pages : la galerie lit assets/captures
        self.documentation()
        self.accueil()
        self.telecharger()
        self.versions()
        self.flux_atom()
        self.fonctions()
        self.preuves()
        self.documentation_index()
        self.communaute()
        self.feuille_de_route()
        self.comparatif()
        self.faq()
        self.vie_privee()
        self.page_404()
        self.plan()


def couper(texte: str, n: int) -> list[str]:
    mots, lignes, cour = texte.split(), [], ""
    for m in mots:
        if cour and len(cour) + 1 + len(m) > n:
            lignes.append(cour)
            cour = m
        else:
            cour = f"{cour} {m}".strip()
    if cour:
        lignes.append(cour)
    if len(lignes) > 2:
        lignes = [lignes[0], " ".join(lignes[1:])[: n - 1] + "…"]
    return lignes


# ============================================================================ contrôles (SI-48..52)

def verifier(sortie: pathlib.Path, pages: list[str] | None = None) -> list[str]:
    """Erreurs du site produit : liens internes, CSP, pages FR/EN appariées, poids, ressources
    externes chargées sans clic, titres et textes alternatifs."""
    erreurs = []
    tous = sorted(p.relative_to(sortie).as_posix() for p in sortie.rglob("*.html"))
    vitrine = set(pages or [])
    for chemin in tous:
        texte = (sortie / chemin).read_text(encoding="utf-8")
        est_vitrine = chemin in vitrine
        # Toute page qui porte la CSP (vitrine et tableaux) : aucun style en ligne, sinon il est bloqué.
        if "Content-Security-Policy" in texte and re.search(r"<style\b|\sstyle=\"", texte):
            erreurs.append(f"{chemin} : style en ligne bloqué par la CSP (SI-5)")
        if est_vitrine:
            if f"content=\"{CSP}\"" not in texte:
                erreurs.append(f"{chemin} : politique de sécurité du contenu absente (SI-5)")
            for balise in re.findall(r"<(?:script|img|link|iframe|source|video|audio|object|embed|track|input)\b[^>]*>", texte):
                if not re.search(r"\s(?:src|href|srcset|data|poster)=\"[^\"]*?(?:https?:)?//", balise):
                    continue
                rel = re.search(r"\srel=\"([^\"]*)\"", balise)
                if balise.startswith("<link") and rel and set(rel.group(1).split()) <= {"canonical", "alternate"}:
                    continue
                erreurs.append(f"{chemin} : ressource externe chargée sans clic (SI-6)")
            if re.search(r"url\(\s*['\"]?(?:https?:)?//", texte):
                erreurs.append(f"{chemin} : ressource CSS externe (SI-6)")
            if "<h1" not in texte:
                erreurs.append(f"{chemin} : aucun titre de niveau 1 (SI-7)")
            for img in re.findall(r"<img\b[^>]*>", texte):
                if " alt=" not in img:
                    erreurs.append(f"{chemin} : image sans texte alternatif (SI-7)")
            if not chemin.startswith(("docs/", "en/docs/")) and chemin not in ("fonctions.html", "en/fonctions.html"):
                poids = len(texte.encode("utf-8"))
                if poids > POIDS_MAX:
                    erreurs.append(f"{chemin} : {poids} octets, plus de {POIDS_MAX} (SI-10)")
            if chemin.startswith("en/"):
                if not (sortie / chemin[3:]).is_file():
                    erreurs.append(f"{chemin} : pas de page française (SI-3)")
            elif not (sortie / ("en/" + chemin)).is_file():
                erreurs.append(f"{chemin} : pas de page anglaise (SI-3)")
        if chemin.endswith("404.html"):
            continue
        for href in re.findall(r"(?:href|src|poster)=\"([^\"]+)\"", texte):
            if re.match(r"^[a-z][a-z0-9+.-]*:|^//|^#|^/", href, re.I):
                continue
            cible = href.split("#")[0].split("?")[0]
            if not cible:
                continue
            f = (sortie / os.path.dirname(chemin) / urllib.parse.unquote(cible)).resolve()
            if cible.endswith("/"):
                f = f / "index.html"
            if not f.exists():
                erreurs.append(f"{chemin} : lien cassé vers {href} (SI-48)")
    if pages:
        for chemin in ("assets/site.css", "assets/site.js"):
            if (sortie / chemin).is_file() and (sortie / chemin).stat().st_size > POIDS_MAX // 2:
                erreurs.append(f"{chemin} : trop lourd (SI-10)")
    return erreurs


# ============================================================================ entrée

def ajouter_navigation_tableaux(sortie: pathlib.Path) -> None:
    """SI-29 : les pages des tableaux gardent tout, avec en plus la CSP et le lien vers le site."""
    for tab in ("interop", "performances", "reproductible"):
        f = sortie / tab / "index.html"
        if not f.is_file():
            continue
        texte = f.read_text(encoding="utf-8")
        if "partage:site" in texte:
            continue
        ajout = ("<meta name=\"partage:site\" content=\"1\">"
                 f"<meta http-equiv=\"Content-Security-Policy\" content=\"{CSP}\">"
                 "<link rel=\"icon\" href=\"../assets/icone.svg\" type=\"image/svg+xml\">")
        texte = texte.replace("<meta charset=\"utf-8\">", "<meta charset=\"utf-8\">" + ajout, 1)
        # La CSP interdit les styles en ligne : le <style> des tableaux part dans assets/tableaux.css.
        m = re.search(r"<style>(.*?)</style>", texte, re.S)
        if m:
            (sortie / "assets").mkdir(parents=True, exist_ok=True)
            (sortie / "assets" / "tableaux.css").write_text(m.group(1), encoding="utf-8")
            texte = texte[:m.start()] + "<link rel=\"stylesheet\" href=\"../assets/tableaux.css\">" + texte[m.end():]
        liens = ("<a href=\"../preuves.html\">Preuves / Evidence</a><a href=\"../telecharger.html\">Télécharger / Download</a>"
                 "<a href=\"../documentation.html\">Documentation</a><a href=\"../communaute.html\">Communauté / Community</a>")
        texte = texte.replace("</nav>", liens + "</nav>", 1)
        f.write_text(texte, encoding="utf-8")


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--racine", default=str(ICI.parent.parent))
    p.add_argument("--sortie", required=True)
    p.add_argument("--donnees")
    p.add_argument("--releases")
    p.add_argument("--pulls")
    p.add_argument("--depot", default=os.environ.get("GITHUB_REPOSITORY") or DEPOT_DEFAUT)
    p.add_argument("--adresse", default=ADRESSE_DEFAUT)
    p.add_argument("--verifier", action="store_true", help="contrôles SI-48..52 ; code 1 en cas d'erreur")
    a = p.parse_args(argv)
    sortie = pathlib.Path(a.sortie)
    sortie.mkdir(parents=True, exist_ok=True)
    releases = lire_json(a.releases)
    pulls = lire_json(a.pulls)
    site = Site(pathlib.Path(a.racine), sortie, a.depot, a.adresse, pathlib.Path(a.donnees) if a.donnees else None,
                releases if isinstance(releases, list) else None, pulls if isinstance(pulls, list) else None)
    # La page d'accueil des tableaux (index.html) devient l'accueil du site ; son contenu est repris
    # et enrichi dans preuves.html (rien n'est perdu).
    site.tout()
    ajouter_navigation_tableaux(sortie)
    print(f"Site produit : {len(site.pages)} pages, {len(site.docs)} documents, "
          f"{len(site.releases)} versions, commentaires {'actifs' if site.giscus else 'non configurés'}, "
          f"Discord {'actif' if site.discord_invitation else 'non configuré'}.")
    if a.verifier:
        erreurs = verifier(sortie, site.pages)
        for e in erreurs:
            print(("::error::" if os.environ.get("GITHUB_ACTIONS") else "") + e)
        if erreurs:
            print(f"{len(erreurs)} erreur(s) : le site n'est pas publié (SI-52).")
            return 1
        print("Contrôles du site : liens, CSP, langues, poids, ressources externes, titres et images : tout est bon.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
