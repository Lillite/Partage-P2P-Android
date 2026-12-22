#!/usr/bin/env python3
"""Robot GitHub vers Discord (cahier SI, lot 3 : SI-61 à SI-63 ; docs/DISCORD.md).

Python standard seulement. Fabrique un message, le contrôle, puis l'envoie à un webhook Discord :

  discord.py release    --evenement F.json            nouvelle release -> salon annonces (FR et EN)
  discord.py release    --releases F.json --sha SHA   la release créée pour ce commit (workflow_run)
  discord.py pr         --pulls F.json                PR fusionnées    -> salon robots-github
  discord.py ticket     --evenement F.json            nouveau ticket   -> salon robots-github
  discord.py regression --donnees DIR [--maintenant]  régressions des tableaux -> robots-github
  discord.py automod [--noms FICHIER]                 règles AutoMod à coller dans Discord (SI-60)

Options communes : --depot OWNER/NOM, --essai (affiche le message, n'envoie rien).

Règles (SI-62, SI-63) :
- aucune mention : allowed_mentions vide, et « @everyone », « @here », « <@…> » neutralisés ;
- aperçus de liens coupés (drapeau SUPPRESS_EMBEDS) : rien d'externe n'est affiché par Discord ;
- avant l'envoi, le texte passe par verifier-confidentialite.py et verifier-donnees-personnelles.py ;
  s'ils refusent, rien n'est envoyé (code 3 ; code 0 pour le titre d'un ticket, écrit par n'importe qui) ;
- sans le secret du salon (DISCORD_WEBHOOK_ANNONCES, DISCORD_WEBHOOK_ROBOTS), rien n'est envoyé et
  le résumé du robot le dit (code 0) ;
- le robot ne poste jamais ce que les règles AutoMod du serveur bloquent chez un membre ;
- 429 et 5xx : deux nouveaux essais ; l'adresse du webhook n'est jamais affichée.
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ICI = pathlib.Path(__file__).resolve().parent
DEPOT_DEFAUT = "Lillite/Partage-P2P-Android"
SITE = "https://lillite.github.io/Partage-P2P-Android/"
LIMITE = 2000  # caractères d'un message Discord
SUPPRESS_EMBEDS = 1 << 2
SECRETS = {"annonces": "DISCORD_WEBHOOK_ANNONCES", "robots": "DISCORD_WEBHOOK_ROBOTS"}
WEBHOOK = re.compile(r"^https://(?:discord\.com|discordapp\.com|ptb\.discord\.com|canary\.discord\.com)/api/webhooks/\d+/[\w-]+$")
REUSSI = ("reussi", "reussi_relance")


# ----------------------------------------------------------------------------- texte sûr

def neutraliser(texte: str) -> str:
    """Aucune mention possible, même si allowed_mentions était ignoré (SI-62)."""
    t = re.sub(r"@(everyone|here)", "@\u200b\\1", texte)
    t = re.sub(r"<(@[!&]?|#)(\d+)>", "<\u200b\\1\\2>", t)
    return t


def couper(texte: str, limite: int = LIMITE) -> str:
    if len(texte) <= limite:
        return texte
    coupe = texte[:limite - 2]
    coupe = coupe[:coupe.rfind("\n")] if "\n" in coupe else coupe
    return coupe + "\n…"


# Ce qui change l'affichage dans Discord au milieu d'une ligne : gras, italique, barré, souligné,
# spoilers, code, citations, liens masqués « [texte](adresse) », mentions et émojis « <…> ».
BALISAGE = re.compile(r"([\\`*_~|>\[\]<])")


def ligne(texte: str, n: int = 200) -> str:
    """Un titre venu de GitHub : une ligne, coupée, et tout le balisage Discord échappé (liens
    masqués, spoilers, gras, citations, émojis personnalisés) : il s'affiche tel quel."""
    t = " ".join(str(texte or "").split())
    t = t if len(t) <= n else t[:n - 1] + "…"
    # Une adresse écrite dans un titre n'est pas cliquable (le lien du ticket l'est, lui).
    t = re.sub(r"(?i)\b([a-z][a-z0-9+.-]*):/{2}", "\\1:/\u200b/", t)
    return BALISAGE.sub(r"\\\1", t)


def charge(texte: str) -> dict:
    return {"content": couper(neutraliser(texte)), "allowed_mentions": {"parse": []},
            "flags": SUPPRESS_EMBEDS, "username": "Partage P2P"}


# ----------------------------------------------------------------------------- messages

