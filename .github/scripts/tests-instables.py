#!/usr/bin/env python3
"""Relance unique des tests instables connus, toujours signalée (cahier CI, point e).

Le greffon test-retry relance un test en échec (2 fois au plus). Avant, un test qui ne réussissait
qu'à la relance faisait toujours échouer la compilation (failOnPassedAfterRetry). Désormais :

- un test inscrit dans config/tests-instables.txt, avec le ticket qui suit sa cause, qui échoue
  UNE fois puis réussit à la relance est accepté ; la rechute est écrite dans un rapport ;
- tout autre test qui ne réussit qu'à la relance (non inscrit, ou inscrit mais en échec 2 fois)
  fait échouer la compilation, comme avant ;
- un test qui échoue à chaque essai fait échouer la compilation (Gradle, avant ce script).

Commandes :
  verifier --resultats DOSSIER --liste FICHIER --rapport FICHIER [--souple]
      Lancé par Gradle à la fin de chaque tâche de tests (build.gradle.kts). Code 1 = refus.
      --souple (tâche en ignoreFailures, couverture) : le refus est écrit, sans code d'erreur.
  annoncer DOSSIER
      Lancé par la CI après les tests : un avertissement par rechute acceptée (journal, PR,
      résumé du job).
  signaler DOSSIER --liste FICHIER
      Lancé par .github/workflows/tests-instables.yml (après « Compilation et tests ») : un
      commentaire par rechute sur le ticket du test, rouvert s'il était fermé. Seuls les tests de
      la liste de main comptent, avec le ticket de main : le rapport vient du code de la PR.
      Variables : GH_TOKEN, DEPOT, RUN_ID, RUN_ATTEMPT, RUN_URL, HEAD_SHA, PR (numéro ou vide).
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
MARQUE = "<!-- tests-instables:{run}:{essai}:{cle} -->"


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
    """{clé: [« E » échec | « R » réussi | « I » ignoré, …]} dans l'ordre des rapports JUnit (le
    greffon test-retry y écrit une entrée par essai)."""
    essais = {}
    for f in sorted(pathlib.Path(dossier).rglob("*.xml")):
        try:
            racine = ET.parse(f).getroot()
        except (ET.ParseError, OSError):
            continue
        for tc in racine.iter("testcase"):
            cle = f"{tc.get('classname') or '?'}.{tc.get('name') or '?'}"
            if tc.find("failure") is not None or tc.find("error") is not None:
                etat = "E"
            elif tc.find("skipped") is not None:
                etat = "I"
            else:
                etat = "R"
            essais.setdefault(cle, []).append(etat)
    return essais


def decider(essais, liste):
    """(acceptés [(clé, ticket)], refus [texte]) pour les tests réussis après un ou des échecs."""
    acceptes, refus = [], []
    for cle, etats in sorted(essais.items()):
        if "R" not in etats or "E" not in etats:
            continue
        echecs = etats.count("E")
        if cle in liste and echecs == 1:
            acceptes.append((cle, liste[cle][0]))
        elif cle in liste:
            refus.append(f"{cle} : inscrit (#{liste[cle][0]}) mais en échec {echecs} fois avant de réussir ; "
                         "une seule relance est acceptée.")
        else:
            refus.append(f"{cle} : réussi seulement après {echecs} échec(s) : échec intermittent à corriger, "
                         "jamais caché (ou à inscrire dans config/tests-instables.txt avec le ticket de sa cause).")
    return acceptes, refus


def verifier(args):
    try:
        liste = lire_liste(args.liste)
    except (OSError, ValueError) as e:
        print(f"Tests instables : {e}", file=sys.stderr)
        return 1
    acceptes, refus = decider(lire_essais(args.resultats), liste)
    rapport = pathlib.Path(args.rapport)
    if acceptes:
        rapport.parent.mkdir(parents=True, exist_ok=True)
        with rapport.open("a", encoding="utf-8") as fh:
            for cle, ticket in acceptes:
                fh.write(f"{cle}\t{ticket}\n")
    for cle, ticket in acceptes:
        print(f"Test instable connu (#{ticket}) : {cle} a échoué une fois puis réussi à sa relance unique. "
              "Rechute signalée ; la cause reste à corriger.")
    for texte in refus:
        print(f"Échec intermittent refusé : {texte}", file=sys.stderr)
    return 1 if refus and not args.souple else 0


def lire_rapports(dossier):
    """[(clé, ticket)] sans doublon, dans l'ordre, depuis les rapports écrits par verifier."""
    vus, lignes = set(), []
    for f in sorted(pathlib.Path(dossier).glob("*.txt")) if pathlib.Path(dossier).is_dir() else []:
        for brute in f.read_text(encoding="utf-8", errors="replace").splitlines():
            cle, _, ticket = brute.partition("\t")
            if cle and ticket.isdigit() and cle not in vus:
                vus.add(cle)
                lignes.append((cle, int(ticket)))
    return lignes


