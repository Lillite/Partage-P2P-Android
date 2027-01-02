"""Tests de veille-progression.py (ticket #111) : la série des tests Android n'est arrêtée que si
elle n'avance plus, ou si elle dépasse sa durée maximale.

python3 -m unittest discover -s .github/scripts/tests
"""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ICI / "veille-progression.py"


class VeilleProgression(unittest.TestCase):
    def setUp(self):
        self.dossier = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dossier, ignore_errors=True)
        self.journal = self.dossier / "logcat.txt"
        self.sortie = self.dossier / "tests.txt"
        self.journal.write_text("ligne d'avant le lancement\n")

    def lancer(self, commande, sans_progres=2, total=30):
        debut = time.monotonic()
        p = subprocess.run(
            [sys.executable, str(SCRIPT), "--journal", str(self.journal), "--sortie", str(self.sortie),
             "--sans-progres", str(sans_progres), "--total", str(total), "--intervalle", "0.2",
             "--delai-kill", "2", "--", "bash", "-c", commande],
            capture_output=True, text=True, timeout=60)
        return p, time.monotonic() - debut

    def lancer_avec_releve(self, commande, releve, releve_max=5):
        return subprocess.run(
            [sys.executable, str(SCRIPT), "--journal", str(self.journal), "--sortie", str(self.sortie),
             "--sans-progres", "1", "--total", "30", "--intervalle", "0.2", "--delai-kill", "2",
             "--avant-arret", releve, "--avant-arret-max", str(releve_max), "--", "bash", "-c", commande],
            capture_output=True, text=True, timeout=60)

    def test_le_releve_tourne_avant_l_arret_pendant_que_la_serie_vit(self):
        # #401 : les piles de Gradle et d'UTP ne valent qu'avant l'arrêt de la série.
        temoin = self.dossier / "vivant"
        serie = f"echo $$ > {self.dossier}/pid; sleep 30"
        releve = f"bash -c 'kill -0 $(cat {self.dossier}/pid) && echo vivant > {temoin}'"
        p = self.lancer_avec_releve(serie, releve)
        self.assertEqual(p.returncode, 124, p.stdout)
        self.assertEqual(temoin.read_text().strip(), "vivant")
        self.assertIn("relevé avant l'arrêt", p.stdout)

    def test_le_releve_connait_le_motif_de_l_arret(self):
        # #401 : etape-bloquee.py ne relance une installation perdue qu'après un arrêt sans progrès.
        temoin = self.dossier / "motif"
        releve = f"bash -c 'echo $VEILLE_MOTIF > {temoin}'"
        p = self.lancer_avec_releve("sleep 30", releve)
        self.assertEqual(p.returncode, 124, p.stdout)
        self.assertEqual(temoin.read_text().strip(), "sans-progres")
        cmd = f"while true; do sleep 0.3; echo 'I TestRunner: started: t(fr.C)' >> {self.journal}; done"
        p = subprocess.run(
            [sys.executable, str(SCRIPT), "--journal", str(self.journal), "--sortie", str(self.sortie),
             "--sans-progres", "2", "--total", "3", "--intervalle", "0.2", "--delai-kill", "2",
             "--avant-arret", releve, "--", "bash", "-c", cmd], capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 124, p.stdout)
        self.assertEqual(temoin.read_text().strip(), "duree")

    def test_un_releve_trop_long_est_coupe_sans_changer_le_code(self):
        debut = time.monotonic()
        p = self.lancer_avec_releve("sleep 30", "sleep 20", releve_max=1)
        self.assertEqual(p.returncode, 124, p.stdout)
        self.assertIn("a dépassé", p.stdout)
        self.assertLess(time.monotonic() - debut, 15)

    def test_un_releve_impossible_ne_change_pas_le_code(self):
        p = self.lancer_avec_releve("sleep 30", "/nexiste/pas")
        self.assertEqual(p.returncode, 124, p.stdout)
        self.assertIn("n'a pas pu être lancé", p.stdout)

    def test_rend_le_code_de_la_commande_et_recopie_sa_sortie(self):
        p, _ = self.lancer("echo bonjour; echo au revoir; exit 3")
        self.assertEqual(p.returncode, 3)
        self.assertIn("bonjour\nau revoir\n", p.stdout)
        self.assertEqual(self.sortie.read_text(), "bonjour\nau revoir\n")
        self.assertNotIn("::error::", p.stdout)

    def test_la_sortie_d_un_lancement_precedent_est_remplacee(self):
        self.sortie.write_text("System has crashed\n")
        p, _ = self.lancer("echo seconde tentative")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.sortie.read_text(), "seconde tentative\n")

    def test_une_commande_finie_pendant_l_attente_n_est_pas_prise_pour_un_blocage(self):
        # Fin silencieuse après le seuil, mais avant la lecture suivante : ce n'est pas un blocage.
        p = subprocess.run(
            [sys.executable, str(SCRIPT), "--journal", str(self.journal), "--sortie", str(self.sortie),
             "--sans-progres", "1", "--total", "30", "--intervalle", "3", "--", "bash", "-c", "sleep 2; exit 5"],
            capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 5, p.stdout)
        self.assertNotIn("::error::", p.stdout)

    def test_succes_rend_zero(self):
        p, _ = self.lancer("echo fini")
        self.assertEqual(p.returncode, 0)

    def test_une_serie_longue_qui_avance_dans_le_journal_n_est_pas_coupee(self):
        # 6 s au total, silence côté Gradle, mais un test finit toutes les secondes : seuil de 2 s.
        cmd = (f"for i in 1 2 3 4 5 6; do sleep 1; "
               f"echo \"12-25 20:07:3$i  1  2 I TestRunner: finished: t$i(fr.Classe)\" >> {self.journal}; done; exit 0")
        p, duree = self.lancer(cmd, sans_progres=3)
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertGreaterEqual(duree, 5.5)
        self.assertNotIn("::error::", p.stdout)

    def test_une_serie_qui_avance_par_la_sortie_de_gradle_n_est_pas_coupee(self):
        p, _ = self.lancer("for i in 1 2 3 4 5; do sleep 1; echo \"> Task :t$i\"; done", sans_progres=2)
        self.assertEqual(p.returncode, 0, p.stdout)

    def test_les_lignes_du_journal_hors_motif_ne_comptent_pas(self):
        cmd = f"for i in $(seq 30); do sleep 0.3; echo 'D StrictMode: bruit' >> {self.journal}; done"
        p, duree = self.lancer(cmd, sans_progres=2)
        self.assertEqual(p.returncode, 124)
        self.assertIn("n'avancent plus depuis", p.stdout)
        self.assertLess(duree, 8)

    def test_le_journal_d_avant_le_lancement_ne_compte_pas(self):
        self.journal.write_text("I TestRunner: finished: ancien(fr.Classe)\n" * 50)
        p, _ = self.lancer("sleep 20", sans_progres=2)
        self.assertEqual(p.returncode, 124)

    def test_un_vrai_blocage_est_arrete_avec_sa_raison(self):
        p, duree = self.lancer("echo depart; sleep 50", sans_progres=2)
        self.assertEqual(p.returncode, 124)
        self.assertIn("::error::Les tests sur l'émulateur n'avancent plus depuis", p.stdout)
        self.assertIn("Dernier signe de vie : sortie : depart", p.stdout)
        self.assertLess(duree, 15)

    def test_la_duree_maximale_reste_un_garde_fou(self):
        cmd = f"while true; do sleep 0.5; echo 'I TestRunner: started: t(fr.C)' >> {self.journal}; done"
        p, duree = self.lancer(cmd, sans_progres=2, total=3)
        self.assertEqual(p.returncode, 124)
        self.assertIn("durent depuis plus de", p.stdout)
        self.assertIn("Ils avançaient encore : journal :", p.stdout)
        self.assertLess(duree, 15)

    def test_une_commande_qui_ignore_sigterm_est_tuee(self):
        p, duree = self.lancer("trap '' TERM; sleep 40", sans_progres=1)
        self.assertEqual(p.returncode, 124)
        self.assertLess(duree, 20)

    def test_les_processus_enfants_sont_arretes_aussi(self):
        marque = self.dossier / "enfant-vivant"
        cmd = f"(sleep 4; touch {marque}) & sleep 40"
        p, _ = self.lancer(cmd, sans_progres=1)
        self.assertEqual(p.returncode, 124)
        time.sleep(5)
        self.assertFalse(marque.exists(), "un processus enfant a survécu à l'arrêt")

    def test_un_journal_vide_en_cours_de_route_est_relu_depuis_le_debut(self):
        cmd = (f": > {self.journal}; for i in 1 2 3 4 5; do sleep 1; "
               f"echo 'I TestRunner: finished: t(fr.C)' >> {self.journal}; done")
        p, _ = self.lancer(cmd, sans_progres=2)
        self.assertEqual(p.returncode, 0, p.stdout)


    def test_un_enfant_qui_garde_la_sortie_ouverte_ne_bloque_pas_la_veille(self):
        p, duree = self.lancer("sleep 300 & echo fini; exit 0", sans_progres=20)
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("gardait leur sortie ouverte", p.stdout)
        self.assertLess(duree, 20)

    def test_une_commande_tuee_par_un_signal_est_un_echec(self):
        p, _ = self.lancer("kill -9 $$")
        self.assertEqual(p.returncode, 137)

    def test_un_journal_absent_ne_casse_pas_la_veille(self):
        self.journal.unlink()
        p, _ = self.lancer("echo ok")
        self.assertEqual(p.returncode, 0)

    def test_l_annotation_est_en_debut_de_ligne(self):
        p, _ = self.lancer("echo -n sans-fin-de-ligne; sleep 40", sans_progres=1)
        self.assertEqual(p.returncode, 124)
        self.assertRegex(p.stdout, r"(?m)^::error::")

    def test_des_seuils_absurdes_sont_refuses(self):
        for sans, total in ((0, 10), (-1, 10), (5, 0), (20, 10)):
            with self.subTest(sans=sans, total=total):
                p = subprocess.run(
                    [sys.executable, str(SCRIPT), "--journal", str(self.journal), "--sortie", str(self.sortie),
                     "--sans-progres", str(sans), "--total", str(total), "--", "true"],
                    capture_output=True, text=True, timeout=30)
                self.assertEqual(p.returncode, 2, p.stderr)


