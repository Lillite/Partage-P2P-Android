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
        # arrêt après libi2pd4j.so : certificats, jniLibs (APK) et tunnels ne sont jamais touchés
        arret = SCRIPT.index('  instrumentee "$i2so"\n  ls -la "$OUT"\n  exit 0\nfi\n')
        for suite in ("i2pd-assets", "jniLibs/$abi", "build-tunnels.sh"):
            self.assertLess(arret, SCRIPT.index(suite), suite)
        self.assertIn("i2build=$WORK/i2pd-build-$target-$SANITIZER", SCRIPT)
        self.assertIn('cmake_args+=(-DCMAKE_SHARED_LINKER_FLAGS="-fsanitize=$SANITIZER")', SCRIPT)

    def test_compilation_normale_inchangee(self):
        self.assertIn('b2_args=(--user-config="config/$jam" lto=on)', SCRIPT)
        self.assertIn('bin=$WORK/bin/$target\n', SCRIPT)
        self.assertIn("i2build=$WORK/i2pd-build-$target\n", SCRIPT)
        normal = SCRIPT[SCRIPT.index("else\n  \"$OBJCOPY\" --only-keep-debug \"$so\""):]
        self.assertIn('"$STRIP" --strip-unneeded -x "$so" -o "$OUT/libtorrent4j.so"', normal)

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


def lancer_b2(sanitizer):
    """Le bloc du script qui prépare et lance b2, avec un faux b2 qui écrit ses arguments."""
    debut = SCRIPT.index("bin=$WORK/bin/$target\n")
    fin = SCRIPT.index('"cflags=$PREFIX_MAP" "linkflags=$lto_link"\n') + len('"cflags=$PREFIX_MAP" "linkflags=$lto_link"\n')
    with tempfile.TemporaryDirectory() as d:
        faux = pathlib.Path(d, "boost")
        faux.mkdir()
        (faux / "b2").write_text('#!/bin/bash\nprintf "%s\\n" "$@" > "$SORTIE"\n')
        (faux / "b2").chmod(0o755)
        lt = pathlib.Path(d, "lt")
        lt.mkdir()
        subprocess.run(["bash", "-euo", "pipefail", "-c", SCRIPT[debut:fin]], check=True, env={
            "PATH": "/usr/bin:/bin", "repo": str(RACINE), "WORK": d, "target": "linux-x86_64",
            "jam": "linux-x86_64-config.jam", "toolset": "gcc-x86_64", "JOBS": "4", "PREFIX_MAP": "-ffile-prefix-map=X=/p",
            "SANITIZER": sanitizer, "BOOST_ROOT": str(faux), "LIBTORRENT_ROOT": str(lt), "SORTIE": str(pathlib.Path(d, "args"))})
        return pathlib.Path(d, "args").read_text().splitlines(), d


class ArgumentsDeB2(unittest.TestCase):
    def test_compilation_normale(self):
        args, _ = lancer_b2("")
        self.assertEqual(args, ["-j4", "--user-config=config/linux-x86_64-config.jam", "lto=on", "variant=release",
                                "toolset=gcc-x86_64", "target-os=linux", "location=" + _ + "/bin/linux-x86_64",
                                "iostream=on", "cxxflags=-ffunction-sections -fdata-sections -ffile-prefix-map=X=/p",
                                "cflags=-ffile-prefix-map=X=/p", "linkflags=-Wl,--gc-sections -Wl,--exclude-libs,ALL"])

    def test_compilation_instrumentee(self):
        args, d = lancer_b2("address")
        self.assertNotIn("lto=on", args)
        self.assertIn("--user-config=" + d + "/address-linux-x86_64-config.jam", args)
        self.assertIn("address-sanitizer=on", args)
        self.assertIn("debug-symbols=on", args)
        self.assertIn("location=" + d + "/bin-address/linux-x86_64", args)
        drapeaux = "-ffile-prefix-map=X=/p -fno-omit-frame-pointer -D_GLIBCXX_ASSERTIONS"
        self.assertIn("cxxflags=-ffunction-sections -fdata-sections " + drapeaux, args)


