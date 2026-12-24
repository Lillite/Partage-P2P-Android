"""PF-G6 : lecture des sorties d'Android par scripts/mesure-batterie.py."""
import importlib.util
import pathlib
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location("mesure_batterie", RACINE / "scripts" / "mesure-batterie.py")
mb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mb)

BATTERIE = """Current Battery Service state:
  AC powered: false
  USB powered: false
  Wireless powered: false
  status: 3
  level: 87
  scale: 100
"""


class MesureBatterie(unittest.TestCase):
    def test_niveau_et_chargeur(self):
        self.assertEqual(87, mb.niveau(BATTERIE))
        self.assertFalse(mb.branche(BATTERIE))
        self.assertTrue(mb.branche(BATTERIE.replace("USB powered: false", "USB powered: true")))
        self.assertIsNone(mb.niveau("rien"))

    def test_lignes_et_resume(self):
        stats = "Statistics since last charge:\n  Wake lock partage:transferts: 12m 3s partial (4 times)\n  Wifi Running: 30m\n  Screen on: 0ms\n"
        utiles = mb.lignes_utiles(stats)
        self.assertEqual(2, len(utiles))
        r = mb.resume(87, 85, 30, utiles)
        self.assertIn("87 % → 85 % (2 points, 4.0 points par heure", r)
        self.assertIn("partage:transferts", r)
        self.assertIn("aucune ligne", mb.resume(None, None, 30, []))

    def test_sur_cable_usb(self):
        r = mb.resume(None, None, 30, ["Wake lock x: 1m"], simule=True)
        self.assertIn("simulé, niveau de batterie non mesuré", r)
        self.assertNotIn("Batterie :", r)


if __name__ == "__main__":
    unittest.main()
