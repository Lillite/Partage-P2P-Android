#!/usr/bin/env python3
"""Verdict unique des robots d'un commit : statut « Tous les robots » (succès, en attente, échec).

Lancé par .github/workflows/verdict.yml chaque fois qu'un robot finit sur une pull request ou dans
la file de fusion. Il lit toutes les exécutions du même commit et du même événement, puis pose
le statut « Tous les robots » sur ce commit. Ce statut est celui que la règle de main exige : une
PR n'entre dans la file, et la file ne fusionne, que si TOUS les robots sont verts, tests lourds
compris, et pas seulement les trois contrôles requis historiques.

- Un robot encore en cours ou en file : statut « en attente ».
- Un robot en échec depuis moins de DELAI secondes et pas encore relancé deux fois : on attend
  (relance.yml décide en général en une à deux minutes, davantage s'il attend une machine, s'il
  s'agit d'une panne passagère) puis on relit.
  Une relance remet l'exécution « en file » : le statut reste « en attente », et la fin de la
  relance redéclenche ce verdict.
- Dans la file de fusion, chaque robot déclaré pour « merge_group » doit avoir tourné : un robot
  absent est un échec (jamais un succès par oubli).
- Pour une PR, les exécutions « pull_request_target » comptent avec la PR tant qu'un robot de
  main déclare encore ce déclencheur (aucun aujourd'hui : GitHub le refuse par défaut sur un dépôt
  public). Sans robot qui le déclare, une ancienne exécution restée sur un commit (échec au
  démarrage d'avant la correction) ne vient plus d'aucun robot actuel et n'est pas lue.
- Les robots qui ne testent rien (étiquettes, auto-fusion de Dependabot, correctif de forme proposé
  sur la PR) sont ignorés.
"""
import datetime
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

CONTEXTE = "Tous les robots"
DELAI = 600
IGNORES = {"Étiquettes des PR", "Dependabot auto-fusion", "Relance des robots", "Verdict des robots",
           "Corrections de forme"}
VERTS = {"success", "skipped", "neutral"}


def attendus_file(dossier):
    """Noms des robots déclarés pour la file de fusion (« merge_group: » dans leur « on: »)."""
    noms = set()
    for f in sorted(os.listdir(dossier)):
        if not f.endswith((".yml", ".yaml")):
            continue
        with open(os.path.join(dossier, f), encoding="utf-8") as fh:
            texte = fh.read()
        m = re.search(r"^name:\s*(.+?)\s*$", texte, flags=re.M)
        if m and re.search(r"^  merge_group:", texte, flags=re.M):
            noms.add(m.group(1).strip("'\""))
    return noms - IGNORES


def derniers(runs):
    """La dernière exécution de chaque robot (une PR rouverte peut en avoir deux pour un commit)."""
    par = {}
    for r in runs:
        if r["name"] in IGNORES:
            continue
        if r["name"] not in par or r["created_at"] > par[r["name"]]["created_at"]:
            par[r["name"]] = r
    return par


