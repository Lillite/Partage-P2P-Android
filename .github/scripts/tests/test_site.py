"""Tests du site du projet (cahier SI, lot 1) : un test par ligne du cahier.

Lancer : python3 -m unittest discover -v -s .github/scripts/tests -p test_site.py
"""
import importlib.util
import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ICI = pathlib.Path(__file__).resolve().parent
SCRIPTS = ICI.parent
DEPOT = SCRIPTS.parent.parent


def charger(nom, fichier):
    spec = importlib.util.spec_from_file_location(nom, SCRIPTS / fichier)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


S = charger("site_projet", "site.py")
MD = charger("markdown_site", "markdown_site.py")
TAB = charger("tableaux", "tableaux.py")
CONF = charger("verifier_confidentialite", "verifier-confidentialite.py")

EMPREINTE = "ab" * 32
RELEASES = [
    {"tag_name": "v1.0.0-alpha1-build.01223", "name": "Partage P2P 1.0.0-alpha1 (build 1223)", "prerelease": True,
     "published_at": "2026-12-16T05:47:08Z", "html_url": "https://github.com/Lillite/Partage-P2P-Android/releases/tag/v1.0.0-alpha1-build.01223",
     "body": "<!-- notes-completes:debut -->\n## Nouveautés\n- Une **nouvelle** page\n\n## What's new\n- A new page\n",
     "assets": [
         # PF-A15 : l'APK de débogage publié à côté, rangé en premier exprès (jamais recommandé)
         {"name": "PartageP2P-v1.0.0-alpha1-build.01223-arm64-v8a-debug.apk", "size": 150000000, "digest": "sha256:" + "4" * 64,
          "browser_download_url": "https://example.invalid/debug.apk"},
         {"name": "PartageP2P-v1.0.0-alpha1-build.01223-arm64-v8a.apk", "size": 127028540, "digest": "sha256:" + "1" * 64,
          "browser_download_url": "https://github.com/Lillite/Partage-P2P-Android/releases/download/v1.0.0-alpha1-build.01223/PartageP2P-v1.0.0-alpha1-build.01223-arm64-v8a.apk"},
         {"name": "PartageP2P-v1.0.0-alpha1-build.01223-universal.apk", "size": 181763356, "digest": "sha256:" + "2" * 64,
          "browser_download_url": "https://example.invalid/universal.apk"},
         {"name": "PartageP2P-v1.0.0-alpha1-build.01223-sbom.cdx.json", "size": 326118, "digest": "sha256:" + "3" * 64,
          "browser_download_url": "https://example.invalid/sbom.json"},
     ]},
    {"tag_name": "v1.0.0-alpha1-build.01205", "name": "Partage P2P 1.0.0-alpha1 (build 1205)", "prerelease": True,
     "published_at": "2026-12-15T05:00:00Z", "html_url": "https://github.com/Lillite/Partage-P2P-Android/releases/tag/v1.0.0-alpha1-build.01205",
     "body": "## Nouveautés\n- Avant\n", "assets": []},
    {"tag_name": "brouillon", "draft": True, "assets": []},
]
PULLS = [
    {"number": 160, "title": "Connexion lot 6f", "draft": True, "html_url": "https://github.com/Lillite/Partage-P2P-Android/pull/160", "user": {"login": "un-fil"},
     "head": {"repo": {"full_name": "Lillite/Partage-P2P-Android"}}},
    {"number": 149, "title": "Bump wire", "draft": False, "html_url": "https://github.com/Lillite/Partage-P2P-Android/pull/149", "user": {"login": "dependabot[bot]"},
     "head": {"repo": {"full_name": "Lillite/Partage-P2P-Android"}}},
    # PR d'un fork : jamais publiée (titre libre d'un inconnu, qui bloquerait la publication).
    {"number": 150, "title": "Titre externe libre", "draft": False, "html_url": "https://github.com/Lillite/Partage-P2P-Android/pull/150",
     "user": {"login": "inconnu"}, "head": {"repo": {"full_name": "inconnu/Partage-P2P-Android"}}},
]


def faux_depot(dossier: pathlib.Path, funding: bool = False) -> pathlib.Path:
    """Dépôt minimal : les vrais textes du site, quelques documents, formulaires, scripts."""
    r = dossier / "depot"
    shutil.copytree(DEPOT / "site", r / "site")
    d = r / "docs"
    (d / "adr").mkdir(parents=True)
    (d / "versions").mkdir()
    (d / "FONCTIONS.md").write_text("# Fonctions\n\n*English version: [FONCTIONS.en.md](FONCTIONS.en.md).*\n\n## Onglets\n\n| A | B |\n|---|---|\n| x | y |\n", encoding="utf-8")
    (d / "FONCTIONS.en.md").write_text("# Features\n\n*Version française : [FONCTIONS.md](FONCTIONS.md).*\n\n## Tabs\n", encoding="utf-8")
    lignes = "\n".join(f"| ED-{i} | Fonction {i} | Cahier | — | — | — | — | net-ed2k | — | Réimplémentation | Fait, PR 1 |" for i in range(1, 31))
    (d / "ORIGINES.md").write_text("# Origines\n\n## Résumé\n\n| Famille | Source |\n|---|---|\n| [ED](#ed) | Cahier |\n\n## ED\n\n"
                                   "| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |\n"
                                   "|---|---|---|---|---|---|---|---|---|---|---|\n" + lignes + "\n\n## Tenir ce document à jour\n\nTexte.\n", encoding="utf-8")
    (d / "REPRODUCTIBLE.md").write_text(f"# Reproductible\n\n- `AllowedAPKSigningKeys: {EMPREINTE}`\n\nVoir [la décision](adr/README.md) et [le code](../app/Updater.kt).\n", encoding="utf-8")
    (d / "REPRODUCTIBLE.en.md").write_text("# Reproducible\n\nSee [ADR](adr/README.md).\n", encoding="utf-8")
    (d / "adr" / "README.md").write_text("# Décisions\n\n- [Retour](../REPRODUCTIBLE.md#reproductible)\n", encoding="utf-8")
    (d / "INTERDITS.md").write_text("# Interdits / Forbidden\n\nTexte bilingue.\n", encoding="utf-8")
    (d / "versions" / "v0.1.0.md").write_text("---\ntitre: première version\n---\n## Nouveautés\n- Tout\n", encoding="utf-8")
    (d / "README.md").write_text("# Documentation\n\n- [Fonctions](FONCTIONS.md)\n- [ADR](adr/)\n", encoding="utf-8")
    (d / "README.en.md").write_text("# Documentation\n\n- [Features](FONCTIONS.en.md)\n", encoding="utf-8")
    (d / "DEMARRER.md").write_text("# Démarrer\n\nInstaller.\n", encoding="utf-8")
    for nom in ("SECURITE", "CONTRIBUER", "ROBOTS", "COMMUNAUTE"):
        (d / f"{nom}.md").write_text(f"# {nom}\n\nTexte.\n", encoding="utf-8")
        (d / f"{nom}.en.md").write_text(f"# {nom}\n\nText.\n", encoding="utf-8")
    (d / "DEMARRER.en.md").write_text("# Getting started\n\nInstall.\n", encoding="utf-8")
    it = r / ".github" / "ISSUE_TEMPLATE"
    it.mkdir(parents=True)
    for f in ("1-plantage.yml", "2-bug.yml", "3-idee.yml", "9-nouveau.yml", "config.yml"):
        (it / f).write_text("name: x\n", encoding="utf-8")
    if funding:
        (r / ".github" / "FUNDING.yml").write_text("github: [un-compte]\nliberapay: un-compte\ncustom: [\"https://exemple.org/don\"]\n", encoding="utf-8")
    (r / "app").mkdir()
    (r / "app" / "Updater.kt").write_text("// code\n", encoding="utf-8")
    return r


