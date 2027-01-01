#!/usr/bin/env python3
"""Relance unique des tests instables connus, toujours signalée (cahier CI, point e).

Le greffon test-retry relance un test en échec (2 fois au plus). Avant, un test qui ne réussissait
qu'à la relance faisait toujours échouer la compilation (failOnPassedAfterRetry). Désormais, à la
fin de chaque tâche de tests (build.gradle.kts, à la racine), ce script lit les rapports JUnit :

- un test inscrit dans config/tests-instables.txt, avec le ticket qui suit sa cause, qui échoue
  UNE fois puis réussit est accepté ; sa rechute est écrite (journal, annotation GitHub) ;
- tout autre échec encore présent dans les rapports (test non inscrit réussi à la relance, inscrit
  mais en échec 2 fois, échec d'une méthode de cycle de vie comme @BeforeClass rattrapé par la
  relance de la classe, rapport illisible) fait échouer la tâche : quand ce script tourne, Gradle
  n'a pas échoué, donc tout échec qu'il lit a été rattrapé par une relance.

Commandes :
  verifier --resultats DOSSIER --liste FICHIER [--souple]
      Code 1 = refus. --souple (tâche en ignoreFailures, couverture) : refus écrit, code 0.
      Sur GitHub Actions (GITHUB_ACTIONS=true), les rechutes acceptées d'une tâche deviennent UNE
      annotation « Test instable connu » du job (GitHub garde 10 avertissements par étape : une
      par tâche laisse la marge), quel que soit le robot qui lance les tests.
  signaler --liste FICHIER
      Lancé par .github/workflows/tests-instables.yml à la fin d'un robot qui lance ces tests :
      lit les annotations de ses jobs et commente chaque rechute sur le ticket du test (rouvert
      s'il était fermé), une seule fois par job. Un job qui a atteint 10 avertissements a pu en
      perdre : le signalement échoue alors (rouge), plutôt que de manquer une rechute en silence. Seuls les tests de la liste de main comptent,
      avec le ticket de main : l'annotation vient du code de la PR. Une PR venue d'un fork garde
      son annotation, sans commentaire ni réouverture.
      Variables : GH_TOKEN, DEPOT, RUN_ID, HEAD_SHA, ROBOT, PR (numéro ou vide), FORK (true|false).
      Sur une PR, c'est signaler-commit qui le fait, depuis le verdict : tests-instables.yml ne
      traite plus que main, la nuit et la file de fusion.
  signaler-commit --liste FICHIER --robots WORKFLOW
      Lancé par le job de verdict (verdict.yml) d'un commit de PR, qui tourne déjà à la fin de
      chaque robot : épargne un job, et donc une machine de la file, par robot terminé. À chaque
      verdict, quel que soit son état, relit TOUTES les exécutions (non sautées) du commit des
      robots listés dans WORKFLOW (tests-instables.yml, sous « workflows: »), jobs de toutes les
      tentatives compris, et signale chaque rechute comme signaler, une seule fois par job
      (marque sur le ticket). Seuls les jobs qui portent une annotation sont lus. Un verdict
      remplacé dans la file (concurrence du verdict) ne perd donc rien : le verdict final relit
      tout. Tant que le verdict est « en attente », seule l'exécution qui l'a déclenché est lue
      (même coût d'API qu'avant) ; au verdict final, ou si le verdict n'a pas pu être calculé,
      tout le commit est relu.
      Variables : GH_TOKEN, DEPOT, SHA, ETAT (état du verdict, vide s'il a échoué), RUN_ID et
      ROBOT (exécution et robot qui ont déclenché le verdict).
"""
import argparse
import json
import os
import pathlib
import re
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

LIGNE = re.compile(r"^(?P<cle>[A-Za-z_$][\w$]*(?:\.[\w$]+)+\.[^\s#]+) #(?P<ticket>[1-9]\d*)(?: (?P<raison>\S.*))?$")
TITRE = "Test instable connu"
LIMITE_AVERTISSEMENTS = 10  # par étape, côté GitHub
MARQUE = "<!-- tests-instables:{job}:{cle} -->"
AUTEUR = "github-actions[bot]"
# Balises d'échec : <failure>/<error>, et les essais ratés que Gradle range dans un même <testcase>
# quand junitXml.mergeReruns est actif (refusé par build.gradle.kts, compté quand même).
ECHECS = ("failure", "error", "flakyFailure", "flakyError", "rerunFailure", "rerunError")


