"""Tests de la sonde des sites publics (RS-159, RS-162, RS-164, RS-165, RS-166), sans réseau."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import sites_publics as sp  # noqa: E402

SITE = {"id": "exemple", "nom": "Exemple", "langue": "fr-FR", "lien": "https://exemple.org/", "adulte": False}
PAGE = '<a href="magnet:?xt=urn:btih:' + "a" * 40 + '">film</a>'


def faux(reponses):
    appels = []

    def lire(url):
        appels.append(url)
        return reponses[min(len(appels), len(reponses)) - 1]
    return lire, appels


class Sonde(unittest.TestCase):
    def test_rs159_un_site_vivant_rapide_et_sur_est_conseille(self):
        lire, appels = faux([(200, PAGE, "https://exemple.org/", 900)])
        v = sp.sonder(SITE, lire=lire, dormir=lambda s: None)
        self.assertTrue(v["vivant"] and v["conseille"])
        self.assertEqual(900, v["ms"])
        # RS-165 : trois demandes au plus par semaine
        self.assertEqual(3, len(appels))

    def test_rs159_lent_ou_souvent_en_echec_n_est_pas_conseille(self):
        lent, _ = faux([(200, PAGE, SITE["lien"], 9000)])
        self.assertFalse(sp.sonder(SITE, lire=lent, dormir=lambda s: None)["conseille"])
        instable, _ = faux([(200, PAGE, SITE["lien"], 500), (0, "", SITE["lien"], 20000), (503, "", SITE["lien"], 100)])
        v = sp.sonder(SITE, lire=instable, dormir=lambda s: None)
        self.assertTrue(v["vivant"])
        self.assertEqual(2, v["echecs"])
        self.assertFalse(v["conseille"])
        adulte, _ = faux([(200, PAGE, SITE["lien"], 500)])
        self.assertFalse(sp.sonder(dict(SITE, adulte=True), lire=adulte, dormir=lambda s: None)["conseille"])

    def test_rs164_les_signes_d_une_fausse_copie(self):
        ailleurs, _ = faux([(200, PAGE, "https://arnaque.example/", 500)])
        self.assertEqual(["redirection"], sp.sonder(SITE, lire=ailleurs, dormir=lambda s: None)["copie"])
        programme, _ = faux([(200, PAGE + '<a href="/setup.exe">', SITE["lien"], 500)])
        self.assertIn("programme", sp.sonder(SITE, lire=programme, dormir=lambda s: None)["copie"])
        vide, _ = faux([(200, "<html>bienvenue</html>", SITE["lien"], 500)])
        v = sp.sonder(SITE, lire=vide, dormir=lambda s: None)
        self.assertEqual(["sans-liens"], v["copie"])
        self.assertFalse(v["conseille"])
        # un sous-domaine du même site n'est pas une redirection
        www, _ = faux([(200, PAGE, "https://www.exemple.org/accueil", 500)])
        self.assertEqual([], sp.sonder(SITE, lire=www, dormir=lambda s: None)["copie"])

    def test_rs166_un_defi_anti_robots_n_est_jamais_contourne(self):
        lire, appels = faux([(403, "<title>Just a moment...</title>", SITE["lien"], 300)])
        v = sp.sonder(SITE, lire=lire, dormir=lambda s: None)
        self.assertTrue(v["navigateur"])
        self.assertFalse(v["vivant"] or v["conseille"])
        self.assertEqual(1, len(appels))

    def test_rs162_sites_publics_de_la_liste(self):
        index = [
            {"id": "a", "name": "A", "type": "public", "language": "ru-RU", "links": ["https://a.example/"]},
            {"id": "b", "name": "B", "type": "private", "links": ["https://b.example/"]},
            {"id": "c", "name": "C XXX", "type": "public", "links": ["https://c.example/"]},
            {"id": "d", "name": "D", "type": "public", "links": []},
        ]
        sites = sp.sites_publics(index)
        self.assertEqual(["a", "c"], [s["id"] for s in sites])
        self.assertTrue(sites[1]["adulte"])

    def test_rs162_forme_et_sites_morts_depuis(self):
        bon = {"version": 1, "date": "2027-01-04", "sites": {"a": {"vivant": True, "conseille": True, "copie": [], "echecs": 0}}}
        self.assertEqual([], sp.verifier_forme(bon))
        mauvais = {"version": 1, "sites": {"a": {"vivant": False, "conseille": True, "copie": [], "echecs": 3}}}
        self.assertTrue(sp.verifier_forme(mauvais))
        maintenant = {"sites": {"a": {"vivant": False}}}
        self.assertEqual(["a"], sp.morts_depuis(bon, maintenant))
        self.assertEqual([], sp.morts_depuis(None, maintenant))
        self.assertIn("Sites essayés : 1", sp.rapport(bon))


if __name__ == "__main__":
    unittest.main()
