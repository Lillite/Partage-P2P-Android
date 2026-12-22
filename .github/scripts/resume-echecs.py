#!/usr/bin/env python3
"""Résumé court des échecs d'une PR, posté en commentaire (cahier CI, point c).

Lancé par .github/workflows/verdict.yml juste après le verdict « Tous les robots » d'un commit de
PR. Ce verdict ne dit que le nom des robots rouges ; ce résumé dit, sans ouvrir l'interface :

- chaque robot en échec, avec sa conclusion et le lien vers son exécution ;
- chaque job en échec de ce robot, avec ses premières lignes d'erreur (##[error], tests FAILED,
  « What went wrong », assertions, erreurs Kotlin) et ses annotations d'échec.

Un seul commentaire par PR, repéré par MARQUE, mis à jour à chaque verdict final : il décrit
toujours le dernier commit. Quand tout redevient vert, il le dit (le commentaire reste, rien n'est
effacé). Un verdict « en attente » ne change rien. Le texte des journaux vient du code de la PR :
il est mis dans des blocs de code (aucune mention @ ni lien actif) et tronqué.

Variables : GH_TOKEN, DEPOT, SHA, ETAT (success | failure | pending), GITHUB_RUN_ID.
"""
import importlib.util
import json
import os
import re
import sys
import urllib.error
import urllib.request

ICI = os.path.dirname(os.path.abspath(__file__))
_spec = importlib.util.spec_from_file_location("verdict", os.path.join(ICI, "verdict.py"))
verdict = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(verdict)

MARQUE = "<!-- resume-echecs -->"
ROUGES = {"failure", "timed_out", "cancelled", "startup_failure", "action_required", "stale"}
MOTIFS = re.compile(r"##\[error\]|\bFAILED\b|^FAILURE:|What went wrong|AssertionError|Assertion failed|^e: |Exception:|"
                    r"\berror:|Error:|exit code [1-9]")
MAX_LIGNES = 12
MAX_LONGUEUR = 220
MAX_JOBS = 6
MAX_ANNOTATIONS = 5
HORODATAGE = re.compile(r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?Z ")
ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")


def nettoyer(ligne):
    """Une ligne de journal sûre dans un bloc de code : sans horodatage ni couleurs, ni ``` qui
    fermerait le bloc, tronquée."""
    ligne = ANSI.sub("", HORODATAGE.sub("", ligne.rstrip("\r\n")))
    ligne = ligne.replace("```", "'''").replace("\t", "    ")
    if len(ligne) > MAX_LONGUEUR:
        ligne = ligne[:MAX_LONGUEUR - 1] + "…"
    return ligne


def lignes_erreur(journal, maximum=MAX_LIGNES):
    """Les premières lignes d'erreur d'un journal de job, sans doublon, dans l'ordre."""
    vues, out = set(), []
    for brute in journal.splitlines():
        propre = ANSI.sub("", HORODATAGE.sub("", brute))
        if not MOTIFS.search(propre):
            continue
        ligne = nettoyer(brute).strip()
        if not ligne or ligne in vues:
            continue
        vues.add(ligne)
        out.append(ligne)
        if len(out) >= maximum:
            break
    return out


def corps_echec(sha, robots, lien_verdict):
    """Texte du commentaire. robots : [{nom, conclusion, url, jobs: [{nom, url, lignes, annotations}]}]."""
    t = [MARQUE, f"### Robots en échec sur `{sha[:10]}`", ""]
    t.append(f"{len(robots)} robot(s) en échec. Le détail complet : `scripts/resultats-ci.sh <numéro de la PR>` "
             f"ou [le verdict]({lien_verdict}).")
    for r in robots:
        t += ["", f"**[{r['nom']}]({r['url']})** : {r['conclusion']}"]
        if not r["jobs"]:
            t.append("- aucun job en échec lisible (exécution annulée ou tombée avant son premier job)")
        for j in r["jobs"][:MAX_JOBS]:
            t.append(f"- [{j['nom']}]({j['url']})")
            extrait = j["annotations"] + j["lignes"]
            if extrait:
                t += ["  ```text"] + ["  " + nettoyer(x) for x in extrait] + ["  ```"]
            else:
                t.append("  (aucune ligne d'erreur reconnue : lire le journal)")
        if len(r["jobs"]) > MAX_JOBS:
            t.append(f"- … et {len(r['jobs']) - MAX_JOBS} autre(s) job(s) en échec")
    t += ["", "_Résumé tenu à jour par le robot « Verdict des robots » à chaque verdict final de cette PR._"]
    return "\n".join(t)


def corps_vert(sha, ancien):
    """Tout est vert : le commentaire le dit, et garde en dessous le dernier résumé d'échec."""
    t = [MARQUE, f"### Tous les robots sont verts sur `{sha[:10]}`", "",
         "Les échecs résumés auparavant sur cette PR sont réglés."]
    reste = ancien.split("\n<details>", 1)
    precedent = reste[0].replace(MARQUE, "").strip()
    if precedent.startswith("### Robots en échec"):
        t += ["", "<details><summary>Dernier résumé d'échec</summary>", "", precedent, "", "</details>"]
    elif len(reste) > 1:
        t += ["", "<details>" + reste[1]]
    return "\n".join(t)


class SansRedirection(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def journal(depot, job_id):
    """Journal d'un job : l'API renvoie vers un stockage signé, lu SANS le jeton (le jeton ne
    doit pas partir vers un autre hôte). Vide si le journal n'existe plus."""
    req = urllib.request.Request(
        f"https://api.github.com/repos/{depot}/actions/jobs/{job_id}/logs",
        headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"], "User-Agent": "partage-p2p-resume",
                 "Accept": "application/vnd.github+json"})
    ouvreur = urllib.request.build_opener(SansRedirection)
    try:
        with ouvreur.open(req, timeout=30) as r:
            return r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 303, 307, 308) and e.headers.get("Location"):
            try:
                with urllib.request.urlopen(e.headers["Location"], timeout=60) as r:
                    return r.read().decode("utf-8", "replace")
            except (urllib.error.URLError, TimeoutError, ConnectionError):
                return ""
        return ""
    except (urllib.error.URLError, TimeoutError, ConnectionError):
        return ""


