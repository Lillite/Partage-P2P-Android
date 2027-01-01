"""Garde du démarrage de l'émulateur (#352)."""
import contextlib
import importlib.util
import io
import os
import pathlib
import signal
import subprocess
import sys
import tempfile
import time
import unittest
import unittest.mock

ICI = pathlib.Path(__file__).resolve().parent
SCRIPT = ICI.parent / "garde-demarrage-emulateur.py"
_spec = importlib.util.spec_from_file_location("garde", SCRIPT)
G = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(G)

ATTENTE = "/usr/local/lib/android/sdk/platform-tools/adb -s emulator-5554 shell getprop sys.boot_completed"
QEMU = (900, 500, "/usr/local/lib/android/sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64 -avd test")


class Selection(unittest.TestCase):
    def test_seul_l_appel_d_attente_bloque_est_choisi(self):
        liste = [
            (10, 3600, ATTENTE),                                   # bloqué
            (11, 5, ATTENTE),                                      # appel normal, récent
            (12, 3600, "adb -s emulator-5554 logcat"),             # autre commande adb
            (13, 3600, "adb -L tcp:5037 fork-server server"),      # serveur adb
            (14, 3600, "python3 x.py getprop sys.boot_completed"), # pas adb
            (15, 3600, ""),
        ]
        self.assertEqual([p for p, _, _ in G.bloques(liste, seuil=60, moi=1)], [10])

    def test_la_garde_ne_se_choisit_jamais_elle_meme(self):
        self.assertEqual(G.bloques([(7, 999, ATTENTE)], seuil=60, moi=7), [])

    def test_processus_lit_bien_l_age_d_un_vrai_processus(self):
        p = subprocess.Popen(["sleep", "30"])
        try:
            time.sleep(1.2)
            (age,) = [a for pid, a, _ in G.processus() if pid == p.pid]
            self.assertTrue(0.5 < age < 20, age)
        finally:
            p.kill()
            p.wait()


class Boucle(unittest.TestCase):
    def faire(self, listes, demarres, duree=100, emulateur=True, escalade=1000, etat="offline"):
        t = [0.0]
        tues, notes = [], []
        self.reparations = []

        def lister():
            return (listes.pop(0) if listes else []) + ([QEMU] if emulateur else [])

        def est_demarre():
            return demarres.pop(0) if demarres else False

        def dormir(s):
            t[0] += s

        n = G.veiller(duree=duree, pause=10, escalade=escalade, lister=lister, tuer=lambda p, s: tues.append((p, s)),
                      est_demarre=est_demarre, horloge=lambda: t[0], dormir=dormir,
                      diag=lambda: "diag", noter=notes.append, lire_etat=lambda: etat,
                      reparer_lien=lambda rang: self.reparations.append(rang) or f"rang {rang}")
        return n, tues, notes

    def test_lien_adb_fige_alors_que_device_est_repare_puis_demarrage(self):
        # 31 déc. : « device », mais chaque adb shell reste sans réponse.
        n, tues, notes = self.faire([[(10, 75, ATTENTE)], []], [False, True], etat="device")
        self.assertEqual(self.reparations, [0])
        self.assertTrue(any("réparation du lien 1/1" in x for x in notes))
        self.assertIn("Démarrage fini après 1", notes[-1])

    def test_une_seule_reparation_puis_escalade_inchangee(self):
        listes = [[(10 + i, 75, ATTENTE)] for i in range(20)]
        n, tues, notes = self.faire(listes, [], duree=200, escalade=50, etat="device")
        self.assertEqual(self.reparations, [0])
        self.assertIn((900, signal.SIGKILL), tues)
        self.assertTrue(any("émulateur arrêté" in x for x in notes))

    def test_offline_pas_de_reparation(self):
        self.faire([[(10, 120, ATTENTE)], []], [False, True], etat="offline")
        self.assertEqual(self.reparations, [])

    def test_etat_illisible_pas_de_reparation(self):
        self.faire([[(10, 120, ATTENTE)], []], [False, True], etat="(TimeoutExpired)")
        self.assertEqual(self.reparations, [])

    def test_sans_appel_bloque_pas_de_reparation(self):
        self.faire([[(11, 1, ATTENTE)], []], [False, True], etat="device")
        self.assertEqual(self.reparations, [])

    def test_appel_bloque_arrete_puis_demarrage(self):
        n, tues, notes = self.faire([[(10, 120, ATTENTE)], []], [False, True])
        self.assertEqual((n, tues), (1, [(10, signal.SIGKILL)]))
        self.assertIn("arrêté (pid 10)", notes[0])
        self.assertIn("Démarrage fini après 1", notes[-1])

    def test_demarrage_normal_rien_n_est_note(self):
        n, tues, notes = self.faire([[(11, 1, ATTENTE)]], [True])
        self.assertEqual((n, tues, notes), (0, [], []))

    def test_sans_emulateur_aucun_appel_a_adb(self):
        appels = []
        t = [0.0]
        G.veiller(duree=30, pause=10, lister=lambda: [], est_demarre=lambda: appels.append(1),
                  horloge=lambda: t[0], dormir=lambda s: t.__setitem__(0, t[0] + s), diag=lambda: "", noter=lambda x: None)
        self.assertEqual(appels, [])

    def test_blocages_repetes_l_emulateur_est_arrete_puis_plus_d_attente(self):
        listes = [[(10 + i, 120, ATTENTE)] for i in range(20)]
        n, tues, notes = self.faire(listes, [], duree=200, escalade=50)
        self.assertIn((900, signal.SIGKILL), tues)
        self.assertEqual(sum(1 for p, _ in tues if p == 900), 1, "l'émulateur n'est arrêté qu'une fois")
        self.assertTrue(any("émulateur arrêté" in x for x in notes))

    def test_jamais_demarre_la_garde_s_arrete_et_le_dit(self):
        n, _, notes = self.faire([], [], duree=50)
        self.assertEqual(n, 0)
        self.assertIn("jamais fini", notes[-1])


