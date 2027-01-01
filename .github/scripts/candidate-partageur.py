#!/usr/bin/python3
"""Partageur et tracker des essais de la candidate (candidate-emulateur.sh), sur la machine qui porte l'émulateur.

Usage : candidate-partageur.py <dossier> <nom>:<Mo>:<Ko/s> ...
Tire chaque fichier au hasard (0 Mo : le prend tel qu'il est dans le dossier), le partage à débit borné et écrit son lien magnet dans <dossier>/<nom>.magnet.
Seuls les pairs locaux sont servis : ni DHT, ni échange de pairs, ni ouverture de port.
"""
import http.server
import os
import socket
import struct
import sys
import threading
import time

import libtorrent as lt

PORT, TRACKER = 51501, 6969
MACHINE = os.environ["MACHINE"]  # adresse de cette machine, vue de l'émulateur
VOIE = os.environ.get("VOIE", "")  # « tcp » ou « utp » : une seule des deux, pour comparer
PAIRS = socket.inet_aton(MACHINE) + struct.pack(">H", PORT)


class Tracker(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        corps = b"d8:intervali30e12:min intervali10e5:peers%d:%se" % (len(PAIRS), PAIRS)
        self.send_response(200)
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        self.wfile.write(corps)


def main():
    dossier = sys.argv[1]
    os.makedirs(dossier, exist_ok=True)
    threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", TRACKER), Tracker).serve_forever, daemon=True).start()
    ses = lt.session({"listen_interfaces": f"0.0.0.0:{PORT}", "enable_dht": False, "enable_lsd": False, "enable_upnp": False,
                      "enable_natpmp": False, "allow_multiple_connections_per_ip": True, "max_failcount": 1000,
                      "enable_incoming_utp": VOIE != "tcp", "enable_outgoing_utp": VOIE != "tcp",
                      "enable_incoming_tcp": VOIE != "utp", "enable_outgoing_tcp": VOIE != "utp",
                      "alert_mask": lt.alert.category_t.connect_notification | lt.alert.category_t.peer_notification,
                      "alert_queue_size": 20000})
    suivis = []
    for quoi in sys.argv[2:]:
        nom, mo, debit = quoi.split(":")
        chemin = os.path.join(dossier, nom)
        if int(mo):  # 0 : fichier déjà là (le film)
            with open(chemin, "wb") as f:
                for _ in range(int(mo)):
                    f.write(os.urandom(1 << 20))
        fs = lt.file_storage()
        lt.add_files(fs, chemin)
        t = lt.create_torrent(fs)
        lt.set_piece_hashes(t, dossier)
        info = lt.torrent_info(lt.bdecode(lt.bencode(t.generate())))
        h = ses.add_torrent({"ti": info, "save_path": dossier})
        h.set_upload_limit(int(debit) * 1024)
        empreinte = info.info_hashes().v1 if hasattr(info, "info_hashes") else info.info_hash()
        with open(chemin + ".magnet.tmp", "w") as f:
            f.write(f"magnet:?xt=urn:btih:{empreinte}&dn={nom}&tr=http%3A%2F%2F{MACHINE}%3A{TRACKER}%2Fannounce&x.pe={MACHINE}:{PORT}")
        os.rename(chemin + ".magnet.tmp", chemin + ".magnet")
        suivis.append((nom, h))
    while True:
        for nom, h in suivis:
            s = h.status()
            print(time.strftime("%H:%M:%S"), nom, s.state, "pairs", s.num_peers, "envoyé", s.total_payload_upload >> 20, "Mo", flush=True)
            for p in h.get_peer_info():  # un transfert bloqué : par quel chemin, et qui attend quoi
                print("   ", "uTP" if p.flags & 1 << 17 else "TCP", "envoi seul" if p.flags & p.upload_only else "demande",
                      "bridé" if p.flags & p.choked else "servi", p.payload_up_speed >> 10, "Ko/s, demandes", p.upload_queue_length, flush=True)
        for _ in range(20):  # qui coupe chaque connexion, et pourquoi
            for a in ses.pop_alerts():
                if a.what() in ("peer_connect", "peer_disconnected", "peer_error"):
                    print(time.strftime("%H:%M:%S"), a.what(), a.message(), flush=True)
            time.sleep(1)


main()