class LancerTestsDansLeShell(unittest.TestCase):
    """lancer_tests de tests-emulateur.sh, avec un faux gradlew : code transmis, blocage = échec."""

    def lancer(self, gradlew, sans_progres=2):
        dossier = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, dossier, ignore_errors=True)
        (dossier / ".github").mkdir()
        os.symlink(ICI, dossier / ".github" / "scripts")
        (dossier / "emulateur").mkdir()
        (dossier / "emulateur" / "logcat.txt").write_text("")
        faux = dossier / "gradlew"
        faux.write_text("#!/usr/bin/env bash\n" + gradlew + "\n")
        faux.chmod(0o755)
        texte = (ICI / "tests-emulateur.sh").read_text()
        bloc = texte[texte.index("bloque=0\n"):]
        bloc = bloc[:bloc.index("\n}\n") + 3]
        script = ("set -uo pipefail\ntaches=(:app:connectedDebugAndroidTest)\n"
                  "diagnostic_blocage() { echo DIAGNOSTIC; }\n" + bloc +
                  "lancer_tests\necho \"status=$status bloque=$bloque\"\n")
        env = dict(os.environ, PARTAGE_TESTS_SANS_PROGRES=str(sans_progres))
        return subprocess.run(["bash", "-c", script], cwd=dossier, env=env, capture_output=True, text=True,
                              timeout=120)

    def test_le_code_de_gradle_est_transmis(self):
        self.assertIn("status=0 bloque=0", self.lancer("echo ok").stdout)
        p = self.lancer("echo FAILED; exit 1")
        self.assertIn("status=1 bloque=0", p.stdout)
        self.assertNotIn("DIAGNOSTIC", p.stdout)

    def test_un_blocage_lance_le_diagnostic_et_echoue(self):
        p = self.lancer("sleep 60", sans_progres=1)
        self.assertIn("DIAGNOSTIC", p.stdout)
        self.assertIn("status=1 bloque=1", p.stdout)
        self.assertIn("::error::Les tests sur l'émulateur n'avancent plus", p.stdout)


