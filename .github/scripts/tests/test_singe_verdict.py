"""Tests de singe-verdict.sh (verdict d'une passe du singe dans tests-emulateur.sh).

python3 -m unittest discover -s .github/scripts/tests
"""
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent.parent / "singe-verdict.sh"
PKG = "fr.lillite.partage"


def verdict(texte):
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as fh:
        fh.write(texte)
    return subprocess.run(["bash", str(SCRIPT), fh.name, PKG], capture_output=True, text=True,
                          check=True).stdout.strip()


class SingeVerdictTest(unittest.TestCase):
    def test_passe_complete(self):
        self.assertEqual(verdict(":Sending Touch\n// Monkey finished\n"), "ok")

    def test_plantage_de_l_appli(self):
        self.assertEqual(verdict("// CRASH: fr.lillite.partage (pid 123)\n// Short Msg: x\n"), "appli")

    def test_gel_de_l_appli(self):
        self.assertEqual(verdict("// NOT RESPONDING: fr.lillite.partage (pid 9)\n"), "appli")

    def test_gel_d_un_processus_de_l_appli(self):
        self.assertEqual(verdict("// NOT RESPONDING: fr.lillite.partage:i2p (pid 9)\n"), "appli")

    def test_gel_d_un_autre_processus(self):
        # Cas réel du 16 déc. (graine 505, Android 17) : la capture d'écran du système a gelé.
        self.assertEqual(verdict("// NOT RESPONDING: com.android.systemui:screenshot (pid 13589)\n"
                                 "ANR in com.android.systemui:screenshot\n"),
                         "autre com.android.systemui:screenshot")

    def test_paquet_au_nom_proche_n_est_pas_l_appli(self):
        self.assertEqual(verdict("// CRASH: fr.lillite.partagex (pid 1)\n"), "autre fr.lillite.partagex")

    def test_arret_sans_raison_compte_contre_l_appli(self):
        self.assertEqual(verdict("** Monkey aborted due to error.\n"), "appli")

    def test_ligne_illisible_compte_contre_l_appli(self):
        self.assertEqual(verdict("// CRASH:\n"), "appli")

    def test_le_premier_incident_decide(self):
        self.assertEqual(verdict("// CRASH: fr.lillite.partage (pid 1)\n"
                                 "// NOT RESPONDING: com.android.systemui (pid 2)\n"), "appli")

    def test_un_autre_processus_puis_l_appli(self):
        self.assertEqual(verdict("// NOT RESPONDING: com.android.systemui (pid 2)\n"
                                 "// CRASH: fr.lillite.partage (pid 1)\n"), "appli")

    def test_fins_de_ligne_windows(self):
        self.assertEqual(verdict("// CRASH: fr.lillite.partage\r\n"), "appli")
        self.assertEqual(verdict("** Monkey aborted due to error.\r\n"), "appli")

    def test_sortie_vide_ou_absente(self):
        self.assertEqual(verdict(""), "appli")
        out = subprocess.run(["bash", str(SCRIPT), "/nonexistent/singe.txt", PKG], capture_output=True,
                             text=True, check=True).stdout.strip()
        self.assertEqual(out, "appli")

    def test_emulateur_tombe(self):
        self.assertEqual(verdict("** System appears to have crashed at event 12 of 3000\n"), "systeme")


if __name__ == "__main__":
    unittest.main()
