#!/usr/bin/env python3
"""Tests du robot de forme (forme.py) : un test par comportement du point d du cahier CI."""
import importlib.util
import os
import subprocess
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
RACINE = os.path.abspath(os.path.join(ICI, "..", ".."))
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


class Filtrage(unittest.TestCase):
    """Les blocs gardés, appliqués sur la tête (relecture du 22 déc.)."""

    @staticmethod
    def diff(chemin, blocs):
        t = "diff --git a/%s b/%s\n--- a/%s\n+++ b/%s\n" % (chemin, chemin, chemin, chemin)
        return t + "".join(blocs)

    def test_un_bloc_ecarte_plus_haut_ne_decale_pas_un_bloc_garde(self):
        tete = "".join("l%d\n" % i for i in range(1, 21))
        # bloc écarté : 5 lignes vides ajoutées après la ligne 1 ; bloc gardé : une ligne vide
        # insérée après la ligne 15 (git apply --unidiff-zero la posait après la ligne 20)
        d = self.diff("x.kt", ["@@ -1,0 +2,5 @@\n" + "+\n" * 5, "@@ -15,0 +21 @@\n+\n"])
        proposes = forme.filtrer(d, {"x.kt": {15}}, lambda c: tete)
        lignes = proposes["x.kt"].splitlines()
        self.assertEqual(lignes[14:17], ["l15", "", "l16"])
        self.assertEqual(lignes[:2], ["l1", "l2"])
        self.assertEqual(len(lignes), 21)

    def test_un_import_deplace_garde_ses_deux_moities(self):
        tete = "package p\n\nimport a.B\nimport c.D\nimport a.A\n\nval x = 1\n"
        d = self.diff("x.kt", ["@@ -2,0 +3 @@\n+import a.A\n", "@@ -5 +5,0 @@\n-import a.A\n"])
        proposes = forme.filtrer(d, {"x.kt": {5}}, lambda c: tete)
        self.assertEqual(proposes["x.kt"], "package p\n\nimport a.A\nimport a.B\nimport c.D\n\nval x = 1\n")

    def test_une_correction_qui_change_le_code_est_ecartee(self):
        tete = "val x = 1; val y = 2\n"
        d = self.diff("x.kt", ["@@ -1 +1,2 @@\n-val x = 1; val y = 2\n+val x = 1\n+val y = 3\n"])
        self.assertEqual(forme.filtrer(d, {"x.kt": {1}}, lambda c: tete), {})

    def test_une_accolade_deplacee_est_ecartee(self):
        # PR 250 et 256 : un bloc re-indenté où l'accolade fermante passe de l'autre côté de
        # « val accept » ; mêmes caractères, mais la portée change et le code ne compile plus
        tete = "fun f() {\n    g {\n        a()\n    }\n    val accept = 1\n}\n"
        d = self.diff("x.kt", ["@@ -4,2 +4,2 @@\n-    }\n-    val accept = 1\n+        val accept = 1\n+    }\n"])
        self.assertEqual(forme.filtrer(d, {"x.kt": {4, 5}}, lambda c: tete), {})

    def test_le_fichier_entier_doit_garder_le_meme_code(self):
        self.assertTrue(forme.meme_programme("import b.B\nimport a.A\nval x = f(1, 2); g()\n",
                                             "import a.A\nimport b.B\n\nval x = f(\n    1,\n    2,\n)\ng()\n"))
        self.assertFalse(forme.meme_programme("g {\n}\nval a = 1\n", "g {\nval a = 1\n}\n"))
        self.assertFalse(forme.meme_programme("import a.A\nval x = 1\n", "val x = 1\n"))
        # une ligne « import » dans une chaîne n'est pas un import : son ordre compte
        self.assertFalse(forme.meme_programme('val s = """\nimport b\nimport a\n"""\n', 'val s = """\nimport a\nimport b\n"""\n'))

    def test_un_bloc_qui_reecrit_le_code_est_ecarte_seul(self):
        tete = "fun f(): Int { return 1 }\nval b = 1; val c = 2\n"
        d = self.diff("x.kt", ["@@ -1 +1 @@\n-fun f(): Int { return 1 }\n+fun f(): Int = 1\n",
                               "@@ -2 +2,2 @@\n-val b = 1; val c = 2\n+val b = 1\n+val c = 2\n"])
        self.assertEqual(forme.filtrer(d, {"x.kt": {1, 2}}, lambda c: tete)["x.kt"],
                         "fun f(): Int { return 1 }\nval b = 1\nval c = 2\n")

    def test_les_lignes_sont_coupees_comme_git(self):
        self.assertEqual(forme.lignes_de("a\x0cb\nc"), ["a\x0cb\n", "c"])
        self.assertEqual(forme.lignes_de("a\n"), ["a\n"])

    def test_le_saut_de_ligne_final_ajoute_par_ktlint(self):
        tete = "val a = 1\nval b = 1; val c = 2"
        d = self.diff("x.kt", ["@@ -2 +2,2 @@\n-val b = 1; val c = 2\n\\ No newline at end of file\n+val b = 1\n+val c = 2\n"])
        self.assertEqual(forme.filtrer(d, {"x.kt": {2}}, lambda c: tete)["x.kt"], "val a = 1\nval b = 1\nval c = 2\n")

    def test_une_ligne_ajoutee_sans_saut_de_ligne_final_le_reste(self):
        tete = "val a = 1\nval b = 1; val c = 2\n"
        d = self.diff("x.kt", ["@@ -2 +2,2 @@\n-val b = 1; val c = 2\n+val b = 1\n+val c = 2\n\\ No newline at end of file\n"])
        self.assertEqual(forme.filtrer(d, {"x.kt": {2}}, lambda c: tete)["x.kt"], "val a = 1\nval b = 1\nval c = 2")

    def test_le_chemin_avec_une_espace_est_lu_sans_sa_tabulation(self):
        d = "diff --git a/a b.kt b/a b.kt\n--- a/a b.kt\t\n+++ b/a b.kt\t\n@@ -1 +1 @@\n-x\n+y\n"
        self.assertEqual(forme.decouper(d)[0][0], "a b.kt")

    def test_un_en_tete_illisible_ecarte_le_fichier(self):
        d = "diff --git a/x.kt b/x.kt\n--- a/x.kt\n+++ b/x.kt\n@@ illisible @@\n-x\n+y\n"
        self.assertEqual(forme.decouper(d), [])


