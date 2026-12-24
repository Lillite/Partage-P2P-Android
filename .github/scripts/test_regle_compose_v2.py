#!/usr/bin/env python3
"""Les tests Compose sur Android utilisent la règle v2 (tickets #144, #274, #309).

La règle v1 (`androidx.compose.ui.test.junit4.createAndroidComposeRule`, dépréciée) fait tourner
les coroutines des écrans sur un UnconfinedTestDispatcher : après un withContext(Dispatchers.IO),
la coroutine continue dans le fil qui l'a reprise, hors du fil principal, et une mise en page
Compose peut alors tourner sur deux fils (« Detected multithreaded access to SnapshotStateObserver »,
« performMeasureAndLayout called during measure layout », table des emplacements corrompue). La
règle v2 met ces coroutines en file sur un StandardTestDispatcher, comme le fait l'appli.
"""
import os
import re
import tempfile
import unittest

RACINE = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
# un import v1, éventuellement renommé (« as »), ou tout le paquet junit4 (« junit4.* ») ; un nom complet
# écrit dans le code compte aussi
NOMS_V1 = (r"androidx\.compose\.ui\.test\.(junit4\.(createAndroidComposeRule|createComposeRule|createEmptyComposeRule|AndroidComposeTestRule)"
           r"|(runComposeUiTest|runAndroidComposeUiTest|runEmptyComposeUiTest|AndroidComposeUiTestEnvironment))\b(?!\.)")
V1 = re.compile(r"^import " + NOMS_V1 + r"(\s+as\s+\w+)?\s*$|^import androidx\.compose\.ui\.test\.junit4\.\*\s*$|^(?!import ).*\b" + NOMS_V1, re.M)


def fichiers_android_test():
    for base, dossiers, noms in os.walk(RACINE):
        dossiers[:] = [d for d in dossiers if d not in (".git", "build", ".gradle", "node_modules")]
        if os.sep + "androidTest" + os.sep not in base + os.sep:
            continue
        for n in noms:
            if n.endswith(".kt"):
                yield os.path.join(base, n)


def fautifs(fichiers):
    out = []
    for f in fichiers:
        with open(f, encoding="utf-8") as h:
            if V1.search(h.read()):
                out.append(os.path.relpath(f, RACINE))
    return sorted(out)


class RegleComposeV2(unittest.TestCase):
    def test_aucun_test_android_n_utilise_la_regle_v1(self):
        self.assertEqual([], fautifs(fichiers_android_test()),
                         "remplacer l'import par androidx.compose.ui.test.junit4.v2.… (voir l'en-tête de ce test)")

    def test_le_controle_voit_un_import_v1(self):
        with tempfile.TemporaryDirectory() as d:
            f = os.path.join(d, "X.kt")
            with open(f, "w", encoding="utf-8") as h:
                h.write("import androidx.compose.ui.test.junit4.createAndroidComposeRule\n")
            g = os.path.join(d, "Y.kt")
            with open(g, "w", encoding="utf-8") as h:
                h.write("import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule\nimport androidx.compose.ui.test.v2.runComposeUiTest\n")
            k = os.path.join(d, "Z.kt")
            with open(k, "w", encoding="utf-8") as h:
                h.write("import androidx.compose.ui.test.runComposeUiTest\n")
            autres = []
            for i, texte in enumerate(["import androidx.compose.ui.test.junit4.createAndroidComposeRule as regle\n",
                                       "import androidx.compose.ui.test.junit4.*\n",
                                       "val r = androidx.compose.ui.test.junit4.createAndroidComposeRule<A>()\n"]):
                autres.append(os.path.join(d, f"A{i}.kt"))
                with open(autres[-1], "w", encoding="utf-8") as h:
                    h.write(texte)
            v2 = os.path.join(d, "V2.kt")
            with open(v2, "w", encoding="utf-8") as h:
                h.write("import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule\n"
                        "import androidx.compose.ui.test.junit4.ComposeTestRule\n"
                        "val r = androidx.compose.ui.test.junit4.v2.createAndroidComposeRule<A>()\n")
            self.assertEqual(5, len(fautifs([f, g, k, v2] + autres)))


if __name__ == "__main__":
    unittest.main()
