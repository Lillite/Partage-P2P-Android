#!/usr/bin/env python3
"""docs/ORIGINES.md assemblé à partir de ses familles (docs/origines/<FAMILLE>.md).

Chaque famille d'identifiants (ED, BU, LE, RS…) a son propre fichier, pour que deux pull requests
qui ajoutent des lignes à des familles différentes ne touchent plus le même fichier. ORIGINES.md
garde l'en-tête, les colonnes, le résumé et les sections de fin ; sous chaque titre « ## XX », une
seule ligne renvoie au fichier de la famille :

    Lignes de cette famille : [origines/XX.md](origines/XX.md).

assembler() remplace chacune de ces lignes par le fichier de la famille, sans son titre « # … » ni la
ligne vide qui le suit, et sans le « ../ » de tête de ses liens relatifs (écrits depuis docs/origines/,
lus depuis docs/). Le résultat est le document complet, tel que le lisent le contrôle des origines,
le site et l'appli (Origins.assemble de core/…/origins/Origins.kt fait exactement la même chose ;
les deux sont testés sur le même exemple, .github/scripts/tests/origines-exemple/).
"""
import os
import re
import sys

LIGNE_FAMILLE = re.compile(r"^Lignes de cette famille : \[origines/([A-Z]+)\.md\]\(origines/\1\.md\)\.$")
TITRE_FAMILLE = re.compile(r"^# Famille ([A-Z]+) de docs/ORIGINES\.md$")
LIEN_REMONTANT = re.compile(r"\]\(\.\./")


def corps_famille(texte, famille):
    """Texte d'un fichier de famille sans son titre et sa ligne vide ; None si le titre manque."""
    lignes = texte.split("\n")
    m = TITRE_FAMILLE.match(lignes[0]) if lignes else None
    if not m or m.group(1) != famille or len(lignes) < 2 or lignes[1] != "":
        return None
    corps = "\n".join(lignes[2:])
    if corps.endswith("\n"):
        corps = corps[:-1]
    return LIEN_REMONTANT.sub("](", corps)


def assembler_texte(origines, lire):
    """Document complet ; lire(famille) rend le texte de docs/origines/<famille>.md ou None.
    Lève ValueError si un fichier de famille manque ou est mal formé. Fins de ligne CRLF lues comme LF."""
    origines = origines.replace("\r\n", "\n")
    sortie = []
    for ligne in origines.split("\n"):
        m = LIGNE_FAMILLE.match(ligne)
        if not m:
            sortie.append(ligne)
            continue
        famille = m.group(1)
        texte = lire(famille)
        if texte is None:
            raise ValueError("docs/origines/%s.md introuvable (renvoyé par docs/ORIGINES.md)" % famille)
        corps = corps_famille(texte.replace("\r\n", "\n"), famille)
        if corps is None:
            raise ValueError("docs/origines/%s.md doit commencer par « # Famille %s de docs/ORIGINES.md » puis une ligne vide"
                             % (famille, famille))
        sortie.append(corps)
    return "\n".join(sortie)


def lire_depuis(racine):
    def lire(famille):
        chemin = os.path.join(racine, "docs", "origines", famille + ".md")
        if not os.path.isfile(chemin):
            return None
        with open(chemin, encoding="utf-8") as fh:
            return fh.read()
    return lire


def assembler(racine):
    with open(os.path.join(racine, "docs", "ORIGINES.md"), encoding="utf-8") as fh:
        return assembler_texte(fh.read(), lire_depuis(racine))


def separer(complet):
    """Inverse d'assembler_texte : (ORIGINES.md, {famille: texte de docs/origines/<famille>.md}).
    Sert aux tests (dépôt fictif écrit d'un bloc) et à un futur déplacement de famille."""
    lignes = complet.split("\n")
    sortie, familles, i = [], {}, 0
    while i < len(lignes):
        m = re.match(r"^## ([A-Z]+)\s*$", lignes[i])
        if not m:
            sortie.append(lignes[i])
            i += 1
            continue
        famille, j = m.group(1), i + 1
        while j < len(lignes) and not lignes[j].startswith("## "):
            j += 1
        corps = lignes[i + 1:j]
        while corps and corps[0] == "":
            corps = corps[1:]
        fin = []
        while corps and corps[-1] == "":
            fin.append("")
            corps = corps[:-1]
        corps = [re.sub(r"\]\((?![a-zA-Z][a-zA-Z0-9+.-]*:|#|/)", "](../", l) for l in corps]
        familles[famille] = "# Famille %s de docs/ORIGINES.md\n\n" % famille + "\n".join(corps) + "\n"
        sortie += ["## " + famille, "", "Lignes de cette famille : [origines/%s.md](origines/%s.md)." % (famille, famille)] + fin
        i = j
    return "\n".join(sortie), familles


def familles_renvoyees(origines):
    return [m.group(1) for m in (LIGNE_FAMILLE.match(l) for l in origines.split("\n")) if m]


if __name__ == "__main__":
    racine = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    sys.stdout.write(assembler(racine))
