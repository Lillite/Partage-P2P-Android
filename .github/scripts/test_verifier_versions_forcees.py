#!/usr/bin/env python3
"""Tests de verifier-versions-forcees.py (versions minimales forcées de docs/PROJETS.md)."""
import importlib.util
import os
import tempfile
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("vvf", os.path.join(ICI, "verifier-versions-forcees.py"))
vvf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vvf)

SCRIPT = '''buildscript {
    dependencies {
        classpath(libs.autre)
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.87")
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87")
            classpath("com.google.guava:guava:33.8.0-jre")
        }
    }
}
val versionsMinimales = mapOf(
    "org.bouncycastle:bcprov-jdk18on" to "1.87",
    "org.bouncycastle:bcpkix-jdk18on" to "1.87",
    "com.google.guava:guava" to "33.8.0",
    // commentaire
    "org.bitbucket.b_c:jose4j" to "0.9.7",
)
'''


def doc(lignes):
    return ("# Projets\n\n### Versions minimales forcées\n\nTexte.\n\n"
            "| Bibliothèque | Coordonnées | Lien | Version minimale | Licence |\n|---|---|---|---|---|\n"
            + "".join(lignes) + "\n## 5. Outils\n| X | a:b | l | 9 | MIT |\n")


BC = "| Bouncy Castle | org.bouncycastle:bcprov-jdk18on, bcpkix-jdk18on | [l](l) | 1.87 | MIT |\n"
GUAVA = "| Guava | com.google.guava:guava | [l](l) | 33.8.0-jre | Apache-2.0 |\n"
JOSE = "| jose4j | org.bitbucket.b_c:jose4j | [l](l) | 0.9.7 | Apache-2.0 |\n"


class VersionsForcees(unittest.TestCase):
    def test_a_jour(self):
        self.assertEqual(vvf.ecarts(SCRIPT, doc([BC, GUAVA, JOSE])), [])

    def test_contrainte_du_classpath_prioritaire(self):
        self.assertEqual(vvf.versions_du_build(SCRIPT)["com.google.guava:guava"], "33.8.0-jre")

    def test_version_en_retard(self):
        e = vvf.ecarts(SCRIPT, doc([BC, GUAVA, JOSE.replace("0.9.7", "0.9.6")]))
        self.assertEqual(e, ["jose4j (org.bitbucket.b_c:jose4j) : 0.9.6 dans docs/PROJETS.md, 0.9.7 forcé par build.gradle.kts"])

    def test_module_abrege_controle(self):
        e = vvf.ecarts(SCRIPT, doc([BC.replace(", bcpkix-jdk18on", ""), GUAVA, JOSE]))
        self.assertEqual(len(e), 1)
        self.assertIn("org.bouncycastle:bcpkix-jdk18on est forcé à 1.87", e[0])

    def test_ligne_en_trop(self):
        e = vvf.ecarts(SCRIPT, doc([BC, GUAVA, JOSE, "| Vieux | a.b:c | [l](l) | 1 | MIT |\n"]))
        self.assertEqual(e, ["Vieux (a.b:c) est dans le tableau mais n'est plus forcé par build.gradle.kts"])

    def test_section_absente(self):
        self.assertIn("introuvable", vvf.ecarts(SCRIPT, "# Rien\n")[0])

    def test_section_suivante_ignoree(self):
        self.assertEqual(vvf.ecarts(SCRIPT, doc([BC, GUAVA, JOSE])), [])

    def test_vrai_depot(self):
        racine = os.path.dirname(os.path.dirname(ICI))
        self.assertEqual(vvf.main([racine]), 0)


if __name__ == "__main__":
    unittest.main()
