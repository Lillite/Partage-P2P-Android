#!/usr/bin/env python3
"""DNS chiffré simulé du laboratoire (format JSON DNS de Cloudflare et Google).

Donne toujours la vraie adresse des services simulés : c'est la réponse que
FallbackDns doit retrouver quand le DNS du réseau ment (RD-1 à RD-3).
Servi en HTTP dans le monde simulé : le test porte sur le repli, pas sur TLS.
"""
import argparse
import http.server
import json
import os
import urllib.parse

VRAIES = {1: os.environ.get("RD_ADRESSE_SITES", "203.0.113.10"), 28: "2001:db8::10"}


class Doh(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
        nom = q.get("name", [""])[0]
        t = {"A": 1, "AAAA": 28}.get(q.get("type", ["A"])[0], 0)
        corps = {"Status": 0}
        if nom.endswith(".exemple") and t in VRAIES:
            corps["Answer"] = [{"name": nom, "type": t, "TTL": 120, "data": VRAIES[t]}]
        b = json.dumps(corps).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/dns-json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--adresse", default="203.0.113.53")
    p.add_argument("--port", type=int, default=8053)
    a = p.parse_args()
    http.server.ThreadingHTTPServer((a.adresse, a.port), Doh).serve_forever()
