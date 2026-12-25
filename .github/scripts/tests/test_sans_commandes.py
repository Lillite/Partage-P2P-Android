"""Tests de sans-commandes.sh : la sortie des tests de scripts ne crée aucune annotation GitHub.

python3 -m unittest discover -s .github/scripts/tests
"""
import pathlib
import re
import subprocess
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
RACINE = ICI.parent.parent
SCRIPT = ICI / "sans-commandes.sh"


class SansCommandes(unittest.TestCase):
    def lancer(self, *commande):
        return subprocess.run([str(SCRIPT), *commande], capture_output=True, text=True)

    def test_sortie_encadree_par_un_jeton_au_hasard(self):
        r = self.lancer("sh", "-c", "echo '::error::Aucune capture de vitrine'; echo '::warning::x'")
        lignes = r.stdout.splitlines()
        m = re.fullmatch(r"::stop-commands::(sans-commandes-[0-9a-f]{32})", lignes[0])
        self.assertIsNotNone(m, lignes[0])
        self.assertEqual(f"::{m.group(1)}::", lignes[-1])  # reprise avec le même jeton
        self.assertEqual(["::error::Aucune capture de vitrine", "::warning::x"], lignes[1:-1])
        autre = self.lancer("true").stdout.splitlines()[0]
        self.assertNotEqual(lignes[0], autre)  # jeton neuf à chaque appel

    def test_code_de_sortie_garde(self):
        self.assertEqual(0, self.lancer("true").returncode)
        self.assertEqual(3, self.lancer("sh", "-c", "exit 3").returncode)
        # la reprise est imprimée même quand la commande échoue
        self.assertTrue(self.lancer("false").stdout.rstrip().endswith("::"))

    def test_stderr_aussi_encadre(self):
        r = self.lancer("sh", "-c", "echo '::warning::sur stderr' >&2")
        lignes = r.stdout.splitlines()
        self.assertEqual(["::warning::sur stderr"], lignes[1:-1])
        self.assertEqual("", r.stderr)

    def test_sans_commande_echoue(self):
        r = subprocess.run([str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(2, r.returncode)
        self.assertNotIn("stop-commands", r.stdout)

    def test_arguments_transmis_tels_quels(self):
        r = self.lancer("printf", "%s|", "a b", "-p", "test_*.py")
        self.assertIn("a b|-p|test_*.py|", r.stdout)

    def test_tous_les_tests_python_des_workflows_passent_par_le_script(self):
        """Une étape qui lance unittest sans sans-commandes.sh laisserait ses messages de test
        devenir de vraies annotations (fausse erreur sur un job vert, limite de 10 par étape)."""
        trouvees = 0
        for wf in sorted((RACINE / ".github" / "workflows").glob("*.yml")):
            for n, ligne in enumerate(wf.read_text(encoding="utf-8").splitlines(), 1):
                if "-m unittest" in ligne:
                    trouvees += 1
                    self.assertIn(".github/scripts/sans-commandes.sh python3", ligne, f"{wf.name}:{n}")
        self.assertGreaterEqual(trouvees, 8)


if __name__ == "__main__":
    unittest.main()