class ControleDInstrumentation(unittest.TestCase):
    def lancer(self, symbole):
        debut = SCRIPT.index("instrumentee() {")
        fin = SCRIPT.index("\n}\n", debut) + 3
        with tempfile.TemporaryDirectory() as d:
            so = pathlib.Path(d, "lib.so")
            so.write_text("x")
            nm = pathlib.Path(d, "nm")
            # Beaucoup de symboles après celui qui compte : grep -q s'arrête tôt, nm écrit encore.
            nm.write_text(f'#!/bin/bash\necho "U {symbole}"\nseq 1 300000 | sed "s/^/U __cxa_x/"\n')
            nm.chmod(0o755)
            out = pathlib.Path(d, "out")
            out.mkdir()
            return subprocess.run(["bash", "-euo", "pipefail", "-c", SCRIPT[debut:fin] + 'instrumentee "$so"\n'],
                                  capture_output=True, text=True,
                                  env={"PATH": "/usr/bin:/bin", "SANITIZER": "address", "so": str(so), "OUT": str(out),
                                       "NM": str(nm)})

    def test_instrumentee_acceptee_meme_avec_beaucoup_de_symboles(self):
        self.assertEqual(self.lancer("__asan_init").returncode, 0)

    def test_non_instrumentee_refusee(self):
        r = self.lancer("malloc")
        self.assertEqual(r.returncode, 1)
        self.assertIn("lib.so n'est pas instrumentée", r.stderr)


class Prechargement(unittest.TestCase):
    def test_libasan_puis_libstdcxx_puis_libjsig(self):
        gradle = (RACINE / "net-bittorrent" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('listOfNotNull(asanPreload, jsig.takeIf { f -> f.isFile }?.absolutePath)', gradle)
        self.assertIn('it.environment("LD_PRELOAD", l.joinToString(":"))', gradle)
        m = re.search(r'PARTAGE_ASAN_PRELOAD="\$\(readlink -f "\$\(gcc -print-file-name=libasan\.so\)"\):'
                      r'\$\(readlink -f "\$\(g\+\+ -print-file-name=libstdc\+\+\.so\.6\)"\)"', WORKFLOW)
        self.assertIsNotNone(m)

    def test_routeur_i2p_teste_sous_le_detecteur(self):
        i2p = (RACINE / "net-i2p" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('System.getenv("PARTAGE_ASAN_PRELOAD")', i2p)
        self.assertIn('environment("LD_PRELOAD", p)', i2p)
        self.assertIn(":net-i2p:test :net-bittorrent:testDebugUnitTest", WORKFLOW)
        self.assertIn("'net-i2p/build.gradle.kts'", WORKFLOW)
        self.assertIn("native/out-address/linux-x86_64/libi2pd4j.so", WORKFLOW)

    def test_banc_des_vrais_reseaux_la_nuit_seulement(self):
        etape = WORKFLOW[WORKFLOW.index("- name: Banc des vrais réseaux sous AddressSanitizer"):]
        etape = etape[:etape.index("- name: Rapports")]
        self.assertIn("github.event_name != 'pull_request'", etape)
        self.assertIn("MESURES: '1'", etape)
        self.assertIn("MesuresReseauxTest.everyNetworkWithDefaults", etape)
        # mêmes options que les tests, rapports dans le même dossier
        opts = re.findall(r"ASAN_OPTIONS: (\S+)", WORKFLOW)
        self.assertEqual(len(set(opts)), 1, opts)

    def test_boost_d_i2pd_a_part(self):
        self.assertIn("boost_libs=$WORK/boost-libs-$target${SANITIZER:+-$SANITIZER}", SCRIPT)
        self.assertIn('--build-dir="$WORK/boost-build-$target${SANITIZER:+-$SANITIZER}"', SCRIPT)

    def test_options_du_detecteur(self):
        opts = re.search(r"ASAN_OPTIONS: (\S+)", WORKFLOW).group(1)
        for o in ("handle_segv=0", "handle_sigbus=0", "allow_user_segv_handler=1", "detect_leaks=0", "handle_abort=1",
                  "log_exe_name=1", "log_path="):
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

    def test_avertissement_seul_affiche_sans_echec(self):
        with tempfile.TemporaryDirectory() as d:
            pathlib.Path(d, "asan.python3.77").write_text("==77==WARNING: ASan is ignoring requested __asan_handle_no_return\n")
            r = self.lancer(d)
        self.assertEqual(r.returncode, 0)
        self.assertIn("::warning title=AddressSanitizer::==77==WARNING", r.stdout)
        self.assertIn("(asan.python3.77)", r.stdout)

    def test_annotation_echappee(self):
        with tempfile.TemporaryDirectory() as d:
            pathlib.Path(d, "asan.java.9").write_bytes(b"==9==ERROR: AddressSanitizer: 100% perdu\r\n")
            r = self.lancer(d)
        self.assertEqual(r.returncode, 1)
        self.assertIn("::error title=AddressSanitizer::==9==ERROR: AddressSanitizer: 100%25 perdu%0D (asan.java.9)", r.stdout)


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
