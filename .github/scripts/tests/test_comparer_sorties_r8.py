"""Tests de comparer-sorties-r8.py (ticket #332).

python3 -m unittest discover -s .github/scripts/tests
"""
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent.parent / "comparer-sorties-r8.py"


class ComparerSortiesR8(unittest.TestCase):
    def setUp(self):
        self.racine = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.racine, ignore_errors=True)
        self.a, self.b = self.racine / "1", self.racine / "2"
        self.a.mkdir()
        self.b.mkdir()

    def ecrire(self, nom, texte_a, texte_b=None):
        (self.a / nom).write_text(texte_a)
        (self.b / nom).write_text(texte_a if texte_b is None else texte_b)

    def lancer(self, *args):
        p = subprocess.run([sys.executable, "-I", str(SCRIPT), *args, str(self.a), str(self.b)],
                           capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stderr)
        return p.stdout

    def test_tout_identique(self):
        for nom in ("configuration.txt", "seeds.txt", "usage.txt", "mapping.txt"):
            self.ecrire(nom, "x\ny\n")
        sortie = self.lancer()
        self.assertIn("configuration.txt : identique.", sortie)
        self.assertIn("mapping.txt : identique.", sortie)
        self.assertIn("resources.txt : absent des deux côtés.", sortie)
        self.assertIn("Aucune sortie de R8 ne diffère", sortie)

    def test_seul_le_mapping_differe_donne_les_lignes_de_chaque_cote(self):
        self.ecrire("configuration.txt", "-keep class A\n")
        self.ecrire("mapping.txt", "o26 -> a:\n    void f(zq0) -> g\n", "o26 -> a:\n    void f(yq0) -> g\n")
        sortie = self.lancer()
        self.assertIn("configuration.txt : identique.", sortie)
        self.assertIn("mapping.txt : DIFFÉRENT (2 lignes contre 2)", sortie)
        self.assertIn("Seulement dans la première passe : 1 ligne(s).\n        void f(zq0) -> g", sortie)
        self.assertIn("Seulement dans la seconde passe : 1 ligne(s).\n        void f(yq0) -> g", sortie)
        self.assertIn("Première sortie qui diffère : mapping.txt", sortie)

    def test_la_configuration_qui_differe_est_designee_en_premier(self):
        self.ecrire("configuration.txt", "-keep class A\n", "-keep class B\n")
        self.ecrire("mapping.txt", "a\n", "b\n")
        sortie = self.lancer()
        self.assertIn("Première sortie qui diffère : configuration.txt (les règles reçues par R8 diffèrent", sortie)

    def test_un_simple_changement_d_ordre_est_reconnu(self):
        self.ecrire("seeds.txt", "a\nb\nc\n", "c\na\nb\n")
        sortie = self.lancer()
        self.assertIn("Mêmes lignes dans un autre ordre.", sortie)
        self.assertIn("Première sortie qui diffère : seeds.txt", sortie)

    def test_un_fichier_absent_d_un_cote(self):
        (self.a / "usage.txt").write_text("x\n")
        sortie = self.lancer()
        self.assertIn("usage.txt : absent de la seconde passe.", sortie)

    def test_les_listes_longues_sont_coupees(self):
        self.ecrire("usage.txt", "".join(f"a{i}\n" for i in range(100)), "".join(f"b{i}\n" for i in range(100)))
        sortie = self.lancer("--max-lignes", "5")
        self.assertIn("… et 95 autre(s).", sortie)
        self.assertIn("diff coupé", sortie)

    def test_des_lignes_en_double_sont_comptees(self):
        self.ecrire("seeds.txt", "a\na\n", "a\n")
        sortie = self.lancer()
        self.assertIn("Seulement dans la première passe : 1 ligne(s).\n    a", sortie)

    def test_arguments_faux(self):
        p = subprocess.run([sys.executable, "-I", str(SCRIPT), "--max-lignes", "0", "x", "y"],
                           capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 2)


class BranchementDansLeWorkflow(unittest.TestCase):
    def test_les_sorties_de_r8_sont_gardees_et_comparees(self):
        flux = (SCRIPT.parent.parent / "workflows" / "reproductibilite.yml").read_text()
        self.assertIn("for f in configuration.txt seeds.txt usage.txt resources.txt; do", flux)
        self.assertIn("comparer-sorties-r8.py r8/repro-r8-1 r8/repro-r8-2", flux)
        self.assertLess(flux.index("comparer-sorties-r8.py"), flux.index("diagnostic-dex.py"))


if __name__ == "__main__":
    unittest.main()
