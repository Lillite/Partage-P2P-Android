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


# Étalon de la machine (cahier PF-H7, Mesures.etalonMachine) : démarrage des Réglages d'Android,
# indépendant du code de l'appli. Les machines de la CI n'ont pas la même vitesse d'un passage à
# l'autre (ticket #172) : les temps sont ramenés à la vitesse de la machine de référence.
ETALON = ("etalonMachine", "timeToInitialDisplayMs")
FACTEUR_MIN, FACTEUR_MAX = 0.67, 1.5
# Retard des images : souvent négatif (marge avant l'échéance), il ne se divise pas par la vitesse.
NON_CORRIGEES = {"frameOverrunMs"}


def facteur_machine(actuelles: dict, reference: dict) -> float | None:
    """Vitesse de cette machine par rapport à celle de la référence (2,0 = deux fois plus lente)."""
    v, ref = actuelles.get(ETALON), reference.get(ETALON)
    if not v or not ref or v <= 0 or ref <= 0:
        return None
    f = v / ref
    # Au-delà, ce n'est plus la machine mais l'étalon lui-même qui a changé (autre image
    # d'émulateur, Réglages d'Android mis à jour) : pas de correction, pour ne rien masquer.
    return f if FACTEUR_MIN <= f <= FACTEUR_MAX else None


def corrigee(metrique: str, v: float, facteur: float | None) -> float:
    """Temps ramené à la vitesse de la machine de référence ; la mémoire ne dépend pas de la vitesse."""
    if facteur is None or metrique.startswith("memory") or not metrique.endswith("Ms") or metrique in NON_CORRIGEES:
        return v
    return v / facteur


def ecart_juge(nom: str, metrique: str, brut: float, corr: float) -> float:
    """
    L'écart qui décide « dégradé » ou « mieux ». L'étalon est un démarrage d'appli : il corrige
    les démarrages (tests demarrage*), de même nature. Les images et les changements d'onglet ne
    suivent pas la vitesse d'un démarrage dans la même proportion (22 déc. : machine ×0,81, onglet
    -2 % brut mais +21 % corrigé) ; pour eux, il faut que les deux écarts, brut et corrigé, aillent
    dans le même sens, et c'est le plus petit qui compte. Une vraie lenteur, sur une machine de
    même vitesse, dépasse le seuil dans les deux.
    """
    if nom.startswith("demarrage"):
        return corr
    if brut > 0 and corr > 0:
        return min(brut, corr)
    if brut < 0 and corr < 0:
        return max(brut, corr)
    return 0.0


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


# Ticket #172 : une seule exécution de main pour référence ne suffit pas. Le même code donne, d'une
# exécution à l'autre, de 8,3 à 17,8 ms par image pour la recherche (22-23 déc.), bien au-delà de
# ce que l'étalon explique. La référence est donc la médiane des HISTORIQUE dernières exécutions
# de main, mesure par mesure (étalon compris) : une exécution isolée lente ou rapide ne fait plus
# une fausse alerte, une vraie lenteur durable reste vue.
HISTORIQUE = 5