def message_release(r: dict, depot: str = DEPOT_DEFAUT) -> str:
    """SI-61 : annonce d'une release, français puis anglais, avec le lien et les empreintes."""
    nom = ligne(r.get("name") or r.get("tag_name"))
    url = r.get("html_url") or f"https://github.com/{depot}/releases"
    pre = bool(r.get("prerelease"))
    apks = [a for a in r.get("assets") or [] if str(a.get("name", "")).endswith(".apk")]
    lignes = [f"**{nom}**" + (" (pré-version / pre-release)" if pre else ""),
              f"Nouvelle version disponible : {url}",
              f"New version available: {url}",
              f"Vérifier le fichier / verify the file: {SITE}telecharger.html"]
    if apks:
        lignes.append("SHA-256 :")
        for a in apks:
            d = str(a.get("digest") or "")
            if d.startswith("sha256:") and re.fullmatch(r"[0-9a-f]{64}", d[7:]):
                lignes.append(f"`{d[7:]}`  {ligne(a.get('name'), 120)}")
    return "\n".join(lignes)


def lien(url) -> str:
    """Lien GitHub du dépôt seulement, entre chevrons (pas d'aperçu) ; rien s'il manque."""
    u = str(url or "")
    return f" <{u}>" if re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+/(?:pull|issues)/\d+", u) else ""


def message_pr(prs: list[dict]) -> str | None:
    """SI-61 : PR fusionnées (commit poussé sur main)."""
    fusionnees = [p for p in prs if isinstance(p, dict) and p.get("merged_at")]
    if not fusionnees:
        return None
    vus, lignes = set(), []
    for p in fusionnees:
        n = int(p.get("number") or 0)
        if n in vus:
            continue
        vus.add(n)
        lignes.append(f"PR fusionnée / merged: #{n} {ligne(p.get('title'))}{lien(p.get('html_url'))}")
    return "\n".join(lignes)


def message_ticket(i: dict) -> str | None:
    """SI-61 : nouveau ticket (les pull requests, que l'API range aussi en tickets, sont ignorées)."""
    if not isinstance(i, dict) or "pull_request" in i:
        return None
    return f"Nouveau ticket / new issue: #{int(i.get('number') or 0)} {ligne(i.get('title'))}{lien(i.get('html_url'))}"


def lire_jsonl(f: pathlib.Path) -> list[dict]:
    if not f.is_file():
        return []
    out = []
    for l in f.read_text(encoding="utf-8").splitlines():
        try:
            e = json.loads(l)
        except ValueError:
            continue
        if isinstance(e, dict):
            out.append(e)
    return out


def utc(d: dt.datetime) -> dt.datetime:
    return d.replace(tzinfo=dt.timezone.utc) if d.tzinfo is None else d.astimezone(dt.timezone.utc)


def date_de(e: dict) -> dt.datetime | None:
    try:
        return utc(dt.datetime.fromisoformat(str(e.get("date", "")).replace("Z", "+00:00")))
    except ValueError:
        return None


def message_regression(donnees: pathlib.Path, maintenant: dt.datetime, fenetre_h: int = 24) -> str | None:
    """SI-61 : régressions des tableaux publiés la veille. Interopérabilité : case réussie la nuit
    d'avant et en échec la dernière nuit. Reproductible : dernière compilation non identique alors
    que la précédente l'était (compilations de release seulement, comme le site). Seulement si la
    dernière mesure date de moins de fenetre_h heures (le robot passe une fois par jour)."""
    lignes = []
    maintenant = utc(maintenant)

    def recent(e):
        d = date_de(e)
        return d is not None and maintenant - d <= dt.timedelta(hours=fenetre_h)

    hist = [e for e in lire_jsonl(donnees / "interop" / "historique.jsonl") if isinstance(e.get("cases"), list)]
    if len(hist) >= 2 and recent(hist[-1]):
        avant = {(c.get("client"), c.get("scenario")): c.get("statut") for c in hist[-2]["cases"]}
        for c in hist[-1]["cases"]:
            cle = (c.get("client"), c.get("scenario"))
            # Même règle que tableaux.py : réussie la veille, ou job entier tombé (execution, preparation).
            if c.get("statut") == "echec" and (avant.get(cle) in REUSSI or c.get("scenario") in ("execution", "preparation")):
                lignes.append(f"- {ligne(c.get('client'), 40)} : {ligne(c.get('libelle') or c.get('scenario'), 80)}")
        if lignes:
            lignes.insert(0, f"Régression d'interopérabilité / interoperability regression ({len(lignes)}) : {SITE}interop/")
    rep = [e for e in lire_jsonl(donnees / "reproductible" / "historique.jsonl") if e.get("mode", "release") == "release"]
    if len(rep) >= 2 and recent(rep[-1]) and rep[-1].get("reproductible") is False and rep[-2].get("reproductible") is True:
        lignes.append(f"Compilation non reproductible / build not reproducible : {SITE}reproductible/")
    return "\n".join(lignes) or None


