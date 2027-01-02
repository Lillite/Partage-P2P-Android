"""gh-patient.sh (#487) : la limite d'appels de GitHub fait attendre puis réessayer, rien d'autre.

Un faux « gh » dans le PATH joue les réponses de GitHub ; un faux « sleep » note les attentes
au lieu de dormir. Le vrai script est lancé tel quel.
"""
import os
import pathlib
import stat
import subprocess
import tempfile
import time
import unittest

ICI = pathlib.Path(__file__).resolve().parent
SCRIPT = ICI.parent / "gh-patient.sh"
FLUX = ICI.parents[1] / "workflows" / "mise-a-jour.yml"

FAUX_GH = """#!/usr/bin/env bash
d="$FAUX_DOSSIER"
if [ "$1 $2" = "api rate_limit" ]; then echo "$(cat "$d/restants") $(cat "$d/reset")"; exit 0; fi
n=$(cat "$d/n" 2>/dev/null || echo 0); n=$((n + 1)); echo "$n" > "$d/n"
ligne=$(sed -n "${n}p" "$d/reponses")
case "$ligne" in
  ok) echo "contenu $*"; exit 0 ;;
  limite) echo '{"message":"API rate limit exceeded for installation."}'; echo "gh: API rate limit exceeded for installation." >&2; exit 1 ;;
  secondaire) echo '{"message":"You have exceeded a secondary rate limit."}'; echo "gh: You have exceeded a secondary rate limit." >&2; exit 1 ;;
  *) echo '{"message":"Not Found"}'; echo "gh: HTTP 404: Not Found" >&2; exit 1 ;;
esac
"""
FAUX_SLEEP = """#!/usr/bin/env bash
echo "$1" >> "$FAUX_DOSSIER/attentes"
"""


class GhPatient(unittest.TestCase):
    def lancer(self, reponses, reset=None, maxi=None, restants=0):
        dossier = tempfile.TemporaryDirectory()
        self.addCleanup(dossier.cleanup)
        d = pathlib.Path(dossier.name)
        for nom, corps in (("gh", FAUX_GH), ("sleep", FAUX_SLEEP)):
            (d / nom).write_text(corps)
            (d / nom).chmod(stat.S_IRWXU)
        (d / "reponses").write_text("\n".join(reponses) + "\n")
        (d / "reset").write_text(str(reset if reset is not None else int(time.time()) + 100))
        (d / "restants").write_text(str(restants))
        env = dict(os.environ, PATH=f"{d}:{os.environ['PATH']}", FAUX_DOSSIER=str(d))
        if maxi is not None:
            env["GH_PATIENT_MAX"] = str(maxi)
        r = subprocess.run([str(SCRIPT), "gh", "api", "repos/x/releases"], capture_output=True, text=True, env=env)
        attentes = (d / "attentes").read_text().split() if (d / "attentes").exists() else []
        appels = int((d / "n").read_text()) if (d / "n").exists() else 0
        return r, [int(a) for a in attentes], appels

    def test_reussite_directe_sans_attente(self):
        r, attentes, appels = self.lancer(["ok"])
        self.assertEqual(r.returncode, 0)
        self.assertEqual(r.stdout.strip(), "contenu api repos/x/releases")
        self.assertEqual((attentes, appels), ([], 1))

    def test_limite_attend_le_renouvellement_puis_reussit(self):
        r, attentes, appels = self.lancer(["limite", "ok"], reset=int(time.time()) + 100)
        self.assertEqual(r.returncode, 0, r.stderr)
        # seule la sortie de l'essai réussi : le corps JSON de l'erreur ne s'y mêle pas
        self.assertEqual(r.stdout, "contenu api repos/x/releases\n")
        self.assertEqual(appels, 2)
        self.assertEqual(len(attentes), 1)
        self.assertTrue(100 <= attentes[0] <= 106, attentes)
        self.assertIn("nouvel essai", r.stderr)

    def test_limite_secondaire_attend_une_minute(self):
        # la fenêtre d'une heure est dans le futur, mais la limite principale n'est pas épuisée
        r, attentes, _ = self.lancer(["secondaire", "ok"], reset=int(time.time()) + 3000, restants=412)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(attentes, [60])

    def test_vraie_erreur_rendue_sans_nouvel_essai(self):
        r, attentes, appels = self.lancer(["404", "ok"])
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("404", r.stderr)
        self.assertEqual(r.stdout, '{"message":"Not Found"}\n')  # rendue telle quelle
        self.assertEqual((attentes, appels), ([], 1))

    def test_attente_trop_longue_echoue_en_le_disant(self):
        r, attentes, appels = self.lancer(["limite", "ok"], reset=int(time.time()) + 3000, maxi=1200)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("au-delà de l'attente permise", r.stderr)
        self.assertEqual((attentes, appels), ([], 1))

    def test_budget_total_partage_entre_essais(self):
        r, attentes, appels = self.lancer(["limite", "limite", "limite", "ok"], reset=int(time.time()) + 500, maxi=1200)
        self.assertNotEqual(r.returncode, 0)
        self.assertEqual(len(attentes), 2)  # 2 × ~505 s, la 3e dépasserait 1 200 s
        self.assertEqual(appels, 3)


class FluxMiseAJour(unittest.TestCase):
    def test_appels_passent_par_gh_patient(self):
        s = FLUX.read_text(encoding="utf-8")
        self.assertIn('.github/scripts/gh-patient.sh gh api "repos/$GITHUB_REPOSITORY/releases', s)
        self.assertIn(".github/scripts/gh-patient.sh gh release download", s)
        self.assertIn('--output "$ou" --clobber', s)  # un essai coupé ne bloque pas le suivant

    def test_choix_rate_ne_se_dit_pas_defaut_de_l_appli(self):
        s = FLUX.read_text(encoding="utf-8")
        self.assertIn("needs: [versions, par-dessus]", s)
        self.assertIn("le robot n'a pas pu choisir les versions", s)
        self.assertIn('if [ "$VERSIONS" = failure ]; then', s)
        self.assertIn("VERSIONS: ${{ needs.versions.result }}", s)


if __name__ == "__main__":
    unittest.main()
