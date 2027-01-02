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
import html
import http.client
import ipaddress
import threading
import time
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
# Sondes en parallèle, avec une échéance globale : au-delà, les trackers restants sont « non testés ».
FILS = 16
ECHEANCE_S = 12 * 60
LONGUEUR_MAX = 300
ERREURS = (OSError, ValueError, http.client.HTTPException)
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
        req.add_unredirected_header("Authorization", "Bearer " + token)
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
    for part in re.split("[&;]", p.query):
        k, _, v = part.partition("=")
        if k.lower() in PARAMS_CLE and VALEUR_CLE.fullmatch(v):
            return True
    return any(SEGMENT_CLE.fullmatch(s) for s in p.path.split("/"))


def prive(url, prives):
    """Tracker privé, ou adresse illisible (traitée comme privée : la liste est écartée, par prudence).
    Plus strict que PrivateTrackers.kt : une adresse avec « user@ » écarte aussi la liste."""
    try:
        return _prive(url, prives)
    except ValueError:
        return True


def _prive(url, prives):
    h = hote(url)
    if h and any(h == d or h.endswith("." + d) for d in prives):
        return True
    return cle_personnelle(url) or "@" in (urllib.parse.urlsplit(url).netloc or "")


def cle(url):
    """Identité d'un tracker, comme TrackerUrl.key : UDP et WebSocket sans chemin ; IPv6 compressée,
    noms internationaux en punycode. None pour ce que TrackerUrl.parse refuse (requête, hôte sans
    point, adresse trop longue) et pour I2P et Yggdrasil, que cette veille ne compare pas."""
    url = url.strip()
    if len(url) > LONGUEUR_MAX:
        return None
    try:
        p = urllib.parse.urlsplit(url)
        sch = p.scheme.lower()
        h = (p.hostname or "").lower().rstrip(".")
        port = p.port or {"udp": 0, "http": 80, "https": 443, "ws": 80, "wss": 443}.get(sch, 0)
    except ValueError:
        return None
    if not h or p.query or sch not in ("udp", "http", "https", "ws", "wss") or not 0 < port < 65536:
        return None
    try:
        ip = ipaddress.ip_address(h)
    except ValueError:
        ip = None
    if ip is not None:
        if ip.version == 6 and ip in ipaddress.ip_network("200::/7"):
            return None
        h = "[%s]" % ip.compressed if ip.version == 6 else ip.compressed
    else:
        if "." not in h or h.endswith((".i2p", ".ygg")):
            return None
        try:
            h = h.encode("idna").decode("ascii")
        except UnicodeError:
            return None
    if sch in ("udp", "ws", "wss"):
        return "%s://%s:%d" % (sch, h, port)
    chemin = re.sub("/{2,}", "/", p.path).rstrip("/") or "/announce"
    return "%s://%s:%d%s" % (sch, h, port, chemin)


def adresses(texte):
    return [a.rstrip(".)]") for a in ADRESSE.findall(texte)]


def lignes_a_verifier(texte):
    """Chaque ligne qui porte une adresse, entière : une clé écrite après un « ; » est vue aussi."""
    return [l.strip() for l in texte.splitlines() if "://" in l]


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


def adresses_publiques(hote_, port, kind):
    """Adresses du tracker, ou [] si l'une d'elles n'est pas publique (boucle locale, réseau privé,
    service de métadonnées) : comme LOCAL_ADDRESS du catalogue, rien n'est envoyé."""
    infos = socket.getaddrinfo(hote_, port, type=kind)[:2]
    for info in infos:
        if not ipaddress.ip_address(info[4][0].split("%")[0]).is_global:
            return []
    return infos


def sonde_udp(url, timeout=4):
    p = urllib.parse.urlsplit(url)
    tid = random.getrandbits(32)
    for fam, _, _, _, addr in adresses_publiques(p.hostname, p.port, socket.SOCK_DGRAM):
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