# ----------------------------------------------------------------------------- AutoMod (SI-60)

# Expressions de la règle « Liens de partage et clés » (syntaxe Rust de Discord, 10 au plus,
# 260 caractères chacune). Insensibles à la casse dans Discord.
AUTOMOD_MOTIFS = [
    r"magnet:\?",                                                        # liens magnet
    r"ed2k://\|",                                                         # liens ed2k
    r"(?:passkey|torrent_pass|authkey|passkey_id)\s*[=:]\s*[0-9a-zA-Z]{16,}",  # clés dans un texte
    r"/[0-9a-fA-F]{32}/announce",                                         # annonce avec clé dans le chemin
    r"[?&](?:passkey|pk|torrent_pass|authkey)=[0-9a-zA-Z]{16,}",            # annonce avec clé en paramètre
    r"(?:discord\.gg|discord(?:app)?\.com/invite)/[\w-]+",              # invitations vers d'autres serveurs
]
LISTE_PRIVES = "core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt"


def automod_mots(racine: pathlib.Path, noms: pathlib.Path | None = None) -> list[str]:
    """Mots-clés AutoMod (« *mot* ») : domaines des trackers privés connus de l'appli, plus les noms
    que le mainteneur saisit dans un fichier à lui, hors du dépôt (--noms, un nom par ligne). La
    sortie de la commande s'affiche seulement sur sa machine, pour être collée dans Discord."""
    sources = [racine / LISTE_PRIVES] + ([noms] if noms else [])
    mots, vus = [], set()
    for f in sources:
        for l in f.read_text(encoding="utf-8").splitlines():
            l = " ".join(l.strip().lower().split())
            if l and not l.startswith("#") and 3 <= len(l) <= 58 and "," not in l and l not in vus:
                vus.add(l)
                mots.append(f"*{l}*")
    return mots


def interdit_par_automod(texte: str, racine: pathlib.Path, env=os.environ) -> bool:
    """Le robot ne poste jamais ce que les règles du serveur bloquent chez un membre (SI-60) :
    AutoMod ne relit pas les messages d'un webhook. Les noms que le mainteneur ajoute avec --noms
    restent hors du dépôt : le secret facultatif DISCORD_NOMS_AUTOMOD (noms séparés par des
    virgules ou des retours à la ligne) les donne au robot."""
    if any(re.search(m, texte, re.I) for m in AUTOMOD_MOTIFS):
        return True
    bas = " ".join(texte.lower().split())
    noms = [" ".join(n.strip().lower().split()) for n in re.split(r"[,\n]", env.get("DISCORD_NOMS_AUTOMOD", "") or "")]
    if any(len(n) >= 3 and n in bas for n in noms):
        return True
    try:
        return any(m.strip("*") in bas for m in automod_mots(racine))
    except OSError:
        return False


def paquets(mots: list[str], taille: int = 1000) -> list[list[str]]:
    """Une règle AutoMod accepte au plus 1000 mots-clés : une règle par paquet."""
    return [mots[i:i + taille] for i in range(0, len(mots), taille)]


# ----------------------------------------------------------------------------- contrôle et envoi

def controler(texte: str, racine: pathlib.Path) -> list[str]:
    """SI-62 : les deux contrôleurs du dépôt relisent le message avant l'envoi."""
    with tempfile.TemporaryDirectory() as t:
        (pathlib.Path(t) / "message.md").write_text(texte, encoding="utf-8")
        refus = []
        for script, args in (("verifier-confidentialite.py", ["--dossier", t]), ("verifier-donnees-personnelles.py", ["--arbre", t])):
            r = subprocess.run([sys.executable, "-I", str(ICI / script), *args], capture_output=True, text=True, cwd=str(racine))
            if r.returncode != 0:
                refus.append(script)
        return refus


