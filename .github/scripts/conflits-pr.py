#!/usr/bin/env python3
"""Signal des PR devenues en conflit avec main (robot « Conflits des PR », conflits-pr.yml).

Après chaque push sur main, chaque PR ouverte vers main, brouillon compris, est relue : si GitHub la
dit en conflit avec main (mergeable false, état « dirty »), un commentaire le dit sur la PR, avec
les fichiers touchés des deux côtés depuis le point de départ de la branche. Le fil qui suit la PR
en est averti (il reçoit les commentaires de sa PR) au lieu de rester des heures devant une PR
verte que GitHub refuse de fusionner (cas de la PR 305, 24 déc. 2026). Les brouillons aussi : la
PR 397 est entrée en conflit en brouillon, puis passée prête sans que personne le sache (30 déc. 2026).

Un seul commentaire par conflit : il porte la marque <!-- conflit-main:<tête de la PR> -->. Tant que
la tête de la PR ne change pas, aucun nouveau commentaire, même si main avance encore. Un nouveau
commit sur la PR qui reste ou redevient en conflit en reçoit un nouveau au passage suivant (push sur
main, fin de chaque verdict des robots, ou ronde de chaque demi-heure, qui rattrape aussi un calcul
de GitHub encore inachevé au passage précédent).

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
            entetes = e.headers or {}
            debit = e.code == 429 or (e.code == 403 and (entetes.get("X-RateLimit-Remaining") == "0"
                                                         or entetes.get("Retry-After") is not None))
            if essai == 3 or not (debit or (e.code >= 500 and methode != "POST")):
                raise
        except (urllib.error.URLError, OSError):  # dont délai dépassé et connexion coupée pendant la lecture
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


def etats_fusion(depot: str, numeros: list[int], dormir=time.sleep) -> tuple[dict[int, dict], list[int]]:
    """Les PR dont GitHub a calculé mergeable (None tant qu'il calcule), et celles encore en calcul.
    Une première lecture de chaque PR lance tous les calculs ensemble ; les attentes ne relisent
    ensuite que les PR pas encore calculées (une fermée en route est oubliée)."""
    prets: dict[int, dict] = {}
    restants = list(numeros)
    for attente in (0, *CALCUL):
        if not restants:
            break
        if attente:
            dormir(attente)
        encore = []
        for n in restants:
            p = api("GET", f"repos/{depot}/pulls/{n}")
            if p is None or p.get("state") != "open":
                continue
            if p.get("mergeable") is None:
                encore.append(n)
            else:
                prets[n] = p
        restants = encore
    return prets, restants


def en_conflit(p: dict) -> bool:
    """Vrai conflit avec main seulement : « dirty ». Un statut rouge ou en attente (« blocked »,
    « unstable ») n'est pas un conflit, et un calcul inachevé non plus (jamais de fausse alerte)."""
    return p.get("mergeable") is False and p.get("mergeable_state") == "dirty"


def deja_signale(commentaires: list, sha: str) -> bool:
    marque = MARQUE.format(sha=sha)
    return any(marque in (c.get("body") or "") for c in commentaires)


def fichiers_des_deux_cotes(depot: str, p: dict) -> tuple[list[str], bool]:
    """Fichiers changés par la PR et aussi sur main depuis le point de départ de la branche : les
    candidats au conflit (git seul sait lesquels se chevauchent ; la liste aide le fil à commencer)."""
    try:
        cmp_pr = api("GET", f"repos/{depot}/compare/{p['base']['ref']}...{p['head']['sha']}")
        base = cmp_pr["merge_base_commit"]["sha"]
        cmp_main = api("GET", f"repos/{depot}/compare/{base}...{p['base']['ref']}")
        cote_pr = {f["filename"] for f in pages(f"repos/{depot}/pulls/{p['number']}/files")}
        fichiers_main = cmp_main.get("files") or []
        cote_main = {f["filename"] for f in fichiers_main}
        # La comparaison de GitHub s'arrête à 300 fichiers : liste alors peut-être incomplète.
        return sorted(cote_pr & cote_main), len(fichiers_main) >= 300
    except (urllib.error.HTTPError, urllib.error.URLError, OSError, KeyError, TypeError):
        return [], False


def texte(p: dict, fichiers: list[str], sha_main: str, coupee: bool = False) -> str:
    lignes = [
        MARQUE.format(sha=p["head"]["sha"]),
        f"**Conflit avec `{p['base']['ref']}`** : GitHub ne peut plus fusionner cette PR "
        f"(tête `{p['head']['sha'][:8]}`, `{p['base']['ref']}` à `{sha_main[:8]}`).",
        "",
        f"Reprendre `{p['base']['ref']}` dans la branche et résoudre le conflit sans rien retirer, "
        "puis laisser les robots repasser. Ce robot ne fusionne ni ne résout rien lui-même.",
    ]
    if fichiers:
        lignes += ["", "Fichiers changés des deux côtés depuis le départ de la branche"
                   + (" (liste peut-être incomplète : plus de 300 fichiers changés sur main)" if coupee else "") + " :", ""]
        lignes += [f"- `{f}`" for f in fichiers[:MAX_FICHIERS]]
        if len(fichiers) > MAX_FICHIERS:
            lignes.append(f"- … et {len(fichiers) - MAX_FICHIERS} autres")
    lignes += ["", "_Robot « Conflits des PR » (`conflits-pr.yml`), un seul message par conflit._"]
    return "\n".join(lignes)


def principal(depot: str, sha_main: str, dormir=time.sleep, tete: str = "") -> int:
    # Seules les PR vers main : un push sur main ne change rien aux autres.
    # Brouillons compris : un brouillon en conflit le reste en passant prêt (PR 397, 30 déc. 2026).
    # Après un verdict (tete donnée), seule la PR de ce commit est relue : un verdict ne change
    # rien aux autres, et relire toutes les PR à chaque verdict userait la limite d'appels à l'API.
    pretes = [r["number"] for r in pages(f"repos/{depot}/pulls?state=open&base=main")
              if not tete or r.get("head", {}).get("sha") == tete]
    prets, en_calcul = etats_fusion(depot, pretes, dormir)
    for n in en_calcul:
        print(f"PR {n} : état de fusion pas encore calculé par GitHub, relue au prochain passage")
    signalees, erreurs = 0, 0
    for n in pretes:
        p = prets.get(n)
        if p is None or not en_conflit(p):
            continue
        try:
            sha = p["head"]["sha"]
            if deja_signale(pages(f"repos/{depot}/issues/{n}/comments"), sha):
                print(f"PR {n} : conflit déjà signalé pour {sha[:8]}")
                continue
            fichiers, coupee = fichiers_des_deux_cotes(depot, p)
            api("POST", f"repos/{depot}/issues/{n}/comments", {"body": texte(p, fichiers, sha_main, coupee)})
            signalees += 1
            print(f"PR {n} : conflit signalé")
        except Exception as e:  # une PR en erreur n'empêche pas de lire les suivantes
            erreurs += 1
            print(f"::warning::PR {n} : signal du conflit impossible ({type(e).__name__}: {e})")
    print(f"{signalees} PR signalée(s), {erreurs} erreur(s)")
    return 1 if erreurs else 0

if __name__ == "__main__":
    sys.exit(principal(os.environ["DEPOT"], os.environ.get("SHA_MAIN", ""), tete=os.environ.get("TETE", "")))
