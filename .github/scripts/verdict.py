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
- Règles de qualité changées sur main APRÈS le test d'une PR (config/detekt : configuration et
  ligne de base, ou version de Detekt dans gradle/libs.versions.toml) : la CI d'une PR teste sa
  fusion avec main au moment du push, donc ce test ne vaut plus. Le verdict est un échec qui dit
  quoi faire (reprendre main dans la PR) : vu le 22 déc. 2026, deux PR vertes sur l'ancienne
  version de Detekt, fusionnées après sa mise à jour, ont rendu main rouge.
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
QUALITE = "Qualité du code"
MARQUE_REGLES = "<!-- regles-qualite %s -->"
REGLES = "config/detekt"
VERSIONS = "gradle/libs.versions.toml"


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


DECLENCHEURS_PR = ("pull_request", "pull_request_target", "merge_group")


def robots_de_pr(dossier):
    """Robots qui tournent sur une PR ou dans la file de fusion (« pull_request: »,
    « pull_request_target: », « merge_group: » dans leur « on: », ou « on: pull_request »).
    Le verdict les compte tous : chacun doit figurer dans workflow_run.workflows de verdict.yml,
    sinon sa fin (relance comprise) ne recalcule jamais « Tous les robots » (PR 222)."""
    noms = set()
    # Toute indentation et « on » entre guillemets : un faux positif rend le test plus strict,
    # jamais plus laxiste.
    alt = "|".join(DECLENCHEURS_PR)
    motif = re.compile(r"^(?:[ \t]+(?:%s)[ \t]*:|[\"']?on[\"']?:[ \t]*\[?[^\n]*\b(?:%s)\b)" % (alt, alt),
                       flags=re.M)
    for f in sorted(os.listdir(dossier)):
        if not f.endswith((".yml", ".yaml")):
            continue
        with open(os.path.join(dossier, f), encoding="utf-8") as fh:
            texte = fh.read()
        m = re.search(r"^name:\s*(.+?)\s*$", texte, flags=re.M)
        if m and motif.search(texte):
            noms.add(m.group(1).strip("'\""))
    return noms - IGNORES


def ecoutes(chemin):
    """Noms listés sous workflow_run.workflows dans verdict.yml."""
    with open(chemin, encoding="utf-8") as fh:
        lignes = fh.read().splitlines()
    noms, dedans = set(), False
    for ligne in lignes:
        if re.match(r"^    workflows:\s*$", ligne):
            dedans = True
            continue
        if dedans:
            m = re.match(r"^      - (.+?)\s*$", ligne)
            if not m:
                break
            noms.add(m.group(1).strip("'\""))
    return noms


GARDE_BROUILLON = "github.event.pull_request.draft"


def lourds(dossier):
    """Robots lourds : ceux qui sautent leurs jobs sur une PR en brouillon (choix du mainteneur,
    22 déc.) ; ils tournent au passage en prête (ready_for_review)."""
    noms = set()
    for f in sorted(os.listdir(dossier)):
        if not f.endswith((".yml", ".yaml")):
            continue
        with open(os.path.join(dossier, f), encoding="utf-8") as fh:
            texte = fh.read()
        m = re.search(r"^name:\s*(.+?)\s*$", texte, flags=re.M)
        if m and GARDE_BROUILLON in texte:
            noms.add(m.group(1).strip("'\""))
    return noms - IGNORES


def rang(r):
    """Ordre des exécutions d'un même robot pour un commit : une exécution sautée vient après toute
    exécution réelle (un commit poussé juste avant le passage en prête crée une exécution sautée,
    parfois à la même seconde que la vraie), puis la plus récente, à date égale le plus grand id."""
    return (r.get("conclusion") != "skipped", r["created_at"], r.get("id", 0))


