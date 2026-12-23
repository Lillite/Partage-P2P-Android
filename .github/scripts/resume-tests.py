#!/usr/bin/env python3
"""Résume les tests en échec (rapports JUnit XML) : tableau dans le résumé de l'exécution et
une annotation par test, visible directement dans la PR, et la pile de chaque échec dans le
journal du job (groupe repliable) : les rapports eux-mêmes sont dans des artefacts, pas toujours
téléchargeables. Ne change jamais le résultat du job.
Usage : resume-tests.py <dossier>…  (cherche tous les TEST-*.xml en dessous)
"""
import os
import pathlib
import re
import secrets
import sys
import xml.etree.ElementTree as ET


def echappe(texte: str, propriete: bool = False) -> str:
    """Échappement des commandes de workflow GitHub (% d'abord ; « : » et « , » dans un titre)."""
    texte = texte.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return texte.replace(":", "%3A").replace(",", "%2C") if propriete else texte


PILE_MAX = 200  # lignes de pile par test, assez pour voir les « Caused by » d'une pile Compose


def pile(texte: str) -> list[str]:
    """La pile d'un échec, bornée à PILE_MAX lignes."""
    lignes = texte.strip("\n").splitlines()
    garde = lignes[:PILE_MAX]
    if len(lignes) > PILE_MAX:
        garde.append(f"… {len(lignes) - PILE_MAX} lignes de plus dans le rapport JUnit")
    return garde


def imprime_pile(nom: str, texte: str) -> None:
    """La pile dans un groupe repliable. Le texte vient du code testé (celui d'une PR aussi) : les
    commandes de workflow sont coupées pendant son impression par un jeton imprévisible, et le nom
    du test ne peut pas couper sa ligne."""
    jeton = secrets.token_hex(16)
    print(f"::group::Pile de {' '.join(nom.split())}")
    print(f"::stop-commands::{jeton}")
    print("\n".join(pile(texte)))
    print(f"::{jeton}::")
    print("::endgroup::")


# Caractères interdits en XML 1.0 (contrôles sauf tabulation, saut de ligne, retour chariot) : un
# seul, venu d'un message d'échec ou d'une sortie de test, rend tout le rapport illisible.
INTERDITS = re.compile("[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]")


REFERENCES = re.compile(r"&#(?:[xX]([0-9a-fA-F]+)|([0-9]+));")


def visible(texte: str) -> str:
    """Le texte avec chaque caractère interdit écrit en clair (« \\x16 »), qu'il soit brut ou en
    référence (« &#22; »)."""
    def reference(m: re.Match) -> str:
        code = int(m.group(1), 16) if m.group(1) else int(m.group(2))
        return "\\x%02x" % code if code < 0x110000 and INTERDITS.fullmatch(chr(code)) else m.group()
    texte = REFERENCES.sub(reference, texte)
    return INTERDITS.sub(lambda m: "\\x%02x" % ord(m.group()), texte)


def rapport_illisible(f: pathlib.Path, erreur: ET.ParseError) -> ET.Element | None:
    """Un rapport illisible n'est jamais passé sous silence : erreur dans la PR avec l'endroit
    exact, le test qui l'entoure et la ligne fautive en clair. Puis on le relit avec les seuls
    caractères interdits écrits en clair, pour que ses échecs restent tous signalés."""
    try:
        texte = f.read_text(encoding="utf-8", errors="replace")
    except OSError as e:
        print(f"::error title={echappe('Rapport de tests illisible', True)}::{echappe(f'{f.name} : {erreur} ; {e}')}")
        return None
    ligne, colonne = erreur.position
    lignes = texte.split("\n")  # comme expat : U+2028 ou U+0085 ne changent pas de ligne
    fautive = lignes[ligne - 1] if 0 < ligne <= len(lignes) else ""
    debut = max(0, colonne - 150)
    autour = "?"
    balises = re.findall(r"<testcase\b[^>]*>", "\n".join(lignes[:ligne - 1] + [fautive[:colonne]]))
    if balises:
        attributs = dict(re.findall(r'\b(name|classname)="([^"]*)"', balises[-1]))
        autour = f"{attributs.get('classname', '?').rsplit('.', 1)[-1]}.{attributs.get('name', '?')}"
    print(f"::error title={echappe('Rapport de tests illisible', True)}::"
          + echappe(f"{f.name}, ligne {ligne}, colonne {colonne}, dans le test {autour} : {erreur}. "
                    f"Ligne fautive (caractères interdits en clair) : {visible(fautive[debut:colonne + 150])[:400]}"))
    try:
        return ET.fromstring(visible(texte))
    except ET.ParseError:
        return None


def main() -> None:
    total = echecs = 0
    lignes = []
    for dossier in sys.argv[1:]:
        for f in pathlib.Path(dossier).rglob("TEST-*.xml"):
            try:
                racine = ET.parse(f).getroot()
            except ET.ParseError as erreur:
                racine = rapport_illisible(f, erreur)
                if racine is None:
                    continue
            for cas in racine.iter("testcase"):
                total += 1
                probleme = cas.find("failure")
                if probleme is None:
                    probleme = cas.find("error")
                if probleme is None:
                    continue
                echecs += 1
                nom = f"{cas.get('classname', '?').rsplit('.', 1)[-1]}.{cas.get('name', '?')}"
                message = (probleme.get("message") or probleme.text or "").strip().splitlines()
                premiere = message[0][:300] if message else "échec"
                lignes.append(f"| `{nom}` | {premiere.replace('|', '/')} |")
                # le nom du test aussi dans le message : le journal brut n'affiche pas le titre
                print(f"::error title={echappe('Test en échec : ' + nom, True)}::{echappe(nom + ' : ' + premiere)}")
                if (probleme.text or "").strip():
                    imprime_pile(nom, probleme.text)
    resume = os.environ.get("GITHUB_STEP_SUMMARY")
    texte = [f"## Tests : {echecs} en échec sur {total}\n"]
    if lignes:
        texte += ["| Test | Erreur |", "|---|---|", *lignes]
    if resume:
        with open(resume, "a", encoding="utf-8") as out:
            out.write("\n".join(texte) + "\n")
    else:
        print("\n".join(texte))


if __name__ == "__main__":
    main()
