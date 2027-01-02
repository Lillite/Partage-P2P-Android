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

    def test_appel_faux(self):
        self.assertEqual(vp.principal([self.d]), 2)


if __name__ == "__main__":
    unittest.main()
