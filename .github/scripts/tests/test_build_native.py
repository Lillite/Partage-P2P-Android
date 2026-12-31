"""Tests de native/build-native.sh : chaque cible repart de dossiers CMake neufs pour usrsctp et
libjuice (dépendances de libdatachannel), même quand plusieurs cibles se suivent dans un arbre.

python3 -m unittest discover -s .github/scripts/tests
"""
import pathlib
import re
import subprocess
import tempfile
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = (RACINE / "native" / "build-native.sh").read_text(encoding="utf-8")


def nettoyage() -> str:
    """Les lignes du script qui vident les dossiers CMake (commande rm avec sa suite)."""
    m = re.search(r'^rm -rf "\$\{LIBTORRENT_ROOT:\?\}"/deps/libdatachannel/.*?(?<!\\)\n', SCRIPT, re.M | re.S)
    assert m, "nettoyage des dossiers CMake de libdatachannel absent de build-native.sh"
    return m.group(0)


class DossiersCMakeDeLibdatachannel(unittest.TestCase):
    def test_vides_avant_chaque_compilation_b2(self):
        debut = SCRIPT.index(nettoyage())
        b2 = SCRIPT.index('"$BOOST_ROOT/b2"')
        self.assertLess(debut, b2)
        # aucune sortie ou condition entre les deux : fait pour chaque cible
        entre = SCRIPT[debut:b2]
        self.assertNotRegex(entre, r"\b(if|exit|return)\b")

    def test_usrsctp_et_libjuice_vides_le_reste_garde(self):
        with tempfile.TemporaryDirectory() as d:
            deps = pathlib.Path(d, "deps/libdatachannel/deps")
            # dossiers nommés comme dans le Jamfile de libdatachannel (build-$(VARIANT), build-openssl-$(VARIANT))
            vides = [deps / "usrsctp/build-release", deps / "libjuice/build-openssl-release",
                     deps / "libjuice/build-gnutls-release", deps / "usrsctp/build-debug"]
            gardes = [deps / "usrsctp/usrsctplib", deps / "libjuice/src", deps / "libsrtp/build"]
            for p in vides + gardes:
                p.mkdir(parents=True)
                (p / "CMakeCache.txt").write_text("CMAKE_C_COMPILER=aarch64-linux-android28-clang\n")
            # copies déjà faites par b2 pour cette cible (et une autre cible, à garder)
            bin_cible = pathlib.Path(d, "bin/android-arm")
            bin_autre = pathlib.Path(d, "bin/android-arm64")
            for b in (bin_cible, bin_autre):
                b.mkdir(parents=True)
                for n in ("libusrsctp.a", "libjuice-openssl.a", "libjuice-gnutls.a", "libtorrent4j.so"):
                    (b / n).write_text("x")
            subprocess.run(["bash", "-euc", nettoyage()], check=True,
                           env={"LIBTORRENT_ROOT": d, "WORK": d, "target": "android-arm", "PATH": "/usr/bin:/bin"})
            self.assertEqual(["libtorrent4j.so"], sorted(f.name for f in bin_cible.iterdir()))
            self.assertEqual(4, len(list(bin_autre.iterdir())))
            for p in vides:
                self.assertFalse(p.exists(), p)
            for p in gardes:
                self.assertTrue((p / "CMakeCache.txt").is_file(), p)


if __name__ == "__main__":
    unittest.main()