class BranchementDansTestsEmulateur(unittest.TestCase):
    """tests-emulateur.sh passe par la veille, et plus par une limite fixe de 20 minutes."""

    def test_la_serie_passe_par_la_veille(self):
        texte = (ICI / "tests-emulateur.sh").read_text()
        corps = texte.split("lancer_tests() {", 1)[1].split("\n}\n", 1)[0]
        self.assertIn("veille-progression.py", corps)
        self.assertIn("--journal emulateur/logcat.txt", corps)
        self.assertIn("--sortie emulateur/tests.txt", corps)
        self.assertNotIn("timeout --kill-after=60 20m", corps)
        self.assertIn("diagnostic_blocage", corps)

    def test_un_blocage_fait_echouer_le_job_meme_apres_une_seconde_tentative_reussie(self):
        texte = (ICI / "tests-emulateur.sh").read_text()
        fin = texte[texte.index("if systeme_tombe; then"):]
        self.assertRegex(fin, r'if \[ "\$bloque" -eq 1 \]; then\n  status=1\nfi')

    def test_le_logcat_est_relance_avant_la_seconde_tentative(self):
        texte = (ICI / "tests-emulateur.sh").read_text()
        seconde = texte[texte.index("if systeme_tombe; then"):]
        seconde = seconde[:seconde.index("  lancer_tests\n")]
        self.assertIn('kill -0 "$logcat"', seconde)
        self.assertIn("adb logcat -v threadtime >> emulateur/logcat.txt", seconde)

    def test_le_journal_surveille_est_ecrit_avant_la_serie(self):
        texte = (ICI / "tests-emulateur.sh").read_text()
        self.assertLess(texte.index("adb logcat -v threadtime > emulateur/logcat.txt"), texte.index("\nlancer_tests\n"))


if __name__ == "__main__":
    unittest.main()
