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
  (.github/veille/beps-connus.txt).

Code de sortie 0 dans tous les cas où le rapport a pu être écrit : un tracker muet ou un BEP
nouveau sont des informations pour le ticket, pas un échec du robot. `selftest` vérifie tout le
décodage et les calculs sans réseau.
"""
import base64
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
BEPS_CONNUS = os.path.join(RACINE, ".github/veille/beps-connus.txt")
WS_LISTE = "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_all_ws.txt"
BEP_INDEX = "https://www.bittorrent.org/beps/bep_0000.html"
TRIBLER = "https://api.github.com/repos/Tribler/tribler/releases/latest"
AGENT = "Partage-P2P-veille/1"

# Rythme d'un client : une requête DHT toutes les 50 ms au plus, 400 au total.
ECART_DHT = 0.05
REQUETES_DHT_MAX = 400
CIBLES = 8
K = 8


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


# ---------------------------------------------------------------- bencode (lecture et écriture)

def bdecode(data, i=0):
    c = data[i:i + 1]
    if c == b"i":
        j = data.index(b"e", i)
        return int(data[i + 1:j]), j + 1
    if c == b"l":
        out, i = [], i + 1
        while data[i:i + 1] != b"e":
            v, i = bdecode(data, i)
            out.append(v)
        return out, i + 1
    if c == b"d":
        out, i = {}, i + 1
        while data[i:i + 1] != b"e":
            k, i = bdecode(data, i)
            v, i = bdecode(data, i)
            out[k] = v
        return out, i + 1
    j = data.index(b":", i)
    n = int(data[i:j])
    return data[j + 1:j + 1 + n], j + 1 + n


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
    seen4 = {}
    total4 = total6 = 0
    estimates = []

    def ask(addr, target):
        nonlocal sent
        if sent >= REQUETES_DHT_MAX:
            return
        sent += 1
        try:
            s.sendto(find_node(my_id, target, os.urandom(2)), addr)
        except OSError:
            pass
        time.sleep(ECART_DHT)

    def drain(until):
        nonlocal total4, total6
        while time.time() < until:
            try:
                data, _ = s.recvfrom(4096)
            except (socket.timeout, OSError):
                return
            try:
                msg, _ = bdecode(data)
                r = msg.get(b"r", {})
            except (ValueError, IndexError, AttributeError):
                continue
            n4 = nodes4(r.get(b"nodes", b""))
            n6 = count6(r.get(b"nodes6", b""))
            total4 += len(n4)
            total6 += n6
            for nid, ip, port in n4:
                seen4[nid] = (ip, port)

    start = []
    for host, port in routers():
        try:
            start.append((socket.gethostbyname(host), port))
        except OSError:
            continue
    for _ in range(CIBLES):
        target = os.urandom(20)
        for addr in start:
            ask(addr, target)
        drain(time.time() + 1.5)
        # trois tours vers les plus proches connus, comme une recherche de client
        for _round in range(3):
            near = sorted(seen4.items(), key=lambda kv: distance(kv[0], target))[:K]
            for _nid, addr in near:
                ask(addr, target)
            drain(time.time() + 1.5)
        near = sorted(seen4, key=lambda nid: distance(nid, target))[:K]
        e = estimate_size([distance(n, target) for n in near])
        if e:
            estimates.append(e)
    s.close()
    estimates.sort()
    size = estimates[len(estimates) // 2] if estimates else None
    share6 = total6 / (total4 + total6) if total4 + total6 else None
    return {"requetes": sent, "noeuds": len(seen4), "taille": size, "part6": share6}


# ---------------------------------------------------------------- trackers WebTorrent

def wss_list(text):
    m = re.search(r"val builtInWebTorrent = listOf\((.*?)\)", text, re.S)
    return re.findall(r'"(wss://[^"]+)"', m.group(1)) if m else []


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
            s.sendall(upgrade_request(host, path, key))
            answer = s.recv(1024)
        return "répond" if upgraded(answer) else "refuse : " + answer.split(b"\r\n", 1)[0].decode("latin-1")[:60]
    except (OSError, ssl.SSLError) as e:
        return "injoignable : " + type(e).__name__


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


# ---------------------------------------------------------------- rapport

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
        out.append("- Taille estimée : %s de nœuds (%d nœuds vus, %d requêtes)" % (human(d["taille"]), d["noeuds"], d["requetes"]))
        out.append("- Part des nœuds IPv6 annoncés : %s" % ("non mesurée" if d["part6"] is None else "%.1f %%" % (100 * d["part6"])))
    out += ["", "### Trackers WebTorrent de l'appli", "", "| Tracker | État |", "|---|---|"]
    ours = wss_list(read(TRACKERS))
    for url in ours:
        out.append("| %s | %s |" % (url, wss_check(url)))
    community = safely("liste communautaire", lambda: [ln.strip() for ln in fetch(WS_LISTE).splitlines() if ln.strip().startswith("wss://")], out)
    if community is not None:
        missing = [u for u in community if u not in ours]
        out.append("")
        out.append("Liste communautaire : %d trackers, dont %d absents de l'appli%s" % (
            len(community), len(missing), (" : " + ", ".join(missing)) if missing else ""))
    out += ["", "### Tribler", ""]
    t = safely("Tribler", lambda: tribler(fetch(TRIBLER)), out)
    if t:
        out.append("- Dernière version : %s (%s)" % t)
    out += ["", "### BEP", ""]
    published = safely("index des BEP", lambda: beps(fetch(BEP_INDEX)), out)
    if published is not None:
        new = [n for n in published if n not in known_beps()]
        out.append("- %d BEP publiés ; nouveaux depuis la dernière revue : %s" % (
            len(published), ", ".join("BEP %d" % n for n in new) if new else "aucun"))
        if new:
            out.append("  Les lire, puis les ajouter à .github/veille/beps-connus.txt avec leur suite donnée.")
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
    # BEP, Tribler, la liste de l'appli et les BEP connus
    assert beps('<a href="bep_0003.html">3</a><a href="bep_0052.html">52</a><a href="bep_0000.html">') == [3, 52]
    assert tribler('{"tag_name": "v8.1.0", "published_at": "2026-11-02T10:00:00Z"}') == ("v8.1.0", "2026-11-02")
    assert routers(), "DHT_ROUTERS introuvable"
    k = known_beps()
    assert {3, 5, 9, 52} <= k, k
    assert human(None) == "non mesurée" and human(25_000_000) == "25.0 millions"
    print("auto-test réussi")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "selftest":
        selftest()
    else:
        main()
