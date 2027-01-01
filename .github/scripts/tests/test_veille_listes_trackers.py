"""Tests du robot « Veille des listes de trackers » (cahier BD-20), sans réseau.

Lancer : python3 -m unittest discover -v -s .github/scripts/tests -p test_veille_listes_trackers.py
"""
import http.client
import importlib.util
import os
import urllib.error
import pathlib
import unittest
from unittest import mock

ICI = pathlib.Path(__file__).resolve().parent
SCRIPTS = ICI.parent
DEPOT = SCRIPTS.parent.parent

spec = importlib.util.spec_from_file_location("veille_listes_trackers", SCRIPTS / "veille_listes_trackers.py")
V = importlib.util.module_from_spec(spec)
spec.loader.exec_module(V)


class VeilleListesTrackers(unittest.TestCase):
    def test_bd20_auto_test(self):
        V.selftest()

    def test_bd20_robot_hebdomadaire_dans_le_verdict(self):
        wf = (DEPOT / ".github/workflows/veille-listes-trackers.yml").read_text(encoding="utf-8")
        self.assertIn("cron: '41 5 * * 3'", wf)
        self.assertIn("issues: write", wf)
        verdict = (DEPOT / ".github/workflows/verdict.yml").read_text(encoding="utf-8")
        self.assertIn("- Veille des listes de trackers", verdict)

    def test_bd20_les_listes_deja_lues_sont_reconnues(self):
        connus = V.depots_connus((DEPOT / "core/src/main/kotlin/fr/lillite/partage/core/trackers/TrackerSources.kt").read_text(encoding="utf-8"))
        for d in ("ngosang/trackerslist", "xiu2/trackerslistcollection", "adysec/tracker"):
            self.assertIn(d, connus)

    def test_bd20_les_domaines_prives_du_depot_sont_lus(self):
        prives = V.domaines_prives((DEPOT / "core/src/main/resources/fr/lillite/partage/core/trackers-prives.txt").read_text(encoding="utf-8"))
        self.assertGreater(len(prives), 100)
        self.assertFalse(any(d.startswith("#") for d in prives))

    def test_bd20_une_liste_a_cle_personnelle_est_ecartee_sans_etre_recopiee(self):
        textes = {"f": "udp://nouveau.example:1/announce\nhttp://t.example/announce?passkey=0123456789abcdef0123\n"}
        lignes, ecartes, _ = V.analyser([{"nom": "a/b", "fichiers": ["f"]}], textes.__getitem__, set(), set(), lambda k: True)
        self.assertEqual((lignes, ecartes), ([], 1))
        texte, utile = V.rapport(lignes, ecartes, 0, 1, True)
        self.assertFalse(utile)
        self.assertNotIn("t.example", texte)
        self.assertNotIn("a/b", texte)

    def test_bd20_un_tracker_deja_au_catalogue_n_est_pas_nouveau(self):
        textes = {"f": "udp://connu.example:6969/announce\nudp://CONNU.example:6969\n"}
        lignes, _, _ = V.analyser([{"nom": "a/b", "fichiers": ["f"]}], textes.__getitem__, {"udp://connu.example:6969"}, set(), lambda k: True)
        self.assertEqual((lignes[0]["adresses"], lignes[0]["nouvelles"], lignes[0]["vivantes"]), (1, 0, 0))

    def test_bd20_le_nombre_de_sondes_est_borne_et_partage(self):
        appels = []
        textes = {"f": "\n".join("udp://t%d.example:1/announce" % i for i in range(50))}
        depots = [{"nom": "a/%d" % i, "fichiers": ["f"]} for i in range(3)]
        lignes, _, _ = V.analyser(depots, textes.__getitem__, set(), set(), lambda k: appels.append(k) or True, sondes_max=10)
        self.assertEqual(len(appels), 10)
        self.assertTrue(all(l["vivantes"] == 10 and l["non_testees"] == 40 for l in lignes))
        self.assertEqual(len(set(appels)), 10)

    def test_bd20_une_liste_illisible_ou_hostile_ne_bloque_rien(self):
        def lire(f):
            if f == "casse":
                raise OSError("coupé")
            return "x" * 1000 + "\nudp://ok.example:1/announce"
        lignes, _, partiels = V.analyser([{"nom": "a/b", "fichiers": ["casse", "ok"]}], lire, set(), set(), lambda k: False)
        self.assertEqual((lignes, partiels), ([], 1))
        with mock.patch.object(V, "fetch", side_effect=ValueError("fichier trop gros")):
            self.assertEqual(V.fichiers_liste({"nom": "a/b", "branche": "main"}, None)[0],
                             "https://raw.githubusercontent.com/a/b/main/" + V.NOMS_COURANTS[0])

    def test_bd20_catalogue_illisible(self):
        sortie = []
        with mock.patch.object(V, "fetch", side_effect=OSError("pas de réseau")), \
                mock.patch.dict(os.environ, {"GITHUB_OUTPUT": ""}), \
                mock.patch("builtins.print", side_effect=lambda t: sortie.append(t)):
            V.main()
        self.assertIn("Catalogue non lu", "\n".join(sortie))

    def test_bd20_une_adresse_mal_formee_ecarte_la_liste_sans_planter(self):
        textes = {"f": "udp://ok.example:1/announce\nhttp://[abc/announce\n"}
        lignes, ecartes, _ = V.analyser([{"nom": "a/b", "fichiers": ["f"]}], textes.__getitem__, set(), set(), lambda k: True)
        self.assertEqual((lignes, ecartes), ([], 1))

    def test_bd20_une_cle_apres_un_point_virgule_est_vue(self):
        textes = {"f": "http://t.example/announce?x=1;passkey=0123456789abcdef0123\nudp://ok.example:1/announce\n"}
        _, ecartes, _ = V.analyser([{"nom": "a/b", "fichiers": ["f"]}], textes.__getitem__, set(), set(), lambda k: True)
        self.assertEqual(ecartes, 1)

    def test_bd20_un_depot_lu_en_partie_n_est_pas_nomme(self):
        def lire(f):
            if f == "casse":
                raise http.client.IncompleteRead(b"")
            return "udp://ok.example:1/announce\n"
        lignes, ecartes, partiels = V.analyser([{"nom": "a/b", "fichiers": ["ok", "casse"]},
                                                {"nom": "a/c", "fichiers": ["ok"], "partiel": True}], lire, set(), set(), lambda k: True)
        self.assertEqual((lignes, ecartes, partiels), ([], 0, 2))
        texte, _ = V.rapport(lignes, ecartes, 0, 2, True, partiels)
        self.assertIn("2 dépôts n'ont pas pu être lus en entier", texte)
        self.assertNotIn("a/b", texte)

    def test_bd20_un_nom_devine_absent_ne_rend_pas_le_depot_partiel(self):
        def lire(f):
            if f == "absent":
                raise urllib.error.HTTPError(f, 404, "absent", {}, None)
            return "udp://ok.example:1/announce\n"
        lignes, _, partiels = V.analyser([{"nom": "a/b", "fichiers": ["ok", "absent"], "devines": True}], lire, set(), set(), lambda k: True)
        self.assertEqual((len(lignes), partiels), (1, 0))

    def test_bd20_meme_identite_que_le_catalogue(self):
        self.assertEqual(V.cle("udp://[2001:db8:0:0::1]:1/announce"), "udp://[2001:db8::1]:1")
        self.assertEqual(V.cle("udp://bücher.example:1"), "udp://xn--bcher-kva.example:1")
        self.assertIsNone(V.cle("http://t.example/announce?x=1"))
        self.assertIsNone(V.cle("udp://localhost:1"))
        self.assertIsNone(V.cle("http://abc.i2p/a"))
        self.assertIsNone(V.cle("udp://[200:1::2]:1"))
        self.assertIsNone(V.cle("http://t.example/" + "a" * 300))

    def test_bd20_une_sonde_qui_casse_ne_casse_pas_le_rapport(self):
        def sonder(k):
            raise http.client.BadStatusLine("x")
        self.assertEqual(V.sonder_en_parallele(["a", "b"], sonder), {"a": False, "b": False})
        with mock.patch.object(V, "sonde_http", side_effect=http.client.IncompleteRead(b"")):
            self.assertFalse(V.vivant("http://t.example:80/announce"))

    def test_bd20_echeance_globale_des_sondes(self):
        import threading
        stop = threading.Event()
        res = V.sonder_en_parallele(["a", "b", "c"], lambda k: stop.wait(5) or True, fils=2, echeance_s=0.2)
        stop.set()
        self.assertEqual(res, {"a": None, "b": None, "c": None})

    def test_bd20_aucune_sonde_vers_une_adresse_reservee(self):
        for ip in ("127.0.0.1", "10.0.0.5", "169.254.169.254", "::1"):
            fam = V.socket.AF_INET6 if ":" in ip else V.socket.AF_INET
            with mock.patch.object(V.socket, "getaddrinfo", return_value=[(fam, 2, 17, "", (ip, 1))]), \
                    mock.patch.object(V.socket, "socket") as s:
                self.assertFalse(V.sonde_udp("udp://t.example:1"))
                self.assertFalse(V.sonde_http("http://t.example:1/announce"))
                s.assert_not_called()


if __name__ == "__main__":
    unittest.main()
