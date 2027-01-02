"""Tests des scripts du cahier performances et fluidité (lancés par build.yml).

python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import io
import json
import pathlib
import os
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

ICI = pathlib.Path(__file__).resolve().parent.parent


def charger(nom):
    spec = importlib.util.spec_from_file_location(nom.replace("-", "_"), ICI / f"{nom}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


verif = charger("verifier-release")
comparer = charger("comparer-mesures")
profil = charger("profil-valide")
retrait = charger("r8-retrait")
taille = charger("taille-apk")


def elf64(sections):
    """Petit ELF 64 bits avec les sections nommées (sans contenu utile)."""
    noms = b"\0" + b"".join(n.encode() + b"\0" for n in sections + [".shstrtab"])
    shoff = 64 + len(noms)
    entetes = b"\0" * 64  # section 0 vide
    pos = 1
    for n in sections:
        entetes += struct.pack("<IIQQQQIIQQ", pos, 1, 0, 0, 0, 0, 0, 0, 1, 0)
        pos += len(n) + 1
    entetes += struct.pack("<IIQQQQIIQQ", pos, 3, 0, 0, 64, len(noms), 0, 0, 1, 0)
    total = len(sections) + 2
    tete = bytearray(64)
    tete[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<Q", tete, 0x28, shoff)
    struct.pack_into("<HHH", tete, 0x3A, 64, total, total - 1)
    return bytes(tete) + noms + entetes


def elf32(sections):
    noms = b"\0" + b"".join(n.encode() + b"\0" for n in sections + [".shstrtab"])
    shoff = 52 + len(noms)
    entetes = b"\0" * 40
    pos = 1
    for n in sections:
        entetes += struct.pack("<IIIIIIIIII", pos, 1, 0, 0, 0, 0, 0, 0, 1, 0)
        pos += len(n) + 1
    entetes += struct.pack("<IIIIIIIIII", pos, 3, 0, 0, 52, len(noms), 0, 0, 1, 0)
    total = len(sections) + 2
    tete = bytearray(52)
    tete[:6] = b"\x7fELF\x01\x01"
    struct.pack_into("<I", tete, 0x20, shoff)
    struct.pack_into("<HHH", tete, 0x2E, 40, total, total - 1)
    return bytes(tete) + noms + entetes


class VerifierRelease(unittest.TestCase):
    """PF-A8, PF-A9, PF-A13, PF-A14, PF-B10."""

    def test_bibliotheque_depouillee(self):
        self.assertEqual([], verif.sections_debug_elf(elf64([".text", ".dynsym"])))
        self.assertEqual([], verif.sections_debug_elf(elf32([".text"])))

    def test_symboles_trouves(self):
        self.assertEqual([".debug_info", ".debug_line"], verif.sections_debug_elf(elf64([".text", ".debug_info", ".debug_line"])))
        self.assertEqual([".debug_info"], verif.sections_debug_elf(elf32([".debug_info"])))

    def test_pas_un_elf(self):
        self.assertEqual([], verif.sections_debug_elf(b"pas un ELF"))

    def _apk(self, contenu):
        f = tempfile.NamedTemporaryFile(suffix=".apk", delete=False)
        f.close()
        self.addCleanup(os.remove, f.name)
        with zipfile.ZipFile(f.name, "w") as z:
            for nom, (donnees, mode) in contenu.items():
                z.writestr(zipfile.ZipInfo(nom), donnees, compress_type=mode)
        return f.name

    def test_rangement(self):
        bon = self._apk({"classes.dex": (b"dex", zipfile.ZIP_STORED), "lib/arm64-v8a/libx.so": (elf64([".text"]), zipfile.ZIP_STORED),
                         "assets/dexopt/baseline.prof": (b"p", zipfile.ZIP_STORED)})
        self.assertEqual([], verif.controle_zip(bon))
        self.assertTrue(verif.a_profil(bon))
        mauvais = self._apk({"classes.dex": (b"dex" * 100, zipfile.ZIP_DEFLATED),
                             "lib/x86_64/liby.so": (elf64([".debug_info"]), zipfile.ZIP_STORED)})
        problemes = verif.controle_zip(mauvais)
        self.assertEqual(2, len(problemes))
        self.assertIn("compressé", problemes[0])
        self.assertIn(".debug_info", problemes[1])
        self.assertFalse(verif.a_profil(mauvais))

    def test_badging(self):
        b = verif.badging("package: name='fr.lillite.partage' versionCode='1234' versionName='1.0.0-alpha1+build.234' platformBuildVersionName='17'\napplication-debuggable\n")
        self.assertEqual(("fr.lillite.partage", "1234", "1.0.0-alpha1+build.234", True), (b["paquet"], b["versionCode"], b["versionName"], b["debogable"]))
        self.assertFalse(verif.badging("package: name='a' versionCode='1' versionName='x'\n")["debogable"])

    def test_inventaire_du_manifeste(self):
        """PF-A5 : écrans, services, autorisations et liens ouverts lus dans le manifeste."""
        arbre = ("N: android=http://schemas.android.com/apk/res/android\n"
                 "  E: uses-permission (line=5)\n    A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"android.permission.INTERNET\" (Raw: \"android.permission.INTERNET\")\n"
                 "  E: application (line=44)\n    A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"fr.lillite.partage.PartageApp\"\n"
                 "    E: activity (line=62)\n      A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"fr.lillite.partage.MainActivity\"\n"
                 "      E: intent-filter (line=70)\n        E: action (line=71)\n          A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"android.intent.action.VIEW\"\n"
                 "        E: data (line=73)\n          A: http://schemas.android.com/apk/res/android:scheme(0x01010027)=\"magnet\"\n"
                 "    E: service (line=80)\n      A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"fr.lillite.partage.TransferService\"\n")
        inv = verif.inventaire(arbre)
        self.assertEqual({("uses-permission", "android.permission.INTERNET"), ("activity", "fr.lillite.partage.MainActivity"),
                          ("action", "android.intent.action.VIEW"), ("scheme", "magnet"),
                          ("service", "fr.lillite.partage.TransferService")}, inv)
        # un service disparu de la version optimisée est vu
        sans = arbre.replace("E: service", "E: autre")
        self.assertEqual({("service", "fr.lillite.partage.TransferService")}, inv - verif.inventaire(sans))

    def test_profileable(self):
        arbre = ("N: android=http://schemas.android.com/apk/res/android\n  E: application (line=44)\n"
                 "    E: profileable (line=58)\n      A: http://schemas.android.com/apk/res/android:shell(0x01010594)=true\n"
                 "    E: activity (line=62)\n")
        self.assertTrue(verif.profileable_shell(arbre))
        self.assertFalse(verif.profileable_shell(arbre.replace("=true", "=false")))
        self.assertFalse(verif.profileable_shell("    E: activity (line=62)\n"))

    def test_profil_fusionne(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertIsNone(verif.profil_fusionne(d))
            dossier = pathlib.Path(d, "merged_art_profile", "release", "mergeReleaseArtProfile")
            dossier.mkdir(parents=True)
            (dossier / "baseline-prof.txt").write_text("HSPLandroidx/compose/X;->a()V\nLfr/lillite/partage/PartageApp;\n")
            texte = verif.profil_fusionne(d)
            self.assertTrue(verif.profil_de_l_appli(texte))
            self.assertFalse(verif.profil_de_l_appli("HSPLandroidx/compose/X;->a()V\n"))

    def test_certificat(self):
        self.assertEqual("ab12", verif.certificat("Signer #1 certificate DN: CN=x\nSigner #1 certificate SHA-256 digest: ab12\n"))
        self.assertIsNone(verif.certificat("DOES NOT VERIFY"))
        self.assertEqual("cd34", verif.certificat("Verified using v3 scheme (APK Signature Scheme v3): true\nSigner (minSdkVersion=28, maxSdkVersion=2147483647) certificate SHA-256 digest: cd34\n"))

    def test_certificat_lu_dans_le_bloc_de_signature(self):
        import hashlib
        cert = b"\x30\x82certificat-de-test"
        lp = lambda b: struct.pack("<I", len(b)) + b
        signees = lp(b"") + lp(lp(cert))  # empreintes vides, puis certificats
        v2 = lp(lp(lp(signees)))          # signataires > signataire > données signées
        paire = struct.pack("<QI", len(v2) + 4, 0x7109871A) + v2
        taille = len(paire) + 8 + 16
        bloc = struct.pack("<Q", taille) + paire + struct.pack("<Q", taille) + b"APK Sig Block 42"
        tampon = io.BytesIO()
        with zipfile.ZipFile(tampon, "w") as z:
            z.writestr("classes.dex", b"dex")
        brut = tampon.getvalue()
        eocd = brut.rfind(b"PK\x05\x06")
        cd_off = struct.unpack_from("<I", brut, eocd + 16)[0]
        apk = bytearray(brut[:cd_off] + bloc + brut[cd_off:])
        struct.pack_into("<I", apk, eocd + len(bloc) + 16, cd_off + len(bloc))
        f = tempfile.NamedTemporaryFile(suffix=".apk", delete=False)
        f.write(apk); f.close()
        self.addCleanup(os.remove, f.name)
        self.assertEqual(hashlib.sha256(cert).hexdigest(), verif.certificat_v2(f.name))
        self.assertIsNone(verif.certificat_v2(self._apk({"a": (b"x", zipfile.ZIP_STORED)})))
        # APK abîmé (bloc tronqué, taille absurde) : « absent », jamais une trace Python.
        abime = bytearray(apk)
        struct.pack_into("<Q", abime, cd_off + len(bloc) - 24, 1 << 40)
        g = tempfile.NamedTemporaryFile(suffix=".apk", delete=False)
        g.write(abime[:cd_off + len(bloc) - 8] + apk[cd_off + len(bloc) - 8:]); g.close()
        self.addCleanup(os.remove, g.name)
        self.assertIsNone(verif.certificat_v2(g.name))
        g2 = tempfile.NamedTemporaryFile(suffix=".apk", delete=False)
        g2.write(apk[:len(apk) // 3]); g2.close()
        self.addCleanup(os.remove, g2.name)
        self.assertIsNone(verif.certificat_v2(g2.name))

    def test_apksigner_refus_est_une_erreur(self):
        source = open(os.path.join(os.path.dirname(verif.__file__), "verifier-release.py"), encoding="utf-8").read()
        self.assertIn('apksigner refuse l', source)
        self.assertIn("lancer_code(apksigner", source)

    def test_nom_des_apk(self):
        with tempfile.TemporaryDirectory() as d:
            for n in ("app-arm64-v8a-release.apk", "app-universal-release.apk"):
                pathlib.Path(d, n).write_bytes(b"")
            self.assertTrue(verif.apk_de(d, "arm64-v8a").endswith("app-arm64-v8a-release.apk"))
            self.assertIsNone(verif.apk_de(d, "x86_64"))


class ComparerMesures(unittest.TestCase):
    """PF-H1, PF-H2, PF-H4."""

    def test_seuils_par_genre(self):
        self.assertEqual(0.20, comparer.seuil("timeToInitialDisplayMs"))
        self.assertEqual(0.10, comparer.seuil("memoryHeapSizeMaxKb"))
        self.assertEqual(0.20, comparer.seuil("Partage.moteursFirstMs"))

    def test_etapes_suivies(self):
        self.assertEqual("Étape : construction des moteurs (ms)", comparer.libelle("Partage.moteursFirstMs"))
        self.assertIsNone(comparer.libelle("inconnueMs"))
        # PF-C12 : les deux mesures du changement d'onglet ont chacune leur ligne.
        self.assertEqual("Changement d'onglet, le plus lent (ms)", comparer.libelle("Partage.ongletMaxMs"))
        self.assertEqual("Changement d'onglet, moyenne (ms)", comparer.libelle("Partage.ongletAverageMs"))
        self.assertEqual(comparer.SEUIL_TEMPS, comparer.seuil("Partage.ongletMaxMs"))

    def test_etalon_machine(self):
        # PF-H7 (ticket #172) : machine 1,5 fois plus lente, appli identique → aucune dégradation ;
        # appli plus lente sur une machine identique → dégradation ; la mémoire n'est pas corrigée.
        ref = {comparer.ETALON: 400.0, ("demarrageTiede", "timeToInitialDisplayMs"): 120.0}
        lente = {comparer.ETALON: 600.0, ("demarrageTiede", "timeToInitialDisplayMs"): 180.0}
        f = comparer.facteur_machine(lente, ref)
        self.assertAlmostEqual(1.5, f)
        self.assertAlmostEqual(120.0, comparer.corrigee("timeToInitialDisplayMs", 180.0, f))
        self.assertEqual(9000.0, comparer.corrigee("memoryHeapSizeLastKb", 9000.0, f))
        self.assertAlmostEqual(1.0, comparer.facteur_machine({comparer.ETALON: 400.0}, ref))
        self.assertIsNone(comparer.facteur_machine({}, ref))
        self.assertEqual(180.0, comparer.corrigee("timeToInitialDisplayMs", 180.0, None))
        # Hors bornes : l'étalon lui-même a changé, pas de correction (rien de masqué).
        self.assertIsNone(comparer.facteur_machine({comparer.ETALON: 900.0}, ref))
        self.assertIsNone(comparer.facteur_machine({comparer.ETALON: 200.0}, ref))
        # Le retard des images (souvent négatif) n'est pas corrigé.
        self.assertEqual(-8.0, comparer.corrigee("frameOverrunMs", -8.0, f))

    def test_tableau_corrige(self):
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, etalon, tiede):
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": etalon}}},
                    {"name": "demarrageTiede", "metrics": {"timeToInitialDisplayMs": {"median": tiede}}},
                ]}))
            ecrire(a, 600.0, 180.0)
            ecrire(b, 400.0, 120.0)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertNotIn("(dégradé)", sortie.stdout)
            self.assertIn("×1.50", sortie.stdout)
            self.assertIn("+50%", sortie.stdout)  # écart brut toujours montré
            self.assertIn("::notice::", sortie.stderr)  # et signalé, même expliqué par la machine
            ecrire(a, 400.0, 180.0)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", sortie.stdout)

    def comparer_mr(self, runs_a, runs_b, median_a, median_b, meme_machine=True):
        """comparer-mesures.py sur deux mesures (relevés bruts donnés), sortie et erreurs."""
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, etalon, med, runs):
                m = {"median": med}
                if runs is not None:
                    m["runs"] = runs
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": etalon}}},
                    {"name": "demarrageTiede", "metrics": {"timeToInitialDisplayMs": m}},
                ]}))
            ecrire(a, 400.0, median_a, runs_a)
            ecrire(b, 400.0, median_b, runs_b)
            args = [sys.executable, str(ICI / "comparer-mesures.py")] + (["--meme-machine"] if meme_machine else []) + [a, b]
            return subprocess.run(args, capture_output=True, text=True, check=True)

    def test_mr_un_ecart_dans_le_bruit_n_est_plus_dit_degrade(self):
        """MR-4 : +30 % de médiane, mais des relevés qui se recouvrent largement : dans le bruit, signalé en note."""
        s = self.comparer_mr([130, 112, 148, 110, 150], [100, 85, 115, 82, 118], 130.0, 100.0)
        self.assertNotIn("(dégradé)", s.stdout)
        self.assertIn("(dans le bruit)", s.stdout)
        self.assertIn("+30%", s.stdout)  # l'écart reste au tableau
        self.assertNotIn("::warning::", s.stderr)
        self.assertIn("::notice::", s.stderr)
        self.assertIn("MR-4", s.stderr)

    def test_mr_un_ecart_net_reste_degrade_avec_ses_releves(self):
        """MR-4 : +30 % avec des relevés serrés : écart réel, toujours « dégradé », relevés cités."""
        s = self.comparer_mr([130, 129, 131, 130, 132], [100, 99, 101, 100, 102], 130.0, 100.0)
        self.assertIn("(dégradé)", s.stdout)
        self.assertIn("::warning::", s.stderr)
        self.assertIn("écart réel", s.stderr)

    def test_mr_des_releves_disperses_font_une_mesure_instable(self):
        """MR-5 : relevés dispersés : l'écart reste un avertissement, avec « à remesurer »."""
        s = self.comparer_mr([130, 80, 180, 60, 200], [100, 99, 101, 100, 102], 130.0, 100.0)
        self.assertIn("(dégradé, mesure instable : à remesurer)", s.stdout)
        self.assertIn("::warning::", s.stderr)
        self.assertIn("mesure instable", s.stderr)

    def test_mr_un_gros_ralentissement_disperse_reste_un_avertissement(self):
        """Relecture : +100 % avec des relevés dispersés n'est jamais tu."""
        s = self.comparer_mr([200, 140, 260, 150, 300], [100, 100, 100], 200.0, 100.0)
        self.assertIn("::warning::", s.stderr)
        self.assertNotIn("(dans le bruit)", s.stdout)

    def test_mr_les_machines_passees_sont_corrigees_par_leur_etalon(self):
        """Relecture : main mesuré sur des machines de vitesses différentes ; ramenées à la même vitesse,
        ses exécutions sont serrées, et un vrai +30 % reste « dégradé »."""
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, etalon, med, runs=None):
                m = {"median": med, **({"runs": runs} if runs else {})}
                pathlib.Path(d).mkdir(parents=True, exist_ok=True)
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": etalon}}},
                    {"name": "demarrageTiede", "metrics": {"timeToInitialDisplayMs": m}},
                ]}))
            ecrire(a, 400.0, 130.0, [130, 129, 131, 130, 132])
            # Même code sur des machines ×0,8 à ×1,2 : brut de 80 à 120 ms, 100 ms une fois corrigé.
            for i, f in enumerate((0.8, 0.9, 1.0, 1.1, 1.2), 1):
                ecrire(pathlib.Path(b, str(i)), 400.0 * f, 100.0 * f)
            s = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                               capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", s.stdout)
            self.assertIn("écart réel", s.stderr)

    def test_mr_sans_releves_le_jugement_d_avant_reste(self):
        """Moins de 3 relevés d'un côté (ou aucun) : rien ne change, l'écart est « dégradé » comme avant."""
        for runs_a, runs_b in ((None, None), ([130, 129], [100, 99, 101]), (None, [100, 99, 101])):
            s = self.comparer_mr(runs_a, runs_b, 130.0, 100.0)
            self.assertIn("(dégradé)", s.stdout, (runs_a, runs_b))
            self.assertIn("::warning::", s.stderr)

    def test_mr_reference_des_executions_passees(self):
        """MR-1 : sans machine égale, les relevés de la référence sont les exécutions passées de main."""
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, med, runs=None):
                m = {"median": med, **({"runs": runs} if runs else {})}
                pathlib.Path(d).mkdir(parents=True, exist_ok=True)
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": 400.0}}},
                    {"name": "demarrageTiede", "metrics": {"timeToInitialDisplayMs": m}},
                ]}))
            ecrire(a, 130.0, [130, 112, 148, 110, 150])
            for i, med in enumerate((85.0, 100.0, 115.0, 82.0, 118.0), 1):
                ecrire(pathlib.Path(b, str(i)), med)
            s = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                               capture_output=True, text=True, check=True)
            self.assertIn("(dans le bruit)", s.stdout)
            self.assertIn("médiane des 5", s.stdout)

    def test_annotations_reunies_au_dela_de_la_limite_de_github(self):
        """GitHub garde 10 annotations par niveau et par étape : 12 écarts donnent 4 annotations
        seules puis une qui cite les 8 autres, aucun écart perdu."""
        messages = [f"écart {i}" for i in range(12)]
        sortie = io.StringIO()
        comparer.annoncer("warning", messages, sortie)
        lignes = sortie.getvalue().splitlines()
        self.assertEqual(comparer.ANNOTATIONS_SEULES + 1, len(lignes))
        self.assertLess(len(lignes), 10)
        self.assertTrue(all(l.startswith("::warning::") for l in lignes))
        morceaux = [m for l in lignes for m in l.removeprefix("::warning::").split("%0A")]
        self.assertEqual(messages, [m for m in morceaux if m in messages])  # chacun une fois, dans l'ordre
        self.assertIn(f"{12 - comparer.ANNOTATIONS_SEULES} autres écarts", lignes[-1])
        # Pire cas du job « mesures » : 4 avertissements du NDK et de CMake, plus ceux-ci, sous 10.
        self.assertLessEqual(4 + len(lignes), 9)
        # Premier cas regroupé : ANNOTATIONS_SEULES + 2 écarts.
        sortie = io.StringIO()
        comparer.annoncer("warning", messages[:comparer.ANNOTATIONS_SEULES + 2], sortie)
        self.assertEqual(comparer.ANNOTATIONS_SEULES + 1, len(sortie.getvalue().splitlines()))
        self.assertIn("2 autres écarts", sortie.getvalue().splitlines()[-1])
        # Un « % » d'un message ne devient jamais un retour à la ligne.
        sortie = io.StringIO()
        comparer.annoncer("warning", ["a (+20%0A)"], sortie)
        self.assertEqual("::warning::a (+20%250A)", sortie.getvalue().strip())
        # Jusqu'à ANNOTATIONS_SEULES + 1 écarts : une annotation chacun, comme avant.
        for n in (0, 1, comparer.ANNOTATIONS_SEULES + 1):
            sortie = io.StringIO()
            comparer.annoncer("notice", messages[:n], sortie)  # sans « % » : texte inchangé
            self.assertEqual([f"::notice::{m}" for m in messages[:n]], sortie.getvalue().splitlines())

    def test_douze_degradations_toutes_annoncees(self):
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, facteur):
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": 400.0}}}] + [
                    {"name": f"demarrage{i}", "metrics": {"timeToInitialDisplayMs": {"median": 100.0 * facteur}}}
                    for i in range(12)]}))
            ecrire(a, 2.0)
            ecrire(b, 1.0)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertEqual(12, sortie.stdout.count("(dégradé)"))
            avert = [l for l in sortie.stderr.splitlines() if l.startswith("::warning::")]
            self.assertEqual(comparer.ANNOTATIONS_SEULES + 1, len(avert))
            for i in range(12):
                self.assertIn(f"(demarrage{i})", sortie.stderr)

    def test_reference_mediane_des_executions(self):
        """Ticket #172 : une exécution isolée de main, lente ou rapide, ne fait plus de fausse alerte."""
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, image):
                pathlib.Path(d).mkdir(parents=True, exist_ok=True)
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": 400.0}}},
                    {"name": "fluiditeRecherche", "sampledMetrics": {"frameDurationCpuMs": {"P50": image}}},
                ]}))
            # Série réelle de main (22-23 déc.) : 9,9 puis 8,3 ; la 3e, rapide, faisait l'alerte.
            for run, image in (("101", 14.5), ("102", 9.7), ("103", 12.0), ("104", 17.8), ("105", 8.3)):
                ecrire(f"{b}/{run}", image)
            ref, n = comparer.lire_reference(b)
            self.assertEqual(5, n)
            self.assertEqual(12.0, ref[("fluiditeRecherche", "frameDurationCpuMs")])
            ecrire(a, 13.4)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertNotIn("(dégradé)", sortie.stdout)
            self.assertIn("médiane des 5 dernières exécutions", sortie.stdout)
            # Une vraie lenteur durable reste vue.
            ecrire(a, 20.0)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", sortie.stdout)
            # Seules les HISTORIQUE plus récentes comptent ; l'ancienne référence unique reste lue.
            ecrire(f"{b}/100", 99.0)
            self.assertEqual(12.0, comparer.lire_reference(b)[0][("fluiditeRecherche", "frameDurationCpuMs")])
        with tempfile.TemporaryDirectory() as b:
            ecrire(b, 9.9)
            ref, n = comparer.lire_reference(b)
            self.assertEqual((9.9, 1), (ref[("fluiditeRecherche", "frameDurationCpuMs")], n))
            self.assertEqual(({}, 0), comparer.lire_reference(b + "/absent"))
        self.assertEqual(2.5, comparer.mediane([1.0, 4.0, 2.0, 3.0]))

    def test_reference_meme_machine(self):
        """
        PF-H9 : la référence est mesurée sur le même émulateur, juste après, dans le même passage.
        Série réelle du 24 déc. : d59298bd sur une machine lente contre la médiane des passages de
        main, étalon ×1,14 seulement, donne de fausses alertes ; la même version contre sa référence
        mesurée sur cette même machine, aucune.
        """
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as hist, tempfile.TemporaryDirectory() as ref:
            def ecrire(d, etalon, image, tiede):
                pathlib.Path(d).mkdir(parents=True, exist_ok=True)
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": etalon}}},
                    {"name": "demarrageTiede", "metrics": {"timeToInitialDisplayMs": {"median": tiede}}},
                    {"name": "fluiditeDesOnglets", "sampledMetrics": {"frameDurationCpuMs": {"P50": image}}},
                ]}))
            ecrire(a, 456.0, 10.0, 129.1)
            for i, (image, tiede) in enumerate([(4.8, 90.2), (5.1, 92.2), (4.8, 74.7), (4.6, 75.9), (4.7, 78.1)]):
                ecrire(f"{hist}/{i + 1}", 400.0, image, tiede)
            avant = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, hist], capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", avant.stdout)
            # même machine, quelques minutes plus tard : la référence est aussi lente que cette version
            ecrire(ref, 452.0, 9.8, 126.0)
            pathlib.Path(ref, "commit.txt").write_text("11b27671\n")
            apres = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), "--meme-machine", a, ref], capture_output=True, text=True, check=True)
            self.assertNotIn("(dégradé)", apres.stdout)
            self.assertNotIn("Vitesse de la machine", apres.stdout)  # même machine : rien de corrigé
            self.assertNotIn("::notice::Étalon", apres.stderr)
            # une vraie lenteur de cette version reste vue contre la référence de la même machine
            ecrire(a, 456.0, 14.0, 129.1)
            lent = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), "--meme-machine", a, ref], capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", lent.stdout)
            # sans correction : un étalon qui a bougé en cours de passage est signalé, il ne corrige rien
            ecrire(a, 560.0, 9.8, 126.0)
            derive = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), "--meme-machine", a, ref], capture_output=True, text=True, check=True)
            self.assertIn("::notice::Étalon +24%", derive.stderr)
            self.assertNotIn("(dégradé)", derive.stdout)

    def test_reference_branchee(self):
        """PF-H9 : le passage mesure la référence et la comparaison la préfère aux passages de main."""
        racine = ICI.parent.parent
        flux = (racine / ".github/workflows/performances.yml").read_text()
        self.assertIn("PARTAGE_REFERENCE: ${{ (github.event_name == 'pull_request' || github.event_name == 'merge_group') && 'parent' || (github.event_name == 'push' && github.event.before) || (github.event_name == 'schedule' && steps.lundi.outputs.sha) || '' }}", flux)
        self.assertIn("comparer-mesures.py --meme-machine mesures mesures-ref", flux)
        self.assertIn("comparer-mesures.py mesures mesures-main", flux)  # repli, annoncé
        self.assertIn("mesures-ref/", flux)  # gardées dans l'artefact
        emulateur = (racine / ".github/scripts/performances-emulateur.sh").read_text()
        self.assertIn('.github/scripts/mesurer-reference.sh "${PARTAGE_REFERENCE:-}"', emulateur)
        # sur une PR et dans la file : seulement les mesures suspectes ; sur main et le lundi (#368) : toutes
        self.assertIn("PARTAGE_REFERENCE_PARTIELLE: ${{ (github.event_name == 'pull_request' || github.event_name == 'merge_group') && 'oui' || '' }}", flux)
        self.assertIn("comparer-mesures.py --a-reverifier mesures mesures-main > a-reverifier.txt", emulateur)
        # sans historique de main ou si la comparaison échoue : toutes les mesures, jamais « rien de suspect »
        self.assertIn("find mesures-main -name '*.json'", emulateur)
        self.assertIn("rm -f a-reverifier.txt", emulateur)
        self.assertIn('.github/scripts/mesurer-reference.sh "$PARTAGE_REFERENCE" a-reverifier.txt', emulateur)
        self.assertIn("comparer-mesures.py --reverifies mesures-ref mesures mesures-main", flux)
        # revérification entre deux passages courts identiques (cette version remesurée, la référence)
        self.assertIn("comparer-mesures.py --meme-machine mesures-revu mesures-ref", flux)
        self.assertIn("mesures-revu/", flux)
        # même profil de démarrage et mêmes bibliothèques natives pour la référence
        script = (racine / ".github/scripts/mesurer-reference.sh").read_text()
        self.assertIn("app/src/release/generated/baselineProfiles", script)
        self.assertIn("native/out", script)

    def test_reference_parent_et_echec(self):
        """
        PF-H9 : « parent » vise le premier parent du commit mesuré (main à jour pour une PR) ; une
        référence introuvable ne fait rien échouer et ne laisse aucune mesure à moitié.
        """
        with tempfile.TemporaryDirectory() as d:
            git = lambda *a: subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@t", *a], cwd=d, check=True, capture_output=True, text=True).stdout.strip()
            git("init", "-q")
            git("commit", "-q", "--allow-empty", "-m", "base")
            base = git("rev-parse", "HEAD")
            git("commit", "-q", "--allow-empty", "-m", "changement")
            sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), "parent"], cwd=d, capture_output=True, text=True)
            self.assertEqual(0, sortie.returncode, sortie.stderr)
            # pas de dépôt « origin » ici : la référence (le parent) est nommée, introuvable, et rien ne reste
            self.assertIn(f"Référence {base}", sortie.stdout + sortie.stderr)
            self.assertIn("introuvable", sortie.stdout)
            self.assertFalse(pathlib.Path(d, "mesures-ref").exists())

    def test_reference_parent_clone_superficiel(self):
        """
        PF-H9, cas réel de la PR 321 : la CI clone le commit mesuré à profondeur 1, ses parents n'y
        sont pas connus ; « parent » doit quand même nommer main à jour, pas se taire.
        """
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as tmp:
            # le script range la référence à côté du dépôt : tout reste dans le dossier temporaire
            dst = os.path.join(tmp, "depot")
            os.mkdir(dst)
            outils = os.path.join(tmp, "outils")
            os.mkdir(outils)
            pathlib.Path(outils, "adb").write_text("#!/bin/sh\nexit 0\n")  # jamais le vrai adb
            os.chmod(pathlib.Path(outils, "adb"), 0o755)
            git = lambda cwd, *a: subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "protocol.file.allow=always", *a], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()
            git(src, "init", "-q")
            git(src, "commit", "-q", "--allow-empty", "-m", "base")
            base = git(src, "rev-parse", "HEAD")
            git(src, "commit", "-q", "--allow-empty", "-m", "changement")
            git(dst, "clone", "-q", "--depth=1", f"file://{src}", ".")
            self.assertEqual("", git(dst, "show", "-s", "--format=%P", "HEAD"))  # comme en CI
            env = {**os.environ, "PATH": f"{outils}:{os.environ['PATH']}", "PARTAGE_REPOS_REFERENCE": "0",
                   "GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "protocol.file.allow", "GIT_CONFIG_VALUE_0": "always"}
            sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), "parent"], cwd=dst, capture_output=True, text=True, env=env)
            self.assertEqual(0, sortie.returncode, sortie.stderr)
            self.assertIn(f"Référence {base}", sortie.stdout + sortie.stderr)
            self.assertNotIn("Pas de version de référence", sortie.stdout)

    def test_reference_absente(self):
        """PF-H9 : sans référence (passage du lundi, premier envoi), rien n'échoue et rien n'est mesuré en trop."""
        for arg in ([], [""], ["0" * 40]):
            with tempfile.TemporaryDirectory() as d:
                sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), *arg], cwd=d, capture_output=True, text=True)
                self.assertEqual(0, sortie.returncode, sortie.stderr)
                self.assertIn("Pas de version de référence", sortie.stdout)
                self.assertFalse(pathlib.Path(d, "mesures-ref").exists())

    def test_reference_partielle_sur_pr(self):
        """
        PF-H9 sur une PR : seules les mesures que les exécutions passées de main disent dégradées
        sont revérifiées sur la référence (avec l'étalon) ; rien quand tout va bien. Le verdict de
        ces mesures est celui de la machine égale ; les autres gardent le leur.
        """
        cmp = [sys.executable, str(ICI / "comparer-mesures.py")]
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as hist, tempfile.TemporaryDirectory() as ref:
            def ecrire(d, etalon, image, recherche):
                pathlib.Path(d).mkdir(parents=True, exist_ok=True)
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": etalon}}},
                    {"name": "fluiditeDesOnglets", "sampledMetrics": {"frameDurationCpuMs": {"P50": image}}},
                    {"name": "fluiditeRecherche", "sampledMetrics": {"frameDurationCpuMs": {"P50": recherche}}},
                ]}))
            for i in range(5):
                ecrire(f"{hist}/{i + 1}", 400.0, 4.8, 9.9)
            # tout va bien : rien à revérifier
            ecrire(a, 410.0, 4.9, 10.1)
            rien = subprocess.run([*cmp, "--a-reverifier", a, hist], capture_output=True, text=True, check=True)
            self.assertEqual("", rien.stdout.strip())
            # onglets suspects (machine lente du 24 déc.) : eux et l'étalon, pas la recherche
            ecrire(a, 456.0, 10.0, 10.1)
            liste = subprocess.run([*cmp, "--a-reverifier", a, hist], capture_output=True, text=True, check=True)
            self.assertEqual(["fluiditeDesOnglets", "etalonMachine"], liste.stdout.split())
            # la référence de la même machine ne mesure qu'eux
            pathlib.Path(ref, "m.json").write_text(json.dumps({"benchmarks": [
                {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": 452.0}}},
                {"name": "fluiditeDesOnglets", "sampledMetrics": {"frameDurationCpuMs": {"P50": 9.8}}},
            ]}))
            pathlib.Path(ref, "tests.txt").write_text(liste.stdout)
            premier = subprocess.run([*cmp, "--reverifies", ref, a, hist], capture_output=True, text=True, check=True)
            self.assertNotIn("(dégradé)", premier.stdout)
            self.assertIn("(revérifié)", premier.stdout)  # l'écart reste visible
            self.assertIn("revérifié à machine égale", premier.stderr)
            second = subprocess.run([*cmp, "--meme-machine", a, ref], capture_output=True, text=True, check=True)
            self.assertNotIn("(dégradé)", second.stdout)
            self.assertIn("fluiditeDesOnglets", second.stdout)
            self.assertNotIn("fluiditeRecherche", second.stdout)  # pas mesurée sur la référence : pas au tableau
            # une vraie lenteur, revérifiée : toujours vue à machine égale
            ecrire(a, 456.0, 14.0, 10.1)
            lent = subprocess.run([*cmp, "--meme-machine", a, ref], capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", lent.stdout)
            # une lenteur cachée par une machine rapide (brut +4 %, corrigé +30 %) est revérifiée aussi
            ecrire(a, 320.0, 4.8, 10.3)
            rapide = subprocess.run([*cmp, "--a-reverifier", a, hist], capture_output=True, text=True, check=True)
            self.assertIn("fluiditeRecherche", rapide.stdout.split())
            # une mesure sans historique (ajoutée par la PR) est revérifiée : rien d'autre ne la juge
            pathlib.Path(a, "n.json").write_text(json.dumps({"benchmarks": [
                {"name": "mesureNouvelle", "sampledMetrics": {"frameDurationCpuMs": {"P50": 3.0}}}]}))
            nouvelle = subprocess.run([*cmp, "--a-reverifier", a, hist], capture_output=True, text=True, check=True)
            self.assertIn("mesureNouvelle", nouvelle.stdout.split())
            pathlib.Path(a, "n.json").unlink()
            # listé mais pas mesuré sur la référence : pas « revérifié », l'alerte reste
            ecrire(a, 456.0, 4.8, 20.0)
            pathlib.Path(ref, "tests.txt").write_text("fluiditeRecherche\netalonMachine\n")
            manque = subprocess.run([*cmp, "--reverifies", ref, a, hist], capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", manque.stdout)
            self.assertNotIn("(revérifié)", manque.stdout)
            pathlib.Path(ref, "tests.txt").write_text(liste.stdout)
            # une mesure dégradée qui n'a pas été revérifiée garde son alerte
            ecrire(a, 456.0, 10.0, 20.0)
            autre = subprocess.run([*cmp, "--reverifies", ref, a, hist], capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", autre.stdout)
            self.assertIn("::warning::", autre.stderr)

    def test_reference_partielle_mesure_seulement_les_suspects(self):
        """
        PF-H9 : avec une liste, mesurer-reference.sh ne mesure sur la référence que ces tests (classe
        trouvée dans les sources de la référence elle-même), et la note dans mesures-ref/tests.txt ;
        liste vide : rien n'est compilé ni mesuré.
        """
        with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory() as outils:
            d = os.path.join(tmp, "depot")  # la référence est rangée à côté : dans le dossier temporaire
            os.mkdir(d)
            git = lambda *a: subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@t", *a], cwd=d, check=True, capture_output=True, text=True).stdout.strip()
            git("init", "-q")
            src = pathlib.Path(d, "baselineprofile/src/main/kotlin/p")
            src.mkdir(parents=True)
            (src / "Mesures.kt").write_text("package fr.x.mesures\nclass Mesures {\n    fun fluiditeDesOnglets() = 1\n    fun fluiditeRecherche() = 2\n}\n")
            (src / "EtalonMachine.kt").write_text("package fr.x.mesures\nclass EtalonMachine {\n    fun etalonMachine() = 1\n}\n")
            journal = pathlib.Path(outils, "gradle.txt")
            pathlib.Path(d, "gradlew").write_text(
                "#!/usr/bin/env bash\n"
                f"echo \"$PWD $*\" >> {journal}\n"
                "case \"$*\" in *connected*) mkdir -p baselineprofile/build/outputs; echo '{}' > baselineprofile/build/outputs/x-benchmarkData.json;; esac\n")
            os.chmod(pathlib.Path(d, "gradlew"), 0o755)
            git("add", "-A")
            git("commit", "-q", "-m", "base")
            base = git("rev-parse", "HEAD")
            git("remote", "add", "origin", d)
            pathlib.Path(d, "native/out").mkdir(parents=True)
            pathlib.Path(d, "app/src/release/generated/baselineProfiles").mkdir(parents=True)
            pathlib.Path(outils, "adb").write_text("#!/bin/sh\nexit 0\n")
            os.chmod(pathlib.Path(outils, "adb"), 0o755)
            env = {**os.environ, "PATH": f"{outils}:{os.environ['PATH']}", "PARTAGE_REPOS_REFERENCE": "0"}
            vide = pathlib.Path(outils, "vide.txt")
            vide.write_text("")
            sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), base, str(vide)], cwd=d, capture_output=True, text=True, env=env)
            self.assertEqual(0, sortie.returncode, sortie.stderr)
            self.assertIn("la référence n'est pas mesurée", sortie.stdout)
            self.assertFalse(journal.exists())
            self.assertFalse(pathlib.Path(d, "mesures-ref").exists())
            liste = pathlib.Path(outils, "liste.txt")
            liste.write_text("fluiditeDesOnglets\netalonMachine\nmesureAjouteeParLaPr\n")
            sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), base, str(liste)], cwd=d, capture_output=True, text=True, env=env)
            self.assertEqual(0, sortie.returncode, sortie.stdout + sortie.stderr)
            self.assertTrue(journal.exists(), sortie.stdout + sortie.stderr)
            appels = journal.read_text()
            self.assertIn("-Pandroid.testInstrumentationRunnerArguments.class=fr.x.mesures.Mesures#fluiditeDesOnglets,fr.x.mesures.EtalonMachine#etalonMachine", appels)
            self.assertNotIn("fluiditeRecherche", appels)
            self.assertNotIn("mesureAjouteeParLaPr", appels)  # absente de la référence : pas de référence
            # seulement les tests trouvés sur la référence : l'autre garde son verdict
            self.assertEqual("fluiditeDesOnglets\netalonMachine\n", pathlib.Path(d, "mesures-ref/tests.txt").read_text())
            self.assertEqual(base, pathlib.Path(d, "mesures-ref/commit.txt").read_text().strip())
            self.assertTrue(pathlib.Path(d, "mesures-ref/x-benchmarkData.json").exists())
            # les mêmes tests de cette version, remesurés juste après dans un passage court identique
            filtre = "class=fr.x.mesures.Mesures#fluiditeDesOnglets,fr.x.mesures.EtalonMachine#etalonMachine"
            lignes = [l for l in appels.splitlines() if filtre in l]
            self.assertEqual(2, len(lignes))
            # la référence dans son arbre, puis cette version depuis la racine du dépôt
            self.assertTrue(lignes[0].startswith(str(pathlib.Path(tmp, "reference-mesures"))), lignes[0])
            self.assertTrue(lignes[1].startswith(d + " "), lignes[1])
            self.assertTrue(pathlib.Path(d, "mesures-revu/x-benchmarkData.json").exists())
            # le passage court de cette version échoue : la référence reste, repli annoncé, rien n'échoue
            pathlib.Path(d, "gradlew").write_text("#!/usr/bin/env bash\ncase \"$*\" in *connected*) exit 1;; esac\n")
            sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), base, str(liste)], cwd=d, capture_output=True, text=True, env=env)
            self.assertEqual(0, sortie.returncode, sortie.stdout + sortie.stderr)
            self.assertTrue(pathlib.Path(d, "mesures-ref/x-benchmarkData.json").exists())
            self.assertFalse(pathlib.Path(d, "mesures-revu").exists())
            self.assertIn("n'ont pas pu être mesurés à nouveau", sortie.stdout)
            git("checkout", "-q", "--", "gradlew")
            # sans liste (envoi sur main) : toutes les mesures, aucun filtre
            journal.unlink()
            sortie = subprocess.run(["bash", str(ICI / "mesurer-reference.sh"), base], cwd=d, capture_output=True, text=True, env=env)
            self.assertEqual(0, sortie.returncode, sortie.stdout + sortie.stderr)
            self.assertNotIn("class=", journal.read_text())
            self.assertFalse(pathlib.Path(d, "mesures-ref/tests.txt").exists())
            self.assertEqual(1, journal.read_text().count("connected"))  # sur main, pas de passage court en plus

    def test_retard_negatif(self):
        """Retard des images négatif (marge) : -8 → -10 ms est mieux, pas +23 % (cas réel de la PR 321)."""
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, retard):
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "changementOnglet", "sampledMetrics": {"frameOverrunMs": {"P50": retard}}}]}))
            ecrire(a, -10.4)
            ecrire(b, -8.4)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b], capture_output=True, text=True, check=True)
            self.assertIn("-24%", sortie.stdout)
            self.assertNotIn("(dégradé)", sortie.stdout)
            # une marge qui fond (-8 → -2) reste vue comme une dégradation
            ecrire(a, -2.0)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b], capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", sortie.stdout)

    def test_ecart_juge(self):
        # démarrages : l'écart corrigé décide, comme le démarrage de l'étalon
        self.assertEqual(0.25, comparer.ecart_juge("demarrageTiede", "timeToInitialDisplayMs", -0.02, 0.25))
        # images et onglets : brut et corrigé doivent aller dans le même sens, le plus petit compte
        self.assertEqual(0.0, comparer.ecart_juge("ongletLePlusLent", "Partage.ongletMaxMs", -0.02, 0.21))
        self.assertEqual(0.0, comparer.ecart_juge("fluiditeDesOnglets", "frameDurationCpuMs", 0.40, -0.05))
        self.assertEqual(0.30, comparer.ecart_juge("changementOnglet", "frameDurationCpuMs", 0.35, 0.30))
        self.assertEqual(-0.25, comparer.ecart_juge("fluiditeRecherche", "frameDurationCpuMs", -0.33, -0.25))

    def test_onglet_sur_machine_rapide_pas_degrade(self):
        """Cas réel du 22 déc. (800f2c32) : machine ×0,81, onglet le plus lent 41,2 → 40,3 ms."""
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            def ecrire(d, etalon, onglet):
                pathlib.Path(d, "m.json").write_text(json.dumps({"benchmarks": [
                    {"name": "etalonMachine", "metrics": {"timeToInitialDisplayMs": {"median": etalon}}},
                    {"name": "ongletLePlusLent", "metrics": {"Partage.ongletMaxMs": {"median": onglet}}},
                ]}))
            ecrire(a, 759.8, 40.3)
            ecrire(b, 942.9, 41.2)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertNotIn("(dégradé)", sortie.stdout)
            # une vraie lenteur de l'onglet, même machine : toujours vue
            ecrire(a, 942.9, 55.0)
            sortie = subprocess.run([sys.executable, str(ICI / "comparer-mesures.py"), a, b],
                                    capture_output=True, text=True, check=True)
            self.assertIn("(dégradé)", sortie.stdout)

    def test_lecture(self):
        with tempfile.TemporaryDirectory() as d:
            pathlib.Path(d, "a.json").write_text(json.dumps({"benchmarks": [
                {"name": "demarrageTiede", "metrics": {"timeToInitialDisplayMs": {"median": 120.0}, "Partage.activiteFirstMs": {"median": 30.0}}},
            ]}))
            v = comparer.lire(d)
            self.assertEqual(120.0, v[("demarrageTiede", "timeToInitialDisplayMs")])
            self.assertEqual(30.0, v[("demarrageTiede", "Partage.activiteFirstMs")])