class VraiProcessus(unittest.TestCase):
    def test_un_appel_bloque_est_vraiment_arrete(self):
        # Un vrai processus, vu par la vraie lecture de /proc ; seule sa ligne de commande est
        # présentée comme celle de l'attente d'adb.
        p = subprocess.Popen(["sleep", "300"])
        try:
            time.sleep(1.5)

            def lister():
                return [(pid, age, ATTENTE if pid == p.pid else ligne) for pid, age, ligne in G.processus()] + [QEMU]

            notes = []
            n = G.veiller(duree=30, pause=0.2, seuil=1, lister=lister, tuer=lambda pid, sig: os.kill(pid, sig) if pid == p.pid else None,
                          est_demarre=lambda: p.poll() is not None,
                          diag=lambda: "diag", noter=notes.append, lire_etat=lambda: "offline")
            self.assertEqual(n, 1)
            self.assertEqual(p.wait(timeout=5), -signal.SIGKILL)
            self.assertIn(f"pid {p.pid}", notes[0])
        finally:
            if p.poll() is None:
                p.kill()


class LigneDeCommande(unittest.TestCase):
    def test_rapport_vide_puis_rapport_avec_erreur(self):
        with tempfile.TemporaryDirectory() as d:
            env = dict(os.environ, RUNNER_TEMP=d)
            p = subprocess.run([sys.executable, "-I", str(SCRIPT), "rapport"], env=env, capture_output=True, text=True)
            self.assertEqual(p.returncode, 0)
            self.assertIn("rien à signaler", p.stdout)
            journal = pathlib.Path(d, "garde-demarrage-emulateur.txt")
            journal.write_text("Garde arrêtée au bout de 1800 s, démarrage jamais fini (0 appel(s) arrêté(s)).\n", encoding="utf-8")
            p = subprocess.run([sys.executable, "-I", str(SCRIPT), "rapport"], env=env, capture_output=True, text=True)
            self.assertNotIn("::error::", p.stdout)
            self.assertIn("::warning::", p.stdout)
            journal.write_text("03:27:20 UTC : appel bloqué depuis 70 s arrêté (pid 4) : adb\n", encoding="utf-8")
            pathlib.Path(d, "garde-demarrage-emulateur.txt.sortie").write_text("Traceback\n", encoding="utf-8")
            p = subprocess.run([sys.executable, "-I", str(SCRIPT), "rapport"], env=env, capture_output=True, text=True)
            self.assertIn("::error::", p.stdout)
            self.assertIn("appel bloqué", p.stdout)
            self.assertIn("Traceback", p.stdout)

    def test_demarrer_rend_la_main_aussitot_et_efface_l_ancien_journal(self):
        with tempfile.TemporaryDirectory() as d:
            ancien = pathlib.Path(d, "garde-demarrage-emulateur.txt")
            ancien.write_text("vieux\n", encoding="utf-8")
            # PATH sans adb : la garde tourne, ne trouve rien, et on l'arrête à la fin du test.
            # Ni adb ni émulateur ici : la garde lancée attend sans rien faire ; arrêtée en fin de test.
            env = dict(os.environ, RUNNER_TEMP=d, PATH=d, ANDROID_HOME=d, ANDROID_SDK_ROOT=d)
            try:
                debut = time.monotonic()
                p = subprocess.run([sys.executable, "-I", str(SCRIPT), "demarrer"], env=env, capture_output=True,
                                   text=True, timeout=20)
                self.assertLess(time.monotonic() - debut, 10)
                self.assertEqual(p.returncode, 0)
                self.assertFalse(ancien.exists())
            finally:
                subprocess.run(["pkill", "-f", f"{SCRIPT} veiller"], check=False)

    def test_argument_inconnu(self):
        p = subprocess.run([sys.executable, "-I", str(SCRIPT), "autre"], capture_output=True, text=True)
        self.assertEqual(p.returncode, 2)


