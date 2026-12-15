#!/usr/bin/env python3
"""Tests du tableau des performances (tableaux.py) pour les mesures de connexion (cahier CX, CX-26)."""
import contextlib
import importlib.util
import io
import json
import os
import pathlib
import tempfile
import types
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("tableaux", os.path.join(ICI, "tableaux.py"))
tableaux = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tableaux)


def args(donnees, debits, build="1200"):
    return types.SimpleNamespace(donnees=donnees, mesures=None, debits=debits, taille_r8=None, releases=None,
                                 build=build, ecrire=True, date="2026-12-15T21:00:00Z", commit="abc1234", execution="")


class TestConnexion(unittest.TestCase):
    def test_mesures_de_connexion_gardees_et_affichees(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "debits.json"
            f.write_text(json.dumps({"tcp_pread_mbit_s": 800.0, "cx_ports_memoire_ms": 2601.0,
                                     "cx_rang_source_rapide": 1.0, "inconnue_ms": 5.0}), encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()) as out:
                tableaux.performances(args(d, str(f)))
            self.assertIn("Port ouvert sur une box UPnP connue (CX-9)", out.getvalue())
            ligne = json.loads((pathlib.Path(d) / "performances" / "historique.jsonl").read_text(encoding="utf-8").splitlines()[-1])
            self.assertEqual(ligne["valeurs"], {"tcp_pread_mbit_s": 800.0, "cx_ports_memoire_ms": 2601.0, "cx_rang_source_rapide": 1.0})

    def test_plus_petit_est_meilleur_et_degradation_signalee(self):
        self.assertEqual(-1, tableaux.sens("cx_ports_memoire_ms"))
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "debits.json"
            f.write_text(json.dumps({"cx_id_haute_ms": 1000.0}), encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()):
                tableaux.performances(args(d, str(f), "1"))
            f.write_text(json.dumps({"cx_id_haute_ms": 2000.0}), encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()) as out:
                tableaux.performances(args(d, str(f), "2"))
            self.assertIn("(dégradé)", out.getvalue())

    def test_libelles_et_affichage(self):
        for k in tableaux.CONNEXION:
            fr, en, unite = tableaux.libelle_mesure(k)
            self.assertTrue(fr and en and unite, k)
        self.assertEqual("1re", tableaux.afficher("cx_rang_source_rapide", 1.0))
        self.assertEqual("13e", tableaux.afficher("cx_rang_source_rapide", 13.0))
        self.assertEqual("2601 ms", tableaux.afficher("cx_ports_memoire_ms", 2601.0))

    def test_section_du_site(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "debits.json"
            f.write_text(json.dumps({"cx_box_redemarree_ms": 180.0}), encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()):
                tableaux.performances(args(d, str(f)))
            sortie = pathlib.Path(d) / "_site"
            tableaux.site_performances(pathlib.Path(d), sortie)
            page = (sortie / "performances" / "index.html").read_text(encoding="utf-8")
            self.assertIn("Connexion et démarrage des réseaux", page)
            self.assertIn("CX-32", page)


if __name__ == "__main__":
    unittest.main()
