#!/usr/bin/env python3
"""Tout ce qui s'arrête sur une PR ou sur main reçoit un message (robot « Conflits des PR »).

Le conflit avec main est signalé par conflits-pr.py. Ce script, lancé juste après, signale le reste
sur les PR vers main venues du dépôt lui-même (les PR de contributeurs extérieurs ne sont jamais
fusionnées par les robots, donc jamais relancées par eux) :

- identifiant en double : deux PR ouvertes ajoutent la même ligne XX-NN dans docs/origines/ (cas de
  DG-66, PR 397, 30 déc. 2026). Le conflit arrive dès que la première est fusionnée ; le signaler
  avant laisse le temps de prendre un autre numéro (.github/scripts/prochain-identifiant.py). Seule
  la PR au plus grand numéro est prévenue (une seule change de numéro), et seulement lors d'une
  ronde complète. Une ligne modifiée (retirée puis remise dans le même diff) n'est pas un ajout ;
- PR prête, verdict « Tous les robots » vert et fusionnable, mais toujours pas fusionnée plus de
  PRETE_NON_FUSIONNEE secondes après ce verdict (EN_FUSION_AUTO si sa fusion automatique est
  activée : la file de fusion peut la garder longtemps) ;
- PR prête, sans conflit, dont aucun contrôle ne tourne : ni contrôle ni verdict AUCUN_CONTROLE
  secondes après son commit, ou verdict resté « en attente » AUCUN_CONTROLE secondes sans aucun
  contrôle en file ou en cours (GitHub ne lance rien sur une PR en conflit : ce cas-là est le
  message de conflit) ;
- PR prête dont un contrôle est en file ou en cours depuis plus de CONTROLE_BLOQUE secondes ;
- PR prête dont le verdict est rouge (un robot en échec ou annulé), sauf « à retester », déjà dit
  par le verdict lui-même.

Après un verdict (variable TETE), seule la PR de ce commit est relue, sans les identifiants :
relire toutes les PR à chaque verdict userait la limite d'appels à l'API du jeton.

Chaque message porte une marque (<!-- veille:<cas>:<tête de la PR>… -->) : un seul message par cas
et par tête, jamais de doublon d'un passage à l'autre. Le commentaire réveille le fil qui suit la PR.

Côté main : quand la dernière compilation de main (build.yml) échoue, est annulée ou dure plus de
CONTROLE_BLOQUE secondes, un ticket « Compilation de main arrêtée » est ouvert (ou complété d'un
commentaire, un par commit). Quand main redevient verte, le robot le dit dans ce ticket et le ferme.

Le robot ne fait que lire, commenter et tenir son propre ticket : il ne fusionne, ne relance, ne
résout et ne pousse rien.
"""
from __future__ import annotations

import datetime as dt
import importlib.util
import os
import pathlib
import re
import sys
import time

_spec = importlib.util.spec_from_file_location("conflits_pr", pathlib.Path(__file__).with_name("conflits-pr.py"))
_C = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_C)

PRETE_NON_FUSIONNEE = 45 * 60
EN_FUSION_AUTO = 3 * 3600
AUCUN_CONTROLE = 30 * 60
CONTROLE_BLOQUE = 3 * 3600
VERDICT = "Tous les robots"
MARQUE_TICKET = "<!-- veille:main-arretee -->"
LIGNE_ID = re.compile(r"^\+\|\s*([A-Z][A-Z0-9]{0,5}-\d+)\s*\|")


def instant(texte: str | None) -> float | None:
    if not texte:
        return None
    return dt.datetime.strptime(texte, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc).timestamp()


def marque(*parties: str) -> str:
    return "<!-- veille:" + ":".join(parties) + " -->"


LIGNE_ID_RETIREE = re.compile(r"^-\|\s*([A-Z][A-Z0-9]{0,5}-\d+)\s*\|")


def ids_ajoutes(fichiers: list, avertir=print) -> set[str]:
    """Identifiants dont la PR ajoute la ligne dans un tableau de docs/origines/.

    Une ligne retirée et remise dans le même diff est une ligne modifiée, pas un nouveau numéro."""
    ids = set()
    for f in fichiers:
        nom = f.get("filename") or ""
        if nom.startswith("docs/origines/") and nom.endswith(".md"):
            if f.get("patch") is None and f.get("status") != "removed":
                avertir(f"::warning::{nom} : diff trop gros, rendu sans texte par GitHub ; identifiants non relus")
            plus, moins = set(), set()
            for ligne in (f.get("patch") or "").splitlines():
                m = LIGNE_ID.match(ligne)
                if m:
                    plus.add(m.group(1))
                m = LIGNE_ID_RETIREE.match(ligne)
                if m:
                    moins.add(m.group(1))
            ids |= plus - moins
    return ids


