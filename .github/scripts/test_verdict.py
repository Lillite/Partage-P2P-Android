#!/usr/bin/env python3
"""Tests du verdict unique « Tous les robots » (verdict.py), un test par règle."""
import datetime
import importlib.util
import os
import re
import tempfile
import unittest
from unittest import mock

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
    def setUp(self):
        verdict._jobs_lus.clear()  # lectures des jobs gardées pour toute une exécution du verdict
        verdict._attente_limite[0] = 0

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

    def test_annule_ou_hors_delai_recent_est_final_sans_attendre(self):
        # relance.yml ne relance qu'un « failure » : attendre une exécution annulée garderait une
        # machine jusqu'à 10 min pour rien (chaque commit remplacé d'une PR)
        for conclusion in ("cancelled", "timed_out", "startup_failure"):
            etat, desc, attente = verdict.decider([run("A"), run("B", conclusion=conclusion, fini_il_y_a=10)], set(), MAINTENANT)
            self.assertEqual((etat, attente), ("failure", 0), conclusion)
            self.assertIn("B (%s)" % conclusion, desc)

    def test_echec_recent_deja_relance_deux_fois_est_final(self):
        etat, _, attente = verdict.decider([run("A", conclusion="failure", tentative=3, fini_il_y_a=10)], set(), MAINTENANT)
        self.assertEqual((etat, attente), ("failure", 0))

    def jumeaux(self, succes_cree, succes_fini_il_y_a, annule_cree="2026-12-24T13:17:47Z", sha_succes="a"):
        succes = dict(run("Données personnelles (textes de la PR)", cree=succes_cree, fini_il_y_a=succes_fini_il_y_a), id=1, head_sha=sha_succes)
        annule = dict(run("Données personnelles (textes de la PR)", conclusion="cancelled", cree=annule_cree), id=2, head_sha="a",
                      jamais_lancee=True)
        return [succes, annule]

    def test_annule_remplace_par_son_jumeau_reussi_est_vert(self):
        # PR 310 : deux exécutions à la même seconde (13:17:47), l'une réussie, l'autre annulée
        runs = self.jumeaux("2026-12-24T13:17:47Z", 0)
        for r in runs:
            r["updated_at"] = "2026-12-24T13:40:00Z" if r["id"] == 1 else "2026-12-24T13:17:48Z"
        etat, desc, _ = verdict.decider(runs, set(), MAINTENANT)
        self.assertEqual(etat, "success", desc)

    def test_ancien_succes_ne_cache_pas_une_annulation_plus_recente(self):
        # le texte a changé après le succès : l'annulation de la nouvelle exécution reste bloquante
        runs = self.jumeaux("2026-12-24T13:00:00Z", 0, annule_cree="2026-12-24T13:20:00Z")
        runs[0]["updated_at"] = "2026-12-24T13:05:00Z"
        etat, desc, _ = verdict.decider(runs, set(), MAINTENANT)
        self.assertEqual(etat, "failure", desc)
        self.assertIn("cancelled", desc)

    def test_succes_d_un_autre_commit_ne_remplace_pas(self):
        runs = self.jumeaux("2026-12-24T13:17:47Z", 0, sha_succes="b")
        runs[0]["updated_at"] = "2026-12-24T13:40:00Z"
        self.assertEqual(verdict.decider(runs, set(), MAINTENANT)[0], "failure")

    def test_annule_en_cours_de_route_reste_bloquant(self):
        # arrêtée après avoir lancé des pas (à la main, délai) : jamais remplacée
        runs = self.jumeaux("2026-12-24T13:17:47Z", 0)
        runs[1]["jamais_lancee"] = False
        self.assertEqual(verdict.decider(runs, set(), MAINTENANT)[0], "failure")

    def test_jumeau_du_meme_instant_remplace_quel_que_soit_son_id(self):
        runs = self.jumeaux("2026-12-24T13:17:47Z", 0)
        runs[0]["id"], runs[1]["id"] = 9, 2  # la réussie a le plus grand id : déjà la dernière
        self.assertEqual(verdict.decider(runs, set(), MAINTENANT)[0], "success")

    def test_robot_lourd_jamais_remplace(self):
        # une exécution de brouillon réussit en sautant ses jobs lourds : elle ne vaut pas l'exécution « prête »
        runs = self.jumeaux("2026-12-24T13:17:47Z", 0)
        nom = runs[0]["name"]
        etat, desc, _ = verdict.decider(runs, set(), MAINTENANT, noms_lourds=frozenset({nom}))
        self.assertEqual(etat, "failure", desc)

    def test_annulation_seule_ou_vrai_echec_restent_bloquants(self):
        seule = [dict(run("A", conclusion="cancelled"), head_sha="a", jamais_lancee=True)]
        self.assertEqual(verdict.decider(seule, set(), MAINTENANT)[0], "failure")
        # un vrai échec n'est jamais remplacé, même par un succès lancé en même temps
        echec = [dict(run("A"), id=1, head_sha="a"), dict(run("A", conclusion="failure"), id=2, head_sha="a")]
        self.assertEqual(verdict.decider(echec, set(), MAINTENANT)[0], "failure")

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

    def test_annulee_relue_pour_savoir_si_elle_a_lance_un_pas(self):
        vu = []

        def faux(methode, chemin, corps=None):
            vu.append(chemin)
            if "/jobs" in chemin:
                return {"jobs": [] if "/runs/2/" in chemin else [{"steps": [{"name": "x"}]}]}
            return {"workflow_runs": [dict(run("A", conclusion="cancelled"), id=2), dict(run("B", conclusion="cancelled"), id=3),
                                      dict(run("C"), id=4)]}
        ancien, verdict.api = verdict.api, faux
        try:
            runs = verdict.executions("o/d", "abc", "pull_request", avec_cible=False)
        finally:
            verdict.api = ancien
        par = {r["name"]: r for r in runs}
        self.assertTrue(par["A"]["jamais_lancee"])
        self.assertFalse(par["B"]["jamais_lancee"])
        self.assertNotIn("jamais_lancee", par["C"])
        self.assertEqual(sum("/jobs" in c for c in vu), 2)  # seules les annulées sont relues

    def test_annulee_illisible_reste_bloquante(self):
        import urllib.error

        def faux(methode, chemin, corps=None):
            if "/jobs" in chemin:
                raise urllib.error.HTTPError(chemin, 404, "Not Found", {}, None)
            return {"workflow_runs": [dict(run("A", conclusion="cancelled"), id=2)]}
        ancien, verdict.api = verdict.api, faux
        try:
            runs = verdict.executions("o/d", "abc", "pull_request", avec_cible=False)
        finally:
            verdict.api = ancien
        self.assertFalse(runs[0]["jamais_lancee"])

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


