#!/usr/bin/env python3
"""Portail de Wi-Fi d'hôtel du laboratoire (RD-5, RD-6).

Tant que le portail est fermé, TOUTE requête HTTP reçoit la page de connexion
(302 vers /connexion, puis 200 en HTML), quel que soit le chemin demandé :
JSON, RSS, .torrent ou page de détection des portails. Une requête sur
/ouvrir ouvre le portail ; ensuite la requête est servie par les sites simulés
(--sites, sinon 204 sur la détection et 404 ailleurs). /fermer le referme.
"""
import argparse
import http.server
import threading
import urllib.request

PAGE = (b"<!doctype html><html><head><title>Connexion au Wi-Fi</title></head>"
        b"<body><form method=post action=/ouvrir>Acceptez les conditions "
        b"<button>Se connecter</button></form></body></html>")
DETECTION = ("/generate_204", "/hotspot-detect.html", "/connecttest.txt")


class Etat:
    ouvert = False
    verrou = threading.Lock()


def fabrique(sites):
    class Portail(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *a):  # silencieux dans les journaux des robots
            pass

        def envoyer(self, code, corps=b"", type_="text/html; charset=utf-8", entetes=()):
            self.send_response(code)
            for k, v in entetes:
                self.send_header(k, v)
            self.send_header("Content-Type", type_)
            self.send_header("Content-Length", str(len(corps)))
            self.end_headers()
            self.wfile.write(corps)

        def traiter(self):
            chemin = self.path.split("?")[0]
            if chemin == "/ouvrir":
                with Etat.verrou:
                    Etat.ouvert = True
                return self.envoyer(200, b"ok", "text/plain")
            if chemin == "/fermer":
                with Etat.verrou:
                    Etat.ouvert = False
                return self.envoyer(200, b"ok", "text/plain")
            if not Etat.ouvert:
                if chemin == "/connexion":
                    return self.envoyer(200, PAGE)
                return self.envoyer(302, b"", entetes=[("Location", "http://portail.hotel/connexion")])
            if sites:
                with urllib.request.urlopen(sites + self.path, timeout=10) as r:
                    return self.envoyer(r.status, r.read(), r.headers.get("Content-Type", "application/octet-stream"))
            if chemin in DETECTION:
                return self.envoyer(204)
            return self.envoyer(404, b"", "text/plain")

        do_GET = do_POST = do_HEAD = traiter
    return Portail


def demarrer(adresse, port, sites=None):
    serveur = http.server.ThreadingHTTPServer((adresse, port), fabrique(sites))
    threading.Thread(target=serveur.serve_forever, daemon=True).start()
    return serveur


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--adresse", default="203.0.113.10")
    p.add_argument("--port", type=int, default=80)
    p.add_argument("--sites")
    a = p.parse_args()
    http.server.ThreadingHTTPServer((a.adresse, a.port), fabrique(a.sites)).serve_forever()
