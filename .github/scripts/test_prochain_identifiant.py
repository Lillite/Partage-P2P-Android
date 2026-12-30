#!/usr/bin/env python3
"""Tests de prochain-identifiant.py : le numéro libre tient compte des PR ouvertes."""
import importlib.util
import io
import json
import pathlib
import unittest
from contextlib import redirect_stderr, redirect_stdout

ICI = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("prochain_identifiant", ICI / "prochain-identifiant.py")
P = importlib.util.module_from_spec(spec)
spec.loader.exec_module(P)


def faux_lire(main_txt, prs):
    def lire(args):
        if args[:2] == ["git", "show"]:
            return main_txt
        if args[:3] == ["git", "remote", "get-url"]:
            return "https://github.com/o/d.git\n"
        if args[:2] == ["gh", "api"] and "pulls?state=open" in args[2]:
            return json.dumps(sorted(prs) if "page=1" in args[2] else [])
        if args[:2] == ["gh", "api"] and "/files" in args[2]:
            n = int(args[2].split("/")[-2])
            return json.dumps(prs[n] if "page=1" in args[2] else [])
        return None
    return lire


def lancer(argv, lire):
    out, err = io.StringIO(), io.StringIO()
    with redirect_stdout(out), redirect_stderr(err):
        code = P.principal(argv, lire)
    return code, out.getvalue().strip(), err.getvalue()


class ProchainIdentifiant(unittest.TestCase):
    def setUp(self):
        self._lancer = P.lancer
        P.lancer = None  # aucun vrai appel : tout passe par le faux lecteur

    def tearDown(self):
        P.lancer = self._lancer

    def test_au_dela_de_main_et_des_pr_ouvertes(self):
        main_txt = "| ZZ-1 | a |\n| ZZ-2 | b |\n"
        prs = {10: [{"filename": "docs/origines/ZZ.md", "patch": "+| ZZ-3 | c |\n+| ZZ-4 | d |"}],
               11: [{"filename": "docs/ROBOTS.md", "patch": "+| ZZ-9 | hors origines |"}]}
        P.depot = lambda: "o/d"
        code, out, err = lancer(["ZZ"], faux_lire(main_txt, prs))
        self.assertEqual((code, out), (0, "ZZ-5"))
        self.assertIn("PR 10 : ZZ-3, ZZ-4", err)
        self.assertNotIn("PR 11", err)

    def test_sans_gh_le_dit_et_rend_le_code_2(self):
        P.depot = lambda: None
        code, out, err = lancer(["ZZ"], faux_lire("| ZZ-7 | a |\n", {}))
        self.assertEqual((code, out), (2, "ZZ-8"))
        self.assertIn("vérifier à la main", err)

    def test_famille_inconnue_ou_mal_ecrite(self):
        P.depot = lambda: "o/d"
        self.assertEqual(lancer(["ZZ"], faux_lire("", {}))[0], 1)
        self.assertEqual(lancer(["zz"], faux_lire("", {}))[0], 64)

    def test_adresse_du_depot(self):
        for url, attendu in [("https://github.com/o/d.git", "o/d"), ("git@github.com:o/d.v2", "o/d.v2"),
                             ("http://relais@127.0.0.1:9/git/o/d", "o/d"), ("/chemin/local", None)]:
            P.lancer = lambda args, url=url: url + "\n"
            self.assertEqual(P.depot(), attendu, url)

    def test_une_ligne_retiree_n_est_pas_un_numero_pris(self):
        self.assertEqual(P.numeros("-| ZZ-9 | x |\n+| ZZ-3 | y |", "ZZ", ajouts_seulement=True), {3})


if __name__ == "__main__":
    unittest.main()
