#!/usr/bin/env python3
"""Tests de resume-tests.py : le nom du test en échec figure dans la ligne du journal."""
import os
import subprocess
import sys
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))


class TestResumeTests(unittest.TestCase):
    def test_nom_du_test_dans_le_journal(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "TEST-x.xml"), "w", encoding="utf-8") as f:
                f.write('<testsuite><testcase classname="fr.lillite.partage.DetailTorrentTest" name="lb11">'
                        '<failure message="java.lang.AssertionError: Failed: assertExists."/></testcase>'
                        '<testcase classname="fr.lillite.partage.A" name="ok"/></testsuite>')
            env = dict(os.environ)
            env.pop("GITHUB_STEP_SUMMARY", None)
            sortie = subprocess.run([sys.executable, os.path.join(ICI, "resume-tests.py"), d],
                                    capture_output=True, text=True, env=env, check=True).stdout
        ligne = [l for l in sortie.splitlines() if l.startswith("::error")][0]
        # le journal brut n'affiche que ce qui suit « :: » : le nom doit y être
        self.assertIn("DetailTorrentTest.lb11 : java.lang.AssertionError: Failed: assertExists.", ligne.split("::", 2)[2])
        self.assertIn("1 en échec sur 2", sortie)

    def test_echappement(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "TEST-x.xml"), "w", encoding="utf-8") as f:
                f.write('<testsuite><testcase classname="a.B" name="cas[1, 2]">'
                        '<failure message="100% faux"/></testcase></testsuite>')
            env = dict(os.environ)
            env.pop("GITHUB_STEP_SUMMARY", None)
            sortie = subprocess.run([sys.executable, os.path.join(ICI, "resume-tests.py"), d],
                                    capture_output=True, text=True, env=env, check=True).stdout
        ligne = [l for l in sortie.splitlines() if l.startswith("::error")][0]
        self.assertIn("title=Test en échec %3A B.cas[1%2C 2]::", ligne)
        self.assertTrue(ligne.endswith("::B.cas[1, 2] : 100%25 faux"), ligne)


if __name__ == "__main__":
    unittest.main()
