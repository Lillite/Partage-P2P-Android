"""Tests de la vitrine du site (cahier SI, lot 2 : SI-15, SI-16, SI-36, SI-54, SI-55).

Lancer : python3 -m unittest discover -v -s .github/scripts/tests -p test_vitrine.py
Les tests de compression vidéo et de réduction des captures demandent ffmpeg (présent sur les
machines de GitHub) ; sans lui, ils sont sautés et le reste est vérifié.
"""
import importlib.util
import json
import os
import pathlib
import re
import shutil
import struct
import subprocess
import tempfile
import unittest
import zlib

ICI = pathlib.Path(__file__).resolve().parent
SCRIPTS = ICI.parent
DEPOT = SCRIPTS.parent.parent


def charger(nom, fichier):
    spec = importlib.util.spec_from_file_location(nom, SCRIPTS / fichier)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


V = charger("vitrine_test", "vitrine.py")
S = charger("site_vitrine_test", "site.py")
TAB = charger("tableaux_vitrine_test", "tableaux.py")
KOTLIN = (DEPOT / "app/src/androidTest/kotlin/fr/lillite/partage/VitrineTest.kt").read_text(encoding="utf-8")
FFMPEG = shutil.which("ffmpeg") and shutil.which("ffprobe")
# Le robot « Scripts Python » installe ffmpeg et pose VITRINE_FFMPEG=obligatoire : son absence y fait
# échouer ces tests au lieu de les sauter. Ailleurs (poste local, autres robots qui relancent toute la
# suite sans ffmpeg, comme la compilation), ils sont sautés, et le robot « Scripts Python » les fait tourner.
AVEC_FFMPEG = bool(FFMPEG or os.environ.get("VITRINE_FFMPEG") == "obligatoire")


