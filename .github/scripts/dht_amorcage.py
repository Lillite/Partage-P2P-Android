#!/usr/bin/env python3
"""Veille des nœuds d'amorçage DHT (cahier DG-11).

Lit la liste BtSettings.DHT_ROUTERS dans le code, puis pour chaque nœud : résolution DNS et vrai
ping DHT (BEP 5, requête « ping » en UDP). Écrit un tableau Markdown sur la sortie standard et
sort avec le code 1 si un nœud ne répond pas (panne nouvelle), ou si aucun ne répond. `selftest` vérifie la lecture de la liste et le
format du ping sans réseau.

Deux états ne comptent pas comme une panne nouvelle (ticket #104), mais restent écrits dans le
tableau chaque lundi :
- NON TESTABLE : le nœud n'a que des adresses IPv6 et la machine ne joint pas l'IPv6 (machines
  GitHub). Ce n'est pas un nœud muet. Une adresse IPv4 injoignable reste un SILENCE ;
- MUET CONNU : un nœud de MUETS_CONNUS (muet depuis plusieurs semaines, gardé dans l'appli : il ne
  coûte qu'une résolution ou un ping sans réponse). S'il répond de nouveau, le tableau le dit pour
  qu'on le sorte de la liste.
"""
import errno
import os
import re
import socket
import sys

SOURCE = "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettings.kt"
# Catalogue lu par l'appli (RS-38) : ses muets sont sautés au démarrage, gardés dans la liste.
CATALOGUE_APPLI = "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/DhtBootstrap.kt"

# Nœuds muets depuis au moins deux lundis de suite, gardés dans BtSettings.DHT_ROUTERS (rien n'est
# retiré) : « hôte:port » -> constat. Le sortir d'ici dès qu'il répond de nouveau.
MUETS_CONNUS = {
    "dht.aelitis.com:6881": "aucune réponse au ping depuis le 14 déc. 2026",
    "router.bitcomet.com:6881": "nom DNS inconnu depuis le 14 déc. 2026",
    "dht.anacrolix.link:42069": "nom DNS inconnu depuis le 14 déc. 2026 (encore dans la liste d'anacrolix/dht)",
    "router.bittorrent.cloud:42069": "nom DNS inconnu depuis le 14 déc. 2026 (encore dans la liste d'anacrolix/dht)",
}

# Erreurs d'envoi qui disent que la machine ne joint pas l'IPv6 (pas que le nœud est muet).
INJOIGNABLE_ICI = {errno.ENETUNREACH, errno.EHOSTUNREACH, errno.EADDRNOTAVAIL, errno.EAFNOSUPPORT}


def envoyer(s, paquet, addr):
    """Envoi d'un ping (remplacé par l'auto-test pour simuler une machine sans IPv6)."""
    s.sendto(paquet, addr)


def routers(text):
    m = re.search(r"val DHT_ROUTERS = listOf\((.*?)\n\s*\)", text, re.S)
    if not m:
        raise SystemExit("DHT_ROUTERS introuvable dans " + SOURCE)
    out = []
    for host, port in re.findall(r'"([A-Za-z0-9.-]+):(\d{1,5})"', m.group(1)):
        out.append((host, int(port)))
    return out


def muets_appli(text):
    """Clés de DhtBootstrap.CATALOGUE_MUTE dans le code de l'appli."""
    m = re.search(r"val CATALOGUE_MUTE\b.*?linkedMapOf\((.*?)\n\s*\)", text, re.S)
    if not m:
        raise SystemExit("CATALOGUE_MUTE introuvable dans " + CATALOGUE_APPLI)
    return set(re.findall(r'"([A-Za-z0-9.-]+:\d{1,5})"\s*to', m.group(1)))