def lire_liste(chemin):
    """{clé: (ticket, raison)}. Une ligne mal écrite ou en double : ValueError (refus net, jamais
    une ligne ignorée en silence)."""
    liste = {}
    for n, brute in enumerate(pathlib.Path(chemin).read_text(encoding="utf-8").splitlines(), 1):
        ligne = brute.strip()
        if not ligne or ligne.startswith("#"):
            continue
        m = LIGNE.match(ligne)
        if not m:
            raise ValueError(f"{chemin}:{n} : ligne illisible, attendu « <classe>.<méthode> #<ticket> <raison> » : {ligne}")
        if m["cle"] in liste:
            raise ValueError(f"{chemin}:{n} : {m['cle']} inscrit deux fois")
        liste[m["cle"]] = (int(m["ticket"]), m["raison"] or "")
    return liste


def lire_essais(dossier):
    """({clé: [« E » échec | « R » réussi | « I » ignoré, …]}, [rapports illisibles]), dans l'ordre
    des rapports JUnit (le greffon test-retry y écrit une entrée par essai)."""
    essais, illisibles = {}, []
    for f in sorted(pathlib.Path(dossier).rglob("*.xml")):
        try:
            racine = ET.parse(f).getroot()
        except (ET.ParseError, OSError):
            illisibles.append(str(f))
            continue
        for tc in racine.iter("testcase"):
            cle = f"{tc.get('classname') or '?'}.{tc.get('name') or '?'}"
            liste = essais.setdefault(cle, [])
            ratees = sum(1 for b in ECHECS[2:] for _ in tc.iter(b))
            liste.extend("E" * ratees)
            if tc.find("failure") is not None or tc.find("error") is not None:
                liste.append("E")
            elif tc.find("skipped") is not None:
                liste.append("I")
            else:
                liste.append("R")
    return essais, illisibles


def decider(essais, liste):
    """(acceptés [(clé, ticket)], refus [texte]) pour chaque test qui a au moins un échec."""
    acceptes, refus = [], []
    for cle, etats in sorted(essais.items()):
        echecs = etats.count("E")
        if not echecs:
            continue
        if cle in liste and echecs == 1 and "R" in etats:
            acceptes.append((cle, liste[cle][0]))
        elif cle in liste and "R" in etats:
            refus.append(f"{cle} : inscrit (#{liste[cle][0]}) mais en échec {echecs} fois avant de réussir ; "
                         "une seule relance est acceptée.")
        elif "R" in etats:
            refus.append(f"{cle} : réussi seulement après {echecs} échec(s) : échec intermittent à corriger, "
                         "jamais caché (ou à inscrire dans config/tests-instables.txt avec le ticket de sa cause).")
        else:
            refus.append(f"{cle} : en échec ({echecs} fois) dans les rapports alors que la tâche a réussi après "
                         "relance (méthode de cycle de vie comme @BeforeClass, ou classe relancée en entier) : "
                         "échec intermittent à corriger, jamais caché.")
    return acceptes, refus


def verifier(args):
    try:
        liste = lire_liste(args.liste)
    except (OSError, ValueError) as e:
        print(f"Tests instables : {e}", file=sys.stderr)
        return 1
    essais, illisibles = lire_essais(args.resultats)
    acceptes, refus = decider(essais, liste)
    refus += [f"{f} : rapport JUnit illisible, impossible de savoir si un test n'a réussi qu'à la relance." for f in illisibles]
    if acceptes:
        texte = (", ".join(f"{cle} (#{ticket})" for cle, ticket in acceptes)
                 + " : un échec, puis réussite à la relance unique. Rechute signalée sur le ticket ; la cause reste à corriger.")
        if os.environ.get("GITHUB_ACTIONS") == "true":
            print(f"::warning title={TITRE}::{texte}")
        else:
            print(f"{TITRE} : {texte}")
    for texte in refus:
        print(f"Échec intermittent refusé : {texte}", file=sys.stderr)
    return 1 if refus and not args.souple else 0


