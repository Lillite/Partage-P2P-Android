"""Référence à machine égale pour le passage du lundi des performances (ticket #368).

L'étape « Référence du lundi précédent » est extraite de performances.yml et exécutée pour de vrai
dans bash, avec un faux `gh` qui rend la réponse de l'API : elle doit donner le commit du dernier
passage du lundi réussi autre que celui-ci, ne rien donner sinon, et ne jamais échouer.
"""
import json
import os
import pathlib
import re
import stat
import subprocess
import tempfile
import textwrap
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
WORKFLOW = RACINE / ".github/workflows/performances.yml"


def texte() -> str:
    return WORKFLOW.read_text(encoding="utf-8")


def etape_lundi() -> str:
    t = texte()
    debut = t.index("      - name: Référence du lundi précédent (PF-H9)")
    fin = t.index("      - name: Garde du démarrage de l'émulateur (#352)", debut)
    return t[debut:fin]


def script_lundi() -> str:
    m = re.search(r"\n        run: \|\n(.*)", etape_lundi(), re.S)
    return textwrap.dedent(m.group(1))


class EtapeLundi(unittest.TestCase):
    def lancer(self, runs, run_id=900):
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            reponse = d / "reponse.json"
            reponse.write_text(json.dumps({"workflow_runs": runs}))
            gh = d / "gh"
            # Faux gh : applique le filtre --jq demandé à la réponse, avec le vrai jq.
            gh.write_text(textwrap.dedent(f"""\
                #!/usr/bin/env bash
                filtre=""
                while [ $# -gt 0 ]; do case "$1" in --jq) filtre=$2; shift 2 ;; *) echo "$1" >> {d}/appels; shift ;; esac; done
                jq -r "$filtre" {reponse}
            """))
            gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
            sortie = d / "sortie"
            sortie.touch()
            env = dict(os.environ, PATH=f"{d}:{os.environ['PATH']}", GH_TOKEN="x", RUN=str(run_id),
                       GITHUB_REPOSITORY="o/r", GITHUB_OUTPUT=str(sortie))
            r = subprocess.run(["bash", "-e", "-c", script_lundi()], env=env, capture_output=True, text=True, timeout=30)
            appels = (d / "appels").read_text()
            return r, sortie.read_text(), appels

    def test_le_commit_du_lundi_precedent(self):
        a, b = "a" * 40, "b" * 40
        r, sortie, appels = self.lancer([{"id": 900, "head_sha": a}, {"id": 800, "head_sha": b}])
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(sortie.strip(), f"sha={b}")
        self.assertIn("event=schedule&status=success", appels)

    def test_aucun_passage_precedent(self):
        r, sortie, _ = self.lancer([{"id": 900, "head_sha": "a" * 40}])
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(sortie, "")
        self.assertIn("comparaison avec les exécutions passées", r.stdout)

    def test_reponse_illisible_refusee(self):
        r, sortie, _ = self.lancer([{"id": 800, "head_sha": "zz; rm -rf /"}])
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(sortie, "")


class Branchement(unittest.TestCase):
    def test_etape_du_lundi_seulement_et_jamais_bloquante(self):
        e = etape_lundi()
        self.assertIn("if: github.event_name == 'schedule'", e)
        self.assertIn("continue-on-error: true", e)

    def test_reference_complete_pour_le_lundi(self):
        t = texte()
        ref = re.search(r"PARTAGE_REFERENCE: (.*)", t).group(1)
        self.assertIn("(github.event_name == 'schedule' && steps.lundi.outputs.sha)", ref)
        # les références d'avant restent
        self.assertIn("'parent'", ref)
        self.assertIn("github.event.before", ref)
        partielle = re.search(r"PARTAGE_REFERENCE_PARTIELLE: (.*)", t).group(1)
        for evenement in ("pull_request", "merge_group"):
            self.assertIn(f"github.event_name == '{evenement}'", partielle)
        # le lundi mesure TOUTE la référence : une baisse fondue dans la médiane de main reste vue
        self.assertNotIn("schedule", partielle)

    def test_permission_de_lire_les_executions(self):
        t = texte()
        job = t[t.index("\n  mesures:"):t.index("\n    steps:", t.index("\n  mesures:"))]
        self.assertIn("actions: read", job)


if __name__ == "__main__":
    unittest.main()
