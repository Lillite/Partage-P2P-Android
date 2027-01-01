#!/usr/bin/env python3
"""Essais de resume-sarif.py : ce qui arrête le robot avec --bloquant (PN-33)."""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("resume-sarif.py")


def rapport(niveau_regle="warning", **constat):
    resultats = [{"ruleId": "NewApi", "message": {"text": "x"}, **constat}] if constat else []
    regle = {"id": "NewApi", "defaultConfiguration": {"level": niveau_regle}}
    return json.dumps({"runs": [{"tool": {"driver": {"rules": [regle]}}, "results": resultats}]})


class ResumeSarif(unittest.TestCase):
    def code(self, contenu, *options):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "r.sarif"
            if contenu is not None:
                f.write_text(contenu, encoding="utf-8")
            return subprocess.run([sys.executable, str(SCRIPT), "T", str(f), *options], capture_output=True, check=False).returncode

    def test_une_erreur_bloque(self):
        self.assertEqual(1, self.code(rapport(level="error"), "--bloquant"))
        self.assertEqual(1, self.code(rapport("error", kind="fail"), "--bloquant"), "niveau donné par la règle, comme Android Lint")

    def test_un_avertissement_ne_bloque_pas(self):
        self.assertEqual(0, self.code(rapport(level="warning"), "--bloquant"))
        self.assertEqual(0, self.code(rapport(), "--bloquant"))

    def test_un_rapport_absent_ou_illisible_bloque(self):
        for contenu in (None, "{", "{}", "[]"):
            self.assertEqual(1, self.code(contenu, "--bloquant"), contenu)

    def test_sans_l_option_rien_ne_bloque(self):
        for contenu in (None, "{", rapport(level="error")):
            self.assertEqual(0, self.code(contenu), contenu)


if __name__ == "__main__":
    unittest.main()
