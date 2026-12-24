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

    def __call__(self, methode, chemin, corps=None):
        if methode == "POST":
            n = int(chemin.split("/")[-2])
            self.postes.append((n, corps["body"]))
            self.commentaires.setdefault(n, []).append({"body": corps["body"]})
            return {}
        if "/pulls?state=open" in chemin:
            return [dict(p, mergeable=None) for p in self.prs.values()] if chemin.endswith("page=1") else []
        if chemin.endswith("/files?per_page=100&page=1"):
            return [{"filename": "docs/ORIGINES.md"}, {"filename": "app/A.kt"}]
        if "/comments" in chemin:
            n = int(chemin.split("/")[-2])
            return self.commentaires.get(n, []) if chemin.endswith("page=1") else []
        if "/compare/main..." in chemin:
            return {"merge_base_commit": {"sha": "c" * 40}}
        if "/compare/" in chemin:
            return {"files": [{"filename": "docs/ORIGINES.md"}, {"filename": "docs/ROBOTS.md"}]}
        n = int(chemin.split("/")[-1])
        if self.calculs.get(n, 0) > 0:
            self.calculs[n] -= 1
            return dict(self.prs[n], mergeable=None)
        return self.prs[n]


def lancer(fausse):
    with mock.patch.object(C, "api", fausse), redirect_stdout(io.StringIO()) as sortie:
        C.principal("o/d", "d" * 40, dormir=lambda s: None)
    return sortie.getvalue()


class ConflitsPr(unittest.TestCase):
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

    def test_brouillon_jamais_signale(self):
        f = FausseApi([pr(288, draft=True)])
        lancer(f)
        self.assertEqual(f.postes, [])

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

    def test_le_workflow_ne_demande_que_le_droit_de_commenter(self):
        y = (ICI.parent / "workflows" / "conflits-pr.yml").read_text(encoding="utf-8")
        self.assertIn("issues: write", y)
        for droit in ("contents: write", "pull-requests: write", "actions: write"):
            self.assertNotIn(droit, y)
        self.assertIn("branches: [main]", y)


if __name__ == "__main__":
    unittest.main()
