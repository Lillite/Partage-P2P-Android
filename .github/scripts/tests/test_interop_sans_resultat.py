"""Tests de interop-sans-resultat.sh (case « Exécution du test » d'un job sans résultat, #165).

Lancer : python3 -m unittest discover -s .github/scripts/tests -v
"""
import json
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent.parent / "interop-sans-resultat.sh"


class InteropSansResultatTest(unittest.TestCase):
    def lancer(self, dossier, resultat="success"):
        r = subprocess.run([str(SCRIPT), str(dossier), "emuleai-latest", resultat, "eD2k", "eMuleAI"],
                           capture_output=True, text=True, check=True)
        case = dossier / "execution.case.json"
        return (json.loads(case.read_text(encoding="utf-8")) if case.exists() else None), r.stdout

    def test_rapport_junit_range_sous_resultats_par_un_artefact_a_plusieurs_chemins(self):
        # Disposition réelle de l'artefact interop-emuleai-* (résultats + journaux eai-logs) : #165.
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t) / "interop-emuleai-latest"
            (d / "resultats" / "junit").mkdir(parents=True)
            (d / "resultats" / "junit" / "TEST-EmuleAiInteropTest.xml").write_text("<testsuite/>")
            (d / "eai-logs").mkdir()
            case, _ = self.lancer(d)
            self.assertIsNone(case)

    def test_rapport_junit_a_la_racine(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t) / "interop-amule"
            (d / "junit").mkdir(parents=True)
            (d / "junit" / "TEST-AmuleInteropTest.xml").write_text("<testsuite/>")
            self.assertIsNone(self.lancer(d)[0])

    def test_case_ecrite_en_profondeur(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t) / "interop-bittorrent"
            (d / "resultats").mkdir(parents=True)
            (d / "resultats" / "qbittorrent-S1.case.json").write_text("{}")
            self.assertIsNone(self.lancer(d)[0])

    def test_journaux_seuls_ne_comptent_pas_comme_resultat(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t) / "interop-emuleai-latest"
            (d / "eai-logs").mkdir(parents=True)
            (d / "eai-logs" / "emuleai.xml").write_text("<log/>")  # un .xml hors junit/ n'est pas un rapport
            (d / "resultats").mkdir()
            (d / "resultats" / "versions-emuleai-latest.json").write_text("{}")
            case, sortie = self.lancer(d, "failure")
            self.assertEqual(case["statut"], "echec")
            self.assertEqual(case["scenario"], "execution")
            self.assertEqual(case["client"], "eMuleAI")
            self.assertIn("emuleai-latest terminé (failure)", case["message"])
            self.assertIn("::warning::", sortie)

    def test_dossier_absent_job_saute(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t) / "interop-i2psnark"
            case, _ = self.lancer(d, "skipped")
            self.assertEqual(case["statut"], "echec")
            self.assertIn("(skipped)", case["message"])


if __name__ == "__main__":
    unittest.main()
