#!/usr/bin/env python3
"""Tests de la relance unique des tests instables connus (tests-instables.py), un par comportement."""
import importlib.util
import io
import os
import pathlib
import re
import tempfile
import unittest
import urllib.error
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

    def lancer(self, *cas, souple=False, actions=False):
        (self.resultats / "TEST-fr.x.T.xml").write_text(junit(*cas), encoding="utf-8")
        argv = ["verifier", "--resultats", str(self.resultats), "--liste", str(self.liste)]
        sortie, erreurs = io.StringIO(), io.StringIO()
        # GITHUB_ACTIONS fixé : le format de sortie ne dépend pas de la machine qui lance les tests
        with mock.patch.dict(os.environ, {"GITHUB_ACTIONS": "true" if actions else "false"}), \
                redirect_stdout(sortie), redirect_stderr(erreurs):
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
        self.assertIn("Test instable connu : fr.x.T.unSeulEchec (#199) : un échec", texte)

    def test_inscrit_deux_echecs_puis_reussi_est_refuse(self):
        code, texte = self.lancer(("deuxEchecs", "E"), ("deuxEchecs", "E"), ("deuxEchecs", "R"))
        self.assertEqual(code, 1)
        self.assertIn("une seule relance est acceptée", texte)
        self.assertNotIn("Test instable connu :", texte)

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

    def test_ordre_des_essais_echec_apres_reussite_ou_ignore(self):
        self.assertEqual(self.lancer(("unSeulEchec", "R"), ("unSeulEchec", "E"))[0], 0)  # 1 échec, 1 réussite
        self.assertEqual(self.lancer(("unSeulEchec", "E"), ("unSeulEchec", "I"))[0], 1)  # jamais réussi

    def test_echec_de_cycle_de_vie_rattrape_par_la_relance_est_refuse(self):
        # @BeforeClass en échec (classMethod), puis la classe relancée réussit : Gradle ne voit
        # rien, le contrôle doit refuser.
        code, texte = self.lancer(("classMethod", "E"), ("stable", "R"))
        self.assertEqual(code, 1)
        self.assertIn("fr.x.T.classMethod", texte)
        self.assertIn("cycle de vie", texte)

    def test_inscrit_sans_reussite_est_refuse(self):
        code, _ = self.lancer(("unSeulEchec", "E"))
        self.assertEqual(code, 1)

    def test_rapport_illisible_est_refuse(self):
        (self.resultats / "TEST-tronque.xml").write_text("<testsuite><testcase name=", encoding="utf-8")
        code, texte = self.lancer(("stable", "R"))
        self.assertEqual(code, 1)
        self.assertIn("illisible", texte)

    def test_essais_fusionnes_flakyfailure_comptes_comme_echecs(self):
        (self.resultats / "TEST-fr.x.T.xml").write_text(
            '<testsuite><testcase name="inconnu" classname="fr.x.T"><flakyFailure message="x"/></testcase></testsuite>',
            encoding="utf-8")
        essais, _ = ti.lire_essais(self.resultats)
        self.assertEqual(essais["fr.x.T.inconnu"], ["E", "R"])

    def test_mode_souple_ecrit_le_refus_sans_code_d_erreur(self):
        code, texte = self.lancer(("inconnu", "E"), ("inconnu", "R"), souple=True)
        self.assertEqual(code, 0)
        self.assertIn("refusé", texte)


class Annotation(Base):
    def test_sur_github_actions_la_rechute_devient_une_annotation(self):
        code, texte = self.lancer(("unSeulEchec", "E"), ("unSeulEchec", "R"), actions=True)
        self.assertEqual(code, 0)
        self.assertIn("::warning title=Test instable connu::fr.x.T.unSeulEchec (#199) : un échec", texte)

    def test_une_seule_annotation_par_tache_pour_plusieurs_rechutes(self):
        self.liste.write_text(LISTE + "fr.x.T.autre #7\n", encoding="utf-8")
        _, texte = self.lancer(("unSeulEchec", "E"), ("unSeulEchec", "R"), ("autre", "E"), ("autre", "R"), actions=True)
        self.assertEqual(texte.count("::warning"), 1)
        self.assertEqual(ti.cles_de(texte.split("::", 2)[2]), ["fr.x.T.autre", "fr.x.T.unSeulEchec"])


