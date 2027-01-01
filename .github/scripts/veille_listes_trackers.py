#!/usr/bin/env python3
"""Veille des nouvelles listes de trackers (cahier BD-20).

Chaque semaine, cherche sur GitHub les listes de trackers publics que le catalogue ne lit pas
encore (sujet « trackerslist », dépôts récents), lit leurs fichiers texte, et compte pour chaque
liste les trackers que le catalogue ne connaît pas, puis ceux qui répondent vraiment. Une liste qui
contient une adresse de tracker privé (domaine connu ou clé personnelle dans l'adresse) est écartée
d'office, sans recopier ses adresses. Le rapport propose ; l'ajout d'une source reste relu à la main
(core/src/main/kotlin/fr/lillite/partage/core/trackers/TrackerSources.kt).

Usage : veille_listes_trackers.py            rapport Markdown sur la sortie standard
        veille_listes_trackers.py selftest   auto-test sans réseau
"""
import datetime
import json
import os
import random
import re
import socket
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request

RACINE = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
SOURCES = os.path.join(RACINE, "core/src/main/kotlin/fr/lillite/partage/core/trackers/TrackerSources.kt")
PRIVES = os.path.join(RACINE, "core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt")
DEPOT = os.environ.get("GITHUB_REPOSITORY", "Lillite/Partage-P2P-Android")
CATALOGUE = "https://raw.githubusercontent.com/%s/donnees-trackers/catalogue.json" % DEPOT
API = "https://api.github.com"
AGENT = "Partage-P2P-veille/1"

# Bornes : au plus 40 dépôts, 8 fichiers par dépôt, 1 Mio par fichier, 200 sondes en tout.
DEPOTS_MAX = 40
FICHIERS_MAX = 8
OCTETS_MAX = 1 << 20
SONDES_MAX = 200
JOURS_RECENTS = 120
# Mêmes règles que core/.../PrivateTrackers.kt (clé personnelle dans la requête ou le chemin).
PARAMS_CLE = {"passkey", "authkey", "torrent_pass", "pk", "pid", "apikey", "api_token", "secure", "uid", "auth"}
VALEUR_CLE = re.compile(r"[A-Za-z0-9_-]{16,}")
SEGMENT_CLE = re.compile(r"(?=.*\d)[A-Za-z0-9_-]{24,}")
ADRESSE = re.compile(r"(?i)\b(?:udp|https?|wss?)://[^\s\"'<>`,;]+")
# Un nom de fichier de liste : texte, et un mot de liste de trackers dans le nom.
NOM_LISTE = re.compile(r"(?i)(tracker|best|all|udp|http|ws|stable|live|combine).*\.(txt|list)$")
NOMS_COURANTS = ("trackers_best.txt", "trackers_all.txt", "best.txt", "all.txt", "trackers.txt", "tracker.txt")
# Comme le robot du catalogue (TrackerProbe.kt) : identifiant de libtorrent, qui est le moteur de l'appli.
PEER_PREFIXE = b"-LT2100-"


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def fetch(url, timeout=20, token=None, limite=OCTETS_MAX):
    req = urllib.request.Request(url, headers={"User-Agent": AGENT, "Accept": "application/vnd.github+json"})
    if token and url.startswith(API):
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        data = r.read(limite + 1)
    if len(data) > limite:
        raise ValueError("fichier trop gros")
    return data.decode("utf-8", "replace")


# ---------------------------------------------------------------- adresses


def domaines_prives(texte):
    return {l.strip().lower() for l in texte.splitlines() if l.strip() and not l.startswith("#")}


def hote(url):
    m = re.match(r"^[A-Za-z][A-Za-z0-9+.-]*://(?:[^@/?#]*@)?(\[[^\]]+]|[^:/?#\s]+)", url)
    return m.group(1).lower().rstrip(".") if m else None


