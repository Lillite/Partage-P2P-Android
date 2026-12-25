"""Tests de erreurs-r8.py : erreurs rattrapées de la version optimisée relevées dans le journal Android.

python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import pathlib
import subprocess
import sys
import tempfile
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("erreurs_r8", ICI / "erreurs-r8.py")
r8 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(r8)

JOURNAL = """\
12-25 03:00:00.000   500   520 I ActivityManager: Start proc 4242:fr.lillite.partage/u0a85 for activity fr.lillite.partage/.MainActivity
12-25 03:00:00.100   500   520 I ActivityManager: Start proc 4300:fr.lillite.partage:i2p/u0a85 for service fr.lillite.partage/.I2pService
12-25 03:00:01.000  4242  4250 W System.err: java.lang.ClassNotFoundException: Didn't find class "a.b.c" on path: DexPathList
12-25 03:00:01.001  4242  4250 W System.err: 	at dalvik.system.BaseDexClassLoader.findClass(BaseDexClassLoader.java:134)
12-25 03:00:01.002  4242  4251 I Autre: ligne d'un autre fil
12-25 03:00:01.003  4242  4250 W System.err: 	at fr.lillite.partage.Exemple.charger(Exemple.kt:12)
12-25 03:00:01.004  4242  4250 W System.err: Caused by: java.lang.NoClassDefFoundError: a.b.c
12-25 03:00:01.005  4242  4250 W System.err: 	... 12 more
12-25 03:00:02.000  4300  4301 E Partage: kotlinx.serialization.MissingFieldException: Field 'id' is required
12-25 03:00:03.000   777   778 W System.err: java.lang.ClassNotFoundException: com.autre.Appli
12-25 03:00:04.000  4242  4260 I art: Rejecting re-init on previously-failed class java.lang.Class<androidx.Exemple>: java.lang.NoClassDefFoundError
12-25 03:00:05.000  4242  4250 I Partage: tout va bien
"""


class ErreursR8(unittest.TestCase):
    def test_seuls_les_processus_de_l_appli(self):
        restes, _ = r8.releve(JOURNAL, [])
        messages = [l for l, _ in restes]
        self.assertEqual(3, len(messages))
        self.assertFalse(any("com.autre.Appli" in m for m in messages))  # pid 777, pas l'appli
        self.assertTrue(any("MissingFieldException" in m for m in messages))  # processus :i2p compris

    def test_pid_compte_de_son_demarrage_a_sa_fin(self):
        journal = "\n".join([
            "12-25 03:00:00.000  4242  4250 W System.err: java.lang.NoSuchMethodError: avant le démarrage",
            "12-25 03:00:00.500   500   520 I ActivityManager: Start proc 4242:fr.lillite.partage/u0a85 for pre-top-activity {fr.lillite.partage/fr.lillite.partage.MainActivity}",
            "12-25 03:00:01.000  4242  4250 W System.err: java.lang.NoSuchMethodError: pendant",
            "12-25 03:00:02.000   500   520 I ActivityManager: Process fr.lillite.partage (pid 4242) has died: fg  TOP",
            "12-25 03:00:03.000  4242  4250 W System.err: java.lang.NoSuchMethodError: pid réutilisé",
            "12-25 03:00:04.000   500   520 I ActivityManager: Start proc 4300:fr.lillite.partage:i2p/u0a85 for service",
            "12-25 03:00:05.000   500   520 I ActivityManager: Killing 4300:fr.lillite.partage:i2p/u0a85 (adj 900): empty",
            "12-25 03:00:06.000  4300  4301 W System.err: java.lang.NoSuchMethodError: après la fin",
            "12-25 03:00:01.000  4242  4250 W System.err: java.lang.NoSuchMethodError: pendant",
        ]) + "\n"
        restes, _ = r8.releve(journal, [])
        self.assertEqual(["pendant"], [l.rsplit(": ", 1)[1] for l, _ in restes])  # doublon compris une fois

    def test_cause_separee_de_son_erreur_comptee_avec_elle(self):
        journal = "\n".join([
            "12-25 04:00:00.000   500   520 I ActivityManager: Start proc 3748:fr.lillite.partage/u0a85 for activity",
            "12-25 04:14:17.386  3748  3748 I lillite.partag: Rejecting re-init on previously-failed class java.lang.Class<jm>: java.lang.NoClassDefFoundError: Failed resolution of: Landroid/os/X;",
            "12-25 04:14:17.386  3748  3748 I lillite.partag:   at void fr.lillite.partage.PartageApp.f() (r8:307)",
            "12-25 04:14:17.386  3748  3748 I lillite.partag: (pile coupée par Android)",
            "12-25 04:14:17.387  3748  3748 I lillite.partag: Caused by: java.lang.ClassNotFoundException: Didn't find class \"android.os.X\"",
            "12-25 04:14:17.387  3748  3748 I lillite.partag:   at java.lang.Class dalvik.system.BaseDexClassLoader.findClass(BaseDexClassLoader.java:134)",
            # une cause sans erreur avant elle dans ce fil reste relevée
            "12-25 04:14:18.000  3748  3799 W System.err: Caused by: java.lang.NoSuchMethodError: seule",
        ]) + "\n"
        restes, _ = r8.releve(journal, [])
        self.assertEqual(2, len(restes))
        self.assertIn("Rejecting re-init", restes[0][0])
        self.assertIn("seule", restes[1][0])

    def test_suite_de_la_pile_du_meme_fil(self):
        restes, _ = r8.releve(JOURNAL, [])
        _, suite = restes[0]
        self.assertEqual(4, len(suite))  # (journal de base)  # la cause fait partie de la même erreur, pas une de plus
        self.assertIn("BaseDexClassLoader", suite[0])
        self.assertIn("fr.lillite.partage.Exemple", suite[1])
        self.assertIn("Caused by", suite[2])
        self.assertFalse(any("autre fil" in s for s in suite))

    def test_connues_avec_raison_expliquees(self):
        liste = r8.connues("# commentaire\n\nRejecting re-init on .*androidx\\.Exemple # sans effet, essai d'API absente sur Android 9\n")
        restes, expliquees = r8.releve(JOURNAL, liste)
        self.assertEqual(2, len(restes))
        self.assertEqual(1, len(expliquees))
        self.assertIn("Android 9", expliquees[0][1])

    def test_connue_cherchee_dans_toute_la_pile(self):
        liste = r8.connues("fr\\.lillite\\.partage\\.Exemple\\.charger # essai d'une classe facultative\n")
        restes, expliquees = r8.releve(JOURNAL, liste)
        self.assertEqual(1, len(expliquees))
        self.assertEqual(2, len(restes))

    def test_connue_sans_raison_refusee(self):
        with self.assertRaises(ValueError):
            r8.connues("ClassNotFoundException\n")

    def test_script_complet(self):
        with tempfile.TemporaryDirectory() as d:
            j = pathlib.Path(d, "logcat.txt")
            vide = pathlib.Path(d, "connues.txt")
            vide.write_text("# rien\n")
            j.write_text(JOURNAL)
            r = subprocess.run([sys.executable, str(ICI / "erreurs-r8.py"), str(j), str(vide)], capture_output=True, text=True)
            self.assertEqual(1, r.returncode)
            self.assertEqual(3, r.stdout.count("::error::"))
            # journal propre
            j.write_text(JOURNAL.splitlines()[0] + "\n12-25 03:00:05.000  4242  4250 I Partage: tout va bien\n")
            r = subprocess.run([sys.executable, str(ICI / "erreurs-r8.py"), str(j), str(vide)], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stdout)
            # aucun démarrage de l'appli : le relevé ne peut rien prouver, il échoue
            j.write_text("12-25 03:00:05.000   777   778 I Autre: rien\n")
            r = subprocess.run([sys.executable, str(ICI / "erreurs-r8.py"), str(j), str(vide)], capture_output=True, text=True)
            self.assertEqual(1, r.returncode)
            self.assertIn("Aucun démarrage", r.stdout)

    def test_au_dela_de_quatre_une_seule_annotation_pour_le_reste(self):
        lignes = [JOURNAL.splitlines()[0]] + [
            f"12-25 03:00:0{i}.000  4242  4250 W System.err: java.lang.NoSuchMethodError: m{i}" for i in range(8)]
        with tempfile.TemporaryDirectory() as d:
            j = pathlib.Path(d, "logcat.txt")
            j.write_text("\n".join(lignes) + "\n")
            r = subprocess.run([sys.executable, str(ICI / "erreurs-r8.py"), str(j)], capture_output=True, text=True)
            erreurs = [l for l in r.stdout.splitlines() if l.startswith("::error::")]
            self.assertEqual(r8.ANNOTATIONS_SEULES + 1, len(erreurs))
            for i in range(8):
                self.assertIn(f"m{i}", r.stdout)

    def test_liste_du_depot_valide(self):
        r8.connues((ICI.parent / "parite-erreurs-connues.txt").read_text(encoding="utf-8"))

    def test_appele_par_la_parite(self):
        s = (ICI / "parite-optimisee.sh").read_text(encoding="utf-8")
        self.assertIn("erreurs-r8.py parite/logcat.txt .github/parite-erreurs-connues.txt || status=1", s)


if __name__ == "__main__":
    unittest.main()
