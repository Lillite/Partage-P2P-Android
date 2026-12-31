#!/usr/bin/env python3
"""Relance des robots : un plantage natif n'est jamais relancé, même avec une coupure réseau.

Lit les motifs `panne`, `vrai` et `natif` de relance.yml et rejoue la décision de son script
(vrai d'abord, puis panne) avec bash et grep -E, comme sur la machine de GitHub.
"""
import pathlib
import re
import subprocess
import unittest

RELANCE = pathlib.Path(__file__).resolve().parent.parent / "workflows" / "relance.yml"
TEXTE = RELANCE.read_text(encoding="utf-8")
ESC = "\x1b"


def affectations():
    """Les lignes `panne=`, `vrai=`, `natif=` et `vrai="$vrai|…"` du script, telles qu'écrites."""
    lignes = [l.strip() for l in TEXTE.splitlines() if re.match(r"^\s*(panne|vrai|natif)=", l)]
    assert any(l.startswith("natif=") for l in lignes), "motif natif absent de relance.yml"
    return "\n".join(lignes)


# Même suite de tests que le script : script recopié ôté, vrai échec d'abord, panne ensuite.
DECISION = affectations() + r'''
set -euo pipefail
journal=$(cat)
sortie=$(grep -v -e $'\e\[36;1m' -e '##\[group\]Run ' <<<"$journal" || true)
if grep -Eq "$vrai" <<<"$sortie"; then echo vrai
elif grep -Eq "$panne" <<<"$sortie"; then echo panne
else echo autre; fi
'''


def decider(journal):
    r = subprocess.run(["bash", "-c", DECISION],
                       input=journal, capture_output=True, text=True, check=True)
    return r.stdout.strip()


COUPURE = "2026-12-31T10:00:00.0000000Z java.net.SocketException: Connection reset by peer\n"
PLANTAGES = [
    "malloc(): unaligned tcache chunk detected",
    "free(): invalid pointer",
    "free(): double free detected in tcache 2",
    "double free or corruption (out)",
    "corrupted size vs. prev_size",
    "corrupted double-linked list",
    "Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0",
    "Fatal signal 6 (SIGABRT), code -1 (SI_QUEUE)",
    "# SIGSEGV (0xb) at pc=0x00007f3e, pid=4242, tid=4243",
    "Process 'Gradle Test Executor 3' finished with non-zero exit value 134",
    "Process 'Gradle Test Executor 3' finished with non-zero exit value 139",
    "##[error]Process completed with exit code 139.",
    "==4242==ERROR: AddressSanitizer: heap-use-after-free on address 0x6030",
    "# A fatal error has been detected by the Java Runtime Environment:",
    "# An error report file with more information is saved as: /tmp/hs_err_pid4242.log",
]


class PlantagesNatifs(unittest.TestCase):
    def test_chaque_plantage_est_un_vrai_echec_meme_avec_une_coupure_reseau(self):
        for ligne in PLANTAGES:
            with self.subTest(ligne=ligne):
                self.assertEqual(decider(COUPURE + ligne + "\n" + COUPURE), "vrai")

    def test_la_coupure_seule_reste_une_panne(self):
        self.assertEqual(decider(COUPURE), "panne")
        self.assertEqual(decider("Received status code 429 from server\n"), "panne")

    def test_une_piece_refusee_n_est_pas_un_plantage(self):
        # « corrupted » seul : message d'un test BitTorrent (pièce au mauvais contenu).
        self.assertEqual(decider("piece 3 corrupted, banning peer\n" + COUPURE), "panne")

    def test_les_codes_proches_ne_comptent_pas(self):
        self.assertEqual(decider("##[error]Process completed with exit code 1349.\n" + COUPURE), "panne")
        self.assertEqual(decider("##[error]Process completed with exit code 1.\n"), "autre")

    def test_le_script_recopie_dans_le_journal_n_est_pas_lu(self):
        # GitHub recopie chaque script en cyan : un commentaire qui cite SIGSEGV n'est pas un plantage.
        script = f"{ESC}[36;1m# adresses traduites, au lieu d'un simple « SIGSEGV »{ESC}[0m\n"
        self.assertEqual(decider(script + COUPURE), "panne")
        self.assertEqual(decider(f"{ESC}[36;1mcurl --retry 3 https://x # Connection reset by peer{ESC}[0m\n"), "autre")
        # Étape de build.yml qui cherche les rapports, et sa réponse quand il n'y en a pas.
        etape = ("2026-12-22T13:07:43Z ##[group]Run find . -name 'hs_err_pid*.log' -not -path './.gradle/*'\n"
                 "2026-12-22T13:07:43Z Aucun rapport de plantage natif (hs_err_pid*.log).\n")
        self.assertEqual(decider(etape + COUPURE), "panne")

    def test_le_plantage_cache_du_22_decembre(self):
        # Journal réel (job 157616925631, Couverture des tests) : relancé puis vert avant ce correctif.
        journal = ("2026-12-22T12:19:10Z #  SIGSEGV (0xb) at pc=0x00007fa8eb201da9, pid=7159, tid=11639\n"
                   "2026-12-22T12:19:10Z # C  [libtorrent4j.so+0x401da9]\n"
                   "2026-12-22T12:19:34Z > Process 'Gradle Test Executor 4' finished with non-zero exit value 134\n")
        self.assertEqual(decider(journal + COUPURE), "vrai")

    def test_les_vrais_echecs_sont_lus_avant_les_pannes(self):
        i_vrai = TEXTE.index('grep -Eq "$vrai" <<<"$sortie"')
        i_panne = TEXTE.index('grep -Eq "$panne" <<<"$sortie"')
        self.assertLess(i_vrai, i_panne)
        self.assertIn('vrai="$vrai|$natif"', TEXTE)


if __name__ == "__main__":
    unittest.main()
