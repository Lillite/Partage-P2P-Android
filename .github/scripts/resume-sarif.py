#!/usr/bin/env python3
"""Rend lisible un rapport SARIF (CodeQL, Android Lint, Detekt, zizmor, Gitleaks, Scorecard).

L'onglet Security de GitHub n'est visible que des administrateurs : ce résumé met aussi les
constats dans le journal du job et en annotations (lisibles par l'API, donc par chaque fil de
travail), et dans le résumé du job. Par défaut, n'échoue jamais : c'est une information.
Avec --bloquant, échoue (code 1) s'il reste un constat de niveau erreur, ou si le rapport manque
ou ne se lit pas : un contrôle qui n'a pas tourné n'est pas un contrôle réussi.

Usage : resume-sarif.py TITRE FICHIER_OU_DOSSIER [--max N] [--bloquant]
"""
import json
import os
import sys
from collections import Counter
from pathlib import Path

NIVEAUX = {"error": "erreur", "warning": "avertissement", "note": "remarque", "none": "info"}


def fichiers(chemin: Path):
    if chemin.is_dir():
        return sorted(chemin.rglob("*.sarif"))
    return [chemin] if chemin.is_file() else []


def lisible(chemin: Path) -> bool:
    """Au moins un rapport, et chacun se lit et contient une analyse."""
    trouves = fichiers(chemin)
    try:
        return bool(trouves) and all(json.loads(f.read_text(encoding="utf-8"))["runs"] for f in trouves)
    except (OSError, ValueError, KeyError, TypeError):
        return False


def constats(chemin: Path):
    for f in fichiers(chemin):
        try:
            sarif = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, ValueError) as e:
            print(f"::warning::{f} illisible : {e}")
            continue
        for run in sarif.get("runs", []):
            regles = {}
            pilote = run.get("tool", {}).get("driver", {})
            for r in pilote.get("rules", []) or []:
                regles[r.get("id")] = r
            for res in run.get("results", []) or []:
                if res.get("baselineState") == "unchanged" or res.get("suppressions"):
                    continue
                regle = res.get("ruleId") or "?"
                niveau = res.get("level") or regles.get(regle, {}).get("defaultConfiguration", {}).get("level", "warning")
                message = (res.get("message", {}).get("text") or "").strip().splitlines()
                lieu = (res.get("locations") or [{}])[0].get("physicalLocation", {})
                yield {
                    "regle": regle,
                    "niveau": niveau,
                    "message": message[0] if message else "",
                    "fichier": relatif(lieu.get("artifactLocation", {}).get("uri", "")),
                    "ligne": lieu.get("region", {}).get("startLine"),
                }


def relatif(uri: str) -> str:
    """Chemin relatif au dépôt (Android Lint écrit des chemins absolus file:///…)."""
    if uri.startswith("file://"):
        uri = uri[len("file://"):]
    racine = os.environ.get("GITHUB_WORKSPACE", os.getcwd()).rstrip("/") + "/"
    return uri[len(racine):] if uri.startswith(racine) else uri


def echapper(texte: str) -> str:
    return texte.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main() -> int:
    args = sys.argv[1:]
    maxi = 30
    bloquant = "--bloquant" in args
    args = [a for a in args if a != "--bloquant"]
    if "--max" in args:
        i = args.index("--max")
        maxi = int(args[i + 1])
        del args[i:i + 2]
    if len(args) != 2:
        print(__doc__)
        return 1 if bloquant else 0
    titre, chemin = args[0], Path(args[1])
    liste = list(constats(chemin))
    par_regle = Counter(c["regle"] for c in liste)
    graves = [c for c in liste if c["niveau"] == "error"]

    print(f"===== {titre} : {len(liste)} constat(s), dont {len(graves)} erreur(s) =====")
    for regle, n in par_regle.most_common():
        print(f"  {n:4d}  {regle}")
    for c in sorted(liste, key=lambda c: (c["niveau"] != "error", c["fichier"], c["ligne"] or 0)):
        ou = f"{c['fichier']}:{c['ligne']}" if c["ligne"] else c["fichier"]
        print(f"- [{NIVEAUX.get(c['niveau'], c['niveau'])}] {c['regle']} {ou} : {c['message']}")

    # Annotations : les plus graves d'abord ; GitHub en garde un nombre limité par job.
    for c in sorted(liste, key=lambda c: c["niveau"] != "error")[:maxi]:
        commande = "error" if c["niveau"] == "error" else "warning"
        proprietes = [f"file={c['fichier']}", f"line={c['ligne']}"] if c["fichier"] and c["ligne"] else []
        proprietes.append("title=" + echapper(f"{titre} ({c['regle']})").replace(",", "%2C").replace(":", "%3A"))
        print(f"::{commande} {','.join(proprietes)}::{echapper(c['message'])}")

    resume = os.environ.get("GITHUB_STEP_SUMMARY")
    if resume:
        with open(resume, "a", encoding="utf-8") as out:
            out.write(f"### {titre}\n\n")
            if not liste:
                out.write("Aucun constat.\n\n")
            else:
                out.write(f"{len(liste)} constat(s), dont {len(graves)} erreur(s).\n\n| Règle | Nombre |\n|---|---|\n")
                for regle, n in par_regle.most_common(20):
                    out.write(f"| `{regle}` | {n} |\n")
                out.write("\n")
    if bloquant and not lisible(chemin):
        print(f"::error::{titre} : rapport absent ou illisible ({chemin})")
        return 1
    return 1 if bloquant and graves else 0


if __name__ == "__main__":
    sys.exit(main())
