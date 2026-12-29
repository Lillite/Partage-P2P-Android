"""Tests de veille_caisses.py : dépendances directes, index de crates.io, versions en retard."""
import contextlib
import importlib.util
import io
import json
import os
import shutil
import tempfile
import textwrap
import unittest

_spec = importlib.util.spec_from_file_location(
    "veille_caisses", os.path.join(os.path.dirname(__file__), "..", "veille_caisses.py"))
v = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(v)


def ecrire(chemin, texte):
    os.makedirs(os.path.dirname(chemin), exist_ok=True)
    with open(chemin, "w", encoding="utf-8") as f:
        f.write(textwrap.dedent(texte))


def index(dossier, nom, versions):
    """versions : [(numéro, retirée)]."""
    lignes = [json.dumps({"name": nom, "vers": n, "yanked": y}) for n, y in versions]
    ecrire(os.path.join(dossier, v.chemin_index(nom)), "\n".join(lignes) + "\n")


class CheminsDeLIndex(unittest.TestCase):
    def test_regle_des_prefixes(self):
        self.assertEqual("1/a", v.chemin_index("a"))
        self.assertEqual("2/io", v.chemin_index("io"))
        self.assertEqual("3/j/jni", v.chemin_index("jni"))
        self.assertEqual("to/ki/tokio", v.chemin_index("tokio"))
        self.assertEqual("ar/c-/arc-swap", v.chemin_index("Arc-Swap"))


