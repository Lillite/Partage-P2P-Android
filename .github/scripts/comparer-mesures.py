#!/usr/bin/env python3
"""Compare les mesures Macrobenchmark (JSON) d'une version à celles de main.

Écrit un tableau Markdown (résumé de l'exécution) et un avertissement GitHub par mesure
dégradée de plus de SEUIL. Ne fait jamais échouer la CI : c'est une information.
Usage : comparer-mesures.py <dossier des mesures> <dossier des mesures de main>
"""
import json
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import mesures_repetees as mr  # noqa: E402  (règle commune du cahier MR)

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


def lire_releves(dossier: str) -> dict:
    """MR-2 : les relevés bruts (« runs » de Macrobenchmark) de chaque mesure suivie, quand il y en a."""
    releves = {}
    for f in pathlib.Path(dossier).glob("*.json"):
        try:
            data = json.loads(f.read_text())
        except (OSError, ValueError):
            continue
        for b in data.get("benchmarks", []):
            for metrique, v in b.get("metrics", {}).items():
                runs = v.get("runs") if isinstance(v, dict) else None
                if libelle(metrique) and isinstance(runs, list) and all(isinstance(x, (int, float)) for x in runs):
                    releves[(b.get("name", "?"), metrique)] = [float(x) for x in runs]
    return releves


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


def releves_reference(dossier: str, meme_machine: bool) -> dict:
    """
    MR-1 : les relevés de la référence. À machine égale, ses relevés bruts ; sinon, la valeur de
    chacune des exécutions passées de main (des relevés indépendants, chacun une médiane), lues
    comme lire_reference (sous-dossiers et racine) et ramenées chacune à la vitesse de machine de la
    référence par son propre étalon : sinon la dispersion des machines passerait pour du bruit.
    Une exécution sans étalon utilisable n'apporte pas de relevé.
    """
    if meme_machine:
        return lire_releves(dossier)
    racine = pathlib.Path(dossier)
    if not racine.is_dir():
        return {}
    dossiers = sorted((d for d in racine.iterdir() if d.is_dir()), key=lambda d: int(d.name) if d.name.isdigit() else -1)[-HISTORIQUE:]
    executions = [lire(str(d)) for d in dossiers]
    if any(racine.glob("*.json")):
        executions.append(lire(dossier))
    executions = [e for e in executions if e]
    reference = {k: mediane([e[k] for e in executions if k in e]) for k in {k for e in executions for k in e}}
    releves = {}
    for e in executions:
        f = facteur_machine(e, reference)
        if f is None:
            continue
        for k, v in e.items():
            if k != ETALON:
                releves.setdefault(k, []).append(corrigee(k[1], v, f))
    return releves


def juge_mr(cle: tuple, ref_releves: dict, releves: dict, facteur: float | None) -> dict | None:
    """
    MR-4, MR-5 : le verdict des mesures répétées pour un écart qui dépasse le seuil, avec les
    relevés des deux côtés (la valeur de cette version corrigée par l'étalon, comme son écart).
    None quand un côté a moins de 3 relevés : le jugement d'avant s'applique seul.
    """
    avant, apres = ref_releves.get(cle), releves.get(cle)
    if not avant or not apres or len(avant) < mr.RELEVES_MIN or len(apres) < mr.RELEVES_MIN:
        return None
    _, metrique = cle
    apres = [corrigee(metrique, v, facteur) for v in apres]
    return mr.juger(avant, apres, seuil(metrique))


# PF-H9 : avec --meme-machine, la référence a été mesurée sur la même machine, dans le même passage.
# Les temps ne sont alors pas corrigés : l'étalon n'y serait que du bruit. Un écart de l'étalon entre
# les deux côtés au-delà de DERIVE_MAX dit seulement que la machine a changé de vitesse en cours de passage.
DERIVE_MAX = 0.10


def ecarts(actuelles: dict, reference: dict, facteur: float | None):
    """(test, mesure, valeur, référence, écart brut, écart corrigé, écart jugé) pour chaque mesure suivie."""
    for (nom, metrique), v in sorted(actuelles.items()):
        ref = reference.get((nom, metrique))
        if not ref or (nom, metrique) == ETALON:
            yield nom, metrique, v, ref, None, None, None
            continue
        # Le retard des images est souvent négatif (marge avant l'échéance) : l'écart se rapporte
        # à sa valeur absolue, sinon une marge plus grande (-8 → -10 ms) passait pour +23 % (PR 321).
        brut = (v - ref) / abs(ref)
        rc = (corrigee(metrique, v, facteur) - ref) / abs(ref)
        yield nom, metrique, v, ref, brut, rc, ecart_juge(nom, metrique, brut, rc)


def a_reverifier(actuelles: dict, reference: dict, facteur: float | None) -> list[str]:
    """
    PF-H9 sur une PR : les tests à mesurer aussi sur la référence, à machine égale, parce que la
    comparaison avec les exécutions passées de main les dit dégradés. L'étalon en fait partie dès
    qu'il y a un test, pour voir si la machine a changé de vitesse entre les deux mesures.
    """
    # Pour choisir, le plus grand des deux écarts : une lenteur qu'une machine rapide cache dans
    # l'écart brut, ou qu'une machine lente gonfle, est revérifiée ; c'est la machine égale qui juge.
    # Une mesure sans historique est revérifiée aussi : rien d'autre ne pourrait la juger.
    tests = set()
    for nom, metrique, _, ref, brut, rc, _ in ecarts(actuelles, reference, facteur):
        if (nom, metrique) == ETALON:
            continue
        if ref is None or max(brut, rc) > seuil(metrique):
            tests.add(nom)
    tests.discard(ETALON[0])
    return sorted(tests) + [ETALON[0]] if tests else []


