#!/usr/bin/env python3
"""DNS menteur du laboratoire « réseaux difficiles » (RD-1 à RD-4).

Répond en UDP à toute question A ou AAAA selon le mode :
  normal     : adresses des services simulés (203.0.113.10, 2001:db8::10)
  boucle     : 127.0.0.1 et ::1          (trou noir du fournisseur)
  zero       : 0.0.0.0 et ::
  blocage    : 203.0.113.66              (fausse page de blocage publique)
  nxdomain   : le nom n'existe pas
  muet       : aucune réponse
  tronque    : réponse marquée tronquée (TC), sans adresse
Le mode se change sans redémarrer : écrire le mot dans le fichier --mode-fichier.
Bibliothèque standard seulement.
"""
import argparse
import os
import socket
import struct

# Adresse des services simulés : 203.0.113.10 dans le laboratoire ; une autre pour un essai local.
SITES = os.environ.get("RD_ADRESSE_SITES", "203.0.113.10")
ADRESSES = {
    "normal": (SITES, "2001:db8::10"),
    "boucle": ("127.0.0.1", "::1"),
    "zero": ("0.0.0.0", "::"),
    "blocage": ("203.0.113.66", "2001:db8::66"),
    # Portail d'hôtel qui détourne le DNS vers sa propre adresse, dans le réseau local (RD-5).
    "portail": (os.environ.get("RD_ADRESSE_PORTAIL", "10.66.1.1"), "fd66:1::1"),
}
MODES = tuple(ADRESSES) + ("nxdomain", "muet", "tronque")


def question(paquet):
    """Renvoie (id, fin de la question, type) ou None si le paquet est illisible."""
    if len(paquet) < 12:
        return None
    ident, _, qd = struct.unpack("!HHH", paquet[:6])
    if qd != 1:
        return None
    i = 12
    while i < len(paquet) and paquet[i] != 0:
        i += paquet[i] + 1
    if i + 5 > len(paquet):
        return None
    qtype = struct.unpack("!H", paquet[i + 1:i + 3])[0]
    return ident, i + 5, qtype


def reponse(paquet, mode):
    q = question(paquet)
    if q is None or mode == "muet":
        return None
    ident, fin, qtype = q
    corps = paquet[12:fin]
    if mode == "nxdomain":
        return struct.pack("!HHHHHH", ident, 0x8183, 1, 0, 0, 0) + corps
    if mode == "tronque":
        return struct.pack("!HHHHHH", ident, 0x8380, 1, 0, 0, 0) + corps
    v4, v6 = ADRESSES[mode]
    if qtype == 1:
        rdata, rtype = socket.inet_pton(socket.AF_INET, v4), 1
    elif qtype == 28:
        rdata, rtype = socket.inet_pton(socket.AF_INET6, v6), 28
    else:
        return struct.pack("!HHHHHH", ident, 0x8180, 1, 0, 0, 0) + corps
    rr = b"\xc0\x0c" + struct.pack("!HHIH", rtype, 1, 30, len(rdata)) + rdata
    return struct.pack("!HHHHHH", ident, 0x8180, 1, 1, 0, 0) + corps + rr


def lire_mode(fichier, defaut):
    if not fichier:
        return defaut
    try:
        with open(fichier, encoding="utf-8") as f:
            m = f.read().strip()
        return m if m in MODES else defaut
    except OSError:
        return defaut


def servir(adresse, port, mode, fichier):
    famille = socket.AF_INET6 if ":" in adresse else socket.AF_INET
    s = socket.socket(famille, socket.SOCK_DGRAM)
    s.bind((adresse, port))
    while True:
        paquet, qui = s.recvfrom(4096)
        r = reponse(paquet, lire_mode(fichier, mode))
        if r is not None:
            s.sendto(r, qui)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--adresse", default="203.0.113.53")
    p.add_argument("--port", type=int, default=53)
    p.add_argument("--mode", choices=MODES, default="normal")
    p.add_argument("--mode-fichier")
    a = p.parse_args()
    servir(a.adresse, a.port, a.mode, a.mode_fichier)