def age(r, maintenant):
    fin = datetime.datetime.strptime(r["updated_at"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=datetime.timezone.utc)
    return (maintenant - fin).total_seconds()


def decider(runs, attendus, maintenant):
    """(état, description, secondes à attendre avant de relire ; 0 = verdict final)."""
    par = derniers(runs)
    manquants = sorted(attendus - set(par))
    en_cours = sorted(n for n, r in par.items() if r["status"] != "completed")
    rouges = [r for n, r in sorted(par.items()) if r["status"] == "completed" and r["conclusion"] not in VERTS]
    if en_cours:
        return "pending", "%d robot(s) en cours : %s" % (len(en_cours), ", ".join(en_cours)), 0
    recents = [r for r in rouges if r["run_attempt"] < 3 and age(r, maintenant) < DELAI]
    if recents:
        return "pending", "relance possible : %s" % ", ".join(r["name"] for r in recents), \
            max(1, int(DELAI - min(age(r, maintenant) for r in recents)) + 5)
    if rouges:
        return "failure", "en échec : %s" % ", ".join("%s (%s)" % (r["name"], r["conclusion"]) for r in rouges), 0
    if manquants:
        return "failure", "robot(s) absent(s) de la file : %s" % ", ".join(manquants), 0
    if not par:
        return "pending", "aucun robot lancé pour l'instant", 0
    return "success", "%d robots verts" % len(par), 0


def api(methode, chemin, corps=None, essais=4):
    """Appel de l'API, réessayé (2, 4, 8 s) sur une panne réseau ou une erreur 5xx/429."""
    for n in range(essais):
        try:
            return appel(methode, chemin, corps)
        except urllib.error.HTTPError as e:
            if e.code < 500 and e.code != 429 or n == essais - 1:
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            if n == essais - 1:
                raise
        time.sleep(2 ** (n + 1))


def appel(methode, chemin, corps=None):
    req = urllib.request.Request(
        "https://api.github.com/" + chemin, method=methode,
        data=json.dumps(corps).encode() if corps is not None else None,
        headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"], "Accept": "application/vnd.github+json",
                 "X-GitHub-Api-Version": "2022-11-28", "User-Agent": "partage-p2p-verdict"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def declare_pull_request_target(dossier):
    """Vrai si un robot de main se déclenche encore sur « pull_request_target »."""
    for f in sorted(os.listdir(dossier)):
        if f.endswith((".yml", ".yaml")):
            with open(os.path.join(dossier, f), encoding="utf-8") as fh:
                if re.search(r"^  pull_request_target:", fh.read(), flags=re.M):
                    return True
    return False


def executions(depot, sha, evenement, avec_cible=True):
    runs = []
    evenements = ("pull_request", "pull_request_target") if evenement == "pull_request" and avec_cible else (evenement,)
    for ev in evenements:
        page = 1
        while True:
            lot = api("GET", "repos/%s/actions/runs?head_sha=%s&event=%s&per_page=100&page=%d" % (depot, sha, ev, page))["workflow_runs"]
            for r in lot:
                if ev == "pull_request_target":
                    # Nom à part : jamais confondu avec un robot « pull_request » du même nom.
                    r = dict(r, name=r["name"] + " [pull_request_target]")
                runs.append(r)
            if len(lot) < 100:
                break
            page += 1
    return runs


def principal():
    depot, sha, evenement = os.environ["DEPOT"], os.environ["SHA"], os.environ["EVENEMENT"]
    if evenement == "pull_request_target":
        evenement = "pull_request"
    if evenement not in ("pull_request", "merge_group"):
        print("Événement %s : pas de verdict (seulement les PR et la file de fusion)." % evenement)
        return 0
    dossier = os.path.join(os.path.dirname(__file__), "..", "workflows")
    attendus = attendus_file(dossier) if evenement == "merge_group" else set()
    cible = declare_pull_request_target(dossier)
    for _ in range(6):
        etat, description, attente = decider(executions(depot, sha, evenement, cible), attendus,
                                              datetime.datetime.now(datetime.timezone.utc))
        if not attente:
            break
        print("%s : nouvelle lecture dans %d s." % (description, attente))
        time.sleep(attente)
    print("Verdict %s : %s" % (etat, description))
    if os.environ.get("GITHUB_OUTPUT"):
        # Lu par l'étape suivante de verdict.yml (résumé des échecs sur la PR).
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
            f.write("etat=%s\n" % etat)
    api("POST", "repos/%s/statuses/%s" % (depot, sha), {
        "state": etat, "context": CONTEXTE, "description": description[:139],
        "target_url": "%s/%s/actions/runs/%s" % (os.environ.get("GITHUB_SERVER_URL", "https://github.com"), depot, os.environ.get("GITHUB_RUN_ID", "")),
    })
    return 0


if __name__ == "__main__":
    sys.exit(principal())
