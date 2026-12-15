#!/usr/bin/env python3
"""Test de core/outils/trackers-prives.py : un domaine que Prowlarr ne liste plus n'est jamais retiré."""
import importlib.util
import os
import sys
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("trackers_prives", os.path.join(ICI, "..", "..", "core", "outils", "trackers-prives.py"))
tp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tp)


class TestTrackersPrives(unittest.TestCase):
    def lancer(self, d, dest):
        ancien = sys.argv
        sys.argv = ["trackers-prives.py", os.path.join(d, "yml"), os.path.join(d, "cs"), dest]
        try:
            tp.main()
        finally:
            sys.argv = ancien

    def test_domaine_disparu_garde_et_marque(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "yml"))
            os.makedirs(os.path.join(d, "cs"))
            with open(os.path.join(d, "yml", "a.yml"), "w", encoding="utf-8") as f:
                f.write("id: a\ntype: private\nlinks:\n  - https://www.nouveau.invalid/\n")
            dest = os.path.join(d, "liste.txt")
            with open(dest, "w", encoding="utf-8") as f:
                f.write("# en-tête\nferme.invalid\n")
            self.lancer(d, dest)
            lignes = open(dest, encoding="utf-8").read().splitlines()
            self.assertIn("nouveau.invalid", lignes)
            self.assertIn("ferme.invalid", lignes)
            self.assertLess(lignes.index(tp.KEPT_HEADER), lignes.index("ferme.invalid"))
            self.assertLess(lignes.index("nouveau.invalid"), lignes.index(tp.KEPT_HEADER))
            # Relancé, le résultat ne change plus (pas de doublon, section stable).
            avant = open(dest, encoding="utf-8").read()
            self.lancer(d, dest)
            self.assertEqual(avant, open(dest, encoding="utf-8").read())

    def test_domaine_revenu_quitte_la_section_gardes(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "yml"))
            os.makedirs(os.path.join(d, "cs"))
            with open(os.path.join(d, "yml", "a.yml"), "w", encoding="utf-8") as f:
                f.write("id: a\ntype: private\nlinks:\n  - https://revenu.invalid/\n")
            dest = os.path.join(d, "liste.txt")
            with open(dest, "w", encoding="utf-8") as f:
                f.write("# en-tête\n%s\nrevenu.invalid\n" % tp.KEPT_HEADER)
            self.lancer(d, dest)
            self.assertNotIn(tp.KEPT_HEADER, open(dest, encoding="utf-8").read())


if __name__ == "__main__":
    unittest.main()
