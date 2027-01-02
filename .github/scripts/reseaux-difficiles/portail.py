#!/usr/bin/env python3
"""Portail de Wi-Fi d'hôtel du laboratoire (RD-5, RD-6).

Tant que le portail est fermé, TOUTE requête HTTP reçoit la page de connexion
(302 vers /connexion, puis 200 en HTML), quel que soit le chemin demandé :
JSON, RSS, .torrent ou page de détection des portails. Une requête sur
/ouvrir ouvre le portail ; ensuite la requête est servie par les sites simulés
(--sites, sinon 204 sur la détection et 404 ailleurs). /fermer le referme.

Avec --port-tls, le portail écoute aussi en HTTPS, comme un vrai portail qui
intercepte tout : fermé, il présente le certificat du portail (nom
« portail.hotel », donc un nom faux pour le site demandé) ; ouvert, celui des
sites (*.exemple). Les deux sont signés par l'autorité du laboratoire.
"""
import argparse
import http.server
import ssl
import threading
import urllib.request

PAGE = (b"<!doctype html><html><head><title>Connexion au Wi-Fi</title></head>"
        b"<body><form method=post action=/ouvrir>Acceptez les conditions "
        b"<button>Se connecter</button></form></body></html>")
DETECTION = ("/generate_204", "/hotspot-detect.html", "/connecttest.txt")
# Flux servi une fois le portail ouvert, sans --sites : un seul élément, reconnaissable.
FLUX = (b'<?xml version="1.0"?><rss version="2.0"><channel><title>Flux du laboratoire</title>'
        b'<item><title>Element RD</title><guid>rd-1</guid>'
        b'<link>http://flux.exemple/element.torrent</link></item></channel></rss>')


class Etat:
    ouvert = False
    verrou = threading.Lock()


def fabrique(sites, redirection="http://portail.hotel/connexion"):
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
                return self.envoyer(302, b"", entetes=[("Location", redirection)])
            if sites:
                with urllib.request.urlopen(sites + self.path, timeout=10) as r:
                    return self.envoyer(r.status, r.read(), r.headers.get("Content-Type", "application/octet-stream"))
            if chemin in DETECTION:
                return self.envoyer(204)
            if chemin == "/flux.rss":
                return self.envoyer(200, FLUX, "application/rss+xml")
            return self.envoyer(404, b"", "text/plain")

        do_GET = do_POST = do_HEAD = traiter
    return Portail


def contextes(cert_site, cert_portail):
    """Contexte TLS choisi à chaque poignée de main selon l'état du portail."""
    def charger(fichier):
        c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        c.load_cert_chain(fichier)
        return c
    site, portail = charger(cert_site), charger(cert_portail)

    def choisir(sock, _nom, _ctx):
        with Etat.verrou:
            sock.context = site if Etat.ouvert else portail
    portail.sni_callback = choisir
    return portail


class ServeurTls(http.server.ThreadingHTTPServer):
    """HTTPS : la poignée de main se fait dans le fil de chaque connexion, avec un délai, jamais
    dans accept() : un client qui se tait ne bloque pas les suivants."""
    contexte = None

    def finish_request(self, request, client_address):
        request.settimeout(10)
        tls = self.contexte.wrap_socket(request, server_side=True)
        try:
            super().finish_request(tls, client_address)
        finally:
            tls.close()


def demarrer(adresse, port, sites=None):
    serveur = http.server.ThreadingHTTPServer((adresse, port), fabrique(sites))
    threading.Thread(target=serveur.serve_forever, daemon=True).start()
    return serveur


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--adresse", default="203.0.113.10")
    p.add_argument("--port", type=int, default=80)
    p.add_argument("--sites")
    p.add_argument("--port-tls", type=int)
    p.add_argument("--cert-site", help="PEM : certificat *.exemple et sa clé")
    p.add_argument("--cert-portail", help="PEM : certificat portail.hotel et sa clé")
    p.add_argument("--redirection", default="http://portail.hotel/connexion")
    a = p.parse_args()
    if a.port_tls:
        tls = ServeurTls((a.adresse, a.port_tls), fabrique(a.sites, a.redirection))
        tls.contexte = contextes(a.cert_site, a.cert_portail)
        threading.Thread(target=tls.serve_forever, daemon=True).start()
    http.server.ThreadingHTTPServer((a.adresse, a.port), fabrique(a.sites, a.redirection)).serve_forever()