def remplacante(annulee, runs, noms_lourds=frozenset()):
    """L'exécution réussie du même robot pour ce commit qui a pris la place de [annulee], ou None.

    Deux événements à la même seconde (passage en prête et modification du texte, PR 310) lancent
    deux exécutions ; le groupe de concurrence annule la première entrée, avant qu'elle ait lancé
    un seul pas, et garde la dernière, celle de l'événement le plus récent. Sa réussite compte à la
    place de l'annulée seulement si :
      - l'annulée n'a jamais lancé de pas (jamais_lancee, relevé par executions) : une exécution
        arrêtée en cours de route, ou à la main pendant qu'elle tournait, reste un échec ;
      - la réussie a été lancée au plus tôt en même temps (created_at) : un succès plus ancien,
        dont l'événement porte un texte de PR qui a pu changer depuis, ne cache jamais l'annulée ;
      - le robot n'est pas un robot lourd : une exécution d'un événement de brouillon réussit en
        sautant ses jobs lourds et ne vaut pas l'exécution « prête ».
    Ni une annulation seule ni un vrai échec ne sont jamais remplacés."""
    if not annulee.get("jamais_lancee") or annulee["name"] in noms_lourds:
        return None
    for r in runs:
        if (r is not annulee and r["name"] == annulee["name"] and r["status"] == "completed"
                and r.get("conclusion") == "success" and r.get("head_sha") == annulee.get("head_sha")
                and r["created_at"] >= annulee["created_at"]):
            return r
    return None


def derniers_bruts(runs):
    """La dernière exécution de chaque robot, avant tout remplacement d'une annulée."""
    par = {}
    for r in runs:
        if r["name"] in IGNORES:
            continue
        if r["name"] not in par or rang(r) > rang(par[r["name"]]):
            par[r["name"]] = r
    return par


def derniers(runs, noms_lourds=frozenset()):
    """La dernière exécution de chaque robot (une PR rouverte peut en avoir deux pour un commit).
    Une dernière exécution annulée cède la place à sa remplaçante réussie (voir remplacante)."""
    par = derniers_bruts(runs)
    for nom, r in list(par.items()):
        if r["status"] == "completed" and r.get("conclusion") == "cancelled":
            s = remplacante(r, runs, noms_lourds)
            if s is not None:
                par[nom] = s
    return par


