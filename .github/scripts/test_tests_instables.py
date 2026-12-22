#!/usr/bin/env python3
"""Tests de la relance unique des tests instables connus (tests-instables.py), un par comportement."""
import importlib.util
import io
import os
import pathlib
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest import mock

ICI = os.path.dirname(os.path.abspath(__file__))
RACINE = os.path.abspath(os.path.join(ICI, "..", ".."))
_spec = importlib.util.spec_from_file_location("tests_instables", os.path.join(ICI, "tests-instables.py"))
ti = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(ti)

LISTE = "# commentaire\n\nfr.x.T.unSeulEchec #199 cause suivie\nfr.x.T.deuxEchecs #42\n"


def junit(*cas):
    """Rapport JUnit : cas = (méthode, « E » | « R » | « I »), un <testcase> par essai."""
    lignes = ['<?xml version="1.0"?>', '<testsuite name="fr.x.T">']
    for methode, etat in cas:
        corps = {"E": '<failure message="instable">trace</failure>', "I": "<skipped/>", "R": ""}[etat]
        lignes.append(f'<testcase name="{methode}" classname="fr.x.T" time="0.1">{corps}</testcase>')
    lignes.append("</testsuite>")
    return "\n".join(lignes)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.liste = self.tmp / "liste.txt"
        self.liste.write_text(LISTE, encoding="utf-8")
        self.resultats = self.tmp / "test-results"
        self.resultats.mkdir()
        self.rapport = self.tmp / "rapports" / "net-bittorrent-test.txt"

    def lancer(self, *cas, souple=False):
        (self.resultats / "TEST-fr.x.T.xml").write_text(junit(*cas), encoding="utf-8")
        argv = ["verifier", "--resultats", str(self.resultats), "--liste", str(self.liste), "--rapport", str(self.rapport)]
        sortie, erreurs = io.StringIO(), io.StringIO()
        with redirect_stdout(sortie), redirect_stderr(erreurs):
            code = ti.main(argv + (["--souple"] if souple else []))
        return code, sortie.getvalue() + erreurs.getvalue()


class Liste(Base):
    def test_la_vraie_liste_est_lisible_et_chaque_ligne_a_son_ticket(self):
        liste = ti.lire_liste(os.path.join(RACINE, "config", "tests-instables.txt"))
        for cle, (ticket, _) in liste.items():
            self.assertGreater(ticket, 0, cle)
            self.assertRegex(cle, r"^fr\.lillite\.partage\.")

    def test_une_ligne_sans_ticket_est_refusee(self):
        self.liste.write_text("fr.x.T.sansTicket\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "ligne illisible"):
            ti.lire_liste(self.liste)

    def test_une_ligne_en_double_est_refusee(self):
        self.liste.write_text("fr.x.T.a #1\nfr.x.T.a #2\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "deux fois"):
            ti.lire_liste(self.liste)

    def test_liste_illisible_fait_echouer_la_verification(self):
        self.liste.write_text("pas une ligne\n", encoding="utf-8")
        code, texte = self.lancer(("unSeulEchec", "R"))
        self.assertEqual(code, 1)
        self.assertIn("ligne illisible", texte)


class Decision(Base):
    def test_inscrit_un_echec_puis_reussi_est_accepte_et_rapporte(self):
        code, texte = self.lancer(("unSeulEchec", "E"), ("unSeulEchec", "R"), ("stable", "R"))
        self.assertEqual(code, 0)
        self.assertIn("Test instable connu (#199)", texte)
        self.assertEqual(self.rapport.read_text(encoding="utf-8"), "fr.x.T.unSeulEchec\t199\n")

    def test_inscrit_deux_echecs_puis_reussi_est_refuse(self):
        code, texte = self.lancer(("deuxEchecs", "E"), ("deuxEchecs", "E"), ("deuxEchecs", "R"))
        self.assertEqual(code, 1)
        self.assertIn("une seule relance est acceptée", texte)
        self.assertFalse(self.rapport.exists())

    def test_non_inscrit_reussi_a_la_relance_est_refuse_comme_avant(self):
        code, texte = self.lancer(("inconnu", "E"), ("inconnu", "R"))
        self.assertEqual(code, 1)
        self.assertIn("fr.x.T.inconnu", texte)
        self.assertIn("jamais caché", texte)

    def test_un_refus_et_une_acceptation_ensemble_echouent(self):
        code, _ = self.lancer(("unSeulEchec", "E"), ("unSeulEchec", "R"), ("inconnu", "E"), ("inconnu", "R"))
        self.assertEqual(code, 1)

    def test_tous_verts_ou_ignores_rien_a_dire(self):
        code, texte = self.lancer(("stable", "R"), ("ignore", "I"))
        self.assertEqual((code, texte), (0, ""))
        self.assertFalse(self.rapport.exists())

    def test_echec_a_chaque_essai_n_est_pas_traite_ici(self):
        # Gradle fait déjà échouer la tâche ; le script ne l'accepte ni ne le rapporte.
        code, _ = self.lancer(("unSeulEchec", "E"), ("unSeulEchec", "E"), ("unSeulEchec", "E"))
        self.assertEqual(code, 0)
        self.assertFalse(self.rapport.exists())

    def test_mode_souple_ecrit_le_refus_sans_code_d_erreur(self):
        code, texte = self.lancer(("inconnu", "E"), ("inconnu", "R"), souple=True)
        self.assertEqual(code, 0)
        self.assertIn("refusé", texte)


class Annonce(Base):
    def test_annonce_un_avertissement_par_rechute_sans_doublon(self):
        self.rapport.parent.mkdir(parents=True)
        self.rapport.write_text("fr.x.T.unSeulEchec\t199\nfr.x.T.unSeulEchec\t199\n", encoding="utf-8")
        resume = self.tmp / "resume.md"
        sortie = io.StringIO()
        with mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(resume)}), redirect_stdout(sortie):
            self.assertEqual(ti.main(["annoncer", str(self.rapport.parent)]), 0)
        self.assertEqual(sortie.getvalue().count("::warning title=Test instable connu (#199)::"), 1)
        self.assertIn("| `fr.x.T.unSeulEchec` | #199 |", resume.read_text(encoding="utf-8"))

    def test_sans_rapport_rien_n_est_annonce(self):
        sortie = io.StringIO()
        with redirect_stdout(sortie):
            self.assertEqual(ti.main(["annoncer", str(self.tmp / "absent")]), 0)
        self.assertEqual(sortie.getvalue(), "")


