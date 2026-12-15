#!/usr/bin/env python3
"""Tests de scripts/verifier-local.py (miroir JVM pour vérifier sans le SDK Android)."""
import importlib.util
import os
import unittest

ICI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("verifier_local", os.path.join(ICI, "..", "..", "scripts", "verifier-local.py"))
vl = importlib.util.module_from_spec(spec)
spec.loader.exec_module(vl)


class TestVerifierLocal(unittest.TestCase):
    def test_chaque_dependance_des_modules_est_traduite(self):
        # Toute dépendance d'un module du miroir doit être reconnue (sinon le script s'arrête) :
        # une nouvelle forme ajoutée à un build.gradle.kts est vue ici, en CI, avant qu'un fil en pâtisse.
        cat = vl.catalogue()
        for m in vl.MODULES:
            for conf, notation in vl.dependances(cat, m):
                self.assertIn(conf, vl.CONFIGS)
                self.assertRegex(notation, r'^(project\("[:\w-]+"\)|platform\("[\w.-]+:[\w.-]+:[\w.-]+"\)|"[\w.-]+:[\w.-]+(:[\w.-]+)?")$', m)

    def test_version_du_catalogue_et_equivalent_jvm(self):
        cat = vl.catalogue()
        self.assertEqual(vl.coordonnees(cat, "okhttp"), "com.squareup.okhttp3:okhttp:" + cat["versions"]["okhttp"])
        self.assertEqual(vl.coordonnees(cat, "coroutines-android"), vl.coordonnees(cat, "coroutines-core"))

    def test_modules_android_du_miroir_compiles_en_kotlin_jvm(self):
        self.assertEqual(vl.plugins("third-party/jed2k"), ["java-library"])
        self.assertIn("org.jetbrains.kotlin.jvm", vl.plugins("net-bittorrent"))
        self.assertIn("org.jetbrains.kotlin.plugin.serialization", vl.plugins("net-bittorrent"))

    def test_script_du_moteur_bittorrent_charge_le_natif_et_libjsig(self):
        texte = vl.script_module(vl.catalogue(), "net-bittorrent")
        self.assertIn("libtorrent4j.jni.path", texte)
        self.assertIn("libjsig.so", texte)
        self.assertIn('project(":core")', texte)


if __name__ == "__main__":
    unittest.main()