def annoncer(args):
    lignes = lire_rapports(args.dossier)
    resume = os.environ.get("GITHUB_STEP_SUMMARY")
    for cle, ticket in lignes:
        print(f"::warning title=Test instable connu (#{ticket})::{cle} a échoué une fois puis réussi à sa relance "
              f"unique. Rechute signalée sur le ticket #{ticket} ; la cause reste à corriger.")
    if lignes and resume:
        with open(resume, "a", encoding="utf-8") as fh:
            fh.write("### Tests instables connus retombés\n\n| Test | Ticket |\n|---|---|\n")
            for cle, ticket in lignes:
                fh.write(f"| `{cle}` | #{ticket} |\n")
    return 0


def api(methode, chemin, corps=None):
    req = urllib.request.Request(
        f"https://api.github.com/{chemin}", method=methode,
        data=json.dumps(corps).encode() if corps is not None else None,
        headers={"Authorization": f"Bearer {os.environ['GH_TOKEN']}", "Accept": "application/vnd.github+json",
                 "X-GitHub-Api-Version": "2022-11-28"})
    with urllib.request.urlopen(req, timeout=60) as r:
        texte = r.read()
    return json.loads(texte) if texte else None


def corps_commentaire(cle, contexte, rouvert):
    sha = re.sub(r"[^0-9a-f]", "", contexte["sha"])[:12]
    pr = contexte["pr"]
    lieu = f"PR #{pr}" if pr.isdigit() else "main ou une branche"
    lignes = [MARQUE.format(run=contexte["run"], essai=contexte["essai"], cle=cle),
              f"**Rechute du test instable connu** `{cle}`", "",
              f"- Exécution : [Compilation et tests]({contexte['url']}) (essai {contexte['essai']}), commit `{sha}`, {lieu}.",
              "- Résultat : échec au premier essai, réussite à la relance unique (`config/tests-instables.txt`).",
              "- Le test reste à corriger : cette relance n'est acceptée que tant que ce ticket suit la cause."]
    if rouvert:
        lignes.append("- Ticket rouvert : le test retombe alors que le ticket était fermé.")
    return "\n".join(lignes) + "\n"


def deja_signale(depot, ticket, marque):
    for page in range(1, 11):
        coms = api("GET", f"repos/{depot}/issues/{ticket}/comments?per_page=100&page={page}") or []
        if any((c.get("body") or "").startswith(marque) for c in coms):
            return True
        if len(coms) < 100:
            return False
    return False


def signaler(args):
    liste = lire_liste(args.liste)
    depot = os.environ["DEPOT"]
    contexte = {"run": re.sub(r"\D", "", os.environ["RUN_ID"]), "essai": re.sub(r"\D", "", os.environ.get("RUN_ATTEMPT", "1")) or "1",
                "url": "",
                "sha": os.environ.get("HEAD_SHA", ""), "pr": os.environ.get("PR", "")}
    contexte["url"] = f"https://github.com/{depot}/actions/runs/{contexte['run']}"
    code = 0
    for cle, _ in lire_rapports(args.dossier):
        if cle not in liste:
            print(f"::warning::{cle[:200]} n'est pas dans la liste de main : ignoré")
            continue
        ticket = liste[cle][0]
        marque = MARQUE.format(run=contexte["run"], essai=contexte["essai"], cle=cle)
        try:
            if deja_signale(depot, ticket, marque):
                continue
            rouvert = False
            if (api("GET", f"repos/{depot}/issues/{ticket}") or {}).get("state") == "closed":
                api("PATCH", f"repos/{depot}/issues/{ticket}", {"state": "open"})
                rouvert = True
            api("POST", f"repos/{depot}/issues/{ticket}/comments", {"body": corps_commentaire(cle, contexte, rouvert)})
            print(f"Rechute de {cle} signalée sur #{ticket}" + (" (rouvert)" if rouvert else ""))
        except (urllib.error.URLError, OSError, KeyError) as e:
            print(f"::error::Rechute de {cle} non signalée sur #{ticket} : {e}")
            code = 1
    return code


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sous = p.add_subparsers(dest="commande", required=True)
    v = sous.add_parser("verifier")
    v.add_argument("--resultats", required=True)
    v.add_argument("--liste", required=True)
    v.add_argument("--rapport", required=True)
    v.add_argument("--souple", action="store_true")
    a = sous.add_parser("annoncer")
    a.add_argument("dossier")
    s = sous.add_parser("signaler")
    s.add_argument("dossier")
    s.add_argument("--liste", required=True)
    args = p.parse_args(argv)
    return {"verifier": verifier, "annoncer": annoncer, "signaler": signaler}[args.commande](args)


if __name__ == "__main__":
    sys.exit(main())
