#!/usr/bin/env python3
"""Signal des PR prêtes devenues en conflit avec main (robot « Conflits des PR », conflits-pr.yml).

Après chaque push sur main, chaque PR ouverte qui n'est pas un brouillon est relue : si GitHub la
dit en conflit avec main (mergeable false, état « dirty »), un commentaire le dit sur la PR, avec
les fichiers touchés des deux côtés depuis le point de départ de la branche. Le fil qui suit la PR
en est averti (il reçoit les commentaires de sa PR) au lieu de rester des heures devant une PR
verte que GitHub refuse de fusionner (cas de la PR 305, 24 déc. 2026).

Un seul commentaire par conflit : il porte la marque <!-- conflit-main:<tête de la PR> -->. Tant que
la tête de la PR ne change pas, aucun nouveau commentaire, même si main avance encore. Un nouveau
commit sur la PR qui reste ou redevient en conflit en reçoit un nouveau.

Le robot ne fait que lire et commenter : il ne fusionne rien, ne résout rien, ne pousse rien.
"""
from __future__ import annotations

import json
import os
import sys
import time
import urllib.error
import urllib.request

MARQUE = "<!-- conflit-main:{sha} -->"
ATTENTES = (5, 20, 60)          # secondes entre deux essais d'un appel à l'API
CALCUL = (5, 10, 15, 20, 30)    # attente du calcul de mergeable par GitHub (calcul paresseux)
MAX_FICHIERS = 30


def api(methode: str, chemin: str, corps=None):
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
            # Limite de débit ou panne passagère d'une lecture : nouvel essai ; jamais un POST (doublon).
            debit = e.code == 429 or (e.code == 403 and (e.headers or {}).get("X-RateLimit-Remaining") == "0")
            if essai == 3 or not (debit or (e.code >= 500 and methode != "POST")):
                raise
        except (urllib.error.URLError, TimeoutError):
            if essai == 3 or methode == "POST":
                raise
        time.sleep(ATTENTES[essai])
    return None


def pages(chemin: str) -> list:
    """Toutes les pages d'une liste (per_page=100&page=N : --paginate peut s'arrêter à la 1re)."""
    out, n = [], 1
    sep = "&" if "?" in chemin else "?"
    while True:
        lot = api("GET", f"{chemin}{sep}per_page=100&page={n}") or []
        out += lot
        if len(lot) < 100:
            return out
        n += 1


def etat_fusion(depot: str, numero: int, dormir=time.sleep) -> dict | None:
    """La PR une fois que GitHub a calculé mergeable (None tant qu'il calcule) ; None s'il n'a pas fini."""
    for attente in (0, *CALCUL):
        if attente:
            dormir(attente)
        p = api("GET", f"repos/{depot}/pulls/{numero}")
        if p is None or p.get("state") != "open":
            return None
        if p.get("mergeable") is not None:
            return p
    return None


def en_conflit(p: dict) -> bool:
    """Vrai conflit avec main seulement : « dirty ». Un statut rouge ou en attente (« blocked »,
    « unstable ») n'est pas un conflit, et un calcul inachevé non plus (jamais de fausse alerte)."""
    return p.get("mergeable") is False and p.get("mergeable_state") == "dirty"


def deja_signale(commentaires: list, sha: str) -> bool:
    marque = MARQUE.format(sha=sha)
    return any(marque in (c.get("body") or "") for c in commentaires)


def fichiers_des_deux_cotes(depot: str, p: dict) -> list[str]:
    """Fichiers changés par la PR et aussi sur main depuis le point de départ de la branche : les
    candidats au conflit (git seul sait lesquels se chevauchent ; la liste aide le fil à commencer)."""
    try:
        cmp_pr = api("GET", f"repos/{depot}/compare/{p['base']['ref']}...{p['head']['sha']}")
        base = cmp_pr["merge_base_commit"]["sha"]
        cmp_main = api("GET", f"repos/{depot}/compare/{base}...{p['base']['ref']}")
        cote_pr = {f["filename"] for f in pages(f"repos/{depot}/pulls/{p['number']}/files")}
        cote_main = {f["filename"] for f in cmp_main.get("files") or []}
        return sorted(cote_pr & cote_main)
    except (urllib.error.HTTPError, urllib.error.URLError, KeyError, TypeError):
        return []


def texte(p: dict, fichiers: list[str], sha_main: str) -> str:
    lignes = [
        MARQUE.format(sha=p["head"]["sha"]),
        f"**Conflit avec `{p['base']['ref']}`** : GitHub ne peut plus fusionner cette PR "
        f"(tête `{p['head']['sha'][:8]}`, `{p['base']['ref']}` à `{sha_main[:8]}`).",
        "",
        f"Reprendre `{p['base']['ref']}` dans la branche et résoudre le conflit sans rien retirer, "
        "puis laisser les robots repasser. Ce robot ne fusionne ni ne résout rien lui-même.",
    ]
    if fichiers:
        lignes += ["", "Fichiers changés des deux côtés depuis le départ de la branche :", ""]
        lignes += [f"- `{f}`" for f in fichiers[:MAX_FICHIERS]]
        if len(fichiers) > MAX_FICHIERS:
            lignes.append(f"- … et {len(fichiers) - MAX_FICHIERS} autres")
    lignes += ["", "_Robot « Conflits des PR » (`conflits-pr.yml`), un seul message par conflit._"]
    return "\n".join(lignes)


def principal(depot: str, sha_main: str, dormir=time.sleep) -> int:
    signalees = 0
    for resume in pages(f"repos/{depot}/pulls?state=open"):
        if resume.get("draft"):
            continue
        p = etat_fusion(depot, resume["number"], dormir)
        if p is None:
            if resume.get("state") == "open":
                print(f"PR {resume['number']} : état de fusion pas encore calculé, lue au prochain push")
            continue
        if not en_conflit(p):
            continue
        sha = p["head"]["sha"]
        commentaires = pages(f"repos/{depot}/issues/{p['number']}/comments")
        if deja_signale(commentaires, sha):
            print(f"PR {p['number']} : conflit déjà signalé pour {sha[:8]}")
            continue
        api("POST", f"repos/{depot}/issues/{p['number']}/comments",
            {"body": texte(p, fichiers_des_deux_cotes(depot, p), sha_main)})
        signalees += 1
        print(f"PR {p['number']} : conflit signalé")
    print(f"{signalees} PR signalée(s)")
    return 0


if __name__ == "__main__":
    sys.exit(principal(os.environ["DEPOT"], os.environ.get("SHA_MAIN", "")))