def vivants_appli(text):
    """Nœuds de DhtBootstrap.CATALOGUE_ALIVE : l'appli les ajoute à une liste de nœuds publics."""
    m = re.search(r"val CATALOGUE_ALIVE\b.*?listOf\((.*?)\n\s*\)", text, re.S)
    if not m:
        raise SystemExit("CATALOGUE_ALIVE introuvable dans " + CATALOGUE_APPLI)
    return set(re.findall(r'"([A-Za-z0-9.-]+:\d{1,5})"', m.group(1)))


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
    hors_de_portee = 0
    for family, addr in addrs:
        envoye = False
        for _ in range(tries):
            try:
                s = socket.socket(family, socket.SOCK_DGRAM)
            except OSError as e:
                if family == socket.AF_INET6 and e.errno in INJOIGNABLE_ICI:
                    break  # IPv6 absent de la machine
                raise
            s.settimeout(timeout)
            try:
                envoyer(s, ping_packet(os.urandom(20)), addr)
                envoye = True
                data, _ = s.recvfrom(2048)
                if is_answer(data):
                    return "OK", addr[0]
            except OSError as e:
                if not envoye and not (family == socket.AF_INET6 and e.errno in INJOIGNABLE_ICI):
                    envoye = True  # autre erreur, ou IPv4 : l'essai compte, le nœud sera SILENCE
            finally:
                s.close()
        if not envoye:
            hors_de_portee += 1
    detail = ", ".join(a[1][0] for a in addrs)
    if addrs and hors_de_portee == len(addrs):
        return "NON TESTABLE", detail + " (IPv6 seulement, machine sans IPv6)"
    return "SILENCE", detail


def classer(host, port, state, detail, vivants=frozenset()):
    """État affiché et si la ligne compte comme une panne nouvelle.

    vivants : DhtBootstrap.CATALOGUE_ALIVE (RS-38), que l'appli ajoute au démarrage ; un de ces
    nœuds qui ne répond plus est signalé pour qu'on l'en sorte aussi.
    """
    cle = f"{host}:{port}"
    if state == "OK":
        if cle in MUETS_CONNUS:
            return "OK", detail + " (de nouveau en service : le sortir de MUETS_CONNUS et de DhtBootstrap.CATALOGUE_MUTE)", False
        return state, detail, False
    if state == "NON TESTABLE":
        return state, detail, False
    if cle in MUETS_CONNUS:
        return "MUET CONNU", f"{state} : {detail} ; {MUETS_CONNUS[cle]}", False
    if cle in vivants:
        return state, detail + " (dans DhtBootstrap.CATALOGUE_ALIVE : l'en sortir s'il reste muet)", True
    return state, detail, True


