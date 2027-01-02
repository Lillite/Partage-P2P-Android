import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import mesures_repetees as m  # noqa: E402


class MesuresRepetees(unittest.TestCase):
    def test_moins_de_trois_releves_refuse(self):
        with self.assertRaises(ValueError):
            m.juger([1, 2], [1, 2, 3], 0.1)
        self.assertEqual(m.principal(["--seuil", "0.1", "--avant", "1", "2", "--apres", "1", "2", "3"]), 2)

    def test_mediane_et_mad(self):
        r = m.resume([10, 12, 11, 30, 11])
        self.assertEqual(r["mediane"], 11)
        self.assertEqual(r["mad"], 1)
        self.assertEqual((r["min"], r["max"]), (10, 30))

    def test_gain_reel(self):
        self.assertEqual(m.juger([100, 101, 99], [70, 71, 69], 0.2)["verdict"], "reel")

    def test_sous_le_seuil_est_du_bruit(self):
        self.assertEqual(m.juger([100, 101, 99], [95, 96, 94], 0.2)["verdict"], "bruit")

    def test_sous_deux_mad_est_du_bruit(self):
        # écart de 30 % mais les séries se chevauchent : MAD 10 chacune
        self.assertEqual(m.juger([100, 110, 90, 100, 100], [70, 80, 60, 80, 70], 0.2)["verdict"], "reel")
        self.assertEqual(m.juger([100, 112, 88], [85, 97, 73], 0.1)["verdict"], "bruit")

    def test_serie_dispersee_est_instable(self):
        self.assertEqual(m.juger([100, 150, 60], [50, 51, 49], 0.2)["verdict"], "instable")

    def test_perte_reelle(self):
        j = m.juger([100, 101, 99], [140, 141, 139], 0.2)
        self.assertEqual(j["verdict"], "reel")
        self.assertGreater(j["relatif"], 0)

    def test_ordre_abab(self):
        self.assertEqual(m.ordre_abab(3), ["avant", "apres"] * 3)
        with self.assertRaises(ValueError):
            m.ordre_abab(2)


if __name__ == "__main__":
    unittest.main()