def api(methode, chemin, corps=None):
    req = urllib.request.Request(
        f"https://api.github.com/{chemin}", method=methode,
        data=json.dumps(corps).encode() if corps is not None else None,
        headers={"Authorization": f"Bearer {os.environ['GH_TOKEN']}", "Accept": "application/vnd.github+json",
                 "X-GitHub-Api-Version": "2022-11-28"})
    for essai in range(4):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                texte = r.read()
            return json.loads(texte) if texte else None
        except urllib.error.HTTPError as e:
            # Limite de débit de l'API (429, ou 403 avec le quota à zéro) : nouvel essai. Panne
            # passagère (5xx) : nouvel essai d'une lecture seulement, jamais d'un POST, qui a pu
            # être écrit (commentaire en double).
            debit = e.code == 429 or (e.code == 403 and (e.headers or {}).get("X-RateLimit-Remaining") == "0")
            if essai == 3 or not (debit or (e.code >= 500 and methode != "POST")):
                raise
            if debit:
                # La limite du dépôt revient à l'heure dite (X-RateLimit-Reset) : 5, 20 puis 60 s
                # n'y suffisaient pas (1er janv. 2027). Attente bornée à ATTENTE_LIMITE_MAX pour
                # tout le processus ; au-delà, l'erreur part tout de suite.
                attente = attente_debit(e.headers or {}, time.time())
                if _attendu[0] + attente > ATTENTE_LIMITE_MAX:
                    raise
                _attendu[0] += attente
                time.sleep(attente)
                continue
        except (urllib.error.URLError, TimeoutError):
            if essai == 3 or methode == "POST":
                raise
        time.sleep(ATTENTES[essai])
    return None


ATTENTES = (5, 20, 60)  # secondes entre deux essais d'un appel à l'API
ATTENTE_LIMITE_MAX = 8 * 60  # attente cumulée de la limite d'appels, par processus ; le job du verdict a 60 min
_attendu = [0]


def attente_debit(entetes, maintenant):
    """Secondes avant le renouvellement de la limite d'appels (Retry-After, sinon X-RateLimit-Reset)."""
    if str(entetes.get("Retry-After", "")).isdigit():
        return int(entetes["Retry-After"]) + 1
    if str(entetes.get("X-RateLimit-Reset", "")).isdigit():
        return max(1, int(entetes["X-RateLimit-Reset"]) - int(maintenant) + 5)
    return ATTENTES[-1]


def cles_de(message):
    """Clés d'une annotation « clé (#N), clé (#N) : … » (le ticket écrit est ignoré : seul compte
    celui de la liste de main)."""
    return [element.strip().split(" ", 1)[0] for element in message.split(" : ", 1)[0].split(", ") if element.strip()]


def rechutes(depot, run):
    """([(id du job, nom du job, clé)], [jobs à 10 avertissements]) lues dans les annotations
    « Test instable connu » des jobs de la dernière tentative de l'exécution (un job non relancé
    garde ses annotations et son id)."""
    trouvees, satures = [], []
    for page in range(1, 11):
        jobs = (api("GET", f"repos/{depot}/actions/runs/{run}/jobs?filter=latest&per_page=100&page={page}") or {}).get("jobs", [])
        for job in jobs:
            t, sature = rechutes_du_job(depot, job)
            trouvees += t
            if sature:
                satures.append(str(job.get("name") or job["id"]))
        if len(jobs) < 100:
            break
    return trouvees, satures


def rechutes_du_job(depot, job):
    """([(id du job, nom du job, clé)], 10 avertissements atteints) d'un job (ou check run)."""
    trouvees, avertissements = [], 0
    for n in range(1, 11):
        notes = api("GET", f"repos/{depot}/check-runs/{job['id']}/annotations?per_page=100&page={n}") or []
        for note in notes:
            if note.get("annotation_level") != "warning":
                continue
            avertissements += 1
            if (note.get("title") or "") == TITRE:
                trouvees += [(int(job["id"]), str(job.get("name") or ""), cle) for cle in cles_de(note.get("message") or "")]
        if len(notes) < 100:
            break
    return trouvees, avertissements >= LIMITE_AVERTISSEMENTS