class Signalement(Base):
    ENV = {"GH_TOKEN": "x", "DEPOT": "o/d", "RUN_ID": "123", "HEAD_SHA": "abcdef0123456789", "PR": "77",
           "ROBOT": "Compilation et tests", "FORK": "false"}

    def faux_api(self, annotations, etat="open", commentaires=(), erreur=None):
        appels = []

        def api(methode, chemin, corps=None):
            appels.append((methode, chemin, corps))
            if erreur and methode == "POST":
                raise erreur
            if "/jobs?" in chemin:
                return {"jobs": [{"id": 9, "name": "build"}]}
            if "/annotations?" in chemin:
                return [{"annotation_level": niveau, "title": titre, "message": message} for niveau, titre, message in annotations]
            if "/comments?" in chemin:
                return list(commentaires)
            if methode == "GET":
                return {"state": etat}
            return {}
        return api, appels

    def signaler(self, annotations, env=None, **kw):
        api, appels = self.faux_api(annotations, **kw)
        sortie = io.StringIO()
        with mock.patch.dict(os.environ, {**self.ENV, **(env or {})}), mock.patch.object(ti, "api", side_effect=api), \
                redirect_stdout(sortie):
            code = ti.main(["signaler", "--liste", str(self.liste)])
        return code, appels, sortie.getvalue()

    RECHUTE = ("warning", "Test instable connu", "fr.x.T.unSeulEchec (#5) : un échec, puis réussite")

    def test_commentaire_sur_le_ticket_de_la_liste_de_main(self):
        # l'annotation (code de la PR) dit #5 : seul le ticket de la liste de main compte
        code, appels, _ = self.signaler([self.RECHUTE, ("warning", "Autre", "fr.x.T.deuxEchecs x"),
                                         ("failure", "Test instable connu", "fr.x.T.deuxEchecs (#42) : x")])
        self.assertEqual(code, 0)
        posts = [a for a in appels if a[0] == "POST"]
        self.assertEqual(len(posts), 1)
        self.assertEqual(posts[0][1], "repos/o/d/issues/199/comments")
        corps = posts[0][2]["body"]
        self.assertTrue(corps.startswith("<!-- tests-instables:9:fr.x.T.unSeulEchec -->"))
        self.assertIn("https://github.com/o/d/actions/runs/123/job/9", corps)
        self.assertIn("Compilation et tests › build", corps)
        self.assertIn("PR #77", corps)
        self.assertIn("`abcdef012345`", corps)

    def test_deja_signale_par_le_robot_pas_de_second_commentaire(self):
        deja = {"user": {"login": "github-actions[bot]"}, "body": "<!-- tests-instables:9:fr.x.T.unSeulEchec -->\ntexte"}
        _, appels, _ = self.signaler([self.RECHUTE], commentaires=[deja])
        self.assertFalse([a for a in appels if a[0] in ("POST", "PATCH")])

    def test_une_marque_posee_par_quelqu_un_d_autre_ne_compte_pas(self):
        faux = {"user": {"login": "quelquun"}, "body": "<!-- tests-instables:9:fr.x.T.unSeulEchec -->"}
        _, appels, _ = self.signaler([self.RECHUTE], commentaires=[faux])
        self.assertEqual(len([a for a in appels if a[0] == "POST"]), 1)

    def test_ticket_ferme_est_rouvert(self):
        _, appels, _ = self.signaler([self.RECHUTE], etat="closed")
        self.assertIn(("PATCH", "repos/o/d/issues/199", {"state": "open"}), appels)
        post = [a for a in appels if a[0] == "POST"][0]
        self.assertIn("Ticket rouvert", post[2]["body"])

    def test_test_absent_de_la_liste_de_main_est_ignore(self):
        _, appels, _ = self.signaler([("warning", "Test instable connu", "fr.x.T.inventePar (#199) : a échoué")])
        self.assertFalse([a for a in appels if a[0] in ("POST", "PATCH")])

    def test_pr_venue_d_un_fork_ni_commentaire_ni_reouverture(self):
        _, appels, sortie = self.signaler([self.RECHUTE], env={"FORK": "true"}, etat="closed")
        self.assertFalse([a for a in appels if a[0] in ("POST", "PATCH")])
        self.assertIn("fork", sortie)

    def test_plusieurs_rechutes_dans_une_annotation(self):
        _, appels, _ = self.signaler([("warning", "Test instable connu", "fr.x.T.unSeulEchec (#1), fr.x.T.deuxEchecs (#2) : x")])
        self.assertEqual(sorted(a[1] for a in appels if a[0] == "POST"),
                         ["repos/o/d/issues/199/comments", "repos/o/d/issues/42/comments"])

    def test_job_a_dix_avertissements_rend_le_signalement_rouge(self):
        code, appels, sortie = self.signaler([self.RECHUTE] + [("warning", "Autre", "x")] * 9)
        self.assertEqual(code, 1)
        self.assertIn("a pu en perdre", sortie)
        self.assertEqual(len([a for a in appels if a[0] == "POST"]), 1)  # ce qui est vu est quand même signalé

    def test_erreur_d_api_rend_le_job_rouge(self):
        code, _, sortie = self.signaler([self.RECHUTE], erreur=ValueError("réponse illisible"))
        self.assertEqual(code, 1)
        self.assertIn("::error::", sortie)

    def test_valeurs_du_contexte_nettoyees(self):
        corps = ti.corps_commentaire("fr.x.T.a", {"job": 1, "nom_job": "@x [l](u)", "robot": "<b>", "url": "u",
                                                  "sha": "zz@ab12<x>", "pr": "@x"}, False)
        self.assertNotIn("@", corps)
        self.assertNotIn("<x>", corps)
        self.assertNotIn("<b>", corps)
        self.assertNotIn("[l]", corps)
        self.assertIn("main ou une branche", corps)


