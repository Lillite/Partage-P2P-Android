#!/usr/bin/env python3
"""VT-M5 : l'appli face à qBittorrent, aMule et eMule sur les mêmes bancs, en un tableau d'écarts.

    ecarts-vitesse.py debits.json

Lit les mesures de BancVitesseTest et BancVitesseEmuleTest (vt_bt_…, vt_ed2k_…) et celles des autres
logiciels (vt_qb_…, vt_am_…, vt_em_…) dans le même fichier. Ne refuse rien : un écart en défaveur de l'appli
devient une ligne du plan. Un logiciel qui s'est arrêté
en route est cité à part, sans écart calculé.
"""
import json
import pathlib
import runpy
import sys

AUTRES = {"vt_qb_": ("qBittorrent", "vt_bt_"), "vt_am_": ("aMule", "vt_ed2k_"), "vt_em_": ("eMule sous Wine", "vt_ed2k_")}


def ecarts(valeurs: dict[str, float], noms: dict) -> list[tuple[str, str, float, float, float]]:
    """(mesure, logiciel, appli, autre, écart en %), le plus en défaveur de l'appli d'abord."""
    lignes = []
    for cle, autre in valeurs.items():
        for prefixe, (logiciel, notre) in AUTRES.items():
            appli = valeurs.get(notre + cle[len(prefixe):])
            if cle.startswith(prefixe) and appli is not None and autre:
                lignes.append((noms[notre + cle[len(prefixe):]][0], logiciel, appli, autre, (appli / autre - 1) * 100))
    return sorted(lignes, key=lambda ligne: ligne[4])


def arretes(valeurs: dict[str, float], noms: dict) -> list[str]:
    """Bancs qu'un autre logiciel n'a pas finis, avec ce qu'il recevait."""
    fin = "_incomplet_mio_s"
    return [f"{logiciel} n'a pas fini « {noms[notre + cle[len(p):-len(fin)] + '_moyenne_mio_s'][0]} » ({v:.1f} Mio/s)."
            for cle, v in valeurs.items() if cle.endswith(fin) for p, (logiciel, notre) in AUTRES.items() if cle.startswith(p)]


def absents(valeurs: dict[str, float]) -> list[str]:
    """Logiciels sans aucune mesure ce jour-là : dit, pour qu'une comparaison en panne se voie."""
    return [f"{logiciel} : non mesuré." for prefixe, (logiciel, _) in AUTRES.items() if not any(cle.startswith(prefixe) for cle in valeurs)]


def tableau(lignes, notes=()) -> str:
    t = ["## L'appli face aux autres logiciels (VT-M5)", "", "| Banc | Logiciel | Appli | Autre | Écart |", "|---|---|---:|---:|---:|"]
    t += [f"| {nom} | {logiciel} | {a:.1f} Mio/s | {b:.1f} Mio/s | {e:+.0f} % |" for nom, logiciel, a, b, e in lignes]
    retard = list(dict.fromkeys(nom for nom, _, _, _, e in lignes if e < 0))  # un banc compte une fois
    return "\n".join([*t, "", f"En retard sur {len(retard)} bancs : {', '.join(retard)}." if retard else "Aucun retard sur les bancs finis.", *notes, ""])


if __name__ == "__main__":
    noms = runpy.run_path(str(pathlib.Path(__file__).with_name("tableaux.py")))["VITESSE"]
    mesures = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    print(tableau(ecarts(mesures, noms), arretes(mesures, noms) + absents(mesures)))