def donnees_tableaux(dossier: pathlib.Path) -> pathlib.Path:
    d = dossier / "donnees"
    (d / "interop").mkdir(parents=True)
    (d / "reproductible").mkdir()
    nuits = []
    for k, (ok, ko) in enumerate([(8, 2), (9, 1), (10, 0)]):
        cases = [{"reseau": "eD2k", "client": "aMule", "scenario": f"s{i}", "libelle": f"S{i}", "statut": "reussi"} for i in range(ok)]
        cases += [{"reseau": "eD2k", "client": "aMule", "scenario": f"e{i}", "libelle": f"E{i}", "statut": "echec"} for i in range(ko)]
        nuits.append({"date": f"2026-12-1{k}T00:41:00+00:00", "cases": cases, "commit": "abc", "versions": {"aMule": "2.3.3"}})
    (d / "interop" / "historique.jsonl").write_text("\n".join(json.dumps(n) for n in nuits) + "\n", encoding="utf-8")
    (d / "interop" / "derniers.json").write_text(json.dumps(nuits[-1]), encoding="utf-8")
    (d / "reproductible" / "historique.jsonl").write_text(json.dumps({"mode": "release", "tag": "v1.0.0-alpha1-build.01223", "reproductible": True, "fichiers": [{"nom": "a.apk", "identique": True}]}) + "\n", encoding="utf-8")
    return d


def produire(env=None, funding=False, releases=RELEASES, pulls=PULLS):
    tmp = pathlib.Path(tempfile.mkdtemp())
    racine = faux_depot(tmp, funding)
    donnees = donnees_tableaux(tmp)
    sortie = tmp / "_site"
    TAB.main(["site", "--donnees", str(donnees), "--sortie", str(sortie)])
    site = S.Site(racine, sortie, "Lillite/Partage-P2P-Android", S.ADRESSE_DEFAUT, donnees, releases, pulls, env or {})
    site.tout()
    S.ajouter_navigation_tableaux(sortie)
    return site, sortie


class SiteTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.site, cls.sortie = produire()
        cls.env_complet = {"SITE_GISCUS_REPO_ID": "R_kgDOabc", "SITE_GISCUS_CATEGORIE_ID": "DIC_kwDOabc", "SITE_GISCUS_CATEGORIE": "Commentaires du site",
                           "SITE_DISCORD_INVITATION": "https://discord.gg/abcDEF12", "SITE_DISCORD_ID": "123456789012345678"}
        cls.site2, cls.sortie2 = produire(cls.env_complet, funding=True)

    def lire(self, chemin, sortie=None):
        return ((sortie or self.sortie) / chemin).read_text(encoding="utf-8")

    # ------------------------------------------------------------------ socle
    def test_si1_generateur_de_bout_en_bout(self):
        self.assertEqual(S.verifier(self.sortie, self.site.pages), [])
        self.assertEqual(S.verifier(self.sortie2, self.site2.pages), [])
        for p in ("index.html", "telecharger.html", "fonctions.html", "preuves.html", "documentation.html", "communaute.html",
                  "feuille-de-route.html", "faq.html", "comparatif.html", "versions.html", "nouveautes.html", "vie-privee.html", "404.html"):
            self.assertTrue((self.sortie / p).is_file(), p)
            self.assertTrue((self.sortie / "en" / p).is_file(), p)
        # Ligne de commande réelle sur le vrai dépôt (aucune dépendance, aucune erreur)
        # Même chaîne que publier-tableaux.yml : tableaux.py site, puis site.py.
        with tempfile.TemporaryDirectory() as t, tempfile.TemporaryDirectory() as vide:
            r = subprocess.run([sys.executable, "-I", str(SCRIPTS / "tableaux.py"), "site", "--donnees", vide, "--sortie", t,
                                "--depot", "Lillite/Partage-P2P-Android"], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run([sys.executable, "-I", str(SCRIPTS / "site.py"), "--sortie", t, "--verifier"], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_si2_navigation_complete_partout(self):
        for chemin in self.site.pages:
            texte = self.lire(chemin)
            for _, fr, en, _ in S.NAV:
                self.assertIn(">" + (en if chemin.startswith("en/") else fr).replace("'", "&#x27;") + "</a>", texte, chemin)
            self.assertIn("class=\"evitement\" href=\"#contenu\"", texte)
            self.assertIn("<footer class=\"pied\">", texte)
            self.assertIn("vie-privee.html", texte)

    def test_si3_francais_et_anglais_apparies(self):
        for chemin in self.site.pages:
            texte = self.lire(chemin)
            lang = "en" if chemin.startswith("en/") else "fr"
            self.assertIn(f"<html lang=\"{lang}\">", texte)
            autre = chemin[3:] if lang == "en" else "en/" + chemin
            self.assertTrue((self.sortie / autre).is_file(), autre)
            if not chemin.endswith("404.html"):
                self.assertIn(f"hreflang=\"{'fr' if lang == 'en' else 'en'}\"", texte)

    def test_si4_clair_sombre_et_bascule_sans_cookie(self):
        css = (DEPOT / "site" / "site.css").read_text(encoding="utf-8")
        js = (DEPOT / "site" / "site.js").read_text(encoding="utf-8")
        self.assertIn("prefers-color-scheme:dark", css)
        self.assertIn(":root[data-theme=dark]", css)
        self.assertIn(":root:not([data-theme=light])", css)
        self.assertIn("localStorage", js)
        self.assertNotIn("document.cookie", js)
        self.assertIn("class=\"theme\" hidden", self.lire("index.html"))  # sans JavaScript, le bouton reste caché

    def test_si5_csp_identique_partout(self):
        for chemin in self.site.pages:
            self.assertIn(f"content=\"{S.CSP}\"", self.lire(chemin))
        self.assertIn("object-src 'none'", S.CSP)
        self.assertIn("form-action 'none'", S.CSP)
        sources = re.findall(r"https://[\w.]+", S.CSP)
        self.assertEqual(set(sources), {"https://giscus.app", "https://discord.com"})

    def test_si6_aucune_ressource_externe_sans_clic(self):
        for chemin in self.site2.pages:
            texte = self.lire(chemin, self.sortie2)
            self.assertNotRegex(texte, r"<(script|img|iframe|link)\b[^>]*(src|href)=\"https?://(?!lillite\.github\.io)")
            self.assertNotIn("giscus.app/client.js", texte)
        js = (DEPOT / "site" / "site.js").read_text(encoding="utf-8")
        self.assertNotIn("cookie", js.replace("Aucun cookie", ""))
        self.assertIn("{ once: true }", js)
        # une page qui charge une image externe est refusée
        f = self.sortie / "piege.html"
        f.write_text(f"<html><head><meta content=\"{S.CSP}\"></head><body><h1>x</h1><img src=\"https://traceur.example/p.gif\" alt=\"\"></body></html>", encoding="utf-8")
        try:
            self.assertTrue(any("SI-6" in e for e in S.verifier(self.sortie, ["piege.html"])))
        finally:
            f.unlink()

    def test_si7_accessibilite_et_contrastes(self):
        for chemin in self.site.pages:
            texte = self.lire(chemin)
            self.assertIn("<h1", texte, chemin)
            for img in re.findall(r"<img\b[^>]*>", texte):
                self.assertIn(" alt=", img, chemin)
            self.assertIn("<main id=\"contenu\"", texte)
        css = (DEPOT / "site" / "site.css").read_text(encoding="utf-8")
        self.assertIn("prefers-reduced-motion", css)
        self.assertIn(":focus-visible", css)

        def variables(bloc):
            out = {}
            for nom, h in re.findall(r"--([\w-]+):#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})\b", bloc):
                out[nom] = "#" + (h if len(h) == 6 else "".join(c * 2 for c in h))
            return out
        clair = variables(css.split(":root[data-theme=dark]")[0])
        sombre = variables(css.split(":root[data-theme=dark]{")[1].split("}")[0])

        def lum(h):
            c = [int(h[i:i + 2], 16) / 255 for i in (1, 3, 5)]
            c = [x / 12.92 if x <= 0.03928 else ((x + 0.055) / 1.055) ** 2.4 for x in c]
            return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]

        def contraste(a, b):
            la, lb = sorted((lum(a), lum(b)), reverse=True)
            return (la + 0.05) / (lb + 0.05)
        for nom, v in (("clair", clair), ("sombre", sombre)):
            for avant, fond in (("encre", "fond"), ("encre", "surface"), ("encre2", "fond"), ("encre2", "surface"), ("encre2", "surface2"),
                                ("accent", "surface"), ("accent", "fond"), ("accent-encre", "accent"), ("vert", "surface"), ("orange", "surface2")):
                self.assertGreaterEqual(contraste(v[avant], v[fond]), 4.5, f"{nom} : {avant} sur {fond}")
        # bandeau d'accueil (mêmes couleurs dans les deux thèmes)
        self.assertGreaterEqual(contraste("#0e1726", "#6ee7a0"), 4.5)
        self.assertGreaterEqual(contraste("#c9d5e8", "#1f3352"), 4.5)
        self.assertGreaterEqual(contraste("#a9b6cc", "#1f3352"), 4.5)

    def test_si8_partage_et_moteurs_de_recherche(self):
        t = self.lire("index.html")
        for balise in ("<meta name=\"description\"", "og:title", "og:image", "twitter:card", "rel=\"canonical\"", "rel=\"icon\""):
            self.assertIn(balise, t)
        self.assertTrue((self.sortie / "assets" / "apercu.png").is_file())
        plan = ET.parse(self.sortie / "sitemap.xml").getroot()
        locs = {e.text for e in plan.iter("{http://www.sitemaps.org/schemas/sitemap/0.9}loc")}
        for chemin in self.site.pages:
            if not chemin.endswith("404.html"):
                self.assertIn(S.ADRESSE_DEFAUT + chemin, locs)
        self.assertIn(S.ADRESSE_DEFAUT + "interop/index.html", locs)
        self.assertIn("Sitemap: " + S.ADRESSE_DEFAUT + "sitemap.xml", self.lire("robots.txt"))

    def test_si9_page_404_bilingue_en_chemins_absolus(self):
        for chemin in ("404.html", "en/404.html"):
            t = self.lire(chemin)
            self.assertIn("/Partage-P2P-Android/assets/site.css", t)
            self.assertNotRegex(t, r'href="(?!https?:|/|#)')
        self.assertIn("Page introuvable", self.lire("404.html"))
        # Pages ne sert que /404.html : la racine porte aussi l'anglais, liens vers en/.
        self.assertIn("<section lang=\"en\"><h2>Page not found</h2>", self.lire("404.html"))
        self.assertIn("href=\"/Partage-P2P-Android/en/index.html\"", self.lire("404.html"))
        self.assertIn("Page not found", self.lire("en/404.html"))

    def test_si10_poids_des_pages(self):
        for chemin in self.site.pages:
            if not chemin.startswith(("docs/", "en/docs/")):
                self.assertLess(len(self.lire(chemin).encode()), S.POIDS_MAX, chemin)
        f = self.sortie / "lourde.html"
        f.write_text(f"<html lang=\"fr\"><head><meta content=\"{S.CSP}\"></head><body><h1>x</h1>{'x' * (S.POIDS_MAX + 1)}</body></html>", encoding="utf-8")
        (self.sortie / "en" / "lourde.html").write_text("<h1>x</h1>", encoding="utf-8")
        try:
            self.assertTrue(any("SI-10" in e for e in S.verifier(self.sortie, ["lourde.html"])))
        finally:
            f.unlink()
            (self.sortie / "en" / "lourde.html").unlink()

    # ------------------------------------------------------------------ accueil
    def test_si11_accroche(self):
        c = json.loads((DEPOT / "site" / "contenu.json").read_text(encoding="utf-8"))
        self.assertIn(S.E(c["accroche"]["titre"]["fr"]), self.lire("index.html"))
        self.assertIn(S.E(c["accroche"]["titre"]["en"]), self.lire("en/index.html"))

    def test_si12_bouton_telecharger(self):
        t = self.lire("index.html")
        self.assertIn("PartageP2P-v1.0.0-alpha1-build.01223-arm64-v8a.apk\"", t)
        self.assertIn("pré-version", t)
        self.assertIn("127,0 Mo", t)
        self.assertIn("127.0 MB", self.lire("en/index.html"))

    def test_pf_a15_le_debogage_n_est_jamais_recommande(self):
        self.assertEqual(self.site.recommande(RELEASES[0])["name"], "PartageP2P-v1.0.0-alpha1-build.01223-arm64-v8a.apk")
        t = self.lire("telecharger.html")
        ligne = t.split("arm64-v8a-debug.apk</a>", 1)[1].split("</tr>", 1)[0]
        self.assertIn("version de débogage", ligne)
        self.assertNotIn("conseillé", ligne)
        self.assertIn("debug build", self.lire("en/telecharger.html"))

    def test_si13_chiffres_vivants(self):
        ch = self.site.chiffres()
        self.assertEqual(ch["fonctions"], 30)
        self.assertEqual(ch["interop"], (10, 10))
        self.assertEqual(ch["reproductible"], (True, "v1.0.0-alpha1-build.01223"))
        self.assertEqual(ch["version"][1], "2026-12-16")
        t = self.lire("index.html")
        self.assertIn("<strong>10/10</strong>", t)
        self.assertIn("<strong>30</strong>", t)
        # sans données, aucun chiffre inventé
        vide, sortie = produire(releases=[], pulls=None)
        vide.donnees = None
        self.assertNotIn("interop", vide.chiffres())
        self.assertNotIn("version", vide.chiffres())

    def test_si14_une_carte_par_reseau(self):
        t = self.lire("index.html")
        for res in ("BitTorrent", "eMule (eD2k et Kad)", "I2P", "Recherche unifiée"):
            self.assertIn(f"<h3>{S.E(res)}</h3>", t)
        self.assertIn("<h3>Unified search</h3>", self.lire("en/index.html"))

    def test_si49_site_sans_release_sans_faux_nom_prive(self):
        # API des releases injoignable : la page Télécharger renvoie vers GitHub, avec des mots qui,
        # collés, ne doivent pas former le nom d'un site privé (« file » + « list »).
        _, sortie = produire(releases=[])
        r = subprocess.run([sys.executable, "-I", str(SCRIPTS / "verifier-confidentialite.py"), "--dossier", str(sortie)],
                           capture_output=True, text=True, cwd=str(DEPOT))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_si15_galerie_absente_sans_capture(self):
        self.assertNotIn("class=\"galerie\"", self.lire("index.html"))

    def test_si17_confiance_et_liens_vers_les_preuves(self):
        t = self.lire("index.html")
        for lien in ("docs/ORIGINES.html", "reproductible/index.html", "interop/index.html", "docs/SECURITE.html"):
            self.assertIn(f"href=\"{lien}\"", t)
        self.assertIn("href=\"docs/ORIGINES.html\"", self.lire("en/index.html"))
        self.assertTrue((self.sortie / "en/docs/ORIGINES.html").is_file())

    def test_si17_document_absent_lien_vers_github(self):
        self.assertEqual(self.site.doc("index.html", "fr", "ABSENT"), "https://github.com/Lillite/Partage-P2P-Android/tree/main/docs")
        self.assertEqual(self.site.doc("en/index.html", "en", "SECURITE"), "docs/SECURITE.html")

    def test_si18_appel_a_contribuer(self):
        t = self.lire("index.html")
        self.assertIn("Envie de participer", t)
        self.assertIn("href=\"communaute.html\"", t)

    # ------------------------------------------------------------------ télécharger
    def test_si19_fichiers_tailles_empreintes(self):
        t = self.lire("telecharger.html")
        self.assertIn("1" * 64, t)
        self.assertIn("2" * 64, t)
        self.assertIn("181,8 Mo", t)
        self.assertIn("SBOM", t)

    def test_si20_choix_de_l_apk_et_configuration(self):
        t = self.lire("telecharger.html")
        self.assertIn("presque tous les téléphones récents (conseillé)", t)
        self.assertIn("Android 9 (API 28) ou plus récent", t)
        self.assertIn("Android 9 (API 28) or newer", self.lire("en/telecharger.html"))

    def test_si21_verification_pas_a_pas(self):
        t = self.lire("telecharger.html")
        nom = "PartageP2P-v1.0.0-alpha1-build.01223-arm64-v8a.apk"
        for cmd in (f"sha256sum {nom}", f"shasum -a 256 {nom}", f"certutil -hashfile {nom} SHA256", f"apksigner verify --print-certs {nom}",
                    f"gh attestation verify {nom} --repo Lillite/Partage-P2P-Android", "scripts/verifier-reproductible.sh v1.0.0-alpha1-build.01223"):
            self.assertIn(cmd, t)
        self.assertIn(EMPREINTE, t)  # lue dans docs/REPRODUCTIBLE.md, jamais recopiée à la main

    def test_si22_historique_des_versions(self):
        t = self.lire("versions.html")
        self.assertIn("build 1223", t)
        self.assertIn("build 1205", t)
        self.assertNotIn("brouillon", t)  # les brouillons de release ne sont jamais montrés

    def test_si23_flux_atom_valide(self):
        for chemin in ("versions.xml", "en/versions.xml"):
            racine = ET.parse(self.sortie / chemin).getroot()
            ns = "{http://www.w3.org/2005/Atom}"
            self.assertEqual(racine.tag, ns + "feed")
            entrees = racine.findall(ns + "entry")
            self.assertEqual(len(entrees), 2)
            self.assertIn("<strong>nouvelle</strong>", entrees[0].find(ns + "content").text)
            self.assertNotIn("notes-completes", entrees[0].find(ns + "content").text)
        self.assertIn("application/atom+xml", self.lire("index.html"))

    def test_si24_repli_sans_api(self):
        site, sortie = produire(releases=None, pulls=None)
        t = (sortie / "telecharger.html").read_text(encoding="utf-8")
        self.assertIn("https://github.com/Lillite/Partage-P2P-Android/releases", t)
        self.assertIn("PartageP2P-&lt;version&gt;-arm64-v8a.apk", t)
        self.assertEqual(S.verifier(sortie, site.pages), [])
        self.assertNotIn("Travaux en cours sur GitHub", (sortie / "feuille-de-route.html").read_text(encoding="utf-8"))

    # ------------------------------------------------------------------ fonctions et preuves
    def test_si25_page_fonctions(self):
        t = self.lire("fonctions.html")
        self.assertIn("id=\"onglets\"", t)
        self.assertIn("30 fonctions documentées, dont 30 faites", t)
        self.assertIn("id=\"tabs\"", self.lire("en/fonctions.html"))

    def test_si26_filtre_des_grands_tableaux(self):
        t = self.lire("docs/ORIGINES.html")
        self.assertIn("data-filtre", t)
        self.assertIn("class=\"filtre\" hidden", t)  # sans JavaScript, la liste complète reste
        self.assertEqual(t.count("<tr>"), 33)  # résumé (1 ligne + en-tête) et 30 fonctions + en-tête
        self.assertNotIn("data-filtre", self.lire("docs/DEMARRER.html"))
        self.assertIn("input[data-filtre]", (DEPOT / "site" / "site.js").read_text(encoding="utf-8"))

    def test_si27_documents_de_reference_rendus(self):
        self.assertTrue((self.sortie / "docs" / "ORIGINES.html").is_file())
        self.assertTrue((self.sortie / "en" / "docs" / "ORIGINES.html").is_file())
        self.assertIn(S.t("seulement_fr", "en"), self.lire("en/docs/ORIGINES.html"))

    def test_si28_page_preuves(self):
        t = self.lire("preuves.html")
        for lien in ("interop/index.html", "performances/index.html", "reproductible/index.html", "/security/code-scanning", "scorecard.dev"):
            self.assertIn(lien, t)

    def test_si29_tableaux_gardes_avec_navigation(self):
        t = self.lire("interop/index.html")
        self.assertIn("Interopérabilité", t)
        self.assertIn("href=\"../preuves.html\"", t)
        self.assertIn(S.CSP, t)
        self.assertIn("href=\"../index.html\">Accueil / Home", t)  # navigation d'origine gardée
        for f in ("performances/index.html", "reproductible/index.html"):
            self.assertTrue((self.sortie / f).is_file())
        # La CSP interdit les styles en ligne : le style des tableaux est un fichier lié.
        for f in ("interop/index.html", "performances/index.html", "reproductible/index.html"):
            self.assertNotIn("<style", self.lire(f), f)
            self.assertIn("href=\"../assets/tableaux.css\"", self.lire(f), f)
        self.assertIn("--s1", self.lire("assets/tableaux.css"))
        # deux passages n'ajoutent pas deux fois la navigation
        S.ajouter_navigation_tableaux(self.sortie)
        self.assertEqual(self.lire("interop/index.html").count("../preuves.html"), 1)

    def test_si30_courbe_interop_nuit_par_nuit(self):
        pts = TAB.reussite_par_nuit(TAB.lire_jsonl(pathlib.Path(self.site.donnees) / "interop" / "historique.jsonl"))
        self.assertEqual([round(p[1]) for p in pts], [80, 90, 100])
        t = self.lire("interop/index.html")
        self.assertIn("Réussite nuit par nuit", t)
        self.assertIn("<td>8/10</td>", t)
        self.assertEqual(TAB.svg_reussite([]), "")

    # ------------------------------------------------------------------ documentation
    def test_si31_documentation_en_html_et_liens(self):
        t = self.lire("docs/REPRODUCTIBLE.html")
        self.assertIn("href=\"adr/index.html\"", t)
        self.assertIn("href=\"https://github.com/Lillite/Partage-P2P-Android/blob/main/app/Updater.kt\"", t)
        self.assertIn("href=\"../REPRODUCTIBLE.html#reproductible\"", self.lire("docs/adr/index.html"))
        self.assertIn("href=\"FONCTIONS.html\"", self.lire("en/docs/index.html"))
        self.assertIn("href=\"adr/index.html\"", self.lire("docs/index.html"))
        self.assertIn("première version", self.lire("docs/versions/v0.1.0.html"))
        # convertisseur : chaque élément Markdown utilisé dans docs/
        h = MD.Convertisseur().convertir("# Titre é\n\n## Titre é\n\n**g** *i* `c<d>` ~~b~~ <script>x</script> <br>\n\n- a\n    - b\n1. un\n\n"
                                         "| A | B |\n|:-|-:|\n| `x\\|y` | z |\n\n> cite\n\n```kotlin\nval <x>\n```\n\n---\n\n- [x] fait\n\n"
                                         "<details><summary>Plus</summary>\n\ncorps\n\n</details>\n\n<https://exemple.org> https://exemple.org/b.")
        for attendu in ("<h1 id=\"titre-é\">", "<h2 id=\"titre-é-1\">", "<strong>g</strong>", "<em>i</em>", "<code>c&lt;d&gt;</code>", "<del>b</del>",
                        "&lt;script&gt;", "<br>", "<ul><li>a\n<ul><li>b</li></ul></li></ul>", "<ol><li>un</li></ol>", "class=\"a-right\"",
                        "<code>x|y</code>", "<blockquote>", "<pre><code class=\"langue-kotlin\">val &lt;x&gt;</code></pre>", "<hr>",
                        "type=\"checkbox\" disabled checked", "<details><summary>Plus</summary>", "href=\"https://exemple.org\"", "href=\"https://exemple.org/b\""):
            self.assertIn(attendu, h)
        self.assertEqual(MD.ancre_github("Fonctions écartées"), "fonctions-écartées")

    def test_si31_vrais_documents_ancres_comme_github(self):
        vo = charger("verifier_origines_t", "verifier-origines.py")
        cache = {}
        for f in sorted((DEPOT / "docs").glob("*.md"))[:12]:
            c = MD.Convertisseur()
            c.convertir(f.read_text(encoding="utf-8"))
            self.assertTrue({a for _, _, a in c.titres} <= vo.ancres(str(f), cache) | {""}, f.name)

    def test_si32_index_par_public(self):
        t = self.lire("documentation.html")
        for public in ("Utilisateurs", "Contributeurs", "Experts"):
            self.assertIn(f"<h2>{public}</h2>", t)
        self.assertIn("href=\"docs/DEMARRER.html\"", t)
        self.assertIn("Tous les documents", t)

    def test_si33_voir_la_source_et_modifier(self):
        t = self.lire("docs/DEMARRER.html")
        self.assertIn("https://github.com/Lillite/Partage-P2P-Android/blob/main/docs/DEMARRER.md", t)
        self.assertIn("https://github.com/Lillite/Partage-P2P-Android/edit/main/docs/DEMARRER.md", t)
        self.assertIn("edit/main/docs/DEMARRER.en.md", self.lire("en/docs/DEMARRER.html"))

    def test_si34_recherche_locale(self):
        idx = json.loads(self.lire("recherche.json"))
        self.assertTrue(any(e["u"] == "docs/DEMARRER.html" for e in idx))
        self.assertTrue(any(e["u"].startswith("docs/FONCTIONS.html#onglets") for e in idx))
        for e in idx:
            self.assertTrue((self.sortie / e["u"].split("#")[0]).is_file(), e["u"])
        idx_en = json.loads(self.lire("en/recherche.json"))
        self.assertTrue(all((self.sortie / "en" / e["u"].split("#")[0]).is_file() for e in idx_en))
        self.assertIn("data-index=\"recherche.json\"", self.lire("documentation.html"))
        js = (DEPOT / "site" / "site.js").read_text(encoding="utf-8")
        self.assertIn("fetch(form.getAttribute(\"data-index\"))", js)

    def test_si35_guide_de_demarrage(self):
        for f in ("DEMARRER.md", "DEMARRER.en.md"):
            self.assertTrue((DEPOT / "docs" / f).is_file())
        fr = (DEPOT / "docs" / "DEMARRER.md").read_text(encoding="utf-8")
        for partie in ("Installer", "Premier lancement", "Première recherche", "Premier téléchargement", "eMule", "Réglages utiles", "En cas de problème"):
            self.assertIn(partie, fr)

    # ------------------------------------------------------------------ communauté
    def test_si37_page_communaute(self):
        t = self.lire("communaute.html")
        for x in ("/discussions", "docs/CONTRIBUER.html", "/security/advisories/new", "Tickets ouverts"):
            self.assertIn(x, t)

    def test_si38_giscus_au_clic_seulement_et_si_configure(self):
        self.assertNotIn("charger-commentaires", self.lire("index.html"))
        self.assertNotIn("partage:giscus", self.lire("index.html"))
        t = self.lire("index.html", self.sortie2)
        self.assertIn("class=\"bouton charger-commentaires\" data-terme=\"accueil\" data-langue=\"fr\"", t)
        self.assertIn("R_kgDOabc", t)
        self.assertIn("data-langue=\"en\"", self.lire("en/docs/DEMARRER.html", self.sortie2))
        self.assertIn("data-terme=\"docs/DEMARRER\"", self.lire("en/docs/DEMARRER.html", self.sortie2))
        js = (DEPOT / "site" / "site.js").read_text(encoding="utf-8")
        self.assertIn("\"https://giscus.app/client.js\"", js)
        self.assertIn("data-mapping\", \"specific\"", js)

    def test_si39_un_bouton_par_formulaire(self):
        t = self.lire("communaute.html")
        for f in ("1-plantage.yml", "2-bug.yml", "3-idee.yml", "9-nouveau.yml"):
            self.assertIn(f"issues/new?template={f}", t)
        self.assertNotIn("template=config.yml", t)
        self.assertIn("L&#x27;appli a planté", t)
        self.assertIn("Nouveau", t)  # formulaire inconnu : nom tiré du fichier

    def test_si40_discord_au_clic_et_si_configure(self):
        sans = self.lire("communaute.html")
        self.assertNotIn("discord.gg", sans)
        self.assertNotIn("charger-discord", sans)
        t = self.lire("communaute.html", self.sortie2)
        self.assertIn("href=\"https://discord.gg/abcDEF12\"", t)
        self.assertIn("data-id=\"123456789012345678\"", t)
        self.assertNotIn("<iframe", t)
        mauvais = S.Site(self.site2.racine, self.sortie2, "a/b", S.ADRESSE_DEFAUT, None, [], None,
                         {"SITE_DISCORD_INVITATION": "https://pas-discord.example/x\" onmouseover=\"x", "SITE_DISCORD_ID": "abc"})
        self.assertIsNone(mauvais.discord_invitation)
        self.assertIsNone(mauvais.discord_id)

    def test_si41_soutien_depuis_funding(self):
        self.assertNotIn("Soutenir le projet", self.lire("communaute.html"))
        t = self.lire("communaute.html", self.sortie2)
        self.assertIn("https://github.com/sponsors/un-compte", t)
        self.assertIn("https://liberapay.com/un-compte", t)
        self.assertIn("https://exemple.org/don", t)

    def test_si42_vie_privee(self):
        t = self.lire("vie-privee.html")
        self.assertIn("aucun cookie", t)
        self.assertIn("giscus.app", t)
        self.assertIn("discord.com", t)
        self.assertIn("no cookie", self.lire("en/vie-privee.html"))

    # ------------------------------------------------------------------ feuille de route, comparatif, FAQ
    def test_si43_frise_de_la_feuille_de_route(self):
        t = self.lire("feuille-de-route.html")
        self.assertIn("<svg class=\"frise-route\"", t)
        self.assertIn("<title id=\"frise-titre\">", t)
        for etape in ("En cours", "Ensuite", "Plus tard"):
            self.assertIn(etape, t)
        self.assertIn("Version pour ordinateur", t)
        self.assertEqual(S.couper("un deux trois quatre cinq six sept", 10)[0], "un deux")
        self.assertEqual(len(S.couper("mot " * 50, 10)), 2)

    def test_si44_travaux_en_cours_sans_dependabot(self):
        t = self.lire("feuille-de-route.html")
        self.assertIn("#160 Connexion lot 6f", t)
        self.assertNotIn("Bump wire", t)
        self.assertNotIn("Titre externe", t)
        self.assertNotIn("#150", t)
        self.assertIn("brouillon", t)
        self.assertIn("(1)", t)

    def test_si45_comparatif_source_et_date(self):
        c = json.loads((DEPOT / "site" / "contenu.json").read_text(encoding="utf-8"))["comparatif"]
        self.assertRegex(c["date"], r"^\d{4}-\d{2}-\d{2}$")
        cles = {k["cle"] for k in c["criteres"]}
        for cl in c["clients"]:
            self.assertTrue(cl["source"].startswith("https://"), cl["nom"])
            self.assertEqual(set(cl["valeurs"]), cles, cl["nom"])
        t = self.lire("comparatif.html")
        self.assertEqual(t.count(">source</a>"), len(c["clients"]))
        self.assertIn(c["date"], t)
        self.assertIn(">yes<", self.lire("en/comparatif.html"))

    def test_si46_faq_bilingue(self):
        c = json.loads((DEPOT / "site" / "contenu.json").read_text(encoding="utf-8"))["faq"]
        self.assertGreaterEqual(len(c), 10)
        for q in c:
            for lang in ("fr", "en"):
                self.assertTrue(q["q"][lang] and q["r"][lang])
        self.assertEqual(self.lire("faq.html").count("<details class=\"carte\">"), len(c))

    def test_si47_nouveautes(self):
        t = self.lire("nouveautes.html")
        self.assertIn("<strong>nouvelle</strong>", t)
        self.assertIn("build 1205", t)

    # ------------------------------------------------------------------ contrôles
    def test_si48_liens_casses_detectes(self):
        f = self.sortie / "casse.html"
        f.write_text("<a href=\"nulle-part.html\">x</a>", encoding="utf-8")
        try:
            self.assertTrue(any("SI-48" in e for e in S.verifier(self.sortie, [])))
        finally:
            f.unlink()

    def test_si49_confidentialite_du_site_produit(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t)
            (d / "docs").mkdir()
            (d / "page.html").write_text("<p>passkey=0123456789abcdef0123456789abcdef</p>\n", encoding="utf-8")
            (d / "docs" / "serveurs-emule.html").write_text("<td>8.8.8.8 45.82.80.155</td>\n", encoding="utf-8")
            (d / "autre.html").write_text("<td>45.82.80.155</td>\n", encoding="utf-8")
            sortie = []

            class Flux:
                def write(self, s):
                    sortie.append(s)
            code = CONF.verifier(str(DEPOT), sortie=Flux(), dossier=str(d))
            texte = "".join(sortie)
            self.assertEqual(code, 1)
            # Format local « f:1 : motif » ou annotation GitHub « ::error file=f,line=1::motif » (en CI).
            self.assertRegex(texte, r"page\.html(?::1 : |,line=1::)passkey")
            self.assertRegex(texte, r"autre\.html(?::1 : |,line=1::)adresse IP")
            self.assertNotIn("serveurs-emule.html", texte)  # l'annuaire public garde son exception
        self.assertEqual(CONF.chemin_source("en/docs/serveurs-emule.html"), "docs/serveurs-emule.md".replace("/", __import__("os").sep))
        self.assertIn("site", CONF.DOSSIERS_DOC)

    def test_si49_versions_des_tableaux_ne_sont_pas_des_ip(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t)
            (d / "interop").mkdir()
            (d / "interop" / "historique.jsonl").write_text(
                '{"cases": [{"version": "5.3.1 (libtorrent 2.1.3.0)"}], "versions": {"BiglyBT": "4.2.0.0"}}\n', encoding="utf-8")
            (d / "interop" / "index.html").write_text("<th>BiglyBT <span>4.2.0.0</span></th>\n", encoding="utf-8")
            (d / "page.json").write_text('{"version": "4.2.0.0"}\n', encoding="utf-8")
            sortie = []

            class Flux:
                def write(self, s):
                    sortie.append(s)
            self.assertEqual(CONF.verifier(str(DEPOT), sortie=Flux(), dossier=str(d)), 0, "".join(sortie))
            # Les autres règles restent actives dans les tableaux.
            (d / "interop" / "derniers.json").write_text('{"message": "passkey=0123456789abcdef0123456789abcdef"}\n', encoding="utf-8")
            # Texte libre d'un client réel : une adresse publique y reste refusée.
            (d / "interop" / "historique2.jsonl").write_text('{"version": "2.1.3.0", "message": "pair 45.82.80.155 refusé"}\n', encoding="utf-8")
            (d / "ailleurs.html").write_text("<td>45.82.80.155</td>\n", encoding="utf-8")
            sortie.clear()
            self.assertEqual(CONF.verifier(str(DEPOT), sortie=Flux(), dossier=str(d)), 1)
            texte = "".join(sortie)
            self.assertIn("derniers.json", texte)
            self.assertIn("ailleurs.html", texte)
            self.assertIn("historique2.jsonl", texte)

    def test_si50_robot_d_apercu(self):
        wf = (DEPOT / ".github" / "workflows" / "site.yml").read_text(encoding="utf-8")
        for x in ("pull_request:", "--verifier", "--dossier _site", "--arbre _site", "captures.mjs", "site-captures", "site-apercu"):
            self.assertIn(x, wf)
        self.assertNotIn("pages: write", wf)
        lock = json.loads((SCRIPTS / "captures-site" / "package-lock.json").read_text(encoding="utf-8"))
        self.assertEqual(lock["packages"]["node_modules/playwright"]["version"],
                         json.loads((SCRIPTS / "captures-site" / "package.json").read_text())["dependencies"]["playwright"])

    def test_si51_declencheurs_de_publication(self):
        wf = (DEPOT / ".github" / "workflows" / "publier-tableaux.yml").read_text(encoding="utf-8")
        for x in ("workflow_call:", "push:", "'docs/**'", "'site/**'", "schedule:", "site.py --racine code"):
            self.assertIn(x, wf)

    def test_si52_echec_bloque_la_publication(self):
        wf = (DEPOT / ".github" / "workflows" / "publier-tableaux.yml").read_text(encoding="utf-8")
        i_controle = wf.index("--verifier")
        self.assertLess(i_controle, wf.index("upload-pages-artifact"))
        self.assertLess(wf.index("verifier-confidentialite.py --dossier _site"), wf.index("upload-pages-artifact"))
        with tempfile.TemporaryDirectory() as t:
            (pathlib.Path(t) / "x.html").write_text("<a href=\"absent.html\">x</a>", encoding="utf-8")
            r = subprocess.run([sys.executable, "-c", "import sys; sys.path.insert(0, %r); import importlib.util as u; "
                                "s=u.spec_from_file_location('s', %r); m=u.module_from_spec(s); s.loader.exec_module(m); "
                                "sys.exit(1 if m.verifier(__import__('pathlib').Path(%r), []) else 0)" % (str(SCRIPTS), str(SCRIPTS / "site.py"), t)])
            self.assertEqual(r.returncode, 1)

    # ------------------------------------------------------------------ données hostiles (relecture)
    def test_si5_style_en_ligne_refuse_par_le_controle(self):
        with tempfile.TemporaryDirectory() as t:
            f = pathlib.Path(t) / "x.html"
            f.write_text(f"<meta http-equiv=\"Content-Security-Policy\" content=\"{S.CSP}\"><h1>x</h1><style>p{{}}</style>", encoding="utf-8")
            self.assertTrue(any("style en ligne" in e for e in S.verifier(pathlib.Path(t), [])))

    def test_si6_rel_lu_sur_la_balise_elle_meme(self):
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t)
            (d / "x.html").write_text(f"<meta http-equiv=\"Content-Security-Policy\" content=\"{S.CSP}\"><h1>x</h1>"
                                      "<script src=\"https://pirate.example/a.js\"></script><link rel=\"canonical\" href=\"https://x/\">"
                                      "<img alt=\"\" srcset=\"https://pirate.example/b.png 2x\">", encoding="utf-8")
            e = [x for x in S.verifier(d, ["x.html"]) if "SI-6" in x]
            self.assertEqual(len(e), 2, e)

    def test_si31_schemas_dangereux_neutralises(self):
        c = MD.Convertisseur()
        h = c.convertir("[a](javascript:alert(1)) [b](JaVaScRiPt:x) [f](https://fr.wikipedia.org/wiki/A_(lettre)) ![i](data:image/png;base64,AAAA) [c](https://ok.example) [d](mailto:a@b.c) [e](#ancre)")
        self.assertNotIn("javascript", h.lower())
        self.assertNotIn("data:", h)
        self.assertNotIn(")", h.replace("A_(lettre)", ""))  # parenthèses équilibrées gardées dans l'URL
        self.assertIn("href=\"https://fr.wikipedia.org/wiki/A_(lettre)\"", h)
        for ok in ("https://ok.example", "mailto:a@b.c", "#ancre"):
            self.assertIn(f"href=\"{ok}\"", h)
        rel = [dict(RELEASES[0], body="[piege](javascript:alert(document.domain))")]
        _, sortie = produire(releases=rel)
        for f in ("nouveautes.html", "versions.xml", "en/versions.xml"):
            self.assertNotIn("javascript:", (sortie / f).read_text(encoding="utf-8").lower(), f)

    def test_si31_page_anglaise_d_un_document_francais_seul(self):
        racine = self.site.racine
        (racine / "docs" / "SEUL.md").write_text("# Seul\n\n[Règles](SECURITE.md)\n", encoding="utf-8")
        try:
            sortie = pathlib.Path(tempfile.mkdtemp())
            S.Site(racine, sortie, "Lillite/Partage-P2P-Android", S.ADRESSE_DEFAUT, None, RELEASES, PULLS, {}).documentation()
            self.assertIn("href=\"SECURITE.html\"", (sortie / "en/docs/SEUL.html").read_text(encoding="utf-8"))
            self.assertIn("href=\"SECURITE.html\"", (sortie / "docs/SEUL.html").read_text(encoding="utf-8"))
        finally:
            (racine / "docs" / "SEUL.md").unlink()

    def test_si12_la_version_finale_reste_proposee_apres_une_pre_version(self):
        racine = self.site.racine
        finale = dict(RELEASES[1], tag_name="v1.0.0-build.02400", prerelease=False)
        for releases, attendue in (([RELEASES[0], finale], finale), (RELEASES, RELEASES[0]), ([], None)):
            site = S.Site(racine, self.site.sortie, "Lillite/Partage-P2P-Android", S.ADRESSE_DEFAUT, None, releases, PULLS, {})
            self.assertEqual(site.derniere_release(), attendue)

    def test_si47_notes_lourdes_coupees_et_liens_surs(self):
        lourd = "## Nouveautés\n" + "".join(f"- Ligne {i} avec du texte pour remplir la note de version\n" for i in range(6000))
        corps = "[doc](docs/SITE.md) ![badge](https://img.example/b.svg)\n" + lourd
        rel = [dict(RELEASES[0], body=corps, tag_name=f"v{i}", name=f"V{i}") for i in range(3)]
        self.assertGreater(len(corps), 120_000)
        site, sortie = produire(releases=rel)
        t = (sortie / "nouveautes.html").read_text(encoding="utf-8")
        self.assertLess(len(t.encode()), S.POIDS_MAX)
        self.assertIn("Suite des notes sur GitHub", t)
        self.assertIn("href=\"https://github.com/Lillite/Partage-P2P-Android/blob/main/docs/SITE.md\"", t)
        self.assertNotIn("<img src=\"https://img.example", t)
        self.assertEqual(S.verifier(sortie, site.pages), [])

    def test_si49_historiques_jsonl_relus(self):
        with tempfile.TemporaryDirectory() as t:
            (pathlib.Path(t) / "historique.jsonl").write_text("{}\n", encoding="utf-8")
            self.assertIn("historique.jsonl", CONF.fichiers_dossier(t))

    def test_si50_erreur_avant_tee_fait_echouer(self):
        for nom in ("site.yml", "publier-tableaux.yml"):
            wf = (DEPOT / ".github" / "workflows" / nom).read_text(encoding="utf-8")
            self.assertRegex(wf, r"(?m)^defaults:\n  run:\n    shell: bash$", nom)
        wf = (DEPOT / ".github" / "workflows" / "site.yml").read_text(encoding="utf-8")
        bloc = wf[wf.index("name: Joindre le site produit"):]
        self.assertIn("if: success()", bloc.split("uses:")[0])
        # Ce que fait réellement « shell: bash » de GitHub (bash -eo pipefail) : l'échec passe le tee.
        r = subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", "false | tee /dev/null"])
        self.assertNotEqual(r.returncode, 0)

    def test_si51_heure_sans_nouveaute_ne_publie_pas(self):
        wf = (DEPOT / ".github" / "workflows" / "publier-tableaux.yml").read_text(encoding="utf-8")
        self.assertIn("actif=inchange", wf)
        self.assertIn("etat.txt", wf)
        pages = wf[wf.index("\n  pages:\n"):]
        self.assertIn("group: pages-tableaux", pages.split("steps:")[0])
        self.assertNotRegex(wf.split("jobs:")[0], r"(?m)^concurrency:")

    def test_si59_regles_sur_le_site_et_dans_la_doc(self):
        for chemin, lien, texte in (("communaute.html", "docs/COMMUNAUTE.html", "Règles de la communauté"),
                                    ("en/communaute.html", "docs/COMMUNAUTE.html", "Community rules")):
            t = self.lire(chemin)
            self.assertIn(texte, t)
            self.assertIn(f"href=\"{lien}\"", t)
        for f in ("COMMUNAUTE.md", "COMMUNAUTE.en.md", "DISCORD.md", "DISCORD.en.md"):
            self.assertTrue((DEPOT / "docs" / f).is_file(), f)
        fr = (DEPOT / "docs" / "COMMUNAUTE.md").read_text(encoding="utf-8")
        for regle in ("contenu protégé", "tracker privé", "passkey", "fichiers libres", "sourdine de 24 heures"):
            self.assertIn(regle, fr)

    def test_si53_documentation_du_site(self):
        for f in ("SITE.md", "SITE.en.md"):
            self.assertTrue((DEPOT / "docs" / f).is_file())
        origines = (DEPOT / "docs" / "origines" / "SI.md").read_text(encoding="utf-8")  # famille SI d'ORIGINES.md
        for i in range(1, 66):
            self.assertIn(f"| SI-{i} |", origines)

    def test_si65_discord_des_que_les_variables_sont_reglees(self):
        self.assertIn("Rejoindre le serveur", self.lire("communaute.html", self.sortie2))
        self.assertIn("Join the server", self.lire("en/communaute.html", self.sortie2))



class ExtraitTest(unittest.TestCase):
    def test_coupe_a_la_fin_d_un_mot(self):
        texte = "correctif native/patches/ipv8-rust-tunnels du moteur"
        court = S.extrait(texte, 30)
        self.assertTrue(court.endswith(" …"))
        self.assertNotIn("ip", court.split()[-2])
        self.assertTrue(texte.startswith(court[:-2]))
        self.assertEqual("court", S.extrait("court", 300))

if __name__ == "__main__":
    unittest.main()