def cle_personnelle(url):
    p = urllib.parse.urlsplit(url.strip())
    for part in p.query.split("&"):
        k, _, v = part.partition("=")
        if k.lower() in PARAMS_CLE and VALEUR_CLE.fullmatch(v):
            return True
    return any(SEGMENT_CLE.fullmatch(s) for s in p.path.split("/"))


def prive(url, prives):
    h = hote(url)
    if h and any(h == d or h.endswith("." + d) for d in prives):
        return True
    return cle_personnelle(url) or "@" in (urllib.parse.urlsplit(url).netloc or "")


def cle(url):
    """Identité d'un tracker, comme TrackerUrl.key : UDP et WebSocket sans chemin."""
    try:
        p = urllib.parse.urlsplit(url.strip())
        sch = p.scheme.lower()
        h = (p.hostname or "").lower().rstrip(".")
        port = p.port or {"udp": 0, "http": 80, "https": 443, "ws": 80, "wss": 443}.get(sch, 0)
    except ValueError:
        return None
    if not h or sch not in ("udp", "http", "https", "ws", "wss") or not 0 < port < 65536:
        return None
    if ":" in h:
        h = "[%s]" % h
    if sch in ("udp", "ws", "wss"):
        return "%s://%s:%d" % (sch, h, port)
    chemin = re.sub("/{2,}", "/", p.path).rstrip("/") or "/announce"
    return "%s://%s:%d%s" % (sch, h, port, chemin)


def adresses(texte):
    return [a.rstrip(".)]") for a in ADRESSE.findall(texte)]


def depots_connus(texte):
    """Dépôts GitHub déjà lus par le catalogue (TrackerSources.kt), en minuscules « owner/name »."""
    return {m.lower() for m in re.findall(r"(?:github\.com|raw\.githubusercontent\.com)/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)", texte)}


def cles_catalogue(cat):
    out = set()
    for e in cat.get("entries", []):
        k = cle(e.get("url", ""))
        if k:
            out.add(k)
    return out


# ---------------------------------------------------------------- sondes


def sonde_udp(url, timeout=4):
    p = urllib.parse.urlsplit(url)
    tid = random.getrandbits(32)
    for fam, _, _, _, addr in socket.getaddrinfo(p.hostname, p.port, type=socket.SOCK_DGRAM)[:2]:
        s = socket.socket(fam, socket.SOCK_DGRAM)
        s.settimeout(timeout)
        try:
            s.sendto(struct.pack(">QII", 0x41727101980, 0, tid), addr)
            data = s.recv(64)
            if len(data) >= 16 and struct.unpack(">II", data[:8]) == (0, tid):
                return True
        except OSError:
            pass
        finally:
            s.close()
    return False