class SignalementDuCommit(Base):
    ENV = {"GH_TOKEN": "x", "DEPOT": "o/d", "SHA": "abcdef0123456789", "ETAT": "failure", "RUN_ID": "11",
           "ROBOT": "Compilation et tests"}
    RECHUTE = Signalement.RECHUTE

    @staticmethod
    def execution(i, nom, conclusion="success", depot="o/d", pr=77):
        return {"id": i, "name": nom, "status": "completed", "conclusion": conclusion, "check_suite_id": 1000 + i,
                "head_repository": {"full_name": depot}, "pull_requests": [{"number": pr}] if pr else []}

    @staticmethod
    def job(i, run, nom="build", notes=1, statut="completed"):
        return {"id": i, "name": nom, "status": statut, "check_suite": {"id": 1000 + run},
                "details_url": f"https://github.com/o/d/actions/runs/{run}/job/{i}", "output": {"annotations_count": notes}}

    def commit(self, runs, jobs, notes, env=None, etat="open", commentaires=(), erreur_job=None):
        """notes : id du job → annotations (niveau, titre, message)."""
        appels = []

        def api(methode, chemin, corps=None):
            appels.append((methode, chemin, corps))
            if "/actions/runs?head_sha=" in chemin:
                return {"workflow_runs": runs}
            if "/check-runs?filter=all" in chemin:
                return {"check_runs": jobs}
            if "/annotations?" in chemin:
                job = int(chemin.split("/check-runs/")[1].split("/")[0])
                if job == erreur_job:
                    raise urllib.error.URLError("panne")
                return [{"annotation_level": n, "title": t, "message": m} for n, t, m in notes.get(job, [])]
            if "/comments?" in chemin:
                return list(commentaires)
            if methode == "GET":
                return {"state": etat}
            return {}
        sortie = io.StringIO()
        robots = self.tmp / "ti.yml"
        robots.write_text("on:\n  workflow_run:\n    workflows:\n      # commentaire\n      - Compilation et tests\n"
                          "      - Qualité du code\n    types: [completed]\n", encoding="utf-8")
        with mock.patch.dict(os.environ, {**self.ENV, **(env or {})}), mock.patch.object(ti, "api", side_effect=api), \
                redirect_stdout(sortie):
            code = ti.main(["signaler-commit", "--liste", str(self.liste), "--robots", str(robots)])
        return code, appels, sortie.getvalue()

    @staticmethod
    def jobs_lus(appels):
        return sorted(int(c.split("/check-runs/")[1].split("/")[0]) for m, c, _ in appels if "/annotations?" in c)

    @staticmethod
    def posts(appels):
        return [a for a in appels if a[0] == "POST"]

    def test_verdict_final_relit_tout_le_commit_toutes_tentatives_jobs_annotes_seulement(self):
        runs = [self.execution(11, "Compilation et tests"), self.execution(12, "Qualité du code", "cancelled"),
                self.execution(13, "Qualité du code", "skipped"), self.execution(15, "Android Lint")]
        jobs = [self.job(1, 11), self.job(2, 11, notes=0), self.job(3, 12, "detekt"), self.job(4, 13),
                self.job(5, 15), self.job(6, 11, statut="in_progress"),
                self.job(7, 11, "build (tentative 1)")]  # job d'une tentative remplacée par une relance
        jobs[-1]["check_suite"] = {"id": 999}  # rattaché à son exécution par son adresse, pas par sa suite
        code, appels, _ = self.commit(runs, jobs, {7: [self.RECHUTE]})
        self.assertEqual(code, 0)
        self.assertEqual(self.jobs_lus(appels), [1, 3, 7])
        self.assertTrue(any("check-runs?filter=all" in c for _, c, _ in appels))
        self.assertTrue(any("head_sha=abcdef0123456789&event=pull_request" in c for _, c, _ in appels))
        posts = self.posts(appels)
        self.assertEqual(len(posts), 1)
        corps = posts[0][2]["body"]
        self.assertTrue(corps.startswith("<!-- tests-instables:7:fr.x.T.unSeulEchec -->"))
        self.assertIn("https://github.com/o/d/actions/runs/11/job/7", corps)
        self.assertIn("Compilation et tests › build (tentative 1)", corps)
        self.assertIn("PR #77", corps)

    def test_verdict_qui_a_echoue_relit_aussi_tout(self):
        runs = [self.execution(11, "Compilation et tests"), self.execution(12, "Qualité du code")]
        _, appels, _ = self.commit(runs, [self.job(1, 11), self.job(3, 12)], {}, env={"ETAT": ""})
        self.assertEqual(self.jobs_lus(appels), [1, 3])

    def test_verdict_en_attente_ne_lit_que_l_execution_qui_l_a_declenche(self):
        runs = [self.execution(11, "Compilation et tests"), self.execution(12, "Qualité du code")]
        _, appels, _ = self.commit(runs, [self.job(1, 11), self.job(3, 12)], {1: [self.RECHUTE]},
                                   env={"ETAT": "pending", "RUN_ID": "11"})
        self.assertEqual(self.jobs_lus(appels), [1])
        self.assertEqual(len(self.posts(appels)), 1)

    def test_verdict_en_attente_d_un_robot_non_suivi_ne_lit_rien(self):
        code, appels, sortie = self.commit([self.execution(11, "Compilation et tests")], [self.job(1, 11)], {},
                                           env={"ETAT": "pending", "RUN_ID": "15", "ROBOT": "Android Lint"})
        self.assertEqual((code, appels), (0, []))
        self.assertIn("rien à lire", sortie)

    def test_deja_signale_au_verdict_precedent_pas_de_second_commentaire(self):
        deja = {"user": {"login": "github-actions[bot]"}, "body": "<!-- tests-instables:1:fr.x.T.unSeulEchec -->\ntexte"}
        _, appels, _ = self.commit([self.execution(11, "Compilation et tests")], [self.job(1, 11)], {1: [self.RECHUTE]},
                                   commentaires=[deja])
        self.assertFalse([a for a in appels if a[0] in ("POST", "PATCH")])

    def test_une_erreur_sur_une_execution_n_empeche_pas_les_autres(self):
        runs = [self.execution(11, "Compilation et tests"), self.execution(12, "Qualité du code")]
        code, appels, sortie = self.commit(runs, [self.job(1, 11), self.job(3, 12)], {3: [self.RECHUTE]}, erreur_job=1)
        self.assertEqual(code, 1)
        self.assertIn("::error::Exécution 11", sortie)
        self.assertEqual(len(self.posts(appels)), 1)
        self.assertIn("/actions/runs/12/job/3", self.posts(appels)[0][2]["body"])

    def test_pr_venue_d_un_fork_ni_commentaire_ni_reouverture(self):
        _, appels, sortie = self.commit([self.execution(11, "Compilation et tests", depot="autre/d")], [self.job(1, 11)],
                                        {1: [self.RECHUTE]}, etat="closed")
        self.assertFalse([a for a in appels if a[0] in ("POST", "PATCH")])
        self.assertIn("fork", sortie)

    def test_job_a_dix_avertissements_rend_le_verdict_rouge(self):
        code, _, sortie = self.commit([self.execution(11, "Compilation et tests")], [self.job(1, 11)],
                                      {1: [self.RECHUTE] + [("warning", "Autre", "x")] * 9})
        self.assertEqual(code, 1)
        self.assertIn("a pu en perdre", sortie)

    def test_liste_de_robots_vide_est_une_erreur(self):
        robots = self.tmp / "vide.yml"
        robots.write_text("on:\n  push:\n", encoding="utf-8")
        with mock.patch.dict(os.environ, self.ENV), mock.patch.object(ti, "api", side_effect=AssertionError("aucun appel")), \
                redirect_stdout(io.StringIO()):
            self.assertEqual(ti.main(["signaler-commit", "--liste", str(self.liste), "--robots", str(robots)]), 1)

    def test_la_vraie_liste_de_robots_est_lue(self):
        robots = ti.robots_suivis(os.path.join(RACINE, ".github", "workflows", "tests-instables.yml"))
        self.assertIn("Compilation et tests", robots)
        self.assertIn("Mesures des sources (banc RS)", robots)


