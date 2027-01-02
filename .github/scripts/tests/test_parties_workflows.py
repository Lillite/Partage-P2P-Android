"""Les parts déclarées dans les robots et celles que vérifie verifier-parties.py concordent.

Une part oubliée dans une matrice ferait perdre des tests : ce test lit build.yml et qualite.yml
et vérifie, pour chaque matrice de parts, que chaque module a ses parts 1..n, que --attendus dit
la même chose, et que le job des autres modules exclut exactement les modules mis en parties.
"""
import pathlib
import re
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
LIGNE = re.compile(r"- \{ module: ([\w-]+), partie: (\d+), total: (\d+) \}")
ATTENDUS = re.compile(r"--attendus ((?::[\w-]+=\d+,?)+)")
EXCLUS = re.compile(r"-x :([\w-]+):testDebugUnitTest")


def matrices(texte):
    parts = {}
    for module, i, n in LIGNE.findall(texte):
        parts.setdefault(":" + module, (int(n), set()))[1].add(int(i))
    return parts


class PartiesDesRobots(unittest.TestCase):
    def verifier(self, nom, lignes_exclusion):
        texte = (RACINE / ".github/workflows" / nom).read_text(encoding="utf-8")
        parts = matrices(texte)
        self.assertTrue(parts, nom)
        for module, (n, vus) in parts.items():
            self.assertEqual(vus, set(range(1, n + 1)), f"{nom} {module}")
        for a in ATTENDUS.findall(texte):
            self.assertEqual({m: int(x) for m, x in (y.split("=") for y in a.split(","))},
                             {m: n for m, (n, _) in parts.items()}, nom)
        for ligne in lignes_exclusion(texte):
            self.assertEqual({":" + m for m in EXCLUS.findall(ligne)} & set(parts), set(parts), f"{nom} : {ligne}")

    def test_compilation_et_tests(self):
        self.verifier("build.yml", lambda t: [x for x in t.splitlines() if "./gradlew test " in x])

    def test_couverture(self):
        self.verifier("qualite.yml", lambda t: [x for x in t.splitlines() if "-Pcouverture koverXmlReport" in x])


if __name__ == "__main__":
    unittest.main()
