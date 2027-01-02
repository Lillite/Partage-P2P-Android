"""Tests de etape-bloquee.py (où la série de tests sur l'émulateur est restée bloquée)."""
import contextlib
import os
import importlib.util
import io
import pathlib
import tempfile
import unittest
import unittest.mock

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
    reponses = {"echo": "ok\n", **reponses}

    def lancer(args, delai=20):
        for cle, texte in reponses.items():
            if cle in args:
                return texte
        return ""
    return lancer


class Etape(unittest.TestCase):
    def executer(self, reponses, procs=((101, 300, "/usr/bin/java -jar utp.jar"),), logcat=None, horloge=None):
        with tempfile.TemporaryDirectory() as d:
            if logcat is not None:
                pathlib.Path(d, "logcat.txt").write_text(logcat, encoding="utf-8")
            sortie = io.StringIO()
            with contextlib.redirect_stdout(sortie):
                code = eb.principal(d, lister=lambda: list(procs), lancer=faux_lancer(reponses),
                                    **({"horloge": horloge} if horloge else {}))
            fichiers = sorted(p.name for p in pathlib.Path(d).iterdir())
        return code, sortie.getvalue(), fichiers

    # #401, 31 déc. 08:41 UTC : UTP attendait « adb install » depuis 8 min ; côté émulateur, seul le
    # service installd tournait, aucune commande d'installation.
    HOTE_INSTALL = ((101, 480, "/usr/bin/java -jar utp.jar"),
                    (3678, 480, "/sdk/platform-tools/adb -s emulator-5554 install -t --user 0 /w/app-x86_64-debug.apk"))

    def executer_etape(self, reponses, procs):
        # Comme veille-progression.py après un arrêt sans progrès, sauf si le test dit autre chose.
        motif = {"VEILLE_MOTIF": os.environ.get("VEILLE_MOTIF", "sans-progres")}
        with tempfile.TemporaryDirectory() as d, unittest.mock.patch.dict(os.environ, motif):
            with contextlib.redirect_stdout(io.StringIO()) as sortie:
                eb.principal(d, lister=lambda: list(procs), lancer=faux_lancer(reponses))
            return sortie.getvalue(), pathlib.Path(d, "etape.txt").read_text(encoding="utf-8")

    def test_installation_perdue_par_adb_du_31_decembre(self):
        ps = "PID ETIME NAME ARGS\n 1700 08:37 installd installd\n"
        texte, etape = self.executer_etape({"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": ps},
                                           self.HOTE_INSTALL)
        self.assertIn("Étape bloquée : installation perdue par adb", texte)
        self.assertTrue(etape.startswith("installation perdue par adb"), etape)
        self.assertIn("il manque l'appli", etape)

    def test_installation_en_cours_sur_l_emulateur_n_est_pas_perdue(self):
        for ligne in (" 4100 07:50 cmd cmd package install -t --user 0 -S 12345",  # Android 7 à 9
                      " 4102 07:50 abb abb",  # Android 10 et plus
                      " 4103 07:50 pm pm install -t -S 12345",
                      " 4101 07:50 dex2oat /system/bin/dex2oat --dex-file=base.apk"):
            with self.subTest(ligne=ligne):
                texte, etape = self.executer_etape(
                    {"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": "PID ETIME NAME ARGS\n" + ligne + "\n"},
                    self.HOTE_INSTALL)
                self.assertTrue(etape.startswith("installation : il manque"), etape)
                self.assertNotIn("perdue", texte)

    def test_test_deja_demarre_pas_de_perte_annoncee(self):
        ps = "PID ETIME NAME ARGS\n 1700 08:37 installd installd\n"
        with tempfile.TemporaryDirectory() as d:
            pathlib.Path(d, "logcat.txt").write_text("12-31 08:40:00.000 1 1 I TestRunner: started: a(b.C)\n", encoding="utf-8")
            with contextlib.redirect_stdout(io.StringIO()):
                eb.principal(d, lister=lambda: list(self.HOTE_INSTALL),
                             lancer=faux_lancer({"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": ps}))
            etape = pathlib.Path(d, "etape.txt").read_text(encoding="utf-8")
        self.assertNotIn("perdue", etape)

    def test_sans_motif_de_la_veille_pas_de_perte_annoncee(self):
        ps = "PID ETIME NAME ARGS\n 1700 08:37 installd installd\n"
        with unittest.mock.patch.dict(os.environ, {"VEILLE_MOTIF": ""}):
            _, etape = self.executer_etape({"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": ps},
                                           self.HOTE_INSTALL)
        self.assertNotIn("perdue", etape)

    def test_arret_pour_duree_maximale_pas_de_perte_annoncee(self):
        ps = "PID ETIME NAME ARGS\n 1700 08:37 installd installd\n"
        with unittest.mock.patch.dict(os.environ, {"VEILLE_MOTIF": "duree"}):
            _, etape = self.executer_etape({"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": ps},
                                           self.HOTE_INSTALL)
        self.assertNotIn("perdue", etape)

    def test_sans_adb_install_sur_la_machine_pas_de_perte_annoncee(self):
        ps = "PID ETIME NAME ARGS\n 1700 08:37 installd installd\n"
        _, etape = self.executer_etape({"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": ps},
                                       ((101, 480, "/usr/bin/java -jar utp.jar"),))
        self.assertTrue(etape.startswith("installation : il manque"), etape)

    def test_liste_des_processus_illisible_pas_de_perte_annoncee(self):
        _, etape = self.executer_etape({"Thread.print": PILES, "list": "package:com.android.shell\n", "ps": "(pas de réponse en 20 s)"},
                                       self.HOTE_INSTALL)
        self.assertNotIn("perdue", etape)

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
        _, texte, _ = self.executer({"Thread.print": PILES, "echo": "(pas de réponse en 10 s)",
                                     "list": "(pas de réponse en 20 s)", "ps": ""})
        self.assertIn("adb ne répond pas", texte)
        self.assertIn("Étape bloquée : émulateur muet", texte)

    def test_gestionnaire_de_paquets_bloque_veut_dire_installation(self):
        _, texte, _ = self.executer({"Thread.print": PILES, "list": "(pas de réponse en 20 s)",
                                     "ps": "PID ETIME NAME ARGS\n"})
        self.assertIn("Étape bloquée : installation : le gestionnaire de paquets ne répond pas", texte)

    def test_un_test_deja_demarre_n_est_pas_le_lancement(self):
        journal = "12-30 12:55:00.000  900  910 I TestRunner: started: a(fr.lillite.partage.UnTest)\n"
        _, texte, _ = self.executer({"Thread.print": PILES, "list": TOUS, "ps": "PID ETIME NAME ARGS\n"},
                                    logcat=journal)
        self.assertIn("Étape bloquée : tests : au moins un test a démarré", texte)

    def test_l_apk_de_test_n_est_pas_l_appli(self):
        ps = ("PID ETIME NAME ARGS\n 900 05:00 app_process am instrument -w "
              "fr.lillite.partage.test/androidx.test.runner.AndroidJUnitRunner\n"
              " 901 05:00 fr.lillite.partage.test fr.lillite.partage.test\n")
        _, texte, _ = self.executer({"Thread.print": PILES, "list": TOUS, "ps": ps})
        self.assertIn("Étape bloquée : lancement :", texte)

    def test_ps_illisible_le_dit(self):
        _, texte, _ = self.executer({"Thread.print": PILES, "list": TOUS, "ps": "(pas de réponse en 20 s)"})
        self.assertIn("Liste des processus de l'émulateur illisible", texte)
        self.assertIn("Étape bloquée : lancement probable", texte)

    def test_echeance_des_piles(self):
        temps = iter([0, 0, 200, 200, 200])
        procs = ((101, 300, "/usr/bin/java a"), (102, 300, "/usr/bin/java b"))
        _, texte, fichiers = self.executer({"Thread.print": PILES, "list": TOUS, "ps": "PID\n"},
                                           procs=procs, horloge=lambda: next(temps, 200))
        self.assertEqual(fichiers, ["etape.txt", "piles-101.txt"])
        self.assertIn("Piles du processus 102 non relevées", texte)

    def test_les_fils_d_ecriture_ne_sont_pas_pris_pour_utp(self):
        piles = ('"Daemon worker" #5\n\tat org.gradle.internal.io.LineBufferingOutputStream.write(X.java:1)\n'
                 '\tat org.gradle.internal.logging.OutputEventRenderer.onOutput(Y.java:2)\n\n'
                 '"utp-1" #9\n\tat com.google.testing.platform.runtime.android.AndroidDeviceProvider.x(Z.java:3)\n')
        fils = eb.fils_utiles(piles)
        self.assertEqual(len(fils), 1)
        self.assertIn("com.google.testing.platform", fils[0])

    def test_piles_completes_gardees_et_fils_utiles_montres(self):
        _, texte, fichiers = self.executer({"Thread.print": PILES, "list": TOUS, "ps": "PID\n"})
        self.assertEqual(fichiers, ["etape.txt", "piles-101.txt"])
        self.assertIn("installPackage", texte)
        self.assertNotIn("Reference Handler", texte)

    def test_adb_seul_n_est_pas_vide_de_ses_piles(self):
        _, texte, fichiers = self.executer({"list": TOUS, "ps": "PID\n"},
                                           procs=((7, 60, "/sdk/platform-tools/adb -L tcp:5037 fork-server"),))
        self.assertEqual(fichiers, ["etape.txt"])
        self.assertIn("7 60 s /sdk/platform-tools/adb", texte)

    def test_ancien_ps_sans_colonnes(self):
        appels = []

        def lancer(args, delai=20):
            appels.append(args)
            if "echo" in args:
                return "ok"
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
    def test_la_veille_lance_le_releve_avant_l_arret(self):
        texte = (ICI / "tests-emulateur.sh").read_text(encoding="utf-8")
        lancer = texte.split("lancer_tests() {", 1)[1].split("\n}\n", 1)[0]
        self.assertIn('--avant-arret "python3 .github/scripts/etape-bloquee.py emulateur"', lancer)
        corps = texte.split("diagnostic_blocage() {", 1)[1].split("\n}\n", 1)[0]
        self.assertIn("PackageManager", corps)

    def test_processus_hote_lit_un_faux_proc(self):
        tic = os.sysconf("SC_CLK_TCK")
        with tempfile.TemporaryDirectory() as d:
            racine = pathlib.Path(d)
            (racine / "uptime").write_text("1000.00 50.00\n", encoding="ascii")
            (racine / "self").mkdir()

            def proc(pid, cmd, debut_s, comm="x"):
                dossier = racine / str(pid)
                dossier.mkdir()
                (dossier / "cmdline").write_bytes(b"\0".join(c.encode() for c in cmd) + b"\0")
                champs = ["S"] + ["0"] * 18 + [str(int(debut_s * tic))] + ["0"] * 5
                (dossier / "stat").write_text(f"{pid} ({comm}) " + " ".join(champs) + "\n", encoding="ascii")
            proc(10, ["/usr/lib/jvm/bin/java", "-cp", "g.jar", "GradleDaemon"], 400, comm="a) b")
            proc(11, ["java", "-jar", "utp.jar"], 990)
            proc(12, ["/usr/bin/javac", "A.java"], 100)
            proc(13, ["/sdk/platform-tools/adb", "-L", "tcp:5037"], 700)
            proc(14, ["bash", "-c", "java"], 100)
            self.assertEqual([(p, a) for p, a, _ in eb.processus_hote(str(racine))], [(10, 600), (11, 10), (13, 300)])


if __name__ == "__main__":
    unittest.main()
