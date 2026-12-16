#!/usr/bin/env python3
"""Convertisseur Markdown vers HTML du site du projet (cahier SI, exigence SI-31).

Python standard seulement. Couvre tout le Markdown utilisé dans docs/ : titres (ancres identiques
à celles de GitHub), paragraphes, listes imbriquées, listes de tâches, tableaux avec alignement,
blocs de code, citations, lignes horizontales, gras, italique, barré, code, liens, images,
liens automatiques, retours à la ligne, en-tête YAML (retiré) et quelques balises HTML sûres
(<br>, <sub>, <sup>, <kbd>, <a id>, <details>, <summary>). Tout autre HTML est échappé : le
site ne publie jamais de script venu d'un document, et seuls les liens http, https, mailto,
relatifs et les ancres sont gardés (javascript:, data:… deviennent « # »).

Les liens passent par une fonction `lien(url) -> url` fournie par l'appelant (réécriture des
.md en .html, liens vers GitHub).
"""
from __future__ import annotations

import html
import re

__all__ = ["Convertisseur", "ancre_github", "texte_brut", "entete_yaml"]

PUCE = re.compile(r"^( *)([-*+]|\d{1,9}[.)])( +|$)(.*)$")
TITRE = re.compile(r"^ {0,3}(#{1,6})[ \t]+(.*?)[ \t]*#*[ \t]*$")
TITRE_VIDE = re.compile(r"^ {0,3}(#{1,6})[ \t]*$")
CLOTURE = re.compile(r"^ {0,3}(`{3,}|~{3,})\s*([\w+#.-]*)")
REGLE = re.compile(r"^ {0,3}([-*_])( *\1){2,} *$")
SEPARATEUR = re.compile(r"^ *\|? *:?-+:? *(\| *:?-+:? *)*\|? *$")
BALISE_BLOC = re.compile(r"^ {0,3}</?(details|summary)(\s+open)?\s*>", re.I)


def ancre_github(titre: str) -> str:
    """Ancre que GitHub donne à un titre (même règle que verifier-origines.py, sans le suffixe)."""
    titre = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", titre)
    titre = re.sub(r"<[^>]+>", "", titre)
    return re.sub(r"[^\w\- ]", "", titre.lower()).replace(" ", "-")


def texte_brut(md: str) -> str:
    """Texte sans balisage Markdown (index de recherche, descriptions)."""
    t = re.sub(r"```.*?```", " ", md, flags=re.S)
    t = re.sub(r"!\[([^\]]*)\]\([^)]*\)", r"\1", t)
    t = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", t)
    t = re.sub(r"<[^>]+>", " ", t)
    t = re.sub(r"[`*_#>|~]", " ", t)
    t = re.sub(r"^ *:?-{3,}:? *$", " ", t, flags=re.M)
    return re.sub(r"\s+", " ", t).strip()


def entete_yaml(md: str) -> tuple[dict, str]:
    """Sépare l'en-tête YAML simple (clé: valeur) du texte."""
    if not md.startswith("---\n"):
        return {}, md
    fin = md.find("\n---", 4)
    if fin < 0:
        return {}, md
    meta = {}
    for ligne in md[4:fin].splitlines():
        cle, _, val = ligne.partition(":")
        if cle.strip():
            meta[cle.strip()] = val.strip().strip("\"'")
    reste = md[fin + 4:]
    return meta, reste[1:] if reste.startswith("\n") else reste


SCHEMAS_SURS = ("http", "https", "mailto")


def sur(url: str) -> str:
    """Seuls http, https, mailto, les liens relatifs et les ancres passent : javascript:, data:,
    vbscript:… deviennent « # » (sur le site comme dans le flux Atom, qui n'a pas de CSP)."""
    brut = re.sub(r"[\x00-\x20\x7f]", "", url or "")
    m = re.match(r"^([a-zA-Z][a-zA-Z0-9+.-]*):", brut)
    if m and m.group(1).lower() not in SCHEMAS_SURS:
        return "#"
    return url