def age(r, maintenant):
    fin = datetime.datetime.strptime(r["updated_at"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=datetime.timezone.utc)
    return (maintenant - fin).total_seconds()


def regles_perimees(par, regles):
    """Message si « Qualité du code » a été lancé avant le dernier changement des règles sur main.
    regles : (date ISO du commit sur main, empreinte) ou None."""
    q = par.get(QUALITE)
    if not regles or q is None or q["created_at"] >= regles[0]:
        return None
    return ("à retester : règles Detekt changées sur main (%s, %s) après le test de « %s » ; "
            "reprendre main dans la PR" % (regles[1][:7], regles[0][:10], QUALITE))


def decider(runs, attendus, maintenant, regles=None, brouillon=False, noms_lourds=frozenset()):
    """(état, description, secondes à attendre avant de relire ; 0 = verdict final).
    brouillon : le commit est la tête d'une PR ouverte en brouillon. noms_lourds : robots sautés en
    brouillon ; une exécution « skipped » de l'un d'eux date du brouillon et ne compte pas comme verte."""
    par = derniers(runs, noms_lourds)
    manquants = sorted(attendus - set(par))
    en_cours = sorted(n for n, r in par.items() if r["status"] != "completed")
    rouges = [r for n, r in sorted(par.items()) if r["status"] == "completed" and r["conclusion"] not in VERTS]
    if en_cours:
        return "pending", "%d robot(s) en cours : %s" % (len(en_cours), ", ".join(en_cours)), 0
    # Seul un échec (« failure ») peut être relancé par relance.yml : une exécution annulée (nouveau
    # commit, le plus souvent), hors délai ou sans démarrage n'est jamais relancée, donc l'attendre
    # garderait une machine de la file jusqu'à DELAI secondes pour rien.
    recents = [r for r in rouges if r["conclusion"] == "failure" and r["run_attempt"] < 3 and age(r, maintenant) < DELAI]
    if recents:
        return "pending", "relance possible : %s" % ", ".join(r["name"] for r in recents), \
            max(1, int(DELAI - min(age(r, maintenant) for r in recents)) + 5)
    if rouges:
        return "failure", "en échec : %s" % ", ".join("%s (%s)" % (r["name"], r["conclusion"]) for r in rouges), 0
    if brouillon:
        return "pending", "PR en brouillon : robots lourds lancés au passage en prête", 0
    sautes = sorted(n for n, r in par.items() if n in noms_lourds and r["conclusion"] == "skipped"
                    and r.get("event") == "pull_request")
    if sautes:
        return "pending", "robots lourds pas encore lancés (brouillon) : %s" % ", ".join(sautes), 0
    if manquants:
        return "failure", "robot(s) absent(s) de la file : %s" % ", ".join(manquants), 0
    if not par:
        return "pending", "aucun robot lancé pour l'instant", 0
    perime = regles_perimees(par, regles)
    if perime:
        return "failure", perime, 0
    return "success", "%d robots verts" % len(par), 0


# Attente cumulée au plus, par exécution, pour le renouvellement de la limite d'appels : le job a
# 60 minutes (verdict.yml) pour toutes ses étapes ; au-delà, l'erreur reste visible.
LIMITE_ATTENTE_MAX = 15 * 60
_attente_limite = [0]


def attente_limite(e, maintenant=None):
    """Secondes à attendre si [e] est un refus pour limite d'appels, sinon None.

    Le jeton des robots a 1 000 appels par heure pour tout le dépôt (documentation de GitHub),
    partagés par tous les robots : un 403 ou un 429 avec « X-RateLimit-Remaining: 0 » dit quand la
    limite revient (« X-RateLimit-Reset », heure Unix) ; une limite secondaire donne « Retry-After ».
    Un autre 403 (droit manquant) n'est jamais réessayé."""
    if e.code not in (403, 429):
        return None
    h = e.headers or {}
    if h.get("Retry-After", "").isdigit():
        return int(h["Retry-After"]) + 1
    if h.get("X-RateLimit-Remaining") == "0" and h.get("X-RateLimit-Reset", "").isdigit():
        maintenant = time.time() if maintenant is None else maintenant
        return max(1, int(h["X-RateLimit-Reset"]) - int(maintenant) + 5)
    return 60 if e.code == 429 else None


def api(methode, chemin, corps=None, essais=4, dormir=None):
    """Appel de l'API, réessayé (2, 4, 8 s) sur une panne réseau ou une erreur 5xx ; sur la limite
    d'appels, attend son renouvellement (LIMITE_ATTENTE_MAX au plus pour toute l'exécution) au lieu
    d'échouer : un refus laissait le statut « en attente » pour toujours (1er janv. 2027)."""
    dormir = dormir or time.sleep
    n = 0
    while True:
        try:
            return appel(methode, chemin, corps)
        except urllib.error.HTTPError as e:
            attente = attente_limite(e)
            if attente is not None:
                if _attente_limite[0] + attente > LIMITE_ATTENTE_MAX:
                    raise
                print("Limite d'appels à l'API atteinte : nouvel essai dans %d s." % attente)
                _attente_limite[0] += attente
                dormir(attente)
                continue
            if e.code < 500 or n == essais - 1:
                raise
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            if n == essais - 1:
                raise
        dormir(2 ** (n + 1))
        n += 1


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
    # Une exécution annulée avant d'avoir lancé le moindre pas (dans la file du groupe de
    # concurrence) : voir remplacante. Seule la dernière exécution d'un robot compte (derniers) :
    # ses jobs sont lus pour elle seule, une fois par exécution du verdict (_jobs_lus). Lire ceux de
    # toutes les annulées du commit, à chaque lecture, épuisait la limite d'appels (1er janv. 2027).
    for r in runs:
        if r.get("status") == "completed" and r.get("conclusion") == "cancelled":
            r["jamais_lancee"] = False
    for r in derniers_bruts(runs).values():
        if r.get("status") != "completed" or r.get("conclusion") != "cancelled":
            continue
        cle = (r["id"], r.get("run_attempt", 1))
        if cle not in _jobs_lus:
            try:
                jobs = api("GET", "repos/%s/actions/runs/%s/attempts/%s/jobs?per_page=100" % (depot, r["id"], r.get("run_attempt", 1)))["jobs"]
                _jobs_lus[cle] = not any(j.get("steps") for j in jobs)
            except urllib.error.HTTPError as e:
                # exécution supprimée entre-temps, ou limite encore là : l'annulation reste bloquante
                # pour cette lecture seulement (rien gardé), la revue des autres PR continue
                print("::warning::jobs de l'exécution %s illisibles (%s) : annulation gardée" % (r["id"], e.code))
                continue
        r["jamais_lancee"] = _jobs_lus[cle]
    return runs


_jobs_lus = {}


def touche_detekt(patch):
    """Vrai si un diff de libs.versions.toml change une ligne qui parle de Detekt."""
    return any(l[:1] in "+-" and not l.startswith(("+++", "---")) and "detekt" in l.lower()
               for l in (patch or "").splitlines())


_DETEKT = {}


def changement_regles(depot, depuis):
    """(date, empreinte) du dernier commit de main qui change les règles de Detekt APRÈS depuis
    (début du test « Qualité du code » de la PR), ou None. Lecture limitée aux commits postérieurs :
    quelques appels seulement par verdict."""
    meilleur = None
    for c in api("GET", "repos/%s/commits?sha=main&path=%s&since=%s&per_page=1" % (depot, REGLES, depuis)):
        meilleur = (c["commit"]["committer"]["date"], c["sha"])
    for c in api("GET", "repos/%s/commits?sha=main&path=%s&since=%s&per_page=100" % (depot, VERSIONS, depuis)):
        date = c["commit"]["committer"]["date"]
        if meilleur and date <= meilleur[0]:
            break
        if c["sha"] not in _DETEKT:  # le job « revoir » relit les mêmes commits pour chaque PR
            detail = api("GET", "repos/%s/commits/%s" % (depot, c["sha"]))
            # Sans « patch » (diff trop gros pour l'API), on compte le commit comme un changement.
            _DETEKT[c["sha"]] = any(f.get("filename") == VERSIONS and (f.get("patch") is None or touche_detekt(f["patch"]))
                                    for f in detail.get("files", []))
        if _DETEKT[c["sha"]]:
            meilleur = (date, c["sha"])
            break
    return meilleur


def regles_pour(depot, runs):
    """Le changement de règles postérieur au test « Qualité du code » de ces exécutions, ou None."""
    q = derniers(runs).get(QUALITE)
    return changement_regles(depot, q["created_at"]) if q else None


def etat_pour_resume(etat, description):
    """Valeur donnée au résumé des échecs (resume-echecs.py). « À retester » est rouge pour le statut
    mais aucun robot n'a échoué : le résumé reste alors tel quel (le commentaire de prevenir() dit
    quoi faire), au lieu d'afficher « 0 robot(s) en échec » ou d'effacer un vrai résumé."""
    return "retester" if description.startswith("à retester") else etat


def poser(depot, sha, etat, description):
    api("POST", "repos/%s/statuses/%s" % (depot, sha), {
        "state": etat, "context": CONTEXTE, "description": description[:139],
        "target_url": "%s/%s/actions/runs/%s" % (os.environ.get("GITHUB_SERVER_URL", "https://github.com"), depot, os.environ.get("GITHUB_RUN_ID", "")),
    })


def prevenir(depot, numero, regles, description):
    """Un commentaire sur la PR (une fois par changement des règles) : un statut seul ne réveille pas
    toujours le fil qui suit la PR, et une PR en fusion automatique resterait bloquée en silence."""
    marque = MARQUE_REGLES % regles[1]
    page = 1
    while True:
        lot = api("GET", "repos/%s/issues/%s/comments?per_page=100&page=%d" % (depot, numero, page))
        if any(marque in (c.get("body") or "") for c in lot):
            return False
        if len(lot) < 100:
            break
        page += 1
    api("POST", "repos/%s/issues/%s/comments" % (depot, numero), {"body": "%s\n**Tous les robots : %s.**\n\n"
        "Les règles de Detekt ont changé sur main (commit %s) après le dernier test de « %s » de cette PR. "
        "Le test reste vert sur l'ancienne version, mais ne dit plus si la PR passe avec les nouvelles règles. "
        "À faire : fusionner main dans la branche de la PR (ou la remettre à jour), la CI se relance seule ; "
        "corriger ensuite ce que Detekt signale. Une relance du robot ne suffit pas (elle reteste le même commit)."
        % (marque, description, regles[1][:10], QUALITE)})
    return True


def prs_ouvertes(depot):
    prs, page = [], 1
    while True:
        lot = api("GET", "repos/%s/pulls?state=open&per_page=100&page=%d" % (depot, page))
        prs += lot
        if len(lot) < 100:
            return prs
        page += 1


def revoir_ouvertes(depot, dossier):
    """Après un push sur main qui change les règles : verdict recalculé pour chaque PR ouverte, sans
    attendre (une PR dont un robot vient d'échouer sera revue par la fin de ce robot)."""
    cible = declare_pull_request_target(dossier)
    maintenant = datetime.datetime.now(datetime.timezone.utc)
    for pr in prs_ouvertes(depot):
        sha = pr["head"]["sha"]
        runs = executions(depot, sha, "pull_request", cible)
        regles = regles_pour(depot, runs)
        if not regles:
            continue
        etat, description, attente = decider(runs, set(), maintenant, regles)
        if attente or etat != "failure" or not description.startswith("à retester"):
            continue
        poser(depot, sha, etat, description)
        prevenu = prevenir(depot, pr["number"], regles, description)
        print("PR %s : %s%s" % (pr["number"], description, " (prévenue)" if prevenu else ""))
    return 0


def est_brouillon(depot, sha):
    """Vrai si une PR ouverte de ce commit (sa tête) est en brouillon. Une erreur de lecture compte
    comme brouillon : le verdict reste « en attente », jamais vert par défaut."""
    try:
        prs = api("GET", "repos/%s/commits/%s/pulls" % (depot, sha))
    except (urllib.error.URLError, OSError, ValueError) as e:
        print("::warning::état brouillon illisible (%s) : verdict laissé en attente" % e)
        return True
    return any(pr.get("state") == "open" and pr.get("head", {}).get("sha") == sha and pr.get("draft")
               for pr in prs)


def vu_fini(runs, declencheur, tentative=1):
    """Vrai si l'exécution [declencheur] figure terminée, ou déjà relancée (tentative suivante, quel
    que soit son état : relance.yml a pu la relancer avant que ce verdict, en file, ne démarre)."""
    for r in runs:
        if str(r.get("id")) == declencheur:
            if r.get("status") == "completed" or r.get("run_attempt", 1) > tentative:
                return True
    return False


def lire_executions(depot, sha, evenement, cible, declencheur, attendre=None, tentative=1):
    """Exécutions du commit, relues tant que le robot qui a déclenché ce verdict n'y figure pas fini.

    Ce verdict part à la fin d'un robot (workflow_run) : la liste contient forcément cette exécution,
    terminée. Une liste vide, ou qui la montre encore en cours, vient d'une réponse en retard de
    l'API (vu sur la PR 466 le 1er janv. 2027 : « aucun robot lancé » posé alors que 16 robots
    étaient verts, et plus rien ne relançait le calcul). declencheur : identifiant de cette
    exécution ; vide = pas de contrôle (appel à la main, ou lecture après une attente de relance :
    relance.yml relance alors le même numéro d'exécution, qui repasse en cours). Lève RuntimeError
    après cinq lectures : mieux vaut un verdict en échec, visible, qu'un statut faux posé pour de bon."""
    attendre = attendre or time.sleep
    for n in range(5):
        runs = executions(depot, sha, evenement, cible)
        if not declencheur or vu_fini(runs, declencheur, tentative):
            return runs
        if n < 4:
            print("Exécution %s pas encore visible terminée (%d exécution(s) lue(s)) : nouvelle lecture dans %d s."
                  % (declencheur, len(runs), 5 * 2 ** n))
            attendre(5 * 2 ** n)
    raise RuntimeError("l'exécution %s qui a déclenché ce verdict reste absente ou en cours après 5 lectures" % declencheur)


def principal():
    depot, sha, evenement = os.environ["DEPOT"], os.environ.get("SHA", ""), os.environ["EVENEMENT"]
    dossier = os.path.join(os.path.dirname(__file__), "..", "workflows")
    if evenement == "push":
        return revoir_ouvertes(depot, dossier)
    if evenement == "pull_request_target":
        evenement = "pull_request"
    if evenement not in ("pull_request", "merge_group"):
        print("Événement %s : pas de verdict (seulement les PR et la file de fusion)." % evenement)
        return 0
    attendus = attendus_file(dossier) if evenement == "merge_group" else set()
    cible = declare_pull_request_target(dossier)
    regles = None
    noms_lourds = lourds(dossier) if evenement == "pull_request" else frozenset()
    brouillon = evenement == "pull_request" and est_brouillon(depot, sha)
    declencheur = os.environ.get("RUN_ID", "")
    tentative = int(os.environ.get("RUN_ATTEMPT", "") or 1)
    for passage in range(6):
        try:
            # Seule la première lecture peut être en retard sur la fin du robot déclencheur.
            runs = lire_executions(depot, sha, evenement, cible, declencheur if passage == 0 else "", tentative=tentative)
        except RuntimeError as e:
            # Aucun statut posé : l'ancien reste, et la veille des blocages signale la PR.
            print("::error::Verdict non calculé : %s." % e)
            return 1
        etat, description, attente = decider(runs, attendus, datetime.datetime.now(datetime.timezone.utc),
                                             brouillon=brouillon, noms_lourds=noms_lourds)
        if not attente:
            break
        print("%s : nouvelle lecture dans %d s." % (description, attente))
        time.sleep(attente)
    if etat == "success" and evenement == "pull_request":
        # Dans la file de fusion, le commit testé contient déjà main à jour. Lu une seule fois, quand
        # tout est vert : seul ce cas peut encore changer.
        regles = regles_pour(depot, runs)
        etat, description, _ = decider(runs, attendus, datetime.datetime.now(datetime.timezone.utc), regles,
                                       brouillon=brouillon, noms_lourds=noms_lourds)
    print("Verdict %s : %s" % (etat, description))
    if os.environ.get("GITHUB_OUTPUT"):
        # Lu par l'étape suivante de verdict.yml (résumé des échecs sur la PR).
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
            f.write("etat=%s\n" % etat_pour_resume(etat, description))
    poser(depot, sha, etat, description)
    if regles and description.startswith("à retester"):
        try:
            for pr in api("GET", "repos/%s/commits/%s/pulls" % (depot, sha)):
                if pr.get("state") == "open" and pr.get("head", {}).get("sha") == sha:
                    prevenir(depot, pr["number"], regles, description)
        except (urllib.error.URLError, OSError, ValueError) as e:
            # Le statut est posé : un commentaire manqué ne rougit pas le verdict.
            print("::warning::PR non prévenue : %s" % e)
    return 0


if __name__ == "__main__":
    sys.exit(principal())
