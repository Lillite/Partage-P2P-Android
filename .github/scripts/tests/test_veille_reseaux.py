"""Tests du robot « Veille des réseaux » (cahier RS-39), sans réseau.

Lancer : python3 -m unittest discover -v -s .github/scripts/tests -p test_veille_reseaux.py
"""
import importlib.util
import pathlib
import unittest
from unittest import mock

ICI = pathlib.Path(__file__).resolve().parent
SCRIPTS = ICI.parent
DEPOT = SCRIPTS.parent.parent

spec = importlib.util.spec_from_file_location("veille_reseaux", SCRIPTS / "veille_reseaux.py")
V = importlib.util.module_from_spec(spec)
spec.loader.exec_module(V)


class VeilleReseaux(unittest.TestCase):
    def test_rs39_auto_test(self):
        V.selftest()

    def test_rs39_le_robot_est_planifie_chaque_lundi_et_entre_dans_le_verdict(self):
        wf = (DEPOT / ".github/workflows/veille-reseaux.yml").read_text(encoding="utf-8")
        self.assertIn("cron: '17 6 * * 1'", wf)
        self.assertIn("issues: write", wf)
        verdict = (DEPOT / ".github/workflows/verdict.yml").read_text(encoding="utf-8")
        self.assertIn("- Veille des réseaux", verdict)

    def test_rs39_une_partie_en_panne_n_arrete_pas_le_rapport(self):
        sortie = []
        with mock.patch.object(V, "dht_survey", side_effect=OSError("pas de réseau")), \
                mock.patch.object(V, "fetch", side_effect=OSError("pas de réseau")), \
                mock.patch.object(V, "stun_check", return_value="répond"), \
                mock.patch.object(V, "wss_check", return_value="injoignable : OSError"), \
                mock.patch("builtins.print", side_effect=lambda t: sortie.append(t)):
            V.main()
        rapport = "\n".join(sortie)
        self.assertIn("DHT : non lu (OSError)", rapport)
        self.assertIn("injoignable : OSError", rapport)
        self.assertIn("index des BEP : non lu", rapport)
        self.assertIn("| `stun.l.google.com:19302` | par défaut | `répond` |", rapport)
        self.assertIn("| `stun.cloudflare.com:3478` | repli | `répond` |", rapport)

    def test_rs39_une_reponse_hostile_ne_bloque_rien(self):
        # chaque paquet mal formé est écarté vite (jamais de boucle, d'exception ni de nœud privé)
        import time
        for bad in (b"d-3:", b"l-3:", b"d1:ri5ee", b"dli1eei1ee", b"l" * 5000, b"d1:rd5:nodesi5eee"):
            t = time.time()
            self.assertIsNone(V.reply_nodes(bad, {b"tt"}))
            self.assertLess(time.time() - t, 1.0)

    def test_rs39_un_bep_nouveau_est_signale(self):
        sortie = []
        page = '<a href="bep_0003.html">3</a><a href="bep_0099.html">99</a>'
        with mock.patch.object(V, "dht_survey", return_value={"requetes": 10, "noeuds": 50, "taille": 2.5e7, "part6": 0.12, "bep32": 7}), \
                mock.patch.object(V, "fetch", side_effect=lambda url, timeout=20: page if "bep" in url else (
                    '{"tag_name": "v8.1.0", "published_at": "2026-11-02T10:00:00Z"}' if "tribler" in url else "wss://nouveau.example/announce\n")), \
                mock.patch.object(V, "stun_check", return_value="répond"), \
                mock.patch.object(V, "wss_check", return_value="répond"), \
                mock.patch("builtins.print", side_effect=lambda t: sortie.append(t)):
            V.main()
        rapport = "\n".join(sortie)
        self.assertIn("nouveaux depuis la dernière revue : BEP 99", rapport)
        self.assertIn("25.0 millions", rapport)
        self.assertIn("12.0 % (7 réponses avec BEP 32)", rapport)
        self.assertIn("`v8.1.0` (`2026-11-02`)", rapport)
        self.assertIn("wss://nouveau.example/announce", rapport)


if __name__ == "__main__":
    unittest.main()
