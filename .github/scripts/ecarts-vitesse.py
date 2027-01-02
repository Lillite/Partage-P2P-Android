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

# Bancs que les autres logiciels ne passent pas : uTP (seul notre moteur est des deux côtés), nos propres tampons
PROPRES = {"vt_bt_utp_perte_moyenne_mio_s", "vt_ed2k_petits_tampons_moyenne_mio_s"}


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


def absents(valeurs: dict[str, float], noms: dict) -> list[str]:
    """Chaque mesure qui manque, chez nous ou chez un autre : une comparaison en panne, même en partie, doit se voir."""
    def dit(qui: str, cles: list[str], attendues: list[str]) -> list[str]:
        if not cles:
            return []
        return [f"{qui} : non mesuré." if cles == attendues else f"{qui} : pas de mesure pour {', '.join(f'« {noms[c][0]} »' for c in cles)}."]

    def mesure(prefixe: str, banc: str) -> bool:
        return prefixe + banc in valeurs or prefixe + banc.removesuffix("_mio_s").removesuffix("_moyenne") + "_incomplet_mio_s" in valeurs

    notes = []
    for notre, famille in (("vt_bt_", "BitTorrent"), ("vt_ed2k_", "eMule")):
        attendues = [c for c in noms if c.startswith(notre) and c.endswith("_mio_s") and c not in PROPRES]
        notes += dit(f"L'appli en {famille}", [c for c in attendues if c not in valeurs], attendues)
        for prefixe, (logiciel, n) in AUTRES.items():
            if n == notre:
                notes += dit(logiciel, [c for c in attendues if not mesure(prefixe, c.removeprefix(notre))], attendues)
    return notes


def reprises(valeurs: dict[str, float], noms: dict) -> list[str]:
    """Bancs qu'un autre logiciel n'a finis qu'après un premier échec."""
    return [f"{logiciel} a fini « {noms[notre + cle[len(p):].removesuffix('_essais') + '_moyenne_mio_s'][0]} » à l'essai {v:.0f} seulement."
            for cle, v in valeurs.items() if cle.endswith("_essais") for p, (logiciel, notre) in AUTRES.items() if cle.startswith(p)]


def tableau(lignes, notes=()) -> str:
    t = ["## L'appli face aux autres logiciels (VT-M5)", "", "| Banc | Logiciel | Appli | Autre | Écart |", "|---|---|---:|---:|---:|"]
    t += [f"| {nom} | {logiciel} | {a:.1f} Mio/s | {b:.1f} Mio/s | {e:+.0f} % |" for nom, logiciel, a, b, e in lignes]
    retard = list(dict.fromkeys(nom for nom, _, _, _, e in lignes if e < 0))  # un banc compte une fois
    bilan = f"En retard sur {len(retard)} bancs : {', '.join(retard)}." if retard else "Aucun retard sur les bancs finis." if lignes else "Aucune comparaison possible."
    return "\n".join([*t, "", bilan, *(f"- {note}" for note in notes), ""])


if __name__ == "__main__":
    noms = runpy.run_path(str(pathlib.Path(__file__).with_name("tableaux.py")))["VITESSE"]
    mesures = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    print(tableau(ecarts(mesures, noms), arretes(mesures, noms) + reprises(mesures, noms) + absents(mesures, noms)))
