#!/usr/bin/env python3
"""Résume les tests en échec (rapports JUnit XML) : tableau dans le résumé de l'exécution et
une annotation par test, visible directement dans la PR, et la pile de chaque échec dans le
journal du job (groupe repliable) : les rapports eux-mêmes sont dans des artefacts, pas toujours
téléchargeables. Ne change jamais le résultat du job.
Usage : resume-tests.py <dossier>…  (cherche tous les TEST-*.xml en dessous)
"""
import os
import pathlib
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


def main() -> None:
    total = echecs = 0
    lignes = []
    for dossier in sys.argv[1:]:
        for f in pathlib.Path(dossier).rglob("TEST-*.xml"):
            try:
                racine = ET.parse(f).getroot()
            except ET.ParseError:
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