class AppelsApi(unittest.TestCase):
    def test_panne_passagere_ou_limite_de_debit_nouvel_essai(self):
        reponses = [urllib.error.HTTPError("u", 502, "x", {}, None),
                    urllib.error.HTTPError("u", 403, "x", {"X-RateLimit-Remaining": "0"}, None)]

        class Reponse:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self):
                return b'{"ok": 1}'

        def ouvrir(req, timeout):
            if reponses:
                raise reponses.pop(0)
            return Reponse()
        with mock.patch.dict(os.environ, {"GH_TOKEN": "x"}), mock.patch.object(ti.urllib.request, "urlopen", side_effect=ouvrir), \
                mock.patch.object(ti.time, "sleep") as dort:
            self.assertEqual(ti.api("GET", "x"), {"ok": 1})
        self.assertEqual(dort.call_count, 2)

    def test_un_post_n_est_pas_relance_apres_une_panne(self):
        with mock.patch.dict(os.environ, {"GH_TOKEN": "x"}), \
                mock.patch.object(ti.urllib.request, "urlopen", side_effect=urllib.error.HTTPError("u", 502, "x", {}, None)), \
                mock.patch.object(ti.time, "sleep") as dort:
            with self.assertRaises(urllib.error.HTTPError):
                ti.api("POST", "x", {"body": "b"})
        dort.assert_not_called()

    def test_limite_de_debit_attend_son_renouvellement(self):
        self.assertEqual(ti.attente_debit({"X-RateLimit-Reset": "1100"}, 1000), 105)
        self.assertEqual(ti.attente_debit({"Retry-After": "30"}, 0), 31)
        self.assertEqual(ti.attente_debit({"X-RateLimit-Reset": "900"}, 1000), 1)  # déjà passée
        self.assertEqual(ti.attente_debit({}, 0), ti.ATTENTES[-1])

    def test_limite_trop_lointaine_echoue_sans_attendre(self):
        refus = urllib.error.HTTPError("u", 403, "x", {"X-RateLimit-Remaining": "0", "Retry-After": str(ti.ATTENTE_LIMITE_MAX)}, None)
        dormi = []
        ti._attendu[0] = 0
        with mock.patch.dict(os.environ, {"GH_TOKEN": "x"}), mock.patch.object(ti.urllib.request, "urlopen", side_effect=refus), \
                mock.patch.object(ti.time, "sleep", side_effect=dormi.append), self.assertRaises(urllib.error.HTTPError):
            ti.api("GET", "x")
        self.assertEqual(dormi, [])

    def test_un_refus_403_hors_limite_de_debit_n_est_pas_relance(self):
        with mock.patch.dict(os.environ, {"GH_TOKEN": "x"}), \
                mock.patch.object(ti.urllib.request, "urlopen",
                                  side_effect=urllib.error.HTTPError("u", 403, "x", {"X-RateLimit-Remaining": "42"}, None)), \
                mock.patch.object(ti.time, "sleep") as dort:
            with self.assertRaises(urllib.error.HTTPError):
                ti.api("GET", "x")
        dort.assert_not_called()

    def test_erreur_definitive_sans_nouvel_essai(self):
        with mock.patch.dict(os.environ, {"GH_TOKEN": "x"}), \
                mock.patch.object(ti.urllib.request, "urlopen", side_effect=urllib.error.HTTPError("u", 404, "x", {}, None)), \
                mock.patch.object(ti.time, "sleep") as dort:
            with self.assertRaises(urllib.error.HTTPError):
                ti.api("GET", "x")
        dort.assert_not_called()


