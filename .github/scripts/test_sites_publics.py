"""Tests de la sonde des sites publics (RS-159, RS-162, RS-164, RS-165, RS-166), sans réseau."""
import pathlib
import re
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

    def test_rs162_les_sites_lus_par_l_appli_sont_sondes_aussi(self):
        sites = sp.avec_sites_appli(sp.sites_publics([{"id": "tamilmv", "name": "T", "type": "public", "links": ["https://a.example/"]}]))
        self.assertEqual(len(sp.SITES_APPLI), len(sites))
        self.assertEqual("https://a.example/", sites[0]["lien"])
        dossier = pathlib.Path(__file__).parents[2] / "search/src/main/kotlin/fr/lillite/partage/search/trackers"
        code = "".join((dossier / f).read_text(encoding="utf-8") for f in ("PublicSites.kt", "OfficialSites.kt"))
        for s in sp.SITES_APPLI:
            self.assertIn(f'id = "{s["id"]}"', code)
            self.assertIn(f'listOf("{s["links"][0]}")', code)
        self.assertEqual(len(sp.SITES_APPLI), code.count(" : PublicSite() {"))

    def test_rs223_les_sites_ouverts_par_l_utilisateur_ne_sont_jamais_sondes(self):
        pages = pathlib.Path(__file__).parents[2] / "search/src/main/kotlin/fr/lillite/partage/search/trackers/SearchPages.kt"
        ids = re.findall(r'SearchPage\("([a-z]+)", "[^"]+", "[^"]+", "([^"]+)"', pages.read_text(encoding="utf-8"))
        self.assertEqual(sorted(sp.JAMAIS_SONDES), sorted(i for i, _ in ids))
        for i, lien in ids:
            self.assertEqual([], sp.sites_publics([{"id": i, "type": "public", "links": ["https://x.example/"]}]))
            self.assertEqual([], sp.sites_publics([{"id": "autre", "type": "public", "links": [lien]}]))
        self.assertEqual(1, len(sp.sites_publics([{"id": "nextorrent", "type": "public", "links": ["https://next.to/"]}])))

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
        # un défi anti-robots n'est pas une mort : aucun ticket pour ça
        self.assertEqual([], sp.morts_depuis(bon, {"sites": {"a": {"vivant": False, "navigateur": True}}}))
        self.assertIn("Sites essayés : 1", sp.rapport(bon))


    def test_rs164_demenagement_et_domaines_a_deux_niveaux(self):
        # vers une autre adresse de la définition : un déménagement, pas une copie
        site = dict(SITE, liens=["https://exemple.org/", "https://exemple.net/"])
        neuf, _ = faux([(200, PAGE, "https://exemple.net/", 500)])
        self.assertEqual([], sp.sonder(site, lire=neuf, dormir=lambda s: None)["copie"])
        self.assertNotEqual(sp.domaine("https://a.co.uk/"), sp.domaine("https://arnaque.co.uk/"))
        self.assertEqual("exemple.com.br", sp.domaine("https://www.exemple.com.br/x"))
        # l'appli Android officielle d'un site n'est pas un programme suspect
        apk, _ = faux([(200, PAGE + '<a href="/appli.apk">', SITE["lien"], 500)])
        self.assertEqual([], sp.sonder(SITE, lire=apk, dormir=lambda s: None)["copie"])

    def test_rs159_noms_pour_adultes_colles(self):
        for nom in ("PornoLab", "XXXClub", "pornrips", "Sukebei"):
            self.assertTrue(sp.ADULTE.search(nom), nom)
        self.assertFalse(sp.ADULTE.search("Sussex Archive"))

    def test_rs162_releve_aberrant_non_publie(self):
        def v(vivant=True, copie=()):
            return {"vivant": vivant, "copie": list(copie)}
        bon = {"sites": {str(i): v() for i in range(10)}}
        self.assertIsNone(sp.aberrant(bon))
        portail = {"sites": {str(i): v(copie=["sans-liens"]) for i in range(10)}}
        self.assertIn("signe de copie", sp.aberrant(portail))
        panne = {"sites": {str(i): v(vivant=i < 2) for i in range(10)}}
        self.assertIn("vivants", sp.aberrant(panne))
        self.assertIn("aucun", sp.aberrant({"sites": {}}))
        moitie = {"sites": {str(i): v(vivant=i < 4) for i in range(10)}}
        self.assertIn("semaine passée", sp.aberrant(moitie, bon))

    def test_rs162_tous_les_sites_en_meme_temps_bornes(self):
        sites = [dict(SITE, id=f"s{i}") for i in range(5)]

        def sonder(s):
            if s["id"] == "s3":
                import time
                time.sleep(2)
            return {"vivant": True, "id": s["id"]}
        out = sp.sonder_tous(sites, sonder=sonder, en_meme_temps=5, duree_max=1)
        self.assertEqual(5, len(out))
        # pas fini à temps : muet
        self.assertFalse(out["s3"]["vivant"])
        self.assertTrue(out["s0"]["vivant"])


if __name__ == "__main__":
    unittest.main()