def doubles(ids_par_pr: dict[int, set[str]]) -> dict[int, dict[str, list[int]]]:
    """PR qui doit changer de numéro -> identifiant -> PR plus anciennes qui le gardent.

    Seule la PR au plus grand numéro de chaque groupe est prévenue : si toutes changeaient, le
    travail serait fait deux fois et elles risqueraient de reprendre le même nouveau numéro."""
    out: dict[int, dict[str, list[int]]] = {}
    for n, ids in ids_par_pr.items():
        for i in sorted(ids):
            autres = sorted(m for m, ids2 in ids_par_pr.items() if m != n and i in ids2)
            if autres and n > autres[-1]:
                out.setdefault(n, {})[i] = autres
    return out


def verdict_de(statuts: list) -> dict | None:
    """Le dernier statut « Tous les robots » de la tête (l'API rend le plus récent d'abord)."""
    return next((s for s in statuts if s.get("context") == VERDICT), None)


def constats(p: dict, verdict: dict | None, controles: list, date_commit: float | None,
             maintenant: float) -> list[tuple[str, str]]:
    """(marque, texte) de chaque blocage d'une PR prête, d'après son état."""
    sha = p["head"]["sha"]
    out = []
    etat = (verdict or {}).get("state")
    description = (verdict or {}).get("description") or ""
    if etat in ("failure", "error") and not description.startswith("à retester"):
        out.append((marque("verdict-rouge", sha),
                    f"**Verdict rouge** sur la tête `{sha[:8]}` : {(verdict or {}).get('description') or 'un robot a échoué'}. "
                    "Trouver la cause et la corriger (une seule relance par job, jamais un test sauté)."))
    if etat == "success" and p.get("mergeable_state") == "clean":
        depuis = instant((verdict or {}).get("updated_at"))
        delai = EN_FUSION_AUTO if p.get("auto_merge") else PRETE_NON_FUSIONNEE
        if depuis is not None and maintenant - depuis > delai:
            out.append((marque("prete-non-fusionnee", sha),
                        f"**Prête et toute verte, mais pas fusionnée** depuis {int((maintenant - depuis) // 60)} min "
                        f"(tête `{sha[:8]}`). Fusionner si la relecture est faite, sinon dire ce qui manque."))
    actifs = [c for c in controles if c.get("status") in ("queued", "in_progress")]
    if p.get("mergeable_state") != "dirty" and not actifs:
        if verdict is None and not controles:
            depuis = date_commit
        elif etat == "pending":
            depuis = instant((verdict or {}).get("updated_at"))
        else:
            depuis = None
        if depuis is not None and maintenant - depuis > AUCUN_CONTROLE:
            out.append((marque("aucun-controle", sha),
                        f"**Aucun contrôle en cours** sur la tête `{sha[:8]}` depuis {int((maintenant - depuis) // 60)} min, "
                        "et pas de verdict final. Vérifier que les robots ont démarré (PR prête, déclencheurs, file des machines)."))
    bloques = []
    for c in actifs:
        debut = instant(c.get("started_at"))
        if debut is not None and maintenant - debut > CONTROLE_BLOQUE:
            bloques.append(f"`{c.get('name')}` ({int((maintenant - debut) // 60)} min)")
    if bloques:
        out.append((marque("controle-bloque", sha),
                    f"**Contrôle bloqué** sur la tête `{sha[:8]}` : " + ", ".join(sorted(bloques))
                    + ". Voir ce qui l'arrête (le job a sa propre limite de temps, il ne devrait pas durer autant)."))
    return out


