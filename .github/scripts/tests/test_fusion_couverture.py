import importlib.util
import pathlib
import tempfile
import types
import unittest

ici = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("fc", ici.parent / "fusion-couverture.py")
fc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fc)


class FusionCouverture(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.a = pathlib.Path(self.t.name, "artefacts")
        self.r = pathlib.Path(self.t.name, "depot")
        for art, mod in [("p-ed2k-1", "net-ed2k"), ("p-ed2k-2", "net-ed2k"), ("reste", "core"), ("reste", "net-ed2k")]:
            d = self.a / art / mod / "build" / "kover" / "bin-reports"
            d.mkdir(parents=True, exist_ok=True)
            (d / "testDebugUnitTest.ic").write_bytes(art.encode())
        self.appels = []

    def tearDown(self):
        self.t.cleanup()

    def faux(self, cmd):
        self.appels.append(cmd)
        pathlib.Path(cmd[-1]).write_bytes(b"fusion")
        return types.SimpleNamespace(returncode=0)

    def test_chaque_chemin_fusionne_toutes_ses_copies(self):
        self.assertEqual(fc.fusionner(self.a, self.r, "k.jar", self.faux), 0)
        cibles = {pathlib.Path(c[-1]).relative_to(self.r).as_posix(): len(c) - 6 for c in self.appels}
        self.assertEqual(cibles, {"net-ed2k/build/kover/bin-reports/testDebugUnitTest.ic": 3,
                                  "core/build/kover/bin-reports/testDebugUnitTest.ic": 1})
        self.assertTrue((self.r / "net-ed2k/build/kover/bin-reports/testDebugUnitTest.ic").is_file())

    def test_rien_trouve_est_une_erreur(self):
        self.assertEqual(fc.fusionner(pathlib.Path(self.t.name, "vide"), self.r, "k.jar", self.faux), 1)

    def test_echec_de_kover_cli(self):
        self.assertEqual(fc.fusionner(self.a, self.r, "k.jar", lambda c: types.SimpleNamespace(returncode=1)), 1)


if __name__ == "__main__":
    unittest.main()