def sonde_http(url, timeout=8):
    h = bytes(random.getrandbits(8) for _ in range(20))
    pid = PEER_PREFIXE + bytes(random.choice(b"0123456789abcdef") for _ in range(12))
    q = "info_hash=%s&peer_id=%s&port=6881&uploaded=0&downloaded=0&left=1&compact=1&numwant=0" % (
        urllib.parse.quote_from_bytes(h), urllib.parse.quote_from_bytes(pid))
    req = urllib.request.Request(url + ("&" if "?" in url else "?") + q, headers={"User-Agent": "libtorrent/2.1"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            corps = r.read(4096)
    except (OSError, ValueError, urllib.error.URLError):
        return False
    # Une vraie réponse d'annonce est un dictionnaire bencode ; un refus (« failure reason ») ne compte pas.
    return corps.startswith(b"d") and b"failure reason" not in corps and (b"interval" in corps or b"peers" in corps)


def vivant(url):
    sch = urllib.parse.urlsplit(url).scheme.lower()
    try:
        if sch == "udp":
            return sonde_udp(url)
        if sch in ("http", "https"):
            return sonde_http(url)
    except (OSError, ValueError):
        return False
    return None  # WebSocket : le robot du catalogue le testera une fois la liste ajoutée


# ---------------------------------------------------------------- GitHub


def chercher_depots(token, aujourdhui):
    depuis = (aujourdhui - datetime.timedelta(days=JOURS_RECENTS)).isoformat()
    requetes = ["topic:trackerslist", "topic:trackers-list", "topic:tracker-list",
                "trackerslist in:name pushed:>" + depuis, "\"trackers list\" in:name,description pushed:>" + depuis,
                "bittorrent trackers in:name,description pushed:>" + depuis]
    vus, out = set(), []
    for q in requetes:
        url = "%s/search/repositories?q=%s&sort=updated&per_page=30" % (API, urllib.parse.quote(q))
        try:
            items = json.loads(fetch(url, token=token)).get("items", [])
        except (OSError, ValueError):
            continue
        for it in items:
            nom = it.get("full_name", "")
            if nom.lower() in vus or it.get("fork") or it.get("archived"):
                continue
            vus.add(nom.lower())
            out.append({"nom": nom, "branche": it.get("default_branch", "master"), "maj": (it.get("pushed_at") or "")[:10]})
    return out[:DEPOTS_MAX]


def fichiers_liste(depot, token):
    url = "%s/repos/%s/contents?ref=%s" % (API, depot["nom"], urllib.parse.quote(depot["branche"]))
    try:
        items = json.loads(fetch(url, token=token))
    except (OSError, ValueError):
        items = None
    if not isinstance(items, list):
        # Sans la liste des fichiers (API refusée ou limitée), essayer les noms que les listes emploient.
        base = "https://raw.githubusercontent.com/%s/%s/" % (depot["nom"], depot["branche"])
        return [base + n for n in NOMS_COURANTS]
    out = [it["download_url"] for it in items
           if it.get("type") == "file" and NOM_LISTE.search(it.get("name", "")) and it.get("download_url")
           and 0 < it.get("size", 0) <= OCTETS_MAX]
    return out[:FICHIERS_MAX]


# ---------------------------------------------------------------- analyse


def analyser(depots, lire, connus_cat, prives, sonder, sondes_max=SONDES_MAX):
    """Une ligne par dépôt : adresses, nouvelles, nouvelles vivantes ; écartés à part (jamais recopiés)."""
    lignes, ecartes, budget, deja = [], 0, [sondes_max], {}
    for d in depots:
        toutes = set()
        refuse = False
        for f in d["fichiers"]:
            try:
                texte = lire(f)
            except (OSError, ValueError):
                continue
            for a in adresses(texte):
                if prive(a, prives):
                    refuse = True
                    break
                k = cle(a)
                if k:
                    toutes.add(k)
            if refuse:
                break
        if refuse:
            ecartes += 1
            continue
        if not toutes:
            continue
        nouvelles = sorted(toutes - connus_cat)
        vivantes, non_testees = 0, 0
        for k in nouvelles:
            if k not in deja:
                if budget[0] <= 0:
                    deja[k] = None
                else:
                    budget[0] -= 1
                    deja[k] = sonder(k)
            if deja[k] is None:
                non_testees += 1
            elif deja[k]:
                vivantes += 1
        lignes.append({"nom": d["nom"], "maj": d.get("maj", ""), "fichiers": len(d["fichiers"]), "adresses": len(toutes),
                       "nouvelles": len(nouvelles), "vivantes": vivantes, "non_testees": non_testees})
    lignes.sort(key=lambda l: (-l["vivantes"], -l["nouvelles"], l["nom"].lower()))
    return lignes, ecartes


def rapport(lignes, ecartes, deja_lus, trouves, catalogue_ok):
    utiles = [l for l in lignes if l["vivantes"] > 0]
    out = ["# Veille des listes de trackers (BD-20)", ""]
    if not catalogue_ok:
        out += ["Catalogue non lu : rien n'est comparé cette semaine.", ""]
    out.append("%d dépôts trouvés, %d déjà lus par le catalogue, %d écartés car ils contiennent des trackers privés "
               "(domaine connu ou clé personnelle ; leurs adresses ne sont pas recopiées)." % (trouves, deja_lus, ecartes))
    out.append("")
    if utiles:
        out.append("**%d listes apportent des trackers vivants que le catalogue n'a pas :**" % len(utiles))
    else:
        out.append("Aucune liste nouvelle n'apporte de tracker vivant inconnu du catalogue.")
    if lignes:
        out += ["", "| Dépôt | Mis à jour | Fichiers | Trackers | Inconnus du catalogue | Dont vivants | Non testés (WebSocket) |",
                "| --- | --- | --- | --- | --- | --- | --- |"]
        for l in lignes:
            out.append("| [%s](https://github.com/%s) | %s | %d | %d | %d | %d | %d |" % (
                l["nom"], l["nom"], l["maj"], l["fichiers"], l["adresses"], l["nouvelles"], l["vivantes"], l["non_testees"]))
    out += ["", "_Ajouter une liste utile : une ligne Source dans TrackerSources.kt, relue ; le catalogue la teste ensuite chaque jour._"]
    return "\n".join(out), bool(utiles)


def main():
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    prives = domaines_prives(read(PRIVES))
    connus = depots_connus(read(SOURCES)) | {DEPOT.lower()}
    try:
        connus_cat = cles_catalogue(json.loads(fetch(CATALOGUE, limite=64 << 20)))
        catalogue_ok = True
    except (OSError, ValueError):
        connus_cat, catalogue_ok = set(), False
    trouves = chercher_depots(token, datetime.date.today())
    nouveaux = [d for d in trouves if d["nom"].lower() not in connus]
    for d in nouveaux:
        d["fichiers"] = fichiers_liste(d, token)
    lignes, ecartes = analyser(nouveaux, lambda u: fetch(u), connus_cat, prives, vivant if catalogue_ok else (lambda k: None))
    texte, utile = rapport(lignes, ecartes, len(trouves) - len(nouveaux), len(trouves), catalogue_ok)
    print(texte)
    sortie = os.environ.get("GITHUB_OUTPUT")
    if sortie:
        with open(sortie, "a", encoding="utf-8") as f:
            f.write("utile=%s\n" % ("oui" if utile else "non"))


def selftest():
    prives = {"prive.example"}
    assert prive("https://tracker.prive.example/announce", prives)
    assert prive("http://t.example/announce?passkey=abcdef0123456789abcd", prives)
    assert prive("http://t.example/a1b2c3d4e5f6a7b8c9d0e1f2a3b4/announce", prives)
    assert not prive("udp://open.example:6969/announce", prives)
    assert cle("udp://Open.Example:6969/announce") == "udp://open.example:6969"
    assert cle("http://t.example/announce/") == "http://t.example:80/announce"
    assert cle("wss://w.example/announce") == "wss://w.example:443"
    assert cle("ftp://x.example/") is None
    assert depots_connus('x "https://raw.githubusercontent.com/Ngosang/trackerslist/master/a.txt" y') == {"ngosang/trackerslist"}
    textes = {"a": "udp://a.example:1/announce\nudp://connu.example:2/announce\nwss://w.example/announce\n",
              "b": "udp://b.example:1/announce\nhttps://t.prive.example/announce\n"}
    depots = [{"nom": "x/a", "fichiers": ["a"]}, {"nom": "x/b", "fichiers": ["b"]}]
    lignes, ecartes = analyser(depots, textes.__getitem__, {"udp://connu.example:2"}, prives,
                               lambda k: None if k.startswith("wss") else k.startswith("udp://a"))
    assert ecartes == 1 and len(lignes) == 1, (lignes, ecartes)
    l = lignes[0]
    assert (l["adresses"], l["nouvelles"], l["vivantes"], l["non_testees"]) == (3, 2, 1, 1), l
    texte, utile = rapport(lignes, ecartes, 3, 5, True)
    assert utile and "prive.example" not in texte and "x/b" not in texte
    print("auto-test : OK")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "selftest":
        selftest()
    else:
        main()
