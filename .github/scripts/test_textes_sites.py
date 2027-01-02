"""Tests de textes_sites.py (RS-206, RS-207), sans réseau."""
import json
import os
import unittest

import textes_sites as t

ICI = os.path.dirname(os.path.abspath(__file__))
TABLE = os.path.join(ICI, "..", "..", t.TABLE)


class TextesSites(unittest.TestCase):
    def setUp(self):
        with open(TABLE, encoding="utf-8") as f:
            self.textes = t.Textes(json.load(f))

    def test_memes_regles_que_l_appli(self):
        self.assertTrue(self.textes.libelle("Sort requested from site"))
        self.assertTrue(self.textes.libelle("Sort requested from Exemple"))
        self.assertFalse(self.textes.libelle("A setting never seen"))
        self.assertTrue(self.textes.choix("created"))
        self.assertTrue(self.textes.choix("FRENCH"))
        self.assertFalse(self.textes.choix("a choice never seen"))
        self.assertTrue(self.textes.description("Exemple is a CHINESE Private Torrent Tracker for MOVIES / TV / GENERAL"))
        self.assertFalse(self.textes.description("Exemple is a Public site for ANIME and a thing never seen"))

    def test_seuls_les_textes_des_sites_publics_sont_listes(self):
        defs = [
            {"type": "public", "description": "Un site public dit à sa façon", "settings": [{"name": "x", "label": "A setting never seen"}]},
            {"type": "private", "description": "Texte propre à un site privé", "settings": [{"type": "info", "default": "Règle propre au site privé"}]},
            {"type": "public", "settings": [{"name": "sort", "label": "Sort requested from site", "type": "select", "options": {"created": "created", "x": "a choice never seen"}}]},
        ]
        parts, manquants = t.compter(defs, self.textes)
        self.assertEqual(manquants, ["A setting never seen", "Un site public dit à sa façon", "a choice never seen"])
        self.assertEqual(parts["notes"], [0, 1])
        self.assertEqual(parts["libelles"], [1, 2])
        texte = t.rapport(parts, manquants)
        self.assertNotIn("privé", texte)
        self.assertIn("| Noms des réglages | 1 sur 2 | 50.0 % |", texte)


if __name__ == "__main__":
    unittest.main()