def principal(depot: str, api=None, maintenant=None, tete: str = "") -> int:
    api = api or _C.api
    maintenant = maintenant if maintenant is not None else time.time()

    def pages(chemin):
        out, n = [], 1
        sep = "&" if "?" in chemin else "?"
        while True:
            lot = api("GET", f"{chemin}{sep}per_page=100&page={n}") or []
            out += lot
            if len(lot) < 100:
                return out
            n += 1

    erreurs = postes = 0
    ouvertes = [r for r in pages(f"repos/{depot}/pulls?state=open&base=main")
                if (r.get("head", {}).get("repo") or {}).get("full_name") == depot]
    ids_par_pr = {}
    if tete:  # après un verdict : la PR de ce commit seulement, sans les identifiants
        ouvertes = [r for r in ouvertes if r["head"]["sha"] == tete]
    for r in ([] if tete else ouvertes):
        try:
            ids_par_pr[r["number"]] = ids_ajoutes(pages(f"repos/{depot}/pulls/{r['number']}/files"))
        except Exception as e:
            erreurs += 1
            print(f"::warning::PR {r['number']} : fichiers illisibles ({type(e).__name__}: {e})")
    en_double = doubles(ids_par_pr)

    for r in ouvertes:
        n, sha = r["number"], r["head"]["sha"]
        try:
            a_poster = []
            for i, autres in en_double.get(n, {}).items():
                a_poster.append((marque("identifiant-double", i, *map(str, autres)),
                                 f"**Identifiant en double** : `{i}` est aussi ajouté par la PR plus ancienne "
                                 + ", ".join(f"#{m}" for m in autres)
                                 + ", qui le garde. La seconde fusionnée serait en conflit : changer de numéro "
                                 "**dans cette PR-ci** avec `python3 .github/scripts/prochain-identifiant.py "
                                 + i.split("-")[0] + "`."))
            if not r.get("draft"):
                p = api("GET", f"repos/{depot}/pulls/{n}") or r
                verdict = verdict_de(api("GET", f"repos/{depot}/commits/{sha}/statuses?per_page=100") or [])
                controles = controles_de(api, depot, sha)
                date_commit = None
                if not controles and verdict is None:
                    c = api("GET", f"repos/{depot}/commits/{sha}") or {}
                    date_commit = instant(((c.get("commit") or {}).get("committer") or {}).get("date"))
                a_poster += constats(p, verdict, controles, date_commit, maintenant)
            if not a_poster:
                continue
            deja = "".join(c.get("body") or "" for c in pages(f"repos/{depot}/issues/{n}/comments"))
            for m, t in a_poster:
                if m in deja:
                    continue
                api("POST", f"repos/{depot}/issues/{n}/comments",
                    {"body": m + "\n" + t + "\n\n_Robot « Conflits des PR » (`veille-blocages.py`), un seul message par cas._"})
                postes += 1
                print(f"PR {n} : {m}")
        except Exception as e:  # une PR en erreur n'empêche pas de lire les suivantes
            erreurs += 1
            print(f"::warning::PR {n} : veille impossible ({type(e).__name__}: {e})")

    try:
        if not tete:  # la compilation de main est relue au push sur main et à chaque ronde
            postes += veille_main(depot, api, pages, maintenant)
    except Exception as e:
        erreurs += 1
        print(f"::warning::Compilation de main : veille impossible ({type(e).__name__}: {e})")
    print(f"{postes} message(s), {erreurs} erreur(s)")
    return 1 if erreurs else 0


def controles_de(api, depot: str, sha: str) -> list:
    """Tous les contrôles d'un commit (plusieurs pages : 26 robots et leurs matrices)."""
    out, n = [], 1
    while True:
        lot = (api("GET", f"repos/{depot}/commits/{sha}/check-runs?per_page=100&page={n}") or {}).get("check_runs") or []
        out += lot
        if len(lot) < 100:
            return out
        n += 1


def veille_main(depot: str, api, pages, maintenant: float) -> int:
    runs = (api("GET", f"repos/{depot}/actions/workflows/build.yml/runs?branch=main&event=push&per_page=5") or {}).get("workflow_runs") or []
    if not runs:
        return 0
    dernier = runs[0]
    sha = dernier["head_sha"]
    arretee = dernier.get("conclusion") in ("failure", "timed_out", "cancelled", "startup_failure") or (
        dernier.get("status") != "completed" and maintenant - (instant(dernier.get("created_at")) or maintenant) > CONTROLE_BLOQUE)
    # Retrouvé par sa marque, pas par l'étiquette (qu'une personne peut retirer).
    tickets = [t for t in pages(f"repos/{depot}/issues?state=open&creator=github-actions%5Bbot%5D")
               if MARQUE_TICKET in (t.get("body") or "") and not t.get("pull_request")]
    ticket = tickets[0] if tickets else None
    if arretee:
        cause = dernier.get("conclusion") or f"en cours depuis plus de {CONTROLE_BLOQUE // 3600} h"
        ligne = (f"Compilation n° {dernier.get('run_number')} de `main` (`{sha[:8]}`) : **{cause}**. "
                 f"[Exécution]({dernier.get('html_url')}). Trouver la cause et la corriger ; aucun build ne "
                 "sera publié tant qu'elle reste arrêtée.")
        m = marque("main", sha, str(dernier.get("id")), dernier.get("conclusion") or "bloquee")
        if ticket is None:
            api("POST", f"repos/{depot}/issues", {
                "title": "Compilation de main arrêtée", "labels": ["ci"],
                "body": MARQUE_TICKET + "\n" + m + "\n" + ligne + "\n\n_Ticket tenu par le robot « Conflits des PR » "
                        "(`veille-blocages.py`) : il le ferme quand main redevient verte._"})
            return 1
        deja = (ticket.get("body") or "") + "".join(c.get("body") or "" for c in pages(f"repos/{depot}/issues/{ticket['number']}/comments"))
        if m not in deja:
            api("POST", f"repos/{depot}/issues/{ticket['number']}/comments", {"body": m + "\n" + ligne})
            return 1
        return 0
    if ticket is not None and dernier.get("conclusion") == "success":
        api("POST", f"repos/{depot}/issues/{ticket['number']}/comments",
            {"body": f"La compilation n° {dernier.get('run_number')} de `main` (`{sha[:8]}`) a réussi : main est de "
                     "nouveau verte, ticket fermé par le robot."})
        api("PATCH", f"repos/{depot}/issues/{ticket['number']}", {"state": "closed", "state_reason": "completed"})
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(principal(os.environ["DEPOT"], tete=os.environ.get("TETE", "")))