def lire_tests(dossier: str | None) -> set:
    """Les tests mesurés sur la référence (tests.txt), quand seuls certains l'ont été."""
    if not dossier:
        return set()
    f = pathlib.Path(dossier) / "tests.txt"
    try:
        return {ligne.strip() for ligne in f.read_text().splitlines() if ligne.strip()}
    except OSError:
        return set()


def option(args: list, nom: str) -> str | None:
    """Valeur de « nom DOSSIER », retirée de args."""
    if nom not in args:
        return None
    i = args.index(nom)
    valeur = args[i + 1] if i + 1 < len(args) else None
    del args[i:i + 2]
    return valeur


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
    args = sys.argv[1:]
    meme_machine = "--meme-machine" in args
    liste = "--a-reverifier" in args
    args = [a for a in args if a not in ("--meme-machine", "--a-reverifier")]
    # PF-H9 : ces tests ont été revérifiés sur la référence, à machine égale (tableau suivant).
    dossier_ref = option(args, "--reverifies")
    # Seulement les tests vraiment mesurés sur la référence : un test listé mais sans mesure garde son alerte.
    reverifies = lire_tests(dossier_ref) & {nom for nom, _ in lire(dossier_ref)} if dossier_ref else set()
    actuelles = lire(args[0])
    reference, n = lire_reference(args[1]) if len(args) > 1 else ({}, 0)
    facteur = None if meme_machine else facteur_machine(actuelles, reference)
    releves = lire_releves(args[0])
    ref_releves = releves_reference(args[1], meme_machine) if len(args) > 1 else {}
    if liste:
        print("\n".join(a_reverifier(actuelles, reference, facteur)))
        return
    # Référence partielle (seuls les tests suspects mesurés) : le tableau ne montre qu'eux.
    partielle = meme_machine and bool(lire_tests(args[1] if len(args) > 1 else None))
    if meme_machine and actuelles.get(ETALON) and reference.get(ETALON):
        derive = actuelles[ETALON] / reference[ETALON] - 1
        if abs(derive) > DERIVE_MAX:
            print(f"::notice::Étalon {derive:+.0%} entre cette version et la référence, mesurées sur la même machine : "
                  "sa vitesse a changé pendant le passage, les écarts sont à lire avec prudence.", file=sys.stderr)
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
    degrades, expliques, revus, bruits = [], [], [], []
    for nom, metrique, v, ref, brut, rc, r in ecarts(actuelles, reference, facteur):
        if partielle and ref is None:
            continue
        texte_brut = texte = ""
        if r is not None:
            texte_brut = f"{brut:+.0%}"
            texte = f"{rc:+.0%}"
            if r > seuil(metrique) and nom in reverifies:
                # Rien n'est caché : l'écart reste au tableau, le verdict est celui de la machine égale.
                texte += " (revérifié)"
                revus.append(f"{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({r:+.0%} contre les exécutions passées de main) : "
                             "revérifié à machine égale, voir le tableau suivant.")
            elif r > seuil(metrique):
                j = juge_mr((nom, metrique), ref_releves, releves, facteur)
                if j and j["verdict"] == "bruit":
                    # MR-4 : rien n'est caché, l'écart reste au tableau et en note, avec ses relevés.
                    texte += " (dans le bruit)"
                    bruits.append(f"{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({r:+.0%} après correction), "
                                  f"mais {mr.texte(j)} (règle des mesures répétées, MR-4)")
                else:
                    # MR-5 : des relevés dispersés ne taisent jamais un écart, ils demandent de remesurer.
                    instable = bool(j) and j["verdict"] == "instable"
                    texte += " (dégradé, mesure instable : à remesurer)" if instable else " (dégradé)"
                    suite = f" ; {mr.texte(j)}" if j else ""
                    degrades.append(f"{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({r:+.0%} après correction){suite}")
            elif r < -seuil(metrique):
                texte += " (mieux)"
            if r <= seuil(metrique) and brut > seuil(metrique):
                # Rien n'est caché : l'écart brut dépasse le seuil, la correction l'explique.
                expliques.append(f"{libelle(metrique)} ({nom}) : {ref:.0f} → {v:.0f} ({brut:+.0%} brut, "
                                 f"{r:+.0%} après correction de la vitesse de la machine)")
        elif ref:
            texte_brut = f"{(v - ref) / abs(ref):+.0%}"
            texte = "étalon"
        print(f"| {libelle(metrique)} | {nom} | {v:.1f} | {f'{ref:.1f}' if ref is not None else '–'} | {texte_brut} | {texte} |")
    annoncer("warning", degrades)
    annoncer("notice", revus + expliques + bruits)
    sans = actuelles.get(("demarrageSansProfil", "timeToInitialDisplayMs"))
    avec = actuelles.get(("demarrageAvecProfil", "timeToInitialDisplayMs"))
    if sans and avec:
        print(f"\nGain du profil de démarrage : {sans:.0f} ms → {avec:.0f} ms ({(avec - sans) / sans:+.0%}).")


if __name__ == "__main__":
    main()