class TestReglesQualite(unittest.TestCase):
    """Règles de Detekt changées sur main après le test d'une PR (22 déc. 2026 : main rouge)."""

    def runs(self, cree_qualite="2026-12-22T01:00:00Z"):
        return [run("A"), run(verdict.QUALITE, cree=cree_qualite)]

    def test_regles_inchangees_le_verdict_reste_vert(self):
        etat, _, _ = verdict.decider(self.runs(), set(), MAINTENANT, None)
        self.assertEqual(etat, "success")

    def test_regles_changees_apres_le_test_donne_un_echec_qui_dit_quoi_faire(self):
        etat, desc, attente = verdict.decider(self.runs(), set(), MAINTENANT, ("2026-12-22T03:18:52Z", "88b478fe" + "0" * 32))
        self.assertEqual((etat, attente), ("failure", 0))
        self.assertIn("à retester", desc)
        self.assertIn("88b478f", desc)
        self.assertIn("reprendre main dans la PR", desc)
        self.assertLessEqual(len(desc), 139)  # tient dans un statut GitHub sans être coupé

    def test_regles_changees_avant_le_test_restent_vertes(self):
        etat, _, _ = verdict.decider(self.runs("2026-12-22T04:00:00Z"), set(), MAINTENANT, ("2026-12-22T03:18:52Z", "a" * 40))
        self.assertEqual(etat, "success")

    def test_un_robot_rouge_reste_l_echec_affiche(self):
        runs = [run("A", conclusion="failure"), run(verdict.QUALITE)]
        _, desc, _ = verdict.decider(runs, set(), MAINTENANT, ("2026-12-22T03:18:52Z", "a" * 40))
        self.assertIn("en échec : A", desc)

    def test_pr_sans_robot_de_qualite_non_concernee(self):
        etat, _, _ = verdict.decider([run("A")], set(), MAINTENANT, ("2026-12-22T03:18:52Z", "a" * 40))
        self.assertEqual(etat, "success")

    def test_diff_de_version_qui_touche_detekt(self):
        self.assertTrue(verdict.touche_detekt('@@ -11 +11 @@\n-detekt = "2.0.0-alpha.7"\n+detekt = "2.0.0-alpha.8"'))
        self.assertFalse(verdict.touche_detekt('@@ -3 +3 @@\n-wire = "7.2.1"\n+wire = "7.2.2"\n detekt = "2.0.0-alpha.8"'))
        self.assertFalse(verdict.touche_detekt(None))

    def _api(self, regles, versions, details):
        def api(methode, chemin, corps=None):
            if "path=config/detekt" in chemin:
                self.assertIn("since=2026-12-22T01:00:00Z", chemin)
                return regles
            if "path=gradle/libs.versions.toml" in chemin:
                return versions
            return details[chemin.rsplit("/", 1)[1]]
        return api

    def commit(self, sha, date):
        return {"sha": sha, "commit": {"committer": {"date": date}}}

    def test_ligne_de_base_changee_apres_le_test(self):
        api = self._api([self.commit("b" * 40, "2026-12-22T02:00:00Z")], [], {})
        with mock.patch.object(verdict, "api", side_effect=api):
            self.assertEqual(verdict.changement_regles("o/d", "2026-12-22T01:00:00Z"), ("2026-12-22T02:00:00Z", "b" * 40))

    def test_version_de_detekt_changee_apres_le_test(self):
        verdict._DETEKT.clear()
        versions = [self.commit("c" * 40, "2026-12-22T03:00:00Z"), self.commit("d" * 40, "2026-12-22T02:30:00Z")]
        details = {"c" * 40: {"files": [{"filename": "gradle/libs.versions.toml", "patch": '-wire = "1"\n+wire = "2"'}]},
                   "d" * 40: {"files": [{"filename": "gradle/libs.versions.toml", "patch": '-detekt = "a7"\n+detekt = "a8"'}]}}
        with mock.patch.object(verdict, "api", side_effect=self._api([], versions, details)):
            self.assertEqual(verdict.changement_regles("o/d", "2026-12-22T01:00:00Z"), ("2026-12-22T02:30:00Z", "d" * 40))

    def test_autre_mise_a_jour_de_version_non_comptee(self):
        verdict._DETEKT.clear()
        versions = [self.commit("c" * 40, "2026-12-22T03:00:00Z")]
        details = {"c" * 40: {"files": [{"filename": "gradle/libs.versions.toml", "patch": '-wire = "1"\n+wire = "2"'}]}}
        with mock.patch.object(verdict, "api", side_effect=self._api([], versions, details)):
            self.assertIsNone(verdict.changement_regles("o/d", "2026-12-22T01:00:00Z"))

    def test_rien_change_depuis_le_test(self):
        with mock.patch.object(verdict, "api", side_effect=self._api([], [], {})):
            self.assertIsNone(verdict.changement_regles("o/d", "2026-12-22T01:00:00Z"))

    def test_prevenir_une_seule_fois_par_changement(self):
        regles = ("2026-12-22T03:18:52Z", "e" * 40)
        postes = []

        def api(methode, chemin, corps=None):
            if methode == "POST":
                postes.append(corps["body"])
                return {}
            return [{"body": b} for b in postes]
        with mock.patch.object(verdict, "api", side_effect=api):
            self.assertTrue(verdict.prevenir("o/d", 7, regles, "à retester : x"))
            self.assertFalse(verdict.prevenir("o/d", 7, regles, "à retester : x"))
        self.assertEqual(len(postes), 1)
        self.assertIn("fusionner main dans la branche de la PR", postes[0])
        self.assertIn("Une relance du robot ne suffit pas", postes[0])

    def _principal(self, regles, commentaire_refuse=False):
        ecrits = []

        def api(methode, chemin, corps=None):
            if methode == "POST":
                if commentaire_refuse and "/comments" in chemin:
                    raise verdict.urllib.error.HTTPError(chemin, 403, "Forbidden", {}, None)
                ecrits.append((chemin, corps))
                return {}
            if chemin.endswith("/pulls"):
                return [{"number": 7, "state": "open", "head": {"sha": "a" * 40}}]
            return []
        env = {"DEPOT": "o/d", "SHA": "a" * 40, "EVENEMENT": "pull_request", "GH_TOKEN": "x"}
        with mock.patch.dict(os.environ, env), \
                mock.patch.object(verdict, "executions", return_value=self.runs()), \
                mock.patch.object(verdict, "regles_pour", return_value=regles), \
                mock.patch.object(verdict, "api", side_effect=api):
            self.assertEqual(verdict.principal(), 0)
        return ecrits

    def test_principal_sur_une_pr_testee_avant_pose_l_echec_et_previent(self):
        ecrits = self._principal(("2026-12-22T03:18:52Z", "f" * 40))
        self.assertEqual(ecrits[0][0], "repos/o/d/statuses/" + "a" * 40)
        self.assertEqual(ecrits[0][1]["state"], "failure")
        self.assertIn("à retester", ecrits[0][1]["description"])
        self.assertEqual(ecrits[1][0], "repos/o/d/issues/7/comments")

    def test_principal_sans_changement_reste_vert_sans_commentaire(self):
        ecrits = self._principal(None)
        self.assertEqual([e[1]["state"] for e in ecrits], ["success"])

    def test_commentaire_refuse_ne_fait_pas_echouer_le_verdict(self):
        ecrits = self._principal(("2026-12-22T03:18:52Z", "f" * 40), commentaire_refuse=True)
        self.assertEqual(ecrits[0][1]["state"], "failure")

    def test_commit_de_version_sans_diff_lisible_compte_comme_un_changement(self):
        verdict._DETEKT.clear()
        versions = [self.commit("9" * 40, "2026-12-22T03:00:00Z")]
        details = {"9" * 40: {"files": [{"filename": "gradle/libs.versions.toml"}]}}
        with mock.patch.object(verdict, "api", side_effect=self._api([], versions, details)):
            self.assertEqual(verdict.changement_regles("o/d", "2026-12-22T01:00:00Z"), ("2026-12-22T03:00:00Z", "9" * 40))

    def test_detail_d_un_commit_lu_une_seule_fois(self):
        verdict._DETEKT.clear()
        versions = [self.commit("8" * 40, "2026-12-22T03:00:00Z")]
        appels = []
        details = {"8" * 40: {"files": [{"filename": "gradle/libs.versions.toml", "patch": '-wire = "1"\n+wire = "2"'}]}}
        api = self._api([], versions, details)

        def compte(methode, chemin, corps=None):
            appels.append(chemin)
            return api(methode, chemin, corps)
        with mock.patch.object(verdict, "api", side_effect=compte):
            verdict.changement_regles("o/d", "2026-12-22T01:00:00Z")
            verdict.changement_regles("o/d", "2026-12-22T01:00:00Z")
        self.assertEqual(sum(1 for c in appels if c.endswith("8" * 40)), 1)

    def test_push_sur_main_revoit_et_previent_les_pr_testees_avant(self):
        ecrits = []
        qualite_ancien = dict(run(verdict.QUALITE, cree="2026-12-22T01:00:00Z"), id=1)
        qualite_recent = dict(run(verdict.QUALITE, cree="2026-12-22T05:00:00Z"), id=2)

        def executions(depot, sha, ev, cible):
            return [qualite_ancien] if sha == "1" * 40 else [qualite_recent]

        def regles_pour(depot, runs):
            q = runs[0]
            return ("2026-12-22T03:18:52Z", "f" * 40) if q["created_at"] < "2026-12-22T03:18:52Z" else None

        def api(methode, chemin, corps=None):
            if chemin.startswith("repos/o/d/pulls?"):
                return [{"number": 1, "head": {"sha": "1" * 40}}, {"number": 2, "head": {"sha": "2" * 40}}]
            if methode == "POST":
                ecrits.append(chemin)
                return {}
            return []
        with mock.patch.object(verdict, "executions", side_effect=executions), \
                mock.patch.object(verdict, "regles_pour", side_effect=regles_pour), \
                mock.patch.object(verdict, "api", side_effect=api), \
                mock.patch.object(verdict, "declare_pull_request_target", return_value=False):
            verdict.revoir_ouvertes("o/d", ".")
        self.assertEqual(ecrits, ["repos/o/d/statuses/" + "1" * 40, "repos/o/d/issues/1/comments"])


