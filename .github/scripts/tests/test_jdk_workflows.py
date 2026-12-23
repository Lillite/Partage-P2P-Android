"""Un seul JDK pour toute la CI (ticket #239).

La veille SDK compare la plus petite `java-version` des workflows à la dernière LTS : un seul
workflow resté en arrière rouvre le ticket, et ce workflow compile avec un autre JDK que les
autres (APK, captures et tests qui ne se ressemblent plus). Ce test exige la même version partout.
"""

import pathlib
import re
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
MOTIF = re.compile(r"java-version:[ \t]*['\"]?(\d+)")


def versions(dossier: pathlib.Path) -> dict[str, set[str]]:
    """java-version de chaque workflow qui en déclare une."""
    trouvees: dict[str, set[str]] = {}
    for f in sorted(dossier.glob("*.yml")):
        v = set(MOTIF.findall(f.read_text(encoding="utf-8")))
        if v:
            trouvees[f.name] = v
    return trouvees


class UnSeulJdk(unittest.TestCase):
    def test_tous_les_workflows_ont_le_meme_jdk(self):
        trouvees = versions(RACINE / ".github" / "workflows")
        self.assertTrue(trouvees, "aucun workflow ne déclare java-version")
        toutes = set().union(*trouvees.values())
        detail = ", ".join(f"{n} : {'/'.join(sorted(v))}" for n, v in trouvees.items() if len(toutes) > 1)
        self.assertEqual(len(toutes), 1, f"plusieurs JDK dans la CI ({detail}) : tout aligner sur le même")

    def test_detecte_un_workflow_en_arriere(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            p = pathlib.Path(d)
            (p / "a.yml").write_text("      java-version: '25'\n", encoding="utf-8")
            (p / "b.yml").write_text("      java-version: 21\n", encoding="utf-8")
            (p / "c.yml").write_text("name: rien\n", encoding="utf-8")
            self.assertEqual(versions(p), {"a.yml": {"25"}, "b.yml": {"21"}})


if __name__ == "__main__":
    unittest.main()
