import importlib.util
import pathlib
import tempfile
import unittest

ici = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("vtj", ici.parent / "verifier-tests-joues.py")
vtj = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vtj)


def rapport(d, nom, tests, ignores):
    pathlib.Path(d, f"TEST-{nom}.xml").write_text(
        f'<testsuite name="{nom}" tests="{tests}" skipped="{ignores}" failures="0" errors="0"/>', encoding="utf-8")


class TestsJoues(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name

    def tearDown(self):
        self.t.cleanup()

    def test_tous_joues(self):
        rapport(self.d, "a.rd.DnsTest", 4, 0)
        rapport(self.d, "a.AutreTest", 3, 3)
        self.assertEqual(vtj.principal([self.d, "a.rd.*"]), 0)

    def test_un_ignore_fait_echouer(self):
        rapport(self.d, "a.rd.DnsTest", 4, 1)
        self.assertEqual(vtj.principal([self.d, "a.rd.*"]), 1)

    def test_aucun_test_fait_echouer(self):
        rapport(self.d, "a.AutreTest", 3, 0)
        self.assertEqual(vtj.principal([self.d, "a.rd.*"]), 1)

    def test_une_classe_qui_ne_tourne_plus_fait_echouer(self):
        rapport(self.d, "a.rd.DnsTest", 4, 0)
        with tempfile.TemporaryDirectory() as src:
            pathlib.Path(src, "DnsTest.kt").write_text("", encoding="utf-8")
            pathlib.Path(src, "LaboRd.kt").write_text("", encoding="utf-8")  # pas une classe de tests
            self.assertEqual(vtj.principal([self.d, "a.rd.*", "--sources", src]), 0)
            pathlib.Path(src, "PortailTest.kt").write_text("", encoding="utf-8")
            self.assertEqual(vtj.principal([self.d, "a.rd.*", "--sources", src]), 1)

    def test_dossier_des_sources_absent(self):
        rapport(self.d, "a.rd.DnsTest", 4, 0)
        self.assertEqual(vtj.principal([self.d, "a.rd.*", "--sources", self.d + "/absent"]), 2)


if __name__ == "__main__":
    unittest.main()
