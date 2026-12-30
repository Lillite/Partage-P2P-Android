"""Tests de etape-bloquee.py (où la série de tests sur l'émulateur est restée bloquée)."""
import contextlib
import importlib.util
import io
import pathlib
import tempfile
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
_spec = importlib.util.spec_from_file_location("etape_bloquee", ICI / "etape-bloquee.py")
eb = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(eb)

PILES = '''2026-12-30 12:58:00
Full thread dump OpenJDK 64-Bit Server VM:

"main" #1 prio=5
   java.lang.Thread.State: WAITING
\tat java.lang.Object.wait(Native Method)

"pool-3-thread-1" #40 prio=5
   java.lang.Thread.State: RUNNABLE
\tat java.net.SocketInputStream.read(Native Method)
\tat com.android.ddmlib.AdbHelper.read(AdbHelper.java:1)
\tat com.android.ddmlib.Device.installPackage(Device.java:2)

"Reference Handler" #2 daemon
   java.lang.Thread.State: RUNNABLE
'''
TOUS = "\n".join("package:" + nom for nom, _ in eb.PAQUETS) + "\npackage:com.android.shell\n"


def faux_lancer(reponses):
    def lancer(args, delai=20):
        for cle, texte in reponses.items():
            if cle in args:
                return texte
        return ""
    return lancer


class Etape(unittest.TestCase):
    def executer(self, reponses, procs=((101, 300, "/usr/bin/java -jar utp.jar"),)):
        with tempfile.TemporaryDirectory() as d:
            sortie = io.StringIO()
            with contextlib.redirect_stdout(sortie):
                code = eb.principal(d, lister=lambda: list(procs), lancer=faux_lancer(reponses))
            fichiers = sorted(p.name for p in pathlib.Path(d).iterdir())
        return code, sortie.getvalue(), fichiers

    def test_apk_de_test_absent_veut_dire_installation(self):
        pm = "package:fr.lillite.partage\npackage:androidx.test.services\n"
        code, texte, _ = self.executer({"Thread.print": PILES, "list": pm, "ps": "PID ETIME NAME ARGS\n"})
        self.assertEqual(code, 0)
        self.assertIn("Étape bloquée : installation : il manque l'APK de test, l'orchestrateur", texte)

    def test_tout_installe_sans_appli_veut_dire_lancement(self):
        ps = "PID ETIME NAME ARGS\n 900 05:00 app_process /system/bin/app_process am instrument\n"
        _, texte, _ = self.executer({"Thread.print": PILES, "list": TOUS, "ps": ps})
        self.assertIn("Étape bloquée : lancement", texte)
        self.assertIn("app_process", texte)

    def test_appli_lancee_veut_dire_tests_en_cours(self):
        ps = "PID ETIME NAME ARGS\n 950 01:00 fr.lillite.partage fr.lillite.partage\n"
        _, texte, _ = self.executer({"Thread.print": PILES, "list": TOUS, "ps": ps})
        self.assertIn("Étape bloquée : tests", texte)

    def test_adb_muet_ne_fait_pas_de_fausse_conclusion(self):
        _, texte, _ = self.executer({"Thread.print": PILES, "list": "(pas de réponse en 20 s)", "ps": ""})
        self.assertIn("adb ne répond pas", texte)
        self.assertIn("Étape bloquée : émulateur muet", texte)

    def test_piles_completes_gardees_et_fils_utiles_montres(self):
        _, texte, fichiers = self.executer({"Thread.print": PILES, "list": TOUS, "ps": "PID\n"})
        self.assertEqual(fichiers, ["piles-101.txt"])
        self.assertIn("installPackage", texte)
        self.assertNotIn("Reference Handler", texte)

    def test_adb_seul_n_est_pas_vide_de_ses_piles(self):
        _, texte, fichiers = self.executer({"list": TOUS, "ps": "PID\n"},
                                           procs=((7, 60, "/sdk/platform-tools/adb -L tcp:5037 fork-server"),))
        self.assertEqual(fichiers, [])
        self.assertIn("7 60 s /sdk/platform-tools/adb", texte)

    def test_ancien_ps_sans_colonnes(self):
        appels = []

        def lancer(args, delai=20):
            appels.append(args)
            if "list" in args:
                return TOUS
            if "-o" in args:
                return "bad -o"
            if "ps" in args:
                return "USER PID NAME\nshell 900 app_process\n"
            return ""
        with tempfile.TemporaryDirectory() as d, contextlib.redirect_stdout(io.StringIO()) as sortie:
            eb.principal(d, lister=lambda: [], lancer=lancer)
        self.assertIn(["adb", "shell", "ps", "-A"], appels)
        self.assertIn("app_process", sortie.getvalue())


class Branchement(unittest.TestCase):
    def test_le_diagnostic_du_blocage_appelle_le_script(self):
        texte = (ICI / "tests-emulateur.sh").read_text(encoding="utf-8")
        corps = texte.split("diagnostic_blocage() {", 1)[1].split("\n}\n", 1)[0]
        self.assertIn("etape-bloquee.py emulateur || true", corps)
        self.assertIn("PackageManager", corps)

    def test_processus_hote_lit_proc(self):
        procs = eb.processus_hote()
        self.assertTrue(all(isinstance(p, int) and a >= 0 for p, a, _ in procs))


if __name__ == "__main__":
    unittest.main()
