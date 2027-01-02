"""Tests du relevé des pages de sites (RS-151 à RS-156, RS-160), sans réseau."""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import capturer_sites as cs  # noqa: E402


class Releve(unittest.TestCase):
    def test_la_liste_du_depot_est_bien_formee(self):
        chemin = os.path.join(os.path.dirname(__file__), "..", "capture", "sites.tsv")
        with open(chemin, encoding="utf-8") as f:
            self.assertTrue(cs.lignes(f.read()))
        with self.assertRaises(ValueError):
            cs.lignes("site\thttp://sans-chiffrement.example/")

    def test_details_du_meme_site_deux_au_plus(self):
        page = '<a href="/torrent/1">a</a><a href="/torrent/2">b</a><a href="/torrent/3">c</a><a href="https://autre.example/torrent/9">x</a>'
        self.assertEqual(
            ["https://s.example/torrent/1", "https://s.example/torrent/2"],
            cs.details(page, "https://s.example/search?q=x", "/torrent/"),
        )
        self.assertEqual([], cs.details(page, "https://s.example/", None))

    def test_une_demande_a_la_fois_et_aucun_defi_suivi(self):
        pages = {
            "https://s.example/r": (200, b'<a href="/torrent/1">a</a>', "https://s.example/r"),
            "https://s.example/torrent/1": (200, b"magnet", "https://s.example/torrent/1"),
            "https://d.example/r": (403, b"<title>Just a moment...</title><a href='/torrent/5'>", "https://d.example/r"),
        }
        appels, pauses = [], []

        def lire(url):
            appels.append(url)
            return pages[url]
        with tempfile.TemporaryDirectory() as d:
            index = cs.relever([("s", "https://s.example/r", "/torrent/"), ("d", "https://d.example/r", "/torrent/")], d, lire=lire, dormir=pauses.append)
            self.assertTrue(os.path.isfile(os.path.join(d, "index.tsv")))
        self.assertEqual(["https://s.example/r", "https://s.example/torrent/1", "https://d.example/r"], appels)
        self.assertEqual([cs.PAUSE, cs.PAUSE], pauses)
        self.assertEqual("défi", index[-1][5])


if __name__ == "__main__":
    unittest.main()