GARDE = "github.event_name != 'pull_request' || !github.event.pull_request.draft"


class RobotsLourdsSurPrPretes(unittest.TestCase):
    """Choix du mainteneur (22 déc.) : robots lourds sautés en brouillon, lancés au passage en prête ;
    le verdict ne passe jamais au vert sans eux."""

    LOURDS = frozenset({"Compilation et tests", "Tests sur Android"})

    def pr(self, nom, **k):
        return dict(run(nom, **k), event="pull_request")

    def test_brouillon_reste_en_attente_meme_tout_vert(self):
        runs = [self.pr("Origines"), self.pr("Compilation et tests", conclusion="skipped")]
        etat, desc, attente = verdict.decider(runs, set(), MAINTENANT, brouillon=True, noms_lourds=self.LOURDS)
        self.assertEqual((etat, attente), ("pending", 0))
        self.assertIn("brouillon", desc)

    def test_brouillon_avec_un_robot_leger_rouge_donne_echec(self):
        runs = [self.pr("Origines", conclusion="failure"), self.pr("Compilation et tests", conclusion="skipped")]
        etat, desc, _ = verdict.decider(runs, set(), MAINTENANT, brouillon=True, noms_lourds=self.LOURDS)
        self.assertEqual(etat, "failure")
        self.assertIn("Origines", desc)

    def test_pr_prete_avec_robot_lourd_saute_du_brouillon_reste_en_attente(self):
        runs = [self.pr("Origines"), self.pr("Compilation et tests"),
                self.pr("Tests sur Android", conclusion="skipped")]
        etat, desc, _ = verdict.decider(runs, set(), MAINTENANT, noms_lourds=self.LOURDS)
        self.assertEqual(etat, "pending")
        self.assertIn("Tests sur Android", desc)

    def test_pr_prete_relancee_compte_la_derniere_execution(self):
        runs = [self.pr("Tests sur Android", conclusion="skipped", cree="2026-12-15T09:00:00Z"),
                self.pr("Tests sur Android", cree="2026-12-15T10:00:00Z"), self.pr("Compilation et tests")]
        etat, _, _ = verdict.decider(runs, set(), MAINTENANT, noms_lourds=self.LOURDS)
        self.assertEqual(etat, "success")

    def test_execution_sautee_ne_cache_pas_la_vraie(self):
        # PR 216 : commit poussé en brouillon puis passage en prête 4 s après, deux exécutions à la
        # même seconde ; la sautée ne doit ni masquer la vraie, ni la remplacer si elle est plus récente.
        vraie = self.pr("Compilation et tests")
        sautee = self.pr("Compilation et tests", conclusion="skipped")
        self.assertEqual(verdict.decider([sautee, vraie], set(), MAINTENANT, noms_lourds=self.LOURDS)[0], "success")
        self.assertEqual(verdict.decider([vraie, sautee], set(), MAINTENANT, noms_lourds=self.LOURDS)[0], "success")
        vraie = dict(self.pr("Compilation et tests"), id=1)
        sautee = dict(self.pr("Compilation et tests", conclusion="skipped", cree="2026-12-15T11:00:00Z"), id=2)
        self.assertEqual(verdict.decider([sautee, vraie], set(), MAINTENANT, noms_lourds=self.LOURDS)[0], "success")

    def test_meme_seconde_le_plus_grand_id_gagne(self):
        a = dict(self.pr("Origines", conclusion="failure"), id=5)
        b = dict(self.pr("Origines"), id=9)
        self.assertEqual(verdict.decider([a, b], set(), MAINTENANT)[0], "success")
        self.assertEqual(verdict.decider([b, dict(a, id=10)], set(), MAINTENANT)[0], "failure")

    def test_groupe_de_concurrence_separe_le_brouillon(self):
        dossier = os.path.join(ICI, "..", "workflows")
        for f in sorted(os.listdir(dossier)):
            if not f.endswith((".yml", ".yaml")):
                continue
            texte = open(os.path.join(dossier, f), encoding="utf-8").read()
            if verdict.GARDE_BROUILLON not in texte:
                continue
            m = re.search(r"^concurrency:\n(?:  #.*\n)*  group: (.*)$", texte, flags=re.M)
            self.assertIsNotNone(m, f)
            self.assertTrue(m.group(1).endswith("-${{ github.event.pull_request.draft && 'brouillon' || 'pret' }}"),
                            "%s : groupe %s" % (f, m.group(1)))

    def test_robot_leger_saute_reste_vert(self):
        runs = [self.pr("Compilation et tests"), self.pr("Origines", conclusion="skipped")]
        self.assertEqual(verdict.decider(runs, set(), MAINTENANT, noms_lourds=self.LOURDS)[0], "success")

    def test_file_de_fusion_non_concernee(self):
        runs = [dict(run("Compilation et tests", conclusion="skipped"), event="merge_group")]
        self.assertEqual(verdict.decider(runs, set(), MAINTENANT, noms_lourds=self.LOURDS)[0], "success")

    def test_lourds_lus_dans_les_workflows(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "a.yml"), "w", encoding="utf-8") as f:
                f.write("name: Lourd\njobs:\n  x:\n    if: github.event_name != 'pull_request' || !github.event.pull_request.draft\n")
            with open(os.path.join(d, "b.yml"), "w", encoding="utf-8") as f:
                f.write("name: Léger\njobs:\n  x:\n    runs-on: ubuntu-24.04\n")
            self.assertEqual(verdict.lourds(d), {"Lourd"})

    def test_lourds_du_depot(self):
        noms = verdict.lourds(os.path.join(ICI, "..", "workflows"))
        for n in ("Compilation et tests", "Tests sur Android", "Qualité du code", "Performances", "CodeQL"):
            self.assertIn(n, noms)
        self.assertNotIn("Android Lint", noms)

    def test_tous_les_jobs_des_robots_lourds_sont_gardes(self):
        dossier = os.path.join(ICI, "..", "workflows")
        for f in sorted(os.listdir(dossier)):
            texte = open(os.path.join(dossier, f), encoding="utf-8").read()
            if not f.endswith((".yml", ".yaml")) or verdict.GARDE_BROUILLON not in texte:
                continue
            self.assertIn("types: [opened, synchronize, reopened, ready_for_review]", texte, f)
            jobs = texte.split("\njobs:\n", 1)[1]
            noms = re.findall(r"^  ([A-Za-z0-9_-]+):$", jobs, flags=re.M)
            blocs = re.split(r"^  [A-Za-z0-9_-]+:$", jobs, flags=re.M)[1:]
            self.assertEqual(len(noms), len(blocs), f)
            for nom, bloc in zip(noms, blocs):
                cond = re.search(r"^    if: (?:>-\n((?:      .*\n)+)|(.*)$)", bloc, flags=re.M)
                self.assertIsNotNone(cond, "%s : job %s sans garde" % (f, nom))
                texte_if = " ".join((cond.group(1) or cond.group(2)).split())
                self.assertTrue(texte_if == GARDE or texte_if.endswith(") && (%s)" % GARDE),
                                "%s : job %s, garde absente ou mal reliée : %s" % (f, nom, texte_if))

    # Workflows qui portent un statut requis par la règle « Protection de main » (build, lint,
    # « Analyse (java-kotlin) » ; « Tous les robots » vient du verdict).
    PORTENT_UN_STATUT_REQUIS = ("build.yml", "codeql.yml", "lint.yml")

    def test_aucun_job_garde_n_a_un_nom_de_matrice(self):
        """PR 241 : une tâche sautée en brouillon garde son nom brut (« Analyse (${{ matrix.language }}) ») ;
        si cette exécution arrive après la vraie, GitHub ne voit plus le statut requis et refuse la
        fusion. Tout job gardé d'un workflow qui porte un statut requis a donc un nom fixe."""
        dossier = os.path.join(ICI, "..", "workflows")
        for f in self.PORTENT_UN_STATUT_REQUIS:
            texte = open(os.path.join(dossier, f), encoding="utf-8").read()
            if verdict.GARDE_BROUILLON not in texte:
                continue
            jobs = texte.split("\njobs:\n", 1)[1]
            for nom, bloc in zip(re.findall(r"^  ([A-Za-z0-9_-]+):$", jobs, flags=re.M),
                                 re.split(r"^  [A-Za-z0-9_-]+:$", jobs, flags=re.M)[1:]):
                titre = re.search(r"^    name: (.*)$", bloc, flags=re.M)
                self.assertFalse(titre and "${{" in titre.group(1),
                                 "%s : job %s gardé au nom variable (%s) : lui donner un nom fixe" % (f, nom, titre and titre.group(1)))

    def test_brouillon_lu_sur_la_pr(self):
        sha = "a" * 40
        with mock.patch.object(verdict, "api", return_value=[{"state": "open", "draft": True, "head": {"sha": sha}}]):
            self.assertTrue(verdict.est_brouillon("o/d", sha))
        with mock.patch.object(verdict, "api", return_value=[{"state": "open", "draft": False, "head": {"sha": sha}}]):
            self.assertFalse(verdict.est_brouillon("o/d", sha))
        with mock.patch.object(verdict, "api", return_value=[{"state": "open", "draft": True, "head": {"sha": "b" * 40}}]):
            self.assertFalse(verdict.est_brouillon("o/d", sha))

    def lancer_principal(self, evenement, runs, draft):
        appels = {"brouillon": 0, "statuts": []}

        def api(methode, chemin, corps=None):
            if "/pulls" in chemin and methode == "GET":
                appels["brouillon"] += 1
                return [{"state": "open", "draft": draft, "head": {"sha": "a" * 40}}]
            if methode == "POST":
                appels["statuts"].append(corps["state"])
            return {}
        env = {"DEPOT": "o/d", "SHA": "a" * 40, "EVENEMENT": evenement}
        with mock.patch.dict(os.environ, env, clear=False), \
                mock.patch.object(verdict, "api", side_effect=api), \
                mock.patch.object(verdict, "executions", return_value=runs), \
                mock.patch.object(verdict, "regles_pour", return_value=None), \
                mock.patch.object(verdict, "attendus_file", return_value=set()), \
                mock.patch.object(verdict, "declare_pull_request_target", return_value=False):
            os.environ.pop("GITHUB_OUTPUT", None)
            verdict.principal()
        return appels

    def test_principal_pr_en_brouillon_pose_en_attente(self):
        appels = self.lancer_principal("pull_request", [self.pr("Origines")], draft=True)
        self.assertEqual(appels["statuts"], ["pending"])

    def test_principal_pr_prete_avec_lourd_saute_pose_en_attente(self):
        runs = [self.pr("Origines"), self.pr("Compilation et tests", conclusion="skipped")]
        self.assertEqual(self.lancer_principal("pull_request", runs, draft=False)["statuts"], ["pending"])

    def test_principal_pr_prete_complete_pose_vert(self):
        runs = [self.pr("Origines"), self.pr("Compilation et tests")]
        self.assertEqual(self.lancer_principal("pull_request", runs, draft=False)["statuts"], ["success"])

    def test_principal_file_de_fusion_ne_lit_pas_le_brouillon(self):
        runs = [dict(run("Compilation et tests"), event="merge_group")]
        appels = self.lancer_principal("merge_group", runs, draft=True)
        self.assertEqual((appels["brouillon"], appels["statuts"]), (0, ["success"]))

    def test_brouillon_illisible_reste_en_attente(self):
        with mock.patch.object(verdict, "api", side_effect=OSError("panne")):
            self.assertTrue(verdict.est_brouillon("o/d", "a" * 40))


