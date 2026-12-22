#!/usr/bin/env python3
"""Tests du robot de forme (forme.py) : un test par comportement du point d du cahier CI."""
import importlib.util
import os
import subprocess
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("forme", os.path.join(ICI, "forme.py"))
forme = importlib.util.module_from_spec(spec)
spec.loader.exec_module(forme)


def g(depot, *args):
    return subprocess.run(["git", "-C", depot, *args], capture_output=True, text=True, check=True).stdout


def ecrire(depot, chemin, texte):
    p = os.path.join(depot, chemin)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8") as fh:
        fh.write(texte)


class Depot(unittest.TestCase):
    """Un vrai dépôt git : base (main), puis la PR, puis les « outils » (corrections)."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = self.tmp.name
        g(self.d, "init", "-q", "-b", "main")
        g(self.d, "config", "user.email", "t@example.invalid")
        g(self.d, "config", "user.name", "t")
        vieux = "".join("val ancien%d = 1; val x%d = 2\n" % (i, i) for i in range(20))
        ecrire(self.d, "core/A.kt", "package a\n\n" + vieux)
        ecrire(self.d, "docs/REGLAGES.md", "# Réglages\n\nancien\n")
        ecrire(self.d, "README.md", "lisez-moi\n")
        g(self.d, "add", "-A")
        g(self.d, "commit", "-q", "-m", "base")
        self.base = g(self.d, "rev-parse", "HEAD").strip()
        # la PR ajoute une ligne fautive à la fin et un réglage
        with open(os.path.join(self.d, "core/A.kt"), "a", encoding="utf-8") as fh:
            fh.write("val nouveau = 1; val y = 2\n")
        g(self.d, "commit", "-q", "-am", "pr")
        # les outils corrigent : la ligne ancienne 3, la nouvelle ligne, REGLAGES.md, README.md
        with open(os.path.join(self.d, "core/A.kt"), encoding="utf-8") as fh:
            texte = fh.read()
        texte = texte.replace("val ancien0 = 1; val x0 = 2\n", "val ancien0 = 1\nval x0 = 2\n")
        texte = texte.replace("val nouveau = 1; val y = 2\n", "val nouveau = 1\nval y = 2\n")
        ecrire(self.d, "core/A.kt", texte)
        ecrire(self.d, "docs/REGLAGES.md", "# Réglages\n\nnouveau réglage\n")
        ecrire(self.d, "README.md", "LISEZ-MOI\n")
        self.ici = os.getcwd()
        os.chdir(self.d)

    def tearDown(self):
        os.chdir(self.ici)
        self.tmp.cleanup()

    def calculer(self):
        sortie = os.path.join(self.d, "..", os.path.basename(self.d) + ".patch")
        forme.calculer(self.base, sortie)
        with open(sortie, encoding="utf-8") as fh:
            patch = fh.read()
        os.remove(sortie)
        return patch

    def test_seules_les_lignes_de_la_pr_sont_reformatees(self):
        patch = self.calculer()
        self.assertIn("+val nouveau = 1\n+val y = 2\n", patch)
        self.assertNotIn("-val ancien0 = 1; val x0 = 2", patch)  # défaut ancien jamais reformaté

    def test_le_document_genere_est_corrige_en_entier(self):
        self.assertIn("+nouveau réglage", self.calculer())

    def test_un_autre_fichier_n_est_jamais_corrige(self):
        self.assertNotIn("README.md", self.calculer())

    def test_le_correctif_s_applique_sur_la_tete_de_la_pr(self):
        patch = self.calculer()
        self.assertEqual(g(self.d, "status", "--porcelain"), "")  # tête de la PR intacte
        subprocess.run(["git", "-C", self.d, "apply", "--check", "-"], input=patch, text=True, check=True)

    def test_rien_a_corriger_donne_un_correctif_vide(self):
        g(self.d, "checkout", "--", ".")
        self.assertEqual(self.calculer(), "")


class Decoupage(unittest.TestCase):
    DIFF = ("diff --git a/x.kt b/x.kt\nindex 1..2 100644\n--- a/x.kt\n+++ b/x.kt\n"
            "@@ -3 +3,2 @@\n-a; b\n+a\n+b\n@@ -10,0 +12 @@\n+c\n")

    def test_lignes_changees_par_la_pr(self):
        self.assertEqual(forme.lignes_changees(self.DIFF), {"x.kt": {3, 4, 12}})

    def test_une_insertion_pure_est_jugee_sur_ses_voisines(self):
        self.assertTrue(forme.touche((10, 0, 11, 1, []), {11}))
        self.assertTrue(forme.touche((10, 0, 11, 1, []), {10}))
        self.assertFalse(forme.touche((10, 0, 11, 1, []), {12}))


class Commentaire(unittest.TestCase):
    PATCH = "diff --git a/x.kt b/x.kt\n--- a/x.kt\n+++ b/x.kt\n@@ -1 +1,2 @@\n-a; b\n+a\n+b\n"

    def test_le_correctif_et_la_commande_sont_dans_le_commentaire(self):
        t = forme.corps(self.PATCH, "0123456789abcdef")
        self.assertTrue(t.startswith(forme.MARQUE))
        self.assertIn("```diff\n" + self.PATCH + "```", t)
        self.assertIn("git apply forme.patch", t)
        self.assertIn("`x.kt`", t)

    def test_plus_rien_a_corriger(self):
        self.assertIn("plus rien à corriger", forme.corps("", "0123456789abcdef"))

    def test_le_texte_de_la_pr_ne_referme_pas_le_bloc(self):
        t = forme.corps(self.PATCH.replace("+b", "+```\n+@quelquun"), "0123456789")
        self.assertIn("````diff", t)

    def test_un_correctif_trop_long_n_est_pas_colle(self):
        long = self.PATCH + "+x\n" * 40000
        t = forme.corps(long, "0123456789")
        self.assertLess(len(t), forme.MAX_COMMENTAIRE)
        self.assertIn("trop long", t)


if __name__ == "__main__":
    unittest.main()