class Convertisseur:
    def __init__(self, lien=None, image=None):
        self.lien = lien or (lambda u: u)
        self.image = image or self.lien
        self.titres: list[tuple[int, str, str]] = []  # (niveau, texte, ancre)
        self._vues: dict[str, int] = {}

    # ------------------------------------------------------------------ blocs
    def convertir(self, md: str) -> str:
        md = md.replace("\r\n", "\n").replace("\t", "    ")
        md = re.sub(r"<!--.*?-->", "", md, flags=re.S)
        return self._blocs(md.split("\n"))

    def _ancre(self, texte: str) -> str:
        base = ancre_github(texte)
        n = self._vues.get(base, 0)
        self._vues[base] = n + 1
        return base if n == 0 else f"{base}-{n}"

    def _blocs(self, lignes: list[str]) -> str:
        out: list[str] = []
        i, n = 0, len(lignes)
        while i < n:
            ligne = lignes[i]
            if not ligne.strip():
                i += 1
                continue
            m = CLOTURE.match(ligne)
            if m:
                marque, langue = m.group(1), m.group(2)
                j, code = i + 1, []
                while j < n and not lignes[j].lstrip().startswith(marque[0] * len(marque)):
                    code.append(lignes[j])
                    j += 1
                cls = f" class=\"langue-{html.escape(langue)}\"" if langue else ""
                out.append(f"<pre><code{cls}>{html.escape(chr(10).join(code))}</code></pre>")
                i = j + 1
                continue
            m = TITRE.match(ligne) or TITRE_VIDE.match(ligne)
            if m:
                niveau = len(m.group(1))
                brut = m.group(2) if m.lastindex and m.lastindex >= 2 else ""
                ancre = self._ancre(brut)
                self.titres.append((niveau, texte_brut(brut), ancre))
                out.append(f"<h{niveau} id=\"{html.escape(ancre)}\">{self._en_ligne(brut)}"
                           f"<a class=\"ancre\" href=\"#{html.escape(ancre)}\" aria-hidden=\"true\" tabindex=\"-1\">#</a></h{niveau}>")
                i += 1
                continue
            if REGLE.match(ligne) and not PUCE.match(ligne.replace("- - -", "")):
                out.append("<hr>")
                i += 1
                continue
            if ligne.lstrip().startswith("|") and i + 1 < n and SEPARATEUR.match(lignes[i + 1]) and "-" in lignes[i + 1]:
                j = i + 2
                while j < n and lignes[j].strip().startswith("|"):
                    j += 1
                out.append(self._tableau(lignes[i], lignes[i + 1], lignes[i + 2:j]))
                i = j
                continue
            if ligne.lstrip().startswith(">"):
                j, cite = i, []
                while j < n and lignes[j].strip() and lignes[j].lstrip().startswith(">"):
                    cite.append(re.sub(r"^\s*> ?", "", lignes[j]))
                    j += 1
                out.append(f"<blockquote>{self._blocs(cite)}</blockquote>")
                i = j
                continue
            if PUCE.match(ligne) and not (PUCE.match(ligne).group(2)[0].isdigit() and PUCE.match(ligne).group(4) == ""):
                j = self._fin_liste(lignes, i)
                out.append(self._liste(lignes[i:j]))
                i = j
                continue
            if BALISE_BLOC.match(ligne):
                out.append(self._balise_bloc(ligne.strip()))
                i += 1
                continue
            j, para = i, []
            while j < n and lignes[j].strip() and not self._debut_bloc(lignes, j):
                para.append(lignes[j])
                j += 1
            if not para:  # garde-fou : une ligne qui ne commence aucun bloc connu
                para, j = [ligne], i + 1
            out.append(f"<p>{self._en_ligne(chr(10).join(p.strip() if k else p.lstrip() for k, p in enumerate(para)))}</p>")
            i = j
        return "\n".join(out)

    def _debut_bloc(self, lignes, j) -> bool:
        l = lignes[j]
        return bool(CLOTURE.match(l) or TITRE.match(l) or l.lstrip().startswith(">") or BALISE_BLOC.match(l)
                    or (REGLE.match(l) and j > 0)
                    or (PUCE.match(l) and PUCE.match(l).group(4) != "")
                    or (l.lstrip().startswith("|") and j + 1 < len(lignes) and SEPARATEUR.match(lignes[j + 1]) and "-" in lignes[j + 1]))

    @staticmethod
    def _balise_bloc(ligne: str) -> str:
        """Ligne faite de balises <details>/<summary> et de texte (échappé)."""
        morceaux = re.split(r"(?i)(</?details(?:\s+open)?\s*>|</?summary\s*>)", ligne)
        out = []
        for m in morceaux:
            b = re.fullmatch(r"(?i)<(/?)(details|summary)(\s+open)?\s*>", m)
            if b:
                out.append(f"<{b.group(1)}{b.group(2).lower()}{' open' if b.group(3) and not b.group(1) else ''}>")
            elif m.strip():
                out.append(html.escape(m.strip()))
        return "".join(out)

    @staticmethod
    def _fin_liste(lignes, i) -> int:
        n = len(lignes)
        base = len(PUCE.match(lignes[i]).group(1))
        ordonnee = PUCE.match(lignes[i]).group(2)[0].isdigit()
        j = i + 1
        while j < n:
            l = lignes[j]
            if not l.strip():
                k = j + 1
                while k < n and not lignes[k].strip():
                    k += 1
                if k < n and (len(lignes[k]) - len(lignes[k].lstrip()) > base or
                              (PUCE.match(lignes[k]) and len(PUCE.match(lignes[k]).group(1)) == base
                               and PUCE.match(lignes[k]).group(2)[0].isdigit() == ordonnee)):
                    j = k
                    continue
                return j
            retrait = len(l) - len(l.lstrip())
            if PUCE.match(l) and retrait <= base:
                if retrait < base or PUCE.match(l).group(2)[0].isdigit() != ordonnee:
                    return j
                j += 1
                continue
            if retrait > base:
                j += 1
                continue
            # Ligne de continuation paresseuse (paragraphe qui continue sans retrait).
            if TITRE.match(l) or CLOTURE.match(l) or l.lstrip().startswith("|") or l.lstrip().startswith(">"):
                return j
            j += 1
        return n

    def _liste(self, lignes: list[str]) -> str:
        m0 = PUCE.match(lignes[0])
        base = len(m0.group(1))
        ordonnee = m0.group(2)[0].isdigit()
        items: list[list[str]] = []
        decalages: list[int] = []
        serree = True
        for k, l in enumerate(lignes):
            m = PUCE.match(l)
            if m and len(m.group(1)) == base:
                items.append([m.group(4)])
                decalages.append(len(m.group(1)) + len(m.group(2)) + max(1, min(len(m.group(3)), 4)))
            else:
                if not l.strip() and k + 1 < len(lignes) and PUCE.match(lignes[k + 1]) and len(PUCE.match(lignes[k + 1]).group(1)) == base:
                    serree = False
                retrait = len(l) - len(l.lstrip())
                items[-1].append(l[min(retrait, decalages[-1]):] if l.strip() else "")
        rendus = []
        for item in items:
            tache = ""
            m = re.match(r"^\[([ xX])\] +(.*)$", item[0])
            if m:
                coche = " checked" if m.group(1) in "xX" else ""
                tache = f"<input type=\"checkbox\" disabled{coche} aria-label=\"{'fait' if coche else 'à faire'}\"> "
                item[0] = m.group(2)
            contenu = self._blocs(item)
            if serree and contenu.startswith("<p>") and contenu.count("<p>") == 1:
                contenu = contenu[3:].replace("</p>", "", 1)
            classe = " class=\"tache\"" if tache else ""
            rendus.append(f"<li{classe}>{tache}{contenu}</li>")
        debut = ""
        if ordonnee:
            premier = int(re.match(r"\d+", m0.group(2)).group(0))
            debut = f" start=\"{premier}\"" if premier != 1 else ""
        balise = "ol" if ordonnee else "ul"
        return f"<{balise}{debut}>{''.join(rendus)}</{balise}>"

    def _tableau(self, tete: str, sep: str, corps: list[str]) -> str:
        def cellules(l):
            l = l.strip()
            if l.startswith("|"):
                l = l[1:]
            if l.endswith("|") and not l.endswith("\\|"):
                l = l[:-1]
            parts, cour, k = [], "", 0
            dans_code = False
            while k < len(l):
                c = l[k]
                if c == "\\" and k + 1 < len(l) and l[k + 1] == "|":
                    cour += "|"
                    k += 2
                    continue
                if c == "`":
                    dans_code = not dans_code
                if c == "|" and not dans_code:
                    parts.append(cour.strip())
                    cour = ""
                else:
                    cour += c
                k += 1
            parts.append(cour.strip())
            return parts
        aligns = []
        for s in cellules(sep):
            s = s.strip()
            aligns.append("center" if s.startswith(":") and s.endswith(":") else "right" if s.endswith(":") else "left" if s.startswith(":") else "")
        def cel(balise, txt, k, attr=""):
            a = aligns[k] if k < len(aligns) else ""
            style = f" class=\"a-{a}\"" if a else ""
            return f"<{balise}{attr}{style}>{self._en_ligne(txt)}</{balise}>"
        entetes = cellules(tete)
        th = "".join(cel("th", t, k, " scope=\"col\"") for k, t in enumerate(entetes))
        rangs = []
        for l in corps:
            cs = cellules(l)
            cs += [""] * (len(entetes) - len(cs))
            rangs.append("<tr>" + "".join(cel("td", t, k) for k, t in enumerate(cs[:max(len(entetes), 1)])) + "</tr>")
        return (f"<div class=\"tableau\"><table><thead><tr>{th}</tr></thead>"
                f"<tbody>{''.join(rangs)}</tbody></table></div>")

    # ------------------------------------------------------------------ en ligne
    def _en_ligne(self, t: str) -> str:
        gardes: list[str] = []

        def garder(s: str) -> str:
            gardes.append(s)
            return f"\x00{len(gardes) - 1}\x00"

        # Code en ligne d'abord : rien n'est interprété dedans.
        t = re.sub(r"(`+)(.+?)\1", lambda m: garder(f"<code>{html.escape(m.group(2).strip())}</code>"), t)
        # Caractères échappés.
        t = re.sub(r"\\([\\`*_{}\[\]()#+\-.!|<>~])", lambda m: garder(html.escape(m.group(1))), t)
        # Liens automatiques <https://…>.
        t = re.sub(r"<(https?://[^\s<>]+)>", lambda m: garder(self._a(m.group(1), html.escape(m.group(1)))), t)
        # Balises HTML sûres.
        t = re.sub(r"(?i)<br\s*/?>", lambda m: garder("<br>"), t)
        t = re.sub(r"(?i)</?(sub|sup|kbd)>", lambda m: garder(m.group(0).lower()), t)
        t = re.sub(r"(?i)<a\s+(?:id|name)=\"([\w\-.:]+)\"\s*>\s*</a>", lambda m: garder(f"<a id=\"{html.escape(m.group(1))}\"></a>"), t)
        t = re.sub(r"(?i)<details>|</details>|<summary>|</summary>", lambda m: garder(m.group(0).lower()), t)

        # Images puis liens (le texte d'un lien est lui-même interprété).
        def image(m):
            alt, url = m.group(1), m.group(2).strip().split(" ")[0].strip("<>")
            return garder(f"<img src=\"{html.escape(sur(self.image(url)))}\" alt=\"{html.escape(alt)}\" loading=\"lazy\">")
        t = re.sub(r"!\[([^\]]*)\]\(([^()\s]+(?:\([^()\s]*\)[^()\s]*)*(?:\s+\"[^\"]*\")?)\)", image, t)

        def lien(m):
            texte, url = m.group(1), m.group(2).strip().split(" ")[0].strip("<>")
            return garder(self._a(url, self._en_ligne_simple(texte, garder)))
        t = re.sub(r"\[((?:[^\[\]]|\[[^\]]*\])*)\]\(([^()\s]*(?:\([^()\s]*\)[^()\s]*)*(?:\s+\"[^\"]*\")?)\)", lien, t)
        # Adresses nues.
        t = re.sub(r"(?<![\"'=\w/])(https?://[^\s<>()\x00]+[^\s<>().,;:!?\x00\"'])", lambda m: garder(self._a(m.group(1), html.escape(m.group(1)))), t)
        t = self._en_ligne_simple(t, garder)
        while "\x00" in t:
            t2 = re.sub(r"\x00(\d+)\x00", lambda m: gardes[int(m.group(1))], t)
            if t2 == t:
                break
            t = t2
        return t

    @staticmethod
    def _en_ligne_simple(t: str, garder) -> str:
        t = html.escape(t, quote=False)
        t = re.sub(r"\*\*(?=\S)(.+?)(?<=\S)\*\*", r"<strong>\1</strong>", t)
        t = re.sub(r"(?<![\w])__(?=\S)(.+?)(?<=\S)__(?![\w])", r"<strong>\1</strong>", t)
        t = re.sub(r"(?<![*\w])\*(?=[^\s*])(.+?)(?<=[^\s*])\*(?![*\w])", r"<em>\1</em>", t)
        t = re.sub(r"(?<![\w_])_(?=[^\s_])(.+?)(?<=[^\s_])_(?![\w_])", r"<em>\1</em>", t)
        t = re.sub(r"~~(?=\S)(.+?)(?<=\S)~~", r"<del>\1</del>", t)
        t = re.sub(r"(?: {2,}|\\)\n", "<br>\n", t)
        return t

    def _a(self, url: str, texte: str) -> str:
        cible = sur(self.lien(url))
        externe = re.match(r"^[a-z][a-z0-9+.-]*:", cible) and not cible.startswith(("mailto:",))
        rel = " rel=\"noopener\"" if externe else ""
        return f"<a href=\"{html.escape(cible)}\"{rel}>{texte}</a>"