class TailleApk(unittest.TestCase):
    """PF-A11 : la taille est rangée par genre (code, natif, ressources) pour expliquer un écart."""

    def test_categories(self):
        self.assertEqual("Code natif (lib/)", taille.categorie("lib/arm64-v8a/libtorrent4j.so"))
        self.assertEqual("Code Kotlin/Java (dex)", taille.categorie("classes2.dex"))
        self.assertEqual("Ressources (res/)", taille.categorie("resources.arsc"))
        self.assertEqual("Fichiers intégrés (assets/)", taille.categorie("assets/dexopt/baseline.prof"))


class ProfilValide(unittest.TestCase):
    """PF-B12 : seul un profil intact entre dans l'APK."""

    BON = "HSPLfr/lillite/partage/MainActivity;->onCreate(Landroid/os/Bundle;)V\nLfr/lillite/partage/PartageApp;\nPLkotlin/collections/CollectionsKt;->listOf([Ljava/lang/Object;)Ljava/util/List;\n"

    def test_valide(self):
        self.assertTrue(profil.valide(self.BON, 3)[0])

    def test_trop_court(self):
        self.assertFalse(profil.valide(self.BON, 100)[0])

    def test_abime(self):
        self.assertFalse(profil.valide(self.BON + "<html>erreur</html>\n", 1)[0])