def envoyer(url: str, donnees: dict, ouvrir=urllib.request.urlopen, essais: int = 3, attendre=time.sleep) -> int:
    """POST au webhook ; 429 et erreurs 5xx : nouvel essai (délai retry_after de Discord, 60 s au plus)."""
    if not WEBHOOK.match(url):
        raise ValueError("adresse de webhook invalide (attendu https://discord.com/api/webhooks/…)")
    for essai in range(1, essais + 1):
        req = urllib.request.Request(url + "?wait=true", data=json.dumps(donnees).encode("utf-8"), method="POST",
                                     headers={"Content-Type": "application/json", "User-Agent": "partage-p2p-robot"})
        try:
            with ouvrir(req, timeout=30) as r:
                return r.status
        except urllib.error.HTTPError as e:
            if essai == essais or not (e.code == 429 or e.code >= 500):
                # Jamais l'adresse dans le message : seulement le code HTTP.
                raise RuntimeError(f"Discord a refusé le message (HTTP {e.code})") from None
            delai = 5.0
            try:
                delai = float(json.loads(e.read() or b"{}").get("retry_after", delai))
            except (ValueError, AttributeError):
                pass
            attendre(min(max(delai, 1.0), 60.0))
        except urllib.error.URLError as e:
            if essai == essais:
                raise RuntimeError(f"Discord injoignable ({type(e.reason).__name__})") from None
            attendre(5.0)
    return 0


def resume(texte: str) -> None:
    print(texte)
    f = os.environ.get("GITHUB_STEP_SUMMARY")
    if f:
        with open(f, "a", encoding="utf-8") as s:
            s.write(texte + "\n")


def lu(texte: str) -> str:
    """Texte tel que Discord l'affiche : échappements et espaces invisibles retirés."""
    return re.sub(r"\\(.)", r"\1", texte).replace("\u200b", "")


def refus_de(texte: str, racine: pathlib.Path, env=os.environ) -> list[str]:
    """Contrôles avant envoi, sur le texte échappé ET sur le texte lu par un membre."""
    # Sans accents graves : Discord affiche le contenu d'un `…`, que les contrôleurs sautent comme du code.
    refus = sorted(set(controler(texte, racine)) | set(controler(lu(texte).replace("`", " "), racine)))
    if interdit_par_automod(lu(texte), racine, env):
        refus.append("règles AutoMod du serveur")
    return refus


def publier(salon: str, texte: str | None, essai: bool, racine: pathlib.Path, env=os.environ, ouvrir=urllib.request.urlopen,
            refus_bloquant: bool = True) -> int:
    """refus_bloquant=False pour un texte écrit par n'importe qui (titre d'un ticket) : le message
    refusé n'est pas envoyé, sans faire échouer le robot."""
    if not texte:
        resume(f"Discord ({salon}) : rien à annoncer.")
        return 0
    donnees = charge(texte)
    refus = refus_de(donnees["content"], racine, env)
    if refus:
        resume(f"Discord ({salon}) : message refusé par {', '.join(refus)}, rien n'est envoyé.")
        return 3 if refus_bloquant else 0
    if essai:
        resume(f"Discord ({salon}), essai, rien n'est envoyé :\n\n{json.dumps(donnees, ensure_ascii=False, indent=2)}")
        return 0
    url = (env.get(SECRETS[salon]) or "").strip()
    if not url:
        resume(f"Discord ({salon}) : secret {SECRETS[salon]} absent, rien n'est envoyé (SI-63).")
        return 0
    try:
        statut = envoyer(url, donnees, ouvrir)
    except RuntimeError as e:
        resume(f"Discord ({salon}) : {e} ; rien n'est envoyé.")
        return 4
    except ValueError:
        resume(f"Discord ({salon}) : le secret {SECRETS[salon]} n'est pas une adresse de webhook Discord ; rien n'est envoyé.")
        return 4
    except OSError as e:
        # Délai dépassé, connexion coupée : jamais l'adresse, seulement la nature de l'erreur.
        resume(f"Discord ({salon}) : Discord injoignable ({type(e).__name__}) ; rien n'est envoyé.")
        return 4
    resume(f"Discord ({salon}) : message envoyé (HTTP {statut}).")
    return 0


def release_du_commit(toutes, sha: str, etiquette: str | None = None, depuis: str | None = None) -> dict:
    """Release publiée par la compilation du commit SHA : build.yml la crée avec --target "$GITHUB_SHA"
    (target_commitish), sauf quand l'étiquette v* existait déjà (target_commitish ignoré par GitHub) :
    alors par son étiquette. Une release créée avant le début de cette exécution n'est pas reprise."""
    limite = date_de({"date": depuis}) if depuis else None
    for x in toutes if isinstance(toutes, list) else []:
        if not isinstance(x, dict):
            continue
        if not (x.get("target_commitish") == sha or (etiquette and etiquette.startswith("v") and x.get("tag_name") == etiquette)):
            continue
        cree = date_de({"date": x.get("created_at")}) if x.get("created_at") else None
        if limite and cree and cree < limite:
            continue
        return x
    return {}


