"""Tests de audit_rustsec.py : exigences Cargo et lecture des avis RustSec."""
import importlib.util
import os
import tempfile
import textwrap
import unittest

_spec = importlib.util.spec_from_file_location(
    "audit_rustsec", os.path.join(os.path.dirname(__file__), "..", "audit_rustsec.py"))
a = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(a)


def avis(dossier, paquet, nom, toml, titre="Titre de l'avis"):
    d = os.path.join(dossier, "crates", paquet)
    os.makedirs(d, exist_ok=True)
    with open(os.path.join(d, nom + ".md"), "w", encoding="utf-8") as f:
        f.write("```toml\n" + textwrap.dedent(toml) + "```\n\n# " + titre + "\n\nTexte.\n")


class Exigences(unittest.TestCase):
    def test_comparaisons(self):
        self.assertTrue(a.satisfait("1.4.0", ">= 1.4.0"))
        self.assertFalse(a.satisfait("1.3.9", ">= 1.4.0"))
        self.assertTrue(a.satisfait("1.2.5", ">= 1.2.3, < 1.3"))
        self.assertFalse(a.satisfait("1.3.0", ">= 1.2.3, < 1.3"))

    def test_chapeau(self):
        self.assertTrue(a.satisfait("0.3.9", "^0.3.1"))
        self.assertFalse(a.satisfait("0.4.0", "^0.3.1"))
        self.assertTrue(a.satisfait("1.9.0", "^1.2"))
        self.assertFalse(a.satisfait("2.0.0", "^1.2"))
        self.assertTrue(a.satisfait("0.0.3", "^0.0.3"))
        self.assertFalse(a.satisfait("0.0.4", "^0.0.3"))

    def test_tilde_et_egal(self):
        self.assertTrue(a.satisfait("1.2.9", "~1.2.3"))
        self.assertFalse(a.satisfait("1.3.0", "~1.2.3"))
        self.assertTrue(a.satisfait("1.2.7", "=1.2"))
        self.assertFalse(a.satisfait("1.3.0", "=1.2"))

    def test_suffixes_ignores(self):
        self.assertEqual(a.version("1.2.3-beta.1+build"), (1, 2, 3))
        self.assertEqual(a.version("2"), (2, 0, 0))


class Audit(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.base = os.path.join(self.tmp.name, "db")
        self.lock = os.path.join(self.tmp.name, "Cargo.lock")
        with open(self.lock, "w") as f:
            f.write(textwrap.dedent('''
                version = 4
                [[package]]
                name = "vieux"
                version = "0.3.25"
                source = "registry+https://github.com/rust-lang/crates.io-index"
                [[package]]
                name = "corrige"
                version = "1.5.0"
                source = "registry+https://github.com/rust-lang/crates.io-index"
                [[package]]
                name = "local"
                version = "0.1.0"
            '''))

    def tearDown(self):
        self.tmp.cleanup()

    def test_faille_sans_correctif_trouvee(self):
        avis(self.base, "vieux", "RUSTSEC-2022-0004", '''
            [advisory]
            id = "RUSTSEC-2022-0004"
            package = "vieux"
            [versions]
            patched = []
        ''', "Stack overflow")
        r = a.auditer(self.lock, self.base)
        self.assertEqual([(t["id"], t["genre"], t["titre"]) for t in r], [("RUSTSEC-2022-0004", "faille", "Stack overflow")])

    def test_version_corrigee_ignoree(self):
        avis(self.base, "corrige", "RUSTSEC-2025-0001", '''
            [advisory]
            id = "RUSTSEC-2025-0001"
            package = "corrige"
            [versions]
            patched = [">= 1.4.0"]
        ''')
        self.assertEqual(a.auditer(self.lock, self.base), [])

    def test_version_non_touchee_ignoree(self):
        avis(self.base, "corrige", "RUSTSEC-2025-0002", '''
            [advisory]
            id = "RUSTSEC-2025-0002"
            package = "corrige"
            [versions]
            patched = [">= 2.0.0"]
            unaffected = ["< 1.0.0", ">= 1.5.0, < 2.0.0"]
        ''')
        self.assertEqual(a.auditer(self.lock, self.base), [])

    def test_abandonne_signale_avec_son_genre(self):
        avis(self.base, "vieux", "RUSTSEC-2025-0025", '''
            [advisory]
            id = "RUSTSEC-2025-0025"
            package = "vieux"
            informational = "unmaintained"
            [versions]
            patched = []
        ''')
        self.assertEqual([t["genre"] for t in a.auditer(self.lock, self.base)], ["unmaintained"])

    def test_avis_retire_ignore(self):
        avis(self.base, "vieux", "RUSTSEC-2020-0001", '''
            [advisory]
            id = "RUSTSEC-2020-0001"
            package = "vieux"
            withdrawn = "2021-01-01"
            [versions]
            patched = []
        ''')
        self.assertEqual(a.auditer(self.lock, self.base), [])

    def test_paquet_local_jamais_audite(self):
        avis(self.base, "local", "RUSTSEC-2024-0001", '''
            [advisory]
            id = "RUSTSEC-2024-0001"
            package = "local"
            [versions]
            patched = []
        ''')
        self.assertEqual(a.auditer(self.lock, self.base), [])


class DepotReel(unittest.TestCase):
    def test_le_cargo_lock_du_depot_se_lit(self):
        racine = os.path.join(os.path.dirname(__file__), "..", "..", "..")
        with tempfile.TemporaryDirectory() as vide:
            self.assertEqual(a.auditer(os.path.join(racine, "native", "tunnels", "Cargo.lock"), vide), [])


if __name__ == "__main__":
    unittest.main()
