import importlib.util
import os
import pathlib
import tempfile
import unittest

ici = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("vp", ici.parent / "verifier-parties.py")
vp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vp)

CLASSES = ["a.UnTest", "a.DeuxTest", "a.TroisTest", "a.Aide"]


def ecrire(racine, module, i, n, gardees, vues=CLASSES, tache="testDebugUnitTest", dossier=None):
    d = pathlib.Path(racine, dossier or f"part-{module.strip(':')}-{i}", "x", "build", "parties")
    d.mkdir(parents=True, exist_ok=True)
    (d / f"{tache}.txt").write_text(f"# partie {module}:{i}/{n}\n" + "".join(f"= {c}\n" for c in vues)
                                    + "".join(f"+ {c}\n" for c in gardees), encoding="utf-8")


class VerifierParties(unittest.TestCase):
    def lancer(self, attendus=":m=2"):
        return vp.principal([self.d, "--attendus", attendus])

    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name

    def tearDown(self):
        self.t.cleanup()

    def test_tout_couvert_une_fois(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(), 0)

    def test_classe_oubliee(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(), 1)

    def test_classe_lancee_deux_fois(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide", "a.DeuxTest"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(), 1)

    def test_part_manquante(self):
        ecrire(self.d, ":m", 1, 2, CLASSES)
        self.assertEqual(self.lancer(), 1)

    def test_module_attendu_absent(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(":m=2,:autre=3"), 1)

    def test_parts_qui_n_ont_pas_vu_les_memes_classes(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest"], vues=["a.UnTest"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest", "a.Aide"])
        self.assertEqual(self.lancer(), 1)

    def test_mauvais_nombre_de_parts(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(":m=3"), 1)

    def test_meme_part_deux_fois(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide"])
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide"], dossier="copie")
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(), 1)

    def test_classe_gardee_sans_etre_vue(self):
        ecrire(self.d, ":m", 1, 2, ["a.UnTest", "a.Aide", "a.Inconnue"])
        ecrire(self.d, ":m", 2, 2, ["a.DeuxTest", "a.TroisTest"])
        self.assertEqual(self.lancer(), 1)

    def test_disposition_des_artefacts_telecharges(self):
        # Comme download-artifact avec un motif : <artefact>/<module>/build/parties/<tâche>.txt
        ecrire(self.d, ":net-ed2k", 1, 2, ["a.UnTest", "a.Aide"], dossier="parties-net-ed2k-1")
        ecrire(self.d, ":net-ed2k", 2, 2, ["a.DeuxTest", "a.TroisTest"], dossier="parties-net-ed2k-2")
        self.assertEqual(self.lancer(":net-ed2k=2"), 0)

    def test_liste_a_la_racine_de_l_artefact_n_est_pas_comptee(self):
        # Ancienne erreur : un dossier seul envoyé sans son chemin ; la part doit manquer, bruyamment.
        d = pathlib.Path(self.d, "parties-m-1")
        d.mkdir()
        (d / "testDebugUnitTest.txt").write_text("# partie :m:1/1\n= a.UnTest\n+ a.UnTest\n", encoding="utf-8")
        self.assertEqual(self.lancer(":m=2"), 1)

    def test_appel_faux(self):
        self.assertEqual(vp.principal([self.d]), 2)


if __name__ == "__main__":
    unittest.main()