def annotations(depot, job_id):
    try:
        lot = verdict.api("GET", f"repos/{depot}/check-runs/{job_id}/annotations?per_page=50")
    except urllib.error.HTTPError:
        return []
    out = []
    for a in lot:
        if a.get("annotation_level") == "failure":
            msg = (a.get("message") or "").split("\n")[0]
            out.append(f"[{a.get('path', '')}:{a.get('start_line', '')}] {a.get('title') or ''} {msg}".strip())
        if len(out) >= MAX_ANNOTATIONS:
            break
    return out


def robots_rouges(depot, sha):
    runs = verdict.executions(depot, sha, "pull_request")
    rouges = []
    for nom, r in sorted(verdict.derniers(runs).items()):
        if r["status"] != "completed" or r["conclusion"] not in ROUGES:
            continue
        jobs = []
        for j in verdict.api("GET", f"repos/{depot}/actions/runs/{r['id']}/jobs?per_page=100")["jobs"]:
            if j.get("conclusion") in ROUGES:
                jobs.append({"nom": j["name"], "url": j["html_url"], "annotations": annotations(depot, j["id"]),
                             "lignes": lignes_erreur(journal(depot, j["id"]))})
        rouges.append({"nom": nom, "conclusion": r["conclusion"], "url": r["html_url"], "jobs": jobs})
    return rouges


def commentaire_existant(depot, pr):
    page = 1
    while True:
        lot = verdict.api("GET", f"repos/{depot}/issues/{pr}/comments?per_page=100&page={page}")
        for c in lot:
            if MARQUE in (c.get("body") or "") and c.get("user", {}).get("type") == "Bot":
                return c
        if len(lot) < 100:
            return None
        page += 1


def principal():
    depot, sha, etat = os.environ["DEPOT"], os.environ["SHA"], os.environ.get("ETAT", "")
    if etat not in ("success", "failure"):
        print(f"Verdict {etat or 'inconnu'} : résumé inchangé.")
        return 0
    prs = [p for p in verdict.api("GET", f"repos/{depot}/commits/{sha}/pulls") if p.get("state") == "open"
           and p.get("head", {}).get("sha") == sha]
    if not prs:
        print("Aucune PR ouverte dont ce commit est la tête : pas de résumé.")
        return 0
    lien = f"{os.environ.get('GITHUB_SERVER_URL', 'https://github.com')}/{depot}/actions/runs/{os.environ.get('GITHUB_RUN_ID', '')}"
    for pr in prs:
        ancien = commentaire_existant(depot, pr["number"])
        if etat == "failure":
            texte = corps_echec(sha, robots_rouges(depot, sha), lien)
        elif ancien is None or not ancien["body"].replace(MARQUE, "").strip().startswith("### Robots en échec"):
            print(f"PR {pr['number']} : verte, aucun échec à lever.")
            continue
        else:
            texte = corps_vert(sha, ancien["body"])
        texte = texte[:60000]
        if ancien is None:
            verdict.api("POST", f"repos/{depot}/issues/{pr['number']}/comments", {"body": texte})
        elif ancien["body"] != texte:
            verdict.api("PATCH", f"repos/{depot}/issues/comments/{ancien['id']}", {"body": texte})
        print(f"PR {pr['number']} : résumé {'des échecs' if etat == 'failure' else 'vert'} publié.")
    return 0


if __name__ == "__main__":
    sys.exit(principal())
