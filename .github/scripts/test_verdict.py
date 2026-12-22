#!/usr/bin/env python3
"""Tests du verdict unique « Tous les robots » (verdict.py), un test par règle."""
import datetime
import importlib.util
import os
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("verdict", os.path.join(ICI, "verdict.py"))
verdict = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verdict)

MAINTENANT = datetime.datetime(2026, 12, 15, 12, 0, 0, tzinfo=datetime.timezone.utc)


def run(nom, status="completed", conclusion="success", tentative=1, fini_il_y_a=900, cree="2026-12-15T10:00:00Z"):
    fin = (MAINTENANT - datetime.timedelta(seconds=fini_il_y_a)).strftime("%Y-%m-%dT%H:%M:%SZ")
    return {"name": nom, "status": status, "conclusion": conclusion if status == "completed" else None,
            "run_attempt": tentative, "updated_at": fin, "created_at": cree}


class TestVerdict(unittest.TestCase):
    def test_tout_vert_donne_succes(self):
        etat, desc, attente = verdict.decider([run("A"), run("B", conclusion="skipped")], set(), MAINTENANT)
        self.assertEqual((etat, attente), ("success", 0))
        self.assertIn("2 robots verts", desc)

    def test_un_robot_en_cours_garde_en_attente(self):
        etat, desc, _ = verdict.decider([run("A"), run("Tests sur Android", status="in_progress")], set(), MAINTENANT)
        self.assertEqual(etat, "pending")
        self.assertIn("Tests sur Android", desc)

    def test_echec_ancien_donne_echec(self):
        etat, desc, attente = verdict.decider([run("A"), run("Qualité du code", conclusion="failure")], set(), MAINTENANT)
        self.assertEqual((etat, attente), ("failure", 0))
        self.assertIn("Qualité du code", desc)

    def test_echec_recent_attend_la_relance(self):
        _, _, attente = verdict.decider([run("A", conclusion="failure", fini_il_y_a=30)], set(), MAINTENANT)
        self.assertGreater(attente, 500)

    def test_echec_recent_deja_relance_deux_fois_est_final(self):
        etat, _, attente = verdict.decider([run("A", conclusion="failure", tentative=3, fini_il_y_a=10)], set(), MAINTENANT)
        self.assertEqual((etat, attente), ("failure", 0))

    def test_annule_n_est_jamais_vert(self):
        etat, _, _ = verdict.decider([run("A", conclusion="cancelled")], set(), MAINTENANT)
        self.assertEqual(etat, "failure")

    def test_robot_absent_de_la_file_est_un_echec(self):
        etat, desc, _ = verdict.decider([run("A")], {"A", "Tests sur Android"}, MAINTENANT)
        self.assertEqual(etat, "failure")
        self.assertIn("Tests sur Android", desc)

    def test_robots_sans_test_ignores(self):
        etat, _, _ = verdict.decider([run("A"), run("Étiquettes des PR", status="in_progress")], set(), MAINTENANT)
        self.assertEqual(etat, "success")

    def test_derniere_execution_du_robot_compte(self):
        runs = [run("A", conclusion="failure", cree="2026-12-15T09:00:00Z"), run("A", cree="2026-12-15T10:00:00Z")]
        self.assertEqual(verdict.decider(runs, set(), MAINTENANT)[0], "success")

    def test_aucun_robot_reste_en_attente(self):
        self.assertEqual(verdict.decider([], set(), MAINTENANT)[0], "pending")

    def test_attendus_lus_dans_les_workflows(self):
        with tempfile.TemporaryDirectory() as d:
            for nom, texte in {"a.yml": "name: Robot A\non:\n  merge_group:\n    types: [checks_requested]\n",
                               "b.yml": "name: 'Robot B'\non:\n  pull_request:\n",
                               "c.yml": "name: Verdict des robots\non:\n  merge_group:\n"}.items():
                with open(os.path.join(d, nom), "w", encoding="utf-8") as fh:
                    fh.write(texte)
            self.assertEqual(verdict.attendus_file(d), {"Robot A"})

    def test_textes_de_la_pr_comptent_avec_la_pr(self):
        vu = []

        def faux(methode, chemin, corps=None):
            vu.append(chemin)
            ev = "pull_request_target" if "event=pull_request_target" in chemin else "pull_request"
            return {"workflow_runs": [dict(run("Données personnelles"), event=ev)]}
        ancien, verdict.api = verdict.api, faux
        try:
            runs = verdict.executions("o/d", "abc", "pull_request")
        finally:
            verdict.api = ancien
        self.assertEqual(sorted(r["name"] for r in runs), ["Données personnelles", "Données personnelles [pull_request_target]"])
        self.assertEqual(len(vu), 2)

    def test_sans_robot_pull_request_target_rien_n_est_lu(self):
        """Plus aucun robot ne déclare pull_request_target : ses anciennes exécutions (échec au
        démarrage d'avant la correction) ne sont pas lues ; un robot « pull_request » du même nom
        que l'ancien job n'est jamais confondu avec elles."""
        vu = []

        def faux(methode, chemin, corps=None):
            vu.append(chemin)
            return {"workflow_runs": [run("Données personnelles (textes de la PR)")]}
        ancien, verdict.api = verdict.api, faux
        try:
            runs = verdict.executions("o/d", "abc", "pull_request", avec_cible=False)
        finally:
            verdict.api = ancien
        self.assertEqual([r["name"] for r in runs], ["Données personnelles (textes de la PR)"])
        self.assertEqual(len(vu), 1)
        self.assertNotIn("pull_request_target", vu[0])

    def test_declencheur_pull_request_target_detecte(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "a.yml"), "w", encoding="utf-8") as f:
                f.write("name: A\non:\n  pull_request:\n")
            self.assertFalse(verdict.declare_pull_request_target(d))
            with open(os.path.join(d, "b.yml"), "w", encoding="utf-8") as f:
                f.write("name: B\non:\n  pull_request_target:\n    types: [opened]\n")
            self.assertTrue(verdict.declare_pull_request_target(d))
        # Sur ce dépôt, plus aucun robot ne le déclare (GitHub le refuse sur un dépôt public).
        self.assertFalse(verdict.declare_pull_request_target(os.path.join(os.path.dirname(__file__), "..", "workflows")))

    def test_panne_passagere_de_l_api_reessayee(self):
        essais = []

        def appel(methode, chemin, corps=None):
            essais.append(1)
            if len(essais) < 3:
                raise verdict.urllib.error.URLError("coupure")
            return {"ok": True}
        ancien, verdict.appel = verdict.appel, appel
        ancien_sleep, verdict.time.sleep = verdict.time.sleep, lambda s: None
        try:
            self.assertEqual(verdict.api("GET", "x"), {"ok": True})
        finally:
            verdict.appel, verdict.time.sleep = ancien, ancien_sleep
        self.assertEqual(len(essais), 3)

    def test_vrais_workflows_de_la_file(self):
        attendus = verdict.attendus_file(os.path.join(ICI, "..", "workflows"))
        for nom in ("Compilation et tests", "Tests sur Android", "Qualité du code", "CodeQL", "Android Lint"):
            self.assertIn(nom, attendus)


class RobotDeForme(unittest.TestCase):
    def test_le_correctif_de_forme_ne_compte_pas_dans_le_verdict(self):
        # informatif : un téléchargement raté de Detekt ne doit pas rougir « Tous les robots »
        self.assertIn("Corrections de forme", verdict.IGNORES)
        with open(os.path.join(ICI, "..", "workflows", "forme.yml"), encoding="utf-8") as fh:
            self.assertIn("name: Corrections de forme\n", fh.read())


if __name__ == "__main__":
    unittest.main()
