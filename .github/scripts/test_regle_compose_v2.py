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
import unittest

RACINE = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
V1 = re.compile(r"^import androidx\.compose\.ui\.test\.(junit4\.(createAndroidComposeRule|createComposeRule|createEmptyComposeRule|AndroidComposeTestRule)"
                r"|(runComposeUiTest|runAndroidComposeUiTest|runEmptyComposeUiTest|AndroidComposeUiTestEnvironment))\s*$", re.M)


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
        import tempfile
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
            self.assertEqual(2, len(fautifs([f, g, k])))


if __name__ == "__main__":
    unittest.main()