def publier_lignes(salon: str, texte: str | None, essai: bool, racine: pathlib.Path, env=os.environ,
                   ouvrir=urllib.request.urlopen) -> int:
    """Une ligne par élément (PR fusionnées d'un push) : chaque ligne est contrôlée seule (une ligne
    refusée n'empêche pas les autres), puis les lignes admises partent en messages de LIMITE
    caractères au plus, sans en perdre aucune."""
    if not texte:
        return publier(salon, None, essai, racine, env, ouvrir)
    admises = []
    for l in texte.splitlines():
        refus = refus_de(neutraliser(l), racine, env)
        if refus:
            resume(f"Discord ({salon}) : une ligne refusée par {', '.join(refus)} n'est pas envoyée.")
        else:
            admises.append(l)
    messages, courant = [], ""
    for l in admises:
        l = couper(l)
        if courant and len(courant) + 1 + len(l) > LIMITE:
            messages.append(courant)
            courant = ""
        courant = f"{courant}\n{l}" if courant else l
    if courant:
        messages.append(courant)
    if not messages:
        return publier(salon, None, essai, racine, env, ouvrir)
    return max(publier(salon, m, essai, racine, env, ouvrir) for m in messages)


def lire(f: str | None):
    if not f:
        return None
    try:
        return json.loads(pathlib.Path(f).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("quoi", choices=("release", "pr", "ticket", "regression", "automod"))
    p.add_argument("--evenement")
    p.add_argument("--pulls")
    p.add_argument("--donnees")
    p.add_argument("--maintenant")
    p.add_argument("--depot", default=os.environ.get("GITHUB_REPOSITORY") or DEPOT_DEFAUT)
    p.add_argument("--racine", default=str(ICI.parent.parent))
    p.add_argument("--essai", action="store_true")
    p.add_argument("--noms", help="automod : fichier du mainteneur, hors du dépôt, un nom de tracker privé par ligne")
    p.add_argument("--sha", help="release : chercher dans --releases la release du commit SHA (workflow_run)")
    p.add_argument("--releases")
    p.add_argument("--etiquette", help="release : branche ou étiquette compilée (workflow_run.head_branch)")
    p.add_argument("--depuis", help="release : début de cette exécution (run_started_at) ; une release plus ancienne "
                                    "a déjà été annoncée (relance d'un job)")
    a = p.parse_args(argv)
    racine = pathlib.Path(a.racine)
    if a.quoi == "automod":
        print("Règle 1, « Liens de partage et clés » : expressions régulières (une par ligne)\n")
        print("\n".join(AUTOMOD_MOTIFS))
        for n, paquet in enumerate(paquets(automod_mots(racine, pathlib.Path(a.noms) if a.noms else None)), 2):
            print(f"\nRègle {n}, « Trackers privés » : mots-clés ({len(paquet)}), à coller tels quels\n")
            print(", ".join(paquet))
        return 0
    ev = lire(a.evenement) or {}
    if a.quoi == "release":
        r = ev.get("release") or {}
        if a.sha:
            # Release créée par build.yml (jeton du robot : l'événement « release » n'est pas émis) :
            # on la retrouve par son commit (gh release create --target "$GITHUB_SHA").
            r = release_du_commit(lire(a.releases), a.sha, a.etiquette, a.depuis)
        if r.get("draft"):
            return publier("annonces", None, a.essai, racine)
        return publier("annonces", message_release(r, a.depot) if r else None, a.essai, racine)
    if a.quoi == "pr":
        prs = lire(a.pulls)
        return publier_lignes("robots", message_pr(prs if isinstance(prs, list) else []), a.essai, racine)
    if a.quoi == "ticket":
        return publier("robots", message_ticket(ev.get("issue") or {}), a.essai, racine, refus_bloquant=False)
    maintenant = dt.datetime.fromisoformat(a.maintenant) if a.maintenant else dt.datetime.now(dt.timezone.utc)
    texte = message_regression(pathlib.Path(a.donnees), maintenant) if a.donnees else None
    return publier("robots", texte, a.essai, racine)


if __name__ == "__main__":
    sys.exit(main())
