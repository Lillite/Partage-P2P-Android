"""Tests du relevé du tas pendant le singe (tests-emulateur.sh, ticket #326).

Les fonctions du singe sont lancées avec un faux adb : le tas « monte » d'un relevé à l'autre,
am dumpheap écrit un faux vidage. python3 -m unittest discover -s .github/scripts/tests
"""
import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ICI / "tests-emulateur.sh"

FAUX_ADB = r'''#!/usr/bin/env bash
f="$FAUX"
case "$*" in
  "shell getprop dalvik.vm.heapgrowthlimit") echo 192m ;;
  "shell pidof "*) echo 123 ;;
  "shell dumpsys meminfo 123")
    n=$(cat "$f/n" 2>/dev/null || echo 0); n=$((n + 1)); echo "$n" > "$f/n"
    ko=$(( n * PAS_KO )); echo "  Dalvik Heap    1000   2000   ${ko}   500" ;;
  "shell am dumpheap "*) echo "$*" >> "$f/vidages"; [ -z "$VIDAGE_RATE" ] || exit 1; echo vidage > "$f/tas.hprof" ;;
  "shell stat -c %s "*) [ -f "$f/tas.hprof" ] && wc -c < "$f/tas.hprof" || echo 0 ;;
  "pull "*) cp "$f/tas.hprof" "$3" 2>/dev/null || exit 1 ;;
  "shell monkey "*) sleep "$SINGE_S"; cat "$f/singe.txt" ;;
  *) : ;;
esac
'''


def fonctions():
    """Les fonctions du singe, sans le reste du script (qui lance l'émulateur)."""
    texte = SCRIPT.read_text()
    blocs = []
    for nom in ("limite_tas", "surveiller_tas", "analyser_tas", "releve_tas", "singe", "diagnostic_systeme"):
        m = re.search(rf"^{nom}\(\) {{.*?^}}\n", texte, re.S | re.M)
        if m:
            blocs.append(m.group(0))
    return "\n".join(blocs)


class SingeTas(unittest.TestCase):
    def lancer(self, pas_ko, singe_txt, vidage_rate=False):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d, True)
        faux = pathlib.Path(d, "faux")
        faux.mkdir()
        (faux / "singe.txt").write_text(singe_txt)
        outils = pathlib.Path(d, "outils")
        outils.mkdir()
        (outils / "adb").write_text(FAUX_ADB)
        (outils / "adb").chmod(0o755)
        # les scripts appelés par chemin relatif, et des analyses du tas factices
        scripts = pathlib.Path(d, ".github/scripts")
        scripts.mkdir(parents=True)
        shutil.copy(ICI / "singe-verdict.sh", scripts)
        for nom in ("releve-tas.py", "resume-tas-gardiens.py"):
            (scripts / nom).write_text("import sys\nprint('Classes de l\\'appli : analyse de', sys.argv[1])\n")
        pathlib.Path(d, "emulateur").mkdir()
        corps = fonctions() + '\npkg=fr.lillite.partage\nstatus=0\nsinge 1203 3000\necho "status=$status"\n'
        env = {**os.environ, "PATH": f"{outils}:{os.environ['PATH']}", "FAUX": str(faux),
               "PAS_KO": str(pas_ko), "SINGE_S": "7", "VIDAGE_RATE": "1" if vidage_rate else ""}
        sortie = subprocess.run(["bash", "-c", corps], cwd=d, capture_output=True, text=True, env=env, timeout=120)
        return sortie.stdout + sortie.stderr, faux, pathlib.Path(d, "emulateur")

    def test_vidage_des_le_premier_passage(self):
        """#326 : le tas qui dépasse 75 % est vidé et analysé au premier passage, sans rejouer la graine."""
        texte, faux, emu = self.lancer(80000, "// CRASH: fr.lillite.partage (pid 123)\n// Long Msg: java.lang.OutOfMemoryError: x\n")
        self.assertIn("vidage demandé (#326)", texte)
        self.assertIn("Classes de l'appli : analyse de", texte)
        self.assertEqual(1, len((faux / "vidages").read_text().splitlines()))  # un seul vidage
        self.assertTrue((emu / "tas-1203-premier-1.hprof.gz").exists())
        self.assertNotIn("graine 1203 rejouée", texte)  # rien à rejouer : le tas est déjà pris
        self.assertIn("status=1", texte)  # l'échec reste compté

    def test_tas_plein_sans_plantage_signale(self):
        """Un tas au-delà de 75 % est signalé même si l'appli tient jusqu'au bout."""
        texte, _, _ = self.lancer(80000, ":Sending Touch\n// Monkey finished\n")
        self.assertIn("::warning::Tas Java au-delà de 144 Mo", texte)
        self.assertIn("status=0", texte)

    def test_tas_normal_rien_de_plus(self):
        texte, faux, _ = self.lancer(5000, ":Sending Touch\n// Monkey finished\n")
        self.assertNotIn("vidage", texte.lower().replace("vidage à", ""))
        self.assertFalse((faux / "vidages").exists())
        self.assertIn("status=0", texte)

    def test_manque_de_memoire_sans_vidage_rejoue(self):
        """Sans vidage au premier passage (manque de mémoire trop soudain), la graine est rejouée."""
        texte, _, _ = self.lancer(5000, "// CRASH: fr.lillite.partage (pid 123)\n// Long Msg: java.lang.OutOfMemoryError: x\n")
        self.assertIn("Relevé du tas Java (graine 1203 rejouée", texte)
        self.assertIn("status=1", texte)


    def test_vidage_rate_rejoue(self):
        """Seuil franchi mais aucun vidage récupéré, puis manque de mémoire : la graine est rejouée."""
        texte, _, _ = self.lancer(80000, "// CRASH: fr.lillite.partage (pid 123)\n// Long Msg: java.lang.OutOfMemoryError: x\n", vidage_rate=True)
        self.assertIn("Vidage du tas demandé mais non récupéré", texte)
        self.assertIn("Relevé du tas Java (graine 1203 rejouée", texte)
        self.assertIn("status=1", texte)

    def test_gel_apres_vidage_dit(self):
        """Le vidage fige l'appli : un gel juste après est dit, et l'échec (tas plein) reste compté."""
        texte, _, _ = self.lancer(80000, "// NOT RESPONDING: fr.lillite.partage (pid 123)\n")
        self.assertIn("Gel probablement causé par le vidage du tas", texte)
        self.assertIn("status=1", texte)
        # un vrai gel, sans vidage : pas de cette explication
        texte, _, _ = self.lancer(5000, "// NOT RESPONDING: fr.lillite.partage (pid 123)\n")
        self.assertNotIn("Gel probablement causé par le vidage", texte)


if __name__ == "__main__":
    unittest.main()
