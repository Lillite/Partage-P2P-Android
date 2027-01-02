#!/usr/bin/env python3
"""Test de listes_publiques.py (RS-100, RS-108) : une adresse morte est signalée, une vivante non."""
import http.server
import importlib.util
import json
import os
import threading
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("listes_publiques", os.path.join(ICI, "listes_publiques.py"))
lp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lp)


class Serveur(http.server.BaseHTTPRequestHandler):
    def do_HEAD(self):
        if self.path == "/sans-head":
            self.send_response(405)
        else:
            self.send_response(200 if self.path.startswith("/vivant") else 404)
        self.end_headers()

    def do_GET(self):
        self.send_response(206 if self.path == "/sans-head" else 404)
        self.end_headers()

    def log_message(self, *args):
        pass


class TestListesPubliques(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Serveur)
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.base = f"http://127.0.0.1:{cls.srv.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def test_adresse_morte_signalee(self):
        b = self.base
        cat = {"lists": [
            {"id": "a", "name": "Vivante", "section": "public", "get": "http", "url": b + "/vivant.csv"},
            {"id": "b", "name": "Morte", "section": "public", "get": "http", "url": b + "/mort.csv"},
            {"id": "c", "name": "Sans HEAD", "section": "closed", "get": "torrent", "url": b + "/sans-head"},
            {"id": "d", "name": "Magnet", "section": "closed", "get": "magnet", "url": "magnet:?xt=urn:btih:" + "a" * 40, "page": b + "/vivant"},
            {"id": "e", "name": "Magnet vide", "section": "public", "get": "magnet", "url": "magnet:?dn=x"},
            {"id": "f", "name": "Page morte", "section": "public", "get": "magnet", "url": "magnet:?xt=urn:btih:" + "b" * 40, "page": b + "/mort"},
        ]}
        lignes, problemes = lp.verifier(cat, lambda u: lp.repond(u, delai=5, pause=0))
        self.assertEqual(6, len(lignes))
        self.assertEqual(["b", "e", "f"], [p.split("(")[1].split(")")[0] for p in problemes])

    def test_passager_essaye_de_nouveau_definitif_non(self):
        vus = []
        def une_fois(url, delai):
            vus.append(url)
            return (len(vus) == 3, "x", True) if url.endswith("/lent") else (False, "404", False)
        ancien = lp.repond_une_fois
        lp.repond_une_fois = une_fois
        try:
            self.assertEqual((True, "x"), lp.repond(self.base + "/lent", pause=0))
            self.assertEqual(3, len(vus))
            self.assertEqual((False, "404"), lp.repond(self.base + "/absent", pause=0))
            self.assertEqual(4, len(vus))
        finally:
            lp.repond_une_fois = ancien

    def test_catalogue_du_depot_bien_forme(self):
        # aucune sonde réseau ici : seule la forme du catalogue est lue
        with open(lp.CATALOGUE, encoding="utf-8") as f:
            cat = json.load(f)
        lignes, problemes = lp.verifier(cat, lambda u: (True, "ok"))
        self.assertEqual(len(cat["lists"]), len(lignes))
        self.assertEqual([], problemes)

    def test_rs101_sonde_archive(self):
        h = "a" * 40
        ok, detail = lp.sonde_archive(lambda u: json.dumps({"items": [{"identifier": "x", "btih": h}], "cursor": "c"}))
        self.assertTrue(ok, detail)
        ok, detail = lp.sonde_archive(lambda u: json.dumps({"items": [{"identifier": "x"}]}))
        self.assertFalse(ok)
        self.assertIn("btih", detail)
        ok, _ = lp.sonde_archive(lambda u: "pas du json")
        self.assertFalse(ok)
        refus = lambda u: json.dumps({"error": "bad query"}) if "addeddate" in u else json.dumps({"items": [{"btih": h}]})
        ok, detail = lp.sonde_archive(refus)
        self.assertFalse(ok)
        self.assertIn("addeddate", detail)


if __name__ == "__main__":
    unittest.main()