class R8Retrait(unittest.TestCase):
    """PF-A12 : classes de l'appli entièrement retirées par R8, nouvelles par rapport à main."""

    USAGE = "fr.lillite.partage.Vieux\nfr.lillite.partage.Garde:\n    void inutile()\nokhttp3.internal.X\nfr.lillite.partage.ed2k.Mort\n"

    def test_classes_retirees(self):
        self.assertEqual({"fr.lillite.partage.Vieux", "fr.lillite.partage.ed2k.Mort"}, retrait.classes_retirees(self.USAGE))

    def test_nouvelles(self):
        avant = "fr.lillite.partage.Vieux\n"
        self.assertEqual(["fr.lillite.partage.ed2k.Mort"], retrait.nouvelles(self.USAGE, avant))

    def test_avertissements_sous_la_limite_de_github(self):
        """11 classes nouvellement retirées (main, 25 déc., PR 277) faisaient 11 avertissements : au-delà
        d'une, une seule annotation les cite toutes, dans l'ordre ; une seule classe garde son annotation."""
        classes = [f"fr.lillite.partage.C{i}" for i in range(11)]
        sortie = io.StringIO()
        retrait.annoncer(classes, sortie)
        lignes = sortie.getvalue().splitlines()
        self.assertEqual(1, len(lignes))
        self.assertTrue(lignes[0].startswith("::warning::R8 retire maintenant 11 classes"))
        self.assertEqual(classes, lignes[0].split("%0A")[1:])
        sortie = io.StringIO()
        retrait.annoncer(classes[:2], sortie)
        self.assertEqual(["::warning::R8 retire maintenant 2 classes gardées dans main :%0A"
                          "fr.lillite.partage.C0%0Afr.lillite.partage.C1"], sortie.getvalue().splitlines())
        for n in (0, 1):
            sortie = io.StringIO()
            retrait.annoncer(classes[:n], sortie)
            self.assertEqual([f"::warning::R8 retire maintenant {c} (gardée dans main)" for c in classes[:n]],
                             sortie.getvalue().splitlines())

    def test_liste_complete_dans_le_resume(self):
        with tempfile.TemporaryDirectory() as d:
            usage = pathlib.Path(d, "usage.txt")
            usage.write_text("".join(f"fr.lillite.partage.C{i}\n" for i in range(11)))
            vide = pathlib.Path(d, "main.txt")
            vide.write_text("")
            sortie = subprocess.run([sys.executable, str(ICI / "r8-retrait.py"), str(usage), str(vide)],
                                    capture_output=True, text=True, check=True)
            self.assertEqual(11, sortie.stdout.count("- `fr.lillite.partage.C"))
            self.assertEqual(1, sortie.stderr.count("::warning::"))


if __name__ == "__main__":
    unittest.main()
