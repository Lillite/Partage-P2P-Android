#!/usr/bin/env python3
"""Veille hebdomadaire des réseaux (cahier RS-39), en lecture seule et au rythme d'un client.

Écrit un rapport Markdown sur la sortie standard :
- DHT BitTorrent : taille estimée du réseau (recherches find_node vers des cibles au hasard,
  estimation par la distance des nœuds les plus proches) et part des nœuds IPv6 annoncés
  (BEP 32 : « want n4 n6 », lisible même depuis une machine sans IPv6) ;
- trackers WebTorrent (wss://) de l'appli (Trackers.builtInWebTorrent) : poignée de main
  WebSocket réussie ou non, et ceux de la liste communautaire qui manquent à l'appli ;
- Tribler : dernière version publiée et sa date ;
- BEP : les numéros publiés sur bittorrent.org que l'appli ne connaît pas encore
  (.github/veille/beps-connus.txt) ;
- MagnetDB (RS-106), le premier lundi du mois : les fichiers publiés du jeu de données (nom,
  taille, date), comparés à .github/veille/magnetdb-connu.txt ; une version nouvelle est à lire
  pour savoir si elle donne enfin les empreintes, sans quoi aucun lecteur n'est écrit.

Code de sortie 0 dans tous les cas où le rapport a pu être écrit : un tracker muet ou un BEP
nouveau sont des informations pour le ticket, pas un échec du robot. `selftest` vérifie tout le
décodage et les calculs sans réseau.
"""
import base64
import calendar
import contextlib
import ipaddress
import json
import os
import random
import re
import socket
import ssl
import sys
import time
import urllib.request

RACINE = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TRACKERS = os.path.join(RACINE, "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/Trackers.kt")
SETTINGS = os.path.join(RACINE, "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettings.kt")
STUN_REPLI = os.path.join(RACINE, "core/src/main/kotlin/fr/lillite/partage/core/net/StunFallback.kt")
BEPS_CONNUS = os.path.join(RACINE, ".github/veille/beps-connus.txt")
WS_LISTE = "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_all_ws.txt"
BEP_INDEX = "https://www.bittorrent.org/beps/bep_0000.html"
TRIBLER = "https://api.github.com/repos/Tribler/tribler/releases/latest"
MAGNETDB = ("https://api.osf.io/v2/nodes/9eh47/files/osfstorage/?page%5Bsize%5D=100",
            "https://api.osf.io/v2/registrations/9eh47/files/osfstorage/?page%5Bsize%5D=100")
# Pages et dossiers suivis au plus, pour ne jamais tourner sans fin sur une réponse étrange.
MAGNETDB_PAGES = 20
MAGNETDB_CONNU = os.path.join(RACINE, ".github/veille/magnetdb-connu.txt")
AGENT = "Partage-P2P-veille/1"

# Rythme d'un client : une requête DHT toutes les 50 ms au plus.
ECART_DHT = 0.05
# Au plus 1 600 requêtes (80 s d'envois) : le premier rapport (24 déc. 2026) donnait 918 000
# nœuds, trop bas. Les recherches s'arrêtaient trop tôt (400 requêtes au plus, arrêt dès qu'un
# tour ne changeait pas les plus proches) : elles vont maintenant jusqu'à 24 tours et s'arrêtent
# après deux tours sans changement.
REQUETES_DHT_MAX = 1600
TOURS_DHT = 24
CIBLES = 8
K = 8


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


# ---------------------------------------------------------------- bencode (lecture et écriture)

PROFONDEUR_MAX = 32


def bdecode(data, i=0, depth=0):
    """Décode une valeur bencode ; toute donnée mal formée lève ValueError (jamais de boucle)."""
    if depth > PROFONDEUR_MAX or i >= len(data):
        raise ValueError("bencode trop profond ou tronqué")
    c = data[i:i + 1]
    if c == b"i":
        j = data.index(b"e", i)
        return int(data[i + 1:j]), j + 1
    if c in (b"l", b"d"):
        out_l, out_d, i = [], {}, i + 1
        while data[i:i + 1] != b"e":
            if i >= len(data):
                raise ValueError("bencode tronqué")
            k, i = bdecode(data, i, depth + 1)
            if c == b"l":
                out_l.append(k)
                continue
            if not isinstance(k, bytes):
                raise ValueError("clé non textuelle")
            out_d[k], i = bdecode(data, i, depth + 1)
        return (out_l if c == b"l" else out_d), i + 1
    j = data.index(b":", i)
    digits = data[i:j]
    if not digits.isdigit():
        raise ValueError("longueur illisible")
    n = int(digits)
    if j + 1 + n > len(data):
        raise ValueError("chaîne tronquée")
    return data[j + 1:j + 1 + n], j + 1 + n