if __name__ == "__main__":
    unittest.main()


class LienAdb(unittest.TestCase):
    def test_etat_lit_la_derniere_ligne_de_la_sortie_standard(self):
        class P:
            stdout = "* daemon not running; starting now at tcp:5037\ndevice\n"
        vus = []
        self.assertEqual(G.etat(lancer=lambda args, **k: vus.append(args) or P()), "device")
        self.assertEqual(vus[0][1:], ["-s", "emulator-5554", "get-state"])

    def test_etat_qui_ne_repond_pas(self):
        def lent(args, **k):
            raise subprocess.TimeoutExpired(args, 10)
        self.assertEqual(G.etat(lancer=lent), "(TimeoutExpired)")

    def test_la_reparation_arrete_le_serveur_adb(self):
        vus = []
        G.reparer(0, faire=lambda args, delai: vus.append(args) or "ok")
        self.assertEqual(vus[0][1:], ["kill-server"])

    def test_l_attente_des_scripts_de_test_n_est_pas_visee(self):
        # attendre-android.sh appelle « adb shell getprop sys.boot_completed » sans -s.
        script = (1, 120, "/sdk/platform-tools/adb shell getprop sys.boot_completed")
        self.assertEqual(G.bloques([script], 60, moi=0), [])

    def test_rapport_blocage_repare_en_avertissement(self):
        with tempfile.TemporaryDirectory() as d, unittest.mock.patch.dict(os.environ, {"RUNNER_TEMP": d}):
            G.ecrire("13:10:23 UTC : appel bloqué depuis 75 s arrêté (pid 10) : adb\nréparation du lien 1/1")
            G.ecrire("Démarrage fini après 1 appel(s) bloqué(s) arrêté(s).")
            with contextlib.redirect_stdout(io.StringIO()) as out:
                G.rapport()
        self.assertIn("::warning::L'émulateur a démarré", out.getvalue())
        self.assertNotIn("::error::", out.getvalue())

    def test_rapport_blocage_non_repare_en_erreur(self):
        with tempfile.TemporaryDirectory() as d, unittest.mock.patch.dict(os.environ, {"RUNNER_TEMP": d}):
            G.ecrire("13:10:23 UTC : appel bloqué depuis 75 s arrêté (pid 10) : adb")
            G.ecrire("Toujours pas démarré 900 s après le premier blocage : émulateur arrêté")
            with contextlib.redirect_stdout(io.StringIO()) as out:
                G.rapport()
        self.assertIn("::error::", out.getvalue())


class Branchement(unittest.TestCase):
    def test_le_rapport_tourne_a_chaque_job(self):
        import pathlib
        racine = pathlib.Path(__file__).resolve().parents[3]
        for f in sorted((racine / ".github/workflows").glob("*.yml")):
            texte = f.read_text(encoding="utf-8")
            if "garde-demarrage-emulateur.py rapport" in texte:
                self.assertNotIn("(#352)\n        if: failure()", texte, f.name)