def propre(texte, motif=r"[^\w .,()'«»:/-]"):
    """Texte venu de l'API (nom de robot ou de job) sûr dans un commentaire : ni mention, ni lien,
    ni balise ; tronqué."""
    return re.sub(motif, "", texte)[:80]


def corps_commentaire(cle, contexte, rouvert):
    sha = re.sub(r"[^0-9a-f]", "", contexte["sha"])[:12]
    pr = contexte["pr"]
    lieu = f"PR #{pr}" if pr.isdigit() else "main ou une branche"
    lignes = [MARQUE.format(job=contexte["job"], cle=cle),
              f"**Rechute du test instable connu** `{cle}`", "",
              f"- Exécution : [{propre(contexte['robot'])} › {propre(contexte['nom_job'])}]({contexte['url']}), "
              f"commit `{sha}`, {lieu}.",
              "- Résultat : un échec, puis réussite à la relance unique (`config/tests-instables.txt`).",
              "- Le test reste à corriger : cette relance n'est acceptée que tant que ce ticket suit la cause."]
    if rouvert:
        lignes.append("- Ticket rouvert : le test retombe alors que le ticket était fermé.")
    return "\n".join(lignes) + "\n"


def deja_signale(depot, ticket, marque):
    for page in range(1, 31):
        coms = api("GET", f"repos/{depot}/issues/{ticket}/comments?per_page=100&page={page}") or []
        if any((c.get("user") or {}).get("login") == AUTEUR and (c.get("body") or "").startswith(marque) for c in coms):
            return True
        if len(coms) < 100:
            return False
    return False


def signaler(args):
    return signaler_run(lire_liste(args.liste), os.environ["DEPOT"], re.sub(r"\D", "", os.environ["RUN_ID"]),
                        os.environ.get("FORK") == "true", os.environ.get("ROBOT", ""), os.environ.get("HEAD_SHA", ""),
                        os.environ.get("PR", ""))


def robots_suivis(chemin):
    """Noms des robots listés sous « workflows: » dans tests-instables.yml."""
    noms, dedans = [], False
    for ligne in pathlib.Path(chemin).read_text(encoding="utf-8").splitlines():
        if re.match(r"^    workflows:\s*$", ligne):
            dedans = True
            continue
        if dedans:
            m = re.match(r"^      - (.+?)\s*$", ligne)
            if m:
                noms.append(m.group(1))
            elif ligne.strip() and not ligne.lstrip().startswith("#"):
                break
    return noms


def signaler_commit(args):
    """Exécutions des robots suivis du commit (celle qui a déclenché un verdict en attente, toutes
    au verdict final) : les jobs de toutes les tentatives qui portent au moins une annotation sont
    lus, chaque rechute est commentée une fois (marque). Une erreur sur une exécution n'empêche
    pas de lire les autres."""
    liste = lire_liste(args.liste)
    robots = set(robots_suivis(args.robots))
    if not robots:
        print(f"::error::Aucun robot lu dans {args.robots}")
        return 1
    depot = os.environ["DEPOT"]
    sha = re.sub(r"[^0-9a-f]", "", os.environ["SHA"])
    # Verdict en attente : seule l'exécution qui l'a déclenché est lue (le coût d'avant, quand un
    # job à part la lisait). Verdict final, ou verdict qui n'a pas pu être calculé : tout le commit
    # est relu, ce qui rattrape un verdict intermédiaire annulé dans la file.
    seule = re.sub(r"\D", "", os.environ.get("RUN_ID", "")) if os.environ.get("ETAT") == "pending" else ""
    suivies = {}  # id de l'exécution d'un robot suivi → exécution
    if seule and not robots & {os.environ.get("ROBOT", "")}:
        print("Verdict en attente déclenché par un robot qui ne lance pas ces tests : rien à lire")
        return 0
    for page in range(1, 11):
        runs = (api("GET", f"repos/{depot}/actions/runs?head_sha={sha}&event=pull_request&per_page=100&page={page}")
                or {}).get("workflow_runs", [])
        for run in runs:
            if seule and str(run.get("id")) != seule:
                continue
            if run.get("name") in robots and run.get("conclusion") != "skipped":
                suivies[int(run["id"])] = run
        if len(runs) < 100:
            break
    par_run = {}
    for page in range(1, 11):
        # filter=all : les jobs de chaque tentative (une relance remplace un job par un autre)
        lot = (api("GET", f"repos/{depot}/commits/{sha}/check-runs?filter=all&per_page=100&page={page}")
               or {}).get("check_runs", [])
        for cr in lot:
            # l'exécution d'un job, de n'importe quelle tentative, est dans son adresse
            m = re.search(r"/actions/runs/(\d+)/job/", cr.get("details_url") or cr.get("html_url") or "")
            run = suivies.get(int(m.group(1))) if m else None
            if run is None or cr.get("status") != "completed":
                continue
            if int((cr.get("output") or {}).get("annotations_count") or 0) == 0:
                continue  # aucune annotation, donc aucune rechute : rien à lire
            par_run.setdefault(int(run["id"]), (run, []))[1].append(cr)
        if len(lot) < 100:
            break
    code = 0
    for run_id, (run, jobs) in sorted(par_run.items()):
        prs = run.get("pull_requests") or []
        fork = ((run.get("head_repository") or {}).get("full_name") or "") != depot
        try:
            trouvees, satures = [], []
            for job in jobs:
                t, sature = rechutes_du_job(depot, job)
                trouvees += t
                if sature:
                    satures.append(str(job.get("name") or job["id"]))
        except (urllib.error.URLError, OSError, KeyError, ValueError) as e:
            print(f"::error::Exécution {run_id} ({propre(run.get('name') or '')}) non lue : {e}")
            code = 1
            continue
        code = max(code, signaler_run(liste, depot, str(run_id), fork, run["name"], sha,
                                      str(prs[0]["number"]) if prs else "", (trouvees, satures)))
    return code