def png(largeur: int, hauteur: int, couleur=(30, 90, 200)) -> bytes:
    """PNG uni valide, sans bibliothèque."""
    def bloc(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    ligne = b"\x00" + bytes(couleur) * largeur
    return (b"\x89PNG\r\n\x1a\n" + bloc(b"IHDR", struct.pack(">IIBBBBB", largeur, hauteur, 8, 2, 0, 0, 0))
            + bloc(b"IDAT", zlib.compress(ligne * hauteur, 9)) + bloc(b"IEND", b""))


def sorties_de_test(dossier: pathlib.Path, largeur=540, hauteur=1200, video=False) -> pathlib.Path:
    """Arborescence comme connected_android_test_additional_output après VitrineTest."""
    v = dossier / "sorties" / "debugAndroidTest" / "connected" / "emulateur-5554 - 17" / "vitrine"
    v.mkdir(parents=True)
    for e in V.ECRANS:
        for t in ("clair", "sombre"):
            (v / f"{e}-{t}-fr.png").write_bytes(png(largeur, hauteur, (240, 240, 240) if t == "clair" else (20, 20, 20)))
    (v / "inconnu-clair-fr.png").write_bytes(png(10, 10))       # écran hors liste : ignoré
    (v / "parcours.json").write_text(json.dumps({"filme": video, "etapes": [
        {"ecran": e, "debut_ms": 2000 + i * 4000, "fin_ms": 2000 + i * 4000 + 3900, "fr": f"Étape {i} <fr> & co", "en": f"Step {i}"}
        for i, e in enumerate(V.ECRANS)]}), encoding="utf-8")
    return dossier / "sorties"


def video_de_test(f: pathlib.Path, secondes=6, son=False) -> None:
    args = ["ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", f"testsrc=size=1080x2400:rate=30:duration={secondes}"]
    if son:
        args += ["-f", "lavfi", "-i", f"sine=duration={secondes}", "-c:a", "aac"]
    subprocess.run(args + ["-c:v", "libx264", "-pix_fmt", "yuv420p", str(f)], check=True)


class VitrineTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    # --------------------------------------------------------------- SI-54 : le test Android et le script d'accord
    def test_si54_ecrans_du_test_android_et_du_script(self):
        ecrans = re.search(r"val ECRANS = listOf\(([^)]*)\)", KOTLIN).group(1)
        self.assertEqual(re.findall(r'"([a-z-]+)"', ecrans), list(V.ECRANS))
        parcours = re.findall(r'Triple\(\s*"([a-z-]+)"', KOTLIN)
        self.assertEqual(sorted(parcours), sorted(V.ECRANS))  # le film passe par chaque écran capturé
        # « reglages » touche la tuile du panneau « Plus » ouvert à l'étape d'avant ; « tous-les-reseaux »
        # cherche dans la page Réglages : l'ordre compte, dans le parcours comme dans les captures.
        for ordre in (parcours, list(V.ECRANS)):
            self.assertEqual(ordre.index("reglages"), ordre.index("plus") + 1)
            self.assertEqual(ordre.index("tous-les-reseaux"), ordre.index("reglages") + 1)
        self.assertIn("uiAutomation.takeScreenshot()", KOTLIN)    # le panneau « Plus » est une fenêtre à part
        self.assertIn("--size 720x1600", KOTLIN)
        # Clair et sombre, fichiers nommés comme vitrine.py les attend.
        self.assertIn('captures("light", "clair")', KOTLIN)
        self.assertIn('captures("dark", "sombre")', KOTLIN)
        self.assertIn('"vitrine/$nom.png"', KOTLIN)
        self.assertIn('capturer("$nom-$suffixe-fr")', KOTLIN)
        for e in V.ECRANS:
            self.assertRegex(KOTLIN, rf'"{e}" ->')

    def test_si54_robot_mensuel_sur_api_37_sans_publier_depuis_une_pr(self):
        wf = (DEPOT / ".github/workflows/vitrine.yml").read_text(encoding="utf-8")
        self.assertIn("cron: '17 4 1 * *'", wf)
        self.assertIn("vitrine-emulateur.sh", wf)
        self.assertIn("image-emulateur.sh 37 default", wf)
        # Seul le job « garder » écrit, et jamais depuis une PR ; « preparer » n'a que la lecture.
        garder = wf[wf.index("  garder:"):wf.index("  pages:")]
        self.assertIn("if: github.event_name != 'pull_request' && github.ref == 'refs/heads/main'", garder)
        self.assertIn("contents: write", garder)
        self.assertNotIn("contents: write", wf[:wf.index("  garder:")])
        self.assertIn("needs: garder", wf)
        # Publiée même appelée par cron : la tête de la branche tableaux entre dans l'état comparé.
        pt = (DEPOT / ".github/workflows/publier-tableaux.yml").read_text(encoding="utf-8")
        self.assertIn("refs/heads/tableaux || echo", pt)
        self.assertIn("publier-tableaux.sh vitrine", wf)
        self.assertIn("uses: ./.github/workflows/publier-tableaux.yml", wf)
        sh = (DEPOT / ".github/scripts/vitrine-emulateur.sh").read_text(encoding="utf-8")
        self.assertIn("class=fr.lillite.partage.VitrineTest", sh)
        self.assertIn("vitrineVideo=1", sh)
        self.assertIn("airplane-mode enable", sh)
        self.assertIn("adb pull /data/local/tmp/vitrine.mp4", sh)
        self.assertIn('VIDEO = "/data/local/tmp/vitrine.mp4"', KOTLIN)
        pub = (DEPOT / ".github/scripts/publier-tableaux.sh").read_text(encoding="utf-8")
        self.assertIn("interop|performances|reproductible|vitrine", pub)
        self.assertIn('vitrine.py" verifier --dossier', pub)

    def test_si54_preparer_sans_video(self):
        m = V.preparer(sorties_de_test(self.tmp), None, self.tmp / "vitrine")
        self.assertEqual(len(m["captures"]), 2 * len(V.ECRANS))
        self.assertIsNone(m["video"])
        c = next(c for c in m["captures"] if c["ecran"] == "accueil" and c["theme"] == "sombre")
        self.assertEqual(c["fichier"], "captures/accueil-sombre-fr.png")
        self.assertIn("thème sombre", c["alt"]["fr"])
        self.assertIn("dark theme", c["alt"]["en"])
        self.assertEqual(V.verifier(self.tmp / "vitrine"), [])
        self.assertFalse((self.tmp / "vitrine" / "captures" / "inconnu-clair-fr.png").exists())
        self.assertEqual(V.main(["verifier", "--dossier", str(self.tmp / "vitrine")]), 0)

    def test_si54_aucune_capture_est_une_erreur(self):
        (self.tmp / "vide").mkdir()
        self.assertEqual(V.main(["preparer", "--captures", str(self.tmp / "vide"), "--sortie", str(self.tmp / "v")]), 1)

    @unittest.skipUnless(AVEC_FFMPEG, "ffmpeg absent")
    def test_si54_captures_reduites(self):
        V.preparer(sorties_de_test(self.tmp, 1080, 2400), None, self.tmp / "vitrine")
        dims = V.taille_png((self.tmp / "vitrine/captures/accueil-clair-fr.png").read_bytes())
        self.assertEqual(dims, (540, 1200))
        self.assertEqual(V.verifier(self.tmp / "vitrine"), [])

    # --------------------------------------------------------------- SI-55 : poids et format
    def test_si55_refus_de_poids_et_de_format(self):
        V.preparer(sorties_de_test(self.tmp), None, self.tmp / "vitrine")
        d = self.tmp / "vitrine"
        (d / "captures/accueil-clair-fr.png").write_bytes(b"pas un png")
        (d / "captures/recherche-clair-fr.png").write_bytes(png(1080, 100))
        (d / "captures/flux-clair-fr.png").write_bytes(png(540, 100) + b"\0" * V.IMAGE_MAX)
        (d / "script.js").write_text("alert(1)")
        m = json.loads((d / "manifest.json").read_text())
        m["captures"][3]["alt"] = {"fr": "x"}
        (d / "manifest.json").write_text(json.dumps(m))
        e = " ; ".join(V.verifier(d))
        for attendu in ("accueil-clair-fr.png n'est pas un PNG", "1080 pixels de large", "octets (au plus", "fichier inattendu : script.js",
                        "texte alternatif FR ou EN manquant"):
            self.assertIn(attendu, e)

    def test_si55_refus_video(self):
        V.preparer(sorties_de_test(self.tmp), None, self.tmp / "vitrine")
        d = self.tmp / "vitrine"
        m = json.loads((d / "manifest.json").read_text())
        m["video"] = {"fichier": "vitrine.mp4", "affiche": "affiche.jpg", "sous_titres": {"fr": "sous-titres.fr.vtt", "en": "sous-titres.en.vtt"}}
        (d / "manifest.json").write_text(json.dumps(m))
        (d / "vitrine.mp4").write_bytes(b"\0\0\0\x20webm" + b"\0" * (V.VIDEO_MAX + 1))
        (d / "affiche.jpg").write_bytes(b"GIF89a")
        (d / "sous-titres.fr.vtt").write_text("pas du webvtt")
        sonde = lambda f: {"codec": "vp9", "son": True, "duree": 600.0}  # noqa: E731
        e = " ; ".join(V.verifier(d, sonde))
        for attendu in ("pas au format MP4", "vidéo : ", "codec vp9", "piste son", "durée 600.0", "image d'attente",
                        "sous-titres fr", "sous-titres en"):
            self.assertIn(attendu, e)

    def test_si55_manifeste_ne_designe_que_des_fichiers_permis(self):
        V.preparer(sorties_de_test(self.tmp), None, self.tmp / "vitrine")
        d = self.tmp / "vitrine"
        m = json.loads((d / "manifest.json").read_text())
        m["captures"][0]["fichier"] = "../../secret.png"
        m["captures"][1]["largeur"] = "540\" onerror=\"x"
        m["video"] = {"fichier": "vitrine.mp4", "affiche": "../a.jpg", "sous_titres": {"fr": "x.vtt"}}
        (d / "manifest.json").write_text(json.dumps(m))
        e = " ; ".join(V.verifier(d))
        self.assertEqual(e.count("capture mal décrite"), 2)
        self.assertIn("vidéo mal décrite", e)

    def test_si55_sous_titres_webvtt(self):
        t = V.vtt([{"debut_ms": 2000, "fin_ms": 5900, "fr": "Accueil <b> & débits", "en": "Home"},
                   {"debut_ms": 6000, "fin_ms": 6000, "fr": "vide", "en": "x"},       # durée nulle : ignorée
                   {"debut_ms": 3_725_004, "fin_ms": 3_726_000, "fr": "tard", "en": "late"}], "fr")
        self.assertTrue(t.startswith("WEBVTT\n\n1\n00:00:02.000 --> 00:00:05.900\nAccueil &lt;b&gt; &amp; débits\n"))
        self.assertIn("2\n01:02:05.004 --> 01:02:06.000\ntard", t)
        self.assertNotIn("vide", t)

    @unittest.skipUnless(AVEC_FFMPEG, "ffmpeg absent")
    def test_si55_video_compressee_muette_h264_avec_affiche_et_sous_titres(self):
        brut = self.tmp / "brut.mp4"
        video_de_test(brut, son=True)
        m = V.preparer(sorties_de_test(self.tmp, video=True), brut, self.tmp / "vitrine")
        d = self.tmp / "vitrine"
        self.assertIsNotNone(m["video"])
        info = V.sonder(d / "vitrine.mp4")
        self.assertEqual(info["codec"], "h264")
        self.assertFalse(info["son"])
        self.assertEqual(info["largeur"], 480)
        # La vidéo brute (6 s) s'arrête avant la fin du parcours (33,9 s) : la dernière image est
        # prolongée jusqu'à la fin de la dernière étape, pour que son sous-titre reste à l'écran.
        self.assertAlmostEqual(info["duree"], 33.9, delta=0.2)
        self.assertLessEqual((d / "vitrine.mp4").stat().st_size, V.VIDEO_MAX)
        self.assertTrue(V.est_jpeg((d / "affiche.jpg").read_bytes()))
        self.assertIn("Étape 0 &lt;fr&gt; &amp; co", (d / "sous-titres.fr.vtt").read_text())
        self.assertIn("Step 7", (d / "sous-titres.en.vtt").read_text())
        self.assertEqual(V.verifier(d), [])
        # faststart : l'index (moov) est avant les données (mdat), la lecture commence tout de suite.
        octets = (d / "vitrine.mp4").read_bytes()
        self.assertLess(octets.find(b"moov"), octets.find(b"mdat"))

    def test_si55_durees_illisibles_du_parcours(self):
        self.assertEqual([V.ms(x) for x in (1500, "2000", None, "", "abc", [1], 3.9)], [1500, 2000, 0, 0, 0, 0, 3])
        t = V.vtt([{"debut_ms": "x", "fin_ms": 900, "fr": "a"}, {"debut_ms": 1000, "fin_ms": None, "fr": "b"}], "fr")
        self.assertIn("00:00:00.000 --> 00:00:00.900\na", t)
        self.assertNotIn("\nb", t)

    def test_si55_sans_parcours_pas_de_video(self):
        s = sorties_de_test(self.tmp)
        next(s.rglob("parcours.json")).unlink()
        f = self.tmp / "brut.mp4"
        f.write_bytes(b"\0\0\0\x18ftypisom")
        self.assertIsNone(V.preparer(s, f, self.tmp / "vitrine")["video"])


class SiteVitrineTest(unittest.TestCase):
    """SI-15, SI-16, SI-36 : la galerie, la vidéo et le guide illustré du site."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = pathlib.Path(tempfile.mkdtemp())
        racine = cls.tmp / "depot"
        shutil.copytree(DEPOT / "site", racine / "site")
        # La vraie documentation : le guide renvoie vers d'autres documents, tous contrôlés.
        shutil.copytree(DEPOT / "docs", racine / "docs")
        it = racine / ".github" / "ISSUE_TEMPLATE"
        it.mkdir(parents=True)
        for f in ("1-plantage.yml", "2-bug.yml", "3-idee.yml", "config.yml"):
            (it / f).write_text("name: x\n", encoding="utf-8")
        donnees = cls.tmp / "donnees"
        donnees.mkdir()
        brut = None
        if AVEC_FFMPEG:
            brut = cls.tmp / "brut.mp4"
            video_de_test(brut)
        V.preparer(sorties_de_test(cls.tmp, video=bool(brut)), brut, donnees / "vitrine")
        cls.sortie = cls.tmp / "_site"
        TAB.main(["site", "--donnees", str(donnees), "--sortie", str(cls.sortie)])
        site = S.Site(racine, cls.sortie, "Lillite/Partage-P2P-Android", S.ADRESSE_DEFAUT, donnees, [], [], {})
        site.tout()
        cls.erreurs = S.verifier(cls.sortie, site.pages)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def lire(self, chemin):
        return (self.sortie / chemin).read_text(encoding="utf-8")

    def test_si15_galerie_clair_et_sombre_agrandissable_avec_textes_alternatifs(self):
        page = self.lire("index.html")
        self.assertIn("galerie-vitrine", page)
        self.assertEqual(page.count("<div class=\"paire\">"), len(V.ECRANS))
        for e in V.ECRANS:
            for t in ("clair", "sombre"):
                lien = f"assets/vitrine/captures/{e}-{t}-fr.png"
                self.assertIn(f"<a href=\"{lien}\"><img src=\"{lien}\"", page)
                self.assertTrue((self.sortie / lien).is_file())
        self.assertIn("alt=\"Accueil : état des réseaux, transferts et débits (thème sombre)\"", page)
        en = self.lire("en/index.html")
        self.assertIn("alt=\"Home: network state, transfers and speeds (dark theme)\"", en)
        self.assertIn("../assets/vitrine/captures/accueil-clair-fr.png", en)
        self.assertIn("interface is in French for now", en)
        self.assertIn("loading=\"lazy\"", page)

    def test_si15_si16_pages_valides(self):
        self.assertEqual(self.erreurs, [])

    @unittest.skipUnless(AVEC_FFMPEG, "ffmpeg absent")
    def test_si16_video_sans_lecture_auto_avec_affiche_et_sous_titres(self):
        page = self.lire("index.html")
        video = re.search(r"<video[^>]*>", page).group(0)
        self.assertIn("controls", video)
        self.assertIn("preload=\"none\"", video)
        self.assertIn("poster=\"assets/vitrine/affiche.jpg\"", video)
        self.assertNotIn("autoplay", page)
        self.assertIn("<source src=\"assets/vitrine/vitrine.mp4\" type=\"video/mp4\">", page)
        self.assertIn("<track kind=\"subtitles\" srclang=\"fr\" label=\"Français\" src=\"assets/vitrine/sous-titres.fr.vtt\" default>", page)
        self.assertIn("<track kind=\"subtitles\" srclang=\"en\" label=\"English\" src=\"assets/vitrine/sous-titres.en.vtt\">", page)
        en = self.lire("en/index.html")
        self.assertIn("srclang=\"en\" label=\"English\" src=\"../assets/vitrine/sous-titres.en.vtt\" default>", en)
        for f in ("vitrine.mp4", "affiche.jpg", "sous-titres.fr.vtt", "sous-titres.en.vtt"):
            self.assertTrue((self.sortie / "assets/vitrine" / f).is_file())
        self.assertFalse((self.sortie / "assets/vitrine/manifest.json").exists())

    def test_si36_guide_illustre_chaque_image_existe(self):
        for chemin in ("docs/DEMARRER.html", "en/docs/DEMARRER.html"):
            page = self.lire(chemin)
            self.assertEqual(page.count("<figure class=\"illustration\">"), len(S.GUIDE_ILLUSTRATIONS), chemin)
            for src in re.findall(r"<figure class=\"illustration\"><a href=\"[^\"]+\"><img src=\"([^\"]+)\"", page):
                self.assertTrue((self.sortie / pathlib.Path(chemin).parent / src).resolve().is_file(), src)
        fr = self.lire("docs/DEMARRER.html")
        self.assertRegex(fr, r"<h2 id=\"2-premier-lancement\">.*?</h2><figure class=\"illustration\"><a href=\"../assets/vitrine/captures/accueil-clair-fr.png\">")
        self.assertIn("en sombre</a>", fr)
        self.assertIn("dark theme</a>", self.lire("en/docs/DEMARRER.html"))

    def test_si16_image_d_attente_absente_signalee(self):
        page = self.sortie / "essai-affiche.html"
        page.write_text("<video poster=\"assets/vitrine/absente.jpg\"></video>", encoding="utf-8")
        try:
            self.assertTrue(any("absente.jpg" in e for e in S.verifier(self.sortie)))
        finally:
            page.unlink()

    def test_si36_sections_du_guide_et_captures_d_accord(self):
        self.assertTrue(set(S.GUIDE_ILLUSTRATIONS.values()) <= set(V.ECRANS))
        for f in ("DEMARRER.md", "DEMARRER.en.md"):
            numeros = re.findall(r"(?m)^## (\d+)\. ", (DEPOT / "docs" / f).read_text(encoding="utf-8"))
            self.assertTrue(set(S.GUIDE_ILLUSTRATIONS) <= set(numeros), f)

    def test_si54_vitrine_non_conforme_ignoree(self):
        tmp = pathlib.Path(tempfile.mkdtemp())
        try:
            donnees = tmp / "donnees"
            V.preparer(sorties_de_test(tmp), None, donnees / "vitrine")
            (donnees / "vitrine" / "captures" / "accueil-clair-fr.png").write_bytes(b"pas un png")
            sortie = tmp / "_site"
            racine = self.sortie.parent / "depot"
            site = S.Site(racine, sortie, "Lillite/Partage-P2P-Android", S.ADRESSE_DEFAUT, donnees, [], [], {})
            site.tout()
            self.assertIsNone(site.vitrine)
            self.assertNotIn("galerie-vitrine", (sortie / "index.html").read_text(encoding="utf-8"))
            self.assertFalse((sortie / "assets" / "vitrine").exists())
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
