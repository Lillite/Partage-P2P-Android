#!/usr/bin/env python3
"""Tests de journal-job.sh : lecture d'un journal de job, quelle que soit la version de gh."""
import os
import pathlib
import re
import subprocess
import tempfile
import textwrap
import unittest

ICI = pathlib.Path(__file__).resolve().parent
SCRIPT = ICI / "journal-job.sh"
RELANCE = ICI.parent / "workflows" / "relance.yml"
JOURNAL = "2026-12-31T13:00:48Z \x1b[36;1mvert\x1b[0m\n> Task :app:test FAILED\n"


def bloc(texte):
    m = re.search(r"# DEBUT journal_job\n(.*?)# FIN journal_job\n", texte, re.S)
    return textwrap.dedent(m.group(1))


class JournalJob(unittest.TestCase):
    def lancer(self, faux_gh):
        with tempfile.TemporaryDirectory() as d:
            gh = pathlib.Path(d) / "gh"
            gh.write_text("#!/usr/bin/env bash\n" + faux_gh)
            gh.chmod(0o755)
            env = dict(os.environ, PATH=f"{d}:{os.environ['PATH']}", JOURNAL=JOURNAL)
            return subprocess.run(["bash", str(SCRIPT), "o/d", "42"], capture_output=True, text=True, env=env)

    def test_gh_recent_qui_refuse_les_sequences_sans_l_option(self):
        p = self.lancer(textwrap.dedent('''\
            if [ "$2" = --allow-escape-sequences ] && [ "$3" = repos/o/d/actions/jobs/42/logs ]; then
              printf '%s' "$JOURNAL"; exit 0; fi
            echo "the response contains terminal escape sequences; pass --allow-escape-sequences" >&2; exit 1
            '''))
        self.assertEqual((p.returncode, p.stdout), (0, JOURNAL))

    def test_ancien_gh_sans_l_option(self):
        p = self.lancer(textwrap.dedent('''\
            if [ "$2" = --allow-escape-sequences ]; then echo "unknown flag: --allow-escape-sequences" >&2; exit 1; fi
            [ "$2" = repos/o/d/actions/jobs/42/logs ] && printf '%s' "$JOURNAL"
            '''))
        self.assertEqual((p.returncode, p.stdout), (0, JOURNAL))

    def test_vraie_erreur_rendue_sans_journal(self):
        p = self.lancer('echo "gh: Not Found (HTTP 404)" >&2; exit 1\n')
        self.assertEqual((p.returncode, p.stdout), (1, ""))
        self.assertIn("HTTP 404", p.stderr)

    def test_journal_coupe_en_cours_rend_une_erreur(self):
        p = self.lancer('printf "debut du journal\\n"; echo "connection reset" >&2; exit 1\n')
        self.assertEqual(p.returncode, 1)

    def test_option_acceptee_mais_reponse_vide(self):
        p = self.lancer('exit 0\n')
        self.assertEqual((p.returncode, p.stdout), (0, ""))

    def test_relance_traite_un_journal_coupe_comme_illisible(self):
        y = RELANCE.read_text(encoding="utf-8")
        self.assertIn('if journal=$(journal_job "$REPO" "$job" 2>/tmp/erreur-journal); then', y)
        self.assertNotRegex(y, r"journal_job [^\n]*\|\| true")

    def test_relance_porte_la_meme_fonction(self):
        self.assertEqual(bloc(RELANCE.read_text(encoding="utf-8")), bloc(SCRIPT.read_text(encoding="utf-8")))

    def test_aucune_lecture_de_journal_par_gh_sans_la_fonction(self):
        racine = ICI.parents[1]
        fichiers = list((racine / ".github").rglob("*.yml")) + list((racine / ".github" / "scripts").glob("*.sh")) \
            + list((racine / "scripts").glob("*.sh"))
        for f in fichiers:
            for n, ligne in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                if re.search(r"gh api\s+(?!--allow-escape-sequences)\S*/logs", ligne) and "journal_job" not in "".join(
                        f.read_text(encoding="utf-8").splitlines()[max(0, n - 12):n]):
                    self.fail(f"{f.relative_to(racine)}:{n} lit un journal avec gh sans journal_job")


if __name__ == "__main__":
    unittest.main()
