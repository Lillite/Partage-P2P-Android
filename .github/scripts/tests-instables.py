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
"""
import argparse
import json
import os
import pathlib
import re
import sys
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
    with urllib.request.urlopen(req, timeout=60) as r:
        texte = r.read()
    return json.loads(texte) if texte else None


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
            avertissements = 0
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
            if avertissements >= LIMITE_AVERTISSEMENTS:
                satures.append(str(job.get("name") or job["id"]))
        if len(jobs) < 100:
            break
    return trouvees, satures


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
    liste = lire_liste(args.liste)
    depot = os.environ["DEPOT"]
    run = re.sub(r"\D", "", os.environ["RUN_ID"])
    fork = os.environ.get("FORK") == "true"
    trouvees, satures = rechutes(depot, run)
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
        contexte = {"job": job, "nom_job": nom_job, "robot": os.environ.get("ROBOT", ""), "sha": os.environ.get("HEAD_SHA", ""),
                    "pr": os.environ.get("PR", ""), "url": f"https://github.com/{depot}/actions/runs/{run}/job/{job}"}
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
    args = p.parse_args(argv)
    return {"verifier": verifier, "signaler": signaler}[args.commande](args)


if __name__ == "__main__":
    sys.exit(main())
