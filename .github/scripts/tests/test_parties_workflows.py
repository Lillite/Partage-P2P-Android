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
        self.assertTrue(ATTENDUS.findall(texte), f"{nom} : aucun --attendus")
        self.assertTrue(lignes_exclusion(texte), f"{nom} : aucune ligne des autres modules")
        for a in ATTENDUS.findall(texte):
            self.assertEqual({m: int(x) for m, x in (y.split("=") for y in a.split(","))},
                             {m: n for m, (n, _) in parts.items()}, nom)
        for ligne in lignes_exclusion(texte):
            self.assertEqual({":" + m for m in EXCLUS.findall(ligne)} & set(parts), set(parts), f"{nom} : {ligne}")
        return parts

    def test_compilation_et_tests(self):
        self.verifier("build.yml", lambda t: [x for x in t.splitlines() if "./gradlew test " in x])

    def test_couverture(self):
        self.verifier("qualite.yml", lambda t: [x for x in t.splitlines() if "-Pcouverture koverXmlReport" in x])

    def test_memes_parts_pour_les_tests_et_la_couverture(self):
        b = matrices((RACINE / ".github/workflows/build.yml").read_text(encoding="utf-8"))
        q = matrices((RACINE / ".github/workflows/qualite.yml").read_text(encoding="utf-8"))
        self.assertEqual(b, q)

    def test_le_rapport_fusionne_ne_relance_aucun_test_mesure(self):
        # Modules mesurés par Kover (build.gradle.kts) : chacun a sa tâche de tests exclue du rapport.
        gradle = (RACINE / "build.gradle.kts").read_text(encoding="utf-8")
        couverts = re.search(r'val covered = listOf\(([^)]*)\)', gradle).group(1)
        modules = re.findall(r'"(:[\w:-]+)"', couverts)
        q = (RACINE / ".github/workflows/qualite.yml").read_text(encoding="utf-8")
        ligne = next(x for x in q.splitlines() if "koverXmlReport koverHtmlReport -x" in x)
        exclus = set(re.findall(r"-x (:[\w:-]+):test(?:DebugUnitTest)?\b", ligne))
        self.assertEqual(set(modules), exclus)


if __name__ == "__main__":
    unittest.main()
