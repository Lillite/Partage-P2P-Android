"""#401 : une installation perdue par adb relance adb et la série une fois, rien d'autre.

Le vrai bloc de tests-emulateur.sh est extrait et exécuté avec un faux adb et un faux lancer_tests.
"""
import os
import pathlib
import re
import stat
import subprocess
import tempfile
import unittest

ICI = pathlib.Path(__file__).resolve().parent
SCRIPT = ICI.parent / "tests-emulateur.sh"
DEBUT = "if [ \"$bloque\" -eq 1 ] && grep -qs '^installation perdue par adb' emulateur/etape.txt; then"


def bloc():
    s = SCRIPT.read_text(encoding="utf-8")
    i = s.index(DEBUT)
    j = s.index("\nfi\n", i) + len("\nfi\n")
    return s[i:j]


class InstallationPerdue(unittest.TestCase):
    def lancer(self, etape, bloque_avant=1, seconde_bloque=False):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        racine = pathlib.Path(d.name)
        (racine / "emulateur").mkdir()
        (racine / "bin").mkdir()
        (racine / ".github" / "scripts").mkdir(parents=True)
        if etape is not None:
            (racine / "emulateur" / "etape.txt").write_text(etape + "\n", encoding="utf-8")
        for nom, corps in (("bin/adb", 'echo "adb $*" >> "$RACINE/appels"\n'),
                           ("bin/sleep", ""),
                           (".github/scripts/attendre-android.sh", 'echo "attendre" >> "$RACINE/appels"\n')):
            f = racine / nom
            f.write_text("#!/usr/bin/env bash\n" + corps, encoding="utf-8")
            f.chmod(stat.S_IRWXU)
        script = f"""set -uo pipefail
bloque={bloque_avant}
status=1
logcat=999999
lancer_tests() {{ echo "lancer_tests" >> "$RACINE/appels"; {"bloque=1; status=1" if seconde_bloque else "status=0"}; }}
{bloc()}
echo "bloque=$bloque status=$status"
"""
        r = subprocess.run(["bash", "-c", script], cwd=racine, capture_output=True, text=True,
                           env=dict(os.environ, RACINE=str(racine), PATH=f"{racine / 'bin'}:{os.environ['PATH']}"))
        appels = (racine / "appels").read_text().splitlines() if (racine / "appels").exists() else []
        return r, appels, sorted(p.name for p in (racine / "emulateur").iterdir())

    def test_installation_perdue_relance_adb_puis_la_serie(self):
        r, appels, fichiers = self.lancer("installation perdue par adb : … il manque l'appli")
        self.assertIn("bloque=0 status=0", r.stdout)
        self.assertIn("adb kill-server", appels)
        self.assertIn("adb start-server", appels)
        self.assertLess(appels.index("adb kill-server"), appels.index("attendre"))
        self.assertEqual(appels[-1], "lancer_tests")
        self.assertEqual(appels.count("lancer_tests"), 1)
        self.assertIn("::warning::Installation des APK perdue par adb", r.stdout)
        self.assertIn("etape-premiere-serie.txt", fichiers)

    def test_seconde_serie_bloquee_reste_un_echec(self):
        r, _, _ = self.lancer("installation perdue par adb : …", seconde_bloque=True)
        self.assertIn("bloque=1 status=1", r.stdout)

    def test_autre_blocage_sans_relance(self):
        for etape in ("installation : il manque l'appli", "lancement : tout est installé", "tests : l'appli tourne"):
            with self.subTest(etape=etape):
                r, appels, _ = self.lancer(etape)
                self.assertEqual(appels, [])
                self.assertIn("bloque=1 status=1", r.stdout)

    def test_sans_blocage_rien_ne_se_passe(self):
        r, appels, _ = self.lancer("installation perdue par adb : …", bloque_avant=0)
        self.assertEqual(appels, [])

    def test_le_bloc_est_juste_apres_la_premiere_serie(self):
        s = SCRIPT.read_text(encoding="utf-8")
        self.assertRegex(s, re.escape("lancer_tests\n# #401"))
        self.assertLess(s.index(DEBUT), s.index("systeme_tombe() {"))


if __name__ == "__main__":
    unittest.main()