class Veille(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.d)
        self.idx = os.path.join(self.d, "index")
        ecrire(os.path.join(self.d, "a", "Cargo.toml"), """\
            [package]
            name = "a"
            [dependencies]
            moteur = { path = "../moteur" }
            depot = { git = "https://example.invalid/depot" }
            jni = "0.22.5"
            tokio = { version = "1.43.0", features = ["full"] }
            renommee = { package = "vraie-caisse", version = "2" }
            privee = { version = "1", registry = "autre" }
            [build-dependencies]
            outil = "1"
            [target.'cfg(unix)'.dependencies]
            unixienne = "0.3"
            [dev-dependencies]
            pour-tests = "1"
            """)
        ecrire(os.path.join(self.d, "b", "Cargo.toml"), """\
            [package]
            name = "b"
            [dependencies]
            tokio = "1"
            num-traits = "0.2"
            libre = "*"
            [dev-dependencies]
            jamais-verrouillee = "1"
            """)
        ecrire(os.path.join(self.d, "Cargo.lock"), """\
            version = 4
            [[package]]
            name = "a"
            version = "0.1.0"
            [[package]]
            name = "jni"
            version = "0.22.5"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "tokio"
            version = "1.55.0"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "vraie-caisse"
            version = "2.1.0"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "outil"
            version = "1.0.0"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "unixienne"
            version = "0.3.0"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "pour-tests"
            version = "1.0.0"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "libre"
            version = "4.0.0"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "num-traits"
            version = "0.1.43"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            [[package]]
            name = "num-traits"
            version = "0.2.19"
            source = "registry+https://github.com/rust-lang/crates.io-index"
            """)
        index(self.idx, "jni", [("0.21.1", False), ("0.22.5", False), ("0.23.0-rc.1", False)])
        index(self.idx, "tokio", [("1.55.0", False), ("1.55.1", False), ("1.56.0", True)])
        index(self.idx, "vraie-caisse", [("2.1.0", False), ("3.0.0", False)])
        index(self.idx, "outil", [("1.0.0", False)])
        index(self.idx, "num-traits", [("0.1.43", False), ("0.2.19", False)])
        # la dernière est retirée, mais une plus ancienne reste plus récente que la nôtre
        index(self.idx, "unixienne", [("0.3.0", False), ("0.3.4", False), ("0.4.0", True)])
        index(self.idx, "pour-tests", [("1.0.0", False)])
        index(self.idx, "libre", [("4.0.0", False), ("5.0.0", False)])

    def resultat(self):
        tomls = [os.path.join(self.d, "a", "Cargo.toml"), os.path.join(self.d, "b", "Cargo.toml")]
        return {l["caisse"]: l for l in v.en_retard(os.path.join(self.d, "Cargo.lock"), tomls, self.idx)}

    def test_seules_les_caisses_en_retard(self):
        r = self.resultat()
        self.assertEqual({"tokio", "vraie-caisse", "unixienne", "libre"}, set(r))
        self.assertEqual(("0.3.0", "0.3.4"), (r["unixienne"]["nous"], r["unixienne"]["derniere"]))
        self.assertEqual(("4.0.0", "5.0.0"), (r["libre"]["nous"], r["libre"]["derniere"]))
        # une version retirée n'est pas proposée, une préversion non plus
        self.assertEqual(("1.55.0", "1.55.1"), (r["tokio"]["nous"], r["tokio"]["derniere"]))
        # le nom de la caisse, pas celui de la clé, et même hors de l'exigence (montée majeure)
        self.assertEqual(("2.1.0", "3.0.0"), (r["vraie-caisse"]["nous"], r["vraie-caisse"]["derniere"]))

    def test_chemins_et_depots_ignores_et_plus_recente_verrouillee(self):
        r = self.resultat()
        self.assertNotIn("moteur", r)
        self.assertNotIn("depot", r)
        self.assertNotIn("privee", r)  # autre registre que crates.io
        # dépendances de test : celles du paquet du Cargo.lock comptent, pas celles d'un paquet branché
        self.assertNotIn("jamais-verrouillee", r)
        # tokio, dans les deux fichiers : une seule ligne, celle du premier
        self.assertTrue(r["tokio"]["fichier"].endswith(os.path.join("a", "Cargo.toml")))
        # deux versions verrouillées : celle de notre exigence (0.2) compte
        self.assertNotIn("num-traits", r)

    def test_exigence_ancienne_signalee_meme_si_une_autre_caisse_tire_la_recente(self):
        ecrire(os.path.join(self.d, "b", "Cargo.toml"), """\
            [dependencies]
            num-traits = "0.1"
            """)
        r = self.resultat()
        self.assertEqual(("0.1.43", "0.2.19"), (r["num-traits"]["nous"], r["num-traits"]["derniere"]))

    def test_caisse_absente_du_verrou_signalee(self):
        ecrire(os.path.join(self.d, "b", "Cargo.toml"), """\
            [dependencies]
            oubliee = "1"
            """)
        r = self.resultat()
        self.assertEqual("absente de Cargo.lock", r["oubliee"]["erreur"])

    def test_main_index_illisible_et_sortie(self):
        lock = os.path.join(self.d, "Cargo.lock")
        tomls = [os.path.join(self.d, "a", "Cargo.toml"), os.path.join(self.d, "b", "Cargo.toml")]
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, v.main([lock, *tomls, "--index", self.idx]))
        caisses = sorted(json.loads(l)["caisse"] for l in out.getvalue().splitlines())
        self.assertEqual(["libre", "tokio", "unixienne", "vraie-caisse"], caisses)
        # index injoignable : code 3 (passager), rien d'écrit à moitié
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(v.INDEX_ILLISIBLE, v.main([lock, *tomls, "--index", "http://127.0.0.1:9"]))
        self.assertEqual("", out.getvalue())
        # une vraie erreur (fichier manquant) n'est pas déguisée en panne passagère
        with self.assertRaises(FileNotFoundError):
            v.main([lock, os.path.join(self.d, "absent.toml"), "--index", self.idx])

    def test_vrais_fichiers_du_depot_lisibles(self):
        racine = os.path.join(os.path.dirname(__file__), "..", "..", "..")
        t = v.directes(os.path.join(racine, "native", "tunnels", "Cargo.toml"))
        self.assertIn("jni", t)
        self.assertNotIn("ipv8-rust-tunnels", t)
        # chaque exigence de nos deux fichiers trouve sa version dans Cargo.lock (index factice : vide)
        tomls = [os.path.join(racine, "native", "tunnels", "Cargo.toml"), os.path.join(racine, "native", "bencode", "Cargo.toml")]
        vides = os.path.join(self.d, "vide")
        for toml in tomls:
            for nom in v.directes(toml):
                index(vides, nom, [])
        lignes = list(v.en_retard(os.path.join(racine, "native", "tunnels", "Cargo.lock"), tomls, vides))
        self.assertEqual([], [l for l in lignes if "erreur" in l])


if __name__ == "__main__":
    unittest.main()
