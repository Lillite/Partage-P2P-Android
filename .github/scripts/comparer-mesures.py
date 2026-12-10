#!/usr/bin/env python3
"""Compare les mesures Macrobenchmark (JSON) d'une version à celles de main.

Écrit un tableau Markdown (résumé de l'exécution) et un avertissement GitHub par mesure
dégradée de plus de SEUIL. Ne fait jamais échouer la CI : c'est une information.
Usage : comparer-mesures.py <dossier des mesures> <dossier des mesures de main>
"""
import json
import pathlib
import sys

SEUIL = 0.25  # 25 % : l'émulateur de la CI est bruyant, en dessous ce n'est pas significatif.

# Mesures où plus petit = mieux (temps, mémoire, images lentes). Les autres sont ignorées.
SUIVIES = {
    "timeToInitialDisplayMs": "Démarrage : premier affichage (ms)",
    "timeToFullDisplayMs": "Démarrage : affichage complet (ms)",
    "frameDurationCpuMs": "Durée d'une image (ms)",
    "frameOverrunMs": "Retard des images (ms)",
    "memoryHeapSizeMaxKb": "Mémoire Java max (Ko)",
    "memoryHeapSizeLastKb": "Mémoire Java (Ko)",
    "memoryRssAnonMaxKb": "Mémoire totale max (Ko)",
    "memoryRssAnonLastKb": "Mémoire totale (Ko)",
}


def lire(dossier: str) -> dict:
    valeurs = {}
    for f in pathlib.Path(dossier).glob("*.json"):
        try:
            data = json.loads(f.read_text())
        except (OSError, ValueError):
            continue
        for b in data.get("benchmarks", []):
            nom = b.get("name", "?")
            for metrique, v in b.get("metrics", {}).items():
                if metrique in SUIVIES and "median" in v:
                    valeurs[(nom, metrique)] = float(v["median"])
            for metrique, v in b.get("sampledMetrics", {}).items():
                if metrique in SUIVIES and "P50" in v:
                    valeurs[(nom, metrique)] = float(v["P50"])
    return valeurs


def main() -> None:
    actuelles = lire(sys.argv[1])
    reference = lire(sys.argv[2]) if len(sys.argv) > 2 else {}
    print("## Performances (émulateur, médianes)\n")
    if not reference:
        print("Pas encore de mesures de main pour comparer : celles-ci serviront de référence.\n")
    print("| Mesure | Test | Cette version | main | Écart |")
    print("|---|---|---:|---:|---:|")
    for (nom, metrique), v in sorted(actuelles.items()):
        ref = reference.get((nom, metrique))
        ecart = ""
        if ref:
            r = (v - ref) / ref
            ecart = f"{r:+.0%}"
            if r > SEUIL:
                ecart += " (dégradé)"
                print(f"::warning::{SUIVIES[metrique]} ({nom}) : {ref:.0f} → {v:.0f} ({r:+.0%})", file=sys.stderr)
            elif r < -SEUIL:
                ecart += " (mieux)"
        print(f"| {SUIVIES[metrique]} | {nom} | {v:.1f} | {f'{ref:.1f}' if ref is not None else '–'} | {ecart} |")
    sans = actuelles.get(("demarrageSansProfil", "timeToInitialDisplayMs"))
    avec = actuelles.get(("demarrageAvecProfil", "timeToInitialDisplayMs"))
    if sans and avec:
        print(f"\nGain du profil de démarrage : {sans:.0f} ms → {avec:.0f} ms ({(avec - sans) / sans:+.0%}).")


if __name__ == "__main__":
    main()
