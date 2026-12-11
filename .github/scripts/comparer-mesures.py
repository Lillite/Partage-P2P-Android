#!/usr/bin/env python3
"""Compare les mesures Macrobenchmark (JSON) d'une version à celles de main.

Écrit un tableau Markdown (résumé de l'exécution) et un avertissement GitHub par mesure
dégradée de plus de SEUIL. Ne fait jamais échouer la CI : c'est une information.
Usage : comparer-mesures.py <dossier des mesures> <dossier des mesures de main>
"""
import json
import pathlib
import sys

SEUIL = 0.25  # 25 % : seuil par défaut, l'émulateur de la CI est bruyant.

# Seuils par genre de mesure (cahier PF-H2) : les temps varient beaucoup sur un émulateur, la
# mémoire moins. Médianes de 10 passages (Mesures.kt). Information seulement, jamais bloquant.
SEUIL_TEMPS = 0.20
SEUIL_MEMOIRE = 0.10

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
    # Changement d'onglet, du toucher à la page affichée (cahier PF-C12)
    "Partage.ongletMaxMs": "Changement d'onglet, le plus lent (ms)",
    "Partage.ongletAverageMs": "Changement d'onglet, moyenne (ms)",
}

# Étapes nommées du lancement (TraceSectionMetric, cahier PF-H4) : « Partage.moteursFirstMs »…
ETAPES = {
    "Partage.lancement": "Étape : lancement du processus (ms)",
    "Partage.journal": "Étape : journal et rapports (ms)",
    "Partage.reglages": "Étape : réglages (ms)",
    "Partage.moteurs": "Étape : construction des moteurs (ms)",
    "Partage.activite": "Étape : écran principal (ms)",
}


def libelle(metrique: str) -> str | None:
    """Libellé d'une mesure suivie, ou None si elle ne l'est pas."""
    if metrique in SUIVIES:
        return SUIVIES[metrique]
    for nom, texte in ETAPES.items():
        if metrique.startswith(nom) and metrique.endswith("Ms"):
            return texte
    return None


def seuil(metrique: str) -> float:
    if metrique.startswith("memory"):
        return SEUIL_MEMOIRE
    if metrique.endswith("Ms"):
        return SEUIL_TEMPS
    return SEUIL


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
                if libelle(metrique) and "median" in v:
                    valeurs[(nom, metrique)] = float(v["median"])
            for metrique, v in b.get("sampledMetrics", {}).items():
                if libelle(metrique) and "P50" in v:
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
            if r > seuil(metrique):
                ecart += " (dégradé)"
                print(f"::warning::{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({r:+.0%})", file=sys.stderr)
            elif r < -seuil(metrique):
                ecart += " (mieux)"
        print(f"| {libelle(metrique)} | {nom} | {v:.1f} | {f'{ref:.1f}' if ref is not None else '–'} | {ecart} |")
    sans = actuelles.get(("demarrageSansProfil", "timeToInitialDisplayMs"))
    avec = actuelles.get(("demarrageAvecProfil", "timeToInitialDisplayMs"))
    if sans and avec:
        print(f"\nGain du profil de démarrage : {sans:.0f} ms → {avec:.0f} ms ({(avec - sans) / sans:+.0%}).")


if __name__ == "__main__":
    main()
