#!/usr/bin/env python3
"""Veille des nœuds d'amorçage DHT (cahier DG-11).

Lit la liste BtSettings.DHT_ROUTERS dans le code, puis pour chaque nœud : résolution DNS et vrai
ping DHT (BEP 5, requête « ping » en UDP). Écrit un tableau Markdown sur la sortie standard et
sort avec le code 1 si un nœud ne répond pas. `selftest` vérifie la lecture de la liste et le
format du ping sans réseau.
"""
import os
import re
import socket
import sys

SOURCE = "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettings.kt"


def routers(text):
    m = re.search(r"val DHT_ROUTERS = listOf\((.*?)\n\s*\)", text, re.S)
    if not m:
        raise SystemExit("DHT_ROUTERS introuvable dans " + SOURCE)
    out = []
    for host, port in re.findall(r'"([A-Za-z0-9.-]+):(\d{1,5})"', m.group(1)):
        out.append((host, int(port)))
    return out


def ping_packet(node_id, tid=b"pp"):
    assert len(node_id) == 20
    return b"d1:ad2:id20:" + node_id + b"e1:q4:ping1:t2:" + tid + b"1:y1:qe"


def is_answer(data, tid=b"pp"):
    return data.startswith(b"d") and b"1:t2:" + tid in data and b"1:y1:r" in data


def check(host, port, tries=2, timeout=3.0):
    try:
        infos = socket.getaddrinfo(host, port, type=socket.SOCK_DGRAM)
    except socket.gaierror as e:
        return "DNS", str(e)
    addrs = sorted({(i[0], i[4]) for i in infos}, key=lambda x: x[0] != socket.AF_INET)
    for family, addr in addrs:
        for _ in range(tries):
            s = socket.socket(family, socket.SOCK_DGRAM)
            s.settimeout(timeout)
            try:
                s.sendto(ping_packet(os.urandom(20)), addr)
                data, _ = s.recvfrom(2048)
                if is_answer(data):
                    return "OK", addr[0]
            except OSError:
                pass
            finally:
                s.close()
    return "SILENCE", ", ".join(a[1][0] for a in addrs)


def selftest():
    sample = 'val DHT_ROUTERS = listOf(\n    "dht.example.org:25401",\n    // commentaire\n    "router.example.net:6881",\n)\n'
    assert routers(sample) == [("dht.example.org", 25401), ("router.example.net", 6881)], routers(sample)
    p = ping_packet(b"a" * 20)
    assert p == b"d1:ad2:id20:aaaaaaaaaaaaaaaaaaaae1:q4:ping1:t2:pp1:y1:qe", p
    assert is_answer(b"d1:rd2:id20:bbbbbbbbbbbbbbbbbbbbe1:t2:pp1:y1:re")
    assert not is_answer(b"d1:eli201e5:Errore1:t2:pp1:y1:ee")
    with open(SOURCE, encoding="utf-8") as f:
        assert len(routers(f.read())) >= 3
    print("auto-test OK")


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "selftest":
        selftest()
        return 0
    with open(SOURCE, encoding="utf-8") as f:
        nodes = routers(f.read())
    print("| Nœud | État | Détail |")
    print("| --- | --- | --- |")
    bad = 0
    for host, port in nodes:
        state, detail = check(host, port)
        if state != "OK":
            bad += 1
        print(f"| `{host}:{port}` | {state} | {detail} |")
    print()
    print(f"{len(nodes) - bad} nœud(s) sur {len(nodes)} répondent au ping DHT.")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
