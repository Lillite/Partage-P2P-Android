#!/usr/bin/env python3
"""Relance des robots : un plantage natif n'est jamais relancé, même avec une coupure réseau.

Exécute le bloc de relance.yml (motifs `panne`, `vrai`, `natif`, `logcat`, `appli` et fonction
`classer`) avec bash et grep -E, comme sur la machine de GitHub.
"""
import pathlib
import re
import subprocess
import textwrap
import unittest

RELANCE = pathlib.Path(__file__).resolve().parent.parent / "workflows" / "relance.yml"
TEXTE = RELANCE.read_text(encoding="utf-8")
ESC = "\x1b"


def bloc_de_classement():
    """Du motif `panne=` à la fin de la fonction `classer`, tel qu'écrit dans relance.yml."""
    lignes = TEXTE.splitlines()
    debut = next(i for i, l in enumerate(lignes) if re.match(r"^\s*panne='", l))
    fin = next(i for i, l in enumerate(lignes) if l.strip() == "# (fin de classer)")
    return textwrap.dedent("\n".join(lignes[debut:fin]))


# Le bloc du script lui-même, puis la décision prise par classer, comme dans la boucle des jobs.
DECISION = "set -euo pipefail\n" + bloc_de_classement() + '''
journal=$(cat)
decision=$(classer <<<"$journal")
echo "${decision%% *}"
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

    def test_la_boucle_des_jobs_suit_classer(self):
        self.assertIn('elif decision=$(classer <<<"$journal"); [ "${decision%% *}" = vrai ]; then', TEXTE)
        self.assertIn('elif [ "${decision%% *}" = panne ]; then', TEXTE)
        self.assertLess(TEXTE.index('= vrai ]; then'), TEXTE.index('= panne ]; then'))

    def test_emulateur_jamais_pret_avec_le_tampon_crash_du_systeme_reste_une_panne(self):
        # attendre-android.sh affiche « adb logcat -b crash » après l'échec du démarrage.
        journal = ("2026-12-31T10:00:00Z L'émulateur n'est jamais devenu prêt après 600 s.\n"
                   "2026-12-31T10:00:00Z 12-31 09:59:58.123  1234  1234 F libc    : Fatal signal 6 (SIGABRT), "
                   "code -1 (SI_QUEUE) in tid 1234 (surfaceflinger), pid 1234 (surfaceflinger)\n"
                   "2026-12-31T10:00:00Z 12-31 09:59:58.456  1299  1299 F DEBUG   : signal 11 (SIGSEGV), code 1\n")
        self.assertEqual(decider(journal), "panne")

    def test_un_plantage_de_l_appli_dans_logcat_est_un_vrai_echec(self):
        journal = ("2026-12-31T10:00:00Z 12-31 09:59:58.123  4321  4400 F libc    : Fatal signal 11 (SIGSEGV), "
                   "code 1 (SEGV_MAPERR), fault addr 0x0 in tid 4400 (Thread-5), pid 4321 (lillite.partage)\n")
        self.assertEqual(decider(journal + COUPURE), "vrai")
        i2p = ("2026-12-31T10:00:00Z 12-31 09:59:58.123  4321  4400 F libc    : Fatal signal 6 (SIGABRT), "
               "code -1 (SI_QUEUE) in tid 4400 (i2pd), pid 4321 (ite.partage:i2p)\n")
        self.assertEqual(decider(i2p + COUPURE), "vrai")

    def test_les_messages_de_plantage_des_scripts_d_emulateur(self):
        for ligne in ["::error::Android a enregistré un plantage de l'appli pendant le parcours.",
                      "L'appli n'est plus en vie après la mise à jour.", "Plantage enregistré par Android :",
                      "Les tests sur l'émulateur n'avancent plus depuis 8 min."]:
            with self.subTest(ligne=ligne):
                self.assertEqual(decider(COUPURE + ligne + "\n"), "vrai")

    def test_une_panne_ecrite_par_l_appli_dans_logcat_ne_compte_pas(self):
        journal = ("2026-12-31T10:00:00Z 12-31 09:59:58.123  4321  4400 W Ed2k    : "
                   "java.net.SocketException: Connection reset by peer\n")
        self.assertEqual(decider(journal), "autre")

    def test_beaucoup_de_correspondances(self):
        self.assertEqual(decider(COUPURE * 50000 + "SIGSEGV\n" * 50000), "vrai")

    def test_autres_formes_d_arret_natif(self):
        for ligne in ["munmap_chunk(): invalid pointer", "realloc(): invalid pointer", "Fatal glibc error: x",
                      "*** stack smashing detected ***: terminated", "*** buffer overflow detected ***",
                      "1/3 Test #1: unrar ....***Exception: SegFault  0.1 sec", "Child aborted",
                      "Segmentation fault (core dumped)", "Aborted (core dumped)", "Illegal instruction",
                      "==1==ERROR: LeakSanitizer: detected memory leaks", "UndefinedBehaviorSanitizer:DEADLYSIGNAL",
                      "WARNING: ThreadSanitizer: data race", "fatal runtime error: stack overflow",
                      "terminate called after throwing an instance of 'std::bad_alloc'",
                      "##[error]Process completed with exit code 132.", "##[error]Process completed with exit code 136."]:
            with self.subTest(ligne=ligne):
                self.assertEqual(decider(COUPURE + ligne + "\n"), "vrai")

    def test_sigbus_et_sigkill_restent_des_pannes_possibles(self):
        self.assertEqual(decider("##[error]Process completed with exit code 137.\n" + COUPURE), "panne")
        self.assertEqual(decider("##[error]Process completed with exit code 135.\n" + COUPURE), "panne")

    def test_une_ligne_a_octet_invalide_reste_lue(self):
        r = subprocess.run(["bash", "-c", DECISION], input=COUPURE.encode() + b"\xff\xfe SIGSEGV (0xb) at pc=0x1\n",
                           capture_output=True, check=True, env={"LC_ALL": "C.UTF-8", "PATH": "/usr/bin:/bin"})
        self.assertEqual(r.stdout.decode().strip(), "vrai")


if __name__ == "__main__":
    unittest.main()