class EtatPourResume(unittest.TestCase):
    def test_a_retester_laisse_le_resume_tel_quel(self):
        self.assertEqual(verdict.etat_pour_resume("failure", "à retester : règles de Detekt changées sur main"), "retester")

    def test_un_vrai_echec_reste_un_echec(self):
        self.assertEqual(verdict.etat_pour_resume("failure", "en échec : Qualité du code (failure)"), "failure")

    def test_le_vert_reste_vert(self):
        self.assertEqual(verdict.etat_pour_resume("success", "15 robots verts"), "success")


class RobotDeForme(unittest.TestCase):
    def test_le_correctif_de_forme_ne_compte_pas_dans_le_verdict(self):
        # informatif : un téléchargement raté de Detekt ne doit pas rougir « Tous les robots »
        self.assertIn("Corrections de forme", verdict.IGNORES)
        with open(os.path.join(ICI, "..", "workflows", "forme.yml"), encoding="utf-8") as fh:
            self.assertIn("name: Corrections de forme\n", fh.read())



class ListeDesRobotsEcoutes(unittest.TestCase):
    """Chaque robot compté par le verdict doit, à sa fin, le recalculer (PR 222 : « Parité de la
    version optimisée » absent de la liste, verdict resté en attente alors que tout était vert)."""

    DOSSIER = os.path.join(ICI, "..", "workflows")

    def test_tout_robot_de_pr_est_ecoute_par_le_verdict(self):
        manquants = verdict.robots_de_pr(self.DOSSIER) - verdict.ecoutes(os.path.join(self.DOSSIER, "verdict.yml"))
        self.assertEqual(manquants, set(), "à ajouter sous workflow_run.workflows de verdict.yml : %s"
                         % ", ".join(sorted(manquants)))

    def test_la_liste_ne_nomme_que_des_robots_existants(self):
        noms = set()
        for f in os.listdir(self.DOSSIER):
            if f.endswith((".yml", ".yaml")):
                with open(os.path.join(self.DOSSIER, f), encoding="utf-8") as fh:
                    m = re.search(r"^name:\s*(.+?)\s*$", fh.read(), flags=re.M)
                if m:
                    noms.add(m.group(1).strip("'\""))
        inconnus = verdict.ecoutes(os.path.join(self.DOSSIER, "verdict.yml")) - noms
        self.assertEqual(inconnus, set(), "noms sans robot (faute de frappe ?) : %s" % ", ".join(sorted(inconnus)))

    def test_le_controle_repere_un_robot_oublie(self):
        with tempfile.TemporaryDirectory() as d:
            with open(os.path.join(d, "a.yml"), "w", encoding="utf-8") as fh:
                fh.write("name: Robot A\non:\n  pull_request:\n")
            with open(os.path.join(d, "b.yml"), "w", encoding="utf-8") as fh:
                fh.write("name: Robot B\non: pull_request\n")
            with open(os.path.join(d, "c.yml"), "w", encoding="utf-8") as fh:
                fh.write("name: Robot C\non:\n  merge_group:\n")
            with open(os.path.join(d, "d.yml"), "w", encoding="utf-8") as fh:
                fh.write("name: Robot D\non:\n  push:\n    branches: [main]\n")
            with open(os.path.join(d, "e.yml"), "w", encoding="utf-8") as fh:
                fh.write("name: Robot E\n\"on\":\n    pull_request :\n")
            with open(os.path.join(d, "verdict.yml"), "w", encoding="utf-8") as fh:
                fh.write("name: Verdict des robots\non:\n  workflow_run:\n    workflows:\n      - Robot A\n"
                         "    types: [completed]\n")
            self.assertEqual(verdict.robots_de_pr(d) - verdict.ecoutes(os.path.join(d, "verdict.yml")),
                             {"Robot B", "Robot C", "Robot E"})

    def test_tout_robot_ecoute_a_un_job_qui_tourne_sur_une_pr_prete(self):
        # verdict.yml ne recalcule rien à la fin d'une exécution entièrement sautée : un robot dont
        # tous les jobs pourraient sauter sur une PR prête laisserait le verdict en attente pour
        # toujours s'il finissait en dernier. Chacun garde donc un job sans condition, gardé du seul
        # brouillon, ou réservé aux PR.
        bloques = []
        ecoutes = verdict.ecoutes(os.path.join(self.DOSSIER, "verdict.yml"))
        for f in sorted(os.listdir(self.DOSSIER)):
            if not f.endswith((".yml", ".yaml")):
                continue
            texte = open(os.path.join(self.DOSSIER, f), encoding="utf-8").read()
            m = re.search(r"^name:\s*(.+?)\s*$", texte, flags=re.M)
            if not m or m.group(1).strip("'\"") not in ecoutes:
                continue
            blocs = re.split(r"^  [A-Za-z0-9_-]+:$", texte.split("\njobs:\n", 1)[1], flags=re.M)[1:]
            def libre(bloc):
                cond = re.search(r"^    if: (?:>-\n((?:      .*\n)+)|(.*)$)", bloc, flags=re.M)
                if cond is None:
                    return True
                texte_if = " ".join((cond.group(1) or cond.group(2)).split())
                return texte_if == GARDE or texte_if.startswith("github.event_name == 'pull_request'")
            if not any(libre(b) for b in blocs):
                bloques.append(f)
        self.assertEqual(bloques, [], "robots dont tous les jobs peuvent sauter sur une PR prête")

    def test_le_verdict_ne_se_relance_pas_sur_une_execution_sautee(self):
        texte = open(os.path.join(self.DOSSIER, "verdict.yml"), encoding="utf-8").read()
        self.assertIn("&& github.event.workflow_run.conclusion != 'skipped'", texte)