def selftest():
    sample = 'val DHT_ROUTERS = listOf(\n    "dht.example.org:25401",\n    // commentaire\n    "router.example.net:6881",\n)\n'
    assert routers(sample) == [("dht.example.org", 25401), ("router.example.net", 6881)], routers(sample)
    p = ping_packet(b"a" * 20)
    assert p == b"d1:ad2:id20:aaaaaaaaaaaaaaaaaaaae1:q4:ping1:t2:pp1:y1:qe", p
    assert is_answer(b"d1:rd2:id20:bbbbbbbbbbbbbbbbbbbbe1:t2:pp1:y1:re")
    assert not is_answer(b"d1:eli201e5:Errore1:t2:pp1:y1:ee")
    with open(SOURCE, encoding="utf-8") as f:
        listes = routers(f.read())
    assert len(listes) >= 3
    # Un muet connu est forcément encore dans l'appli (rien n'est retiré).
    for cle in MUETS_CONNUS:
        h, p = cle.rsplit(":", 1)
        assert (h, int(p)) in listes, cle + " absent de DHT_ROUTERS"
    # RS-38 : l'appli saute au démarrage les mêmes muets que ceux de ce robot.
    with open(CATALOGUE_APPLI, encoding="utf-8") as f:
        appli = muets_appli(f.read())
    assert appli == set(MUETS_CONNUS), "CATALOGUE_MUTE (appli) et MUETS_CONNUS diffèrent : %s" % sorted(appli ^ set(MUETS_CONNUS))
    # RS-38 : les vivants que l'appli ajoute sont pingués ici chaque lundi, et aucun n'est un muet connu.
    with open(CATALOGUE_APPLI, encoding="utf-8") as f:
        vivants = vivants_appli(f.read())
    assert vivants, "CATALOGUE_ALIVE vide"
    cles = {f"{h}:{p}" for h, p in listes}
    hors_liste = sorted(vivants - cles)
    assert not hors_liste, "CATALOGUE_ALIVE hors de DHT_ROUTERS (jamais pingués) : %s" % hors_liste
    assert not vivants & set(MUETS_CONNUS), "CATALOGUE_ALIVE et MUETS_CONNUS se recoupent : %s" % sorted(vivants & set(MUETS_CONNUS))
    assert "CATALOGUE_ALIVE" in classer("v.example", 1, "SILENCE", "x", {"v.example:1"})[1]
    assert classer("v.example", 1, "SILENCE", "x", {"v.example:1"})[2] is True
    assert "CATALOGUE_ALIVE" not in classer("v.example", 1, "OK", "x", {"v.example:1"})[1]
    assert classer("a.example", 1, "SILENCE", "x")[2] is True
    assert classer("a.example", 1, "DNS", "x")[2] is True
    assert classer("a.example", 1, "NON TESTABLE", "x")[2] is False
    assert classer("dht.aelitis.com", 6881, "SILENCE", "x")[:2] == ("MUET CONNU", "SILENCE : x ; " + MUETS_CONNUS["dht.aelitis.com:6881"])
    assert "de nouveau en service" in classer("dht.aelitis.com", 6881, "OK", "1.2.3.4")[1]
    # Une adresse que la machine ne peut pas joindre (famille absente) n'est pas un silence.
    vrai = socket.getaddrinfo
    try:
        socket.getaddrinfo = lambda *a, **k: [(socket.AF_INET6, socket.SOCK_DGRAM, 0, "", ("100::1", 6881, 0, 0))]
        etat_v6 = check("ipv6.example", 6881, tries=1, timeout=0.2)[0]
        socket.getaddrinfo = lambda *a, **k: [(socket.AF_INET, socket.SOCK_DGRAM, 0, "", ("127.0.0.1", 9))]
        etat_v4 = check("muet.example", 9, tries=1, timeout=0.2)[0]
    finally:
        socket.getaddrinfo = vrai
    assert etat_v6 in ("NON TESTABLE", "SILENCE"), etat_v6  # SILENCE si la machine a une route IPv6
    assert etat_v4 == "SILENCE", etat_v4
    # Machine sans IPv6 simulée : IPv6 seul -> NON TESTABLE ; mixte, ou IPv4 sans route -> SILENCE.
    global envoyer
    vrai_envoi = envoyer

    def sans_route(s, paquet, addr):
        raise OSError(errno.ENETUNREACH, "Network is unreachable")
    v6 = (socket.AF_INET6, socket.SOCK_DGRAM, 0, "", ("100::1", 6881, 0, 0))
    v4 = (socket.AF_INET, socket.SOCK_DGRAM, 0, "", ("127.0.0.1", 9))
    try:
        envoyer = sans_route
        socket.getaddrinfo = lambda *a, **k: [v6]
        assert check("ipv6.example", 6881, tries=1, timeout=0.2)[0] == "NON TESTABLE"
        socket.getaddrinfo = lambda *a, **k: [v4]
        assert check("v4.example", 9, tries=1, timeout=0.2)[0] == "SILENCE"  # réseau IPv4 en panne : pas masqué
        socket.getaddrinfo = lambda *a, **k: [v6, v4]
        assert check("mixte.example", 9, tries=1, timeout=0.2)[0] == "SILENCE"
    finally:
        envoyer = vrai_envoi
        socket.getaddrinfo = vrai
    print("auto-test OK")


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "selftest":
        selftest()
        return 0
    with open(SOURCE, encoding="utf-8") as f:
        nodes = routers(f.read())
    with open(CATALOGUE_APPLI, encoding="utf-8") as f:
        vivants = vivants_appli(f.read())
    print("| Nœud | État | Détail |")
    print("| --- | --- | --- |")
    bad = ok = connus = 0
    for host, port in nodes:
        state, detail, nouveau = classer(host, port, *check(host, port), vivants)
        bad += nouveau
        ok += state == "OK"
        connus += state == "MUET CONNU"
        print(f"| `{host}:{port}` | {state} | {detail} |")
    print()
    print(f"{ok} nœud(s) sur {len(nodes)} répondent au ping DHT ; {connus} muet(s) connu(s) gardé(s) dans l'appli ; "
          f"{bad} panne(s) nouvelle(s).")
    if not ok:
        print("Aucun nœud ne répond : réseau de la machine en panne, ou tous les nœuds tombés.")
    return 1 if bad or not ok else 0


if __name__ == "__main__":
    sys.exit(main())