class Decoupage(unittest.TestCase):
    DIFF = ("diff --git a/x.kt b/x.kt\nindex 1..2 100644\n--- a/x.kt\n+++ b/x.kt\n"
            "@@ -3 +3,2 @@\n-a; b\n+a\n+b\n@@ -10,0 +12 @@\n+c\n")

    def test_lignes_changees_par_la_pr(self):
        self.assertEqual(forme.lignes_changees(self.DIFF), {"x.kt": {3, 4, 12}})

    def test_une_insertion_pure_est_jugee_sur_ses_voisines(self):
        self.assertTrue(forme.touche((10, 0, 11, 1, []), {11}))
        self.assertTrue(forme.touche((10, 0, 11, 1, []), {10}))
        self.assertFalse(forme.touche((10, 0, 11, 1, []), {12}))


class Perimetre(unittest.TestCase):
    """Le robot ne corrige que ce que « Qualité du code » contrôle (PR 211 : il proposait une
    virgule finale dans build.gradle.kts, hors du périmètre de Detekt)."""

    def test_le_vrai_build_donne_les_sources_des_modules(self):
        with open(os.path.join(RACINE, "build.gradle.kts"), encoding="utf-8") as fh:
            prefixes = forme.perimetre(fh.read())
        self.assertIn("net-bittorrent/src/main/kotlin/", prefixes)
        self.assertIn("app/src/androidTest/kotlin/", prefixes)

    def test_scripts_gradle_et_hors_perimetre_ecartes(self):
        prefixes = ("core/src/main/kotlin/", "app/src/test/kotlin/")
        noms = ["build.gradle.kts", "core/build.gradle.kts", "core/src/main/kotlin/A.kt", "app/src/test/kotlin/B.kt",
                "third-party/x/src/main/kotlin/C.kt", "core/src/main/kotlin/a:b.kt", "core/src/main/kotlin/L\n.kt",
                "core/src/main/kotlin/Notes.md"]
        self.assertEqual(forme.fichiers_kotlin(noms, prefixes), ["core/src/main/kotlin/A.kt", "app/src/test/kotlin/B.kt"])

    def test_forme_inconnue_arrete_le_robot(self):
        with self.assertRaises(ValueError):
            forme.perimetre("val autre = 1")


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

    def test_un_nom_de_fichier_ne_sort_pas_du_code_en_ligne(self):
        patch = self.PATCH.replace("x.kt", "x`<b>@quelquun.kt")
        t = forme.corps(patch, "0123456789")
        ligne = [l for l in t.splitlines() if l.startswith("Forme seulement")][0]
        for c in "`<>@":
            self.assertEqual(ligne.split("Fichiers : ")[1].count(c), 2 if c == "`" else 0)

    def test_un_nom_accentue_reste_lisible(self):
        self.assertEqual(forme.nom_sur("app/Réglages_écran.kt"), "app/Réglages_écran.kt")

    def test_la_marque_ne_compte_qu_au_debut_du_commentaire(self):
        cite = {"id": 1, "body": "### Robots en échec\n" + forme.MARQUE, "user": {"login": forme.AUTEUR}}
        vrai = {"id": 2, "body": forme.MARQUE + "\n### Corrections", "user": {"login": forme.AUTEUR}}
        appels = []
        forme.verdict.api = lambda m, c, corps=None: appels.append(c) or [cite, vrai]
        self.assertEqual(forme.commentaire_existant("o/r", 3)["id"], 2)

    def test_un_correctif_trop_long_n_est_pas_colle(self):
        long = self.PATCH + "+x\n" * 40000
        t = forme.corps(long, "0123456789")
        self.assertLess(len(t), forme.MAX_COMMENTAIRE)
        self.assertIn("trop long", t)


if __name__ == "__main__":
    unittest.main()
