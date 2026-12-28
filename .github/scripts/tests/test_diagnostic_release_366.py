"""Diagnostic des dex dans la vérification d'une release (ticket #366).

Le bloc de scripts/verifier-reproductible.sh qui décrit une version optimisée différente est
exécuté pour de vrai dans bash (set -euo pipefail et le même piège ERR que le script), avec un faux
diagnostic-dex.py qui écrit ses arguments : il doit tourner une seule fois, seulement pour une
version optimisée, passer les deux mapping.txt quand ils existent, ne jamais faire échouer la
vérification et ne jamais toucher au verdict.
"""
import pathlib
import re
import subprocess
import tempfile
import textwrap
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = RACINE / "scripts/verifier-reproductible.sh"
WORKFLOW = RACINE / ".github/workflows/reproductibilite.yml"


def bloc_diagnostic() -> str:
    texte = SCRIPT.read_text(encoding="utf-8")
    m = re.search(r"\n(  # Ticket #366 :.*?\n  fi\n)done", texte, re.S)
    assert m, "bloc du diagnostic #366 introuvable dans verifier-reproductible.sh"
    return m.group(1)


class BlocDiagnostic(unittest.TestCase):
    def lancer(self, apks, *, optimise="oui", avis="non", mapping=True, code_diag=0, recompile=True):
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            faux = d / "diagnostic-dex.py"
            faux.write_text(textwrap.dedent(f"""\
                import sys
                print("DIAG", " ".join(sys.argv[1:]))
                sys.exit({code_diag})
            """), encoding="utf-8")
            src = d / "src"
            (src / "app/build/outputs/mapping/release").mkdir(parents=True)
            if recompile:
                (src / "app/build/outputs/mapping/release/mapping.txt").write_text("a -> b:\n")
            pub_map = d / "publie-mapping.txt"
            if mapping:
                pub_map.write_text("a -> c:\n")
            boucle = "\n".join(
                f'nom={n}; pub=/p/{n}; fait=/f/{n}\n{bloc_diagnostic()}' for n in apks)
            programme = textwrap.dedent(f"""\
                set -euo pipefail
                trap 'echo "Erreur technique ligne $LINENO" >&2; exit 2' ERR
                diagnostic={faux}
                src={src}
                mapping_publie={pub_map if mapping else ""}
                PARTAGE_REPRO_SDK={d}/sdk
                optimise={optimise}
                avis={avis}
                statut=1
                diagnostic_fait=non
            """) + boucle + '\necho "STATUT=$statut"\n'
            r = subprocess.run(["bash", "-c", programme], capture_output=True, text=True, timeout=60)
            return r, str(pub_map), str(src / "app/build/outputs/mapping/release/mapping.txt")

    def test_une_seule_fois_pour_la_version_optimisee_avec_les_deux_mapping(self):
        r, pub_map, rec_map = self.lancer(["P-arm64-v8a-debug.apk", "P-arm64-v8a.apk", "P-x86_64.apk"])
        self.assertEqual(r.returncode, 0, r.stderr)
        diags = [l for l in r.stdout.splitlines() if l.startswith("DIAG")]
        self.assertEqual(diags, [f"DIAG --mapping {pub_map} {rec_map} /p/P-arm64-v8a.apk /f/P-arm64-v8a.apk"])
        self.assertIn("STATUT=1", r.stdout)

    def test_sans_mapping_publie_le_diagnostic_tourne_quand_meme(self):
        r, _, _ = self.lancer(["P-universal.apk"], mapping=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("noms raccourcis de R8 non comparés", r.stdout)
        self.assertIn("DIAG /p/P-universal.apk /f/P-universal.apk", r.stdout)

    def test_sans_mapping_recompile_les_noms_ne_sont_pas_compares(self):
        r, _, _ = self.lancer(["P-arm64-v8a.apk"], recompile=False)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("noms raccourcis de R8 non comparés", r.stdout)
        self.assertIn("DIAG /p/P-arm64-v8a.apk /f/P-arm64-v8a.apk", r.stdout)

    def test_un_diagnostic_qui_echoue_ne_fait_pas_echouer_la_verification(self):
        r, _, _ = self.lancer(["P-arm64-v8a.apk"], code_diag=3)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertNotIn("Erreur technique", r.stderr)
        self.assertIn("STATUT=1", r.stdout)

    def test_rien_pour_un_apk_identique_le_debogage_ou_les_extensions(self):
        for kw, apks in ((dict(avis="oui"), ["P-arm64-v8a.apk"]),
                         (dict(optimise="non"), ["P-arm64-v8a.apk"]),
                         ({}, ["P-arm64-v8a-debug.apk", "ExtensionRAR-x.apk", "ExtensionPython-x.apk"])):
            r, _, _ = self.lancer(apks, **kw)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertNotIn("DIAG", r.stdout, (kw, apks))

    def test_le_bloc_ne_touche_pas_au_verdict(self):
        self.assertNotRegex(bloc_diagnostic(), r"\bstatut=")


class Workflow(unittest.TestCase):
    def test_le_job_release_lit_le_mapping_publie_sans_jamais_bloquer(self):
        wf = WORKFLOW.read_text(encoding="utf-8")
        job = wf[wf.index("\n  release:"):wf.index("\n  pages:")]
        self.assertIn("actions: read", job)
        etape = job[job.index("- name: Correspondance R8 de la compilation publiée"):job.index("- name: Recompiler et comparer")]
        self.assertIn("continue-on-error: true", etape)
        self.assertIn("r8-correspondance-publie", etape)
        self.assertIn('--mapping-publie "$MAPPING_PUBLIE"', job)
        self.assertIn('commits/$TAG', etape)
        self.assertNotIn("event=push", etape)

    def test_le_script_accepte_l_option(self):
        texte = SCRIPT.read_text(encoding="utf-8")
        self.assertIn("--mapping-publie) mapping_publie=", texte)
        subprocess.run(["bash", "-n", str(SCRIPT)], check=True)


if __name__ == "__main__":
    unittest.main()