def reply_nodes(data, tids):
    """D'une réponse find_node : (id du nœud qui répond, nœuds IPv4 publics, nœuds IPv6 ou None).

    None si la réponse est mal formée ou ne répond à aucune de nos requêtes ([tids]).
    """
    try:
        msg, _ = bdecode(data)
    except (ValueError, IndexError, TypeError, RecursionError):
        return None
    if not isinstance(msg, dict) or msg.get(b"t") not in tids or msg.get(b"y") != b"r":
        return None
    r = msg.get(b"r")
    if not isinstance(r, dict) or not isinstance(r.get(b"id"), bytes) or len(r[b"id"]) != 20:
        return None
    n4 = r.get(b"nodes", b"")
    n6 = r.get(b"nodes6")
    if not isinstance(n4, bytes) or (n6 is not None and not isinstance(n6, bytes)):
        return None
    public = [n for n in nodes4(n4) if ipaddress.ip_address(n[1]).is_global]
    return r[b"id"], public, (count6(n6) if n6 is not None else None)


def bencode(v):
    if isinstance(v, int):
        return b"i%de" % v
    if isinstance(v, bytes):
        return b"%d:%s" % (len(v), v)
    if isinstance(v, str):
        return bencode(v.encode())
    if isinstance(v, list):
        return b"l" + b"".join(bencode(x) for x in v) + b"e"
    if isinstance(v, dict):
        return b"d" + b"".join(bencode(k) + bencode(v[k]) for k in sorted(v)) + b"e"
    raise TypeError(type(v))


def find_node(my_id, target, tid):
    return bencode({b"t": tid, b"y": b"q", b"q": b"find_node", b"a": {b"id": my_id, b"target": target, b"want": [b"n4", b"n6"]}})


def nodes4(blob):
    """Nœuds compacts IPv4 (26 octets : id, IP, port)."""
    out = []
    for o in range(0, len(blob) - len(blob) % 26, 26):
        nid, ip, port = blob[o:o + 20], socket.inet_ntoa(blob[o + 20:o + 24]), int.from_bytes(blob[o + 24:o + 26], "big")
        if port:
            out.append((nid, ip, port))
    return out


def count6(blob):
    """Nombre de nœuds compacts IPv6 (38 octets)."""
    return len(blob) // 38


# ---------------------------------------------------------------- DHT : taille et part IPv6

def distance(a, b):
    return int.from_bytes(bytes(x ^ y for x, y in zip(a, b, strict=True)), "big")