class Branchement(unittest.TestCase):
    def test_gradle_appelle_le_script_et_garde_le_mode_strict_sans_python(self):
        with open(os.path.join(RACINE, "build.gradle.kts"), encoding="utf-8") as fh:
            gradle = fh.read()
        self.assertIn('".github/scripts/tests-instables.py"', gradle)
        self.assertIn("val python = python3 ?: return@configureEach", gradle)
        self.assertIn("souple = ignoreFailures", gradle)

    def test_gradle_refuse_des_rapports_qui_cacheraient_les_relances(self):
        with open(os.path.join(RACINE, "build.gradle.kts"), encoding="utf-8") as fh:
            gradle = fh.read()
        self.assertIn("!xml.required.get() || xml.mergeReruns.get()", gradle)
        self.assertIn('withPropertyName("scriptInstables")', gradle)

    def test_chaque_robot_qui_lance_ces_tests_est_suivi(self):
        workflows = os.path.join(RACINE, ".github", "workflows")
        with open(os.path.join(workflows, "tests-instables.yml"), encoding="utf-8") as fh:
            signal = fh.read()
        self.assertIn("issues: write", signal)
        for nom in os.listdir(workflows):
            with open(os.path.join(workflows, nom), encoding="utf-8") as fh:
                texte = fh.read()
            if re.search(r"gradlew[^\n]*?(:net-(bittorrent|ed2k):test|\stest(\s|$)|koverXmlReport)", texte):
                titre = re.search(r"^name: (.+)$", texte, re.M).group(1).strip()
                self.assertIn(f"      - {titre}\n", signal, nom)

    def test_un_robot_saute_n_occupe_pas_de_machine_mais_un_annule_reste_lu(self):
        with open(os.path.join(RACINE, ".github", "workflows", "tests-instables.yml"), encoding="utf-8") as fh:
            signal = fh.read()
        gardes = re.findall(r"^    if: (.+)$", signal, re.M)
        self.assertEqual(gardes, ["github.event.workflow_run.conclusion != 'skipped' && github.event.workflow_run.event != 'pull_request'"])
        self.assertNotIn("cancelled", gardes[0])

    def test_sur_une_pr_le_verdict_signale_au_verdict_final(self):
        workflows = os.path.join(RACINE, ".github", "workflows")
        with open(os.path.join(workflows, "verdict.yml"), encoding="utf-8") as fh:
            verdict = fh.read()
        self.assertIn("issues: write", verdict)
        etape = verdict[verdict.index("- name: Tests instables signalés"):]
        etape = etape[:etape.index("\n  revoir:")]
        self.assertIn("if: always() && github.event.workflow_run.event != 'merge_group'", etape)
        self.assertIn("ETAT: ${{ steps.verdict.outputs.etat }}", etape)
        self.assertIn("RUN_ID: ${{ github.event.workflow_run.id }}", etape)
        self.assertIn("signaler-commit --liste config/tests-instables.txt --robots .github/workflows/tests-instables.yml", etape)
        self.assertNotIn("continue-on-error", etape)  # un signalement manqué se voit (job rouge)
        # chaque robot suivi déclenche aussi le verdict : aucune fin de robot de PR n'est perdue
        robots = ti.robots_suivis(os.path.join(workflows, "tests-instables.yml"))
        self.assertGreaterEqual(len(robots), 6)
        for nom in robots:
            self.assertIn(f"      - {nom}\n", verdict[:verdict.index("types: [completed]")], nom)

if __name__ == "__main__":
    unittest.main()