class Signalement(Base):
    ENV = {"GH_TOKEN": "x", "DEPOT": "o/d", "RUN_ID": "123", "RUN_ATTEMPT": "2", "HEAD_SHA": "abcdef0123456789", "PR": "77"}

    def faux_api(self, etat="open", commentaires=()):
        appels = []

        def api(methode, chemin, corps=None):
            appels.append((methode, chemin, corps))
            if "/comments?" in chemin:
                return [{"body": b} for b in commentaires]
            if methode == "GET":
                return {"state": etat}
            return {}
        return api, appels

    def signaler(self, lignes, **kw):
        self.rapport.parent.mkdir(parents=True, exist_ok=True)
        self.rapport.write_text(lignes, encoding="utf-8")
        api, appels = self.faux_api(**kw)
        with mock.patch.dict(os.environ, self.ENV), mock.patch.object(ti, "api", side_effect=api), redirect_stdout(io.StringIO()):
            code = ti.main(["signaler", str(self.rapport.parent), "--liste", str(self.liste)])
        return code, appels

    def test_commentaire_sur_le_ticket_de_la_liste_de_main(self):
        # le rapport (code de la PR) dit #5 : seul le ticket de la liste de main compte
        code, appels = self.signaler("fr.x.T.unSeulEchec\t5\n")
        self.assertEqual(code, 0)
        posts = [a for a in appels if a[0] == "POST"]
        self.assertEqual(len(posts), 1)
        self.assertEqual(posts[0][1], "repos/o/d/issues/199/comments")
        corps = posts[0][2]["body"]
        self.assertTrue(corps.startswith("<!-- tests-instables:123:2:fr.x.T.unSeulEchec -->"))
        self.assertIn("https://github.com/o/d/actions/runs/123", corps)
        self.assertIn("PR #77", corps)
        self.assertIn("`abcdef012345`", corps)

    def test_deja_signale_pour_cet_essai_pas_de_second_commentaire(self):
        _, appels = self.signaler("fr.x.T.unSeulEchec\t199\n",
                                  commentaires=["<!-- tests-instables:123:2:fr.x.T.unSeulEchec -->\ntexte"])
        self.assertFalse([a for a in appels if a[0] in ("POST", "PATCH")])

    def test_ticket_ferme_est_rouvert(self):
        _, appels = self.signaler("fr.x.T.unSeulEchec\t199\n", etat="closed")
        self.assertIn(("PATCH", "repos/o/d/issues/199", {"state": "open"}), appels)
        post = [a for a in appels if a[0] == "POST"][0]
        self.assertIn("Ticket rouvert", post[2]["body"])

    def test_test_absent_de_la_liste_de_main_est_ignore(self):
        _, appels = self.signaler("fr.x.T.inventePar\t199\n")
        self.assertEqual(appels, [])

    def test_valeurs_du_contexte_nettoyees(self):
        corps = ti.corps_commentaire("fr.x.T.a", {"run": "1", "essai": "1", "url": "u", "sha": "zz@ab12<x>", "pr": "@x"}, False)
        self.assertNotIn("@", corps)
        self.assertNotIn("<x>", corps)
        self.assertIn("main ou une branche", corps)


class Branchement(unittest.TestCase):
    def test_gradle_appelle_le_script_et_garde_le_mode_strict_sans_python(self):
        with open(os.path.join(RACINE, "build.gradle.kts"), encoding="utf-8") as fh:
            gradle = fh.read()
        self.assertIn('".github/scripts/tests-instables.py"', gradle)
        self.assertIn("val python = python3 ?: return@configureEach", gradle)
        self.assertIn("doFirst { souple = ignoreFailures }", gradle)

    def test_la_ci_annonce_et_signale(self):
        with open(os.path.join(RACINE, ".github", "workflows", "build.yml"), encoding="utf-8") as fh:
            build = fh.read()
        self.assertIn("tests-instables.py annoncer build/tests-instables", build)
        with open(os.path.join(RACINE, ".github", "workflows", "tests-instables.yml"), encoding="utf-8") as fh:
            signal = fh.read()
        self.assertIn("- Compilation et tests", signal)
        self.assertIn("issues: write", signal)


if __name__ == "__main__":
    unittest.main()
