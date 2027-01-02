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


if __name__ == "__main__":
    unittest.main()
