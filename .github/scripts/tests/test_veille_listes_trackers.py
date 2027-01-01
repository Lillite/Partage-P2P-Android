"""Tests du robot « Veille des listes de trackers » (cahier BD-20), sans réseau.

Lancer : python3 -m unittest discover -v -s .github/scripts/tests -p test_veille_listes_trackers.py
"""
import importlib.util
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
        lignes, ecartes = V.analyser([{"nom": "a/b", "fichiers": ["f"]}], textes.__getitem__, set(), set(), lambda k: True)
        self.assertEqual((lignes, ecartes), ([], 1))
        texte, utile = V.rapport(lignes, ecartes, 0, 1, True)
        self.assertFalse(utile)
        self.assertNotIn("t.example", texte)
        self.assertNotIn("a/b", texte)

    def test_bd20_un_tracker_deja_au_catalogue_n_est_pas_nouveau(self):
        textes = {"f": "udp://connu.example:6969/announce\nudp://CONNU.example:6969\n"}
        lignes, _ = V.analyser([{"nom": "a/b", "fichiers": ["f"]}], textes.__getitem__, {"udp://connu.example:6969"}, set(), lambda k: True)
        self.assertEqual((lignes[0]["adresses"], lignes[0]["nouvelles"], lignes[0]["vivantes"]), (1, 0, 0))

    def test_bd20_le_nombre_de_sondes_est_borne_et_partage(self):
        appels = []
        textes = {"f": "\n".join("udp://t%d.example:1/announce" % i for i in range(50))}
        depots = [{"nom": "a/%d" % i, "fichiers": ["f"]} for i in range(3)]
        lignes, _ = V.analyser(depots, textes.__getitem__, set(), set(), lambda k: appels.append(k) or True, sondes_max=10)
        self.assertEqual(len(appels), 10)
        self.assertTrue(all(l["vivantes"] == 10 and l["non_testees"] == 40 for l in lignes))

    def test_bd20_une_liste_illisible_ou_hostile_ne_bloque_rien(self):
        def lire(f):
            if f == "casse":
                raise OSError("coupé")
            return "x" * 1000 + "\nudp://ok.example:1/announce"
        lignes, _ = V.analyser([{"nom": "a/b", "fichiers": ["casse", "ok"]}], lire, set(), set(), lambda k: False)
        self.assertEqual(lignes[0]["adresses"], 1)
        with mock.patch.object(V, "fetch", side_effect=ValueError("fichier trop gros")):
            self.assertEqual(V.fichiers_liste({"nom": "a/b", "branche": "main"}, None)[0],
                             "https://raw.githubusercontent.com/a/b/main/" + V.NOMS_COURANTS[0])

    def test_bd20_catalogue_illisible(self):
        sortie = []
        with mock.patch.object(V, "fetch", side_effect=OSError("pas de réseau")), \
                mock.patch("builtins.print", side_effect=lambda t: sortie.append(t)):
            V.main()
        self.assertIn("Catalogue non lu", "\n".join(sortie))


if __name__ == "__main__":
    unittest.main()
