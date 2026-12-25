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
        d = doc([BC, GUAVA, JOSE]) + "| jose4j | org.bitbucket.b_c:jose4j | [l](l) | 0.1 | Apache-2.0 |\n"
        self.assertEqual(vvf.ecarts(SCRIPT, d), [])

    def test_desaccord_entre_les_deux_endroits_du_build(self):
        script = SCRIPT.replace('"org.bitbucket.b_c:jose4j" to "0.9.7"', '"org.bitbucket.b_c:jose4j" to "0.9.6"') \
            .replace('classpath("com.google.guava:guava:33.8.0-jre")',
                     'classpath("com.google.guava:guava:33.8.0-jre")\n            classpath("org.bitbucket.b_c:jose4j:0.9.7")')
        e = vvf.ecarts(script, doc([BC, GUAVA, JOSE]))
        self.assertEqual(len(e), 1)
        self.assertIn("org.bitbucket.b_c:jose4j : 0.9.7 dans les contraintes du classpath, 0.9.6 dans versionsMinimales", e[0])

    def test_suffixe_jre_accepte(self):
        self.assertEqual(vvf.desaccords_du_build(SCRIPT), [])

    def test_parenthese_fermante_indentee(self):
        script = SCRIPT.replace('    "org.bitbucket.b_c:jose4j" to "0.9.7",\n)', '    "org.bitbucket.b_c:jose4j" to "0.9.7",\n    "x.y:z" to "1.0",\n    )')
        e = vvf.ecarts(script, doc([BC, GUAVA, JOSE]))
        self.assertEqual(e, ["x.y:z est forcé à 1.0 par build.gradle.kts mais absent du tableau de docs/PROJETS.md"])

    def test_contrainte_sur_plusieurs_lignes(self):
        script = SCRIPT.replace('classpath("org.bouncycastle:bcprov-jdk18on:1.87")',
                                'classpath("org.bouncycastle:bcprov-jdk18on:1.87") {\n                because("x")\n            }')
        script = script.replace('classpath("com.google.guava:guava:33.8.0-jre")',
                                'classpath("com.google.guava:guava:33.8.0-jre")\n            classpath("a.b:seul:2")')
        e = vvf.ecarts(script, doc([BC, GUAVA, JOSE]))
        self.assertEqual(e, ["a.b:seul est forcé à 2 par build.gradle.kts mais absent du tableau de docs/PROJETS.md"])

    def test_entrees_commentees_ignorees(self):
        script = SCRIPT.replace("    // commentaire", '    // "old.x:y" to "1.0",')
        script = script.replace("classpath(libs.autre)", '// classpath("old.a:b:1")\n        classpath(libs.autre)')
        self.assertEqual(vvf.ecarts(script, doc([BC, GUAVA, JOSE])), [])

    def test_source_absente_refusee(self):
        e = vvf.ecarts(SCRIPT.replace("val versionsMinimales", "val autre"), doc([BC, GUAVA, JOSE]))
        self.assertIn("table versionsMinimales introuvable", e[0])
        e = vvf.ecarts(SCRIPT.replace("constraints {", "contraintes {"), doc([BC, GUAVA, JOSE]))
        self.assertIn("bloc constraints introuvable", e[0])

    def test_vrai_depot(self):
        racine = os.path.dirname(os.path.dirname(ICI))
        self.assertEqual(vvf.main([racine]), 0)


if __name__ == "__main__":
    unittest.main()