class ListeEnRetard(unittest.TestCase):
    """Le verdict part à la fin d'un robot : une liste qui ne le montre pas fini est relue (PR 466)."""

    FINI = {"id": 42, "name": "Compilation et tests", "status": "completed", "conclusion": "success"}

    def lire(self, lectures, declencheur="42"):
        attentes = []
        with mock.patch.object(verdict, "executions", side_effect=lectures):
            runs = verdict.lire_executions("o/d", "a" * 40, "pull_request", False, declencheur, attentes.append)
        return runs, attentes

    def test_liste_vide_puis_complete_est_relue(self):
        runs, attentes = self.lire([[], [], [self.FINI]])
        self.assertEqual(runs, [self.FINI])
        self.assertEqual(attentes, [5, 10])

    def test_declencheur_encore_en_cours_est_relu(self):
        en_cours = dict(self.FINI, status="in_progress", conclusion=None)
        runs, attentes = self.lire([[en_cours], [self.FINI]])
        self.assertEqual(runs, [self.FINI])
        self.assertEqual(attentes, [5])

    def test_liste_juste_du_premier_coup_sans_attente(self):
        self.assertEqual(self.lire([[self.FINI]]), ([self.FINI], []))

    def test_sans_declencheur_une_seule_lecture(self):
        self.assertEqual(self.lire([[]], declencheur=""), ([], []))

    def test_toujours_absent_leve_apres_cinq_lectures(self):
        lectures = [[] for _ in range(5)]
        attentes = []
        with mock.patch.object(verdict, "executions", side_effect=lectures) as ex, self.assertRaises(RuntimeError):
            verdict.lire_executions("o/d", "a" * 40, "pull_request", False, "42", attentes.append)
        self.assertEqual(ex.call_count, 5)
        self.assertEqual(attentes, [5, 10, 20, 40])

    def test_principal_ne_pose_aucun_statut_si_la_liste_reste_fausse(self):
        ecrits = []

        def api(methode, chemin, corps=None):
            if methode == "POST":
                ecrits.append(chemin)
            return {"draft": False, "state": "open", "head": {"sha": "a" * 40}} if "/pulls/" in chemin else []
        env = {"DEPOT": "o/d", "SHA": "a" * 40, "EVENEMENT": "pull_request", "GH_TOKEN": "x", "RUN_ID": "42"}
        with mock.patch.dict(os.environ, env), \
                mock.patch.object(verdict, "executions", return_value=[]), \
                mock.patch.object(verdict, "est_brouillon", return_value=False), \
                mock.patch.object(verdict.time, "sleep"), \
                mock.patch.object(verdict, "api", side_effect=api):
            self.assertEqual(verdict.principal(), 1)
        self.assertEqual(ecrits, [])

    def test_relance_du_declencheur_apres_l_attente_ne_bloque_pas(self):
        # 1re lecture : 42 en échec récent (relance possible) ; ensuite relance.yml l'a relancé, même numéro.
        maintenant = verdict.datetime.datetime.now(verdict.datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        rouge = dict(self.FINI, conclusion="failure", run_attempt=1, created_at=maintenant, updated_at=maintenant)
        relance = dict(self.FINI, status="queued", conclusion=None, run_attempt=2, created_at=maintenant, updated_at=maintenant)
        ecrits = []

        def api(methode, chemin, corps=None):
            if methode == "POST":
                ecrits.append((corps["state"], corps["description"]))
            return []
        env = {"DEPOT": "o/d", "SHA": "a" * 40, "EVENEMENT": "pull_request", "GH_TOKEN": "x", "RUN_ID": "42"}
        with mock.patch.dict(os.environ, env), \
                mock.patch.object(verdict, "executions", side_effect=[[rouge], [relance]]), \
                mock.patch.object(verdict, "est_brouillon", return_value=False), \
                mock.patch.object(verdict, "lourds", return_value=frozenset()), \
                mock.patch.object(verdict.time, "sleep"), \
                mock.patch.object(verdict, "api", side_effect=api):
            self.assertEqual(verdict.principal(), 0)
        self.assertEqual(ecrits, [("pending", "1 robot(s) en cours : Compilation et tests")])

    def test_principal_pose_le_vert_apres_une_liste_vide(self):
        ecrits = []

        def api(methode, chemin, corps=None):
            if methode == "POST":
                ecrits.append((chemin, corps["state"], corps["description"]))
            return []
        env = {"DEPOT": "o/d", "SHA": "a" * 40, "EVENEMENT": "pull_request", "GH_TOKEN": "x", "RUN_ID": "42"}
        with mock.patch.dict(os.environ, env), \
                mock.patch.object(verdict, "executions", side_effect=[[], [self.FINI]]), \
                mock.patch.object(verdict, "est_brouillon", return_value=False), \
                mock.patch.object(verdict, "regles_pour", return_value=None), \
                mock.patch.object(verdict, "lourds", return_value=frozenset()), \
                mock.patch.object(verdict.time, "sleep"), \
                mock.patch.object(verdict, "api", side_effect=api):
            self.assertEqual(verdict.principal(), 0)
        self.assertEqual(ecrits, [("repos/o/d/statuses/" + "a" * 40, "success", "1 robots verts")])


class MoinsDAppels(unittest.TestCase):
    """Limite d'appels du dépôt (1 000 par heure, 1er janv. 2027) : moins de lectures, attente du renouvellement."""

    def setUp(self):
        verdict._jobs_lus.clear()
        verdict._attente_limite[0] = 0

    def _executions(self, runs, vu):
        def faux(methode, chemin, corps=None):
            vu.append(chemin)
            if "/jobs" in chemin:
                return {"jobs": []}
            return {"workflow_runs": [dict(r) for r in runs]}
        with mock.patch.object(verdict, "api", side_effect=faux):
            return verdict.executions("o/d", "abc", "pull_request", avec_cible=False)

    def test_seule_la_derniere_annulee_d_un_robot_est_relue(self):
        runs = [dict(run("A", conclusion="cancelled", cree="2026-12-22T01:00:00Z"), id=1),
                dict(run("A", conclusion="cancelled", cree="2026-12-22T02:00:00Z"), id=2),
                dict(run("A", conclusion="cancelled", cree="2026-12-22T03:00:00Z"), id=3)]
        vu = []
        par = {r["id"]: r for r in self._executions(runs, vu)}
        self.assertEqual([c for c in vu if "/jobs" in c], ["repos/o/d/actions/runs/3/attempts/1/jobs?per_page=100"])
        self.assertTrue(par[3]["jamais_lancee"])
        self.assertFalse(par[1]["jamais_lancee"])  # jamais remplacée sans lecture

    def test_une_annulee_plus_ancienne_qu_une_reussite_n_est_pas_relue(self):
        runs = [dict(run("A", conclusion="cancelled", cree="2026-12-22T01:00:00Z"), id=1),
                dict(run("A", cree="2026-12-22T02:00:00Z"), id=2)]
        vu = []
        self._executions(runs, vu)
        self.assertFalse([c for c in vu if "/jobs" in c])

    def test_jobs_lus_une_fois_par_execution_du_verdict(self):
        runs = [dict(run("A", conclusion="cancelled"), id=5)]
        vu = []
        self._executions(runs, vu)
        self._executions(runs, vu)
        self.assertEqual(sum("/jobs" in c for c in vu), 1)

    def _refus(self, code, entetes):
        return verdict.urllib.error.HTTPError("u", code, "x", entetes, None)

    def test_attente_de_la_limite(self):
        self.assertEqual(verdict.attente_limite(self._refus(403, {"X-RateLimit-Remaining": "0", "X-RateLimit-Reset": "1100"}), maintenant=1000), 105)
        self.assertEqual(verdict.attente_limite(self._refus(403, {"Retry-After": "30"})), 31)
        self.assertEqual(verdict.attente_limite(self._refus(429, {})), 60)
        self.assertIsNone(verdict.attente_limite(self._refus(403, {"X-RateLimit-Remaining": "12", "X-RateLimit-Reset": "1100"}), maintenant=1000))  # droit manquant
        self.assertIsNone(verdict.attente_limite(self._refus(404, {})))

    def test_api_attend_le_renouvellement_puis_reussit(self):
        refus = self._refus(403, {"Retry-After": "30"})
        dormi = []
        with mock.patch.object(verdict, "appel", side_effect=[refus, refus, {"ok": 1}]):
            self.assertEqual(verdict.api("GET", "x", dormir=dormi.append), {"ok": 1})
        self.assertEqual(dormi, [31, 31])

    def test_l_attente_se_cumule_jusqu_au_maximum(self):
        refus = self._refus(403, {"Retry-After": str(verdict.LIMITE_ATTENTE_MAX // 3)})
        dormi = []
        with mock.patch.object(verdict, "appel", side_effect=[refus] * 5 + [{"ok": 1}]), self.assertRaises(verdict.urllib.error.HTTPError):
            verdict.api("GET", "x", dormir=dormi.append)
        self.assertEqual(len(dormi), 2)  # la 3e attente dépasserait le maximum

    def test_jobs_relus_pour_une_nouvelle_tentative(self):
        vu = []
        self._executions([dict(run("A", conclusion="cancelled"), id=5)], vu)
        self._executions([dict(run("A", conclusion="cancelled", tentative=2), id=5)], vu)
        self.assertEqual(sum("/jobs" in c for c in vu), 2)

    def test_une_lecture_des_jobs_ratee_n_est_pas_gardee(self):
        essais = []

        def faux(methode, chemin, corps=None):
            if "/jobs" in chemin:
                essais.append(chemin)
                if len(essais) == 1:
                    raise self._refus(403, {"X-RateLimit-Remaining": "0"})
                return {"jobs": []}
            return {"workflow_runs": [dict(run("A", conclusion="cancelled"), id=5)]}
        with mock.patch.object(verdict, "api", side_effect=faux):
            premiere = verdict.executions("o/d", "abc", "pull_request", avec_cible=False)
            seconde = verdict.executions("o/d", "abc", "pull_request", avec_cible=False)
        self.assertFalse(premiere[0]["jamais_lancee"])
        self.assertTrue(seconde[0]["jamais_lancee"])
        self.assertEqual(len(essais), 2)

    def test_declencheur_deja_relance_accepte_des_la_premiere_lecture(self):
        relance = {"id": 42, "name": "A", "status": "queued", "run_attempt": 2}
        self.assertTrue(verdict.vu_fini([relance], "42", tentative=1))
        self.assertFalse(verdict.vu_fini([relance], "42", tentative=2))
        self.assertFalse(verdict.vu_fini([dict(relance, run_attempt=1)], "42", tentative=1))

    def test_api_ne_reessaie_pas_un_vrai_refus(self):
        refus = self._refus(403, {})
        with mock.patch.object(verdict, "appel", side_effect=[refus, {"ok": 1}]), self.assertRaises(verdict.urllib.error.HTTPError):
            verdict.api("GET", "x", dormir=lambda s: None)

    def test_api_abandonne_au_dela_de_l_attente_maximale(self):
        refus = self._refus(403, {"Retry-After": str(verdict.LIMITE_ATTENTE_MAX)})
        with mock.patch.object(verdict, "appel", side_effect=[refus, {"ok": 1}]), self.assertRaises(verdict.urllib.error.HTTPError):
            verdict.api("GET", "x", dormir=lambda s: None)


if __name__ == "__main__":
    unittest.main()
