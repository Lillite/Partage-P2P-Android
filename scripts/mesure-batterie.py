#!/usr/bin/env python3
"""
PF-G6 : mesure de la consommation de l'appli sur un vrai téléphone, relié par adb (câble USB ou
adb sans fil).

Usage : python3 scripts/mesure-batterie.py [--minutes 30] [--paquet fr.lillite.partage]

1. Remet à zéro les statistiques de batterie d'Android (dumpsys batterystats --reset).
2. Demande d'éteindre l'écran. Relié par câble USB, le téléphone charge : Android est alors mis
   « sur batterie » (dumpsys battery unplug) pour compter quand même, remis à la fin ; le niveau
   de batterie n'a pas de sens dans ce cas et n'est pas donné. Pour le niveau aussi, utiliser
   adb sans fil (adb pair, puis adb connect) et débrancher le câble.
3. Attend la durée voulue, puis relit le niveau de batterie et les statistiques de l'appli :
   temps de verrous (wake locks), Wi-Fi, réveils, énergie estimée.

Rien n'est changé dans l'appli ni dans le téléphone, sauf la remise à zéro des statistiques.
Le rapport complet est écrit dans batterie-<date>.txt ; le résumé est affiché.
"""
import argparse
import datetime
import re
import subprocess
import time

PAQUET = "fr.lillite.partage"
# Lignes utiles de « dumpsys batterystats <paquet> » (le format change selon les versions d'Android :
# on garde toute ligne qui parle de ces sujets plutôt que de lire des colonnes).
SUJETS = re.compile(r"(wake ?lock|wifi|wakeup|alarm|estimated power|power use|mah|cpu:|foreground service|job)", re.I)


def adb(*args: str) -> str:
    return subprocess.run(["adb", "shell", *args], capture_output=True, text=True, check=True).stdout


def niveau(dumpsys_battery: str) -> int | None:
    """Le niveau de batterie (%) lu dans « dumpsys battery »."""
    m = re.search(r"^\s*level:\s*(\d+)", dumpsys_battery, re.M)
    return int(m.group(1)) if m else None


def branche(dumpsys_battery: str) -> bool:
    """Vrai si un chargeur (secteur, USB ou sans fil) est branché."""
    return any(re.search(rf"^\s*{k} powered:\s*true", dumpsys_battery, re.M) for k in ("AC", "USB", "Wireless"))


def lignes_utiles(stats: str) -> list[str]:
    return [l.rstrip() for l in stats.splitlines() if SUJETS.search(l)]


def resume(avant: int | None, apres: int | None, minutes: float, utiles: list[str], simule: bool = False) -> str:
    out = [f"Durée : {minutes:.0f} min"]
    if simule:
        out.append("Téléphone sur câble USB : « sur batterie » simulé, niveau de batterie non mesuré (il charge).")
    if avant is not None and apres is not None:
        baisse = avant - apres
        par_heure = baisse * 60 / minutes if minutes > 0 else 0
        out.append(f"Batterie : {avant} % → {apres} % ({baisse} points, {par_heure:.1f} points par heure, tout le téléphone)")
    out.append("Statistiques de l'appli (Android) :")
    out += [f"  {l.strip()}" for l in utiles] or ["  (aucune ligne : l'appli n'a rien consommé de mesurable)"]
    return "\n".join(out)


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--minutes", type=float, default=30)
    p.add_argument("--paquet", default=PAQUET)
    a = p.parse_args()
    input("Éteignez l'écran du téléphone (bouton marche), puis appuyez sur Entrée ici… ")
    debut = adb("dumpsys", "battery")
    simule = branche(debut)
    if simule:
        adb("dumpsys", "battery", "unplug")
    try:
        adb("dumpsys", "batterystats", "--reset")
        t0 = time.monotonic()
        time.sleep(a.minutes * 60)
        fin = adb("dumpsys", "battery")
        stats = adb("dumpsys", "batterystats", a.paquet)
    finally:
        if simule:
            adb("dumpsys", "battery", "reset")
    minutes = (time.monotonic() - t0) / 60
    avant, apres = (None, None) if simule else (niveau(debut), niveau(fin))
    texte = resume(avant, apres, minutes, lignes_utiles(stats), simule)
    nom = f"batterie-{datetime.datetime.now():%Y%m%d-%H%M}.txt"
    with open(nom, "w", encoding="utf-8") as f:
        f.write(texte + "\n\n--- dumpsys batterystats complet ---\n" + stats)
    print(texte)
    print(f"\nRapport complet : {nom}")


if __name__ == "__main__":
    main()
