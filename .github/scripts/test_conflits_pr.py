#!/usr/bin/env python3
"""Tests du robot « Conflits des PR » (conflits-pr.py), sans réseau : l'API GitHub est simulée."""
import importlib.util
import io
import pathlib
import unittest
from contextlib import redirect_stdout
from unittest import mock

ICI = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("conflits_pr", ICI / "conflits-pr.py")
C = importlib.util.module_from_spec(spec)
spec.loader.exec_module(C)


def pr(n, mergeable=False, etat="dirty", draft=False, sha="a" * 40):
    return {"number": n, "state": "open", "draft": draft, "mergeable": mergeable, "mergeable_state": etat,
            "head": {"sha": sha}, "base": {"ref": "main", "sha": "b" * 40}}


class FausseApi:
    """Répond aux appels de conflits-pr.py d'après un petit état ; garde les commentaires postés."""

    def __init__(self, prs, commentaires=None, calculs=None):
        self.prs = {p["number"]: p for p in prs}
        self.commentaires = commentaires or {}
        self.calculs = calculs or {}   # numéro -> nombre de lectures où mergeable vaut encore None
        self.postes = []
        self.fermees = set()
        self.casse = set()
        self.chemins = []

    def __call__(self, methode, chemin, corps=None):
        self.chemins.append(chemin)
        if methode == "POST":
            n = int(chemin.split("/")[-2])
            self.postes.append((n, corps["body"]))
            self.commentaires.setdefault(n, []).append({"body": corps["body"]})
            return {}
        if "/pulls?state=open&base=main" in chemin:
            # 100 par page : la 2e page porte le reste (pagination)
            liste = [dict(p, mergeable=None) for p in self.prs.values()]
            page = int(chemin.rsplit("page=", 1)[1])
            return liste[(page - 1) * 100:page * 100]
        if chemin.endswith("/files?per_page=100&page=1"):
            return [{"filename": "docs/ORIGINES.md"}, {"filename": "app/A.kt"}]
        if "/comments" in chemin:
            n = int(chemin.split("/")[-2])
            if n in self.casse:
                raise C.urllib.error.URLError("coupure")
            return self.commentaires.get(n, []) if chemin.endswith("page=1") else []
        if "/compare/main..." in chemin:
            return {"merge_base_commit": {"sha": "c" * 40}}
        if f"/compare/{'c' * 40}...main" in chemin:  # côté main : depuis le point de départ de la branche
            return {"files": [{"filename": "docs/ORIGINES.md"}, {"filename": "docs/ROBOTS.md"}]}
        n = int(chemin.split("/")[-1])
        if n in self.fermees:
            return dict(self.prs[n], state="closed")
        if self.calculs.get(n, 0) > 0:
            self.calculs[n] -= 1
            return dict(self.prs[n], mergeable=None)
        return self.prs[n]


def lancer(fausse):
    with mock.patch.object(C, "api", fausse), redirect_stdout(io.StringIO()) as sortie:
        C.principal("o/d", "d" * 40, dormir=lambda s: None)
    return sortie.getvalue()


