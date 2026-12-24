"""PF-A15 : noms des APK publiés (noms-release.py)."""
import importlib.util
import pathlib
import unittest

ICI = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("noms_release", ICI / "noms-release.py")
nr = importlib.util.module_from_spec(spec)
spec.loader.exec_module(nr)


class NomsRelease(unittest.TestCase):
    def test_la_version_optimisee_prend_les_noms_habituels(self):
        n = nr.noms("00500", ["apk/app-arm64-v8a-debug.apk", "apk/app-universal-debug.apk"],
                    ["o/app-arm64-v8a-release.apk", "o/app-universal-release.apk"])
        self.assertEqual({
            "o/app-arm64-v8a-release.apk": "PartageP2P-00500-arm64-v8a.apk",
            "o/app-universal-release.apk": "PartageP2P-00500-universal.apk",
            "apk/app-arm64-v8a-debug.apk": "PartageP2P-00500-arm64-v8a-debug.apk",
            "apk/app-universal-debug.apk": "PartageP2P-00500-universal-debug.apk",
        }, n)

    def test_sans_version_optimisee_le_debogage_reste_publie(self):
        self.assertEqual({"apk/app-arm64-v8a-debug.apk": "PartageP2P-00500-arm64-v8a.apk"},
                         nr.noms("00500", ["apk/app-arm64-v8a-debug.apk"], []))

    def test_apk_sans_abi(self):
        self.assertEqual("", nr.suffixe("app-release.apk", "release"))
        self.assertEqual("x86_64", nr.suffixe("app-x86_64-debug.apk", "debug"))


if __name__ == "__main__":
    unittest.main()
