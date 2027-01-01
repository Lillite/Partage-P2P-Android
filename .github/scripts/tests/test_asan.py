#!/usr/bin/env python3
"""Robot AddressSanitizer (asan.yml) : compilation instrumentée de native/build-native.sh,
préchargement du détecteur dans les tests JVM, lecture des rapports (asan-rapports.sh)."""
import pathlib
import re
import subprocess
import tempfile
import unittest

RACINE = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = (RACINE / "native" / "build-native.sh").read_text(encoding="utf-8")
WORKFLOW = (RACINE / ".github" / "workflows" / "asan.yml").read_text(encoding="utf-8")
RAPPORTS = RACINE / ".github" / "scripts" / "asan-rapports.sh"


class CompilationInstrumentee(unittest.TestCase):
    def test_seulement_address_pour_linux(self):
        for env, cible in ((("SANITIZER", "address"),), "android-arm64"), ((("SANITIZER", "thread"),), "linux-x86_64"):
            with self.subTest(cible=cible, env=env), tempfile.TemporaryDirectory() as d:
                r = subprocess.run(["bash", str(RACINE / "native/build-native.sh"), cible], capture_output=True,
                                   text=True, env={"PATH": "/usr/bin:/bin", "WORK": d, **dict(env)})
                self.assertEqual(r.returncode, 2, r.stderr)
                self.assertEqual(list(pathlib.Path(d).iterdir()), [], "rien ne doit être téléchargé")

    def test_jamais_dans_native_out(self):
        self.assertIn('OUT=$here/out${SANITIZER:+-$SANITIZER}/$target', SCRIPT)
        self.assertIn('bin=$WORK/bin-$SANITIZER/$target', SCRIPT)
        # arrêt après libtorrent4j.so : i2pd, les tunnels et jniLibs (APK) ne sont jamais touchés
        bloc = SCRIPT[SCRIPT.index('if [ -n "$SANITIZER" ]; then\n  cp "$so"'):]
        self.assertLess(bloc.index("exit 0"), bloc.index("i2pd"))
        self.assertLess(SCRIPT.index('exit 0\nfi\n"$OBJCOPY"'), SCRIPT.index("jniLibs"))

    def test_compilation_normale_inchangee(self):
        self.assertIn('b2_args=(--user-config="config/$jam" lto=on)', SCRIPT)
        self.assertIn('bin=$WORK/bin/$target\n', SCRIPT)

    def test_bibliotheques_cxx_partagees_et_detecteur(self):
        ligne = re.search(r"^  sed -e '/-static-libstdc\+\+/d' -e '/-static-libgcc/d' .*$", SCRIPT, re.M).group(0)
        with tempfile.TemporaryDirectory() as d:
            subprocess.run(["bash", "-euc", ligne.strip()], check=True, cwd=d, env={
                "PATH": "/usr/bin:/bin", "repo": str(RACINE), "jam": "linux-x86_64-config.jam",
                "WORK": d, "SANITIZER": "address"})
            jam = pathlib.Path(d, "address-linux-x86_64-config.jam").read_text(encoding="utf-8")
        self.assertNotIn("-static-libstdc++", jam)
        self.assertNotIn("-static-libgcc", jam)
        self.assertIn('"-z noexecstack"', jam)
        self.assertIn('"$SANITIZER-sanitizer=on"', SCRIPT)
        self.assertIn("debug-symbols=on", SCRIPT)
        self.assertIn("__asan_", SCRIPT)


class Prechargement(unittest.TestCase):
    def test_libasan_puis_libstdcxx_puis_libjsig(self):
        gradle = (RACINE / "net-bittorrent" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('listOfNotNull(asanPreload, jsig.absolutePath).joinToString(":")', gradle)
        m = re.search(r'PARTAGE_ASAN_PRELOAD="\$\(readlink -f "\$\(gcc -print-file-name=libasan\.so\)"\):'
                      r'\$\(readlink -f "\$\(g\+\+ -print-file-name=libstdc\+\+\.so\.6\)"\)"', WORKFLOW)
        self.assertIsNotNone(m)

    def test_options_du_detecteur(self):
        opts = re.search(r"ASAN_OPTIONS: (\S+)", WORKFLOW).group(1)
        for o in ("handle_segv=0", "handle_sigbus=0", "allow_user_segv_handler=1", "detect_leaks=0", "log_path="):
            self.assertIn(o, opts)
        self.assertNotIn("halt_on_error=0", opts)  # la première faute arrête le test


class Rapports(unittest.TestCase):
    def lancer(self, dossier):
        return subprocess.run(["bash", str(RAPPORTS), dossier], capture_output=True, text=True)

    def test_aucun_rapport(self):
        with tempfile.TemporaryDirectory() as d:
            r = self.lancer(d)
        self.assertEqual(r.returncode, 0)
        self.assertIn("Aucune faute mémoire", r.stdout)
        self.assertEqual(self.lancer("/inexistant-asan").returncode, 0)

    def test_un_rapport_fait_echouer_et_s_affiche_en_entier(self):
        with tempfile.TemporaryDirectory() as d:
            pathlib.Path(d, "asan.4242").write_text(
                "=================================================================\n"
                "==4242==ERROR: AddressSanitizer: heap-use-after-free on address 0x6030 at pc 0x7f\n"
                "    #0 0x7f in libtorrent::aux::session_impl::foo() session_impl.cpp:123\n")
            pathlib.Path(d, "autre.txt").write_text("rien")
            r = self.lancer(d)
        self.assertEqual(r.returncode, 1)
        self.assertIn("::error title=AddressSanitizer::==4242==ERROR: AddressSanitizer: heap-use-after-free", r.stdout)
        self.assertIn("session_impl.cpp:123", r.stdout)
        self.assertIn("1 rapport(s)", r.stdout)


class Branchements(unittest.TestCase):
    def test_ecoute_par_le_verdict_et_la_relance(self):
        for f in ("verdict.yml", "relance.yml"):
            texte = (RACINE / ".github" / "workflows" / f).read_text(encoding="utf-8")
            self.assertRegex(texte, r"\n      - AddressSanitizer\n", f)

    def test_nuit_main_et_pr_natives(self):
        self.assertIn("schedule:", WORKFLOW)
        self.assertIn("workflow_dispatch:", WORKFLOW)
        for p in ("native/patches/libtorrent/**", "third-party/libtorrent4j/**", "native/build-native.sh"):
            self.assertIn(f"'{p}'", WORKFLOW)
        self.assertIn("TESTS: ${{ inputs.tests }}", WORKFLOW)  # jamais ${{ }} dans le script


if __name__ == "__main__":
    unittest.main()