class ConflitsPr(unittest.TestCase):
    def test_apres_un_verdict_seule_la_pr_de_ce_commit_est_relue(self):
        f = FausseApi([pr(1, sha="1" * 40), pr(2, sha="2" * 40)])
        with mock.patch.object(C, "api", f), redirect_stdout(io.StringIO()):
            C.principal("o/d", "d" * 40, dormir=lambda s: None, tete="2" * 40)
        self.assertEqual([n for n, _ in f.postes], [2])

    def test_une_pr_prete_en_conflit_recoit_un_commentaire_avec_les_fichiers(self):
        f = FausseApi([pr(305)])
        lancer(f)
        self.assertEqual(len(f.postes), 1)
        n, corps = f.postes[0]
        self.assertEqual(n, 305)
        self.assertIn(C.MARQUE.format(sha="a" * 40), corps)
        self.assertIn("`docs/ORIGINES.md`", corps)        # changé des deux côtés
        self.assertNotIn("`app/A.kt`", corps)             # PR seulement
        self.assertNotIn("`docs/ROBOTS.md`", corps)       # main seulement

    def test_un_seul_commentaire_par_conflit(self):
        f = FausseApi([pr(305)])
        lancer(f)
        lancer(f)  # main avance encore, la tête de la PR ne change pas
        self.assertEqual(len(f.postes), 1)

    def test_un_nouveau_commit_encore_en_conflit_est_signale_de_nouveau(self):
        f = FausseApi([pr(305)])
        lancer(f)
        f.prs[305] = pr(305, sha="e" * 40)
        lancer(f)
        self.assertEqual(len(f.postes), 2)

    def test_un_brouillon_en_conflit_est_signale_aussi(self):
        # PR 397 (30 déc. 2026) : conflit né en brouillon, PR passée prête sans que personne le sache.
        f = FausseApi([pr(288, draft=True)])
        lancer(f)
        self.assertEqual([n for n, _ in f.postes], [288])

    def test_sans_conflit_rien_n_est_poste(self):
        for etat in ("clean", "blocked", "unstable", "behind"):
            f = FausseApi([pr(1, mergeable=True, etat=etat)])
            lancer(f)
            self.assertEqual(f.postes, [], etat)

    def test_un_statut_rouge_n_est_pas_un_conflit(self):
        f = FausseApi([pr(1, mergeable=False, etat="blocked")])
        lancer(f)
        self.assertEqual(f.postes, [])

    def test_le_calcul_de_github_est_attendu(self):
        f = FausseApi([pr(305)], calculs={305: 3})
        lancer(f)
        self.assertEqual(len(f.postes), 1)

    def test_un_calcul_jamais_fini_ne_donne_pas_de_fausse_alerte(self):
        f = FausseApi([pr(305)], calculs={305: 99})
        sortie = lancer(f)
        self.assertEqual(f.postes, [])
        self.assertIn("pas encore calculé", sortie)

    def test_le_robot_ne_fait_que_commenter(self):
        f = FausseApi([pr(305), pr(306, mergeable=True, etat="clean")])
        appels = []
        def espion(methode, chemin, corps=None):
            appels.append((methode, chemin))
            return f(methode, chemin, corps)
        lancer(espion)
        ecritures = [(m, c) for m, c in appels if m != "GET"]
        self.assertEqual(ecritures, [("POST", "repos/o/d/issues/305/comments")])

    def test_toutes_les_pages_de_pr_sont_lues(self):
        f = FausseApi([pr(n, mergeable=True, etat="clean") for n in range(1, 101)] + [pr(500)])
        lancer(f)
        self.assertEqual([n for n, _ in f.postes], [500])

    def test_seules_les_pr_vers_main_sont_lues(self):
        f = FausseApi([pr(305)])
        lancer(f)
        self.assertTrue(any("pulls?state=open&base=main" in c for c in f.chemins))

    def test_une_pr_fermee_en_route_est_oubliee(self):
        f = FausseApi([pr(305)])
        f.fermees.add(305)
        lancer(f)
        self.assertEqual(f.postes, [])

    def test_une_erreur_sur_une_pr_n_arrete_pas_les_suivantes(self):
        f = FausseApi([pr(305), pr(306)])
        f.casse.add(305)
        with mock.patch.object(C, "api", f), redirect_stdout(io.StringIO()) as sortie:
            code = C.principal("o/d", "d" * 40, dormir=lambda s: None)
        self.assertEqual([n for n, _ in f.postes], [306])
        self.assertEqual(code, 1)
        self.assertIn("::warning::PR 305", sortie.getvalue())

    def test_liste_coupee_a_300_fichiers_dite(self):
        self.assertIn("peut-être incomplète", C.texte(pr(1), ["a"], "d" * 40, coupee=True))
        self.assertNotIn("incomplète", C.texte(pr(1), ["a"], "d" * 40))

    def test_le_workflow_ne_demande_que_le_droit_de_commenter(self):
        y = (ICI.parent / "workflows" / "conflits-pr.yml").read_text(encoding="utf-8")
        self.assertIn("pull-requests: write", y)
        self.assertIn("issues: write", y)  # son propre ticket « Compilation de main arrêtée »
        for droit in ("contents: write", "actions: write", "checks: write", "statuses: write"):
            self.assertNotIn(droit, y)
        self.assertIn("branches: [main]", y)

    def test_relu_apres_chaque_verdict_jamais_sur_un_evenement_de_pr(self):
        # workflow_run tourne avec les droits du dépôt ; pull_request donnerait à une PR de fork un
        # jeton sans droit d'écriture, et ferait du robot un robot de PR compté par le verdict.
        y = (ICI.parent / "workflows" / "conflits-pr.yml").read_text(encoding="utf-8")
        self.assertIn("workflows: [Verdict des robots]", y)
        self.assertNotRegex(y, r"(?m)^  pull_request")
        self.assertIn("veille-blocages.py", y)


class Api(unittest.TestCase):
    """Nouveaux essais : une lecture est refaite, une écriture jamais (pas de commentaire en double)."""

    def setUp(self):
        self.env = mock.patch.dict(C.os.environ, {"GH_TOKEN": "x"})
        self.env.start()
        self.sommeil = mock.patch.object(C.time, "sleep", lambda s: None)
        self.sommeil.start()

    def tearDown(self):
        self.env.stop()
        self.sommeil.stop()

    @staticmethod
    def erreur(code, entetes=None):
        return C.urllib.error.HTTPError("u", code, "x", entetes or {}, None)

    def test_post_jamais_refait_apres_une_panne_ou_un_delai(self):
        for e in (self.erreur(502), TimeoutError("délai"), ConnectionResetError("coupée")):
            with mock.patch.object(C.urllib.request, "urlopen", side_effect=e) as u:
                with self.assertRaises(Exception):
                    C.api("POST", "repos/o/d/issues/1/comments", {"body": "x"})
                self.assertEqual(u.call_count, 1, e)

    def test_lecture_refaite_apres_une_panne(self):
        reponse = mock.MagicMock()
        reponse.__enter__.return_value.read.return_value = b'{"ok": 1}'
        for e in (self.erreur(502), TimeoutError("délai"), ConnectionResetError("coupée")):
            with mock.patch.object(C.urllib.request, "urlopen", side_effect=[e, reponse]) as u:
                self.assertEqual(C.api("GET", "repos/o/d/pulls/1"), {"ok": 1})
                self.assertEqual(u.call_count, 2, e)

    def test_limite_secondaire_attendue_meme_pour_un_post(self):
        reponse = mock.MagicMock()
        reponse.__enter__.return_value.read.return_value = b"{}"
        with mock.patch.object(C.urllib.request, "urlopen",
                               side_effect=[self.erreur(403, {"Retry-After": "60"}), reponse]) as u:
            C.api("POST", "repos/o/d/issues/1/comments", {"body": "x"})
            self.assertEqual(u.call_count, 2)

    def test_refus_de_droit_jamais_refait(self):
        with mock.patch.object(C.urllib.request, "urlopen", side_effect=self.erreur(403)) as u:
            with self.assertRaises(C.urllib.error.HTTPError):
                C.api("GET", "repos/o/d/pulls/1")
            self.assertEqual(u.call_count, 1)


if __name__ == "__main__":
    unittest.main()