class _SansRedirection(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OUVREUR = urllib.request.build_opener(_SansRedirection)


def _annonce(url, q, timeout):
    req = urllib.request.Request(url + ("&" if "?" in url else "?") + q, headers={"User-Agent": "libtorrent/2.1"})
    with OUVREUR.open(req, timeout=timeout) as r:
        return r.read(4096)


def sonde_http(url, timeout=8):
    p = urllib.parse.urlsplit(url)
    if not adresses_publiques(p.hostname, p.port or (443 if p.scheme == "https" else 80), socket.SOCK_STREAM):
        return False
    h = bytes(random.getrandbits(8) for _ in range(20))
    pid = PEER_PREFIXE + bytes(random.choice(b"0123456789abcdef") for _ in range(12))
    q = "info_hash=%s&peer_id=%s&port=6881&uploaded=0&downloaded=0&left=1&compact=1&numwant=0" % (
        urllib.parse.quote_from_bytes(h), urllib.parse.quote_from_bytes(pid))
    try:
        corps = _annonce(url, q + "&event=started", timeout)
    except ERREURS:
        return False
    # Comme le robot du catalogue : on se retire aussitôt, pour ne pas rester inscrit comme pair.
    try:
        _annonce(url, q + "&event=stopped", timeout)
    except ERREURS:
        pass
    # Une vraie réponse d'annonce est un dictionnaire bencode ; un refus (« failure reason ») ne compte pas.
    return corps.startswith(b"d") and b"failure reason" not in corps and (b"interval" in corps or b"peers" in corps)


def vivant(url):
    sch = urllib.parse.urlsplit(url).scheme.lower()
    try:
        if sch == "udp":
            return sonde_udp(url)
        if sch in ("http", "https"):
            return sonde_http(url)
    except ERREURS:
        return False
    return None  # WebSocket : le robot du catalogue le testera une fois la liste ajoutée


def sonder_en_parallele(cles, sonder, fils=FILS, echeance_s=ECHEANCE_S):
    """{clé: True/False/None} ; une sonde pas finie à l'échéance compte « non testée » (None)."""
    res, verrou, file = {}, threading.Lock(), list(cles)

    def travail():
        while True:
            with verrou:
                if not file:
                    return
                k = file.pop()
            try:
                v = sonder(k)
            except Exception:  # noqa: BLE001 - une sonde qui casse ne casse pas le rapport
                v = False
            with verrou:
                res[k] = v

    fin = time.monotonic() + echeance_s
    tous = [threading.Thread(target=travail, daemon=True) for _ in range(min(fils, len(file)) or 0)]
    for t in tous:
        t.start()
    for t in tous:
        t.join(max(0.0, fin - time.monotonic()))
    with verrou:
        file.clear()
        return {k: res.get(k) for k in cles}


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
        except ERREURS:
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
    except ERREURS:
        items = None
    if not isinstance(items, list):
        # Sans la liste des fichiers (API refusée ou limitée), essayer les noms que les listes emploient.
        base = "https://raw.githubusercontent.com/%s/%s/" % (depot["nom"], depot["branche"])
        depot["devines"] = True
        return [base + n for n in NOMS_COURANTS]
    listes = [it for it in items if it.get("type") == "file" and NOM_LISTE.search(it.get("name", "")) and it.get("download_url")]
    out = [it["download_url"] for it in listes if 0 < it.get("size", 0) <= OCTETS_MAX][:FICHIERS_MAX]
    # Un fichier de liste laissé de côté (trop gros, au-delà de la borne) : le dépôt n'est pas vérifié en entier.
    if len(out) < len(listes):
        depot["partiel"] = True
    return out


# ---------------------------------------------------------------- analyse


def analyser(depots, lire, connus_cat, prives, sonder, sondes_max=SONDES_MAX):
    """Une ligne par dépôt : adresses, nouvelles, nouvelles vivantes ; écartés à part (jamais recopiés)."""
    """Une ligne par dépôt : adresses, nouvelles, nouvelles vivantes. Un dépôt à tracker privé est
    écarté, et un dépôt qui n'a pas pu être lu en entier n'est pas nommé : seuls leurs nombres sortent."""
    lus, ecartes, partiels = [], 0, 0
    for d in depots:
        toutes, refuse, lu, partiel = set(), False, 0, bool(d.get("partiel"))
        for f in d["fichiers"]:
            try:
                texte = html.unescape(lire(f))
            except urllib.error.HTTPError as e:
                if not (d.get("devines") and e.code == 404):
                    partiel = True
                continue
            except ERREURS:
                partiel = True
                continue
            lu += 1
            if any(prive(x, prives) for x in adresses(texte) + lignes_a_verifier(texte)):
                refuse = True
                break
            toutes.update(k for k in map(cle, adresses(texte)) if k)
        if refuse:
            ecartes += 1
        elif toutes and partiel:
            partiels += 1
        elif toutes:
            lus.append((d, lu, toutes, sorted(toutes - connus_cat)))
    # Chaque tracker n'est sondé qu'une fois pour tous les dépôts, dans la limite du budget.
    a_sonder = sorted({k for *_, n in lus for k in n})[:sondes_max]
    etat = sonder_en_parallele(a_sonder, sonder) if a_sonder else {}
    lignes = []
    for d, lu, toutes, nouvelles in lus:
        v = [etat.get(k) for k in nouvelles]
        lignes.append({"nom": d["nom"], "maj": d.get("maj", ""), "fichiers": lu, "adresses": len(toutes),
                       "nouvelles": len(nouvelles), "vivantes": sum(1 for x in v if x), "non_testees": sum(1 for x in v if x is None)})
    lignes.sort(key=lambda l: (-l["vivantes"], -l["nouvelles"], l["nom"].lower()))
    return lignes, ecartes, partiels


def rapport(lignes, ecartes, deja_lus, trouves, catalogue_ok, partiels=0):
    utiles = [l for l in lignes if l["vivantes"] > 0]
    out = ["# Veille des listes de trackers (BD-20)", ""]
    if not catalogue_ok:
        out += ["Catalogue non lu : rien n'est comparé cette semaine.", ""]
    out.append("%d dépôts trouvés, %d déjà lus par le catalogue, %d écartés car ils contiennent des trackers privés "
               "(domaine connu ou clé personnelle ; leurs adresses ne sont pas recopiées)." % (trouves, deja_lus, ecartes))
    if partiels:
        out.append("%d dépôts n'ont pas pu être lus en entier : ils ne sont pas nommés, faute d'avoir vérifié "
                   "qu'ils ne contiennent aucun tracker privé." % partiels)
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
    except ERREURS:
        connus_cat, catalogue_ok = set(), False
    trouves = chercher_depots(token, datetime.date.today())
    nouveaux = [d for d in trouves if d["nom"].lower() not in connus]
    for d in nouveaux:
        d["fichiers"] = fichiers_liste(d, token)
    lignes, ecartes, partiels = analyser(nouveaux, lambda u: fetch(u), connus_cat, prives, vivant if catalogue_ok else (lambda k: None))
    texte, utile = rapport(lignes, ecartes, len(trouves) - len(nouveaux), len(trouves), catalogue_ok, partiels)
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
    lignes, ecartes, partiels = analyser(depots, textes.__getitem__, {"udp://connu.example:2"}, prives,
                                         lambda k: None if k.startswith("wss") else k.startswith("udp://a"))
    assert ecartes == 1 and partiels == 0 and len(lignes) == 1, (lignes, ecartes)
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
