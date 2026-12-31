#!/usr/bin/env python3
"""Chaque cible de fuzzing (@FuzzTest) du module fuzz est lancée par le robot fuzzing.yml, et seulement elles."""
import os
import re
import unittest

RACINE = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".."))
SOURCES = os.path.join(RACINE, "fuzz", "src", "test", "kotlin")


def cibles_du_code():
    trouvees = set()
    for base, _, noms in os.walk(SOURCES):
        for nom in noms:
            if nom.endswith(".kt"):
                with open(os.path.join(base, nom), encoding="utf-8") as f:
                    for m in re.finditer(r"@FuzzTest\b(?:\([^)]*\))?\s*(?:@\w+(?:\([^)]*\))?\s*)*fun\s+(\w+)", f.read()):
                        trouvees.add(f"{nom[:-3]}.{m.group(1)}")
    return trouvees


def cibles_du_robot():
    with open(os.path.join(RACINE, ".github", "workflows", "fuzzing.yml"), encoding="utf-8") as f:
        return set(re.findall(r"^\s+- (\w+FuzzTest\.\w+)\s*$", f.read(), re.M))


class CiblesFuzzing(unittest.TestCase):
    def test_toutes_les_cibles_sont_lancees(self):
        self.assertGreaterEqual(len(cibles_du_code()), 11)
        self.assertEqual(cibles_du_code(), cibles_du_robot())


if __name__ == "__main__":
    unittest.main()