def signaler_run(liste, depot, run, fork, robot, sha, pr, lues=None):
    trouvees, satures = lues if lues is not None else rechutes(depot, run)
    code = 0
    for nom in satures:
        print(f"::error::Job « {propre(nom)} » : {LIMITE_AVERTISSEMENTS} avertissements ou plus, GitHub a pu en perdre ; "
              "une rechute de test instable connu a pu ne pas être vue (lire le journal du job).")
        code = 1
    for job, nom_job, cle in trouvees:
        if cle not in liste:
            nom = propre(cle, r"[^\w.$\[\]-]")
            print(f"::warning::{nom} n'est pas dans la liste de main : ignoré")
            continue
        ticket = liste[cle][0]
        if fork:
            print(f"Rechute de {cle} sur une PR venue d'un fork : annotation seulement, pas de commentaire sur #{ticket}")
            continue
        contexte = {"job": job, "nom_job": nom_job, "robot": robot, "sha": sha,
                    "pr": pr, "url": f"https://github.com/{depot}/actions/runs/{run}/job/{job}"}
        try:
            if deja_signale(depot, ticket, MARQUE.format(job=job, cle=cle)):
                continue
            rouvert = False
            if (api("GET", f"repos/{depot}/issues/{ticket}") or {}).get("state") == "closed":
                api("PATCH", f"repos/{depot}/issues/{ticket}", {"state": "open"})
                rouvert = True
            api("POST", f"repos/{depot}/issues/{ticket}/comments", {"body": corps_commentaire(cle, contexte, rouvert)})
            print(f"Rechute de {cle} signalée sur #{ticket}" + (" (rouvert)" if rouvert else ""))
        except (urllib.error.URLError, OSError, KeyError, ValueError) as e:
            print(f"::error::Rechute de {cle} non signalée sur #{ticket} : {e}")
            code = 1
    return code


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sous = p.add_subparsers(dest="commande", required=True)
    v = sous.add_parser("verifier")
    v.add_argument("--resultats", required=True)
    v.add_argument("--liste", required=True)
    v.add_argument("--souple", action="store_true")
    s = sous.add_parser("signaler")
    s.add_argument("--liste", required=True)
    c = sous.add_parser("signaler-commit")
    c.add_argument("--liste", required=True)
    c.add_argument("--robots", required=True)
    args = p.parse_args(argv)
    return {"verifier": verifier, "signaler": signaler, "signaler-commit": signaler_commit}[args.commande](args)


if __name__ == "__main__":
    sys.exit(main())
