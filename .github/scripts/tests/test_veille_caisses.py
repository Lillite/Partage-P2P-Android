"""Tests de veille_caisses.py : dépendances directes, index de crates.io, versions en retard."""
import importlib.util
import json
import os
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
            [build-dependencies]
            outil = "1"
            """)
        ecrire(os.path.join(self.d, "b", "Cargo.toml"), """\
            [package]
            name = "b"
            [dependencies]
            tokio = "1"
            num-traits = "0.2"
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

    def resultat(self):
        tomls = [os.path.join(self.d, "a", "Cargo.toml"), os.path.join(self.d, "b", "Cargo.toml")]
        return {l["caisse"]: l for l in v.en_retard(os.path.join(self.d, "Cargo.lock"), tomls, self.idx)}

    def test_seules_les_caisses_en_retard(self):
        r = self.resultat()
        self.assertEqual({"tokio", "vraie-caisse"}, set(r))
        # une version retirée n'est pas proposée, une préversion non plus
        self.assertEqual(("1.55.0", "1.55.1"), (r["tokio"]["nous"], r["tokio"]["derniere"]))
        # le nom de la caisse, pas celui de la clé, et même hors de l'exigence (montée majeure)
        self.assertEqual(("2.1.0", "3.0.0"), (r["vraie-caisse"]["nous"], r["vraie-caisse"]["derniere"]))

    def test_chemins_et_depots_ignores_et_plus_recente_verrouillee(self):
        r = self.resultat()
        self.assertNotIn("moteur", r)
        self.assertNotIn("depot", r)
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

    def test_vrais_fichiers_du_depot_lisibles(self):
        racine = os.path.join(os.path.dirname(__file__), "..", "..", "..")
        t = v.directes(os.path.join(racine, "native", "tunnels", "Cargo.toml"))
        self.assertIn("jni", t)
        self.assertNotIn("ipv8-rust-tunnels", t)
        lock = v.verrouillees(os.path.join(racine, "native", "tunnels", "Cargo.lock"))
        for toml in ("native/tunnels/Cargo.toml", "native/bencode/Cargo.toml"):
            for nom in v.directes(os.path.join(racine, toml)):
                self.assertIn(nom, lock, f"{nom} de {toml} absent de Cargo.lock")


if __name__ == "__main__":
    unittest.main()
