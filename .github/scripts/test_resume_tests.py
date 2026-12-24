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

    def lance(self, xml):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "TEST-x.xml"), "w", encoding="utf-8") as f:
                f.write(xml)
            env = dict(os.environ)
            env.pop("GITHUB_STEP_SUMMARY", None)
            return subprocess.run([sys.executable, os.path.join(ICI, "resume-tests.py"), d],
                                  capture_output=True, text=True, env=env, check=True).stdout.splitlines()

    @staticmethod
    def cas(nom, corps):
        return (f'<testcase classname="fr.lillite.partage.NavigationTest" name="{nom}">'
                '<failure message="java.lang.IllegalArgumentException: Detected">'
                + "\n".join(corps).replace("&", "&amp;").replace("<", "&lt;") + '</failure></testcase>')

    def test_pile_dans_le_journal_bornee_et_commandes_coupees(self):
        corps = ["java.lang.IllegalArgumentException: Detected multithreaded access",
                 "\tat androidx.compose.ui.node.OwnerSnapshotObserver.observeReads(X.kt:1)",
                 " ::endgroup::", "::error::injectée"] + [f"\tat a.B.c{i}(B.kt:{i})" for i in range(300)]
        lignes = self.lance("<testsuite>" + self.cas("clavier", corps) + self.cas("autre", ["x", "\tat y"]) + "</testsuite>")
        debut = lignes.index("::group::Pile de NavigationTest.clavier")
        arret = lignes[debut + 1]
        self.assertRegex(arret, r"^::stop-commands::[0-9a-f]{32}$")
        jeton = arret.split("::")[2]
        reprise = lignes.index(f"::{jeton}::", debut)
        groupe = lignes[debut + 2:reprise]
        self.assertEqual(lignes[reprise + 1], "::endgroup::")
        # tout le texte de la pile est imprimé pendant que les commandes sont coupées
        self.assertIn("\tat androidx.compose.ui.node.OwnerSnapshotObserver.observeReads(X.kt:1)", groupe)
        self.assertIn("::error::injectée", groupe)
        self.assertIn(" ::endgroup::", groupe)
        self.assertEqual(len(groupe), 201)
        self.assertTrue(groupe[-1].startswith("… 104 lignes de plus"), groupe[-1])
        # le second échec a son propre groupe et son propre jeton
        autre = lignes.index("::group::Pile de NavigationTest.autre", reprise)
        self.assertNotEqual(lignes[autre + 1], arret)

    def test_le_nom_du_test_ne_coupe_pas_la_ligne_du_groupe(self):
        lignes = self.lance("<testsuite>" + self.cas("x&#10;::warning::pwn", ["e", "\tat f"]) + "</testsuite>")
        self.assertIn("::group::Pile de NavigationTest.x ::warning::pwn", lignes)
        self.assertNotIn("::warning::pwn", lignes)

    def test_rapport_illisible_signale_avec_l_endroit_et_ses_echecs_gardes(self):
        # PR 270 : un caractère 0x16 dans un rapport de l'émulateur le rendait illisible, et ses
        # échecs disparaissaient en silence
        xml = ('<testsuite>\n<testcase classname="fr.x.VitrineTest" name="parcoursFilme"/>\n'
               '<testcase classname="fr.x.CarteTest" name="titre">'
               '<failure message="attendu \x16 ici">pile\x16</failure></testcase>\n</testsuite>')
        sortie = "\n".join(self.lance(xml))
        self.assertIn("::error title=Rapport de tests illisible::", sortie)
        self.assertIn("ligne 3", sortie)
        self.assertIn("dans le test CarteTest.titre", sortie)
        self.assertIn("attendu \\x16 ici", sortie)
        self.assertIn("Test en échec %3A CarteTest.titre", sortie)

    def test_reference_interdite_et_separateur_unicode(self):
        xml = ('<testsuite>\n<testcase classname="fr.x.A" name="u\u2028v"/>\n'
               '<testcase classname="fr.x.B" name="ref"><failure message="m &#22; n">p</failure></testcase>\n</testsuite>')
        sortie = "\n".join(self.lance(xml))
        self.assertIn("ligne 3", sortie)
        self.assertIn("dans le test B.ref", sortie)
        self.assertIn("Test en échec %3A B.ref", sortie)
        self.assertIn("m \\x16 n", sortie)

    def test_rapport_vraiment_casse_reste_signale(self):
        sortie = "\n".join(self.lance('<testsuite><testcase name="a"'))
        self.assertIn("Rapport de tests illisible", sortie)

    def test_sans_pile_pas_de_groupe(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "TEST-x.xml"), "w", encoding="utf-8") as f:
                f.write('<testsuite><testcase classname="a.B" name="c"><failure message="m"/></testcase></testsuite>')
            env = dict(os.environ)
            env.pop("GITHUB_STEP_SUMMARY", None)
            sortie = subprocess.run([sys.executable, os.path.join(ICI, "resume-tests.py"), d],
                                    capture_output=True, text=True, env=env, check=True).stdout
        self.assertNotIn("::group::", sortie)


if __name__ == "__main__":
    unittest.main()