def mediane(valeurs: list) -> float:
    v = sorted(valeurs)
    n = len(v)
    return v[n // 2] if n % 2 else (v[n // 2 - 1] + v[n // 2]) / 2


def lire_reference(dossier: str) -> tuple[dict, int]:
    """
    Médiane, mesure par mesure, des exécutions gardées dans [dossier] : un sous-dossier par
    exécution (les HISTORIQUE plus récentes), ou les fichiers à la racine (ancienne référence
    unique, encore lue). Rend aussi le nombre d'exécutions lues.
    """
    racine = pathlib.Path(dossier)
    if not racine.is_dir():
        return {}, 0
    executions = [lire(str(d)) for d in sorted((d for d in racine.iterdir() if d.is_dir()), key=lambda d: int(d.name) if d.name.isdigit() else -1)[-HISTORIQUE:]]
    if any(racine.glob("*.json")):
        executions.append(lire(dossier))
    executions = [e for e in executions if e]
    cles = {k for e in executions for k in e}
    return {k: mediane([e[k] for e in executions if k in e]) for k in cles}, len(executions)


# GitHub ne garde que 10 annotations de chaque niveau par étape : au-delà, les suivantes sont
# perdues, et le robot « Tests instables signalés » ne peut plus garantir qu'aucune rechute n'a
# été perdue dans le job (il échoue à 10 avertissements). Les premières restent chacune une
# annotation, les autres sont réunies dans une seule, qui les cite toutes : rien n'est perdu.
# 4 (donc 5 annotations au plus) laisse la place aux avertissements des autres étapes du job :
# 2 essais ratés du NDK et 2 de CMake (.github/actions/ndk), soit 9 au pire, sous la limite.
ANNOTATIONS_SEULES = 4


def annoncer(niveau: str, messages: list, sortie=sys.stderr) -> None:
    """Une annotation par message tant qu'il y en a au plus ANNOTATIONS_SEULES + 1 ; sinon les
    ANNOTATIONS_SEULES premières, puis une seule qui réunit toutes les autres."""
    if len(messages) <= ANNOTATIONS_SEULES + 1:
        seules, reste = messages, []
    else:
        seules, reste = messages[:ANNOTATIONS_SEULES], messages[ANNOTATIONS_SEULES:]
    def echappe(m: str) -> str:
        # Seuls %, retour chariot et retour à la ligne sont décodés dans le message d'une annotation.
        return m.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    for m in seules:
        print(f"::{niveau}::{echappe(m)}", file=sortie)
    if reste:
        # %0A : retour à la ligne dans une annotation GitHub.
        print(f"::{niveau}::{len(reste)} autres écarts (tous dans le tableau du résumé) :%0A"
              + "%0A".join(echappe(m) for m in reste), file=sortie)


def main() -> None:
    actuelles = lire(sys.argv[1])
    reference, n = lire_reference(sys.argv[2]) if len(sys.argv) > 2 else ({}, 0)
    facteur = facteur_machine(actuelles, reference)
    print("## Performances (émulateur, médianes)\n")
    if not reference:
        print("Pas encore de mesures de main pour comparer : celles-ci serviront de référence.\n")
    if n > 1:
        print(f"Référence : médiane des {n} dernières exécutions de main, mesure par mesure.\n")
    if facteur is not None:
        print(f"Vitesse de la machine (étalon : démarrage des Réglages d'Android) : ×{facteur:.2f} "
              "par rapport à la référence ; les temps sont jugés après correction.\n")
    print("| Mesure | Test | Cette version | main | Écart brut | Écart corrigé |")
    print("|---|---|---:|---:|---:|---:|")
    degrades, expliques = [], []
    for (nom, metrique), v in sorted(actuelles.items()):
        ref = reference.get((nom, metrique))
        brut = ecart = ""
        if ref and (nom, metrique) != ETALON:
            brut = f"{(v - ref) / ref:+.0%}"
            rc = (corrigee(metrique, v, facteur) - ref) / ref
            r = ecart_juge(nom, metrique, (v - ref) / ref, rc)
            ecart = f"{rc:+.0%}"
            if r > seuil(metrique):
                ecart += " (dégradé)"
                degrades.append(f"{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({r:+.0%} après correction)")
            elif r < -seuil(metrique):
                ecart += " (mieux)"
            if r <= seuil(metrique) and (v - ref) / ref > seuil(metrique):
                # Rien n'est caché : l'écart brut dépasse le seuil, la correction l'explique.
                expliques.append(f"{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({(v - ref) / ref:+.0%} brut, "
                                 f"{r:+.0%} après correction de la vitesse de la machine)")
        elif ref:
            brut = f"{(v - ref) / ref:+.0%}"
            ecart = "étalon"
        print(f"| {libelle(metrique)} | {nom} | {v:.1f} | {f'{ref:.1f}' if ref is not None else '–'} | {brut} | {ecart} |")
    annoncer("warning", degrades)
    annoncer("notice", expliques)
    sans = actuelles.get(("demarrageSansProfil", "timeToInitialDisplayMs"))
    avec = actuelles.get(("demarrageAvecProfil", "timeToInitialDisplayMs"))
    if sans and avec:
        print(f"\nGain du profil de démarrage : {sans:.0f} ms → {avec:.0f} ms ({(avec - sans) / sans:+.0%}).")


if __name__ == "__main__":
    main()