def estimate_size(closest_distances):
    """Taille estimée d'après les distances (triées) des nœuds les plus proches d'une cible.

    Le i-ème nœud le plus proche est, en moyenne, à i / (N + 1) de l'espace 2^160 : N ≈ i·2^160/d_i.
    La médiane des estimations résiste aux nœuds absents de la recherche.
    """
    space = 2 ** 160
    est = [(i + 1) * space / d for i, d in enumerate(sorted(closest_distances)) if d > 0]
    if not est:
        return None
    est.sort()
    return est[len(est) // 2]


def routers():
    text = read(SETTINGS)
    m = re.search(r"val DHT_ROUTERS = listOf\((.*?)\n\s*\)", text, re.S)
    return [(h, int(p)) for h, p in re.findall(r'"([A-Za-z0-9.-]+):(\d{1,5})"', m.group(1))] if m else []


def dht_survey():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(0.4)
    my_id = os.urandom(20)
    sent = 0
    tids = set()
    seen4 = {}
    answered = {}
    with6 = []

    def ask(addr, target):
        nonlocal sent
        if sent >= REQUETES_DHT_MAX:
            return
        sent += 1
        tid = os.urandom(2)
        tids.add(tid)
        with contextlib.suppress(OSError):
            s.sendto(find_node(my_id, target, tid), addr)
        time.sleep(ECART_DHT)

    def drain(until):
        while time.time() < until:
            try:
                data, addr = s.recvfrom(4096)
            except (TimeoutError, OSError):
                return
            got = reply_nodes(data, tids)
            if got is None:
                continue
            nid, n4, n6 = got
            # l'estimation ne croit que les nœuds qui ont répondu eux-mêmes, pas les listes reçues
            answered[nid] = addr
            if n6 is not None:
                with6.append((len(n4), n6))
            for nid4, ip, port in n4:
                seen4.setdefault(nid4, (ip, port))

    start = []
    for host, port in routers():
        with contextlib.suppress(OSError):
            start.append((socket.gethostbyname(host), port))
    estimates = []
    for _ in range(CIBLES):
        if sent >= REQUETES_DHT_MAX:
            break
        target = os.urandom(20)
        asked = set()
        for addr in start:
            ask(addr, target)
        drain(time.time() + 1.5)
        # recherche de client : les plus proches pas encore interrogés, jusqu'à ce que les K plus
        # proches ne changent plus (ou que le budget de requêtes soit épuisé)
        best = None
        same = 0
        for _round in range(TOURS_DHT):
            near = sorted(seen4.items(), key=lambda kv: distance(kv[0], target))[:K]
            fresh = [(nid, addr) for nid, addr in near if nid not in asked]
            if not fresh or sent >= REQUETES_DHT_MAX:
                break
            for nid, addr in fresh:
                asked.add(nid)
                ask(addr, target)
            drain(time.time() + 1.5)
            now = sorted(answered, key=lambda nid: distance(nid, target))[:K]
            same = same + 1 if now == best else 0
            if same >= 2:
                break
            best = now
        e = estimate_size([distance(n, target) for n in sorted(answered, key=lambda nid: distance(nid, target))[:K]])
        if e:
            estimates.append(e)
    s.close()
    estimates.sort()
    size = estimates[len(estimates) // 2] if estimates else None
    # part IPv6 : seulement dans les réponses qui disent leurs nœuds IPv6 (BEP 32)
    v4 = sum(a for a, _ in with6)
    v6 = sum(b for _, b in with6)
    share6 = v6 / (v4 + v6) if v4 + v6 else None
    return {"requetes": sent, "noeuds": len(answered), "taille": size, "part6": share6, "bep32": len(with6)}


# ---------------------------------------------------------------- trackers WebTorrent

def wss_list(text):
    m = re.search(r"val builtInWebTorrent = listOf\((.*?)\)", text, re.S)
    return re.findall(r'"(wss://[^"]+)"', m.group(1)) if m else []


def tracker_host(url):
    """Le serveur d'une adresse wss:// (hôte et port, 443 par défaut), sans le chemin.

    La liste communautaire écrit « wss://hôte:443 » sans chemin, l'appli « wss://hôte/announce » :
    c'est le même tracker.
    """
    m = re.match(r"^wss://(\[[^\]]+\]|[^/:?#\[]+)(?::(\d+))?", url.strip().lower())
    return (m.group(1), int(m.group(2) or 443)) if m else None


def upgrade_request(host, path, key):
    return ("GET %s HTTP/1.1\r\nHost: %s\r\nUser-Agent: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n" % (path, host, AGENT, key)).encode()


def upgraded(answer):
    first = answer.split(b"\r\n", 1)[0]
    return re.match(rb"HTTP/1\.[01] 101\b", first) is not None


def wss_check(url, timeout=8.0):
    m = re.match(r"wss://([^/:]+)(?::(\d+))?(/.*)?$", url)
    if not m:
        return "adresse illisible"
    host, port, path = m.group(1), int(m.group(2) or 443), m.group(3) or "/"
    key = base64.b64encode(os.urandom(16)).decode()
    try:
        ctx = ssl.create_default_context()
        with socket.create_connection((host, port), timeout=timeout) as raw, ctx.wrap_socket(raw, server_hostname=host) as s:
            s.settimeout(timeout)
            s.sendall(upgrade_request(host if port == 443 else "%s:%d" % (host, port), path, key))
            answer = s.recv(1024)
        return "répond" if upgraded(answer) else "refuse : " + answer.split(b"\r\n", 1)[0].decode("latin-1")[:60]
    except (OSError, ssl.SSLError) as e:
        return "injoignable : " + type(e).__name__


# ---------------------------------------------------------------- STUN (BD-7)

def stun_list(settings_text, fallback_text):
    """Le serveur STUN par défaut de l'appli puis ses serveurs de repli, comme écrits dans le code."""
    out = []
    m = re.search(r'val webtorrentStunServer: String = "([^"]+)"', settings_text)
    if m:
        out.append(m.group(1))
    m = re.search(r"val DEFAULT = listOf\((.*?)\)", fallback_text, re.S)
    if m:
        out += re.findall(r'"([^"]+)"', m.group(1))
    return out


def stun_answer(data, tid):
    """Une réponse de liaison STUN réussie (RFC 5389) à notre transaction."""
    return len(data) >= 20 and data[:2] == b"\x01\x01" and data[4:8] == b"\x21\x12\xa4\x42" and data[8:20] == tid


def stun_check(server, timeout=3.0):
    host, _, port = server.rpartition(":")
    if not host or not port.isdigit():
        return "adresse illisible"
    try:
        addr = socket.getaddrinfo(host, int(port), socket.AF_INET, socket.SOCK_DGRAM)[0][4]
    except OSError as e:
        return "introuvable : " + type(e).__name__
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.settimeout(timeout)
        for _ in range(2):
            tid = os.urandom(12)
            with contextlib.suppress(OSError):
                s.sendto(b"\x00\x01\x00\x00\x21\x12\xa4\x42" + tid, addr)
                data, frm = s.recvfrom(548)
                if frm == addr and stun_answer(data, tid):
                    return "répond"
    return "muet"


# ---------------------------------------------------------------- Tribler, BEP

def fetch(url, timeout=20):
    headers = {"User-Agent": AGENT}
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token and url.startswith("https://api.github.com/"):
        headers["Authorization"] = "Bearer " + token
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=timeout) as r:
        return r.read().decode("utf-8", "replace")


def beps(html):
    return sorted({int(n) for n in re.findall(r"bep_(\d{4})\.html", html)} - {0})


def known_beps():
    try:
        return {int(x) for x in re.findall(r"^\s*(\d+)", read(BEPS_CONNUS), re.M)}
    except OSError:
        return set()


def tribler(text):
    j = json.loads(text)
    return j.get("tag_name", "?"), (j.get("published_at") or "?")[:10]


# ---------------------------------------------------------------- MagnetDB (RS-106)

def clean(text):
    return " ".join(str(text).split())


def magnetdb_page(text, prefix=""):
    """Une page de l'API OSF : ses fichiers (chemin, taille, date), ses dossiers (chemin, adresse) et la page suivante."""
    j = json.loads(text)
    files, folders = [], []
    for d in j.get("data") or []:
        a = (d or {}).get("attributes") or {}
        name = a.get("name")
        if not isinstance(name, str) or not name.strip():
            continue
        path = prefix + clean(name)
        if a.get("kind") == "folder":
            href = (((d.get("relationships") or {}).get("files") or {}).get("links") or {}).get("related") or {}
            href = href.get("href") if isinstance(href, dict) else href
            folders.append((path + "/", href if isinstance(href, str) and href.startswith("https://api.osf.io/") else None))
            continue
        size = a.get("size")
        files.append((path, str(size) if isinstance(size, int) and not isinstance(size, bool) else "-", clean(a.get("date_modified") or "-")[:10]))
    nxt = (j.get("links") or {}).get("next")
    return files, folders, nxt if isinstance(nxt, str) and nxt.startswith("https://api.osf.io/") else None


def magnetdb_files(text, fetcher=None):
    """Tous les fichiers, pages suivantes et dossiers compris (au plus MAGNETDB_PAGES lectures), triés."""
    out, todo, reads = [], [("", None, text)], 0
    while todo and reads < MAGNETDB_PAGES:
        prefix, url, body = todo.pop(0)
        if body is None:
            if fetcher is None:
                out.append((prefix, "-", "dossier non lu"))
                continue
            body = fetcher(url)
        reads += 1
        files, folders, nxt = magnetdb_page(body, prefix)
        out += files
        if nxt:
            todo.append((prefix, nxt, None))
        for path, href in folders:
            if href:
                todo.append((path, href, None))
            else:
                out.append((path, "-", "dossier non lu"))
    for prefix, _, _ in todo:
        out.append((prefix or "(page suivante)", "-", "non lu, plafond atteint"))
    return sorted(set(out))


def known_magnetdb():
    try:
        return sorted(tuple(c.strip() for c in ln.rstrip("\r\n").split("\t")[:3]) for ln in read(MAGNETDB_CONNU).splitlines()
                      if ln.strip() and not ln.startswith("#") and ln.count("\t") >= 2)
    except OSError:
        return []


def magnetdb_changes(now, known):
    """Ce qui a changé : (ajoutés ou modifiés, disparus)."""
    return [f for f in now if f not in known], [f for f in known if f not in now]


def magnetdb_report(fetcher=None):
    fetcher = fetcher or fetch
    last = None
    for url in MAGNETDB:
        try:
            files = magnetdb_files(fetcher(url), fetcher)
            break
        except Exception as e:  # noqa: BLE001 : l'autre adresse de l'API est essayée
            last = e
    else:
        raise last
    new, gone = magnetdb_changes(files, known_magnetdb())
    out = ["- %d fichiers publiés" % len(files)]
    if not new and not gone:
        out.append("- Rien de changé depuis la dernière revue.")
        return out
    for f in new:
        out.append("- Nouveau ou modifié : %s, %s octets, %s" % (md(f[0]), md(f[1]), md(f[2])))
    for f in gone:
        out.append("- Disparu : %s" % md(f[0]))
    out.append("  Lire le README de cette version : si elle donne les empreintes (info hash), écrire le lecteur RS-106 ; puis recopier la liste dans .github/veille/magnetdb-connu.txt.")
    return out


def first_monday(t=None):
    """Le premier lundi du mois (le robot ne tourne de lui-même que le lundi ; à la main, VEILLE_MAGNETDB=1)."""
    g = time.gmtime(t)
    return g.tm_wday == 0 and g.tm_mday <= 7


# ---------------------------------------------------------------- rapport

def md(text):
    """Texte venu d'ailleurs, sans effet dans le ticket : en code, sans | ni accent grave."""
    return "`" + str(text).replace("`", "'").replace("|", "/") + "`"


def human(n):
    if n is None:
        return "non mesurée"
    for unit, div in (("milliards", 1e9), ("millions", 1e6), ("milliers", 1e3)):
        if n >= div:
            return "%.1f %s" % (n / div, unit)
    return "%d" % n


def safely(label, f, out):
    try:
        return f()
    except Exception as e:  # noqa: BLE001 : une partie en panne n'arrête pas le rapport
        out.append("- %s : non lu (%s)" % (label, type(e).__name__))
        return None


def main():
    out = ["## Veille des réseaux (%s)" % time.strftime("%Y-%m-%d", time.gmtime()), ""]
    out += ["### DHT BitTorrent", ""]
    d = safely("DHT", dht_survey, out)
    if d:
        out.append("- Taille estimée (probablement sous-estimée : une recherche qui n'atteint pas les plus proches la fait baisser) : %s de nœuds (%d nœuds ont répondu, %d requêtes)" % (human(d["taille"]), d["noeuds"], d["requetes"]))
        out.append("- Part des nœuds IPv6 dans les listes reçues : %s (%d réponses avec BEP 32)" % (
            "non mesurée" if d["part6"] is None else "%.1f %%" % (100 * d["part6"]), d.get("bep32", 0)))
    out += ["", "### Trackers WebTorrent de l'appli", "", "| Tracker | État |", "|---|---|"]
    ours = wss_list(read(TRACKERS))
    for url in ours:
        out.append("| %s | %s |" % (md(url), md(wss_check(url))))
    community = safely("liste communautaire", lambda: [ln.strip() for ln in fetch(WS_LISTE).splitlines() if ln.strip().startswith("wss://")], out)
    if community is not None:
        mine = {tracker_host(u) for u in ours}
        missing = [u for u in community if tracker_host(u) not in mine]
        out.append("")
        out.append("Liste communautaire : %d trackers, dont %d absents de l'appli%s" % (
            len(community), len(missing), (" : " + ", ".join(md(u) for u in missing)) if missing else ""))
    out += ["", "### Serveurs STUN de l'appli (WebRTC, BD-7)", "", "| Serveur | Rôle | État |", "|---|---|---|"]
    for i, server in enumerate(stun_list(read(SETTINGS), read(STUN_REPLI))):
        out.append("| %s | %s | %s |" % (md(server), "par défaut" if i == 0 else "repli", md(stun_check(server))))
    out += ["", "### Tribler", ""]
    t = safely("Tribler", lambda: tribler(fetch(TRIBLER)), out)
    if t:
        out.append("- Dernière version : %s (%s)" % (md(t[0]), md(t[1])))
    out += ["", "### BEP", ""]
    published = safely("index des BEP", lambda: beps(fetch(BEP_INDEX)), out)
    if published is not None:
        known = known_beps()
        new = [n for n in published if n not in known]
        out.append("- %d BEP publiés ; nouveaux depuis la dernière revue : %s" % (
            len(published), ", ".join("BEP %d" % n for n in new) if new else "aucun"))
        if new:
            out.append("  Les lire, puis les ajouter à .github/veille/beps-connus.txt avec leur suite donnée.")
    if first_monday() or os.environ.get("VEILLE_MAGNETDB") == "1":
        out += ["", "### MagnetDB (chaque mois)", ""]
        m = safely("MagnetDB", magnetdb_report, out)
        if m:
            out += m
    print("\n".join(out))


def selftest():
    # bencode, aller et retour, et une réponse find_node
    q = find_node(b"a" * 20, b"b" * 20, b"tt")
    msg, _ = bdecode(q)
    assert msg[b"q"] == b"find_node" and msg[b"a"][b"want"] == [b"n4", b"n6"]
    node = b"x" * 20 + socket.inet_aton("1.2.3.4") + (6881).to_bytes(2, "big")
    answer = bencode({b"t": b"tt", b"y": b"r", b"r": {b"id": b"c" * 20, b"nodes": node * 2, b"nodes6": b"y" * 76}})
    r, _ = bdecode(answer)
    assert nodes4(r[b"r"][b"nodes"]) == [(b"x" * 20, "1.2.3.4", 6881)] * 2
    assert count6(r[b"r"][b"nodes6"]) == 2
    # estimation : 10 millions de nœuds uniformes, les 8 plus proches d'une cible
    random.seed(1)
    n = 10_000_000
    space = 2 ** 160
    # les K plus petits de n tirages uniformes : sommes d'écarts exponentiels (sans tirer les n)
    closest, x = [], 0.0
    for _ in range(K):
        x += random.expovariate(1) / n
        closest.append(x)
    est = estimate_size([int(x * space) for x in closest])
    assert 0.3 * n < est < 3 * n, est
    assert estimate_size([0]) is None
    # trackers WebTorrent lus dans le code, poignée de main
    assert wss_list('val builtInWebTorrent = listOf(\n "wss://a.example:443/announce",\n "wss://b.example/announce",\n)') == ["wss://a.example:443/announce", "wss://b.example/announce"]
    assert len(wss_list(read(TRACKERS))) >= 1
    assert upgraded(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n")
    assert not upgraded(b"HTTP/1.1 404 Not Found\r\n\r\n")
    assert b"Sec-WebSocket-Version: 13" in upgrade_request("h", "/announce", "k")
    # STUN : les serveurs lus dans le code, une réponse valide
    assert len(stun_list(read(SETTINGS), read(STUN_REPLI))) >= 2
    tid = b"t" * 12
    assert stun_answer(b"\x01\x01\x00\x00\x21\x12\xa4\x42" + tid, tid)
    assert not stun_answer(b"\x01\x11\x00\x00\x21\x12\xa4\x42" + tid, tid)
    assert not stun_answer(b"\x01\x01\x00\x00\x21\x12\xa4\x42" + b"u" * 12, tid)
    # BEP, Tribler, la liste de l'appli et les BEP connus
    assert beps('<a href="bep_0003.html">3</a><a href="bep_0052.html">52</a><a href="bep_0000.html">') == [3, 52]
    assert tribler('{"tag_name": "v8.1.0", "published_at": "2026-11-02T10:00:00Z"}') == ("v8.1.0", "2026-11-02")
    assert routers(), "DHT_ROUTERS introuvable"
    k = known_beps()
    assert {3, 5, 9, 52} <= k, k
    assert human(None) == "non mesurée" and human(25_000_000) == "25.0 millions"
    # réponses hostiles : jamais de boucle, d'exception ni de nœud privé
    tids = {b"tt"}
    for bad in (b"d-3:", b"l-3:", b"d1:ri5ee", b"dli1eei1ee", b"l" * 3000, b"d1:rd5:nodesi5eee", b"5:abc", b"d1:t2:tt1:y1:r1:rd2:id3:abcee"):
        assert reply_nodes(bad, tids) is None, bad
    good = bencode({b"t": b"tt", b"y": b"r", b"r": {b"id": b"c" * 20, b"nodes": node + b"z" * 20 + socket.inet_aton("10.0.0.1") + b"\x1a\xe1"}})
    assert reply_nodes(good, tids) == (b"c" * 20, [(b"x" * 20, "1.2.3.4", 6881)], None)
    assert reply_nodes(good, {b"zz"}) is None
    assert tracker_host("wss://tracker.example:443") == tracker_host("wss://Tracker.example/announce") == ("tracker.example", 443)
    assert tracker_host("wss://tracker.example:7073/announce") != tracker_host("wss://tracker.example/announce")
    assert tracker_host("wss://[2001:db8::1]:443/announce") == ("[2001:db8::1]", 443)
    assert tracker_host("wss://[2001:db8::1]/a") != tracker_host("wss://[2001:db8::2]/a")
    assert md("a|b`@c") == "`a/b'@c`"
    # MagnetDB : une page inchangée, puis modifiée (fichier nouveau, taille changée, disparu)
    page = json.dumps({"data": [{"attributes": {"name": "magnetdb.tar.zst", "size": 27700000000, "date_modified": "2025-03-01T10:00:00"}},
                                {"attributes": {"name": "README.md", "size": 4000, "date_modified": "2025-03-01T10:00:00"}},
                                {"attributes": {"name": None}}, None]})
    files = magnetdb_files(page)
    assert magnetdb_files(json.dumps({"data": [{"attributes": {"name": "a\nb", "size": True}}]})) == [("a b", "-", "-")]
    # pages suivantes et dossiers suivis, plafond tenu
    p1 = json.dumps({"data": [{"attributes": {"name": "x.zst", "size": 1, "date_modified": "2026-01-01"}},
                              {"attributes": {"name": "v2", "kind": "folder"}, "relationships": {"files": {"links": {"related": {"href": "https://api.osf.io/v2/f/"}}}}}],
                     "links": {"next": "https://api.osf.io/v2/p2/"}})
    pages = {"https://api.osf.io/v2/p2/": json.dumps({"data": [{"attributes": {"name": "y.md", "size": 2}}]}),
             "https://api.osf.io/v2/f/": json.dumps({"data": [{"attributes": {"name": "z.db", "size": 3}}], "links": {"next": "https://api.osf.io/v2/f/"}})}
    walked = magnetdb_files(p1, pages.get)
    assert [f[0] for f in walked if f[2] != "non lu, plafond atteint"] == ["v2/z.db", "x.zst", "y.md"], walked
    assert any(f[2] == "non lu, plafond atteint" for f in walked), walked
    assert files == [("README.md", "4000", "2025-03-01"), ("magnetdb.tar.zst", "27700000000", "2025-03-01")], files
    assert magnetdb_changes(files, files) == ([], [])
    changed = magnetdb_files(json.dumps({"data": [{"attributes": {"name": "magnetdb-2026.tar.zst", "size": 30000000000, "date_modified": "2026-03-01"}},
                                                  {"attributes": {"name": "README.md", "size": 5200, "date_modified": "2026-03-01"}}]}))
    new, gone = magnetdb_changes(changed, files)
    assert [f[0] for f in new] == ["README.md", "magnetdb-2026.tar.zst"] and [f[0] for f in gone] == ["README.md", "magnetdb.tar.zst"], (new, gone)
    calls = []

    def fake(url):
        calls.append(url)
        if "nodes" in url:
            raise OSError("404")
        return page
    report = magnetdb_report(fake)
    assert len(calls) == 2 and report[0] == "- 2 fichiers publiés", (calls, report)
    assert known_magnetdb() == sorted(known_magnetdb())
    assert first_monday(calendar.timegm((2027, 1, 4, 12, 0, 0))) and not first_monday(calendar.timegm((2027, 1, 11, 12, 0, 0)))
    assert not first_monday(calendar.timegm((2027, 1, 5, 12, 0, 0)))
    print("auto-test réussi")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "selftest":
        selftest()
    else:
        main()
